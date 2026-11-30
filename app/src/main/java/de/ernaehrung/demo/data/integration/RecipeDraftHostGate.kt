package de.ernaehrung.demo.data.integration

import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.RecipeInput
import de.ernaehrung.demo.data.local.RecipeItemInput

/**
 * Read-only host boundary for untrusted EG-Rezept-KI recipe.draft suggestions.
 * This is NOT the generator, a full JSON-schema validator or a FoodStore writer.
 * Only independently confirmed host facts may turn a draft into a RecipeInput.
 */
internal object RecipeDraftHostGate {
    const val CONTRACT = "1.0.0-draft"
    private const val MAX_MILLI = 1_000_000_000_000L

    data class Flags(val considerStock: Boolean, val considerShopping: Boolean, val considerOffers: Boolean)
    data class Evidence<T>(val value: T, val approvedForRequest: Boolean)
    data class Context<S, L, O>(
        val stock: S?, val shopping: L?, val offers: O?,
        val gaps: Set<String>,
        /** Original host-approved selection; unbound caller-built contexts fail closed. */
        val projectedFlags: Flags? = null,
        /** Optional typed content binding; absent means no content-level evidence. */
        val contentBinding: RecipeContextContentBinding.Binding? = null,
        /** Typed projections fail closed when their content could not be bound. */
        val contentBindingRequired: Boolean = false
    )

    /** Inactive and unapproved contexts are never forwarded, including to optional local models. */
    fun <S, L, O> context(
        flags: Flags, stock: Evidence<S>?, shopping: Evidence<L>?, offers: Evidence<O>?
    ): Context<S, L, O> {
        val gaps = linkedSetOf<String>()
        fun <T> select(enabled: Boolean, evidence: Evidence<T>?, name: String): T? {
            if (!enabled) return null
            if (evidence?.approvedForRequest != true) {
                gaps += "${name}_SNAPSHOT_UNAVAILABLE"
                return null
            }
            return evidence.value
        }
        return Context(
            select(flags.considerStock, stock, "STOCK"),
            select(flags.considerShopping, shopping, "SHOPPING"),
            select(flags.considerOffers, offers, "OFFERS"),
            gaps,
            flags
        )
    }

    /** Project typed, approved snapshots and bind their exact content, not just flags. */
    fun typedContext(
        flags: Flags,
        snapshotAt: java.time.Instant,
        stock: Evidence<RecipeContextContentBinding.Snapshot>?,
        shopping: Evidence<RecipeContextContentBinding.Snapshot>?,
        offers: Evidence<RecipeContextContentBinding.Snapshot>?
    ): Context<RecipeContextContentBinding.Snapshot,
        RecipeContextContentBinding.Snapshot, RecipeContextContentBinding.Snapshot> {
        val projected = context(flags, stock, shopping, offers)
        val binding = if (projected.gaps.isEmpty())
            RecipeContextContentBinding.bind(flags, snapshotAt,
                projected.stock, projected.shopping, projected.offers)
        else null
        return projected.copy(contentBinding = binding, contentBindingRequired = true)
    }

    enum class UnitCode { G, ML, PORTION, PIECE }
    enum class Basis { NET, DRAINED, GROSS, PER_PORTION, PIECE, UNKNOWN }
    enum class State { RAW, COOKED, UNKNOWN }
    enum class Status { BLOCKED, REVIEW_REQUIRED, READY_FOR_EXPLICIT_SAVE }

    /** Values from an untrusted draft. Never treat these as confirmed product facts. */
    data class DraftLine(
        val foodTypeId: String, val label: String, val amount: Long?,
        val unit: UnitCode, val basis: Basis, val state: State
    )
    data class Draft(
        val contractVersion: String, val messageType: String,
        val title: String, val steps: String, val portions: Int,
        val flags: Flags, val lines: List<DraftLine>
    )
    /** Independently resolved host facts; a FoodType is NOT a ProductVersion. */
    data class HostLine(
        val foodTypeId: String, val productVersionId: String?,
        val identityConfirmed: Boolean, val unit: BaseUnit?,
        val basis: Basis?, val basisConfirmed: Boolean,
        val state: State?, val stateConfirmed: Boolean,
        /** Confirmed milligrams-equivalent in host milli-grams for one piece. */
        val confirmedPieceMassMilliGrams: Long? = null,
        /** true=present, false=independently confirmed absent, null=unknown. */
        val allergens: Map<String, Boolean?> = emptyMap(),
        /** Explicit per-version dietary compatibility; missing/null is unknown. */
        val diets: Map<String, Boolean?> = emptyMap()
    )
    data class Request(
        val flags: Flags, val portions: Int,
        val confirmedRestrictions: Set<String> = emptySet(),
        /** Must originate from a separate explicit user action, never the model. */
        val userConfirmedRecipeSave: Boolean = false,
        val preferences: RecipeRequestPreferences = RecipeRequestPreferences()
    )
    data class Review(
        val status: Status, val blockers: Set<String>, val gaps: Set<String>,
        /** Null unless independently validated AND separately confirmed. No side effects. */
        val input: RecipeInput?,
        /** Host-issued preview binding; null for generic, blocked or unbound reviews. */
        val approvalBasisDigest: String? = null,
        /** Independent upstream findings remain review information, never consent. */
        val referenceReport: RecipeReferenceV1.Report? = null,
        /** Independently read local profile identity; never supplied by v1 JSON. */
        val personalRestrictionsBinding: String? = null
    ) {
        /** Private device-action envelope, separate from the external v1 digest. */
        val actionScopeDigest get() = approvalBasisDigest?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }?.let {
            de.ernaehrung.demo.data.local.PersonalRestrictionRules.actionDigest(it, personalRestrictionsBinding)
        }
    }

    /**
     * Shared host-token syntax for manual evidence acquisition and final review.
     * A malformed token must never produce a durable confirmation that the
     * later FoodStore gate would reject (or silently fail to match).
     */
    fun isSupportedRestriction(code: String): Boolean {
        if (!code.startsWith("ALLERGEN:") && !code.startsWith("FOOD:") &&
            !code.startsWith("DIET:")) return false
        val identifier = code.substringAfter(':', "")
        if (code.count { it == ':' } != 1 || identifier.isEmpty()) return false
        // UTF-16 char iteration misses supplementary default-ignorable format
        // controls (e.g. U+E0061 tag characters) inside restriction IDs.
        var offset = 0
        while (offset < identifier.length) {
            val cp = Character.codePointAt(identifier, offset)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) ||
                Character.isISOControl(cp) ||
                Character.getType(cp) == Character.FORMAT.toInt() ||
                Character.getType(cp) == Character.SURROGATE.toInt() ||
                // Unicode variation selectors are default-ignorable Mn marks,
                // not FORMAT or whitespace. On ordinary food/allergen IDs they
                // can make a different token look identical to a blocked food.
                cp in 0xFE00..0xFE0F ||
                cp in 0xE0100..0xE01EF ||
                cp in 0x180B..0x180D || cp == 0x180F ||
                cp == 0x034F
            ) return false
            offset += Character.charCount(cp)
        }
        return true
    }

    /** Catalog identities must remain distinguishable in both export and save review. */
    fun validProductVersionId(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        var offset = 0
        while (offset < id.length) {
            val cp = Character.codePointAt(id, offset)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) ||
                Character.isISOControl(cp) ||
                Character.getType(cp) == Character.FORMAT.toInt() ||
                Character.getType(cp) == Character.SURROGATE.toInt() ||
                cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF ||
                cp in 0x180B..0x180D || cp == 0x180F || cp == 0x034F) return false
            offset += Character.charCount(cp)
        }
        return true
    }

    fun review(
        draft: Draft, request: Request, facts: Map<String, HostLine>,
        /** Context must be the independently approved projection for this request. */
        context: Context<*, *, *>? = null
    ): Review {
        val blockers = linkedSetOf<String>()
        if (runCatching { request.preferences.validate(request.portions) }.isFailure)
            blockers += "INVALID_REQUEST_PREFERENCES"
        val gaps = linkedSetOf<String>()
        val anyRequested = request.flags.considerStock ||
            request.flags.considerShopping || request.flags.considerOffers
        if (anyRequested && context == null) {
            gaps += "REQUESTED_CONTEXT_NOT_VALIDATED"
        }
        if (context != null) {
            // Snapshot values alone do not prove which request selected them.
            // A projection from a different consent/flag combination is never reusable.
            if (context.projectedFlags != request.flags) blockers += "CONTEXT_CONSENT_MISMATCH"
            if (context.contentBindingRequired && context.contentBinding == null)
                gaps += "CONTEXT_CONTENT_UNVERIFIED"
            // A bound typed projection must still match its original content.
            // No binding is not treated as approval for the FoodStore write gate.
            context.contentBinding?.let { binding ->
                val matches = RecipeContextContentBinding.matches(binding, request.flags,
                    context.stock as? RecipeContextContentBinding.Snapshot,
                    context.shopping as? RecipeContextContentBinding.Snapshot,
                    context.offers as? RecipeContextContentBinding.Snapshot)
                if (!matches) blockers += "CONTEXT_CONTENT_CHANGED"
            }
            // A missing requested snapshot is UNKNOWN, never an empty stock/list/offer.
            if (request.flags.considerStock && context.stock == null)
                gaps += "STOCK_SNAPSHOT_UNAVAILABLE"
            if (request.flags.considerShopping && context.shopping == null)
                gaps += "SHOPPING_SNAPSHOT_UNAVAILABLE"
            if (request.flags.considerOffers && context.offers == null)
                gaps += "OFFERS_SNAPSHOT_UNAVAILABLE"
            gaps.addAll(context.gaps)
            // Do not permit a mismatched context assembled under broader consent.
            if ((!request.flags.considerStock && context.stock != null) ||
                (!request.flags.considerShopping && context.shopping != null) ||
                (!request.flags.considerOffers && context.offers != null)) {
                blockers += "CONTEXT_CONSENT_MISMATCH"
            }
        }
        if (draft.contractVersion != CONTRACT || draft.messageType != "recipe.draft") {
            blockers += "UNSUPPORTED_CONTRACT"
        }
        if (draft.flags != request.flags) blockers += "CONTEXT_CONSENT_MISMATCH"
        if (draft.portions != request.portions || draft.portions !in 1..1000) blockers += "PORTIONS_MISMATCH"
        if (draft.title.isBlank() || draft.title.length > 200 ||
            draft.steps.isBlank() || draft.steps.length > 20000 ||
            draft.lines.isEmpty() || draft.lines.size > 64) blockers += "INVALID_DRAFT"
        if (draft.lines.map { it.foodTypeId }.any { it.isBlank() } ||
            draft.lines.map { it.foodTypeId }.toSet().size != draft.lines.size) {
            blockers += "AMBIGUOUS_FOOD_TYPE"
        }

        // Host evidence must belong only to this draft. A mixed current/stale
        // fact map cannot silently authorize a save by ignoring foreign entries.
        val draftFoodTypes = draft.lines.mapTo(mutableSetOf()) { it.foodTypeId }
        if (facts.keys.any { it !in draftFoodTypes }) {
            blockers += "FOREIGN_INGREDIENT_EVIDENCE"
        }

        val allergies = linkedSetOf<String>()
        val bannedFoods = linkedSetOf<String>()
        val diets = linkedSetOf<String>()
        for (code in request.confirmedRestrictions) {
            if (!isSupportedRestriction(code)) {
                blockers += "UNSUPPORTED_RESTRICTION"
                continue
            }
            val identifier = code.substringAfter(':')
            when {
                code.startsWith("ALLERGEN:") -> allergies += identifier
                code.startsWith("FOOD:") -> bannedFoods += identifier
                code.startsWith("DIET:") -> diets += identifier.uppercase()
            }
        }
        val items = mutableListOf<RecipeItemInput>()
        val versionIds = mutableSetOf<String>()
        for (line in draft.lines) {
            if (line.foodTypeId in bannedFoods) blockers += "CONFIRMED_FOOD_CONFLICT"
            if (line.amount == null) gaps += "UNKNOWN_AMOUNT"
            else if (line.amount <= 0) blockers += "INVALID_AMOUNT"
            if (line.state == State.UNKNOWN) gaps += "UNKNOWN_PREPARATION_STATE"
            val host = facts[line.foodTypeId]
            val versionId = host?.productVersionId
            if (host == null || host.foodTypeId != line.foodTypeId ||
                !host.identityConfirmed || !validProductVersionId(versionId)) {
                gaps += "UNRESOLVED_PRODUCT_VERSION"
                continue
            }
            val confirmedVersionId = versionId ?: continue
            if (!versionIds.add(confirmedVersionId)) blockers += "DUPLICATE_PRODUCT_VERSION"
            if (!host.basisConfirmed || host.basis == null ||
                !host.stateConfirmed || host.state == null) {
                gaps += "UNCONFIRMED_BASIS_OR_STATE"
            } else if (host.basis != line.basis ||
                (line.state != State.UNKNOWN && host.state != line.state)) {
                blockers += "BASIS_OR_STATE_MISMATCH"
            }
            for (allergen in allergies) {
                when (host.allergens[allergen]) {
                    true -> blockers += "CONFIRMED_ALLERGEN_CONFLICT"
                    false -> Unit
                    null -> gaps += "ALLERGEN_STATUS_UNKNOWN"
                }
            }
            if (host.diets.keys.any { it !in diets }) blockers += "FOREIGN_DIET_EVIDENCE"
            for (diet in diets) {
                when (host.diets[diet]) {
                    true -> Unit
                    false -> blockers += "CONFIRMED_DIET_CONFLICT"
                    null -> gaps += "DIET_STATUS_UNKNOWN"
                }
            }
            val expectedUnit = when (line.unit) {
                UnitCode.G, UnitCode.PIECE -> BaseUnit.GRAM
                UnitCode.ML -> BaseUnit.MILLILITRE
                UnitCode.PORTION -> BaseUnit.PORTION
            }
            val basisAllowed = when (line.unit) {
                UnitCode.G, UnitCode.ML -> line.basis == Basis.NET || line.basis == Basis.DRAINED
                UnitCode.PORTION -> line.basis == Basis.PER_PORTION
                UnitCode.PIECE -> line.basis == Basis.PIECE
            }
            if (!basisAllowed || host.unit != expectedUnit) blockers += "INCOMPATIBLE_UNIT_BASIS"
            val amount = line.amount
            if (amount != null && amount > 0 && basisAllowed && host.unit == expectedUnit) {
                val factor = if (line.unit == UnitCode.PIECE) host.confirmedPieceMassMilliGrams else 1000L
                if (factor == null || factor <= 0) {
                    gaps += "UNCONFIRMED_PIECE_SIZE"
                } else {
                    val milli = try { Math.multiplyExact(amount, factor) }
                    catch (_: ArithmeticException) { null }
                    if (milli == null || milli !in 1..MAX_MILLI) blockers += "AMOUNT_OVERFLOW"
                    else {
                        val basisNote = "${line.state.name} / ${line.basis.name}"
                        val note = if (line.unit == UnitCode.PIECE)
                            "$basisNote · $amount Stück × ${Amounts.format(factor)} g/Stück (bestätigt)" else basisNote
                        items += RecipeItemInput(confirmedVersionId, milli, note)
                    }
                }
            }
        }
        if (!request.userConfirmedRecipeSave) gaps += "EXPLICIT_RECIPE_CONFIRMATION_REQUIRED"
        val status = when {
            blockers.isNotEmpty() -> Status.BLOCKED
            gaps.isNotEmpty() || items.size != draft.lines.size -> Status.REVIEW_REQUIRED
            else -> Status.READY_FOR_EXPLICIT_SAVE
        }
        val input = if (status == Status.READY_FOR_EXPLICIT_SAVE) {
            RecipeInput(draft.title.trim(), Math.multiplyExact(draft.portions.toLong(), 1000L),
                items, draft.steps)
        } else null
        return Review(status, blockers, gaps, input)
    }
}
