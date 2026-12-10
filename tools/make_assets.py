#!/usr/bin/env python3
"""Regenerate app/src/main/assets/model_int8.onnx + dpdfnet_meta.bin + samples.

Downloads the upstream Ceva-IP baseline checkpoint from Hugging Face, runs
Fast-DPDFNet's batched exporter (fixed T=10, per-channel QInt8, ~2.9 MB), and
packs the model metadata the Android streamer needs (ERB filterbank + norm
initial states) into dpdfnet_meta.bin.

Two upstream drifts are worked around (both verified while building this app):
  1. hub.py points at onnx/dpdfnet_baseline.onnx, which no longer exists;
     the checkpoint is now onnx/baseline.onnx.
  2. batched_export.py hardcodes initializer names onnx::Conv_1436... from an
     older export. In the current checkpoint they are numbered -421, and the
     grouped linears are stored as single [G, Cin, Cout] stacks with a
     concatenated bias instead of per-group .layers.{g} weights.

Usage:
    pip install torch --index-url https://download.pytorch.org/whl/cpu
    pip install numpy onnx onnxruntime
    FAST_DPDFNET_DIR=/path/to/fast-dpdfnet-checkout python3 tools/make_assets.py
"""
import base64
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

import numpy as np
import onnx

ASSETS = Path(__file__).resolve().parent.parent / "app/src/main/assets"
HF_URL = "https://huggingface.co/Ceva-IP/DPDFNet/resolve/main/onnx/baseline.onnx"

GL_OLD = '''            def gl(prefix, G):
                return GroupedLinearBMM(
                    [inits[f"{prefix}.{g}.weight"] for g in range(G)],
                    [inits[f"{prefix}.{g}.bias"] for g in range(G)],
                )'''
GL_NEW = '''            def gl(prefix, G):
                if f"{prefix}.0.weight" in inits:
                    return GroupedLinearBMM(
                        [inits[f"{prefix}.{g}.weight"] for g in range(G)],
                        [inits[f"{prefix}.{g}.bias"] for g in range(G)],
                    )
                # Newer upstream exports store grouped linears as one [G, Cin, Cout]
                # stack plus a concatenated bias vector.
                base = prefix[:-len(".layers")] if prefix.endswith(".layers") else prefix
                w_stack = inits[f"{base}.weight"]
                b_all = inits[f"{base}.bias"]
                cout = w_stack.shape[2]
                return GroupedLinearBMM(
                    [w_stack[g].T.copy() for g in range(G)],
                    [b_all[g * cout:(g + 1) * cout].copy() for g in range(G)],
                )'''


def main() -> int:
    fast_dir = Path(os.environ.get("FAST_DPDFNET_DIR") or ASSETS.parent.parent.parent / "fast-dpdfnet")
    src = fast_dir / "src"
    if not (src / "fast_dpdfnet" / "batched_export.py").is_file():
        print(f"fast-dpdfnet sources not found at {src} (set FAST_DPDFNET_DIR)", file=sys.stderr)
        return 1

    work = Path(tempfile.mkdtemp(prefix="cleanvoice-assets-"))
    patched_src = work / "src"
    shutil.copytree(src, patched_src)
    exporter = patched_src / "fast_dpdfnet" / "batched_export.py"
    text = exporter.read_text()
    text = re.sub(r"onnx::Conv_(\d+)",
                  lambda m: f"onnx::Conv_{int(m.group(1)) - 421}", text)
    assert GL_OLD in text, "grouped-linear helper changed shape; update this script"
    exporter.write_text(text.replace(GL_OLD, GL_NEW))

    baseline = work / "dpdfnet_baseline.onnx"
    print(f"downloading {HF_URL}")
    urllib.request.urlretrieve(HF_URL, baseline)

    models = work / "models"
    env = dict(os.environ, PYTHONPATH=str(patched_src))
    subprocess.run(
        [sys.executable, "-m", "fast_dpdfnet.cli", "optimize",
         "--model", str(baseline), "--mode", "bt", "--chunk-frames", "10",
         "--output-dir", str(models)],
        env=env, check=True)

    int8 = models / "dpdfnet_baseline_bt_t10_qint8.onnx"
    ASSETS.mkdir(parents=True, exist_ok=True)
    shutil.copy2(int8, ASSETS / "model_int8.onnx")

    meta = {p.key: p.value for p in onnx.load(str(int8)).metadata_props}
    erb_fb = np.frombuffer(base64.b64decode(meta["erb_fb_f32_b64"]), dtype="<f4").astype("<f4")
    erb_init = np.array([float(x) for x in meta["erb_norm_init"].split(",")], dtype="<f4")
    spec_init = np.array([float(x) for x in meta["spec_norm_init"].split(",")], dtype="<f4")
    assert (len(erb_fb), len(erb_init), len(spec_init)) == (161 * 32, 32, 96)
    (ASSETS / "dpdfnet_meta.bin").write_bytes(
        b"".join(a.tobytes() for a in (erb_fb, erb_init, spec_init)))

    audio = fast_dir / "docs" / "audio"
    shutil.copy2(audio / "scenario1_voices_1_noisy.wav", ASSETS / "sample_voices.wav")
    shutil.copy2(audio / "scenario2_traffic_horns_1_noisy.wav", ASSETS / "sample_traffic.wav")
    print(f"assets written to {ASSETS}: model {int8.stat().st_size} bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
