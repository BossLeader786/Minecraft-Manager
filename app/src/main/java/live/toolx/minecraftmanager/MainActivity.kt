package live.toolx.minecraftmanager

import android.os.Bundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.rotate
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

private val Ink = Color(0xFF342E25)
private val Paper = Color(0xFFE7E2D5)
private val Green = Color(0xFF496E32)
private val Lime = Color(0xFFD3DEC1)
private val Muted = Color(0xFF756E60)
private val Red = Color(0xFFB74A3F)
private val Border = Color(0xFFCFC7B5)
private val Cream = Color(0xFFFAF7ED)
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
                background = Paper, surface = Color(0xFFFAF7ED), onBackground = Ink, onSurface = Ink, error = Red)) {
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

    Column(Modifier.fillMaxSize().background(Paper).statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
        if (token.isNotBlank() && state in listOf("offline", "ready", "disconnected")) {
            Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (state == "ready") "Dashboard" else "Minecraft", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (state == "offline") IconButton(onClick = { inputUrl = endpoint; settings = true }) {
                    Icon(Icons.Rounded.Settings, "Settings")
                }
                if (state == "ready") {
                    Box(Modifier.size(8.dp).background(Green, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text("Active", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
        when {
            token.isBlank() -> {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(painterResource(R.drawable.grass_block), null, Modifier.size(86.dp), tint = Color.Unspecified)
                    Spacer(Modifier.height(24.dp))
                    Text("Admin login", fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(28.dp))
                    Text("API key", Modifier.fillMaxWidth(), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    OutlinedTextField(typed, { typed = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(10.dp))
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { login() }, enabled = !busy && typed.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp)) {
                        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Login")
                    }
                }
            }
            state == "offline" -> {
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(168.dp).border(1.dp, Color(0xFFB5BCA4), CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(138.dp).clip(CircleShape).background(Lime).border(1.dp, Color(0xFFA9BD94), CircleShape).clickable(enabled = !busy, onClickLabel = "Start server") { command(true) }, contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.PowerSettingsNew, "Start server", Modifier.size(52.dp), tint = Green)
                        }
                    }
                    Spacer(Modifier.height(25.dp))
                    Text("Offline", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Tap to start", color = Muted, fontSize = 13.sp)
                }
            }
            state == "ready" -> {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(18.dp))
                    Column(Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp)).background(Cream)) {
                        Box(Modifier.fillMaxWidth().height(5.dp).background(Green))
                        Column(Modifier.padding(20.dp)) {
                            Text("Server info", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(13.dp))
                            Text("Boss Members", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            Text("Java · 26.3", color = Muted, fontSize = 12.sp)
                            Spacer(Modifier.height(18.dp))
                            HorizontalDivider(color = Border)
                            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(address.ifBlank { "Address unavailable" }, Modifier.weight(1f), fontSize = 12.sp)
                                TextButton(enabled = address.isNotBlank(), onClick = {
                                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Server address", address))
                                }) { Text("Copy", fontSize = 12.sp) }
                            }
                        }
                    }
                    Spacer(Modifier.height(26.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Players", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text(if (players.playersAvailable) "${players.players.size} / 5" else "—", color = Green, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    if (!players.playersAvailable) Text("Player data unavailable", Modifier.padding(vertical = 16.dp), color = Muted)
                    else if (players.players.isEmpty()) Text("No players online", Modifier.padding(vertical = 16.dp), color = Muted)
                    else players.players.forEach { p ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(36.dp).background(Border, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { Text(p.name.take(1).uppercase(), color = Green, fontWeight = FontWeight.Bold) }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(if (p.joinedAt > 0) java.text.SimpleDateFormat("hh:mm a", Locale.getDefault()).format(java.util.Date(p.joinedAt * 1000)) else "—", fontSize = 12.sp, color = Muted)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(p.version, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(p.durationSeconds?.let(::duration) ?: "—", fontSize = 12.sp, color = Muted)
                            }
                        }
                        HorizontalDivider(color = Border)
                    }
                }
                OutlinedButton(onClick = { confirmStop = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).height(54.dp), shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Red), colors = ButtonDefaults.outlinedButtonColors(contentColor = Red)) { Text("Stop server") }
            }
            state == "disconnected" -> {
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text("PC disconnected", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    OutlinedButton(onClick = { state = "checking"; generation++ }) { Text("Retry") }
                }
            }
            else -> {
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    val transition = rememberInfiniteTransition(label = "loader")
                    Row(Modifier.height(64.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        repeat(4) { i ->
                            val phase by transition.animateFloat(initialValue = 0f, targetValue = 1f, animationSpec = infiniteRepeatable(animation = tween(480, easing = LinearEasing), initialStartOffset = StartOffset(i * 80, StartOffsetType.FastForward)), label = "cube")
                            val wave = kotlin.math.sin(phase * Math.PI).toFloat()
                            Box(Modifier.offset(y = (6f - 18f * wave).dp).size(20.dp).alpha(0.35f + 0.65f * wave).background(Green))
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(when (state) { "starting" -> "Starting"; "stopping" -> "Stopping"; else -> "Checking" }, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (error.isNotBlank()) Text(error, color = Red, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp))
    }
}
