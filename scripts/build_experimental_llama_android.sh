#!/usr/bin/env bash
# Explicit developer-only build. Never invoked by normal CI or the application.
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd)"
pin=d3146f2b56c2db4711ac8391871c9e529d1946d7
src="${1:?Usage: bash scripts/build_experimental_llama_android.sh /path/to/llama.cpp /path/to/ndk}"
ndk="${2:?Android NDK path required}"
src="$(cd "$src" && pwd)"
ndk="$(cd "$ndk" && pwd)"
test "$(git -C "$src" rev-parse HEAD)" = "$pin"
test -z "$(git -C "$src" status --porcelain --untracked-files=all)"
test -f "$ndk/build/cmake/android.toolchain.cmake"
out="$repo/third_party/markor/app/build/dpks-llama"
rm -f "$out/jniLibs/arm64-v8a/libdpks_llama.so" "$out/assets/dpks-llama-revision.txt"
cmake -S "$repo/third_party/markor/app/src/flavorAtest/cpp/llama" -B "$out/native" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
    -DLLAMA_SOURCE="$src" -DCMAKE_LIBRARY_OUTPUT_DIRECTORY="$out/jniLibs/arm64-v8a"
cmake --build "$out/native" --target dpks_llama --parallel 2
test -f "$out/jniLibs/arm64-v8a/libdpks_llama.so"
mkdir -p "$out/assets"
cp "$src/LICENSE" "$out/assets/dpks-llama-LICENSE.txt"
printf '%s\n' "$pin" > "$out/assets/dpks-llama-revision.txt"
printf 'Experimental native adapter built; use -PdpksLocalGeneration=true for a separate unsigned candidate.\n'
