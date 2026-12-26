#!/usr/bin/env bash
# Builds the four programs the app runs and puts them in native/out/<abi>.
# Usage: scripts/build-native.sh [arm64-v8a|armeabi-v7a|x86_64]
#
# Needs ANDROID_NDK_HOME, Go, Rust (with the Android target), CMake and Ninja,
# and the openai-go and openai-cli repositories checked out next to this one.
set -euo pipefail
abi=${1:-arm64-v8a}
here=$(cd "$(dirname "$0")/.." && pwd)
repos=$(cd "$here/../.." && pwd)
work=${CODEXMOBILE_WORK:-$here/native/build}
llama_tag=b13723
api=28
tc=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin

# The Vivo Y12s (Helio P35, Cortex-A53) is plain armv8.0: no dot product or fp16.
case $abi in
  arm64-v8a)   goarch=arm64 rust=aarch64-linux-android clang=aarch64-linux-android$api march=armv8-a ;;
  armeabi-v7a) goarch=arm rust=armv7-linux-androideabi clang=armv7a-linux-androideabi$api march= ;;
  x86_64)      goarch=amd64 rust=x86_64-linux-android clang=x86_64-linux-android$api march= ;;
  *) echo "unknown ABI: $abi" >&2; exit 2 ;;
esac
cc=$tc/$clang-clang
out=$here/native/out/$abi
mkdir -p "$out" "$work"

go_build() { # dir package output
  (cd "$1" && CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=7 CC=$cc \
    go build -trimpath -ldflags="-s -w" -o "$out/$3" "$2")
}
go_build "$here/native/bridge" . libbridge.so
# The workspace makes the CLI use the openai-go checkout instead of the published module.
cat > "$work/go.work" <<W
go 1.26.0
use $repos/openai-cli-agentic-ai-chatgpt-
use $repos/openai-go-agentic-ai-chatgpt-
W
GOWORK=$work/go.work go_build "$repos/openai-cli-agentic-ai-chatgpt-" ./cmd/openai libopenai_cli.so

var=${rust//-/_}
export "CC_$var=$cc" "AR_$var=$tc/llvm-ar" "CARGO_TARGET_$(echo "$var" | tr a-z A-Z)_LINKER=$cc"
target=${CARGO_TARGET_DIR:-$work/rust}
(cd "$here/native/codex-tools" && CARGO_TARGET_DIR=$target cargo build --locked --release --target "$rust")
cp "$target/$rust/release/codex-tools" "$out/libcodex_tools.so"

llama=$work/llama.cpp-$llama_tag
[ -d "$llama" ] || git clone -q --depth 1 --branch "$llama_tag" https://github.com/ggml-org/llama.cpp "$llama"
# x86_64 is only for the emulator: stay within the Android x86_64 baseline (SSE4.2).
simd=()
[ "$abi" = x86_64 ] && simd=(-DGGML_AVX=OFF -DGGML_AVX2=OFF -DGGML_FMA=OFF -DGGML_F16C=OFF -DGGML_BMI2=OFF)
cmake -S "$llama" -B "$work/llama-$abi" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-$api -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
  -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=$march "${simd[@]}" -DGGML_OPENMP=OFF \
  -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_APP=OFF \
  -DLLAMA_USE_PREBUILT_UI=OFF -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -s" > "$work/llama-$abi.log"
ninja -C "$work/llama-$abi" llama-server | tail -n 1
cp "$work/llama-$abi/bin/llama-server" "$out/libllama_server.so"
ls -l "$out"
