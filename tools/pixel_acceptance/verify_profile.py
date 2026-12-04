import argparse
import re
from xml.etree import ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
RUNNER = "de.ernaehrung.demo.PixelAcceptanceInstrumentation"
LAUNCHER = "de.ernaehrung.demo.MainActivity"
NANO_PERMISSIONS = {
    "android.permission.ACCESS_NETWORK_STATE",
    "com.google.android.apps.aicore.service.BIND_SERVICE",
}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify_profile(token, app, test, *, nano_recipe=False):
    require(re.fullmatch(r"r[1-9][0-9]{0,15}a[1-9][0-9]{0,4}", token), "Invalid run token")
    package = "de.ernaehrung.demo.localrunner.acceptance." + token
    require(app.get("package") == package, "Wrong application identity")
    require(test.get("package") == package + ".test", "Wrong test identity")
    for manifest, allowed in ((app, NANO_PERMISSIONS if nano_recipe else set()), (test, set())):
        permissions = [child for child in manifest if child.tag.startswith("uses-permission")]
        names = {child.get(ANDROID + "name") for child in permissions}
        require(all(child.tag == "uses-permission" and set(child.attrib) == {ANDROID + "name"}
                    for child in permissions) and names <= allowed and len(permissions) == len(names),
                "Unexpected permission")
        require(names == allowed, "Missing permission")
    if nano_recipe:
        require(any(query.get(ANDROID + "name") == "com.google.android.aicore"
                    for query in app.findall("queries/package")), "AICore package visibility missing")

    subject = app.find("application")
    require(subject is not None, "Application missing")
    require(subject.get(ANDROID + "debuggable") == "true", "Debug profile required")
    require(subject.get(ANDROID + "allowBackup") == "false", "Backup must be disabled")
    activities = [activity for activity in subject.findall("activity")
                  if activity.get(ANDROID + "name") == LAUNCHER]
    require(len(activities) == 1 and activities[0].get(ANDROID + "exported") == "true",
            "The normal launcher activity is required")
    require(any(
        any(action.get(ANDROID + "name") == "android.intent.action.MAIN" for action in f.findall("action"))
        and any(category.get(ANDROID + "name") == "android.intent.category.LAUNCHER" for category in f.findall("category"))
        for f in activities[0].findall("intent-filter")
    ), "Launcher intent filter missing")

    runners = test.findall("instrumentation")
    require(len(runners) == 1 and runners[0].get(ANDROID + "name") == RUNNER
            and runners[0].get(ANDROID + "targetPackage") == package, "Wrong platform instrumentation")
    test_application = test.find("application")
    require(test_application is not None and not any(
        child.tag in {"activity", "activity-alias", "provider", "service", "receiver"}
        for child in test_application
    ), "Unexpected component in test package")
    return package


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("token")
    parser.add_argument("application")
    parser.add_argument("instrumentation")
    parser.add_argument("--nano-recipe", action="store_true")
    args = parser.parse_args()
    package = verify_profile(args.token, ET.parse(args.application).getroot(),
                             ET.parse(args.instrumentation).getroot(), nano_recipe=args.nano_recipe)
    print("Verified isolated offline APK manifests for", package)
