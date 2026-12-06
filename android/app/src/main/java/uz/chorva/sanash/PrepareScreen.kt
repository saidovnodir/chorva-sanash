package uz.chorva.sanash

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Videoning kadrida sanash chizig'ini belgilash */
@Composable
fun PrepareScreen(uri: Uri, onStart: (Boolean, Float) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var horizontal by remember { mutableStateOf(true) }
    var pos by remember { mutableFloatStateOf(0.5f) }

    LaunchedEffect(uri) {
        frame = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().run {
                    setDataSource(ctx, uri)
                    val bmp = getFrameAtTime(1_000_000) ?: getFrameAtTime(0)
                    release()
                    bmp
                }
            }.getOrNull()
        }
        if (frame == null) failed = true
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Sanash chizig'ini belgilang", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Qizil chiziqni hayvonlar albatta kesib o'tadigan joyga, darvozaning chiqish tomoniga qo'ying.")

        val bmp = frame
        when {
            bmp != null -> Box(Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)) {
                Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                Canvas(Modifier.fillMaxSize()) {
                    if (horizontal) {
                        val y = size.height * pos
                        drawLine(Color.Red, Offset(0f, y), Offset(size.width, y), strokeWidth = 8f)
                    } else {
                        val x = size.width * pos
                        drawLine(Color.Red, Offset(x, 0f), Offset(x, size.height), strokeWidth = 8f)
                    }
                }
            }
            failed -> Text("Videoni ochib bo'lmadi.", color = MaterialTheme.colorScheme.error)
            else -> Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = horizontal, onClick = { horizontal = true }, label = { Text("Gorizontal chiziq") })
            FilterChip(selected = !horizontal, onClick = { horizontal = false }, label = { Text("Vertikal chiziq") })
        }
        Text("Chiziq o'rni: ${(pos * 100).toInt()}%")
        Slider(value = pos, onValueChange = { pos = it }, valueRange = 0.05f..0.95f)

        Button(
            onClick = { onStart(horizontal, pos) },
            enabled = frame != null,
            modifier = Modifier.fillMaxWidth().height(60.dp),
        ) { Text("Sanashni boshlash", fontSize = 18.sp) }
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Bekor qilish") }
    }
}

/** Telefonning o'zida sanash jarayoni */
@Composable
fun ProcessingScreen(
    uri: Uri, horizontal: Boolean, pos: Float,
    onDone: (CountResult) -> Unit, onCancel: () -> Unit,
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    var progress by remember { mutableFloatStateOf(0f) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var live by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(uri) {
        try {
            val r = VideoCounter(ctx).run(uri, horizontal, pos) { p ->
                progress = p.fraction
                p.preview?.let { preview = it }
                live = p.live
            }
            History.add(ctx, r)
            onDone(r)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = "Xatolik: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Sanalmoqda…", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        preview?.let {
            Image(
                it.asImageBitmap(), null,
                Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height),
                contentScale = ContentScale.FillBounds,
            )
        }
        Text("${(progress * 100).toInt()}%")
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        val sum = live.values.sum()
        Text("Hozircha: $sum ta", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Telefon o'zi sanayapti, internet kerak emas. Ekranni o'chirmang.", fontSize = 13.sp)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("To'xtatish") }
    }
}

@Composable
fun ResultScreen(r: CountResult, onRecount: (() -> Unit)?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()) }
    val edited = remember(r.timestamp) { mutableStateMapOf<String, Int>().apply { putAll(r.counts) } }
    var saved by remember(r.timestamp) { mutableStateOf(false) }
    val changed = edited.any { (k, v) -> r.counts[k] != v }
    val total = edited.values.sum()

    Column(
        Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Natija", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            fmt.format(Date(r.timestamp)) + "  •  ${r.videoSeconds.toInt()} s" +
                (if (r.mode == "jonli") "  •  jonli sanash" else "") +
                (if (r.corrected) "  •  qo'lda tuzatilgan" else ""),
            fontSize = 13.sp,
        )
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                r.counts.keys.forEach { tur ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(turNomi(tur), fontSize = 22.sp, modifier = Modifier.weight(1f))
                        OutlinedButton(
                            onClick = { edited[tur] = (edited[tur] ?: 0) - 1; saved = false },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(44.dp),
                        ) { Text("−", fontSize = 22.sp) }
                        Text(
                            "${edited[tur] ?: 0}", fontSize = 24.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.widthIn(min = 64.dp).padding(horizontal = 8.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        OutlinedButton(
                            onClick = { edited[tur] = (edited[tur] ?: 0) + 1; saved = false },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(44.dp),
                        ) { Text("+", fontSize = 22.sp) }
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("JAMI", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("$total", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (changed && !saved) {
            Button(
                onClick = {
                    History.update(ctx, r.copy(counts = LinkedHashMap(edited), total = total, corrected = true))
                    saved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Tuzatishni saqlash") }
        }
        if (saved) Text("Tuzatish saqlandi ✓", color = Color(0xFF2E7D32))
        Text("Kirdi: ${r.entered}   •   Qaytib chiqdi: ${r.exited}")
        Text(
            "Sanoqqa ishonch: ${r.confidence.uppercase()}",
            color = confidenceColor(r.confidence), fontWeight = FontWeight.Bold, fontSize = 18.sp,
        )
        if (r.warnings.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Diqqat:", fontWeight = FontWeight.Bold)
                    r.warnings.forEach { Text("• $it", fontSize = 14.sp) }
                }
            }
        }
        r.modelNote?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.tertiary) }
        onRecount?.let {
            OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Saqlangan videoni qayta sanash") }
        }
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Bosh sahifa") }
    }
}

private fun turNomi(t: String) = when (t) {
    "qoy" -> "Qo'y"
    "qozi" -> "Qo'zi"
    "echki" -> "Echki"
    "uloq" -> "Uloq"
    else -> t
}
