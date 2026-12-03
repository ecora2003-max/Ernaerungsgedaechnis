import unittest
from xml.etree import ElementTree as ET

from verify_profile import ANDROID, verify_profile


TOKEN = "r47195003189a1"
PACKAGE = "de.ernaehrung.demo.localrunner.acceptance." + TOKEN


class VerifyProfileTest(unittest.TestCase):
    def setUp(self):
        self.app = ET.fromstring(f"""
            <manifest package="{PACKAGE}" xmlns:android="http://schemas.android.com/apk/res/android">
              <application android:debuggable="true" android:allowBackup="false">
                <activity android:name="de.ernaehrung.demo.MainActivity" android:exported="true">
                  <intent-filter>
                    <action android:name="android.intent.action.MAIN"/>
                    <category android:name="android.intent.category.LAUNCHER"/>
                  </intent-filter>
                </activity>
              </application>
            </manifest>
        """)
        self.test = ET.fromstring(f"""
            <manifest package="{PACKAGE}.test" xmlns:android="http://schemas.android.com/apk/res/android">
              <instrumentation android:name="de.ernaehrung.demo.PixelAcceptanceInstrumentation"
                               android:targetPackage="{PACKAGE}"/>
              <application/>
            </manifest>
        """)

    def test_accepts_only_the_run_specific_platform_profile(self):
        self.assertEqual(verify_profile(TOKEN, self.app, self.test), PACKAGE)
        with self.assertRaisesRegex(ValueError, "Wrong application identity"):
            verify_profile("r47195003189a2", self.app, self.test)
        with self.assertRaisesRegex(ValueError, "Invalid run token"):
            verify_profile("production", self.app, self.test)

    def test_rejects_personal_package_or_wrong_instrumentation(self):
        instrument = self.test.find("instrumentation")
        instrument.set(ANDROID + "targetPackage", "de.ernaehrung.demo")
        with self.assertRaisesRegex(ValueError, "Wrong platform instrumentation"):
            verify_profile(TOKEN, self.app, self.test)
        instrument.set(ANDROID + "targetPackage", PACKAGE)
        instrument.set(ANDROID + "name", "androidx.test.runner.AndroidJUnitRunner")
        with self.assertRaisesRegex(ValueError, "Wrong platform instrumentation"):
            verify_profile(TOKEN, self.app, self.test)

    def test_rejects_permissions_in_either_package(self):
        for root, element in ((self.app, "uses-permission"), (self.test, "uses-permission-sdk-23")):
            permission = ET.SubElement(root, element, {ANDROID + "name": "android.permission.INTERNET"})
            with self.assertRaisesRegex(ValueError, "Unexpected permission"):
                verify_profile(TOKEN, self.app, self.test)
            root.remove(permission)

    def test_rejects_backup_or_changed_launcher(self):
        app = self.app.find("application")
        app.set(ANDROID + "allowBackup", "true")
        with self.assertRaisesRegex(ValueError, "Backup must be disabled"):
            verify_profile(TOKEN, self.app, self.test)
        app.set(ANDROID + "allowBackup", "false")
        app.find("activity/intent-filter").remove(app.find("activity/intent-filter/category"))
        with self.assertRaisesRegex(ValueError, "Launcher intent filter missing"):
            verify_profile(TOKEN, self.app, self.test)

    def test_rejects_unexpected_test_component(self):
        ET.SubElement(self.test.find("application"), "provider")
        with self.assertRaisesRegex(ValueError, "Unexpected component"):
            verify_profile(TOKEN, self.app, self.test)
