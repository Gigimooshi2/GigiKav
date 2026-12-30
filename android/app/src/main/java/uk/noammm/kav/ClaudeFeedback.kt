package uk.noammm.kav

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.PixelCopy
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uk.noammm.kav.ui.K
import uk.noammm.kav.ui.T
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Kav Beta: the floating Claude button and what it sends. */
const val FLAG_CLAUDE_BUTTON = "claude_button"

/**
 * Kav Beta: "tell Claude about this". Kav keeps its own screen from the last 15 seconds (about one
 * frame a second, only Kav's window, nothing else on the phone). The Claude button freezes those, you
 * tap what you mean and say what you want; the report (frames, the spot, the screen you were on, the
 * last 15 s of the log without locations) goes to Kav's relay, where a GitHub workflow picks it up,
 * has Claude change the app on the beta branch and build a new beta. Kav tells you when it's done.
 */
object ClaudeFeedback {
    private const val URL_BASE = "https://kav-places.gigimooshi2.workers.dev/v1/feedback"
    private const val KEEP_S = 15
    private const val CHANNEL = "claude_feedback"

    val on: Boolean get() = Beta.flag(FLAG_CLAUDE_BUTTON)

    /**
     * Whether the floating button shows: only once turned on in Settings, since over the map it sits on
     * the map's own buttons. Hidden, there's nothing to send from, so Kav doesn't keep its screen either;
     * reports already sent are still followed ([watch]).
     */
    val button: Boolean get() = on && wanted
    var wanted by mutableStateOf(false)
        private set

    fun load(ctx: Context) { wanted = store(ctx).getBoolean("button", false) }
    fun show(ctx: Context, value: Boolean) {
        wanted = value
        store(ctx).edit().putBoolean("button", value).apply()
        if (!value) synchronized(frames) { frames.clear() }
        Beta.log("claude_button", "on" to value)
    }

    private class Frame(val at: Long, val jpeg: ByteArray)
    private val frames = ArrayDeque<Frame>()

    /** Grabs Kav's window about once a second while it's on screen (call from the activity's lifecycle). */
    suspend fun record(activity: Activity) {
        while (true) {
            if (button) runCatching { grab(activity) }
            delay(1000)
        }
    }

    private suspend fun grab(activity: Activity) {
        val view = activity.window?.decorView ?: return
        if (view.width <= 0 || view.height <= 0) return
        val w = view.width / 3; val h = view.height / 3
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val ok = suspendCancellableCoroutine<Boolean> { c ->
            PixelCopy.request(activity.window, bmp, { r -> c.resume(r == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
        }
        if (!ok) { bmp.recycle(); return }
        val jpeg = withContext(Dispatchers.Default) {
            ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 50, out); bmp.recycle(); out.toByteArray() }
        }
        synchronized(frames) {
            // An unchanged screen is kept once (its latest moment): smaller reports on a weak connection.
            if (frames.lastOrNull()?.jpeg?.contentEquals(jpeg) == true) frames.removeLast()
            frames.addLast(Frame(System.currentTimeMillis(), jpeg))
            val cut = System.currentTimeMillis() - KEEP_S * 1000L
            while (frames.isNotEmpty() && (frames.first().at < cut || frames.size > KEEP_S + 2)) frames.removeFirst()
        }
    }

    /** The last 15 seconds, frozen when the button is pressed (so the picking screen isn't in them). */
    fun freeze(): List<Pair<Long, ByteArray>> = synchronized(frames) { frames.map { it.at to it.jpeg } }

    private fun store(ctx: Context) = ctx.getSharedPreferences("kav_claude", Context.MODE_PRIVATE)

    /** A call to the relay's feedback endpoints (RelayNet: works where the phone's DNS refuses the relay's name). */
    private fun call(ctx: Context, path: String, body: ByteArray? = null, readMs: Int = 30000) =
        uk.noammm.kav.data.RelayNet.call(
            URL_BASE + path, if (body != null) "POST" else "GET",
            mapOf("x-kav-feedback" to Beta.topic(ctx)) + if (body != null) mapOf("content-type" to "application/json") else emptyMap(),
            body, connectMs = 15000, readMs = readMs,
        )

    private fun outbox(ctx: Context) = java.io.File(ctx.filesDir, "claude-outbox").apply { mkdirs() }

    /**
     * Saves the report on the phone, then sends it. True when it went out now; false when it couldn't
     * (weak signal on a bus is the usual reason): it stays saved and [watch] sends it once it can.
     */
    suspend fun send(
        ctx: Context, text: String, tap: Offset?, screen: IntSize, frozen: List<Pair<Long, ByteArray>>, state: JSONObject,
    ): Boolean = withContext(Dispatchers.IO) {
        val file = runCatching {
            val since = System.currentTimeMillis() - KEEP_S * 1000L
            // Your location stays out: no fixes, nothing with coordinates.
            val log = Beta.recent(since).filter { l ->
                runCatching { JSONObject(l).optString("e") !in setOf("fix", "here", "live", "bus_est") }.getOrDefault(false)
            }
            val body = JSONObject()
                .put("text", text)
                .put("tap", tap?.let { JSONObject().put("x", (it.x / screen.width).toDouble()).put("y", (it.y / screen.height).toDouble()) } ?: JSONObject.NULL)
                .put("screen", JSONObject().put("w", screen.width).put("h", screen.height))
                .put("app", BuildConfig.VERSION_NAME)
                .put("flags", JSONObject(Beta.flags.mapValues { it.value }))
                .put("state", state)
                .put("log", JSONArray(log))
                .put("frames", JSONArray(frozen.map { (at, jpeg) ->
                    JSONObject().put("t", at).put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                }))
            java.io.File(outbox(ctx), "${System.currentTimeMillis()}.json").also { it.writeText(body.toString()) }
        }.getOrElse {
            Beta.log("claude_feedback_fail", "at" to "build", "why" to (it.message ?: it.javaClass.simpleName))
            return@withContext false
        }
        Beta.log("claude_feedback", "frames" to frozen.size, "chars" to text.length, "kb" to file.length() / 1024)
        upload(ctx, file)
    }

    /** One saved report to the relay. Gone from the phone once the relay has it (or refuses it for good). */
    private fun upload(ctx: Context, file: java.io.File): Boolean = try {
        val bytes = file.readBytes()
        val res = call(ctx, "", bytes, readMs = 120000)
        val code = res.code
        if (code in 200..299) {
            val id = JSONObject(res.text).optString("id")
            if (id.isNotBlank()) store(ctx).edit().putStringSet("pending", store(ctx).getStringSet("pending", emptySet()).orEmpty() + id).apply()
            file.delete()
            Beta.log("claude_feedback_sent", "id" to id, "kb" to bytes.size / 1024)
            true
        } else {
            // The relay said no for a reason a retry won't fix (wrong key, too big): don't keep trying.
            if (code in 400..499 && code != 408 && code != 429) file.delete()
            Beta.log("claude_feedback_fail", "at" to "upload", "why" to "HTTP $code")
            false
        }
    } catch (e: Exception) {
        Beta.log("claude_feedback_fail", "at" to "upload", "why" to (e.message ?: e.javaClass.simpleName))
        false
    }

    /** Every minute: sends reports still saved on the phone, asks how the sent ones went, and tells you when Claude is done. */
    suspend fun watch(ctx: Context) {
        while (true) {
            if (on) withContext(Dispatchers.IO) {
                val cutoff = System.currentTimeMillis() - 24 * 3_600_000L
                for (f in outbox(ctx).listFiles()?.sortedBy { it.name }.orEmpty()) {
                    if (f.lastModified() < cutoff) f.delete() else if (!upload(ctx, f)) break   // still no luck: next minute
                }
            }
            val pending = store(ctx).getStringSet("pending", emptySet()).orEmpty()
            if (on && pending.isNotEmpty()) withContext(Dispatchers.IO) {
                runCatching {
                    val res = call(ctx, "/status")
                    if (res.code != 200) return@runCatching
                    val items = JSONObject(res.text).optJSONArray("items") ?: return@runCatching
                    val left = pending.toMutableSet()
                    for (i in 0 until items.length()) {
                        val it = items.getJSONObject(i)
                        val id = it.optString("id")
                        if (id !in pending) continue
                        val status = it.optString("status")
                        if (status == "done" || status == "failed") {
                            notify(ctx, id, status == "done", it.optString("summary"))
                            left.remove(id)
                        }
                    }
                    store(ctx).edit().putStringSet("pending", left).apply()
                }
            }
            delay(60_000)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun notify(ctx: Context, id: String, ok: Boolean, summary: String) {
        val nm = NotificationManagerCompat.from(ctx)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(T("Claude's changes", "שינויים של Claude")).build(),
        )
        val title = if (ok) T("Claude: done, new beta building", "Claude: בוצע, בטא חדשה נבנית")
        else T("Claude couldn't finish this one", "Claude לא הצליח הפעם")
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_trip_notice)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(id.hashCode(), n) }
    }
}

/** The floating Claude button, the "tap what you mean" layer and the message box. Kav Beta only. */
@Composable
fun ClaudeOverlay(model: KavModel) {
    if (!ClaudeFeedback.button) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf(IntSize.Zero) }
    var frozen by remember { mutableStateOf<List<Pair<Long, ByteArray>>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var tap by remember { mutableStateOf<Offset?>(null) }
    var asking by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var dragY by remember { mutableFloatStateOf(0f) }

    Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
        if (picking) Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .25f))
                .pointerInput(Unit) { detectTapGestures { p -> tap = p; picking = false; asking = true } },
        ) {
            Text(
                T("Tap the part you mean", "הקישו על החלק שאתם מתכוונים אליו"),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 24.dp)
                    .clip(RoundedCornerShape(999.dp)).background(Color(0xFFD97757)).padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        // The button: Claude's orange, on the edge, drag it up or down out of the way.
        if (!picking && !asking) Box(
            Modifier.align(Alignment.CenterEnd).offset { IntOffset(0, dragY.roundToInt()) }.padding(end = 6.dp)
                .size(40.dp).clip(CircleShape).background(Color(0xFFD97757).copy(alpha = .92f))
                .pointerInput(Unit) { detectDragGestures { _, d -> dragY = (dragY + d.y).coerceIn(-size.height / 2f + 80f, size.height / 2f - 80f) } }
                .clickable { frozen = ClaudeFeedback.freeze(); tap = null; picking = true },
            contentAlignment = Alignment.Center,
        ) { Text("✳", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
    }

    if (asking) AlertDialog(
        onDismissRequest = { if (!sending) { asking = false; text = "" } },
        title = { Text(T("Tell Claude", "ספרו ל-Claude")) },
        text = {
            Column {
                Text(
                    T("Claude gets the last 15 seconds of Kav's screen, where you tapped and the app's log (no locations), changes the beta and builds a new one.",
                        "Claude יקבל את 15 השניות האחרונות של המסך של Kav, איפה הקשתם ואת היומן (בלי מיקום), ישנה את הבטא ויבנה חדשה."),
                    fontSize = 12.sp, color = K.dim,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3,
                    placeholder = { Text(T("What should change?", "מה צריך להשתנות?")) })
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && !sending, onClick = {
                sending = true
                val state = JSONObject()
                    .put("tab", model.tab.name).put("settingsOpen", model.settingsOpen)
                    .put("navigating", model.navigating).put("journeyStep", model.journeyStep)
                    .put("trip", model.activeJourney?.let { j ->
                        j.trip.rides.joinToString(" › ") { it.shortName } + " to " + j.toLabel
                    })
                    .put("pip", Pip.active)
                scope.launch {
                    val sent = ClaudeFeedback.send(ctx, text.trim(), tap, size, frozen.orEmpty(), state)
                    sending = false
                    android.widget.Toast.makeText(
                        ctx,
                        if (sent) T("Sent to Claude. You'll get a notification when it's done.", "נשלח ל-Claude. תקבלו התראה כשזה מוכן.")
                        else T("Saved. Kav will send it to Claude once the connection is better.", "נשמר. Kav תשלח ל-Claude כשהחיבור ישתפר."),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                    // Either way it's safe on the phone now; nothing to type again.
                    asking = false; text = ""; frozen = null
                }
            }) { Text(if (sending) T("Sending…", "שולח…") else T("Send", "שליחה")) }
        },
        dismissButton = { TextButton(enabled = !sending, onClick = { asking = false; text = "" }) { Text(T("Cancel", "ביטול")) } },
    )
}
