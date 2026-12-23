package com.ziquetic.zpixel

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ziquetic.zpixel.ui.EditorModel
import com.ziquetic.zpixel.ui.EditorScreen
import com.ziquetic.zpixel.ui.HomeShell
import com.ziquetic.zpixel.ui.Night
import com.ziquetic.zpixel.ui.ZTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent { ZTheme { App() } }
    }
}

@Composable
private fun App(model: EditorModel = viewModel()) {
    val view = LocalView.current
    view.keepScreenOn = model.busy != null || model.preview.playing

    Surface(Modifier.fillMaxSize(), color = Night) {
        Box(Modifier.fillMaxSize()) {
            if (model.open) EditorScreen(model) else HomeShell(model)
            model.message?.let { message ->
                LaunchedEffect(message) {
                    delay(3500)
                    model.message = null
                }
                Snackbar(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 84.dp)) {
                    Text(message)
                }
            }
        }
    }
    BusyDialog(model)
    ExportedDialog(model)
}

@Composable
private fun BusyDialog(model: EditorModel) {
    val busy = model.busy ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text(busy.label) },
        text = {
            Column {
                if (busy.progress < 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { busy.progress }, modifier = Modifier.fillMaxWidth())
                    Text("${(busy.progress * 100).toInt()}%  ·  keep the app open", Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { if (busy.progress >= 0) TextButton(model::cancel) { Text("Cancel") } },
    )
}

@Composable
private fun ExportedDialog(model: EditorModel) {
    val uri = model.exported ?: return
    val context = LocalContext.current
    fun send(intent: Intent) {
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(intent, null)) }
    }
    AlertDialog(
        onDismissRequest = { model.exported = null },
        title = { Text("Saved to gallery") },
        text = { Text("Your video is in Movies/ZPixel.") },
        confirmButton = {
            TextButton({ send(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)) }) { Text("Share") }
        },
        dismissButton = {
            TextButton({ send(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")) }) { Text("Play") }
            TextButton({ model.exported = null }) { Text("Close") }
        },
    )
}
