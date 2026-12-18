package com.glistogram.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TgBlue = Color(0xFF229ED9)
private val Page = Color(0xFFF4F7FA)
private val Ink = Color(0xFF17212B)
private val Muted = Color(0xFF8796A5)
private val Green = Color(0xFF4FAE73)

private data class ChatPreview(val title: String, val preview: String, val time: String, val avatar: String, val unread: Int = 0, val online: Boolean = false)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GlistogramApp() }
    }
}

@Composable
fun GlistogramApp() {
    var page by remember { mutableStateOf("chats") }
    var selected by remember { mutableStateOf("Избранное") }
    var search by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val previews = remember {
        listOf(
            ChatPreview("Избранное", "Здесь будут ваши сохранённые сообщения", "сейчас", "★", online = true),
            ChatPreview("Команда Глистограм", "Добро пожаловать в Глистограм!", "12:42", "G", 2, true),
            ChatPreview("Новости", "Обновления и важные объявления", "Вчера", "◉", 1),
            ChatPreview("Общий чат", "Общайтесь с другими участниками", "Пн", "群")
        )
    }
    val localMessages = remember { mutableStateMapOf<String, MutableList<String>>() }
    val currentMessages = localMessages.getOrPut(selected) {
        mutableStateListOf("Добро пожаловать в Глистограм!", "Это демонстрационный чат. Скоро здесь появится синхронизация между устройствами.")
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = TgBlue, background = Page, surface = Color.White)) {
        when (page) {
            "chat" -> ChatScreen(
                title = selected,
                messages = currentMessages,
                value = message,
                onValueChange = { message = it },
                onBack = { page = "chats" },
                onSend = {
                    if (message.isNotBlank()) {
                        currentMessages.add(message.trim())
                        message = ""
                    }
                }
            )
            "settings" -> SettingsScreen(onBack = { page = "chats" })
            "profile" -> ProfileScreen(onBack = { page = "chats" })
            else -> ChatsScreen(
                search = search,
                onSearch = { search = it },
                chats = previews.filter { it.title.contains(search, ignoreCase = true) },
                onOpen = { selected = it; page = "chat" },
                onSettings = { page = "settings" },
                onProfile = { page = "profile" }
            )
        }
    }
}

@Composable
private fun ChatsScreen(
    search: String,
    onSearch: (String) -> Unit,
    chats: List<ChatPreview>,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onProfile: () -> Unit
) {
    Scaffold(
        containerColor = Page,
        topBar = {
            Column {
                Row(
                    Modifier.fillMaxWidth().background(TgBlue).statusBarsPadding().padding(horizontal = 18.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White.copy(alpha = .18f)), contentAlignment = Alignment.Center) {
                        Text("G", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Глистограм", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Text("мессенджер", color = Color.White.copy(alpha = .82f), fontSize = 12.sp)
                    }
                    IconButton(onClick = onProfile) { Icon(Icons.Default.Person, null, tint = Color.White) }
                    IconButton(onClick = onSettings) { Icon(Icons.Default.MoreVert, null, tint = Color.White) }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(14.dp)).background(Color.White).padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Search, null, tint = Muted)
                    Spacer(Modifier.width(9.dp))
                    BasicTextField(
                        value = search, onValueChange = onSearch, singleLine = true,
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (search.isEmpty()) Text("Поиск чатов", color = Muted, fontSize = 15.sp)
                            inner()
                        }
                    )
                }
            }
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(Color.White).navigationBarsPadding().padding(vertical = 7.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                BottomItem("Чаты", "●", true, {})
                BottomItem("Контакты", "♙", false, onProfile)
                BottomItem("Настройки", "⚙", false, onSettings)
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onProfile, containerColor = TgBlue, contentColor = Color.White, shape = CircleShape) {
                Icon(Icons.Default.Edit, contentDescription = "Новое сообщение")
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Все чаты", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("${chats.size} чата", color = Muted, fontSize = 12.sp)
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 82.dp)) {
                items(chats) { chat ->
                    ChatRow(chat = chat, onClick = { onOpen(chat.title) })
                }
                if (chats.isEmpty()) item {
                    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                        Text("Ничего не найдено", color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatPreview, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color.White).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(if (chat.title == "Избранное") Color(0xFF7B91D8) else TgBlue), contentAlignment = Alignment.Center) {
            Text(chat.avatar, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(chat.time, color = Muted, fontSize = 11.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(chat.preview, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (chat.unread > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.clip(CircleShape).background(Green).padding(horizontal = 7.dp, vertical = 3.dp)) {
                        Text(chat.unread.toString(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    HorizontalDivider(color = Color(0xFFF0F2F4), thickness = .7.dp, modifier = Modifier.padding(start = 83.dp))
}

@Composable
private fun BottomItem(label: String, glyph: String, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 17.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(glyph, color = if (selected) TgBlue else Muted, fontSize = 21.sp)
        Text(label, color = if (selected) TgBlue else Muted, fontSize = 10.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun ChatScreen(
    title: String,
    messages: List<String>,
    value: String,
    onValueChange: (String) -> Unit,
    onBack: () -> Unit,
    onSend: () -> Unit
) {
    Scaffold(
        containerColor = Color(0xFFE7EEF3),
        topBar = {
            Row(Modifier.fillMaxWidth().background(TgBlue).statusBarsPadding().padding(horizontal = 5.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) }
                Box(Modifier.size(39.dp).clip(CircleShape).background(Color.White.copy(alpha = .2f)), contentAlignment = Alignment.Center) {
                    Text(title.take(1), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("Глистограм", color = Color.White.copy(alpha = .8f), fontSize = 11.sp)
                }
                IconButton(onClick = {}) { Icon(Icons.Default.Call, null, tint = Color.White) }
                IconButton(onClick = {}) { Icon(Icons.Default.MoreVert, null, tint = Color.White) }
            }
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(Color.White).navigationBarsPadding().padding(horizontal = 9.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {}) { Icon(Icons.Default.AttachFile, null, tint = Muted) }
                Box(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(Page).padding(horizontal = 15.dp, vertical = 12.dp)) {
                    BasicTextField(value = value, onValueChange = onValueChange, modifier = Modifier.fillMaxWidth(), decorationBox = { inner ->
                        if (value.isEmpty()) Text("Сообщение", color = Muted, fontSize = 15.sp)
                        inner()
                    })
                }
                Spacer(Modifier.width(7.dp))
                IconButton(onClick = onSend, modifier = Modifier.size(45.dp).clip(CircleShape).background(TgBlue)) {
                    Icon(Icons.Default.Send, null, tint = Color.White)
                }
            }
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("Сегодня", Modifier.clip(CircleShape).background(Color(0xFFD4E3ED)).padding(horizontal = 12.dp, vertical = 5.dp), color = Color(0xFF526777), fontSize = 11.sp)
                }
            }
            items(messages) { text ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).background(Color(0xFFE0FFC9)).padding(horizontal = 12.dp, vertical = 9.dp)) {
                        Text(text, color = Ink, fontSize = 15.sp)
                        Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                            Text("сейчас", color = Color(0xFF6D8B68), fontSize = 10.sp)
                            Spacer(Modifier.width(3.dp))
                            Icon(Icons.Default.Check, null, tint = TgBlue, modifier = Modifier.size(13.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    Scaffold(containerColor = Page, topBar = { SimpleTopBar("Настройки", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingRow("Уведомления", "Настройка оповещений", "♢")
            SettingRow("Конфиденциальность", "Безопасность аккаунта", "▣")
            SettingRow("Оформление", "Тема и внешний вид", "◐")
            SettingRow("Данные и память", "Хранение и использование данных", "▤")
            SettingRow("Помощь", "Поддержка Глистограма", "?")
            Text("Глистограм · ранняя версия", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
private fun ProfileScreen(onBack: () -> Unit) {
    Scaffold(containerColor = Page, topBar = { SimpleTopBar("Профиль", onBack) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(20.dp))
            Box(Modifier.size(92.dp).clip(CircleShape).background(TgBlue), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Person, null, tint = Color.White, modifier = Modifier.size(52.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text("Мой профиль", color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text("Настройка профиля появится после подключения регистрации", color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun SimpleTopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(TgBlue).statusBarsPadding().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) }
        Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SettingRow(title: String, subtitle: String, glyph: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Color.White).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Color(0xFFE6F4FB)), contentAlignment = Alignment.Center) {
            Text(glyph, color = TgBlue, fontSize = 19.sp)
        }
        Spacer(Modifier.width(13.dp))
        Column {
            Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Muted, fontSize = 12.sp)
        }
    }
}
