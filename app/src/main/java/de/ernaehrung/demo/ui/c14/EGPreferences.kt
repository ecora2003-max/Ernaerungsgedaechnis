package de.ernaehrung.demo.ui.c14

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.c13.C13GeminiSettings
import kotlinx.coroutines.*

@Composable
internal fun EGPreferences(host:LocalDataViewModel,initialTab:String="Vorlieben"){
    val context=LocalContext.current
    val store=remember{C11RecipePreferenceStore(context)}
    val scope=rememberCoroutineScope()
    var tab by remember{mutableStateOf(initialTab)}
    var saved by remember{mutableStateOf<C11RecipePreferences?>(null)}
    var likes by remember{mutableStateOf("")}
    var dislikes by remember{mutableStateOf("")}
    var cuisine by remember{mutableStateOf("")}
    var minutes by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(retry){
        try{
            val p=withContext(Dispatchers.IO){store.read()}
            saved=p;likes=p.likes;dislikes=p.dislikes;cuisine=p.cuisine;minutes=p.maxMinutes?.toString().orEmpty()
        }catch(e:CancellationException){throw e}catch(e:Exception){notice="Vorlieben konnten nicht geladen werden."}
    }
    C14Segments(listOf("Vorlieben","Ausschlüsse","KI"),tab){tab=it}
    when(tab){
        "KI"->C13GeminiSettings()
        "Ausschlüsse"->EGRestrictions(host)
        else -> {
            C14Tile{
                C14Heading("Was magst du?")
                C14Small("Die Rezept-KI berücksichtigt diese Wünsche bei ihren Vorschlägen.")
                C14Field("Lieblingszutaten",likes,{if(it.length<=240)likes=it})
                C14Field("Mag ich nicht",dislikes,{if(it.length<=240)dislikes=it})
                C14Field("Lieblingsküche",cuisine,{if(it.length<=240)cuisine=it})
                C14Field("Gewünschte Höchstdauer in Minuten",minutes,{minutes=it},true)
                val draft=C11RecipePreferences(likes,dislikes,cuisine,minutes.toIntOrNull())
                C12PrimaryButton("Speichern",{
                    busy=true;scope.launch{
                        try{val ok=withContext(Dispatchers.IO){store.save(draft)}
                            if(ok){saved=draft;notice="Vorlieben gespeichert."}else notice="Nicht gespeichert."
                        }finally{busy=false}
                    }
                },enabled=!busy&&saved!=null&&draft.isValid()&&(minutes.isBlank()||minutes.toIntOrNull()!=null))
                if(saved==null)C14Action("Vorlieben erneut laden",icon=Icons.Outlined.Refresh){retry++}
                notice?.let{C14Small(it)}
            }
            C14Action("Allergien & Unverträglichkeiten","Verbindliche Ausschlüsse separat einstellen",Icons.Outlined.Info){tab="Ausschlüsse"}
        }
    }
}

@Composable
private fun EGRestrictions(host:LocalDataViewModel){
    val factory=remember(host){object:ViewModelProvider.Factory{
        @Suppress("UNCHECKED_CAST") override fun <T:ViewModel> create(modelClass:Class<T>):T=host.personalRestrictionEditor() as T
    }}
    val model:PersonalRestrictionViewModel=viewModel(key="eg-restrictions",factory=factory)
    val state by model.state.collectAsStateWithLifecycle()
    val saving by model.saveState.collectAsStateWithLifecycle()
    val data=state.snapshot
    var edit by remember{mutableStateOf(false)}
    var raw by remember{mutableStateOf("")}
    var base by remember{mutableStateOf<String?>(null)}
    var erase by remember{mutableStateOf(false)}
    var showHistory by remember{mutableStateOf(false)}
    LaunchedEffect(saving.outcome){if(saving.outcome!=null){edit=false;erase=false}}
    C14Tile{
        C14Heading("Allergien & Unverträglichkeiten")
        C14Small("Bestätigte Ausschlüsse werden bei Rezeptvorschlägen berücksichtigt. Zutatenkennzeichnung und Kreuzkontakte weiterhin prüfen.")
        if(state.readError)C14Action("Erneut laden",icon=Icons.Outlined.Refresh){model.retry()}
        if(data==null&&!state.readError)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(data!=null){
            C14Small(data.active?.rawText?.ifBlank{"Keine Ausschlüsse hinterlegt"} ?: "Keine Ausschlüsse hinterlegt")
            C14Action("Ausschlüsse bearbeiten",icon=Icons.Outlined.Edit,enabled=!saving.busy){
                model.clearResult();raw=data.latest?.rawText.orEmpty();base=data.latest?.id;edit=true
            }
            if(edit){
                val options=listOf("Soja" to "ALLERGEN:SOY","Milch" to "ALLERGEN:MILK","Ei" to "ALLERGEN:EGG","Erdnüsse" to "ALLERGEN:PEANUT","Fisch" to "ALLERGEN:FISH","Gluten" to "ALLERGEN:GLUTEN","Vegan" to "DIET:VEGAN","Vegetarisch" to "DIET:VEGETARIAN")
                    .filter{de.ernaehrung.demo.data.integration.RecipeDraftHostGate.isSupportedRestriction(it.second)}
                val tokens=raw.split(',').map(String::trim).filter(String::isNotBlank).toSet()
                options.forEach{(label,token)->
                    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(token in tokens,{on->raw=(if(on)tokens+token else tokens-token).joinToString(", ")},enabled=!saving.busy);Text(label)}
                }
                OutlinedTextField(raw,{raw=it},Modifier.fillMaxWidth(),label={Text("Weitere Ausschlusskennungen (optional)")},minLines=2)
                C12PrimaryButton("Ausschlüsse übernehmen",{
                    model.propose(c14Key(),PersonalRestrictionInput(base,raw,"Persönliche Ausschlüsse angepasst"))
                },enabled=!saving.busy&&base==data.latest?.id&&runCatching{PersonalRestrictionRules.tokens(raw)}.isSuccess)
            }
            data.latest?.takeIf{it.status==PersonalRestrictionRules.PROPOSED}?.let{proposal->
                C14Heading("Änderung bestätigen")
                C14Small(proposal.rawText?.ifBlank{"Keine Ausschlüsse mehr hinterlegt"}.orEmpty())
                C12PrimaryButton("Diese Ausschlüsse verwenden",{
                    model.confirm(c14Key(),proposal.id,data.versionBinding(proposal.id),true)
                },enabled=!saving.busy)
            }
            if(data.history.any{it.status!=PersonalRestrictionRules.ERASED}){
                C14Action("Vorgabenverlauf",icon=Icons.Outlined.History){showHistory=!showHistory}
                if(showHistory){
                    data.history.filter{it.status!=PersonalRestrictionRules.ERASED}.asReversed().forEach{row->C14Small("Fassung ${row.revision}: ${row.rawText.orEmpty()}")}
                    C14Action("Privaten Verlauf löschen",icon=Icons.Outlined.Delete,enabled=!saving.busy){erase=true}
                }
            }
        }
        saving.error?.let{C14Small(it)}
    }
    if(erase&&data!=null)C14Sheet("Privaten Verlauf löschen",{if(!saving.busy)erase=false}){
        C14Small("Eigene Ausschlusskennungen und Gründe werden gelöscht. Rezepte und Bestände bleiben erhalten.")
        EGSheetFooter { C12PrimaryButton("Ausschlüsse und Verlauf löschen",{model.erase(c14Key(),data.token,true)},enabled=!saving.busy) }
    }
}
