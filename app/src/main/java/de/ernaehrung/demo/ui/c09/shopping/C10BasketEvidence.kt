package de.ernaehrung.demo.ui.c09.shopping

import de.ernaehrung.demo.data.local.*
import java.math.BigInteger

internal data class C10BasketNeed(
    val versionId: String?,
    val name: String,
    val unit: BaseUnit,
    val amount: Long,
    val unresolved: Boolean,
    val firstNeed: String? = null,
)
internal data class C10BasketChoice(val need: C10BasketNeed, val offer: PriceObservationEntity, val calculation: PackCalculation)
internal data class C10Basket(val merchant: String?, val choices: List<C10BasketChoice>,
    val unpriced: List<C10BasketNeed>, val subtotal: Long?, val total: Long?)

/** The current known plan shortage, manual outstanding wishes and additional stock must not be added twice.
 * Generated unchecked PLAN rows are a saved snapshot, not extra demand; checked intentions are unbooked.
 */
internal fun c10BasketNeeds(report: ShoppingReport, entries: List<C10IntentEntry>): List<C10BasketNeed> {
    val result = mutableListOf<C10BasketNeed>()
    val plan = report.items.associateBy { it.need.versionId }
    val versioned = entries.filter { it.intent.versionId != null }.groupBy { requireNotNull(it.intent.versionId) }
    for (id in (plan.keys + versioned.keys).distinct()) {
        val line = plan[id]
        val list = versioned[id].orEmpty()
        val picked = c10AmountSum(list.filter { it.intent.checked && it.intent.kind != "RESTOCK" }.map { it.remaining })
        val manual = c10AmountSum(list.filter { !it.intent.checked && it.intent.kind == "MANUAL" }.map { it.remaining })
        val extra = c10AmountSum(list.filter { !it.intent.checked && it.intent.kind == "RESTOCK" }.map { it.remaining })
        val stillNeeded = ((line?.need?.knownMissing ?: 0L) - picked).coerceAtLeast(0L)
        val amount = Math.addExact(maxOf(stillNeeded, manual), extra)
        val first = list.firstOrNull()?.intent
        val unresolved = line?.let { it.need.unknownRequirements > 0 } == true || amount > Amounts.MAX
        if (amount > 0 || unresolved) result += C10BasketNeed(id,
            line?.need?.name ?: requireNotNull(first).name,
            line?.need?.unit ?: requireNotNull(first).unit, amount, unresolved, line?.firstNeededOn)
    }
    entries.filter { it.intent.versionId == null && !it.intent.checked }.forEach { row ->
        result += C10BasketNeed(null, row.intent.name, row.intent.unit, row.remaining, true)
    }
    return result.sortedBy { it.name }
}

/** Exact, current general-public price evidence. Old observations with free-text
 * conditions or ordinary amount/price confirmation have no access review and fail closed.
 * A superseded price never inherits the review of the previous price. */
internal fun c10UnrestrictedPrice(report: ShoppingReport, p: PriceObservationEntity): Boolean =
    report.accessOf(p.id) == PriceAccess.UNCONDITIONAL && p.source == Source.USER &&
        p.operationId != null && !p.merchant.isNullOrBlank() &&
        report.prices.any { it == p } && report.prices.none { it.supersedesId == p.id } &&
        p.wholePack == true && p.basisConfirmed == true && !p.basisDescription.isNullOrBlank() &&
        p.amount != null && p.amount in 1..Amounts.MAX &&
        p.totalCents != null && p.totalCents in 0..Money.MAX_CENTS && p.currency == "EUR" &&
        p.quality == Quality.CONFIRMED && p.validFrom != null && p.validUntil != null &&
        report.scope.purchaseOn in p.validFrom..p.validUntil && p.observedOn <= report.scope.purchaseOn &&
        p.observedOn <= report.asOf

/** Main C10 plan cards and budget calculations must not inherit the legacy reader's
 * amounts from a manually chosen price with unknown or unmet conditions. Historical
 * choices remain stored and can be individually inspected as hypothetical quotes. */
internal fun c10UnrestrictedPlanReport(report: ShoppingReport): ShoppingReport {
    val items = report.items.map { line ->
        if (line.offer == null || c10UnrestrictedPrice(report, line.offer)) line
        else line.copy(calculatedCostCents = null)
    }
    val subtotal = items.fold(BigInteger.ZERO) { sum, line -> sum + BigInteger.valueOf(line.calculatedCostCents ?: 0L) }
        .takeIf { it <= BigInteger.valueOf(Money.MAX_CENTS) }?.toLong()
    val incomplete = report.incomplete || subtotal == null || items.any { it.calculatedCostCents == null }
    val total = subtotal.takeIf { !incomplete }
    val budget = report.budget
    val knownOver = if (budget.knownCostsOverLimitCents != null && budget.usableLimitCents != null && subtotal != null) {
        (subtotal + (budget.knownPaidCents ?: 0L) - budget.usableLimitCents).coerceAtLeast(0L)
    } else null
    return report.copy(items = items, knownSubtotalCents = subtotal, estimatedTotalCents = total, incomplete = incomplete,
        budget = budget.copy(knownCostsOverLimitCents = knownOver,
            afterPlannedCents = if (budget.remainingBudgetCents != null && total != null) budget.remainingBudgetCents - total else null))
}

/** No cross-version conversion or use of private historic paid prices as live offers.
 * Only independently confirmed local EUR packs available without personal conditions. */
internal fun c10BasketOptions(report: ShoppingReport, needs: List<C10BasketNeed>): List<C10Basket> {
    val eligible = report.prices.filter { c10UnrestrictedPrice(report, it) }
    val options = needs.map { need ->
        val candidates = if (need.versionId == null || need.unresolved || need.amount <= 0 ||
            need.firstNeed?.let { report.scope.purchaseOn > it } == true) emptyList() else eligible.mapNotNull { offer ->
            if (offer.versionId != need.versionId) return@mapNotNull null
            val quote = ShoppingMath.packs(need.amount, requireNotNull(offer.amount), offer.totalCents)
                ?.takeIf { it.costCents != null } ?: return@mapNotNull null
            C10BasketChoice(need, offer, quote)
        }.sortedWith(compareBy<C10BasketChoice>({ it.calculation.costCents }, { it.calculation.surplus }, { it.offer.id }))
        need to candidates
    }
    fun basket(merchant: String?): C10Basket {
        val choices = options.mapNotNull { (_, candidates) ->
            candidates.firstOrNull { merchant == null || it.offer.merchant == merchant }
        }
        val priced = choices.map { it.need }.toSet()
        val unpriced = needs.filter { it !in priced }
        val subtotal = choices.fold(BigInteger.ZERO) { sum, choice ->
            sum + BigInteger.valueOf(requireNotNull(choice.calculation.costCents))
        }.takeIf { choices.isNotEmpty() && it <= BigInteger.valueOf(Money.MAX_CENTS) }?.toLong()
        return C10Basket(merchant, choices, unpriced, subtotal,
            subtotal.takeIf { unpriced.isEmpty() && !report.hasUnresolvedPlanRequirements })
    }
    val single = eligible.mapNotNull { it.merchant?.takeIf(String::isNotBlank) }.distinct().map(::basket)
        .filter { it.choices.isNotEmpty() }
        .minWithOrNull(compareBy<C10Basket>({ it.unpriced.size }, { it.subtotal == null }, { it.subtotal }, { it.merchant }))
    return if (needs.isEmpty()) emptyList() else listOfNotNull(single, basket(null))
}
