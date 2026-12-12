#!/usr/bin/env bash
# Exact-source synthetic emulator acceptance; retry only a dependency HTTP 429.
set -euo pipefail
expected_api="${1:?expected Android API required}"
expected_abi="${2:?expected Android ABI required}"
root="$(git rev-parse --show-toplevel)"
source_sha="$(git rev-parse HEAD)"
test "$source_sha" = "${GITHUB_SHA:-$source_sha}"
actual_api="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
actual_abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
test "$actual_api" = "$expected_api"
test "$actual_abi" = "$expected_abi"
cd "$root/third_party/markor"
chmod +x gradlew
results=app/build/outputs/androidTest-results/connected
report=app/build/reports/dpks-instrumentation-evidence.json
mkdir -p "$(dirname "$report")"
rm -f "$report"
log_file="$(mktemp)"
trap 'rm -f "$log_file"' EXIT
for attempt in 1 2 3; do
  # Only generated test output in the disposable build directory.
  rm -rf "$results"
  if ./gradlew :app:connectedFlavorAtestDebugAndroidTest --no-daemon --no-parallel --max-workers=2 --console=plain 2>&1 | tee "$log_file"; then
    python3 "$root/scripts/ci_instrumentation_evidence.py" \
      "$source_sha" "$actual_api" "$actual_abi" app/src/androidTest/java "$results" "$report" 0
    exit 0
  else
    status=$?
  fi
  # Existing test results or compiler/test failure forbid a retry even if
  # an unrelated dependency error also appeared in the log.
  if [[ "$attempt" -eq 3 ]] || [[ -d "$results" ]] || \
      grep -Eq '(^> Task .*FAILED|Compilation failed|[[:space:]]error:|Tests on .* failed|There were failing tests)' "$log_file" || \
      ! grep -Eq 'Received status code 429|HTTP[^[:cntrl:]]*429|status code: 429' "$log_file"; then
    # Evidence includes only fixed signals, never Gradle output or response bodies.
    python3 "$root/scripts/ci_instrumentation_evidence.py" \
      "$source_sha" "$actual_api" "$actual_abi" app/src/androidTest/java "$results" "$report" "$status" "$log_file" || true
    exit 1
  fi
  echo "Maven rate limit detected; retrying Gradle (${attempt}/2 retries)."
  sleep $((attempt * 15))
done
