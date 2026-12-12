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
import torch.nn.functional as F
import yazgi_tts.codec as codec_ops
import yazgi_tts.model as yazgi_model
from yazgi_tts.text import _INDEX as TEXT_INDEX, SEP as TEXT_SEP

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

class PrefixEncoder(torch.nn.Module):
    """Exact model prefix: male-02 voice tokens + text embeddings + SEP + BOS."""
    def __init__(self, model):
        super().__init__()
        self.model = model
    def forward(self, text_ids, text_len, ref_codes, ref_valid):
        prefix, prefix_len = self.model.prefix(text_ids, text_len, ref_codes, ref_valid)
        bos = self.model.bos.expand(text_ids.shape[0], 1, -1)
        return torch.cat([prefix, bos], dim=1), prefix_len + 1

class FrameEmbedding(torch.nn.Module):
    def __init__(self, model):
        super().__init__(); self.frame = model.frame
    def forward(self, codes):
        return self.frame(codes)

class HandoffProjection(torch.nn.Module):
    def __init__(self, model):
        super().__init__(); self.handoff = model.handoff
    def forward(self, hidden):
        return self.handoff(hidden)

class PredictorCodeEmbedding(torch.nn.Module):
    """Embed the previously sampled residual code at a chosen FSQ level."""
    def __init__(self, embed):
        super().__init__()
        self.table = embed.table
        self.register_buffer("basis", embed.basis)
        self.register_buffer("fsq", embed.fsq)
        self.register_buffer("offset", embed.offset)
    def forward(self, code, level_index):
        digits = (code[:, None] // self.basis) % self.fsq + self.offset
        rows = self.table[level_index]
        return torch.gather(rows, 1, digits[:, :, None].expand(-1, -1, rows.shape[-1])).sum(1)

class TalkerKVCache(torch.nn.Module):
    """Transformer with explicit stacked KV cache tensors."""
    def __init__(self, stack, first_head=None):
        super().__init__()
        self.stack = stack
        self.first_head = first_head

    def forward(self, x, positions, attention_mask, past_k, past_v):
        present_ks, present_vs = [], []
        for i, layer in enumerate(self.stack.blocks):
            b, t, width = x.shape
            q, k, v = layer.qkv(layer.n1(x)).view(
                b, t, 3, layer.heads, width // layer.heads
            ).permute(2, 0, 3, 1, 4)
            q = yazgi_model.rope(q, positions[:, None])
            k = yazgi_model.rope(k, positions[:, None])
            k = torch.cat([past_k[i], k], dim=2)
            v = torch.cat([past_v[i], v], dim=2)
            scores = torch.matmul(q, k.transpose(-2, -1)) * ((width // layer.heads) ** -0.5)
            scores = scores.masked_fill(~attention_mask, torch.finfo(scores.dtype).min)
            attn = torch.matmul(torch.softmax(scores.float(), dim=-1).to(v.dtype), v)
            x = x + layer.out(attn.transpose(1, 2).reshape(b, t, width))
            gate, value = layer.up(layer.n2(x)).chunk(2, dim=-1)
            x = x + layer.down(torch.nn.functional.silu(gate) * value)
            present_ks.append(k)
            present_vs.append(v)
        hidden = self.stack.norm(x)
        logits = self.first_head(hidden) if self.first_head is not None else hidden
        return hidden, logits, torch.stack(present_ks), torch.stack(present_vs)

class PredictorKVCache(torch.nn.Module):
    def __init__(self, stack, heads):
        super().__init__()
        self.core = TalkerKVCache(stack)
        self.heads = heads
    def forward(self, x, positions, attention_mask, past_k, past_v):
        hidden, _, present_k, present_v = self.core(x, positions, attention_mask, past_k, past_v)
        logits = torch.stack([head(hidden) for head in self.heads], dim=1)
        return logits, present_k, present_v

class CodecDecoder(torch.nn.Module):
    """ONNX-friendly codec decoder.

    PyTorch's complex polar/irfft operators are not exported by the legacy
    ONNX exporter. Keep the trained neural decoder unchanged and express its
    final inverse real FFT as real-valued matrix multiplications.
    """
    def __init__(self, codec):
        super().__init__()
        self.quantizer = codec.quantizer
        self.decoder = codec.decoder
        n_fft = int(codec_ops.N_FFT)
        hop = int(codec_ops.HOP)
        self.n_fft = n_fft
        self.hop = hop
        n = torch.arange(n_fft, dtype=torch.float32)[:, None]
        k = torch.arange(n_fft // 2 + 1, dtype=torch.float32)[None, :]
        angle = (2.0 * torch.pi / n_fft) * (n * k)
        self.register_buffer("cos_basis", torch.cos(angle))
        self.register_buffer("sin_basis", torch.sin(angle))
        weights = torch.full((n_fft // 2 + 1,), 2.0)
        weights[0] = 1.0
        weights[-1] = 1.0
        self.register_buffer("irfft_weights", weights)
        self.register_buffer("window", torch.hann_window(n_fft))
        self.register_buffer("overlap_kernel", torch.eye(n_fft).unsqueeze(1))

    def forward(self, codes):
        z = self.quantizer.decode(codes)
        x = self.decoder.convnext(self.decoder.up(self.decoder.transformer(self.decoder.inp(z))))
        mag, phase = self.decoder.head(self.decoder.norm(x.transpose(1, 2))).float().transpose(1, 2).chunk(2, dim=1)
        amplitude = mag.clamp(max=12).exp()
        real = amplitude * torch.cos(phase)
        imag = amplitude * torch.sin(phase)
        weights = self.irfft_weights[None, :, None]
        real = real * weights
        imag = imag * weights
        # irfft(x) = sum_k(w_k * (Re(x_k) cos - Im(x_k) sin)) / N
        frames_t = (torch.matmul(self.cos_basis, real) - torch.matmul(self.sin_basis, imag)) / self.n_fft
        frames_t = frames_t * self.window[None, :, None]
        frames = frames_t.shape[2]
        # ConvTranspose1d performs overlap-add without ONNX Col2Im.
        y = F.conv_transpose1d(frames_t, self.overlap_kernel, stride=self.hop)[:, 0]
        ones = torch.ones((frames_t.shape[0], 1, frames), dtype=frames_t.dtype, device=frames_t.device)
        env = F.conv_transpose1d(ones, self.window.square().view(1, 1, -1), stride=self.hop)[:, 0]
        pad = (self.n_fft - self.hop) // 2
        return (y / env.clamp_min(1e-8))[:, pad:pad + frames * self.hop]

def export(name, module, args, input_names, output_names, dynamic_axes):
    path = OUT / f"{name}.onnx"
    module.eval()
    with torch.no_grad():
        torch.onnx.export(module, args, str(path), input_names=input_names,
            output_names=output_names, dynamic_axes=dynamic_axes,
            opset_version=18, do_constant_folding=True, dynamo=False)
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
    return session

# Bundle the exact built-in male-02 reference codes required by PrefixEncoder.
voice_codes, voice_speaker = tts.voices["male-02"]
reference_codes = voice_codes.detach().cpu().numpy().astype(np.int64)
np.savez(OUT / "male-02-reference.npz",
         codes=reference_codes,
         speaker=voice_speaker.detach().cpu().numpy().astype(np.float32))
reference_codes.tofile(OUT / "male-02-reference-codes.i64")
(OUT / "male-02-reference.json").write_text(
    json.dumps({"dtype": "int64", "shape": list(reference_codes.shape),
                "speaker_shape": list(voice_speaker.shape)}, indent=2),
    encoding="utf-8")
ref = voice_codes[None].long()
valid = torch.ones(ref.shape[:2], dtype=torch.bool)
export("voice_conditioner", VoiceConditioner(model.voice),
       (ref,valid), ["ref_codes","ref_valid"],["voice_tokens"],
       {"ref_codes":{1:"reference_frames"},"ref_valid":{1:"reference_frames"}})

# Code predictor block; input is the full 16-code frame, output predicts codes 2..16.
codes = torch.randint(0, model.cfg.codebook, (1,16), dtype=torch.long)
handoff = torch.randn(1, model.cfg.pred_dim)
positions = torch.arange(16, dtype=torch.long).unsqueeze(0)
export("code_predictor", CodePredictor(model), (handoff,codes,positions),
       ["handoff","frame_codes","positions"],["remaining_code_logits"],
       {"handoff":{0:"batch"},"frame_codes":{0:"batch"},"positions":{0:"batch"},"remaining_code_logits":{0:"batch"}})

# Autoregressive talker with explicit KV cache. First export and verify prefill,
# then verify a one-token continuation using the returned cache.
talker = TalkerKVCache(model.talker, model.first).eval()
batch, prefix_len, dim = 1, 7, model.cfg.dim
heads, layers, head_dim = model.cfg.heads, model.cfg.layers, model.cfg.dim // model.cfg.heads
x0 = torch.randn(batch, prefix_len, dim)
pos0 = torch.arange(prefix_len, dtype=torch.long).unsqueeze(0)
mask0 = torch.ones(batch, 1, prefix_len, prefix_len, dtype=torch.bool).tril()
empty_k = torch.zeros(layers, batch, heads, 0, head_dim)
empty_v = torch.zeros_like(empty_k)
talker_session = export("talker_kv", talker, (x0,pos0,mask0,empty_k,empty_v),
       ["hidden","positions","attention_mask","past_key","past_value"],
       ["hidden_out","first_logits","present_key","present_value"],
       {"hidden":{1:"tokens"},"positions":{1:"tokens"},"attention_mask":{2:"tokens",3:"total_tokens"},
        "past_key":{3:"past_tokens"},"past_value":{3:"past_tokens"},
        "hidden_out":{1:"tokens"},"present_key":{3:"total_tokens"},"present_value":{3:"total_tokens"}})
with torch.no_grad():
    _, _, pk, pv = talker(x0,pos0,mask0,empty_k,empty_v)
x1 = torch.randn(batch,1,dim)
pos1 = torch.tensor([[prefix_len]],dtype=torch.long)
mask1 = torch.ones(batch,1,1,prefix_len+1,dtype=torch.bool)
with torch.no_grad():
    names = ["hidden_out","first_logits","present_key","present_value"]
    feed = {"hidden":x1.numpy(),"positions":pos1.numpy(),"attention_mask":mask1.numpy(),
            "past_key":pk.numpy(),"past_value":pv.numpy()}
    got = talker_session.run(names,feed)
    expected = talker(x1,pos1,mask1,pk,pv)
    step_error = max(float(np.max(np.abs(a-b.detach().numpy()))) for a,b in zip(got,expected))
    if step_error > 2e-3: raise RuntimeError(f"Talker ONNX KV continuation parity failed: {step_error}")
report["talker_onnx_step_max_abs_error"] = step_error

# Full native inference building blocks: prefix, frame embedding, handoff and
# autoregressive predictor KV cache.
text_ids = torch.randint(0, model.cfg.vocab, (1,12), dtype=torch.long)
text_len = torch.tensor([12], dtype=torch.long)
prefix_session = export("prefix_encoder", PrefixEncoder(model), (text_ids,text_len,ref,valid),
       ["text_ids","text_len","ref_codes","ref_valid"],["prefix_with_bos","prefix_len"],
       {"text_ids":{1:"text_tokens"},"ref_codes":{1:"reference_frames"},
        "ref_valid":{1:"reference_frames"},"prefix_with_bos":{1:"prefix_tokens"}})
frame_codes = torch.randint(0, model.cfg.codebook, (1,16), dtype=torch.long)
frame_session = export("frame_embedding", FrameEmbedding(model), (frame_codes,),
       ["frame_codes"],["frame_embedding"],{})
talker_hidden = torch.randn(1, model.cfg.dim)
handoff_session = export("handoff_projection", HandoffProjection(model), (talker_hidden,),
       ["talker_hidden"],["handoff"],{})
code = torch.randint(0, model.cfg.codebook, (1,), dtype=torch.long)
level_index = torch.tensor([0], dtype=torch.long)
predictor_embed_session = export("predictor_code_embedding", PredictorCodeEmbedding(model.pred_embed), (code,level_index),
       ["previous_code","level_index"],["predictor_embedding"],{})
pred = PredictorKVCache(model.predictor, model.heads).eval()
pred_dim = model.cfg.pred_dim
pred_heads = model.cfg.pred_heads
pred_layers = model.cfg.pred_layers
pred_head_dim = pred_dim // pred_heads
px = torch.randn(1,1,pred_dim)
ppos = torch.zeros((1,1),dtype=torch.long)
pmask = torch.ones((1,1,1,1),dtype=torch.bool)
pk0 = torch.zeros(pred_layers,1,pred_heads,0,pred_head_dim)
pv0 = torch.zeros_like(pk0)
pred_session = export("predictor_kv", pred, (px,ppos,pmask,pk0,pv0),
       ["hidden","positions","attention_mask","past_key","past_value"],
       ["all_head_logits","present_key","present_value"],
       {"past_key":{3:"past_tokens"},"past_value":{3:"past_tokens"},
        "attention_mask":{3:"total_tokens"},"present_key":{3:"total_tokens"},
        "present_value":{3:"total_tokens"}})
with torch.no_grad():
    _, ppk, ppv = pred(px,ppos,pmask,pk0,pv0)
px1 = torch.randn(1,1,pred_dim)
ppos1 = torch.ones((1,1),dtype=torch.long)
pmask1 = torch.ones((1,1,1,2),dtype=torch.bool)
with torch.no_grad():
    names = ["all_head_logits","present_key","present_value"]
    feed = {"hidden":px1.numpy(),"positions":ppos1.numpy(),"attention_mask":pmask1.numpy(),
            "past_key":ppk.numpy(),"past_value":ppv.numpy()}
    got = pred_session.run(names,feed)
    expected = pred(px1,ppos1,pmask1,ppk,ppv)
    step_error = max(float(np.max(np.abs(a-b.detach().numpy()))) for a,b in zip(got,expected))
    if step_error > 2e-3: raise RuntimeError(f"Predictor ONNX KV continuation parity failed: {step_error}")
report["predictor_onnx_step_max_abs_error"] = step_error

# Decoder consumes all 16 residual-FSQ codebooks and produces 24 kHz mono PCM.
decoder_codes = torch.randint(0, codec.cfg.codebook_size, (1,16,8), dtype=torch.long)
codec_wrapper = CodecDecoder(codec)
decoder_session = export("codec_decoder", codec_wrapper, (decoder_codes,),
       ["codec_codes"],["audio_24khz"],
       {"codec_codes":{2:"frames"},"audio_24khz":{1:"audio_samples"}})
with torch.no_grad():
    z_diag = codec.quantizer.decode(decoder_codes)
    x_diag = codec.decoder.convnext(codec.decoder.up(codec.decoder.transformer(codec.decoder.inp(z_diag))))
    mag_diag, phase_diag = codec.decoder.head(codec.decoder.norm(x_diag.transpose(1, 2))).float().transpose(1, 2).chunk(2, dim=1)
    spec_diag = torch.polar(mag_diag.clamp(max=12).exp(), phase_diag)
    frames_reference = torch.fft.irfft(spec_diag, codec_ops.N_FFT, dim=1, norm="backward") * codec_wrapper.window[None,:,None]
    real_diag = mag_diag.clamp(max=12).exp() * torch.cos(phase_diag)
    imag_diag = mag_diag.clamp(max=12).exp() * torch.sin(phase_diag)
    frames_manual = (torch.matmul(codec_wrapper.cos_basis, real_diag * codec_wrapper.irfft_weights[None,:,None]) -
                     torch.matmul(codec_wrapper.sin_basis, imag_diag * codec_wrapper.irfft_weights[None,:,None])) / codec_ops.N_FFT
    frames_manual = frames_manual * codec_wrapper.window[None,:,None]
    fft_error = float((frames_reference - frames_manual).abs().max())
    nframes = frames_reference.shape[2]
    out_len = (nframes - 1) * codec_ops.HOP + codec_ops.N_FFT
    fold_y = F.fold(frames_reference, (1,out_len), (1,codec_ops.N_FFT), stride=(1,codec_ops.HOP))[:,0,0]
    fold_env = F.fold(codec_wrapper.window.square()[None,:,None].expand(1,-1,nframes), (1,out_len),
                      (1,codec_ops.N_FFT), stride=(1,codec_ops.HOP))[:,0,0]
    conv_y = F.conv_transpose1d(frames_reference, codec_wrapper.overlap_kernel, stride=codec_ops.HOP)[:,0]
    conv_env = F.conv_transpose1d(torch.ones((1,1,nframes)), codec_wrapper.window.square().view(1,1,-1),
                                 stride=codec_ops.HOP)[:,0]
    overlap_error = float((fold_y - conv_y).abs().max())
    envelope_error = float((fold_env - conv_env).abs().max())
    print(f"CODEC DIAGNOSTICS irfft={fft_error:.8g} overlap={overlap_error:.8g} envelope={envelope_error:.8g}")
    reference_audio = codec.decode(decoder_codes)
    exported_audio = codec_wrapper(decoder_codes)
    codec_error = float((reference_audio - exported_audio).abs().max())
    if not np.isfinite(codec_error) or codec_error > 2e-3:
        raise RuntimeError(f"Codec decoder reference parity failed: max_abs_error={codec_error}")
report["codec_reference_max_abs_error"] = codec_error

# Compare the explicit-cache graph against the upstream Stack implementation,
# both for initial prefill and one-token incremental decoding.
with torch.no_grad():
    reference_cache = [{} for _ in model.talker.blocks]
    reference_hidden = model.talker(x0, pos0, mask=mask0, caches=reference_cache)
    wrapper_hidden, _, wrapper_k, wrapper_v = talker(x0,pos0,mask0,empty_k,empty_v)
    talker_prefill_error = float((reference_hidden - wrapper_hidden).abs().max())
    next_reference = model.talker(x1,pos1,mask=mask1, caches=reference_cache)
    next_wrapper, _, _, _ = talker(x1,pos1,mask1,wrapper_k,wrapper_v)
    talker_step_error = float((next_reference - next_wrapper).abs().max())
    if max(talker_prefill_error,talker_step_error) > 2e-3:
        raise RuntimeError(f"Talker KV cache reference parity failed: prefill={talker_prefill_error}, step={talker_step_error}")
report["talker_kv_reference_max_abs_error"] = {"prefill":talker_prefill_error,"step":talker_step_error}

with torch.no_grad():
    reference_pred_cache = [{} for _ in model.predictor.blocks]
    reference_pred = model.predictor(px,ppos,mask=pmask,caches=reference_pred_cache)
    wrapper_pred, wrapper_pk, wrapper_pv = pred(px,ppos,pmask,pk0,pv0)
    pred_prefill_error = float((torch.stack([h(reference_pred) for h in model.heads],dim=1)-wrapper_pred).abs().max())
    reference_pred_step = model.predictor(px1,ppos1,mask=pmask1,caches=reference_pred_cache)
    wrapper_pred_step, _, _ = pred(px1,ppos1,pmask1,wrapper_pk,wrapper_pv)
    pred_step_error = float((torch.stack([h(reference_pred_step) for h in model.heads],dim=1)-wrapper_pred_step).abs().max())
    if max(pred_prefill_error,pred_step_error) > 2e-3:
        raise RuntimeError(f"Predictor KV cache reference parity failed: prefill={pred_prefill_error}, step={pred_step_error}")
report["predictor_kv_reference_max_abs_error"] = {"prefill":pred_prefill_error,"step":pred_step_error}

# End-to-end Android inference smoke test: text -> prefix -> talker KV -> predictor
# KV -> frame embedding -> codec PCM. One frame is sufficient to validate every
# graph boundary and cache tensor layout without making CI synthesize a long clip.
smoke_text = "merhaba"
smoke_ids = [TEXT_INDEX[ch] for ch in smoke_text if ch in TEXT_INDEX]
if not smoke_ids:
    raise RuntimeError("No supported tokens in Android pipeline smoke text")
prefix_values = prefix_session.run(
    ["prefix_with_bos", "prefix_len"],
    {"text_ids": np.asarray([smoke_ids], dtype=np.int64),
     "text_len": np.asarray([len(smoke_ids)], dtype=np.int64),
     "ref_codes": ref.cpu().numpy().astype(np.int64),
     "ref_valid": valid.cpu().numpy().astype(np.bool_)})
prefix_hidden_np, prefix_len_np = prefix_values
prefix_count = int(prefix_len_np.reshape(-1)[0])
cfg = model.cfg
talker_head_dim = cfg.dim // cfg.heads
talker_empty = np.zeros((cfg.layers, 1, cfg.heads, 0, talker_head_dim), dtype=np.float32)
prefix_mask_np = np.tril(np.ones((1, 1, prefix_count, prefix_count), dtype=np.bool_))
talker_values = talker_session.run(
    ["hidden_out", "first_logits", "present_key", "present_value"],
    {"hidden": prefix_hidden_np.astype(np.float32),
     "positions": np.arange(prefix_count, dtype=np.int64).reshape(1, -1),
     "attention_mask": prefix_mask_np,
     "past_key": talker_empty, "past_value": talker_empty})
talker_hidden_np, first_logits_np, talker_k_np, talker_v_np = talker_values
first_code = int(np.argmax(first_logits_np[0, -1]))
if first_code >= cfg.codebook:
    raise RuntimeError("Android pipeline smoke test produced EOS before its first audio frame")
handoff_np = handoff_session.run(
    ["handoff"], {"talker_hidden": talker_hidden_np[:, -1, :].astype(np.float32)})[0]
pred_head_dim = cfg.pred_dim // cfg.pred_heads
pred_empty = np.zeros((cfg.pred_layers, 1, cfg.pred_heads, 0, pred_head_dim), dtype=np.float32)
pred_values = pred_session.run(
    ["all_head_logits", "present_key", "present_value"],
    {"hidden": handoff_np.reshape(1, 1, cfg.pred_dim).astype(np.float32),
     "positions": np.zeros((1, 1), dtype=np.int64),
     "attention_mask": np.ones((1, 1, 1, 1), dtype=np.bool_),
     "past_key": pred_empty, "past_value": pred_empty})
_, pred_k_np, pred_v_np = pred_values
pred_len = 1
frame_codes_np = np.zeros((1, 16), dtype=np.int64)
frame_codes_np[0, 0] = first_code
for level in range(15):
    embedding_np = predictor_embed_session.run(
        ["predictor_embedding"],
        {"previous_code": np.asarray([frame_codes_np[0, level]], dtype=np.int64),
         "level_index": np.asarray([level], dtype=np.int64)})[0]
    total = pred_len + 1
    logits_np, next_k_np, next_v_np = pred_session.run(
        ["all_head_logits", "present_key", "present_value"],
        {"hidden": embedding_np.reshape(1, 1, cfg.pred_dim).astype(np.float32),
         "positions": np.asarray([[pred_len]], dtype=np.int64),
         "attention_mask": np.ones((1, 1, 1, total), dtype=np.bool_),
         "past_key": pred_k_np, "past_value": pred_v_np})
    frame_codes_np[0, level + 1] = int(np.argmax(logits_np[0, level, 0]))
    pred_k_np, pred_v_np, pred_len = next_k_np, next_v_np, total
frame_embedding_np = frame_session.run(
    ["frame_embedding"], {"frame_codes": frame_codes_np})[0]
talker_total = prefix_count + 1
talker_step = talker_session.run(
    ["hidden_out", "first_logits", "present_key", "present_value"],
    {"hidden": frame_embedding_np.reshape(1, 1, cfg.dim).astype(np.float32),
     "positions": np.asarray([[prefix_count]], dtype=np.int64),
     "attention_mask": np.ones((1, 1, 1, talker_total), dtype=np.bool_),
     "past_key": talker_k_np, "past_value": talker_v_np})
if not all(np.isfinite(value).all() for value in talker_step[:2]):
    raise RuntimeError("Android talker KV continuation produced invalid values")
audio_np = decoder_session.run(
    ["audio_24khz"],
    {"codec_codes": frame_codes_np.reshape(1, 16, 1)})[0]
if audio_np.size == 0 or not np.isfinite(audio_np).all():
    raise RuntimeError("Android pipeline smoke test produced invalid PCM audio")
report["android_pipeline_smoke"] = {
    "text": smoke_text,
    "frames": 1,
    "pcm_samples": int(audio_np.size),
    "sample_rate": 24000,
    "finite_pcm": True,
    "first_frame_embedding_values": int(frame_embedding_np.size),
}

report["model_config"] = vars(model.cfg)
report["codec_config"] = vars(codec.cfg)
report["android_ready"] = len(report["exports"]) == 9
(OUT/"text-frontend.json").write_text(json.dumps({"char_to_id": TEXT_INDEX, "separator_id": TEXT_SEP, "normalization": "NFC; Turkish I/İ mapping; lowercase; collapse whitespace"}, ensure_ascii=False, indent=2), encoding="utf-8")
(OUT/"export-report.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
if not report["android_ready"]:
    raise SystemExit("Incomplete Yazgi ONNX pack")
