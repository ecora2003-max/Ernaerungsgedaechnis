#!/usr/bin/env bash
# emulator-runner starts each script input line in a separate shell. Keep the
# exit status and diagnostic capture in this one process, including on failure.
set -euo pipefail

# connectedDebugAndroidTest targets every attached device. Refuse mixed or
# physical devices before installing APKs, running tests or collecting logs.
devices=$(timeout 10s adb devices | awk 'NR > 1 && NF { print $1, $2 }')
if [[ ! "$devices" =~ ^(emulator-[0-9]+)[[:blank:]]device$ ]]; then
  echo 'A single disposable emulator must be the only attached device.' >&2
  exit 1
fi
serial=${BASH_REMATCH[1]}
adb_cmd=(adb -s "$serial")
[[ "$(timeout 10s "${adb_cmd[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
actual_sdk=$(timeout 10s "${adb_cmd[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
[[ "$actual_sdk" == "${EG_EXPECTED_SDK:-$actual_sdk}" && "$actual_sdk" =~ ^(26|35)$ ]]
evidence=app/build/outputs/device-diagnostics
mkdir -p "$evidence"
started=$(mktemp)
trap 'rm -f "$started"' EXIT
transport=$(python3 tools/android_device_suite_evidence.py --begin "$actual_sdk" "$serial" "$started")
[[ "$transport" =~ ^[1-9][0-9]*$ ]]
adb_cmd=(adb -t "$transport")

device_test_args=()
if [[ -n "${EG_ANDROID_TEST_CLASS:-}" ]]; then
  device_test_args+=("-Pandroid.testInstrumentationRunnerArguments.class=${EG_ANDROID_TEST_CLASS}")
fi
# Leave time to collect real evidence before the workflow's job limit, even
# when instrumentation leaves Gradle waiting. The separate minSdk core smoke
# selects its shorter timeout; the workflow can set a measured full-suite budget (default 20m).
device_test_result=0
# Keep only this disposable suite's fresh installs until the evidence reader
# hashes both installed base APKs. On success it restores normal AGP cleanup.
ANDROID_SERIAL="$serial" timeout --signal=TERM --kill-after=30s "${EG_ANDROID_TEST_TIMEOUT:-20m}" ./gradlew --no-daemon --max-workers=2 -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true :app:connectedDebugAndroidTest "${device_test_args[@]}" || device_test_result=$?
python3 tools/android_device_suite_evidence.py "$device_test_result" "$actual_sdk" "$serial" "$started" || {
  if [[ "$device_test_result" == 0 ]]; then device_test_result=1; fi
}
if [[ "$device_test_result" -ne 0 ]]; then
  set +e  # Preserve the original test exit even if the device is already offline.
  if [[ "$(timeout 5s "${adb_cmd[@]}" get-state 2>/dev/null)" != device ]]; then
    exit "$device_test_result"
  fi
  timeout 15s "${adb_cmd[@]}" logcat -d -b crash -v threadtime -t 300 > "$evidence/instrumentation-crash.txt" 2>&1
  timeout 15s "${adb_cmd[@]}" logcat -d -v threadtime -t 800 > "$evidence/instrumentation-logcat.txt" 2>&1
  # Only create a remote hierarchy dump for the suite's verified installations.
  # Other failed reads retain local/original evidence and read-only diagnostics.
  if python3 -c 'import json, sys; p=json.load(open(sys.argv[1])); sys.exit(not (p.get("installedApksMatched") is True and p.get("adbTransportId") == sys.argv[2]))' "$evidence/instrumentation-suite.json" "$transport" &&
     timeout 15s "${adb_cmd[@]}" shell uiautomator dump /data/local/tmp/eg-suite-window.xml >/dev/null; then
    timeout 10s "${adb_cmd[@]}" pull /data/local/tmp/eg-suite-window.xml "$evidence/window.xml"
  fi
  timeout 20s "${adb_cmd[@]}" shell dumpsys window > app/build/outputs/device-diagnostics/window.txt
  timeout 20s "${adb_cmd[@]}" shell dumpsys connectivity > app/build/outputs/device-diagnostics/connectivity.txt
  timeout 20s "${adb_cmd[@]}" exec-out screencap -p > app/build/outputs/device-diagnostics/screen.png
  # Capture external system surfaces at their failure boundary; later tests
  # can replace them before the final workflow screenshot is taken.
  remote_dir=/sdcard/Download/eg-synthetic-test-diagnostics
  # List once. A lost device must not spend the remaining CI budget waiting
  # for dozens of diagnostic files that were never created.
  remote_files=$(timeout 10s "${adb_cmd[@]}" shell ls -1 "$remote_dir" 2>/dev/null | tr -d '\r')
  while IFS= read -r filename; do
    [[ "$filename" =~ ^[a-z0-9-]+\.(xml|png)$ ]] || continue
    if timeout 10s "${adb_cmd[@]}" pull "$remote_dir/$filename" "$evidence/$filename.tmp" >/dev/null 2>&1; then
      mv "$evidence/$filename.tmp" "$evidence/$filename"
    else
      rm -f "$evidence/$filename.tmp"
    fi
  done <<< "$remote_files"
fi
exit "$device_test_result"
