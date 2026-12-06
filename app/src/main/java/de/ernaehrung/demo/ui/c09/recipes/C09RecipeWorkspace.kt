package de.ernaehrung.demo.ui.c09.recipes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.ui.c09.design.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import de.ernaehrung.demo.ui.c09.design.GlassChoice
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.GlassLevel
import de.ernaehrung.demo.ui.c09.design.glassMaterial
import de.ernaehrung.demo.ui.screens.C11RecipeChatSession
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.design.C09DateDialog
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.c09.design.GlassIconButton
import de.ernaehrung.demo.ui.c09.planning.saveC10Meal
import de.ernaehrung.demo.ui.c09.planning.c09DayLabel
import java.util.UUID
import de.ernaehrung.demo.ui.screens.Check
import de.ernaehrung.demo.ui.screens.RecipeLibrary
import de.ernaehrung.demo.ui.screens.WrappingChoices
import java.math.BigInteger
import java.time.LocalDate

@Composable
internal fun RecipeOptionalTools(collapse: Boolean, title: String, content: @Composable () -> Unit) {
    if (collapse) Fold(title) { content() }
    else content()
}

@Composable
internal fun C09RecipeWorkspace(
    state: LocalDataState, blocked: Boolean, model: LocalDataViewModel,
    initial: C09MealContext?, editIngredient: Boolean, productionRequest: Int?,
    onPlanRecipe: ((String, C09MealContext) -> Unit)?,
    onPlanPrepared: ((String, C09MealContext) -> Unit)?,
    aiEditor: @Composable (C09MealContext, ((String) -> Unit)?, C11RecipeChatSession) -> Unit,
    manualEditor: @Composable () -> Unit, kitchen: @Composable () -> Unit,
    c09KitchenStart: Boolean = false
) {
    val today = AppCalendar.today()
    val draftConsent by model.recipeDraftConsentState.collectAsStateWithLifecycle()
    fun invalidateMeal() {
        if (draftConsent.savedRecipeVersionId == null) model.clearRecipeDraftConsent()
    }
    var day by rememberSaveable(initial?.day) { mutableStateOf(initial?.day ?: today.toString()) }
    var portions by rememberSaveable(initial?.portions) { mutableStateOf(Amounts.format(initial?.portions ?: 1000L)) }
    var useFocus by rememberSaveable(initial?.productVersionId) { mutableStateOf(initial?.productVersionId != null) }
    var calendar by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable(initial?.day, initial?.productVersionId, editIngredient, c09KitchenStart) {
        mutableStateOf(when {
            editIngredient -> "Eigene Rezepte"
            initial != null -> "Rezept finden"
            c09KitchenStart -> "Küche"
            else -> "Eigene Rezepte"
        })
    }
    var aiOpen by rememberSaveable(initial?.day, initial?.productVersionId) { mutableStateOf(false) }
    val saving by model.saveState.collectAsStateWithLifecycle()
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDay by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPortions by rememberSaveable { mutableStateOf(0L) }
    var pendingPrepared by rememberSaveable { mutableStateOf(false) }
    var bookingError by remember { mutableStateOf<String?>(null) }
    val latestRecipeReturn by rememberUpdatedState(onPlanRecipe)
    val latestPreparedReturn by rememberUpdatedState(onPlanPrepared)
    val latestFocusId by rememberUpdatedState(initial?.productVersionId?.takeIf { useFocus })
    LaunchedEffect(saving, pendingId) {
        val id = pendingId ?: return@LaunchedEffect
        val completed = model.saveState.value
        if (completed.operationId != id) {
            if (!completed.busy) {
                pendingId = null; pendingVersion = null
                bookingError = "Letzten Planstand nachsehen. Keine automatische Wiederholung."
            }
            return@LaunchedEffect
        }
        if (completed.busy) return@LaunchedEffect
        val version = pendingVersion
        val requestedDay = pendingDay
        val requestedPortions = pendingPortions
        val prepared = pendingPrepared
        pendingId = null
        pendingVersion = null
        if (completed.succeeded && model.consumeC10Success(id) && version != null && requestedDay != null) {
            val result = C09MealContext(requestedDay, requestedPortions, latestFocusId)
            if (prepared) latestPreparedReturn?.invoke(version, result) else latestRecipeReturn?.invoke(version, result)
        } else if (!completed.succeeded) {
            bookingError = completed.message ?: "Mahlzeit nicht gespeichert. Bitte erneut prüfen."
        }
    }
    val isBooking = pendingId != null || saving.busy
    fun plan(version: String, context: C09MealContext, prepared: Boolean) {
        if (blocked || model.saveState.value.busy || model.saveState.value.succeeded || pendingId != null) return
        val id = UUID.randomUUID().toString()
        pendingId = id; pendingVersion = version; pendingDay = context.day
        pendingPortions = context.portions; pendingPrepared = prepared; bookingError = null
        model.saveC10Meal(id, version, context, prepared)
    }
    LaunchedEffect(productionRequest) { if (productionRequest != null) tab = "Küche" }
    val localDay = runCatching { LocalDate.parse(day) }.getOrNull()
    val count = runCatching { Amounts.parse(portions) }.getOrNull()?.takeIf { it in 1..Amounts.MAX }
    val focusId = initial?.productVersionId?.takeIf { useFocus }
    val meal = if (localDay != null && !localDay.isBefore(today) && count != null) C09MealContext(day, count, focusId) else null
    if (tab != "Rezept finden" || initial == null) Heading(if (tab == "Rezept finden") "Mahlzeit finden" else tab)
    if (tab == "Rezept-KI") LaunchedEffect(Unit) { tab = "Rezept finden"; aiOpen = true }
    if (initial == null && tab != "Rezept finden") WrappingChoices(listOf("Rezept finden", "Eigene Rezepte", "Küche"), tab, "c09_recipe_tab_") {
        if (!isBooking && !draftConsent.busy) tab = it
    }
    bookingError?.let { Hint(it) }
    if (isBooking) CircularProgressIndicator()
    val chatSession = remember(meal) { C11RecipeChatSession() }
    if (tab == "Rezept finden") {
        val editable = !draftConsent.busy && !isBooking
        val shortDate = localDay?.format(DateTimeFormatter.ofPattern("d. MMM", Locale.GERMAN)) ?: day
        val dateLabel = if (localDay == today) "Heute, $shortDate" else shortDate
        var precisePortions by rememberSaveable { mutableStateOf(false) }
        C12FinderSlot(header = true) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val dateControl: @Composable (Modifier) -> Unit = { modifier ->
                    Row(modifier.heightIn(min = 46.dp).testTag("c09_recipe_day")
                        .clickable(enabled = editable, role = Role.Button) { calendar = true },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Icon(Icons.Outlined.CalendarToday, null, Modifier.size(22.dp), tint = C12Ink)
                        Text(dateLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, color = C12Ink, fontSize = 14.sp)
                    }
                }
                val portionControl: @Composable (Modifier) -> Unit = { modifier ->
                    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        IconButton({
                            invalidateMeal(); portions = Amounts.format(requireNotNull(count) - 1000L)
                        }, Modifier.size(42.dp).testTag("c09_recipe_portions_minus"),
                            enabled = editable && count != null && count > 1000L) {
                            Box(Modifier.size(29.dp).c12Glass(shape = CircleShape, raised = false), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Remove, "Eine Portion weniger", Modifier.size(19.dp),
                                    tint = if (count != null && count > 1000L) C12Ink else C12Muted.copy(alpha = .45f))
                            }
                        }
                        Box(Modifier.weight(1f).heightIn(min = 46.dp).testTag("c11_portion_amount")
                            .clickable(enabled = editable, role = Role.Button) { precisePortions = true },
                            contentAlignment = Alignment.Center) {
                            Text("${count?.let(Amounts::format) ?: "–"} ${if (count == 1000L) "Portion" else "Portionen"}",
                                color = C12Ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton({
                            invalidateMeal(); portions = Amounts.format((count ?: 0L) + 1000L)
                        }, Modifier.size(42.dp).testTag("c09_recipe_portions_plus"),
                            enabled = editable && (count ?: 0L) <= Amounts.MAX - 1000L) {
                            Box(Modifier.size(29.dp).c12Glass(shape = CircleShape, raised = false), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Add, "Eine Portion mehr", Modifier.size(19.dp), tint = C12Ink)
                            }
                        }
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().testTag("c11_meal_context")
                    .c12Glass().padding(horizontal = 10.dp, vertical = 3.dp)) {
                    if (maxWidth < 285.dp) {
                        Column {
                            dateControl(Modifier.fillMaxWidth())
                            portionControl(Modifier.fillMaxWidth())
                        }
                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        dateControl(Modifier.weight(1f))
                        Box(Modifier.width(1.dp).height(27.dp).background(C12Muted.copy(alpha = .23f)))
                        portionControl(Modifier.weight(1.35f))
                    }
                }
                Row(Modifier.fillMaxWidth().c12Glass().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Rezepte", "KI-Chat").forEachIndexed { index, label ->
                        val selected = if (index == 0) !aiOpen else aiOpen
                        Box(Modifier.weight(1f).heightIn(min = 36.dp)
                            .background(if (selected) C12Sage else Color.Transparent, RoundedCornerShape(14.dp))
                            .testTag(if (index == 0) "c11_recipes_tab" else "c11_chat_tab")
                            .selectable(selected, enabled = editable, role = Role.Tab) { aiOpen = index == 1 },
                            contentAlignment = Alignment.Center) {
                            Text(label, color = C12Ink, fontSize = 16.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }
        }
        if (precisePortions || count == null) C12FinderDialog("Portionen", { if (count != null) precisePortions = false }) {
            OutlinedTextField(portions, {
                if (it.length <= 18 && it != portions) { invalidateMeal(); portions = it }
            }, singleLine = true, enabled = editable, label = { Text("Geplante Portionen") },
                modifier = Modifier.fillMaxWidth().testTag("c09_recipe_portions"))
            if (count == null) Text("Positive Portionszahl mit höchstens drei Nachkommastellen eingeben.")
            C12PrimaryButton("Menge übernehmen", { precisePortions = false }, Modifier.testTag("c11_portions_confirm"), count != null && editable)
        }
        if (localDay == null || localDay < today) Text("Für die Mahlzeit heute oder einen späteren Tag wählen.")
        initial?.productVersionId?.let { id ->
            val name = state.versions.singleOrNull { it.id == id }?.name ?: "Artikelversion $id"
            if (!aiOpen) Check("Rezepte mit $name suchen", useFocus) { if (editable) { invalidateMeal(); useFocus = it } }
        }
        if (calendar) C09DateDialog(localDay ?: today, { calendar = false }, {
            if (day != it.toString()) invalidateMeal()
            day = it.toString(); calendar = false
        }, title = "Tag der Mahlzeit", minDate = today)
    }
    when (tab) {
        "Rezept finden" -> if (meal != null) {
            val planning by remember(model, today) { model.watchFinderPlanning(today.toString(), "9999-12-31") }
                .collectAsStateWithLifecycle(initialValue = PlanningUiState())
            val remaining = remember(state.batches, state.locations, planning.report, day, today) {
                c09FinderStock(state, planning.report, day, today.toString())
            }
            if (!aiOpen) {
                planning.error?.let { Hint(it) }
                if (remaining == null) Text(if (planning.report == null && planning.error == null) "Bestand und Planung werden geladen."
                    else "Offene Mengen oder Planbezüge prüfen. Verbleibender Vorrat ist ungeklärt.")
            }
            if (aiOpen) {
                key(meal.day, meal.portions, meal.productVersionId) {
                    aiEditor(meal, onPlanRecipe?.let { { version -> plan(version, meal, false) } }, chatSession)
                }
            } else {
                Column(Modifier.fillMaxWidth().c12Glass(C12Sage, opacity = .57f).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(27.dp), tint = C12Forest)
                        Text("Was möchtest du kochen?", color = C12Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    C12PrimaryButton("Mit KI ein Rezept finden", { aiOpen = true },
                        Modifier.testTag("c09_recipe_open_ai"), !blocked && !isBooking)
                    Text("Vorrat und Vorlieben werden berücksichtigt.", color = C12Muted,
                        fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
                }
                if (onPlanPrepared != null && meal.day == today.toString()) {
                    ReadyPortionChoices(state, remaining, meal, blocked || isBooking || draftConsent.busy) { version, context ->
                        plan(version, context, true)
                    }
                }
                val recipes = remember(state.recipes, state.ingredients, state.versions, state.locations, remaining, meal) {
                    c09FinderEntries(state, remaining, meal)
                }
                RecipeLibrary(state, blocked || isBooking || draftConsent.busy, model,
                    onPlanRecipe = onPlanRecipe?.let { { id -> plan(id, meal, false) } },
                    finderEntries = recipes, mealContext = meal)
            }
        }
        "Eigene Rezepte" -> {
            if (meal != null && onPlanRecipe != null) Action("Mahlzeit finden", false, "c09_recipe_library_find") { tab = "Rezept finden" }
            RecipeLibrary(state, blocked, model)
            RecipeOptionalTools(!editIngredient, "Eigenes Rezept erfassen oder bearbeiten", manualEditor)
        }
        "Küche" -> {
            Section("Herstellen und verzehren", "Gekochte Portionen und tatsächlich gegessene Mengen getrennt bestätigen.")
            if (state.recipes.isEmpty()) Text("Für die Herstellung zuerst ein eigenes Rezept speichern.")
            kitchen()
        }
    }
}

@Composable
private fun ReadyPortionChoices(state: LocalDataState, remaining: List<BatchRow>?, meal: C09MealContext,
    blocked: Boolean, onPlan: (String, C09MealContext) -> Unit) {
    val groups = remember(state.versions, state.locations, state.ingredients, remaining, meal) {
        val focusRecipes = state.ingredients.filter { it.ingredient.productVersionId == meal.productVersionId }
            .mapTo(mutableSetOf()) { it.ingredient.recipeVersionId }
        val candidates = remaining.orEmpty().filter {
            it.batch.recipeVersionId != null && it.unit == BaseUnit.PORTION && it.stockAmount > 0L &&
                (meal.productVersionId == null || it.batch.versionId == meal.productVersionId || it.batch.recipeVersionId in focusRecipes)
        }
        StockOverviewPreviews.select(StockOverviewPreviews.build(state.versions, candidates, state.locations, meal.day),
            usableOnly = true)
    }
    if (groups.isEmpty()) return
    Section("Bereits gekocht", "Nach vorhandenen Plänen und Lagerfristen rechnerisch verfügbare Portionen.")
    groups.forEach { group ->
        group.usableKnownAmount?.let { amount ->
            val displayed = amount.toBigDecimal().movePointLeft(3).stripTrailingZeros().toPlainString().replace('.', ',')
            Panel {
                Text("${group.name} · $displayed Portionen")
                GlassOutlinedButton({ onPlan(group.versionId, meal) },
                    modifier = Modifier.fillMaxWidth().testTag("c09_ready_plan_${group.versionId}"),
                    enabled = !blocked && amount >= BigInteger.valueOf(meal.portions)) {
                    Text("Vorbereitete Portionen einplanen")
                }
            }
        }
    }
}
