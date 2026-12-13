package uk.noammm.kav

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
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
import uk.noammm.kav.data.RelayNet
import uk.noammm.kav.ui.T
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Kav Beta home-screen widget for the relay's owner: Google Places requests that went through the
 * relay today against the daily cap (a bar, "37 of 300", when it resets), and this month's against
 * Google's free 10,000 of each kind. Asks the relay's /v1/usage every 15 minutes and on a tap.
 * Only in the widget list while the beta channel is on; the relay answers only the owner's key.
 */
class PlacesUsageWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        render(ctx); schedule(ctx); refreshNow(ctx)
    }

    override fun onDisabled(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
    }

    companion object {
        private const val URL_USAGE = "https://kav-places.gigimooshi2.workers.dev/v1/usage"
        private const val WORK = "placesusage"
        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        internal fun store(ctx: Context) = ctx.getSharedPreferences("kav_usage_widget", Context.MODE_PRIVATE)

        private fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, PlacesUsageWidget::class.java))

        /** In the launcher's widget list only while the beta channel is on. */
        fun setEnabled(ctx: Context, on: Boolean) = runCatching {
            val c = ComponentName(ctx, PlacesUsageWidget::class.java)
            val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if (ctx.packageManager.getComponentEnabledSetting(c) != want)
                ctx.packageManager.setComponentEnabledSetting(c, want, PackageManager.DONT_KILL_APP)
        }

        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<PlacesUsageWorker>(15, TimeUnit.MINUTES).setConstraints(net).build(),
            )
        }

        fun refreshNow(ctx: Context) {
            if (ids(ctx).isEmpty()) return
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                "$WORK-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<PlacesUsageWorker>().setConstraints(net).build(),
            )
        }

        @Volatile private var inAppAt = 0L

        /** From the open app, where the network is surely there (see BetaFeaturesWidget.refreshInApp); at most every 10 minutes. */
        suspend fun refreshInApp(ctx: Context) {
            val now = System.currentTimeMillis()
            if (!Beta.on || now - inAppAt < 10 * 60_000L || ids(ctx).isEmpty()) return
            inAppAt = now
            fetch(ctx)
        }

        /** Asks the relay and keeps the answer; false when it couldn't. */
        suspend fun fetch(ctx: Context): Boolean = withContext(Dispatchers.IO) {
            val ok = runCatching {
                val res = RelayNet.call(URL_USAGE, headers = mapOf("x-kav-feedback" to Beta.topic(ctx)), connectMs = 8000, readMs = 8000)
                if (res.code != 200) throw RuntimeException("HTTP ${res.code}")
                JSONObject(res.text).getJSONObject("today")   // well-formed, or it throws
                store(ctx).edit().putString("usage", res.text).putLong("at", System.currentTimeMillis()).remove("error").apply()
            }.onFailure {
                store(ctx).edit().putString("error", "${it.javaClass.simpleName}: ${it.message}").apply()
                Beta.log("usage_widget", "ok" to false, "why" to "${it.javaClass.simpleName}: ${it.message}")
            }.isSuccess
            render(ctx)
            ok
        }

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val all = ids(ctx)
            if (all.isEmpty()) return
            val p = store(ctx)
            val hm = SimpleDateFormat("HH:mm", Locale.US)
            val v = RemoteViews(ctx.packageName, R.layout.widget_usage)
            val u = p.getString("usage", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val failed = p.getString("error", null) != null
            v.setTextViewText(R.id.usage_title, T("Google Places · today", "Google Places · היום"))
            if (u == null) {
                v.setTextViewText(R.id.usage_count, "–")
                v.setTextViewText(R.id.usage_of, "")
                v.setTextViewText(R.id.usage_pct, "")
                v.setProgressBar(R.id.usage_bar, 100, 0, false)
                v.setTextViewText(R.id.usage_reset, if (failed) T("Couldn't reach the relay", "אין קשר עם השרת") else T("Loading…", "טוען…"))
                v.setTextViewText(R.id.usage_month, "")
                v.setTextViewText(R.id.usage_updated, T("Tap to refresh", "הקישו לרענון"))
            } else {
                val limit = u.optJSONObject("limits")?.optInt("day", 300) ?: 300
                val free = u.optJSONObject("limits")?.optInt("monthFree", 10000) ?: 10000
                val reset = runCatching { Instant.parse(u.optString("resetsAt")).toEpochMilli() }.getOrDefault(0L)
                // Past the reset since this was fetched: today's count has started again.
                val rolled = reset in 1..System.currentTimeMillis()
                val today = u.optJSONObject("today")
                val used = if (rolled) 0 else today?.optInt("total") ?: 0
                val capped = if (rolled) 0 else today?.optInt("capped") ?: 0
                val pct = if (limit > 0) (used * 100 / limit).coerceIn(0, 999) else 0
                val colour = when { pct >= 90 -> 0xFFF0706A.toInt(); pct >= 70 -> 0xFFF5C24C.toInt(); else -> 0xFF7FD69A.toInt() }
                v.setTextViewText(R.id.usage_count, "$used")
                v.setTextViewText(R.id.usage_of, T("of $limit", "מתוך $limit"))
                v.setTextViewText(R.id.usage_pct, "$pct%")
                v.setTextColor(R.id.usage_pct, colour)
                v.setProgressBar(R.id.usage_bar, limit.coerceAtLeast(1), used.coerceAtMost(limit), false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                    v.setColorStateList(R.id.usage_bar, "setProgressTintList", ColorStateList.valueOf(colour))
                val next = if (rolled || reset == 0L) reset + 86_400_000L else reset
                val left = (limit - used).coerceAtLeast(0)
                v.setTextViewText(
                    R.id.usage_reset,
                    (if (capped > 0) T("$capped turned away · ", "$capped נדחו · ") else T("$left left · ", "נותרו $left · ")) +
                        if (reset > 0) T("resets ${hm.format(Date(next))}", "מתאפס ב-${hm.format(Date(next))}") else "",
                )
                val m = u.optJSONObject("month")
                val ac = m?.optInt("autocomplete") ?: 0
                val det = m?.optInt("details") ?: 0
                v.setTextViewText(
                    R.id.usage_month,
                    T("This month: $ac searches, $det place lookups · Google's free tier: ${"%,d".format(free)} of each",
                        "החודש: $ac חיפושים, $det פתיחות מקום · חינם ב-Google: ${"%,d".format(free)} מכל סוג"),
                )
                val at = p.getLong("at", 0L)
                v.setTextViewText(
                    R.id.usage_updated,
                    T("Updated ${hm.format(Date(at))}", "עודכן ב-${hm.format(Date(at))}") +
                        if (failed) T(" · couldn't refresh", " · הרענון נכשל") else T(" · tap to refresh", " · הקישו לרענון"),
                )
            }
            v.setOnClickPendingIntent(
                R.id.usage_root,
                PendingIntent.getBroadcast(
                    ctx, 4720, Intent(ctx, PlacesUsageRefresh::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            for (id in all) runCatching { mgr.updateAppWidget(id, v) }
        }
    }
}

/** A tap on the widget: ask the relay again now. */
class PlacesUsageRefresh : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = PlacesUsageWidget.refreshNow(ctx)
}

class PlacesUsageWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result =
        if (PlacesUsageWidget.fetch(applicationContext) || runAttemptCount >= 3) Result.success() else Result.retry()
}
