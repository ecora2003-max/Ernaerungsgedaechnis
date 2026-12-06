package de.ernaehrung.demo.ui.c14

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.ai.C13Ingredient
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.*

@Composable
internal fun EGLocationPicker(model:LocalDataViewModel,data:LocalDataState,selected:String?,onSelect:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var create by remember{mutableStateOf(false)}
    var name by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val locations=data.locations.filter{it.confirmed}
    if(locations.isNotEmpty())C14Picker("Lagerort wählen",locations.map{it.id to it.name},selected,onSelect)
    if(!create) C14Action("Lagerort hinzufügen",icon=Icons.Outlined.Add){create=true}
    else {
        C14Field("Vorhandener Lagerort",name,{name=it})
        C12PrimaryButton("Lagerort anlegen",{
            busy=true;scope.launch{
                try{onSelect(model.egLocation(name.trim()));create=false;name=""}
                catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message ?: "Lagerort konnte nicht angelegt werden."}
                finally{busy=false}
            }
        },enabled=!busy&&name.isNotBlank())
    }
    error?.let{C14Small(it)}
}

/** Cooking is a guided, explicit stock operation, not a detour to the old kitchen editor. */
@Composable
internal fun EGCookSheet(model:LocalDataViewModel,data:LocalDataState,versionId:String,initialPortions:Long,
    meal:PlannedEntryEntity?,close:()->Unit,onEat:(String)->Unit) {
    val scope=rememberCoroutineScope()
    var loaded by remember(versionId){mutableStateOf<Pair<RecipeVersionEntity,List<RecipeIngredientEntity>>?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var portions by remember{mutableStateOf(initialPortions.coerceIn(1,Amounts.MAX))}
    var phase by remember{mutableIntStateOf(0)}
    var location by remember{mutableStateOf<String?>(null)}
    var confirmed by remember{mutableStateOf(false)}
    var storage by remember{mutableStateOf(false)}
    var release by remember{mutableStateOf(false)}
    var deviation by remember{mutableStateOf("")}
    var planDeviation by remember{mutableStateOf(false)}
    val today=AppCalendar.today().toString()
    LaunchedEffect(versionId){
        try{loaded=model.egRecipe(versionId);if(loaded==null)error="Rezeptfassung nicht gefunden."}
        catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.message}
    }
    val recipe=loaded?.first
    val ingredients=loaded?.second.orEmpty()
    val preview=remember(loaded,portions,data,today){
        ProductionStockPreviews.build(recipe,ingredients,portions,data.versions,data.batches,data.locations,today,today)
    }
    val allocations=remember(preview.digest,portions,versionId){mutableStateMapOf<String,String>().apply{
        preview.allocations.forEach{put(it.batchId,Amounts.format(it.amount))}
    }}
    val stock=data.batches.filter{row->row.stockAmount>0&&!row.originReversed&&row.batch.release==ReleaseStatus.RELEASED&&
        row.batch.acquiredOn?.let{it<=today}==true&&row.batch.useBy?.let{it>=today}!=false&&row.batch.bestBefore?.let{it>=today}!=false&&
        data.locations.any{it.id==row.batch.locationId&&it.confirmed}&& ingredients.any{it.productVersionId==row.batch.versionId}}
    val actual=allocations.mapNotNull{(id,value)->runCatching{Allocation(id,Amounts.parse(value))}.getOrNull()}
    val valid=ingredients.isNotEmpty()&&actual.isNotEmpty()&&
        allocations.filterValues{it.isNotBlank()}.size==actual.size&&actual.all{a->stock.any{it.batch.id==a.batchId&&it.stockAmount>=a.amount}}&&
        ingredients.all{i->actual.any{a->stock.any{it.batch.id==a.batchId&&it.batch.versionId==i.productVersionId}}}
    val changed=recipe==null||ingredients.any{i->
        val sum=actual.filter{a->stock.any{it.batch.id==a.batchId&&it.batch.versionId==i.productVersionId}}.fold(java.math.BigInteger.ZERO){total,a->total+java.math.BigInteger.valueOf(a.amount)}
        i.amount==null || sum*java.math.BigInteger.valueOf(recipe.yieldPortions)!=
            java.math.BigInteger.valueOf(i.amount)*java.math.BigInteger.valueOf(portions)
    }
    C14Sheet("Zubereiten",{if(!busy)close()}){
        error?.let{C14Small(it)}
        if(recipe==null){if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth())}
        else {
            C14Heading(recipe.name)
            C14Small(listOfNotNull(recipe.totalMinutes?.let{"$it Min."},"Heute").joinToString(" · "))
            if(phase==0){
                Row(Modifier.fillMaxWidth().c12Glass(raised=false),verticalAlignment=Alignment.CenterVertically){
                    IconButton({if(portions>1000)portions-=1000}){Icon(Icons.Outlined.Remove,"Weniger")}
                    Text("${Amounts.format(portions)} Portionen",Modifier.weight(1f))
                    IconButton({if(portions<=Amounts.MAX-1000)portions+=1000}){Icon(Icons.Outlined.Add,"Mehr")}
                }
                C14Heading("Zutaten bereitstellen")
                ingredients.forEach{i->
                    val name=data.versions.firstOrNull{it.id==i.productVersionId}?.name ?: "Zutat"
                    val proposed=preview.ingredients.firstOrNull{it.versionId==i.productVersionId}
                    C14Tile{
                        Text(name,fontWeight=FontWeight.Bold)
                        C14Small(proposed?.let{"${Amounts.format(it.amount)} ${it.unit.label} benötigt"} ?: "Menge prüfen")
                        val batches=stock.filter{it.batch.versionId==i.productVersionId}
                        if(batches.isEmpty())C14Badge("Kein Bestand")
                        else batches.forEach{row->
                            C14Small("${row.locationName} · ${Amounts.format(row.stockAmount)} ${row.unit.label}")
                            C14Field("Verwendete Menge (${row.unit.label})",allocations[row.batch.id].orEmpty(),{allocations[row.batch.id]=it},true)
                        }
                    }
                }
                if(!preview.complete){
                    C14Small("Nicht alle Mengen sind verfügbar oder eindeutig. Du kannst verwendete Mengen prüfen oder fehlende Zutaten ergänzen.")
                    val missing=preview.ingredients.mapNotNull{line->
                        val need=line.stock.missing?.takeIf{it>0}?:return@mapNotNull null
                        val name=data.versions.singleOrNull{it.id==line.versionId}?.name?:return@mapNotNull null
                        C13Ingredient(name,need,line.unit)
                    }
                    if(missing.isNotEmpty())C14Action("Fehlende Zutaten zur Einkaufsliste",icon=Icons.Outlined.ShoppingCart,enabled=!busy){
                        busy=true;scope.launch{try{model.addC13Shopping(missing);error="Einkaufsliste ergänzt."}
                        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}finally{busy=false}}
                    }
                }
                if(changed&&valid)C14Field("Warum weicht die Menge ab?",deviation,{deviation=it})
                EGSheetFooter { C12PrimaryButton("Loskochen",{phase=1},enabled=!busy) }
                if(!valid)C14Small("Anleitung jederzeit ansehen. Für das Abbuchen der Zutaten müssen die tatsächlich verwendeten Mengen im Bestand verfügbar sein.")
                C14Small("Beim Start wird noch nichts vom Vorrat abgezogen.")
            }else{
                C14Heading("Zubereitung")
                val steps=recipe.steps.lines().filter{it.isNotBlank()}
                steps.forEach{step->C14Tile{Text(step)}}
                C14Action("Zutaten & Portionszahl ändern",icon=Icons.Outlined.Edit){phase=0;confirmed=false}
                C14Heading("Fertige Portionen")
                if(!valid)C14Small("Mengen noch nicht vollständig zugeordnet. Passe die verwendeten Zutaten an oder ergänze deinen Vorrat.")
                if(changed&&valid)C14Field("Warum weicht die Menge ab?",deviation,{deviation=it})
                EGLocationPicker(model,data,location){location=it;storage=false}
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(storage,{storage=it});Text("Geeigneter Behälter, Lagerplatz und Bedingungen geprüft")}
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(release,{release=it});Text("Fertige Portionen sind zum Essen geeignet")}
                recipe.storageInstructions?.takeIf{it.isNotBlank()}?.let{C14Small("Lagerhinweise aus dem Rezept: $it")}
                if(meal!=null) {
                    C14Small("Gehört zu ${c14Date(meal.date)} · ${meal.label.orEmpty().substringBefore(" · ")}")
                    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(planDeviation,{planDeviation=it});Text("Abweichende Menge oder anderen Tag bewusst zuordnen")}
                }
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Diese Mengen tatsächlich verwendet und Portionen zubereitet")}
                EGSheetFooter { C12PrimaryButton(if(busy)"Wird gespeichert …" else "Zubereitung abschließen",{
                    busy=true;error=null;scope.launch{
                        try{
                            val batch=model.egCook(c14Key(),ProductionInput(versionId,portions,actual,requireNotNull(location),today,
                                storage,"Nutzer hat Behälter, Lagerplatz und Lagerbedingungen geprüft",
                                if(release)ReleaseStatus.RELEASED else ReleaseStatus.UNCHECKED,deviation.takeIf{changed}),meal?.preparationEntryId ?: meal?.id?.takeIf{meal.kind==PlanKind.PREPARATION},planDeviation)
                            onEat(batch)
                        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message ?: "Zubereitung nicht gespeichert."}finally{busy=false}
                    }
                },enabled=!busy&&valid&&confirmed&&storage&&location in data.locations.filter{it.confirmed}.map{it.id}&&(!changed||deviation.isNotBlank())) }
                C14Small("Zutaten werden erst jetzt abgezogen. Gegessene Portionen erfasst du separat.")
            }
        }
    }
}

@Composable
internal fun EGPreparedSheet(model:LocalDataViewModel,data:LocalDataState,initialBatch:String?,meal:PlannedEntryEntity?,close:()->Unit){
    val scope=rememberCoroutineScope()
    var selected by remember{mutableStateOf(initialBatch)}
    var amount by remember{mutableStateOf("1")}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var deviation by remember{mutableStateOf(false)}
    var targetVersion by remember{mutableStateOf<String?>(meal?.recipeVersionId)}
    LaunchedEffect(meal?.id){
        if(meal!=null)try{targetVersion=meal.recipeVersionId ?: meal.preparationEntryId?.let{model.egPlanRecipe(it)}}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message ?: "Mahlzeit nicht gefunden."}
    }
    val batches=data.batches.filter{it.batch.recipeVersionId!=null&&it.stockAmount>0&&!it.originReversed&&
        (meal==null||targetVersion!=null&&it.batch.recipeVersionId==targetVersion)}
    val selectedRow=batches.firstOrNull{it.batch.id==selected}
    val n=runCatching{Amounts.parse(amount)}.getOrNull()
    C14Sheet("Vorbereitete Portionen",{if(!busy)close()}){
        error?.let{C14Small(it)}
        if(batches.isEmpty())C14Small("Noch keine zubereiteten Portionen im Vorrat.")
        batches.forEach{row->C14Action(row.productName,"${Amounts.format(row.stockAmount)} Portionen · ${row.locationName}",Icons.Outlined.RestaurantMenu){selected=row.batch.id}}
        selectedRow?.let{row->
            C14Heading(row.productName)
            C14Field("Tatsächlich gegessene Portionen",amount,{amount=it},true)
            if(meal!=null)Row(verticalAlignment=Alignment.CenterVertically){Checkbox(deviation,{deviation=it});Text("Abweichende Menge oder Tag der Planung zuordnen")}
            EGSheetFooter { C12PrimaryButton("Verzehr bestätigen",{
                busy=true;scope.launch{
                    try{model.egEat(c14Key(),row.batch.id,requireNotNull(n),meal?.label?.substringBefore(" · ") ?: "Mahlzeit",meal?.id?.takeIf{meal.kind==PlanKind.PREPARED_PORTION},deviation);close()}
                    catch(e:CancellationException){throw e}catch(e:Exception){error=e.message ?: "Verzehr nicht gespeichert."}finally{busy=false}
                }
            },enabled=!busy&&n!=null&&n<=row.stockAmount&&row.batch.release==ReleaseStatus.RELEASED) }
            if(row.batch.release!=ReleaseStatus.RELEASED)C14Small("Portionen sind noch nicht zum Verzehr freigegeben. Prüfe ihren Zustand im Bestand.")
        }
        C14Action("Zur Planung zurück",icon=Icons.Outlined.CalendarToday,enabled=!busy,onClick=close)
    }
}

@Composable
internal fun EGDirectMealSheet(model:LocalDataViewModel,data:LocalDataState,meal:PlannedEntryResult,close:()->Unit){
    val entry=meal.entry
    val scope=rememberCoroutineScope()
    val today=AppCalendar.today()
    var date by remember{mutableStateOf(java.time.LocalDate.parse(entry.date))}
    var amount by remember{mutableStateOf((meal.execution?.remainingAmount ?: entry.amount)?.let(Amounts::format).orEmpty())}
    var slot by remember{mutableStateOf(entry.label?.substringBefore(" · ") ?: "Weitere Mahlzeit")}
    var mode by remember{mutableStateOf("Verzehr")}
    var calendar by remember{mutableStateOf(false)}
    var confirmed by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val n=runCatching{Amounts.parse(amount)}.getOrNull()
    val preview=entry.productVersionId?.let{MealStockPreviews.build(data.versions,data.batches,data.locations,it,n,today.toString(),today.toString())}
    fun run(action:suspend ()->Unit){
        busy=true;scope.launch{
            try{action();close()}catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message ?: "Vorgang nicht gespeichert."}finally{busy=false}
        }
    }
    C14Sheet(meal.name,{if(!busy)close()}){
        error?.let{C14Small(it)}
        C14Segments(listOf("Verzehr","Ändern","Entfernen"),mode){mode=it;confirmed=false}
        if(mode=="Entfernen"){
            C14Small("Nur die geplante Mahlzeit entfernen.")
            EGSheetFooter { C12PrimaryButton("Entfernen",{run{model.egChangeMeal(c14Key(),entry.id,null,null,null)}},enabled=!busy) }
        }else{
            if(mode=="Ändern"){
                C14Action(c14Date(date.toString()),icon=Icons.Outlined.CalendarToday){calendar=true}
                C14Picker("Mahlzeit",listOf("Frühstück","Mittagessen","Abendessen","Weitere Mahlzeit").map{it to it},slot){slot=it}
            }
            C14Field(if(mode=="Verzehr")"Tatsächlich gegessene Menge (${entry.unit.label})" else "Geplante Menge (${entry.unit.label})",amount,{amount=it;confirmed=false},true)
            if(mode=="Ändern")EGSheetFooter { C12PrimaryButton("Änderung speichern",{run{model.egChangeMeal(c14Key(),entry.id,date.toString(),n,slot)}},enabled=!busy&&n!=null&&date>=today) }
            else{
                C14Small(if(preview?.complete==true)"Passende freigegebene Bestände vorhanden" else "Nicht genug freigegebener Bestand")
                preview?.allocations.orEmpty().forEach{a->val b=data.batches.firstOrNull{it.batch.id==a.batchId}
                    C14Small("${b?.locationName ?: "Lager"} · ${Amounts.format(a.amount)} ${entry.unit.label}")
                }
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Diese Menge tatsächlich gegessen und der Planung zuordnen")}
                EGSheetFooter { C12PrimaryButton("Verzehr bestätigen",{run{model.egDirectEat(c14Key(),entry.id,requireNotNull(n),requireNotNull(preview).allocations.map{Allocation(it.batchId,it.amount)},true)}},
                    enabled=!busy&&confirmed&&preview?.complete==true&&n!=null&&meal.execution?.remainingAmount!=0L) }
            }
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if(calendar)C09DateDialog(date,{calendar=false},{date=it;calendar=false},minDate=today,title="Mahlzeit verschieben")
}
