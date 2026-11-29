#!/usr/bin/env bash
# Retry only an explicitly identified Maven HTTP 429, never an instrumentation failure.
set -euo pipefail
cd third_party/markor
chmod +x gradlew
for attempt in 1 2 3; do
  log_file="$(mktemp)"
  if ./gradlew :app:connectedFlavorAtestDebugAndroidTest --no-daemon --no-parallel --max-workers=2 --stacktrace 2>&1 | tee "$log_file"; then
    rm -f "$log_file"
    exit 0
  fi
  if [[ "$attempt" -eq 3 ]] || ! grep -Eq 'Received status code 429|HTTP[^[:cntrl:]]*429|status code: 429' "$log_file"; then
    rm -f "$log_file"
    exit 1
  fi
  rm -f "$log_file"
  echo "Maven rate limit detected; retrying Gradle (${attempt}/2 retries)."
  sleep $((attempt * 15))
done
