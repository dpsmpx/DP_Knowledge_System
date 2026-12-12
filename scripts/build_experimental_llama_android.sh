#!/usr/bin/env bash
# Explicit experimental build, optionally invoked by the gated native CI smoke.
# Never invoked by the application or ordinary release packaging.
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
# Never reuse a CMake cache configured with another compiler/NDK/revision.
rm -rf "$out/native" "$out/staging"
rm -f "$out/jniLibs/arm64-v8a/libdpks_llama.so" "$out/assets/dpks-llama-revision.txt" \
    "$out/assets/dpks-llama-sha256.txt" "$out/NATIVE_EVIDENCE.json"
mkdir -p "$out/staging"
readelf=""
for candidate in "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
    if [ -x "$candidate" ]; then readelf="$candidate"; break; fi
done
test -n "$readelf"
strip="$(dirname "$readelf")/llvm-strip"
test -x "$strip"
cmake -S "$repo/third_party/markor/app/src/flavorAtest/cpp/llama" -B "$out/native" \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DLLAMA_SOURCE="$src" -DCMAKE_LIBRARY_OUTPUT_DIRECTORY="$out/staging"
cmake --build "$out/native" --target dpks_llama --parallel 2
test -f "$out/staging/libdpks_llama.so"
# Strip before auditing so the verified bytes can be preserved in the APK.
"$strip" --strip-unneeded "$out/staging/libdpks_llama.so"
python3 "$repo/scripts/ci_verify_experimental_llama.py" --elf "$out/staging/libdpks_llama.so" \
    --readelf "$readelf" > "$out/NATIVE_EVIDENCE.json"
mkdir -p "$out/assets" "$out/jniLibs/arm64-v8a"
cp "$src/LICENSE" "$out/assets/dpks-llama-LICENSE.txt"
mv "$out/staging/libdpks_llama.so" "$out/jniLibs/arm64-v8a/libdpks_llama.so"
sha256sum "$out/jniLibs/arm64-v8a/libdpks_llama.so" | cut -d ' ' -f1 > "$out/assets/dpks-llama-sha256.txt"
# Write the revision last: a failed prior step cannot leave a usable stamp.
printf '%s\n' "$pin" > "$out/assets/dpks-llama-revision.txt"
printf 'Experimental native adapter built; use -PdpksLocalGeneration=true for a separate debug-signed candidate.\n'
