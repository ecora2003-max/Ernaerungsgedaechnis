#!/usr/bin/env bash
set -Eeuo pipefail

serial=emulator-5554
subject=de.ernaehrung.demo.localrunner.ui
test_package="$subject.test"
runner="$test_package/androidx.test.runner.AndroidJUnitRunner"
subject_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
scratch="$(mktemp -d)"
phase=preflight
trap 'rm -rf -- "$scratch"' EXIT
trap 'status=$?; printf "API37_DIAGNOSTIC_FAILED phase=%s line=%s status=%s\n" "$phase" "$LINENO" "$status" >&2; exit "$status"' ERR

die() {
    printf 'API37_DIAGNOSTIC_FAILED phase=%s reason=%s\n' "$phase" "$*" >&2
    exit 1
}
device() { timeout 35 adb -s "$serial" "$@"; }
property() { device shell getprop "$1" | tr -d '\r'; }

test "$(adb devices | awk 'NR > 1 && NF {print $1, $2}')" = "$serial device"
test "$(property ro.kernel.qemu)" = 1 || test "$(property ro.boot.qemu)" = 1
test "$(property ro.build.version.sdk)" = 37
device shell df -k /data

phase=identity
manufacturer="$(property ro.product.manufacturer)"
model="$(property ro.product.model)"
hardware="$(property ro.hardware)"
printf 'API37_AVD_IDENTITY manufacturer=%q model=%q hardware=%q\n' "$manufacturer" "$model" "$hardware"
[[ -n "$manufacturer" && -n "$model" ]] || die 'Missing emulator manufacturer or model.'
[[ "$hardware" == ranchu || "$hardware" == goldfish ]] || die 'Unexpected emulator hardware profile.'
if [[ "$manufacturer" != Google ]]; then
    fence_line=35
else
    [[ "$model" != 'Pixel 9 Pro XL' ]] || die 'The disposable AVD matches the physical Pixel model.'
    fence_line=36
fi

phase=package-manager
packages=''
for attempt in {1..10}; do
    if packages="$(timeout 5 adb -s "$serial" shell cmd package list packages --user 0 "$subject" 2>&1)" &&
        [[ -z "${packages//$'\r'/}" || "$packages" == package:* ]]; then
        break
    fi
    printf 'API37_WAITING_FOR_PACKAGE_MANAGER attempt=%s response=%q\n' "$attempt" "${packages:0:300}"
    [[ "$attempt" != 10 ]] || die 'PackageManager did not return a valid listing.'
    sleep 1
done
[[ -z "${packages//$'\r'/}" ]] || die "Visual test packages must be absent before install: $packages"
printf 'API37_PACKAGE_MANAGER_READY\n'

phase=install-subject
test -s "$subject_apk"
device install "$subject_apk"
phase=install-instrumentation
test -s "$test_apk"
device install "$test_apk"

check_installed() {
    local package=$1 apk=$2 path
    path="$(device shell pm path --user 0 "$package" | tr -d '\r')"
    [[ "$path" =~ ^package:/data/app/[^[:space:]]+/base\.apk$ ]] || die "Unexpected installed path for $package."
    device exec-out cat "${path#package:}" > "$scratch/base.apk"
    cmp --silent "$apk" "$scratch/base.apk" || die "Installed APK bytes differ for $package."
}

phase=verify-installed-bytes
check_installed "$subject" "$subject_apk"
check_installed "$test_package" "$test_apk"

phase=enable-lock-free-message-queue
device shell am compat enable USE_NEW_MESSAGEQUEUE "$subject" > "$scratch/compat.txt" 2>&1 || {
    sed -n '1,40p' "$scratch/compat.txt" >&2
    die 'Cannot enable the lock-free MessageQueue for the test subject.'
}
sed -n '1,40p' "$scratch/compat.txt"
grep -Eq '^Enabled change [0-9]+ for de\.ernaehrung\.demo\.localrunner\.ui\.?[[:space:]]*$' "$scratch/compat.txt"

run_instrumentation() {
    local klass=$1 method=$2 expected=$3 status=0
    printf 'API37_INSTRUMENTATION_START class=%s method=%s\n' "$klass" "$method"
    timeout 75 adb -s "$serial" shell am instrument -w -r -e class "$klass#$method" "$runner" \
        > "$scratch/instrumentation.txt" 2>&1 || status=$?
    if (( status != 0 )); then
        sed -n '1,160p' "$scratch/instrumentation.txt" >&2
        die "Instrumentation process exited with status $status."
    fi
    if ! python3 - "$scratch/instrumentation.txt" "$klass" "$method" "$expected" "$fence_line" <<'PY'
import re
import sys
from pathlib import Path

path, test_class, method, expected, line = sys.argv[1:]
log = Path(path).read_text(errors="replace")
codes = re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*$", log, re.M)
terminal = re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", log, re.M)
classes = re.findall(r"^INSTRUMENTATION_STATUS: class=(\S+)\s*$", log, re.M)
methods = re.findall(r"^INSTRUMENTATION_STATUS: test=(\S+)\s*$", log, re.M)
assert terminal == ["-1"], "Unexpected instrumentation completion"
assert set(classes) == {test_class} and set(methods) == {method}, "Wrong instrumentation method"
if expected == "idle":
    assert codes == ["1", "0"], "The Espresso idle probe did not pass"
    print("API37_ESPRESSO_3_7_0_IDLE_OK")
else:
    assert codes == ["1", "-2"], "Unexpected physical-model diagnostic result"
    assert "INSTRUMENTATION_STATUS: stack=org.junit.ComparisonFailure:" in log, "Expected physical profile assertion"
    expected_frame = f"at {test_class}.{method}(PixelNavigationSmokeTest.kt:{line})"
    assert expected_frame in log, "The exact manufacturer/model refusal was not reached"
    print("API37_COMPOSE_STARTED_PHYSICAL_FENCE_REFUSED")
PY
    then
        sed -n '1,160p' "$scratch/instrumentation.txt" >&2
        die 'Instrumentation did not produce the expected result.'
    fi
}

phase=espresso-idle
run_instrumentation de.ernaehrung.demo.Api37EspressoProbe idlesOnDisposableEmulator idle
phase=physical-device-fence
run_instrumentation de.ernaehrung.demo.PixelNavigationSmokeTest catalogSearchAndDailyTabsStayLocal fence
sha256sum "$subject_apk" "$test_apk"
