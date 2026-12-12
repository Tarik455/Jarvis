#!/usr/bin/env python3
"""Export independently callable Yazgi inference blocks and verify ONNX Runtime parity.

This intentionally fails closed: no partial model pack is marked Android-ready.
"""
from __future__ import annotations
import json
from pathlib import Path
import numpy as np
import torch
import onnx
import onnxruntime as ort
from yazgi_tts import YazgiTTS

OUT = Path("tts-onnx")
OUT.mkdir(exist_ok=True)
torch.set_num_threads(2)
tts = YazgiTTS(device="cpu")
model = tts.model.eval()
codec = tts.codec.eval()
report = {"voice":"male-02","sample_rate":24000,"exports":{},"android_ready":False}

class VoiceConditioner(torch.nn.Module):
    def __init__(self, voice):
        super().__init__(); self.voice = voice
    def forward(self, ref, valid):
        return self.voice(ref, valid)

class CodePredictor(torch.nn.Module):
    def __init__(self, model):
        super().__init__(); self.model=model
    def forward(self, handoff, frame_codes, positions):
        # Stack.forward expects positions as its second argument. Passing
        # positions by keyword avoids confusing the tensor with its causal flag.
        y = torch.cat([handoff[:,None,:], self.model._level_inputs(frame_codes)], dim=1)
        hp = self.model.predictor(y, positions, causal=False)
        return torch.stack([head(hp[:,j+1]) for j,head in enumerate(self.model.heads)],dim=1)

class CodecDecoder(torch.nn.Module):
    def __init__(self, codec):
        super().__init__(); self.codec=codec
    def forward(self, codes):
        return self.codec.decode(codes)

def export(name, module, args, input_names, output_names, dynamic_axes):
    path = OUT / f"{name}.onnx"
    module.eval()
    with torch.no_grad():
        torch.onnx.export(module, args, str(path), input_names=input_names,
            output_names=output_names, dynamic_axes=dynamic_axes,
            opset_version=17, do_constant_folding=True, dynamo=False)
        onnx.checker.check_model(str(path))
        session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        feed = {n: a.detach().cpu().numpy() for n,a in zip(input_names,args)}
        got = session.run(output_names, feed)
        expected = module(*args)
        if not isinstance(expected, tuple): expected=(expected,)
        errors=[]
        for a,b in zip(got,expected):
            b=b.detach().cpu().numpy()
            errors.append(float(np.max(np.abs(a-b))))
        maxerr=max(errors,default=0.0)
        if not np.isfinite(maxerr) or maxerr > 2e-3:
            raise RuntimeError(f"{name} ONNX parity failed: max_abs_error={maxerr}")
    report["exports"][name]={"file":path.name,"bytes":path.stat().st_size,"max_abs_error":maxerr,
                             "inputs":input_names,"outputs":output_names}
    print(f"PASS {name}: {path.stat().st_size} bytes; max abs error {maxerr:.6g}")

# Reference voice conditioning uses the exact built-in male-02 codes.
voice_codes, _ = tts.voices["male-02"]
ref = voice_codes[None].long()
valid = torch.ones(ref.shape[:2], dtype=torch.bool)
export("voice_conditioner", VoiceConditioner(model.voice),
       (ref,valid), ["ref_codes","ref_valid"],["voice_tokens"],
       {"ref_codes":{1:"reference_frames"},"ref_valid":{1:"reference_frames"}})

# Code predictor block; input is the full 16-code frame, output predicts codes 2..16.
codes = torch.randint(0, model.cfg.codebook, (1,16), dtype=torch.long)
handoff = torch.randn(1, model.cfg.pred_dim)
positions = torch.arange(17, dtype=torch.long).unsqueeze(0)
export("code_predictor", CodePredictor(model), (handoff,codes,positions),
       ["handoff","frame_codes","positions"],["remaining_code_logits"],
       {"handoff":{0:"batch"},"frame_codes":{0:"batch"},"positions":{0:"batch"},"remaining_code_logits":{0:"batch"}})

# Decoder consumes all 16 residual-FSQ codebooks and produces 24 kHz mono PCM.
decoder_codes = torch.randint(0, codec.cfg.codebook_size, (1,16,8), dtype=torch.long)
export("codec_decoder", CodecDecoder(codec), (decoder_codes,),
       ["codec_codes"],["audio_24khz"],
       {"codec_codes":{2:"frames"},"audio_24khz":{1:"audio_samples"}})

report["android_ready"] = len(report["exports"]) == 3
(OUT/"export-report.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
if not report["android_ready"]:
    raise SystemExit("Incomplete Yazgi ONNX pack")
