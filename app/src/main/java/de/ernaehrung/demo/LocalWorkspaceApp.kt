package de.ernaehrung.demo

import android.net.Uri
import de.ernaehrung.demo.ui.c13.*
import de.ernaehrung.demo.ui.c14.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.c09.recipes.c09FinderStock
import de.ernaehrung.demo.ui.c09.shopping.c10BasketNeeds
import de.ernaehrung.demo.data.local.C10IntentEntry
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.ReleaseStatus
import de.ernaehrung.demo.data.local.PlanKind
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.ShoppingScope
import de.ernaehrung.demo.data.local.StockOverviewPreviews
import java.math.BigInteger
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraphBuilder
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
import de.ernaehrung.demo.ui.screens.NutritionGoalScreen
import de.ernaehrung.demo.ui.screens.LiveOffersScreen
import de.ernaehrung.demo.data.local.DataQualityTarget
import de.ernaehrung.demo.data.local.RecipeIngredientTarget

private enum class WorkspacePage(val title: String, val section: String? = null) {
    HOME("Start"), STOCK("Lager", "Lager"), SCAN("Scan", "Erkennung"), RECEIPT_SCAN("Bon erfassen", "Erkennung"),
    PLAN("Planung", "Planung"), MORE("Mehr"), CATALOG("Katalog", "Katalog"), STORAGE_CAPACITY("Lagerorte & Kapazität"), NUTRITION_GOALS("Persönliche Ernährungsziele"), PERSONAL_RESTRICTIONS("Persönliche Ausschlüsse"), RECIPE_PREFERENCES("Vorlieben & Unverträglichkeiten"),
    RECIPES("Rezepte", "Küche"), KITCHEN("Rezepte & Küche", "Küche"), FINDER("Mahlzeit finden", "Küche"), SHOPPING("Einkaufsvorschläge", "Einkauf"), OFFERS("Angebote & Preisvergleich"),
    PURCHASES("Bezahlte Käufe", "Käufe"), NUTRITION("Ernährung", "Ernährung"), HISTORY("Chronik", "Chronik"), FITNESS("Körper & Bewegung"), FITNESS_SOURCES("Gesundheitsverbindung"), HEALTH_EXTRA("Weitere Gesundheitsdaten"), WORKOUT_SOURCE("Trainingszeitfenster"), BODY("Körpermessungen"), BODY_MANAGE("Messhistorie"), BODY_RAW("Körperverlauf"), ENERGY_COVERAGE("Datenlage für die Energieanalyse"), TRAINING("Trainingsjournal"), QUALITY("Datenqualität"), BATCH_REVIEW("Chargenangaben"), BACKUP("Daten & Sicherungen"), APP_DATA("App & Daten");

}

private val c09Tabs = listOf(WorkspacePage.HOME, WorkspacePage.STOCK, WorkspacePage.PLAN, WorkspacePage.SHOPPING, WorkspacePage.MORE)
private val WorkspacePage.graphRoot: WorkspacePage
    get() = when (this) {
        WorkspacePage.HOME -> WorkspacePage.HOME
        WorkspacePage.STOCK, WorkspacePage.SCAN, WorkspacePage.CATALOG, WorkspacePage.BATCH_REVIEW,
        WorkspacePage.STORAGE_CAPACITY, WorkspacePage.HISTORY -> WorkspacePage.STOCK
        WorkspacePage.PLAN, WorkspacePage.FINDER, WorkspacePage.RECIPES, WorkspacePage.KITCHEN -> WorkspacePage.PLAN
        WorkspacePage.SHOPPING, WorkspacePage.RECEIPT_SCAN, WorkspacePage.OFFERS, WorkspacePage.PURCHASES -> WorkspacePage.SHOPPING
        else -> WorkspacePage.MORE
    }
private val WorkspacePage.graphRoute get() = "${graphRoot.name}_graph"

private const val STOCK_SCAN_ROUTE = "SCAN?mode={mode}"
private const val CATALOG_ROUTE = "CATALOG?query={query}"
private const val BATCH_REVIEW_ROUTE = "BATCH_REVIEW?batch={batch}"
private const val HISTORY_ROUTE = "HISTORY?batch={batch}"
private const val STORAGE_CAPACITY_ROUTE = "STORAGE_CAPACITY?location={location}"
private const val WORKOUT_SOURCE_ROUTE = "WORKOUT_SOURCE/{source}/{record}/{revision}/{fingerprint}"
private const val FINDER_ROUTE = "FINDER/{day}/{portions}?focus={focus}"
private const val OFFERS_ROUTE = "OFFERS?need={need}"
private const val KITCHEN_ROUTE = "KITCHEN?version={version}&position={position}"

/** One Room-backed model shared across all workspace sections. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalWorkspaceApp() {

    val model = rememberLocalDataViewModel()
    val nav = rememberNavController()
    val planner = remember { C13PlannerSession() }
    val stock = remember { EGStockSession() }
    val application = LocalContext.current.applicationContext
    val shopper = remember(application) { C14ShopSession(application) }
    val offersFactory = remember(application) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LiveOffersViewModel(application) as T
    } }
    val sharedOffers: LiveOffersViewModel = viewModel(key = "c13-shared-offers", factory = offersFactory)
    val entry by nav.currentBackStackEntryAsState()
    val pageName = entry?.destination?.route?.substringBefore('/')?.substringBefore('?')
    val current = WorkspacePage.entries.firstOrNull { it.name == pageName } ?: WorkspacePage.HOME
    var initializedC09Range by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!initializedC09Range) {
            val today = AppCalendar.today()
            // Change the legacy initial week only in a pristine candidate.
            // Never replace a date already provided by an explicit meal task.
            if (model.appliedPlanningRange() == (today.toString() to today.plusDays(6).toString()))
                model.showPlanning(today.toString(), 1L)
            initializedC09Range = true
        }
    }
    var catalogFilter by rememberSaveable { mutableStateOf("") }
    val recognitionMode = rememberSaveable { mutableStateOf("Barcode & Produkt") }
    var selectedBatch by rememberSaveable { mutableStateOf("") }
    var selectedHistoryBatch by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedStorageLocation by rememberSaveable { mutableStateOf<String?>(null) }
    fun selectedGraph(): WorkspacePage = nav.currentDestination?.hierarchy
        ?.firstOrNull { it.route?.endsWith("_graph") == true }
        ?.route?.removeSuffix("_graph")?.let { name -> c09Tabs.firstOrNull { it.name == name } }
        ?: WorkspacePage.HOME
    fun selectTab(page: WorkspacePage) {
        if(page!=WorkspacePage.PLAN)planner.mealPickerPage=null
        if (selectedGraph() != page) {
            nav.navigate(page.graphRoute) {
                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        // Like the C09 draft, an intentional tab press goes to the section root.
        // Task links instead preserve the real origin through the regular back stack.
        if (nav.currentDestination?.route != page.name) {
            if (!nav.popBackStack(page.name, false)) nav.navigate(page.name) {
                popUpTo(nav.graph.findStartDestination().id)
                launchSingleTop = true
            }
        }
        nav.currentBackStackEntry?.savedStateHandle?.set("task-link", false)
    }
    fun navigateTask(route: String) {
        nav.navigate(route) { launchSingleTop = true }
        nav.currentBackStackEntry?.savedStateHandle?.set("task-link", true)
    }
    fun go(page: WorkspacePage) {

        when(page) {
            WorkspacePage.RECIPES, WorkspacePage.FINDER -> { planner.tab="Rezepte";selectTab(WorkspacePage.PLAN);return }
            WorkspacePage.KITCHEN -> { planner.tab="Rezepte";planner.request="prepared";selectTab(WorkspacePage.PLAN);return }
            WorkspacePage.OFFERS -> { shopper.tab="Preise";shopper.request="offers";selectTab(WorkspacePage.SHOPPING);return }
            WorkspacePage.PURCHASES -> { shopper.tab="Ausgaben";shopper.request="expenses";selectTab(WorkspacePage.SHOPPING);return }
            WorkspacePage.RECEIPT_SCAN -> { shopper.request="scan";selectTab(WorkspacePage.SHOPPING);return }
            WorkspacePage.SCAN -> { if(recognitionMode.value=="Bon & OCR"){shopper.request="scan";selectTab(WorkspacePage.SHOPPING)}
                else {stock.open(if(recognitionMode.value=="Aliase")"aliases" else "scan");selectTab(WorkspacePage.STOCK)};return }
            WorkspacePage.CATALOG -> { stock.open("catalog",catalogFilter);selectTab(WorkspacePage.STOCK);return }
            WorkspacePage.HISTORY -> { stock.open("history",selectedHistoryBatch);selectTab(WorkspacePage.STOCK);return }
            WorkspacePage.BATCH_REVIEW -> { stock.open("batch",selectedBatch);selectTab(WorkspacePage.STOCK);return }
            WorkspacePage.STORAGE_CAPACITY -> { stock.open("locations",selectedStorageLocation);selectTab(WorkspacePage.STOCK);return }
            WorkspacePage.PLAN -> planner.tab="Kalender"
            WorkspacePage.SHOPPING -> shopper.tab="Liste"
            else -> Unit
        }
        val route = when (page) {
            WorkspacePage.SCAN -> "SCAN?mode=${Uri.encode(recognitionMode.value)}"
            WorkspacePage.CATALOG -> "CATALOG?query=${Uri.encode(catalogFilter)}"
            WorkspacePage.BATCH_REVIEW -> "BATCH_REVIEW?batch=${Uri.encode(selectedBatch)}"
            WorkspacePage.HISTORY -> selectedHistoryBatch?.let { "HISTORY?batch=${Uri.encode(it)}" } ?: page.name
            WorkspacePage.STORAGE_CAPACITY -> selectedStorageLocation?.let { "STORAGE_CAPACITY?location=${Uri.encode(it)}" } ?: page.name
            else -> page.name
        }
        // For root-to-root task links (e.g. Start → Plan) don't accidentally
        // create a second instance when already displaying that root.
        if (page in c09Tabs && nav.currentDestination?.route == page.name) return
        navigateTask(route)
    }
    fun openScanner(receipt: Boolean) {
        if(receipt) {
            shopper.request="scan";selectTab(WorkspacePage.SHOPPING)
        }else {
            recognitionMode.value = "Barcode & Produkt"
            go(WorkspacePage.SCAN)
        }
    }
    fun findMeal(context: C09MealContext) {
        if (context.portions !in 1..Amounts.MAX || runCatching { java.time.LocalDate.parse(context.day) }.isFailure) return
        planner.find(context)
        selectTab(WorkspacePage.PLAN)
    }
    fun openOffers(versionId: String?) {
        shopper.offerVersion=versionId;shopper.request="offers";selectTab(WorkspacePage.SHOPPING)
    }
    fun openPlanAfterSave(context: C09MealContext) {
        // The finder has already saved a confirmed PlanInput. Return to the
        // selected day, never prepare or submit a second plan draft here.
        model.showPlanning(context.day, 1L)
        planner.day = java.time.LocalDate.parse(context.day)
        planner.tab = "Kalender"
        if (nav.currentDestination?.route == FINDER_ROUTE) nav.popBackStack()
        selectTab(WorkspacePage.PLAN)
    }
    fun openSourceWindow(row: de.ernaehrung.demo.data.local.HealthRecordVersionEntity) {
        val target = row.sourceWindowTarget()
        // Each back-stack entry owns its immutable version binding. A second
        // workout must not replace the target of an earlier screen on Back.
        navigateTask(listOf(WorkspacePage.WORKOUT_SOURCE.name, Uri.encode(target.sourcePackage),
            Uri.encode(target.externalId), target.revision.toString(), target.fingerprint).joinToString("/"))
    }
    val c09Labels = listOf("Start", "Bestände", "Planung", "Einkauf", "Mehr")
    val activeC09 = entry?.destination?.hierarchy?.firstOrNull { it.route?.endsWith("_graph") == true }
        ?.route?.removeSuffix("_graph")?.let { name -> c09Tabs.firstOrNull { it.name == name } } ?: WorkspacePage.HOME
    val taskBack = entry?.savedStateHandle?.getStateFlow("task-link", false)?.collectAsState()?.value == true
    Scaffold(containerColor = Color.Transparent,
        modifier = (Modifier.background(C12Background)).imePadding(), topBar = {
        if ((current in setOf(WorkspacePage.PLAN, WorkspacePage.SHOPPING, WorkspacePage.STOCK))) Column(Modifier.fillMaxWidth()
            .statusBarsPadding().padding(horizontal = 16.dp, vertical = 5.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(when(current){WorkspacePage.SHOPPING->"Einkauf";WorkspacePage.STOCK->"Bestände";else->"Planung"}, Modifier.weight(1f), color = C12Ink, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            }
        } else if((current in setOf(WorkspacePage.RECIPE_PREFERENCES,WorkspacePage.PERSONAL_RESTRICTIONS))) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton({if(!nav.popBackStack())selectTab(WorkspacePage.MORE)}){Icon(Icons.AutoMirrored.Outlined.ArrowBack,"Zurück",tint=C12Forest)}
                Text("Vorlieben", Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold,color=C12Ink)
            }
        } else Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (taskBack || current !in c09Tabs) IconButton(
                { if (!nav.popBackStack()) go(WorkspacePage.HOME) }, Modifier.testTag("workspace_back")
            ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Zurück", tint = C12Forest) }
            Spacer(Modifier.weight(1f))
        }
    }, bottomBar = {
        val finderIcons = listOf(Icons.Outlined.Home, Icons.Outlined.Inventory2, Icons.Outlined.CalendarToday,
            Icons.Outlined.ShoppingCart, Icons.Outlined.MoreHoriz)
        C12FinderNavigation(c09Tabs.mapIndexed { i, page ->
            C09NavItem(page.name, c09Labels[i], finderIcons[i], activeC09 == page, "workspace_tab_${page.name}")
        }) { tab -> selectTab(WorkspacePage.valueOf(tab)) }
    }) { padding ->
        NavHost(nav, startDestination = WorkspacePage.HOME.graphRoute, modifier = Modifier.padding(padding).clipToBounds()) {
            fun NavGraphBuilder.register(page: WorkspacePage) {
                val route = when (page) {
                    WorkspacePage.WORKOUT_SOURCE -> WORKOUT_SOURCE_ROUTE
                    WorkspacePage.SCAN -> STOCK_SCAN_ROUTE
                    WorkspacePage.CATALOG -> CATALOG_ROUTE
                    WorkspacePage.BATCH_REVIEW -> BATCH_REVIEW_ROUTE
                    WorkspacePage.HISTORY -> HISTORY_ROUTE
                    WorkspacePage.STORAGE_CAPACITY -> STORAGE_CAPACITY_ROUTE
                    WorkspacePage.KITCHEN -> KITCHEN_ROUTE
                    WorkspacePage.FINDER -> FINDER_ROUTE
                    WorkspacePage.OFFERS -> OFFERS_ROUTE
                    else -> page.name
                }
                val arguments = when (page) {
                    WorkspacePage.SCAN -> listOf(navArgument("mode") { type = NavType.StringType; defaultValue = "Barcode & Produkt" })
                    WorkspacePage.CATALOG -> listOf(navArgument("query") { type = NavType.StringType; defaultValue = "" })
                    WorkspacePage.HISTORY, WorkspacePage.BATCH_REVIEW -> listOf(navArgument("batch") { type = NavType.StringType; nullable = true; defaultValue = null })
                    WorkspacePage.STORAGE_CAPACITY -> listOf(navArgument("location") { type = NavType.StringType; nullable = true; defaultValue = null })
                    WorkspacePage.FINDER -> listOf(navArgument("day") { type = NavType.StringType }, navArgument("portions") { type = NavType.LongType }, navArgument("focus") { type = NavType.StringType; nullable = true; defaultValue = null })
                    WorkspacePage.OFFERS -> listOf(navArgument("need") { type = NavType.StringType; nullable = true; defaultValue = null })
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
                val pageTag = if (page == WorkspacePage.RECEIPT_SCAN) "SCAN" else page.name
                val initialMode = if (page == WorkspacePage.RECEIPT_SCAN) "Bon & OCR"
                    else destination.arguments?.getString("mode") ?: recognitionMode.value
                // Immutable arguments for task links prevent an earlier back-stack
                // entry from inheriting a later product, batch or scanner context.
                val entryRecognitionMode = rememberSaveable { mutableStateOf(initialMode) }
                val content: @Composable ColumnScope.() -> Unit = {
                    if (page.section != null) {
                        LocalDataContent(model, page.section, initialRecognitionMode = initialMode, showSectionNavigation = false,
                            onOpenPurchases = { go(WorkspacePage.PURCHASES) }, initialCatalogQuery = destination.arguments?.getString("query").orEmpty(),
                            onOpenBatchReview = { selectedBatch = it; go(WorkspacePage.BATCH_REVIEW) },
                            onOpenStorageCapacity = { selectedStorageLocation = it; go(WorkspacePage.STORAGE_CAPACITY) },
                            recognitionModeState = entryRecognitionMode,onOpenPlanning = { go(WorkspacePage.PLAN) },
                            onOpenShopping = { go(WorkspacePage.SHOPPING) },
                            onOpenStockHistory = { selectedHistoryBatch = it; go(WorkspacePage.HISTORY) },
                            initialHistoryBatchId = destination.arguments?.getString("batch"),
                            initialIngredient = destination.arguments?.getString("version")?.let { version ->
                                RecipeIngredientTarget(version, requireNotNull(destination.arguments).getInt("position"))
                            },
                            c09MealContext = if (page == WorkspacePage.FINDER) destination.arguments?.let { args ->
                                C09MealContext(requireNotNull(args.getString("day")), args.getLong("portions"), args.getString("focus"))
                            } else null,
                            onFindMeal = ::findMeal,
                            onPlanRecipeWithContext = ({ _: String, context: C09MealContext -> openPlanAfterSave(context) }),
                            onPlanPreparedWithContext = ({ _: String, context: C09MealContext -> openPlanAfterSave(context) }),
                            onFindRecipe = ({ id: String -> findMeal(C09MealContext(AppCalendar.today().toString(), productVersionId = id)) }),
                            onOpenScanner = ({ openScanner(page == WorkspacePage.SHOPPING) }),
                            onOpenOffers = ::openOffers,
                            onOpenKitchen = ({ go(WorkspacePage.KITCHEN) }),
                            c09KitchenStart = (page == WorkspacePage.KITCHEN) && destination.arguments?.getString("version") == null)
                    } else if (page == WorkspacePage.FITNESS || page == WorkspacePage.FITNESS_SOURCES) {
                        val daily by model.daily.collectAsStateWithLifecycle()
                        val requestedDay by model.selectedDay.collectAsStateWithLifecycle()
                        FitnessScreen(onOpenBody = { go(WorkspacePage.BODY) },
                            onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) },
                            onOpenSourceWindow = ::openSourceWindow,
                            onOpenEnergyCoverage = { go(WorkspacePage.ENERGY_COVERAGE) },
                            onOpenTraining = { go(WorkspacePage.TRAINING) },
                            onOpenBodyHistory = { go(WorkspacePage.BODY_RAW) },
                            sourcesOnly = page == WorkspacePage.FITNESS_SOURCES,
                            onOpenSources = { go(WorkspacePage.FITNESS_SOURCES) },
                            trainingContent = { TrainingJournalScreen(onOpenFitness = { go(WorkspacePage.FITNESS_SOURCES) },
                                onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) }, onOpenSourceWindow = ::openSourceWindow, embedded = true) },
                            analysisContent = { FitnessEnergyCoverageScreen(onOpenDiary = { day -> model.showDay(day); go(WorkspacePage.NUTRITION) }, embedded = true) },
                            nutritionContent = {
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
                        LiveOffersScreen(providedModel = sharedOffers, onOpenShopping = { go(WorkspacePage.SHOPPING) }, shopping = shopping.report,
                            onOpenCatalog = { go(WorkspacePage.CATALOG) }, initialNeedVersionId = destination.arguments?.getString("need"))
                    } else if (page == WorkspacePage.BODY || page == WorkspacePage.BODY_MANAGE) {
                        BodyMeasurementScreen(openNewInitially = page == WorkspacePage.BODY)
                    } else if (page == WorkspacePage.ENERGY_COVERAGE) {
                        FitnessEnergyCoverageScreen(onOpenDiary = { day -> model.showDay(day); go(WorkspacePage.NUTRITION) })
                    } else if (page == WorkspacePage.BODY_RAW) {
                        BodyRawHistoryScreen(onOpenEditor = { go(WorkspacePage.BODY_MANAGE) },
                            onOpenHealthExtra = { go(WorkspacePage.HEALTH_EXTRA) })
                    } else if (page == WorkspacePage.TRAINING) {
                        TrainingJournalScreen(onOpenFitness = { go(WorkspacePage.FITNESS_SOURCES) }, onOpenExtra = { go(WorkspacePage.HEALTH_EXTRA) },
                            onOpenSourceWindow = ::openSourceWindow)
                    } else if (page == WorkspacePage.BATCH_REVIEW) {
                        BatchReviewScreen(destination.arguments?.getString("batch").orEmpty())
                    } else if (page == WorkspacePage.BACKUP) {
                        BackupScreen()
                    } else if (page == WorkspacePage.STORAGE_CAPACITY) {
                        StorageCapacityScreen(destination.arguments?.getString("location"), onCreateLocation = { go(WorkspacePage.STOCK) })
                    } else if (page == WorkspacePage.RECIPE_PREFERENCES) {
                        EGPreferences(model)
                    } else if (page == WorkspacePage.PERSONAL_RESTRICTIONS) {
                        EGPreferences(model,"Ausschlüsse")
                    } else if (page == WorkspacePage.NUTRITION_GOALS) {
                        NutritionGoalScreen()
                    } else if (page == WorkspacePage.QUALITY) {
                        DataQualityScreen { issue ->
                            when (issue.target) {
                                DataQualityTarget.CATALOG -> { catalogFilter = issue.argument.orEmpty(); go(WorkspacePage.CATALOG) }
                                DataQualityTarget.ALIASES -> { recognitionMode.value = "Aliase"; go(WorkspacePage.SCAN) }
                                DataQualityTarget.SCAN -> {
                                    shopper.scanId=issue.argument
                                    openScanner(true)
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
                                    planner.tab="Rezepte";planner.editVersion=target.recipeVersionId;planner.request="edit";selectTab(WorkspacePage.PLAN)
                                }
                            }
                        }
                    } else if (page == WorkspacePage.MORE) {
                        ConnectedMoreMenu(::go)
                    } else if (page == WorkspacePage.APP_DATA) {
                        ConnectedAppDataMenu(onOpen = { target ->
                            if (target == WorkspacePage.HISTORY) selectedHistoryBatch = null
                            if (target == WorkspacePage.CATALOG) catalogFilter = ""
                            if (target == WorkspacePage.STORAGE_CAPACITY) selectedStorageLocation = null
                            go(target)
                        })
                    } else {
                        ConnectedHome(model, onOpen = ::go, onFind = ::findMeal, onScan = ::openScanner)
                    }
                }
                if (page == WorkspacePage.PLAN) {
                    C13PlanningScreen(model, planner, sharedOffers, { shopper.tab="Liste";selectTab(WorkspacePage.SHOPPING) },
                        { go(WorkspacePage.RECIPE_PREFERENCES) })
                } else if (page == WorkspacePage.STOCK) {
                    EGStockScreen(model,stock,
                        { id -> findMeal(C09MealContext(AppCalendar.today().toString(),productVersionId=id)) },
                        { shopper.tab="Liste";selectTab(WorkspacePage.SHOPPING) })
                } else if (page == WorkspacePage.SHOPPING) {
                    C14ShoppingScreen(model, shopper, sharedOffers, { planner.tab="Kalender";selectTab(WorkspacePage.PLAN) })
                } else {
                    Box(Modifier.fillMaxSize().testTag("workspace_page_$pageTag")
                        .verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
                    }
                }
            }
            }
            c09Tabs.forEach { root ->
                navigation(startDestination = root.name, route = root.graphRoute) {
                    WorkspacePage.entries.filter { it.graphRoot == root && it !in setOf(
                        WorkspacePage.FINDER,WorkspacePage.RECIPES,WorkspacePage.KITCHEN,
                        WorkspacePage.RECEIPT_SCAN,WorkspacePage.OFFERS,WorkspacePage.PURCHASES,
                        WorkspacePage.SCAN,WorkspacePage.CATALOG,WorkspacePage.HISTORY,WorkspacePage.BATCH_REVIEW,WorkspacePage.STORAGE_CAPACITY) }.forEach { register(it) }
                }
            }
        }
    }
}

/** C09's original home layout, projected from the real Room-backed read model.
 * No demo store, no read-time booking and no mutation of the editor's range. */
@Composable
private fun ConnectedHome(model: LocalDataViewModel, onOpen: (WorkspacePage) -> Unit,
    onFind: (C09MealContext) -> Unit, onScan: (Boolean) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val recognition by model.recognition.collectAsStateWithLifecycle()
    val today = AppCalendar.today()
    val todayIso = today.toString()
    val deadline = today.plusDays(3).toString()
    val weekEnd = today.plusDays(6).toString()
    val planning by remember(model, todayIso) { model.watchFinderPlanning(todayIso, "9999-12-31") }
        .collectAsStateWithLifecycle(initialValue = PlanningUiState())
    val shopping by remember(model, todayIso) { model.watchHomeShopping(ShoppingScope(todayIso, weekEnd, todayIso)) }
        .collectAsStateWithLifecycle(initialValue = ShoppingUiState())
    val intents by remember(model) {
        model.c10ShoppingIntents.watch().map<List<C10IntentEntry>, List<C10IntentEntry>?> { it }.catch { emit(null) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val report = planning.report?.takeIf { it.asOf == todayIso && it.startsOn == todayIso }
    val todayEntries = report?.entries?.filter { it.entry.date == todayIso }
    // A preparation is a task, not a second meal when also paired with its
    // planned portion entry. Neither contributes to actual diary consumption.
    val todayMeals = todayEntries?.filter { it.entry.kind != PlanKind.PREPARATION }
    val todayCooking = todayEntries?.count { it.entry.kind == PlanKind.PREPARATION }
    val stockKnown = !state.loading && state.error == null
    val activeLots = if (stockKnown) state.batches.filter { it.stockAmount > 0L && !it.originReversed } else emptyList()
    val overdue = activeLots.count { it.batch.bestBefore?.let { d -> d < todayIso } == true }
    val expiring = activeLots.count { it.batch.bestBefore?.let { d -> d in todayIso..deadline } == true }
    val useByDue = activeLots.count { it.batch.useBy?.let { d -> d <= deadline } == true }
    val remaining = remember(state.batches, state.locations, report, todayIso, stockKnown) {
        if (stockKnown) c09FinderStock(state, report, todayIso, todayIso) else null
    }
    val freeReady = remember(remaining, state.versions, state.locations, todayIso) {
        remaining?.let { rows ->
            val candidates = rows.filter { it.batch.recipeVersionId != null && it.unit == BaseUnit.PORTION && it.stockAmount > 0L }
            StockOverviewPreviews.select(StockOverviewPreviews.build(state.versions, candidates, state.locations, todayIso),
                usableOnly = true).mapNotNull { it.usableKnownAmount }.fold(BigInteger.ZERO, BigInteger::add)
        }
    }
    val readyLabel = freeReady?.let { java.math.BigDecimal(it, 3).stripTrailingZeros().toPlainString().replace('.', ',') }
    val shopReport = shopping.report?.takeIf { it.scope.startsOn == todayIso && it.scope.endsOn == weekEnd && it.asOf == todayIso }
    val basket = remember(shopReport, intents) {
        val current = shopReport
        val list = intents
        if (current != null && list != null) runCatching { c10BasketNeeds(current, list) }.getOrNull() else null
    }
    val openNeeds = basket?.count { it.amount > 0L } ?: shopReport?.items?.count { it.need.knownMissing > 0L }
    val unresolved = shopReport?.let { it.hasUnresolvedPlanRequirements || it.items.any { row -> row.need.unknownRequirements > 0 } } == true ||
        basket?.any { it.unresolved } == true
    val dayLabel = today.format(DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN))
    fun openToday() { model.showPlanning(todayIso, 1L); onOpen(WorkspacePage.PLAN) }
    fun openWeekShopping() {
        model.showShopping(todayIso, 7L, todayIso, model.appliedShoppingScope().budgetId)
        onOpen(WorkspacePage.SHOPPING)
    }
    ConnectedHeading("Heute", dayLabel)
    PrototypeCard(tone = CardTone.Highlight, modifier = Modifier.testTag("c09_home_meal")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Deine Mahlzeiten", style = MaterialTheme.typography.labelLarge)
                Text(when {
                    todayMeals == null -> if (planning.error == null) "Heutige Planung lädt" else "Planung ungeklärt"
                    todayMeals.isEmpty() -> "Was möchtest du kochen?"
                    todayMeals.size == 1 -> "1 Mahlzeit geplant"
                    else -> "${todayMeals.size} Mahlzeiten geplant"
                }, style = MaterialTheme.typography.headlineSmall)
                if (todayMeals != null) {
                    if (todayMeals.isEmpty()) Text("Mit deinen Vorräten planen.", style = MaterialTheme.typography.bodyMedium)
                    else todayMeals.take(2).forEach { planned ->
                        val entry = planned.entry
                        val name = entry.label ?: state.versions.find { it.id == entry.productVersionId }?.name ?: planned.name
                        val quantity = entry.amount?.let { "${Amounts.format(it)} ${entry.unit.label}" } ?: "Menge ungeklärt"
                        Text("$name · $quantity", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (todayCooking != null && todayCooking > 0) Text("$todayCooking Zubereitungen geplant", style = MaterialTheme.typography.bodySmall)
            }

        }
        if (todayMeals?.isEmpty() != false) {
            PrimaryAction("Mahlzeit finden", { onFind(C09MealContext(todayIso)) }, Modifier.fillMaxWidth().testTag("c09_home_find_meal"))
            TextButton(::openToday, Modifier.align(Alignment.CenterHorizontally).testTag("workspace_go_PLAN")) { Text("Planung ansehen") }
        } else {
            PrimaryAction("Mahlzeiten ansehen", ::openToday, Modifier.fillMaxWidth().testTag("workspace_go_PLAN"))
        }
        if (freeReady != null && freeReady > BigInteger.ZERO) {
            SecondaryAction("$readyLabel vorbereitete Portionen ansehen", { onOpen(WorkspacePage.KITCHEN) }, Modifier.fillMaxWidth())
        } else if (freeReady == null) {
            Text("Verbleibende vorbereitete Portionen noch ungeklärt.", style = MaterialTheme.typography.bodySmall)
        }
    }
    state.error?.let { FeedbackBanner(it, StatusTone.Critical) }
    planning.error?.let { FeedbackBanner(it, StatusTone.Attention) }
    shopping.error?.let { FeedbackBanner(it, StatusTone.Attention) }
    SectionHeading("Vorrat & Einkauf")
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("workspace_home_summary")) {
        val stockCaption = "Chargen im Vorrat"
        val shopCaption = when {
            shopReport == null -> "Einkaufsbedarf wird geprüft"
            basket == null -> "Planfehlmengen · Einkaufsliste noch ungeklärt"
            unresolved -> "offene Artikel · weitere Angaben ungeklärt"
            else -> "offene Artikel · Plan: 7 Tage"
        }
        if (maxWidth >= 340.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectedMetricCard("Vorräte", if (stockKnown) activeLots.size.toString() else "–", stockCaption,
                    Icons.Filled.Inventory2, Modifier.weight(1f).testTag("workspace_go_STOCK")) { onOpen(WorkspacePage.STOCK) }
                ConnectedMetricCard("Dein Einkauf", openNeeds?.toString() ?: "–", shopCaption,
                    Icons.Filled.ShoppingCart, Modifier.weight(1f).testTag("workspace_go_SHOPPING"), ::openWeekShopping)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectedMetricCard("Vorräte", if (stockKnown) activeLots.size.toString() else "–", stockCaption,
                    Icons.Filled.Inventory2, Modifier.fillMaxWidth().testTag("workspace_go_STOCK")) { onOpen(WorkspacePage.STOCK) }
                ConnectedMetricCard("Dein Einkauf", openNeeds?.toString() ?: "–", shopCaption,
                    Icons.Filled.ShoppingCart, Modifier.fillMaxWidth().testTag("workspace_go_SHOPPING"), ::openWeekShopping)
            }
        }
    }
    if (overdue > 0 || expiring > 0 || useByDue > 0) {
        PrototypeCard(tone = CardTone.Warning, modifier = Modifier.testTag("c10_home_deadlines")) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.EventAvailable, null, Modifier.size(28.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Haltbarkeit prüfen", style = MaterialTheme.typography.titleMedium)
                    if (overdue > 0) Text("$overdue · MHD überschritten", style = MaterialTheme.typography.bodyMedium)
                    if (expiring > 0) Text("$expiring · MHD heute bis in 3 Tagen", style = MaterialTheme.typography.bodyMedium)
                    if (useByDue > 0) Text("$useByDue · Verbrauchsdatum erreicht oder in 3 Tagen", style = MaterialTheme.typography.bodyMedium)
                }
                Icon(Icons.Filled.ChevronRight, null)
            }
            val focus = activeLots.filter { row -> row.batch.bestBefore?.let { d -> d in todayIso..deadline } == true &&
                row.batch.release == ReleaseStatus.RELEASED && row.batch.useBy?.let { it < todayIso } != true
            }.minByOrNull { it.batch.bestBefore.orEmpty() }?.batch?.versionId
            if (focus != null) SecondaryAction("Passende Rezepte finden", {
                onFind(C09MealContext(todayIso, productVersionId = focus))
            }, Modifier.fillMaxWidth())
            SecondaryAction("Bestand prüfen", { onOpen(WorkspacePage.STOCK) }, Modifier.fillMaxWidth())
        }
    }
    SectionHeading("Schnell erledigt")
    ConnectedActionCard("Lebensmittel erfassen", "Barcode für den Vorrat", Icons.Filled.QrCodeScanner, { onScan(false) },
        Modifier.testTag("workspace_go_SCAN"))
    val openBonCount = recognition.data?.scans?.count { it.resolution == null }
    ConnectedActionCard("Kassenbon erfassen", if (openBonCount != null && openBonCount > 0) "$openBonCount offene Bonentwürfe" else "Einkauf und Belege prüfen",
        Icons.Filled.ReceiptLong, { onScan(true) }, Modifier.testTag("c09_home_receipt"))
    C14Action("Ernährungstagebuch", "Tatsächlich gegessene Mahlzeiten", Icons.Filled.Book) { onOpen(WorkspacePage.NUTRITION) }

}

@Composable
private fun ConnectedHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground)
        Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ConnectedActionCard(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit,
    modifier: Modifier = Modifier) {
    Box(modifier) { C14Action(title, subtitle, icon, onClick = onClick) }

}

@Composable
private fun ConnectedMetricCard(label: String, count: String, description: String, icon: ImageVector,
    modifier: Modifier, onClick: () -> Unit) {
    Box(modifier) {
        C14Tile(Modifier.clickable(onClick = onClick)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(20.dp), tint = C12Forest)
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = C12Ink)
                Icon(Icons.Filled.ChevronRight, null, Modifier.size(16.dp), tint = C12Forest)
            }
            Text(count, style = MaterialTheme.typography.headlineMedium, color = C12Forest, fontWeight = FontWeight.Bold)
            C14Small(description)
        }
    }

}

@Composable
private fun DestinationRow(title: String, subtitle: String, icon: ImageVector, target: WorkspacePage, onOpen: (WorkspacePage) -> Unit) {
    PrototypeRow(title, subtitle,
        leading = {
            Surface(modifier = Modifier.glassMaterial(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp), GlassLevel.Quiet),
                color = Color.Transparent, shape = RoundedCornerShape(12.dp)) {
                Icon(icon, null, Modifier.padding(10.dp).size(24.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        },
        trailing = { Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        onClick = { onOpen(target) }, modifier = Modifier.testTag("workspace_go_${target.name}"))
}

@Composable
private fun ConnectedMoreMenu(onOpen: (WorkspacePage) -> Unit) {
    ConnectedHeading("Mehr", "Dein persönliches Ernährungsgedächtnis")
    DestinationRow("Ernährungstagebuch", "Mahlzeiten und Nährwerte", Icons.Filled.Book, WorkspacePage.NUTRITION, onOpen)
    DestinationRow("Körper & Bewegung", "Messungen, Training und Analyse", Icons.Filled.DirectionsRun, WorkspacePage.FITNESS, onOpen)
    DestinationRow("Vorlieben", "Rezeptwünsche und Ausschlüsse", Icons.Filled.RestaurantMenu, WorkspacePage.RECIPE_PREFERENCES, onOpen)
    DestinationRow("Einstellungen", "Datenquellen, Datenschutz und Sicherungen", Icons.Filled.Settings, WorkspacePage.APP_DATA, onOpen)

}

/** Real-only services omitted by the synthetic design remain available here.
 * They no longer crowd the main More menu or duplicate the primary tabs. */
@Composable
private fun ConnectedAppDataMenu(onOpen: (WorkspacePage) -> Unit) {
    ConnectedHeading("Einstellungen", "Deine Daten und persönlichen Vorgaben")
    C14Action("Gesundheitsverbindung", "Samsung Health · Rechte und Datenschutz", Icons.Filled.DirectionsRun) { onOpen(WorkspacePage.FITNESS_SOURCES) }
    SectionHeading("Persönliche Vorgaben")
    PrototypeCard {
        DestinationRow("Ernährungsziele", "Zielbereiche und ihre Herkunft", Icons.Filled.RestaurantMenu, WorkspacePage.NUTRITION_GOALS, onOpen)
        HorizontalDivider()
        DestinationRow("Ausschlüsse", "Persönliche Angaben prüfen", Icons.Filled.Settings, WorkspacePage.PERSONAL_RESTRICTIONS, onOpen)
    }
    SectionHeading("Daten und Buchungen")
    PrototypeCard {
        DestinationRow("Produktkatalog", "Produkte und Versionen", Icons.Filled.Inventory2, WorkspacePage.CATALOG, onOpen)
        HorizontalDivider()
        DestinationRow("Bezahlte Käufe", "Zahlungen und Einlagerungen", Icons.Filled.ReceiptLong, WorkspacePage.PURCHASES, onOpen)
        HorizontalDivider()
        DestinationRow("Preise", "Markt- und Produktpreisvergleich", Icons.Filled.ShoppingCart, WorkspacePage.OFFERS, onOpen)
        HorizontalDivider()
        DestinationRow("Lagerorte", "Lagerorte und Kapazitäten", Icons.Filled.Inventory2, WorkspacePage.STORAGE_CAPACITY, onOpen)
        HorizontalDivider()
        DestinationRow("Chronik", "Tatsächliche Buchungen nachvollziehen", Icons.Filled.History, WorkspacePage.HISTORY, onOpen)
    }
    SectionHeading("Datenpflege und Sicherung")
    PrototypeCard {
        DestinationRow("Datenqualität", "Offene Angaben prüfen und korrigieren", Icons.Filled.CheckCircle, WorkspacePage.QUALITY, onOpen)
        HorizontalDivider()
        DestinationRow("Daten & Sicherungen", "Export und Import nach Bestätigung", Icons.Filled.Storage, WorkspacePage.BACKUP, onOpen)
    }
}
