package de.ernaehrung.demo.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as RecipeGate
import de.ernaehrung.demo.data.integration.RecipeContextContentBinding as ContextBinding
import java.time.OffsetDateTime
import java.time.ZoneOffset
import android.net.Uri
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive

data class LocalDataState(val loading: Boolean = true, val catalog: List<CatalogRow> = emptyList(),
    val batches: List<BatchRow> = emptyList(), val locations: List<StorageLocationEntity> = emptyList(),
    val movements: List<MovementRow> = emptyList(), val error: String? = null,
    val recipes: List<RecipeVersionEntity> = emptyList(), val ingredients: List<IngredientRow> = emptyList(),
    val versions: List<ProductVersionEntity> = emptyList(), val operations: List<OperationRow> = emptyList())
data class SaveState(val busy: Boolean = false, val message: String? = null, val succeeded: Boolean = false,
    val operationId: String? = null, val result: String? = null)
internal data class StockHistoryUiState(val query: StockHistoryQuery = StockHistoryQuery(),
    val report: StockHistoryPage? = null, val loading: Boolean = true, val error: String? = null)
data class DayUiState(val date: String, val report: DayNutrition? = null, val error: String? = null)
data class RecipeNutritionUiState(val report: NutritionResult? = null, val error: String? = null)
data class PlanningUiState(val report: PlanningReport? = null, val error: String? = null)
data class ExecutionUiState(val view: PlanExecutionView? = null, val error: String? = null)
data class ShoppingUiState(val report: ShoppingReport? = null, val error: String? = null)
/** Read-only, opt-in private paid-price history; never an offer or a shopping booking. */
data class HistoricalPaidUiState(
    val scope: HistoricalPaidComparisonScope? = null,
    val report: HistoricalPaidComparison? = null,
    val busy: Boolean = false,
    val error: String? = null
)
data class ExpenseUiState(val report: ExpenseReport? = null, val error: String? = null)
data class RecognitionUiState(val data: RecognitionData? = null, val error: String? = null)
data class AliasUiState(val busy: Boolean = false, val match: AliasMatch? = null, val error: String? = null, val queryText: String = "")
data class LookupUiState(val busy: Boolean = false, val result: ProductLookup? = null, val error: String? = null)
data class ReceiptReviewUiState(val review: ReceiptReview? = null, val resolved: Boolean = false, val error: String? = null)
internal typealias RecipeTypedContext = RecipeGate.Context<
    ContextBinding.Snapshot, ContextBinding.Snapshot, ContextBinding.Snapshot>

/** Read-only host-selected Room context; an unavailable source never becomes zero. */
internal data class RecipeDraftContextUiState(
    val flags: RecipeGate.Flags = RecipeGate.Flags(false, false, false),
    val context: RecipeTypedContext? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val localStock: LocalRecipeStock? = null,
    /** Re-read only the Room sources selected for this exact request. */
    val recheckForReply: (suspend () -> Boolean)? = null
)

/** A host-bound preview and the result of its separate, explicit UI action. */
internal data class RecipeDraftConsentUiState(
    val review: de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Review? = null,
    val busy: Boolean = false,
    val recordedDigest: String? = null,
    val sessionId: String? = null,
    val operationKey: String? = null,
    val attemptVersion: Int = 0,
    val savedRecipeVersionId: String? = null,
    val error: String? = null,
    val previewNutrition: NutritionResult? = null
)

internal data class ProductionPrefillUiState(val recipeVersionId: String, val requestSequence: Int)

data class PhotoUiState(val busy: Boolean = false, val codes: List<String> = emptyList(), val text: PhotoText? = null,
    val method: String? = null, val message: String? = null)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LocalDataViewModel internal constructor(
    private val store: FoodStore,
    private val productLookup: ProductLookupGateway = OpenFoodFactsClient(),
    private val pendingKeyStore: RecipeDraftPendingKeyStore = EphemeralRecipeDraftPendingKeyStore,
    private val personalIntentCacheInvalidator: () -> Unit = {}
) : ViewModel() {
    internal suspend fun saveC13Recipe(key: String, draft: de.ernaehrung.demo.data.ai.C13Recipe) = store.saveC13Recipe(key, draft)
    internal suspend fun planC13Meal(key: String, version: String, day: String, portions: Long, slot: String) =
        store.planC13Meal(key, version, day, portions, slot)
    internal suspend fun addC13Shopping(items: List<de.ernaehrung.demo.data.ai.C13Ingredient>) = store.addC13Shopping(items)
    internal suspend fun c14Checkout(key: String, merchant: String, day: String, paid: Long?, lines: List<C14CheckoutLine>) =
        store.c14Checkout(key, merchant, day, paid, lines)
    internal suspend fun c14SavePurchase(key: String, input: PurchaseInput) = store.savePurchase(key,input,true)
    internal suspend fun c14BookLine(key: String, receiptId: String, input: PurchaseStockInput, product: ProductInput?) =
        store.c14BookLine(key, receiptId, input, product)
    internal suspend fun c14SaveBudget(key: String, input: BudgetInput, previousId: String?) =
        store.saveBudget(key, input, previousId)
    internal suspend fun c14SavePrice(key: String, input: PriceInput, previousId: String?) =
        store.savePrice(key, input, previousId)
    internal suspend fun c14ExpenseStatus(key: String, report: ExpenseReport) =
        store.setExpenseStatus(key, ExpenseStatusInput(report.scope, true, report.snapshot,
            "Alle Ausgaben des angezeigten Zeitraums geprüft"), true)
    internal suspend fun egRecipe(id: String) = store.egRecipe(id)
    internal suspend fun egPlanRecipe(entryId:String) = store.planExecution(entryId).entry.recipeVersionId
    internal suspend fun egChangeMeal(key:String,id:String,day:String?,amount:Long?,slot:String?) = store.egChangeMeal(key,id,day,amount,slot)
    internal suspend fun egCook(key: String,input: ProductionInput,prepId:String?,deviation:Boolean) = store.egCook(key,input,prepId,deviation)
    internal suspend fun egDirectEat(key:String,entryId:String,amount:Long,allocations:List<Allocation>,deviation:Boolean) = store.egDirectEat(key,entryId,amount,allocations,deviation)
    internal suspend fun egEat(key:String,batch:String,amount:Long,meal:String,entryId:String?,deviation:Boolean) =
        store.egEat(key,batch,amount,meal,entryId,deviation)
    internal suspend fun egLocation(name:String) = store.addLocation(java.util.UUID.randomUUID().toString(),name,true)
    internal suspend fun egSaveRecipe(key:String,input:RecipeInput,old:RecipeVersionEntity?) =
        store.saveRecipe(key,input,old?.recipeId,if(old==null)"Eigenes Rezept" else "Rezept bearbeitet",old?.id)
    internal suspend fun egScan(key:String,text:String,method:String,hash:String?) = store.saveReceiptScan(key,text,method,hash)
    internal suspend fun egReceipt(id:String) = store.reviewReceiptScan(id)
    internal suspend fun egAcceptScan(key:String,review:ReceiptReview,input:PurchaseInput,distinct:Boolean) =
        store.acceptReceiptScan(key,review.draft.scan.operationId,input,review.snapshot,true,distinct)
    internal suspend fun egDiscardScan(id:String) = store.discardReceiptScan(java.util.UUID.randomUUID().toString(),id,"Bonentwurf verworfen",true)
    internal suspend fun egPay(id:String) = store.confirmReceiptPayment(java.util.UUID.randomUUID().toString(),id,"Zahlung ausdrücklich bestätigt",true)
    internal suspend fun egCancelPurchase(input:ReversalInput) = store.cancelPurchase(java.util.UUID.randomUUID().toString(),input,true)
    internal suspend fun egReverse(input:ReversalInput) = store.reverse(java.util.UUID.randomUUID().toString(),input,true)
    internal fun egWatchBatchReview(id: String) = store.watchBatchReview(id)
    internal fun egResetPhoto() { if(!photoResult.value.busy) photoResult.value=PhotoUiState() }
    internal val c10ShoppingIntents = store.c10ShoppingIntents
    private val stockHistoryQuery = MutableStateFlow(StockHistoryQuery() to 0L)
    internal val stockHistory = stockHistoryQuery.flatMapLatest { (query, _) ->
        store.watchStockHistory(query).map { StockHistoryUiState(query,it,false) }
            .onStart { emit(StockHistoryUiState(query)) }
            .catch { emit(StockHistoryUiState(query,loading = false,error = "Chronik konnte nicht gelesen werden. Erneut anzeigen.")) }
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5_000,replayExpirationMillis = 0),StockHistoryUiState())
    internal fun showStockHistory(query: StockHistoryQuery) { stockHistoryQuery.value = query to stockHistoryQuery.value.second + 1L }
    internal fun watchOperationDetails(id: String) = store.watchOperationDetails(id)
    private val storageCapacityRefresh = MutableStateFlow(0L)
    internal val storageCapacity: StateFlow<StorageCapacityUiState> = storageCapacityRefresh.flatMapLatest {
        store.watchStorageCapacity().map { StorageCapacityUiState(it) }
            .onStart { emit(StorageCapacityUiState()) }.catch { emit(StorageCapacityUiState(readError = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000,replayExpirationMillis = 0), StorageCapacityUiState())
    internal fun retryStorageCapacity() { storageCapacityRefresh.value += 1L }
    private val recipeFavoriteRefresh = MutableStateFlow(0L)
    internal val recipeFavoriteState: StateFlow<RecipeFavoriteUiState> = recipeFavoriteRefresh.flatMapLatest {
        store.watchRecipeFavorites().map { RecipeFavoriteUiState(it) }
            .onStart { emit(RecipeFavoriteUiState()) }
            .catch { emit(RecipeFavoriteUiState(readError = true)) }
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5_000,replayExpirationMillis = 0),RecipeFavoriteUiState())
    private val recipeFavoriteSaving = MutableStateFlow(RecipeFavoriteSaveState())
    internal val recipeFavoriteSaveState = recipeFavoriteSaving.asStateFlow()
    private var recipeFavoritePending: Pair<RecipeFavoriteInput,String>? = null
    internal fun retryRecipeFavorites() { recipeFavoriteRefresh.value += 1L }
    internal fun setRecipeFavorite(input: RecipeFavoriteInput) {
        if (recipeFavoriteSaving.value.busy || recipeFavoriteState.value.readError || recipeFavoriteState.value.snapshot == null) return
        val key = recipeFavoritePending?.takeIf { it.first == input }?.second ?: java.util.UUID.randomUUID().toString()
        recipeFavoritePending = input to key
        recipeFavoriteSaving.value = RecipeFavoriteSaveState(busy = true)
        viewModelScope.launch {
            try {
                store.setRecipeFavorite(key,input,true)
                recipeFavoritePending = null
                recipeFavoriteSaving.value = RecipeFavoriteSaveState(message = if (input.favorite) "Favorit lokal gespeichert." else "Favorit lokal entfernt.")
            } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
            catch (failure: RuntimeException) {
                recipeFavoriteSaving.value = RecipeFavoriteSaveState(error = failure.message ?: "Favorit konnte nicht geändert werden. Aktuellen Stand erneut prüfen.")
            } finally {
                if (recipeFavoriteSaving.value.busy) recipeFavoriteSaving.value = recipeFavoriteSaving.value.copy(busy = false)
            }
        }
    }
    val recognition: StateFlow<RecognitionUiState> = store.watchRecognition().map { RecognitionUiState(it) }
        .catch { emit(RecognitionUiState(error = "Erkennungsdaten konnten nicht gelesen werden: ${it.message}")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecognitionUiState())
    private val selectedScan = MutableStateFlow("")
    val selectedReceiptScan = selectedScan.asStateFlow()
    val receiptReview: StateFlow<ReceiptReviewUiState> = selectedScan.flatMapLatest { id ->
        if (id.isBlank()) flowOf(ReceiptReviewUiState()) else store.watchRecognition().map { data ->
            if (data.scans.find { it.scan.operationId == id }?.resolution != null) ReceiptReviewUiState(resolved = true)
            else ReceiptReviewUiState(store.reviewReceiptScan(id))
        }.onStart { emit(ReceiptReviewUiState()) }.catch { emit(ReceiptReviewUiState(error = "Bonprüfung konnte nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReceiptReviewUiState())
    fun showReceiptReview(id: String) { selectedScan.value = id }
    private val aliasResult = MutableStateFlow(AliasUiState())
    val aliasLookup = aliasResult.asStateFlow()
    private var aliasJob: kotlinx.coroutines.Job? = null
    fun checkAlias(text: String, merchant: String?, kind: AliasKind) {
        aliasJob?.cancel(); aliasResult.value = AliasUiState(busy = true, queryText = text.trim())
        aliasJob = viewModelScope.launch {
            try {
                val result = store.matchAlias(text, merchant, kind)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                aliasResult.value = AliasUiState(match = result, queryText = text.trim())
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                aliasResult.value = AliasUiState(error = e.message ?: "Zuordnung fehlgeschlagen.")
            }
        }
    }
    fun clearAliasResult() { aliasJob?.cancel(); aliasResult.value = AliasUiState() }
    private val lookupResult = MutableStateFlow(LookupUiState())
    val externalLookup = lookupResult.asStateFlow()
    private var lookupJob: kotlinx.coroutines.Job? = null
    fun lookupProduct(code: String) {
        lookupJob?.cancel(); lookupResult.value = LookupUiState(busy = true)
        lookupJob = viewModelScope.launch {
            try {
                val result = productLookup.lookup(Gtin.parse(code).printed)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                lookupResult.value = LookupUiState(result = result)
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                lookupResult.value = LookupUiState(error = "Produktabfrage: ${e.message ?: "Keine Verbindung."}")
            }
        }
    }
    fun clearProductLookup() { lookupJob?.cancel(); lookupResult.value = LookupUiState() }
    private val photoResult = MutableStateFlow(PhotoUiState())
    val photo = photoResult.asStateFlow()
    fun photoError(message: String) { photoResult.value = PhotoUiState(message = message) }
    fun analyzePhoto(uri: Uri, forReceipt: Boolean, method: String, gateway: PhotoRecognitionGateway, cleanup: () -> Unit = {}) {
        if (photoResult.value.busy) { cleanup(); return }
        photoResult.value = PhotoUiState(busy = true)
        viewModelScope.launch {
            try {
                photoResult.value = if (forReceipt) PhotoUiState(text = gateway.receiptText(uri), method = method)
                else gateway.barcodes(uri).let { codes -> PhotoUiState(codes = codes,
                    message = if (codes.isEmpty()) "Kein gültiger Produktbarcode lesbar. Näher und schärfer fotografieren oder Ziffern eingeben." else "Barcode auswählen und im Katalog prüfen.") }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) { photoResult.value = PhotoUiState(message = "Bilderkennung: ${e.message ?: "Bild nicht lesbar."}") }
            finally { cleanup() }
        }
    }
    private val expenseQuery = MutableStateFlow(AppCalendar.today().let {
        ExpenseScope(it.withDayOfMonth(1).toString(), it.toString()) to 0L
    })
    val expenses: StateFlow<ExpenseUiState> = expenseQuery.flatMapLatest { (scope, _) ->
        store.watchExpenses(scope).map { ExpenseUiState(it) }.onStart { emit(ExpenseUiState()) }
            .catch { emit(ExpenseUiState(error = "Ausgaben konnten nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExpenseUiState())
    fun showExpenses(start: String, end: String) {
        expenseQuery.value = ExpenseScope(start.trim(), end.trim()) to expenseQuery.value.second + 1
    }
    private val shoppingQuery = MutableStateFlow(AppCalendar.today().let {
        ShoppingScope(it.toString(), it.plusDays(6).toString(), it.toString()) to 0L
    })
    val shopping: StateFlow<ShoppingUiState> = shoppingQuery.flatMapLatest { (query, _) ->
        store.watchShopping(query).map { ShoppingUiState(it) }.onStart { emit(ShoppingUiState()) }
            .catch { emit(ShoppingUiState(error = "Einkaufsliste konnte nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShoppingUiState())
    fun showShopping(start: String, days: Long, purchase: String, budgetId: String?) {
        val first = start.trim()
        val last = runCatching { java.time.LocalDate.parse(first).plusDays(days - 1).toString() }.getOrDefault(first)
        shoppingQuery.value = ShoppingScope(first, last, purchase.trim(), budgetId) to shoppingQuery.value.second + 1
    }
    internal fun appliedShoppingScope() = shoppingQuery.value.first

    /** Called only after the plan is saved and the user requested shopping.
     * Extend the current list when possible. For distant dates use that day
     * instead of silently exceeding the reader's supported 56-day window.
     * Regenerate the plan-derived quantities, never duplicate them as wishes.
     */
    internal suspend fun egIncludePlannedShopping(day: String): Boolean {
        val today = AppCalendar.today()
        val target = java.time.LocalDate.parse(day)
        require(target >= today)
        val old = appliedShoppingScope()
        val oldStart = java.time.LocalDate.parse(old.startsOn)
        val oldEnd = java.time.LocalDate.parse(old.endsOn)
        var from = maxOf(today, minOf(oldStart, target))
        var until = maxOf(from, oldEnd, target)
        if (java.time.temporal.ChronoUnit.DAYS.between(from, until) > 55L) {
            from = target
            until = target
        }
        val purchase = maxOf(today, minOf(target, java.time.LocalDate.parse(old.purchaseOn)))
        val next = ShoppingScope(from.toString(), until.toString(), purchase.toString(), old.budgetId)
        val report = store.shoppingReport(next)
        val entries = c10ShoppingIntents.entries()
        c10ShoppingIntents.c14SyncPlan(report, entries)
        showShopping(next.startsOn, java.time.temporal.ChronoUnit.DAYS.between(from, until) + 1, next.purchaseOn, next.budgetId)
        return report.hasUnresolvedPlanRequirements || report.items.any { it.need.unknownRequirements > 0 }
    }
    private val shoppingNavigationMessage = MutableStateFlow<String?>(null)
    internal val shoppingNavigationError = shoppingNavigationMessage.asStateFlow()
    /** Only changes the read scope. Purchase day and budget remain the user's
     * previously applied choices; no plan, list mark, price or actual is saved.
     */
    internal fun prepareShoppingForPlanning(start: String,end: String): Boolean {
        val visible = planning.value
        val report = visible.report
        if (visible.error != null || report == null || report.startsOn != start || report.endsOn != end ||
            planRange.value != (start to end) || PlanningHorizons.labelForRange(start, end) == null) {
            shoppingNavigationMessage.value = "Planungszeitraum geändert oder noch nicht lesbar. Aktuelle Ansicht abwarten und erneut öffnen."
            return false
        }
        val previous = shoppingQuery.value
        shoppingQuery.value = previous.first.copy(startsOn = start,endsOn = end) to previous.second + 1L
        shoppingNavigationMessage.value = null
        return true
    }
    private val shoppingPurchaseHandoff = MutableStateFlow(ShoppingPurchaseHandoffUiState())
    internal val shoppingPurchaseHandoffState = shoppingPurchaseHandoff.asStateFlow()
    internal fun preparePurchaseForShopping(versionId: String,scope: ShoppingScope,snapshot: String): Boolean {
        val visible = shopping.value
        val report = visible.report
        val item = report?.items?.singleOrNull { it.need.versionId == versionId && it.snapshot == snapshot }
        val current = state.value
        if (visible.error != null || report == null || report.scope != scope || shoppingQuery.value.first != scope ||
            current.loading || current.error != null || item == null || current.versions.none { it.id == versionId } ||
            saveState.value.busy || saveState.value.succeeded) {
            shoppingPurchaseHandoff.value = ShoppingPurchaseHandoffUiState(error = "Einkaufsposition oder Vorgang nicht bereit. Aktuelle Liste prüfen und gegebenenfalls einen neuen Vorgang beginnen.")
            return false
        }
        shoppingPurchaseHandoff.value = ShoppingPurchaseHandoffUiState(ShoppingPurchasePrefill(
            java.util.UUID.randomUUID().toString(),versionId,item.need.name))
        return true
    }
    internal fun consumeShoppingPurchase(requestId: String) {
        if (shoppingPurchaseHandoff.value.request?.requestId == requestId)
            shoppingPurchaseHandoff.value = ShoppingPurchaseHandoffUiState()
    }
    internal fun prepareManualPurchase(versionId: String?): Boolean {
        val current = state.value
        val version = versionId?.let { id -> current.catalog.singleOrNull { it.version.id == id }?.version }
        val usableVersion = version != null && version.source != Source.DEMO &&
            current.versions.any { it.id == version.id } &&
            current.versions.none { it.productId == version.productId && it.revision > version.revision }
        if (current.loading || current.error != null || saveState.value.busy || saveState.value.succeeded ||
            (versionId != null && !usableVersion)) {
            shoppingPurchaseHandoff.value = ShoppingPurchaseHandoffUiState(error =
                "Kaufentwurf noch nicht bereit. Katalogstand und laufenden Vorgang prüfen.")
            return false
        }
        shoppingPurchaseHandoff.value = ShoppingPurchaseHandoffUiState(ShoppingPurchasePrefill(
            java.util.UUID.randomUUID().toString(), version?.id, version?.name.orEmpty()))
        return true
    }
    private val historicalPaidResult = MutableStateFlow(HistoricalPaidUiState())
    val historicalPaid = historicalPaidResult.asStateFlow()
    private var historicalPaidJob: kotlinx.coroutines.Job? = null

    /** Explicit shopping-screen lookup; cutoff is never later than the target purchase day. */
    fun showHistoricalPaidForShopping(
        versionId: String, purchaseOn: String, nowMillis: Long = System.currentTimeMillis()
    ) {
        historicalPaidJob?.cancel()
        val scope = try {
            require(versionId.isNotBlank() && nowMillis >= 0L)
            val day = java.time.LocalDate.parse(purchaseOn)
            require(day.toString() == purchaseOn)
            // A purchase date is Berlin-local, not UTC. Never admit observations
            // learned after the local day ended (including DST transitions).
            val endOfPurchaseDayBerlin = AppCalendar.endOfDayMillis(day)
            HistoricalPaidComparisonScope(versionId, purchaseOn,
                minOf(nowMillis, endOfPurchaseDayBerlin))
        } catch (_: Exception) {
            historicalPaidResult.value = HistoricalPaidUiState(
                error = "Kaufdatum oder Produktversion für den privaten Preisvergleich ungültig.")
            return
        }
        historicalPaidResult.value = HistoricalPaidUiState(scope = scope, busy = true)
        historicalPaidJob = viewModelScope.launch {
            try {
                val report = store.historicalPaidComparison(scope)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                historicalPaidResult.value = HistoricalPaidUiState(scope = scope, report = report)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                historicalPaidResult.value = HistoricalPaidUiState(scope = scope,
                    error = "Private Bezahlpreishistorie konnte nicht gelesen werden.")
            }
        }
    }

    private val chosenExecutionEntry = MutableStateFlow("")
    val selectedExecutionEntry = chosenExecutionEntry.asStateFlow()
    val execution: StateFlow<ExecutionUiState> = chosenExecutionEntry.flatMapLatest { entry ->
        if (entry.isBlank()) flowOf(ExecutionUiState()) else store.watchPlanExecution(entry).map { ExecutionUiState(it) }
            .onStart { emit(ExecutionUiState()) }.catch { emit(ExecutionUiState(error = "Ist-Zuordnung konnte nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExecutionUiState())
    fun showExecution(entryId: String) { chosenExecutionEntry.value = entryId }
    private val planRange = MutableStateFlow(AppCalendar.today().let { it.toString() to it.plusDays(6).toString() })
    internal fun appliedPlanningRange() = planRange.value
    val planning: StateFlow<PlanningUiState> = planRange.flatMapLatest { (start, end) ->
        store.watchPlanning(start, end).map { PlanningUiState(it) }.onStart { emit(PlanningUiState()) }
            .catch { emit(PlanningUiState(error = "Planung konnte nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlanningUiState())
    fun showPlanning(start: String, days: Long) {
        val first = start.trim()
        val end = runCatching { java.time.LocalDate.parse(first).plusDays(days - 1).toString() }.getOrDefault(first)
        planRange.value = first to end
    }
    /** Independent read-only projection; selecting a meal never changes the editor range. */
    internal fun watchFinderPlanning(start: String, end: String): kotlinx.coroutines.flow.Flow<PlanningUiState> =
        store.watchPlanning(start, end).map { PlanningUiState(it) }.onStart { emit(PlanningUiState()) }
            .catch { emit(PlanningUiState(error = "Bestandsbedarf konnte nicht gelesen werden: ${it.message}")) }
    private val chosenDay = MutableStateFlow(AppCalendar.today().toString())
    val selectedDay = chosenDay.asStateFlow()
    val daily: StateFlow<DayUiState> = chosenDay.flatMapLatest { date ->
        store.watchDay(date).map { DayUiState(date, it) }.onStart { emit(DayUiState(date)) }
            .catch { emit(DayUiState(date, error = "Tag konnte nicht gelesen werden: ${it.message}")) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DayUiState(chosenDay.value))
    fun showDay(date: String) { chosenDay.value = date.trim() }
    private val recipeReports = mutableMapOf<String, StateFlow<RecipeNutritionUiState>>()
    fun recipeNutrition(id: String): StateFlow<RecipeNutritionUiState> = recipeReports.getOrPut(id) {
        store.watchRecipeNutrition(id).map { RecipeNutritionUiState(it) }
            .catch { emit(RecipeNutritionUiState(error = "Rezept konnte nicht berechnet werden: ${it.message}")) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecipeNutritionUiState())
    }
    private val inventory = combine(store.catalog(), store.batches(), store.locations(), store.movements()) { products, batches, locations, movements ->
        LocalDataState(false, products, batches, locations, movements)
    }
    val state: StateFlow<LocalDataState> = combine(inventory, store.recipes(), store.recipeIngredients(), store.versions(), store.operations()) { stock, recipes, ingredients, versions, operations ->
        stock.copy(recipes = recipes, ingredients = ingredients, versions = versions, operations = operations)
    }.catch { emit(LocalDataState(loading = false, error = "Datenbank konnte nicht gelesen werden. Keine Neuinitialisierung oder Löschung: ${it.message}")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalDataState())
    private val saving = MutableStateFlow(SaveState())
    val saveState = saving.asStateFlow()
    /** A contextual screen may consume only its own successful, completed write.
     * Failure preserves the original id for a safe retry; recomposition cannot replay it. */
    internal fun consumeC10Success(operationId: String): Boolean {
        val completed = saving.value
        if (!completed.succeeded || completed.busy || completed.operationId != operationId) return false
        saving.value = SaveState()
        return true
    }

    /** Independent, read-only home projection; does not change the shopping tab's range. */
    internal fun watchHomeShopping(scope: ShoppingScope): Flow<ShoppingUiState> =
        store.watchShopping(scope).map { ShoppingUiState(it) }
            .onStart { emit(ShoppingUiState()) }
            .catch { emit(ShoppingUiState(error = "Einkauf konnte nicht gelesen werden.")) }

    internal fun saveC10(operationId: String, action: suspend FoodStore.() -> String) =
        save(operationId, action)

    fun newOperation() { if (!saving.value.busy) saving.value = SaveState() }
    suspend fun operationDetails(id: String) = store.operationDetails(id)
    internal suspend fun previewTimedMealStock(versionId: String, amount: Long, date: String, occurredAt: Long) =
        store.previewTimedMealStock(versionId, amount, date, occurredAt)

    fun save(operationId: String, action: suspend FoodStore.() -> String) {
        if (saving.value.busy || saving.value.succeeded) return
        saving.value = SaveState(busy = true, operationId = operationId)
        viewModelScope.launch {
            try {
                val result = store.action()
                saving.value = SaveState(message = "Gespeichert im lokalen Testbereich.\nVorgang: $operationId\nReferenz: $result", succeeded = true, operationId = operationId, result = result)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                saving.value = SaveState(message = "Nicht gespeichert. ${error.message}\nVorgang: $operationId", operationId = operationId)
            }
        }
    }

    // A session is created only from separately reviewed host catalog facts.
    // A model digest, a caller-supplied Boolean or a recomposition cannot create
    // a durable consent. No recipe/stock/consumption write occurs in this flow.
    private data class PendingRecipeDraft(
        val operationKey: String,
        /** Ephemeral gesture identity: never persisted or supplied by the draft. */
        val sessionId: String,
        val json: String,
        val request: de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Request,
        val confirmations: Map<String, de.ernaehrung.demo.data.integration.RecipeCatalogEvidence.ConfirmedLine>,
        val reviewedStates: Map<String, de.ernaehrung.demo.data.integration.RecipeDraftHostGate.State>,
        val review: de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Review,
        val context: RecipeTypedContext?,
        val trustedContextSnapshotAt: OffsetDateTime?,
        val previewNutrition: NutritionResult?
    )
    private val recipeContext = MutableStateFlow(RecipeDraftContextUiState())
    internal val recipeContextState = recipeContext.asStateFlow()
    private var recipeContextJob: kotlinx.coroutines.Job? = null

    /** Explicitly opt in to independent Room snapshots; never a booking. */
    internal fun requestRecipeDraftContext(flags: RecipeGate.Flags) {
        if (recipeConsentJob?.isActive == true || recipeSaveJob?.isActive == true) return
        recipeContextJob?.cancel()
        clearRecipeDraftConsent()
        recipeContext.value = RecipeDraftContextUiState(flags = flags, busy = true)
        recipeContextJob = viewModelScope.launch {
            try {
                val today = AppCalendar.today()
                val scope = if (flags.considerShopping)
                    ShoppingScope(today.toString(), today.plusDays(7).toString(), today.toString())
                else null
                val (context, localStock) = store.readLocalRecipeContext(flags, scope)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                recipeContext.value = RecipeDraftContextUiState(flags, context, localStock = localStock,
                    recheckForReply = { recipeReplyContextMatches(flags, scope, context) })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                recipeContext.value = RecipeDraftContextUiState(flags, error =
                    "Lokaler Rezeptkontext nicht verfügbar: ${e.message}")
            }
        }
    }

    private suspend fun recipeReplyContextMatches(flags: RecipeGate.Flags, scope: ShoppingScope?, original: RecipeTypedContext): Boolean {
        val binding = original.contentBinding ?: return false
        if (recipeContext.value.context !== original) return false
        val fresh = store.readRecipeTypedContext(flags, scope)
        val checkedAt = fresh.contentBinding?.snapshotAt ?: return false
        // A new read has its own capture instant. Compare its actual scope, revisions and rows at the original instant.
        return recipeContext.value.context === original && !checkedAt.isBefore(binding.snapshotAt) &&
            ContextBinding.matches(binding, flags, fresh.stock?.copy(capturedAt = binding.snapshotAt),
                fresh.shopping?.copy(capturedAt = binding.snapshotAt), fresh.offers?.copy(capturedAt = binding.snapshotAt))
    }

    internal fun clearRecipeDraftContext() {
        if (recipeConsentJob?.isActive == true || recipeSaveJob?.isActive == true) return
        recipeContextJob?.cancel()
        recipeContext.value = RecipeDraftContextUiState()
        clearRecipeDraftConsent()
    }

    private val recipeDraftConsent = MutableStateFlow(RecipeDraftConsentUiState())
    internal val recipeDraftConsentState = recipeDraftConsent.asStateFlow()
    private var pendingRecipeDraft: PendingRecipeDraft? = null
    // This is a durable Room consent key, not cryptographic human identity proof.
    private var pendingReviewedSave: PendingRecipeDraft? = null
    private val productionPrefill = MutableStateFlow<ProductionPrefillUiState?>(null)
    private var productionPrefillSequence = 0
    internal val productionPrefillState = productionPrefill.asStateFlow()

    /** UI handoff only: never books a production or consumes stock. */
    internal fun prepareProductionForSavedRecipe(recipeVersionId: String) {
        if (recipeVersionId.isNotBlank() &&
            recipeDraftConsent.value.savedRecipeVersionId == recipeVersionId) {
            // This exact version was already persisted by the separately
            // validated save, even before the general library is collected.
            publishProductionPrefill(recipeVersionId)
        }
    }

    /** A library selection only opens the actual-amount form; no allocation or confirmation is supplied. */
    internal fun prepareProductionForRecipe(recipeVersionId: String) {
        val current = state.value
        if (!current.loading && current.error == null && current.recipes.any { it.id == recipeVersionId }) {
            publishProductionPrefill(recipeVersionId)
        }
    }
    private fun publishProductionPrefill(recipeVersionId: String) {
        productionPrefillSequence = Math.incrementExact(productionPrefillSequence)
        productionPrefill.value = ProductionPrefillUiState(recipeVersionId,productionPrefillSequence)
    }
    /** A consumed UI selection must not reopen/reset a later form after recreation. */
    internal fun consumeProductionPrefill(requestSequence: Int) {
        if (productionPrefill.value?.requestSequence == requestSequence) productionPrefill.value = null
    }
    private val recipePlanHandoff = MutableStateFlow(RecipePlanHandoffUiState())
    internal val recipePlanHandoffState = recipePlanHandoff.asStateFlow()
    internal fun prepareRecipePlanDraft(recipeVersionId: String, date: String? = null, portions: Long? = null): Boolean {
        val current = state.value
        val recipe = current.recipes.singleOrNull { it.id == recipeVersionId }
        if (current.loading || current.error != null || recipe == null || saveState.value.busy || saveState.value.succeeded || !validMealContext(date, portions)) {
            recipePlanHandoff.value = RecipePlanHandoffUiState(error = "Rezeptfassung oder Vorgang nicht bereit. Aktuellen Stand prüfen und gegebenenfalls einen neuen Vorgang beginnen.")
            return false
        }
        if (date != null) showPlanning(date, 1L)
        recipePlanHandoff.value = RecipePlanHandoffUiState(RecipePlanPrefill(java.util.UUID.randomUUID().toString(),recipe.id,recipe.name,date,portions))
        return true
    }
    private fun validMealContext(date: String?, portions: Long?): Boolean =
        if (date == null) portions == null else portions != null && portions in 1..Amounts.MAX &&
            runCatching { java.time.LocalDate.parse(date) >= AppCalendar.today() }.getOrDefault(false)

    /** Prepared food is a plan draft only; the normal planning reader determines FEFO availability. */
    internal fun preparePreparedPlanDraft(versionId: String, date: String, portions: Long): Boolean {
        val current = state.value
        val version = current.versions.singleOrNull { it.id == versionId && it.baseUnit == BaseUnit.PORTION }
        val hasEvidence = current.batches.any { row ->
            row.batch.versionId == versionId && row.stockAmount > 0 && !row.originReversed &&
                row.batch.recipeVersionId != null && row.batch.release == ReleaseStatus.RELEASED
        }
        if (current.loading || current.error != null || version == null || !hasEvidence ||
            saveState.value.busy || saveState.value.succeeded || !validMealContext(date, portions)) {
            recipePlanHandoff.value = RecipePlanHandoffUiState(error = "Fertigportion oder Vorgang nicht bereit. Chargen und aktuellen Stand prüfen.")
            return false
        }
        showPlanning(date, 1L)
        recipePlanHandoff.value = RecipePlanHandoffUiState(RecipePlanPrefill(
            java.util.UUID.randomUUID().toString(), "", version.name, date, portions, version.id))
        return true
    }
    internal fun consumeRecipePlanDraft(requestId: String) {
        if (recipePlanHandoff.value.request?.requestId == requestId) recipePlanHandoff.value = RecipePlanHandoffUiState()
    }
    private var recipeSaveJob: kotlinx.coroutines.Job? = null
    private var recipePreviewJob: kotlinx.coroutines.Job? = null
    private var recipeConsentJob: kotlinx.coroutines.Job? = null

    private val personalSource = MutableStateFlow(PersonalRestrictionUiState())
    internal val personalRestrictionState = personalSource.asStateFlow()
    private var personalRevisionFloor = 0
    private var personalSourceSeen = false
    private var personalBinding: String? = null
    private val personalRefresh = MutableStateFlow(0L)
    init {
        viewModelScope.launch {
            personalRefresh.flatMapLatest {
                store.watchPersonalRestrictions().map { PersonalRestrictionUiState(it) }
                    .onStart { emit(PersonalRestrictionUiState()) }
                    .catch { emit(PersonalRestrictionUiState(readError = true)) }
            }.collect { state ->
                if (state.snapshot != null) acceptPersonalSource(state.snapshot)
                else {
                    if (state.readError) invalidatePersonalRecipeIntent()
                    personalSource.value = state
                }
            }
        }
    }
    private fun invalidatePersonalRecipeIntent(clearCache: Boolean = false) {
        // In-flight transactions finish atomically. Dropping their UI/session
        // references prevents a late callback from restoring erased profile data.
        recipePreviewJob?.cancel()
        pendingRecipeDraft = null; pendingReviewedSave = null
        productionPrefill.value = null
        recipeDraftConsent.value = RecipeDraftConsentUiState()
        runCatching { pendingKeyStore.discard() }
        if (clearCache) runCatching { personalIntentCacheInvalidator() }
    }
    private fun acceptPersonalSource(data: PersonalRestrictionSnapshot) {
        val revision = data.latest?.revision ?: 0
        if (revision < personalRevisionFloor) return // Never replay a pre-purge Room emission.
        personalRevisionFloor = revision
        if (personalSourceSeen && data.binding != personalBinding) invalidatePersonalRecipeIntent(clearCache = true)
        personalSourceSeen = true; personalBinding = data.binding
        personalSource.value = PersonalRestrictionUiState(data)
    }
    internal fun retryPersonalRestrictions() {
        personalRefresh.value += 1L
    }
    internal fun personalRestrictionEditor() = PersonalRestrictionViewModel(store) { kind, outcome ->
        if (kind != PersonalRestrictionRules.PROPOSE) {
            personalRevisionFloor = maxOf(personalRevisionFloor, outcome.revision)
            invalidatePersonalRecipeIntent(clearCache = true)
            personalSource.value = PersonalRestrictionUiState()
            retryPersonalRestrictions()
        }
    }

    /** A changed import or independent evidence selection invalidates a previous preview.
     * An already committed consent remains in the durable ledger and cannot be undone here.
     */
    internal fun clearRecipeDraftConsent() {
        // An explicit consent already in-flight must finish or fail transactionally.
        // Editing cannot silently cancel an action that may have committed to Room.
        if (recipeConsentJob?.isActive == true || recipeSaveJob?.isActive == true) return
        recipePreviewJob?.cancel()
        pendingRecipeDraft = null
        pendingReviewedSave = null
        productionPrefill.value = null
        // Editing invalidates the gesture, never the short-lived opaque key:
        // retyping JSON after process death must not erase its pending operation.
        // A different revalidated digest replaces the key on the next preview.
        recipeDraftConsent.value = RecipeDraftConsentUiState()
    }

    /** Explicitly abandon the pending key. A Room consent is never undone. */
    internal fun discardPendingRecipeDraftConsent() {
        if (recipeConsentJob?.isActive == true) return
        clearRecipeDraftConsent()
        pendingKeyStore.discard()
    }

    /** Caller must gather independently confirmed mapping, basis, state and allergen facts.
     * This does not accept generator-provided confirmations or auto-enable a draft.
     */
    internal fun prepareRecipeDraftConsent(
        json: String,
        request: de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Request,
        confirmations: Map<String, de.ernaehrung.demo.data.integration.RecipeCatalogEvidence.ConfirmedLine>,
        reviewedStates: Map<String, de.ernaehrung.demo.data.integration.RecipeDraftHostGate.State>
    ) {
        // Never cancel a consent that may already have committed inside Room.
        // A second programmatic preview request must wait for the first transaction.
        if (recipeConsentJob?.isActive == true || recipeSaveJob?.isActive == true) return
        recipePreviewJob?.cancel()
        pendingRecipeDraft = null
        pendingReviewedSave = null
        productionPrefill.value = null
        recipeDraftConsent.value = RecipeDraftConsentUiState(busy = true)
        val immutableFacts = confirmations.mapValues { (_, line) ->
            line.copy(allergens = line.allergens.toMap())
        }
        val immutableRequest = request.copy(confirmedRestrictions = request.confirmedRestrictions.toSet())
        val needsContext = request.flags.considerStock || request.flags.considerShopping ||
            request.flags.considerOffers
        val selectedContext = recipeContext.value.takeIf {
            needsContext && !it.busy && it.flags == request.flags
        }?.context
        val selectedAt = selectedContext?.contentBinding?.snapshotAt?.let {
            OffsetDateTime.ofInstant(it, ZoneOffset.UTC)
        }
        recipePreviewJob = viewModelScope.launch {
            try {
                val review = store.previewRecipeDraftV1(json, immutableRequest,
                    immutableFacts, reviewedStates.toMap(), selectedContext, selectedAt)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val ready = review.status ==
                    de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Status.READY_FOR_EXPLICIT_SAVE &&
                    review.input != null && review.approvalBasisDigest != null
                val previewNutrition = if (ready)
                    store.previewRecipeNutrition(requireNotNull(review.input)) else null
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                // A fresh host revalidation may discover a durable consent from
                // before process death. Never silently record a second checkpoint.
                val recordedKey = if (ready)
                    store.recordedRecipeDraftV1ConsentKey(requireNotNull(review.approvalBasisDigest))
                else null
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (ready && recordedKey == null) {
                    // Only an opaque key survives process death. The new UI session
                    // must still require a fresh, independent explicit gesture.
                    val digest = requireNotNull(review.actionScopeDigest)
                    var key = pendingKeyStore.resumeOrCreate(digest)
                    // A crash may leave a 24h pending key even though its Room
                    // consent was committed and has since expired (5 min).
                    // Never present a fresh device gesture for a consumed key:
                    // FoodStore would reject it as an attempted consent renewal.
                    if (store.isRecipeDraftOperationKeyUnavailable(key)) {
                        pendingKeyStore.discard()
                        key = pendingKeyStore.resumeOrCreate(digest)
                        check(!store.isRecipeDraftOperationKeyUnavailable(key)) {
                            "Neue Rezeptvorgangs-ID konnte nicht sicher erstellt werden."
                        }
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    pendingRecipeDraft = PendingRecipeDraft(
                        key, java.util.UUID.randomUUID().toString(), json, immutableRequest,
                        immutableFacts, reviewedStates.toMap(), review,
                        selectedContext, selectedAt, previewNutrition)
                } else if (recordedKey != null) {
                    // Recovered Room consent permits a separate save gesture,
                    // never replay of a previous device-authentication result.
                    pendingReviewedSave = PendingRecipeDraft(
                        recordedKey, "", json, immutableRequest, immutableFacts,
                        reviewedStates.toMap(), review, selectedContext, selectedAt, previewNutrition)
                    // A durable Room checkpoint wins over a stale pending-key file.
                    runCatching {
                        pendingKeyStore.finish(requireNotNull(review.actionScopeDigest), recordedKey)
                    }
                }
                recipeDraftConsent.value = RecipeDraftConsentUiState(review = review,
                    recordedDigest = if (recordedKey != null) review.approvalBasisDigest else null,
                    sessionId = pendingRecipeDraft?.sessionId,
                    operationKey = pendingRecipeDraft?.operationKey,
                    previewNutrition = previewNutrition)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                recipeDraftConsent.value = RecipeDraftConsentUiState(error =
                    "Rezeptvorschau konnte nicht geprüft werden: ${e.message}")
            }
        }
    }

    /** Fresh host-issued nonce: cannot survive process death or authorize another digest. */
    internal fun beginRecipeDraftCredentialAction(digest: String): String? {
        val session = pendingRecipeDraft ?: return null
        if (recipeDraftConsent.value.busy ||
            recipeDraftConsent.value.recordedDigest != null ||
            session.review.approvalBasisDigest != digest) return null
        return runCatching {
            store.beginRecipeDraftCredentialAction(session.operationKey, requireNotNull(session.review.actionScopeDigest))
        }.getOrNull()
    }

    /** Invoked exclusively by the explicit RecipeDraftConsentReview callback.
     * Revalidation and the durable operation ledger remain inside FoodStore.
     * This is UI-action provenance, not an authenticated human identity.
     */
    internal fun confirmRecipeDraftConsent(approvalBasisDigest: String, sessionId: String?,
        actionProof: de.ernaehrung.demo.data.local.RecipeActionProof? = null) {
        val session = pendingRecipeDraft ?: return
        if (recipeDraftConsent.value.busy ||
            recipeDraftConsent.value.recordedDigest != null ||
            session.review.approvalBasisDigest != approvalBasisDigest ||
            session.sessionId != sessionId) return
        recipeDraftConsent.value = recipeDraftConsent.value.copy(busy = true, error = null)
        recipeConsentJob = viewModelScope.launch {
            try {
                val recorded = store.recordReviewedRecipeDraftV1Consent(
                    session.operationKey, session.json, session.request,
                    session.confirmations, session.reviewedStates, session.review, true,
                    context = session.context,
                    trustedContextSnapshotAt = session.trustedContextSnapshotAt,
                    actionProof = actionProof)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                // Room is authoritative. Cleanup failure cannot turn a committed
                // consent into a false UI failure or trigger an automatic retry.
                runCatching { pendingKeyStore.finish(requireNotNull(session.review.actionScopeDigest), session.operationKey) }
                if (pendingRecipeDraft === session) {
                    pendingRecipeDraft = null
                    pendingReviewedSave = session
                    // Room and cleanup have completed. Release the write guard
                    // before publishing editable state: a StateFlow observer can
                    // immediately invalidate this preview from inside the emit.
                    recipeConsentJob = null
                    recipeDraftConsent.value = RecipeDraftConsentUiState(
                        review = session.review, recordedDigest = recorded,
                        previewNutrition = session.previewNutrition)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (pendingRecipeDraft === session) {
                    recipeConsentJob = null
                    recipeDraftConsent.value = RecipeDraftConsentUiState(
                        review = session.review, sessionId = session.sessionId,
                        operationKey = session.operationKey,
                        attemptVersion = recipeDraftConsent.value.attemptVersion + 1,
                        previewNutrition = session.previewNutrition,
                        error = "Bestätigung nicht gespeichert: ${e.message}")
                }
            }
        }
    }

    /** A separate save gesture after durable consent; FoodStore revalidates the
     * original JSON, catalog evidence, digest and operation key in one transaction.
     * This only persists a recipe version; it never books cooking or eating.
     */
    internal fun saveConfirmedRecipeDraft(approvalBasisDigest: String) {
        val session = pendingReviewedSave ?: return
        val state = recipeDraftConsent.value
        if (state.busy || state.savedRecipeVersionId != null ||
            state.recordedDigest != approvalBasisDigest ||
            session.review.approvalBasisDigest != approvalBasisDigest) return
        recipeDraftConsent.value = state.copy(busy = true, error = null)
        recipeSaveJob = viewModelScope.launch {
            try {
                val version = store.saveReviewedRecipeDraftV1(
                    session.operationKey, session.json, session.request,
                    session.confirmations, session.reviewedStates, session.review, true,
                    context = session.context,
                    trustedContextSnapshotAt = session.trustedContextSnapshotAt)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (pendingReviewedSave === session) {
                    pendingReviewedSave = null
                    recipeSaveJob = null
                    recipeDraftConsent.value = recipeDraftConsent.value.copy(
                        busy = false, savedRecipeVersionId = version, error = null)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (pendingReviewedSave === session) {
                    recipeSaveJob = null
                    recipeDraftConsent.value = recipeDraftConsent.value.copy(
                        busy = false, error = "Rezeptversion nicht gespeichert: ${error.message}")
                }
            }
        }
    }
}
