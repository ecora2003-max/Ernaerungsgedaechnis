#!/usr/bin/env bash
# Extra real-process proof after the ordinary JUnit suite. No original data is
# removed, no signature mismatch is bypassed, and no physical device is touched.
set -euo pipefail
subject_package=de.ernaehrung.demo
test_package=de.ernaehrung.demo.test
device_evidence=app/build/outputs/device-diagnostics
mkdir -p "$device_evidence"
# A failed retry must not upload a previous invocation's PASS or phase transcript.
rm -f -- "$device_evidence/process-restart.json" \
  "$device_evidence"/process-restart-apks-{before-seed,after-read}.json \
  "$device_evidence"/process-restart-{seed,read,first-launch,second-launch,first-pid,second-pid,stopped-pid,failure-logcat,activities,connectivity}.txt
source_sha=$(git rev-parse HEAD)
proof_id=$(python3 -c 'import uuid; print(uuid.uuid4())')
suite_hash=$(sha256sum "$device_evidence/instrumentation-suite.json" | awk '{print $1}')
restart_apks() {
  python3 tools/android_device_suite_evidence.py --restart-apks "$1" "$source_sha" "$suite_hash" "$proof_id"
}
identity=$(restart_apks prepare)
[[ "$identity" =~ ^([1-9][0-9]*)\ (26|35)$ ]]
transport=${BASH_REMATCH[1]}
sdk=${BASH_REMATCH[2]}
adb_cmd=(adb -t "$transport")

capture_failure() {
  local result=$?
  trap - EXIT
  if [[ "$result" -ne 0 ]]; then
    set +e
    if [[ "$(timeout 5s "${adb_cmd[@]}" get-state 2>/dev/null)" != device ]]; then exit "$result"; fi
    timeout 15s "${adb_cmd[@]}" logcat -d -v threadtime -t 600 > "$device_evidence/process-restart-failure-logcat.txt" 2>&1
    timeout 15s "${adb_cmd[@]}" shell dumpsys activity activities > "$device_evidence/process-restart-activities.txt" 2>&1
    timeout 15s "${adb_cmd[@]}" shell dumpsys connectivity > "$device_evidence/process-restart-connectivity.txt" 2>&1
  fi
  exit "$result"
}
trap capture_failure EXIT
subject_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
test -f "$subject_apk"
test -f "$test_apk"
# The verified suite restored its fresh emulator. Use these same build files
# and read the installed bytes back independently before seeding any test data.
# API 26 only replaces with -r. API 35 replaces by default unless given -R.
install_flags=()
if [[ "$sdk" == 35 ]]; then install_flags=(-R); fi
timeout 60s "${adb_cmd[@]}" install "${install_flags[@]}" "$subject_apk"
timeout 60s "${adb_cmd[@]}" install "${install_flags[@]}" -t "$test_apk"
restart_apks before-seed

run_phase() {
  local phase=$1
  local output="$device_evidence/process-restart-$phase.txt"
  timeout --signal=TERM --kill-after=10s 90s "${adb_cmd[@]}" shell am instrument -w -r \
    -e phase "$phase" -e proof_id "$proof_id" -e source_sha "$source_sha" \
    "$test_package/de.ernaehrung.demo.SyntheticPersistenceInstrumentation" > "$output" 2>&1
  # am instrument can return shell exit 0 even when instrumentation fails.
  # Require the original result code and matching phase/run/source evidence.
  python3 - "$output" "$phase" "$proof_id" "$source_sha" <<'PY'
from pathlib import Path
import sys
path, phase, proof, source = sys.argv[1:]
lines = Path(path).read_text().splitlines()
assert 'INSTRUMENTATION_CODE: -1' in lines, '\n'.join(lines)
results = dict(line.removeprefix('INSTRUMENTATION_RESULT: ').split('=', 1)
               for line in lines if line.startswith('INSTRUMENTATION_RESULT: ') and '=' in line)
assert results['EG_RESTART_STATUS'] == 'PASS', results
assert results['EG_RESTART_PHASE'] == phase and results['EG_RESTART_PROOF'] == proof and results['EG_RESTART_SOURCE'] == source
assert int(results['EG_RESTART_PID']) > 0 and results['EG_RESTART_SDK'] in ('26', '35'), results
print('Actual process phase:', phase, 'PASS; PID', results['EG_RESTART_PID'], 'SDK', results['EG_RESTART_SDK'])
PY
}
run_phase seed
timeout 30s "${adb_cmd[@]}" shell am start -W -n "$subject_package/de.ernaehrung.demo.MainActivity" > "$device_evidence/process-restart-first-launch.txt"
timeout 10s "${adb_cmd[@]}" shell pidof "$subject_package" > "$device_evidence/process-restart-first-pid.txt"
timeout 20s "${adb_cmd[@]}" shell am force-stop "$subject_package"
if timeout 10s "${adb_cmd[@]}" shell pidof "$subject_package" > "$device_evidence/process-restart-stopped-pid.txt"; then
  echo 'Subject process survived am force-stop.' >&2
  exit 1
else
  stopped_result=$?
  [[ "$stopped_result" == 1 ]] || exit "$stopped_result"
fi
timeout 30s "${adb_cmd[@]}" shell am start -W -n "$subject_package/de.ernaehrung.demo.MainActivity" > "$device_evidence/process-restart-second-launch.txt"
timeout 10s "${adb_cmd[@]}" shell pidof "$subject_package" > "$device_evidence/process-restart-second-pid.txt"
run_phase read
restart_apks after-read
python3 - "$device_evidence" "$source_sha" "$proof_id" "$subject_apk" "$test_apk" "$suite_hash" <<'PY'
from pathlib import Path
import sys, json, hashlib, re, uuid
directory, source, proof, subject_apk, test_apk, suite_hash = sys.argv[1:]
root = Path(directory)
first = (root / 'process-restart-first-pid.txt').read_text().strip()
second = (root / 'process-restart-second-pid.txt').read_text().strip()
assert first.isdigit() and second.isdigit() and first != second, (first, second)
assert not (root / 'process-restart-stopped-pid.txt').read_text().strip()
def phase(name):
    return dict(line.removeprefix('INSTRUMENTATION_RESULT: ').split('=', 1)
                for line in (root / ('process-restart-' + name + '.txt')).read_text().splitlines()
                if line.startswith('INSTRUMENTATION_RESULT: ') and '=' in line)
seed, read = phase('seed'), phase('read')
assert seed['EG_RESTART_PID'] != read['EG_RESTART_PID']
assert seed['EG_RESTART_SDK'] == read['EG_RESTART_SDK']
food_trace = json.loads(seed['EG_RESTART_FOOD_TRACE'])
assert food_trace == json.loads(read['EG_RESTART_FOOD_TRACE']), 'Food trace identities changed after restart'
uuid_fields = {'product', 'original', 'revision', 'alias', 'plan', 'receipt', 'line', 'stock',
               'recipe', 'output', 'outputVersion', 'rawMeal', 'cookedMeal'}
assert set(food_trace) == uuid_fields | {'price'}, 'Incomplete food trace'
assert all(str(uuid.UUID(food_trace[field])) == food_trace[field] and uuid.UUID(food_trace[field]).version == 4
           for field in uuid_fields), 'Invalid synthetic row identity'
assert len(set(food_trace.values())) == len(food_trace), 'Distinct food trace rows share an identity'
assert re.fullmatch(r'receipt-[0-9a-f]{32}', food_trace['price']), 'Invalid historical price identity'
data = dict(format='android-actual-process-restart-v1', status='PASS', sourceCommit=source, proofId=proof, actualSdk=int(read['EG_RESTART_SDK']),
            subjectPackage='de.ernaehrung.demo', mainPidBefore=int(first), mainPidAfter=int(second),
            seedPid=int(seed['EG_RESTART_PID']), readPid=int(read['EG_RESTART_PID']),
            forceStopObserved=True, purchasedRecipeTrace=food_trace, subjectApkSha256=hashlib.sha256(Path(subject_apk).read_bytes()).hexdigest(),
            testApkSha256=hashlib.sha256(Path(test_apk).read_bytes()).hexdigest(),
            checks=['confirmed stock/consumption', 'historical versions', 'null != 0', 'idempotent retry',
                    'unconfirmed operation rejected', 'FK', 'actual network absence',
                    'private OAuth keystore persistence/replay rejection', 'interrupted OAuth renewal recovery only on explicit action', 'durable automatic-refresh floor/default deny', 'private Gemini key/mode persistence without inference',
                    'synthetic deferred health intervals/raw times/retry/aggregate/disabled consent persist',
                    'same paid item to stock, recipe, production and actual meals with distinct forecast, historical alias and depleted catalog'])
data['suiteEvidenceSha256'] = suite_hash
data['installedApkEvidence'] = {}
for point in ('before-seed', 'after-read'):
    path = root / ('process-restart-apks-' + point + '.json')
    raw = path.read_bytes()
    observed = json.loads(raw)
    assert observed['phase'] == point and observed['status'] == 'MATCHED' and observed['proofId'] == proof
    assert observed['suiteSha256'] == suite_hash and int(observed['sdk']) == data['actualSdk']
    assert all(observed[field] == data[field] for field in ('subjectApkSha256', 'testApkSha256'))
    data['installedApkEvidence'][point] = {'file': path.name, 'sha256': hashlib.sha256(raw).hexdigest()}
(root / 'process-restart.json').write_text(json.dumps(data, indent=2) + '\n')
print('ANDROID_ACTUAL_PROCESS_RESTART_PASS:', data['actualSdk'], first, '->', second)
PY
