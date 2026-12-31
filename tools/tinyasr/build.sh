#!/bin/bash
# Builds the speech recognizer for the app: the native library into app/src/main/jniLibs and the Turkish model
# into app/src/main/assets/tinyasr. Needed only to update them; both are in the repository. See README.md.
#
#   tools/tinyasr/build.sh          # for the phone
#   tools/tinyasr/build.sh --host   # also for this computer (tools/tinyasr/build/host), for LocalSttAudioTest
set -euo pipefail

REPO=https://github.com/dkaraush/tinyasr.git
COMMIT=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
MODEL=tr-az

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
SRC="$HERE/build/tinyasr"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$HOME/Library/Android/sdk/ndk/27.0.12077973}"

if [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" != "$COMMIT" ]; then
  # Only the sources and this model: the whole repository is over 1 GB
  mkdir -p "$SRC"
  git -C "$SRC" init -q
  git -C "$SRC" remote add origin "$REPO" 2>/dev/null || true
  git -C "$SRC" sparse-checkout set --no-cone /Cargo.toml /LICENSE /README.md /include /src "/models/$MODEL.tzf.gz" /models/silero_vad.onnx.gz
  git -C "$SRC" fetch -q --depth 1 --filter=blob:none origin "$COMMIT"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
fi

# Our module on top of the pinned sources
git -C "$SRC" checkout -q -- src/lib.rs
cp "$HERE/turn.rs" "$SRC/src/turn.rs"
perl -0pi -e 's/\nmod vad;/\nmod turn;\nmod vad;/ and s/\npub use session::Session;/\npub use session::Session;\npub use turn::{Bias, Ear, FRAME, Workers};/ or die "lib.rs changed\n"' "$SRC/src/lib.rs"

cd "$HERE/jni"
export CARGO_TARGET_DIR="$HERE/build/target"
# 16 KB pages: required by newer phones
RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384" cargo ndk -t arm64-v8a -P 26 -o "$ROOT/app/src/main/jniLibs" build --release
if [ "${1:-}" = "--host" ]; then
  cargo build --release
  mkdir -p "$HERE/build/host"
  for lib in "$CARGO_TARGET_DIR/release/"libtinyasr_jni.{dylib,so}; do
    [ -f "$lib" ] && cp "$lib" "$HERE/build/host/"
  done
fi

ASSETS="$ROOT/app/src/main/assets/tinyasr"
mkdir -p "$ASSETS"
gunzip -c "$SRC/models/$MODEL.tzf.gz" > "$ASSETS/$MODEL.tzf"
gunzip -c "$SRC/models/silero_vad.onnx.gz" > "$ASSETS/silero_vad.onnx"
ls -l "$ASSETS" "$ROOT/app/src/main/jniLibs/arm64-v8a"
