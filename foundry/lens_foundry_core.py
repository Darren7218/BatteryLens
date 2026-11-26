"""Reusable time-series & lightweight mobile model foundry core for Lens apps."""

from __future__ import annotations

import dataclasses
import gzip
import json
import math
import os
import struct
import time
from typing import Any, Callable, Dict, List, Optional, Tuple

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader, TensorDataset

LENS_MAGIC = b"LENS"
LENS_VERSION = 1
ARCH_IDS = {"cnn1d_gru": 1, "cnn1d": 2, "tiny_gru": 3}


@dataclasses.dataclass
class FoundryConfig:
    app_name: str = "BatteryLens"
    task_type: str = "regression_multitask"  # "regression_multitask" | "classification"
    model_arch: str = "cnn1d_gru"            # "cnn1d_gru" | "cnn1d" | "tiny_gru"
    seq_len: int = 24
    in_features: int = 10
    conv_ch: int = 24
    gru_hidden: int = 24
    fc_hidden: int = 24
    out_dim: int = 2
    epochs: int = 28
    batch_size: int = 256
    lr: float = 2.5e-3
    weight_decay: float = 1e-4
    patience: int = 6
    seed: int = 42
    max_artifact_kb: float = 32.0
    max_quant_drift: float = 0.15
    target_names: Tuple[str, ...] = ("tte_hours", "annual_fade_pct")
    export_onnx: bool = False


def set_global_seed(seed: int) -> None:
    np.random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)


def detect_runtime() -> Dict[str, Any]:
    """Detect GPU/CPU capability and pick safe AMP precision (avoids fp16/bf16 mismatches)."""
    has_cuda = torch.cuda.is_available()
    info: Dict[str, Any] = {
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
        amp_dtype = "bfloat16" if cap >= (8, 0) else "float16"
        info.update({
            "gpu_name": props.name,
            "compute_cap": f"sm_{props.major}{props.minor}",
            "vram_gb": round(props.total_memory / (1024 ** 3), 2),
            "amp_enabled": True,
            "amp_dtype": amp_dtype,
        })
    return info


class StandardSequenceScaler:
    """Feature-wise standardization fit strictly on training sequences."""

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
        if self.mean is None or self.std is None:
            raise RuntimeError("Scaler must be fit before transform().")
        norm = (X.astype(np.float32) - self.mean[None, None, :]) / self.std[None, None, :]
        return np.clip(norm, -self.clip, self.clip).astype(np.float32)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "mean": [float(v) for v in self.mean],
            "std": [float(v) for v in self.std],
            "clip": self.clip,
        }

    @classmethod
    def from_dict(cls, d: Dict[str, Any]) -> "StandardSequenceScaler":
        return cls(np.array(d["mean"], dtype=np.float32), np.array(d["std"], dtype=np.float32), d.get("clip", 8.0))


class TinyCnnGruForecaster(nn.Module):
    """Primary lightweight 1D-CNN + GRU architecture (~7.3k params, ~8.6 KB INT8)."""

    def __init__(self, in_features: int = 10, conv_ch: int = 24, gru_hidden: int = 24,
                 fc_hidden: int = 24, out_dim: int = 2):
        super().__init__()
        self.conv1 = nn.Conv1d(in_features, conv_ch, kernel_size=3, padding=0)
        self.conv2 = nn.Conv1d(conv_ch, conv_ch, kernel_size=3, padding=0)
        self.gru = nn.GRU(conv_ch, gru_hidden, batch_first=True)
        self.fc1 = nn.Linear(gru_hidden + conv_ch + in_features, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        # Causal left-padded Conv1d prevents artificial zero-padding distortion at t = T-1.
        h = F.relu(self.conv1(F.pad(x.transpose(1, 2), (2, 0))))
        h = F.relu(self.conv2(F.pad(h, (2, 0))))
        pool_mean = h.mean(dim=2)
        gru_seq, _ = self.gru(h.transpose(1, 2))
        feat = torch.cat([gru_seq[:, -1, :], pool_mean, x[:, -1, :]], dim=1)
        return self.fc_out(F.relu(self.fc1(feat)))


class TinyCnn1DForecaster(nn.Module):
    """Ablation model 1: pure causal temporal 1D-CNN without recurrence."""

    def __init__(self, in_features: int = 10, conv_ch: int = 24, fc_hidden: int = 24, out_dim: int = 2):
        super().__init__()
        self.conv1 = nn.Conv1d(in_features, conv_ch, kernel_size=3, padding=0)
        self.conv2 = nn.Conv1d(conv_ch, conv_ch, kernel_size=3, padding=0)
        self.fc1 = nn.Linear(conv_ch * 2, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        h = F.relu(self.conv1(F.pad(x.transpose(1, 2), (2, 0))))
        h = F.relu(self.conv2(F.pad(h, (2, 0))))
        feat = torch.cat([h.mean(dim=2), h[:, :, -1]], dim=1)
        return self.fc_out(F.relu(self.fc1(feat)))


class TinyGruForecaster(nn.Module):
    """Ablation model 2: pure tiny GRU without 1D-CNN front-end."""

    def __init__(self, in_features: int = 10, gru_hidden: int = 32, fc_hidden: int = 24, out_dim: int = 2):
        super().__init__()
        self.gru = nn.GRU(in_features, gru_hidden, batch_first=True)
        self.fc1 = nn.Linear(gru_hidden, fc_hidden)
        self.fc_out = nn.Linear(fc_hidden, out_dim)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        seq_out, _ = self.gru(x)
        return self.fc_out(F.relu(self.fc1(seq_out[:, -1, :])))


def build_model(cfg: FoundryConfig) -> nn.Module:
    if cfg.model_arch == "cnn1d_gru":
        return TinyCnnGruForecaster(cfg.in_features, cfg.conv_ch, cfg.gru_hidden, cfg.fc_hidden, cfg.out_dim)
    if cfg.model_arch == "cnn1d":
        return TinyCnn1DForecaster(cfg.in_features, cfg.conv_ch, cfg.fc_hidden, cfg.out_dim)
    if cfg.model_arch == "tiny_gru":
        hidden = max(cfg.gru_hidden, 32)
        return TinyGruForecaster(cfg.in_features, hidden, cfg.fc_hidden, cfg.out_dim)
    raise ValueError(f"Unsupported model_arch: {cfg.model_arch}")


def count_parameters(model: nn.Module) -> int:
    return sum(p.numel() for p in model.parameters() if p.requires_grad)


def decode_regression_outputs(raw: np.ndarray) -> np.ndarray:
    """Decode raw network logits -> [tte_hours, annual_fade_pct]."""
    r0 = np.clip(raw[:, 0], -5.0, 6.0)
    tte = np.clip(np.expm1(r0), 0.05, 72.0)
    r1 = raw[:, 1]
    softplus = np.log1p(np.exp(-np.abs(r1))) + np.maximum(r1, 0.0)
    fade = np.clip(softplus, 1.0, 30.0)
    return np.stack([tte, fade], axis=1).astype(np.float32)


def _compute_loss(raw: torch.Tensor, target: torch.Tensor, task_type: str) -> torch.Tensor:
    if task_type == "classification":
        return F.cross_entropy(raw, target.long())
    log_tte_true = torch.log1p(torch.clamp(target[:, 0], min=0.0))
    fade_true = target[:, 1]
    tte_pred = torch.clamp(torch.expm1(torch.clamp(raw[:, 0], -5.0, 6.0)), 0.05, 72.0)
    loss_tte = F.smooth_l1_loss(raw[:, 0], log_tte_true, beta=0.12)
    loss_tte_hrs = F.smooth_l1_loss(tte_pred, target[:, 0], beta=0.6)
    loss_fade = F.smooth_l1_loss(F.softplus(raw[:, 1]), fade_true, beta=0.4)
    return 2.5 * loss_tte + 0.65 * loss_tte_hrs + 1.0 * loss_fade


@torch.no_grad()
def predict_fp32(model: nn.Module, scaler: StandardSequenceScaler, X_raw: np.ndarray,
                 cfg: FoundryConfig, device: str = "cpu", batch_size: int = 512) -> np.ndarray:
    model.eval()
    X_norm = scaler.transform(X_raw)
    outs = []
    for i in range(0, len(X_norm), batch_size):
        xb = torch.from_numpy(X_norm[i:i + batch_size]).to(device)
        raw = model(xb).detach().cpu().numpy()
        outs.append(raw)
    raw_all = np.concatenate(outs, axis=0)
    if cfg.task_type == "classification":
        return raw_all.astype(np.float32)
    return decode_regression_outputs(raw_all)


def train_model(model: nn.Module, X_train: np.ndarray, y_train: np.ndarray,
                X_val: np.ndarray, y_val: np.ndarray, scaler: StandardSequenceScaler,
                cfg: FoundryConfig, ckpt_path: Optional[str] = None) -> Dict[str, Any]:
    """Train model with AMP (when CUDA available), gradient clipping, early stopping & optional checkpoint resume."""
    runtime = detect_runtime()
    device = runtime["device"]
    model = model.to(device)

    X_tr_n = scaler.transform(X_train)
    X_va_n = scaler.transform(X_val)

    y_tr_t = torch.from_numpy(y_train.astype(np.int64 if cfg.task_type == "classification" else np.float32))
    train_ds = TensorDataset(torch.from_numpy(X_tr_n), y_tr_t)
    train_loader = DataLoader(train_ds, batch_size=cfg.batch_size, shuffle=True, drop_last=False)

    optimizer = torch.optim.AdamW(model.parameters(), lr=cfg.lr, weight_decay=cfg.weight_decay)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=max(1, cfg.epochs), eta_min=cfg.lr * 0.05)

    use_fp16 = runtime["amp_enabled"] and runtime["amp_dtype"] == "float16"
    use_bf16 = runtime["amp_enabled"] and runtime["amp_dtype"] == "bfloat16"
    grad_scaler = torch.amp.GradScaler("cuda", enabled=use_fp16) if use_fp16 else None

    start_epoch = 0
    best_val_loss = float("inf")
    best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}
    best_epoch = 0
    history: List[Dict[str, Any]] = []
    stale = 0

    if ckpt_path and os.path.exists(ckpt_path):
        ckpt = torch.load(ckpt_path, map_location=device, weights_only=False)
        model.load_state_dict(ckpt["model"])
        optimizer.load_state_dict(ckpt["optimizer"])
        start_epoch = int(ckpt.get("epoch", 0))
        best_val_loss = float(ckpt.get("best_val_loss", best_val_loss))
        best_epoch = int(ckpt.get("best_epoch", 0))
        best_state = ckpt.get("best_state", best_state)
        history = list(ckpt.get("history", []))

    t0 = time.perf_counter()
    for epoch in range(start_epoch + 1, cfg.epochs + 1):
        model.train()
        tr_loss_sum = 0.0
        tr_count = 0
        for xb, yb in train_loader:
            xb = xb.to(device)
            yb = yb.to(device)
            optimizer.zero_grad(set_to_none=True)
            if use_fp16 or use_bf16:
                dtype = torch.bfloat16 if use_bf16 else torch.float16
                with torch.amp.autocast("cuda", dtype=dtype):
                    raw = model(xb)
                    loss = _compute_loss(raw, yb, cfg.task_type)
                if grad_scaler is not None:
                    grad_scaler.scale(loss).backward()
                    grad_scaler.unscale_(optimizer)
                    torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                    grad_scaler.step(optimizer)
                    grad_scaler.update()
                else:
                    loss.backward()
                    torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                    optimizer.step()
            else:
                raw = model(xb)
                loss = _compute_loss(raw, yb, cfg.task_type)
                loss.backward()
                torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
                optimizer.step()
            bs = len(xb)
            tr_loss_sum += float(loss.detach().cpu()) * bs
            tr_count += bs
        scheduler.step()

        model.eval()
        with torch.no_grad():
            va_raw = []
            for i in range(0, len(X_va_n), 512):
                xb = torch.from_numpy(X_va_n[i:i + 512]).to(device)
                va_raw.append(model(xb).detach().cpu())
            va_raw_t = torch.cat(va_raw, dim=0)
            y_va_t = torch.from_numpy(y_val.astype(np.int64 if cfg.task_type == "classification" else np.float32))
            val_loss = float(_compute_loss(va_raw_t, y_va_t, cfg.task_type))

        row: Dict[str, Any] = {
            "epoch": epoch,
            "train_loss": round(tr_loss_sum / max(1, tr_count), 5),
            "val_loss": round(val_loss, 5),
        }
        if cfg.task_type == "classification":
            acc = float((np.argmax(va_raw_t.numpy(), axis=1) == y_val).mean())
            row["val_acc"] = round(acc, 4)
        else:
            va_pred = decode_regression_outputs(va_raw_t.numpy())
            row["val_tte_mae_h"] = round(float(np.mean(np.abs(va_pred[:, 0] - y_val[:, 0]))), 4)
            row["val_fade_mae_pct"] = round(float(np.mean(np.abs(va_pred[:, 1] - y_val[:, 1]))), 4)
        history.append(row)

        if val_loss < best_val_loss - 1e-5:
            best_val_loss = val_loss
            best_epoch = epoch
            best_state = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}
            stale = 0
        else:
            stale += 1

        if ckpt_path:
            os.makedirs(os.path.dirname(ckpt_path), exist_ok=True)
            torch.save({
                "model": model.state_dict(),
                "optimizer": optimizer.state_dict(),
                "epoch": epoch,
                "best_val_loss": best_val_loss,
                "best_epoch": best_epoch,
                "best_state": best_state,
                "history": history,
            }, ckpt_path)

        if stale >= cfg.patience:
            break

    model.load_state_dict(best_state)
    model.eval()
    return {
        "runtime": runtime,
        "params": count_parameters(model),
        "best_epoch": best_epoch,
        "best_val_loss": round(best_val_loss, 5),
        "train_seconds": round(time.perf_counter() - t0, 2),
        "history": history,
    }


def _quantize_symmetric_int8(arr: np.ndarray) -> Tuple[np.ndarray, float]:
    arr_f = arr.astype(np.float32)
    max_abs = float(np.max(np.abs(arr_f)))
    scale = (max_abs / 127.0) if max_abs > 1e-12 else 1.0
    q = np.clip(np.round(arr_f / scale), -127, 127).astype(np.int8)
    return q, float(scale)


def _ordered_tensor_specs(arch_id: int, sd: Dict[str, np.ndarray]) -> List[Tuple[str, np.ndarray, np.ndarray]]:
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
    raise ValueError(f"Unsupported arch_id for LENS v1 export: {arch_id}")


def quantize_cnn_gru_int8(model: nn.Module, scaler: StandardSequenceScaler,
                          cfg: FoundryConfig, bin_path: str, json_gz_path: Optional[str] = None,
                          onnx_path: Optional[str] = None) -> Dict[str, Any]:
    """Symmetric per-tensor INT8 quantization & LENS v1 big-endian binary export for all Model Zoo arches."""
    if cfg.model_arch not in ARCH_IDS:
        raise ValueError(f"Unsupported model_arch for LENS v1 export: {cfg.model_arch}")

    arch_id = ARCH_IDS[cfg.model_arch]
    sd = {k: v.detach().cpu().numpy() for k, v in model.state_dict().items()}
    ordered_specs = _ordered_tensor_specs(arch_id, sd)
    actual_conv_ch = int(sd["conv1.weight"].shape[0]) if "conv1.weight" in sd else 0
    actual_gru_h = int(sd["gru.weight_hh_l0"].shape[1]) if "gru.weight_hh_l0" in sd else 0
    actual_fc_h = int(sd["fc1.weight"].shape[0])

    tensors_meta: List[Dict[str, Any]] = []
    buf = bytearray()
    buf.extend(struct.pack(
        ">4sHHHHHHHH",
        LENS_MAGIC,
        LENS_VERSION,
        arch_id,
        cfg.seq_len,
        cfg.in_features,
        actual_conv_ch,
        actual_gru_h,
        actual_fc_h,
        cfg.out_dim,
    ))
    mean_f32 = scaler.mean.astype(np.float32)
    std_f32 = scaler.std.astype(np.float32)
    buf.extend(struct.pack(f">{cfg.in_features}f", *mean_f32.tolist()))
    buf.extend(struct.pack(f">{cfg.in_features}f", *std_f32.tolist()))
    buf.extend(struct.pack(">H", len(ordered_specs)))

    for name, w, b in ordered_specs:
        q, scale = _quantize_symmetric_int8(w)
        q_flat = np.ascontiguousarray(q, dtype=np.int8).reshape(-1)
        b_flat = np.ascontiguousarray(b, dtype=np.float32).reshape(-1)
        buf.extend(struct.pack(">If", len(q_flat), scale))
        buf.extend(q_flat.tobytes())
        buf.extend(struct.pack(">I", len(b_flat)))
        buf.extend(struct.pack(f">{len(b_flat)}f", *b_flat.tolist()))
        tensors_meta.append({
            "name": name,
            "shape": list(w.shape),
            "scale": scale,
            "q": q_flat.tolist(),
            "bias": [float(v) for v in b_flat.tolist()],
        })

    os.makedirs(os.path.dirname(bin_path), exist_ok=True)
    with open(bin_path, "wb") as f:
        f.write(buf)

    bundle = {
        "format": "LENS",
        "version": LENS_VERSION,
        "arch": cfg.model_arch,
        "arch_id": arch_id,
        "task_type": cfg.task_type,
        "seq_len": cfg.seq_len,
        "in_features": cfg.in_features,
        "conv_ch": actual_conv_ch,
        "gru_hidden": actual_gru_h,
        "fc_hidden": actual_fc_h,
        "out_dim": cfg.out_dim,
        "target_names": list(cfg.target_names),
        "scaler": scaler.to_dict(),
        "tensors": tensors_meta,
        "artifact_bytes": len(buf),
    }

    if json_gz_path:
        os.makedirs(os.path.dirname(json_gz_path), exist_ok=True)
        with gzip.open(json_gz_path, "wt", encoding="utf-8") as gz:
            json.dump(bundle, gz)

    if onnx_path and cfg.export_onnx:
        try:
            os.makedirs(os.path.dirname(onnx_path), exist_ok=True)
            dummy = torch.zeros(1, cfg.seq_len, cfg.in_features, dtype=torch.float32)
            model_cpu = model.cpu().eval()
            torch.onnx.export(model_cpu, dummy, onnx_path, input_names=["telemetry"], output_names=["forecast"])
        except Exception as exc:
            bundle["onnx_export_note"] = f"Skipped ONNX export: {exc}"

    return bundle


quantize_model_int8 = quantize_cnn_gru_int8


def _expected_tensor_layout(arch_id: int, in_feat: int, conv_ch: int, gru_h: int,
                           fc_h: int, out_dim: int) -> Tuple[List[str], List[List[int]]]:
    if arch_id == ARCH_IDS["cnn1d_gru"]:
        return (
            ["conv1", "conv2", "gru_ih", "gru_hh", "fc1", "fc_out"],
            [
                [conv_ch, in_feat, 3],
                [conv_ch, conv_ch, 3],
                [3 * gru_h, conv_ch],
                [3 * gru_h, gru_h],
                [fc_h, gru_h + conv_ch + in_feat],
                [out_dim, fc_h],
            ],
        )
    if arch_id == ARCH_IDS["cnn1d"]:
        return (
            ["conv1", "conv2", "fc1", "fc_out"],
            [
                [conv_ch, in_feat, 3],
                [conv_ch, conv_ch, 3],
                [fc_h, conv_ch * 2],
                [out_dim, fc_h],
            ],
        )
    if arch_id == ARCH_IDS["tiny_gru"]:
        return (
            ["gru_ih", "gru_hh", "fc1", "fc_out"],
            [
                [3 * gru_h, in_feat],
                [3 * gru_h, gru_h],
                [fc_h, gru_h],
                [out_dim, fc_h],
            ],
        )
    raise ValueError(f"Unsupported arch_id in LENS binary: {arch_id}")


def load_lens_binary(bin_path: str) -> Dict[str, Any]:
    """Read back a serialized LENS v1 .bin file strictly from bytes (verifies binary serialization)."""
    with open(bin_path, "rb") as f:
        raw = f.read()
    pos = 0
    magic, ver, arch_id, seq_len, in_feat, conv_ch, gru_h, fc_h, out_dim = struct.unpack_from(">4sHHHHHHHH", raw, pos)
    pos += 20
    if magic != LENS_MAGIC or ver != LENS_VERSION:
        raise ValueError(f"Invalid LENS header: {magic!r}, v{ver}")
    mean = np.array(struct.unpack_from(f">{in_feat}f", raw, pos), dtype=np.float32)
    pos += 4 * in_feat
    std = np.array(struct.unpack_from(f">{in_feat}f", raw, pos), dtype=np.float32)
    pos += 4 * in_feat
    (num_tensors,) = struct.unpack_from(">H", raw, pos)
    pos += 2
    names, shapes = _expected_tensor_layout(arch_id, in_feat, conv_ch, gru_h, fc_h, out_dim)
    if num_tensors != len(names):
        raise ValueError(f"Expected {len(names)} tensors for arch_id={arch_id}, got {num_tensors}")
    tensors = []
    for i in range(num_tensors):
        nw, scale = struct.unpack_from(">If", raw, pos)
        pos += 8
        q = np.frombuffer(raw, dtype=np.int8, count=nw, offset=pos).copy()
        pos += nw
        (nb,) = struct.unpack_from(">I", raw, pos)
        pos += 4
        b = np.array(struct.unpack_from(f">{nb}f", raw, pos), dtype=np.float32)
        pos += 4 * nb
        tensors.append({
            "name": names[i],
            "shape": shapes[i],
            "scale": float(scale),
            "q": q.tolist(),
            "bias": b.tolist(),
        })
    arch_lookup = {v: k for k, v in ARCH_IDS.items()}
    return {
        "format": "LENS",
        "version": ver,
        "arch": arch_lookup.get(arch_id, "cnn1d_gru"),
        "arch_id": arch_id,
        "seq_len": seq_len,
        "in_features": in_feat,
        "conv_ch": conv_ch,
        "gru_hidden": gru_h,
        "fc_hidden": fc_h,
        "out_dim": out_dim,
        "scaler": {"mean": mean.tolist(), "std": std.tolist(), "clip": 8.0},
        "tensors": tensors,
        "artifact_bytes": len(raw),
    }


def _conv1d_causal_relu(x_tf: np.ndarray, w_oik: np.ndarray, b: np.ndarray) -> np.ndarray:
    """Exact causal Conv1d(left_pad=2, k=3) + ReLU on single sequence (T, C_in) -> (T, C_out) in float32."""
    T, _C_in = x_tf.shape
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


def _sigmoid_f32(v: np.ndarray) -> np.ndarray:
    return (1.0 / (1.0 + np.exp(-np.clip(v, -60.0, 60.0)))).astype(np.float32)


def _run_gru_step_sequence(seq_x: np.ndarray, w_ih: np.ndarray, b_ih: np.ndarray,
                           w_hh: np.ndarray, b_hh: np.ndarray, hidden_size: int) -> np.ndarray:
    h = np.zeros((hidden_size,), dtype=np.float32)
    for t in range(seq_x.shape[0]):
        xt = seq_x[t]
        gi = (w_ih @ xt + b_ih).astype(np.float32)
        gh = (w_hh @ h + b_hh).astype(np.float32)
        r = _sigmoid_f32(gi[:hidden_size] + gh[:hidden_size])
        z = _sigmoid_f32(gi[hidden_size:2 * hidden_size] + gh[hidden_size:2 * hidden_size])
        n_gate = np.tanh(gi[2 * hidden_size:] + r * gh[2 * hidden_size:]).astype(np.float32)
        h = ((1.0 - z) * n_gate + z * h).astype(np.float32)
    return h


def run_quantized_numpy(bundle: Dict[str, Any], X_raw: np.ndarray,
                        task_type: str = "regression_multitask") -> np.ndarray:
    """Pure-NumPy INT8-dequantized forward pass for all Model Zoo architectures."""
    scaler = StandardSequenceScaler.from_dict(bundle["scaler"])
    X_n = scaler.transform(X_raw)

    deq = {}
    biases = {}
    for item in bundle["tensors"]:
        w = (np.array(item["q"], dtype=np.float32).reshape(item["shape"]) * np.float32(item["scale"])).astype(np.float32)
        deq[item["name"]] = w
        biases[item["name"]] = np.array(item["bias"], dtype=np.float32)

    arch_id = int(bundle.get("arch_id", ARCH_IDS.get(bundle.get("arch", "cnn1d_gru"), 1)))
    H = int(bundle.get("gru_hidden", 0))
    N = X_n.shape[0]
    raw_out = np.zeros((N, int(bundle["out_dim"])), dtype=np.float32)

    w_fc1 = deq["fc1"]
    b_fc1 = biases["fc1"]
    w_out = deq["fc_out"]
    b_out = biases["fc_out"]

    for n in range(N):
        if arch_id == ARCH_IDS["cnn1d_gru"]:
            c1 = _conv1d_causal_relu(X_n[n], deq["conv1"], biases["conv1"])
            c2 = _conv1d_causal_relu(c1, deq["conv2"], biases["conv2"])
            pool = c2.mean(axis=0).astype(np.float32)
            h = _run_gru_step_sequence(c2, deq["gru_ih"], biases["gru_ih"], deq["gru_hh"], biases["gru_hh"], H)
            feat = np.concatenate([h, pool, X_n[n, -1]], axis=0).astype(np.float32)
        elif arch_id == ARCH_IDS["cnn1d"]:
            c1 = _conv1d_causal_relu(X_n[n], deq["conv1"], biases["conv1"])
            c2 = _conv1d_causal_relu(c1, deq["conv2"], biases["conv2"])
            feat = np.concatenate([c2.mean(axis=0).astype(np.float32), c2[-1].astype(np.float32)], axis=0).astype(np.float32)
        elif arch_id == ARCH_IDS["tiny_gru"]:
            feat = _run_gru_step_sequence(X_n[n], deq["gru_ih"], biases["gru_ih"], deq["gru_hh"], biases["gru_hh"], H)
        else:
            raise ValueError(f"Unsupported arch_id in LENS bundle: {arch_id}")

        fc1 = np.maximum(w_fc1 @ feat + b_fc1, np.float32(0.0)).astype(np.float32)
        raw_out[n] = (w_out @ fc1 + b_out).astype(np.float32)

    if task_type == "classification":
        return raw_out
    return decode_regression_outputs(raw_out)


def evaluate_gates(
    y_true: np.ndarray,
    pred_fp32: np.ndarray,
    pred_int8: np.ndarray,
    baseline_pred: np.ndarray,
    sanity_fn: Optional[Callable[[Callable[[np.ndarray], np.ndarray]], Dict[str, Any]]],
    predict_int8_fn: Callable[[np.ndarray], np.ndarray],
    artifact_bytes: int,
    latency_ms: float,
    gate_spec: Dict[str, float],
    task_type: str = "regression_multitask",
) -> Dict[str, Any]:
    """Run automated holdout accuracy, baseline beat, INT8 drift, physics sanity, size & latency gates."""
    gates: Dict[str, Dict[str, Any]] = {}
    metrics: Dict[str, Any] = {}

    if task_type == "classification":
        fp32_acc = float((np.argmax(pred_fp32, axis=1) == y_true).mean())
        int8_acc = float((np.argmax(pred_int8, axis=1) == y_true).mean())
        base_acc = float((np.argmax(baseline_pred, axis=1) == y_true).mean())
        drift = abs(fp32_acc - int8_acc)
        metrics = {
            "fp32_acc": round(fp32_acc, 4),
            "int8_acc": round(int8_acc, 4),
            "baseline_acc": round(base_acc, 4),
            "quant_drift_acc": round(drift, 4),
        }
        gates["min_acc"] = {"passed": int8_acc >= gate_spec.get("min_acc", 0.80), "value": metrics["int8_acc"], "limit": gate_spec.get("min_acc", 0.80)}
        gates["beats_baseline"] = {"passed": int8_acc >= base_acc + gate_spec.get("min_baseline_gain", 0.05), "value": round(int8_acc - base_acc, 4), "limit": gate_spec.get("min_baseline_gain", 0.05)}
        gates["quant_drift"] = {"passed": drift <= gate_spec.get("max_quant_drift", 0.02), "value": metrics["quant_drift_acc"], "limit": gate_spec.get("max_quant_drift", 0.02)}
    else:
        tte_true, fade_true = y_true[:, 0], y_true[:, 1]
        fp32_tte_mae = float(np.mean(np.abs(pred_fp32[:, 0] - tte_true)))
        fp32_fade_mae = float(np.mean(np.abs(pred_fp32[:, 1] - fade_true)))
        int8_tte_mae = float(np.mean(np.abs(pred_int8[:, 0] - tte_true)))
        int8_fade_mae = float(np.mean(np.abs(pred_int8[:, 1] - fade_true)))
        base_tte_mae = float(np.mean(np.abs(baseline_pred[:, 0] - tte_true)))
        base_fade_mae = float(np.mean(np.abs(baseline_pred[:, 1] - fade_true)))
        tte_rmse = float(np.sqrt(np.mean((pred_int8[:, 0] - tte_true) ** 2)))
        fade_rmse = float(np.sqrt(np.mean((pred_int8[:, 1] - fade_true) ** 2)))
        tte_rel_gain = (base_tte_mae - int8_tte_mae) / max(1e-6, base_tte_mae)
        fade_rel_gain = (base_fade_mae - int8_fade_mae) / max(1e-6, base_fade_mae)
        drift_tte = abs(int8_tte_mae - fp32_tte_mae)
        drift_fade = abs(int8_fade_mae - fp32_fade_mae)

        metrics = {
            "fp32_tte_mae_h": round(fp32_tte_mae, 4),
            "int8_tte_mae_h": round(int8_tte_mae, 4),
            "int8_tte_rmse_h": round(tte_rmse, 4),
            "baseline_tte_mae_h": round(base_tte_mae, 4),
            "tte_improvement_over_baseline_pct": round(100.0 * tte_rel_gain, 2),
            "fp32_fade_mae_pct": round(fp32_fade_mae, 4),
            "int8_fade_mae_pct": round(int8_fade_mae, 4),
            "int8_fade_rmse_pct": round(fade_rmse, 4),
            "baseline_fade_mae_pct": round(base_fade_mae, 4),
            "fade_improvement_over_baseline_pct": round(100.0 * fade_rel_gain, 2),
            "quant_drift_tte_h": round(drift_tte, 4),
            "quant_drift_fade_pct": round(drift_fade, 4),
        }
        gates["tte_mae_h"] = {"passed": int8_tte_mae <= gate_spec.get("max_tte_mae_h", 1.25), "value": metrics["int8_tte_mae_h"], "limit": gate_spec.get("max_tte_mae_h", 1.25)}
        gates["fade_mae_pct"] = {"passed": int8_fade_mae <= gate_spec.get("max_fade_mae_pct", 1.25), "value": metrics["int8_fade_mae_pct"], "limit": gate_spec.get("max_fade_mae_pct", 1.25)}
        gates["tte_beats_baseline"] = {"passed": tte_rel_gain >= gate_spec.get("min_tte_gain", 0.20), "value": round(tte_rel_gain, 4), "limit": gate_spec.get("min_tte_gain", 0.20)}
        gates["fade_beats_baseline"] = {"passed": fade_rel_gain >= gate_spec.get("min_fade_gain", 0.40), "value": round(fade_rel_gain, 4), "limit": gate_spec.get("min_fade_gain", 0.40)}
        gates["quant_drift_tte"] = {"passed": drift_tte <= gate_spec.get("max_quant_drift", 0.15), "value": metrics["quant_drift_tte_h"], "limit": gate_spec.get("max_quant_drift", 0.15)}
        gates["quant_drift_fade"] = {"passed": drift_fade <= gate_spec.get("max_quant_drift", 0.15), "value": metrics["quant_drift_fade_pct"], "limit": gate_spec.get("max_quant_drift", 0.15)}

    size_kb = round(artifact_bytes / 1024.0, 2)
    gates["artifact_size_kb"] = {"passed": size_kb <= gate_spec.get("max_artifact_kb", 32.0), "value": size_kb, "limit": gate_spec.get("max_artifact_kb", 32.0)}
    gates["latency_ms"] = {"passed": latency_ms <= gate_spec.get("max_latency_ms", 25.0), "value": round(latency_ms, 3), "limit": gate_spec.get("max_latency_ms", 25.0)}

    sanity_result = sanity_fn(predict_int8_fn) if sanity_fn is not None else {"passed": True, "checks": {}}
    gates["sanity_checks"] = {"passed": bool(sanity_result.get("passed", False)), "details": sanity_result.get("checks", {})}

    overall = all(g["passed"] for g in gates.values())
    return {
        "overall_passed": overall,
        "metrics": metrics,
        "artifact_bytes": artifact_bytes,
        "artifact_kb": size_kb,
        "single_seq_cpu_ms": round(latency_ms, 3),
        "gates": gates,
    }
