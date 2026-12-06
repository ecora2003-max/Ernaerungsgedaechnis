package de.ernaehrung.demo.ui.c13

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.ai.*
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.c14.*
import de.ernaehrung.demo.ui.c09.planning.c10VisibleMeals
import de.ernaehrung.demo.ui.c09.recipes.c09FinderEntries
import de.ernaehrung.demo.ui.c09.recipes.c09FinderStock
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.math.BigInteger
import kotlinx.coroutines.*
import androidx.compose.ui.window.DialogProperties

internal enum class C13MealPickerPage { CHOICE, SAVED }
internal data class C13MealTarget(val day:LocalDate,val slot:String,val portions:Long,val week:Boolean)

internal class C13PlannerSession {
    var mealPickerPage by mutableStateOf<C13MealPickerPage?>(null)
    var chatMealTarget by mutableStateOf<C13MealTarget?>(null)
    var tab by mutableStateOf("Kalender")
    var request by mutableStateOf<String?>(null)
    var editVersion by mutableStateOf<String?>(null)
    var day by mutableStateOf(AppCalendar.today())
    var portions by mutableStateOf(2000L)
    var slot by mutableStateOf("Abendessen")
    var week by mutableStateOf(false)
    var focus by mutableStateOf<String?>(null)
    var composer by mutableStateOf("")
    var mode by mutableStateOf("Auf Basis meines Vorrats")
    var messages by mutableStateOf<List<C13Message>>(emptyList())
    var saved by mutableStateOf<Map<String,String>>(emptyMap())
    var notice by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    fun find(ctx: C09MealContext) {
        mealPickerPage=null;chatMealTarget=null
        day = LocalDate.parse(ctx.day); portions = ctx.portions; focus = ctx.productVersionId; tab = "Rezepte"
    }
}

private val dateShort = DateTimeFormatter.ofPattern("EEE, d. MMM", Locale.GERMANY)
private val dateLong = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMANY)
private val month = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.GERMANY)
private val dayNumber = DateTimeFormatter.ofPattern("d. MMM", Locale.GERMANY)
private val slots = listOf("Frühstück","Mittagessen","Abendessen","Weitere Mahlzeit")
private fun settings(context: Context) = context.getSharedPreferences("eg_c13_cloud_consent",Context.MODE_PRIVATE)
private fun slotOf(label: String?) = slots.firstOrNull { label?.startsWith("$it · ") == true } ?: "Weitere Mahlzeit"
private fun portionLabel(amount:Long) = "${Amounts.format(amount)} ${if(amount==1000L)"Portion" else "Portionen"}"

@Composable
internal fun C13GeminiSettings() {
    val context = LocalContext.current
    val store = remember { PrivateGeminiSettings.forApp(context) }
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(settings(context).getBoolean("enabled",false)) }
    var key by remember { mutableStateOf("") }
    var configured by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { configured = withContext(Dispatchers.IO) { runCatching { store.read().key != null }.getOrDefault(false) } }
    Text("Rezept-KI",fontSize=22.sp,fontWeight=FontWeight.Bold,color=C12Ink)
    Column(Modifier.fillMaxWidth().c12Glass().padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Gemini 3.5 Flash-Lite",fontWeight=FontWeight.SemiBold)
        Text("API-Schlüssel wird nur geschützt auf diesem Gerät gespeichert. Modell fest eingestellt.")
        OutlinedTextField(key,{key=it},label={Text(if(configured)"API-Schlüssel ersetzen" else "Gemini API-Schlüssel")},
            singleLine=true,visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier=Modifier.fillMaxWidth())
        if(key.isNotBlank()) C12PrimaryButton("Schlüssel speichern",{
            busy=true
            scope.launch { try { withContext(Dispatchers.IO){store.saveKey(key.trim())};configured=true;key="";notice="Schlüssel gespeichert."
                }catch(_:Exception){notice="Schlüssel konnte nicht gespeichert werden."}finally{busy=false} }
        },enabled=!busy)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(enabled,{ enabled=it;settings(context).edit().putBoolean("enabled",it).apply() })
            Text("KI-Chat aktivieren")
        }
        Text("Beim Senden gehen deine Nachricht, Vorratsdaten, Rezeptvorlieben und Ausschlüsse sowie relevante geladene Angebote an Google Gemini. Je nach Tarif entstehen API-Kosten. Du kannst diese Freigabe jederzeit widerrufen.",fontSize=13.sp,color=C12Muted)
        if(configured) TextButton({scope.launch {withContext(Dispatchers.IO){store.clear()};configured=false;enabled=false;settings(context).edit().putBoolean("enabled",false).apply()}}){Text("API-Schlüssel entfernen")}
        if(notice.isNotEmpty()) Text(notice)
    }
}

@Composable
private fun Segments(values: List<String>, current: String, onChange:(String)->Unit) {
    Row(Modifier.fillMaxWidth().c12Glass(shape=RoundedCornerShape(24.dp),raised=false).padding(4.dp)) {
        values.forEach { value ->
            Box(Modifier.weight(1f).heightIn(min=36.dp).background(if(current==value) C12Sage else Color.Transparent,RoundedCornerShape(18.dp))
                .selectable(current==value,role=Role.Tab){onChange(value)},contentAlignment=Alignment.Center){
                Text(value,fontSize=14.sp,color=C12Ink,fontWeight=if(current==value)FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun StockBadge(missing: Int?, label:String?=null) {
    val good=missing==0
    Box(Modifier.background(if(good)Color(0xFFDCEACF) else Color(0xFFFFEBCF),RoundedCornerShape(18.dp)).padding(horizontal=8.dp,vertical=4.dp)){
        Text(label?:when(missing){null->"Vorrat prüfen";0->"✓ Alles im Vorrat";1->"1 Zutat fehlt";else->"$missing Zutaten fehlen"},
            color=if(good)Color(0xFF30601E) else Color(0xFF895214),fontSize=11.sp,fontWeight=FontWeight.Medium)
    }
}

@Composable
private fun FoodSymbol(size: Int=72) {
    Box(Modifier.size(size.dp).c12Glass(C12Sage,RoundedCornerShape(12.dp),raised=false),contentAlignment=Alignment.Center){
        Icon(Icons.Outlined.RestaurantMenu,null,tint=C12Forest,modifier=Modifier.size((size/2).dp))
    }
}
private fun C13Recipe.missing(remaining: List<BatchRow>?, versions: List<ProductVersionEntity>, portions:Long=this.portions): List<C13Ingredient>? {
    if(remaining==null || ingredients.isEmpty() || this.portions<=0 || portions<=0)return null
    val catalog=versions.groupBy{it.productId}.values.map{it.maxBy{v->v.revision}}
    val result=mutableListOf<C13Ingredient>()
    val divisor=BigInteger.valueOf(this.portions)
    for(item in ingredients){
        val required=BigInteger.valueOf(item.amount).multiply(BigInteger.valueOf(portions)).add(divisor.subtract(BigInteger.ONE)).divide(divisor)
        if(required.signum()<=0 || required>BigInteger.valueOf(Amounts.MAX))return null
        val version=catalog.filter{it.source!=Source.DEMO && it.baseUnit==item.unit && it.name.equals(item.name,true)}.singleOrNull()
        val stock=if(version==null) BigInteger.ZERO else remaining.filter{it.batch.versionId==version.id}
            .fold(BigInteger.ZERO){sum,row->sum.add(BigInteger.valueOf(row.stockAmount))}
        val lack=required.subtract(stock)
        if(lack.signum()>0) {
            if(lack>BigInteger.valueOf(Amounts.MAX))return null
            result+=item.copy(amount=lack.longValueExact())
        }
    }
    return result
}

private fun entryMissing(result:PlannedEntryResult, report:PlanningReport):Int? {
    val relevant=if(result.entry.preparationEntryId!=null)report.entries.singleOrNull{it.entry.id==result.entry.preparationEntryId}?:return null else result
    if(relevant.demands.any{it.missing==null} || relevant.issues.any{it==PlanningIssue.UNKNOWN_AMOUNT || it==PlanningIssue.INVALID_REFERENCE})return null
    if(relevant.demands.isNotEmpty())return relevant.demands.count{(it.missing?:0)>0}
    return if(relevant.missingPortions==null)null else if(requireNotNull(relevant.missingPortions)>0)1 else 0
}

@Composable
internal fun C13PlanningScreen(model:LocalDataViewModel, session:C13PlannerSession, offers:LiveOffersViewModel,
    onShopping:()->Unit,onSettings:()->Unit) {
    val context=LocalContext.current
    val state by model.state.collectAsStateWithLifecycle()
    val personal by model.personalRestrictionState.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    val today=AppCalendar.today()
    val weekStart=session.day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val end=weekStart.plusDays(6)
    val weekData by remember(model,weekStart){model.watchFinderPlanning(weekStart.toString(),end.toString())}
        .collectAsStateWithLifecycle(initialValue=PlanningUiState())
    val allData by remember(model,today){model.watchFinderPlanning(today.toString(),"9999-12-31")}
        .collectAsStateWithLifecycle(initialValue=PlanningUiState())
    val report=weekData.report?.takeIf{it.startsOn==weekStart.toString()&&it.endsOn==end.toString()}
    val remaining=remember(state,allData.report,session.day){c09FinderStock(state,allData.report,session.day.toString(),today.toString())}
    val focusProduct=state.versions.firstOrNull{it.id==session.focus}
    val finder=remember(state,remaining,session.day,session.portions,focusProduct){
        val entries=c09FinderEntries(state,remaining,C09MealContext(session.day.toString(),session.portions))
        if(focusProduct==null)entries else {
            val versions=state.versions.filter{it.productId==focusProduct.productId}.map{it.id}.toSet()
            entries.filter{e->e.ingredients.any{it.productVersionId in versions}}
        }
    }
    var selectDate by remember{mutableStateOf(false)}
    var info by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf<C13Recipe?>(null)}
    var selectedVersion by remember{mutableStateOf<String?>(null)}
    var selectedMeal by remember{mutableStateOf<PlannedEntryEntity?>(null)}
    var selectedDirect by remember{mutableStateOf<PlannedEntryResult?>(null)}
    var cookVersion by remember{mutableStateOf<String?>(null)}
    var prepared by remember{mutableStateOf(false)}
    var preparedBatch by remember{mutableStateOf<String?>(null)}
    var edit by remember{mutableStateOf(false)}
    var editorVersion by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(session.request,session.editVersion){
        when(session.request){
            "prepared"->{selectedMeal=null;preparedBatch=null;prepared=true}
            "edit"->{editorVersion=session.editVersion;edit=true}
        }
        session.request=null;session.editVersion=null
    }
    var plan by remember{mutableStateOf(false)}
    var removeMeal by remember{mutableStateOf(false)}
    var detail by remember{mutableStateOf(false)}
    var shop by remember{mutableStateOf(false)}
    var query by remember{mutableStateOf("")}
    var filter by remember{mutableStateOf("Alle")}
    var localBusy by remember{mutableStateOf(false)}
    var pickerQuery by remember{mutableStateOf("")}
    var returnToPicker by remember{mutableStateOf(false)}
    val pickerPage=session.mealPickerPage
    DisposableEffect(session){onDispose{session.mealPickerPage=null}}
    BackHandler(enabled=pickerPage!=null){
        session.mealPickerPage=if(pickerPage==C13MealPickerPage.SAVED)C13MealPickerPage.CHOICE else null
    }
    val scroll=rememberScrollState()
    fun openRecipe(recipe: C13Recipe,version:String?,planning:Boolean,meal:PlannedEntryEntity?=null) {
        selectedMeal=meal
        returnToPicker=false
        if(session.tab=="KI-Chat" && meal==null)session.chatMealTarget?.let{target->
            session.day=target.day;session.slot=target.slot;session.portions=target.portions;session.week=target.week
        }
        selected=recipe; selectedVersion=version; plan=planning; detail=!planning;shop=false;removeMeal=false;session.notice=null
        if(meal!=null){session.day=LocalDate.parse(meal.date);session.portions=meal.amount ?: recipe.portions;session.slot=slotOf(meal.label)}
    }
    fun fromEntry(entry:RecipeLibraryEntry):C13Recipe=C13Recipe(id=entry.recipe.id,title=entry.recipe.name,portions=entry.recipe.yieldPortions,
        minutes=entry.recipe.totalMinutes,ingredients=entry.ingredients.mapIndexedNotNull{i,line->line.amount?.let{C13Ingredient(entry.ingredientNames[i],it,line.unit)}},steps=entry.recipe.steps)
    fun start(day:LocalDate,slot:String) {
        if(day<today||localBusy)return
        session.day=day;session.slot=slot;session.tab="Kalender";session.focus=null;session.notice=null
        pickerQuery="";returnToPicker=false
        session.mealPickerPage=C13MealPickerPage.CHOICE
    }
    fun openMealChat() {
        session.chatMealTarget=C13MealTarget(session.day,session.slot,session.portions,session.week)
        session.mealPickerPage=null;session.tab="KI-Chat";session.notice=null
        // Opening the chat does not send anything or delete the current conversation.
    }
    fun switchTab(tab:String) {
        session.mealPickerPage=null;session.tab=tab;session.notice=null
        if(tab=="KI-Chat")session.chatMealTarget?.let{target->
            session.day=target.day;session.slot=target.slot;session.portions=target.portions;session.week=target.week
        }
    }
    fun save(recipe:C13Recipe,after:(String)->Unit={}) {
        if(localBusy)return
        localBusy=true;session.notice=null
        scope.launch {try{
            val version=session.saved[recipe.id]?:model.saveC13Recipe("c13-recipe-${recipe.id}",recipe)
            session.saved=session.saved+(recipe.id to version);session.notice="Rezept gespeichert";after(version)
        }catch(e:Exception){if(e is CancellationException)throw e;session.notice="Rezept konnte nicht gespeichert werden."}finally{localBusy=false}}
    }
    fun send(text:String) {
        val user=text.trim();if(user.isEmpty()||session.busy)return
        if(!settings(context).getBoolean("enabled",false)){session.notice="Rezept-KI einmalig unter Vorlieben einrichten.";return}
        if(state.loading||state.error!=null||personal.readError||personal.snapshot==null){session.notice="Vorrat oder Vorlieben werden noch geladen.";return}
        session.busy=true;session.notice=null;session.composer=""
        session.messages=session.messages+C13Message(true,user)
        val sent=session.messages
        val sentMode=session.mode
        val sentTarget=session.chatMealTarget
        val sentPortions=sentTarget?.portions ?: session.portions
        val sentMeal=sentTarget?.let{"Geplante Mahlzeit: ${it.slot} am ${it.day.format(dateLong)} (${it.day})\n"}.orEmpty()
        val sentFocus=focusProduct?.name?.let{"Gewünschte Zutat aus dem Bestandsbereich: "+it+"\n"}.orEmpty()
        val sentOffers=offers.c13OfferContext()
        val sentRestrictions=personal.snapshot?.tokens.orEmpty().joinToString()
        scope.launch {
            try {
                val answer=withContext(Dispatchers.IO) {
                    val key=PrivateGeminiSettings.forApp(context).read().key?:error("Schlüssel fehlt")
                    val pref=C11RecipePreferenceStore(context).read()
                    val stocks=remaining?.filter{it.stockAmount>0}?.groupBy{it.productName to it.unit}?.entries?.take(160)?.joinToString("\n"){(k,v)->
                        "${k.first}: ${Amounts.format(v.sumOf{it.stockAmount})} ${k.second.label}; MHD ${v.mapNotNull{it.batch.bestBefore}.minOrNull()?:"unbekannt"}"
                    }?:"Vorratsmengen aktuell nicht sicher bestimmbar."
                    val local="${sentMeal}${sentFocus}Modus: ${sentMode}\nPortionen: ${Amounts.format(sentPortions)}\nVorlieben: ${pref.likes}; Abneigungen: ${pref.dislikes}; Küche: ${pref.cuisine}; Zeitwunsch: ${pref.maxMinutes?:"offen"}\nVerbindliche Ausschlüsse: $sentRestrictions\nVerfügbarer Vorrat:\n$stocks\nAktuelle freigegebene Angebote (nur ergänzend):\n$sentOffers"
                    withTimeout(120000){GeminiCloudClient().chat(key,"models/gemini-3.5-flash-lite",local,sent)}
                }
                session.messages=session.messages+c13Decode(answer)
            }catch(e:Exception){if(e is CancellationException && e !is TimeoutCancellationException)throw e
                session.messages=session.messages.dropLast(1);session.composer=user
                session.notice="Gemini konnte nicht antworten. Prüfe Internet, API-Schlüssel oder Kontingent."
            }finally{session.busy=false}
        }
    }
    LaunchedEffect(session.messages.size,session.busy,session.tab) { if(session.tab=="KI-Chat"){withFrameNanos{};scroll.animateScrollTo(scroll.maxValue)} }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()
        .padding(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Segments(listOf("Kalender","Rezepte","KI-Chat"),session.tab,::switchTab)
        if(session.tab!="Kalender"&&focusProduct!=null){
            Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(start=12.dp,end=3.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Outlined.Inventory2,null,tint=C12Forest,modifier=Modifier.size(20.dp))
                Text("Mit "+focusProduct.name,Modifier.weight(1f).padding(horizontal=8.dp),fontSize=14.sp,color=C12Ink)
                IconButton({session.focus=null},enabled=!session.busy){Icon(Icons.Outlined.Close,"Zutatenfilter entfernen",tint=C12Forest)}
            }
        }
        if(session.tab=="KI-Chat"){
            session.chatMealTarget?.let{target->
                Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(start=12.dp,end=3.dp,top=2.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Outlined.CalendarToday,null,tint=C12Forest,modifier=Modifier.size(20.dp))
                    Text("${target.day.format(dateShort)} · ${target.slot} · ${portionLabel(target.portions)}",
                        Modifier.weight(1f).padding(horizontal=8.dp),fontSize=13.sp,color=C12Ink)
                    IconButton({session.chatMealTarget=null},enabled=!session.busy){Icon(Icons.Outlined.Close,"Planungsbezug entfernen",tint=C12Forest,modifier=Modifier.size(19.dp))}
                }
            }
            Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable{info=true}.padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(if(remaining!=null)Icons.Filled.CheckCircle else Icons.Outlined.Info,null,tint=if(remaining!=null)Color(0xFF649340)else C12Muted,modifier=Modifier.size(20.dp))
                Text(if(remaining==null)"Vorrat wird geprüft" else if(session.messages.any{!it.user})"Vorrat & Vorlieben berücksichtigt" else "Vorrat & Vorlieben bereit",Modifier.weight(1f).padding(horizontal=8.dp),fontSize=13.sp,color=C12Ink)
                Icon(Icons.Outlined.Info,"Information",tint=C12Forest,modifier=Modifier.size(20.dp))
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(if(session.tab=="KI-Chat")scroll else rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            when(session.tab){
                "Kalender" -> {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(session.day.format(month),Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.Bold,color=C12Ink)
                        IconButton({selectDate=true}){Icon(Icons.Outlined.CalendarToday,"Datum wählen",tint=C12Forest)}
                    }
                    Segments(listOf("Tag","Woche"),if(session.week)"Woche"else"Tag"){session.week=it=="Woche"}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        IconButton({session.day=session.day.minusWeeks(1)}){Icon(Icons.Outlined.ChevronLeft,"Vorherige Woche")}
                        Text("${weekStart.format(dayNumber)} – ${end.format(dayNumber)}",Modifier.weight(1f),fontWeight=FontWeight.SemiBold,color=C12Ink,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                        IconButton({session.day=session.day.plusWeeks(1)}){Icon(Icons.Outlined.ChevronRight,"Nächste Woche")}
                    }
                    val entries=report?.let{c10VisibleMeals(it.entries)}.orEmpty()
                    if(report==null) Text(weekData.error?:"Planung lädt …",color=C12Muted)
                    if(!session.week){
                        Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(4.dp).selectableGroup()){
                            (0L..6L).map(weekStart::plusDays).forEach{d->
                                val isSelected=d==session.day
                                Column(Modifier.weight(1f).selectable(selected=isSelected,role=Role.RadioButton){session.day=d}
                                    .padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    Text(d.format(DateTimeFormatter.ofPattern("EE",Locale.GERMANY)),fontSize=11.sp,color=C12Ink)
                                    Box(Modifier.size(30.dp).background(if(isSelected)C12Sage else Color.Transparent,CircleShape),
                                        contentAlignment=Alignment.Center){
                                        Text(d.dayOfMonth.toString(),fontWeight=if(isSelected)FontWeight.Bold else FontWeight.Medium,color=C12Ink)
                                    }
                                    Text(if(entries.any{it.entry.date==d.toString()})"•" else " ",color=C12Forest)
                                }
                            }
                        }
                        Text(session.day.format(dateLong),fontSize=20.sp,fontWeight=FontWeight.Bold,color=C12Ink)
                        val dayEntries=entries.filter{it.entry.date==session.day.toString()}
                        slots.forEach{slot->
                            val meals=dayEntries.filter{slotOf(it.entry.label)==slot}
                            if(slot!="Weitere Mahlzeit"||meals.isNotEmpty()){
                                Text(slot,fontWeight=FontWeight.SemiBold,color=C12Ink)
                                meals.forEach{meal->C13MealRow(meal,report,state){
                                    val id=meal.entry.recipeVersionId ?: report?.entries?.firstOrNull{it.entry.id==meal.entry.preparationEntryId}?.entry?.recipeVersionId
                                    if(id!=null)scope.launch{
                                        try{
                                            val (r,items)=requireNotNull(model.egRecipe(id))
                                            val ingredients=items.mapNotNull{line->line.amount?.let{C13Ingredient(state.versions.firstOrNull{v->v.id==line.productVersionId}?.name ?: "Zutat",it,line.unit)}}
                                            openRecipe(C13Recipe(id=r.id,title=r.name,portions=r.yieldPortions,minutes=r.totalMinutes,ingredients=ingredients,steps=r.steps),r.id,false,meal.entry)
                                        }catch(e:CancellationException){throw e}catch(e:Exception){session.notice="Rezeptfassung konnte nicht geladen werden."}
                                    }else selectedDirect=meal
                                }}
                                if(session.day>=today) Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable{start(session.day,slot)}.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                    Icon(Icons.Outlined.Add,null,tint=C12Forest);Spacer(Modifier.width(10.dp));Text("Mahlzeit einplanen",color=C12Forest)
                                }
                            }
                        }
                    }else{
                        (0L..6L).map(weekStart::plusDays).forEach{d->
                            val meals=entries.filter{it.entry.date==d.toString()}
                            val nextSlot=listOf("Abendessen","Mittagessen","Frühstück").firstOrNull{slot->
                                meals.none{slotOf(it.entry.label)==slot}
                            } ?: "Weitere Mahlzeit"
                            Row(Modifier.fillMaxWidth().c12Glass(if(d==session.day)C12Sage else C12Cream,raised=false)
                                .clickable{
                                    if(meals.isEmpty()&&d>=today)start(d,nextSlot)
                                    else {session.day=d;session.week=false}
                                }.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.width(48.dp),horizontalAlignment=Alignment.CenterHorizontally){Text(d.format(DateTimeFormatter.ofPattern("EE",Locale.GERMANY)),fontSize=12.sp);Text(d.dayOfMonth.toString(),fontWeight=FontWeight.Bold)}
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                    if(meals.isEmpty())Text(if(d>=today)"+ Mahlzeit" else "Keine Mahlzeit",color=if(d>=today)C12Forest else C12Muted)
                                    meals.forEach{meal->Row(verticalAlignment=Alignment.CenterVertically){Text(meal.entry.label?.substringAfter(" · ") ?: meal.name,Modifier.weight(1f),fontSize=13.sp,fontWeight=FontWeight.Medium);StockBadge(report?.let{entryMissing(meal,it)})}}
                                    if(meals.isNotEmpty()&&d>=today)Row(Modifier.fillMaxWidth().heightIn(min=40.dp)
                                        .clickable(role=Role.Button){start(d,nextSlot)},verticalAlignment=Alignment.CenterVertically){
                                        Icon(Icons.Outlined.Add,null,tint=C12Forest,modifier=Modifier.size(20.dp))
                                        Text("Mahlzeit",Modifier.padding(start=5.dp),color=C12Forest,fontWeight=FontWeight.Medium)
                                    }
                                }
                            }
                        }
                    }
                    val short=report?.shopping?.count{it.knownMissing>0}?:0
                    if(short>0||report?.hasUnknownRequirements==true) Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable{
                        val from=maxOf(today,weekStart)
                        if(end>=from){model.showShopping(from.toString(),java.time.temporal.ChronoUnit.DAYS.between(from,end)+1,today.toString(),null);onShopping()}
                        else session.notice="Diese Woche liegt in der Vergangenheit."
                    }.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.ShoppingCart,null,tint=C12Forest);Text(if(short>0)"Wocheneinkauf · $short Zutaten fehlen" else "Wocheneinkauf prüfen",Modifier.weight(1f).padding(horizontal=8.dp),fontWeight=FontWeight.Medium);Icon(Icons.Outlined.ChevronRight,null)
                    }
                }
                "Rezepte"->{
                    Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable{selectDate=true}.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.CalendarToday,null,tint=C12Forest);Text("${session.day.format(dateShort)} · ${portionLabel(session.portions)}",Modifier.weight(1f).padding(horizontal=8.dp));Icon(Icons.Outlined.Edit,null,tint=C12Forest)
                    }
                    Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.Search,null,tint=C12Forest);BasicTextField(query,{query=it},Modifier.weight(1f).padding(start=8.dp),singleLine=true,textStyle=MaterialTheme.typography.bodyLarge.copy(color=C12Ink),cursorBrush=SolidColor(C12Forest),decorationBox={inner->Box{if(query.isEmpty())Text("Rezept oder Zutat suchen",color=C12Muted);inner()}})
                    }
                    Segments(listOf("Alle","Aus Vorrat","Bald verbrauchen"),filter){filter=it}
                    Text("Meine Rezepte",fontSize=21.sp,fontWeight=FontWeight.Bold,color=C12Ink)
                    val expiring=state.batches.filter{b->listOfNotNull(b.batch.bestBefore,b.batch.useBy).any{it in today.toString()..today.plusDays(3).toString()}}.map{it.batch.id}.toSet()
                    val visible=finder.filter{e->(query.isBlank()||e.recipe.name.contains(query,true)||e.ingredientNames.any{it.contains(query,true)})&&(filter!="Aus Vorrat"||e.stock.complete)&&(filter!="Bald verbrauchen"||e.stock.allocations.any{it.batchId in expiring})}
                    if(visible.isEmpty()){
                        Column(Modifier.fillMaxWidth().padding(vertical=25.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                            Icon(Icons.Outlined.MenuBook,null,tint=C12Forest,modifier=Modifier.size(62.dp))
                            Text(if(state.recipes.isEmpty())"Noch keine Rezepte gespeichert" else "Keine passenden Rezepte",fontWeight=FontWeight.Bold)
                            Text("Entdecke neue Gerichte im KI-Chat.",color=C12Muted)
                            C12PrimaryButton("Mit KI Ideen finden",{session.chatMealTarget=null;switchTab("KI-Chat")})
                        }
                    }
                    visible.forEach{e->val recipe=fromEntry(e);val missing=if(e.stock.issue!=null||e.stock.ingredients.any{it.stock.missing==null})null else e.stock.ingredients.count{(it.stock.missing?:0)>0}
                        Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(9.dp),verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).clickable{openRecipe(recipe,e.recipe.id,false)},verticalAlignment=Alignment.CenterVertically){
                                FoodSymbol(65);Column(Modifier.weight(1f).padding(start=10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                    Text(recipe.title,fontWeight=FontWeight.Bold,color=C12Ink);recipe.minutes?.let{Text("$it Min.",fontSize=12.sp,color=C12Muted)};StockBadge(missing)
                                }
                            }
                            IconButton({openRecipe(recipe,e.recipe.id,true)}){Icon(Icons.Outlined.Add,"Einplanen",tint=C12Forest)}
                        }
                    }
                    if(visible.isNotEmpty()) C12PrimaryButton("Mit KI neue Ideen finden",{session.chatMealTarget=null;switchTab("KI-Chat")})
                    C14Action("Eigenes Rezept erstellen",icon=Icons.Outlined.Add){editorVersion=null;edit=true}
                    C14Action("Vorbereitete Portionen",icon=Icons.Outlined.RestaurantMenu){selectedMeal=null;preparedBatch=null;prepared=true}
                }
                else->{
                    if(session.messages.isEmpty()){
                        Text("Wie möchtest du heute kochen?",Modifier.c12Glass(raised=false).padding(13.dp),fontSize=16.sp,color=C12Ink)
                        listOf("Nur aus meinem Vorrat" to "Ohne Einkauf","Auf Basis meines Vorrats" to "Vorhandenes sinnvoll ergänzen","Freie Rezeptideen" to "Neue Gerichte entdecken").forEachIndexed{i,(title,sub)->
                            Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable{session.mode=title;send(title)}.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                Icon(listOf(Icons.Outlined.Inventory2,Icons.Outlined.AutoAwesome,Icons.Outlined.RestaurantMenu)[i],null,tint=C12Forest,modifier=Modifier.size(29.dp))
                                Column(Modifier.weight(1f).padding(horizontal=12.dp)){Text(title,fontWeight=FontWeight.Bold,color=C12Ink);Text(sub,fontSize=13.sp,color=C12Muted)}
                                Icon(Icons.Outlined.ChevronRight,null,tint=C12Forest)
                            }
                        }
                    }
                    session.messages.forEach{message->
                        Box(Modifier.fillMaxWidth(),contentAlignment=if(message.user)Alignment.CenterEnd else Alignment.CenterStart){
                            Text(message.text,Modifier.widthIn(max=320.dp).c12Glass(if(message.user)C12Sage else C12Cream,raised=false).padding(12.dp),color=C12Ink,fontSize=15.sp)
                        }
                        message.recipe?.let{recipe->
                            val missing=recipe.missing(remaining,state.versions)
                            Column(Modifier.fillMaxWidth().c12Glass(raised=false).padding(12.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){FoodSymbol(78);Column(Modifier.weight(1f).padding(start=10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){Text(recipe.title,fontSize=18.sp,fontWeight=FontWeight.Bold,color=C12Ink);Text(listOfNotNull(recipe.minutes?.let{"$it Min."},"${Amounts.format(recipe.portions)} Portionen").joinToString(" · "),fontSize=13.sp,color=C12Muted);StockBadge(missing?.size)}}
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    GlassOutlinedButton({openRecipe(recipe,session.saved[recipe.id],false)},Modifier.weight(1f)){Text("Rezept ansehen",fontSize=12.sp)}
                                    GlassOutlinedButton({save(recipe)},Modifier.weight(1f),enabled=!localBusy&&session.saved[recipe.id]==null){Text(if(session.saved[recipe.id]!=null)"Gespeichert" else "Speichern",fontSize=12.sp)}
                                }
                                C12PrimaryButton("Einplanen",{openRecipe(recipe,session.saved[recipe.id],true)},enabled=!localBusy)
                            }
                            if(!missing.isNullOrEmpty()) Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable(enabled=!localBusy){
                                localBusy=true;scope.launch{try{model.addC13Shopping(missing);session.notice="Einkaufsliste ergänzt."}catch(e:Exception){if(e is CancellationException)throw e;session.notice="Einkaufsliste konnte nicht ergänzt werden."}finally{localBusy=false}}
                            }.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                                Icon(Icons.Outlined.ShoppingCart,null,tint=C12Forest);Column(Modifier.weight(1f).padding(horizontal=8.dp)){Text("Fehlende Zutaten hinzufügen",fontWeight=FontWeight.Bold);Text(missing.joinToString(" · "){it.name},fontSize=12.sp,color=C12Muted)};Icon(Icons.Outlined.ChevronRight,null)
                            }
                        }
                    }
                    if(session.busy) Row(verticalAlignment=Alignment.CenterVertically){CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp);Text("  Gemini antwortet …",color=C12Muted)}
                }
            }
        }
        session.notice?.let{Text(it,color=C12Muted,fontSize=13.sp);if(it.contains("einrichten"))TextButton(onSettings){Text("Vorlieben & KI öffnen")}}
        if(session.tab=="KI-Chat") Row(Modifier.fillMaxWidth().c12Glass(shape=RoundedCornerShape(28.dp),raised=false).padding(start=14.dp,end=5.dp,top=5.dp,bottom=5.dp),verticalAlignment=Alignment.CenterVertically){
            BasicTextField(session.composer,{if(it.length<=6000)session.composer=it},Modifier.weight(1f),enabled=!session.busy,textStyle=MaterialTheme.typography.bodyLarge.copy(color=C12Ink),cursorBrush=SolidColor(C12Forest),decorationBox={inner->Box{if(session.composer.isEmpty())Text("Nachricht schreiben …",color=C12Muted);inner()}})
            IconButton({send(session.composer)},Modifier.background(if(session.composer.isNotBlank())C12Forest else C12Muted.copy(alpha=.45f),CircleShape),enabled=!session.busy&&session.composer.isNotBlank()){Icon(Icons.Outlined.Send,"Senden",tint=Color.White)}
        }
    }
        if(pickerPage!=null) C13MealChoiceSheet(
            page=pickerPage, day=session.day, slot=session.slot, portions=session.portions,
            chooseSlot=session.week, onSlot={session.slot=it},
            entries=finder, loading=state.loading, readError=state.error,
            query=pickerQuery, onQuery={pickerQuery=it},
            onSaved={session.mealPickerPage=C13MealPickerPage.SAVED},
            onChat=::openMealChat, onBack={session.mealPickerPage=C13MealPickerPage.CHOICE},
            onClose={session.mealPickerPage=null},
            onRecipe={entry->
                session.mealPickerPage=null
                openRecipe(fromEntry(entry),entry.recipe.id,true)
                returnToPicker=true
            }
        )
    }
    if(info) C12FinderDialog("Rezeptchat",{info=false}){
        Text("Gemini 3.5 Flash-Lite · Vorrat und Vorlieben werden beim Senden nach deiner Freigabe berücksichtigt. Angebote ergänzen nur passende Ideen.")
        GlassOutlinedButton({info=false;onSettings()},Modifier.fillMaxWidth()){Text("Vorlieben & KI-Einstellungen")}
        EGSheetFooter { C12PrimaryButton("Neuer Chat",{session.messages=emptyList();session.composer="";session.notice=null;info=false},enabled=!session.busy) }
    }
    selected?.let{recipe->
        if(detail) C12FinderDialog(recipe.title,{detail=false;selected=null}){
            Text("${Amounts.format(recipe.portions)} Portionen"+(recipe.minutes?.let{" · $it Min."}?:""))
            Text("Zutaten",fontWeight=FontWeight.Bold)
            recipe.ingredients.forEach{Text("${it.name} · ${Amounts.format(it.amount)} ${it.unit.label}")}
            Text("Zubereitung",fontWeight=FontWeight.Bold);Text(recipe.steps)
            if(selectedVersion==null)GlasSave(recipe,localBusy){save(recipe){selectedVersion=it}}
            if(selectedMeal==null)EGSheetFooter { C12PrimaryButton("Einplanen",{detail=false;plan=true}) }
            else {
                C14Action("Mahlzeit ändern",icon=Icons.Outlined.Edit){detail=false;plan=true}
                C14Action("Mahlzeit entfernen",icon=Icons.Outlined.Delete){detail=false;removeMeal=true}
            }
            selectedVersion?.let { version ->
                val meal=selectedMeal
                val result=report?.entries?.firstOrNull{it.entry.id==meal?.id}
                val prep=report?.entries?.firstOrNull{it.entry.id==meal?.preparationEntryId}
                val alreadyCooked=prep?.execution?.remainingAmount==0L || result?.execution?.remainingAmount==0L
                C14Action(if(alreadyCooked)"Vorbereitete Portionen ansehen" else "Zubereiten",icon=Icons.Outlined.RestaurantMenu){
                    detail=false
                    if(alreadyCooked){preparedBatch=null;prepared=true}else cookVersion=version
                }
                if(meal==null)C14Action("Rezept bearbeiten",icon=Icons.Outlined.Edit){detail=false;editorVersion=version;edit=true}
            }
        }
        if(removeMeal)C14Sheet("Mahlzeit entfernen",{if(!localBusy){removeMeal=false;selected=null}}){
            C14Small("Nur die geplante Mahlzeit wird entfernt. Tatsächliche Buchungen bleiben erhalten.")
            EGSheetFooter { C12PrimaryButton("Mahlzeit entfernen",{
                val id=selectedMeal?.id ?: return@C12PrimaryButton
                localBusy=true;scope.launch{
                    try{model.egChangeMeal(UUID.randomUUID().toString(),id,null,null,null);removeMeal=false;selected=null;session.notice="Mahlzeit entfernt."}
                    catch(e:CancellationException){throw e}catch(e:Exception){session.notice=e.message ?: "Mahlzeit konnte nicht entfernt werden."}
                    finally{localBusy=false}
                }
            },enabled=!localBusy) }
            session.notice?.let{C14Small(it)}
        }
        if(plan) {
            val existing = selectedMeal
            C13PlanSheet(
                if(existing==null)"Mahlzeit einplanen" else "Mahlzeit ändern",
                {if(!localBusy){
                    plan=false;selected=null
                    if(returnToPicker){returnToPicker=false;session.mealPickerPage=C13MealPickerPage.SAVED}
                }},
                canClose=!localBusy,
                footer={
                    session.notice?.let{Text(it,color=C12Muted,fontSize=13.sp,maxLines=3)}
                    if(localBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    C12PrimaryButton(if(existing==null)"Einplanen" else "Änderung speichern",{
                        if(!localBusy) {
                            val day=session.day.toString()
                            val portions=session.portions
                            val slot=session.slot
                            val includeShopping=shop
                            localBusy=true;session.notice=null
                            scope.launch {
                                try {
                                    val version=selectedVersion?:session.saved[recipe.id]?:model.saveC13Recipe("c13-recipe-${recipe.id}",recipe)
                                    session.saved=session.saved+(recipe.id to version)
                                    selectedVersion=version
                                    val key=UUID.randomUUID().toString()
                                    if(existing==null)model.planC13Meal(key,version,day,portions,slot)
                                    else model.egChangeMeal(key,existing.id,day,portions,slot)
                                    // The plan is committed. Never report a shopping error as a failed meal.
                                    plan=false;selected=null;returnToPicker=false;session.mealPickerPage=null
                                    // Preserve the originating day/week view after a successful save.
                                    if(session.tab=="KI-Chat")session.chatMealTarget=null
                                    session.tab="Kalender"
                                    session.notice=if(existing==null)"Mahlzeit eingeplant." else "Mahlzeit geändert."
                                    if(includeShopping) {
                                        try {
                                            val unresolved=model.egIncludePlannedShopping(day)
                                            session.notice=if(unresolved)"Mahlzeit gespeichert. Einkaufsliste ergänzt; einzelne Mengen noch offen."
                                                else "Mahlzeit gespeichert. Einkaufsliste aktualisiert."
                                        } catch(e:CancellationException){throw e}
                                        catch(_:Exception){session.notice="Mahlzeit gespeichert. Einkaufsliste konnte noch nicht aktualisiert werden – im Einkauf erneut öffnen."}
                                    }
                                }catch(e:CancellationException){throw e}
                                catch(e:Exception){session.notice=e.message ?: "Mahlzeit konnte nicht eingeplant werden."}
                                finally{localBusy=false}
                            }
                        }
                    },enabled=!localBusy&&session.day>=today&&session.portions>0)
                }
            ){
                Row(verticalAlignment=Alignment.CenterVertically){FoodSymbol(52);Text(recipe.title,Modifier.weight(1f).padding(start=10.dp),fontWeight=FontWeight.Bold)}
                C14Action(session.day.format(dateShort),icon=Icons.Outlined.CalendarToday,enabled=!localBusy){selectDate=true}
                C14MealSlotPicker(slots,session.slot,!localBusy){session.slot=it}
                Row(Modifier.fillMaxWidth().c12Glass(raised=false).padding(5.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton({if(session.portions>1000)session.portions-=1000},enabled=!localBusy){Icon(Icons.Outlined.Remove,"Weniger")}
                    Text(portionLabel(session.portions),Modifier.weight(1f),textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    IconButton({if(session.portions<100000)session.portions+=1000},enabled=!localBusy){Icon(Icons.Outlined.Add,"Mehr")}
                }
                val missing=recipe.missing(remaining,state.versions,session.portions)
                StockBadge(missing?.size)
                if(missing==null||missing.isNotEmpty()){
                    Text("Auch mit fehlenden Zutaten einplanbar.",fontSize=13.sp,color=C12Muted)
                }
                if(existing==null) {
                    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(shop,{shop=it},enabled=!localBusy);Text("Zur Einkaufsliste hinzufügen")}
                    if(shop)Text("Der Einkaufszeitraum wird bei Bedarf angepasst.",fontSize=12.sp,color=C12Muted)
                }
            }
        }
    }
    selectedDirect?.let{entry->EGDirectMealSheet(model,state,entry){selectedDirect=null}}
    cookVersion?.let{version->
        EGCookSheet(model,state,version,selectedMeal?.amount ?: selected?.portions ?: session.portions,selectedMeal,
            {cookVersion=null;selected=null}){batch->cookVersion=null;preparedBatch=batch;prepared=true}
    }
    if(prepared) EGPreparedSheet(model,state,preparedBatch,selectedMeal){prepared=false;preparedBatch=null;selectedMeal=null;selected=null}
    if(edit) EGRecipeEditor(model,state,editorVersion,{edit=false;editorVersion=null}){edit=false;editorVersion=null;session.notice="Rezept gespeichert.";session.tab="Rezepte"}
    if(selectDate) C09DateDialog(session.day,{selectDate=false},{session.day=it;selectDate=false},title="Datum wählen")
}
/** One floating picker preserves the calendar and swaps the choice/list in place. */
@Composable
private fun C13MealChoiceSheet(
    page:C13MealPickerPage, day:LocalDate, slot:String, portions:Long,
    chooseSlot:Boolean, onSlot:(String)->Unit,
    entries:List<RecipeLibraryEntry>, loading:Boolean, readError:String?,
    query:String, onQuery:(String)->Unit,
    onSaved:()->Unit, onChat:()->Unit, onBack:()->Unit, onClose:()->Unit,
    onRecipe:(RecipeLibraryEntry)->Unit,
) {
    val focusManager=LocalFocusManager.current
    fun leave(action:()->Unit){focusManager.clearFocus();action()}
    var slotMenu by remember{mutableStateOf(false)}
    val savedPage=page==C13MealPickerPage.SAVED
    val visible=remember(entries,query){entries.filter { entry->
        query.isBlank()||entry.recipe.name.contains(query.trim(),ignoreCase=true)||
            entry.ingredientNames.any{it.contains(query.trim(),ignoreCase=true)}
    }}
    EGFloatingSheet(
        title=if(savedPage)"Gespeicherte Rezepte" else "Mahlzeit einplanen",
        close={leave(onClose)},
        modifier=Modifier.testTag(if(savedPage)"eg_meal_picker_saved" else "eg_meal_picker_choice"),
        onBack=if(savedPage) ({leave(onBack)}) else null,
        scrollBody=!savedPage,
    ) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Icon(Icons.Outlined.RestaurantMenu,null,tint=C12Forest,modifier=Modifier.size(19.dp))
                    Box(Modifier.weight(1f)){
                        Row(Modifier.then(if(chooseSlot)Modifier.clickable{slotMenu=true} else Modifier),
                            verticalAlignment=Alignment.CenterVertically){
                            Text("${day.format(dateShort)} · $slot",Modifier.weight(1f,fill=false),
                                fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=C12Ink)
                            if(chooseSlot)Icon(Icons.Outlined.ArrowDropDown,"Mahlzeitenart ändern",tint=C12Forest,modifier=Modifier.size(18.dp))
                        }
                        GlassDropdownMenu(expanded=slotMenu,onDismissRequest={slotMenu=false}){
                            slots.forEach{value->GlassMenuItem(text={Text(value)},onClick={onSlot(value);slotMenu=false})}
                        }
                    }
                    if(!savedPage)Row(Modifier.c12Glass(raised=false,shape=RoundedCornerShape(20.dp)).padding(horizontal=9.dp,vertical=7.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        Icon(Icons.Outlined.PeopleOutline,null,tint=C12Forest,modifier=Modifier.size(17.dp))
                        Text(portionLabel(portions),fontSize=12.sp,color=C12Ink)
                    }
                }
                if(!savedPage){
                    C13PickerAction("Gespeicherte Rezepte","Aus deinen Rezepten auswählen",Icons.Outlined.MenuBook,onSaved)
                    C13PickerAction("Mit KI ein Rezept finden","Neue Ideen für deine Mahlzeit",Icons.Outlined.AutoAwesome,{leave(onChat)})
                }else{
                    Row(Modifier.fillMaxWidth().c12Glass(shape=RoundedCornerShape(24.dp),raised=false).padding(horizontal=12.dp,vertical=11.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.Search,null,tint=C12Forest,modifier=Modifier.size(23.dp))
                        BasicTextField(query,onQuery,Modifier.weight(1f).padding(start=10.dp),singleLine=true,
                            textStyle=MaterialTheme.typography.bodyMedium.copy(color=C12Ink),cursorBrush=SolidColor(C12Forest),
                            decorationBox={inner->Box{if(query.isEmpty())Text("Rezept oder Zutat suchen",fontSize=14.sp,color=C12Muted);inner()}})
                        if(query.isNotEmpty())IconButton({onQuery("")},modifier=Modifier.size(30.dp)){Icon(Icons.Outlined.Close,"Suche löschen",tint=C12Forest)}
                    }
                    when {
                        loading->Text("Rezepte werden geladen …",color=C12Muted,fontSize=14.sp)
                        readError!=null->Text("Rezepte konnten nicht geladen werden.",color=C12Muted,fontSize=14.sp)
                        visible.isEmpty()->Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(if(entries.isEmpty())"Noch keine Rezepte gespeichert." else "Keine passenden Rezepte.",fontWeight=FontWeight.SemiBold,color=C12Ink)
                            if(entries.isEmpty()) C13PickerAction("Mit KI ein Rezept finden","Neue Ideen für deine Mahlzeit",Icons.Outlined.AutoAwesome,{leave(onChat)})
                        }
                        else->LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth(),
                            verticalArrangement=Arrangement.spacedBy(6.dp)){
                            items(visible,key={it.recipe.id}){entry->
                                val missing=if(entry.stock.issue!=null||entry.stock.ingredients.any{it.stock.missing==null})null
                                    else entry.stock.ingredients.count{(it.stock.missing?:0)>0}
                                Row(Modifier.fillMaxWidth().c12Glass(raised=false)
                                    .clickable(role=Role.Button){leave{onRecipe(entry)}}.padding(9.dp),
                                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                    FoodSymbol(58)
                                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                        Text(entry.recipe.name,fontWeight=FontWeight.Bold,color=C12Ink,fontSize=15.sp)
                                        Text(listOfNotNull(entry.recipe.totalMinutes?.let{"$it Min."},portionLabel(portions)).joinToString(" · "),
                                            fontSize=12.sp,color=C12Muted)
                                        StockBadge(missing)
                                    }
                                    Icon(Icons.Outlined.Add,"Einplanen",tint=C12Forest,modifier=Modifier.size(25.dp))
                                }
                            }
                        }
                    }
                }
    }
}

@Composable
private fun C13PickerAction(title:String,subtitle:String,icon:androidx.compose.ui.graphics.vector.ImageVector,onOpen:()->Unit) {
    Row(Modifier.fillMaxWidth().c12Glass(raised=false,shape=RoundedCornerShape(19.dp))
        .clickable(role=Role.Button,onClick=onOpen).padding(horizontal=13.dp,vertical=13.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Icon(icon,null,tint=C12Forest,modifier=Modifier.size(28.dp))
        Column(Modifier.weight(1f)){
            Text(title,fontWeight=FontWeight.Bold,color=C12Ink,fontSize=15.sp)
            Text(subtitle,color=C12Muted,fontSize=13.sp)
        }
        Icon(Icons.Outlined.ChevronRight,null,tint=C12Forest)
    }
}

@Composable private fun C14MealSlotPicker(slots:List<String>,selected:String,enabled:Boolean,onSelect:(String)->Unit){
    var open by remember{mutableStateOf(false)}
    Box{
        C14Action(selected,icon=Icons.Outlined.RestaurantMenu,enabled=enabled){open=true}
        GlassDropdownMenu(open,{open=false}){
            slots.forEach{slot->DropdownMenuItem(text={Text(slot)},onClick={open=false;onSelect(slot)})}
        }
    }
}

@Composable private fun C13PlanSheet(title:String, close:()->Unit,
    canClose:Boolean=true, footer:@Composable ColumnScope.()->Unit, content:@Composable ColumnScope.()->Unit) {
    EGFloatingSheet(title,close,canClose=canClose,footer=footer,content=content)
}

@Composable private fun GlasSave(recipe:C13Recipe,busy:Boolean,onSave:()->Unit){C12PrimaryButton("Speichern",onSave,enabled=!busy)}
@Composable private fun C13MealRow(meal:PlannedEntryResult,report:PlanningReport?,state:LocalDataState,onOpen:()->Unit) {
    val version=meal.entry.recipeVersionId ?: report?.entries?.firstOrNull{it.entry.id==meal.entry.preparationEntryId}?.entry?.recipeVersionId
    val recipe=state.recipes.firstOrNull{it.id==version}
    val name=recipe?.name?:meal.entry.label?.substringAfter(" · ")?:meal.name
    Row(Modifier.fillMaxWidth().c12Glass(raised=false).clickable(onClick=onOpen).padding(10.dp),verticalAlignment=Alignment.CenterVertically){
        FoodSymbol(72);Column(Modifier.weight(1f).padding(start=10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(name,fontWeight=FontWeight.Bold,color=C12Ink)
            Text(listOfNotNull(recipe?.totalMinutes?.let{"$it Min."},meal.entry.amount?.let{"${Amounts.format(it)} ${meal.entry.unit.label}"}).joinToString(" · "),fontSize=12.sp,color=C12Muted)
            StockBadge(report?.let{entryMissing(meal,it)})
        };Icon(Icons.Outlined.ChevronRight,null,tint=C12Forest)
    }
}
