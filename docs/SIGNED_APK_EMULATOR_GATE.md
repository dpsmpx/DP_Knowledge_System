# Release gate: signed DPKS APK install and cold launch

Refer to [the current signing allowlist](GITHUB_RELEASE_UPDATES.md). The main branch merge runs Python CI. The signed installation test requires a separate authorized signing run. The two debug artifacts from #318 are outside this gate.

Status: **automated signed-emulator gate PASS on 2026-11-24, Preview #31**. The gate is
tested on a clean Android API 35 x86_64 image, not an owner's phone.

After the Python suite, Android JVM tests, release APK build, package-ID
validation, `zipalign`, `apksigner verify`, and SHA-256 generation, the
`knowledge-signed-prerelease.yml` workflow invokes
`scripts/ci-android-signed-smoke.sh` on the **same signed APK path** it would
later upload to GitHub Releases.

The shell script creates a disposable emulator, waits for boot completion,
executes `adb install -r`, verifies the exact `com.dpsmpx.dpks` package name,
launches through the normal launcher intent and checks that the process
remains alive. It has a bounded boot timeout, cleans up the emulator and
**fails closed** on missing KVM/SDK/APK, installation or launch failure.
Failed gates stop the release before publication; no debug APK is substituted.

The emulator is empty: no user account, vault, API token, backup destination,
secret or model provider is configured. Signing credentials remain injected
only into the earlier signing step and are not passed to the smoke script.

**Does not verify:** actual touch navigation, note storage permission,
SAF/document providers, TalkBack, font scaling, rotation, OEM battery limits,
keystore migration, backup restore, real source index, or physical device ABI.
Those remain in device QA. CI-02 can be marked *automated component passed*
only after the first real signed workflow succeeds with this gate enabled.

First run: [signed workflow 45393809529](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/45393809529)
on 24 November 2026 built, aligned, signed and verified the APK, but the
emulator step failed with `adb wait-for-device` timeout (exit 124) after the
API 35 image had unpacked. The release step was **correctly skipped**.
The original script redirected emulator engine stderr into a temporary file,
so that run does not establish the emulator's root failure. The follow-up
changes replace that opaque wait with a bounded adb/process poll and expose
the last 60 lines of the **empty synthetic emulator** engine log on failure.
No device/hardware or CI-02 PASS is inferred from this attempt.

Second run: [signed workflow 45396660435](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/45396660435)
confirmed the root cause from the bounded empty-emulator log:
`Unknown AVD name`, followed by the emulator looking for a missing `.ini`
in its default `$HOME/.android/avd`. The AVD management and launch tools
had different implicit home-directory conventions on the CI runner.
The follow-up sets `ANDROID_AVD_HOME` once for both tools, then checks the
exact `.ini` and `emulator -list-avds` before any launch. The first two
attempts correctly blocked release publication; the new configuration was
subsequently validated by the third signed workflow below.

**Third run PASS:** [signed workflow 45398332895](https://github.com/dpsmpx/DP_Knowledge_System/actions/runs/45398332895)
on commit `67a9fdf26976834579b787a51dfa7cdd55c26d74` built the release
APK, passed `apksigner` and SHA-256 checks, used the single explicit AVD
directory, installed the **same signed** `com.dpsmpx.dpks` file and cold
launched it on Android API 35. The release step executed only after that
PASS, publishing [Stage 18 Preview #31](https://github.com/dpsmpx/DP_Knowledge_System/releases/tag/knowledge-stage18-31-67a9fdf269)
with APK and `.sha256` asset. CI-02's **automated installation/cold-launch**
condition is satisfied. This does not close physical-phone QA, Android
permissions, source-vault integrity, restore or background lifecycle.
