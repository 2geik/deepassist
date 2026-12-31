# TinyASR, the speech recognizer

The assistant listens with [TinyASR](https://github.com/dkaraush/tinyasr) (Telegram; code and models
Apache-2.0, see `LICENSE`), run on the phone by its own Rust library. Voice activity detection is
[Silero VAD](https://github.com/snakers4/silero-vad) (MIT).

| File | What | Size |
|---|---|---|
| `app/src/main/assets/tinyasr/tr-az.tzf` | recognizer for Turkish (and Azerbaijani), int4 | 37 MB |
| `app/src/main/assets/tinyasr/silero_vad.onnx` | speech or silence | 2 MB |
| `app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so` | the library with our JNI layer | 0.9 MB |

The models are in Git LFS and stored uncompressed in the APK: the library maps them from there, so
there is no second copy on disk. Only arm64 is built; on other processors the app uses Android's own
recognizer.

## Rebuild

Needs Rust with the `aarch64-linux-android` target, `cargo-ndk` and the Android NDK.

```sh
tools/tinyasr/build.sh          # library and models into app/
tools/tinyasr/build.sh --host   # also for this computer, for LocalSttAudioTest
```

`build.sh` fetches the pinned commit, adds `turn.rs` and builds `jni/`. To update TinyASR, change
`COMMIT` in it.

## How it is used

`turn.rs` is the only change to the library. Its own live session runs a streaming pass all the time
and up to three full passes at every pause, too much for a cheap phone that also speaks with an
on-device voice. Here the app decides when to decode, and each decode is one full-context pass:

- `speech/ListenPlan.kt`: when to decode and when the user is done. In silence only the voice
  detector runs; a pause of 0.24 s decodes what was said; drafts for the screen take at most a quarter
  of the time; while the assistant speaks, only the last seconds are decoded, on the slow cores.
- `speech/TurnEnd.kt`: how long a silence ends the request. The Turkish model has no end-of-turn
  head, so this goes by the end mark and the last word: 1 s after "Saat kaç?", 2.5 s after "Murat'a".
- `speech/ExpectedWords.kt`: app names and the people called most, which the search leans towards.
- `speech/TinyAsr.kt`: loading, threads, and giving the memory back 5 minutes after a session.

## Measured (2026-12-31)

Word error rate on Turkish FLEURS (dev): TinyASR 9.8 %, Meta Muse Voice Transcribe 9.6 % on the same
30 recordings; TinyASR 9.0 % on 100. Expected names cut the errors in 18 synthetic requests with names
from 17.9 % to 12.5 % and left FLEURS as it was (8.7 % and 8.8 %).

On the user's phone (2 x A75 + 6 x A55, no i8mm): 4.9 times real time on the two fast cores, 4.1 on
four slow ones; 4 threads on any cores are 6.3 times but use half as much processor again. Loading takes
about 1 s. A bare test program with the recognizer loaded takes 59 MB, 80 to 92 MB at the peak of a decode; in
the app, releasing it gave back 35 MB (measured on the emulator). A request of 3 s is decoded in 0.4 to 0.5 s, within the silence that ends
it. While the assistant read out an answer for 25 s, its own voice caused 0.8 s of decoding and no
false barge-in.

To run the whole listening path over recordings on this computer:

```sh
STT_AUDIO=/path/to/wavs ./gradlew testDebugUnitTest --rerun --tests '*LocalSttAudioTest*'
```
