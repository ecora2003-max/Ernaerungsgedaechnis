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
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.*

private class EGIngredient(id:String?=null,amount:String="",val note:String?=null){
    var version by mutableStateOf(id)
    var quantity by mutableStateOf(amount)
}

@Composable
internal fun EGRecipeEditor(model:LocalDataViewModel,data:LocalDataState,versionId:String?,close:()->Unit,saved:(String)->Unit){
    val scope=rememberCoroutineScope()
    var old by remember{mutableStateOf<RecipeVersionEntity?>(null)}
    var loaded by remember{mutableStateOf(versionId==null)}
    var name by remember{mutableStateOf("")}
    var portions by remember{mutableStateOf("2")}
    var minutes by remember{mutableStateOf("")}
    var steps by remember{mutableStateOf("")}
    val lines=remember{mutableStateListOf<EGIngredient>()}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(versionId){
        if(versionId==null){lines.add(EGIngredient());return@LaunchedEffect}
        try{
            val (r,items)=requireNotNull(model.egRecipe(versionId)){"Rezeptfassung nicht gefunden."}
            old=r;name=r.name;portions=Amounts.format(r.yieldPortions);minutes=r.totalMinutes?.toString().orEmpty();steps=r.steps
            lines.addAll(items.map{EGIngredient(it.productVersionId,it.amount?.let(Amounts::format).orEmpty(),it.note)})
            loaded=true
        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}
    }
    val products=(data.catalog.map{it.version}+data.versions.filter{v->lines.any{it.version==v.id}}).distinctBy{it.id}.filter{it.source!=Source.DEMO}
    val n=runCatching{Amounts.parse(portions)}.getOrNull()
    val duration=minutes.toIntOrNull()
    val valid=loaded&&name.isNotBlank()&&n!=null&&steps.isNotBlank()&&(minutes.isBlank()||duration!=null&&duration>=0)&&
        lines.isNotEmpty()&&lines.all{l->products.any{it.id==l.version}&&(l.quantity.isBlank()||runCatching{Amounts.parse(l.quantity)}.isSuccess)}&&
        lines.map{it.version}.distinct().size==lines.size
    C14Sheet(if(versionId==null)"Eigenes Rezept" else "Rezept bearbeiten",{if(!busy)close()}){
        error?.let{C14Small(it)}
        if(!loaded){if(error==null)LinearProgressIndicator(Modifier.fillMaxWidth())}
        else {
            C14Field("Rezeptname",name,{name=it})
            C14Field("Portionen",portions,{portions=it},true)
            C14Field("Zubereitungszeit in Minuten (optional)",minutes,{minutes=it},true)
            C14Heading("Zutaten")
            lines.forEach{line->key(line){
                val product=products.firstOrNull{it.id==line.version}
                var query by remember{mutableStateOf("")}
                C14Tile{
                    Row(verticalAlignment=Alignment.CenterVertically){Text(product?.name ?: "Zutat wählen",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                        IconButton({lines.remove(line)},enabled=!busy){Icon(Icons.Outlined.Delete,"Zutat entfernen")}}
                    if(product==null)C14Field("Im Lebensmittelkatalog suchen",query,{query=it})
                    C14Picker("Lebensmittel wählen",products.filter{it.id==line.version||it.name.contains(query,true)}.take(50).map{it.id to "${it.name} · ${it.baseUnit.label}"},line.version){line.version=it;line.quantity=""}
                    C14Field("Menge (${product?.baseUnit?.label ?: "Einheit wählen"})",line.quantity,{line.quantity=it},true)
                }
            }}
            C14Action("Zutat hinzufügen",icon=Icons.Outlined.Add){lines.add(EGIngredient())}
            if(products.isEmpty())C14Small("Lege Lebensmittel zunächst im Bestand an oder speichere einen KI-Vorschlag.")
            OutlinedTextField(steps,{steps=it},Modifier.fillMaxWidth(),label={Text("Zubereitungsschritte")},minLines=4)
            EGSheetFooter { C12PrimaryButton("Rezept speichern",{
                busy=true;scope.launch{
                    try{
                        val result=model.egSaveRecipe(c14Key(),RecipeInput(name.trim(),requireNotNull(n),lines.map{RecipeItemInput(requireNotNull(it.version),it.quantity.takeIf(String::isNotBlank)?.let(Amounts::parse),it.note)},
                            steps,old?.storageInstructions,old?.safetySource,old?.mealPrep ?: false,
                            old?.activeMinutes?.takeIf{duration==null||it<=duration},duration,old?.portionWeightGrams),old)
                        saved(result)
                    }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message ?: "Rezept nicht gespeichert."}finally{busy=false}
                }
            },enabled=valid&&!busy) }
        }
    }
}
