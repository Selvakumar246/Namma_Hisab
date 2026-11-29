# Third-Party Notices and Model Inventory

NammaHisab uses the following offline open-source runtime and pretrained AI models. Large model weights are stored outside the APK and downloaded or imported on first launch.

## 1. Inference Runtime
- **Sherpa-ONNX Android AAR (`v2.0.3`)**
  - File: `android/app/libs/sherpa-onnx-2.0.3.aar`
  - Size: `52,411,426` bytes
  - Source: https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3
  - License: Apache License 2.0

## 2. Keyword Spotting Model
- **Sherpa-ONNX English Zipformer INT8 KWS (`sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01`)**
  - Source: https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models
  - License: Apache License 2.0 (per model `README.md`)
  - Licensing Note: Trained on GigaSpeech XL; weights are distributed under Apache 2.0, while GigaSpeech dataset terms apply to the underlying training corpus.
  - Files & SHA-256:
    - `kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` (`4,807,159` bytes): `1e721676515bcd42a186979733981213c66c80db680e1cc582dfedf3be76e678`
    - `kws/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` (`277,985` bytes): `e40ff43297abe815e8898494c17e71bba2152d9d40fa3eb803f75d0f7533329a`
    - `kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx` (`163,380` bytes): `eae9da0c7e1e6c6a3f4cc42d167899c388f6c6701b94cb96320e4f55df79624c`
    - `kws/tokens.txt` (`5,006` bytes): `fd2ded4050a55d2b1578870ba8697d02371980217806b7558bd0a5cc60f3ba53`
    - `kws/bpe.model` (`244,837` bytes): `c8a2a0129c4ab8e463164c142f82d25649661b122c8cd0b7aab5c9e80b90ad24`

## 3. Speaker Verification Model
- **CAM++ (`3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx`)**
  - Source: https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models
  - License: Apache License 2.0 (3D-Speaker)
  - Licensing Note: Exported from Alibaba DAMO Academy's 3D-Speaker project; verify upstream 3D-Speaker model card if redistributing weights separately.
  - File & SHA-256:
    - `speaker/campplus.onnx` (`28,281,139` bytes): `e6af4d4c444f3dab01d991bb9b7d5af98eb979e329f6c8880a19d5553561ed25`

## 4. Voice Activity Detection Model
- **Silero VAD (`silero_vad.onnx`)**
  - Source: https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx
  - License: MIT License (Silero Team)
  - File & SHA-256:
    - `vad/silero_vad.onnx` (`643,854` bytes): `9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6`

## 5. Speech Recognition Model
- **Whisper Base Multilingual INT8 (`sherpa-onnx-whisper-base`)**
  - Source: https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models
  - License: MIT License (OpenAI Whisper)
  - Files & SHA-256:
    - `whisper/base-encoder.int8.onnx` (`29,120,534` bytes): `0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11`
    - `whisper/base-decoder.int8.onnx` (`130,672,026` bytes): `9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d`
    - `whisper/base-tokens.txt` (`816,730` bytes): `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126`
