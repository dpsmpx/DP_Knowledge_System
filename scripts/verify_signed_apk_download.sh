#!/usr/bin/env bash
# Offline byte-integrity diagnostic for a downloaded GitHub signed prerelease.
# No network, Android permissions, file contents or personal paths in output.
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo 'Usage: bash scripts/verify_signed_apk_download.sh dpks-N-signed.apk dpks-N-signed.apk.sha256' >&2
  exit 2
fi

apk=$1
checksum=$2
if [[ ! -f "$apk" || ! -f "$checksum" ]]; then
  echo 'FAIL: APK and its published .sha256 file must both exist' >&2
  exit 2
fi

# The signed-release workflow emits exactly one sha256sum line referring to a
# relative APK basename. Parse it as data: never execute checksum-file text or
# follow names/paths supplied by an untrusted, downloaded checksum file.
mapfile -t lines < "$checksum"
if [[ ${#lines[@]} -ne 1 ]]; then
  echo 'FAIL: expected a single checksum record' >&2
  exit 2
fi
line=${lines[0]}
if [[ ${#line} -lt 67 ]]; then
  echo 'FAIL: invalid checksum record' >&2
  exit 2
fi
expected=${line:0:64}
separator=${line:64:2}
record_name=${line:66}
apk_name=${apk##*/}
if [[ ! "$expected" =~ ^[0-9a-fA-F]{64}$ ||
      ( "$separator" != '  ' && "$separator" != ' *' ) ||
      "$record_name" != "$apk_name" ||
      ! "$apk_name" =~ ^dpks-[0-9]+-signed\.apk$ ]]; then
  echo 'FAIL: checksum record does not identify this signed DPKS APK' >&2
  exit 2
fi

actual_record=$(sha256sum < "$apk")
actual=${actual_record:0:64}
bytes=$(wc -c < "$apk")
bytes=${bytes//[[:space:]]/}
magic=$(LC_ALL=C od -An -tx1 -N4 -- "$apk")
magic=${magic//[[:space:]]/}
if [[ ! "$magic" == '504b0304' ]]; then
  echo "FAIL: downloaded bytes are not an APK ZIP header (bytes=$bytes; sha256=$actual)" >&2
  exit 1
fi

if [[ "${actual,,}" != "${expected,,}" ]]; then
  echo "FAIL: SHA-256 mismatch (bytes=$bytes; expected=${expected,,}; actual=${actual,,})" >&2
  exit 1
fi

echo "PASS: downloaded APK matches release checksum (bytes=$bytes; sha256=${actual,,})"
echo 'NOTE: byte integrity is not signature verification or install/cold-start QA.'
