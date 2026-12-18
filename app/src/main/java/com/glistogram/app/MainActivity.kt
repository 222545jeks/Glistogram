package com.glistogram.app

import android.content.Context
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
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val SUPABASE_URL = "https://gajunzjnskhlyltoevhj.supabase.co"
private const val SUPABASE_KEY = "sb_publishable_sEqwpmd8TkiOHlH_sHZZhA_ATgPJJk2"
private val Blue = Color(0xFF527DA3)
private val Bg = Color(0xFFF1F5F8)
private val Ink = Color(0xFF17212B)
private val Muted = Color(0xFF81909D)

data class UserSession(val accessToken: String, val refreshToken: String, val userId: String, val email: String, val displayName: String)
data class ChatMessage(val id: String, val authorId: String, val authorName: String, val content: String, val createdAt: String)
data class MessengerConversation(val id: String, val kind: String, val title: String, val description: String)
data class PublicProfile(val userId: String, val username: String?, val displayName: String, val bio: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GlistogramApp(this) }
    }
}

private object Backend {
    private fun request(path: String, method: String = "GET", token: String? = null, body: JSONObject? = null, prefer: String? = null): String {
        val conn = (URL("$SUPABASE_URL$path").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("apikey", SUPABASE_KEY)
            conn.setRequestProperty("Authorization", "Bearer ${token ?: SUPABASE_KEY}")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            if (prefer != null) conn.setRequestProperty("Prefer", prefer)
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val result = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val message = try { JSONObject(result).optString("msg", JSONObject(result).optString("message", result)) } catch (_: Exception) { result }
                throw IllegalStateException(if (message.isBlank()) "Ошибка сервера ($code)" else message)
            }
            return result
        } finally { conn.disconnect() }
    }

    suspend fun sendEmailCode(email: String, displayName: String, register: Boolean) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email.trim()).put("create_user", register)
        if (register) body.put("data", JSONObject().put("display_name", displayName.trim()))
        request("/auth/v1/otp", "POST", body = body)
    }

    suspend fun verifyEmailCode(context: Context, email: String, code: String, displayName: String): UserSession = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email.trim()).put("token", code.trim()).put("type", "email")
        val data = JSONObject(request("/auth/v1/verify", "POST", body = body))
        val user = data.getJSONObject("user")
        val metadata = user.optJSONObject("user_metadata")
        val resolvedName = displayName.trim().ifBlank { metadata?.optString("display_name")?.takeIf { it.isNotBlank() } ?: email.substringBefore("@") }
        UserSession(data.getString("access_token"), data.optString("refresh_token"), user.getString("id"), email.trim(), resolvedName)
            .also { save(context, it) }
    }

    suspend fun loadMessages(session: UserSession): List<ChatMessage> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_messages?select=id,author_id,author_name,content,created_at&order=created_at.asc&limit=100", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            ChatMessage(item.getString("id"), item.getString("author_id"), item.optString("author_name", "Пользователь"), item.getString("content"), item.optString("created_at"))
        }
    }

    suspend fun sendMessage(session: UserSession, content: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("author_id", session.userId).put("author_name", session.displayName.take(40)).put("content", content.take(4000))
        request("/rest/v1/glistogram_messages", "POST", session.accessToken, body, "return=minimal")
    }

    suspend fun searchProfiles(session: UserSession, query: String): List<PublicProfile> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode("*${query.trim()}*", "UTF-8")
        val raw = request("/rest/v1/glistogram_profiles?select=user_id,username,display_name,bio&display_name=ilike.$encoded&order=display_name.asc&limit=50", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            PublicProfile(item.getString("user_id"), item.optString("username").takeIf { it.isNotBlank() && it != "null" },
                item.optString("display_name", "Пользователь"), item.optString("bio", ""))
        }.filter { it.userId != session.userId }
    }

    suspend fun loadConversations(session: UserSession): List<MessengerConversation> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_participants?select=conversation_id,glistogram_conversations!inner(id,kind,title,description,updated_at)&user_id=eq.${session.userId}&order=joined_at.desc", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { i ->
            val relation = array.getJSONObject(i).optJSONObject("glistogram_conversations") ?: return@mapNotNull null
            MessengerConversation(relation.getString("id"), relation.getString("kind"),
                relation.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: when (relation.optString("kind")) {
                    "direct" -> "Личный чат"
                    "channel" -> "Канал"
                    else -> "Группа"
                }, relation.optString("description", ""))
        }
    }

    suspend fun createDirect(session: UserSession, otherUserId: String): String = withContext(Dispatchers.IO) {
        request("/rest/v1/rpc/glistogram_create_direct", "POST", session.accessToken,
            JSONObject().put("other_user", otherUserId)).trim().trim('"')
    }

    suspend fun createGroup(session: UserSession, title: String, description: String, channel: Boolean = false): String = withContext(Dispatchers.IO) {
        val function = if (channel) "glistogram_create_channel" else "glistogram_create_group"
        val titleKey = if (channel) "channel_title" else "group_title"
        request("/rest/v1/rpc/$function", "POST", session.accessToken,
            JSONObject().put(titleKey, title.trim()).put(if (channel) "channel_description" else "group_description", description.trim())).trim().trim('"')
    }

    suspend fun loadConversationMessages(session: UserSession, conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_chat_messages?select=id,sender_id,body,created_at&conversation_id=eq.$conversationId&deleted_at=is.null&order=created_at.asc&limit=100", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            val authorId = item.getString("sender_id")
            ChatMessage(item.getString("id"), authorId,
                if (authorId == session.userId) session.displayName else "Пользователь",
                item.getString("body"), item.optString("created_at"))
        }
    }

    suspend fun sendConversationMessage(session: UserSession, conversationId: String, content: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("conversation_id", conversationId).put("sender_id", session.userId).put("body", content.take(4000))
        request("/rest/v1/glistogram_chat_messages", "POST", session.accessToken, body, "return=minimal")
    }

    fun save(context: Context, session: UserSession) {
        context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE).edit()
            .putString("access", session.accessToken).putString("refresh", session.refreshToken)
            .putString("id", session.userId).putString("email", session.email).putString("name", session.displayName).apply()
    }
    fun restore(context: Context): UserSession? {
        val p = context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE)
        val access = p.getString("access", null) ?: return null
        val id = p.getString("id", null) ?: return null
        return UserSession(access, p.getString("refresh", "") ?: "", id, p.getString("email", "") ?: "", p.getString("name", "Пользователь") ?: "Пользователь")
    }
    fun clear(context: Context) { context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE).edit().clear().apply() }
}

@Composable
fun GlistogramApp(context: Context) {
    var session by remember { mutableStateOf(Backend.restore(context)) }
    var authTab by remember { mutableStateOf(false) }
    var codeSent by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var homeTab by remember { mutableStateOf("Чаты") }
    var openGeneralChat by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    MaterialTheme(colorScheme = lightColorScheme(primary = Blue, background = Bg, surface = Color.White)) {
        if (session == null) {
            AuthScreen(authTab, { authTab = it; codeSent = false; code = ""; error = "" }, codeSent,
                email, { email = it }, code, { code = it }, displayName, { displayName = it }, error, busy,
                onBack = { codeSent = false; code = ""; error = "" },
                onRequestCode = {
                    scope.launch {
                        busy = true; error = ""
                        try { Backend.sendEmailCode(email, displayName, authTab); codeSent = true }
                        catch (e: Exception) { error = e.message ?: "Не удалось отправить код" }
                        busy = false
                    }
                },
                onVerify = {
                    scope.launch {
                        busy = true; error = ""
                        try {
                            val result = Backend.verifyEmailCode(context, email, code, displayName)
                            session = result; messages = Backend.loadMessages(result)
                        } catch (e: Exception) { error = e.message ?: "Неверный код или срок его действия истёк" }
                        busy = false
                    }
                })
        } else {
            LaunchedEffect(session?.userId) {
                val active = session ?: return@LaunchedEffect
                while (true) {
                    try { messages = Backend.loadMessages(active); error = "" }
                    catch (e: Exception) { error = e.message ?: "Нет связи с сервером" }
                    delay(5000)
                }
            }
            if (openGeneralChat) {
                ChatScreen(session!!, messages, message, { message = it }, error, {
                    val active = session ?: return@ChatScreen
                    val text = message.trim()
                    if (text.isNotEmpty() && !busy) scope.launch {
                        busy = true
                        try { Backend.sendMessage(active, text); message = ""; messages = Backend.loadMessages(active); error = "" }
                        catch (e: Exception) { error = e.message ?: "Не удалось отправить сообщение" }
                        busy = false
                    }
                }, { openGeneralChat = false }, busy)
            } else {
                HomeScreen(session!!, homeTab, { homeTab = it }, search, { search = it },
                    onOpenGeneral = { openGeneralChat = true },
                    onLogout = {
                        Backend.clear(context); session = null; messages = emptyList(); codeSent = false; code = ""
                    })
            }
        }
    }
}


@Composable
private fun HomeScreen(
    session: UserSession,
    tab: String,
    onTab: (String) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    onOpenGeneral: () -> Unit,
    onLogout: () -> Unit
) {
    val filtered = "Общий чат".contains(search.trim(), ignoreCase = true)
    Scaffold(
        containerColor = Bg,
        topBar = {
            Column(Modifier.fillMaxWidth().background(Blue).statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White.copy(alpha = .2f)), contentAlignment = Alignment.Center) {
                        Text("G", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Глистограм", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Text("мессенджер", color = Color.White.copy(alpha = .82f), fontSize = 11.sp)
                    }
                    Text("⋮", color = Color.White, fontSize = 27.sp, modifier = Modifier.clickable { onTab("Настройки") }.padding(horizontal = 8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(horizontal = 13.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("⌕", color = Muted, fontSize = 23.sp)
                    Spacer(Modifier.width(9.dp))
                    BasicTextField(search, onSearch, Modifier.fillMaxWidth().padding(vertical = 11.dp), singleLine = true, decorationBox = { inner ->
                        if (search.isEmpty()) Text("Поиск", color = Muted, fontSize = 14.sp)
                        inner()
                    })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    listOf("Чаты", "Контакты", "Настройки").forEach { label ->
                        Column(Modifier.weight(1f).clickable { onTab(label) }.padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(label.uppercase(), color = Color.White, fontSize = 12.sp, fontWeight = if (tab == label) FontWeight.Bold else FontWeight.Medium)
                            Spacer(Modifier.height(9.dp))
                            Box(Modifier.fillMaxWidth().height(3.dp).background(if (tab == label) Color.White else Color.Transparent))
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (tab == "Чаты") {
                FloatingActionButton(onClick = onOpenGeneral, containerColor = Blue, contentColor = Color.White) {
                    Text("+", fontSize = 28.sp)
                }
            }
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(Color.White).navigationBarsPadding().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("Чаты" to "▤", "Контакты" to "♙", "Настройки" to "⚙").forEach { (label, glyph) ->
                    Column(Modifier.weight(1f).clickable { onTab(label) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(glyph, color = if (tab == label) Blue else Muted, fontSize = 21.sp)
                        Text(label, color = if (tab == label) Blue else Muted, fontSize = 10.sp, fontWeight = if (tab == label) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    ) { padding ->
        when (tab) {
            "Чаты" -> {
                Column(Modifier.fillMaxSize().padding(padding)) {
                    if (filtered) {
                        Row(Modifier.fillMaxWidth().clickable { onOpenGeneral() }.background(Color.White).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
                                Text("G", color = Blue, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                            }
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Общий чат", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                Text("Общая переписка участников Глистограма", color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("›", color = Muted, fontSize = 25.sp)
                        }
                        HorizontalDivider(color = Color(0xFFE9EDF0))
                    }
                    if (search.isNotBlank() && !filtered) {
                        EmptyState("Ничего не найдено", "Попробуйте изменить поисковый запрос")
                    } else if (search.isBlank()) {
                        EmptyState("Пока здесь один общий чат", "Личные переписки, группы и каналы появятся в следующих этапах разработки.")
                        Row(Modifier.fillMaxWidth().clickable { onOpenGeneral() }.background(Color.White).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
                                Text("G", color = Blue, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                            }
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Общий чат", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                Text("Общая переписка участников Глистограма", color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text("›", color = Muted, fontSize = 25.sp)
                        }
                    }
                }
            }
            "Контакты" -> EmptyState("Контакты", "Список пользователей и поиск по имени подключим следующим этапом. Сейчас приложение не показывает вымышленные контакты.")
            else -> {
                Column(Modifier.fillMaxSize().padding(padding).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(54.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
                            Text(session.displayName.take(1).uppercase(), color = Blue, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(session.displayName, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(session.email, color = Muted, fontSize = 12.sp)
                        }
                    }
                    Text("Настройки", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Профиль создан через подтверждение электронной почты.", color = Muted, fontSize = 13.sp)
                    OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) { Text("Выйти из аккаунта") }
                    Text("Глистограм · ранняя версия", color = Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 42.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
            Text("G", color = Blue, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(15.dp))
        Text(title, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Text(subtitle, color = Muted, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun AuthScreen(register: Boolean, onTab: (Boolean) -> Unit, codeSent: Boolean,
    email: String, onEmail: (String) -> Unit, code: String, onCode: (String) -> Unit,
    name: String, onName: (String) -> Unit, error: String, busy: Boolean, onBack: () -> Unit,
    onRequestCode: () -> Unit, onVerify: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Color(0xFFF4F6F8)).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(82.dp).clip(CircleShape).background(Blue), contentAlignment = Alignment.Center) {
            Text("G", color = Color.White, fontSize = 46.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Text("Глистограм", color = Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text("Общайтесь без границ", color = Muted, fontSize = 14.sp)
        Spacer(Modifier.height(30.dp))
        if (!codeSent) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White).padding(4.dp)) {
                listOf(false to "Вход", true to "Регистрация").forEach { (value, label) ->
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp)).background(if (register == value) Blue else Color.White)
                        .clickable { onTab(value) }.padding(12.dp), contentAlignment = Alignment.Center) {
                        Text(label, color = if (register == value) Color.White else Muted, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (register) AuthField(name, onName, "Ваше имя")
            AuthField(email, onEmail, "Электронная почта")
            if (error.isNotBlank()) Text(error, color = Color(0xFFB3261E), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = onRequestCode, enabled = !busy && email.contains("@") && (!register || name.isNotBlank()),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text(if (busy) "Отправляем…" else "Получить код на почту")
            }
            Text("Без пароля и ссылок: одноразовый код на почту.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
        } else {
            Text("Проверьте почту", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Мы отправили код на $email", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
            AuthField(code, { onCode(it.filter(Char::isDigit).take(6)) }, "Код из письма")
            if (error.isNotBlank()) Text(error, color = Color(0xFFB3261E), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = onVerify, enabled = !busy && code.length == 6,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text(if (busy) "Проверяем…" else "Подтвердить и войти")
            }
            TextButton(onClick = onBack) { Text("Изменить адрес") }
            Text("Код действует ограниченное время. Не сообщайте его никому.", color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun AuthField(value: String, onValue: (String) -> Unit, hint: String, secret: Boolean = false) {
    OutlinedTextField(value, onValue, modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), label = { Text(hint) },
        singleLine = true, visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        shape = RoundedCornerShape(13.dp))
}

@Composable
private fun ChatScreen(session: UserSession, messages: List<ChatMessage>, value: String, onValue: (String) -> Unit,
                       error: String, onSend: () -> Unit, onLogout: () -> Unit, busy: Boolean) {
    Scaffold(
        containerColor = Color(0xFFE6EBEF),
        topBar = {
            Row(Modifier.fillMaxWidth().background(Blue).statusBarsPadding().padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White.copy(alpha = .2f)), contentAlignment = Alignment.Center) {
                    Text("G", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp)
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text("Глистограм", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("общий чат · ${session.displayName}", color = Color.White.copy(alpha = .85f), fontSize = 11.sp)
                }
                IconButton(onClick = onLogout) { Icon(Icons.Default.Logout, null, tint = Color.White) }
            }
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(Color.White).navigationBarsPadding().padding(horizontal = 9.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(Bg).padding(horizontal = 15.dp, vertical = 13.dp)) {
                    BasicTextField(value, onValue, modifier = Modifier.fillMaxWidth(), decorationBox = { inner ->
                        if (value.isEmpty()) Text("Сообщение", color = Muted)
                        inner()
                    })
                }
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onSend, enabled = !busy && value.isNotBlank(), modifier = Modifier.size(46.dp).clip(CircleShape).background(Blue)) {
                    Icon(Icons.Default.Send, null, tint = Color.White)
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (error.isNotBlank()) Text(error, Modifier.fillMaxWidth().background(Color(0xFFFFE8E6)).padding(8.dp), color = Color(0xFF9B1C13), fontSize = 12.sp)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Сообщения синхронизируются через интернет", Modifier.clip(CircleShape).background(Color(0xFFD5E0E7)).padding(horizontal = 12.dp, vertical = 6.dp), color = Color(0xFF526777), fontSize = 10.sp)
                    }
                }
                items(messages, key = { it.id }) { item ->
                    val mine = item.authorId == session.userId
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Column(Modifier.widthIn(max = 310.dp).clip(RoundedCornerShape(15.dp, 15.dp, if (mine) 4.dp else 15.dp, if (mine) 15.dp else 4.dp))
                            .background(if (mine) Color(0xFFEEFFDE) else Color.White).padding(horizontal = 12.dp, vertical = 9.dp)) {
                            if (!mine) Text(item.authorName, color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(item.content, color = Ink, fontSize = 15.sp)
                            Text(item.createdAt.replace("T", " ").take(16), Modifier.align(Alignment.End), color = Muted, fontSize = 9.sp)
                        }
                    }
                }
            }
        }
    }
}
