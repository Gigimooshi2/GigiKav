package uk.noammm.kav

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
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
 * publishes it as a file on the repo's "features-in-beta" release; this widget reads that file every
 * hour and on a tap. So it follows each new beta, and each merge to prod, by itself.
 * In the widget list only while the beta channel is on.
 */
class BetaFeaturesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        render(ctx); schedule(ctx); refreshNow(ctx)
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

        fun refreshNow(ctx: Context) {
            if (ids(ctx).isEmpty()) return
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "$WORK-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<BetaFeaturesWorker>().setConstraints(net).build(),
            )
        }

        suspend fun fetch(ctx: Context): Boolean = withContext(Dispatchers.IO) {
            val ok = runCatching {
                val c = (URL(URL_LIST).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
                if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
                val text = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                JSONObject(text).getJSONArray("items")   // well-formed, or it throws
                store(ctx).edit().putString("list", text).putLong("at", System.currentTimeMillis()).remove("error").apply()
            }.onFailure {
                store(ctx).edit().putString("error", "${it.javaClass.simpleName}: ${it.message}").apply()
                Beta.log("features_widget", "ok" to false, "why" to "${it.javaClass.simpleName}: ${it.message}")
            }.isSuccess
            render(ctx)
            ok
        }

        /** The beta build number this phone runs ("2.0-beta.154" -> 154), 0 when it can't be told. */
        private fun installed(): Int = BuildConfig.VERSION_NAME.substringAfterLast('.').toIntOrNull() ?: 0

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val all = ids(ctx)
            if (all.isEmpty()) return
            val p = store(ctx)
            val hm = SimpleDateFormat("HH:mm", Locale.US)
            val v = RemoteViews(ctx.packageName, R.layout.widget_features)
            val d = p.getString("list", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val failed = p.getString("error", null) != null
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
                if (d == null) (if (failed) T("Couldn't get the list · tap to retry", "לא הצלחנו לקבל את הרשימה · הקישו לניסיון נוסף") else T("Loading…", "טוען…"))
                else listOfNotNull(
                    d.optString("prod").takeIf { it.isNotBlank() }?.let { T("prod $it", "רגילה $it") },
                    d.optString("beta").removePrefix("beta-").takeIf { it.isNotBlank() }?.let { T("beta $it", "בטא $it") },
                    T("checked ${hm.format(Date(p.getLong("at", 0L)))}", "נבדק ב-${hm.format(Date(p.getLong("at", 0L)))}") +
                        if (failed) T(" (couldn't refresh)", " (הרענון נכשל)") else "",
                ).joinToString(" · "),
            )

            fun name(o: JSONObject) = o.optJSONObject("name")?.let { n -> n.optString(if (he) "he" else "en").ifBlank { n.optString("en") } }.orEmpty()
            fun sub(o: JSONObject): String {
                val since = o.optInt("since", 0)
                val where = if (o.optString("kind") == "switch") T("in prod's code, switched off there", "קיים בגרסה הרגילה, כבוי שם")
                    else T("only in the beta build", "רק בבניית הבטא")
                val from = if (since > 0) T("beta $since · ", "בטא $since · ") else ""
                // Listed for a newer beta than this phone runs: it's not on this phone yet.
                val later = if (since > 0 && mine in 1 until since) T(" · update to get it", " · עדכנו כדי לקבל") else ""
                return from + where + later
            }
            val rows = (0 until (items?.length() ?: 0)).mapNotNull { items?.optJSONObject(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val list = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(false).setViewTypeCount(1)
                rows.forEachIndexed { i, o ->
                    list.addItem(i.toLong(), RemoteViews(ctx.packageName, R.layout.widget_feature_row).apply {
                        setTextViewText(R.id.feature_name, name(o))
                        setTextViewText(R.id.feature_sub, sub(o))
                    })
                }
                v.setRemoteAdapter(R.id.features_list, list.build())
                v.setViewVisibility(R.id.features_list, View.VISIBLE)
                v.setViewVisibility(R.id.features_text, View.GONE)
            } else {
                v.setTextViewText(R.id.features_text, rows.joinToString("\n") { o -> "• " + name(o) + (o.optInt("since", 0).takeIf { it > 0 }?.let { " ($it)" } ?: "") })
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
    override suspend fun doWork(): Result =
        if (BetaFeaturesWidget.fetch(applicationContext) || runAttemptCount >= 3) Result.success() else Result.retry()
}
