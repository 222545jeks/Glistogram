package com.glistogram.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Blue = Color(0xFF2878D0)
private val Bg = Color(0xFFF2F5F9)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GlistogramApp() }
    }
}

@Composable
fun GlistogramApp() {
    var message by remember { mutableStateOf("") }
    val messages = remember { mutableStateListOf("Добро пожаловать в Глистограм!", "Это начало общего чата.") }
    MaterialTheme(colorScheme = lightColorScheme(primary = Blue, background = Bg)) {
        Column(Modifier.fillMaxSize().background(Bg)) {
            Row(Modifier.fillMaxWidth().background(Blue).padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) { Text("G", color = Blue, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.width(12.dp))
                Column { Text("Глистограм", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold); Text("публичный чат", color = Color.White.copy(alpha = .8f), fontSize = 12.sp) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(messages) { item ->
                    Surface(color = Color.White, shape = RoundedCornerShape(16.dp), shadowElevation = 1.dp) {
                        Text(item, Modifier.fillMaxWidth().padding(14.dp), color = Color(0xFF202938), fontSize = 15.sp)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(Color.White).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = message, onValueChange = { message = it }, modifier = Modifier.weight(1f), placeholder = { Text("Сообщение…") }, shape = RoundedCornerShape(24.dp), singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = { if (message.isNotBlank()) { messages.add(message.trim()); message = "" } }, shape = CircleShape, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)) { Text("➤") }
            }
        }
    }
}
