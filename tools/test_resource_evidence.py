"""Synthetic ZIP fixtures for the offline evidence reader and its private cache."""
import csv
import fcntl
import hashlib
import io
import json
import os
import struct
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from resource_evidence import MARKER, cleanup, extract, inspect, main
from visual_runtime.scenarios import CATALOG

COMMIT = "a" * 40


def table(fields, rows):
    text = io.StringIO()
    writer = csv.writer(text)
    writer.writerow(fields.split())
    writer.writerows(rows)
    return text.getvalue().encode()


def encoded(value):
    return json.dumps(value).encode()


class ResourceEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.zip = self.root / "original.zip"
        binding = dict(commit=COMMIT, scenario=CATALOG.name, runId="1", runAttempt="1", captureId="c"*32)
        capture = dict(binding, format="eg-animated-ui-capture-v1", testClass=CATALOG.test_class,
                       testMethod=CATALOG.method, status="CAPTURED", api=35, fingerprint="test",
                       displaySize="test", density="test", fontScale=1, uiMode="day", configuration="test",
                       apkSha256={k:"b"*64 for k in ("de.ernaehrung.demo", "de.ernaehrung.demo.test")},
                       animationScales={k:1 for k in ("window_animation_scale","transition_animation_scale","animator_duration_scale")})
        events = CATALOG.events
        count = len(events) * 3
        phases = [dict(firstFrame=i*3, lastFrame=(i+1)*3, changedFrames=3,
                       **{"from":events[i], "to":events[i+1]}) for i in range(0,len(events),2)]
        self.files = {
            "capture.json": encoded(capture),
            "visual-result.json": encoded(dict(binding, status="RECORDED_AND_ALIGNED", frameCount=count, phases=phases)),
            "screen.mp4": b"\0\0\0\x18ftyp" + b"#VV1NSC0PET1ME2#" +
                          struct.pack(f"<IqI{count}Q", 2, 0, count, *range(1, count+1)),
            "instrumentation.txt": ("INSTRUMENTATION_CODE: -1\nOK (1 test)\nINSTRUMENTATION_STATUS_CODE: 0\n"
                                    f"INSTRUMENTATION_STATUS: class={CATALOG.test_class}\n"
                                    f"INSTRUMENTATION_STATUS: test={CATALOG.method}\n").encode(),
            "events.csv": table("event deviceElapsedNs frameBefore frameAfter stateFrame",
                                ((name,i*3+1,i*3,i*3,i*3) for i,name in enumerate(events))),
            "events-logcat.txt":"\n".join(f"{name} {i*3+1}" for i,name in enumerate(events)).encode(),
            "frame-series.csv":table("frame deviceElapsedNs fractionChangedByMoreThan12",
                                     ((i,i+1,0.2) for i in range(count))),
        }
        for i in range(len(events)):
            self.files[f"frames/source-{i*3}.png"] = b"\x89PNG\r\n\x1a\nfixture"
        self.write()

    def write(self, corrupt=None):
        manifest = "".join(f"{hashlib.sha256(b).hexdigest()}  {name}\n" for name,b in self.files.items())
        with ZipFile(self.zip,"w") as z:
            z.writestr("sha256sums.txt", manifest)
            for name,b in self.files.items():
                z.writestr(name, b if name != corrupt else b"changed")
        self.digest = hashlib.sha256(self.zip.read_bytes()).hexdigest()

    def audit(self):
        with ZipFile(self.zip) as z:
            return inspect(z, COMMIT, "catalog")

    def test_complete_and_negative(self):
        summary, _ = self.audit()
        self.assertEqual(summary["verifiedMarkerCount"], 20)
        result = json.loads(self.files["visual-result.json"])
        result["status"] = "NOT_EVIDENCED"
        self.files["visual-result.json"] = encoded(result)
        del self.files["events.csv"]
        self.write()
        summary, _ = self.audit()
        self.assertIsNone(summary["verifiedMarkerCount"])
        self.assertEqual(summary["visualStatus"], "NOT_EVIDENCED")

    def test_digest_manifest_and_paths(self):
        with self.assertRaisesRegex(ValueError, "archive digest"):
            main([str(self.zip),"--sha256","a"*64,"--commit",COMMIT,"--scenario","catalog"])
        self.write(corrupt="screen.mp4")
        with self.assertRaisesRegex(ValueError, "Checksum mismatch"):
            self.audit()
        for name in ("../escape", "/tmp/escape", "frames/../../escape", "frames\\bad"):
            with self.subTest(name=name):
                self.files[name] = b"not allowed"
                self.write()
                with self.assertRaisesRegex(ValueError, "Unsafe"):
                    self.audit()
                del self.files[name]

    def test_missing_motion_provenance_and_gate(self):
        for name,field,value in (("visual-result.json","commit","f"*40),
                                 ("visual-result.json","phases",[]), ("capture.json","status","NOT_EVIDENCED")):
            with self.subTest(field=field):
                saved = self.files[name]
                self.files[name] = encoded(dict(json.loads(saved), **{field:value}))
                self.write()
                with self.assertRaises(ValueError):
                    self.audit()
                self.files[name] = saved
        saved = self.files["screen.mp4"]
        self.files["screen.mp4"] = saved[:-8] + struct.pack("<Q", 199)
        self.write()
        with self.assertRaisesRegex(ValueError, "clocks disagree"):
            self.audit()
        self.files["screen.mp4"] = saved
        self.files["events-logcat.txt"] = b"launch_begin 1"
        self.write()
        with self.assertRaisesRegex(ValueError, "Wrong event stream"):
            self.audit()

    def test_shared_build_backlink_and_installed_pair_are_required_when_expected(self):
        with ZipFile(self.zip) as z, self.assertRaisesRegex(ValueError, "Missing shared APK"):
            inspect(z, COMMIT, "catalog", require_shared=True)
        producer = dict(format="eg-visual-apks-v1", buildJob="build-apks",
                        repository="example/synthetic", commit=COMMIT, runId="1", buildAttempt="1",
                        packages={p: dict(file=f, sha256="b" * 64, bytes=8) for p, f in
                        (("de.ernaehrung.demo", "app-debug.apk"),
                         ("de.ernaehrung.demo.test", "app-debug-androidTest.apk"))})
        self.files["visual-build.json"] = encoded(producer)
        consumer = dict(artifactId="42", testAttempt="1", installedPairVerified=True,
                        manifestSha256=hashlib.sha256(self.files["visual-build.json"]).hexdigest(),
                        captureSha256=hashlib.sha256(self.files["capture.json"]).hexdigest())
        self.files["apk-consumer.json"] = encoded(consumer)
        self.write()
        with ZipFile(self.zip) as z:
            summary, _ = inspect(z, COMMIT, "catalog", require_shared=True)
        self.assertEqual(summary["sharedBuild"]["artifactId"], "42")
        for change in (dict(installedPairVerified=False), dict(captureSha256="f"*64),
                       dict(manifestSha256="f"*64), dict(testAttempt="2")):
            self.files["apk-consumer.json"] = encoded(dict(consumer, **change))
            self.write()
            with self.assertRaisesRegex(ValueError, "Invalid shared APK"):
                self.audit()
        producer["packages"]["de.ernaehrung.demo"]["sha256"] = "a" * 64
        self.files["visual-build.json"] = encoded(producer)
        self.files["apk-consumer.json"] = encoded(dict(consumer,
            manifestSha256=hashlib.sha256(self.files["visual-build.json"]).hexdigest()))
        self.write()
        with self.assertRaisesRegex(ValueError, "Shared APK pair differs"):
            self.audit()

    def test_lease_extra_files_and_modified_bytes_preserved(self):
        _, hashes = self.audit()
        member = "frames/source-0.png"
        with ZipFile(self.zip) as z:
            cache = extract(z,self.digest,hashes,[member],self.root)
        fd = os.open(cache,os.O_DIRECTORY)
        try:
            fcntl.flock(fd,fcntl.LOCK_SH)
            with self.assertRaises(BlockingIOError):
                cleanup(cache,self.digest,hashes,True)
        finally:
            os.close(fd)
        extra = cache/"unrelated"
        extra.write_text("work")
        with self.assertRaisesRegex(ValueError,"Unexpected cache"):
            cleanup(cache,self.digest,hashes,True)
        self.assertTrue(extra.exists())
        extra.unlink()
        file = cache/member
        file.write_bytes(b"user edit")
        with self.assertRaisesRegex(ValueError,"Modified cache"):
            cleanup(cache,self.digest,hashes,True)
        file.unlink()
        file.symlink_to(self.zip)
        with self.assertRaisesRegex(ValueError,"Unsafe cache file"):
            cleanup(cache,self.digest,hashes,True)
        file.unlink()
        file.write_bytes(self.files[member])
        self.assertEqual(cleanup(cache,self.digest,hashes,False)["recoverableCopyBytes"],len(self.files[member]))
        self.assertTrue((cache/MARKER).is_file())
        cleanup(cache,self.digest,hashes,True)
        self.assertFalse(cache.exists())
        self.assertEqual(hashlib.sha256(self.zip.read_bytes()).hexdigest(),self.digest)


if __name__ == "__main__":
    unittest.main()
