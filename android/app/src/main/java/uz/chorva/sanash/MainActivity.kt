package uz.chorva.sanash

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

sealed class Screen {
    data object Home : Screen()
    data object Record : Screen()
    data class Prepare(val uri: Uri) : Screen()
    data class Result(val jobId: String) : Screen()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF2E7D32))) {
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
            onRecord = { screen = Screen.Record },
            onPicked = { screen = Screen.Prepare(it) },
        )
        Screen.Record -> RecordScreen(
            onRecorded = { screen = Screen.Prepare(it) },
            onBack = { screen = Screen.Home },
        )
        is Screen.Prepare -> PrepareScreen(
            uri = s.uri,
            onUploaded = { screen = Screen.Result(it) },
            onBack = { screen = Screen.Home },
        )
        is Screen.Result -> ResultScreen(
            jobId = s.jobId,
            onDone = { screen = Screen.Home },
        )
    }
}

@Composable
fun HomeScreen(onRecord: () -> Unit, onPicked: (Uri) -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(Prefs.serverUrl(ctx)) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPicked(uri)
    }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Chorva sanash", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Qo'y, qo'zi va echkilarni darvozadan o'tish videosi bo'yicha sanaydi")
        Spacer(Modifier.height(16.dp))

        Button(onClick = onRecord, modifier = Modifier.fillMaxWidth().height(72.dp)) {
            Icon(Icons.Default.Videocam, null)
            Spacer(Modifier.width(12.dp))
            Text("Videoga olish", fontSize = 20.sp)
        }
        OutlinedButton(
            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
            modifier = Modifier.fillMaxWidth().height(72.dp),
        ) {
            Icon(Icons.Default.PhotoLibrary, null)
            Spacer(Modifier.width(12.dp))
            Text("Galereyadan video tanlash", fontSize = 18.sp)
        }

        Spacer(Modifier.weight(1f))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Videoga olish bo'yicha maslahat", fontWeight = FontWeight.Bold)
                Text("• Telefonni shtativga qo'ying, qo'lda ushlamang\n" +
                     "• Darvozaga yuqoridan qiya burchakda qarating\n" +
                     "• Hayvonlar 1–3 tadan o'tadigan tor yo'lak tanlang\n" +
                     "• Kunduzi, yorug'da oling")
            }
        }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it; Prefs.setServerUrl(ctx, it) },
            label = { Text("Server manzili") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
