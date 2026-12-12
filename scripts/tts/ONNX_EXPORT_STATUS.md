# Yazgi ONNX export smoke stage
# This file exists to make the model-export pipeline reproducible and triggerable.
The exporter is scripts/tts/export_onnx.py. It creates voice conditioning, code predictor,
and codec decoder ONNX graphs, then checks them with ONNX Runtime against PyTorch.
A full Android model pack is not declared ready until the autoregressive talker and
text frontend are also exported and end-to-end waveform parity is verified.
