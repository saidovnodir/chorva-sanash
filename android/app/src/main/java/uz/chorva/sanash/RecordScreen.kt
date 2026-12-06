package uz.chorva.sanash

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecordScreen(onRecorded: (Uri) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasPermission = ok
        if (!ok) { Toast.makeText(ctx, "Kameraga ruxsat kerak", Toast.LENGTH_LONG).show(); onBack() }
    }
    LaunchedEffect(Unit) { if (!hasPermission) permLauncher.launch(Manifest.permission.CAMERA) }
    if (!hasPermission) return

    val previewView = remember { PreviewView(ctx) }
    val videoCapture = remember {
        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))
            )
            .build()
        VideoCapture.withOutput(recorder)
    }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var seconds by remember { mutableLongStateOf(0L) }

    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, videoCapture)
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            recording?.stop()
            if (future.isDone) future.get().unbindAll()
        }
    }

    fun start() {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "sanash_$name.mp4")
        seconds = 0
        recording = videoCapture.output
            .prepareRecording(ctx, FileOutputOptions.Builder(file).build())
            .start(ContextCompat.getMainExecutor(ctx)) { event ->
                when (event) {
                    is VideoRecordEvent.Status ->
                        seconds = event.recordingStats.recordedDurationNanos / 1_000_000_000
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        if (!event.hasError() || event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                            onRecorded(Uri.fromFile(file))
                        } else {
                            Toast.makeText(ctx, "Yozishda xato: ${event.error}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())

        // Yuqori panel
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording == null) {
                TextButton(onClick = onBack) { Text("‹ Orqaga", color = Color.White, fontSize = 18.sp) }
            } else Spacer(Modifier)
            if (recording != null) {
                Text(
                    "● %02d:%02d".format(seconds / 60, seconds % 60),
                    color = Color.Red, fontSize = 20.sp,
                    modifier = Modifier.background(Color(0x99000000)).padding(8.dp),
                )
            }
        }

        // Yozish tugmasi
        Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp)
                .size(84.dp).clip(CircleShape).background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            Button(
                onClick = { if (recording == null) start() else recording?.stop() },
                shape = if (recording == null) CircleShape else MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                modifier = Modifier.size(if (recording == null) 70.dp else 44.dp),
                contentPadding = PaddingValues(0.dp),
            ) {}
        }
        if (recording == null) {
            Text(
                "Hayvonlar to'liq o'tib bo'lguncha yozing",
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 140.dp)
                    .background(Color(0x99000000)).padding(8.dp),
            )
        }
    }
}
