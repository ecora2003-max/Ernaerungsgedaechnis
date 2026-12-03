package de.ernaehrung.demo

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.AtomicFile
import androidx.test.runner.AndroidJUnitRunner
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.data.ai.*
import de.ernaehrung.demo.data.fitness.*
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File

/** Explicit CI phases in separate actual app processes. No test component is
 * shipped in the application; synthetic fixtures never touch a physical phone.
 */
class SyntheticPersistenceInstrumentation : AndroidJUnitRunner() {
    private lateinit var request: Bundle
    override fun onCreate(arguments: Bundle?) {
        request = Bundle(arguments ?: Bundle())
        // Real supplier traffic is opt-in and isolated from the offline suite.
        // Filtering does not skip a failed test or count a compile as a pass.
        val liveClass = "de.ernaehrung.demo.PublicRetailerLiveOnDeviceTest"
        val visualClasses = listOf("de.ernaehrung.demo.VisualRuntimeOnDeviceTest",
            "de.ernaehrung.demo.VisualBackupPreviewOnDeviceTest", "de.ernaehrung.demo.VisualFitnessCoverageOnDeviceTest",
            "de.ernaehrung.demo.VisualCatalogImeScrollOnDeviceTest", "de.ernaehrung.demo.VisualBodyCorrectionOnDeviceTest",
            "de.ernaehrung.demo.VisualBodyRawSourceOnDeviceTest",
            "de.ernaehrung.demo.VisualWorkoutHistoryOnDeviceTest",
            "de.ernaehrung.demo.VisualPlanningShoppingOnDeviceTest", "de.ernaehrung.demo.VisualReceiptReviewOnDeviceTest",
            "de.ernaehrung.demo.VisualRecipeCheckpointOnDeviceTest", "de.ernaehrung.demo.VisualNutritionDiaryOnDeviceTest",
            "de.ernaehrung.demo.VisualShoppingBudgetUnresolvedOnDeviceTest", "de.ernaehrung.demo.VisualDataQualityHandoffOnDeviceTest",
            "de.ernaehrung.demo.VisualRecipePieceReviewOnDeviceTest",
            "de.ernaehrung.demo.VisualTimedFefoMealOnDeviceTest",
            "de.ernaehrung.demo.VisualWorkspaceHomeTasksOnDeviceTest",
            "de.ernaehrung.demo.VisualBarcodeHistoryOnDeviceTest",
            "de.ernaehrung.demo.VisualUnidentifiedMealOnDeviceTest",
            "de.ernaehrung.demo.VisualRecipePaginationOnDeviceTest")
        if (request.getString("eg_live_source") == "true") {
            require(request.getString("class") == liveClass) { "Explicit live test class required" }
        } else request.putString("notClass", listOfNotNull(request.getString("notClass"), liveClass).filter { it.isNotBlank() }.joinToString(","))
        if (request.getString("eg_visual_runtime") == "true") {
            require(request.getString("class") in visualClasses && !request.containsKey("phase")) {
                "Visual recording requires explicit selection of the visual test class"
            }
        } else {
            request.putString("notClass", (listOfNotNull(request.getString("notClass")) + visualClasses)
                .filter { it.isNotBlank() }.joinToString(","))
        }
        val reinstallClass = "de.ernaehrung.demo.StandardBackupReinstallOnDeviceTest"
        if (request.getString("eg_backup_reinstall") == "true") {
            val methods = setOf("exportStandardBackup", "restoreIntoNewInstallation", "verifyPersistedRestoreAndRetry")
            require(methods.any { request.getString("class") == "$reinstallClass#$it" } &&
                !request.containsKey("phase") && !request.containsKey("eg_live_source") && !request.containsKey("eg_visual_runtime")) {
                "Reinstall proof requires one explicit offline backup phase"
            }
        } else {
            request.putString("notClass", listOfNotNull(request.getString("notClass"), reinstallClass)
                .filter { it.isNotBlank() }.joinToString(","))
        }
        super.onCreate(request)
    }

    override fun onStart() {
        // Normal connectedAndroidTest remains the unchanged AndroidJUnitRunner
        // suite. Only an explicit separate host invocation selects a proof phase.
        if (!request.containsKey("phase")) { super.onStart(); return }
        val result = Bundle()
        try {
            check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone")) {
                "Persistence proof requires a disposable emulator"
            }
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) { "Debug subject required" }
            val proof = requireNotNull(request.getString("proof_id"))
            require(proof.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")))
            val source = requireNotNull(request.getString("source_sha"))
            require(source.matches(Regex("[0-9a-f]{40}")))
            val phase = requireNotNull(request.getString("phase"))
            require(phase == "seed" || phase == "read")
            val connectivity = targetContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            check(connectivity.activeNetwork == null) { "Actual active network must be absent" }
            runBlocking {
                val db = FoodDatabase.localSandbox(targetContext); val dao = db.foodDao(); val store = FoodStore(db)
                val journal = AtomicFile(File(targetContext.filesDir,"eg-ci-restart-$proof.json"))
                val key = "ci-restart-$proof"
                if (phase == "seed") {
                    check(!journal.baseFile.exists()) { "Fresh proof identifier required" }
                    val date = AppCalendar.today().toString()
                    val first = store.rememberProduct("$key-v1",ProductInput("Synthetic restart original $proof"))
                    val second = store.rememberProduct("$key-v2",ProductInput("Synthetic restart revised $proof",energyKcal = 0.0),
                        requireNotNull(dao.version(first)).productId,"Synthetic revision",first)
                    val location = store.addLocation("$key-location","Synthetic restart storage $proof",true)
                    val batch = store.receive("$key-receive",BatchInput(first,location,100_000L,date,release = ReleaseStatus.RELEASED),true)
                    store.waste("$key-waste",WasteInput(batch,25_000L,date,"Synthetic restart waste"),true)
                    val meal = store.consume("$key-eat",ConsumptionInput(first,date,"Synthetic restart meal",10_000L,
                        listOf(Allocation(batch,10_000L))),true)
                    check(dao.balance(batch) == 65_000L)
                    val trace = PurchasedRecipeRestartTrace(store, dao, key, date, location)
                    val traceIds = trace.book(retry = false)
                    trace.verify(traceIds)
                    val traceJson = JSONObject(traceIds)
                    result.putString("EG_RESTART_FOOD_TRACE", traceJson.toString())
                    val offerSettings = PrivateOfferSettings.forApp(targetContext)
                    val refreshAt = Instant.now().toEpochMilli()
                    offerSettings.record(key, OfferRefreshAttempt(Instant.ofEpochMilli(refreshAt), true))
                    offerSettings.select(LiveOfferScope(LiveRetailer.KNUSPR, null, null, key, LocalDate.parse(date)), true)
                    val login = PrivateKnusprStore.forApp(targetContext)
                    val issuer = URI("https://login.example.test")
                    val authServer = KnusprAuthorizationServer(issuer, issuer.resolve("/authorize"), issuer.resolve("/token"), null, emptyList())
                    val pending = KnusprPendingAuthorization(authServer, key, proof, "synthetic-verifier-$proof",
                        "${targetContext.packageName}://knuspr-oauth", refreshAt)
                    check(login.stage(login.beginAttempt(), pending)); login.claim(proof)
                    check(login.finish(proof, KnusprToken("synthetic-access-$proof", "synthetic-refresh-$proof", null, key, authServer)))
                    login.claimRenewal() // Interrupted before any network request; private marker survives process death.
                    check(login.read().completing != null)
                    val gemini = PrivateGeminiSettings.forApp(targetContext)
                    gemini.saveKey("synthetic-key-$proof"); gemini.mode(DirectRecipeMode.CLOUD)
                    gemini.model("models/gemini-synthetic-fixture")
                    // Synthetic raw intervals in real SQLite/WAL. No OS health
                    // read or Watch proof. Consent is stopped before Main starts.
                    val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
                    check(db.healthDao().history(origin).isEmpty() && db.healthDao().state(origin)?.enabled != true)
                    val healthAt = System.currentTimeMillis()
                    val healthDay = Instant.ofEpochMilli(healthAt).atZone(ZoneOffset.UTC).toLocalDate()
                    val pendingSteps = FitnessSourceRecord("$key-pending-steps", FitnessRecordKind.STEPS, origin,
                        healthAt - 60_000, healthAt + 60_000, null, null, healthAt - 1, null, 0,
                        "SYNTHETIC", "No Watch proof", null, 0, steps = 9_999)
                    val pendingWorkout = pendingSteps.copy(externalId = "$key-pending-workout", kind = FitnessRecordKind.WORKOUT,
                        steps = null, exerciseType = 0)
                    val complete = pendingWorkout.copy(externalId = "$key-complete-workout", endAt = healthAt - 1)
                    val provider = object : FitnessHealthSource {
                        override val requiredPermissions = FitnessHealthPolicy.REQUIRED_PERMISSIONS
                        override fun availability() = FitnessHealthSource.Availability.AVAILABLE
                        override suspend fun grantedPermissions() = requiredPermissions
                        override suspend fun readSnapshot() = FitnessHealthSnapshot(origin, healthAt - FitnessHealthPolicy.MAX_WINDOW_MILLIS,
                            healthAt, healthAt, listOf(pendingSteps, pendingWorkout, complete), healthDay.toString(), "Z",
                            healthDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), healthAt, 17)
                        override suspend fun readWorkoutDuration(query: FitnessWorkoutDurationQuery) = FitnessWorkoutDurationSnapshot(
                            sourcePackage = origin, windowStart = query.startAt, windowEnd = query.endAt, capturedAt = System.currentTimeMillis(),
                            records = listOf(complete), durationMillis = 0, status = FitnessWorkoutDurationStatus.AVAILABLE)
                    }
                    store.enableFitnessImport("$key-health-enable", true, true)
                    store.syncFitness("$key-health-sync", provider)
                    store.readFitnessWorkoutDuration("$key-health-duration", provider,
                        db.healthDao().latestWorkout(origin, complete.externalId)!!.durationTarget())
                    store.enableFitnessImport("$key-health-stop", false, true)
                    check(db.healthExtraDao().state()?.enabled != true && db.healthExtraDao().latest().isEmpty())
                    val extraProvider = SyntheticExtraSource().apply {
                        response = { q -> syntheticExtraSnapshot(q).let { snapshot -> snapshot.copy(records = snapshot.records.map {
                            if (it.kind == HealthExtraKind.DISTANCE) it.copy(endAt = q.requestedAt + 60_000) else it
                        }) } }
                    }
                    store.authorizeHealthExtra("$key-extra-enable", HealthExtraSelection(HealthExtraKind.entries.toSet()), extraProvider, true)
                    store.syncHealthExtra("$key-extra-sync", extraProvider)
                    store.authorizeHealthExtra("$key-extra-stop", null, extraProvider, true)
                    val data = JSONObject().put("proof",proof).put("source",source).put("package",targetContext.packageName)
                        .put("pid",Process.myPid()).put("sdk",Build.VERSION.SDK_INT).put("schema",db.openHelper.readableDatabase.version)
                        .put("date",date).put("first",first).put("second",second).put("location",location)
                        .put("batch",batch).put("meal",meal).put("operations",dao.operationCount()).put("meals",dao.activeConsumptionCount())
                        .put("offerRefreshAt",refreshAt).put("healthCapturedAt",healthAt).put("foodTrace",traceJson)
                    val output = journal.startWrite()
                    try { output.write(data.toString().toByteArray(Charsets.UTF_8)); journal.finishWrite(output) }
                    catch (failure: Throwable) { journal.failWrite(output); throw failure }
                    // Deliberately leave the real Room/WAL connection open.
                    // The host kills the app; the next process must recover it.
                } else {
                    val data = journal.openRead().bufferedReader().use { JSONObject(it.readText()) }
                    check(data.getString("proof") == proof && data.getString("source") == source)
                    check(data.getString("package") == targetContext.packageName && data.getInt("sdk") == Build.VERSION.SDK_INT)
                    check(data.getInt("pid") != Process.myPid()) { "This is not a new process" }
                    check(data.getInt("schema") == db.openHelper.readableDatabase.version)
                    val offerSettings = PrivateOfferSettings.forApp(targetContext)
                    check(offerSettings.last(key) == OfferRefreshAttempt(Instant.ofEpochMilli(data.getLong("offerRefreshAt")), true))
                    check(offerSettings.selection()?.let { it.automatic && it.scope.deliveryAreaId == key && it.scope.storeId == null } == true)
                    val login = PrivateKnusprStore.forApp(targetContext)
                    check(login.read().token?.let { it.access == "synthetic-access-$proof" && it.clientId == key } == true)
                    val interrupted = login.read()
                    check(interrupted.pending == null && interrupted.completing != null)
                    try { login.claim(proof); error("Completed OAuth nonce replay accepted after process restart") }
                    catch (_: IllegalArgumentException) { }
                    // Only this explicit synthetic action recovers the old
                    // marker. The restarted application made no renewal call.
                    val resumed = login.claimRenewal()
                    check(resumed.nonce != interrupted.completing)
                    val renewed = resumed.previous.copy(access = "synthetic-renewed-$proof", refresh = "synthetic-rotated-$proof")
                    check(login.finishRenewal(resumed, renewed))
                    check(!login.finishRenewal(resumed, resumed.previous))
                    login.abortRenewal(resumed)
                    check(login.read().token == renewed && login.read().completing == null)
                    // Default-deny production sources cannot be activated by
                    // restored selection, automatic preference or a login token.
                    check(LiveOfferRuntime(emptyMap(), journal = offerSettings).refresh(requireNotNull(offerSettings.selection()).scope,
                        automatic = true).status == LiveRefreshStatus.BLOCKED)
                    login.clear(); offerSettings.clearSelection()
                    val gemini = PrivateGeminiSettings.forApp(targetContext)
                    check(gemini.read().let { it.key == "synthetic-key-$proof" && it.mode == DirectRecipeMode.CLOUD &&
                        it.model == "models/gemini-synthetic-fixture" })
                    gemini.clear()
                    val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
                    val healthAt = data.getLong("healthCapturedAt")
                    val healthState = requireNotNull(db.healthDao().state(origin))
                    check(!healthState.enabled && healthState.lastSuccessRunId == "$key-health-sync" && healthState.lastErrorCode == null)
                    val healthRows = db.healthDao().latest(origin)
                    check(healthRows.size == 3 && db.healthDao().history(origin).size == 3)
                    val deferred = healthRows.filter { it.visibilityReason == FitnessRecordVisibility.DEFERRED_END_AFTER_CAPTURE }
                    check(deferred.size == 2 && deferred.all { !it.visible && it.revision == 1L && it.endAt == healthAt + 60_000 && it.sourceModifiedAt == healthAt - 1 })
                    check(deferred.single { it.kind == "STEPS" }.steps == 9_999L)
                    check(healthRows.single { it.visible }.let { it.externalId == "$key-complete-workout" && it.endAt == healthAt - 1 })
                    val retryOnly = object : FitnessHealthSource {
                        override val requiredPermissions = FitnessHealthPolicy.REQUIRED_PERMISSIONS
                        override fun availability(): FitnessHealthSource.Availability = error("Retry must not access provider")
                        override suspend fun grantedPermissions(): Set<String> = error("Retry must not access provider")
                        override suspend fun readSnapshot(): FitnessHealthSnapshot = error("Retry must not access provider")
                    }
                    check(store.syncFitness("$key-health-sync", retryOnly).aggregatedSteps == 17L)
                    val complete = healthRows.single { it.visible }
                    val duration = store.readFitnessWorkoutDuration("$key-health-duration", retryOnly, complete.durationTarget())
                    check(duration.workoutDurationMillis == 0L && duration.workoutDurationStatus == "AVAILABLE" && duration.workoutDurationAttempt == 1L)
                    check(duration.workoutExternalId == complete.externalId && duration.workoutRecordRevision == complete.revision &&
                        duration.workoutRecordFingerprint == complete.fingerprint)
                    check(db.healthDao().currentWorkoutDurations(origin, true).single() == duration)
                    check(db.healthDao().latest(origin) == healthRows && db.healthDao().state(origin) == healthState)
                    val extraState = requireNotNull(db.healthExtraDao().state())
                    check(!extraState.enabled && extraState.lastSuccessRunId == "$key-extra-sync" && extraState.lastErrorCode == null)
                    val extraRun = requireNotNull(db.healthExtraDao().run("$key-extra-sync"))
                    val extraQuery = HealthExtraKernel.plan(HealthExtraSelection(HealthExtraKind.entries.toSet()),
                        requireNotNull(extraRun.requestedAt), requireNotNull(extraRun.zone))
                    val extraRows = store.healthExtraCache().first().records
                    val expectedExtra = syntheticExtraSnapshot(extraQuery).records.map {
                        if (it.kind == HealthExtraKind.DISTANCE) it.copy(endAt = extraQuery.requestedAt + 60_000) else it
                    }
                    check(extraRows.size == 7 && extraRows.map { it.record }.toSet() == expectedExtra.toSet())
                    check(extraRows.all { it.revision == 1L } && extraRows.count { it.visible } == 6)
                    check(extraRows.single { !it.visible }.reason == FitnessRecordVisibility.DEFERRED_END_AFTER_CAPTURE)
                    check(extraRun.steps == 0L && extraRun.stepSources == "[\"test.synthetic.phone\",\"test.synthetic.wearable\"]")
                    check(db.healthExtraDao().latestSamples().size == 4)
                    val extraRetry = SyntheticExtraSource().apply {
                        available = FitnessHealthSource.Availability.UNSUPPORTED
                        grants = emptySet(); onRead = { error("Stopped extra retry must never read provider") }
                    }
                    check(store.syncHealthExtra("$key-extra-sync", extraRetry) == extraRun && extraRetry.reads == 0)
                    check(store.healthExtraCache().first().records == extraRows && db.healthExtraDao().state() == extraState)
                    val date = data.getString("date"); val first = data.getString("first"); val second = data.getString("second")
                    val location = data.getString("location"); val batch = data.getString("batch"); val meal = data.getString("meal")
                    val trace = PurchasedRecipeRestartTrace(store, dao, key, date, location)
                    val expected = data.getJSONObject("foodTrace").let { json ->
                        json.keys().asSequence().associateWith(json::getString)
                    }
                    trace.verify(expected) // Read the persisted rows before any replay can recreate them.
                    val replayed = trace.book(retry = true)
                    check(replayed == expected)
                    trace.verify(replayed)
                    result.putString("EG_RESTART_FOOD_TRACE", JSONObject(replayed).toString())
                    check(dao.balance(batch) == 65_000L && requireNotNull(dao.batch(batch)).versionId == first)
                    check(requireNotNull(dao.version(first)).energyKcal == null && requireNotNull(dao.version(second)).energyKcal == 0.0)
                    check(requireNotNull(dao.consumption(meal)).let { it.productVersionId == first && it.date == date && it.amount == 10_000L })
                    check(store.receive("$key-receive",BatchInput(first,location,100_000L,date,release = ReleaseStatus.RELEASED),true) == batch)
                    check(store.waste("$key-waste",WasteInput(batch,25_000L,date,"Synthetic restart waste"),true) == batch)
                    check(store.consume("$key-eat",ConsumptionInput(first,date,"Synthetic restart meal",10_000L,
                        listOf(Allocation(batch,10_000L))),true) == meal)
                    try {
                        store.waste("$key-unconfirmed",WasteInput(batch,1_000L,date,"Unconfirmed after restart"),false)
                        error("Unconfirmed operation was accepted")
                    } catch (_: IllegalArgumentException) { }
                    check(dao.operation("$key-unconfirmed") == null && dao.balance(batch) == 65_000L)
                    check(dao.operationCount() == data.getInt("operations") && dao.activeConsumptionCount() == data.getInt("meals"))
                    db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { check(it.count == 0) }
                    check(store.readStockHistory(StockHistoryQuery(batchId = batch)).entries.map { it.operation.id }.toSet() ==
                        setOf("$key-receive","$key-waste","$key-eat"))
                }
                check(connectivity.activeNetwork == null)
            }
            result.putString("EG_RESTART_STATUS","PASS")
            result.putString("EG_RESTART_PHASE",phase)
            result.putString("EG_RESTART_PROOF",proof)
            result.putString("EG_RESTART_SOURCE",source)
            result.putString("EG_RESTART_PID",Process.myPid().toString())
            result.putString("EG_RESTART_SDK",Build.VERSION.SDK_INT.toString())
            finish(Activity.RESULT_OK,result)
        } catch (failure: Throwable) {
            result.putString("EG_RESTART_STATUS","FAIL")
            result.putString("EG_RESTART_ERROR",failure.javaClass.name + ": " + failure.message)
            finish(Activity.RESULT_CANCELED,result)
        }
    }
}

/** One explicitly paid test item, tracked through the same FoodStore boundaries as the offline app. */
internal class PurchasedRecipeRestartTrace(
    private val store: FoodStore, private val dao: FoodDao, proofKey: String, seedDate: String,
    private val location: String
) {
    private val key = "$proofKey-food"
    // Yesterday is already a valid receipt day in both Berlin and UTC, including the midnight boundary.
    private val date = LocalDate.parse(seedDate).minusDays(1).toString()
    private val merchant = "Testmarkt $proofKey"
    private val text = "TOFU 100 G"

    suspend fun book(retry: Boolean): Map<String, String> {
        val mealsBefore = dao.activeConsumptionCount()
        val original = store.rememberProduct("$key-original", ProductInput("Synthetic tofu $key"))
        val product = requireNotNull(dao.version(original)).productId
        val alias = store.saveAlias("$key-alias", AliasInput(original, text, merchant, AliasKind.RECEIPT,
            reason = "Synthetic package checked"), confirmed = true)
        if (!retry) check(store.matchAlias(text, merchant, AliasKind.RECEIPT).reusableVersionId == original)
        val plan = store.savePlan("$key-plan", PlanInput("Synthetic forecast", date, date,
            listOf(PlanEntryInput("portion", date, PlanKind.DIRECT_CONSUMPTION, original,
                amount = 30_000L, unit = BaseUnit.GRAM)), "Synthetic meal plan"))
        val receipt = store.savePurchase("$key-buy", PurchaseInput(merchant, date, 199L,
            listOf(PurchaseLineInput(text, "Tofu", original, 100_000L, BaseUnit.GRAM, 199L)),
            "Synthetic payment confirmed"), true)
        val line = dao.receiptLines(receipt).single()
        if (!retry) check(dao.receiptBooking(line.id) == null && dao.paidPriceForLine(line.id) == null)
        val stock = store.bookPurchaseLine("$key-stock", PurchaseStockInput(line.id,
            BatchInput(original, location, 100_000L, date, release = ReleaseStatus.RELEASED),
            true, "100 g net", "Synthetic usable quantity confirmed"), true)
        val price = store.saveHistoricalPaidPrice("$key-price", PaidPriceBasisReview("$key-buy", line.id,
            original, 1L, 0L, null, true, true, true, true, "Synthetic net item and discount checked"), true)
        val recipe = store.saveRecipe("$key-recipe", RecipeInput("Synthetic tofu recipe", 2_000L,
            listOf(RecipeItemInput(original, 88_000L)), "Synthetic preparation"))
        val output = store.produce("$key-cook", ProductionInput(recipe, 2_000L,
            listOf(Allocation(stock, 88_000L)), location, date, true, "Synthetic container checked",
            release = ReleaseStatus.RELEASED), true)
        val outputVersion = requireNotNull(dao.batch(output)).versionId
        if (!retry) {
            check(dao.activeConsumptionCount() == mealsBefore)
            check(dao.balance(stock) == 12_000L && dao.balance(output) == 2_000L)
        }
        val cookedMeal = store.consume("$key-eat-cooked", ConsumptionInput(outputVersion, date,
            "Synthetic prepared portion", 1_000L, listOf(Allocation(output, 1_000L))), true)
        val rawMeal = store.consume("$key-eat-raw", ConsumptionInput(original, date, "Synthetic direct meal",
            12_000L, listOf(Allocation(stock, 12_000L))), true)
        val revision = store.rememberProduct("$key-revision", ProductInput("Synthetic revised tofu", energyKcal = 0.0),
            product, "Synthetic label correction", original)
        check(dao.activeConsumptionCount() == mealsBefore + if (retry) 0 else 2)
        return mapOf("product" to product, "original" to original, "revision" to revision, "alias" to alias,
            "plan" to plan, "receipt" to receipt, "line" to line.id, "stock" to stock, "price" to price,
            "recipe" to recipe, "output" to output, "outputVersion" to outputVersion,
            "rawMeal" to rawMeal, "cookedMeal" to cookedMeal)
    }

    suspend fun verify(ids: Map<String, String>) {
        val original = ids.getValue("original")
        val stock = ids.getValue("stock")
        val output = ids.getValue("output")
        val recipe = ids.getValue("recipe")
        val receipt = ids.getValue("receipt")
        check(dao.purchase("$key-buy")?.let { it.receiptId == receipt && it.currency == "EUR" } == true)
        check(dao.receipt(receipt)?.let { it.totalCents == 199L && it.purchasedOn == date && it.merchant == merchant } == true)
        val line = dao.receiptLines(receipt).single()
        check(line.id == ids.getValue("line") && line.versionId == original && line.amount == 100_000L)
        check(dao.receiptBooking(line.id)?.operationId == "$key-stock")
        check(dao.batch(stock)?.let { it.originOperationId == "$key-stock" && it.versionId == original } == true)
        check(dao.paidPriceForLine(line.id)?.let { it.id == ids.getValue("price") && it.versionId == original &&
            it.purchaseOperationId == "$key-buy" && it.unitPriceCents == 199L && it.linePaidCents == 199L } == true)
        check(dao.ingredients(recipe).single().let { it.productVersionId == original && it.amount == 88_000L })
        check(dao.production("$key-cook")?.let { it.recipeVersionId == recipe && it.outputBatchId == output &&
            it.actualPortions == 2_000L } == true)
        check(dao.batch(output)?.let { it.recipeVersionId == recipe && it.versionId == ids.getValue("outputVersion") &&
            it.originOperationId == "$key-cook" } == true)
        val movements = dao.stockMovementSnapshotRows().filter { it.batchId == stock || it.batchId == output }
        val expectedMovements = setOf(
            Triple("$key-stock", stock, 100_000L), Triple("$key-cook", stock, -88_000L),
            Triple("$key-cook", output, 2_000L), Triple("$key-eat-raw", stock, -12_000L),
            Triple("$key-eat-cooked", output, -1_000L))
        check(movements.size == expectedMovements.size &&
            movements.map { Triple(it.operationId, it.batchId, it.delta) }.toSet() == expectedMovements)
        val meals = store.dayNutrition(date).meals.filter { it.event.productVersionId in setOf(original, ids.getValue("outputVersion")) }
        check(meals.size == 2)
        for ((operation, id) in listOf("$key-eat-raw" to ids.getValue("rawMeal"), "$key-eat-cooked" to ids.getValue("cookedMeal"))) {
            val movement = movements.single { it.operationId == operation }
            val meal = meals.single { it.event.id == id && it.event.operationId == operation }
            check(movement.movementKind == MovementKind.CONSUMPTION && movement.consumptionId == id &&
                movement.allocationAmount == -movement.delta && movement.consumptionAllocatedTotal == -movement.delta &&
                movement.unmatchedConsumptionAllocations == 0 && meal.event.amount == -movement.delta)
            check(meal.event.productVersionId == if (movement.batchId == stock) original else ids.getValue("outputVersion"))
            check(NutritionGap.MISSING_VALUE in meal.nutrition[Nutrient.ENERGY].gaps && meal.nutrition[Nutrient.ENERGY].knownAmount == null)
        }
        val forecast = store.plannedNutrition(date, date).days.single { it.date == date }.lines.single { it.planVersionId == ids.getValue("plan") }
        check(forecast.entry.productVersionId == original && forecast.entry.amount == 30_000L)
        check(store.planExecution(forecast.entry.id).status.let { it.events.isEmpty() && it.knownExecuted == 0L && it.remainingAmount == 30_000L })
        check(dao.balance(stock) == 0L && dao.balance(output) == 1_000L)
        val catalog = store.catalog().first().single { it.version.productId == ids.getValue("product") }
        check(catalog.stockAmount == 0L && catalog.version.id == ids.getValue("revision") && catalog.version.energyKcal == 0.0)
        check(dao.versions(catalog.version.productId).map { it.id } == listOf(original, catalog.version.id))
        val match = store.matchAlias(text, merchant, AliasKind.RECEIPT)
        check(match.status == AliasMatchStatus.REVIEW && match.reusableVersionId == null &&
            match.candidates.single().let { it.confirmed && it.alias?.id == ids.getValue("alias") && it.version.id == original })
    }
}
