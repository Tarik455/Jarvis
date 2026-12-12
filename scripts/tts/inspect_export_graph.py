#!/usr/bin/env python3
"""Inspect Yazgi's real inference graph before defining stable ONNX export wrappers."""
from __future__ import annotations
import inspect, json
from pathlib import Path
import yazgi_tts.api as api
import yazgi_tts.model as model
import yazgi_tts.codec as codec
import yazgi_tts.text as text
from yazgi_tts import YazgiTTS

OUT = Path("tts-preflight")
OUT.mkdir(exist_ok=True)
tts = YazgiTTS(device="cpu")
report = {
    "model_config": vars(tts.model.cfg),
    "codec_config": vars(tts.codec.cfg),
    "api": {},
    "model_symbols": {},
    "codec_symbols": {},
    "text_symbols": {},
    "weights": {
        "model": {k: list(v.shape) for k, v in tts.model.state_dict().items()},
        "codec": {k: list(v.shape) for k, v in tts.codec.state_dict().items()},
    },
}
def collect(module, target):
    for name, obj in vars(module).items():
        if inspect.isclass(obj) or inspect.isfunction(obj):
            if getattr(obj, "__module__", None) != module.__name__:
                continue
            try: source = inspect.getsource(obj)
            except Exception: source = "source unavailable"
            try: signature = str(inspect.signature(obj))
            except Exception: signature = "unavailable"
            target[name] = {"signature": signature, "source": source}
collect(api, report["api"])
collect(model, report["model_symbols"])
collect(codec, report["codec_symbols"])
collect(text, report["text_symbols"])
for name in ("talker", "predictor", "voice", "first", "handoff", "pred_embed", "heads"):
    obj = getattr(tts.model, name, None)
    if obj is not None and hasattr(obj, "state_dict"):
        report.setdefault("submodules", {})[name] = {
            "type": type(obj).__name__,
            "weights": {k: list(v.shape) for k, v in obj.state_dict().items()},
        }
(OUT / "yazgi-export-inspection.json").write_text(
    json.dumps(report, ensure_ascii=False, indent=2, default=str), encoding="utf-8"
)
print("Wrote Yazgi export inspection: model/codec configs, source, weights, text frontend.")
