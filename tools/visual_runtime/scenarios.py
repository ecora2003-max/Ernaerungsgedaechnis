"""Allowlisted visual suites, exact Android entry points and expected UI checkpoints."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Scenario:
    name: str
    test_class: str
    method: str
    events: tuple[str, ...]
    scroll_starts: tuple[str, ...]


CATALOG = Scenario(
    "catalog", "de.ernaehrung.demo.VisualRuntimeOnDeviceTest", "catalogSearchThroughMoreAndBack",
    tuple("""launch_begin home_ready more_tap more_ready scroll_down_begin scroll_down_ready
scroll_up_begin scroll_up_ready catalog_tap catalog_ready focus_tap ime_ready query_begin query_ready
ime_back empty_result_ready app_back more_restored system_back home_restored""".split()),
    ("scroll_down_begin", "scroll_up_begin"),
)
BACKUP = Scenario(
    "backup", "de.ernaehrung.demo.VisualBackupPreviewOnDeviceTest", "previewOneSyntheticProductAndLeaveWithoutRestoring",
    tuple("""backup_launch_begin backup_home_ready backup_menu_tap backup_menu_ready
backup_scroll_begin backup_entry_ready backup_open backup_open_ready backup_picker_tap backup_picker_ready
backup_file_tap backup_file_ready backup_preview_tap backup_preview_ready backup_back backup_return_ready""".split()),
    ("backup_scroll_begin",),
)
SCENARIOS = {scenario.name: scenario for scenario in (CATALOG, BACKUP)}
