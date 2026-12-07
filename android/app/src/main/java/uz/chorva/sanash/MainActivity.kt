package uz.chorva.sanash

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed class Screen {
    data object Home : Screen()
    data object Record : Screen()
    data object Live : Screen()
    data class Prepare(val uri: Uri) : Screen()
    data class Processing(val uri: Uri, val horizontal: Boolean, val pos: Float, val thick: Float) : Screen()
    data class Result(val result: CountResult, val uri: Uri?) : Screen()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF2E7D32))) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
fun App() {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    when (val s = screen) {
        Screen.Home -> HomeScreen(
            onLive = { screen = Screen.Live },
            onRecord = { screen = Screen.Record },
            onPicked = { screen = Screen.Prepare(it) },
            onOpen = { screen = Screen.Result(it, null) },
        )
        Screen.Live -> LiveScreen(
            onDone = { r, u -> screen = Screen.Result(r, u) },
            onBack = { screen = Screen.Home },
        )
        Screen.Record -> RecordScreen(
            onRecorded = { screen = Screen.Prepare(it) },
            onBack = { screen = Screen.Home },
        )
        is Screen.Prepare -> PrepareScreen(
            uri = s.uri,
            onStart = { h, p, t -> screen = Screen.Processing(s.uri, h, p, t) },
            onBack = { screen = Screen.Home },
        )
        is Screen.Processing -> ProcessingScreen(
            uri = s.uri, horizontal = s.horizontal, pos = s.pos, thick = s.thick,
            onDone = { screen = Screen.Result(it, s.uri) },
            onCancel = { screen = Screen.Prepare(s.uri) },
        )
        is Screen.Result -> ResultScreen(
            r = s.result,
            onRecount = s.uri?.let { u -> { screen = Screen.Prepare(u) } },
            onDone = { screen = Screen.Home },
        )
    }
}

@Composable
fun HomeScreen(onLive: () -> Unit, onRecord: () -> Unit, onPicked: (Uri) -> Unit, onOpen: (CountResult) -> Unit) {
    val ctx = LocalContext.current
    val history = remember { History.load(ctx) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPicked(uri)
    }

    Column(
        Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(16.dp))
        Text("Chorva sanash", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        val version = remember {
            try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        }
        Text("Versiya: $version", fontSize = 13.sp, color = Color.Gray)
        Text("Qo'y, qo'zi va echkilarni darvozadan o'tish videosi bo'yicha sanaydi. Internet kerak emas.")
        Spacer(Modifier.height(8.dp))

        Button(onClick = onLive, modifier = Modifier.fillMaxWidth().height(84.dp)) {
            Icon(Icons.Default.Bolt, null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Jonli sanash", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("natija darhol tayyor", fontSize = 13.sp)
            }
        }
        OutlinedButton(onClick = onRecord, modifier = Modifier.fillMaxWidth().height(64.dp)) {
            Icon(Icons.Default.Videocam, null)
            Spacer(Modifier.width(12.dp))
            Text("Videoga olib, keyin sanash", fontSize = 17.sp)
        }
        OutlinedButton(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            modifier = Modifier.fillMaxWidth().height(72.dp),
        ) {
            Icon(Icons.Default.PhotoLibrary, null)
            Spacer(Modifier.width(12.dp))
            Text("Galereyadan video tanlash", fontSize = 18.sp)
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Yaxshi natija uchun", fontWeight = FontWeight.Bold)
                Text(
                    "• Telefonni shtativga yoki ustunga mahkamlang\n" +
                        "• Darvozaga TEPADAN qarating (2,5–4 m balandlikdan)\n" +
                        "• Yo'lakni 1–1,5 m ga toraytiring\n" +
                        "• Kunduzi, yorug'da oling"
                )
            }
        }

        if (history.isNotEmpty()) {
            Text("Oxirgi sanoqlar", fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
            val fmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()) }
            history.take(15).forEach { r ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(r) }) {
                    Row(
                        Modifier.padding(14.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(fmt.format(Date(r.timestamp)), fontSize = 14.sp)
                            Text(
                                "Ishonch: ${r.confidence}" + (if (r.corrected) " • tuzatilgan" else "") +
                                    (if (r.mode == "jonli") " • jonli" else ""),
                                fontSize = 13.sp, color = confidenceColor(r.confidence),
                            )
                        }
                        Text("${r.total} ta", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

fun confidenceColor(c: String) = when (c) {
    "yuqori" -> Color(0xFF2E7D32)
    "past" -> Color(0xFFC62828)
    else -> Color(0xFFE65100)
}
