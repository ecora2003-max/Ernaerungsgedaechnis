package de.ernaehrung.demo.ui.c14

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun C14Dates(scope:ShoppingScope,today:LocalDate,close:()->Unit,save:(LocalDate,LocalDate,LocalDate)->Unit) {
    val start=maxOf(today,LocalDate.parse(scope.startsOn))
    var end by remember{mutableStateOf(LocalDate.parse(scope.endsOn).coerceIn(start,start.plusDays(55)))}
    var purchase by remember{mutableStateOf(maxOf(today,LocalDate.parse(scope.purchaseOn)))}
    var calendar by remember{mutableStateOf<String?>(null)}
    C14Sheet("Einkaufszeitraum",close){
        C14Small("Welche geplanten Mahlzeiten sollen beim Einkauf berücksichtigt werden?")
        C14Segments(listOf("Heute","7 Tage","14 Tage"),when(end){
            start->"Heute";start.plusDays(6)->"7 Tage";start.plusDays(13)->"14 Tage";else->""
        }) {end=when(it){"Heute"->start;"7 Tage"->start.plusDays(6);else->start.plusDays(13)}}
        C14Action("Bedarf bis ${c14Date(end.toString())}",icon=Icons.Outlined.CalendarToday){calendar="end"}
        C14Small("Standard: Einkauf heute. Nur bei Bedarf einen anderen Einkaufstag wählen.")
        C14Action(if(purchase==today)"Einkauf heute" else "Einkauf am ${c14Date(purchase.toString())}",icon=Icons.Outlined.CalendarToday){calendar="purchase"}
        if(purchase!=today)TextButton({purchase=today}){Text("Heute einkaufen")}
        if(purchase>end)C14Small("Der Einkauf liegt nach dem Bedarfszeitraum; Preise werden nicht auf frühere Bedarfe angerechnet.")
        EGSheetFooter { C12PrimaryButton("Übernehmen",{save(start,end,purchase)}) }
    }
    when(calendar){
        "end"->C09DateDialog(end,{calendar=null},{end=it;calendar=null},title="Bedarf bis",minDate=start,maxDate=start.plusDays(55))
        "purchase"->C09DateDialog(purchase,{calendar=null},{purchase=it;calendar=null},title="Einkaufstag",minDate=today,maxDate=maxOf(today.plusDays(55),purchase))
    }
}
@Composable
internal fun C14AddDialog(request:C14Add,data:LocalDataState,close:()->Unit,enabled:Boolean,
    save:(String?,String,BaseUnit,Long)->Unit) {
    val products=data.catalog.map{it.version}.filter{it.source!=Source.DEMO}
    var id by remember(request){mutableStateOf(request.version)}
    val product=products.firstOrNull{it.id==id}
    var name by remember(request){mutableStateOf(product?.name ?: request.name)}
    var unit by remember(request){mutableStateOf(product?.baseUnit ?: request.unit)}
    var amount by remember(request){mutableStateOf((request.amount ?: product?.packageAmount)?.let(Amounts::format).orEmpty())}
    var packageMode by remember(request){mutableStateOf(false)}
    var packageCount by remember(request){mutableStateOf("")}
    var manualPackageSize by remember(request){mutableStateOf("")}
    val baseUnit=product?.baseUnit ?: unit
    val knownPackageSize=product?.packageAmount?.takeIf{it in 1..Amounts.MAX}
    val packageSize=knownPackageSize ?: runCatching{Amounts.parse(manualPackageSize)}.getOrNull()
    val directAmount=runCatching{Amounts.parse(amount)}.getOrNull()
    val count=packageCount.trim().takeIf{it.matches(Regex("[0-9]+"))}?.toLongOrNull()?.takeIf{it>0}
    val packageAmount=if(count!=null && packageSize!=null)
        runCatching{Amounts.positive(Math.multiplyExact(count,packageSize))}.getOrNull() else null
    val number=if(packageMode) packageAmount else directAmount
    val matches=products.filter{ name.isBlank() || it.name.contains(name.trim(),true) || it.brand?.contains(name.trim(),true)==true }.take(8)
    C14Sheet(if(request.restock)"Vorrat ergänzen" else "Artikel hinzufügen",close){
        C14Field("Artikel suchen oder eingeben",name,{
            if(it!=name){
                if(id!=null) manualPackageSize=""
                id=null;name=it
            }
        })
        if(product==null && matches.isNotEmpty()){
            C14Small("Passende Artikel")
            matches.forEach{p->C14Action(p.name,p.brand ?: p.baseUnit.label,Icons.Outlined.Add){
                id=p.id;name=p.name;unit=p.baseUnit;manualPackageSize=""
                if(amount.isBlank()) amount=p.packageAmount?.let(Amounts::format).orEmpty()
            }}
        }
        if(product!=null) C14Badge("Aus deinem Katalog: ${product.name}",true)
        else if(name.isNotBlank()) C14Small("Ohne Auswahl wird der Name als eigener Einkaufswunsch gespeichert.")
        val units=if(product==null) BaseUnit.entries.map{it.label} else listOf(baseUnit.label)
        C14Segments(units+"Packungen",if(packageMode)"Packungen" else baseUnit.label){label->
            if(label=="Packungen"){
                if(!packageMode && directAmount!=null && packageSize!=null)
                    packageCount=if(directAmount%packageSize==0L) (directAmount/packageSize).toString() else ""
                packageMode=true
            } else {
                val selectedUnit=BaseUnit.entries.first{it.label==label}
                if(packageMode && selectedUnit==baseUnit && packageAmount!=null) amount=Amounts.format(packageAmount)
                if(selectedUnit!=baseUnit) manualPackageSize=""
                unit=selectedUnit;packageMode=false
            }
        }
        if(packageMode){
            C14Field("Anzahl Packungen",packageCount,{packageCount=it},wholeNumber=true)
            if(knownPackageSize!=null){
                C14Small("1 Packung = ${Amounts.format(knownPackageSize)} ${baseUnit.label} (Katalog)")
            } else {
                if(product==null){
                    C14Small("Einheit des Packungsinhalts")
                    C14Segments(BaseUnit.entries.map{it.label},baseUnit.label){label->
                        val selected=BaseUnit.entries.first{it.label==label}
                        if(selected!=unit){unit=selected;manualPackageSize=""}
                    }
                }
                C14Field("Inhalt je Packung (${baseUnit.label})",manualPackageSize,{manualPackageSize=it},true)
                C14Small("Packungsgröße angeben, damit die Einkaufsmenge und der Preisvergleich stimmen.")
            }
            if(packageAmount!=null) C14Small("Gesamtmenge: ${Amounts.format(packageAmount)} ${baseUnit.label}",C12Forest)
            else if(packageCount.isNotBlank() && count==null) C14Small("Bitte eine positive, ganze Anzahl eingeben.")
            else if(count!=null && packageSize!=null) C14Small("Die Gesamtmenge ist zu groß.")
        } else {
            C14Field("Gewünschte Menge (${baseUnit.label})",amount,{amount=it},true)
        }
        C14Small(if(request.restock)"Zusätzlich zum aktuellen Mahlzeitenplan." else "Bereits vorgemerkte Mengen werden berücksichtigt.")
        EGSheetFooter { C12PrimaryButton("Zur Einkaufsliste",{
            if(number!=null)save(product?.id,product?.name ?: name.trim(),baseUnit,number)
        },enabled=enabled && number!=null && name.trim().isNotBlank() && name.trim().length<=200 && (!request.restock || product!=null)) }
    }
}
@Composable
internal fun C14PriceDialog(row:C14Row,today:LocalDate,close:()->Unit,enabled:Boolean,save:(PriceInput)->Unit) {
    var merchant by remember{mutableStateOf("")}
    var amount by remember{mutableStateOf("")}
    var price by remember{mutableStateOf("")}
    var until by remember{mutableStateOf(today)}
    var calendar by remember{mutableStateOf(false)}
    var conditions by remember{mutableStateOf("")}
    var basis by remember{mutableStateOf(false)}
    val n=runCatching{Amounts.parse(amount)}.getOrNull()
    val cents=runCatching{Money.parse(price)}.getOrNull()
    C14Sheet("Packungspreis erfassen",close){
        C14Heading(row.name)
        C14Field("Markt / Händler",merchant,{merchant=it})
        C14Field("Nutzbare Menge pro Kaufpackung (${row.unit.label})",amount,{amount=it},true)
        C14Field("Zahlbetrag je Packung inkl. Pfand (EUR)",price,{price=it},true)
        C14Action("Gültig bis ${c14Date(until.toString())}",icon=Icons.Outlined.CalendarToday){calendar=true}
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(basis,{basis=it});Text("Packung, nutzbare Menge und Preis stimmen.")}
        C14Small("Gilt der Preis für alle ohne Zusatzbedingungen?")
        C14Segments(listOf("Für alle","Mit Bedingung"),conditions){conditions=it}
        C14Small(if(conditions=="Mit Bedingung")"Wird gespeichert, aber nicht automatisch für den Standardvergleich verwendet."
            else "App-Rabatte, Coupons und Mindestmengen sind keine allgemein verfügbaren Preise.")
        EGSheetFooter { C12PrimaryButton("Preis speichern",{
            val id=row.versionId
            if(id!=null && n!=null && cents!=null && basis && conditions.isNotBlank())save(
                PriceInput(id,merchant.trim(),today.toString(),n,cents,true,true,
                    "Nutzbare Menge je ganzer Kaufpackung in ${row.unit.label}",today.toString(),until.toString(),
                    true,"Packungspreis ausdrücklich geprüft",access=if(conditions=="Für alle")PriceAccess.UNCONDITIONAL else PriceAccess.CONDITIONAL)
            )
        },enabled=enabled && merchant.isNotBlank() && n!=null && cents!=null && basis && conditions.isNotBlank() && row.versionId!=null) }
    }
    if(calendar)C09DateDialog(until,{calendar=false},{until=it;calendar=false},title="Preis gültig bis",minDate=today)
}
@Composable
internal fun C14BudgetDialog(month:YearMonth,budget:BudgetEntity?,duplicates:List<BudgetEntity>,busy:Boolean,close:()->Unit,
    save:(BudgetInput,String?)->Unit) {
    var chosen by remember{mutableStateOf(budget?.id)}
    val previous=duplicates.firstOrNull{it.id==chosen}
    var amount by remember(chosen){mutableStateOf(previous?.amountCents?.let{Money.format(it).removeSuffix(" €")}.orEmpty())}
    val cents=runCatching{Money.parse(amount)}.getOrNull()
    C14Sheet("Monatsbudget",close){
        C14Small(month.format(DateTimeFormatter.ofPattern("MMMM yyyy",Locale.GERMAN)))
        if(duplicates.size>1) {
            C14Small("Es sind mehrere Budgets für diesen Zeitraum gespeichert. Wähle die zu ändernde Fassung.")
            C14Picker("Budget auswählen",duplicates.map{it.id to "${it.label ?: "Budget"} · ${it.amountCents?.let(Money::format) ?: "Betrag offen"}"},chosen){chosen=it}
        }
        C14Field("Budget in Euro",amount,{amount=it},true)
        C14Small("Das Budget ist ein Vergleichswert, keine Ausgabe.")
        EGSheetFooter { C12PrimaryButton("Budget speichern",{
            if(cents!=null)save(BudgetInput(previous?.label ?: "Monatsbudget",month.atDay(1).toString(),
                month.atEndOfMonth().toString(),cents,true,"Monatsbudget ausdrücklich festgelegt"),previous?.id)
        },enabled=!busy && cents!=null && (duplicates.size<=1 || chosen!=null)) }
    }
}

private class CheckoutDraft(val row:C14Row) {
    var amount by mutableStateOf(Amounts.format(row.amount))
    var linePrice by mutableStateOf("")
    var location by mutableStateOf<String?>(null)
    var binding by mutableStateOf(row.versionId)
    var released by mutableStateOf(false)
    var selected by mutableStateOf(true)
}
@Composable
internal fun C14CheckoutDialog(rows:List<C14Row>,data:LocalDataState,today:LocalDate,busy:Boolean,close:()->Unit,model:LocalDataViewModel,
    submit:(String,String,Long?,List<C14CheckoutLine>)->Unit) {
    val drafts=remember(rows){rows.map{CheckoutDraft(it)}}
    val locations=data.locations.filter{it.confirmed}
    val catalog=data.catalog.map{it.version}.filter{it.source!=Source.DEMO}
    var merchant by remember{mutableStateOf("")}
    var total by remember{mutableStateOf("")}
    var day by remember{mutableStateOf(today)}
    var dateOpen by remember{mutableStateOf(false)}
    var commonLocation by remember{mutableStateOf<String?>(null)}
    var confirmed by remember{mutableStateOf(false)}
    val cents=runCatching{Money.parse(total)}.getOrNull()
    val active=drafts.filter{it.selected}
    val valid=active.isNotEmpty() && merchant.isNotBlank() && (total.isBlank() || cents!=null) &&
        active.all{d->
            runCatching{Amounts.parse(d.amount)}.isSuccess && d.location in locations.map{it.id} &&
                (d.linePrice.isBlank() || runCatching{Money.parse(d.linePrice)}.isSuccess) &&
                (d.row.versionId!=null || d.binding=="new" || catalog.any{it.id==d.binding && it.baseUnit==d.row.unit})
        }
    C14Sheet("Einkauf abschließen",close){
        C14Small("Erfasse nur tatsächlich bezahlte und eingelagerte Artikel. Prüfe die nutzbare Menge pro Artikel; nichts wird aus dem Abhaken abgeleitet.")
        C14Field("Markt / Händler",merchant,{merchant=it})
        C14Action("Kaufdatum: ${c14Date(day.toString())}",icon=Icons.Outlined.CalendarToday){dateOpen=true}
        C14Field("Bezahlter Gesamtbetrag (EUR, optional)",total,{total=it},true)
        EGLocationPicker(model,data,commonLocation){id->
            commonLocation=id;drafts.forEach{it.location=id}
        }
        C14Heading("Gekaufte Artikel")
        drafts.forEach{d->key(d.row.key){
            C14Tile{
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(d.selected,{d.selected=it})
                    Text(d.row.name,Modifier.weight(1f),fontWeight=FontWeight.Bold,color=C12Ink)
                }
                if(d.selected) {
                    C14Field("Tatsächlich nutzbare Menge (${d.row.unit.label})",d.amount,{d.amount=it},true)
                    if(d.row.versionId==null){
                        C14Picker("Artikel zuordnen oder neu anlegen",listOf("new" to "Neuer Artikel: ${d.row.name}")+
                            catalog.filter{it.baseUnit==d.row.unit}.sortedBy{it.name}.map{it.id to it.name},d.binding){d.binding=it}
                    }
                    C14Picker("Lagerort wählen",locations.map{it.id to it.name},d.location){d.location=it}
                    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(d.released,{d.released=it});Text("Zustand und Eignung geprüft",fontSize=14.sp)}
                    C14Field("Bezahlter Positionspreis (optional)",d.linePrice,{d.linePrice=it},true)
                }
            }
        }}
        C14Small("Nicht ausgewählte Artikel bleiben auf der abgehakten Liste. Ungeprüfte Ware bleibt bis zur Lagerprüfung ungeprüft.")
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Zahlung und tatsächliche nutzbare Mengen sowie Lagerorte bestätigen.")}
        EGSheetFooter { C12PrimaryButton(if(busy)"Wird gespeichert …" else "Bezahlen & einlagern bestätigen",{
            if(valid && confirmed)submit(merchant.trim(),day.toString(),cents,active.map{d->
                C14CheckoutLine(d.row.entries,Amounts.parse(d.amount),d.binding?.takeUnless{it=="new"},d.location,d.released,
                    d.linePrice.takeIf{it.isNotBlank()}?.let(Money::parse))
            })
        },enabled=valid && confirmed && !busy) }
    }
    if(dateOpen)C09DateDialog(day,{dateOpen=false},{day=it;dateOpen=false},title="Tatsächliches Kaufdatum",maxDate=today)
}
@Composable
internal fun C14ReceiptSheet(purchase:PurchaseView,data:LocalDataState,close:()->Unit,busy:Boolean,correct:()->Unit,reverse:(PurchaseLineView)->Unit,
    book:(PurchaseLineView)->Unit,reconcile:()->Unit) {
    val receipt=purchase.receipt
    C14Sheet("Einkauf & Beleg",close){
        C14Tile(tint=C12Sage){
            C14Heading(receipt.merchant ?: "Händler unbekannt")
            Text(receipt.totalCents?.let(Money::format) ?: "Betrag offen",fontSize=25.sp,fontWeight=FontWeight.Bold,color=C12Ink)
            C14Small(c14Date(receipt.purchasedOn))
            C14Badge(if(purchase.cancellation!=null)"Storniert" else "Zahlung bestätigt",purchase.cancellation==null)
        }
        C14Heading("Artikel")
        purchase.lines.forEach{line->
            val row=line.line
            val stored=(line.booking!=null || row.stockOperationId!=null) && line.reversedBy==null
            C14Tile {
                Text(row.interpretedName ?: row.originalText ?: data.versions.firstOrNull{it.id==row.versionId}?.name ?: "Artikel",
                    fontWeight=FontWeight.SemiBold)
                C14Small(listOfNotNull(row.amount?.let{Amounts.format(it)+" "+(row.unit?.label ?: "")},row.totalCents?.let(Money::format)).joinToString(" · ").ifBlank{"Menge und Preis offen"})
                C14Badge(if(stored)"Eingelagert" else if(line.reversedBy!=null)"Lagerzugang storniert" else "Noch nicht eingelagert",stored)
                if(!stored && line.reversedBy==null && purchase.cancellation==null && receipt.purchasedOn!=null)
                    C12PrimaryButton("Einlagern",{book(line)},enabled=!busy)
                if(stored && purchase.cancellation==null)
                    C14Action("Lagerzugang korrigieren",icon=Icons.Outlined.Undo,enabled=!busy){reverse(line)}
            }
        }
        if(purchase.cancellation==null && purchase.lines.any{(it.booking!=null || it.line.stockOperationId!=null) && it.reversedBy==null})
            C14Action("Mit Einkaufsliste abgleichen",icon=Icons.Outlined.CheckCircle,enabled=!busy,onClick=reconcile)
        if(purchase.cancellation==null)C14Action("Fehlerhaften Beleg stornieren",icon=Icons.Outlined.Edit,enabled=!busy,onClick=correct)
    }
}
@Composable
internal fun C14BookDialog(purchase:PurchaseView,line:PurchaseLineView,data:LocalDataState,busy:Boolean,close:()->Unit,model:LocalDataViewModel,
    submit:(PurchaseStockInput,ProductInput?)->Unit) {
    val catalog=data.catalog.map{it.version}.filter{it.source!=Source.DEMO}
    val initial=data.versions.firstOrNull{it.id==line.line.versionId && it.source!=Source.DEMO}
    val locations=data.locations.filter{it.confirmed}
    var id by remember{mutableStateOf(initial?.id)}
    val product=data.versions.firstOrNull{it.id==id}
    var newName by remember{mutableStateOf(line.line.interpretedName ?: line.line.originalText.orEmpty())}
    var newUnit by remember{mutableStateOf(line.line.unit ?: BaseUnit.GRAM)}
    val unit=product?.baseUnit ?: newUnit
    var amount by remember{mutableStateOf(line.line.amount?.let(Amounts::format).orEmpty())}
    var location by remember{mutableStateOf<String?>(null)}
    var release by remember{mutableStateOf(false)}
    var confirmed by remember{mutableStateOf(false)}
    val n=runCatching{Amounts.parse(amount)}.getOrNull()
    C14Sheet("Artikel einlagern",close){
        C14Heading(line.line.interpretedName ?: line.line.originalText ?: "Belegposition")
        C14Picker("Passenden Artikel wählen",listOf("new" to "Neuen Artikel anlegen")+(listOfNotNull(initial)+catalog).distinctBy{it.id}.map{it.id to it.name},id){id=it;amount=""}
        if(id=="new"){
            C14Field("Artikelname",newName,{newName=it})
            C14Segments(BaseUnit.entries.map{it.label},newUnit.label){label->newUnit=BaseUnit.entries.first{it.label==label};amount=""}
        }
        C14Field("Tatsächlich nutzbare Menge (${unit.label})",amount,{amount=it},true)
        EGLocationPicker(model,data,location){location=it}
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(release,{release=it});Text("Zustand und Eignung geprüft")}
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Nutzbare Menge und Artikelzuordnung bestätigen.")}
        val selectedId=product?.id ?: "new".takeIf { id=="new" && newName.isNotBlank() && newName.length<=200 }
        EGSheetFooter { C12PrimaryButton("Einlagern",{
            if(selectedId!=null && n!=null && location!=null && confirmed && purchase.receipt.purchasedOn!=null)
                submit(PurchaseStockInput(line.line.id,BatchInput(selectedId,requireNotNull(location),n,
                    acquiredOn=purchase.receipt.purchasedOn,
                    release=if(release)ReleaseStatus.RELEASED else ReleaseStatus.UNCHECKED,
                    safetyNote=if(release)"Nutzer hat Zustand und Eignung geprüft" else null),
                    true,"Nutzbare Menge in ${unit.label} geprüft","Lagerzugang ausdrücklich bestätigt"),
                    if(selectedId=="new")ProductInput(newName.trim(),unit=newUnit,quality=Quality.UNKNOWN,
                        sourceDetail="Manuell bestätigte Belegposition; Nährwerte offen")else null)
        },enabled=!busy && selectedId!=null && n!=null && location!=null && confirmed && purchase.receipt.purchasedOn!=null) }
    }
}

@Composable
internal fun C14OfferDetail(card:C14LiveCard,model:LiveOffersViewModel,state:LiveOffersUiState,
    close:()->Unit,compare:()->Unit,enabled:Boolean,add:()->Unit){
    val offer=card.offer
    val context=androidx.compose.ui.platform.LocalContext.current
    var review by remember{mutableStateOf(false)}
    C14Sheet(if(offer.kind==LiveOfferKind.PROMOTION)"Angebot" else "Produktpreis",close){
        C14Heading(offer.title)
        C14Small(offer.retailer.title+" · "+(offer.storeEvidence?.marketName ?: offer.storeId ?: "Filiale ungeklärt"))
        Text(offer.merchandiseCents?.let(Money::format) ?: offer.priceDetails?.appCents?.let{Money.format(it)+" · App-Preis"} ?: "Preis offen",
            fontSize=27.sp,fontWeight=FontWeight.Bold,color=C12Forest)
        if(offer.merchandiseCents!=null) offer.priceDetails?.appCents?.let{C14Small("App-Preis: "+Money.format(it)+" · Bedingungen beachten")}
        offer.packageDescription?.let{C14Small(it)}
        (offer.unitPriceText()?.replace('.',',') ?: offer.priceDetails?.unitPriceDisplay?.let{it+" (Händlerangabe)"})?.let{C14Small(it)}
        if(offer.depositCents!=null && offer.depositCents>0)C14Small("+ ${Money.format(offer.depositCents)} Pfand")
        if(offer.validFrom!=null && offer.validUntil!=null)
            C14Small("Gültig: ${c14Date(offer.validFrom?.toString())} – ${c14Date(offer.validUntil?.toString())}")
        else C14Small("Beobachteter Preis · Gültigkeitszeitraum nicht veröffentlicht")
        if(!offer.conditionsConfirmed || !offer.conditions.isNullOrBlank())C14Badge(offer.conditions ?: "Preisbedingungen offen")
        if(!offer.applicable(card.scope))C14Badge("Geltungsbereich oder Gültigkeit ungeklärt")
        C14Small("Stand: ${offer.fetchedAt.atZone(java.time.ZoneId.of("Europe/Berlin")).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))}")
        C14Action("Originalpreis öffnen",icon=Icons.Outlined.OpenInNew){
            runCatching{context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(offer.productPageUrl ?: offer.sourceUrl)))}
        }
        if(card.versionId==null){
            C14Action("Artikelzuordnung prüfen","Für automatische Mengen- und Preisvergleiche nötig",Icons.Outlined.CheckCircle){
                review=true;model.loadArticleCatalog()
            }
            if(review)EGOfferArticleReview(model,offer,card.scope,state.articleCatalog,
                enabled=!state.busy,onClose={review=false})
        }else C14Badge("Genauer Katalogartikel zugeordnet",true)
        if(!review) {
            C14Action("Weitere Preise für diesen Artikel",icon=Icons.Outlined.CompareArrows,onClick=compare)
            EGSheetFooter { C12PrimaryButton("Zur Einkaufsliste",add,enabled=enabled) }
        }
    }
}

private class ManualLine {
    var name by mutableStateOf("")
    var version by mutableStateOf<String?>(null)
    var unit by mutableStateOf(BaseUnit.GRAM)
    var amount by mutableStateOf("")
    var price by mutableStateOf("")
}
@Composable
internal fun C14ManualPurchaseDialog(data:LocalDataState,today:LocalDate,busy:Boolean,close:()->Unit,submit:(PurchaseInput)->Unit){
    val catalog=data.catalog.map{it.version}.filter{it.source!=Source.DEMO}
    var merchant by remember{mutableStateOf("")}
    var day by remember{mutableStateOf(today)}
    var calendar by remember{mutableStateOf(false)}
    var total by remember{mutableStateOf("")}
    val lines=remember{mutableStateListOf<ManualLine>()}
    var confirmed by remember{mutableStateOf(false)}
    val cents=runCatching{Money.parse(total)}.getOrNull()
    val valid=merchant.isNotBlank() && (total.isBlank() || cents!=null) && lines.all{line->
        line.name.isNotBlank() && (line.amount.isBlank() || runCatching{Amounts.parse(line.amount)}.isSuccess) &&
            (line.price.isBlank() || runCatching{Money.parse(line.price)}.isSuccess) &&
            (line.version==null || catalog.any{it.id==line.version && it.baseUnit==line.unit})
    }
    C14Sheet("Bezahlten Einkauf erfassen",close){
        C14Field("Händler",merchant,{merchant=it})
        C14Action("Kaufdatum: ${c14Date(day.toString())}",icon=Icons.Outlined.CalendarToday){calendar=true}
        C14Field("Bezahlter Gesamtbetrag (EUR, optional)",total,{total=it},true)
        C14Small("Optional: Einzelartikel für spätere Einlagerung und Preisverlauf.")
        lines.forEach{line->key(line){
            C14Tile {
                Row(verticalAlignment=Alignment.CenterVertically){C14Heading("Artikel");Spacer(Modifier.weight(1f));IconButton({lines.remove(line)}){Icon(Icons.Outlined.Delete,"Entfernen")}}
                C14Field("Artikelname",line.name,{line.name=it;line.version=null})
                val matches=catalog.filter{line.name.isNotBlank() && it.name.contains(line.name,true)}.take(5)
                if(line.version==null)matches.forEach{v->C14Action(v.name,v.brand ?: v.baseUnit.label){line.version=v.id;line.name=v.name;line.unit=v.baseUnit}}
                if(line.version==null)C14Segments(BaseUnit.entries.map{it.label},line.unit.label){label->line.unit=BaseUnit.entries.first{it.label==label}}
                C14Field("Menge (${line.unit.label}, optional)",line.amount,{line.amount=it},true)
                C14Field("Positionspreis (EUR, optional)",line.price,{line.price=it},true)
            }
        }}
        C14Action("Artikel hinzufügen",icon=Icons.Outlined.Add,enabled=lines.size<200){lines.add(ManualLine())}
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Einkauf tatsächlich bezahlt.")}
        EGSheetFooter { C12PrimaryButton(if(busy)"Speichert …" else "Einkauf speichern",{
            if(valid && confirmed)submit(PurchaseInput(merchant.trim(),day.toString(),cents,lines.map{line->
                PurchaseLineInput(interpretedName=line.name.trim(),versionId=line.version,
                    amount=line.amount.takeIf{it.isNotBlank()}?.let(Amounts::parse),unit=line.unit,
                    totalCents=line.price.takeIf{it.isNotBlank()}?.let(Money::parse))
            },"Bezahlten Einkauf ausdrücklich erfasst"))
        },enabled=valid && confirmed && !busy) }
    }
    if(calendar)C09DateDialog(day,{calendar=false},{day=it;calendar=false},title="Kaufdatum",maxDate=today)
}
