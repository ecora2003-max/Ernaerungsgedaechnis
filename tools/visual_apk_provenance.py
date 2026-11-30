"""Bind the visual workflow's debug APK pair to its producing run and installed device hashes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess


APK_ROOT = Path("app/build/outputs/apk")
APKS = {
    "de.ernaehrung.demo": Path("debug/app-debug.apk"),
    "de.ernaehrung.demo.test": Path("androidTest/debug/app-debug-androidTest.apk"),
}
MANIFEST = "visual-build.json"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive_id(value):
    require(isinstance(value, str) and re.fullmatch(r"[1-9][0-9]*", value), "Invalid run, attempt or artifact ID")
    return value


def digest(path):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size > 0, f"Missing or invalid file: {path.name}")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def context():
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    require(re.fullmatch(r"[a-f0-9]{40}", commit) and commit == os.environ["EG_VISUAL_HEAD"], "Wrong checkout commit")
    return {"repository": os.environ["GITHUB_REPOSITORY"], "commit": commit,
            "runId": positive_id(os.environ["GITHUB_RUN_ID"])}


def manifest(bundle, source, build_attempt):
    files = {}
    for package, relative in APKS.items():
        path = bundle / relative.name
        files[package] = {"file": path.name, "sha256": digest(path), "bytes": path.stat().st_size}
    return {"format": "eg-visual-apks-v1", **source, "buildJob": "build-apks",
            "buildAttempt": positive_id(build_attempt), "packages": files}


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def build(bundle, apk_root, source, attempt, aapt):
    bundle.mkdir(exist_ok=False)
    for package, relative in APKS.items():
        path = bundle / relative.name
        shutil.copyfile(apk_root / relative, path)
        actual = subprocess.check_output([aapt, "dump", "packagename", path], text=True).strip()
        require(actual == package, f"Wrong Android package in {path.name}")
    write_json(bundle / MANIFEST, manifest(bundle, source, attempt))
    return digest(bundle / MANIFEST)


def stage(bundle, apk_root, source, build_attempt, test_attempt, expected_digest, artifact_id):
    positive_id(artifact_id)
    require(int(positive_id(build_attempt)) <= int(positive_id(test_attempt)), "APK build attempt is in the future")
    require({p.name for p in bundle.iterdir()} == {MANIFEST, *(p.name for p in APKS.values())},
            "Unexpected APK bundle inventory")
    manifest_path = bundle / MANIFEST
    require(digest(manifest_path) == expected_digest, "Wrong producer manifest digest")
    actual = json.loads(manifest_path.read_bytes())
    require(actual == manifest(bundle, source, build_attempt), "APK content or producer context mismatch")
    destinations = [apk_root / relative for relative in APKS.values()]
    require(all(not path.exists() and not path.is_symlink() for path in destinations), "Checkout already contains an APK")
    for relative, path in zip(APKS.values(), destinations):
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(bundle / relative.name, path)
    return {"artifactId": artifact_id, "manifestSha256": expected_digest, "testAttempt": test_attempt,
            "producer": actual}


def bind_capture(proof, capture_path):
    # Archive the producer manifest and the consumer's expected inputs even for a failed installation.
    capture = json.loads(capture_path.read_bytes())
    producer = proof["producer"]
    installed = capture.get("apkSha256")
    verified = (capture.get("commit") == producer["commit"] and capture.get("runId") == producer["runId"]
                and capture.get("runAttempt") == proof["testAttempt"]
                and installed == {pkg: fields["sha256"] for pkg, fields in producer["packages"].items()})
    write_json(capture_path.with_name(MANIFEST), producer)
    require(digest(capture_path.with_name(MANIFEST)) == proof["manifestSha256"], "Archived manifest digest mismatch")
    write_json(capture_path.with_name("apk-consumer.json"), {
        "artifactId": proof["artifactId"], "manifestSha256": proof["manifestSha256"], "testAttempt": proof["testAttempt"],
        "captureSha256": digest(capture_path), "installedPairVerified": verified})
    require(verified, "Recorded package hashes or capture run/attempt/commit differ from the verified APK bundle")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    commands.add_parser("build").add_argument("bundle", type=Path)
    consumer = commands.add_parser("stage")
    consumer.add_argument("bundle", type=Path)
    consumer.add_argument("proof", type=Path)
    capture = commands.add_parser("bind")
    capture.add_argument("proof", type=Path)
    capture.add_argument("capture", type=Path)
    args = parser.parse_args()
    if args.action == "bind":
        bind_capture(json.loads(args.proof.read_bytes()), args.capture)
        return
    source = context()
    attempt = positive_id(os.environ["GITHUB_RUN_ATTEMPT"])
    if args.action == "build":
        require(os.environ["GITHUB_JOB"] == "build-apks", "Unexpected producer job")
        aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/aapt2"
        manifest_digest = build(args.bundle, APK_ROOT, source, attempt, aapt)
        with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
            output.write(f"build-attempt={attempt}\nmanifest-sha256={manifest_digest}\n")
    else:
        proof = stage(args.bundle, APK_ROOT, source, os.environ["EG_APK_BUILD_ATTEMPT"], attempt,
                      os.environ["EG_APK_MANIFEST_SHA"], os.environ["EG_APK_ARTIFACT_ID"])
        write_json(args.proof, proof)


if __name__ == "__main__":
    main()
