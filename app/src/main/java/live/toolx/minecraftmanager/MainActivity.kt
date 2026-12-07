package live.toolx.minecraftmanager

import android.os.Bundle
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import java.net.URL
import java.util.Locale

private val Ink = Color(0xFF202B22)
private val Paper = Color(0xFFF6F5EE)
private val Green = Color(0xFF267744)
private val Lime = Color(0xFFD4EF9D)
private val Muted = Color(0xFF687369)
private val Red = Color(0xFFB74A3F)
private val Border = Color(0xFFE1E5DC)
private const val DefaultEndpoint = "https://10.130.29.121:8080"

private data class PlayerSession(val name: String, val joinedAt: Long, val durationSeconds: Long?, val version: String)
private data class Telemetry(
    val cpu: Double? = null,
    val ramMib: Double? = null,
    val uptimeSeconds: Long? = null,
    val players: List<PlayerSession> = emptyList(),
    val playersAvailable: Boolean = false,
    val metricsAvailable: Boolean = false
)

private class ApiError(message: String) : Exception(message)

private fun callApi(base: String, token: String, path: String, method: String = "GET"): JSONObject {
    val connection = (URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection)
    val tls = connection as javax.net.ssl.HttpsURLConnection
    val pin = "7EF96D23F3A453EF83E3180B8109311D1421033B23A175F8F132AD5A74B75DD1"
    val trust = object : javax.net.ssl.X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
        override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>, a: String) { throw java.security.cert.CertificateException("Client trust unsupported") }
        override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>, a: String) {
            val leaf = c.firstOrNull() ?: throw java.security.cert.CertificateException("Missing certificate")
            leaf.checkValidity()
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02X".format(it.toInt() and 255) }
            if (hash != pin) throw java.security.cert.CertificateException("PC certificate mismatch")
        }
    }
    tls.sslSocketFactory = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf<javax.net.ssl.TrustManager>(trust), null) }.socketFactory
    tls.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
    connection.instanceFollowRedirects = false
    try {
        connection.requestMethod = method
        connection.connectTimeout = 9000
        connection.readTimeout = 9000
        connection.setRequestProperty("Authorization", "Bearer " + token)
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Cache-Control", "no-store")
        connection.useCaches = false
        if (method == "POST") connection.doOutput = true
        val code = connection.responseCode
        if (code == 401) throw ApiError("Invalid admin token.")
        if (code !in 200..299) throw ApiError("API returned HTTP " + code)
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(body)
    } finally {
        connection.disconnect()
    }
}

private fun optionalTelemetry(base: String, token: String): Telemetry {
    var cpu: Double? = null
    var ram: Double? = null
    var uptime: Long? = null
    var players = emptyList<PlayerSession>()
    var playersAvailable = false
    var metricsAvailable = false
    try {
        val p = callApi(base, token, "/players")
        val array = p.optJSONArray("players") ?: JSONArray()
        val list = mutableListOf<PlayerSession>()
        for (i in 0 until array.length()) {
            val entry = array.optJSONObject(i) ?: continue
            val name = entry.optString("name").take(32)
            if (name.isBlank()) continue
            list.add(PlayerSession(
                name,
                entry.optLong("joinedAt", 0L),
                if (entry.has("durationSeconds")) entry.optLong("durationSeconds") else null,
                entry.optString("version", "Unknown")
            ))
        }
        players = list
        playersAvailable = true
    } catch (_: Exception) { }
    return Telemetry(cpu, ram, uptime, players, playersAvailable, metricsAvailable)
}

private fun duration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) h.toString() + "h " + m.toString() + "m" else m.toString() + "m"
}

private fun percent(n: Double?): String = if (n == null || !n.isFinite()) "—"
    else String.format(Locale.US, "%.1f%%", n)

private fun memory(n: Double?): String = if (n == null || !n.isFinite()) "—"
    else String.format(Locale.US, "%.2f GiB", n / 1024)

private class TokenStore(private val prefs: android.content.SharedPreferences) {
    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("manager-token", null) as? javax.crypto.SecretKey)?.let { return it }
        return javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(android.security.keystore.KeyGenParameterSpec.Builder("manager-token",
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    fun load(): String = runCatching {
        val raw = android.util.Base64.decode(prefs.getString("encrypted_token", "") ?: "", 0)
        if (raw.size <= 12) return ""
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, raw.copyOfRange(0,12)))
        String(cipher.doFinal(raw.copyOfRange(12,raw.size)), Charsets.UTF_8)
    }.getOrDefault("")
    fun save(value: String) {
        if (value.isEmpty()) { prefs.edit().remove("encrypted_token").commit(); return }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        check(prefs.edit().putString("encrypted_token", android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), 0)).commit())
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("manager_settings", MODE_PRIVATE)
        val store = TokenStore(prefs)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Green, onPrimary = Color.White,
                background = Paper, surface = Color.White, onBackground = Ink, onSurface = Ink, error = Red)) {
                Manager(prefs.getString("lan_endpoint", DefaultEndpoint) ?: DefaultEndpoint,
                    { prefs.edit().putString("lan_endpoint", it).apply() }, store)
            }
        }
    }
}

@Composable
private fun Manager(initialUrl: String, saveUrl: (String) -> Unit, store: TokenStore) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var endpoint by remember { mutableStateOf(initialUrl) }
    var inputUrl by remember { mutableStateOf(initialUrl) }
    var token by remember { mutableStateOf(store.load()) }
    var typed by remember { mutableStateOf("") }
    var state by remember { mutableStateOf("checking") }
    var busy by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var players by remember { mutableStateOf(Telemetry()) }
    var generation by remember { mutableStateOf(0) }
    var address by remember { mutableStateOf("") }

    fun readState(json: JSONObject): String = if (!json.optBoolean("running")) "offline" else
        when (json.optString("state")) { "starting" -> "starting"; "stopping" -> "stopping"; "ready" -> "ready"; else -> "checking" }

    LaunchedEffect(token, endpoint, generation) {
        if (token.isNotBlank()) {
            while (true) {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val status = callApi(endpoint, token, "/status")
                        val next = readState(status)
                        Triple(next, if (next == "ready") optionalTelemetry(endpoint, token) else Telemetry(), status.optString("serverAddress", ""))
                    }
                    if (!busy) { state = result.first; players = result.second; address = result.third; error = "" }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (!busy) {
                        state = "disconnected"
                        error = e.message ?: "PC unavailable"
                        if (e is ApiError && e.message == "Invalid admin token.") {
                            store.save(""); token = ""; break
                        }
                    }
                }
                delay(1000)
            }
        }
    }

    fun login() {
        val fresh = typed.trim()
        if (busy || fresh.isEmpty()) return
        busy = true; error = ""
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) { readState(callApi(endpoint, fresh, "/status")) }
                store.save(fresh)
                state = next; token = fresh; typed = ""
            } catch (e: Exception) { error = e.message ?: "Login failed" }
            finally { busy = false }
        }
    }

    fun command(start: Boolean) {
        if (busy) return
        busy = true; confirmStop = false; error = ""
        state = if (start) "starting" else "stopping"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { callApi(endpoint, token, if (start) "/start" else "/stop", "POST") }
            } catch (e: Exception) { error = e.message ?: "Command failed"; state = "disconnected" }
            finally { busy = false; generation++ }
        }
    }

    if (settings) AlertDialog(onDismissRequest = { settings = false },
        title = { Text("Connection settings") },
        text = { OutlinedTextField(inputUrl, { inputUrl = it }, label = { Text("HTTPS API URL") }, singleLine = true) },
        confirmButton = { Button(onClick = {
            val u = runCatching { URL(inputUrl.trim().trimEnd('/')) }.getOrNull()
            if (u != null && u.protocol == "https" && u.host.isNotBlank() && u.port == 8080 && u.userInfo == null && u.path.isEmpty() && u.query == null && u.ref == null) {
                endpoint = inputUrl.trim().trimEnd('/'); saveUrl(endpoint); state = "checking"; settings = false; error = ""
            } else error = "Enter a local HTTPS URL with port 8080."
        }) { Text("SAVE") } },
        dismissButton = { TextButton(onClick = { settings = false }) { Text("Cancel") } })
    if (confirmStop) AlertDialog(onDismissRequest = { confirmStop = false },
        title = { Text("Stop server?") }, text = { Text("Online players will disconnect.") },
        confirmButton = { Button(onClick = { command(false) }) { Text("STOP SERVER") } },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Cancel") } })

    Column(Modifier.fillMaxSize().background(Paper).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("MINECRAFT", fontWeight = FontWeight.Black, letterSpacing = 2.sp, color = Green, fontSize = 13.sp)
                Text("Server Manager", fontWeight = FontWeight.ExtraBold, fontSize = 25.sp)
            }
            if (!busy) IconButton(onClick = { inputUrl = endpoint; settings = true }) {
                Icon(Icons.Rounded.Settings, contentDescription = "Connection settings")
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when {
                token.isBlank() -> {
                    Text("Admin login", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(typed, { typed = it }, label = { Text("Admin token") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Button(onClick = { login() }, enabled = !busy && typed.isNotBlank(), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White) else Text("LOGIN")
                    }
                }
                state == "offline" -> {
                    Spacer(Modifier.height(45.dp))
                    Surface(shape = RoundedCornerShape(24.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(118.dp).clip(RoundedCornerShape(30.dp)).background(Lime), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.PowerSettingsNew, null, Modifier.size(64.dp), tint = Green)
                            }
                            Spacer(Modifier.height(40.dp))
                            Button(onClick = { command(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(13.dp)) {
                                Text("START SERVER", fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                            }
                        }
                    }
                }
                state == "ready" -> {
                    Surface(color = Ink, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("STATUS ACTIVE", color = Lime, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text("Boss Members", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold)
                            Text("Minecraft Java · Paper 26.3", color = Color(0xFFB4C7B6), fontSize = 12.sp)
                        }
                    }
                    Surface(shape = RoundedCornerShape(16.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("SERVER ADDRESS", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(address.ifBlank { "Address unavailable" }, Modifier.weight(1f), fontSize = 14.sp)
                                TextButton(enabled = address.isNotBlank(), onClick = {
                                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Server address", address))
                                }) { Text("COPY") }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("ACTIVE PLAYERS", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Text(if (players.playersAvailable) "${players.players.size} / 5" else "—", color = Green, fontWeight = FontWeight.Bold)
                    }
                    Surface(shape = RoundedCornerShape(16.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            if (!players.playersAvailable) Text("Player data unavailable", color = Muted)
                            else if (players.players.isEmpty()) Text("No players online", color = Muted)
                            else players.players.forEach { p ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(9.dp)).background(Lime), contentAlignment = Alignment.Center) { Text(p.name.take(1).uppercase(), color = Green, fontWeight = FontWeight.Bold) }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(p.name, fontWeight = FontWeight.Bold)
                                        Text("Joined " + if (p.joinedAt > 0) java.text.SimpleDateFormat("hh:mm a", Locale.getDefault()).format(java.util.Date(p.joinedAt * 1000)) else "—", fontSize = 11.sp, color = Muted)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(p.version, color = Green, fontWeight = FontWeight.Bold)
                                        Text(p.durationSeconds?.let(::duration) ?: "—", fontSize = 12.sp, color = Muted)
                                    }
                                }
                            }
                        }
                    }
                    Button(onClick = { confirmStop = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(56.dp), colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("STOP SERVER", fontWeight = FontWeight.Bold) }
                }
                state == "disconnected" -> {
                    Text("PC disconnected", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    OutlinedButton(onClick = { state = "checking"; generation++ }) { Text("RETRY") }
                }
                else -> {
                    Spacer(Modifier.height(100.dp))
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        CircularProgressIndicator(color = Green)
                        Text(when (state) { "starting" -> "Starting server…"; "stopping" -> "Saving and stopping…"; else -> "Checking server…" }, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (error.isNotBlank()) Text(error, color = Red, fontSize = 13.sp)
            Spacer(Modifier.height(20.dp))
        }
    }
}
