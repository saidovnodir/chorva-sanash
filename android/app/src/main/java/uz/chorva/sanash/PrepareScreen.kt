package uz.chorva.sanash

import android.content.Intent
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Videoning birinchi kadrida sanash chizig'ini belgilash va yuklash */
@Composable
fun PrepareScreen(uri: Uri, onUploaded: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var horizontal by remember { mutableStateOf(true) }
    var pos by remember { mutableFloatStateOf(0.5f) }
    var uploading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }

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
    }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Sanash chizig'ini belgilang", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Qizil chiziqni hayvonlar albatta kesib o'tadigan joyga (darvoza o'rtasiga) qo'ying.")

        val bmp = frame
        if (bmp != null) {
            Box(Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)) {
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
        } else {
            Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = horizontal, onClick = { horizontal = true },
                label = { Text("Gorizontal chiziq") })
            FilterChip(selected = !horizontal, onClick = { horizontal = false },
                label = { Text("Vertikal chiziq") })
        }
        Text("Chiziq o'rni: ${(pos * 100).toInt()}%")
        Slider(value = pos, onValueChange = { pos = it }, valueRange = 0.05f..0.95f, enabled = !uploading)

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (uploading) {
            Text("Yuklanmoqda: ${(progress * 100).toInt()}%")
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            Button(
                onClick = {
                    error = null
                    uploading = true
                    scope.launch {
                        try {
                            val api = Api(Prefs.serverUrl(ctx))
                            val id = api.upload(ctx.contentResolver, uri, if (horizontal) "h" else "v", pos) {
                                progress = it
                            }
                            onUploaded(id)
                        } catch (e: Exception) {
                            error = "Yuklab bo'lmadi: ${e.message}\nServer manzili va internetni tekshiring."
                        } finally {
                            uploading = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(60.dp),
            ) { Text("Serverga yuborish va sanash", fontSize = 18.sp) }
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Bekor qilish") }
        }
    }
}

/** Server natijasini kutish va ko'rsatish */
@Composable
fun ResultScreen(jobId: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val api = remember { Api(Prefs.serverUrl(ctx)) }
    var st by remember { mutableStateOf<JobStatus?>(null) }
    var netError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(jobId) {
        while (true) {
            try {
                val s = api.status(jobId)
                st = s; netError = null
                if (s.status == "tayyor" || s.status == "xato") break
            } catch (e: Exception) {
                netError = "Server bilan aloqa yo'q, qayta urinilmoqda…"
            }
            delay(2000)
        }
    }

    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val s = st
        when {
            s == null || s.status == "navbatda" || s.status == "jarayonda" -> {
                Text("Sanalmoqda…", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                val p = s?.progress ?: 0f
                Text(if (s?.status == "jarayonda") "Video tahlil qilinmoqda: ${(p * 100).toInt()}%" else "Navbatda kutilmoqda")
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Text("Ilovani yopsangiz ham server sanashni davom ettiradi.", fontSize = 13.sp)
            }
            s.status == "xato" -> {
                Text("Xatolik", fontSize = 24.sp, color = MaterialTheme.colorScheme.error)
                Text(s.error ?: "Noma'lum xato")
            }
            else -> {
                Text("Natija", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        s.counts.forEach { (tur, son) -> CountRow(turNomi(tur), son) }
                        HorizontalDivider()
                        CountRow("JAMI", s.total, bold = true)
                    }
                }
                Text("Kirdi: ${s.entered}   •   Qaytib chiqdi: ${s.exited}")
                s.confidence?.let { c ->
                    val col = when (c) {
                        "yuqori" -> Color(0xFF2E7D32)
                        "past" -> MaterialTheme.colorScheme.error
                        else -> Color(0xFFE65100)
                    }
                    Text("Sanoqqa ishonch: ${c.uppercase()}", color = col, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                }
                if (s.warnings.isNotEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Diqqat:", fontWeight = FontWeight.Bold)
                            s.warnings.forEach { Text("• $it", fontSize = 14.sp) }
                        }
                    }
                }
                if (s.model?.startsWith("yolo-world") == true) {
                    Text(
                        "O'qitishsiz model ishlatildi: qo'zilar o'lchami bo'yicha aniqlandi, natija taxminiy.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                if (s.model?.startsWith("coco") == true) {
                    Text(
                        "Diqqat: hozir umumiy model ishlayapti, u faqat qo'yni taniydi. " +
                        "Qo'zi va echkini ajratish uchun o'qitilgan model kerak.",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(api.resultVideoUrl(jobId)), "video/mp4"))
                        }.onFailure {
                            android.widget.Toast.makeText(ctx, "Video pleer topilmadi", android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Belgilangan videoni ko'rish") }
            }
        }
        netError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.weight(1f))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Bosh sahifa") }
    }
}

@Composable
private fun CountRow(name: String, value: Int, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, fontSize = 22.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
        Text("$value", fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

private fun turNomi(t: String) = when (t) {
    "qoy" -> "Qo'y"
    "qozi" -> "Qo'zi"
    "echki" -> "Echki"
    "uloq" -> "Uloq"
    else -> t
}
