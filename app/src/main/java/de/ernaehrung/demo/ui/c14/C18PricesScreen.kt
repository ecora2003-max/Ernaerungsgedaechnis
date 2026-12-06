package de.ernaehrung.demo.ui.c14

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.screens.EdekaPriceComparisonPanel
import java.time.LocalDate
import java.util.Locale

private fun c18Distance(meters: Int?): String = when {
    meters == null -> "Entfernung offen"
    meters < 1000 -> "$meters m"
    else -> String.format(Locale.GERMAN,"%.1f km",meters / 1000.0)
}

private data class C18Article(val key: String, val title: String, val versionId: String?,
    val cards: List<C14LiveCard>, val hint: String? = null, val row: C14Row? = null)

/** Never compare two products just because their display names look similar. */
private fun c18ArticleKey(card: C14LiveCard): String {
    card.versionId?.let { return "v:$it" }
    val offer = card.offer
    val gtin = offer.gtin?.takeIf { it.length in setOf(8,12,13,14) && it.all(Char::isDigit) }
    return if(gtin != null && offer.quantityMilli != null && offer.unit != null && offer.quantityBasis != null)
        "gtin:$gtin:${offer.quantityMilli}:${offer.unit}:${offer.quantityBasis}" else "offer:${offer.id}"
}

@Composable
internal fun C18PricesScreen(
    session:C14ShopSession, offers:LiveOffersViewModel, live:LiveOffersUiState, day:LocalDate,
    report:ShoppingReport?, rows:List<C14Row>, versions:List<ProductVersionEntity>, stockIds:Set<String>,
    cards:List<C14LiveCard>, markets:List<NearbyMarket>, catalogueMarketIds:Set<String>, marketQuotes:List<C18MarketQuote>,
    search:String, onSearch:(String)->Unit, onLocation:()->Unit, onDetails:(C14LiveCard)->Unit,
    onRecord:()->Unit, onUseBasket:(C18PriceBasket)->Unit, ready:Boolean
) {
    var filterOpen by remember { mutableStateOf(false) }
    var selectedBasket by remember { mutableStateOf<C18PriceBasket?>(null) }
    var selectedArticle by remember { mutableStateOf<String?>(null) }
    var selectedMarket by remember { mutableStateOf<String?>(null) }
    var expandedArticles by remember(session.priceScope, day, live.nearbyArea) { mutableStateOf(emptySet<String>()) }
    val area=live.nearbyArea
    val coverage=live.nearbyCoverage?.takeIf{it.day==day && it.area==area}
    val priceSearch=live.nearbyPrices
    val querying=priceSearch?.busy==true
    // Source publication placement is independent of exact-branch basket eligibility.
    val marketLinks=remember(cards,markets,coverage,day) {
        cards.filter{it.scope.purchaseOn==day && (it.offer.merchandiseCents!=null ||
            (it.offer.retailer == LiveRetailer.NETTO_SCHWARZ && it.offer.kind == LiveOfferKind.PROMOTION && it.offer.priceDetails?.appCents != null))}
            .associateWith{c20OfferMarkets(it,markets,coverage)}.filterValues{it.isNotEmpty()}
    }
    val activeCards=marketLinks.keys.toList()
    val displayed=activeCards.filter{!session.priceOffersOnly || it.offer.kind==LiveOfferKind.PROMOTION}
    fun linkedMarkets(card:C14LiveCard)=marketLinks[card].orEmpty()
    fun marketDistance(card:C14LiveCard)=linkedMarkets(card).minOfOrNull{it.distanceMeters} ?: Int.MAX_VALUE
    fun marketSourceLabel(market:NearbyMarket):String {
        val sources=coverage?.sources.orEmpty().filter{market.id in it.marketIds}
        val catalogue=market.id in catalogueMarketIds
        return when {
            catalogue && sources.isNotEmpty() -> "Reguläre Preise & Angebote"
            catalogue -> "Reguläre Preise"
            sources.isNotEmpty() -> "Nur Angebote"
            live.busy -> "Preisquellen werden geprüft"
            market.retailer in nearbyCatalogueRetailers -> "Preiskatalog derzeit nicht bestätigt"
            else -> "Angebotsquelle derzeit nicht bestätigt"
        }
    }
    fun marketOfferStatus(market:NearbyMarket):String {
        val sources=coverage?.sources.orEmpty().filter{market.id in it.marketIds}
        return when {
            sources.isEmpty() && live.busy -> "Angebotsquellen werden geprüft"
            sources.isEmpty() -> "Keine bestätigte Angebotsquelle"
            sources.any{it.profile.id in coverage?.loadedSourceIds.orEmpty()} ->
                if(market.retailer==LiveRetailer.NETTO_SCHWARZ) "Angebotsauswahl geladen · Filialgeltung offen" else "Angebotsdaten geladen"
            sources.any{it.profile.id in coverage?.finishedSourceIds.orEmpty()} -> "Angebote derzeit nicht abrufbar"
            live.busy -> "Angebote werden geladen"
            else -> "Angebote noch nicht geladen"
        }
    }
    val scopedIds=when(session.priceScope) {
        "Meine Liste" -> rows.mapNotNull{it.versionId}.toSet()
        "Vorrat" -> stockIds
        else -> null
    }
    val scopedNames=when(session.priceScope){
        "Meine Liste" -> rows.map{it.name}
        "Vorrat" -> versions.filter{it.id in stockIds}.map{it.name}
        else -> emptyList()
    }
    val terms=(if(session.priceScope=="Alle Produkte") listOf(search.trim()) else scopedNames)
        .map{it.trim()}.filter{it.isNotEmpty() && it.length<=200 && it.none(Char::isISOControl)}.distinct()
    val eligibleQuotes=marketQuotes.filter{!session.priceOffersOnly || it.quote.liveCard?.offer?.kind==LiveOfferKind.PROMOTION}
    val baskets=remember(rows,eligibleQuotes,report,session.priceMaxMarkets,session.priceSort) {
        c18PriceBaskets(rows,eligibleQuotes,report?.hasUnresolvedPlanRequirements!=false,session.priceMaxMarkets,session.priceSort)
    }
    val cheapest=baskets.filter{it.total!=null}.minByOrNull{requireNotNull(it.total)}
    val completeSingles=baskets.filter{it.total!=null && it.markets.size==1}
    val bestSingle=completeSingles.minByOrNull{requireNotNull(it.total)}
    val query=search.trim()
    val articleGroups=displayed.groupBy(::c18ArticleKey)
    val versionNames=versions.associate{it.id to it.name}
    val articles=buildList {
        if(scopedIds!=null) {
            scopedIds.forEach{id ->
                val row=rows.firstOrNull{it.versionId==id}.takeIf{session.priceScope=="Meine Liste"}
                val version=versions.firstOrNull{it.id==id}
                val title=versionNames[id] ?: row?.name ?: "Artikel"
                val matches=displayed.filter{a1MatchesArticle(title,version,it)}
                add(C18Article("v:$id",title,id,(articleGroups["v:$id"].orEmpty()+matches).distinctBy{it.offer.id},
                    row?.let{if(it.openAmountUnknown)"Menge offen" else "${Amounts.format(it.amount)} ${it.unit.label} benötigt"},row))
            }
            if(session.priceScope=="Meine Liste") rows.filter{it.versionId==null}.forEach{row->
                add(C18Article("row:${row.key}",row.name,null,displayed.filter{a1MatchesArticle(row.name,null,it)},
                    if(row.openAmountUnknown)"Menge offen" else "${Amounts.format(row.amount)} ${row.unit.label} benötigt",row))
            }
        } else articleGroups.forEach{(key, group)->
            val first=group.first()
            add(C18Article(key,first.versionId?.let(versionNames::get) ?: first.offer.title,first.versionId,group))
        }
    }.filter{query.isBlank() || it.title.contains(query,true) || it.cards.any{c->c.offer.title.contains(query,true) || c.scope.searchTerm?.equals(query,true)==true}}
        .sortedBy{it.title.lowercase(Locale.GERMAN)}
    val candidates=displayed.filter{it.versionId==null && it.scope.searchTerm!=null &&
        (scopedIds!=null && scopedNames.any{n->n.equals(it.scope.searchTerm,true)})}
    var limit by remember(session.priceScope,session.priceView,query,session.priceOffersOnly,area){mutableIntStateOf(40)}

    C14Action(area?.let{"${it.label} · ${it.radiusKm} km"} ?: "Standort festlegen",
        when {
            area==null -> "Adresse oder Gerätestandort"
            coverage?.directoryError==true -> "Filialsuche fehlgeschlagen"
            coverage?.directoryReady==true && markets.isEmpty() && coverage.directoryLimited -> "Filialsuche teilweise verfügbar"
            coverage?.directoryReady==true && live.busy && coverage.sources.isEmpty() && catalogueMarketIds.isEmpty() ->
                "${markets.size} Märkte gefunden · Quellen werden geprüft"
            coverage?.directoryReady==true -> "${markets.size} Märkte · ${catalogueMarketIds.size} mit Preiskatalog"
            live.busy -> "Märkte werden gesucht"
            else -> "Märkte noch nicht geladen"
        },
        Icons.Outlined.LocationOn,enabled=!live.busy && !querying,onClick=onLocation)
    C14Segments(listOf("Meine Liste","Vorrat","Alle Produkte"),session.priceScope){
        session.priceScope=it;onSearch("")
    }
    C14Segments(listOf("Märkte","Artikel"),session.priceView){session.priceView=it}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        if(session.priceScope=="Alle Produkte" || session.priceView=="Artikel")
            Box(Modifier.weight(1f)){C14Field(if(session.priceScope=="Alle Produkte")"Produkt suchen" else "Artikel filtern",search,onSearch)}
        else {
            C14Small(if(session.priceScope=="Meine Liste")"${rows.size} offene Artikel" else "${stockIds.size} Vorratsartikel")
            Spacer(Modifier.weight(1f))
        }
        OutlinedButton(onClick={filterOpen=true},contentPadding=PaddingValues(horizontal=12.dp)){
            Icon(Icons.Outlined.Tune,"Filter",modifier=Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp));Text("Filter")
        }
    }
    if(session.priceOffersOnly) C14Badge("Nur Angebote",true)
    if(!session.priceOffersOnly) EdekaPriceComparisonPanel(live, day, glass = true)

    if(area==null) C14Tile {
        C14Heading("Preise in deiner Nähe")
        C14Small("Lege Standort und Umkreis fest, um reguläre Preise und Angebote angebundener Märkte zu vergleichen.")
        C12PrimaryButton("Standort auswählen",onLocation)
    } else {
        if(live.busy || querying) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(coverage?.directoryLimited==true) C14Small("Filialsuche teilweise verfügbar. Markt- und Preisabdeckung können unvollständig sein.")
        coverage?.directoryMessage?.let { C14Small(it) }
        if(coverage?.directoryError==true)C14Action("Marktsuche erneut versuchen",icon=Icons.Outlined.Refresh,enabled=!live.busy && !querying){offers.refreshNearby(day)}
        else if(coverage?.directoryReady==true) {
            if(markets.isEmpty()) C14Small(if(coverage.directoryLimited)
                "Noch keine Filiale gefunden. Nicht alle Verzeichnisse waren erreichbar."
                else "Keine Filiale eines angebundenen Händlers im gewählten Umkreis gefunden. Du kannst den Radius vergrößern.")
            if(session.priceScope!="Meine Liste")
                TextButton(onClick={offers.refreshNearby(day)},enabled=!live.busy && !querying){Text("Märkte & Angebote aktualisieren")}
            if(markets.isNotEmpty() && catalogueMarketIds.isEmpty() && !live.busy)
                C14Small("Soweit verfügbar, werden Angebote angezeigt. Reguläre Preise sind für diese Märkte derzeit nicht angebunden.")
            else if(catalogueMarketIds.isNotEmpty() && session.priceScope=="Alle Produkte" && terms.isEmpty() && !session.priceOffersOnly)
                C14Small("Suche ein Produkt, um reguläre Preise abzurufen. Geladene Angebote bleiben sichtbar.")
            else if(terms.isEmpty() && session.priceScope!="Alle Produkte") C14Small("Keine Artikel in dieser Auswahl.")
            if(terms.isNotEmpty() && catalogueMarketIds.isNotEmpty() && day==AppCalendar.today() && !session.priceOffersOnly) {
                if(session.priceScope=="Meine Liste") {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)){
                            C14Small(when {
                                querying || live.busy -> "Preise werden automatisch geladen …"
                                priceSearch?.day==day && priceSearch.area==area &&
                                    priceSearch.completedQueries<priceSearch.plannedQueries -> "Ausstehende Preise werden automatisch nachgeladen."
                                priceSearch?.day==day && priceSearch.area==area -> "Preisabrufe abgeschlossen · fehlende Preise bleiben offen."
                                else -> "Automatischer Preisabruf"
                            })
                            C14Small("Artikelnamen gehen nur an angebundene Preiskataloge.")
                        }
                        IconButton({offers.searchNearbyPrices(day,terms)},enabled=!live.busy && !querying){
                            Icon(Icons.Outlined.Refresh,"Preise erneut abrufen",tint=C12Forest)
                        }
                    }
                } else {
                    C14Small("Beim Aktualisieren werden die Produktnamen nur an Händler mit angebundenem Preiskatalog gesendet.")
                    if(querying) OutlinedButton(onClick={offers.cancelNearbyPriceSearch()},modifier=Modifier.fillMaxWidth()){Text("Preisabruf abbrechen")}
                    else C12PrimaryButton(if(priceSearch?.day==day && priceSearch.area==area &&
                        priceSearch.terms.any{t->terms.any{it.equals(t,true)}} && priceSearch.plannedQueries>priceSearch.loadedQueries)
                        "Weitere Preise laden" else "Preise aktualisieren",{offers.searchNearbyPrices(day,terms)},enabled=!live.busy)
                }
            }
        } else if(live.busy) C14Small("Märkte werden gesucht …")
        else C14Action("Märkte laden",icon=Icons.Outlined.Refresh,enabled=!querying){offers.refreshNearby(day)}
        priceSearch?.takeIf{it.day==day && it.area==area && (querying || it.terms.any{t->terms.any{it.equals(t,true)}})}?.let{result->
            if(session.priceScope!="Meine Liste") {
                C14Small("Preisabfragen: ${result.completedQueries} von ${result.plannedQueries} · ${result.loadedQueries} geladen")
                result.message?.let{C14Small(it)}
                if(result.limited) C14Small("Preisabdeckung unvollständig. Weitere Abfragen können nötig sein.")
            } else if(result.limited && !querying) C14Small("Preisabdeckung unvollständig.")

        }
        C14Small("Filialverzeichnisse: Händler und ggf. © OpenStreetMap-Mitwirkende. Entfernungen sind Luftlinie.")
        if(day!=AppCalendar.today()) C14Small("Reguläre Katalogpreise sind nur für heute abrufbar. Aktuelle Einzelpreise findest du unter Alle Produkte.")
    }

    if(session.priceView=="Märkte"){
        if(session.priceScope=="Meine Liste"){
            C14Segments(listOf("1 Markt","Bis 2 Märkte"),if(session.priceMaxMarkets==1)"1 Markt" else "Bis 2 Märkte"){
                session.priceMaxMarkets=if(it=="1 Markt")1 else 2
            }
            if(rows.isEmpty()) C14Tile {
                C14Heading("Deine Einkaufsliste ist leer")
                C14Small("Füge Artikel hinzu oder vergleiche Preise unter Alle Produkte.")
                TextButton({session.priceScope="Alle Produkte";session.priceView="Artikel";onSearch("")}){Text("Produkte suchen")}
            } else if(cheapest!=null) {
                C18BasketTile(cheapest,rows.size,"Günstigster vollständiger Einkauf",true){selectedBasket=cheapest}
                C14Small("Unter den geladenen, vergleichbaren Marktpreisen.")
                val singleTotal=bestSingle?.total
                val cheapestTotal=cheapest.total
                if(singleTotal!=null && cheapestTotal!=null && cheapest.markets.size==2 && singleTotal>cheapestTotal)
                    C14Small("Ein Markt: ${Money.format(singleTotal)} · Preisvorteil mit zwei Märkten: ${Money.format(singleTotal-cheapestTotal)}. Wege nicht eingerechnet.")
            } else C14Tile {
                C14Heading("Noch kein vollständiger Preisvergleich")
                C14Small("Für ${rows.size} Artikel werden bestätigte Packungspreise benötigt. Fehlende Preise zählen nicht als 0 €.")
                if(report?.hasUnresolvedPlanRequirements==true)C14Small("Einige geplante Mengen sind noch offen.")
                if(candidates.isNotEmpty())C14Action("Produktpreise prüfen","Gefundene Produkte der Liste zuordnen",Icons.Outlined.CheckCircle){session.priceView="Artikel";onSearch("")}
            }
            val alternatives=baskets.filter{it!=cheapest && it.total!=null}
            if(alternatives.isNotEmpty()) {
                C14Heading("Weitere vollständige Einkäufe")
                alternatives.take(limit).forEach{b->C18BasketTile(b,rows.size,null,false){selectedBasket=b}}
            }
            val partial=baskets.filter{it.total==null}
            if(partial.isNotEmpty()){
                C14Heading("Teilweise bekannte Preise")
                partial.take(limit).forEach{b->C18BasketTile(b,rows.size,null,false){selectedBasket=b}}
            }
            if(maxOf(alternatives.size,partial.size)>limit)TextButton({limit+=40}){Text("Weitere Vergleiche")}
        }
        if(markets.isNotEmpty()){
            C14Heading(if(session.priceScope=="Meine Liste")"Märkte in der Nähe" else "Preise nach Markt")
            val marketList=markets.filter{it.retailer!=null}.map{market->
                val items=displayed.filter{linkedMarkets(it).any{m->m.id==market.id} &&
                    (scopedIds==null || it.versionId in scopedIds) &&
                    (session.priceScope!="Alle Produkte" || query.isBlank() || it.offer.title.contains(query,true) || it.scope.searchTerm?.equals(query,true)==true)}
                market to items
            }.let{items->when(session.priceSort){
                C18PriceSort.COVERAGE -> items.sortedWith(compareByDescending<Pair<NearbyMarket,List<C14LiveCard>>>{it.second.map(::c18ArticleKey).distinct().size}.thenBy{it.first.distanceMeters})
                else -> items.sortedBy{it.first.distanceMeters}
            }}
            marketList.take(limit).forEach{(market,items)->
                val count=items.map(::c18ArticleKey).distinct().size
                C14Action("${market.retailer?.title} · ${market.address.ifBlank{market.name}}",
                    listOf(c18Distance(market.distanceMeters),marketSourceLabel(market),
                        if(count==0) marketOfferStatus(market) else "$count Produkte").joinToString(" · "),
                    Icons.Outlined.Storefront){
                    selectedMarket=market.id
                }
            }
            if(marketList.size>limit)TextButton({limit+=40}){Text("Weitere Märkte")}
        }
    } else {
        if(articles.isEmpty() && !querying)C14Tile {
            C14Heading(if(session.priceScope=="Vorrat" && stockIds.isEmpty())"Dein Vorrat ist leer" else "Keine passenden Preise")
            C14Small("Suche nach einem Produkt oder aktualisiere die Preise. Nicht verfügbare Preise bleiben offen.")
        }
        val ordered=when(session.priceSort){
            C18PriceSort.DISTANCE -> articles.sortedBy{a->a.cards.minOfOrNull(::marketDistance) ?: Int.MAX_VALUE}
            C18PriceSort.COVERAGE -> articles.sortedByDescending{a->a.cards.flatMap(::linkedMarkets).map{it.id}.distinct().size}
            C18PriceSort.TOTAL -> articles // Different products/pack sizes are not ranked by unrelated prices.
        }
        ordered.take(limit).forEach{article->
            val prices=a1ArticleMarketPrices(article.row,article.cards,markets,marketLinks,eligibleQuotes)
            val expanded=article.key in expandedArticles
            val best=prices.firstOrNull{it.cents!=null}
            key(article.key) {
                C14Tile {
                    Row(Modifier.fillMaxWidth().clickable{selectedArticle=article.key},
                        verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(article.title,fontWeight=FontWeight.Bold,color=C12Ink,fontSize=17.sp)
                            article.hint?.let{C14Small(it)}
                        }
                        Column(horizontalAlignment=Alignment.End){
                            if(best!=null){
                                Text(Money.format(requireNotNull(best.cents)),color=C12Forest,
                                    fontWeight=FontWeight.Bold,fontSize=20.sp)
                                C14Small(if(best.wholeNeed) {
                                    if(best.confirmed)"Gesamtpreis" else "Gesamtvorschau"
                                } else "Je Packung")
                            } else Text("–",color=C12Muted,fontWeight=FontWeight.Bold,fontSize=20.sp)
                        }
                    }
                    if(prices.isNotEmpty()){
                        HorizontalDivider(color=C12Muted.copy(alpha=.15f))
                        a1VisibleMarketPrices(prices,expanded).forEach { price ->
                            key(price.market.id) {
                                A1MarketPriceRow(price,prices.count{it.market.retailer==price.market.retailer}>1) {
                                    price.card?.let(onDetails)
                                }
                            }
                        }
                    } else C14Small("Noch keine Märkte geladen.")
                    if(prices.size>3) {
                        Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
                            IconButton(onClick={
                                expandedArticles=if(expanded)expandedArticles-article.key else expandedArticles+article.key
                            },modifier=Modifier.testTag("a1_market_expand_${article.key}")){
                                Icon(if(expanded)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                    if(expanded)"Märkte einklappen" else "Märkte aufklappen", tint=C12Forest)
                            }
                        }
                    }
                }
            }
        }
        if(articles.size>limit)TextButton({limit+=40}){Text("Weitere Produkte")}
        val additionalCandidates=candidates.filterNot{card->articles.any{card in it.cards}}
        if(additionalCandidates.isNotEmpty()){
            C14Heading("Weitere mögliche Treffer · Zuordnung prüfen")
            additionalCandidates.take(limit).forEach{card->C18PriceLine(card,markets){onDetails(card)}}
        }
    }
    C14Action("Packungspreis erfassen","Eigene Preisbeobachtung speichern",Icons.Outlined.Add,enabled=ready,onClick=onRecord)

    if(filterOpen) {
        var sort by remember{mutableStateOf(session.priceSort)}
        var onlyOffers by remember{mutableStateOf(session.priceOffersOnly)}
        var maxMarkets by remember{mutableIntStateOf(session.priceMaxMarkets)}
        C14Sheet("Preisfilter",{filterOpen=false},Icons.Outlined.Tune){
            C14Heading("Preise")
            C14Segments(listOf("Alle Preise","Nur Angebote"),if(onlyOffers)"Nur Angebote" else "Alle Preise"){onlyOffers=it=="Nur Angebote"}
            C14Heading("Sortieren nach")
            val sorts=if(session.priceView=="Märkte" && session.priceScope=="Meine Liste")
                listOf(C18PriceSort.TOTAL to "Gesamtpreis",C18PriceSort.DISTANCE to "Entfernung",C18PriceSort.COVERAGE to "Artikelabdeckung")
                else listOf(C18PriceSort.TOTAL to "Standard",C18PriceSort.DISTANCE to "Entfernung",C18PriceSort.COVERAGE to "Preisabdeckung")
            sorts.forEach{(value,label)->
                Row(verticalAlignment=Alignment.CenterVertically){RadioButton(selected=sort==value,onClick={sort=value});Text(label)}
            }
            if(session.priceScope=="Meine Liste" && session.priceView=="Märkte"){
                C14Heading("Anzahl der Märkte")
                C14Segments(listOf("1 Markt","Bis 2 Märkte"),if(maxMarkets==1)"1 Markt" else "Bis 2 Märkte"){maxMarkets=if(it=="1 Markt")1 else 2}
            }
            TextButton({sort=C18PriceSort.TOTAL;onlyOffers=false;maxMarkets=1}){Text("Zurücksetzen")}
            EGSheetFooter { C12PrimaryButton("Anwenden",{session.priceSort=sort;session.priceOffersOnly=onlyOffers;session.priceMaxMarkets=maxMarkets;filterOpen=false}) }
        }
    }
    selectedBasket?.let{basket->
        val current=baskets.firstOrNull{it==basket}
        C14Sheet("Dein Einkauf",{selectedBasket=null},Icons.Outlined.ShoppingCart){
            C14Heading(basket.total?.let(Money::format) ?: basket.subtotal?.let{"${Money.format(it)} Teilkosten"} ?: "Preis offen")
            C14Small("${basket.quotes.size} von ${rows.size} Artikeln · ${basket.markets.size} Märkte")
            basket.markets.forEach{market->
                C14Tile {
                    C14Heading(market.label)
                    C14Small(c18Distance(market.distanceMeters))
                    basket.quotes.filter{it.market.key==market.key}.forEach{item->
                        val q=item.quote
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(q.row.name,fontWeight=FontWeight.SemiBold)
                                C14Small("${q.packs.count} × ${Amounts.format(q.unitAmount)} ${q.row.unit.label}")
                            }
                            Text(Money.format(q.cents),color=C12Forest,fontWeight=FontWeight.Bold)
                        }
                    }
                }
            }
            if(basket.missing.isNotEmpty())C14Small("Ohne bestätigten Preis: "+basket.missing.joinToString{it.name})
            C14Small("Warenpreis inklusive bekanntem Pfand. Keine Zusage zur Regalverfügbarkeit; Fahrtkosten nicht enthalten.")
            if(current==null)C14Small("Preise oder Einkaufsliste haben sich geändert. Bitte erneut vergleichen.")
            EGSheetFooter { C12PrimaryButton("Für Einkauf übernehmen",{current?.let{selectedBasket=null;onUseBasket(it)}},enabled=current!=null&&ready) }
        }
    }
    selectedArticle?.let{key->
        val article=articles.firstOrNull{it.key==key}
        C14Sheet(article?.title ?: "Produktpreise",{selectedArticle=null}){
            if(article==null)C14Small("Diese Auswahl ist nicht mehr verfügbar.")
            else {
                article.hint?.let{C14Small(it)}
                if(article.cards.isEmpty()){
                    C14Small("Für diesen Artikel wurde noch kein bestätigter Marktpreis gefunden.")
                    TextButton({selectedArticle=null;session.priceScope="Alle Produkte";onSearch(article.title)}){Text("Produkt suchen")}
                }
                C14Small("Packungspreise und Grundpreise. Unterschiedliche Packungsgrößen und Bedingungen beachten.")
                article.cards.sortedWith(compareBy<C14LiveCard>{it.offer.merchandiseCents ?: Long.MAX_VALUE}.thenBy(::marketDistance)).forEach{card->
                    C18PriceLine(card,markets){selectedArticle=null;onDetails(card)}
                }
                val history=report?.prices.orEmpty().filter{it.versionId==article.versionId && article.versionId!=null && report?.prices?.none{p->p.supersedesId==it.id}==true}
                    .sortedByDescending{it.observedOn}
                C14Heading("Gespeicherte Preisbeobachtungen")
                if(history.isEmpty())C14Small("Noch keine eigenen Preisbeobachtungen.")
                history.take(30).forEach{p->
                    C14Small("${c14Date(p.observedOn)} · ${p.merchant ?: "Händler offen"} · ${p.totalCents?.let(Money::format) ?: "Preis offen"}")
                }
                C14Small("Eigene ältere Beobachtungen zählen nicht als aktuelle Marktpreise.")
            }
        }
    }
    selectedMarket?.let{key->
        val market=markets.firstOrNull{it.id==key}
        C14Sheet(market?.let{"${it.retailer?.title} · ${it.address.ifBlank{it.name}}"} ?: "Markt",{selectedMarket=null},Icons.Outlined.Storefront){
            if(market==null) C14Small("Dieser Markt ist nicht mehr in der aktuellen Auswahl verfügbar.")
            else {
                val items=displayed.filter{linkedMarkets(it).any{m->m.id==key} &&
                    (scopedIds==null || it.versionId in scopedIds) &&
                    (session.priceScope!="Alle Produkte" || query.isBlank() || it.offer.title.contains(query,true) || it.scope.searchTerm?.equals(query,true)==true)}
                C14Small("${c18Distance(market.distanceMeters)} · Luftlinie")
                C14Badge(marketSourceLabel(market),market.id in catalogueMarketIds)
                if(market.retailer==LiveRetailer.NETTO_SCHWARZ) C14Small("Veröffentlichte Angebotsauswahl · Geltung im einzelnen Markt nicht bestätigt.")
                if(market.id !in catalogueMarketIds && !live.busy) C14Small("Reguläre Verkaufspreise werden für diesen Markt nicht abgerufen. Veröffentlichte Angebote werden angezeigt, soweit verfügbar.")
                if(items.isEmpty()){
                    C14Small(if(session.priceScope!="Alle Produkte")"Keine passenden Preisangaben für diese Auswahl." else marketOfferStatus(market))
                    if(session.priceScope!="Alle Produkte") TextButton(onClick={session.priceScope="Alle Produkte";onSearch("")}){Text("Alle Angebote und Preise des Markts anzeigen")}
                }
                items.take(80).forEach{card->C18PriceLine(card,markets){selectedMarket=null;onDetails(card)}}
                if(items.size>80) C14Small("Weitere Treffer über die Produktsuche aufrufen.")
                TextButton(onClick={offers.refreshNearby(day)},enabled=!live.busy && !querying){Text("Angebote aktualisieren")}
            }
        }
    }
}

@Composable
private fun A1MarketPriceRow(price:A1MarketPrice,showBranch:Boolean,onDetails:()->Unit){
    val offer=price.card?.offer
    Row(Modifier.fillMaxWidth().then(if(offer!=null)Modifier.clickable(onClick=onDetails) else Modifier)
        .padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Text(price.market.retailer?.title ?: price.market.name,color=if(price.cents==null)C12Muted else C12Ink,
                    fontWeight=FontWeight.Medium)
                if(price.promotion) C14Badge("Angebot")
            }
            if(showBranch) C14Small(price.market.address.ifBlank{price.market.name})
            if(offer!=null) {
                val detail=listOfNotNull(
                    if(!price.confirmed) "Treffer: ${offer.title}" else null,
                    if(price.wholeNeed) price.packCount?.let{"$it × Packung"} else "je Packung",
                    offer.packageDescription?.takeIf{it.isNotBlank() && !offer.title.contains(it,true)},
                    if(price.appOnly) "App-Preis" else null,
                    if(offer.depositCents==null) "Pfand offen" else null,
                    if(!offer.conditions.isNullOrBlank()) "Bedingungen beachten" else null,
                    if(price.promotion && (offer.validFrom==null || offer.validUntil==null)) "Gültigkeit offen" else null,
                    when(offer.applicability) {
                        LiveOfferApplicability.REGION_CONFIRMED -> "Regional"
                        LiveOfferApplicability.CHAIN_REPORTED,LiveOfferApplicability.UNKNOWN -> "Filialgeltung offen"
                        else -> null
                    }
                )
                if(detail.isNotEmpty())C14Small(detail.joinToString(" · "))
            }
        }
        Text(price.cents?.let(Money::format) ?: "–",color=if(price.cents==null)C12Muted else C12Forest,
            fontWeight=if(price.cents==null)FontWeight.Normal else FontWeight.SemiBold)
    }
}

@Composable
private fun C18BasketTile(basket:C18PriceBasket,count:Int,title:String?,featured:Boolean,open:()->Unit){
    C14Tile(tint=if(featured)C12Sage else C12Cream) {
        title?.let{C14Heading(it)}
        basket.markets.forEach{market->Text(market.label,color=C12Ink,fontWeight=FontWeight.SemiBold)}
        Text(basket.total?.let(Money::format) ?: basket.subtotal?.let{"${Money.format(it)} Teilkosten"} ?: "Preis offen",fontSize=24.sp,fontWeight=FontWeight.Bold,color=C12Forest)
        C14Badge("${basket.quotes.size} von $count Artikeln",basket.total!=null)
        C14Small((if(basket.markets.size==2)"Weitester Markt: " else "")+c18Distance(basket.distanceMeters))
        if(basket.missing.isNotEmpty())C14Small("Fehlend: "+basket.missing.joinToString{it.name})
        if(featured)C12PrimaryButton("Einkauf ansehen",open)
        else TextButton(open){Text("Einkauf ansehen")}
    }
}

@Composable
private fun C18PriceLine(card:C14LiveCard,markets:List<NearbyMarket>,open:()->Unit){
    val offer=card.offer
    val market=c18PriceMarket(card,markets)
    val sourceLabel=market?.label ?: when(offer.applicability) {
        LiveOfferApplicability.REGION_CONFIRMED -> "${offer.retailer.title} · Verkaufsregion"
        LiveOfferApplicability.CHAIN_REPORTED -> "${offer.retailer.title} · Händlerweit veröffentlicht"
        else -> "${offer.retailer.title} · Filialgeltung offen"
    }
    C14Tile {
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(offer.title,fontWeight=FontWeight.SemiBold,color=C12Ink)
                C14Small(sourceLabel)
                C14Small(listOfNotNull(offer.packageDescription,offer.unitPriceText()?.replace('.',',') ?: offer.priceDetails?.unitPriceDisplay?.let{it+" (Händlerangabe)"},market?.distanceMeters?.let(::c18Distance)).joinToString(" · "))
            }
            Column(horizontalAlignment=Alignment.End){
                Text(offer.merchandiseCents?.let(Money::format) ?:
                    offer.priceDetails?.appCents?.let{Money.format(it)+" · App"} ?: "Offen",fontWeight=FontWeight.Bold,color=C12Forest)
                if(offer.kind==LiveOfferKind.PROMOTION)C14Badge("Angebot",true)
                else C14Small(if(offer.kind==LiveOfferKind.REGULAR)"Regulär" else "Katalogpreis · Preisart offen")
            }
        }
        if(market==null) C14Small("Kein bestätigter Einzelmarktpreis; nicht in der filialgenauen Warenkorbsumme.")
        if(offer.depositCents!=null && offer.depositCents>0)C14Small("+ ${Money.format(offer.depositCents)} Pfand")
        if(offer.depositCents==null)C14Small("Pfandstatus offen")
        offer.validUntil?.let{C14Small("Gültig bis ${c14Date(it.toString())}")}
        if(!offer.applicable(card.scope))C14Badge("Gültigkeit offen")
        if(!offer.conditionsConfirmed || !offer.conditions.isNullOrBlank())C14Badge(offer.conditions ?: "Bedingungen offen")
        TextButton(open){Text("Preisdetails")}
    }
}
