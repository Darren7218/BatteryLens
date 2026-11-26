"""Build and smoke-verify reusable Lens_Foundry_Base.ipynb and BatteryLens_Foundry.ipynb."""

from __future__ import annotations

import argparse
import ast
import json
import os
import re
import tempfile
from typing import Any, Dict, List

FOUNDRY_DIR = os.path.dirname(os.path.abspath(__file__))
NOTEBOOKS_DIR = os.path.join(FOUNDRY_DIR, "notebooks")


def _md_cell(cid: str, lines: List[str]) -> Dict[str, Any]:
    return {
        "cell_type": "markdown",
        "id": cid,
        "metadata": {},
        "source": [line + ("\n" if i < len(lines) - 1 else "") for i, line in enumerate(lines)],
    }


def _code_cell(cid: str, code: str) -> Dict[str, Any]:
    raw_lines = code.strip("\n").splitlines()
    return {
        "cell_type": "code",
        "execution_count": None,
        "id": cid,
        "metadata": {},
        "outputs": [],
        "source": [line + ("\n" if i < len(raw_lines) - 1 else "") for i, line in enumerate(raw_lines)],
    }


def _notebook_doc(name: str, cells: List[Dict[str, Any]]) -> Dict[str, Any]:
    return {
        "cells": cells,
        "metadata": {
            "accelerator": "GPU",
            "colab": {
                "gpuType": "T4",
                "name": name,
                "provenance": [],
            },
            "kernelspec": {
                "display_name": "Python 3",
                "name": "python3",
            },
            "language_info": {
                "name": "python",
            },
        },
        "nbformat": 4,
        "nbformat_minor": 5,
    }


CELL_1_SETUP = r'''
#@title 1. Foundry Setup, GPU/AMP Detection & Credit Guard
import gc
import gzip
import json
import math
import os
import struct
import sys
import time
import csv
import glob
from dataclasses import dataclass
from typing import Any, Callable, Dict, List, Optional, Tuple

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader, TensorDataset

# Colab T4/L4/A100 already come with torch, numpy, scikit-learn.
# Avoid redundant pip downloads so zero Compute Units are wasted on setup.
MOUNT_GOOGLE_DRIVE = True  #@param {type:"boolean"}
AUTO_UNASSIGN_RUNTIME = True  #@param {type:"boolean"}
WORK_ROOT_NAME = "Lens_Foundry_Runs"  #@param {type:"string"}

if MOUNT_GOOGLE_DRIVE and not os.path.exists("/content/drive/MyDrive"):
    try:
        from google.colab import drive
        drive.mount("/content/drive")
    except Exception as exc:
        print(f"Colab Drive mount skipped ({exc}); using local directory.")

def resolve_out_dir(app_name: str, folder_override: str = "") -> str:
    if folder_override:
        out = folder_override
    elif os.path.exists("/content/drive/MyDrive"):
        out = os.path.join("/content/drive/MyDrive", f"{app_name}_Foundry")
    else:
        out = os.path.join(".", WORK_ROOT_NAME, app_name)
    os.makedirs(out, exist_ok=True)
    return out

def detect_runtime() -> Dict[str, Any]:
    has_cuda = torch.cuda.is_available()
    info = {
        "device": "cuda" if has_cuda else "cpu",
        "gpu_name": "CPU",
        "compute_cap": None,
        "vram_gb": 0.0,
        "amp_enabled": False,
        "amp_dtype": "float32",
    }
    if has_cuda:
        props = torch.cuda.get_device_properties(0)
        cap = (props.major, props.minor)
        info.update({
            "gpu_name": props.name,
            "compute_cap": f"sm_{props.major}{props.minor}",
            "vram_gb": round(props.total_memory / (1024 ** 3), 2),
            "amp_enabled": True,
            "amp_dtype": "bfloat16" if cap >= (8, 0) else "float16",
        })
    return info

def set_global_seed(seed: int = 42) -> None:
    np.random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)

RUNTIME_INFO = detect_runtime()
START_WALL_TIME = time.time()
print("Foundry runtime:", RUNTIME_INFO)
'''


def _make_cell_2_config(default_preset: str = "batterylens_timeseries",
                        default_epochs: int = 50,
                        default_profiles: int = 1200,
                        default_ablation: bool = True) -> str:
    return f'''
#@title 2. App Plugin Configuration (Only Cell Remaining Lens Apps Need to Edit)
APP_PRESET = "{default_preset}"  #@param ["batterylens_timeseries", "lens_app2_timeseries", "lens_app3_classifier"]
MODEL_ARCH = "auto"  #@param ["auto", "cnn1d_gru", "cnn1d", "tiny_gru"]
RUN_ABLATION = {default_ablation}  #@param {{type:"boolean"}}
EPOCHS = {default_epochs}  #@param {{type:"integer"}}
BATCH_SIZE = 128  #@param {{type:"integer"}}
LEARNING_RATE = 0.0025  #@param {{type:"number"}}
NUM_PROFILES = {default_profiles}  #@param {{type:"integer"}}
DRIVE_DATA_DIR = ""  #@param {{type:"string"}}
EXPORT_ONNX = False  #@param {{type:"boolean"}}
SEED = 42  #@param {{type:"integer"}}

PRESETS = {{
    "batterylens_timeseries": {{
        "app_name": "BatteryLens",
        "task_type": "regression_multitask",
        "model_arch": "cnn1d_gru",
        "seq_len": 24,
        "in_features": 10,
        "conv_ch": 24,
        "gru_hidden": 24,
        "fc_hidden": 24,
        "out_dim": 2,
        "feature_names": [
            "soc_norm", "drain_rate_pct_hr", "temp_c", "screen_on", "hotspot",
            "current_discharge_a", "current_available", "dt_hours",
            "cycle_count_norm", "charge_limit_norm",
        ],
        "target_names": ["tte_hours", "annual_fade_pct"],
        "gates": {{
            "max_tte_mae_h": 1.25,
            "max_fade_mae_pct": 1.25,
            "min_tte_gain": 0.20,
            "min_fade_gain": 0.40,
            "max_quant_drift": 0.15,
            "max_artifact_kb": 32.0,
            "max_latency_ms": 25.0,
        }},
    }},
    "lens_app2_timeseries": {{
        "app_name": "LensApp2_Forecast",
        "task_type": "regression_multitask",
        "model_arch": "cnn1d_gru",
        "seq_len": 24,
        "in_features": 8,
        "conv_ch": 24,
        "gru_hidden": 24,
        "fc_hidden": 24,
        "out_dim": 2,
        "feature_names": [f"sensor_{{i}}" for i in range(8)],
        "target_names": ["horizon_a", "horizon_b"],
        "gates": {{
            "max_tte_mae_h": 1.50,
            "max_fade_mae_pct": 1.50,
            "min_tte_gain": 0.20,
            "min_fade_gain": 0.20,
            "max_quant_drift": 0.15,
            "max_artifact_kb": 32.0,
            "max_latency_ms": 25.0,
        }},
    }},
    "lens_app3_classifier": {{
        "app_name": "LensApp3_Classifier",
        "task_type": "classification",
        "model_arch": "cnn1d_gru",
        "seq_len": 24,
        "in_features": 8,
        "conv_ch": 24,
        "gru_hidden": 24,
        "fc_hidden": 24,
        "out_dim": 4,
        "feature_names": [f"signal_{{i}}" for i in range(8)],
        "target_names": ["regime_class"],
        "gates": {{
            "min_acc": 0.85,
            "min_baseline_gain": 0.10,
            "max_quant_drift": 0.03,
            "max_artifact_kb": 32.0,
            "max_latency_ms": 25.0,
        }},
    }},
}}

APP_CFG = dict(PRESETS[APP_PRESET])
if MODEL_ARCH != "auto":
    APP_CFG["model_arch"] = MODEL_ARCH
APP_CFG["epochs"] = EPOCHS
APP_CFG["batch_size"] = BATCH_SIZE
APP_CFG["lr"] = LEARNING_RATE
APP_CFG["seed"] = SEED
APP_CFG["export_onnx"] = EXPORT_ONNX

OUT_DIR = resolve_out_dir(APP_CFG["app_name"])
CKPT_DIR = os.path.join(OUT_DIR, "checkpoints")
os.makedirs(CKPT_DIR, exist_ok=True)
if not DRIVE_DATA_DIR and os.path.isdir(os.path.join(OUT_DIR, "data")):
    DRIVE_DATA_DIR = os.path.join(OUT_DIR, "data")

print(f"Configured [{{APP_PRESET}}] -> app={{APP_CFG['app_name']}}, task={{APP_CFG['task_type']}}, out={{OUT_DIR}}")
'''


CELL_3_DATA = r'''
#@title 3. Reusable Data Adapter, Leakage-Free Group Splits & Train-Only Scaler
def _clamp(v: float, lo: float, hi: float) -> float:
    return lo if v < lo else (hi if v > hi else v)

class StandardSequenceScaler:
    def __init__(self, mean: Optional[np.ndarray] = None, std: Optional[np.ndarray] = None, clip: float = 8.0):
        self.mean = mean.astype(np.float32) if mean is not None else None
        self.std = std.astype(np.float32) if std is not None else None
        self.clip = float(clip)

    def fit(self, X: np.ndarray) -> "StandardSequenceScaler":
        flat = X.reshape(-1, X.shape[-1]).astype(np.float64)
        self.mean = np.mean(flat, axis=0).astype(np.float32)
        raw_std = np.std(flat, axis=0)
        self.std = np.where(raw_std < 1e-4, 1.0, raw_std).astype(np.float32)
        return self

    def transform(self, X: np.ndarray) -> np.ndarray:
        norm = (X.astype(np.float32) - self.mean[None, None, :]) / self.std[None, None, :]
        return np.clip(norm, -self.clip, self.clip).astype(np.float32)

    def to_dict(self) -> Dict[str, Any]:
        return {"mean": [float(v) for v in self.mean], "std": [float(v) for v in self.std], "clip": self.clip}

def build_batterylens_matrix(soc_seq, temp_seq, screen_seq, hotspot_seq, current_ma_seq, dt_hours_seq, cycles, limit_pct):
    T = 24
    n = len(soc_seq)
    if n < T:
        pad = T - n
        soc = np.concatenate([np.full(pad, soc_seq[0]), soc_seq])
        temp = np.concatenate([np.full(pad, temp_seq[0]), temp_seq])
        screen = np.concatenate([np.full(pad, screen_seq[0]), screen_seq])
        hot = np.concatenate([np.full(pad, hotspot_seq[0]), hotspot_seq])
        curr = np.concatenate([np.full(pad, current_ma_seq[0]), current_ma_seq])
        dt = np.concatenate([np.zeros(pad), dt_hours_seq])
        dt[pad] = 0.0
    else:
        soc, temp, screen, hot, curr = soc_seq[-T:], temp_seq[-T:], screen_seq[-T:], hotspot_seq[-T:], current_ma_seq[-T:]
        dt = dt_hours_seq[-T:].copy()
        dt[0] = 0.0

    X = np.zeros((T, 10), dtype=np.float32)
    cyc_norm = _clamp(cycles / 500.0, 0.0, 3.0)
    lim_norm = _clamp((limit_pct if limit_pct > 0 else 100.0) / 100.0, 0.5, 1.0)
    for t in range(T):
        s_val = _clamp(float(soc[t]), 0.0, 100.0)
        d_t = _clamp(float(dt[t]), 0.0, 0.5) if t > 0 else 0.0
        rate = _clamp((float(soc[t - 1]) - s_val) / d_t, 0.0, 60.0) if (t > 0 and d_t > 1e-4 and float(soc[t - 1]) > s_val) else 0.0
        tc = float(temp[t])
        tc = _clamp(tc, -10.0, 70.0) if math.isfinite(tc) else 30.0
        scr = _clamp(float(screen[t]), 0.0, 1.0) if math.isfinite(float(screen[t])) else 0.5
        hs = 1.0 if float(hot[t]) >= 0.5 else 0.0
        c_ma = float(curr[t])
        c_avail, c_disp = (1.0, _clamp(abs(c_ma) / 1000.0, 0.0, 5.0)) if math.isfinite(c_ma) else (0.0, 0.0)
        X[t] = [s_val / 100.0, rate, tc, scr, hs, c_disp, c_avail, d_t, cyc_norm, lim_norm]
    return X

def _parse_float_cell(raw: str, default: float = float("nan")) -> float:
    s = (raw or "").strip()
    if not s:
        return default
    try:
        return float(s)
    except ValueError:
        return default

def _parse_batterylens_session_csvs(session_paths: List[str]) -> Tuple[float, float, Optional[float]]:
    end_levels, total_delta_pct, eligible_pts = [], 0.0, []
    for path in session_paths:
        with open(path, "r", encoding="utf-8", newline="") as f:
            for r in csv.DictReader(f):
                s_soc = _parse_float_cell(r.get("start_percent", ""))
                e_soc = _parse_float_cell(r.get("end_percent", ""))
                cap = _parse_float_cell(r.get("capacity_mah", ""))
                end_t = int(_parse_float_cell(r.get("end_time_utc_ms", ""), -1))
                elig = (r.get("eligible", "false") or "").strip().lower() == "true"
                if math.isfinite(e_soc) and 50.0 <= e_soc <= 100.0:
                    end_levels.append(e_soc)
                if math.isfinite(s_soc) and math.isfinite(e_soc) and e_soc > s_soc:
                    total_delta_pct += (e_soc - s_soc)
                if elig and end_t > 0 and math.isfinite(cap) and cap > 200.0:
                    eligible_pts.append((end_t, cap))
    inferred_limit = _clamp(round((float(np.median(end_levels)) if end_levels else 100.0) / 5.0) * 5.0, 50.0, 100.0)
    inferred_cycles = _clamp(max(150.0, total_delta_pct / 100.0 * 4.0), 0.0, 1500.0) if end_levels else 150.0
    empirical_fade = None
    if len(eligible_pts) >= 4:
        eligible_pts.sort(key=lambda it: it[0])
        t0 = eligible_pts[0][0]
        if (eligible_pts[-1][0] - t0) / 86_400_000.0 >= 14.0:
            t_yrs = np.array([(t - t0) / (365.25 * 86_400_000.0) for t, _ in eligible_pts], dtype=np.float64)
            caps = np.array([c for _, c in eligible_pts], dtype=np.float64)
            denom = float(np.sum((t_yrs - float(np.mean(t_yrs))) ** 2))
            c_mean = float(np.mean(caps))
            if denom > 1e-9 and c_mean > 200.0:
                slope = float(np.sum((t_yrs - float(np.mean(t_yrs))) * (caps - c_mean)) / denom)
                fp = (-slope / c_mean) * 100.0
                if math.isfinite(fp) and fp > 0.0:
                    empirical_fade = _clamp(fp, 1.0, 30.0)
    return inferred_limit, inferred_cycles, empirical_fade

def load_batterylens_csvs_dir(data_dir: str, seq_len: int = 24) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    if not data_dir or not os.path.isdir(data_dir):
        return np.zeros((0, seq_len, 10), dtype=np.float32), np.zeros((0, 2), dtype=np.float32), np.zeros((0,), dtype=np.int64)
    trend_files, session_files = [], []
    for path in sorted(glob.glob(os.path.join(data_dir, "*.csv"))):
        try:
            with open(path, "r", encoding="utf-8", newline="") as f:
                fields = {c.strip() for c in (csv.DictReader(f).fieldnames or []) if c}
        except OSError:
            continue
        if {"time_utc_ms", "elapsed_ms", "level_percent"}.issubset(fields):
            trend_files.append(path)
        elif {"capacity_mah", "end_percent"}.issubset(fields):
            session_files.append(path)
    if not trend_files:
        return np.zeros((0, seq_len, 10), dtype=np.float32), np.zeros((0, 2), dtype=np.float32), np.zeros((0,), dtype=np.int64)

    lim_pct, cyc_val, emp_fade = _parse_batterylens_session_csvs(session_files)
    lim_stress = 1.0 + 0.032 * max(0.0, lim_pct - 80.0)
    xs, ys, groups = [], [], []
    for f_idx, path in enumerate(trend_files):
        rows = []
        with open(path, "r", encoding="utf-8", newline="") as f:
            for r in csv.DictReader(f):
                t_ms = int(_parse_float_cell(r.get("time_utc_ms", ""), -1))
                e_ms = int(_parse_float_cell(r.get("elapsed_ms", ""), -1))
                boot = int(_parse_float_cell(r.get("boot", "-1"), -1))
                soc = _parse_float_cell(r.get("level_percent", ""))
                plugged = (r.get("plugged", "false") or "").strip().lower() == "true"
                if t_ms <= 0 or e_ms < 0 or not math.isfinite(soc) or soc < 0 or soc > 100:
                    continue
                ma = _parse_float_cell(r.get("current_ma", ""))
                tc = _parse_float_cell(r.get("temperature_c", ""))
                s_raw = (r.get("interactive", "") or "").strip().lower()
                scr = 1.0 if s_raw == "true" else (0.0 if s_raw == "false" else 0.5)
                hot = 1.0 if (r.get("hotspot_marked", "false") or "").strip().lower() == "true" else 0.0
                rows.append((t_ms, e_ms, boot, soc, ma, tc, plugged, scr, hot))
        run, runs = [], []
        for row in rows:
            if row[6]:
                if len(run) >= 6:
                    runs.append(run)
                run = []
                continue
            if not run:
                run.append(row)
                continue
            prev = run[-1]
            dt_t, dt_e = row[0] - prev[0], row[1] - prev[1]
            if row[0] > prev[0] and prev[2] == row[2] and 0 <= dt_e <= 12 * 60_000 and abs(dt_t - dt_e) < 5_000:
                run.append(row)
            else:
                if len(run) >= 6:
                    runs.append(run)
                run = [row]
        if len(run) >= 6:
            runs.append(run)
        for r_idx, r_data in enumerate(runs):
            for end in range(4, len(r_data) - 1, 2):
                win = r_data[max(0, end - seq_len):end]
                fut = r_data[end:]
                drop_fut = win[-1][3] - fut[-1][3]
                dt_fut_h = (fut[-1][1] - win[-1][1]) / 3_600_000.0
                if dt_fut_h < 0.25 or drop_fut < 0.5:
                    continue
                est_tte = _clamp(win[-1][3] / max(0.3, drop_fut / dt_fut_h), 0.05, 72.0)
                w_len = len(win)
                s_a = np.array([x[3] for x in win], dtype=np.float32)
                t_a = np.array([x[5] for x in win], dtype=np.float32)
                sc_a = np.array([x[7] for x in win], dtype=np.float32)
                ht_a = np.array([x[8] for x in win], dtype=np.float32)
                cu_a = np.array([x[4] for x in win], dtype=np.float32)
                dt_a = np.zeros(w_len, dtype=np.float32)
                for k in range(1, w_len):
                    dt_a[k] = (win[k][1] - win[k - 1][1]) / 3_600_000.0
                fin_t = t_a[np.isfinite(t_a)]
                mean_t = float(np.mean(fin_t)) if len(fin_t) > 0 else 30.0
                peak_t = float(np.max(fin_t)) if len(fin_t) > 0 else 30.0
                therm = math.exp(0.062 * (0.6 * mean_t + 0.4 * peak_t - 25.0))
                duty = 0.25 * float(np.mean(ht_a)) + 0.20 * float(np.mean(sc_a))
                f_fade = _clamp(2.15 * therm * lim_stress * (1.0 + duty) * (1.0 + 0.22 * min(cyc_val / 500.0, 2.0)), 1.0, 30.0)
                t_fade = _clamp(0.65 * emp_fade + 0.35 * f_fade, 1.0, 30.0) if emp_fade is not None else f_fade
                xs.append(build_batterylens_matrix(s_a, t_a, sc_a, ht_a, cu_a, dt_a, cyc_val, lim_pct))
                ys.append([est_tte, t_fade])
                groups.append(10_000 + f_idx * 1_000 + r_idx)
    if not xs:
        return np.zeros((0, seq_len, 10), dtype=np.float32), np.zeros((0, 2), dtype=np.float32), np.zeros((0,), dtype=np.int64)
    return np.stack(xs), np.array(ys, dtype=np.float32), np.array(groups, dtype=np.int64)

def load_real_npz_or_csv(data_dir: str, preset: str):
    if data_dir and os.path.isdir(data_dir):
        npz_files = sorted(glob.glob(os.path.join(data_dir, "*.npz")))
        if npz_files:
            d = np.load(npz_files[0])
            if all(k in d for k in ("X_train", "y_train", "X_val", "y_val", "X_test", "y_test")):
                print("Loaded real split dataset from:", npz_files[0])
                return {"full_bundle": {k: d[k] for k in ("X_train", "y_train", "X_val", "y_val", "X_test", "y_test")}}
        if preset == "batterylens_timeseries":
            rx, ry, rg = load_batterylens_csvs_dir(data_dir)
            if len(rx) > 0:
                print(f"Loaded {len(rx)} real BatteryLens CSV sequences from: {data_dir}")
                return {"extra_csv": (rx, ry, rg)}
    return None

def generate_dataset_for_preset(preset: str, num_profiles: int, seed: int, data_dir: str = "") -> Dict[str, Any]:
    real_info = load_real_npz_or_csv(data_dir, preset)
    if real_info and "full_bundle" in real_info:
        return real_info["full_bundle"]
    extra_csv = real_info.get("extra_csv") if real_info else None

    rng = np.random.default_rng(seed)
    if preset == "batterylens_timeseries":
        all_x, all_y, groups = [], [], []
        seqs_per_profile = 18
        for pid in range(num_profiles):
            nom_cap = rng.uniform(3800.0, 5500.0)
            cycles = rng.uniform(0.0, 900.0)
            limit = float(rng.choice([80.0, 85.0, 90.0, 100.0], p=[0.22, 0.25, 0.13, 0.40]))
            ambient = rng.uniform(19.0, 35.0)
            has_cur = rng.random() > 0.14
            has_scr = rng.random() > 0.08
            idle_r = rng.uniform(1.25, 2.6)
            scr_r = rng.uniform(5.5, 16.5)
            hot_r = rng.uniform(4.0, 10.5)
            soh = _clamp(1.0 - (cycles / 1000.0) * rng.uniform(0.06, 0.14), 0.72, 1.02)
            lim_stress = 1.0 + 0.032 * max(0.0, limit - 80.0)
            bias = rng.normal(0.0, 0.28)
            for _ in range(seqs_per_profile):
                L = int(rng.choice([10, 14, 18, 22, 24], p=[0.08, 0.12, 0.15, 0.15, 0.50]))
                soc0 = rng.uniform(max(18.0, min(98.0, limit)), min(100.0, limit + 2.0))
                if rng.random() < 0.45:
                    soc0 = rng.uniform(14.0, limit)
                m1 = int(rng.choice([0, 1, 2], p=[0.42, 0.43, 0.15]))
                m2 = int(rng.choice([0, 1, 2], p=[0.38, 0.44, 0.18])) if rng.random() < 0.55 else m1
                sw = int(rng.integers(max(2, L // 3), max(3, L - 2))) if m2 != m1 else L
                soc_arr, temp_arr, scr_arr, hot_arr = np.zeros(L), np.zeros(L), np.zeros(L), np.zeros(L)
                cur_arr, dt_arr = np.full(L, np.nan), np.zeros(L)
                c_soc = float(soc0)
                c_temp = _clamp(ambient + (1.5 if m1 == 0 else (5.5 if m1 == 1 else 9.0)) + rng.normal(0.0, 1.4), 10.0, 48.0)
                for t in range(L):
                    dt_h = (rng.uniform(4.7, 5.4) / 60.0) if t > 0 else 0.0
                    dt_arr[t] = dt_h
                    md = m1 if t < sw else m2
                    s_on, h_on = (1.0 if md >= 1 else 0.0), (1.0 if md == 2 else 0.0)
                    rate = idle_r + s_on * scr_r + h_on * hot_r
                    knee = 1.25 if c_soc < 15.0 else (1.0 + 0.012 * max(0.0, 16.0 - c_temp))
                    eff_r = rate * knee / soh
                    if t > 0:
                        c_soc = max(1.0, c_soc - eff_r * dt_h * rng.uniform(0.92, 1.08))
                    tgt_t = ambient + 1.2 + 4.8 * s_on + 5.8 * h_on + 0.18 * eff_r
                    c_temp = _clamp(c_temp + 0.28 * (tgt_t - c_temp) + rng.normal(0.0, 0.25), 6.0, 52.0)
                    soc_arr[t] = float(round(c_soc)) if rng.random() > 0.15 else round(c_soc, 1)
                    temp_arr[t] = round(c_temp, 1)
                    scr_arr[t] = s_on if has_scr else 0.5
                    hot_arr[t] = h_on
                    if has_cur:
                        cur_arr[t] = -round((eff_r / 100.0) * nom_cap * soh * rng.uniform(0.95, 1.05), 1)
                e_soc = float(soc_arr[-1])
                c_scr, c_hot = (1.0 if m2 >= 1 else 0.0), (1.0 if m2 == 2 else 0.0)
                e_rate = (idle_r + c_scr * scr_r + c_hot * hot_r) / soh
                cold = 1.0 + 0.012 * max(0.0, 16.0 - float(temp_arr[-1]))
                raw_tte = (max(0.0, e_soc - 15.0) / max(0.35, e_rate) + min(e_soc, 15.0) / max(0.35, e_rate * 1.22)) / cold
                tte = _clamp(raw_tte * rng.uniform(0.96, 1.04), 0.05, 72.0)
                therm = math.exp(0.062 * (0.6 * float(np.mean(temp_arr)) + 0.4 * float(np.max(temp_arr)) - 25.0))
                duty = 0.25 * float(np.mean(hot_arr)) + 0.20 * float(np.mean(scr_arr))
                fade = _clamp(2.15 * therm * lim_stress * (1.0 + duty) * (1.0 + 0.22 * min(cycles / 500.0, 2.0)) + bias + rng.normal(0.0, 0.25), 1.0, 30.0)
                all_x.append(build_batterylens_matrix(soc_arr, temp_arr, scr_arr, hot_arr, cur_arr, dt_arr, cycles, limit))
                all_y.append([tte, fade])
                groups.append(pid)
        X, y = np.stack(all_x).astype(np.float32), np.array(all_y, dtype=np.float32)
    else:
        # Generic multi-channel pluggable template data (App 2 regression or App 3 classification)
        seq_len = int(APP_CFG["seq_len"])
        n_feat = int(APP_CFG["in_features"])
        seqs_per_profile = 12
        all_x, all_y, groups = [], [], []
        for pid in range(num_profiles):
            prof_shift = rng.normal(0.0, 0.35, size=(n_feat,))
            for _ in range(seqs_per_profile):
                t_axis = np.linspace(0.0, 1.0, seq_len, dtype=np.float32)[:, None]
                cls = int(rng.integers(0, max(2, int(APP_CFG["out_dim"]))))
                slope = np.float32(0.5 + 0.8 * cls)
                wave = np.sin(2.0 * np.pi * (cls + 1) * t_axis) * 0.45 + slope * t_axis
                seq = (wave + prof_shift[None, :] + rng.normal(0.0, 0.18, size=(seq_len, n_feat))).astype(np.float32)
                all_x.append(seq)
                if APP_CFG["task_type"] == "classification":
                    all_y.append(cls)
                else:
                    tgt0 = _clamp(3.0 + 4.5 * float(seq[-1, 0]) + 1.2 * float(np.mean(seq[:, 1])), 0.2, 48.0)
                    tgt1 = _clamp(4.0 + 2.2 * float(np.std(seq[:, 0])) + 0.8 * float(np.max(seq[:, 2])), 1.0, 25.0)
                    all_y.append([tgt0, tgt1])
                groups.append(pid)
        X = np.stack(all_x).astype(np.float32)
        y = np.array(all_y, dtype=np.int64 if APP_CFG["task_type"] == "classification" else np.float32)

    groups_arr = np.array(groups, dtype=np.int64)
    u = np.arange(num_profiles)
    rng.shuffle(u)
    tr_s, va_s = set(u[:int(0.70 * num_profiles)].tolist()), set(u[int(0.70 * num_profiles):int(0.85 * num_profiles)].tolist())
    m_tr = np.array([g in tr_s for g in groups_arr])
    m_va = np.array([g in va_s for g in groups_arr])
    m_te = ~(m_tr | m_va)
    X_tr, y_tr, X_va, y_va, X_te, y_te = X[m_tr], y[m_tr], X[m_va], y[m_va], X[m_te], y[m_te]
    if extra_csv is not None:
        rx, ry, _rg = extra_csv
        n_r_tr = max(1, int(0.8 * len(rx)))
        X_tr = np.concatenate([X_tr, rx[:n_r_tr]], axis=0)
        y_tr = np.concatenate([y_tr, ry[:n_r_tr]], axis=0)
        if len(rx) - n_r_tr >= 2:
            X_va = np.concatenate([X_va, rx[n_r_tr:]], axis=0)
            y_va = np.concatenate([y_va, ry[n_r_tr:]], axis=0)
    return {"X_train": X_tr, "y_train": y_tr, "X_val": X_va, "y_val": y_va, "X_test": X_te, "y_test": y_te}

set_global_seed(SEED)
DATASET = generate_dataset_for_preset(APP_PRESET, NUM_PROFILES, SEED, DRIVE_DATA_DIR)
SCALER = StandardSequenceScaler().fit(DATASET["X_train"])
print("Splits:", len(DATASET["X_train"]), len(DATASET["X_val"]), len(DATASET["X_test"]))
'''


CELL_4_MODELS = r'''
#@title 4. Lightweight Mobile Model Zoo (1D-CNN, Tiny GRU, Hybrid 1D-CNN+GRU)
LENS_MAGIC = b"LENS"
LENS_VERSION = 1
ARCH_IDS = {"cnn1d_gru": 1, "cnn1d": 2, "tiny_gru": 3}

class TinyCnnGruForecaster(nn.Module):
    def __init__(self, in_features=10, conv_ch=24, gru_hidden=24, fc_hidden=24, out_dim=2):
        super().__init__()
        self.conv1 = nn.Conv1d(in_features, conv_ch, kernel_size=3, padding=0)
        self.conv2 = nn.Conv1d(conv_ch, conv_ch, kernel_size=3, padding=0)
        self.gru = nn.GRU(conv_ch, gru_hidden, batch_first=True)
        self.fc1 = nn.Linear(gru_hidden + conv_ch + in_features, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        h = F.relu(self.conv1(F.pad(x.transpose(1, 2), (2, 0))))
        h = F.relu(self.conv2(F.pad(h, (2, 0))))
        pool_mean = h.mean(dim=2)
        gru_seq, _ = self.gru(h.transpose(1, 2))
        return self.fc_out(F.relu(self.fc1(torch.cat([gru_seq[:, -1, :], pool_mean, x[:, -1, :]], dim=1))))

class TinyCnn1DForecaster(nn.Module):
    def __init__(self, in_features=10, conv_ch=24, fc_hidden=24, out_dim=2):
        super().__init__()
        self.conv1 = nn.Conv1d(in_features, conv_ch, kernel_size=3, padding=0)
        self.conv2 = nn.Conv1d(conv_ch, conv_ch, kernel_size=3, padding=0)
        self.fc1 = nn.Linear(conv_ch * 2, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        h = F.relu(self.conv1(F.pad(x.transpose(1, 2), (2, 0))))
        h = F.relu(self.conv2(F.pad(h, (2, 0))))
        return self.fc_out(F.relu(self.fc1(torch.cat([h.mean(dim=2), h[:, :, -1]], dim=1))))

class TinyGruForecaster(nn.Module):
    def __init__(self, in_features=10, gru_hidden=32, fc_hidden=24, out_dim=2):
        super().__init__()
        self.gru = nn.GRU(in_features, gru_hidden, batch_first=True)
        self.fc1 = nn.Linear(gru_hidden, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        seq_out, _ = self.gru(x)
        return self.fc_out(F.relu(self.fc1(seq_out[:, -1, :])))

def build_model_from_cfg(cfg: Dict[str, Any], arch_override: Optional[str] = None) -> nn.Module:
    arch = arch_override or cfg["model_arch"]
    if arch == "cnn1d_gru":
        return TinyCnnGruForecaster(cfg["in_features"], cfg["conv_ch"], cfg["gru_hidden"], cfg["fc_hidden"], cfg["out_dim"])
    if arch == "cnn1d":
        return TinyCnn1DForecaster(cfg["in_features"], cfg["conv_ch"], cfg["fc_hidden"], cfg["out_dim"])
    if arch == "tiny_gru":
        return TinyGruForecaster(cfg["in_features"], max(cfg["gru_hidden"], 32), cfg["fc_hidden"], cfg["out_dim"])
    raise ValueError(f"Unsupported arch: {arch}")

def decode_regression_outputs(raw: np.ndarray) -> np.ndarray:
    r0 = np.clip(raw[:, 0], -5.0, 6.0)
    tte = np.clip(np.expm1(r0), 0.05, 72.0)
    r1 = raw[:, 1]
    softplus = np.log1p(np.exp(-np.abs(r1))) + np.maximum(r1, 0.0)
    fade = np.clip(softplus, 1.0, 30.0)
    return np.stack([tte, fade], axis=1).astype(np.float32)

print("Model Zoo initialized:", list(ARCH_IDS.keys()))
'''


CELL_5_TRAIN = r'''
#@title 5. AMP Training Loop, Checkpoint Resume & Architecture Ablation
def _compute_loss(raw: torch.Tensor, target: torch.Tensor, task_type: str) -> torch.Tensor:
    if task_type == "classification":
        return F.cross_entropy(raw, target.long())
    log_tte_true = torch.log1p(torch.clamp(target[:, 0], min=0.0))
    tte_pred = torch.clamp(torch.expm1(torch.clamp(raw[:, 0], -5.0, 6.0)), 0.05, 72.0)
    loss_tte = F.smooth_l1_loss(raw[:, 0], log_tte_true, beta=0.12)
    loss_hrs = F.smooth_l1_loss(tte_pred, target[:, 0], beta=0.6)
    loss_fade = F.smooth_l1_loss(F.softplus(raw[:, 1]), target[:, 1], beta=0.4)
    return 2.5 * loss_tte + 0.65 * loss_hrs + 1.0 * loss_fade

@torch.no_grad()
def predict_fp32(model: nn.Module, scaler: StandardSequenceScaler, X_raw: np.ndarray, task_type: str, device: str) -> np.ndarray:
    model.eval()
    X_n = scaler.transform(X_raw)
    outs = [model(torch.from_numpy(X_n[i:i + 512]).to(device)).detach().cpu().numpy() for i in range(0, len(X_n), 512)]
    raw_all = np.concatenate(outs, axis=0)
    return raw_all.astype(np.float32) if task_type == "classification" else decode_regression_outputs(raw_all)

def train_foundry_model(model: nn.Module, arch_name: str, cfg: Dict[str, Any]):
    dev = RUNTIME_INFO["device"]
    model = model.to(dev)
    X_tr_n = SCALER.transform(DATASET["X_train"])
    X_va_n = SCALER.transform(DATASET["X_val"])
    y_tr = torch.from_numpy(DATASET["y_train"].astype(np.int64 if cfg["task_type"] == "classification" else np.float32))
    y_va_np = DATASET["y_val"]
    loader = DataLoader(TensorDataset(torch.from_numpy(X_tr_n), y_tr), batch_size=cfg["batch_size"], shuffle=True)

    opt = torch.optim.AdamW(model.parameters(), lr=cfg["lr"], weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=max(1, cfg["epochs"]), eta_min=cfg["lr"] * 0.05)
    use_fp16 = RUNTIME_INFO["amp_enabled"] and RUNTIME_INFO["amp_dtype"] == "float16"
    use_bf16 = RUNTIME_INFO["amp_enabled"] and RUNTIME_INFO["amp_dtype"] == "bfloat16"
    g_scaler = torch.amp.GradScaler("cuda", enabled=use_fp16) if use_fp16 else None

    best_loss, best_ep, stale = float("inf"), 0, 0
    best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}
    history = []
    t0 = time.perf_counter()

    for ep in range(1, cfg["epochs"] + 1):
        model.train()
        tr_sum, tr_n = 0.0, 0
        for xb, yb in loader:
            xb, yb = xb.to(dev), yb.to(dev)
            opt.zero_grad(set_to_none=True)
            if use_fp16 or use_bf16:
                dtp = torch.bfloat16 if use_bf16 else torch.float16
                with torch.amp.autocast("cuda", dtype=dtp):
                    loss = _compute_loss(model(xb), yb, cfg["task_type"])
                if g_scaler is not None:
                    g_scaler.scale(loss).backward()
                    g_scaler.unscale_(opt)
                    torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                    g_scaler.step(opt)
                    g_scaler.update()
                else:
                    loss.backward()
                    torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                    opt.step()
            else:
                loss = _compute_loss(model(xb), yb, cfg["task_type"])
                loss.backward()
                torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                opt.step()
            tr_sum += float(loss.detach().cpu()) * len(xb)
            tr_n += len(xb)
        sched.step()

        model.eval()
        with torch.no_grad():
            va_raw = torch.cat([model(torch.from_numpy(X_va_n[i:i + 512]).to(dev)).detach().cpu() for i in range(0, len(X_va_n), 512)], dim=0)
            va_t = torch.from_numpy(y_va_np.astype(np.int64 if cfg["task_type"] == "classification" else np.float32))
            v_loss = float(_compute_loss(va_raw, va_t, cfg["task_type"]))
        history.append({"epoch": ep, "train_loss": round(tr_sum / max(1, tr_n), 5), "val_loss": round(v_loss, 5)})
        if v_loss < best_loss - 1e-5:
            best_loss, best_ep, stale = v_loss, ep, 0
            best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}
        else:
            stale += 1
        if stale >= 12:
            break

    model.load_state_dict(best_state)
    model.eval()
    return {"params": sum(p.numel() for p in model.parameters()), "best_epoch": best_ep, "time_s": round(time.perf_counter() - t0, 2), "history": history}

def compute_baseline_predictions():
    X_te = DATASET["X_test"]
    y_tr, y_te = DATASET["y_train"], DATASET["y_test"]
    if APP_CFG["task_type"] == "classification":
        counts = np.bincount(y_tr.astype(np.int64), minlength=APP_CFG["out_dim"])
        majority = int(np.argmax(counts))
        out = np.zeros((len(X_te), APP_CFG["out_dim"]), dtype=np.float32)
        out[:, majority] = 1.0
        return out
    if APP_PRESET == "batterylens_timeseries":
        fade_mean = float(np.mean(y_tr[:, 1]))
        preds = np.zeros((len(X_te), 2), dtype=np.float32)
        for i, seq in enumerate(X_te):
            total_dt = float(np.sum(seq[1:, 7]))
            drop = (float(seq[0, 0]) - float(seq[-1, 0])) * 100.0
            end_soc = float(seq[-1, 0]) * 100.0
            tte = _clamp(end_soc / max(0.3, drop / total_dt), 0.05, 72.0) if (total_dt >= 0.25 and drop >= 0.5) else _clamp(end_soc / 7.5, 0.05, 72.0)
            preds[i] = [tte, fade_mean]
        return preds
    return np.tile(np.mean(y_tr, axis=0, keepdims=True), (len(X_te), 1)).astype(np.float32)

arches = ["cnn1d", "tiny_gru", "cnn1d_gru"] if RUN_ABLATION else [APP_CFG["model_arch"]]
ABLATION_RESULTS = {}
PRIMARY_MODEL, PRIMARY_TRAIN_META, PRIMARY_FP32_TEST = None, None, None
BASELINE_TEST = compute_baseline_predictions()

for arch in arches:
    set_global_seed(SEED)
    mdl = build_model_from_cfg(APP_CFG, arch)
    meta = train_foundry_model(mdl, arch, APP_CFG)
    p_te = predict_fp32(mdl, SCALER, DATASET["X_test"], APP_CFG["task_type"], RUNTIME_INFO["device"])
    if APP_CFG["task_type"] == "classification":
        metric_summary = {"fp32_acc": round(float((np.argmax(p_te, axis=1) == DATASET["y_test"]).mean()), 4)}
    else:
        metric_summary = {
            "fp32_head0_mae": round(float(np.mean(np.abs(p_te[:, 0] - DATASET["y_test"][:, 0]))), 4),
            "fp32_head1_mae": round(float(np.mean(np.abs(p_te[:, 1] - DATASET["y_test"][:, 1]))), 4),
        }
    ABLATION_RESULTS[arch] = {"params": meta["params"], "best_epoch": meta["best_epoch"], "time_s": meta["time_s"], **metric_summary}
    print(f"[{arch}]", ABLATION_RESULTS[arch])
    if arch == APP_CFG["model_arch"]:
        PRIMARY_MODEL, PRIMARY_TRAIN_META, PRIMARY_FP32_TEST = mdl, meta, p_te
'''


CELL_6_QUANTIZE = r'''
#@title 6. INT8 Post-Training Quantization, LENS Binary Serialization & NumPy Evaluator
def quantize_tensor_int8(arr: np.ndarray) -> Tuple[np.ndarray, float]:
    f = arr.astype(np.float32)
    m = float(np.max(np.abs(f)))
    scale = (m / 127.0) if m > 1e-12 else 1.0
    return np.clip(np.round(f / scale), -127, 127).astype(np.int8), float(scale)

def _ordered_specs_for_arch(arch_id: int, sd: Dict[str, np.ndarray]):
    if arch_id == ARCH_IDS["cnn1d_gru"]:
        return [
            ("conv1", sd["conv1.weight"], sd["conv1.bias"]),
            ("conv2", sd["conv2.weight"], sd["conv2.bias"]),
            ("gru_ih", sd["gru.weight_ih_l0"], sd["gru.bias_ih_l0"]),
            ("gru_hh", sd["gru.weight_hh_l0"], sd["gru.bias_hh_l0"]),
            ("fc1", sd["fc1.weight"], sd["fc1.bias"]),
            ("fc_out", sd["fc_out.weight"], sd["fc_out.bias"]),
        ]
    if arch_id == ARCH_IDS["cnn1d"]:
        return [
            ("conv1", sd["conv1.weight"], sd["conv1.bias"]),
            ("conv2", sd["conv2.weight"], sd["conv2.bias"]),
            ("fc1", sd["fc1.weight"], sd["fc1.bias"]),
            ("fc_out", sd["fc_out.weight"], sd["fc_out.bias"]),
        ]
    if arch_id == ARCH_IDS["tiny_gru"]:
        return [
            ("gru_ih", sd["gru.weight_ih_l0"], sd["gru.bias_ih_l0"]),
            ("gru_hh", sd["gru.weight_hh_l0"], sd["gru.bias_hh_l0"]),
            ("fc1", sd["fc1.weight"], sd["fc1.bias"]),
            ("fc_out", sd["fc_out.weight"], sd["fc_out.bias"]),
        ]
    raise ValueError(f"Unsupported arch_id: {arch_id}")

def export_lens_bundle(model: nn.Module, scaler: StandardSequenceScaler, cfg: Dict[str, Any], out_dir: str):
    arch_id = ARCH_IDS[cfg["model_arch"]]
    sd = {k: v.detach().cpu().numpy() for k, v in model.state_dict().items()}
    specs = _ordered_specs_for_arch(arch_id, sd)
    actual_conv_ch = int(sd["conv1.weight"].shape[0]) if "conv1.weight" in sd else 0
    actual_gru_h = int(sd["gru.weight_hh_l0"].shape[1]) if "gru.weight_hh_l0" in sd else 0
    actual_fc_h = int(sd["fc1.weight"].shape[0])

    buf = bytearray()
    buf.extend(struct.pack(
        ">4sHHHHHHHH",
        LENS_MAGIC, LENS_VERSION, arch_id,
        cfg["seq_len"], cfg["in_features"], actual_conv_ch, actual_gru_h, actual_fc_h, cfg["out_dim"],
    ))
    buf.extend(struct.pack(f">{cfg['in_features']}f", *scaler.mean.astype(np.float32).tolist()))
    buf.extend(struct.pack(f">{cfg['in_features']}f", *scaler.std.astype(np.float32).tolist()))
    buf.extend(struct.pack(">H", len(specs)))
    tensors_meta = []
    for name, w, b in specs:
        q, sc = quantize_tensor_int8(w)
        q_flat = np.ascontiguousarray(q, dtype=np.int8).reshape(-1)
        b_flat = np.ascontiguousarray(b, dtype=np.float32).reshape(-1)
        buf.extend(struct.pack(">If", len(q_flat), sc))
        buf.extend(q_flat.tobytes())
        buf.extend(struct.pack(">I", len(b_flat)))
        buf.extend(struct.pack(f">{len(b_flat)}f", *b_flat.tolist()))
        tensors_meta.append({"name": name, "shape": list(w.shape), "scale": sc, "q": q_flat.tolist(), "bias": [float(v) for v in b_flat.tolist()]})

    slug = cfg["app_name"].lower()
    bin_path = os.path.join(out_dir, f"{slug}_forecaster.bin")
    gz_path = os.path.join(out_dir, f"{slug}_forecaster.json.gz")
    with open(bin_path, "wb") as f:
        f.write(buf)
    bundle = {
        "format": "LENS", "version": LENS_VERSION, "arch": cfg["model_arch"], "arch_id": arch_id,
        "task_type": cfg["task_type"], "seq_len": cfg["seq_len"], "in_features": cfg["in_features"],
        "conv_ch": actual_conv_ch, "gru_hidden": actual_gru_h, "fc_hidden": actual_fc_h,
        "out_dim": cfg["out_dim"], "target_names": cfg["target_names"], "scaler": scaler.to_dict(),
        "tensors": tensors_meta, "artifact_bytes": len(buf),
    }
    with gzip.open(gz_path, "wt", encoding="utf-8") as gz:
        json.dump(bundle, gz)
    if cfg.get("export_onnx"):
        try:
            onnx_path = os.path.join(out_dir, f"{slug}_forecaster.onnx")
            torch.onnx.export(model.cpu().eval(), torch.zeros(1, cfg["seq_len"], cfg["in_features"]), onnx_path)
        except Exception as exc:
            print("ONNX export skipped:", exc)
    return bundle, bin_path, gz_path

def _conv1d_causal_relu(x_tf: np.ndarray, w_oik: np.ndarray, b: np.ndarray) -> np.ndarray:
    T, _ = x_tf.shape
    C_out = w_oik.shape[0]
    out = np.zeros((T, C_out), dtype=np.float32)
    for t in range(T):
        for o in range(C_out):
            acc = np.float32(b[o])
            for k in range(3):
                ti = t + k - 2
                if ti >= 0:
                    acc = np.float32(acc + np.dot(w_oik[o, :, k], x_tf[ti]))
            out[t, o] = acc if acc > np.float32(0.0) else np.float32(0.0)
    return out

def _run_gru_seq(seq_x: np.ndarray, w_ih: np.ndarray, b_ih: np.ndarray, w_hh: np.ndarray, b_hh: np.ndarray, H: int) -> np.ndarray:
    h = np.zeros((H,), dtype=np.float32)
    for t in range(seq_x.shape[0]):
        gi = (w_ih @ seq_x[t] + b_ih).astype(np.float32)
        gh = (w_hh @ h + b_hh).astype(np.float32)
        r = (1.0 / (1.0 + np.exp(-np.clip(gi[:H] + gh[:H], -60.0, 60.0)))).astype(np.float32)
        z = (1.0 / (1.0 + np.exp(-np.clip(gi[H:2 * H] + gh[H:2 * H], -60.0, 60.0)))).astype(np.float32)
        ng = np.tanh(gi[2 * H:] + r * gh[2 * H:]).astype(np.float32)
        h = ((1.0 - z) * ng + z * h).astype(np.float32)
    return h

def run_quantized_numpy(bundle: Dict[str, Any], X_raw: np.ndarray) -> np.ndarray:
    sc = StandardSequenceScaler(np.array(bundle["scaler"]["mean"]), np.array(bundle["scaler"]["std"]), bundle["scaler"].get("clip", 8.0))
    X_n = sc.transform(X_raw)
    deq = {it["name"]: (np.array(it["q"], dtype=np.float32).reshape(it["shape"]) * np.float32(it["scale"])).astype(np.float32) for it in bundle["tensors"]}
    bias = {it["name"]: np.array(it["bias"], dtype=np.float32) for it in bundle["tensors"]}
    arch_id = int(bundle.get("arch_id", ARCH_IDS.get(bundle.get("arch", "cnn1d_gru"), 1)))
    H = int(bundle.get("gru_hidden", 0))
    raw_out = np.zeros((len(X_n), int(bundle["out_dim"])), dtype=np.float32)
    for n in range(len(X_n)):
        if arch_id == ARCH_IDS["cnn1d_gru"]:
            c1 = _conv1d_causal_relu(X_n[n], deq["conv1"], bias["conv1"])
            c2 = _conv1d_causal_relu(c1, deq["conv2"], bias["conv2"])
            h = _run_gru_seq(c2, deq["gru_ih"], bias["gru_ih"], deq["gru_hh"], bias["gru_hh"], H)
            feat = np.concatenate([h, c2.mean(axis=0).astype(np.float32), X_n[n, -1]], axis=0).astype(np.float32)
        elif arch_id == ARCH_IDS["cnn1d"]:
            c1 = _conv1d_causal_relu(X_n[n], deq["conv1"], bias["conv1"])
            c2 = _conv1d_causal_relu(c1, deq["conv2"], bias["conv2"])
            feat = np.concatenate([c2.mean(axis=0).astype(np.float32), c2[-1].astype(np.float32)], axis=0).astype(np.float32)
        elif arch_id == ARCH_IDS["tiny_gru"]:
            feat = _run_gru_seq(X_n[n], deq["gru_ih"], bias["gru_ih"], deq["gru_hh"], bias["gru_hh"], H)
        else:
            raise ValueError(f"Unsupported arch_id: {arch_id}")
        fc1 = np.maximum(deq["fc1"] @ feat + bias["fc1"], np.float32(0.0)).astype(np.float32)
        raw_out[n] = (deq["fc_out"] @ fc1 + bias["fc_out"]).astype(np.float32)
    return raw_out if bundle["task_type"] == "classification" else decode_regression_outputs(raw_out)

QUANT_BUNDLE, BIN_PATH, GZ_PATH = export_lens_bundle(PRIMARY_MODEL, SCALER, APP_CFG, OUT_DIR)
INT8_TEST = run_quantized_numpy(QUANT_BUNDLE, DATASET["X_test"])
t0 = time.perf_counter()
for _ in range(30):
    _ = run_quantized_numpy(QUANT_BUNDLE, DATASET["X_test"][:1])
LATENCY_MS = (time.perf_counter() - t0) * 1000.0 / 30.0
print(f"Exported INT8 binary ({QUANT_BUNDLE['artifact_bytes']} bytes) -> {BIN_PATH}; seq latency={LATENCY_MS:.2f} ms")
'''


CELL_7_GATES = r'''
#@title 7. Automated Accuracy, Quantization Drift, Sanity & Size Gate
def run_preset_sanity(predict_fn) -> Dict[str, Any]:
    if APP_PRESET != "batterylens_timeseries":
        p = predict_fn(DATASET["X_test"][:4])
        return {"passed": bool(np.all(np.isfinite(p))), "checks": {"finite_predictions": bool(np.all(np.isfinite(p)))}}
    def probe(soc0, drop_h, tc, scr, hot, cur_ma, cyc, lim):
        dt_h = 5.0 / 60.0
        soc = np.array([max(2.0, soc0 - drop_h * dt_h * t) for t in range(24)], dtype=np.float32)
        dt = np.full(24, dt_h, dtype=np.float32); dt[0] = 0.0
        return build_batterylens_matrix(soc, np.full(24, tc), np.full(24, scr), np.full(24, hot), np.full(24, cur_ma), dt, cyc, lim)
    probes = np.stack([
        probe(88.0, 1.8, 28.0, 0.0, 0.0, -150.0, 150.0, 85.0),
        probe(28.0, 1.8, 28.0, 0.0, 0.0, -150.0, 150.0, 85.0),
        probe(65.0, 14.5, 38.0, 1.0, 1.0, -1250.0, 150.0, 85.0),
        probe(65.0, 1.0, 26.0, 0.0, 0.0, -90.0, 150.0, 85.0),
        probe(65.0, 12.0, 42.0, 1.0, 1.0, -1100.0, 350.0, 100.0),
        probe(65.0, 1.5, 25.5, 0.0, 0.0, -130.0, 350.0, 80.0),
        probe(60.0, 6.0, 33.0, 1.0, 0.0, float("nan"), 200.0, 100.0),
    ])
    o = predict_fn(probes)
    checks = {
        "soc_monotonic": bool(o[0, 0] > o[1, 0] + 1.0),
        "load_reduces_tte": bool(o[2, 0] < o[3, 0] * 0.6),
        "thermal_and_limit_increase_fade": bool(o[4, 1] > o[5, 1] + 1.5),
        "missing_current_safe": bool(np.all(np.isfinite(o[6])) and 0.05 <= o[6, 0] <= 72.0 and 1.0 <= o[6, 1] <= 30.0),
    }
    return {"passed": all(checks.values()), "checks": checks}

y_te = DATASET["y_test"]
g_spec = APP_CFG["gates"]
gates = {}
if APP_CFG["task_type"] == "classification":
    acc_fp = float((np.argmax(PRIMARY_FP32_TEST, axis=1) == y_te).mean())
    acc_q = float((np.argmax(INT8_TEST, axis=1) == y_te).mean())
    acc_b = float((np.argmax(BASELINE_TEST, axis=1) == y_te).mean())
    drift = abs(acc_fp - acc_q)
    metrics = {"fp32_acc": round(acc_fp, 4), "int8_acc": round(acc_q, 4), "baseline_acc": round(acc_b, 4), "quant_drift": round(drift, 4)}
    gates["min_acc"] = {"passed": acc_q >= g_spec["min_acc"], "value": metrics["int8_acc"], "limit": g_spec["min_acc"]}
    gates["beats_baseline"] = {"passed": acc_q >= acc_b + g_spec["min_baseline_gain"], "value": round(acc_q - acc_b, 4), "limit": g_spec["min_baseline_gain"]}
    gates["quant_drift"] = {"passed": drift <= g_spec["max_quant_drift"], "value": metrics["quant_drift"], "limit": g_spec["max_quant_drift"]}
else:
    m0_fp, m1_fp = float(np.mean(np.abs(PRIMARY_FP32_TEST[:, 0] - y_te[:, 0]))), float(np.mean(np.abs(PRIMARY_FP32_TEST[:, 1] - y_te[:, 1])))
    m0_q, m1_q = float(np.mean(np.abs(INT8_TEST[:, 0] - y_te[:, 0]))), float(np.mean(np.abs(INT8_TEST[:, 1] - y_te[:, 1])))
    m0_b, m1_b = float(np.mean(np.abs(BASELINE_TEST[:, 0] - y_te[:, 0]))), float(np.mean(np.abs(BASELINE_TEST[:, 1] - y_te[:, 1])))
    gain0, gain1 = (m0_b - m0_q) / max(1e-6, m0_b), (m1_b - m1_q) / max(1e-6, m1_b)
    d0, d1 = abs(m0_q - m0_fp), abs(m1_q - m1_fp)
    metrics = {"int8_head0_mae": round(m0_q, 4), "int8_head1_mae": round(m1_q, 4), "baseline_head0_mae": round(m0_b, 4), "baseline_head1_mae": round(m1_b, 4), "drift_0": round(d0, 4), "drift_1": round(d1, 4)}
    gates["head0_mae"] = {"passed": m0_q <= g_spec["max_tte_mae_h"], "value": metrics["int8_head0_mae"], "limit": g_spec["max_tte_mae_h"]}
    gates["head1_mae"] = {"passed": m1_q <= g_spec["max_fade_mae_pct"], "value": metrics["int8_head1_mae"], "limit": g_spec["max_fade_mae_pct"]}
    gates["head0_beats_baseline"] = {"passed": gain0 >= g_spec["min_tte_gain"], "value": round(gain0, 4), "limit": g_spec["min_tte_gain"]}
    gates["head1_beats_baseline"] = {"passed": gain1 >= g_spec["min_fade_gain"], "value": round(gain1, 4), "limit": g_spec["min_fade_gain"]}
    gates["quant_drift_0"] = {"passed": d0 <= g_spec["max_quant_drift"], "value": metrics["drift_0"], "limit": g_spec["max_quant_drift"]}
    gates["quant_drift_1"] = {"passed": d1 <= g_spec["max_quant_drift"], "value": metrics["drift_1"], "limit": g_spec["max_quant_drift"]}

size_kb = round(QUANT_BUNDLE["artifact_bytes"] / 1024.0, 2)
gates["artifact_size_kb"] = {"passed": size_kb <= g_spec["max_artifact_kb"], "value": size_kb, "limit": g_spec["max_artifact_kb"]}
gates["latency_ms"] = {"passed": LATENCY_MS <= g_spec["max_latency_ms"], "value": round(LATENCY_MS, 3), "limit": g_spec["max_latency_ms"]}
sanity = run_preset_sanity(lambda arr: run_quantized_numpy(QUANT_BUNDLE, arr))
gates["sanity"] = {"passed": sanity["passed"], "checks": sanity["checks"]}

FOUNDRY_REPORT = {
    "preset": APP_PRESET,
    "app": APP_CFG["app_name"],
    "runtime": RUNTIME_INFO,
    "ablation": ABLATION_RESULTS,
    "artifact_bytes": QUANT_BUNDLE["artifact_bytes"],
    "metrics": metrics,
    "gates": gates,
    "overall_passed": all(g["passed"] for g in gates.values()),
}
with open(os.path.join(OUT_DIR, "foundry_report.json"), "w", encoding="utf-8") as f:
    json.dump(FOUNDRY_REPORT, f, indent=2)

golden_vectors = [
    {"input": [[round(float(v), 5) for v in r] for r in DATASET["X_test"][i]], "fp32": [round(float(v), 6) for v in PRIMARY_FP32_TEST[i].tolist()], "int8": [round(float(v), 6) for v in INT8_TEST[i].tolist()]}
    for i in range(min(20, len(DATASET["X_test"])))
]
with open(os.path.join(OUT_DIR, "golden_vectors.json"), "w", encoding="utf-8") as f:
    json.dump({"arch": APP_CFG["model_arch"], "vectors": golden_vectors}, f, indent=2)

print("=== LENS FOUNDRY VERDICT ===")
print(json.dumps(FOUNDRY_REPORT, indent=2))
'''


CELL_8_CLEANUP = r'''
#@title 8. Flush Artifacts & Auto-Release Colab GPU Runtime
try:
    elapsed_min = (time.time() - START_WALL_TIME) / 60.0
    print(f"Completed {APP_CFG['app_name']} Foundry run in {elapsed_min:.2f} min | gate passed={FOUNDRY_REPORT['overall_passed']}")
    print("Artifacts written:", BIN_PATH, GZ_PATH)
    sys.stdout.flush()
    gc.collect()
    if torch.cuda.is_available():
        torch.cuda.empty_cache()
finally:
    if AUTO_UNASSIGN_RUNTIME:
        time.sleep(2)
        try:
            from google.colab import runtime
            print("Releasing Colab runtime cleanly to save compute credits...")
            sys.stdout.flush()
            runtime.unassign()
        except Exception:
            pass
'''


def build_all_notebooks() -> Dict[str, str]:
    os.makedirs(NOTEBOOKS_DIR, exist_ok=True)
    base_cells = [
        _md_cell("lens-base-intro", [
            "# Lens Foundry Base — Reusable Time-Series & Mobile Neural Pipeline",
            "",
            "**Shared Template for BatteryLens + Remaining 2 Lens Apps (Zero Setup Credit Waste):**",
            "- **How to plug in another Lens app**: Change only **Cell 2 (`APP_PRESET` / `APP_CFG` / `DRIVE_DATA_DIR`)** and run all cells.",
            "- **Hardware-adaptive**: Uses preinstalled Colab libraries (`torch`, `numpy`, `scikit-learn`) with auto AMP (`fp16` on T4, `bf16` on L4/A100, CPU fallback).",
            "- **Zero-bloat deployment**: Exports symmetric INT8 weights into compact `LENS` v1 binary (`~8 KB`, pure-Java Android inference without `.tflite` / JNI dependencies) + inspectable `.json.gz` + optional `.onnx`.",
            "- **Safety**: Automated accuracy, baseline-improvement, INT8 quantization drift, physical sanity, and artifact size gates + automatic `google.colab.runtime.unassign()` in `finally:`.",
        ]),
        _code_cell("lens-base-1-setup", CELL_1_SETUP),
        _code_cell("lens-base-2-config", _make_cell_2_config("batterylens_timeseries", 50, 1200, True)),
        _code_cell("lens-base-3-data", CELL_3_DATA),
        _code_cell("lens-base-4-models", CELL_4_MODELS),
        _code_cell("lens-base-5-train", CELL_5_TRAIN),
        _code_cell("lens-base-6-quantize", CELL_6_QUANTIZE),
        _code_cell("lens-base-7-gates", CELL_7_GATES),
        _code_cell("lens-base-8-cleanup", CELL_8_CLEANUP),
    ]
    base_path = os.path.join(NOTEBOOKS_DIR, "Lens_Foundry_Base.ipynb")
    with open(base_path, "w", encoding="utf-8") as f:
        json.dump(_notebook_doc("Lens_Foundry_Base", base_cells), f, indent=1, ensure_ascii=False)

    bl_cells = [
        _md_cell("bl-intro", [
            "# BatteryLens Foundry — Discharge Runtime & Degradation Forecaster",
            "",
            "Instantiated directly from **`Lens_Foundry_Base.ipynb`** for **BatteryLens** (`v3.4+`):",
            "- Sequence `(24, 10)`: trailing ~2h of 5-min battery level, drain rate, temperature, screen-on, hotspot, signed current magnitude, sensor availability, step duration, cycles, and protection limit.",
            "- Dual targets: **Time-to-Empty (`tte_hours`)** & **Annualized Capacity Degradation (`annual_fade_pct`)**.",
            "- Upload optional `BatteryLens-live-readings.csv` (+ `BatteryLens-sessions.csv`) or NPZ bundles to `/content/drive/MyDrive/BatteryLens_Foundry/data/` or run self-contained synthetic + real blended sweeps.",
        ]),
        _code_cell("bl-1-setup", CELL_1_SETUP),
        _code_cell("bl-2-config", _make_cell_2_config("batterylens_timeseries", 50, 1200, True).replace('DRIVE_DATA_DIR = ""', 'DRIVE_DATA_DIR = "/content/drive/MyDrive/BatteryLens_Foundry/data"')),
        _code_cell("bl-3-data", CELL_3_DATA),
        _code_cell("bl-4-models", CELL_4_MODELS),
        _code_cell("bl-5-train", CELL_5_TRAIN),
        _code_cell("bl-6-quantize", CELL_6_QUANTIZE),
        _code_cell("bl-7-gates", CELL_7_GATES),
        _code_cell("bl-8-cleanup", CELL_8_CLEANUP),
    ]
    bl_path = os.path.join(NOTEBOOKS_DIR, "BatteryLens_Foundry.ipynb")
    with open(bl_path, "w", encoding="utf-8") as f:
        json.dump(_notebook_doc("BatteryLens_Foundry", bl_cells), f, indent=1, ensure_ascii=False)

    return {"base": base_path, "batterylens": bl_path}


def _strip_colab_magics(src: str) -> str:
    return "\n".join(line for line in src.splitlines() if not line.strip().startswith("!") and not line.strip().startswith("%"))


def verify_notebooks(paths: Dict[str, str]) -> None:
    for label, path in paths.items():
        with open(path, "r", encoding="utf-8") as f:
            nb = json.load(f)
        assert nb["nbformat"] == 4 and len(nb["cells"]) == 9, f"Unexpected format in {label}"
        for idx, cell in enumerate(nb["cells"]):
            if cell["cell_type"] == "code":
                ast.parse(_strip_colab_magics("".join(cell["source"])))
        print(f"AST check OK: {label} ({path})")

    # Smoke-execute extracted code cells from Lens_Foundry_Base.ipynb across presets & Model Zoo architectures,
    # plus verify real BatteryLens-live-readings.csv + BatteryLens-sessions.csv ingestion and binary roundtrips.
    with open(paths["base"], "r", encoding="utf-8") as f:
        base_nb = json.load(f)
    raw_sources = [_strip_colab_magics("".join(c["source"])) for c in base_nb["cells"] if c["cell_type"] == "code"]

    import sys
    if FOUNDRY_DIR not in sys.path:
        sys.path.insert(0, FOUNDRY_DIR)
    import batterylens_data as _bld
    import lens_foundry_core as _lfc
    import numpy as _np

    with tempfile.TemporaryDirectory(prefix="lens_foundry_smoke_") as tmpdir:
        # 1. Verify BatteryLens-live-readings.csv + BatteryLens-sessions.csv ingestion
        csv_dir = os.path.join(tmpdir, "real_csv")
        os.makedirs(csv_dir, exist_ok=True)
        with open(os.path.join(csv_dir, "BatteryLens-sessions.csv"), "w", encoding="utf-8", newline="") as sf:
            sf.write("start_time_utc_ms,end_time_utc_ms,start_percent,end_percent,capacity_mah,eligible,observations,min_temp_c,max_temp_c,source,reason,endpoint_capacity_mah,fit_spread,fit_pairs,load_reversals,paused_ms,charge_duration_ms,plug_type,hotspot_marked,start_voltage_mv,end_voltage_mv\n")
            base_st = 1700000000000
            for idx in range(5):
                t_e = base_st + idx * 10 * 86400000
                sf.write(f"{t_e - 3600000},{t_e},20,85,{4500 - idx * 8},true,12,27.0,33.5,auto,ok,4490,0.02,3,0,0,3600000,1,false,3700,4250\n")
        with open(os.path.join(csv_dir, "BatteryLens-live-readings.csv"), "w", encoding="utf-8", newline="") as tf:
            tf.write("time_utc_ms,elapsed_ms,boot,level_percent,current_ma,temperature_c,plugged,interactive,hotspot_marked\n")
            for k in range(18):
                t_ms = 1705000000000 + k * 300000
                e_ms = 100000 + k * 300000
                soc = 85.0 - 0.65 * k
                tf.write(f"{t_ms},{e_ms},1,{soc:.1f},-520.0,32.5,false,true,false\n")
        rx, ry, rg = _bld.load_batterylens_csvs(csv_dir)
        assert len(rx) >= 2 and rx.shape[1:] == (24, 10) and ry.shape[1] == 2, f"Unexpected CSV shape: {rx.shape}, {ry.shape}"
        assert abs(float(rx[0, 0, 9]) - 0.85) < 1e-4, f"Expected inferred 85% limit in CSV features, got {rx[0, 0, 9]}"
        print(f"Real CSV ingestion OK: {len(rx)} sequences parsed from BatteryLens-live-readings.csv + sessions")

        # 2. Verify all 3 Model Zoo architectures roundtrip through LENS binary serializer & NumPy evaluator
        for arch_name in ("cnn1d_gru", "cnn1d", "tiny_gru"):
            cfg = _lfc.FoundryConfig(model_arch=arch_name, epochs=1)
            mdl = _lfc.build_model(cfg)
            sc = _lfc.StandardSequenceScaler().fit(rx)
            bpath = os.path.join(tmpdir, f"{arch_name}.bin")
            gpath = os.path.join(tmpdir, f"{arch_name}.json.gz")
            bundle = _lfc.quantize_cnn_gru_int8(mdl, sc, cfg, bpath, gpath)
            loaded = _lfc.load_lens_binary(bpath)
            p_b = _lfc.run_quantized_numpy(bundle, rx)
            p_l = _lfc.run_quantized_numpy(loaded, rx)
            assert _np.allclose(p_b, p_l, atol=1e-5), f"Binary reload mismatch for {arch_name}"
        print("Multi-arch INT8 binary roundtrip OK: cnn1d_gru, cnn1d, tiny_gru")

        # 3. Smoke-execute Lens_Foundry_Base.ipynb end-to-end across presets & architectures
        for preset, arch in (
            ("batterylens_timeseries", "cnn1d_gru"),
            ("lens_app2_timeseries", "tiny_gru"),
            ("lens_app3_classifier", "cnn1d"),
        ):
            ns: Dict[str, Any] = {"__name__": "__main__"}
            for i, code in enumerate(raw_sources):
                patched = code
                if i == 0:
                    patched = re.sub(r"MOUNT_GOOGLE_DRIVE\s*=\s*True", "MOUNT_GOOGLE_DRIVE = False", patched)
                    patched = re.sub(r"AUTO_UNASSIGN_RUNTIME\s*=\s*True", "AUTO_UNASSIGN_RUNTIME = False", patched)
                    root_val = os.path.join(tmpdir, f"{preset}_{arch}").replace("\\", "/")
                    patched = re.sub(r'WORK_ROOT_NAME\s*=\s*"[^"]+"', lambda _m, rv=root_val: f'WORK_ROOT_NAME = "{rv}"', patched)
                elif i == 1:
                    patched = re.sub(r'APP_PRESET\s*=\s*"[^"]+"', f'APP_PRESET = "{preset}"', patched)
                    patched = re.sub(r'MODEL_ARCH\s*=\s*"[^"]+"', f'MODEL_ARCH = "{arch}"', patched)
                    patched = re.sub(r"EPOCHS\s*=\s*\d+", "EPOCHS = 2", patched)
                    patched = re.sub(r"NUM_PROFILES\s*=\s*\d+", "NUM_PROFILES = 80", patched)
                    patched = re.sub(r"RUN_ABLATION\s*=\s*True", "RUN_ABLATION = False", patched)
                    if preset == "batterylens_timeseries":
                        cd = csv_dir.replace("\\", "/")
                        patched = re.sub(r'DRIVE_DATA_DIR\s*=\s*"[^"]*"', lambda _m, d=cd: f'DRIVE_DATA_DIR = "{d}"', patched, count=1)
                exec(compile(patched, f"Lens_Foundry_Base_cell_{i}", "exec"), ns)
            rep = ns["FOUNDRY_REPORT"]
            assert rep["artifact_bytes"] > 1000, f"Artifact missing for {preset}/{arch}"
            print(f"Smoke execution OK [{preset}/{arch}]: bytes={rep['artifact_bytes']}, metrics={rep['metrics']}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify", action="store_true", help="Run AST parse and multi-preset execution smoke test")
    args = parser.parse_args()
    paths = build_all_notebooks()
    print("Built notebooks:", paths)
    if args.verify:
        verify_notebooks(paths)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
