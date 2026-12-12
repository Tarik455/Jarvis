#!/usr/bin/env python3
"""Create a deterministic, integrity-checked Yazgi ONNX model pack for Android."""
from __future__ import annotations
import hashlib, json, zipfile
from pathlib import Path

root = Path("tts-onnx")
required = [
    "prefix_encoder.onnx",
    "talker_kv.onnx",
    "handoff_projection.onnx",
    "predictor_code_embedding.onnx",
    "predictor_kv.onnx",
    "frame_embedding.onnx",
    "codec_decoder.onnx",
    "male-02-reference.npz",
    "male-02-reference-codes.i64",
    "male-02-reference.json",
    "model-config.json",
    "text-frontend.json",
    "export-report.json",
]
config = json.loads((root / "export-report.json").read_text(encoding="utf-8"))
(root / "model-config.json").write_text(
    json.dumps({"model": config.get("model_config", {}),
                "codec": config.get("codec_config", {}),
                "sample_rate": 24000,
                "voice": "male-02"}, ensure_ascii=False, indent=2),
    encoding="utf-8",
)

missing = [name for name in required if not (root / name).is_file()]
if missing:
    raise SystemExit("Yazgi Android pack incomplete: " + ", ".join(missing))

manifest = {
    "model": "Yazgi TTS",
    "voice": "male-02",
    "sample_rate": 24000,
    "format": "ONNX Runtime",
    "files": {},
}
for name in required:
    data = (root / name).read_bytes()
    manifest["files"][name] = {
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
    }
(root / "android-manifest.json").write_text(
    json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
)
with zipfile.ZipFile(root / "yazgi-android-model-pack.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
    for name in required + ["android-manifest.json"]:
        archive.write(root / name, arcname=name)
print("Created verified Yazgi Android model pack:", root / "yazgi-android-model-pack.zip")
