"""Lockstep retraining helper using exported BatteryLens CSVs (live readings + optional sessions)."""

from __future__ import annotations

import argparse
import os
import shutil
import sys
import tempfile

import numpy as np

FOUNDRY_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(FOUNDRY_DIR)
if FOUNDRY_DIR not in sys.path:
    sys.path.insert(0, FOUNDRY_DIR)

from batterylens_data import load_batterylens_csvs
from train_batterylens import run_training


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Retrain BatteryLens forecaster on exported CSVs and update .bin + golden_vectors.json in lockstep."
    )
    parser.add_argument("--data-dir", required=True, help="Directory with BatteryLens-live-readings.csv (+ optional sessions CSV)")
    parser.add_argument("--dry-run", action="store_true", help="Inspect CSV sequences only without retraining or modifying repo files")
    parser.add_argument("--skip-ablation", action="store_true", help="Train only cnn1d_gru for faster turnaround")
    parser.add_argument("--epochs", type=int, default=50)
    parser.add_argument("--profiles", type=int, default=1200)
    args = parser.parse_args()

    real_X, real_y, real_groups = load_batterylens_csvs(args.data_dir)
    if len(real_X) == 0:
        print(f"No usable unplugged sequences found in {args.data_dir}", file=sys.stderr)
        return 2

    limit_pct = float(np.mean(real_X[:, -1, 9]) * 100.0)
    print(
        f"Parsed {len(real_X)} real sequences across {len(np.unique(real_groups))} run(s) "
        f"| inferred limit={limit_pct:.0f}% | mean TTE={np.mean(real_y[:, 0]):.2f}h "
        f"| mean fade={np.mean(real_y[:, 1]):.2f}%/yr"
    )
    if args.dry_run:
        return 0

    with tempfile.TemporaryDirectory(prefix="bl_retrain_") as stage_dir:
        staged_bin = os.path.join(stage_dir, "batterylens_forecaster.bin")
        staged_art = os.path.join(stage_dir, "artifacts")
        verdict = run_training(
            data_dir=args.data_dir,
            out_bin_path=staged_bin,
            out_artifacts_dir=staged_art,
            epochs=args.epochs,
            num_profiles=args.profiles,
            skip_ablation=args.skip_ablation,
        )
        if not verdict.get("overall_passed"):
            print("Accuracy/drift/size gates failed; repo model and golden vectors left unchanged.", file=sys.stderr)
            return 1

        dest_bin = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw", "batterylens_forecaster.bin")
        dest_art = os.path.join(FOUNDRY_DIR, "artifacts")
        os.makedirs(os.path.dirname(dest_bin), exist_ok=True)
        os.makedirs(dest_art, exist_ok=True)

        shutil.copyfile(staged_bin, dest_bin)
        for name in ("golden_vectors.json", "batterylens_forecaster.json.gz", "batterylens_foundry_report.json"):
            shutil.copyfile(os.path.join(staged_art, name), os.path.join(dest_art, name))

        print("Updated model + golden vectors in lockstep:", dest_bin)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
