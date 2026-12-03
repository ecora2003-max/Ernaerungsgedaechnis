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
if page_size="$(device shell getconf PAGE_SIZE | tr -d '\r')" && [[ "$page_size" =~ ^[0-9]+$ ]]; then
    printf 'API37_AVD_PAGE_SIZE=%s\n' "$page_size"
fi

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

service_snapshot() {
    timeout 8 adb -s "$serial" shell -T sh -s "$subject" 2>&1 <<'ANDROID'
set -eu
pid="$(pidof system_server)"
case "$pid" in ''|*[!0-9]*) exit 1 ;; esac
printf 'system_server=%s\n' "$pid"
test "$(getprop sys.boot_completed)" = 1
volumes="$(sm list-volumes private)"
printf 'storage=%s\n' "$volumes"
printf '%s\n' "$volumes" | grep -Eq '^private[[:space:]]+mounted([[:space:]]|$)'
packages="$(cmd package list packages --user 0 "$1")"
if [ -n "$packages" ]; then
    printf 'packages=%s\n' "$packages"
fi
test "$pid" = "$(pidof system_server)"
ANDROID
}

phase=android-services
previous_pid=''
ready_samples=0
for attempt in {1..18}; do
    if snapshot="$(service_snapshot)"; then
        snapshot="${snapshot//$'\r'/}"
        pid="$(sed -n 's/^system_server=\([0-9][0-9]*\)$/\1/p' <<< "$snapshot")"
        [[ "$pid" =~ ^[0-9]+$ ]] || die 'system_server did not return one PID.'
        if grep -q '^packages=' <<< "$snapshot"; then
            die "Pixel UI test packages must be absent before install: $snapshot"
        fi
        if [[ "$pid" == "$previous_pid" ]]; then
            ready_samples=$((ready_samples + 1))
        else
            previous_pid="$pid"
            ready_samples=1
        fi
        printf 'API37_ANDROID_SERVICES_SAMPLE phase=%s sample=%s response=%q\n' "$phase" "$ready_samples" "$snapshot"
        if (( ready_samples == 3 )); then
            break
        fi
    else
        previous_pid=''
        ready_samples=0
        printf 'API37_WAITING_FOR_ANDROID_SERVICES attempt=%s response=%q\n' "$attempt" "${snapshot:0:400}"
    fi
    [[ "$attempt" != 18 ]] || die 'PackageManager and mounted internal storage did not stabilize under one system_server PID.'
    sleep 2
done
printf 'API37_ANDROID_SERVICES_READY system_server=%s\n' "$previous_pid"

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

print_instrumentation_failure() {
    sed -n '1,160p' "$scratch/instrumentation.txt" >&2
    if grep -Fq 'INSTRUMENTATION_ABORTED: System has crashed.' "$scratch/instrumentation.txt"; then
        printf 'API37_AVD_CRASH_BUFFER\n' >&2
        timeout 10 adb -s "$serial" logcat -b crash -d -t 120 >&2 || true
        printf 'API37_AVD_SYSTEM_ERRORS\n' >&2
        timeout 10 adb -s "$serial" logcat -b system -d -t 120 'SystemServer:E' 'Watchdog:E' 'AndroidRuntime:E' '*:S' >&2 || true
    fi
}

run_instrumentation() {
    local klass=$1 method=$2 expected=$3 status=0
    printf 'API37_INSTRUMENTATION_START class=%s method=%s\n' "$klass" "$method"
    timeout 75 adb -s "$serial" shell am instrument -w -r -e class "$klass#$method" "$runner" \
        > "$scratch/instrumentation.txt" 2>&1 || status=$?
    if (( status != 0 )); then
        print_instrumentation_failure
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
        print_instrumentation_failure
        die 'Instrumentation did not produce the expected result.'
    fi
}

phase=espresso-idle
run_instrumentation de.ernaehrung.demo.Api37EspressoProbe idlesOnDisposableEmulator idle
phase=physical-device-fence
run_instrumentation de.ernaehrung.demo.PixelNavigationSmokeTest catalogSearchAndDailyTabsStayLocal fence
sha256sum "$subject_apk" "$test_apk"
