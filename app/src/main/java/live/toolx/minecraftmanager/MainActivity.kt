package live.toolx.minecraftmanager

import android.os.Bundle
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
private const val DefaultEndpoint = "https://essex-households-starting-technological.trycloudflare.com"

private data class PlayerSession(val name: String, val joinedAt: Long, val durationSeconds: Long?)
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
        val m = callApi(base, token, "/metrics")
        cpu = if (m.has("cpu") && !m.isNull("cpu")) m.optDouble("cpu") else null
        ram = if (m.has("ramMib") && !m.isNull("ramMib")) m.optDouble("ramMib") else null
        uptime = if (m.has("uptimeSeconds") && !m.isNull("uptimeSeconds")) m.optLong("uptimeSeconds") else null
        metricsAvailable = true
    } catch (_: Exception) { }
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
                if (entry.has("durationSeconds")) entry.optLong("durationSeconds") else null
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("manager_settings", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = Green, onPrimary = Color.White,
                background = Paper, surface = Color.White,
                onBackground = Ink, onSurface = Ink,
                error = Red
            )) {
                Manager(
                    initialUrl = prefs.getString("endpoint", DefaultEndpoint) ?: DefaultEndpoint,
                    saveUrl = { prefs.edit().putString("endpoint", it).apply() }
                )
            }
        }
    }
}

@Composable
private fun Manager(initialUrl: String, saveUrl: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var endpoint by remember { mutableStateOf(initialUrl) }
    var inputUrl by remember { mutableStateOf(endpoint) }
    var token by remember { mutableStateOf("") } // Volatile; never saved.
    var tokenInput by remember { mutableStateOf("") }
    var showToken by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showStop by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var telemetry by remember { mutableStateOf(Telemetry()) }
    val cpuHistory = remember { mutableStateListOf<Double>() }
    val ramHistory = remember { mutableStateListOf<Double>() }

    suspend fun refresh(bearer: String) {
        val result = withContext(Dispatchers.IO) {
            val status = callApi(endpoint, bearer, "/status")
            val active = status.optBoolean("running", false)
            Pair(active, if (active) optionalTelemetry(endpoint, bearer) else Telemetry())
        }
        running = result.first
        telemetry = result.second
        connected = true
        if (!running) starting = false
        if (running) {
            telemetry.cpu?.let {
                cpuHistory.add(it)
                if (cpuHistory.size > 60) cpuHistory.removeAt(0)
            }
            telemetry.ramMib?.let {
                ramHistory.add(it / 1024)
                if (ramHistory.size > 60) ramHistory.removeAt(0)
            }
        } else {
            cpuHistory.clear()
            ramHistory.clear()
        }
    }

    LaunchedEffect(token, endpoint) {
        if (token.isNotBlank()) {
            while (true) {
                try {
                    refresh(token)
                    error = ""
                } catch (e: Exception) {
                    connected = false
                    error = e.message ?: "Unable to connect to PC."
                    if (e.message == "Invalid admin token.") {
                        token = ""
                        running = false
                        break
                    }
                }
                delay(3000)
            }
        }
    }

    fun connectAndStart(typed: String) {
        val fresh = typed.trim()
        if (fresh.isEmpty()) {
            error = "Enter your admin token."
            return
        }
        if (busy) return
        busy = true
        error = ""
        showToken = false
        tokenInput = ""
        scope.launch {
            try {
                val alreadyRunning = withContext(Dispatchers.IO) {
                    callApi(endpoint, fresh, "/status").optBoolean("running", false)
                }
                if (!alreadyRunning) {
                    withContext(Dispatchers.IO) { callApi(endpoint, fresh, "/start", "POST") }
                    starting = true
                }
                token = fresh
                connected = true
                running = alreadyRunning
            } catch (e: Exception) {
                error = e.message ?: "Unable to start server."
            } finally {
                busy = false
            }
        }
    }

    fun stopServer() {
        if (busy || token.isBlank()) return
        showStop = false
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { callApi(endpoint, token, "/stop", "POST") }
                starting = false
            } catch (e: Exception) {
                error = e.message ?: "Unable to stop server."
            } finally { busy = false }
        }
    }

    if (showToken) {
        AlertDialog(
            onDismissRequest = { showToken = false; tokenInput = "" },
            title = { Text("Admin verification", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Enter the same admin token used on your Minecraft website. It won't be stored on the phone.", color = Muted, fontSize = 13.sp)
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Admin token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = { Button(onClick = { connectAndStart(tokenInput) }) { Text("VERIFY & START") } },
            dismissButton = { TextButton(onClick = { showToken = false; tokenInput = "" }) { Text("Cancel") } }
        )
    }
    if (showStop) {
        AlertDialog(
            onDismissRequest = { showStop = false },
            title = { Text("Stop Minecraft server?") },
            text = { Text("Online players will disconnect. Paper will receive a graceful stop command to save the world.") },
            confirmButton = { Button(onClick = { stopServer() }, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("STOP SERVER") } },
            dismissButton = { TextButton(onClick = { showStop = false }) { Text("Cancel") } }
        )
    }
    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Connection settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("PC Cloudflare HTTPS control URL. Update this when your quick tunnel changes.", fontSize = 13.sp, color = Muted)
                    OutlinedTextField(
                        value = inputUrl,
                        onValueChange = { inputUrl = it },
                        label = { Text("HTTPS API URL") },
                        singleLine = true
                    )
                    Text("Admin token is never stored. Keep your PC, API and Cloudflare tunnel running.", fontSize = 12.sp, color = Muted)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val parsed = runCatching { URL(inputUrl.trim().trimEnd('/')) }.getOrNull()
                    if (parsed?.protocol == "https" && !parsed.host.isNullOrBlank() && parsed.port == -1 && parsed.userInfo == null && (parsed.path.isEmpty() || parsed.path == "/")) {
                        endpoint = inputUrl.trim().trimEnd('/')
                        saveUrl(endpoint)
                        token = ""
                        connected = false
                        running = false
                        telemetry = Telemetry()
                        error = ""
                        showSettings = false
                    } else error = "Use an HTTPS URL with no path, port or user information."
                }) { Text("SAVE") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Cancel") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Paper).statusBarsPadding().navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("MINECRAFT", fontWeight = FontWeight.Black, letterSpacing = 2.sp, color = Green, fontSize = 13.sp)
                Text("Server Manager", fontWeight = FontWeight.ExtraBold, color = Ink, fontSize = 25.sp)
            }
            IconButton(onClick = { inputUrl = endpoint; showSettings = true }) {
                Icon(Icons.Rounded.Settings, contentDescription = "Connection settings", tint = Ink)
            }
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
        ) {
            if (token.isBlank()) {
                Spacer(Modifier.height(45.dp))
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier.size(118.dp).clip(RoundedCornerShape(30.dp)).background(Lime),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(64.dp), tint = Green)
                        }
                        Spacer(Modifier.height(24.dp))
                        Text("Your world. Your control.", fontSize = 23.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(8.dp))
                        Text("Start your Minecraft world securely with one tap.", fontSize = 14.sp, color = Muted, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(26.dp))
                        Button(
                            onClick = { showToken = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                            shape = RoundedCornerShape(13.dp)
                        ) {
                            Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null)
                            Spacer(Modifier.width(10.dp))
                            Text(if (busy) "CONNECTING..." else "START SERVER", fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("If already running, your existing server will be connected without restarting.", fontSize = 11.sp, color = Muted, textAlign = TextAlign.Center)
                    }
                }
                Spacer(Modifier.height(22.dp))
                Text("SECURE ACCESS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Green)
                Text("Your admin token is requested when starting and stays in memory only.", fontSize = 13.sp, color = Muted)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("WORLD STATUS", color = Muted, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Surface(shape = RoundedCornerShape(50), color = if (connected && running) Lime else Color(0xFFFFE5BC)) {
                        Text(
                            when {
                                !connected -> "CONNECTION LOST"
                                starting -> "STARTING"
                                running -> "PROCESS RUNNING"
                                else -> "STOPPED"
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = Ink
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Surface(color = Ink, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(22.dp)) {
                        Text("Minecraft Java · Paper 26.3", color = Color(0xFFB4C7B6), fontSize = 12.sp)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (connected && running) "Server process active" else if (starting) "Starting server..." else "Server unavailable",
                            color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "This state comes from the PC control API, not a cached public player service.",
                            color = Color(0xFFB4C7B6), fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricCard("PLAYERS", if (telemetry.playersAvailable) telemetry.players.size.toString() + " / 5" else "—", Modifier.weight(1f))
                    MetricCard("UPTIME", telemetry.uptimeSeconds?.let(::duration) ?: "—", Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricCard("CPU", percent(telemetry.cpu), Modifier.weight(1f))
                    MetricCard("RAM", memory(telemetry.ramMib), Modifier.weight(1f))
                }
                Spacer(Modifier.height(20.dp))
                Text("ACTIVE PLAYERS", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                Spacer(Modifier.height(10.dp))
                Surface(color = Color.White, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        if (!telemetry.playersAvailable) {
                            Text("Player sessions not available yet", fontWeight = FontWeight.SemiBold, color = Ink)
                            Spacer(Modifier.height(5.dp))
                            Text("Your PC API needs the /players endpoint to show exact joins and playtime.", fontSize = 12.sp, color = Muted)
                        } else if (telemetry.players.isEmpty()) {
                            Text("No players online", fontSize = 14.sp, color = Muted)
                        } else {
                            telemetry.players.forEach { player ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(Lime), contentAlignment = Alignment.Center) {
                                        Text(player.name.take(1).uppercase(), color = Green, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(player.name, fontWeight = FontWeight.Bold, color = Ink)
                                        Text(
                                            if (player.joinedAt > 0) "Joined " + java.text.SimpleDateFormat("hh:mm a", Locale.getDefault()).format(java.util.Date(player.joinedAt * 1000))
                                            else "Join time unavailable",
                                            fontSize = 11.sp, color = Muted
                                        )
                                    }
                                    Text(
                                        player.durationSeconds?.let(::duration) ?:
                                        if (player.joinedAt > 0) duration((System.currentTimeMillis() / 1000 - player.joinedAt)) else "—",
                                        fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text("LIVE PERFORMANCE", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                Spacer(Modifier.height(10.dp))
                Surface(color = Color.White, shape = RoundedCornerShape(17.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp)) {
                        Text("CPU · last 60 readings", fontSize = 12.sp, color = Muted)
                        Sparkline(cpuHistory.toList(), Green, 100.0)
                        Spacer(Modifier.height(18.dp))
                        Text("RAM · last 60 readings (GiB)", fontSize = 12.sp, color = Muted)
                        Sparkline(ramHistory.toList(), Color(0xFF3A79B2), null)
                        if (!telemetry.metricsAvailable) {
                            Text("Charts appear when the PC API provides /metrics.", fontSize = 12.sp, color = Muted)
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                if (connected && running) {
                    Button(
                        onClick = { showStop = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Red),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null)
                        Spacer(Modifier.width(10.dp))
                        Text("STOP SERVER", fontWeight = FontWeight.ExtraBold)
                    }
                } else if (connected) {
                    Button(
                        onClick = {
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { callApi(endpoint, token, "/start", "POST") }
                                        starting = true
                                    } catch (e: Exception) {
                                        error = e.message ?: "Unable to start."
                                    } finally { busy = false }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        enabled = !busy
                    ) { Text(if (busy) "STARTING..." else "START SERVER") }
                }
                Spacer(Modifier.height(18.dp))
                OutlinedButton(onClick = { token = ""; connected = false; running = false; telemetry = Telemetry() }, modifier = Modifier.fillMaxWidth()) {
                    Text("LOCK MANAGER")
                }
            }
            if (error.isNotBlank()) {
                Spacer(Modifier.height(18.dp))
                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFFFFE8E3), modifier = Modifier.fillMaxWidth()) {
                    Text(error, color = Red, fontSize = 12.sp, modifier = Modifier.padding(14.dp))
                }
            }
            Spacer(Modifier.height(30.dp))
            Text("PRIVATE CONTROL  •  TOKEN NEVER SAVED", fontSize = 10.sp, color = Muted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            Spacer(Modifier.height(26.dp))
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(color = Color.White, shape = RoundedCornerShape(15.dp), modifier = modifier.height(92.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = Muted, fontWeight = FontWeight.Bold)
            Text(value, fontSize = 22.sp, color = Ink, fontWeight = FontWeight.ExtraBold)
        }
    }
}

@Composable
private fun Sparkline(values: List<Double>, color: Color, fixedMax: Double?) {
    Box(Modifier.fillMaxWidth().height(86.dp)) {
        if (values.size < 2) {
            Text("No live readings", color = Muted, fontSize = 12.sp, modifier = Modifier.align(Alignment.Center))
        } else {
            Canvas(Modifier.fillMaxSize().padding(vertical = 6.dp)) {
                val ceiling = fixedMax ?: (values.maxOrNull() ?: 1.0).coerceAtLeast(1.0) * 1.2
                val path = Path()
                values.forEachIndexed { index, n ->
                    val x = index.toFloat() / (values.size - 1) * size.width
                    val y = size.height * (1f - (n / ceiling).toFloat().coerceIn(0f, 1f))
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}
