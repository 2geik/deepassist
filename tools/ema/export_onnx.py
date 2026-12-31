"""Export EMA Lightning's three stages to ONNX (batch 1, dynamic lengths) and check them against PyTorch."""
import os
import sys
import time

import numpy as np
import torch
import torch.nn as nn

from ema_lightning import EMA

OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)
torch.set_grad_enabled(False)
torch.expm1 = lambda x: torch.exp(x) - 1  # the legacy exporter has no expm1; same value for these inputs

tts = EMA(device="cpu")
eng = tts._engine
model, decoder = eng.model, eng.decoder


class TextStage(nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, ids):
        mask = ids != 0
        h, dur = self.m.text_stage(ids, mask)
        return h, dur


class SoundStage(nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, h, dur, cw, wstart, fw, fp, noise):
        mask = torch.ones_like(cw, dtype=torch.bool)
        fmask = torch.ones_like(fw, dtype=torch.bool)
        return self.m.sound_stage(h, dur, mask, cw, wstart, fw, fp, fmask, noise)


class Decode(nn.Module):
    def __init__(self, d):
        super().__init__()
        self.d = d

    def forward(self, z):
        return self.d(z, None)


# A real piece, prepared exactly as the engine does
text = tts._frontend("Zeytin ağacı, kireçli, taşlı ve kurak topraklarda iyi yetişen, kanaatkâr bir bitkidir.")
piece = eng.piece(text, 0.0, 7)
eng.plan([piece], 1.0)
eng.think([piece])
L, T = piece.letters, piece.frames
ids = piece.ids[None]
h_ref, dur_ref = model.text_stage(ids, ids != 0)
noise = eng.noise(piece)[None]
args_sound = (piece.h[None], piece.dur[None], piece.cw[None], piece.wstart[None],
              piece.fw[None], piece.fp[None], noise)
lat_ref = SoundStage(model)(*args_sound)
audio_ref = Decode(decoder)(lat_ref.transpose(1, 2))
print(f"text {text!r}\nletters {L} frames {T} audio {audio_ref.shape[-1] / 48000:.2f}s")

common = dict(opset_version=18, do_constant_folding=True, dynamo=False)
torch.onnx.export(TextStage(model), (ids,), f"{OUT}/text.onnx", input_names=["ids"],
                  output_names=["h", "dur"], dynamic_axes={"ids": {1: "L"}, "h": {1: "L"}, "dur": {1: "L"}}, **common)
torch.onnx.export(SoundStage(model), args_sound, f"{OUT}/sound.onnx",
                  input_names=["h", "dur", "cw", "wstart", "fw", "fp", "noise"], output_names=["latents"],
                  dynamic_axes={"h": {1: "L"}, "dur": {1: "L"}, "cw": {1: "L"}, "wstart": {1: "L"},
                                "fw": {1: "T"}, "fp": {1: "T"}, "noise": {2: "T"}, "latents": {1: "T"}}, **common)
torch.onnx.export(Decode(decoder), (lat_ref.transpose(1, 2),), f"{OUT}/decoder.onnx", input_names=["z"],
                  output_names=["audio"], dynamic_axes={"z": {2: "T"}, "audio": {1: "S"}}, **common)
for f in ("text", "sound", "decoder"):
    print(f, f"{os.path.getsize(f'{OUT}/{f}.onnx') / 1e6:.1f} MB")

import onnxruntime as ort  # noqa: E402

for threads in (1, 4):
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    s_text = ort.InferenceSession(f"{OUT}/text.onnx", so)
    s_sound = ort.InferenceSession(f"{OUT}/sound.onnx", so)
    s_dec = ort.InferenceSession(f"{OUT}/decoder.onnx", so)
    h, dur = s_text.run(None, {"ids": ids.numpy()})
    feeds = dict(zip(["h", "dur", "cw", "wstart", "fw", "fp", "noise"], [a.numpy() for a in args_sound]))
    lat = s_sound.run(None, feeds)[0]
    audio = s_dec.run(None, {"z": lat.transpose(0, 2, 1)})[0]
    if threads == 1:
        print("max diff h", np.abs(h - h_ref.numpy()).max(), "dur", np.abs(dur - dur_ref.numpy()).max(),
              "latents", np.abs(lat - lat_ref.numpy()).max(), "audio", np.abs(audio - audio_ref.numpy()).max())
    secs = audio.shape[-1] / 48000
    for name, fn in (("text", lambda: s_text.run(None, {"ids": ids.numpy()})),
                     ("sound", lambda: s_sound.run(None, feeds)),
                     ("decoder", lambda: s_dec.run(None, {"z": lat.transpose(0, 2, 1)})),
                     ("decoder 1s window", lambda: s_dec.run(None, {"z": lat[:, :33].transpose(0, 2, 1)}))):
        fn()
        t0 = time.perf_counter()
        for _ in range(5):
            fn()
        ms = (time.perf_counter() - t0) / 5 * 1000
        print(f"onnx {threads} thread(s) {name}: {ms:.1f} ms")
    print(f"audio {secs:.2f} s")
