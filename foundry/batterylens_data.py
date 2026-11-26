"""BatteryLens telemetry dataset loader, physics-grounded simulator & baseline evaluator."""

from __future__ import annotations

import csv
import glob
import math
import os
from typing import Any, Callable, Dict, List, Optional, Tuple

import numpy as np

SEQ_LEN = 24
IN_FEATURES = 10
FEATURE_NAMES = (
    "soc_norm",
    "drain_rate_pct_hr",
    "temp_c",
    "screen_on",
    "hotspot",
    "current_discharge_a",
    "current_available",
    "dt_hours",
    "cycle_count_norm",
    "charge_limit_norm",
)


def _clamp(v: float, lo: float, hi: float) -> float:
    return lo if v < lo else (hi if v > hi else v)


def _parse_float(raw: str, default: float = float("nan")) -> float:
    s = (raw or "").strip()
    if not s:
        return default
    try:
        return float(s)
    except ValueError:
        return default


def build_feature_matrix(
    soc_seq: np.ndarray,
    temp_seq: np.ndarray,
    screen_seq: np.ndarray,
    hotspot_seq: np.ndarray,
    current_ma_seq: np.ndarray,
    dt_hours_seq: np.ndarray,
    cycles: float,
    charge_limit_pct: float,
) -> np.ndarray:
    """Build exact (24, 10) sequence matching Java BatteryForecaster.buildSequence."""
    n = len(soc_seq)
    if n <= 0:
        raise ValueError("Empty sequence.")
    # Left-pad if shorter than SEQ_LEN, or take trailing SEQ_LEN steps.
    if n < SEQ_LEN:
        pad = SEQ_LEN - n
        soc = np.concatenate([np.full(pad, soc_seq[0]), soc_seq])
        temp = np.concatenate([np.full(pad, temp_seq[0]), temp_seq])
        screen = np.concatenate([np.full(pad, screen_seq[0]), screen_seq])
        hot = np.concatenate([np.full(pad, hotspot_seq[0]), hotspot_seq])
        curr = np.concatenate([np.full(pad, current_ma_seq[0]), current_ma_seq])
        dt = np.concatenate([np.zeros(pad), dt_hours_seq])
        dt[pad] = 0.0
    else:
        soc = soc_seq[-SEQ_LEN:]
        temp = temp_seq[-SEQ_LEN:]
        screen = screen_seq[-SEQ_LEN:]
        hot = hotspot_seq[-SEQ_LEN:]
        curr = current_ma_seq[-SEQ_LEN:]
        dt = dt_hours_seq[-SEQ_LEN:].copy()
        dt[0] = 0.0

    X = np.zeros((SEQ_LEN, IN_FEATURES), dtype=np.float32)
    cyc_norm = _clamp(cycles / 500.0, 0.0, 3.0)
    lim_norm = _clamp((charge_limit_pct if charge_limit_pct > 0 else 100.0) / 100.0, 0.5, 1.0)

    for t in range(SEQ_LEN):
        s_val = _clamp(float(soc[t]), 0.0, 100.0)
        d_t = _clamp(float(dt[t]), 0.0, 0.5) if t > 0 else 0.0
        rate = 0.0
        if t > 0 and d_t > 1e-4:
            drop = float(soc[t - 1]) - s_val
            if drop > 0.0:
                rate = _clamp(drop / d_t, 0.0, 60.0)
        tc = float(temp[t])
        tc = _clamp(tc, -10.0, 70.0) if math.isfinite(tc) else 30.0
        scr = _clamp(float(screen[t]), 0.0, 1.0) if math.isfinite(float(screen[t])) else 0.5
        hs = 1.0 if float(hot[t]) >= 0.5 else 0.0
        c_ma = float(curr[t])
        if math.isfinite(c_ma):
            c_avail = 1.0
            c_disp = _clamp(abs(c_ma) / 1000.0, 0.0, 5.0)
        else:
            c_avail = 0.0
            c_disp = 0.0

        X[t, 0] = s_val / 100.0
        X[t, 1] = rate
        X[t, 2] = tc
        X[t, 3] = scr
        X[t, 4] = hs
        X[t, 5] = c_disp
        X[t, 6] = c_avail
        X[t, 7] = d_t
        X[t, 8] = cyc_norm
        X[t, 9] = lim_norm
    return X


def _parse_session_context(session_paths: List[str]) -> Tuple[float, float, Optional[float]]:
    """Extract observed charge limit, cycle proxy, and empirical annual fade from BatteryLens-sessions.csv."""
    end_levels: List[float] = []
    total_delta_pct = 0.0
    eligible_points: List[Tuple[int, float]] = []

    for path in session_paths:
        with open(path, "r", encoding="utf-8", newline="") as f:
            reader = csv.DictReader(f)
            for r in reader:
                s_soc = _parse_float(r.get("start_percent", ""))
                e_soc = _parse_float(r.get("end_percent", ""))
                cap = _parse_float(r.get("capacity_mah", ""))
                end_t = int(_parse_float(r.get("end_time_utc_ms", ""), -1))
                eligible = (r.get("eligible", "false") or "").strip().lower() == "true"
                if math.isfinite(e_soc) and 50.0 <= e_soc <= 100.0:
                    end_levels.append(e_soc)
                if math.isfinite(s_soc) and math.isfinite(e_soc) and e_soc > s_soc:
                    total_delta_pct += (e_soc - s_soc)
                if eligible and end_t > 0 and math.isfinite(cap) and cap > 200.0:
                    eligible_points.append((end_t, cap))

    inferred_limit = float(np.median(end_levels)) if end_levels else 100.0
    inferred_limit = _clamp(round(inferred_limit / 5.0) * 5.0, 50.0, 100.0)
    inferred_cycles = _clamp(max(150.0, total_delta_pct / 100.0 * 4.0), 0.0, 1500.0) if end_levels else 150.0

    empirical_fade: Optional[float] = None
    if len(eligible_points) >= 4:
        eligible_points.sort(key=lambda it: it[0])
        t0 = eligible_points[0][0]
        span_days = (eligible_points[-1][0] - t0) / 86_400_000.0
        if span_days >= 14.0:
            t_yrs = np.array([(t - t0) / (365.25 * 86_400_000.0) for t, _ in eligible_points], dtype=np.float64)
            caps = np.array([c for _, c in eligible_points], dtype=np.float64)
            t_mean = float(np.mean(t_yrs))
            c_mean = float(np.mean(caps))
            denom = float(np.sum((t_yrs - t_mean) ** 2))
            if denom > 1e-9 and c_mean > 200.0:
                slope_mah_yr = float(np.sum((t_yrs - t_mean) * (caps - c_mean)) / denom)
                fade_pct_yr = (-slope_mah_yr / c_mean) * 100.0
                if math.isfinite(fade_pct_yr) and fade_pct_yr > 0.0:
                    empirical_fade = _clamp(fade_pct_yr, 1.0, 30.0)

    return inferred_limit, inferred_cycles, empirical_fade


def load_batterylens_csvs(data_dir: Optional[str], seq_len: int = SEQ_LEN) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Load real exported BatteryLens CSVs (BatteryLens-live-readings.csv / *trend*.csv & optional sessions CSV)."""
    if not data_dir or not os.path.isdir(data_dir):
        return (
            np.zeros((0, seq_len, IN_FEATURES), dtype=np.float32),
            np.zeros((0, 2), dtype=np.float32),
            np.zeros((0,), dtype=np.int64),
        )

    csv_files = sorted(glob.glob(os.path.join(data_dir, "*.csv")))
    trend_files: List[str] = []
    session_files: List[str] = []
    for path in csv_files:
        try:
            with open(path, "r", encoding="utf-8", newline="") as f:
                reader = csv.DictReader(f)
                fields = {c.strip() for c in (reader.fieldnames or []) if c}
        except OSError:
            continue
        if {"time_utc_ms", "elapsed_ms", "level_percent"}.issubset(fields):
            trend_files.append(path)
        elif {"capacity_mah", "end_percent"}.issubset(fields):
            session_files.append(path)

    if not trend_files:
        return (
            np.zeros((0, seq_len, IN_FEATURES), dtype=np.float32),
            np.zeros((0, 2), dtype=np.float32),
            np.zeros((0,), dtype=np.int64),
        )

    inferred_limit, inferred_cycles, empirical_fade = _parse_session_context(session_files)
    lim_stress = 1.0 + 0.032 * max(0.0, inferred_limit - 80.0)
    min_run_len = 6  # >= 4 history points (BatteryForecaster.MIN_UNPLUGGED_POINTS) + >= 2 future points

    xs, ys, groups = [], [], []
    for f_idx, path in enumerate(trend_files):
        rows = []
        with open(path, "r", encoding="utf-8", newline="") as f:
            reader = csv.DictReader(f)
            for r in reader:
                t_ms = int(_parse_float(r.get("time_utc_ms", ""), -1))
                e_ms = int(_parse_float(r.get("elapsed_ms", ""), -1))
                boot = int(_parse_float(r.get("boot", "-1"), -1))
                soc = _parse_float(r.get("level_percent", ""))
                plugged = (r.get("plugged", "false") or "").strip().lower() == "true"
                if t_ms <= 0 or e_ms < 0 or not math.isfinite(soc) or soc < 0 or soc > 100:
                    continue
                ma = _parse_float(r.get("current_ma", ""))
                temp = _parse_float(r.get("temperature_c", ""))
                scr_raw = (r.get("interactive", "") or "").strip().lower()
                scr = 1.0 if scr_raw == "true" else (0.0 if scr_raw == "false" else 0.5)
                hot = 1.0 if (r.get("hotspot_marked", "false") or "").strip().lower() == "true" else 0.0
                rows.append((t_ms, e_ms, boot, soc, ma, temp, plugged, scr, hot))

        # Split into continuous unplugged runs matching TrendPoint.connectsTo.
        run: List[Tuple[Any, ...]] = []
        runs: List[List[Tuple[Any, ...]]] = []
        for row in rows:
            if row[6]:  # plugged interrupts discharge run
                if len(run) >= min_run_len:
                    runs.append(run)
                run = []
                continue
            if not run:
                run.append(row)
                continue
            prev = run[-1]
            dt_t = row[0] - prev[0]
            dt_e = row[1] - prev[1]
            continuous = (
                row[0] > prev[0]
                and prev[2] == row[2]
                and dt_e >= 0
                and dt_e <= 12 * 60_000
                and abs(dt_t - dt_e) < 5_000
            )
            if continuous:
                run.append(row)
            else:
                if len(run) >= min_run_len:
                    runs.append(run)
                run = [row]
        if len(run) >= min_run_len:
            runs.append(run)

        for r_idx, r_data in enumerate(runs):
            for end in range(4, len(r_data) - 1, 2):
                win = r_data[max(0, end - seq_len):end]
                fut = r_data[end:]
                drop_fut = win[-1][3] - fut[-1][3]
                dt_fut_h = (fut[-1][1] - win[-1][1]) / 3_600_000.0
                if dt_fut_h < 0.25 or drop_fut < 0.5:
                    continue
                fut_rate = drop_fut / dt_fut_h
                est_tte = _clamp(win[-1][3] / max(0.3, fut_rate), 0.05, 72.0)
                w_len = len(win)
                soc_arr = np.array([x[3] for x in win], dtype=np.float32)
                temp_arr = np.array([x[5] for x in win], dtype=np.float32)
                scr_arr = np.array([x[7] for x in win], dtype=np.float32)
                hot_arr = np.array([x[8] for x in win], dtype=np.float32)
                cur_arr = np.array([x[4] for x in win], dtype=np.float32)
                dt_arr = np.zeros(w_len, dtype=np.float32)
                for k in range(1, w_len):
                    dt_arr[k] = (win[k][1] - win[k - 1][1]) / 3_600_000.0

                finite_t = temp_arr[np.isfinite(temp_arr)]
                mean_t = float(np.mean(finite_t)) if len(finite_t) > 0 else 30.0
                peak_t = float(np.max(finite_t)) if len(finite_t) > 0 else 30.0
                thermal_accel = math.exp(0.062 * (0.6 * mean_t + 0.4 * peak_t - 25.0))
                load_duty = 0.25 * float(np.mean(hot_arr)) + 0.20 * float(np.mean(scr_arr))
                cycle_aging = 1.0 + 0.22 * min(inferred_cycles / 500.0, 2.0)
                formula_fade = _clamp(2.15 * thermal_accel * lim_stress * (1.0 + load_duty) * cycle_aging, 1.0, 30.0)
                target_fade = (
                    _clamp(0.65 * empirical_fade + 0.35 * formula_fade, 1.0, 30.0)
                    if empirical_fade is not None else formula_fade
                )
                xs.append(build_feature_matrix(soc_arr, temp_arr, scr_arr, hot_arr, cur_arr, dt_arr, inferred_cycles, inferred_limit))
                ys.append([est_tte, target_fade])
                groups.append(10_000 + f_idx * 1_000 + r_idx)

    if not xs:
        return (
            np.zeros((0, seq_len, IN_FEATURES), dtype=np.float32),
            np.zeros((0, 2), dtype=np.float32),
            np.zeros((0,), dtype=np.int64),
        )
    return np.stack(xs), np.array(ys, dtype=np.float32), np.array(groups, dtype=np.int64)


def _simulate_profile_sequences(
    rng: np.random.Generator,
    profile_id: int,
    seqs_per_profile: int,
) -> Tuple[List[np.ndarray], List[List[float]]]:
    """Simulate realistic Li-ion discharge telemetry sequences with device & regime physics."""
    nom_cap_mah = rng.uniform(3800.0, 5500.0)
    cycles = rng.uniform(0.0, 900.0)
    charge_limit = float(rng.choice([80.0, 85.0, 90.0, 100.0], p=[0.22, 0.25, 0.13, 0.40]))
    ambient_c = rng.uniform(19.0, 35.0)
    has_current_sensor = rng.random() > 0.14
    has_screen_sensor = rng.random() > 0.08

    # Profile usage & electrical efficiency traits.
    base_idle_pct_hr = rng.uniform(1.25, 2.6)
    screen_extra_pct_hr = rng.uniform(5.5, 16.5)
    hotspot_extra_pct_hr = rng.uniform(4.0, 10.5)
    soh_factor = _clamp(1.0 - (cycles / 1000.0) * rng.uniform(0.06, 0.14), 0.72, 1.02)

    # True profile annual capacity degradation %/yr driven by Arrhenius thermal, SoC limit, C-rate & cycle stress.
    # Calibrated cleanly so telemetry within a representative window strongly informs aging pace.
    limit_stress = 1.0 + 0.032 * max(0.0, charge_limit - 80.0)  # 80%->1.00, 100%->1.64x
    profile_aging_bias = rng.normal(0.0, 0.28)

    xs: List[np.ndarray] = []
    ys: List[List[float]] = []

    for _ in range(seqs_per_profile):
        actual_len = int(rng.choice([10, 14, 18, 22, 24], p=[0.08, 0.12, 0.15, 0.15, 0.50]))
        max_start = charge_limit if charge_limit >= 80 else 100.0
        soc_init = rng.uniform(max(18.0, min(98.0, max_start)), min(100.0, max_start + 2.0))
        if rng.random() < 0.45:
            soc_init = rng.uniform(14.0, max_start)

        # Regime switching mid-window makes linear 2h averages inaccurate vs CNN+GRU!
        # Mode: 0=idle, 1=screen_on, 2=screen+hotspot
        m1 = int(rng.choice([0, 1, 2], p=[0.42, 0.43, 0.15]))
        switch_prob = 0.55
        if rng.random() < switch_prob:
            m2 = int(rng.choice([0, 1, 2], p=[0.38, 0.44, 0.18]))
            switch_t = int(rng.integers(max(2, actual_len // 3), max(3, actual_len - 2)))
        else:
            m2 = m1
            switch_t = actual_len

        soc_raw = np.zeros(actual_len, dtype=np.float64)
        temp_raw = np.zeros(actual_len, dtype=np.float64)
        screen_raw = np.zeros(actual_len, dtype=np.float64)
        hot_raw = np.zeros(actual_len, dtype=np.float64)
        cur_raw = np.full(actual_len, np.nan, dtype=np.float64)
        dt_raw = np.zeros(actual_len, dtype=np.float64)

        cur_soc = float(soc_init)
        cur_temp = _clamp(ambient_c + (1.5 if m1 == 0 else (5.5 if m1 == 1 else 9.0)) + rng.normal(0.0, 1.4), 10.0, 48.0)

        for t in range(actual_len):
            dt_h = (rng.uniform(4.7, 5.4) / 60.0) if t > 0 else 0.0
            dt_raw[t] = dt_h
            mode = m1 if t < switch_t else m2
            scr_on = 1.0 if mode >= 1 else 0.0
            hot_on = 1.0 if mode == 2 else 0.0

            rate_pct_hr = base_idle_pct_hr + scr_on * screen_extra_pct_hr + hot_on * hotspot_extra_pct_hr
            # Cold battery (<15C) or low SoC (<15%) voltage knee accelerates apparent drop.
            knee = 1.25 if cur_soc < 15.0 else (1.0 + 0.012 * max(0.0, 16.0 - cur_temp))
            effective_rate = rate_pct_hr * knee / soh_factor
            if t > 0:
                cur_soc = max(1.0, cur_soc - effective_rate * dt_h * rng.uniform(0.92, 1.08))

            target_temp = ambient_c + 1.2 + 4.8 * scr_on + 5.8 * hot_on + 0.18 * effective_rate
            cur_temp = cur_temp + 0.28 * (target_temp - cur_temp) + rng.normal(0.0, 0.25)
            cur_temp = _clamp(cur_temp, 6.0, 52.0)

            # Current mA proportional to %/h * effective capacity / 100.
            eff_cap_mah = nom_cap_mah * soh_factor
            ma_mag = (effective_rate / 100.0) * eff_cap_mah * rng.uniform(0.95, 1.05)

            soc_raw[t] = float(round(cur_soc)) if rng.random() > 0.15 else round(cur_soc, 1)
            temp_raw[t] = round(cur_temp, 1)
            screen_raw[t] = scr_on if has_screen_sensor else 0.5
            hot_raw[t] = hot_on
            if has_current_sensor:
                cur_raw[t] = -round(ma_mag, 1)

        # Ground-truth future time-to-empty from final observed state under current operating regime.
        end_soc = float(soc_raw[-1])
        end_mode = m2
        cont_scr = 1.0 if end_mode >= 1 else 0.0
        cont_hot = 1.0 if end_mode == 2 else 0.0
        end_rate = (base_idle_pct_hr + cont_scr * screen_extra_pct_hr + cont_hot * hotspot_extra_pct_hr) / soh_factor
        # Non-linear low-SoC tail compression below 15%.
        high_soc = max(0.0, end_soc - 15.0)
        low_soc = min(end_soc, 15.0)
        cold_penalty = 1.0 + 0.012 * max(0.0, 16.0 - float(temp_raw[-1]))
        raw_tte = (high_soc / max(0.35, end_rate)) + (low_soc / max(0.35, end_rate * 1.22))
        raw_tte /= cold_penalty
        true_tte = _clamp(raw_tte * rng.uniform(0.96, 1.04), 0.05, 72.0)

        # Ground-truth annualized fade %/yr driven by Arrhenius temperature, SoC limit, duty & cycles.
        mean_temp = float(np.mean(temp_raw))
        peak_temp = float(np.max(temp_raw))
        thermal_accel = math.exp(0.062 * (0.6 * mean_temp + 0.4 * peak_temp - 25.0))
        load_duty = 0.25 * float(np.mean(hot_raw)) + 0.20 * float(np.mean(screen_raw))
        cycle_aging = 1.0 + 0.22 * min(cycles / 500.0, 2.0)
        true_fade = _clamp(
            2.15 * thermal_accel * limit_stress * (1.0 + load_duty) * cycle_aging + profile_aging_bias + rng.normal(0.0, 0.25),
            1.0,
            30.0,
        )

        X_item = build_feature_matrix(soc_raw, temp_raw, screen_raw, hot_raw, cur_raw, dt_raw, cycles, charge_limit)
        xs.append(X_item)
        ys.append([true_tte, true_fade])

    return xs, ys


def generate_synthetic_battery_dataset(
    num_profiles: int = 1200,
    seqs_per_profile: int = 18,
    seed: int = 42,
    extra_real_dir: Optional[str] = None,
) -> Dict[str, Any]:
    """Generate profile-grouped train/val/test datasets with zero cross-split profile leakage."""
    rng = np.random.default_rng(seed)
    all_x: List[np.ndarray] = []
    all_y: List[List[float]] = []
    all_groups: List[int] = []

    for pid in range(num_profiles):
        px, py = _simulate_profile_sequences(rng, pid, seqs_per_profile)
        all_x.extend(px)
        all_y.extend(py)
        all_groups.extend([pid] * len(px))

    X = np.stack(all_x).astype(np.float32)
    y = np.array(all_y, dtype=np.float32)
    groups = np.array(all_groups, dtype=np.int64)

    # Profile-level split: 70% train / 15% val / 15% test
    unique_profiles = np.arange(num_profiles)
    rng.shuffle(unique_profiles)
    n_tr = int(0.70 * num_profiles)
    n_va = int(0.15 * num_profiles)
    tr_set = set(unique_profiles[:n_tr].tolist())
    va_set = set(unique_profiles[n_tr:n_tr + n_va].tolist())

    tr_mask = np.array([g in tr_set for g in groups])
    va_mask = np.array([g in va_set for g in groups])
    te_mask = ~(tr_mask | va_mask)

    X_train, y_train = X[tr_mask], y[tr_mask]
    X_val, y_val = X[va_mask], y[va_mask]
    X_test, y_test = X[te_mask], y[te_mask]

    real_X, real_y, _ = load_batterylens_csvs(extra_real_dir)
    if len(real_X) > 0:
        n_r = len(real_X)
        n_r_tr = max(1, int(0.8 * n_r))
        X_train = np.concatenate([X_train, real_X[:n_r_tr]], axis=0)
        y_train = np.concatenate([y_train, real_y[:n_r_tr]], axis=0)
        if n_r - n_r_tr >= 2:
            X_val = np.concatenate([X_val, real_X[n_r_tr:]], axis=0)
            y_val = np.concatenate([y_val, real_y[n_r_tr:]], axis=0)

    return {
        "X_train": X_train,
        "y_train": y_train,
        "X_val": X_val,
        "y_val": y_val,
        "X_test": X_test,
        "y_test": y_test,
        "feature_names": list(FEATURE_NAMES),
        "real_sequences_loaded": int(len(real_X)),
    }


def compute_analytical_baseline(X_raw: np.ndarray, train_fade_mean: float) -> np.ndarray:
    """BatteryLens analytical baseline: overall window drop rate -> SOC / overallRate, plus constant fade."""
    preds = np.zeros((len(X_raw), 2), dtype=np.float32)
    for i in range(len(X_raw)):
        seq = X_raw[i]
        total_dt = float(np.sum(seq[1:, 7]))
        drop_pct = (float(seq[0, 0]) - float(seq[-1, 0])) * 100.0
        end_soc = float(seq[-1, 0]) * 100.0
        if total_dt >= 0.25 and drop_pct >= 0.5:
            rate = drop_pct / total_dt
            tte = _clamp(end_soc / max(0.3, rate), 0.05, 72.0)
        else:
            tte = _clamp(end_soc / 7.5, 0.05, 72.0)
        preds[i, 0] = tte
        preds[i, 1] = train_fade_mean
    return preds


def _make_probe(soc_start: float, drop_per_h: float, temp_c: float, screen_on: float,
                hotspot: float, current_ma: float, cycles: float, limit_pct: float) -> np.ndarray:
    dt_h = 5.0 / 60.0
    soc_seq = np.array([max(2.0, soc_start - drop_per_h * dt_h * t) for t in range(SEQ_LEN)], dtype=np.float32)
    temp_seq = np.full(SEQ_LEN, temp_c, dtype=np.float32)
    screen_seq = np.full(SEQ_LEN, screen_on, dtype=np.float32)
    hot_seq = np.full(SEQ_LEN, hotspot, dtype=np.float32)
    cur_seq = np.full(SEQ_LEN, current_ma, dtype=np.float32)
    dt_seq = np.full(SEQ_LEN, dt_h, dtype=np.float32)
    dt_seq[0] = 0.0
    return build_feature_matrix(soc_seq, temp_seq, screen_seq, hot_seq, cur_seq, dt_seq, cycles, limit_pct)


def batterylens_sanity_checks(predict_fn: Callable[[np.ndarray], np.ndarray]) -> Dict[str, Any]:
    """Verify physical & OEM edge-case invariants on controlled battery probes."""
    probes = np.stack([
        _make_probe(88.0, 1.8, 28.0, 0.0, 0.0, -150.0, 150.0, 85.0),        # 0: High SoC idle
        _make_probe(28.0, 1.8, 28.0, 0.0, 0.0, -150.0, 150.0, 85.0),        # 1: Low SoC idle
        _make_probe(65.0, 14.5, 38.0, 1.0, 1.0, -1250.0, 150.0, 85.0),      # 2: Heavy screen + hotspot
        _make_probe(65.0, 1.0, 26.0, 0.0, 0.0, -90.0, 150.0, 85.0),         # 3: Light standby
        _make_probe(65.0, 12.0, 42.0, 1.0, 1.0, -1100.0, 350.0, 100.0),     # 4: Hot + 100% limit + load
        _make_probe(65.0, 1.5, 25.5, 0.0, 0.0, -130.0, 350.0, 80.0),        # 5: Cool + 80% limit + light
        _make_probe(60.0, 6.0, 33.0, 1.0, 0.0, float("nan"), 200.0, 100.0), # 6: Missing current sensor
    ], axis=0)

    out = predict_fn(probes)
    checks = {
        "soc_monotonic": {
            "passed": bool(out[0, 0] > out[1, 0] + 1.0),
            "high_soc_tte_h": round(float(out[0, 0]), 3),
            "low_soc_tte_h": round(float(out[1, 0]), 3),
        },
        "load_reduces_tte": {
            "passed": bool(out[2, 0] < out[3, 0] * 0.6),
            "heavy_tte_h": round(float(out[2, 0]), 3),
            "idle_tte_h": round(float(out[3, 0]), 3),
        },
        "thermal_and_limit_increase_fade": {
            "passed": bool(out[4, 1] > out[5, 1] + 1.5),
            "hot_100pct_fade": round(float(out[4, 1]), 3),
            "cool_80pct_fade": round(float(out[5, 1]), 3),
        },
        "missing_current_safe": {
            "passed": bool(np.all(np.isfinite(out[6])) and 0.05 <= out[6, 0] <= 72.0 and 1.0 <= out[6, 1] <= 30.0),
            "tte_h": round(float(out[6, 0]), 3),
            "fade_pct": round(float(out[6, 1]), 3),
        },
    }
    return {"passed": all(c["passed"] for c in checks.values()), "checks": checks}
