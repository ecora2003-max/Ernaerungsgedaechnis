package de.ernaehrung.demo

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.screens.rememberLocalDataViewModel
import de.ernaehrung.demo.ui.screens.FitnessScreen
import de.ernaehrung.demo.ui.screens.HealthExtraScreen
import de.ernaehrung.demo.ui.screens.WorkoutSourceWindowScreen
import de.ernaehrung.demo.data.fitness.WorkoutSourceTarget
import de.ernaehrung.demo.ui.screens.BodyMeasurementScreen
import de.ernaehrung.demo.ui.screens.BodyRawHistoryScreen
import de.ernaehrung.demo.ui.screens.FitnessNutritionSummary
import de.ernaehrung.demo.ui.screens.FitnessEnergyCoverageScreen
import de.ernaehrung.demo.ui.screens.TrainingJournalScreen
import de.ernaehrung.demo.ui.screens.DataQualityScreen
import de.ernaehrung.demo.ui.screens.BatchReviewScreen
import de.ernaehrung.demo.ui.screens.BackupScreen
import de.ernaehrung.demo.ui.screens.StorageCapacityScreen
import de.ernaehrung.demo.ui.screens.PersonalRestrictionScreen
import de.ernaehrung.demo.ui.screens.NutritionGoalScreen
import de.ernaehrung.demo.ui.screens.LiveOffersScreen
import de.ernaehrung.demo.data.local.DataQualityTarget
import de.ernaehrung.demo.data.local.RecipeIngredientTarget

private enum class WorkspacePage(val title: String, val section: String? = null) {
    HOME("Start"), STOCK("Lager", "Lager"), SCAN("Scan", "Erkennung"),
    PLAN("Planung", "Planung"), MORE("Mehr"), CATALOG("Katalog", "Katalog"), STORAGE_CAPACITY("Lagerorte & Kapazität"), NUTRITION_GOALS("Persönliche Ernährungsziele"), PERSONAL_RESTRICTIONS("Persönliche Ausschlüsse"),
    KITCHEN("Rezepte & Küche", "Küche"), SHOPPING("Einkaufsvorschläge", "Einkauf"), OFFERS("Angebote & Preisvergleich"),
    PURCHASES("Bezahlte Käufe", "Käufe"), NUTRITION("Ernährung", "Ernährung"), HISTORY("Chronik", "Chronik"), FITNESS("Fitness"), HEALTH_EXTRA("Weitere Gesundheitsdaten"), WORKOUT_SOURCE("Trainingszeitfenster"), BODY("Körpermessungen"), BODY_RAW("Körperverlauf"), ENERGY_COVERAGE("Datenlage für die Energieanalyse"), TRAINING("Trainingsjournal"), QUALITY("Datenqualität"), BATCH_REVIEW("Chargenangaben"), BACKUP("Daten & Sicherungen");
    val tab get() = when (this) {
        HOME, NUTRITION -> HOME
        STOCK, CATALOG, BATCH_REVIEW, STORAGE_CAPACITY -> STOCK
        SCAN -> SCAN
        PLAN -> PLAN
        else -> MORE
    }
}

private const val WORKOUT_SOURCE_ROUTE = "WORKOUT_SOURCE/{source}/{record}/{revision}/{fingerprint}"
private const val KITCHEN_ROUTE = "KITCHEN?version={version}&position={position}"

/** The default application uses one real Room-backed model across all sections.
 * The immutable design tour remains an explicit opt-in, outside this data flow.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalWorkspaceApp() {
    val model = rememberLocalDataViewModel()
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val pageName = entry?.destination?.route?.substringBefore('/')?.substringBefore('?')
    val current = WorkspacePage.entries.firstOrNull { it.name == pageName } ?: WorkspacePage.HOME
    var demo by rememberSaveable { mutableStateOf(false) }
    var catalogFilter by rememberSaveable { mutableStateOf("") }
    val recognitionMode = rememberSaveable { mutableStateOf("Barcode & Produkt") }
    var selectedBatch by rememberSaveable { mutableStateOf("") }
    var selectedHistoryBatch by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedStorageLocation by rememberSaveable { mutableStateOf<String?>(null) }
    if (demo) {
        BackHandler { demo = false }
        DemoApp()
        return
    }
    fun go(page: WorkspacePage) { nav.navigate(page.name) { launchSingleTop = true } }
    fun openSourceWindow(row: de.ernaehrung.demo.data.local.HealthRecordVersionEntity) {
        val target = row.sourceWindowTarget()
        // Each back-stack entry owns its immutable version binding. A second
        // workout must not replace the target of an earlier screen on Back.
        nav.navigate(listOf(WorkspacePage.WORKOUT_SOURCE.name, Uri.encode(target.sourcePackage),
            Uri.encode(target.externalId), target.revision.toString(), target.fingerprint).joinToString("/")) {
            launchSingleTop = true
        }
    }
    val tabs = listOf(WorkspacePage.HOME, WorkspacePage.STOCK, WorkspacePage.SCAN, WorkspacePage.PLAN, WorkspacePage.MORE)
    val icons: List<ImageVector> = listOf(Icons.Outlined.Home, Icons.Outlined.Inventory2,
        Icons.Outlined.QrCodeScanner, Icons.Outlined.CalendarMonth, Icons.Outlined.MoreHoriz)
    Scaffold(containerColor = Warm, modifier = Modifier.imePadding(), topBar = {
        Column {
            CenterAlignedTopAppBar(title = { Text("Ernährungsgedächtnis") }, navigationIcon = {
                if (current != WorkspacePage.HOME) IconButton({ if (!nav.popBackStack()) go(WorkspacePage.HOME) },
                    Modifier.testTag("workspace_back")) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Zurück") }
            }, colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Warm))
            Text("Entwicklungsversion · lokale Testdaten", Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall, color = Forest)
        }
    }, bottomBar = {
        NavigationBar {
            tabs.forEachIndexed { index, page ->
                NavigationBarItem(selected = current.tab == page, onClick = {
                    nav.navigate(page.name) {
                        popUpTo(nav.graph.findStartDestination().id)
                        launchSingleTop = true
                    }
                }, icon = { Icon(icons[index], null) }, label = { Text(page.title) },
                    modifier = Modifier.testTag("workspace_tab_${page.name}"))
            }
        }
    }) { padding ->
        NavHost(nav, startDestination = WorkspacePage.HOME.name, modifier = Modifier.padding(padding)) {
            WorkspacePage.entries.forEach { page ->
                val route = when (page) {
                    WorkspacePage.WORKOUT_SOURCE -> WORKOUT_SOURCE_ROUTE
                    WorkspacePage.KITCHEN -> KITCHEN_ROUTE
                    else -> page.name
                }
                val arguments = when (page) {
                    WorkspacePage.KITCHEN -> listOf(
                        navArgument("version") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("position") { type = NavType.IntType; defaultValue = -1 })
                    WorkspacePage.WORKOUT_SOURCE -> listOf(
                    navArgument("source") { type = NavType.StringType },
                    navArgument("record") { type = NavType.StringType },
                    navArgument("revision") { type = NavType.LongType },
                    navArgument("fingerprint") { type = NavType.StringType })
                    else -> emptyList()
                }
                composable(route, arguments = arguments) { destination ->
                Column(Modifier.fillMaxSize().testTag("workspace_page_${page.name}")
                    .verticalScroll(rememberScrollState()).background(Warm).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (page.section != null) {
                        if (page == WorkspacePage.SHOPPING) Action("Aktuelle Angebote & Preisvergleich", true,
                            "shopping_open_live_offers") { go(WorkspacePage.OFFERS) }
                        if (page == WorkspacePage.NUTRITION) Action("Persönliche Zielbereiche verwalten", true,
                            "nutrition_open_goals") { go(WorkspacePage.NUTRITION_GOALS) }
                        LocalDataContent(model, page.section, initialRecognitionMode = recognitionMode.value, showSectionNavigation = false,
                            onOpenPurchases = { go(WorkspacePage.PURCHASES) }, initialCatalogQuery = catalogFilter,
                            onOpenBatchReview = { selectedBatch = it; go(WorkspacePage.BATCH_REVIEW) },
                            onOpenStorageCapacity = { selectedStorageLocation = it; go(WorkspacePage.STORAGE_CAPACITY) },
                            recognitionModeState = recognitionMode,onOpenPlanning = { go(WorkspacePage.PLAN) },
                            onOpenShopping = { go(WorkspacePage.SHOPPING) },
                            onOpenStockHistory = { selectedHistoryBatch = it; go(WorkspacePage.HISTORY) },
                            initialHistoryBatchId = selectedHistoryBatch,
                            initialIngredient = destination.arguments?.getString("version")?.let { version ->
                                RecipeIngredientTarget(version, requireNotNull(destination.arguments).getInt("position"))
                            })
                    } else if (page == WorkspacePage.FITNESS) {
                        val daily by model.daily.collectAsStateWithLifecycle()
                        val requestedDay by model.selectedDay.collectAsStateWithLifecycle()
                        FitnessScreen(onOpenBody = { go(WorkspacePage.BODY) },
                            onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) },
                            onOpenSourceWindow = ::openSourceWindow,
                            onOpenEnergyCoverage = { go(WorkspacePage.ENERGY_COVERAGE) },
                            onOpenTraining = { go(WorkspacePage.TRAINING) },
                            onOpenBodyHistory = { go(WorkspacePage.BODY_RAW) }, nutritionContent = {
                                FitnessNutritionSummary(requestedDay, daily, onOpen = { go(WorkspacePage.NUTRITION) })
                            })
                    } else if (page == WorkspacePage.HEALTH_EXTRA) {
                        HealthExtraScreen()
                    } else if (page == WorkspacePage.WORKOUT_SOURCE) {
                        val args = requireNotNull(destination.arguments)
                        WorkoutSourceWindowScreen(WorkoutSourceTarget(requireNotNull(args.getString("source")),
                            requireNotNull(args.getString("record")), args.getLong("revision"), requireNotNull(args.getString("fingerprint"))),
                            onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) }, onOpenTraining = { go(WorkspacePage.TRAINING) })
                    } else if (page == WorkspacePage.OFFERS) {
                        val shopping by model.shopping.collectAsStateWithLifecycle()
                        LiveOffersScreen(onOpenShopping = { go(WorkspacePage.SHOPPING) }, shopping = shopping.report,
                            onOpenCatalog = { go(WorkspacePage.CATALOG) })
                    } else if (page == WorkspacePage.BODY) {
                        BodyMeasurementScreen()
                    } else if (page == WorkspacePage.ENERGY_COVERAGE) {
                        FitnessEnergyCoverageScreen(onOpenDiary = { day -> model.showDay(day); go(WorkspacePage.NUTRITION) })
                    } else if (page == WorkspacePage.BODY_RAW) {
                        BodyRawHistoryScreen(onOpenEditor = { go(WorkspacePage.BODY) },
                            onOpenHealthExtra = { go(WorkspacePage.HEALTH_EXTRA) })
                    } else if (page == WorkspacePage.TRAINING) {
                        TrainingJournalScreen(onOpenFitness = { go(WorkspacePage.FITNESS) }, onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) },
                            onOpenSourceWindow = ::openSourceWindow)
                    } else if (page == WorkspacePage.BATCH_REVIEW) {
                        BatchReviewScreen(selectedBatch)
                    } else if (page == WorkspacePage.BACKUP) {
                        BackupScreen()
                    } else if (page == WorkspacePage.STORAGE_CAPACITY) {
                        StorageCapacityScreen(selectedStorageLocation, onCreateLocation = { go(WorkspacePage.STOCK) })
                    } else if (page == WorkspacePage.PERSONAL_RESTRICTIONS) {
                        PersonalRestrictionScreen(model)
                    } else if (page == WorkspacePage.NUTRITION_GOALS) {
                        NutritionGoalScreen()
                    } else if (page == WorkspacePage.QUALITY) {
                        DataQualityScreen { issue ->
                            when (issue.target) {
                                DataQualityTarget.CATALOG -> { catalogFilter = issue.argument.orEmpty(); go(WorkspacePage.CATALOG) }
                                DataQualityTarget.ALIASES -> { recognitionMode.value = "Aliase"; go(WorkspacePage.SCAN) }
                                DataQualityTarget.SCAN -> {
                                    issue.argument?.let(model::showReceiptReview)
                                    recognitionMode.value = "Bon & OCR"; go(WorkspacePage.SCAN)
                                }
                                DataQualityTarget.PURCHASES -> go(WorkspacePage.PURCHASES)
                                DataQualityTarget.STOCK -> {
                                    if (issue.argument == null) go(WorkspacePage.STOCK)
                                    else { selectedBatch = issue.argument; go(WorkspacePage.BATCH_REVIEW) }
                                }
                                DataQualityTarget.NUTRITION -> {
                                    issue.argument?.let(model::showDay); go(WorkspacePage.NUTRITION)
                                }
                                DataQualityTarget.KITCHEN -> {
                                    val target = requireNotNull(issue.ingredient)
                                    nav.navigate("KITCHEN?version=${Uri.encode(target.recipeVersionId)}&position=${target.position}")
                                }
                            }
                        }
                    } else if (page == WorkspacePage.MORE) {
                        Heading("Deine Arbeitsbereiche", "Alle Einträge bleiben lokal auf diesem Gerät.")
                        WorkspaceMoreMenu(onOpen = { target ->
                            if (target == WorkspacePage.HISTORY) selectedHistoryBatch = null
                            go(target)
                        }, onDemo = { demo = true })
                    } else {
                        val state by model.state.collectAsStateWithLifecycle()
                        val daily by model.daily.collectAsStateWithLifecycle()
                        Heading("Dein Alltag. Im Blick.", "Deine tatsächlich erfassten Daten")
                        state.error?.let { Hint(it) }
                        daily.error?.let { Hint(it) }
                        WorkspaceHomeSummary(state, daily)
                        WorkspaceHomeTasks(model, onPlanning = { go(WorkspacePage.PLAN) }, onReceipts = { scanId ->
                            model.showReceiptReview(scanId.orEmpty())
                            recognitionMode.value = "Bon & OCR"
                            go(WorkspacePage.SCAN)
                        })
                        listOf(WorkspacePage.NUTRITION, WorkspacePage.FITNESS, WorkspacePage.STOCK, WorkspacePage.SCAN,
                            WorkspacePage.KITCHEN, WorkspacePage.PLAN, WorkspacePage.SHOPPING,
                            WorkspacePage.PURCHASES, WorkspacePage.CATALOG, WorkspacePage.QUALITY).forEach { target ->
                            Action(target.title, true, "workspace_go_${target.name}") { go(target) }
                        }
                        Hint("Nur Testdaten eingeben. Sie bleiben nach Neustart erhalten. Vorschläge und Pläne sind keine Einkäufe oder Verzehre.", Sage)
                    }
                }
            } }
        }
    }
}

private enum class WorkspaceMenuGroup(val title: String, val icon: ImageVector, vararg val pages: WorkspacePage) {
    MOVEMENT("Körper & Training", Icons.Outlined.FitnessCenter,
        WorkspacePage.TRAINING, WorkspacePage.BODY, WorkspacePage.BODY_RAW, WorkspacePage.FITNESS, WorkspacePage.HEALTH_EXTRA),
    FOOD("Ernährung & Rezepte", Icons.Outlined.Restaurant,
        WorkspacePage.KITCHEN, WorkspacePage.NUTRITION, WorkspacePage.NUTRITION_GOALS, WorkspacePage.PERSONAL_RESTRICTIONS),
    SHOPPING("Einkauf & Vorräte", Icons.Outlined.ShoppingCart,
        WorkspacePage.CATALOG, WorkspacePage.SHOPPING, WorkspacePage.OFFERS, WorkspacePage.PURCHASES, WorkspacePage.STORAGE_CAPACITY),
    DATA("Daten & Verwaltung", Icons.Outlined.FolderOpen,
        WorkspacePage.HISTORY, WorkspacePage.QUALITY, WorkspacePage.BACKUP)
}

@Composable
private fun WorkspaceMoreMenu(onOpen: (WorkspacePage) -> Unit, onDemo: () -> Unit) {
    WorkspaceMenuGroup.entries.forEach { group ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(group.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = Forest)
                Text(group.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = Forest)
            }
            Surface(shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, Line)) {
                Column {
                    group.pages.forEachIndexed { index, target ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = Line)
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("workspace_go_${target.name}")
                                .clickable(role = Role.Button) { onOpen(target) }
                                .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(target.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp), tint = Muted)
                        }
                    }
                }
            }
        }
    }
    Panel(color = Sage) {
        Text("Demo", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = Forest)
        Text("Der Rundgang zeigt feste Beispiele. Eigene lokale Einträge werden dort nicht dargestellt.",
            style = MaterialTheme.typography.bodyMedium, color = Ink)
        Action("Demo-Rundgang öffnen", true, "workspace_demo", onDemo)
    }
}

@Composable
internal fun WorkspaceHomeSummary(state: LocalDataState, daily: DayUiState) {
    val stockStatus = when {
        state.error != null -> "Unbekannt"
        state.loading -> "Lädt"
        else -> null
    }
    Panel(Modifier.testTag("workspace_home_summary")) {
        Text("Bekannte Produkte: ${stockStatus ?: state.catalog.size.toString()}", Modifier.testTag("workspace_catalog_count"))
        KV("Chargen mit Bestand", stockStatus ?: state.batches.count { it.stockAmount > 0 }.toString())
        KV("Verzehre am ${daily.date}", daily.report?.meals?.size?.toString()
            ?: if (daily.error != null) "Unbekannt" else "Lädt")
    }
}
