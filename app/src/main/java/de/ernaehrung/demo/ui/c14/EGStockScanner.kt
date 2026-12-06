package de.ernaehrung.demo.ui.c14

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.Camera
import android.net.Uri
import android.view.TextureView
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private tailrec fun Context.egActivity():Activity?=when(this){
    is Activity->this
    is ContextWrapper->if(baseContext===this)null else baseContext.egActivity()
    else->null
}

private class EGTakePicture:ActivityResultContracts.TakePicture(){
    override fun createIntent(context:Context,input:Uri):Intent=super.createIntent(context,input).apply{
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        clipData=ClipData.newRawUri("capture",input)
    }
}

/** Local live preview. Camera permission is requested in this sheet only; the
 * preview is stopped on pause/dismiss and frames never leave the device.
 * ZXing is already part of the app, so no additional recognition SDK is needed. */
@Suppress("DEPRECATION")
private class EGBarcodePreview(context:Context,private val onRead:(String,Bitmap?)->Unit,private val onError:(String)->Unit,private val onFlash:(Boolean)->Unit):TextureView(context),TextureView.SurfaceTextureListener {
    private var camera:Camera?=null
    private var active=false
    private var disposed=false
    private var generation=0
    private var torch=false
    private var previewRatio=1f
    fun snapshot():Bitmap?=runCatching{bitmap}.getOrNull()
    fun setTorch(value:Boolean){
        if(torch==value)return
        torch=value
        camera?.let{device->runCatching{
            val p=device.parameters;val mode=if(value)Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
            if(mode in p.supportedFlashModes.orEmpty()){p.flashMode=mode;device.parameters=p}
        }}
    }
    private fun fitPreview(){
        if(width<=0||height<=0)return
        val target=width.toFloat()/height
        setTransform(Matrix().apply{setScale(maxOf(1f,previewRatio/target),maxOf(1f,target/previewRatio),width/2f,height/2f)})
    }
    private val worker=Executors.newSingleThreadExecutor()
    private val decoding=AtomicBoolean(false)
    init {surfaceTextureListener=this}
    fun activate(value:Boolean){active=value;if(value)open() else stop()}
    fun disposePreview(){disposed=true;active=false;stop();worker.shutdownNow();surfaceTextureListener=null}
    private fun stop(){
        generation++
        val old=camera;camera=null
        if(old!=null){
            runCatching{old.setPreviewCallback(null)}
            runCatching{old.stopPreview()}
            runCatching{old.release()}
        }
    }
    private fun open(){
        if(disposed||!active||!isAvailable||camera!=null)return
        try{
            val back=(0 until Camera.getNumberOfCameras()).firstOrNull{idx->
                Camera.CameraInfo().also{Camera.getCameraInfo(idx,it)}.facing==Camera.CameraInfo.CAMERA_FACING_BACK
            } ?: throw IllegalStateException("Keine Rückkamera verfügbar.")
            val info=Camera.CameraInfo().also{Camera.getCameraInfo(back,it)}
            val device=Camera.open(back);camera=device
            val params=device.parameters
            val size=params.supportedPreviewSizes.orEmpty().filter{it.width>=640}.minByOrNull{kotlin.math.abs(it.width-1280)+kotlin.math.abs(it.height-720)}
            if(size!=null)params.setPreviewSize(size.width,size.height)
            if(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in params.supportedFocusModes.orEmpty())params.focusMode=Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            params.previewFormat=android.graphics.ImageFormat.NV21
            device.parameters=params
            val rotation=when(display?.rotation){Surface.ROTATION_90->90;Surface.ROTATION_180->180;Surface.ROTATION_270->270;else->0}
            val degrees=(info.orientation-rotation+360)%360
            device.setDisplayOrientation(degrees)
            device.setPreviewTexture(requireNotNull(surfaceTexture))
            val actual=device.parameters.previewSize
            previewRatio=if(degrees%180==0)actual.width.toFloat()/actual.height else actual.height.toFloat()/actual.width
            fitPreview()
            onFlash(Camera.Parameters.FLASH_MODE_TORCH in device.parameters.supportedFlashModes.orEmpty())
            val requestedTorch=torch;torch=!requestedTorch;setTorch(requestedTorch)
            val epoch=generation
            device.setPreviewCallback{data,_->
                if(data!=null&&!disposed&&active&&epoch==generation&&decoding.compareAndSet(false,true)){
                    // Copy only the luminance plane; decoder never holds a camera buffer.
                    val luminance=data.copyOfRange(0,actual.width*actual.height)
                    try{worker.execute{
                        try{
                            val found=decode(luminance,actual.width,actual.height)
                            if(found!=null)post{
                                if(!disposed&&active&&epoch==generation){
                                    val frame=snapshot();active=false;stop();onRead(found,frame)
                                }
                            }
                        }finally{decoding.set(false)}
                    }}catch(_:java.util.concurrent.RejectedExecutionException){decoding.set(false)}
                }
            }
            device.startPreview()
        }catch(e:Exception){stop();active=false;onError("Live-Kamera nicht verfügbar. Foto oder Barcode-Eingabe verwenden.")}
    }
    private fun decode(bytes:ByteArray,w:Int,h:Int):String?{
        fun read(buffer:ByteArray,width:Int,height:Int):String?=runCatching{
            val source=PlanarYUVLuminanceSource(buffer,width,height,0,0,width,height,false)
            val reader=MultiFormatReader()
            val result=reader.decode(BinaryBitmap(HybridBinarizer(source)),mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.EAN_13,BarcodeFormat.EAN_8,BarcodeFormat.UPC_A,BarcodeFormat.UPC_E,BarcodeFormat.ITF),
                DecodeHintType.TRY_HARDER to true))
            Gtin.parse(result.text).printed
        }.getOrNull()
        read(bytes,w,h)?.let{return it}
        val rotated=ByteArray(bytes.size)
        for(y in 0 until h)for(x in 0 until w)rotated[x*h+(h-1-y)]=bytes[y*w+x]
        return read(rotated,h,w)
    }
    override fun onSurfaceTextureAvailable(surface:SurfaceTexture,width:Int,height:Int){open()}
    override fun onSurfaceTextureSizeChanged(surface:SurfaceTexture,width:Int,height:Int){fitPreview()}
    override fun onSurfaceTextureDestroyed(surface:SurfaceTexture):Boolean{stop();return true}
    override fun onSurfaceTextureUpdated(surface:SurfaceTexture){}
}

@Composable
private fun EGLiveCamera(torch:Boolean,onCode:(String,Bitmap?)->Unit,onError:(String)->Unit,
    onFlash:(Boolean)->Unit,onPreview:(EGBarcodePreview?)->Unit){
    val context=LocalContext.current
    val owner=LocalLifecycleOwner.current
    val read=rememberUpdatedState(onCode);val failure=rememberUpdatedState(onError)
    val flash=rememberUpdatedState(onFlash);val reference=rememberUpdatedState(onPreview)
    val preview=remember(context){EGBarcodePreview(context,{code,bitmap->read.value(code,bitmap)},{failure.value(it)},{flash.value(it)})}
    DisposableEffect(preview,owner){
        reference.value(preview)
        val observer=LifecycleEventObserver{_,event->
            when(event){Lifecycle.Event.ON_RESUME->preview.activate(true)
                Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP->preview.activate(false);else->Unit}
        }
        owner.lifecycle.addObserver(observer)
        preview.activate(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose{owner.lifecycle.removeObserver(observer);preview.disposePreview();reference.value(null)}
    }
    SideEffect{preview.setTorch(torch)}
    AndroidView(factory={preview},modifier=Modifier.fillMaxSize())
}

@Composable
private fun EGScanReticle(modifier:Modifier=Modifier){
    Canvas(modifier){
        val w=size.width*.60f
        val h=minOf(size.height*.23f,w*.76f)
        val l=(size.width-w)/2;val t=(size.height-h)/2
        val r=l+w;val b=t+h;val corner=minOf(w,h)*.20f
        val shade=Color.Black.copy(alpha=.13f)
        drawRect(shade,size=androidx.compose.ui.geometry.Size(size.width,t))
        drawRect(shade,topLeft=Offset(0f,b),size=androidx.compose.ui.geometry.Size(size.width,size.height-b))
        drawRect(shade,topLeft=Offset(0f,t),size=androidx.compose.ui.geometry.Size(l,h))
        drawRect(shade,topLeft=Offset(r,t),size=androidx.compose.ui.geometry.Size(size.width-r,h))
        for((x,y) in listOf(l to t,r to t,l to b,r to b)){
            val dx=if(x==l)1f else -1f;val dy=if(y==t)1f else -1f
            val curve=corner*.38f
            val path=Path().apply{
                moveTo(x+dx*corner,y)
                lineTo(x+dx*curve,y)
                quadraticBezierTo(x,y,x,y+dy*curve)
                lineTo(x,y+dy*corner)
            }
            drawPath(path,Color.White,style=Stroke(width=4.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}

@Composable
private fun RowScope.EGScannerAction(icon:ImageVector,label:String,action:()->Unit){
    Column(Modifier.weight(1f).heightIn(min=52.dp).clip(RoundedCornerShape(14.dp))
        .clickable(role=Role.Button,onClick=action).padding(vertical=6.dp,horizontal=3.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
        Icon(icon,null,tint=C12Forest,modifier=Modifier.size(24.dp))
        Text(label,color=C12Ink,fontWeight=FontWeight.Medium,fontSize=13.sp,textAlign=TextAlign.Center)
    }
}

@Composable
internal fun EGStockScanner(model:LocalDataViewModel,data:LocalDataState,initialLocation:String?,close:()->Unit,
    done:()->Unit,aliases:()->Unit){
    val context=LocalContext.current
    val app=context.applicationContext
    val view=LocalView.current
    DisposableEffect(context,view){
        val window=context.egActivity()?.window
        val controller=window?.let{WindowCompat.getInsetsController(it,view)}
        val status=controller?.isAppearanceLightStatusBars
        val navigation=controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars=false
        controller?.isAppearanceLightNavigationBars=false
        onDispose{
            status?.let{controller?.isAppearanceLightStatusBars=it}
            navigation?.let{controller?.isAppearanceLightNavigationBars=it}
        }
    }
    val files=remember(app){CaptureFiles(app)}
    val gateway=remember(app){AndroidPhotoRecognition(app)}
    val alias by model.aliasLookup.collectAsStateWithLifecycle()
    val external by model.externalLookup.collectAsStateWithLifecycle()
    val photo by model.photo.collectAsStateWithLifecycle()
    var code by rememberSaveable{mutableStateOf("")}
    var entry by rememberSaveable{mutableStateOf("")}
    var autoLocalMatch by rememberSaveable{mutableStateOf(true)}
    var pending by rememberSaveable{mutableStateOf("")}
    var pane by rememberSaveable{mutableStateOf("scan")}
    var cameraError by remember{mutableStateOf<String?>(null)}
    var preview by remember{mutableStateOf<EGBarcodePreview?>(null)}
    var frozen by remember{mutableStateOf<Bitmap?>(null)}
    // Only a frame actually decoded by the live camera can illustrate the recognized product.
    // Never use a previous frame as an invented image for a manually entered barcode.
    var productPhoto by remember{mutableStateOf<Bitmap?>(null)}
    var torch by remember{mutableStateOf(false)}
    var flashSupported by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf<ProductVersionEntity?>(null)}
    var draft by remember{mutableStateOf<ExternalProductDraft?>(null)}
    var granted by remember{mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)}
    fun pause(next:String){
        if(pane=="scan")frozen=preview?.snapshot()
        torch=false;pane=next
    }
    fun reset(){
        code="";entry="";selected=null;draft=null;frozen=null;productPhoto=null;autoLocalMatch=true
        model.clearAliasResult();model.clearProductLookup();model.egResetPhoto()
        pane="scan"
    }
    fun check(raw:String,frame:Bitmap?=null){
        val parsed=runCatching{Gtin.parse(raw).printed}.getOrNull() ?: return
        val still=frame ?: if(pane=="scan")preview?.snapshot() else frozen
        frozen=still;productPhoto=frame;torch=false;code=parsed;entry=parsed;cameraError=null;autoLocalMatch=true
        model.clearAliasResult();model.clearProductLookup()
        pane="lookup";model.checkAlias(parsed,null,AliasKind.BARCODE)
    }
    fun use(v:ProductVersionEntity?,d:ExternalProductDraft?){selected=v;draft=d;pane="receive"}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        granted=ok
        cameraError=if(ok)null else "Kamerazugriff nicht erlaubt. Galerie oder Code-Eingabe verwenden."
    }
    val takePhoto=rememberLauncherForActivityResult(remember{EGTakePicture()}){ok->
        val name=pending;pending=""
        if(name.isNotEmpty()){
            if(ok)model.analyzePhoto(files.uri(name),false,"CAMERA_OCR",gateway){files.remove(name)}
            else {files.remove(name);reset()}
        }else reset()
    }
    val choosePhoto=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null)model.analyzePhoto(uri,false,"GALLERY_OCR",gateway) else reset()
    }
    LaunchedEffect(Unit){
        model.clearAliasResult();model.clearProductLookup();model.egResetPhoto()
        if(code.isNotBlank())check(code) else pane="scan"
        if(pane=="scan"&&!granted)permission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(photo.codes,pane){
        if(pane=="photo"&&photo.codes.size==1)check(photo.codes.single())
    }
    val matched=alias.match?.takeIf{alias.queryText==code.trim()}
    val result=external.result?.takeIf{r->
        val returned=when(r){is ProductLookup.Found->r.draft.barcode;is ProductLookup.NotFound->r.barcode}
        runCatching{Gtin.parse(returned).canonical==Gtin.parse(code).canonical}.getOrDefault(false)
    }
    val candidates=matched?.candidates.orEmpty().mapNotNull{candidate->
        data.catalog.firstOrNull{it.version.productId==candidate.version.productId}?.version
    }.distinctBy{it.id}
    LaunchedEffect(pane,matched,result,candidates,autoLocalMatch){
        if(pane=="lookup"){
            val found=result as? ProductLookup.Found
            if(found!=null)use(null,found.draft)
            else if(autoLocalMatch&&matched?.status==AliasMatchStatus.CONFIRMED&&candidates.size==1)use(candidates.single(),null)
        }
    }
    EGSceneOverlay(onBack=close,fullScreen=true){
        Box(Modifier.fillMaxSize().background(Color(0xFF14231B)).testTag("eg_barcode_scanner")
            .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}){
            if(pane=="scan"&&granted&&cameraError==null){
                EGLiveCamera(torch,{value,frame->if(pane=="scan")check(value,frame)},{cameraError=it},{flashSupported=it},{preview=it})
            }else frozen?.let{frame->
                Image(frame.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
            }
            // Black system gesture strip (not a second app-navigation bar).
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars).background(Color.Black))
            // Once scanning pauses, retain just the camera still. The common sheet
            // blurs it; the scanner's title, frame and controls do not show through.
            if(pane=="scan"){
                EGScanReticle(Modifier.fillMaxSize())
                BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start=14.dp,end=14.dp,top=6.dp,bottom=18.dp)){
                    val available=maxHeight
                    Row(Modifier.fillMaxWidth().align(Alignment.TopCenter),verticalAlignment=Alignment.CenterVertically){
                        IconButton(close){Icon(Icons.Outlined.ArrowBack,"Zurück",tint=Color.White)}
                        Text("Barcode scannen",Modifier.weight(1f),fontSize=20.sp,fontWeight=FontWeight.Bold,
                            color=Color.White,textAlign=TextAlign.Center)
                        IconButton({torch=!torch},enabled=flashSupported&&cameraError==null){
                            Icon(if(torch)Icons.Outlined.FlashOn else Icons.Outlined.FlashOff,"Taschenlampe",
                                tint=if(torch)Color(0xFFD8EABE) else Color.White)
                        }
                    }
                    if(cameraError!=null){
                        Column(Modifier.align(Alignment.TopCenter).padding(top=62.dp)
                            .c12Glass(C12Cream,RoundedCornerShape(18.dp),raised=false,opacity=.96f).padding(10.dp),
                            horizontalAlignment=Alignment.CenterHorizontally){
                            Text(cameraError.orEmpty(),color=C12Ink,textAlign=TextAlign.Center)
                            TextButton({
                                cameraError=null
                                if(context.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)granted=true
                                else permission.launch(Manifest.permission.CAMERA)
                            }){Text("Kamera öffnen",color=C12Forest)}
                        }
                    }else if(available>=360.dp){
                        Text("Halte den Barcode in den Rahmen",color=C12Ink,fontWeight=FontWeight.Medium,
                            fontSize=13.sp,textAlign=TextAlign.Center,
                            modifier=Modifier.align(Alignment.TopCenter).padding(top=available*.22f)
                                .c12Glass(C12Cream,RoundedCornerShape(24.dp),raised=false,opacity=.96f)
                                .padding(horizontal=14.dp,vertical=9.dp))
                    }
                    Column(Modifier.align(Alignment.BottomCenter).widthIn(max=550.dp).fillMaxWidth()
                        .c12Glass(C12Cream,RoundedCornerShape(24.dp),raised=false,opacity=.96f)
                        .padding(horizontal=10.dp,vertical=8.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(1.dp)){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            EGScannerAction(Icons.Outlined.PhotoLibrary,"Galerie"){
                                pause("photo");model.egResetPhoto()
                                runCatching{choosePhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))}
                                    .onFailure{reset();cameraError="Fotoauswahl nicht verfügbar."}
                            }
                            Box(Modifier.width(1.dp).height(35.dp).background(C12Forest.copy(alpha=.16f)))
                            EGScannerAction(Icons.Outlined.Edit,"Code eingeben"){pause("code");entry=""}
                        }
                        Box(Modifier.fillMaxWidth().heightIn(min=32.dp)){
                            Text("Wird automatisch erkannt",color=C12Ink,fontSize=12.sp,
                                textAlign=TextAlign.Center,modifier=Modifier.align(Alignment.Center).padding(horizontal=38.dp))
                            // Existing capture/alias functions remain reachable without a competing main action.
                            IconButton({pause("options")},Modifier.align(Alignment.CenterEnd).size(36.dp)){
                                Icon(Icons.Outlined.MoreHoriz,"Weitere Optionen",tint=C12Forest)
                            }
                        }
                    }
                }
            }
        }
        when(pane){
            "code"->EGFloatingSheet("Barcode eingeben",::reset,leadingIcon=Icons.Outlined.QrCodeScanner,footer={
                C12PrimaryButton("Produkt suchen",{check(entry)},enabled=runCatching{Gtin.parse(entry)}.isSuccess)
                TextButton({code="";productPhoto=null;use(null,null)},Modifier.fillMaxWidth()){
                    Text("Ohne Barcode hinzufügen",color=C12Forest,textDecoration=TextDecoration.Underline)
                }
            }){
                OutlinedTextField(entry,{entry=it.filter{c->c.isDigit()}.take(14)},Modifier.fillMaxWidth(),
                    placeholder={Text("EAN / GTIN")},singleLine=true,shape=RoundedCornerShape(16.dp),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                if(entry.isNotBlank()&&!runCatching{Gtin.parse(entry)}.isSuccess)C14Small("Bitte vollständigen, gültigen Barcode eingeben.")
            }
            "lookup"->C14Sheet("Barcode erkannt",::reset){
                C14Badge(code,true)
                if(alias.busy||external.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                alias.error?.let{C14Small(it)}
                if(candidates.isNotEmpty()){
                    C14Heading("Welches Produkt ist es?")
                    candidates.forEach{v->C14Action(v.name,v.brand,Icons.Outlined.Inventory2){use(v,null)}}
                }else if(!alias.busy)C14Small("Noch nicht in deinen gespeicherten Produkten.")
                if(!alias.busy&&(!autoLocalMatch||matched?.status!=AliasMatchStatus.CONFIRMED||candidates.size!=1)){
                    C14Action("Online-Produktdaten suchen","Nur dieser Barcode wird an Open Food Facts gesendet.",Icons.Outlined.Search,enabled=!external.busy){model.lookupProduct(code)}
                }
                external.error?.let{C14Small(it)}
                if(result is ProductLookup.NotFound)C14Small("Online kein Produkt gefunden.")
                C14Action("Manuell erfassen",icon=Icons.Outlined.Edit){use(null,null)}
            }
            "receive"->key(selected?.id,draft?.barcode,code){
                EGStockReceiveSheet(model,data,selected,draft,code,initialLocation,::reset,
                    scanned=selected!=null||draft!=null,scanImage=productPhoto,
                    onCorrectMatch={autoLocalMatch=false;selected=null;draft=null;model.clearProductLookup();pane="lookup"},done=done)
            }
            "photo"->C14Sheet("Barcode aus Bild",::reset){
                if(photo.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                photo.codes.forEach{value->C14Action(value,"Erkannten Barcode verwenden"){check(value)}}
                if(photo.codes.isEmpty())photo.message?.let{C14Small(it)}
                C14Action("Code eingeben",icon=Icons.Outlined.Edit){pane="code"}
            }
            "options"->C14Sheet("Weitere Optionen",::reset){
                C14Action("Foto aufnehmen",icon=Icons.Outlined.PhotoCamera){
                    pane="photo";model.egResetPhoto()
                    runCatching{pending=files.create();takePhoto.launch(files.uri(pending))}
                        .onFailure{if(pending.isNotEmpty())files.remove(pending);pending="";cameraError="Kamera konnte nicht geöffnet werden.";reset()}
                }
                C14Action("Manuell erfassen",icon=Icons.Outlined.Edit){code="";use(null,null)}
                C14Action("Gespeicherte Zuordnungen",icon=Icons.Outlined.Settings,onClick=aliases)
            }
        }
    }
}
