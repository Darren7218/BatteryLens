"""Train, ablate, quantize, and gate the BatteryLens 1D-CNN + Tiny GRU forecaster."""

from __future__ import annotations

import json
import os
import sys
import time
from typing import Any, Dict, List

import numpy as np

FOUNDRY_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(FOUNDRY_DIR)
if FOUNDRY_DIR not in sys.path:
    sys.path.insert(0, FOUNDRY_DIR)

from batterylens_data import (
    FEATURE_NAMES,
    batterylens_sanity_checks,
    compute_analytical_baseline,
    generate_synthetic_battery_dataset,
)
from lens_foundry_core import (
    FoundryConfig,
    StandardSequenceScaler,
    build_model,
    evaluate_gates,
    load_lens_binary,
    predict_fp32,
    quantize_cnn_gru_int8,
    run_quantized_numpy,
    set_global_seed,
    train_model,
)


def run_training(
    data_dir: str,
    out_bin_path: str,
    out_artifacts_dir: str,
    epochs: int = 50,
    num_profiles: int = 1200,
    skip_ablation: bool = False,
    seed: int = 42,
) -> Dict[str, Any]:
    os.makedirs(out_artifacts_dir, exist_ok=True)
    os.makedirs(os.path.dirname(out_bin_path), exist_ok=True)

    set_global_seed(seed)
    ds = generate_synthetic_battery_dataset(
        num_profiles=num_profiles,
        seqs_per_profile=18,
        seed=seed,
        extra_real_dir=data_dir,
    )
    X_train, y_train = ds["X_train"], ds["y_train"]
    X_val, y_val = ds["X_val"], ds["y_val"]
    X_test, y_test = ds["X_test"], ds["y_test"]

    scaler = StandardSequenceScaler().fit(X_train)
    train_fade_mean = float(np.mean(y_train[:, 1]))
    baseline_test = compute_analytical_baseline(X_test, train_fade_mean)

    print(
        f"Dataset splits -> train={len(X_train)}, val={len(X_val)}, test={len(X_test)} "
        f"(real CSV sequences={ds['real_sequences_loaded']})"
    )

    ablation_arches = ["cnn1d_gru"] if skip_ablation else ["cnn1d", "tiny_gru", "cnn1d_gru"]
    ablation_results: Dict[str, Any] = {}
    primary_model = None
    primary_cfg = None
    primary_fp32_test = None

    for arch in ablation_arches:
        set_global_seed(seed)
        cfg = FoundryConfig(
            app_name="BatteryLens",
            task_type="regression_multitask",
            model_arch=arch,
            seq_len=24,
            in_features=10,
            conv_ch=24,
            gru_hidden=24,
            fc_hidden=24,
            out_dim=2,
            epochs=epochs,
            batch_size=128,
            lr=2.5e-3,
            weight_decay=1e-4,
            patience=12,
            seed=seed,
        )
        model = build_model(cfg)
        train_info = train_model(model, X_train, y_train, X_val, y_val, scaler, cfg)
        dev = train_info["runtime"]["device"]
        pred_test = predict_fp32(model, scaler, X_test, cfg, device=dev)
        tte_mae = float(np.mean(np.abs(pred_test[:, 0] - y_test[:, 0])))
        fade_mae = float(np.mean(np.abs(pred_test[:, 1] - y_test[:, 1])))
        ablation_results[arch] = {
            "params": train_info["params"],
            "best_epoch": train_info["best_epoch"],
            "train_seconds": train_info["train_seconds"],
            "fp32_test_tte_mae_h": round(tte_mae, 4),
            "fp32_test_fade_mae_pct": round(fade_mae, 4),
            "history": train_info["history"],
        }
        print(
            f"[{arch}] params={train_info['params']} best_epoch={train_info['best_epoch']} "
            f"time={train_info['train_seconds']}s | TTE MAE={tte_mae:.4f}h | Fade MAE={fade_mae:.4f}%/yr"
        )
        if arch == "cnn1d_gru":
            primary_model = model
            primary_cfg = cfg
            primary_fp32_test = pred_test

    assert primary_model is not None and primary_cfg is not None and primary_fp32_test is not None

    json_gz_path = os.path.join(out_artifacts_dir, "batterylens_forecaster.json.gz")
    quantize_cnn_gru_int8(primary_model, scaler, primary_cfg, bin_path=out_bin_path, json_gz_path=json_gz_path)

    # Round-trip reload directly from raw .bin to prove zero discrepancy on serialized bytes.
    reloaded_bundle = load_lens_binary(out_bin_path)
    int8_test = run_quantized_numpy(reloaded_bundle, X_test, task_type="regression_multitask")

    # Single-sequence CPU latency benchmark (excluding setup).
    one_seq = X_test[:1]
    t0 = time.perf_counter()
    iters = 40
    for _ in range(iters):
        _ = run_quantized_numpy(reloaded_bundle, one_seq, task_type="regression_multitask")
    latency_ms = (time.perf_counter() - t0) * 1000.0 / iters

    gate_spec = {
        "max_tte_mae_h": 1.25,
        "max_fade_mae_pct": 1.25,
        "min_tte_gain": 0.20,
        "min_fade_gain": 0.40,
        "max_quant_drift": 0.15,
        "max_artifact_kb": 32.0,
        "max_latency_ms": 25.0,
    }
    verdict = evaluate_gates(
        y_true=y_test,
        pred_fp32=primary_fp32_test,
        pred_int8=int8_test,
        baseline_pred=baseline_test,
        sanity_fn=batterylens_sanity_checks,
        predict_int8_fn=lambda arr: run_quantized_numpy(reloaded_bundle, arr, task_type="regression_multitask"),
        artifact_bytes=reloaded_bundle["artifact_bytes"],
        latency_ms=latency_ms,
        gate_spec=gate_spec,
        task_type="regression_multitask",
    )

    # Pick 20 diverse holdout sequences (including missing current, hot >=38C, low SoC <20%, long idle).
    picked: List[int] = []
    conds = [
        np.where(X_test[:, -1, 6] < 0.5)[0],                                   # missing current sensor
        np.where(np.max(X_test[:, :, 2], axis=1) >= 38.0)[0],                  # hot thermal
        np.where(X_test[:, -1, 0] <= 0.22)[0],                                 # low SoC
        np.where((X_test[:, -1, 3] == 0.0) & (X_test[:, -1, 0] >= 0.70))[0],   # high SoC idle
        np.where(X_test[:, -1, 4] >= 0.5)[0],                                  # hotspot active
    ]
    for idxs in conds:
        for ix in idxs[:3]:
            if int(ix) not in picked:
                picked.append(int(ix))
    for ix in range(0, len(X_test), max(1, len(X_test) // 25)):
        if len(picked) >= 20:
            break
        if int(ix) not in picked:
            picked.append(int(ix))

    golden = {
        "model_version": reloaded_bundle["version"],
        "arch": "cnn1d_gru",
        "feature_names": list(FEATURE_NAMES),
        "vectors": [
            {
                "index": idx,
                "input": [[round(float(v), 5) for v in step] for step in X_test[idx]],
                "fp32_pred": [round(float(v), 6) for v in primary_fp32_test[idx]],
                "int8_pred": [round(float(v), 6) for v in int8_test[idx]],
                "target": [round(float(v), 4) for v in y_test[idx]],
            }
            for idx in picked[:20]
        ],
    }
    golden_path = os.path.join(out_artifacts_dir, "golden_vectors.json")
    with open(golden_path, "w", encoding="utf-8") as f:
        json.dump(golden, f, indent=2)

    report = {
        "app": "BatteryLens",
        "primary_arch": "cnn1d_gru",
        "feature_names": list(FEATURE_NAMES),
        "dataset": {
            "train_sequences": int(len(X_train)),
            "val_sequences": int(len(X_val)),
            "test_sequences": int(len(X_test)),
            "real_csv_sequences": ds["real_sequences_loaded"],
            "split_strategy": "group_by_device_profile_zero_leakage",
        },
        "ablation": {
            "analytical_baseline": {
                "tte_mae_h": round(float(np.mean(np.abs(baseline_test[:, 0] - y_test[:, 0]))), 4),
                "fade_mae_pct": round(float(np.mean(np.abs(baseline_test[:, 1] - y_test[:, 1]))), 4),
            },
            **{k: {sk: sv for sk, sv in v.items() if sk != "history"} for k, v in ablation_results.items()},
        },
        "quantization": {
            "format": "LENS-v1-INT8",
            "bin_path": os.path.relpath(out_bin_path, REPO_ROOT).replace("\\", "/"),
            "json_gz_path": os.path.relpath(json_gz_path, REPO_ROOT).replace("\\", "/"),
            "artifact_bytes": reloaded_bundle["artifact_bytes"],
            "tensor_scales": {t["name"]: round(float(t["scale"]), 6) for t in reloaded_bundle["tensors"]},
        },
        "gate_verdict": verdict,
        "primary_epoch_history": ablation_results["cnn1d_gru"]["history"],
    }
    report_path = os.path.join(out_artifacts_dir, "batterylens_foundry_report.json")
    with open(report_path, "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2)

    print("\n=== BATTERYLENS FOUNDRY VERDICT ===")
    print(json.dumps({
        "overall_passed": verdict["overall_passed"],
        "artifact_bytes": verdict["artifact_bytes"],
        "metrics": verdict["metrics"],
        "gates": verdict["gates"],
    }, indent=2))
    return verdict


def main() -> int:
    artifacts_dir = os.path.join(FOUNDRY_DIR, "artifacts")
    raw_dir = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw")
    data_dir = os.path.join(FOUNDRY_DIR, "data")
    bin_path = os.path.join(raw_dir, "batterylens_forecaster.bin")
    verdict = run_training(data_dir=data_dir, out_bin_path=bin_path, out_artifacts_dir=artifacts_dir)
    return 0 if verdict["overall_passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
