# EMA Lightning models

The assistant's voice is [EMA Lightning](https://github.com/canberk7/ema-lightning) (Turkish TTS,
Apache-2.0, code and weights) run on the phone with ONNX Runtime. Its three stages live in
`app/src/main/assets/ema/` (Git LFS):

| File | Stage | In | Out |
|---|---|---|---|
| `text.ort` | text | letter ids `[1, L]` | features `[1, L, d]`, durations in frames `[1, L]` |
| `sound.ort` | four flow steps | features, durations, word of each letter, word start, frame timeline, noise `[1, 4, T, 64]` | latents `[1, T, 64]` at 25 Hz |
| `decoder.ort` | decoder | latents `[1, 64, T]` | audio `[1, T * 1920]` at 48 kHz |

The text frontend, the frame timeline and windowed decoding are in Kotlin:
`speech/EmaText.kt` and `speech/EmaTts.kt`.

## Re-export

`export_onnx.py` exports the stages from the PyTorch package (batch 1, dynamic lengths), checks
ONNX Runtime's output against PyTorch on one sentence and prints CPU timings.

```sh
python3.12 -m venv venv
./venv/bin/pip install ema-lightning onnx onnxruntime onnxscript
./venv/bin/python export_onnx.py out/
./venv/bin/python optimize.py out/ ../../app/src/main/assets/ema/
```

The legacy exporter (`dynamo=False`, opset 18) is used; it has no `expm1`, so the script replaces
it with `exp(x) - 1`. `optimize.py` needs the same ONNX Runtime version as
`app/build.gradle.kts`. After replacing the models, bump `MODEL_VERSION` in `EmaTts.kt` so phones
drop the phrases they kept in the old voice.

Exported from ema-lightning 1.1.2 with torch 2.16: the largest difference to PyTorch was 5e-5 in
the audio.
