package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.ui.c09.design.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import de.ernaehrung.demo.ui.c09.design.GlassLevel
import de.ernaehrung.demo.ui.c09.design.glassMaterial
import de.ernaehrung.demo.ui.c09.recipes.RecipeOptionalTools
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecipeLibrary(state: LocalDataState, blocked: Boolean, model: LocalDataViewModel,
    onPlanRecipe: ((String) -> Unit)? = null, finderEntries: List<RecipeLibraryEntry>? = null,
    mealContext: C09MealContext? = null) {
    if (mealContext == null) Section("Gespeichertes Rezeptgedächtnis", "Aktuelle Fassungen · offline durchsuchbar")
    var query by remember { mutableStateOf("") }
    var coveredOnly by remember { mutableStateOf(false) }
    var mealPrepOnly by remember { mutableStateOf(false) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var expiringOnly by remember { mutableStateOf(false) }
    val favorites by model.recipeFavoriteState.collectAsStateWithLifecycle()
    val favoriteSave by model.recipeFavoriteSaveState.collectAsStateWithLifecycle()
    val planHandoff by model.recipePlanHandoffState.collectAsStateWithLifecycle()
    val favoriteReady = favorites.snapshot != null && !favorites.readError
    val favoriteRecipeIds = favorites.snapshot?.recipeIds.orEmpty()
    val day = AppCalendar.today().toString()
    val entries = finderEntries ?: remember(state.recipes,state.ingredients,state.versions,state.batches,state.locations,day) {
        RecipeLibraryPreviews.build(state.recipes,state.ingredients.map { it.ingredient },state.versions,
            state.batches,state.locations,day)
    }
    val expiringBatches = remember(state.batches, mealContext) {
        if (mealContext == null) emptySet() else {
            val end = java.time.LocalDate.parse(mealContext.day).plusDays(3).toString()
            state.batches.filter { row -> listOfNotNull(row.batch.useBy, row.batch.bestBefore)
                .any { it in mealContext.day..end } }.mapTo(mutableSetOf()) { it.batch.id }
        }
    }
    val selected = remember(entries,query,coveredOnly,mealPrepOnly,favoritesOnly,favoriteRecipeIds,expiringOnly,expiringBatches) {
        RecipeLibraryPreviews.select(entries,query,coveredOnly,mealPrepOnly,favoritesOnly,favoriteRecipeIds)
            .filter { entry -> !expiringOnly || entry.stock.allocations.any { it.batchId in expiringBatches } }
    }
    if (mealContext != null) {
        Row(Modifier.fillMaxWidth().c12Glass().padding(horizontal = 13.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Search, null, Modifier.size(23.dp), tint = C12Ink)
            BasicTextField(query, { if (it.length <= 160) query = it },
                modifier = Modifier.weight(1f).testTag("recipe_library_search"), singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = C12Ink),
                cursorBrush = SolidColor(C12Forest), decorationBox = { inner ->
                    Box { if (query.isBlank()) Text("Rezept oder Zutat suchen", color = C12Muted); inner() }
                })
        }
        val category = when { expiringOnly -> "Bald verbrauchen"; coveredOnly -> "Aus Vorrat"; else -> "Alle" }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Alle", "Aus Vorrat", "Bald verbrauchen").forEach { label ->
                val isSelected = category == label
                Box(Modifier.c12Glass(if (isSelected) C12Sage else C12Cream, CircleShape, opacity = .82f)
                    .heightIn(min = 33.dp).testTag("c10_recipe_filter_$label")
                    .selectable(isSelected, role = Role.RadioButton) {
                        coveredOnly = label == "Aus Vorrat"; expiringOnly = label == "Bald verbrauchen"
                    }.padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center) {
                    Text(label, color = C12Ink, fontSize = 13.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    } else {
        OutlinedTextField(query,{ if (it.length <= 160) query = it },Modifier.fillMaxWidth().testTag("recipe_library_search"),
            label = { Text("Rezeptname oder Zutaten suchen") },singleLine = true)
        Check("Nur mit vollständig vorhandenen Zutaten",coveredOnly) { coveredOnly = it }
        Check("Nur als Meal Prep gekennzeichnete Rezepte",mealPrepOnly) { mealPrepOnly = it }
        Check("Nur eigene Favoriten",favoritesOnly) { favoritesOnly = it }
    }
    if (favorites.readError) {
        Hint("Favoriten gerade nicht lesbar. Auswahl und Änderungen erst nach erneutem Lesen möglich.")
        OutlinedButton(model::retryRecipeFavorites) { Text("Favoriten neu lesen") }
    } else if (!favoriteReady) Text("Favoritenstand wird gelesen.")
    if (favoriteSave.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    favoriteSave.message?.let { Text(it,Modifier.testTag("recipe_favorite_saved")) }
    favoriteSave.error?.let { Hint(it) }
    planHandoff.error?.let { Hint(it) }
    var moreFilters by remember { mutableStateOf(false) }
    if (mealContext == null) {
        Text("Bestandsprüfung für den gesamten gespeicherten Ansatz am $day. Nur passende Artikelversionen und freigegebene, zeitlich nutzbare Chargen an bestätigten Lagerorten zählen. Keine Reservierung oder Prüfung von Allergenen, Kühlung und Behälterplatz. Vor der Herstellung erneut prüfen.")
        Text(if (favoritesOnly && !favoriteReady) "Favoritenanzahl unbekannt" else "${selected.size} von ${entries.size} Rezepten",
            Modifier.testTag("recipe_library_count"))
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Passende Rezepte", Modifier.weight(1f), color = C12Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (entries.isNotEmpty()) IconButton({ moreFilters = true }, Modifier.size(40.dp)) {
                Icon(Icons.Outlined.Tune, "Weitere Filter", tint = C12Muted)
            }
        }
        if (moreFilters) C12FinderDialog("Weitere Filter", { moreFilters = false }) {
            Check("Nur als Meal Prep gekennzeichnete Rezepte", mealPrepOnly) { mealPrepOnly = it }
            Check("Nur eigene Favoriten", favoritesOnly) { favoritesOnly = it }
        }
    }
    if (favoritesOnly && !favoriteReady) Text("Ohne lesbaren Favoritenstand keine Favoritenauswahl ableitbar.")
    else if (selected.isEmpty()) {
        val noRecipes = if (state.recipes.isEmpty()) "Noch keine Rezepte gespeichert." else "Keine passenden Rezepte."
        if (mealContext != null) Column(Modifier.fillMaxWidth().c12Glass().padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(noRecipes, color = C12Ink, fontWeight = FontWeight.Medium)
            Text(if (state.recipes.isEmpty()) "Finde ein Rezept mit dem KI-Chat und speichere es hier." else "Andere Zutaten oder Filter ausprobieren.",
                color = C12Muted, style = MaterialTheme.typography.bodySmall)
        } else Text(noRecipes)
    }
    selected.forEach { entry ->
        val recipe = entry.recipe
        var expanded by rememberSaveable(recipe.id) { mutableStateOf(false) }
        val cardContents: @Composable ColumnScope.() -> Unit = {
            if (mealContext != null) {
                val missing = entry.stock.ingredients.count { (it.stock.missing ?: 0L) > 0L }
                val unknown = entry.stock.issue != null || entry.stock.ingredients.any { it.stock.missing == null }
                Row(Modifier.fillMaxWidth().testTag("c11_recipe_card_${recipe.id}")
                    .clickable(role = Role.Button) { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // There is no verified recipe photo in the current data model.
                    // Use a neutral culinary symbol rather than a misleading stock photograph.
                    Box(Modifier.size(width = 94.dp, height = 66.dp).c12Glass(C12Sage,
                        RoundedCornerShape(11.dp), raised = false), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.RestaurantMenu, null, Modifier.size(34.dp),
                            tint = MaterialTheme.colorScheme.primary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(recipe.name, color = C12Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        val badge = when {
                            entry.stock.complete -> "Alles im Vorrat"
                            unknown -> "Zutaten prüfen"
                            missing == 1 -> "1 Zutat fehlt"
                            else -> "$missing Zutaten fehlen"
                        }
                        Box(Modifier.background(if (entry.stock.complete) Color(0xFFDCEFD3) else Color(0xFFFFEED7), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Text((if (entry.stock.complete) "✓  " else "ⓘ  ") + badge, fontSize = 12.sp,
                                color = if (entry.stock.complete) Color(0xFF285A1C) else Color(0xFF9A520C))
                        }
                    }
                    Icon(Icons.Filled.ChevronRight, if (expanded) "Rezeptdetails schließen" else "Rezeptdetails öffnen",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (mealContext == null || expanded) {
            val shownPortions = mealContext?.portions ?: recipe.yieldPortions
            if (mealContext == null) Section(recipe.name, "Version ${recipe.revision} · ${Amounts.format(shownPortions)} Soll-Portionen${if (recipe.mealPrep) " · Meal Prep" else ""}")
            else Text("${Amounts.format(shownPortions)} Portionen · ${mealContext.day}", style = MaterialTheme.typography.labelMedium)
            if (mealContext != null) {
                val missing = entry.stock.ingredients.count { (it.stock.missing ?: 0L) > 0L }
                Text(when {
                    entry.stock.complete -> "Zutaten für die geplanten Portionen vorhanden."
                    entry.stock.issue != null -> entry.stock.issue
                    else -> "Zutaten für die geplanten Portionen fehlen."
                }, Modifier.testTag("recipe_library_stock_${recipe.id}"))
                Badge(when {
                    entry.stock.complete -> "Vorrat reicht nach Planung"
                    entry.stock.issue != null || entry.stock.ingredients.any { it.stock.missing == null } -> "Zutaten prüfen"
                    else -> "$missing Zutaten fehlen"
                }, if (entry.stock.complete) Sage else Amber)
                entry.stock.ingredients.filter { (it.stock.missing ?: 0L) > 0L }.forEach { line ->
                    Text("${state.versions.find { it.id == line.versionId }?.name ?: "Zutat"}: ${Amounts.format(requireNotNull(line.stock.missing))} ${line.unit.label} fehlen")
                }
            }

            RecipeOptionalTools(mealContext != null, "Rezept ansehen") {
            val isFavorite = recipe.recipeId in favoriteRecipeIds
            val favoritePrevious = favorites.snapshot?.latest?.get(recipe.recipeId)?.id
            OutlinedButton({ model.setRecipeFavorite(RecipeFavoriteInput(recipe.id,favoritePrevious,!isFavorite)) },
                enabled = favoriteReady && !favoriteSave.busy,modifier = Modifier.testTag("recipe_favorite_${recipe.id}")) {
                Text(if (!favoriteReady) "Favoritenstand unbekannt" else if (isFavorite) "Favorit entfernen" else "Als Favorit merken")
            }
            if (mealContext == null) Text(if (entry.stock.complete) "Zutaten für den gesamten Soll-Ansatz vorhanden." else
                "Zutatenbestand für den gesamten Soll-Ansatz nicht vollständig belegt.",Modifier.testTag("recipe_library_stock_${recipe.id}"))
            entry.ingredients.forEachIndexed { index,line ->
                val displayAmount = if (mealContext == null) line.amount else
                    entry.stock.ingredients.singleOrNull { it.versionId == line.productVersionId }?.amount
                val amountLabel = when {
                    displayAmount != null -> "${Amounts.format(displayAmount)} ${line.unit.label}"
                    line.amount != null -> "${Amounts.format(line.amount)} ${line.unit.label} im Ansatz für ${Amounts.format(recipe.yieldPortions)} Portionen"
                    else -> "Menge unbekannt"
                }
                KV(entry.ingredientNames[index], amountLabel)
            }
            if (!entry.stock.complete) Fold("Fehlende oder ungeklärte Zutaten · ${recipe.name}") {
                entry.stock.issue?.let { Text(it) }
                entry.stock.ingredients.forEach { ingredient ->
                    val name = state.versions.single { it.id == ingredient.versionId }.name
                    val stock = ingredient.stock
                    Text("$name · benötigt ${Amounts.format(ingredient.amount)} ${ingredient.unit.label}")
                    stock.issue?.let { Text(it) }
                    stock.missing?.takeIf { it > 0L }?.let { Text("Fehlend: ${Amounts.format(it)} ${ingredient.unit.label}") }
                    stock.excluded.forEach { Text("Nicht angerechnet: ${Amounts.format(it.amount)} ${ingredient.unit.label} · ${it.reason.label}") }
                }
            }
            if (recipe.steps.isNotBlank()) Fold("Zubereitung · ${recipe.name}") { Text(recipe.steps) }
            RecipePreparationNotes(recipe,"library")
            Fold("Nährwerte pro Rezeptportion · Vorschau") {
                val calculated by remember(model,recipe.id) { model.recipeNutrition(recipe.id) }.collectAsStateWithLifecycle()
                calculated.error?.let { Hint(it) }
                calculated.report?.let { nutrition ->
                    NutrientLines(nutrition,"recipe_${recipe.id}"); QualityNotes(nutrition)
                    Text("Soll-Rezept, keine tatsächliche Mahlzeit. Ein realer Ansatz kann andere Mengen und Ausbeuten haben.")
                } ?: if (calculated.error == null) CircularProgressIndicator() else Unit
            }
            }
            if (mealContext != null && onPlanRecipe != null) {
                Button({ onPlanRecipe(recipe.id) }, enabled = !blocked,
                    modifier = Modifier.fillMaxWidth().testTag("recipe_library_plan_${recipe.id}")) {
                    Text("Für den ${mealContext.day} einplanen")
                }
            }
            OutlinedButton({ model.prepareProductionForRecipe(recipe.id) },enabled = !blocked,
                modifier = Modifier.testTag("recipe_library_prepare_${recipe.id}")) { Text("Herstellung dieser Rezeptfassung vorbereiten") }
            if (onPlanRecipe != null && mealContext == null) OutlinedButton({ onPlanRecipe(recipe.id) },enabled = !blocked,
                modifier = Modifier.testTag("recipe_library_plan_${recipe.id}")) { Text("Neuen Kochplan mit dieser Fassung vorbereiten") }
            }
        }
        if (mealContext != null) Column(Modifier.fillMaxWidth().testTag("recipe_library_${recipe.id}")
            .c12Glass().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = cardContents)
        else Panel(Modifier.testTag("recipe_library_${recipe.id}")) { Column(content = cardContents) }
    }
}
