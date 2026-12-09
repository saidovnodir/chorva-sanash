package uz.chorva.sanash

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Jonli sanash: kamera darvozaga qaratiladi, hayvonlar o'tayotgan paytda sanaladi.
 * "To'xtatish" bosilishi bilan natija tayyor. Telefon qo'llasa, video ham saqlanadi.
 */
@Composable
fun LiveScreen(onDone: (CountResult, Uri?) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasPermission = ok
        if (!ok) { Toast.makeText(ctx, "Kameraga ruxsat kerak", Toast.LENGTH_LONG).show(); onBack() }
    }
    LaunchedEffect(Unit) { if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA) }
    if (!hasPermission) return

    val executor = remember { Executors.newSingleThreadExecutor() }
    val dispatcher = remember { executor.asCoroutineDispatcher() }
    val detector = remember { AtomicReference<Detector?>(null) }
    val session = remember { AtomicReference<CountSession?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    var horizontal by remember { mutableStateOf(true) }
    var pos by remember { mutableFloatStateOf(0.5f) }
    var thick by remember { mutableFloatStateOf(0.1f) }
    var running by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    var boxes by remember { mutableStateOf<List<TrackBox>>(emptyList()) }
    var frameW by remember { mutableIntStateOf(3) }
    var frameH by remember { mutableIntStateOf(4) }
    var live by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var fps by remember { mutableFloatStateOf(0f) }
    var startMs by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }

    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val videoCapture = remember {
        VideoCapture.withOutput(
            Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .build()
        )
    }
    var canRecord by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var videoFile by remember { mutableStateOf<File?>(null) }

    // Modelni yuklash (birinchi marta telefonning eng tez usulini tanlaydi)
    LaunchedEffect(Unit) {
        try {
            withContext(dispatcher) { detector.set(Detector(ctx)) }
        } catch (e: Throwable) {
            loadError = "Modelni yuklab bo'lmadi: ${e.message}"
        }
        loading = false
    }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Vaqt hisoblagichi
    LaunchedEffect(running) {
        while (running) {
            elapsed = SystemClock.elapsedRealtime() - startMs
            delay(500)
        }
    }

    fun analyze(proxy: ImageProxy) {
        try {
            val s = session.get() ?: return
            val raw = proxy.toBitmap()
            val rot = proxy.imageInfo.rotationDegrees
            val bmp = if (rot != 0) {
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            } else raw
            val t0 = SystemClock.elapsedRealtime()
            val b = s.process(bmp)
            val dt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1)
            frameW = bmp.width
            frameH = bmp.height
            boxes = b
            live = s.liveCounts()
            fps = if (fps == 0f) 1000f / dt else fps * 0.8f + 0.2f * (1000f / dt)
        } catch (e: Throwable) {
            // bitta kadrdagi xato sanashni to'xtatmasin
        } finally {
            proxy.close()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = future.get()
            val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(ratio)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { analyze(it) }
            provider.unbindAll()
            canRecord = try {
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, videoCapture)
                true
            } catch (e: Exception) {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                false
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            session.set(null)
            recording?.stop()
            if (future.isDone) future.get().unbindAll()
            executor.execute { detector.getAndSet(null)?.close() }
            executor.shutdown()
        }
    }

    fun start() {
        val d = detector.get() ?: return
        boxes = emptyList()
        live = emptyMap()
        fps = 0f
        startMs = SystemClock.elapsedRealtime()
        elapsed = 0
        if (canRecord) {
            try {
                val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
                val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val f = File(dir, "jonli_$name.mp4")
                videoFile = f
                recording = videoCapture.output
                    .prepareRecording(ctx, FileOutputOptions.Builder(f).build())
                    .start(ContextCompat.getMainExecutor(ctx)) { ev ->
                        if (ev is VideoRecordEvent.Finalize && ev.hasError() &&
                            ev.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) videoFile = null
                    }
            } catch (e: Exception) {
                videoFile = null
            }
        }
        // Telefon sekin bo'lsa ham kuzatuv uzilmasin: taxminiy tezlik 6 kadr/s
        session.set(CountSession(d, horizontal, pos, fpsHint = 6f, thickness = thick))
        running = true
    }

    fun stop() {
        val s = session.getAndSet(null) ?: return
        running = false
        finishing = true
        recording?.stop()
        recording = null
        val seconds = (SystemClock.elapsedRealtime() - startMs) / 1000f
        val f = fps
        scope.launch {
            val r = withContext(dispatcher) { s.finish(seconds, if (f > 0f) f else 6f, "jonli") }
            History.add(ctx, r)
            finishing = false
            onDone(r, videoFile?.takeIf { it.exists() }?.let { Uri.fromFile(it) })
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())

        // Chiziq, tahlil tasmasi va ramkalar
        Canvas(Modifier.fillMaxSize()) {
            val iw = frameW.toFloat()
            val ih = frameH.toFloat()
            val sc = min(size.width / iw, size.height / ih)
            val ox = (size.width - iw * sc) / 2
            val oy = (size.height - ih * sc) / 2
            val band = maxOf(0.3f, thick / 2 + 0.2f)
            if (horizontal) {
                drawRect(Color(0x18FFFF00), Offset(ox, oy + (pos - band).coerceAtLeast(0f) * ih * sc),
                    GSize(iw * sc, (min(pos + band, 1f) - (pos - band).coerceAtLeast(0f)) * ih * sc))
            } else {
                drawRect(Color(0x18FFFF00), Offset(ox + (pos - band).coerceAtLeast(0f) * iw * sc, oy),
                    GSize((min(pos + band, 1f) - (pos - band).coerceAtLeast(0f)) * iw * sc, ih * sc))
            }
            drawZone(horizontal, pos, thick, ox, oy, iw * sc, ih * sc)
            if (running) {
                for (b in boxes) {
                    drawRect(
                        Color(labelColor(b.label)),
                        Offset(ox + b.x1 * sc, oy + b.y1 * sc),
                        GSize((b.x2 - b.x1) * sc, (b.y2 - b.y1) * sc),
                        style = Stroke(width = 5f),
                    )
                }
            }
        }

        // Yuqori panel: hisoblagichlar
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0xAA000000)).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                val shown = if (live.isEmpty()) mapOf("hayvon" to 0) else live
                shown.forEach { (k, v) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$v", color = Color(labelColor(k)), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                        Text(turNomiLive(k), color = Color.White, fontSize = 14.sp)
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${live.values.sum()}", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text("JAMI", color = Color.White, fontSize = 14.sp)
                }
            }
            if (running) {
                Text(
                    "● %02d:%02d   •   %.1f kadr/s%s".format(
                        elapsed / 60000, (elapsed / 1000) % 60, fps, if (recording != null) "   •   video yozilyapti" else ""
                    ),
                    color = Color(0xFFFF8080), fontSize = 13.sp,
                )
            }
        }

        // Pastki panel
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xAA000000)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = Color.White)
                    Spacer(Modifier.width(12.dp))
                    Text("Telefon sozlanmoqda (faqat birinchi marta biroz uzoqroq)…", color = Color.White)
                }
                loadError != null -> Text(loadError!!, color = Color(0xFFFF8080))
                finishing -> Text("Natija tayyorlanmoqda…", color = Color.White, fontSize = 18.sp)
                running -> Button(
                    onClick = { stop() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                ) { Text("To'xtatish va natija", fontSize = 20.sp) }
                else -> {
                    Text("Qizil zonani darvozaning chiqish tomoniga qo'ying", color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = horizontal, onClick = { horizontal = true }, label = { Text("Gorizontal", color = Color.White) })
                        FilterChip(selected = !horizontal, onClick = { horizontal = false }, label = { Text("Vertikal", color = Color.White) })
                    }
                    Text("Zona o'rni: ${(pos * 100).toInt()}%", color = Color.White, fontSize = 13.sp)
                    Slider(value = pos, onValueChange = { pos = it }, valueRange = 0.1f..0.9f)
                    Text("Zona qalinligi: ${(thick * 100).toInt()}% (eng yaxshisi 8–15%)", color = Color.White, fontSize = 13.sp)
                    Slider(value = thick, onValueChange = { thick = it }, valueRange = 0.02f..0.3f)
                    Button(
                        onClick = { start() },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                    ) { Text("Sanashni boshlash", fontSize = 20.sp) }
                    TextButton(onClick = onBack) { Text("‹ Orqaga", color = Color.White) }
                }
            }
        }
    }
}

private fun turNomiLive(t: String) = when (t) {
    "qoy" -> "Qo'y"
    "qozi" -> "Qo'zi"
    "echki" -> "Echki"
    "hayvon" -> "Qo'y va echki"
    else -> t
}
