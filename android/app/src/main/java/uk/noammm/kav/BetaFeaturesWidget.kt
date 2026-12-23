package uk.noammm.kav

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uk.noammm.kav.ui.T
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Kav Beta home-screen widget: everything that is in the beta and not in prod, newest first.
 *
 * The list isn't kept by hand. Every beta build works it out from the code (tools/beta_features.py:
 * the changes main doesn't have, and the features main has but only runs on the beta channel) and
 * publishes it as a file on the repo's "features-in-beta" release, and writes it into the APK it builds;
 * this widget shows the one it came with and reads the published one whenever Kav is opened, every
 * hour and on a tap. So it always has a list, and follows each new beta, and each merge to prod, by itself.
 *
 * Two sections: the features recommended for prod first (the list's "ready", the one thing in it
 * decided by hand, in beta/feature_names.json), then the ones still in beta. Under them, what the
 * latest prod release brought, so a feature that left the list can be seen to have shipped.
 * In the widget list only while the beta channel is on.
 */
class BetaFeaturesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        render(ctx); schedule(ctx); refreshNow(ctx, quiet = true)
    }

    override fun onDisabled(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
    }

    companion object {
        private const val URL_LIST = "https://github.com/Gigimooshi2/GigiKav/releases/download/features-in-beta/beta-features.json"
        private const val WORK = "betafeatures"
        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        private fun store(ctx: Context) = ctx.getSharedPreferences("kav_features_widget", Context.MODE_PRIVATE)

        private fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, BetaFeaturesWidget::class.java))

        /** In the launcher's widget list only while the beta channel is on. */
        fun setEnabled(ctx: Context, on: Boolean) = runCatching {
            val c = ComponentName(ctx, BetaFeaturesWidget::class.java)
            val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if (ctx.packageManager.getComponentEnabledSetting(c) != want)
                ctx.packageManager.setComponentEnabledSetting(c, want, PackageManager.DONT_KILL_APP)
        }

        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<BetaFeaturesWorker>(60, TimeUnit.MINUTES).setConstraints(net).build(),
            )
        }

        /** [quiet]: not asked for by a tap, so a failure isn't put on the widget (see fetch). */
        fun refreshNow(ctx: Context, quiet: Boolean = false) {
            if (ids(ctx).isEmpty()) return
            val work = OneTimeWorkRequestBuilder<BetaFeaturesWorker>().setConstraints(net)
                .setInputData(Data.Builder().putBoolean("quiet", quiet).build())
            // A tap is the owner asking: run it as an urgent job, which the phone lets onto the
            // network more readily than ordinary background work. (Before Android 12 that needs a
            // notification, so there it stays an ordinary job.)
            if (!quiet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                work.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            WorkManager.getInstance(ctx).enqueueUniqueWork("$WORK-now", ExistingWorkPolicy.REPLACE, work.build())
        }

        @Volatile private var inAppAt = 0L

        /**
         * From the open app (MainActivity calls this every minute): the one place a refresh surely has
         * the network. In the background this phone gives Kav none at all; every hourly refresh died
         * with "unknown host" while the phone was online (12-13 Dec 2026). At most every 10 minutes.
         */
        suspend fun refreshInApp(ctx: Context) {
            val now = System.currentTimeMillis()
            if (!Beta.on || now - inAppAt < 10 * 60_000L || ids(ctx).isEmpty()) return
            inAppAt = now
            // The first seconds after the app starts can still be without network: a couple of tries.
            for (attempt in 0..2) {
                if (fetch(ctx, quiet = attempt < 2)) return
                kotlinx.coroutines.delay(3000)
            }
        }

        /**
         * [quiet]: a background refresh. When it fails the list in hand stays as it is and the widget
         * doesn't call it a failure: the phone holding back background data isn't news, and the list
         * only changes with a new beta (which brings its own) or a merge to prod. It's still logged.
         */
        suspend fun fetch(ctx: Context, quiet: Boolean = false, via: Network? = null): Boolean = withContext(Dispatchers.IO) {
            val ok = runCatching {
                val text = download(URL_LIST, via)
                JSONObject(text).getJSONArray("items")   // well-formed, or it throws
                store(ctx).edit().putString("list", text).putLong("at", System.currentTimeMillis()).remove("error").apply()
            }.onFailure {
                if (!quiet) store(ctx).edit().putString("error", "${it.javaClass.simpleName}: ${it.message}".take(80)).apply()
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                Beta.log(
                    "features_widget", "ok" to false, "why" to "${it.javaClass.simpleName}: ${it.message}",
                    "quiet" to quiet, "net" to (cm?.activeNetwork != null), "jobNet" to (via != null),
                )
            }.isSuccess
            render(ctx)
            ok
        }

        /**
         * GitHub answers a release file with a redirect to its storage host. Followed by hand, with a
         * name for ourselves, exactly as the updater downloads the APK from the same place
         * (data/Updates.kt): that path is known to work on the phones Kav runs on.
         */
        internal fun download(url: String, via: Network? = null): String {
            var at = url
            for (hop in 0..5) {
                // A background job is handed the network it may use; going through it is the way that's allowed.
                val c = ((via?.openConnection(URL(at)) ?: URL(at).openConnection()) as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000; readTimeout = 15_000
                    setRequestProperty("User-Agent", "Kav")
                    setRequestProperty("Accept", "application/octet-stream, application/json")
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw RuntimeException("HTTP $code without a location")
                    c.disconnect()
                    at = URL(URL(at), next).toString()
                    continue
                }
                if (code != 200) throw RuntimeException("HTTP $code from ${URL(at).host}")
                return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            }
            throw RuntimeException("too many redirects")
        }

        /** The list this build was made with (the beta build writes it into the APK), so there's always one to show. */
        private fun bundled(ctx: Context): JSONObject? = runCatching {
            JSONObject(ctx.assets.open("beta-features.json").use { String(it.readBytes(), Charsets.UTF_8) })
        }.getOrNull()

        /** The beta build number this phone runs ("2.0-beta.154" -> 154), 0 when it can't be told. */
        private fun installed(): Int = BuildConfig.VERSION_NAME.substringAfterLast('.').toIntOrNull() ?: 0

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val all = ids(ctx)
            if (all.isEmpty()) return
            val p = store(ctx)
            val hm = SimpleDateFormat("HH:mm", Locale.US)
            val v = RemoteViews(ctx.packageName, R.layout.widget_features)
            val fetched = p.getString("list", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val built = bundled(ctx)
            // The newer of the two: what was last fetched, or what this build came with (after an update).
            val d = listOfNotNull(fetched, built).maxByOrNull { it.optString("generated") }
            val fromBuild = d != null && d === built
            val error = p.getString("error", null)
            val failed = error != null
            val items = d?.optJSONArray("items")
            val mine = installed()
            val he = T.rtl

            v.setTextViewText(
                R.id.features_title,
                if (items == null) T("In beta, not in prod", "בבטא ולא בגרסה הרגילה")
                else T("In beta, not in prod · ${items.length()}", "בבטא ולא בגרסה הרגילה · ${items.length()}"),
            )
            v.setTextViewText(
                R.id.features_sub,
                // A failure says why, so it can be fixed from a screenshot.
                if (d == null) (if (failed) T("Couldn't get the list ($error) · tap to retry", "לא הצלחנו לקבל את הרשימה ($error) · הקישו לניסיון נוסף") else T("Loading…", "טוען…"))
                else listOfNotNull(
                    d.optString("prod").takeIf { it.isNotBlank() }?.let { T("prod $it", "רגילה $it") },
                    d.optString("beta").removePrefix("beta-").takeIf { it.isNotBlank() }?.let { T("beta $it", "בטא $it") },
                    (if (fromBuild) T("as of this build", "נכון לבנייה הזו")
                    else T("checked ${hm.format(Date(p.getLong("at", 0L)))}", "נבדק ב-${hm.format(Date(p.getLong("at", 0L)))}")) +
                        if (failed) T(" · couldn't refresh ($error)", " · הרענון נכשל ($error)") else "",
                ).joinToString(" · "),
            )

            fun name(o: JSONObject) = o.optJSONObject("name")?.let { n -> n.optString(if (he) "he" else "en").ifBlank { n.optString("en") } }.orEmpty()
            // What the feature does, in one short line; a list made before these were written has none.
            fun about(o: JSONObject) = o.optJSONObject("about")?.let { n -> n.optString(if (he) "he" else "en").ifBlank { n.optString("en") } }.orEmpty()
            // The beta build it came in ("152"), or the first and latest for a feature made over several ("149–157").
            fun tag(o: JSONObject): String {
                val since = o.optInt("since", 0)
                val until = o.optInt("until", 0)
                return when {
                    since <= 0 -> ""
                    until > since -> "$since–$until"
                    else -> "$since"
                }
            }
            // Some of it came in a newer beta than this phone runs: the tag turns amber (update to get it).
            fun newer(o: JSONObject) = mine > 0 && maxOf(o.optInt("since", 0), o.optInt("until", 0)) > mine
            val rows = (0 until (items?.length() ?: 0)).mapNotNull { items?.optJSONObject(it) }
            // Two sections: recommended for prod, then the rest. A list made before the split has no
            // "ready" marks and is shown as it was, in one piece.
            val split = rows.any { it.has("ready") }
            val ready = rows.filter { it.optBoolean("ready") }
            val shipped = d?.optJSONArray("released")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            val sections: List<Pair<String?, List<JSONObject>>> =
                if (!split) listOf(null to rows)
                else listOf(
                    T("Recommended for prod · ${ready.size}", "מומלץ לגרסה הרגילה · ${ready.size}") to ready,
                    (rows - ready.toSet()).let { T("Still in beta · ${it.size}", "נשאר בבטא · ${it.size}") to it },
                ) + (if (shipped.isEmpty()) emptyList()
                    else listOf(d?.optString("prod").orEmpty().let { T("Now in prod · $it", "עכשיו בגרסה הרגילה · $it") } to shipped))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val list = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(false).setViewTypeCount(2)
                var id = 0L
                sections.forEachIndexed { n, (head, part) ->
                    if (head != null) list.addItem(id++, RemoteViews(ctx.packageName, R.layout.widget_feature_head).apply {
                        setTextViewText(R.id.feature_head, head)
                        // The recommended section's heading in the "live" green; the other dim.
                        setTextColor(R.id.feature_head, if (n == 0) 0xFF5BD68A.toInt() else 0x99FFFFFF.toInt())
                    })
                    if (head != null && part.isEmpty()) list.addItem(id++, RemoteViews(ctx.packageName, R.layout.widget_feature_row).apply {
                        setTextViewText(R.id.feature_name, T("Nothing right now", "אין כרגע"))
                        setTextColor(R.id.feature_name, 0x99FFFFFF.toInt())
                        setTextViewText(R.id.feature_sub, "")
                        setViewVisibility(R.id.feature_about, View.GONE)
                    })
                    part.forEach { o ->
                        list.addItem(id++, RemoteViews(ctx.packageName, R.layout.widget_feature_row).apply {
                            setTextViewText(R.id.feature_name, name(o))
                            setTextColor(R.id.feature_name, 0xFFFFFFFF.toInt())
                            setTextViewText(R.id.feature_sub, tag(o))
                            setTextColor(R.id.feature_sub, if (newer(o)) 0xFFF5C24C.toInt() else 0x99FFFFFF.toInt())
                            setTextViewText(R.id.feature_about, about(o))
                            setViewVisibility(R.id.feature_about, if (about(o).isBlank()) View.GONE else View.VISIBLE)
                        })
                    }
                }
                v.setRemoteAdapter(R.id.features_list, list.build())
                v.setViewVisibility(R.id.features_list, View.VISIBLE)
                v.setViewVisibility(R.id.features_text, View.GONE)
            } else {
                v.setTextViewText(R.id.features_text, sections.joinToString("\n") { (head, part) ->
                    (listOfNotNull(head) + part.map { o ->
                        "• " + name(o) + tag(o).let { if (it.isEmpty()) "" else "  $it" } + about(o).let { if (it.isEmpty()) "" else "\n   $it" }
                    }).joinToString("\n")
                })
                v.setViewVisibility(R.id.features_list, View.GONE)
                v.setViewVisibility(R.id.features_text, View.VISIBLE)
            }
            v.setOnClickPendingIntent(
                R.id.features_head,
                PendingIntent.getBroadcast(
                    ctx, 4730, Intent(ctx, BetaFeaturesRefresh::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            for (id in all) runCatching { mgr.updateAppWidget(id, v) }
        }
    }
}

/** A tap on the widget's heading: get the list again now. */
class BetaFeaturesRefresh : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = BetaFeaturesWidget.refreshNow(ctx)
}

class BetaFeaturesWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        // The hourly run carries no word either way: it's a background one.
        val quiet = inputData.getBoolean("quiet", true)
        val via = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) network else null
        return if (BetaFeaturesWidget.fetch(applicationContext, quiet, via) || runAttemptCount >= 3) Result.success() else Result.retry()
    }
}
