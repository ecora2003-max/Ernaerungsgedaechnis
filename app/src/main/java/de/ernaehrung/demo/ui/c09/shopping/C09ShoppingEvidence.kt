package de.ernaehrung.demo.ui.c09.shopping

import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.MovementKind
import de.ernaehrung.demo.data.local.ShoppingLine
import de.ernaehrung.demo.data.local.ShoppingQuote
import de.ernaehrung.demo.data.local.ShoppingReport
import de.ernaehrung.demo.data.local.ShoppingScope
import de.ernaehrung.demo.data.local.Source
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.PlanningHorizons
import java.math.BigInteger
import java.time.LocalDate

internal fun c09ShoppingHorizon(scope: ShoppingScope): String? =
    if (runCatching { LocalDate.parse(scope.startsOn).plusDays(13).toString() == scope.endsOn }.getOrDefault(false))
        "14 Tage" else PlanningHorizons.labelForRange(scope.startsOn, scope.endsOn)

/** All costs and quantities come from ShoppingReader's version- and date-specific quotes. */
internal fun comparableC09Quotes(line: ShoppingLine, report: ShoppingReport): List<ShoppingQuote> {
    if (line.need.knownMissing <= 0 || line.need.unknownRequirements > 0) return emptyList()
    return line.quotes.filter { quote ->
        val offer = quote.offer
        offer != null && offer.versionId == line.need.versionId && c10UnrestrictedPrice(report, offer) &&
            quote.issues.isEmpty() && quote.exactPackCount != null && quote.exactPackCount > 0 &&
            quote.surplus != null && quote.costCents != null && quote.costCents in 0..Money.MAX_CENTS
    }.sortedWith(compareBy({ it.costCents }, { it.surplus }, { it.offer?.id }))
}

/** Coverage is by distinct product version and exact merchant text, not by store identity. */
internal fun c09MerchantCoverage(report: ShoppingReport): Map<String, Int> =
    report.items.flatMap { line -> comparableC09Quotes(line, report).mapNotNull { it.offer?.merchant }.distinct() }
        .groupingBy { it }.eachCount()

internal data class C09PackChoice(val line: ShoppingLine, val quote: ShoppingQuote)
internal data class C09PackComparison(
    val choices: List<C09PackChoice>,
    val unpriced: List<ShoppingLine>,
    val knownSubtotal: Long?,
    val total: Long?
)

/** Merchant is the exact locally entered label. It does not identify a store or authorize a live price. */
internal fun compareC09Packs(report: ShoppingReport, merchant: String? = null): C09PackComparison {
    val choices = mutableListOf<C09PackChoice>()
    val unpriced = mutableListOf<ShoppingLine>()
    for (line in report.items) {
        val quote = comparableC09Quotes(line, report).firstOrNull { merchant == null || it.offer?.merchant == merchant }
        if (quote == null) unpriced += line else choices += C09PackChoice(line, quote)
    }
    val subtotal = choices.fold(BigInteger.ZERO) { sum, choice -> sum + BigInteger.valueOf(requireNotNull(choice.quote.costCents)) }
        .takeIf { choices.isNotEmpty() && it <= BigInteger.valueOf(Money.MAX_CENTS) }?.toLong()
    return C09PackComparison(choices, unpriced, subtotal, subtotal.takeIf {
        unpriced.isEmpty() && !report.hasUnresolvedPlanRequirements
    })
}

internal data class C09RestockHint(val versionId: String, val name: String, val usedOn: List<String>, val suggestedAmount: Long? = null)

/** The existing recent-operation and movement views are bounded. Count only witnessed,
 * distinct, unreversed productions. Their sample cannot establish typical intake or a target amount. */
internal fun c09RestockHints(data: LocalDataState, report: ShoppingReport): List<C09RestockHint> {
    if (data.loading || data.error != null) return emptyList()
    val end = LocalDate.parse(report.asOf)
    val days = end.minusDays(6).toString()..end.toString()
    val versions = data.versions.associateBy { it.id }
    val plannedProducts = report.items.mapNotNull { versions[it.need.versionId]?.productId }.toSet()
    val operations = data.operations.filter { it.operation.kind == "PRODUCTION" && it.reversedBy == null }
        .map { it.operation.id }.toSet()
    val batches = data.batches.associateBy { it.batch.id }
    val uses = mutableMapOf<String, MutableMap<String, String>>()
    val amounts = mutableMapOf<String, MutableList<Long>>()
    for (row in data.movements) {
        val movement = row.movement
        val day = movement.occurredOn ?: continue
        if (movement.kind != MovementKind.PRODUCTION_INPUT || movement.delta >= 0 || movement.reversesId != null ||
            movement.source == Source.DEMO || movement.operationId !in operations || day !in days) continue
        val batch = batches[movement.batchId]?.takeUnless { it.originReversed } ?: continue
        uses.getOrPut(batch.batch.versionId) { mutableMapOf() }[movement.operationId] = day
        if (movement.delta != Long.MIN_VALUE) amounts.getOrPut(batch.batch.versionId) { mutableListOf() }.add(-movement.delta)
    }
    return data.catalog.mapNotNull { row ->
        val version = row.version
        val dates = uses[version.id]?.values ?: return@mapNotNull null
        if (version.source == Source.DEMO || row.stockAmount != 0L || dates.size < 2 ||
            version.productId in plannedProducts || version.id !in versions) null
        else C09RestockHint(version.id, version.name, dates.sortedDescending(),
            runCatching { de.ernaehrung.demo.data.local.c10AmountSum(amounts[version.id].orEmpty()) }
                .getOrNull()?.takeIf { it in 1..de.ernaehrung.demo.data.local.Amounts.MAX })
    }.sortedBy { it.name }
}
