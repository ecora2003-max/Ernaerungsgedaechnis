package de.ernaehrung.demo;

import java.util.Map;
import java.util.Set;

/** Capabilities for a single visible workspace page in the isolated QA subject. */
final class VisualNavigation {
    private VisualNavigation() {}

    private static final Set<String> PAGES = Set.of(
            "workspace_page_HOME", "workspace_page_STOCK", "workspace_page_SCAN",
            "workspace_page_PLAN", "workspace_page_MORE", "workspace_page_CATALOG",
            "workspace_page_KITCHEN", "workspace_page_BODY_RAW", "workspace_page_TRAINING");
    private static final Set<String> CHROME = Set.of(
            "workspace_tab_HOME", "workspace_tab_STOCK", "workspace_tab_SCAN",
            "workspace_tab_PLAN", "workspace_tab_MORE", "workspace_back");
    private static final Map<String, Set<String>> LINKS = Map.of(
            "workspace_page_HOME", Set.of("workspace_go_CATALOG", "workspace_go_KITCHEN"),
            "workspace_page_MORE", Set.of("workspace_go_CATALOG", "workspace_go_KITCHEN",
                    "workspace_go_BODY_RAW", "workspace_go_TRAINING"));

    static boolean supportsPage(String page) {
        return PAGES.contains(page);
    }

    static boolean isButton(String ownerPage, String tag) {
        return ownerPage == null ? CHROME.contains(tag)
                : LINKS.getOrDefault(ownerPage, Set.of()).contains(tag);
    }

    static boolean canTap(String visiblePage, String ownerPage, String tag) {
        return supportsPage(visiblePage) && (ownerPage == null || visiblePage.equals(ownerPage))
                && isButton(ownerPage, tag);
    }
}
