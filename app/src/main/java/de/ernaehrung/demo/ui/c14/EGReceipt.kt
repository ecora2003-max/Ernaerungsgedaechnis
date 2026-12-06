package de.ernaehrung.demo.ui.c14

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.*
import java.time.LocalDate

private class EGReceiptLine(line:ReceiptLineSuggestion,initialVersion:String?,includeInitially:Boolean){
    var name by mutableStateOf(line.name)
    var price by mutableStateOf(line.totalCents?.let(Money::format)?.replace("€","")?.trim().orEmpty())
    var include by mutableStateOf(includeInitially)
    var version by mutableStateOf(initialVersion)
    val original=line.originalText
}

@Composable
internal fun EGReceiptFlow(model:LocalDataViewModel,data:LocalDataState,initialScan:String?,close:()->Unit,
    accepted:(String,String?)->Unit){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val files=remember{CaptureFiles(context)}
    val gateway=remember{AndroidPhotoRecognition(context)}
    val photo by model.photo.collectAsStateWithLifecycle()
    val recognition by model.recognition.collectAsStateWithLifecycle()
    var cameraFile by rememberSaveable{mutableStateOf<String?>(null)}
    var manual by remember{mutableStateOf(false)}
    var raw by remember{mutableStateOf("")}
    var awaitingPhoto by rememberSaveable{mutableStateOf(false)}
    var review by remember{mutableStateOf<ReceiptReview?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    fun run(action:suspend ()->Unit){
        if(busy)return
        busy=true;error=null;scope.launch{
            try{action()}catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message ?: "Bon konnte nicht verarbeitet werden."}
            finally{busy=false}
        }
    }
    fun open(id:String){run{review=model.egReceipt(id)}}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){ok->
        val name=cameraFile;cameraFile=null
        if(name!=null){
            if(ok){model.egResetPhoto();awaitingPhoto=true;model.analyzePhoto(files.uri(name),true,"CAMERA_OCR",gateway){files.remove(name)}}
            else files.remove(name)
        }
    }
    val gallery=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null){model.egResetPhoto();awaitingPhoto=true;model.analyzePhoto(uri,true,"GALLERY_OCR",gateway)}
    }
    LaunchedEffect(Unit){
        if(!awaitingPhoto)model.egResetPhoto()
        initialScan?.takeIf{it.isNotBlank()}?.let(::open)
    }
    LaunchedEffect(photo.text,awaitingPhoto,busy){
        val text=photo.text ?: return@LaunchedEffect
        if(awaitingPhoto&&review==null&&!busy)run{
            awaitingPhoto=false
            val id=model.egScan(c14Key(),text.text,photo.method ?: "GALLERY_OCR",text.imageHash)
            model.egResetPhoto()
            review=model.egReceipt(id)
        }
    }
    val current=review
    if(current!=null)key(current.draft.scan.operationId,current.snapshot){
        EGReceiptReview(current,data,busy,error,{if(!busy)close()},{
            run{model.egDiscardScan(current.draft.scan.operationId);review=null}
        }){input,distinct->
            run{val id=model.egAcceptScan(c14Key(),current,input,distinct);accepted(id,input.purchasedOn)}
        }
    }else C14Sheet("Bon scannen",{if(!busy&&!photo.busy)close()}){
        error?.let{C14Small(it)}
        photo.message?.let{C14Small(it)}
        if(busy||photo.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        C14Action("Bon fotografieren","Text wird auf dem Gerät erkannt",Icons.Outlined.CameraAlt,enabled=!busy&&!photo.busy){
            runCatching{val name=files.create();cameraFile=name;camera.launch(files.uri(name))}.onFailure{
                cameraFile?.let(files::remove);cameraFile=null;error="Kamera konnte nicht geöffnet werden."
            }
        }
        C14Action("Foto auswählen",icon=Icons.Outlined.Image,enabled=!busy&&!photo.busy){gallery.launch("image/*")}
        C14Action("Bontext eingeben",icon=Icons.Outlined.Edit,enabled=!busy&&!photo.busy){manual=!manual}
        if(manual){
            OutlinedTextField(raw,{if(it.length<=ReceiptParser.MAX_TEXT)raw=it},Modifier.fillMaxWidth(),label={Text("Bontext")},minLines=4)
            EGSheetFooter { C12PrimaryButton("Bon prüfen",{run{review=model.egReceipt(model.egScan(c14Key(),raw,"MANUAL_TEXT",null))}},enabled=raw.isNotBlank()&&!busy) }
        }
        val scans=recognition.data?.scans.orEmpty().filter{it.resolution==null}
        if(scans.isNotEmpty()){
            C14Heading("Offene Bons")
            scans.forEach{scan->
                val parsed=runCatching{ReceiptParser.parse(scan.scan.rawText)}.getOrNull()
                C14Action(parsed?.merchant ?: "Bonentwurf",listOfNotNull(parsed?.purchasedOn?.let(::c14Date),parsed?.totalCents?.let(Money::format)).joinToString(" · "),Icons.Outlined.ReceiptLong,enabled=!busy&&!photo.busy){open(scan.scan.operationId)}
            }
        }
        C14Small("Ein Foto allein erfasst keinen Kauf. Bestätige den tatsächlich bezahlten Bon im nächsten Schritt.")
    }
}

@Composable
private fun EGReceiptReview(review:ReceiptReview,data:LocalDataState,busy:Boolean,error:String?,close:()->Unit,
    discard:()->Unit,submit:(PurchaseInput,Boolean)->Unit){
    val today=AppCalendar.today()
    val parsed=review.parsed
    val products=data.catalog.map{it.version}.filter{it.source!=Source.DEMO}
    var merchant by remember{mutableStateOf(parsed.merchant.orEmpty())}
    var day by remember{mutableStateOf(parsed.purchasedOn?.let{runCatching{LocalDate.parse(it)}.getOrNull()})}
    var total by remember{mutableStateOf(parsed.totalCents?.let(Money::format)?.replace("€","")?.trim().orEmpty())}
    val lines=remember{parsed.lines.mapIndexed{i,l->
        val kind=review.lineClassifications.getOrNull(i)?.kind?.name
        EGReceiptLine(l,review.matches.getOrNull(i)?.reusableVersionId,kind !in setOf("DEPOSIT","DISCOUNT","RETURN","NON_FOOD"))
    }}
    var calendar by remember{mutableStateOf(false)}
    var confirmed by remember{mutableStateOf(false)}
    var distinct by remember{mutableStateOf(false)}
    var discardConfirm by remember{mutableStateOf(false)}
    var showOriginal by remember{mutableStateOf(false)}
    val paid=runCatching{Money.parse(total)}.getOrNull()
    val valid=(total.isBlank()||paid!=null)&&day?.let{it<=today}!=false&&
        lines.filter{it.include}.all{it.name.isNotBlank()&&(it.price.isBlank()||runCatching{Money.parse(it.price)}.isSuccess)}
    C14Sheet("Bon prüfen",close){
        error?.let{C14Small(it)}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        C14Field("Markt",merchant,{merchant=it;confirmed=false;lines.forEach{it.version=null}})
        C14Action(day?.let{"Kaufdatum: ${c14Date(it.toString())}"} ?: "Kaufdatum wählen",icon=Icons.Outlined.CalendarToday){calendar=true}
        C14Field("Tatsächlich bezahlt (EUR)",total,{total=it;confirmed=false},true)
        C14Action(if(showOriginal)"Bontext ausblenden" else "Erkannten Bontext ansehen",icon=Icons.Outlined.ReceiptLong){showOriginal=!showOriginal}
        if(showOriginal)Text(review.draft.scan.rawText)
        C14Heading("Artikel auf dem Bon")
        lines.forEach{line->key(line){
            C14Tile{
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(line.include,{line.include=it;confirmed=false});Text(line.original,Modifier.weight(1f),fontWeight=FontWeight.Bold)}
                if(line.include){
                    C14Field("Artikelname",line.name,{line.name=it;line.version=null;confirmed=false})
                    val choices=products.filter{it.id==line.version||it.name.contains(line.name,true)}.take(15)
                    C14Picker("Artikelzuordnung (optional)",listOf("" to "Später zuordnen")+choices.map{it.id to it.name},line.version){line.version=it.takeIf(String::isNotBlank);confirmed=false}
                    C14Field("Positionspreis (EUR, optional)",line.price,{line.price=it;confirmed=false},true)
                }
            }
        }}
        C14Small("Mengen und Einlagerung werden erst nach dem Kauf bestätigt. Pfand und Rabatte gehören zum tatsächlichen Gesamtbetrag.")
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(confirmed,{confirmed=it});Text("Bon und tatsächliche Zahlung stimmen.")}
        if(error?.contains("weiter",true)==true||error?.contains("ähnlich",true)==true||error?.contains("doppelt",true)==true)
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(distinct,{distinct=it});Text("Dies ist ein separater weiterer Einkauf, kein Doppelbon.")}
        EGSheetFooter { C12PrimaryButton("Kauf bestätigen",{
            submit(PurchaseInput(merchant.trim().takeIf(String::isNotBlank),day?.toString(),paid,lines.filter{it.include}.map{line->
                PurchaseLineInput(line.original,line.name.trim(),line.version,totalCents=line.price.takeIf(String::isNotBlank)?.let(Money::parse))
            },"Tatsächlichen Bon und Zahlung ausdrücklich bestätigt"),distinct)
        },enabled=valid&&confirmed&&!busy) }
        if(discardConfirm)C12PrimaryButton("Bonentwurf endgültig verwerfen",discard,enabled=!busy)
        else C14Action("Entwurf verwerfen",icon=Icons.Outlined.Delete,enabled=!busy){discardConfirm=true}
    }
    if(calendar)C09DateDialog(day?:today,{calendar=false},{day=it;calendar=false;confirmed=false},title="Kaufdatum",maxDate=today)
}
