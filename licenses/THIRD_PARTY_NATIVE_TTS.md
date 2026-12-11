# Native speech runtime third-party notices

- **PocketTTS.cpp**: vendored from the PocketTTS.cpp implementation included in Pocket TTS Android Engine; see `vendor/pockettts/LICENSE`.
- **Pocket TTS Android Engine JNI bridge**: adapted from `The-unknown-Shadowman/PocketTTS-Android-Engine` at commit `a018128eac468b0387f4f2fb39bad89b84ba5af3`; MIT license text is in `vendor/pockettts/ANDROID_ENGINE_LICENSE`.
- **ONNX Runtime Android 1.20.0**: downloaded from the Maven Central Android AAR at build preparation time; Microsoft ONNX Runtime license and notices apply.
- **SentencePiece 0.2.1**: fetched by CMake from Google SentencePiece; Apache License 2.0.
- **dr_libs**: fetched by CMake from mackron/dr_libs at commit `50bb723e6a459dbb781e26cefee4fd9ca6714d6a`; upstream license applies.
- **Pocket TTS Turkish model and synthetic male_1 voice**: CC BY 4.0, attributed in `licenses/pocket-tts-turkish-CC-BY-4.0.txt` and `licenses/pocket-tts-turkish-voice-attribution.md`.

Upstream references:
- https://github.com/The-unknown-Shadowman/PocketTTS-Android-Engine
- https://github.com/VolgaGerm/PocketTTS.cpp
- https://github.com/microsoft/onnxruntime
- https://github.com/google/sentencepiece
- https://github.com/mackron/dr_libs
- https://huggingface.co/wite-tech/pocket-tts-turkish
