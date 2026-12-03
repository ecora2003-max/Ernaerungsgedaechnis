#!/usr/bin/env bash
set -euo pipefail

serial=emulator-5554
subject=de.ernaehrung.demo.localrunner.ui
test_package="$subject.test"
runner="$test_package/androidx.test.runner.AndroidJUnitRunner"
klass=de.ernaehrung.demo.PixelNavigationSmokeTest
method=catalogSearchAndDailyTabsStayLocal
subject_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
scratch="$(mktemp -d)"
trap 'rm -rf -- "$scratch"' EXIT

test "$(adb devices | awk 'NR > 1 && NF {print $1, $2}')" = "$serial device"
device() { adb -s "$serial" "$@"; }
property() { device shell getprop "$1" | tr -d '\r'; }
test "$(property ro.kernel.qemu)" = 1 || test "$(property ro.boot.qemu)" = 1
test "$(property ro.build.version.sdk)" = 37
device shell df -k /data
manufacturer="$(property ro.product.manufacturer)"
model="$(property ro.product.model)"
test -n "$manufacturer" && test -n "$model"
if [ "$manufacturer" != Google ]; then
    fence_line=35
else
    test "$model" != 'Pixel 9 Pro XL'
    fence_line=36
fi

for package in "$subject" "$test_package"; do
    test -z "$(device shell pm path "$package" | tr -d '\r')"
done
device install "$subject_apk"
device install "$test_apk"

check_installed() {
    local package=$1 apk=$2 path
    path="$(device shell pm path "$package" | tr -d '\r')"
    [[ "$path" =~ ^package:/data/app/[^[:space:]]+/base\.apk$ ]]
    device exec-out cat "${path#package:}" > "$scratch/base.apk"
    cmp --silent "$apk" "$scratch/base.apk"
}
check_installed "$subject" "$subject_apk"
check_installed "$test_package" "$test_apk"

# Exercise the new queue explicitly in the debug app on this disposable AVD.
device shell am compat enable USE_NEW_MESSAGEQUEUE "$subject" > "$scratch/compat.txt"
grep -Eq '^Enabled change [0-9]+ for de\.ernaehrung\.demo\.localrunner\.ui\.?[[:space:]]*$' "$scratch/compat.txt"

status=0
timeout 75 adb -s "$serial" shell am instrument -w -r -e class "$klass#$method" "$runner" > "$scratch/instrumentation.txt" 2>&1 || status=$?
test "$status" -eq 0
python3 - "$scratch/instrumentation.txt" "$klass" "$method" "$fence_line" <<'PY'
import re
import sys
from pathlib import Path

path, test_class, method, line = sys.argv[1:]
log = Path(path).read_text(errors="replace")
codes = re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*$", log, re.M)
terminal = re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", log, re.M)
classes = re.findall(r"^INSTRUMENTATION_STATUS: class=(\S+)\s*$", log, re.M)
methods = re.findall(r"^INSTRUMENTATION_STATUS: test=(\S+)\s*$", log, re.M)
assert codes == ["1", "-2"] and terminal == ["-1"], "Unexpected instrumentation result"
assert set(classes) == {test_class} and set(methods) == {method}, "Wrong instrumentation method"
assert "INSTRUMENTATION_STATUS: stack=org.junit.ComparisonFailure:" in log, "Expected physical profile assertion"
expected_frame = f"at {test_class}.{method}(PixelNavigationSmokeTest.kt:{line})"
assert expected_frame in log, "The exact manufacturer/model refusal was not reached"
print("API37_COMPOSE_STARTED_PHYSICAL_FENCE_REFUSED")
PY
sha256sum "$subject_apk" "$test_apk"
