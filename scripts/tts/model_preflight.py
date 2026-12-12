#!/usr/bin/env python3
"""Run upstream CPU inference and record the real module layout before ONNX export.

This is deliberately a preflight: it does not label reference WAVs as converted
models and does not create placeholder ONNX files.
"""
from __future__ import annotations

import json
import os
import platform
import sys
import traceback
import inspect
from pathlib import Path

OUT = Path(os.environ.get("TTS_PREFLIGHT_OUT", "tts-preflight"))
OUT.mkdir(parents=True, exist_ok=True)
REPORT = {"python": sys.version, "platform": platform.platform(), "models": {}}


def torch_module_inventory(obj):
    try:
        import torch
        modules = []
        for name, module in obj.named_modules():
            if not name:
                continue
            params = sum(p.numel() for p in module.parameters(recurse=False))
            if params or not list(module.children()):
                modules.append({
                    "name": name,
                    "type": type(module).__name__,
                    "direct_parameters": params,
                })
        return modules
    except Exception as exc:
        return {"inventory_error": str(exc)}


def save_audio(audio, sample_rate, path):
    import numpy as np
    import soundfile as sf
    array = np.asarray(audio, dtype=np.float32).squeeze()
    if array.size == 0 or not np.isfinite(array).all():
        raise RuntimeError("Synthesis returned empty or non-finite audio")
    sf.write(str(path), array, int(sample_rate))
    return {"sample_rate": int(sample_rate), "samples": int(array.size),
            "seconds": round(array.size / int(sample_rate), 3)}


def run_yazgi():
    entry = {"status": "starting"}
    try:
        from yazgi_tts import YazgiTTS, RATE
        import torch
        torch.set_num_threads(max(1, min(4, os.cpu_count() or 1)))
        tts = YazgiTTS()
        wav = tts.say("Merhaba. Ben ULTRON. Size nasıl yardımcı olabilirim.",
                      voice="male-02")
        audio_info = save_audio(wav, RATE, OUT / "yazgi-male-02-reference.wav")
        model_candidates = {}
        source_inventory = {}
        for attr in dir(tts):
            if attr.startswith("__"):
                continue
            try:
                value = getattr(tts, attr)
            except Exception:
                continue
            if isinstance(value, torch.nn.Module):
                cls = type(value)
                try:
                    forward_signature = str(inspect.signature(value.forward))
                except Exception:
                    forward_signature = "unavailable"
                try:
                    class_source = inspect.getsource(cls)
                except Exception:
                    class_source = "source unavailable"
                model_candidates[attr] = {
                    "class": cls.__name__,
                    "module": cls.__module__,
                    "forward_signature": forward_signature,
                    "class_source": class_source,
                    "modules": torch_module_inventory(value),
                    "state_dict": {
                        key: {"shape": list(tensor.shape), "dtype": str(tensor.dtype)}
                        for key, tensor in value.state_dict().items()
                    },
                }
            elif callable(value) and not attr.startswith("_"):
                try:
                    signature = str(inspect.signature(value))
                except Exception:
                    signature = "unavailable"
                source_inventory[attr] = {
                    "callable": True,
                    "signature": signature,
                    "module": getattr(value, "__module__", None),
                }
        entry.update({"status": "ok", "voice": "male-02",
                      "audio": audio_info, "sample_rate": int(RATE),
                      "torch_version": torch.__version__,
                      "torch_threads": torch.get_num_threads(),
                      "tts_class": type(tts).__name__,
                      "tts_source": inspect.getsource(type(tts)),
                      "callables": source_inventory,
                      "model_modules": model_candidates})
    except Exception as exc:
        entry.update({"status": "failed", "error": repr(exc),
                      "traceback": traceback.format_exc()})
    REPORT["models"]["yazgi"] = entry


run_yazgi()
(OUT / "preflight-report.json").write_text(
    json.dumps(REPORT, ensure_ascii=False, indent=2), encoding="utf-8"
)
print(json.dumps({name: data.get("status") for name, data in REPORT["models"].items()},
                 ensure_ascii=False))
if not all(data.get("status") == "ok" for data in REPORT["models"].values()):
    raise SystemExit("Yazgı upstream reference inference failed; see report.")
