package de.ernaehrung.demo.ui.c14

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.c09.shopping.*
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

internal val LocalC14Error = staticCompositionLocalOf<String?> { null }
internal val LocalC14Busy = staticCompositionLocalOf { false }
private val warning = Color(0xFF9A4E13)
private val dateFormat = DateTimeFormatter.ofPattern("d. MMM", Locale.GERMAN)
private val fullDateFormat = DateTimeFormatter.ofPattern("EEE, d. MMM", Locale.GERMAN)
internal fun c14Date(day: String?): String = day?.let { runCatching { LocalDate.parse(it).format(dateFormat) }.getOrNull() } ?: "Datum offen"
internal fun c14Key() = UUID.randomUUID().toString()
private fun quantity(row: C14Row): String =
    (if (row.openAmountUnknown && row.amount == 0L) "Menge offen" else "${if (row.openAmountUnknown) "mind. " else ""}${Amounts.format(row.amount)} ${row.unit.label}")

@Composable
internal fun C14Segments(values: List<String>, current: String, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().c12Glass(shape=RoundedCornerShape(24.dp),raised=false).padding(4.dp)) {
        values.forEach { value ->
            Box(Modifier.weight(1f).heightIn(min=37.dp)
                .background(if (current==value) C12Sage else Color.Transparent,RoundedCornerShape(18.dp))
                .selectable(current==value,role=Role.Tab){onChange(value)},contentAlignment=Alignment.Center) {
                Text(value,fontSize=14.sp,color=C12Ink,fontWeight=if(current==value)FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun C14Tile(modifier: Modifier = Modifier, tint: Color = C12Cream, content: @Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().c12Glass(tint, raised=false).padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}
@Composable
internal fun C14Heading(value: String) {
    Text(value,color=C12Ink,fontSize=19.sp,fontWeight=FontWeight.Bold)
}
@Composable
internal fun C14Small(value: String, color: Color = C12Muted) {
    Text(value,color=color,fontSize=13.sp,lineHeight=17.sp)
}
@Composable
internal fun C14Action(label: String, subtitle: String? = null, icon: ImageVector? = null,
    enabled: Boolean = true, onClick: ()->Unit) {
    Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable(enabled=enabled,onClick=onClick)
        .padding(12.dp).heightIn(min=26.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        if (icon != null) Icon(icon,null,tint=C12Forest,modifier=Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(label,color=if(enabled)C12Ink else C12Muted,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            subtitle?.let { C14Small(it) }
        }
        Icon(Icons.Outlined.ChevronRight,null,tint=C12Forest)
    }
}
@Composable
internal fun C14Badge(text: String, good: Boolean = false) {
    Box(Modifier.background(if(good) Color(0xFFDCEACF) else Color(0xFFFFEBCF),RoundedCornerShape(15.dp))
        .padding(horizontal=8.dp,vertical=4.dp)) {
        Text(text,color=if(good)C12Forest else warning,fontSize=12.sp,fontWeight=FontWeight.Medium)
    }
}
@Composable
internal fun C14Sheet(title: String, close: ()->Unit, leadingIcon: ImageVector? = null,
    content: @Composable ColumnScope.()->Unit) {
    val busy=LocalC14Busy.current
    EGFloatingSheet(title, close, canClose = !busy, leadingIcon = leadingIcon, status = {
        LocalC14Error.current?.let { C14Small(it,warning) }
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }, content=content)
}
@Composable
internal fun C14Field(label: String, value: String, onChange: (String)->Unit, decimal: Boolean=false, wholeNumber: Boolean=false) {
    OutlinedTextField(value,onChange,Modifier.fillMaxWidth(),label={Text(label)},singleLine=true,
        shape=RoundedCornerShape(16.dp),keyboardOptions=KeyboardOptions(keyboardType=when { wholeNumber->KeyboardType.Number; decimal->KeyboardType.Decimal; else->KeyboardType.Text }))
}
@Composable
internal fun C14Picker(label: String, choices: List<Pair<String,String>>, current: String?, onSelect: (String)->Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        C14Action(choices.firstOrNull { it.first==current }?.second ?: label, onClick={open=true})
        GlassDropdownMenu(open,{open=false}) {
            choices.forEach { (id,name) -> GlassMenuItem(text={Text(name)},onClick={open=false;onSelect(id)}) }
        }
    }
}
internal data class C14Add(val name:String="", val version:String?=null, val amount:Long?=null,
    val unit:BaseUnit=BaseUnit.GRAM, val restock:Boolean=false)

@Composable
internal fun C14ShoppingScreen(model: LocalDataViewModel, session: C14ShopSession, offers: LiveOffersViewModel,
    onPlanning: ()->Unit) {
    val data by model.state.collectAsStateWithLifecycle()
    val shop by model.shopping.collectAsStateWithLifecycle()
    val live by offers.state.collectAsStateWithLifecycle()
    val expenses by model.expenses.collectAsStateWithLifecycle()
    val today=AppCalendar.today()
    val applied=model.appliedShoppingScope()
    val report=shop.report?.takeIf { it.scope==applied && shop.error==null }
    val intent=rememberC10IntentUi(model.c10ShoppingIntents)
    val rows=intent.entries.orEmpty()
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    // A user action has a single transactional save. Keep the dialog open while saving.
    fun run(success:String, action:suspend ()->Unit) {
        if(busy || intent.busy) return
        busy=true;feedback=null;failed=false
        scope.launch {
            try { action();feedback=success }
            catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true;feedback=e.message ?: "Vorgang nicht gespeichert."}
            finally{busy=false}
        }
    }
    LaunchedEffect(today,applied) {
        if(applied.purchaseOn<today.toString() || applied.endsOn<today.toString())
            model.showShopping(today.toString(),7,today.toString(),null)
        else if(applied.startsOn<today.toString())
            model.showShopping(today.toString(),ChronoUnit.DAYS.between(today,LocalDate.parse(applied.endsOn))+1,applied.purchaseOn,applied.budgetId)
    }
    // No repeated prompts; only the real, known shortfall is copied to the editable list.
    LaunchedEffect(report,intent.entries,busy,intent.busy) {
        val entries=intent.entries
        if(report!=null && entries!=null && !busy && !intent.busy && !intent.readError &&
            runCatching{c14NeedsSync(report,entries)}.getOrDefault(false)) {
            // A stale transaction is retried only after the actual inputs change.
            try { model.c10ShoppingIntents.c14SyncPlan(report,entries) }
            catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true;feedback=e.message ?: "Planbedarf konnte nicht abgeglichen werden."}
        }
    }
    val openRows=remember(report,rows){runCatching{c14Rows(report,rows)}.getOrNull()}
    val checkedRows=remember(rows){runCatching{c14Checked(rows)}.getOrNull()}
    val open=openRows.orEmpty()
    val checked=checkedRows.orEmpty()
    var quoteRefresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(offers) { while(true) { delay(30_000); quoteRefresh++ } }
    val cards=remember(live,data.versions,quoteRefresh){runCatching{offers.c14OfferCards(data.versions).filter{c18PriceRetailerEligible(it.offer.retailer)}}.getOrDefault(emptyList())}
    val localOffersDay = if(session.tab=="Preise" && session.priceScope!="Meine Liste")today else LocalDate.parse(applied.purchaseOn)
    val lifecycleOwner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    var sheet by remember { mutableStateOf<String?>(null) }
    val automaticListPrices = session.tab=="Liste" ||
        (session.tab=="Preise" && session.priceScope=="Meine Liste" && !session.priceOffersOnly)
    val autoTerms = remember(open) { open.map{it.name.trim()}.filter{it.isNotBlank()}.distinct() }
    // Only the foreground shopping UI sends the already selected list's article names.
    // The view model owns the exact-scope checks and provider cooldown. No worker survives navigation.
    LaunchedEffect(session.tab,localOffersDay,live.selectionLoaded,live.nearbyArea,autoTerms) {
        if(session.tab=="Preise" || (automaticListPrices && autoTerms.isNotEmpty()))
            offers.ensureNearby(localOffersDay)
    }
    LaunchedEffect(automaticListPrices,localOffersDay,live.nearbyArea,live.selectionLoaded,autoTerms,lifecycleOwner,sheet) {
        if(sheet!=null) {
            if(automaticListPrices) offers.cancelNearbyPriceSearch()
            return@LaunchedEffect
        }
        if(!automaticListPrices || autoTerms.isEmpty() || live.nearbyArea==null || !live.selectionLoaded ||
            localOffersDay!=AppCalendar.today()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            offers.ensureNearby(localOffersDay)
            while(isActive) {
                offers.searchNearbyPrices(localOffersDay,autoTerms,automatic=true)
                // Local eligibility polling only. Real IO is rate-limited inside the view model.
                delay(5_000)
            }
        }
    }
    DisposableEffect(session.tab,localOffersDay,lifecycleOwner,automaticListPrices) {
        val observer=androidx.lifecycle.LifecycleEventObserver { _, event ->
            if((session.tab=="Preise" || automaticListPrices) && event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)
                offers.ensureNearby(localOffersDay)
            if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP) offers.stopNearbyRefresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            offers.stopNearbyRefresh()
        }
    }
    val quotes=remember(report,open,cards,data.versions){ if(report==null) emptyList() else
        runCatching{c14Choices(report,open,cards,offers,data.versions)}.getOrDefault(emptyList()) }
    val priceMarkets=offers.nearbyDisplayMarkets(localOffersDay)
    val catalogueMarketIds=offers.nearbyPriceMarkets(localOffersDay).mapTo(mutableSetOf()){it.id}
    val marketQuotes=remember(quotes,priceMarkets){c18MarketQuotes(quotes,priceMarkets)}
    val listMarketLinks=remember(cards,priceMarkets,live.nearbyCoverage,localOffersDay){
        cards.filter{it.scope.purchaseOn==localOffersDay}.associateWith{c20OfferMarkets(it,priceMarkets,live.nearbyCoverage)}
    }
    val previews=remember(open,cards,data.versions,priceMarkets,listMarketLinks,marketQuotes){
        open.associate { row ->
            val version=data.versions.firstOrNull{it.id==row.versionId}
            val matched=cards.filter{a1MatchesArticle(row.name,version,it)}
            row.key to a1ArticleMarketPrices(row,matched,priceMarkets,listMarketLinks,marketQuotes).firstOrNull{it.cents!=null}
        }
    }
    val comparableQuotes=marketQuotes.map{it.quote}
    val bestBasket=remember(report,open,marketQuotes){
        c18PriceBaskets(open,marketQuotes,report?.hasUnresolvedPlanRequirements!=false,1,C18PriceSort.TOTAL).firstOrNull()
    }
    val selectedBasket=report?.let { if(session.assigned.isEmpty()) null else c14BasketForSelection(it,open,comparableQuotes,session.assigned) }
    val ready=report!=null && intent.entries!=null && !intent.readError && !data.loading && data.error==null && !busy && !intent.busy
    val knownBudget=report?.budgets.orEmpty().filter { b ->
        b.quality==Quality.CONFIRMED && b.currency=="EUR" && b.amountCents!=null &&
        report?.budgets?.none { it.supersedesId==b.id }==true
    }
    val month=session.month
    val monthStart=month.atDay(1)
    val monthEnd=minOf(month.atEndOfMonth(),today)
    LaunchedEffect(session.tab,month) {
        if(session.tab=="Ausgaben" && monthStart<=today) model.showExpenses(monthStart.toString(),monthEnd.toString())
    }
    val monthly=expenses.report?.takeIf { it.scope.startsOn==monthStart.toString() && it.scope.endsOn==monthEnd.toString() }
    val budget=knownBudget.filter { it.startsOn==monthStart.toString() && it.endsOn==month.atEndOfMonth().toString() }.singleOrNull()
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var checkedSelection by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf<C14Add?>(null) }
    var priceRow by remember { mutableStateOf<C14Row?>(null) }
    var receiptId by remember { mutableStateOf<String?>(null) }
    var bookId by remember { mutableStateOf<String?>(null) }
    var offerId by remember { mutableStateOf<String?>(null) }
    var offerSearch by remember { mutableStateOf("") }
    var scanId by remember { mutableStateOf<String?>(null) }
    var reverseOperation by remember { mutableStateOf<String?>(null) }
    var reverseReason by remember { mutableStateOf("") }
    fun openOffers(name:String){session.tab="Preise";session.priceScope="Alle Produkte";session.priceView="Artikel";offerSearch=name;sheet=null}
    fun openScan(){scanId=null;sheet="scan"}
    LaunchedEffect(session.request,session.scanId,session.offerVersion){
        when(session.request){
            "scan"->{scanId=session.scanId;sheet="scan"}
            "offers"->{
                val product=data.versions.firstOrNull{it.id==session.offerVersion}
                if(product!=null)openOffers(product.name) else {
                    session.tab="Preise";session.priceScope="Meine Liste";session.priceView="Märkte";offerSearch=""
                }
                sheet=if(live.nearbyArea==null)"nearby" else null
            }
            "expenses"->{session.tab="Ausgaben";sheet=null}
        }
        session.request=null;session.scanId=null;session.offerVersion=null
    }
    val selected=(if(checkedSelection)checked else open).firstOrNull{it.key==selectedKey}
    fun close(){if(!busy){sheet=null;selectedKey=null;add=null;priceRow=null;bookId=null}}
    fun addArticle(request:C14Add=C14Add()){add=request;sheet="add"}
    fun rowMenu(row:C14Row,done:Boolean){selectedKey=row.key;checkedSelection=done;sheet="row"}
    fun changeCheck(row:C14Row, done:Boolean){
        if(!ready || !row.synchronized || row.amount !in 1..Amounts.MAX)return
        intent.execute(if(done)"Abgehakt · noch nicht eingelagert" else "Wieder auf deiner Liste") {
            c14CheckGroup(row.entries,done)
        }
    }
    val tabScroll=rememberScrollState()
    LaunchedEffect(session.tab){tabScroll.scrollTo(0)}
    Column(Modifier.fillMaxSize().padding(horizontal=15.dp,vertical=5.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        C14Segments(listOf("Liste","Preise","Ausgaben"),session.tab){session.tab=it;feedback=null;close()}
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(tabScroll),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            (feedback ?: intent.message?.takeIf{session.tab=="Liste"})?.takeIf{it.isNotBlank()}?.let{
                C14Small(it,if(failed || intent.failed)warning else C12Forest)
            }
            if(intent.readError) C14Action("Liste erneut laden",icon=Icons.Outlined.Refresh){intent.retry()}
            data.error?.let{C14Small(it,warning)}
            when(session.tab) {
                "Liste" -> {
                    val end=report?.scope?.endsOn ?: applied.endsOn
                    C14Action("Bedarf bis ${c14Date(end)}",
                        listOfNotNull(if(applied.startsOn!=today.toString())"Ab ${c14Date(applied.startsOn)}" else null,
                            if(applied.purchaseOn!=today.toString())"Einkauf am ${c14Date(applied.purchaseOn)}" else null).joinToString(" · ").ifBlank{"Planung und eigene Wünsche"},
                        Icons.Outlined.CalendarToday){sheet="dates"}
                    if(shop.error!=null) C14Small(shop.error!!,warning)
                    C14Tile(tint=C12Sage.copy(alpha=.85f)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${open.size} Artikel offen",fontSize=19.sp,fontWeight=FontWeight.Bold,color=C12Ink)
                                val known=if(session.assigned.isEmpty())bestBasket?.total else selectedBasket?.total
                                val partial=if(session.assigned.isEmpty())bestBasket?.subtotal else selectedBasket?.subtotal
                                C14Small(when {
                                    open.isEmpty() && report?.hasUnresolvedPlanRequirements!=true -> "Keine offenen Artikel"
                                    known!=null -> "Voraussichtlich ${Money.format(known)}"
                                    partial!=null -> "${Money.format(partial)} bekannte Teilkosten · ${(if(session.assigned.isEmpty())bestBasket?.missing?.size else selectedBasket?.missing?.size) ?: open.size} offen"
                                    else -> "Preise noch nicht vollständig bekannt"
                                })
                                if(live.nearbyArea!=null && autoTerms.isNotEmpty())
                                    C14Small(if(live.busy)"Preise werden automatisch geladen …" else "Automatischer Preisabruf · Artikelnamen an Preiskataloge")

                            }
                            Icon(Icons.Outlined.ShoppingCart,null,tint=C12Forest,modifier=Modifier.size(32.dp))
                        }
                        C12PrimaryButton("Einkauf vergleichen",{session.tab="Preise";session.priceScope="Meine Liste";session.priceView="Märkte";offerSearch=""},enabled=report!=null && open.isNotEmpty())
                    }
                    C14Action("Artikel hinzufügen",icon=Icons.Outlined.Add,enabled=ready){addArticle()}
                    val suggestions=report?.let{c09RestockHints(data,it)}.orEmpty().filter{hint->
                        rows.none{it.intent.versionId==hint.versionId} && open.none{it.versionId==hint.versionId}
                    }
                    if(suggestions.isNotEmpty()) C14Action("Vorrat sinnvoll ergänzen","${suggestions.size} Vorschläge aus deiner Nutzung",Icons.Outlined.Inventory2){sheet="restock"}
                    if(report?.hasUnresolvedPlanRequirements==true || open.any{it.openAmountUnknown}) {
                        C14Action("Einige Planmengen sind offen","Bekannte Mengen stehen bereits auf der Liste.",Icons.Outlined.Info,onClick=onPlanning)
                    }
                    if(openRows==null || checkedRows==null) C14Small("Mengen außerhalb des darstellbaren Bereichs. Bitte Artikel einzeln prüfen.",warning)
                    if(intent.entries==null || data.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment=Alignment.CenterVertically){
                        C14Heading("Noch einkaufen")
                        Spacer(Modifier.weight(1f))
                        if(session.assigned.isNotEmpty()) TextButton({session.assigned=emptyMap()}){Text("Gruppierung lösen",color=C12Forest)}
                    }
                    if(open.isEmpty() && intent.entries!=null) C14Tile { C14Small(if(report==null)"Planbedarf wird geladen." else "Deine Einkaufsliste ist leer. Füge bei Bedarf Artikel hinzu.") }
                    val currentAssignments=comparableQuotes.filter{session.assigned[it.key]==it.priceId}.associateBy{it.key}
                    if(session.assigned.isNotEmpty() && session.assigned.keys.any{it in open.map(C14Row::key) && it !in currentAssignments})
                        C14Small("Einige gewählte Preise sind nicht mehr vergleichbar.",warning)
                    // Group by exact selected shop, otherwise by real catalog category, not name guesses.
                    open.groupBy { row -> marketQuotes.firstOrNull{it.quote.priceId==currentAssignments[row.key]?.priceId}?.market?.label ?: if(session.assigned.isNotEmpty())"Noch ohne Markt"
                        else data.versions.firstOrNull{it.id==row.versionId}?.category?.takeIf{it.isNotBlank()} ?: "Weitere Artikel" }
                        .toSortedMap().forEach { (group,items) ->
                            C14Small(group)
                            C14Tile {
                                items.forEachIndexed{index,row->
                                    if(index>0)HorizontalDivider(color=C12Muted.copy(alpha=.14f))
                                    C14ListItem(row,false,ready,currentAssignments[row.key],{changeCheck(row,true)},{rowMenu(row,false)},previews[row.key])
                                }
                            }
                        }
                    if(checked.isNotEmpty()) {
                        C14Action("Abgehakt (${checked.size})","Noch nicht als Lagerbestand erfasst",
                            if(session.checkedExpanded)Icons.Outlined.ExpandLess else Icons.Outlined.CheckCircle){session.checkedExpanded=!session.checkedExpanded}
                        if(session.checkedExpanded) C14Tile {
                            checked.forEachIndexed{index,row->
                                if(index>0)HorizontalDivider(color=C12Muted.copy(alpha=.14f))
                                C14ListItem(row,true,ready,null,{changeCheck(row,false)},{rowMenu(row,true)})
                            }
                        }
                        C12PrimaryButton("Einkauf abschließen",{sheet="closeout"},enabled=ready)
                    }
                    C14Action("Bon scannen",icon=Icons.Outlined.ReceiptLong,onClick={openScan()})
                }
                "Preise" -> C18PricesScreen(
                    session=session, offers=offers, live=live, day=localOffersDay, report=report,
                    rows=open, versions=data.versions, stockIds=data.catalog.filter{it.stockAmount>0L}.map{it.version.id}.toSet(),
                    cards=cards, markets=priceMarkets, catalogueMarketIds=catalogueMarketIds, marketQuotes=marketQuotes, search=offerSearch,
                    onSearch={offerSearch=it}, onLocation={sheet="nearby"}, onDetails={offerId=it.offer.id;sheet="offerDetail"},
                    onRecord={sheet="choosePrice"}, onUseBasket={b->
                        session.assigned=b.quotes.associate{it.quote.key to it.quote.priceId};session.tab="Liste";close()
                    }, ready=ready)
                else -> {
                    Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(4.dp),verticalAlignment=Alignment.CenterVertically) {
                        IconButton({session.month=month.minusMonths(1)}){Icon(Icons.Outlined.ChevronLeft,"Voriger Monat")}
                        Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.GERMAN)),Modifier.weight(1f),
                            fontWeight=FontWeight.Bold,color=C12Ink,fontSize=17.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        IconButton({session.month=month.plusMonths(1)},enabled=month<YearMonth.from(today)){Icon(Icons.Outlined.ChevronRight,"Nächster Monat")}
                    }
                    expenses.error?.let{C14Small(it,warning)}
                    C14Tile(tint=C12Sage) {
                        C14Small("Ausgaben in diesem Monat")
                        val hasAmounts=monthly?.purchases?.any{it.cancellation==null && it.receipt.totalCents!=null}==true
                        val paid=monthly?.totalCents ?: monthly?.knownSubtotalCents?.takeIf{hasAmounts}
                        Text(paid?.let(Money::format) ?: "Noch offen",color=C12Ink,fontSize=30.sp,fontWeight=FontWeight.Bold)
                        if(monthly?.totalCents==null) C14Small(if(hasAmounts)"Erfasste Teilkosten · weitere Ausgaben möglich" else "Noch keine vollständige Ausgabensumme")
                        budget?.amountCents?.let { limit ->
                            C14Small("Monatsbudget: ${Money.format(limit)}")
                            if(paid!=null && limit>0) LinearProgressIndicator(progress={(paid.toDouble()/limit).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth(),color=C12Forest)
                            C14Small(monthly?.totalCents?.let{ "Verbleibend: ${Money.format(limit-it)}" } ?: "Restbudget erst nach vollständigem Ausgabenabgleich")
                        }
                        C14Action(if(budget==null)"Budget festlegen" else "Budget bearbeiten",icon=Icons.Outlined.Edit){sheet="budget"}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically){
                        C14Heading("Bons & Einkäufe")
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick={openScan()}){Text("Bon scannen")}
                    }
                    if(monthly==null && expenses.error==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    monthly?.let{m->
                        if(m.purchases.isEmpty() && m.unconfirmedReceipts.isEmpty())C14Tile{C14Small("Noch keine Belege in diesem Zeitraum.")}
                        m.purchases.forEach{purchase->
                            C14Action(purchase.receipt.merchant ?: "Einkauf ohne Händler",
                                "${c14Date(purchase.receipt.purchasedOn)} · ${purchase.receipt.totalCents?.let(Money::format) ?: "Betrag offen"}"+
                                    if(purchase.cancellation!=null)" · Storniert" else " · ${purchase.lines.size} Artikel",
                                Icons.Outlined.ReceiptLong){receiptId=purchase.receipt.id;sheet="receipt"}
                        }
                        m.unconfirmedReceipts.forEach{r->
                            C14Action(r.merchant ?: "Offener Beleg","${c14Date(r.purchasedOn)} · Zahlung noch bestätigen",Icons.Outlined.ReceiptLong){receiptId=r.id;sheet="pay"}
                        }
                        C14Action("Ausgaben abgleichen",if(m.totalCents!=null)"Vollständig abgeglichen" else "Nur wenn alle Zahlungen erfasst sind",Icons.Outlined.CheckCircle){sheet="expenseStatus"}
                    }
                    C14Action("Bezahlten Einkauf erfassen","Ohne offene Einkaufsliste",Icons.Outlined.Add){sheet="manualPurchase"}
                    C14Action("Preisverlauf","Erfasste Preise und tatsächlich bezahlte Belegpositionen",Icons.Outlined.ShowChart){sheet="history"}
                }
            }
        }
    }

    CompositionLocalProvider(LocalC14Error provides feedback?.takeIf{failed},LocalC14Busy provides busy) {
    when(sheet) {
        "scan" -> EGReceiptFlow(model,data,scanId,{close()}){id,day->
            session.tab="Ausgaben"
            session.month=day?.let{runCatching{YearMonth.from(LocalDate.parse(it))}.getOrNull()} ?: YearMonth.from(today)
            receiptId=id;sheet="receipt";feedback="Kauf erfasst · Artikel können eingelagert werden.";failed=false
        }
        "pay" -> monthly?.unconfirmedReceipts?.firstOrNull{it.id==receiptId}?.let{r->
            C14Sheet("Zahlung bestätigen",{close()}){
                C14Heading(r.merchant ?: "Beleg")
                C14Small(listOf(c14Date(r.purchasedOn),r.totalCents?.let(Money::format) ?: "Betrag offen").joinToString(" · "))
                C14Small("Nur bestätigen, wenn dieser Einkauf tatsächlich bezahlt wurde.")
                EGSheetFooter { C12PrimaryButton("Zahlung bestätigen",{run("Zahlung bestätigt"){model.egPay(r.id);sheet="receipt"}},enabled=!busy) }
            }
        }
        "cancelReceipt","reverseLine" -> C14Sheet(if(sheet=="cancelReceipt")"Beleg stornieren" else "Lagerzugang korrigieren",{if(!busy)sheet="receipt"}){
            C14Small(if(sheet=="cancelReceipt")"Nur fehlerhafte Buchungen stornieren. Bereits eingelagerte Artikel müssen zuerst korrigiert werden. Kein tatsächlicher Warenrückgabevorgang."
                else "Der fehlerhafte Lagerzugang wird rückgängig gemacht, sofern die Ware unverändert verfügbar ist.")
            C14Field("Grund der Korrektur",reverseReason,{reverseReason=it})
            EGSheetFooter { C12PrimaryButton("Korrektur bestätigen",{
                val op=reverseOperation ?: return@C12PrimaryButton
                val purchase=sheet=="cancelReceipt"
                run("Korrektur gespeichert"){
                    val input=ReversalInput(op,today.toString(),reverseReason.trim())
                    if(purchase)model.egCancelPurchase(input) else model.egReverse(input)
                    sheet="receipt"
                }
            },enabled=!busy&&reverseOperation!=null&&reverseReason.isNotBlank()) }
        }
        "nearby" -> EGNearbyAreaSheet(live.nearbyArea,{close()}){area->offers.setNearbyArea(area,localOffersDay)}
        "offerDetail" -> cards.firstOrNull{it.offer.id==offerId}?.let{card->
            C14OfferDetail(card,offers,live,{close()},{openOffers(data.versions.firstOrNull{it.id==card.versionId}?.name ?: card.offer.title)},ready) {
                val product=data.versions.firstOrNull{it.id==card.versionId}
                addArticle(C14Add(card.offer.title,product?.id,null,product?.baseUnit ?: BaseUnit.GRAM))
            }
        }
        "choosePrice" -> C14Sheet("Artikel für Preis wählen",{close()}){
            var query by remember{mutableStateOf("")}
            C14Field("Artikel suchen",query,{query=it})
            data.catalog.map{it.version}.filter{it.source!=Source.DEMO && it.name.contains(query,true)}.take(30).forEach{v->
                C14Action(v.name,v.brand ?: v.baseUnit.label,Icons.Outlined.Add){
                    priceRow=C14Row("v:${v.id}",v.id,v.name,v.baseUnit,0,false,emptyList())
                    sheet="price"
                }
            }
            if(data.catalog.isEmpty())C14Small("Lege zunächst einen Artikel im Katalog an oder erfasse einen Einkauf.")
        }
        "manualPurchase" -> C14ManualPurchaseDialog(data,today,busy,{close()}){input->
            run("Bezahlter Einkauf erfasst"){
                val id=model.c14SavePurchase(c14Key(),input)
                session.month=YearMonth.from(LocalDate.parse(requireNotNull(input.purchasedOn)))
                receiptId=id;sheet="receipt"
            }
        }
        "dates" -> C14Dates(applied,today,{close()}){from,to,purchase->
            model.showShopping(from.toString(),ChronoUnit.DAYS.between(from,to)+1,purchase.toString(),applied.budgetId);close()
        }
        "add" -> add?.let{request->
            C14AddDialog(request,data,{close()},ready){version,name,unit,amount->
                val existing=open.firstOrNull{(version!=null && it.versionId==version) ||
                    (version==null && it.versionId==null && it.name.equals(name.trim(),true) && it.unit==unit)}
                val pending=checked.firstOrNull{(version!=null && it.versionId==version) ||
                    (version==null && it.versionId==null && it.name.equals(name.trim(),true) && it.unit==unit)}?.amount ?: 0
                val delta=if(request.restock)amount else (amount-(existing?.amount ?: 0)-pending).coerceAtLeast(0)
                if(delta>0) intent.execute("Artikel ergänzt"){this.add(version,name,unit,delta,request.restock)}
                else {feedback="Artikel bereits in dieser Menge auf deiner Liste.";failed=false}
                close()
            }
        }
        "restock" -> C14Sheet("Vorrat ergänzen",{close()}) {
            C14Small("Kürzlich wiederholt verwendet und aktuell kein Bestand. Nur ausgewählte Artikel werden ergänzt.")
            report?.let{c09RestockHints(data,it)}.orEmpty().filter{hint->rows.none{it.intent.versionId==hint.versionId}}.forEach{hint->
                C14Action(hint.name,"${hint.usedOn.size} beobachtete Verwendungen · Bestand leer",Icons.Outlined.Add){
                    addArticle(C14Add(hint.name,hint.versionId,hint.suggestedAmount,restock=true))
                }
            }
        }
        "row" -> selected?.let{row->C14Sheet(row.name,{close()}){
            C14Small(quantity(row))
            if(row.hasPlan) C14Small("Teil des Mahlzeitenplans. Geplanten Bedarf kannst du in der Planung ändern.")
            C14Action("Menge ändern",icon=Icons.Outlined.Edit,enabled=ready){sheet="amount"}
            C14Action("Preise vergleichen",icon=Icons.Outlined.CompareArrows){openOffers(row.name)}
            if(row.versionId!=null) C14Action("Packungspreis erfassen",icon=Icons.Outlined.Add){priceRow=row;sheet="price"}
            if(row.entries.any{it.intent.kind!="PLAN"})C14Action("Eigenen Wunsch entfernen",icon=Icons.Outlined.Delete,enabled=ready){sheet="remove"}
            if(row.hasPlan) C14Action("Mahlzeitenplan ansehen",icon=Icons.Outlined.CalendarToday){close();onPlanning()}
            if(checkedSelection)C14Action("Wieder auf die Liste",icon=Icons.Outlined.Undo,enabled=ready){changeCheck(row,false);close()}
        }} ?: LaunchedEffect(Unit){close()}
        "amount" -> selected?.let{row->C14Sheet("Menge ändern",{close()}){
            val editable=row.entries.filter{it.intent.kind!="PLAN"}
            if(editable.isEmpty()){
                C14Small("Die Menge ergibt sich aus der Menüplanung und deinem Bestand.")
                C14Action("Planung öffnen",icon=Icons.Outlined.CalendarToday){close();onPlanning()}
            } else {
                editable.groupBy{it.intent.kind}.forEach{(kind,entries)->key(kind){
                    var amount by remember(entries){mutableStateOf(Amounts.format(entries.sumOf{it.remaining}))}
                    C14Field(if(kind=="RESTOCK")"Zusätzlicher Vorrat (${row.unit.label})" else "Eigener Bedarf (${row.unit.label})",amount,{amount=it},true)
                    val value=runCatching{Amounts.parse(amount)}.getOrNull()
                    if(editable.map{it.intent.kind}.distinct().size==1) {
                        EGSheetFooter { C12PrimaryButton("Menge übernehmen",{if(value!=null){intent.execute("Menge geändert"){c14EditGroup(entries,value)};close()}},enabled=value!=null && ready) }
                    } else {
                        C12PrimaryButton("Menge übernehmen",{if(value!=null){intent.execute("Menge geändert"){c14EditGroup(entries,value)};close()}},enabled=value!=null && ready)
                    }
                }}
            }
        }}
        "remove" -> selected?.let{row->C14Sheet("Artikel entfernen",{close()}){
            C14Small(if(row.hasPlan)"Der eigene Wunsch wird entfernt. Der noch benötigte Planbedarf bleibt erhalten." else "${row.name} von der Einkaufsliste entfernen?")
            EGSheetFooter { C12PrimaryButton("Entfernen",{val entries=row.entries.filter{it.intent.kind!="PLAN"}
                if(entries.isNotEmpty())intent.execute("Eigener Wunsch entfernt"){c14EditGroup(entries,null)};close()},enabled=ready) }
        }}
        "price" -> priceRow?.let{row->
            C14PriceDialog(row,today,{close()},ready){input->
                run("Preis gespeichert"){model.c14SavePrice(c14Key(),input,null);sheet=null;priceRow=null}
            }
        }
        "closeout" -> C14Sheet("Einkauf abschließen",{close()}){
            C14Small("Abgehakte Artikel werden erst nach deiner Bestätigung gebucht.")
            C14Action("Bon scannen","Beleg fotografieren und prüfen",Icons.Outlined.ReceiptLong){openScan()}
            C14Action("Manuell abschließen","Tatsächliche Mengen und Lagerorte angeben",Icons.Outlined.ShoppingCart,enabled=checked.isNotEmpty()){sheet="checkout"}
        }
        "checkout" -> C14CheckoutDialog(checked,data,today,busy,{close()},model){merchant,day,total,lines->
            run("Einkauf bezahlt und Lagerzugänge erfasst"){model.c14Checkout(c14Key(),merchant,day,total,lines);sheet=null;session.checkedExpanded=false;session.month=YearMonth.from(LocalDate.parse(day));session.tab="Ausgaben"}
        }
        "budget" -> C14BudgetDialog(month,budget,knownBudget.filter{it.startsOn==monthStart.toString()&&it.endsOn==month.atEndOfMonth().toString()},busy,{close()}){input,previous->
            run("Budget gespeichert"){model.c14SaveBudget(c14Key(),input,previous);sheet=null}
        }
        "expenseStatus" -> monthly?.let{m->C14Sheet("Ausgaben abgleichen",{close()}){
            C14Small("Bestätige nur, wenn alle Käufe und Zahlungen für diesen Zeitraum erfasst sind.")
            if(m.unknownPurchases>0 || m.unconfirmedReceipts.isNotEmpty()) C14Small("Es gibt noch ungeklärte Belege oder Beträge.",warning)
            EGSheetFooter { C12PrimaryButton("Alle Ausgaben erfasst",{run("Ausgaben abgeglichen"){model.c14ExpenseStatus(c14Key(),m);sheet=null}},
                enabled=!busy && m.unknownPurchases==0 && m.unconfirmedReceipts.isEmpty()) }
        }}
        "receipt" -> monthly?.purchases?.firstOrNull{it.receipt.id==receiptId}?.let{p->C14ReceiptSheet(p,data,{close()},busy,
            {reverseOperation=p.event.operationId;reverseReason="";sheet="cancelReceipt"},
            {line->reverseOperation=line.booking?.operationId ?: line.line.stockOperationId;reverseReason="";sheet="reverseLine"},
            {line->bookId=line.line.id;sheet="book"}){
                run("Einkaufsliste abgeglichen"){
                    val matches=model.c10ShoppingIntents.previewReceipt(p.receipt.id)
                    if(matches.isNotEmpty())model.c10ShoppingIntents.reconcileReceipt(p.receipt.id,matches,true)
                }
            }} ?: C14Sheet("Einkauf & Beleg",{close()}){
                if(monthly==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                C14Small(if(monthly==null)"Der Beleg wird geladen …" else "Beleg liegt nicht im gewählten Zeitraum oder hat kein Kaufdatum.")
                C14Action("Zur Ausgabenübersicht"){close()}
            }
        "book" -> monthly?.purchases?.firstOrNull{it.receipt.id==receiptId}?.let{p->
            p.lines.firstOrNull{it.line.id==bookId}?.let{line->C14BookDialog(p,line,data,busy,{sheet="receipt"},model){input,product->
                run("Lagerzugang erfasst"){model.c14BookLine(c14Key(),p.receipt.id,input,product);sheet="receipt"}
            }}
        }
        "history" -> C14Sheet("Preisverlauf",{close()}){
            C14Heading("Bezahlte Artikel · ${month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.GERMAN))}")
            val paid=monthly?.purchases.orEmpty().filter{it.cancellation==null}.flatMap{p->p.lines.mapNotNull{line->
                line.line.totalCents?.let{Triple(p,line.line,it)}
            }}
            if(paid.isEmpty())C14Small("Keine bezahlten Einzelpreise für diesen Monat erfasst.")
            paid.forEach{(p,line,cents)->
                C14Tile{Text(line.interpretedName ?: line.originalText ?: "Artikel",fontWeight=FontWeight.Bold)
                    C14Small("${p.receipt.merchant ?: "Händler offen"} · ${c14Date(p.receipt.purchasedOn)} · "+Money.format(cents))}
            }
            C14Heading("Erfasste Packungspreise")
            report?.prices.orEmpty().sortedByDescending{it.observedOn}.take(100).forEach{p->
                C14Tile{Text(data.versions.firstOrNull{it.id==p.versionId}?.name ?: "Artikel",fontWeight=FontWeight.Bold)
                    C14Small("${p.merchant ?: "Händler offen"} · ${c14Date(p.observedOn)} · ${p.totalCents?.let(Money::format) ?: "Preis offen"}")
                    C14Small("Preisbeobachtung · keine Zahlung")}
            }
        }
        else -> Unit
    }
    }
}


@Composable
private fun C14ListItem(row:C14Row,done:Boolean,ready:Boolean,quote:C14Quote?,onCheck:()->Unit,onMenu:()->Unit,
    preview:A1MarketPrice?=null) {
    Row(Modifier.fillMaxWidth().heightIn(min=51.dp),verticalAlignment=Alignment.CenterVertically){
        Checkbox(done,{onCheck()},enabled=ready && row.synchronized && row.amount in 1..Amounts.MAX)
        Column(Modifier.weight(1f).padding(end=4.dp)) {
            Text(row.name,color=C12Ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp,
                textDecoration=if(done)TextDecoration.LineThrough else TextDecoration.None)
            C14Small(quantity(row)+(if(row.hasPlan)" · Aus Planung" else if(row.entries.any{it.intent.kind=="RESTOCK"})" · Vorrat" else ""))
            quote?.let{C14Small("${it.packs.count} Packung(en) · ${Money.format(it.cents)}",C12Forest)}
            if(quote==null && !done)preview?.let{
                val cents=it.cents
                if(cents!=null) C14Small("${Money.format(cents)} · ${it.market.retailer?.title ?: it.market.name} · "+
                    (if(it.wholeNeed)if(it.confirmed)"Gesamtpreis" else "Gesamtvorschau" else "je Packung")+
                    (if(it.promotion)" · Angebot" else ""),C12Forest)
            }
        }
        IconButton(onMenu){Icon(Icons.Outlined.MoreVert,"Optionen für ${row.name}",tint=C12Forest)}
    }
}
