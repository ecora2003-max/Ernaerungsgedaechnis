package de.ernaehrung.demo.ui.c14

import androidx.compose.runtime.*
import android.content.Context
import org.json.JSONObject
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.LiveOfferKind
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.shopping.*
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import java.math.BigInteger

internal class C14ShopSession(context: Context) {
    private val preferences=context.getSharedPreferences("eg_c14_shopping",Context.MODE_PRIVATE)
    private var selected by mutableStateOf(runCatching {
        val json=JSONObject(preferences.getString("selected_prices","{}") ?: "{}")
        json.keys().asSequence().associateWith { json.getString(it) }
    }.getOrDefault(emptyMap<String,String>()))
    var assigned: Map<String,String>
        get()=selected
        set(value){
            selected=value
            preferences.edit().putString("selected_prices",JSONObject(value).toString()).apply()
        }
    var tab by mutableStateOf("Liste")
    var request by mutableStateOf<String?>(null)
    var scanId by mutableStateOf<String?>(null)
    var offerVersion by mutableStateOf<String?>(null)
    var checkedExpanded by mutableStateOf(false)
    var month by mutableStateOf(YearMonth.from(AppCalendar.today()))
    var priceScope by mutableStateOf("Meine Liste")
    var priceView by mutableStateOf("Artikel")
    var priceSort by mutableStateOf(C18PriceSort.TOTAL)
    var priceMaxMarkets by mutableIntStateOf(1)
    var priceOffersOnly by mutableStateOf(false)
}
internal data class C14Row(val key: String, val versionId: String?, val name: String, val unit: BaseUnit,
    val amount: Long, val openAmountUnknown: Boolean, val entries: List<C10IntentEntry>,
    val planAmount: Long = 0, val firstNeed: String? = null) {
    val synchronized get() = entries.isNotEmpty() && entries.sumOf { it.remaining } == amount
    val hasPlan get() = planAmount > 0 || entries.any { it.intent.kind == "PLAN" }
}
internal fun c14RowKey(entry: C10IntentEntry) = entry.intent.versionId?.let { "v:$it" }
    ?: "f:${entry.intent.name.trim().lowercase(Locale.ROOT)}:${entry.intent.unit}"
internal fun c14Rows(report: ShoppingReport?, entries: List<C10IntentEntry>): List<C14Row> {
    val open = entries.filterNot { it.intent.checked }
    val versioned = open.filter { it.intent.versionId != null }.groupBy { requireNotNull(it.intent.versionId) }
    val plan = report?.items.orEmpty().associateBy { it.need.versionId }
    val result = mutableListOf<C14Row>()
    for (id in (plan.keys + versioned.keys).distinct()) {
        val line = plan[id]
        val persisted = versioned[id].orEmpty()
        val manual = persisted.filter { it.intent.kind == "MANUAL" }.sumOf { it.remaining }
        val refill = persisted.filter { it.intent.kind == "RESTOCK" }.sumOf { it.remaining }
        val planAmount = if (report != null) c10OpenPlanAmount(line?.need?.knownMissing ?: 0L,id,entries)
            else persisted.filter { it.intent.kind == "PLAN" }.sumOf { it.remaining }
        val total = Math.addExact(Math.addExact(manual, refill), planAmount)
        val first = persisted.firstOrNull()?.intent
        val unresolved = line?.need?.unknownRequirements?.let { it > 0 } == true || total > Amounts.MAX
        if (total > 0 || unresolved) result += C14Row("v:$id",id,
            line?.need?.name ?: requireNotNull(first).name,
            line?.need?.unit ?: requireNotNull(first).unit,total,unresolved,
            persisted,planAmount,line?.firstNeededOn)
    }
    open.filter { it.intent.versionId == null }.groupBy(::c14RowKey).forEach { (key, rows) ->
        val first = rows.first().intent
        val total = c10AmountSum(rows.map { it.remaining })
        result += C14Row(key,null,first.name,first.unit,total,total > Amounts.MAX,rows)
    }
    return result.sortedBy { it.name.lowercase(Locale.GERMAN) }
}
internal fun c14Checked(entries: List<C10IntentEntry>): List<C14Row> = entries.filter { it.intent.checked }
    .groupBy(::c14RowKey).map { (key, rows) ->
        val first = rows.first().intent
        val total = c10AmountSum(rows.map { it.remaining })
        C14Row(key,first.versionId,first.name,first.unit,total,total > Amounts.MAX,rows,
            rows.filter { it.intent.kind == "PLAN" }.sumOf { it.remaining })
    }.sortedBy { it.name.lowercase(Locale.GERMAN) }

internal fun c14NeedsSync(report: ShoppingReport, entries: List<C10IntentEntry>): Boolean {
    val expected = report.items.associate { line -> line.need.versionId to
        c10OpenPlanAmount(line.need.knownMissing,line.need.versionId,entries) }.filterValues { it > 0 }
    val actual = entries.filter { it.intent.kind == "PLAN" && !it.intent.checked }.groupBy { it.intent.versionId }
    return expected.keys != actual.keys || expected.any { (id, amount) ->
        val row = actual[id]?.singleOrNull()
        row == null || row.remaining != amount || row.intent.startsOn != report.scope.startsOn ||
            row.intent.endsOn != report.scope.endsOn
    }
}
internal data class C14Quote(val key: String, val row: C14Row, val merchant: String, val packs: PackCalculation,
    val cents: Long, val unitAmount: Long, val source: String, val until: String?, val priceId: String, val detail: String, val liveCard: C14LiveCard? = null)
internal data class C14Basket(val merchant: String?, val quotes: List<C14Quote>, val missing: List<C14Row>,
    val subtotal: Long?, val total: Long?)
internal fun c14Choices(report: ShoppingReport, rows: List<C14Row>, cards: List<C14LiveCard>,
    offers: LiveOffersViewModel, versions: List<ProductVersionEntity>): List<C14Quote> {
    val result = mutableListOf<C14Quote>()
    for (row in rows) {
        val id = row.versionId ?: continue
        if (row.openAmountUnknown || row.amount !in 1..Amounts.MAX ||
            row.firstNeed?.let { report.scope.purchaseOn > it } == true) continue
        for (p in report.prices.filter { it.versionId == id && c10UnrestrictedPrice(report,it) }) {
            val pack = ShoppingMath.packs(row.amount,requireNotNull(p.amount),p.totalCents) ?: continue
            val price = pack.costCents ?: continue
            result += C14Quote(row.key,row,requireNotNull(p.merchant),pack,price,requireNotNull(p.amount),
                "Erfasster Packungspreis",p.validUntil,p.id,"Beobachtet am ${p.observedOn}")
        }
        // Prefer independently reviewed live exact-pack quotes; never infer an article from its name.
        val need = ShoppingNeed(id,row.name,row.unit,row.amount,0)
        for (card in cards.filter { it.versionId == id }) {
            val quote = offers.c14Pack(card,need,report.scope.purchaseOn,versions) ?: continue
            val cents = quote.goodsWithDepositCents ?: continue
            val offer = card.offer
            val merchant = offer.retailer.title + " · " + (offer.storeEvidence?.marketName ?: offer.storeId.orEmpty())
            result += C14Quote(row.key,row,merchant,quote.packs,cents,
                (quote.packs.amount / quote.packs.count).takeIf{it>0L} ?: continue,if(offer.kind==LiveOfferKind.PROMOTION)"Angebot" else "Katalogpreis",offer.validUntil?.toString(),"live:${offer.id}",
                "Warenpreis inklusive bekanntem Pfand",card)
        }
    }
    return result.sortedWith(compareBy({ it.cents },{ it.packs.surplus },{ it.merchant },{ it.priceId }))
}
internal fun c14BasketForSelection(report: ShoppingReport,rows: List<C14Row>,quotes: List<C14Quote>, assigned: Map<String,String>): C14Basket {
    val chosen = rows.mapNotNull { row -> quotes.firstOrNull { it.key == row.key && assigned[row.key] == it.priceId } }
    val missing=rows.filter { row -> chosen.none { it.key == row.key } }
    val subtotal=chosen.fold(BigInteger.ZERO){ sum,q -> sum+BigInteger.valueOf(q.cents)}
        .takeIf { chosen.isNotEmpty() && it<=BigInteger.valueOf(Money.MAX_CENTS) }?.toLong()
    return C14Basket(null,chosen,missing,subtotal,subtotal.takeIf { missing.isEmpty() && !report.hasUnresolvedPlanRequirements })
}
