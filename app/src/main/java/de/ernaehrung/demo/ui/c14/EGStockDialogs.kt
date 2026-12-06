package de.ernaehrung.demo.ui.c14

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.catch
import java.time.LocalDate

private val warningColor=Color(0xFF875018)
internal fun egOptional(text:String):String?=text.trim().takeIf{it.isNotEmpty()}
internal fun egAmount(value:String):Long?=runCatching{Amounts.parse(value)}.getOrNull()
private fun egCount(value:String):Long?=runCatching{Amounts.parseCount(value)}.getOrNull()
private fun egQuantity(amount:Long,unit:BaseUnit)=Amounts.format(amount)+" "+unit.label

/** Shared, operation-bound success and error handling. Writes live in the
 * ViewModel, not in the sheet coroutine. Existing validated transactions remain authoritative. */
internal class EGStockWriter(val key:String,val busy:Boolean,private val model:LocalDataViewModel){
    fun save(action:suspend FoodStore.()->String){if(!busy)model.save(key,action)}
}
@Composable
internal fun EGStockWriteSheet(title:String,model:LocalDataViewModel,close:()->Unit,
    done:(String)->Unit,leadingIcon:ImageVector?=null,content:@Composable ColumnScope.(EGStockWriter)->Unit){
    val key=rememberSaveable{c14Key()}
    val save by model.saveState.collectAsStateWithLifecycle()
    val onDone=rememberUpdatedState(done)
    LaunchedEffect(save.succeeded,save.operationId){
        val result=save.result
        if(result!=null&&model.consumeC10Success(key))onDone.value(result)
    }
    CompositionLocalProvider(LocalC14Busy provides save.busy,LocalC14Error provides
        save.message?.takeIf{save.operationId==key&&!save.succeeded}?.substringBefore("\nVorgang:")){
        C14Sheet(title,{if(!model.saveState.value.busy)close()},leadingIcon=leadingIcon){
            content(EGStockWriter(key,save.busy,model))
        }
    }
}

@Composable
internal fun EGStockCheck(label:String,checked:Boolean,enabled:Boolean=true,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled){change(!checked)},verticalAlignment=Alignment.CenterVertically){
        Checkbox(checked,change,enabled=enabled)
        Text(label,Modifier.weight(1f),color=C12Ink)
    }
}
@Composable
internal fun EGStockDate(label:String,day:String?,onChange:(String?)->Unit,optional:Boolean=true,max:LocalDate?=null){
    var open by remember{mutableStateOf(false)}
    Row(verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(1f)){C14Action(label,day?.let(::c14Date) ?: "Nicht angegeben",Icons.Outlined.CalendarToday){open=true}}
        if(optional&&day!=null)IconButton({onChange(null)}){Icon(Icons.Outlined.Close,"Datum entfernen")}
    }
    if(open)C09DateDialog(day?.let{LocalDate.parse(it)} ?: AppCalendar.today(),{open=false},{onChange(it.toString());open=false},title=label,maxDate=max)
}
@Composable
private fun EGStockSummary(name:String,secondary:String,icon:androidx.compose.ui.graphics.vector.ImageVector=Icons.Outlined.Inventory2){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        EGStockGlyph(icon)
        Column(Modifier.weight(1f)){C14Heading(name);C14Small(secondary)}
    }
}

@Composable
internal fun EGStockCatalog(data:LocalDataState,initialQuery:String,close:()->Unit,
    select:(ProductVersionEntity)->Unit,detail:(ProductVersionEntity)->Unit,manual:()->Unit){
    var query by remember{mutableStateOf(initialQuery)}
    val knownStock=remember(data){egStockItems(data,AppCalendar.today()).associateBy{it.productId}}
    val filtered=data.catalog.filter{row->row.version.source!=Source.DEMO&&listOfNotNull(row.version.name,row.version.brand,row.version.barcode,row.version.id,row.version.productId).any{it.contains(query,true)}}
    C14Sheet("Gespeicherte Produkte",close){
        EGStockSearch(query,{query=it},"Produkt suchen")
        if(filtered.isEmpty())C14Small("Keine passenden gespeicherten Produkte.")
        filtered.forEach{row->
            val v=row.version
            val stock=knownStock[v.productId]
            Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                EGStockGlyph()
                Column(Modifier.weight(1f).clickable{detail(v)}.padding(horizontal=8.dp,vertical=5.dp)){
                    Text(v.name,fontWeight=FontWeight.Bold,color=C12Ink)
                    C14Small(listOfNotNull(v.brand,stock?.amountText ?: "Nicht im Vorrat").joinToString(" · "))
                }
                IconButton({select(v)}){Icon(Icons.Outlined.AddCircle,"Einlagern",tint=C12Forest)}
            }
        }
        C14Action("Neues Produkt manuell erfassen",icon=Icons.Outlined.Add,onClick=manual)
    }
}

/** Full acquisition sheet; no need to create a catalogue product or storage
 * location on a separate route before adding stock. */
@Composable
internal fun EGStockReceiveSheet(model:LocalDataViewModel,data:LocalDataState,existing:ProductVersionEntity?,
    draft:ExternalProductDraft?,code:String,initialLocation:String?,close:()->Unit,scanned:Boolean=false,
    scanImage:Bitmap?=null,onCorrectMatch:(()->Unit)?=null,done:()->Unit){
    val today=AppCalendar.today()
    var name by rememberSaveable{mutableStateOf(existing?.name ?: draft?.name.orEmpty())}
    var brand by rememberSaveable{mutableStateOf(existing?.brand ?: draft?.brand.orEmpty())}
    var unit by rememberSaveable{mutableStateOf(existing?.baseUnit ?: draft?.suggestedUnit ?: BaseUnit.GRAM)}
    var amount by rememberSaveable{mutableStateOf((existing?.packageAmount ?: draft?.packageAmount)?.let(Amounts::format).orEmpty())}
    var location by rememberSaveable{mutableStateOf(initialLocation ?: data.locations.filter{it.confirmed}.singleOrNull()?.id)}
    var acquired by rememberSaveable{mutableStateOf<String?>(today.toString())}
    var mhd by rememberSaveable{mutableStateOf<String?>(null)}
    var useBy by rememberSaveable{mutableStateOf<String?>(null)}
    var usable by rememberSaveable{mutableStateOf(false)}
    var verified by rememberSaveable{mutableStateOf(false)}
    var details by rememberSaveable{mutableStateOf(scanned&&existing==null&&draft?.name.isNullOrBlank())}
    var dates by rememberSaveable{mutableStateOf(!scanned)}
    var barcode by rememberSaveable{mutableStateOf(code.ifBlank{draft?.barcode.orEmpty()})}
    var category by rememberSaveable{mutableStateOf("")}
    var ingredients by rememberSaveable{mutableStateOf(draft?.ingredients.orEmpty())}
    var allergens by rememberSaveable{mutableStateOf(draft?.allergens.orEmpty())}
    var pack by rememberSaveable{mutableStateOf(draft?.packageAmount?.let(Amounts::format).orEmpty())}
    var basis by rememberSaveable{mutableStateOf(if(unit==BaseUnit.PORTION)"1" else "100")}
    var nutrients by rememberSaveable{mutableStateOf(Nutrient.entries.map{draft?.takeIf{d->d.suggestedUnit!=null}?.nutrients?.get(it)?.toString()?.replace('.',',').orEmpty()})}
    val matching=data.catalog.filter{existing==null&&it.version.name.equals(name.trim(),true)&&it.version.baseUnit==unit}
    var duplicateConfirmed by rememberSaveable{mutableStateOf(false)}
    val selectedLocation=data.locations.firstOrNull{it.id==location&&it.confirmed}
    val n=egAmount(amount)
    val barcodeValid=barcode.isBlank()||runCatching{Gtin.parse(barcode).printed}.isSuccess
    EGStockWriteSheet(if(scanned)"Produkt erkannt" else if(existing!=null||draft!=null)"Lebensmittel einlagern" else "Manuell hinzufügen",model,close,{done()},leadingIcon=if(scanned)Icons.Filled.CheckCircle else null){
        if(scanned){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)){
                if(scanImage!=null){
                    Image(scanImage.asImageBitmap(),"Aufnahme des gescannten Produkts",
                        Modifier.size(88.dp).clip(RoundedCornerShape(14.dp)),contentScale=ContentScale.Crop)
                }else{
                    Box(Modifier.size(76.dp).c12Glass(C12Sage,RoundedCornerShape(14.dp),raised=false),
                        contentAlignment=Alignment.Center){ Icon(Icons.Outlined.Inventory2,null,tint=C12Forest,modifier=Modifier.size(34.dp)) }
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    C14Heading(name.ifBlank{"Produkt prüfen"})
                    val suggestedSize=(existing?.packageAmount ?: draft?.packageAmount)?.let{egQuantity(it,unit)}
                    C14Small(listOfNotNull(brand.takeIf(String::isNotBlank),suggestedSize).joinToString(" · ").ifBlank{"EAN / GTIN: $barcode"})
                    C14Small(if(draft!=null)"Open Food Facts · Angaben prüfen" else "Gespeichertes Produkt")
                }
            }
        }
        if(existing!=null){if(!scanned)EGStockSummary(existing.name,existing.brand ?: "Gespeichertes Produkt")}
        else{
            if(draft!=null){
                if(!scanned) C14Badge("Produkt gefunden",true)
                C14Small("Produktvariante, Einheit und Etikett prüfen.")
                draft.warnings.forEach{C14Small(it)}
            }
            if(!scanned||details||name.isBlank()){
            C14Field("Lebensmittel",name,{name=it;duplicateConfirmed=false;verified=false})
            C14Picker("Einheit",BaseUnit.entries.map{it.name to it.label},unit.name){next->
                if(unit.name!=next){
                    unit=BaseUnit.valueOf(next);pack="";amount="";basis=if(unit==BaseUnit.PORTION)"1" else "100"
                    nutrients=Nutrient.entries.map{""};verified=false;duplicateConfirmed=false
                }
            }
            }
            if(matching.isNotEmpty())EGStockCheck("Neues, eigenständiges Produkt trotz gleichem Namen anlegen",duplicateConfirmed,!it.busy){duplicateConfirmed=it}
        }
        if(scanned){
            OutlinedTextField(amount,{amount=it},Modifier.fillMaxWidth(),
                label={Text("Menge")},suffix={Text(unit.label)},leadingIcon={Icon(Icons.Outlined.Inventory2,null,tint=C12Forest)},
                singleLine=true,shape=RoundedCornerShape(16.dp),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        }else{
            C14Heading("Menge")
            C14Field("Menge ("+unit.label+")",amount,{amount=it},true)
        }
        if(existing?.packageAmount!=null||draft?.packageAmount!=null)C14Small("Packungsmenge ist ein Vorschlag. Tatsächliche Menge prüfen.")
        if(!scanned)C14Heading("Lagerort")
        EGStockLocationPicker(model,data,selectedLocation?.id){location=it;usable=false}
        if(!scanned)EGStockDate("Seit wann vorhanden?",acquired,{acquired=it;usable=false},max=today)
        EGStockDate(if(scanned) { if(mhd==null) "MHD hinzufügen" else "MHD" } else "Mindestens haltbar bis (optional)",mhd,{mhd=it;usable=false})
        if(scanned)C14Action(if(dates)"Weitere Datumsangaben ausblenden" else "Weitere Datumsangaben",icon=Icons.Outlined.CalendarToday){dates=!dates}
        if(scanned&&dates)EGStockDate("Seit wann vorhanden?",acquired,{acquired=it;usable=false},max=today)
        if(dates)EGStockDate("Zu verbrauchen bis (optional)",useBy,{useBy=it;usable=false})
        if(existing==null){
            if(!scanned) C14Action(if(details)"Produktdetails ausblenden" else "Weitere Produktdetails",if(!details)"Marke, Barcode, Nährwerte und Allergene" else null,Icons.Outlined.Edit){details=!details}
            if(details){
                C14Field("Marke (optional)",brand,{brand=it;verified=false})
                C14Field("Barcode (optional)",barcode,{barcode=it;verified=false})
                if(!barcodeValid)C14Small("Barcode prüfen.",warningColor)
                C14Field("Kategorie (optional)",category,{category=it;verified=false})
                C14Field("Packungsgröße ("+unit.label+", optional)",pack,{pack=it;verified=false},true)
                C14Field("Nährwert-Bezugsmenge ("+unit.label+")",basis,{basis=it;verified=false},true)
                Nutrient.entries.forEach{nutrient->C14Field(nutrient.label+" ("+nutrient.unit+", optional)",nutrients[nutrient.ordinal],{value->
                    nutrients=nutrients.toMutableList().apply{set(nutrient.ordinal,value)};verified=false
                },true)}
                C14Field("Zutaten (optional)",ingredients,{ingredients=it;verified=false})
                C14Field("Allergene (optional)",allergens,{allergens=it;verified=false})
                C14Small("Unbekannte Angaben bleiben leer; keine Allergiefreigabe.")
            }
            if(draft!=null||barcode.isNotBlank())EGStockCheck("Produktvariante, Barcode und Mengenbasis geprüft",verified,!it.busy){verified=it}
        }
        EGStockCheck("Lebensmittel und Lagerbedingungen geprüft; für Rezepte verwendbar",usable,!it.busy){usable=it}
        if(!usable)C14Small("Ohne Bestätigung bleibt die Menge im Vorrat, aber nicht als verwendbar freigegeben.")
        val canSave=!it.busy&&n!=null&&selectedLocation!=null&&(existing!=null||name.isNotBlank()&&barcodeValid&&
            (matching.isEmpty()||duplicateConfirmed)&&(draft==null&&barcode.isBlank()||verified))
        val writer=it
        EGSheetFooter {
            Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                C12PrimaryButton("Einlagern",{
                    val target=existing?.id
                    val rawNutrients=nutrients.toList()
                    val product=if(existing!=null)null else ProductInput(name.trim(),egOptional(brand),unit,
                        packageAmount=egOptional(pack)?.let{egAmount(it)},nutritionBasis=egAmount(basis) ?: 0L,
                        source=Source.USER,quality=Quality.UNKNOWN,
                        sourceDetail=draft?.let{d->"Manuell geprüfte Vorschläge · "+OpenFoodFactsClient.sourceDetail(d)},
                        metadata=ProductMetadataInput(egOptional(barcode),egOptional(category),egOptional(ingredients),egOptional(allergens)))
                    val locationId=requireNotNull(selectedLocation).id;val qty=requireNotNull(n)
                    val date=acquired;val best=mhd;val use=useBy;val release=usable;val packValue=pack
                    writer.save{
                        require(product==null||packValue.isBlank()||product.packageAmount!=null){"Packungsmenge prüfen."}
                        val p=product?.withNutrients(Nutrient.entries.associateWith{nutrient->
                            egOptional(rawNutrients[nutrient.ordinal])?.let{raw->requireNotNull(raw.replace(',','.').toDoubleOrNull()){ "Nährwert prüfen." }.also{value->require(value.isFinite()&&value>=0){"Nährwert prüfen."}}}
                        })
                        egStockReceive(writer.key,target,p,locationId,qty,date,best,use,release)
                    }
                },enabled=canSave)
                if(scanned&&(existing==null||onCorrectMatch!=null)){
                    TextButton({if(existing!=null)onCorrectMatch?.invoke() else details=!details},
                        enabled=!writer.busy,modifier=Modifier.fillMaxWidth()){
                        Text(if(existing==null&&details)"Produktdetails ausblenden" else "Produkt korrigieren",
                            color=C12Forest,textDecoration=TextDecoration.Underline)
                    }
                }
            }
        }
        if(draft!=null)C14Small("Produktdaten: Open Food Facts und Mitwirkende · ODbL.")
    }
}

@Composable
internal fun EGStockProductSheet(item:EGStockItem?,v:ProductVersionEntity?,today:LocalDate,close:()->Unit,
    add:()->Unit,consume:()->Unit,transfer:()->Unit,more:()->Unit,shopping:()->Unit,recipe:()->Unit){
    C14Sheet(v?.name ?: item?.name ?: "Lebensmittel",close){
        EGStockSummary(item?.amountText ?: "Nicht im Vorrat",item?.locations ?: v?.brand.orEmpty())
        if(item?.reviewNeeded==true)C14Badge("Eignung oder Lagerangaben prüfen")
        if(item?.entries?.isNotEmpty()==true){
            C14Heading("Mengen & Lagerorte")
            item?.entries.orEmpty().forEach{e->C14Tile{
                Text(e.row.locationName,fontWeight=FontWeight.SemiBold)
                if(e.row.productName!=v?.name)C14Small(e.row.productName)
                C14Small(egQuantity(e.row.stockAmount,e.row.unit))
                e.row.batch.bestBefore?.let{C14Small("MHD: "+c14Date(it))}
                e.row.batch.useBy?.let{C14Small("Verbrauchsdatum: "+c14Date(it))}
                if(e.row.batch.bestBefore==null&&e.row.batch.useBy==null)C14Small("Haltbarkeit nicht angegeben")
                if(e.usableAmount!=e.row.stockAmount)C14Small(e.reason ?: "Eignung prüfen",warningColor)
            }}
        }
        C12PrimaryButton("Einlagern",add,enabled=v!=null)
        C14Action("Verbrauchen",icon=Icons.Outlined.Restaurant,enabled=item!=null,onClick=consume)
        C14Action("Umlagern",icon=Icons.Outlined.SwapHoriz,enabled=item!=null,onClick=transfer)
        C14Action("Auf die Einkaufsliste",icon=Icons.Outlined.ShoppingCart,enabled=v!=null,onClick=shopping)
        C14Action("Rezepte damit finden",icon=Icons.Outlined.AutoAwesome,enabled=v!=null,onClick=recipe)
        C14Action("Weitere Aktionen",icon=Icons.Outlined.MoreHoriz,onClick=more)
    }
}

@Composable
internal fun EGStockAmountSheet(model:LocalDataViewModel,data:LocalDataState,row:BatchRow,action:String,close:()->Unit,review:()->Unit,done:()->Unit){
    val today=AppCalendar.today()
    // Freeze the displayed baseline used by the optimistic count writer.
    val baseline=rememberSaveable(row.batch.id,action){row.stockAmount}
    var value by rememberSaveable(row.batch.id,action){mutableStateOf(if(action=="correct")Amounts.format(baseline) else "")}
    var date by rememberSaveable{mutableStateOf(today.toString())}
    var reason by rememberSaveable{mutableStateOf("")}
    var otherReason by rememberSaveable{mutableStateOf("")}
    var meal by rememberSaveable{mutableStateOf("Verzehr")}
    var target by rememberSaveable{mutableStateOf<String?>(null)}
    var conditions by rememberSaveable{mutableStateOf(false)}
    val corrected=action=="correct"
    val n=if(corrected)egCount(value) else egAmount(value)
    val targetLoc=data.locations.firstOrNull{it.id==target&&it.confirmed&&it.id!=row.batch.locationId}
    val title=when(action){"consume"->"Verbrauchen";"transfer"->"Umlagern";"correct"->"Bestand korrigieren";else->"Entsorgen"}
    EGStockWriteSheet(title,model,close,{done()}){writer->
        EGStockSummary(row.productName,egQuantity(row.stockAmount,row.unit)+" · "+row.locationName)
        if(corrected&&row.stockAmount!=baseline)C14Small("Bestand wurde inzwischen geändert. Bitte Dialog neu öffnen.",warningColor)
        C14Field((if(corrected)"Tatsächlicher Bestand" else "Menge")+" ("+row.unit.label+")",value,{value=it},true)
        if(!corrected)C14Action("Ganze vorhandene Menge",egQuantity(row.stockAmount,row.unit)){value=Amounts.format(row.stockAmount)}
        if(n!=null){
            if(corrected) C14Small("Änderung: "+egQuantity(n-baseline,row.unit))
            else if(n<=row.stockAmount) C14Small("Danach verbleiben "+egQuantity(row.stockAmount-n,row.unit))
        }
        EGStockDate("Datum",date,{it?.let{d->date=d}},false,today)
        when(action){
            "consume"->{
                C14Picker("Mahlzeit",listOf("Verzehr","Frühstück","Mittagessen","Abendessen","Snack").map{it to it},meal){meal=it}
                val preview=StockOverviewPreviews.build(data.versions,listOf(row),data.locations,date).single()
                if(preview.usableAmount!=row.stockAmount){
                    C14Small("Eignung prüfen: "+(preview.reason ?: "Nicht als verwendbar bestätigt"),warningColor)
                    C14Action("Haltbarkeit & Zustand prüfen",icon=Icons.Outlined.Event,enabled=!writer.busy,onClick=review)
                }
                C14Small("Nur tatsächlich gegessene Mengen werden als Verzehr erfasst.")
            }
            "transfer"->{
                C14Heading("Neuer Lagerort")
                EGStockLocationPicker(model,data,target,excluded=row.batch.locationId){target=it;conditions=false}
                EGStockCheck("Lagerbedingungen am Ziel geprüft",conditions,!writer.busy){conditions=it}
                C14Small("Ohne Bestätigung wird die Eignung am neuen Lagerort nicht übernommen.")
            }
            "correct"->C14Small("Die gezählte Menge ersetzt die bisherige Menge dieses Eintrags. Kein Einkauf oder Verzehr wird erfasst.")
            "waste"->C14Picker("Grund wählen",listOf("Verdorben","Abgelaufen","Nicht mehr benötigt","Sonstiges").map{it to it},reason){reason=it}
        }
        if(corrected)C14Field("Grund",reason,{reason=it})
        if(action=="waste"&&reason=="Sonstiges")C14Field("Anderer Grund",otherReason,{otherReason=it})
        val actualReason=if(action=="waste"&&reason=="Sonstiges")otherReason else reason
        val canConsume=action!="consume"||StockOverviewPreviews.build(data.versions,listOf(row),data.locations,date).single().usableAmount?.let{n!=null&&n<=it}==true
        val valid=n!=null&&!row.originReversed&&canConsume&&if(corrected)row.stockAmount==baseline&&n!=baseline&&reason.isNotBlank()
            else n<=row.stockAmount&&(action!="transfer"||targetLoc!=null)&&(action!="waste"||actualReason.isNotBlank())
        EGSheetFooter { C12PrimaryButton(when(action){"consume"->"Verbrauch bestätigen";"transfer"->"Umlagern";"correct"->"Bestand aktualisieren";else->"Entsorgen bestätigen"},{
            val amount=requireNotNull(n);val day=date;val why=actualReason.trim();val slot=meal;val loc=targetLoc?.id;val checked=conditions
            writer.save{
                when(action){
                    "consume"->consume(writer.key,ConsumptionInput(row.batch.versionId,day,slot,amount,
                        listOf(Allocation(row.batch.id,amount)),quality=Quality.CONFIRMED,note="Tatsächlich verzehrt"),true)
                    "transfer"->transfer(writer.key,TransferInput(row.batch.id,requireNotNull(loc),amount,day,"Tatsächliche Umlagerung",checked),true)
                    "correct"->correctStock(writer.key,StockCountInput(row.batch.id,baseline,amount,day,why),true)
                    else->waste(writer.key,WasteInput(row.batch.id,amount,day,why),true)
                }
            }
        },enabled=!writer.busy&&valid) }
    }
}

@Composable
internal fun EGStockShoppingSheet(model:LocalDataViewModel,v:ProductVersionEntity,close:()->Unit,done:()->Unit,onShopping:()->Unit){
    var text by rememberSaveable{mutableStateOf(v.packageAmount?.let(Amounts::format).orEmpty())}
    val n=egAmount(text)
    EGStockWriteSheet("Zur Einkaufsliste hinzufügen",model,close,{done()}){writer->
        EGStockSummary(v.name,"Vorrat ergänzen",Icons.Outlined.ShoppingCart)
        C14Field("Benötigte Menge ("+v.baseUnit.label+")",text,{text=it},true)
        EGSheetFooter { C12PrimaryButton("Zur Einkaufsliste hinzufügen",{
            val amount=requireNotNull(n)
            writer.save{c10ShoppingIntents.add(v.id,v.name,v.baseUnit,amount,true);"Einkaufsliste ergänzt"}
        },enabled=!writer.busy&&n!=null) }
        C14Action("Einkaufsliste ansehen",icon=Icons.Outlined.ShoppingCart,enabled=!writer.busy,onClick=onShopping)
    }
}

@Composable
private fun EGStockLocationPreset(value:String,change:(String)->Unit){
    C14Heading("Lagerort wählen")
    listOf("Kühlschrank","Gefrierfach","Vorratsschrank").forEach{name->
        Row(Modifier.fillMaxWidth().c12Glass(tint=if(value==name)C12Sage else C12Cream,raised=false).clickable{change(name)}.padding(9.dp),
            verticalAlignment=Alignment.CenterVertically){
            Icon(egLocationIcon(name),null,tint=C12Forest)
            Text(name,Modifier.weight(1f).padding(horizontal=10.dp),color=C12Ink)
            RadioButton(value==name,{change(name)})
        }
    }
}
@Composable
private fun EGStockLocationPicker(model:LocalDataViewModel,data:LocalDataState,selected:String?,excluded:String?=null,onSelect:(String)->Unit){
    var create by rememberSaveable{mutableStateOf(false)}
    var name by rememberSaveable{mutableStateOf("")}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val choices=data.locations.filter{it.confirmed&&it.id!=excluded}
    if(choices.isNotEmpty())C14Picker("Lagerort auswählen",choices.map{it.id to it.name},selected,onSelect)
    if(!create)C14Action("Lagerort hinzufügen",icon=Icons.Outlined.Add){create=true}
    else{
        EGStockLocationPreset(name){name=it}
        C14Field("Eigener Name",name,{name=it})
        val duplicate=data.locations.any{it.name.equals(name.trim(),true)}
        if(duplicate)C14Small("Lagerort bereits vorhanden. Wähle ihn aus der Liste.")
        C12PrimaryButton("Lagerort anlegen",{
            val label=name.trim()
            busy=true;error=null;scope.launch{
                try{onSelect(model.egLocation(label));create=false;name=""}
                catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message ?: "Lagerort konnte nicht angelegt werden."}
                finally{busy=false}
            }
        },enabled=!busy&&!duplicate&&name.isNotBlank())
        C14Action("Abbrechen",enabled=!busy){create=false}
    }
    error?.let{C14Small(it)}
}

@Composable
internal fun EGStockNewLocationSheet(model:LocalDataViewModel,data:LocalDataState,close:()->Unit,done:(String)->Unit){
    var name by rememberSaveable{mutableStateOf("")}
    val already=data.locations.any{it.name.equals(name.trim(),true)}
    EGStockWriteSheet("Lagerort hinzufügen",model,close,done){writer->
        EGStockLocationPreset(name){name=it}
        C14Field("Eigener Name",name,{name=it})
        if(already)C14Small("Ein Lagerort mit diesem Namen ist bereits gespeichert.")
        C14Small("Lege nur tatsächlich vorhandene Lagerorte an. Angaben zum Platz sind optional.")
        EGSheetFooter { C12PrimaryButton("Lagerort hinzufügen",{
            val label=name.trim()
            writer.save{addLocation(writer.key,label,true)}
        },enabled=!writer.busy&&!already&&name.isNotBlank()) }
    }
}
@Composable
internal fun EGStockLocationSheet(location:StorageLocationEntity,items:List<EGStockItem>,snapshot:StorageCapacitySnapshot?,
    today:LocalDate,close:()->Unit,add:()->Unit,detail:(EGStockItem)->Unit,capacity:()->Unit,edit:()->Unit){
    val latest=snapshot?.history?.filter{it.locationId==location.id}?.maxByOrNull{it.revision}
    val free=latest?.let{snapshot?.trustedFree(it)}
    C14Sheet(location.name,close){
        EGStockSummary(items.size.toString()+" Lebensmittel",if(location.confirmed)"Vorhandener Lagerort" else "Nicht als vorhanden bestätigt",egLocationIcon(location.name))
        C12PrimaryButton("Lebensmittel hinzufügen",add,enabled=location.confirmed)
        C14Heading("Hier gelagert")
        if(items.isEmpty())C14Small("Hier liegen noch keine Lebensmittel.")
        items.forEach{item->C14Action(item.name,item.amountText+(item.deadline?.let{" · "+egDeadline(it,today)} ?: "")){detail(item)}}
        C14Heading("Lagerplatz")
        C14Tile{
            C14Small(if(free!=null)"Zuletzt geprüfter freier Platz: "+free+" ml" else "Freier Platz nicht bekannt")
            latest?.let{C14Small("Zuletzt geprüft: "+egTime(it.recordedAt))}
            C14Small("Platz wird nicht aus Lebensmittelgewicht geschätzt.")
            C14Action("Kapazität prüfen",icon=Icons.Outlined.Edit,enabled=location.confirmed,onClick=capacity)
        }
        C14Action("Lagerort bearbeiten",icon=Icons.Outlined.Settings,onClick=edit)
    }
}
@Composable
internal fun EGStockCapacitySheet(model:LocalDataViewModel,location:StorageLocationEntity,snapshot:StorageCapacitySnapshot?,close:()->Unit,done:()->Unit){
    val latest=snapshot?.history?.filter{it.locationId==location.id}?.maxByOrNull{it.revision}
    val locationReview=snapshot?.locationHistory?.filter{it.locationId==location.id}?.maxByOrNull{it.revision}
    // Binding to the exact reviewed predecessor; refresh form if the user reopens.
    val expected=remember{latest?.id}
    val expectedLocation=remember{locationReview?.id}
    var total by rememberSaveable{mutableStateOf(latest?.totalMl?.toString().orEmpty())}
    var occupied by rememberSaveable{mutableStateOf(latest?.occupiedMl?.toString().orEmpty())}
    var temp by rememberSaveable{mutableStateOf(latest?.temperatureCelsiusText.orEmpty())}
    var checked by rememberSaveable{mutableStateOf(false)}
    val a=egOptional(total)?.toLongOrNull()
    val b=egOptional(occupied)?.toLongOrNull()
    val valid=(total.isBlank()||a!=null&&a>=0)&&(occupied.isBlank()||b!=null&&b>=0)&&(a==null||b==null||b<=a)
    EGStockWriteSheet("Lagerplatz prüfen",model,close,{done()}){writer->
        EGStockSummary(location.name,"Optionale Angaben",egLocationIcon(location.name))
        if(snapshot==null){C14Small("Lagerangaben werden geladen.");C14Action("Erneut laden"){model.retryStorageCapacity()}}
        C14Field("Nutzbare Gesamtkapazität (ml)",total,{total=it;checked=false},true)
        C14Field("Belegter Platz (ml)",occupied,{occupied=it;checked=false},true)
        C14Field("Temperatur (°C, optional)",temp,{temp=it;checked=false})
        if(a!=null&&b!=null&&valid)C14Badge("Freier Platz: "+(a-b)+" ml",true)
        C14Small("Miss Platz und Außenvolumen der Behälter. Unbekannte Angaben leer lassen.")
        EGStockCheck("Angaben vor Ort geprüft",checked,!writer.busy){checked=it}
        EGSheetFooter { C12PrimaryButton("Kapazität speichern",{
            val input=StorageCapacityInput(location.id,expected,a,b,egOptional(temp),"Lagerplatz vor Ort geprüft",expectedLocation)
            writer.save{reviewStorageCapacity(writer.key,input,true)}
        },enabled=!writer.busy&&snapshot!=null&&latest?.id==expected&&locationReview?.id==expectedLocation&&valid&&checked) }
    }
}
@Composable
internal fun EGStockLocationEditSheet(model:LocalDataViewModel,location:StorageLocationEntity,snapshot:StorageCapacitySnapshot?,close:()->Unit,done:()->Unit){
    val latest=snapshot?.history?.filter{it.locationId==location.id}?.maxByOrNull{it.revision}
    val review=snapshot?.locationHistory?.filter{it.locationId==location.id}?.maxByOrNull{it.revision}
    val expected=remember{review?.id};val expectedCapacity=remember{latest?.id}
    var name by rememberSaveable{mutableStateOf(location.name)}
    var present by rememberSaveable{mutableStateOf(location.confirmed)}
    var reason by rememberSaveable{mutableStateOf("")}
    EGStockWriteSheet("Lagerort bearbeiten",model,close,{done()}){writer->
        C14Field("Name",name,{name=it})
        EGStockCheck("Lagerort ist vorhanden",present,!writer.busy){present=it}
        if(!present)C14Small("Nur leere Lagerorte können als nicht vorhanden markiert werden. Bestand bleibt unverändert.")
        C14Field("Änderungsgrund",reason,{reason=it})
        EGSheetFooter { C12PrimaryButton("Speichern",{
            val input=StorageLocationReviewInput(location.id,expected,expectedCapacity,name.trim(),present,reason.trim())
            writer.save{reviewStorageLocation(writer.key,input,true)}
        },enabled=!writer.busy&&snapshot!=null&&expected==review?.id&&expectedCapacity==latest?.id&&name.isNotBlank()&&reason.isNotBlank()) }
    }
}

@Composable
internal fun EGStockBatchReviewSheet(model:LocalDataViewModel,id:String,close:()->Unit,done:()->Unit){
    var error by remember(id){mutableStateOf<String?>(null)}
    val flow=remember(id){model.egWatchBatchReview(id).catch{error=it.message ?: "Angaben nicht verfügbar."}}
    val snapshot by flow.collectAsStateWithLifecycle(initialValue=null)
    if(snapshot==null){
        C14Sheet("Haltbarkeit & Zustand",close){
            if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth()) else C14Small(requireNotNull(error))
        }
        return
    }
    val basis=requireNotNull(snapshot)
    val today=AppCalendar.today()
    key(id){
        val expected=remember{basis.latest?.id}
        var acquired by rememberSaveable{mutableStateOf(basis.current.acquiredOn)}
        var mhd by rememberSaveable{mutableStateOf(basis.current.bestBefore)}
        var useBy by rememberSaveable{mutableStateOf(basis.current.useBy)}
        var opened by rememberSaveable{mutableStateOf(BatchReviewTimes.format(basis.current.openedAt))}
        var thawed by rememberSaveable{mutableStateOf(BatchReviewTimes.format(basis.current.thawedAt))}
        var note by rememberSaveable{mutableStateOf(basis.current.safetyNote.orEmpty())}
        var reason by rememberSaveable{mutableStateOf("")}
        var release by rememberSaveable{mutableStateOf(basis.current.release)}
        var conditions by rememberSaveable{mutableStateOf(false)}
        var extra by rememberSaveable{mutableStateOf(false)}
        EGStockWriteSheet("Haltbarkeit & Zustand",model,close,{done()}){writer->
            EGStockSummary(basis.product.name,egQuantity(basis.amount,basis.product.baseUnit)+" · "+basis.location.name)
            EGStockDate("Seit wann vorhanden?",acquired,{acquired=it;conditions=false},max=today)
            EGStockDate("Mindestens haltbar bis",mhd,{mhd=it;conditions=false})
            EGStockDate("Zu verbrauchen bis",useBy,{useBy=it;conditions=false})
            C14Picker("Eignung",listOf(ReleaseStatus.UNCHECKED.name to "Noch nicht geprüft",ReleaseStatus.RELEASED.name to "Für Rezepte verwendbar",ReleaseStatus.BLOCKED.name to "Nicht verwenden"),release.name){
                release=ReleaseStatus.valueOf(it);conditions=false
            }
            if(release==ReleaseStatus.RELEASED)EGStockCheck("Lebensmittel und Lagerbedingungen tatsächlich geprüft",conditions,!writer.busy){conditions=it}
            C14Action(if(extra)"Weitere Angaben ausblenden" else "Öffnen, Auftauen und Notizen"){extra=!extra}
            if(extra){
                C14Field("Geöffnet am (Zeitstempel mit Zeitzone, optional)",opened,{opened=it;conditions=false})
                C14Field("Aufgetaut am (Zeitstempel mit Zeitzone, optional)",thawed,{thawed=it;conditions=false})
                C14Field("Notiz (optional)",note,{note=it})
            }
            C14Field("Grund der Änderung",reason,{reason=it})
            if(expected!=basis.latest?.id)C14Small("Angaben geändert. Dialog neu öffnen.")
            EGSheetFooter { C12PrimaryButton("Angaben speichern",{
                val input=BatchReviewInput(id,expected,acquired,mhd,useBy,egOptional(opened),egOptional(thawed),release,egOptional(note),reason.trim(),conditions)
                writer.save{reviewBatch(writer.key,input,true)}
            },enabled=!writer.busy&&!basis.originReversed&&expected==basis.latest?.id&&reason.isNotBlank()&&(release!=ReleaseStatus.RELEASED||conditions)) }
        }
    }
}

@Composable
internal fun EGStockEditProductSheet(model:LocalDataViewModel,v:ProductVersionEntity,close:()->Unit,done:()->Unit){
    var name by rememberSaveable{mutableStateOf(v.name)}
    var brand by rememberSaveable{mutableStateOf(v.brand.orEmpty())}
    var pack by rememberSaveable{mutableStateOf(v.packageAmount?.let(Amounts::format).orEmpty())}
    var ingredients by rememberSaveable{mutableStateOf(v.ingredients.orEmpty())}
    var allergens by rememberSaveable{mutableStateOf(v.allergens.orEmpty())}
    var category by rememberSaveable{mutableStateOf(v.category.orEmpty())}
    var nutrients by rememberSaveable{mutableStateOf(Nutrient.entries.map{v.nutrient(it)?.toString()?.replace('.',',').orEmpty()})}
    var extra by rememberSaveable{mutableStateOf(false)}
    EGStockWriteSheet("Produkt bearbeiten",model,close,{done()}){writer->
        C14Field("Name",name,{name=it})
        C14Field("Marke (optional)",brand,{brand=it})
        C14Small("Einheit: "+v.baseUnit.label)
        C14Field("Packungsgröße ("+v.baseUnit.label+")",pack,{pack=it},true)
        v.barcode?.let{C14Small("Barcode: "+it)}
        C14Action(if(extra)"Details ausblenden" else "Zutaten, Allergene & Nährwerte"){extra=!extra}
        if(extra){
            C14Field("Kategorie",category,{category=it})
            C14Field("Zutaten",ingredients,{ingredients=it})
            C14Field("Allergene",allergens,{allergens=it})
            C14Small("Nährwerte je "+egQuantity(v.nutritionBasis,v.baseUnit))
            Nutrient.entries.forEach{n->C14Field(n.label+" ("+n.unit+")",nutrients[n.ordinal],{value->nutrients=nutrients.toMutableList().apply{set(n.ordinal,value)}},true)}
        }
        C14Small("Nur Produktangaben ändern sich. Vorhandene Mengen und historische Angaben bleiben erhalten.")
        EGSheetFooter { C12PrimaryButton("Produktdaten speichern",{
            val p=ProductInput.from(v).copy(name=name.trim(),brand=egOptional(brand),packageAmount=egOptional(pack)?.let{egAmount(it)},
                source=Source.USER,quality=Quality.UNKNOWN,sourceDetail="Produkt manuell bearbeitet",
                metadata=ProductMetadataInput(v.barcode,egOptional(category),egOptional(ingredients),egOptional(allergens)))
            val raw=nutrients.toList()
            writer.save{
                val input=p.withNutrients(Nutrient.entries.associateWith{n->egOptional(raw[n.ordinal])?.let{requireNotNull(it.replace(',','.').toDoubleOrNull()){ "Nährwert prüfen." }}})
                rememberProduct(writer.key,input,v.productId,"Produktdaten bearbeitet",v.id)
            }
        },enabled=!writer.busy&&name.isNotBlank()&&(pack.isBlank()||egAmount(pack)!=null)) }
    }
}

@Composable
internal fun EGStockEventSheet(model:LocalDataViewModel,data:LocalDataState,id:String,close:()->Unit,undo:()->Unit){
    var error by remember(id){mutableStateOf<String?>(null)}
    val flow=remember(id){model.watchOperationDetails(id).catch{error=it.message ?: "Vorgang nicht lesbar."}}
    val details by flow.collectAsStateWithLifecycle(initialValue=null)
    C14Sheet("Vorgangsdetails",close){
        error?.let{C14Small(it)}
        val event=details
        if(event==null){if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth());return@C14Sheet}
        EGStockSummary(egEvent(event.operation.kind),egTime(event.operation.recordedAt),egEventIcon(event.operation.kind))
        if(event.reversal!=null)C14Badge("Bereits rückgängig gemacht",true)
        event.consumption?.let{C14Small("Verzehr: "+c14Date(it.date)+" · "+it.meal)}
        event.movements.forEach{row->
            C14Tile{
                Text(row.productName,fontWeight=FontWeight.Bold)
                Text((if(row.movement.delta>0)"+" else "")+egQuantity(row.movement.delta,row.unit),
                    color=if(row.movement.delta>0)C12Forest else warningColor)
                C14Small(data.batches.firstOrNull{it.batch.id==row.movement.batchId}?.locationName ?: "Lagerort unbekannt")
                C14Small("Datum: "+(row.movement.occurredOn?.let(::c14Date) ?: "Nicht angegeben"))
                C14Small(row.movement.reason)
            }
        }
        if(event.operation.kind!="REVERSAL"&&event.reversal==null)C12PrimaryButton("Rückgängig machen",undo)
        C14Small("Gespeicherte Vorgänge werden nicht gelöscht. Rückgängig erstellt eine Gegenbuchung.")
    }
}
@Composable
internal fun EGStockUndoSheet(model:LocalDataViewModel,id:String,close:()->Unit,done:()->Unit){
    var reason by rememberSaveable{mutableStateOf("Versehentlich gebucht")}
    EGStockWriteSheet("Vorgang rückgängig machen?",model,close,{done()}){writer->
        C14Small("Die Mengenänderung des ausgewählten Vorgangs wird zurückgenommen. Abhängige spätere Buchungen können dies verhindern.")
        C14Field("Grund",reason,{reason=it})
        EGSheetFooter { C12PrimaryButton("Rückgängig machen",{
            val input=ReversalInput(id,AppCalendar.today().toString(),reason.trim())
            writer.save{reverse(writer.key,input,true)}
        },enabled=!writer.busy&&reason.isNotBlank()) }
        C14Action("Abbrechen",enabled=!writer.busy,onClick=close)
    }
}

@Composable
internal fun EGStockAliasesSheet(model:LocalDataViewModel,data:LocalDataState,close:()->Unit){
    val recognition by model.recognition.collectAsStateWithLifecycle()
    var selected by remember{mutableStateOf<AliasHistory?>(null)}
    var create by remember{mutableStateOf(false)}
    if(create||selected!=null){
        val old=selected?.alias
        var barcode by rememberSaveable{mutableStateOf(old?.barcode!=null||old==null)}
        var raw by rememberSaveable{mutableStateOf(old?.text.orEmpty())}
        var merchant by rememberSaveable{mutableStateOf(old?.merchant.orEmpty())}
        var version by rememberSaveable{mutableStateOf(old?.versionId)}
        var enabled by rememberSaveable{mutableStateOf(selected?.decision?.active!=false)}
        var reason by rememberSaveable{mutableStateOf("")}
        EGStockWriteSheet("Produktzuordnung",model,close,{selected=null;create=false}){
            val writer=it
            if(old==null)C14Segments(listOf("Barcode","Bonbezeichnung"),if(barcode)"Barcode" else "Bonbezeichnung"){barcode=it=="Barcode"}
            C14Field(if(barcode)"Barcode" else "Bonbezeichnung",raw,{raw=it})
            if(!barcode)C14Field("Händler (optional)",merchant,{merchant=it})
            C14Picker("Produkt wählen",data.catalog.map{row->row.version.id to row.version.name},version){version=it}
            if(old!=null)EGStockCheck("Zuordnung weiterhin verwenden",enabled,!writer.busy){enabled=it}
            C14Field("Grund",reason,{reason=it})
            EGSheetFooter { C12PrimaryButton("Zuordnung speichern",{
                val input=AliasInput(requireNotNull(version),raw.trim(),if(barcode)null else egOptional(merchant),
                    if(barcode)AliasKind.BARCODE else AliasKind.RECEIPT,reason=reason.trim())
                val active=enabled; val previous=old?.id
                writer.save{saveAlias(writer.key,input,previous,true,active)}
            },enabled=!writer.busy&&version!=null&&raw.isNotBlank()&&reason.isNotBlank()) }
        }
    }else C14Sheet("Gespeicherte Zuordnungen",close){
        C14Small("Barcodes und Bonbezeichnungen, die du einem Produkt zugeordnet hast.")
        recognition.error?.let{C14Small(it)}
        if(recognition.data==null&&recognition.error==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        recognition.data?.aliases?.filter{!it.replaced}?.forEach{row->
            C14Action(row.alias.text,data.versions.firstOrNull{it.id==row.alias.versionId}?.name ?: "Produkt prüfen",Icons.Outlined.Edit){selected=row}
        }
        if(recognition.data?.aliases?.none{!it.replaced}==true)C14Small("Noch keine Zuordnungen gespeichert.")
        C12PrimaryButton("Zuordnung hinzufügen",{create=true})
    }
}
