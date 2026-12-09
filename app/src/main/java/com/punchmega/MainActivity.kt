package com.punchmega

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.punchmega.core.mega.MegaUrlParser

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); accept(intent)
        setContent {
            MaterialTheme {
                var text by remember { incoming }
                var tab by remember { mutableIntStateOf(0) }
                Scaffold(bottomBar = { NavigationBar { listOf("Explore", "Downloads", "Settings").forEachIndexed { i, title -> NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(title.take(1)) }, label = { Text(title) }) } } }) { padding ->
                    Column(Modifier.padding(padding).padding(24.dp)) {
                        Text("PunchMega", style = MaterialTheme.typography.headlineMedium)
                        Spacer(Modifier.height(24.dp))
                        when (tab) {
                            0 -> { OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Mega link") }, modifier = Modifier.fillMaxWidth()); if (text.isNotBlank()) Text(if (MegaUrlParser.parse(text) == null) "Enter a public Mega link" else "Link recognized") }
                            1 -> Text("No downloads yet")
                            2 -> Text("Save location: Downloads/PunchMega")
                        }
                    }
                }
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); accept(intent) }
    private fun accept(intent: Intent?) { incoming.value = when (intent?.action) { Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT); Intent.ACTION_VIEW -> intent.dataString; else -> null } ?: "" }
}
