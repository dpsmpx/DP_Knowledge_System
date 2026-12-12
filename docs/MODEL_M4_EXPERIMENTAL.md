# M4 — experimental native generation (not yet accepted)

Scope: real CPU token generation using upstream [llama.cpp pinned commit](https://github.com/ggml-org/llama.cpp/tree/d3146f2b56c2db4711ac8391871c9e529d1946d7).
Only the two existing catalog SHA-pinned single-file Qwen3 0.6B Q4_K_M/Q8_0
weights are eligible. No automatic download; other weights remain shelf-only.
The normal APK does not contain llama.cpp. No change to default CI, signed
release, model policy, or 44-library APK gate.

## Manual separate candidate
Obtain the upstream repository at the exact revision and a compatible Android
NDK (r28 or newer recommended). Install CMake and Ninja as needed. From the
DPKS checkout, after any Gradle clean:
```bash
git clone https://github.com/ggml-org/llama.cpp /tmp/dpks-llama-source
git -C /tmp/dpks-llama-source checkout --detach d3146f2b56c2db4711ac8391871c9e529d1946d7
bash scripts/build_experimental_llama_android.sh /tmp/dpks-llama-source "$ANDROID_NDK_HOME"
cd third_party/markor
./gradlew :app:assembleFlavorAtestDebug -PdpksLocalGeneration=true
```
The script requires a clean pinned checkout, builds a single CPU arm64-v8a
JNI adapter and copies the upstream MIT license and revision to the optional
assets. It does not publish an APK. Do not pass the resulting APK through
the ordinary release process: it has a new native component and requires
a separate ABI, dependency, notice, size, security and device audit.
ARM64 compilation and packaging succeeded for `35c766d6` in [Android CI](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/47577780123).

## User scenario and limits
Model manager → installed eligible GGUF → package actions → experimental
local generation → confirm → choose EN, RU, insufficient evidence or
instruction-in-source synthetic case. No user note content or arbitrary
prompt crosses the Binder boundary. Debug build, API 28+, ARM64 process only; app
must be foreground/unlocked. Model FD is read-only and the isolated worker
re-hashes its full bytes before loading through the same FD. File is
content-addressed; privileged external in-place writes are outside this
guarantee. The worker uses at least weight size plus 768 MiB available RAM
as a conservative preflight, not a measured peak. 512 prompt tokens,
128 generated tokens, 1024 context, two CPU threads, 180 s process
watchdog and 190 s client timeout. Stop on EOS or report token limit
as incomplete; invalid UTF-8 or malformed response is refused. No fallback
to cloud. Cancel/background/death exits the isolated process. Report load,
first generated token, generation time and citation syntax plus a narrow
expected-string check; no factuality or prompt-injection guarantee.

## Device acceptance matrix — NOT RUN
- Compile pinned NDK adapter and verify exact artifact SHA, dependencies,
  native ABI, ELF and 16 KiB page alignment, MIT notices and APK size.
- Ordinary no-model/no-network candidate still runs with backend disabled.
- On actual Android ARM64 test both Qwen3 variants, each fixed fixture,
  verified token generation, EOS and limit, UTF-8, numeric timings.
- Wrong SHA/length, wrong role, unapproved weight, insufficient memory,
  cancel, background/lock, process death, repeated start, no network,
  no private files and no journal change. Verify real FD access and
  upstream FILE* ownership behavior on target Android.
- Compare exact prompts, token counts, answer and latency against desktop
  same pinned llama.cpp/weights; measure RAM, thermal and sustained CPU.
- Only after native/device acceptance design source-selection, consent,
  fresh source rechecks, prompt escaping and user-facing local chat.
No claim of arbitrary GGUF compatibility, real model results, or M4 completion.

## Independent M5 extension
The same opt-in native binary and isolated process also implement a
distinct fixed-pair reranking operation for pinned Qwen3 Reranker
weights. See [MODEL_M5_EXPERIMENTAL.md](MODEL_M5_EXPERIMENTAL.md).
Generation and ranking requests have separate role/digest checks and
result formats. The default APK still excludes the native binary.

## Native build acceptance follow-up
Generated library and notices are variant-specific flavorAtestDebug
sources. Release overrides both BuildConfig and manifest enablement
to false even when the opt-in property is supplied. The build script
clears stale CMake state, uses portable ARMv8-A CPU, checks ELF64
AArch64, 16KiB LOAD alignment, dynamic dependencies and JNI exports,
and stamps the input ELF digest. Gradle rejects a changed input ELF.
The existing Android workflow runs an additional smoke only for
native-source-changing HEAD commits or explicit experimental_llama
dispatch. Ordinary APK is checked/uploaded first. Separate experimental
APK inventory/ELF/notice audit and artifact, never a release.
No weights or inference in CI. Physical device acceptance still NOT RUN.
Pinned source src/llama-mmap.cpp uses owns_fp(false) for FILE*, so the
adapter retains its caller-owned FILE through model lifetime.

## Compile result and packaging correction
At 1c857b5 Android run 47574556532 compiled and linked the exact pinned
ARM64 backend and passed the prepackage ELF gate. Ordinary APK build,
privacy and 44 JNI libraries also passed. Experimental APK inventory
failed; merge assets/JNI tasks stayed UP-TO-DATE. The new configuration
uses the existing flavorAtest source set and disables release variants
entirely when the experimental flag is on (release remains available
with flag off). The NDK strips before auditing; AGP preserves the
verified adapter bytes. APK verification compares exact digest and
reports missing/extra library names. Ordinary APK additionally rejects
experimental notices and adapter. Packaging was confirmed in run 47577780123. Execution with weights on a phone remains open.
