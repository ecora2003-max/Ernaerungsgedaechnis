package de.ernaehrung.demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Host-only policy regression test. Run from the repository root. */
public final class VisualNavigationCheck {
    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        String workspace = Files.readString(Path.of(
                "app/src/main/java/de/ernaehrung/demo/LocalWorkspaceApp.kt"));
        String declarations = workspace.substring(workspace.indexOf("private enum class WorkspacePage"),
                workspace.indexOf("val tab get()"));
        Set<String> routes = new HashSet<>();
        var matches = Pattern.compile("\\b([A-Z][A-Z_]+)\\(").matcher(declarations);
        while (matches.find()) routes.add(matches.group(1));
        Set<String> supported = Set.of("HOME", "STOCK", "SCAN", "PLAN", "MORE", "CATALOG",
                "KITCHEN", "BODY_RAW", "TRAINING");
        require(routes.containsAll(supported), "Approved page missing from the workspace");
        routes.add("UNKNOWN");

        Set<String> home = Set.of("CATALOG", "KITCHEN");
        Set<String> more = Set.of("CATALOG", "KITCHEN", "BODY_RAW", "TRAINING");
        int menuStart = workspace.indexOf("else if (page == WorkspacePage.MORE)");
        int homeStart = workspace.indexOf("} else {", menuStart);
        checkMenu(workspace.substring(menuStart, homeStart), more);
        checkMenu(workspace.substring(homeStart), home);
        require(workspace.contains("testTag(\"workspace_page_${page.name}\")")
                && workspace.contains("testTag(\"workspace_tab_${page.name}\")")
                && workspace.contains("testTag(\"workspace_back\")"), "Workspace navigation tags changed");

        Set<String> chrome = Set.of("workspace_tab_HOME", "workspace_tab_STOCK", "workspace_tab_SCAN",
                "workspace_tab_PLAN", "workspace_tab_MORE", "workspace_back");
        Set<String> tags = new HashSet<>(chrome);
        tags.addAll(Set.of("workspace_demo", "body_raw_open_editor", "body_save", "workout_new",
                "training_open_fitness", "fitness_connect", "fitness_resync", "fitness_opt_in",
                "recipe_editor_name", "recipe_draft_save_confirmed", "recipe_production_prepare",
                "recipe_library_search", "direct_ai_forget", "unrecognized_action"));
        for (String route : routes) {
            tags.add("workspace_go_" + route);
            tags.add("workspace_tab_" + route);
        }
        List<String> owners = new ArrayList<>(routes);
        owners.add(null); // Fixed navigation chrome is outside the scrollable page.
        for (String visible : routes) {
            String page = "workspace_page_" + visible;
            require(VisualNavigation.supportsPage(page) == supported.contains(visible), page);
            for (String owner : owners) {
                for (String tag : tags) {
                    boolean expected = supported.contains(visible) && (owner == null && chrome.contains(tag)
                            || visible.equals(owner) && tag.startsWith("workspace_go_")
                            && switch (visible) {
                                case "HOME" -> home.contains(tag.substring("workspace_go_".length()));
                                case "MORE" -> more.contains(tag.substring("workspace_go_".length()));
                                default -> false;
                            });
                    boolean actual = VisualNavigation.canTap(page, owner == null ? null : "workspace_page_" + owner, tag);
                    require(actual == expected, page + " / " + owner + " / " + tag);
                }
            }
        }
        System.out.println("Workspace routes, owner binding and denied actions passed");
    }

    private static void checkMenu(String section, Set<String> allowed) {
        var list = Pattern.compile("listOf\\((WorkspacePage\\.[A-Z_]+(?:,\\s*WorkspacePage\\.[A-Z_]+)*)\\)\\.forEach").matcher(section);
        require(list.find(), "Workspace menu destinations missing");
        Set<String> actual = new HashSet<>(List.of(list.group(1).replace("WorkspacePage.", "").split(",\\s*")));
        require(actual.containsAll(allowed), "Approved link missing from its actual menu");
        require(section.contains("\"workspace_go_${target.name}\"") && section.contains("go(target)"),
                "Actual menu no longer binds the tag and route to the same target");
    }
}
