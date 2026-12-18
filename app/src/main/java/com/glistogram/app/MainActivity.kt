package com.glistogram.app

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.media.MediaPlayer
import java.io.File
import android.app.DownloadManager
import android.net.Uri
import android.os.Environment
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.net.URL
import java.net.URLEncoder

private const val SUPABASE_URL = "https://gajunzjnskhlyltoevhj.supabase.co"
private const val SUPABASE_KEY = "sb_publishable_sEqwpmd8TkiOHlH_sHZZhA_ATgPJJk2"
private val Blue = Color(0xFF527DA3)
private val Bg = Color(0xFFF1F5F8)
private val Ink = Color(0xFF17212B)
private val Muted = Color(0xFF81909D)

data class UserSession(val accessToken: String, val refreshToken: String, val userId: String, val email: String, val displayName: String, val expiresAt: Long = 0L)
data class ChatMessage(val id: String, val authorId: String, val authorName: String, val content: String, val createdAt: String, val replyTo: String? = null, val editedAt: String? = null, val messageType: String = "text", val attachmentPath: String? = null, val forwardedFromName: String? = null)
data class MessengerConversation(val id: String, val kind: String, val title: String, val description: String)
data class PublicProfile(val userId: String, val username: String?, val displayName: String, val bio: String)
data class ChatParticipant(val userId: String, val displayName: String, val username: String?, val role: String, val lastReadAt: String?)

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
        UserSession(data.getString("access_token"), data.optString("refresh_token"), user.getString("id"), email.trim(), resolvedName, data.optLong("expires_at", System.currentTimeMillis() / 1000 + data.optLong("expires_in", 3600)))
            .also { save(context, it) }
    }

    suspend fun refreshSession(context: Context, session: UserSession): UserSession = withContext(Dispatchers.IO) {
        if (session.refreshToken.isBlank()) throw IllegalStateException("Сессия истекла. Войдите снова.")
        val body = JSONObject().put("refresh_token", session.refreshToken)
        val data = JSONObject(request("/auth/v1/token?grant_type=refresh_token", "POST", body = body))
        val user = data.optJSONObject("user")
        val refreshed = UserSession(
            data.getString("access_token"),
            data.optString("refresh_token", session.refreshToken),
            user?.optString("id")?.takeIf { it.isNotBlank() } ?: session.userId,
            session.email,
            session.displayName,
            data.optLong("expires_at", System.currentTimeMillis() / 1000 + data.optLong("expires_in", 3600))
        )
        save(context, refreshed)
        refreshed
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
        val raw = request("/rest/v1/glistogram_profiles?select=user_id,username,display_name,bio&or=(display_name.ilike.$encoded,username.ilike.$encoded)&order=display_name.asc&limit=50", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            PublicProfile(item.getString("user_id"), item.optString("username").takeIf { it.isNotBlank() && it != "null" },
                item.optString("display_name", "Пользователь"), item.optString("bio", ""))
        }.filter { it.userId != session.userId }
    }

    suspend fun loadConversations(session: UserSession): List<MessengerConversation> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_participants?select=conversation_id,glistogram_conversations!inner(id,kind,title,description,updated_at,glistogram_participants(user_id,glistogram_profiles!glistogram_participants_user_profile_fkey(display_name)))&user_id=eq.${session.userId}&order=glistogram_conversations(updated_at).desc", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { i ->
            val relation = array.getJSONObject(i).optJSONObject("glistogram_conversations") ?: return@mapNotNull null
            val kind = relation.getString("kind")
            val members = relation.optJSONArray("glistogram_participants")
            val peerName = if (members == null) null else (0 until members.length()).firstNotNullOfOrNull { index ->
                val member = members.getJSONObject(index)
                if (member.optString("user_id") == session.userId) null
                else member.optJSONObject("glistogram_profiles")?.optString("display_name")?.takeIf { it.isNotBlank() }
            }
            MessengerConversation(relation.getString("id"), kind,
                relation.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: when (kind) {
                    "direct" -> peerName ?: "Личный чат"
                    "channel" -> "Канал"
                    else -> "Группа"
                }, relation.optString("description", ""))
        }
    }

    suspend fun loadMyProfile(session: UserSession): PublicProfile? = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_profiles?select=user_id,username,display_name,bio&user_id=eq.${session.userId}&limit=1", token = session.accessToken)
        val rows = JSONArray(raw)
        if (rows.length() == 0) null else {
            val row = rows.getJSONObject(0)
            PublicProfile(row.getString("user_id"), row.optString("username").takeIf { it.isNotBlank() && it != "null" },
                row.optString("display_name", session.displayName), row.optString("bio", ""))
        }
    }

    suspend fun updateMyProfile(session: UserSession, displayName: String, username: String, bio: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("display_name", displayName.trim()).put("bio", bio.trim().take(160))
            
        if (username.isBlank()) body.put("username", JSONObject.NULL) else body.put("username", username.trim())
        request("/rest/v1/glistogram_profiles?user_id=eq.${session.userId}", "PATCH", session.accessToken, body, "return=minimal")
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

    suspend fun addParticipant(session: UserSession, conversationId: String, userId: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("target_conversation", conversationId).put("new_user", userId)
        request("/rest/v1/rpc/glistogram_add_participant", "POST", session.accessToken, body, "return=minimal")
    }

    suspend fun markConversationRead(session: UserSession, conversationId: String) = withContext(Dispatchers.IO) {
        request("/rest/v1/rpc/glistogram_mark_conversation_read", "POST", session.accessToken,
            JSONObject().put("target_conversation", conversationId), "return=minimal")
    }

    suspend fun loadParticipants(session: UserSession, conversationId: String): List<ChatParticipant> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_participants?select=user_id,role,last_read_at,glistogram_profiles!glistogram_participants_user_profile_fkey(display_name,username)&conversation_id=eq.$conversationId&order=joined_at.asc", token = session.accessToken)
        val rows = JSONArray(raw)
        (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val profile = row.optJSONObject("glistogram_profiles")
            ChatParticipant(row.getString("user_id"), profile?.optString("display_name")?.takeIf { it.isNotBlank() } ?: "Пользователь",
                profile?.optString("username")?.takeIf { it.isNotBlank() && it != "null" }, row.optString("role", "member"), row.optString("last_read_at").takeIf { it.isNotBlank() && it != "null" })
        }
    }

    suspend fun setParticipantRole(session: UserSession, conversationId: String, userId: String, role: String) = withContext(Dispatchers.IO) {
        request("/rest/v1/rpc/glistogram_set_participant_role", "POST", session.accessToken,
            JSONObject().put("target_conversation", conversationId).put("target_user", userId).put("new_role", role), "return=minimal")
    }

    suspend fun removeParticipant(session: UserSession, conversationId: String, userId: String) = withContext(Dispatchers.IO) {
        request("/rest/v1/rpc/glistogram_remove_participant", "POST", session.accessToken,
            JSONObject().put("target_conversation", conversationId).put("target_user", userId), "return=minimal")
    }

    suspend fun transferOwnership(session: UserSession, conversationId: String, newOwnerId: String) = withContext(Dispatchers.IO) {
        request("/rest/v1/rpc/glistogram_transfer_ownership", "POST", session.accessToken,
            JSONObject().put("target_conversation", conversationId).put("new_owner", newOwnerId), "return=minimal")
    }

    suspend fun loadConversationMessages(session: UserSession, conversationId: String): List<ChatMessage> = withContext(Dispatchers.IO) {
        val raw = request("/rest/v1/glistogram_chat_messages?select=id,sender_id,body,created_at,reply_to,edited_at,message_type,attachment_path,forwarded_from_name,glistogram_profiles!glistogram_chat_messages_sender_profile_fkey(display_name)&conversation_id=eq.$conversationId&deleted_at=is.null&order=created_at.asc&limit=100", token = session.accessToken)
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            val authorId = item.getString("sender_id")
            ChatMessage(item.getString("id"), authorId,
                item.optJSONObject("glistogram_profiles")?.optString("display_name")?.takeIf { it.isNotBlank() } ?: if (authorId == session.userId) session.displayName else "Пользователь",
                item.getString("body"), item.optString("created_at"), item.optString("reply_to").takeIf { it.isNotBlank() && it != "null" }, item.optString("edited_at").takeIf { it.isNotBlank() && it != "null" }, item.optString("message_type", "text"), item.optString("attachment_path").takeIf { it.isNotBlank() && it != "null" }, item.optString("forwarded_from_name").takeIf { it.isNotBlank() && it != "null" })
        }
    }

    suspend fun uploadAttachment(context: Context, session: UserSession, conversationId: String, uri: Uri): Pair<String, String> = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri) ?: if (uri.path?.endsWith(".m4a", true) == true) "audio/mp4" else "application/octet-stream"
        val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
        val displayName = "файл_${System.currentTimeMillis()}.$extension"
        val path = "$conversationId/${session.userId}/${java.util.UUID.randomUUID()}.$extension"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Не удалось прочитать файл")
        if (bytes.size > 15 * 1024 * 1024) throw IllegalStateException("Максимальный размер файла — 15 МБ")
        val encodedPath = path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8") }
        val conn = (URL("$SUPABASE_URL/storage/v1/object/glistogram-media/$encodedPath").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.setRequestProperty("apikey", SUPABASE_KEY)
            conn.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            conn.setRequestProperty("Content-Type", mime)
            conn.setRequestProperty("x-upsert", "false")
            conn.doOutput = true
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException(if (detail.isBlank()) "Не удалось загрузить файл ($code)" else detail)
            }
        } finally { conn.disconnect() }
        path to displayName
    }

    suspend fun sendAttachmentMessage(session: UserSession, conversationId: String, path: String, fileName: String, mime: String) = withContext(Dispatchers.IO) {
        val type = when {
            mime.startsWith("image/") -> "photo"
            mime.startsWith("video/") -> "video"
            mime.startsWith("audio/") -> "voice"
            else -> "file"
        }
        val body = JSONObject().put("conversation_id", conversationId).put("sender_id", session.userId)
            .put("body", fileName).put("message_type", type).put("attachment_path", path)
        request("/rest/v1/glistogram_chat_messages", "POST", session.accessToken, body, "return=minimal")
    }

    suspend fun cacheAttachment(context: Context, session: UserSession, message: ChatMessage): File = withContext(Dispatchers.IO) {
        val path = message.attachmentPath ?: throw IllegalStateException("Нет файла")
        val encodedPath = path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8") }
        val conn = (URL("$SUPABASE_URL/storage/v1/object/authenticated/glistogram-media/$encodedPath").openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("apikey", SUPABASE_KEY)
            conn.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Не удалось получить аудио ($code)")
            val file = File(context.cacheDir, "voice_play_${message.id}.m4a")
            conn.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            file
        } finally { conn.disconnect() }
    }

    fun downloadAttachment(context: Context, session: UserSession, message: ChatMessage) {
        val path = message.attachmentPath ?: return
        val encodedPath = path.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8") }
        val mime = when (message.messageType) {
            "photo" -> "image/*"
            "video" -> "video/*"
            "voice" -> "audio/*"
            else -> "*/*"
        }
        val request = DownloadManager.Request(Uri.parse("$SUPABASE_URL/storage/v1/object/authenticated/glistogram-media/$encodedPath"))
            .setTitle(message.content)
            .setDescription("Загрузка из Глистограма")
            .setMimeType(mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, message.content)
            .addRequestHeader("apikey", SUPABASE_KEY)
            .addRequestHeader("Authorization", "Bearer ${session.accessToken}")
        (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
    }

    suspend fun forwardTextMessage(session: UserSession, sourceMessageId: String, targetConversationId: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("source_message", sourceMessageId).put("target_conversation", targetConversationId)
        request("/rest/v1/rpc/glistogram_forward_message", "POST", session.accessToken, body, "return=minimal")
    }

    suspend fun sendConversationMessage(session: UserSession, conversationId: String, content: String, replyTo: String? = null) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("conversation_id", conversationId).put("sender_id", session.userId).put("body", content.take(4000))
        if (replyTo != null) body.put("reply_to", replyTo)
        request("/rest/v1/glistogram_chat_messages", "POST", session.accessToken, body, "return=minimal")
    }

    suspend fun editConversationMessage(session: UserSession, messageId: String, content: String) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("body", content.take(4000))
        request("/rest/v1/glistogram_chat_messages?id=eq.$messageId&sender_id=eq.${session.userId}", "PATCH", session.accessToken, body, "return=minimal")
    }

    suspend fun deleteConversationMessage(session: UserSession, messageId: String) = withContext(Dispatchers.IO) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val body = JSONObject().put("deleted_at", timestamp)
        request("/rest/v1/glistogram_chat_messages?id=eq.$messageId&sender_id=eq.${session.userId}", "PATCH", session.accessToken, body, "return=minimal")
    }

    private const val KEY_ALIAS = "glistogram_session_key"

    private fun sessionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encryptSession(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, sessionKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decryptSession(encoded: String): String {
        val payload = Base64.decode(encoded, Base64.NO_WRAP)
        require(payload.size > 12) { "Invalid encrypted session" }
        val iv = payload.copyOfRange(0, 12)
        val ciphertext = payload.copyOfRange(12, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, sessionKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun save(context: Context, session: UserSession) {
        val data = JSONObject()
            .put("access", session.accessToken)
            .put("refresh", session.refreshToken)
            .put("id", session.userId)
            .put("email", session.email)
            .put("name", session.displayName)
            .put("expires_at", session.expiresAt)
        context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE).edit().clear()
            .putString("encrypted_session", encryptSession(data.toString())).apply()
    }

    fun restore(context: Context): UserSession? {
        val p = context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE)
        val encrypted = p.getString("encrypted_session", null)
        if (encrypted == null) {
            // Remove legacy plaintext token fields from earlier builds.
            if (p.contains("access")) p.edit().clear().apply()
            return null
        }
        return try {
            val data = JSONObject(decryptSession(encrypted))
            UserSession(
                data.getString("access"), data.optString("refresh"), data.getString("id"),
                data.optString("email"), data.optString("name", "Пользователь"), data.optLong("expires_at", 0L)
            )
        } catch (_: Exception) {
            clear(context)
            null
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences("glistogram_session", Context.MODE_PRIVATE).edit().clear().apply()
    }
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
    var otpCooldownUntil by remember { mutableLongStateOf(0L) }
    var otpCooldownSeconds by remember { mutableIntStateOf(0) }
    var homeTab by remember { mutableStateOf("Чаты") }
    var search by remember { mutableStateOf("") }
    var conversations by remember { mutableStateOf<List<MessengerConversation>>(emptyList()) }
    var profiles by remember { mutableStateOf<List<PublicProfile>>(emptyList()) }
    var ownProfile by remember { mutableStateOf<PublicProfile?>(null) }
    var selectedConversation by remember { mutableStateOf<MessengerConversation?>(null) }
    var chatMessages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(otpCooldownUntil) {
        while (true) {
            val remaining = ((otpCooldownUntil - System.currentTimeMillis() + 999L) / 1000L).coerceAtLeast(0L).toInt()
            otpCooldownSeconds = remaining
            if (remaining <= 0) break
            delay(1000)
        }
    }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val active = session
        val conversation = selectedConversation
        if (uri != null && active != null && conversation != null) {
            scope.launch {
                busy = true
                error = ""
                try {
                    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
                    val (path, fileName) = Backend.uploadAttachment(context, active, conversation.id, uri)
                    Backend.sendAttachmentMessage(active, conversation.id, path, fileName, mime)
                    chatMessages = Backend.loadConversationMessages(active, conversation.id)
                } catch (e: Exception) { error = e.message ?: "Не удалось отправить файл" }
                busy = false
            }
        }
    }

    LaunchedEffect(session?.userId) {
        var active = session ?: return@LaunchedEffect
        try {
            val loadedProfile = Backend.loadMyProfile(active)
            ownProfile = loadedProfile
            if (loadedProfile != null && loadedProfile.displayName != active.displayName) {
                active = active.copy(displayName = loadedProfile.displayName)
                session = active
                Backend.save(context, active)
            }
        } catch (_: Exception) { }

        while (true) {
            try {
                if (active.expiresAt > 0L && active.expiresAt - System.currentTimeMillis() / 1000 < 120L) {
                    active = Backend.refreshSession(context, active)
                    session = active
                }
                conversations = Backend.loadConversations(active)
                error = ""
            } catch (e: Exception) {
                error = e.message ?: "Не удалось обновить данные"
                if (active.expiresAt > 0L && active.expiresAt < System.currentTimeMillis() / 1000) {
                    Backend.clear(context)
                    session = null
                }
            }
            delay(8000)
        }
    }

    LaunchedEffect(session?.accessToken, homeTab, search) {
        val active = session ?: return@LaunchedEffect
        if (homeTab == "Контакты") {
            delay(350)
            try { profiles = Backend.searchProfiles(active, search) }
            catch (e: Exception) { error = e.message ?: "Не удалось найти пользователей" }
        }
    }

    LaunchedEffect(session?.accessToken, selectedConversation?.id) {
        val active = session ?: return@LaunchedEffect
        val conversation = selectedConversation ?: return@LaunchedEffect
        runCatching { Backend.markConversationRead(active, conversation.id) }
    }

    LaunchedEffect(session?.accessToken, selectedConversation?.id) {
        val active = session ?: return@LaunchedEffect
        val conversation = selectedConversation ?: return@LaunchedEffect
        while (true) {
            try {
                chatMessages = Backend.loadConversationMessages(active, conversation.id)
                error = ""
            } catch (e: Exception) {
                error = e.message ?: "Не удалось загрузить сообщения"
            }
            delay(3000)
        }
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = Blue, background = Bg, surface = Color.White)) {
        if (session == null) {
            AuthScreen(authTab, { authTab = it; codeSent = false; code = ""; error = "" }, codeSent,
                email, { email = it }, code, { code = it }, displayName, { displayName = it }, error, busy, otpCooldownSeconds,
                onBack = { codeSent = false; code = ""; error = "" },
                onRequestCode = {
                    if (otpCooldownSeconds == 0) scope.launch {
                        busy = true; error = ""
                        try {
                            Backend.sendEmailCode(email, displayName, authTab)
                            codeSent = true
                            otpCooldownUntil = System.currentTimeMillis() + 60_000L
                        } catch (e: Exception) {
                            error = e.message ?: "Не удалось отправить код"
                            val normalized = error.lowercase(Locale.ROOT)
                            if (normalized.contains("rate limit") || normalized.contains("too many") || normalized.contains("email rate")) {
                                otpCooldownUntil = System.currentTimeMillis() + 10 * 60_000L
                                error = "Supabase временно ограничил отправку писем. Подожди 10 минут, затем попробуй снова."
                            }
                        }
                        busy = false
                    }
                },
                onVerify = {
                    scope.launch {
                        busy = true; error = ""
                        try {
                            session = Backend.verifyEmailCode(context, email, code, displayName)
                            homeTab = "Чаты"
                        } catch (e: Exception) {
                            error = e.message ?: "Неверный код или срок его действия истёк"
                        }
                        busy = false
                    }
                })
        } else if (selectedConversation != null) {
            val active = session!!
            val conversation = selectedConversation!!
            ChatScreen(
                context = context, session = active, messages = chatMessages, conversations = conversations, value = message, onValue = { message = it },
                error = error,
                onSend = {
                    val text = message.trim()
                    if (text.isNotEmpty() && !busy) scope.launch {
                        busy = true
                        try {
                            val editing = editTarget
                            if (editing != null) {
                                Backend.editConversationMessage(active, editing.id, text)
                                editTarget = null
                            } else {
                                Backend.sendConversationMessage(active, conversation.id, text, replyTarget?.id)
                                replyTarget = null
                            }
                            message = ""
                            chatMessages = Backend.loadConversationMessages(active, conversation.id)
                            error = ""
                        } catch (e: Exception) { error = e.message ?: "Не удалось сохранить сообщение" }
                        busy = false
                    }
                },
                onBack = { selectedConversation = null; message = ""; replyTarget = null; editTarget = null; error = "" },
                busy = busy, conversationTitle = conversation.title, conversationId = conversation.id, conversationKind = conversation.kind, replyTarget = replyTarget, isEditing = editTarget != null,
                availableConversations = conversations.filterNot { it.id == conversation.id },
                onAttach = { attachmentPicker.launch("*/*") }, onDownload = { Backend.downloadAttachment(context, active, it) },
                onSendVoice = { uri ->
                    scope.launch {
                        busy = true
                        error = ""
                        try {
                            val (path, fileName) = Backend.uploadAttachment(context, active, conversation.id, uri)
                            Backend.sendAttachmentMessage(active, conversation.id, path, fileName, "audio/mp4")
                            chatMessages = Backend.loadConversationMessages(active, conversation.id)
                        } catch (e: Exception) { error = e.message ?: "Не удалось отправить голосовое сообщение" }
                        busy = false
                    }
                },
                onForward = { item, target ->
                    scope.launch {
                        busy = true
                        try {
                            Backend.forwardTextMessage(active, item.id, target.id)
                            if (target.id == conversation.id) chatMessages = Backend.loadConversationMessages(active, conversation.id)
                            conversations = Backend.loadConversations(active)
                            error = "Сообщение переслано"
                        } catch (e: Exception) { error = e.message ?: "Не удалось переслать сообщение" }
                        busy = false
                    }
                },
                onReply = { replyTarget = it; editTarget = null },
                onEdit = { editTarget = it; replyTarget = null; message = it.content },
                onCancelCompose = { replyTarget = null; editTarget = null; message = "" },
                onDelete = { item ->
                    scope.launch {
                        try {
                            Backend.deleteConversationMessage(active, item.id)
                            chatMessages = Backend.loadConversationMessages(active, conversation.id)
                            error = ""
                        } catch (e: Exception) { error = e.message ?: "Не удалось удалить сообщение" }
                    }
                }
            )
        } else {
            val active = session!!
            HomeScreen(
                session = active,
                conversations = conversations,
                profiles = profiles,
                ownProfile = ownProfile,
                onSaveProfile = { name, username, bio ->
                    scope.launch {
                        busy = true
                        try {
                            Backend.updateMyProfile(active, name, username, bio)
                            val updatedSession = active.copy(displayName = name.trim())
                            Backend.save(context, updatedSession)
                            session = updatedSession
                            ownProfile = PublicProfile(active.userId, username.trim().takeIf { it.isNotBlank() }, name.trim(), bio.trim())
                            error = "Профиль сохранён"
                        } catch (e: Exception) { error = e.message ?: "Не удалось сохранить профиль" }
                        busy = false
                    }
                },
                tab = homeTab,
                onTab = { homeTab = it; if (it != "Контакты") search = "" },
                search = search,
                onSearch = { search = it },
                error = error,
                onOpenConversation = { selectedConversation = it; chatMessages = emptyList() },
                onStartDirect = { profile ->
                    scope.launch {
                        busy = true
                        try {
                            val id = Backend.createDirect(active, profile.userId)
                            conversations = Backend.loadConversations(active)
                            selectedConversation = conversations.firstOrNull { it.id == id }
                                ?: MessengerConversation(id, "direct", profile.displayName, "")
                            chatMessages = emptyList()
                            error = ""
                        } catch (e: Exception) {
                            error = e.message ?: "Не удалось создать личный чат"
                        }
                        busy = false
                    }
                },
                onCreateConversation = { title, channel ->
                    scope.launch {
                        busy = true
                        try {
                            val id = Backend.createGroup(active, title, "", channel)
                            conversations = Backend.loadConversations(active)
                            selectedConversation = conversations.firstOrNull { it.id == id }
                                ?: MessengerConversation(id, if (channel) "channel" else "group", title, "")
                            error = ""
                        } catch (e: Exception) {
                            error = e.message ?: "Не удалось создать чат"
                        }
                        busy = false
                    }
                },
                onLogout = {
                    Backend.clear(context)
                    session = null
                    conversations = emptyList()
                    profiles = emptyList()
                    selectedConversation = null
                    chatMessages = emptyList()
                    codeSent = false
                    code = ""
                }
            )
        }
    }
}

@Composable
private fun HomeScreen(
    session: UserSession,
    conversations: List<MessengerConversation>,
    profiles: List<PublicProfile>,
    ownProfile: PublicProfile?,
    onSaveProfile: (String, String, String) -> Unit,
    tab: String,
    onTab: (String) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    error: String,
    onOpenConversation: (MessengerConversation) -> Unit,
    onStartDirect: (PublicProfile) -> Unit,
    onCreateConversation: (String, Boolean) -> Unit,
    onLogout: () -> Unit
) {
    var showCreate by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var chatFilter by remember { mutableStateOf("Все") }
    var profileName by remember(session.userId, ownProfile?.displayName) { mutableStateOf(ownProfile?.displayName ?: session.displayName) }
    var profileUsername by remember(session.userId, ownProfile?.username) { mutableStateOf(ownProfile?.username.orEmpty()) }
    var profileBio by remember(session.userId, ownProfile?.bio) { mutableStateOf(ownProfile?.bio.orEmpty()) }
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
                        if (search.isEmpty()) Text(if (tab == "Контакты") "Поиск пользователей" else "Поиск чатов", color = Muted, fontSize = 14.sp)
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
            if (tab == "Чаты") FloatingActionButton(onClick = { showCreate = true }, containerColor = Blue, contentColor = Color.White) {
                Text("+", fontSize = 28.sp)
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
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (error.isNotBlank()) Text(error, Modifier.fillMaxWidth().background(Color(0xFFFFE8E6)).padding(9.dp), color = Color(0xFF9B1C13), fontSize = 12.sp)
            when (tab) {
                "Чаты" -> {
                    Row(
                        Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        listOf("Все", "Личные", "Группы", "Каналы").forEach { filter ->
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                    .background(if (chatFilter == filter) Blue else Bg)
                                    .clickable { chatFilter = filter }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(filter, color = if (chatFilter == filter) Color.White else Muted,
                                    fontSize = 11.sp, fontWeight = if (chatFilter == filter) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                    }
                    val filtered = conversations.filter { conversation ->
                        val matchesSearch = conversation.title.contains(search, ignoreCase = true) ||
                            conversation.description.contains(search, ignoreCase = true)
                        val matchesFilter = when (chatFilter) {
                            "Личные" -> conversation.kind == "direct"
                            "Группы" -> conversation.kind == "group"
                            "Каналы" -> conversation.kind == "channel"
                            else -> true
                        }
                        matchesSearch && matchesFilter
                    }
                    if (filtered.isEmpty()) {
                        EmptyState(if (search.isBlank()) "Пока нет переписок" else "Ничего не найдено",
                            if (search.isBlank()) "Нажмите +, чтобы создать группу или канал, либо откройте «Контакты», чтобы начать личный чат." else "Измените поисковый запрос.")
                    } else {
                        LazyColumn {
                            items(filtered, key = { it.id }) { conversation ->
                                Row(Modifier.fillMaxWidth().clickable { onOpenConversation(conversation) }.background(Color.White).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
                                        Text(if (conversation.kind == "channel") "◉" else if (conversation.kind == "group") "♧" else conversation.title.take(1).uppercase(),
                                            color = Blue, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                                    }
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(conversation.title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                        Text(when (conversation.kind) { "channel" -> "Канал"; "group" -> "Группа"; else -> "Личная переписка" },
                                            color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text("›", color = Muted, fontSize = 25.sp)
                                }
                                HorizontalDivider(color = Color(0xFFE9EDF0))
                            }
                        }
                    }
                }
                "Контакты" -> {
                    if (profiles.isEmpty()) {
                        EmptyState(if (search.isBlank()) "Найдите собеседника" else "Пользователи не найдены",
                            "Поиск работает по профилям зарегистрированных пользователей Глистограма.")
                    } else {
                        LazyColumn {
                            items(profiles, key = { it.userId }) { profile ->
                                Row(Modifier.fillMaxWidth().clickable { onStartDirect(profile) }.background(Color.White).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFFDCEAF4)), contentAlignment = Alignment.Center) {
                                        Text(profile.displayName.take(1).uppercase(), color = Blue, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                                    }
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(profile.displayName, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                        Text(profile.username?.let { "@$it" } ?: profile.bio.ifBlank { "Пользователь Глистограма" },
                                            color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text("Написать", color = Blue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                HorizontalDivider(color = Color(0xFFE9EDF0))
                            }
                        }
                    }
                }
                else -> {
                    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        Text("Настройки профиля", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        OutlinedTextField(value = profileName, onValueChange = { profileName = it.take(64) },
                            label = { Text("Имя") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = profileUsername, onValueChange = { profileUsername = it.filter { ch -> ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_' }.take(32) },
                            label = { Text("Username") }, prefix = { Text("@") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = profileBio, onValueChange = { profileBio = it.take(160) },
                            label = { Text("О себе") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                        Text("Username: 5–32 символа, латинские буквы, цифры и _.", color = Muted, fontSize = 11.sp)
                        Button(onClick = { onSaveProfile(profileName, profileUsername, profileBio) },
                            enabled = profileName.isNotBlank() && (profileUsername.isBlank() || profileUsername.length >= 5),
                            modifier = Modifier.fillMaxWidth()) { Text("Сохранить профиль") }
                        OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) { Text("Выйти из аккаунта") }
                        Text("Глистограм · ранняя версия", color = Muted, fontSize = 11.sp)
                    }
                }
            }
        }
    }
    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("Новая переписка") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Создайте группу или канал. Для личного чата выберите пользователя во вкладке «Контакты».", color = Muted, fontSize = 13.sp)
                    OutlinedTextField(value = newTitle, onValueChange = { newTitle = it.take(128) }, label = { Text("Название") }, singleLine = true)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(enabled = newTitle.isNotBlank(), onClick = {
                        onCreateConversation(newTitle.trim(), false); newTitle = ""; showCreate = false
                    }) { Text("Создать группу") }
                    TextButton(enabled = newTitle.isNotBlank(), onClick = {
                        onCreateConversation(newTitle.trim(), true); newTitle = ""; showCreate = false
                    }) { Text("Создать канал") }
                }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Отмена") } }
        )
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
    name: String, onName: (String) -> Unit, error: String, busy: Boolean, resendWaitSeconds: Int, onBack: () -> Unit,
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
            Button(onClick = onRequestCode, enabled = !busy && resendWaitSeconds == 0 && email.contains("@") && (!register || name.isNotBlank()),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text(when { busy -> "Отправляем…"; resendWaitSeconds > 0 -> "Повторить через ${resendWaitSeconds / 60}:${(resendWaitSeconds % 60).toString().padStart(2, '0')}"; else -> "Получить код на почту" })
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatScreen(
    context: Context, session: UserSession, messages: List<ChatMessage>, conversations: List<MessengerConversation>, value: String, onValue: (String) -> Unit,
    error: String, onSend: () -> Unit, onBack: () -> Unit, busy: Boolean,
    conversationTitle: String = "Глистограм", conversationId: String = "", conversationKind: String = "direct", replyTarget: ChatMessage? = null, isEditing: Boolean = false,
    onReply: (ChatMessage) -> Unit = {}, onEdit: (ChatMessage) -> Unit = {},
    onCancelCompose: () -> Unit = {}, onDelete: (ChatMessage) -> Unit = {}, onAttach: () -> Unit = {}, onDownload: (ChatMessage) -> Unit = {}, onForward: (ChatMessage, MessengerConversation) -> Unit = { _, _ -> },
    availableConversations: List<MessengerConversation> = emptyList(), onSendVoice: (Uri) -> Unit = {}
) {
    var recording by remember { mutableStateOf(false) }
    var audioPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var playingVoiceId by remember { mutableStateOf<String?>(null) }
    var recordingError by remember { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingFile by remember { mutableStateOf<File?>(null) }
    val startRecording: () -> Unit = {
        try {
            val file = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            val media = MediaRecorder()
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            media.setAudioEncodingBitRate(96000)
            media.setAudioSamplingRate(44100)
            media.setOutputFile(file.absolutePath)
            media.prepare()
            media.start()
            recorder = media
            recordingFile = file
            recording = true
            recordingError = ""
        } catch (e: Exception) {
            recorder?.release()
            recorder = null
            recording = false
            recordingError = e.message ?: "Не удалось начать запись"
        }
    }
    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else recordingError = "Разрешите доступ к микрофону для записи голосового сообщения"
    }
    DisposableEffect(Unit) {
        onDispose {
            recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }
            audioPlayer?.let { runCatching { it.stop() }; runCatching { it.release() } }
        }
    }
    var showInvite by remember { mutableStateOf(false) }
    var showMembers by remember { mutableStateOf(false) }
    var transferTarget by remember { mutableStateOf<ChatParticipant?>(null) }
    var participants by remember(conversationId) { mutableStateOf<List<ChatParticipant>>(emptyList()) }
    val memberScope = rememberCoroutineScope()
    LaunchedEffect(conversationId) {
        while (true) {
            runCatching { Backend.loadParticipants(session, conversationId) }.onSuccess { participants = it }
            delay(5000)
        }
    }
    var forwardMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var inviteQuery by remember { mutableStateOf("") }
    var inviteProfiles by remember { mutableStateOf<List<PublicProfile>>(emptyList()) }
    var inviteError by remember { mutableStateOf("") }
    var inviteBusy by remember { mutableStateOf(false) }
    val inviteScope = rememberCoroutineScope()
    Scaffold(
        containerColor = Color(0xFFE6EBEF),
        topBar = {
            Row(Modifier.fillMaxWidth().background(Blue).statusBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Назад", tint = Color.White) }
                Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White.copy(alpha = .2f)), contentAlignment = Alignment.Center) {
                    Text(conversationTitle.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(conversationTitle, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Глистограм", color = Color.White.copy(alpha = .85f), fontSize = 11.sp)
                }
                if (conversationKind == "group" || conversationKind == "channel") {
                    TextButton(onClick = { showMembers = true }) { Text("Участники", color = Color.White) }
                    TextButton(onClick = { showInvite = true; inviteError = "" }) { Text("＋", color = Color.White) }
                }
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Color.White).navigationBarsPadding()) {
                if (recording || recordingError.isNotBlank()) Text(if (recording) "● Идёт запись голосового сообщения — нажмите ■ для отправки" else recordingError, color = if (recording) Color(0xFFD32F2F) else Color(0xFFB3261E), fontSize = 11.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                if (replyTarget != null || isEditing) {
                    Row(Modifier.fillMaxWidth().background(Bg).padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (isEditing) "Редактирование" else "Ответ на сообщение", color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(if (isEditing) "Измените текст и отправьте" else replyTarget?.content.orEmpty(),
                                color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = onCancelCompose) { Text("Отмена") }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onAttach, enabled = !busy && !recording) { Text("＋", color = Blue, fontSize = 25.sp) }
                    IconButton(onClick = {
                        if (recording) {
                            val activeRecorder = recorder
                            val file = recordingFile
                            try {
                                activeRecorder?.stop()
                                activeRecorder?.release()
                                recorder = null
                                recording = false
                                if (file != null && file.exists() && file.length() > 0L) onSendVoice(Uri.fromFile(file))
                                else recordingError = "Запись слишком короткая"
                            } catch (_: Exception) {
                                runCatching { activeRecorder?.release() }
                                recorder = null
                                recording = false
                                recordingError = "Не удалось сохранить запись. Попробуйте ещё раз."
                                file?.delete()
                            }
                        } else {
                            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                            else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }, enabled = !busy) { Text(if (recording) "■" else "🎙", color = if (recording) Color(0xFFD32F2F) else Blue, fontSize = 20.sp) }
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(23.dp)).background(Bg).padding(horizontal = 15.dp, vertical = 13.dp)) {
                        BasicTextField(value, onValue, modifier = Modifier.fillMaxWidth(), decorationBox = { inner ->
                            if (value.isEmpty()) Text(if (isEditing) "Новый текст" else "Сообщение", color = Muted)
                            inner()
                        })
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(onClick = onSend, enabled = !busy && value.isNotBlank(), modifier = Modifier.size(46.dp).clip(CircleShape).background(Blue)) {
                        Icon(Icons.Default.Send, null, tint = Color.White)
                    }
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
                        var menuExpanded by remember(item.id) { mutableStateOf(false) }
                        Column(Modifier.widthIn(max = 310.dp)
                            .clip(RoundedCornerShape(15.dp, 15.dp, if (mine) 4.dp else 15.dp, if (mine) 15.dp else 4.dp))
                            .background(if (mine) Color(0xFFEEFFDE) else Color.White)
                            .combinedClickable(onClick = {}, onLongClick = { menuExpanded = true })
                            .padding(horizontal = 12.dp, vertical = 9.dp)) {
                            if (!mine) Text(item.authorName, color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            if (item.forwardedFromName != null) Text("Переслано от ${item.forwardedFromName}", color = Blue, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            if (item.replyTo != null) Text("Ответ на сообщение", color = Blue, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            if (item.attachmentPath != null && item.messageType == "voice") {
                                TextButton(onClick = {
                                    if (playingVoiceId == item.id) {
                                        audioPlayer?.let { runCatching { it.pause() } }
                                        playingVoiceId = null
                                    } else {
                                        inviteScope.launch {
                                            try {
                                                audioPlayer?.let { runCatching { it.stop() }; runCatching { it.release() } }
                                                val file = Backend.cacheAttachment(context, session, item)
                                                val player = MediaPlayer()
                                                player.setDataSource(file.absolutePath)
                                                player.setOnCompletionListener { playingVoiceId = null; it.release(); audioPlayer = null }
                                                player.prepare()
                                                player.start()
                                                audioPlayer = player
                                                playingVoiceId = item.id
                                            } catch (e: Exception) {
                                                recordingError = e.message ?: "Не удалось воспроизвести голосовое"
                                                playingVoiceId = null
                                            }
                                        }
                                    }
                                }) { Text(if (playingVoiceId == item.id) "Ⅱ  Пауза" else "▶  Голосовое сообщение") }
                            } else if (item.attachmentPath != null) Text("↓  ${item.content}", color = Blue, fontSize = 14.sp, modifier = Modifier.clickable { onDownload(item) }.padding(vertical = 3.dp))
                            else Text(item.content, color = Ink, fontSize = 15.sp)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, modifier = Modifier.align(Alignment.End)) {
                                if (item.editedAt != null) Text("изм. ", color = Muted, fontSize = 9.sp)
                                Text(item.createdAt.replace("T", " ").take(16), color = Muted, fontSize = 9.sp)
                                if (mine) {
                                    val peerReadAt = participants.firstOrNull { it.userId != session.userId }?.lastReadAt
                                    val isRead = peerReadAt != null && peerReadAt >= item.createdAt
                                    Text(if (isRead) "  ✓✓" else "  ✓", color = if (isRead) Color(0xFF3390EC) else Muted, fontSize = 10.sp)
                                }
                            }
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Ответить") }, onClick = { menuExpanded = false; onReply(item) })
                                if (item.messageType == "text") DropdownMenuItem(text = { Text("Переслать") }, onClick = { menuExpanded = false; forwardMessage = item })
                                if (mine) {
                                    DropdownMenuItem(text = { Text("Изменить") }, onClick = { menuExpanded = false; onEdit(item) })
                                    DropdownMenuItem(text = { Text("Удалить") }, onClick = { menuExpanded = false; onDelete(item) })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (forwardMessage != null) {
        AlertDialog(
            onDismissRequest = { forwardMessage = null },
            title = { Text("Переслать сообщение") },
            text = {
                Column {
                    Text(forwardMessage?.content.orEmpty(), color = Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    if (availableConversations.isEmpty()) Text("Нет других диалогов", color = Muted)
                    else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(availableConversations, key = { it.id }) { target ->
                            TextButton(onClick = {
                                val original = forwardMessage ?: return@TextButton
                                onForward(original, target)
                                forwardMessage = null
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(target.title, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start, color = Ink)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { forwardMessage = null }) { Text("Закрыть") } }
        )
    }
    if (showMembers) {
        val myRole = participants.firstOrNull { it.userId == session.userId }?.role
        AlertDialog(
            onDismissRequest = { showMembers = false },
            title = { Text("Участники · ${participants.size}") },
            text = {
                if (participants.isEmpty()) Text("Загружаем список участников…", color = Muted)
                else LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(participants, key = { it.userId }) { person ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(person.displayName, color = Ink, fontWeight = FontWeight.SemiBold)
                                Text(person.username?.let { "@$it · ${person.role}" } ?: person.role, color = Muted, fontSize = 11.sp)
                            }
                            if (myRole == "owner" && person.role != "owner") {
                                TextButton(onClick = {
                                    memberScope.launch {
                                        runCatching { Backend.setParticipantRole(session, conversationId, person.userId, if (person.role == "admin") "member" else "admin") }
                                            .onSuccess { participants = Backend.loadParticipants(session, conversationId) }
                                            .onFailure { recordingError = it.message ?: "Не удалось изменить роль" }
                                    }
                                }) { Text(if (person.role == "admin") "Снять админа" else "Админ") }
                            }
                            if (myRole == "owner" && person.userId != session.userId) {
                                TextButton(onClick = { transferTarget = person }) { Text("Владелец") }
                            }
                            if ((myRole == "owner" || myRole == "admin") && person.role == "member" && person.userId != session.userId) {
                                TextButton(onClick = {
                                    memberScope.launch {
                                        runCatching { Backend.removeParticipant(session, conversationId, person.userId) }
                                            .onSuccess { participants = Backend.loadParticipants(session, conversationId) }
                                            .onFailure { recordingError = it.message ?: "Не удалось удалить участника" }
                                    }
                                }) { Text("Удалить", color = Color(0xFFB3261E)) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    if (myRole != "owner" && participants.any { it.userId == session.userId }) {
                        TextButton(onClick = {
                            memberScope.launch {
                                runCatching { Backend.removeParticipant(session, conversationId, session.userId) }
                                    .onSuccess { showMembers = false; onBack() }
                                    .onFailure { recordingError = it.message ?: "Не удалось выйти из группы" }
                            }
                        }) { Text("Выйти") }
                    }
                    TextButton(onClick = { showMembers = false }) { Text("Закрыть") }
                }
            }
        )
    }
    if (transferTarget != null) {
        val target = transferTarget!!
        AlertDialog(
            onDismissRequest = { transferTarget = null },
            title = { Text("Передать владение?") },
            text = { Text("Пользователь ${target.displayName} станет владельцем. Вы останетесь администратором и потеряете права владельца.") },
            confirmButton = {
                TextButton(onClick = {
                    memberScope.launch {
                        runCatching { Backend.transferOwnership(session, conversationId, target.userId) }
                            .onSuccess { participants = Backend.loadParticipants(session, conversationId); transferTarget = null }
                            .onFailure { recordingError = it.message ?: "Не удалось передать владение"; transferTarget = null }
                    }
                }) { Text("Передать") }
            },
            dismissButton = { TextButton(onClick = { transferTarget = null }) { Text("Отмена") } }
        )
    }
    if (showInvite) {
        AlertDialog(
            onDismissRequest = { showInvite = false },
            title = { Text("Добавить участника") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = inviteQuery, onValueChange = { inviteQuery = it.take(64) },
                        label = { Text("Имя или username") }, singleLine = true)
                    Button(onClick = {
                        inviteScope.launch {
                            inviteBusy = true
                            try {
                                inviteProfiles = Backend.searchProfiles(session, inviteQuery)
                                inviteError = if (inviteProfiles.isEmpty()) "Никого не найдено" else ""
                            } catch (e: Exception) { inviteError = e.message ?: "Не удалось выполнить поиск" }
                            inviteBusy = false
                        }
                    }, enabled = !inviteBusy && inviteQuery.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                        Text(if (inviteBusy) "Ищем…" else "Найти")
                    }
                    if (inviteError.isNotBlank()) Text(inviteError, color = if (inviteError.startsWith("Добавлен")) Blue else Color(0xFFB3261E), fontSize = 12.sp)
                    LazyColumn(Modifier.heightIn(max = 220.dp)) {
                        items(inviteProfiles, key = { it.userId }) { profile ->
                            TextButton(onClick = {
                                inviteScope.launch {
                                    inviteBusy = true
                                    try {
                                        Backend.addParticipant(session, conversationId, profile.userId)
                                        inviteError = "Добавлен: ${profile.displayName}"
                                        inviteProfiles = inviteProfiles.filterNot { it.userId == profile.userId }
                                    } catch (e: Exception) { inviteError = e.message ?: "Не удалось добавить участника" }
                                    inviteBusy = false
                                }
                            }, enabled = !inviteBusy, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(profile.displayName, color = Ink)
                                    Text(profile.username?.let { "@$it" } ?: profile.bio, color = Muted, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showInvite = false }) { Text("Готово") } }
        )
    }
}
