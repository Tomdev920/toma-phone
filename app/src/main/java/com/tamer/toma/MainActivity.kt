package com.tamer.toma

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.tamer.toma.core.Prefs
import com.tamer.toma.core.TomaLog
import com.tamer.toma.live.LiveSession
import com.tamer.toma.live.MicService
import java.io.File

/**
 * شاشة واحدة: المفتاح، زرار واحد، واللوج.
 * مفيش وضع تاني ولا إعدادات تانية.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TomaLog.mirror = { line -> runOnUiThread { lastLines = (listOf(line) + lastLines).take(60) } }
        setContent { MaterialTheme { Screen() } }
    }

    companion object {
        @Volatile var lastLines: List<String> = emptyList()
    }

    @Composable
    private fun Screen() {
        var key by remember { mutableStateOf(Prefs.geminiKey(this)) }
        var running by remember { mutableStateOf(LiveSession.isActive()) }
        var lines by remember { mutableStateOf(lastLines) }
        var status by remember { mutableStateOf("") }

        val micPerm = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                MicService.start(this)
                val err = LiveSession.start(this)
                running = err == null
                status = err ?: "شغالة"
            } else {
                status = "لازم إذن المايك"
            }
        }

        fun toggle() {
            if (running) {
                LiveSession.stop("المستخدم وقف")
                MicService.stop(this)
                running = false
                status = "وقفت"
                return
            }
            Prefs.setGeminiKey(this, key.trim())
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                micPerm.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
            MicService.start(this)
            val err = LiveSession.start(this)
            running = err == null
            status = err ?: "شغالة"
        }

        Column(
            Modifier.fillMaxSize().background(Color(0xFF141110)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("تومة 1.0.0", color = Color(0xFFE9E2D9), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("الصوت والجلسة — الطبقة الأولى", color = Color(0xFF9C948B), fontSize = 12.sp)
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; Prefs.setGeminiKey(this, it.trim()) },
                label = { Text("مفتاح Gemini") },
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { toggle() }, modifier = Modifier.weight(1f)) {
                    Text(if (running) "وقف" else "اتكلم")
                }
                Button(
                    onClick = {
                        lines = runCatching {
                            File(filesDir, "toma.log").readLines().takeLast(60).reversed()
                        }.getOrDefault(emptyList())
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("اللوج") }
            }
            if (status.isNotBlank()) Text(status, color = Color(0xFFE0A46B), fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                lines.forEach { l ->
                    Text(l, color = Color(0xFFBFB7AD), fontSize = 10.sp)
                }
            }
        }
    }
}
