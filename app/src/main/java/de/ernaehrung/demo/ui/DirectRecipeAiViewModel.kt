package de.ernaehrung.demo.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.ernaehrung.demo.data.ai.*
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.OffsetDateTime
import java.util.UUID

internal const val C11_RECIPE_MODEL = "models/gemini-3.5-flash-lite"

internal data class DirectRecipeCompletion(val id: String, val requestId: String, val inputBinding: String,
    val configurationBinding: String, val reply: DirectModelReply)
internal data class DirectRecipeAiState(val loaded: Boolean = false, val mode: DirectRecipeMode = DirectRecipeMode.NANO3,
    val revision: String = "unconfigured", val keyConfigured: Boolean = false, val selectedCloudModel: String? = null,
    val cloudModels: List<GeminiCloudModel> = emptyList(), val info: DirectModelInfo = DirectModelInfo(DirectModelStatus.NOT_CHECKED),
    val busy: Boolean = false, val configurationBusy: Boolean = false, val downloadedBytes: Long? = null, val message: String? = null,
    val completed: DirectRecipeCompletion? = null) {
    val binding: String get() = "$mode:$revision:${selectedCloudModel.orEmpty()}"
    val ready get() = !busy && info.status == DirectModelStatus.READY
}

/** Private control state only, never a FoodStore writer or source authorization.
 * All clients are called on demand, and an old result cannot cross a mode/key/
 * request change. Activity recreation retains no prompt, approval or result. */
internal class DirectRecipeAiViewModel(context: Context,
    private val nano: NanoRecipeEngine = NanoRecipeEngine(), private val cloud: GeminiCloudClient = GeminiCloudClient(),
    internal val fixedC11Model: Boolean = false,
    private val readConfigurationOverride: (() -> PrivateGeminiSettings.Settings)? = null) : ViewModel() {
    private val store = PrivateGeminiSettings.forApp(context)
    private fun readConfiguration() = readConfigurationOverride?.invoke() ?: store.read()
    private val mutable = MutableStateFlow(if (fixedC11Model) DirectRecipeAiState(mode = DirectRecipeMode.CLOUD,
        selectedCloudModel = C11_RECIPE_MODEL) else DirectRecipeAiState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var work: Job? = null
    init {
        val expected = generation
        viewModelScope.launch {
            try {
                val settings = withContext(Dispatchers.IO) { readConfiguration() }
                if (generation == expected) applySettings(settings)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(loaded = true,
                message = "Lokale Modellkonfiguration nicht lesbar. Konfiguration verwerfen und neu einrichten.") }
        }
    }
    private fun applySettings(value: PrivateGeminiSettings.Settings) {
        mutable.value = DirectRecipeAiState(loaded = true, mode = if (fixedC11Model) DirectRecipeMode.CLOUD else value.mode,
            revision = value.revision, keyConfigured = value.key != null,
            selectedCloudModel = if (fixedC11Model) C11_RECIPE_MODEL else value.model)
    }
    private fun action(configuration: Boolean = false, block: suspend (Long) -> Unit) {
        work?.cancel(); val expected = ++generation
        mutable.value = mutable.value.copy(busy = true, configurationBusy = configuration, message = null, completed = null)
        work = viewModelScope.launch {
            try { block(expected) }
            catch (_: TimeoutCancellationException) { if (generation == expected) fail("MODEL_TIMEOUT") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: DirectModelFailure) { if (generation == expected) fail(failure.code) }
            catch (_: Exception) { if (generation == expected) fail("MODEL_OR_CONFIGURATION_FAILED") }
            finally { if (generation == expected) mutable.value = mutable.value.copy(busy = false, configurationBusy = false) }
        }
    }
    private fun fail(code: String) {
        val message = when (code) {
            "CLOUD_CONSENT_ALREADY_USED" -> "Für eine weitere Cloud-Anfrage brauchst du eine neue Zustimmung."
            "CLOUD_MODEL_VERSION_MISMATCH" -> if (fixedC11Model) "Gemini meldet eine Modellversion, die nicht zu Gemini 3.5 Flash-Lite passt. Keine Übernahme." else
                "Gemini meldet eine Modellversion, die nicht zur geprüften Auswahl passt. Prüfe die offizielle Modellliste erneut."
            "CLOUD_MODEL_NOT_AVAILABLE" -> if (fixedC11Model) "Gemini 3.5 Flash-Lite steht für diesen Schlüssel über die API nicht zur Verfügung. Kein Ausweichmodell." else
                "Das gewählte Modell steht über die API nicht mehr zur Verfügung. Prüfe die Modellliste erneut."
            "CLOUD_KEY_OR_ACCESS" -> "Gemini hat den Zugriff abgewiesen. Prüfe den Schlüssel und den API-Zugriff in deinem Google-Konto."
            "CLOUD_QUOTA" -> "Gemini meldet ein erreichtes Abfragelimit. Prüfe das Kontingent deines Tarifs vor einem erneuten Versuch."
            "CLOUD_BILLING" -> "Gemini verlangt eine Prüfung der Abrechnung. Öffne die Abrechnung deines Google-Projekts."
            "CLOUD_NETWORK_UNAVAILABLE" -> "Die Gemini API ist über das aktuelle Netz gerade nicht erreichbar."
            "CLOUD_REQUEST_STALE" -> "Anfrage oder Kontext ist inzwischen abgelaufen. Bereite eine neue Anfrage vor und bestätige die Übertragung erneut."
            "NANO_REQUEST_STALE" -> "Prüfe den lokalen Kontext und bereite die Nano-Anfrage erneut vor."
            "CLOUD_REQUEST_REJECTED" -> "Gemini hat die Anfrage abgewiesen. Prüfe Modell und Anfrage vor einem neuen Versuch."
            "MODEL_TIMEOUT" -> "Der Modellaufruf hat zu lange gedauert. Prüfe den Status vor einem erneuten Versuch."
            "REQUEST_TOO_LARGE" -> "Der vorbereitete Auftrag ist für das lokale Modell zu lang. Wähle weniger Produktversionen oder kürze den Wunsch."
            "INCOMPLETE_REPLY" -> "Das Modell hat keine vollständige Antwort geliefert. Versuch es bei Bedarf mit einem kürzeren Auftrag."
            else -> "Der Modellaufruf konnte nicht abgeschlossen werden."
        }
        val current = mutable.value
        val refreshModelList = code == "CLOUD_MODEL_VERSION_MISMATCH" || code == "CLOUD_MODEL_NOT_AVAILABLE"
        mutable.value = current.copy(
            cloudModels = if (refreshModelList) emptyList() else current.cloudModels,
            info = DirectModelInfo(DirectModelStatus.ERROR, code = code),
            message = "$message Fehlercode $code."
        )
    }
    fun choose(mode: DirectRecipeMode) {
        if (fixedC11Model) return
        action(configuration = true) { expected ->
            val settings = withContext(Dispatchers.IO) { store.mode(mode) }
            if (generation == expected) applySettings(settings)
        }
    }
    fun saveKey(key: String) = action(configuration = true) { expected ->
        val settings = withContext(Dispatchers.IO) { store.saveKey(key) }
        if (generation == expected) applySettings(settings)
    }
    fun clearConfiguration() = action(configuration = true) { expected ->
        val settings = withContext(Dispatchers.IO) { store.clear() }
        if (generation == expected) applySettings(settings)
    }
    fun selectCloudModel(id: String) {
        if (fixedC11Model) return
        if (mutable.value.cloudModels.none { it.name == id }) return
        val models = mutable.value.cloudModels
        action(configuration = true) { expected ->
            val settings = withContext(Dispatchers.IO) { store.model(id) }
            if (generation == expected) {
                applySettings(settings)
                mutable.value = mutable.value.copy(cloudModels = models,
                    info = DirectModelInfo(DirectModelStatus.READY, modelName = id))
            }
        }
    }
    fun check() = action { expected ->
        val selected = mutable.value.mode
        if (selected != DirectRecipeMode.CLOUD) {
            val info = withTimeout(30_000) { nano.check(selected) }
            if (generation == expected) mutable.value = mutable.value.copy(info = info)
        } else {
            val config = withContext(Dispatchers.IO) { readConfiguration() }
            val key = config.key ?: throw DirectModelFailure("CLOUD_KEY_REQUIRED")
            if (fixedC11Model) {
                val checked = withTimeout(30_000) { cloud.checkModel(key, C11_RECIPE_MODEL) }
                if (generation == expected) mutable.value = mutable.value.copy(
                    selectedCloudModel = C11_RECIPE_MODEL, cloudModels = emptyList(),
                    info = DirectModelInfo(DirectModelStatus.READY, modelName = checked.name))
                return@action
            }
            val models = withTimeout(30_000) { cloud.listModels(key) }
            if (generation == expected) {
                val id = config.model?.takeIf { saved -> models.any { it.name == saved } }
                mutable.value = mutable.value.copy(cloudModels = models, selectedCloudModel = id,
                    info = DirectModelInfo(if (id == null) DirectModelStatus.NOT_CHECKED else DirectModelStatus.READY, modelName = id),
                    message = if (id == null) "Offizielle Modellliste geladen. Gewünschtes Gemini-Modell ausdrücklich auswählen." else null)
            }
        }
    }
    fun download(approved: Boolean) {
        val mode = mutable.value.mode
        if (!approved || mode == DirectRecipeMode.CLOUD || mutable.value.info.status != DirectModelStatus.DOWNLOADABLE) return
        action { expected ->
            mutable.value = mutable.value.copy(info = DirectModelInfo(DirectModelStatus.DOWNLOADING))
            nano.download(mode) { bytes -> viewModelScope.launch {
                if (generation == expected) mutable.value = mutable.value.copy(downloadedBytes = bytes.coerceAtLeast(0))
            } }
            val info = nano.check(mode)
            if (generation == expected) mutable.value = mutable.value.copy(info = info, downloadedBytes = null)
        }
    }
    fun generate(request: RecipeAiExchange.Prepared, inputBinding: String, consent: GeminiCloudConsent?) {
        val current = mutable.value
        if (!current.ready || current.busy || request.inputBinding != inputBinding ||
            (fixedC11Model && (current.mode != DirectRecipeMode.CLOUD || current.selectedCloudModel != C11_RECIPE_MODEL))) return
        try {
            RecipeAiExchange.requireSendable(request, inputBinding, OffsetDateTime.now())
        } catch (_: IllegalArgumentException) {
            mutable.value = current.copy(message = "Anfrage oder Kontext erneut prüfen und die KI-Anfrage neu vorbereiten.")
            return
        }
        action { expected ->
            val reply = if (current.mode == DirectRecipeMode.CLOUD) {
                val config = withContext(Dispatchers.IO) { readConfiguration() }
                val modelName = if (fixedC11Model) C11_RECIPE_MODEL else config.model
                // A stored legacy Nano mode or cloud model must never affect the C11 route.
                if (config.revision != current.revision || modelName != current.selectedCloudModel)
                    throw DirectModelFailure("CLOUD_CONFIGURATION_CHANGED")
                withTimeout(120_000) { cloud.generate(requireNotNull(config.key), request, inputBinding, config.revision,
                    requireNotNull(modelName), consent ?: throw DirectModelFailure("CLOUD_CONSENT_REQUIRED")) }
            } else {
                try {
                    nano.generate(current.mode, request) {
                        inputBinding.takeIf { generation == expected && mutable.value.binding == current.binding }
                    }
                } catch (failure: DirectModelFailure) {
                    if (!failure.code.startsWith("NANO_REPLY_")) throw failure
                    val state = mutable.value
                    if (generation == expected && state.binding == current.binding) {
                        mutable.value = state.copy(
                            message = "Die Nano-Antwort wurde nicht übernommen. Du kannst einen neuen Versuch starten. Fehlercode ${failure.code}."
                        )
                    }
                    return@action
                }
            }
            if (generation == expected && mutable.value.binding == current.binding) mutable.value = mutable.value.copy(
                completed = DirectRecipeCompletion(UUID.randomUUID().toString(), request.requestId, inputBinding, current.binding, reply),
                message = "Antwort vom ausgewählten Modell erhalten. Die unabhängige v1-Prüfung und Zutatenfreigabe folgen; keine Buchung.")
        }
    }
    fun consume() { mutable.value = mutable.value.copy(completed = null) }
    fun cancelRequest() {
        // Typing/closing a prompt cannot strand the initial settings read or
        // cancel an already requested atomic mode/key change halfway through.
        if (!mutable.value.loaded || mutable.value.configurationBusy) return
        work?.cancel(); generation++
        mutable.value = mutable.value.copy(busy = false, completed = null, downloadedBytes = null)
    }
}
