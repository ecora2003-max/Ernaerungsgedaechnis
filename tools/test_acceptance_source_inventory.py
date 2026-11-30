from pathlib import Path
import tempfile
import unittest

from check_acceptance_source_inventory import inventory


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
