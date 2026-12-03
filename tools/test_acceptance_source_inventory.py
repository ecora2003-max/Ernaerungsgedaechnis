from pathlib import Path
import tempfile
from contextlib import redirect_stdout
from io import StringIO
import unittest

from check_acceptance_source_inventory import check_inventory, inventory


class AcceptanceInventoryTest(unittest.TestCase):
    def test_only_annotated_methods_in_source_count_not_strings_or_comments(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "Sample.kt").write_text('''package de.test // source comment
class Sample {
    @Test(timeout = 1500L) @Config(sdk = [34])
    fun realCase() {}
    // @Test fun commented() {}
    /* @Test fun blockComment() {} */
    val message = "@Test fun textOnly() {}"
    val raw = """"test""""
    @Test
    fun afterRaw() {}
    fun helper() {}
}
''')
            self.assertEqual({("de.test.Sample", "realCase"), ("de.test.Sample", "afterRaw")}, inventory(root))

    def test_unusual_form_advisory_but_actually_missing_name_stops_expensive_build(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "Sample.kt").write_text(
                "package de.test\nclass Sample { @org.junit.Test fun target() {} }\n")
            output = StringIO()
            with redirect_stdout(output):
                check_inventory("Host", root, {("de.test.Sample", "target")})
            self.assertIn("uncertain", output.getvalue())
            with self.assertRaisesRegex(ValueError, r"de\.test\.Sample#deleted"):
                check_inventory("Host", root, {("de.test.Sample", "deleted")})
