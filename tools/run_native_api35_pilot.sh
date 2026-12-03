#!/usr/bin/env bash
set -euo pipefail

devices=$(adb devices | awk 'NR > 1 && NF { print $1, $2 }')
[[ "$devices" =~ ^(emulator-[0-9]+)[[:blank:]]device$ ]]
serial=${BASH_REMATCH[1]}
adb_cmd=(adb -s "$serial")
[[ "$("${adb_cmd[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$("${adb_cmd[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]

bundle=$RUNNER_TEMP/native-pilot-apks
guard=$RUNNER_TEMP/native-pilot-stage.json
evidence=app/build/outputs/device-diagnostics
mkdir -p "$evidence"
"${adb_cmd[@]}" shell getprop ro.build.fingerprint | tr -d '\r' > "$evidence/fingerprint.txt"

"${adb_cmd[@]}" shell locksettings set-pin 2468
"${adb_cmd[@]}" shell settings put system screen_off_timeout 1800000
"${adb_cmd[@]}" shell svc power stayon true
"${adb_cmd[@]}" shell input keyevent KEYCODE_WAKEUP
"${adb_cmd[@]}" shell wm dismiss-keyguard
"${adb_cmd[@]}" shell cmd connectivity airplane-mode enable
"${adb_cmd[@]}" shell svc wifi disable
"${adb_cmd[@]}" shell svc data disable

export EG_ANDROID_TEST_CLASS
EG_ANDROID_TEST_CLASS=$(python3 tools/native_api35_pilot.py selection "$EG_PILOT_LANE")
python3 tools/native_api35_pilot.py check-staged "$bundle" "$guard"
chmod -R a-w app/build/outputs/apk
EG_NATIVE_PILOT_PREBUILT=true python3 tools/runner_resource_observation.py device-suite \
  "$evidence/runner-resource/device-suite.json" -- bash tools/run_android_device_tests.sh
python3 tools/native_api35_pilot.py check-staged "$bundle" "$guard"

if [[ "$EG_PILOT_LANE" == control || "$EG_PILOT_LANE" == shard-1 || "$EG_PILOT_LANE" == preflight ]]; then
  subject=app/build/outputs/apk/debug/app-debug.apk
  test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  python3 tools/check_published_source_test_assets.py "$subject" "$test_apk" "$evidence/published-source-assets.json"
  python3 tools/check_signed_apk_smoke.py downloads/EG-Watch-Test-v0.13.0.json downloads/EG-Watch-Test-v0.12.0.json
  python3 tools/runner_resource_observation.py process-restart \
    "$evidence/runner-resource/process-restart.json" -- bash tools/run_android_process_restart.sh
fi

# The default on-device discovery is separate from the actual UTP and restart results.
if [[ "$EG_PILOT_LANE" == shard-1 || "$EG_PILOT_LANE" == preflight ]]; then
  python3 tools/native_api35_inventory.py "$evidence"
fi
