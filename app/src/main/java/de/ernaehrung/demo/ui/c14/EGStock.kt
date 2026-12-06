package de.ernaehrung.demo.ui.c14

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.ExternalProductDraft
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class EGStockSession {
    var tab by mutableStateOf("Vorrat")
    var request by mutableStateOf<String?>(null)
    var argument by mutableStateOf<String?>(null)
    fun open(action:String,value:String?=null) { argument=value;request=action }
}
internal data class EGStockItem(val productId:String,val unit:BaseUnit,val version:ProductVersionEntity?,
    val name:String,val entries:List<StockOverviewEntry>) {
    val total:BigInteger get()=entries.fold(BigInteger.ZERO){a,b->a+BigInteger.valueOf(b.row.stockAmount)}
    val amountText:String get()=java.math.BigDecimal(total,3).stripTrailingZeros().toPlainString().replace('.',',')+" "+unit.label
    val deadline:String? get()=entries.mapNotNull{it.deadline}.minOrNull()
    val locations:String get()=entries.map{it.row.locationName}.distinct().joinToString(" · ")
    val fastEmpty:Boolean get()=total<=BigInteger.valueOf(if(unit==BaseUnit.PORTION)1000L else 100_000L)
    val reviewNeeded:Boolean get()=entries.any{it.usableAmount!=it.row.stockAmount}
}

internal fun egStockItems(data:LocalDataState,today:LocalDate,location:String?=null):List<EGStockItem> {
    val versions=data.versions.associateBy{it.id}
    val current=data.catalog.associateBy{it.version.productId}
    return StockOverviewPreviews.build(data.versions,data.batches.filter{it.stockAmount>0&&!it.originReversed&&
        (location==null||it.batch.locationId==location)},data.locations,today.toString())
        .groupBy{(versions[it.row.batch.versionId]?.productId ?: it.row.batch.versionId) to it.row.unit}
        .map{(key,entries)->
            val v=current[key.first]?.version ?: entries.mapNotNull{it.version}.maxByOrNull{it.revision}
            EGStockItem(key.first,key.second,v,v?.name ?: entries.first().row.productName,
                entries.sortedWith(compareBy<StockOverviewEntry>{it.deadline==null}.thenBy{it.deadline}.thenBy{it.row.batch.id}))
        }.sortedBy{it.name.lowercase(Locale.GERMAN)}
}
internal fun egDeadline(day:String?,today:LocalDate):String? = day?.let{
    val d=runCatching{LocalDate.parse(it)}.getOrNull() ?: return@let "Datum prüfen"
    when {
        d<today->"Datum überschritten"
        d==today->"Heute"
        d==today.plusDays(1)->"Morgen"
        else->c14Date(it)
    }
}
internal fun egTime(at:Long):String=Instant.ofEpochMilli(at).atZone(ZoneId.of("Europe/Berlin"))
    .format(DateTimeFormatter.ofPattern("d. MMM · HH:mm",Locale.GERMAN))
internal fun egEvent(kind:String):String=when(kind){
    "RECEIPT"->"Eingelagert";"CONSUMPTION"->"Verbraucht";"TRANSFER"->"Umgelagert";"WASTE"->"Entsorgt"
    "STOCK_COUNT"->"Bestand korrigiert";"PRODUCTION"->"Zubereitet";"REVERSAL"->"Rückgängig gemacht";else->"Bestandsvorgang"
}
internal fun egEventIcon(kind:String):ImageVector=when(kind){
    "RECEIPT"->Icons.Outlined.AddCircle;"CONSUMPTION"->Icons.Outlined.Restaurant;"TRANSFER"->Icons.Outlined.SwapHoriz
    "WASTE"->Icons.Outlined.DeleteOutline;"STOCK_COUNT"->Icons.Outlined.Edit;"REVERSAL"->Icons.Outlined.Undo
    else->Icons.Outlined.Inventory2
}
internal fun egLocationIcon(name:String):ImageVector=when{
    name.contains("gefrier",true)||name.contains("tiefkühl",true)->Icons.Outlined.AcUnit
    name.contains("kühl",true)->Icons.Outlined.Kitchen
    else->Icons.Outlined.Inventory2
}

@Composable
internal fun EGStockSearch(value:String,onChange:(String)->Unit,label:String="Lebensmittel suchen") {
    OutlinedTextField(value,onChange,Modifier.fillMaxWidth().testTag("eg_stock_search"),placeholder={Text(label)},
        leadingIcon={Icon(Icons.Outlined.Search,null,tint=C12Forest)},trailingIcon={
            if(value.isNotEmpty())IconButton({onChange("")}){Icon(Icons.Outlined.Close,"Suche leeren")}
        },singleLine=true,shape=RoundedCornerShape(24.dp),
        colors=OutlinedTextFieldDefaults.colors(unfocusedContainerColor=C12Cream.copy(alpha=.65f),
            focusedContainerColor=C12Cream.copy(alpha=.8f),unfocusedBorderColor=Color.White.copy(alpha=.85f),
            focusedBorderColor=C12Sage))
}
@Composable
internal fun EGStockGlyph(icon:ImageVector=Icons.Outlined.Inventory2) {
    Box(Modifier.size(46.dp).background(C12Sage.copy(alpha=.7f),RoundedCornerShape(13.dp)),contentAlignment=Alignment.Center){
        Icon(icon,null,tint=C12Forest,modifier=Modifier.size(25.dp))
    }
}
@Composable
private fun EGStockRow(item:EGStockItem,today:LocalDate,open:()->Unit) {
    Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable(onClick=open).padding(10.dp),
        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
        EGStockGlyph(if(item.unit==BaseUnit.PORTION)Icons.Outlined.Restaurant else Icons.Outlined.Inventory2)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
            Text(item.name,color=C12Ink,fontWeight=FontWeight.Bold,maxLines=2)
            C14Small(listOf(item.amountText,item.locations).filter{it.isNotBlank()}.joinToString(" · "))
            item.deadline?.let{date->
                C14Badge("Haltbarkeit: "+egDeadline(date,today),date>today.plusDays(3).toString())
            }
            if(item.reviewNeeded)C14Small("Eignung oder Lagerangaben prüfen",Color(0xFF875018))
            if(item.fastEmpty)C14Small("Fast leer",Color(0xFF875018))
        }
        Icon(Icons.Outlined.ChevronRight,null,tint=C12Forest)
    }
}
@Composable
private fun EGStockFilter(values:List<String>,selected:String,choose:(String)->Unit){
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
        values.forEach{v->FilterChip(selected==v,{choose(v)},{Text(v)},shape=RoundedCornerShape(20.dp),
            colors=FilterChipDefaults.filterChipColors(containerColor=C12Cream.copy(alpha=.65f),
                selectedContainerColor=C12Sage,selectedLabelColor=C12Ink),border=null)}
    }
}

@Composable
internal fun EGStockScreen(model:LocalDataViewModel,session:EGStockSession,onRecipe:(String)->Unit,onShopping:()->Unit) {
    val data by model.state.collectAsStateWithLifecycle()
    val save by model.saveState.collectAsStateWithLifecycle()
    val capacity by model.storageCapacity.collectAsStateWithLifecycle()
    val today=AppCalendar.today()
    val stockItems=remember(data,today){egStockItems(data,today)}
    var search by remember{mutableStateOf("")}
    var catalogQuery by remember{mutableStateOf("")}
    var filter by remember{mutableStateOf("Alle")}
    var location by remember{mutableStateOf<String?>(null)}
    var product by remember{mutableStateOf<String?>(null)}
    var batch by remember{mutableStateOf<String?>(null)}
    var version by remember{mutableStateOf<ProductVersionEntity?>(null)}
    var draft by remember{mutableStateOf<ExternalProductDraft?>(null)}
    var barcode by remember{mutableStateOf("")}
    var sheet by remember{mutableStateOf<String?>(null)}
    var sheetTrail by remember{mutableStateOf<List<String>>(emptyList())}
    var returnTo by remember{mutableStateOf<String?>(null)}
    var event by remember{mutableStateOf<String?>(null)}
    var historyBatch by remember{mutableStateOf<String?>(null)}
    var cursor by remember{mutableStateOf<StockHistoryCursor?>(null)}
    var historyFilter by remember{mutableStateOf("Alle")}
    var notice by remember{mutableStateOf<String?>(null)}
    fun finish(){if(!model.saveState.value.busy){sheet=null;sheetTrail=emptyList();model.newOperation()}}
    fun dismiss(){if(!model.saveState.value.busy){sheet=sheetTrail.lastOrNull();sheetTrail=sheetTrail.dropLast(1);model.newOperation()}}
    fun show(name:String){if(!model.saveState.value.busy){
        sheet?.takeIf{it!=name}?.let{sheetTrail=sheetTrail+it}
        model.newOperation();sheet=name
    }}
    fun returnToSheet(name:String){if(!model.saveState.value.busy){
        val index=sheetTrail.indexOfLast{it==name}
        sheetTrail=if(index>=0)sheetTrail.take(index) else emptyList()
        model.newOperation();sheet=name
    }}
    fun receive(v:ProductVersionEntity?=null,d:ExternalProductDraft?=null,code:String=""){
        version=v;draft=d;barcode=code;show("receive")
    }
    fun details(item:EGStockItem){product=item.productId;version=item.version;show("product")}
    val currentItem=stockItems.firstOrNull{it.productId==product}
    val currentLocation=data.locations.firstOrNull{it.id==location}
    val currentBatch=data.batches.firstOrNull{it.batch.id==batch}
    fun startAction(action:String) {
        returnTo=action; val rows=currentItem?.entries.orEmpty()
        if(rows.size==1){batch=rows.single().row.batch.id;show(action)}
        else show("chooseBatch")
    }
    LaunchedEffect(session.request,data.loading){
        if(data.loading)return@LaunchedEffect
        val req=session.request ?: return@LaunchedEffect
        val arg=session.argument
        session.request=null;session.argument=null
        finish()
        when(req){
            "scan"->{session.tab="Vorrat";show("scan")}
            "catalog"->{session.tab="Vorrat";catalogQuery=data.versions.firstOrNull{it.id==arg}?.productId ?: arg.orEmpty();show("catalog")}
            "history"->{session.tab="Verlauf";historyBatch=arg;cursor=null}
            "locations"->{session.tab="Lagerorte";location=arg;if(arg!=null)show("location")}
            "batch"->{session.tab="Vorrat";batch=arg;product=data.versions.firstOrNull{v->v.id==data.batches.firstOrNull{it.batch.id==arg}?.batch?.versionId}?.productId;show("reviewBatch")}
            "aliases"->{session.tab="Vorrat";show("aliases")}
        }
    }
    val query=StockHistoryQuery(batchId=historyBatch,before=cursor)
    val history by model.stockHistory.collectAsStateWithLifecycle()
    LaunchedEffect(session.tab,query){if(session.tab=="Verlauf")model.showStockHistory(query)}
    val visible=stockItems.filter{it.name.contains(search,true)||it.locations.contains(search,true)||it.version?.brand?.contains(search,true)==true||it.version?.barcode?.contains(search,true)==true}
        .filter{when(filter){"Bald verbrauchen"->it.deadline?.let{d->d<=today.plusDays(3).toString()}==true;"Fast leer"->it.fastEmpty;else->true}}
    Box(Modifier.fillMaxSize().testTag("workspace_page_STOCK"),contentAlignment=Alignment.TopCenter){
        Column(Modifier.widthIn(max=640.dp).fillMaxSize().padding(horizontal=16.dp,vertical=6.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            C14Segments(listOf("Vorrat","Lagerorte","Verlauf"),session.tab){if(!save.busy){session.tab=it;search="";filter="Alle";historyBatch=null;cursor=null;notice=null}}
            notice?.let{message->
                C14Small(message,C12Forest)
                if(message=="Zur Einkaufsliste hinzugefügt.")C14Action("Einkaufsliste ansehen",icon=Icons.Outlined.ShoppingCart){notice=null;onShopping()}
            }
            data.error?.let{C14Small(it,Color(0xFF875018))}
            if(data.loading){LinearProgressIndicator(Modifier.fillMaxWidth());return@Column}
            if(data.error!=null)return@Column
            when(session.tab){
                "Vorrat"->{
                    EGStockSearch(search,{search=it})
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Button({location=null;show("add")},Modifier.weight(1f).heightIn(min=46.dp),
                            shape=RoundedCornerShape(16.dp),colors=ButtonDefaults.buttonColors(containerColor=C12Forest)){
                            Icon(Icons.Outlined.Add,null);Spacer(Modifier.width(6.dp));Text("Hinzufügen")
                        }
                        OutlinedButton({location=null;show("scan")},Modifier.weight(1f).heightIn(min=46.dp),shape=RoundedCornerShape(16.dp)){
                            Icon(Icons.Outlined.QrCodeScanner,null);Spacer(Modifier.width(6.dp));Text("Scannen")
                        }
                    }
                    EGStockFilter(listOf("Alle","Bald verbrauchen","Fast leer"),filter){filter=it}
                    C14Heading((if(filter=="Alle")"Dein Vorrat" else filter)+" · "+visible.size)
                    if(filter=="Fast leer")C14Small("Bis 100 g/ml oder 1 Portion")
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=10.dp)){
                        if(visible.isEmpty())item{
                            C14Tile{
                                EGStockGlyph()
                                C14Heading(if(stockItems.isEmpty())"Dein Vorrat ist leer" else "Keine passenden Lebensmittel")
                                C14Small(if(stockItems.isEmpty())"Scanne ein Produkt oder füge es direkt hinzu. Deinen ersten Lagerort kannst du dabei anlegen." else "Ändere die Suche oder den Filter.")
                                if(stockItems.isEmpty())C12PrimaryButton("Erstes Lebensmittel hinzufügen",{location=null;show("add")})
                                else C14Action("Alle Lebensmittel anzeigen"){filter="Alle";search=""}
                            }
                        }
                        items(visible,key={it.productId+it.unit.name}){item->EGStockRow(item,today){details(item)}}
                    }
                }
                "Lagerorte"->{
                    C12PrimaryButton("+ Lagerort hinzufügen",{location=null;show("newLocation")})
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        if(data.locations.isEmpty())item{C14Tile{C14Heading("Noch keine Lagerorte");C14Small("Lege beispielsweise einen Kühlschrank oder Vorratsschrank an.")}}
                        items(data.locations,key={it.id}){loc->
                            val n=stockItems.count{it.entries.any{e->e.row.batch.locationId==loc.id}}
                            C14Action(loc.name,"$n Lebensmittel"+if(!loc.confirmed)" · Nicht vorhanden" else "",egLocationIcon(loc.name)){location=loc.id;show("location")}
                        }
                    }
                }
                else->{
                    EGStockFilter(listOf("Alle","Eingelagert","Verbraucht","Umgelagert","Korrigiert","Entsorgt","Zubereitet"),historyFilter){historyFilter=it}
                    if(historyBatch!=null)C14Action("Alle Lebensmittel im Verlauf anzeigen"){historyBatch=null;cursor=null}
                    val page=history.report?.takeIf{it.query==query}
                    if(history.loading||history.query!=query)LinearProgressIndicator(Modifier.fillMaxWidth())
                    history.error?.let{C14Small(it);C14Action("Erneut laden"){model.showStockHistory(query)}}
                    val events=page?.entries.orEmpty().filter{
                        historyFilter=="Alle"||egEvent(it.operation.kind)==historyFilter||(historyFilter=="Korrigiert"&&it.operation.kind in listOf("STOCK_COUNT","REVERSAL"))
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)){
                        if(page!=null&&events.isEmpty())item{C14Tile{C14Heading("Keine Vorgänge");C14Small("Hier erscheinen deine tatsächlichen Bestandsänderungen.")}}
                        items(events,key={it.operation.id}){entry->
                            val names=entry.movements.map{it.productName}.distinct().joinToString(", ").ifBlank{entry.consumption?.meal ?: "Verzehr ohne Lagerbezug"}
                            C14Action(egEvent(entry.operation.kind)+" · "+names,egTime(entry.operation.recordedAt)+if(entry.reversal!=null)" · Rückgängig" else "",egEventIcon(entry.operation.kind)){
                                event=entry.operation.id;show("event")
                            }
                        }
                        if(cursor!=null)item{C14Action("Neueste Vorgänge"){cursor=null}}
                        page?.older?.let{older->item{C14Action("Ältere Vorgänge"){cursor=older}}}
                    }
                }
            }
        }
    }
    BackHandler(enabled=sheet!=null&&!save.busy){dismiss()}
    key(sheet,batch,product,location,version?.id,event){ when(sheet){
        "add"->C14Sheet("Lebensmittel hinzufügen",::dismiss){
            C14Action("Barcode scannen","Produkt mit der Kamera finden",Icons.Outlined.QrCodeScanner){show("scan")}
            C14Action("Gespeichertes Produkt","Aus deinen Produkten auswählen",Icons.Outlined.Inventory2){catalogQuery="";show("catalog")}
            C14Action("Manuell hinzufügen","Name und Menge eingeben",Icons.Outlined.Edit){receive()}
        }
        "scan"->EGStockScanner(model,data,location,::dismiss,{notice="Lebensmittel eingelagert.";if("location" in sheetTrail)returnToSheet("location") else finish()},{show("aliases")})
        "catalog"->EGStockCatalog(data,catalogQuery,::dismiss,{receive(it)},{v->product=v.productId;version=v;show("product")},{receive()})
        "receive"->EGStockReceiveSheet(model,data,version,draft,barcode,location,::dismiss){notice="Lebensmittel eingelagert.";if("location" in sheetTrail)returnToSheet("location") else finish()}
        "newLocation"->EGStockNewLocationSheet(model,data,::dismiss){id->location=id;notice="Lagerort hinzugefügt.";finish()}
        "location"->currentLocation?.let{loc->
            EGStockLocationSheet(loc,egStockItems(data,today,loc.id),capacity.snapshot,today,::dismiss,
                {location=loc.id;show("add")},{details(it)},{show("capacity")},{show("editLocation")})
        }
        "capacity"->currentLocation?.let{EGStockCapacitySheet(model,it,capacity.snapshot,::dismiss){notice="Kapazität gespeichert.";returnToSheet("location")}}
        "editLocation"->currentLocation?.let{EGStockLocationEditSheet(model,it,capacity.snapshot,::dismiss){notice="Lagerort gespeichert.";returnToSheet("location")}}
        "product"->{
            val v=currentItem?.version ?: version?.let{old->data.catalog.firstOrNull{it.version.productId==old.productId}?.version ?: old}
            EGStockProductSheet(currentItem,v,today,::dismiss,{receive(v)}, {startAction("consume")},
                {startAction("transfer")},{show("more")},{show("shopping")},
                {if(v!=null){finish();onRecipe(v.id)}})
        }
        "more"->C14Sheet("Weitere Aktionen",::dismiss){
            C14Action("Bestand korrigieren","Tatsächlich vorhandene Menge",Icons.Outlined.Edit,enabled=currentItem!=null){startAction("correct")}
            C14Action("Entsorgen","Menge aus dem Vorrat entfernen",Icons.Outlined.DeleteOutline,enabled=currentItem!=null){startAction("waste")}
            C14Action("Haltbarkeit & Zustand","Datum und Eignung prüfen",Icons.Outlined.Event,enabled=currentItem!=null){startAction("reviewBatch")}
            C14Action("Produktdaten bearbeiten",icon=Icons.Outlined.Edit,enabled=version!=null){show("editProduct")}
            C14Action("Verlauf ansehen",icon=Icons.Outlined.History,enabled=currentItem!=null){startAction("batchHistory")}
        }
        "chooseBatch"->C14Sheet("Welche Menge?",::dismiss){
            C14Small("Wähle die vorhandene Packung bzw. Menge am passenden Lagerort.")
            currentItem?.entries.orEmpty().forEach{e->C14Action(e.row.locationName,Amounts.format(e.row.stockAmount)+" "+e.row.unit.label+" · "+(egDeadline(e.deadline,today) ?: "Datum offen")){
                batch=e.row.batch.id;show(returnTo ?: "product")
            }}
        }
        "consume","transfer","correct","waste"->currentBatch?.let{row->
            EGStockAmountSheet(model,data,row,requireNotNull(sheet),::dismiss,{show("reviewBatch")}){
                notice=when(sheet){"consume"->"Verbrauch gespeichert.";"transfer"->"Lebensmittel umgelagert.";"correct"->"Bestand korrigiert.";else->"Entsorgung gespeichert."}
                returnToSheet("product")
            }
        }
        "batchHistory"->LaunchedEffect(batch){historyBatch=batch;historyFilter="Alle";cursor=null;session.tab="Verlauf";finish()}
        "reviewBatch"->batch?.let{EGStockBatchReviewSheet(model,it,::dismiss){notice="Angaben gespeichert.";if("product" in sheetTrail)returnToSheet("product") else finish()}}
        "editProduct"->version?.let{EGStockEditProductSheet(model,it,::dismiss){notice="Produktdaten gespeichert.";finish()}}
        "shopping"->(currentItem?.version ?: version)?.let{v->EGStockShoppingSheet(model,v,::dismiss,{notice="Zur Einkaufsliste hinzugefügt.";finish()},{finish();onShopping()})}
        "event"->event?.let{EGStockEventSheet(model,data,it,::dismiss){show("undo")}}
        "undo"->event?.let{EGStockUndoSheet(model,it,::dismiss){notice="Vorgang rückgängig gemacht.";finish()}}
        "aliases"->EGStockAliasesSheet(model,data,::dismiss)
        else->Unit
    } }
}
