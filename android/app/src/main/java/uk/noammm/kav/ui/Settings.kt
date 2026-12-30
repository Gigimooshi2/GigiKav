package uk.noammm.kav.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uk.noammm.kav.KavModel
import uk.noammm.kav.PendingBackup
import uk.noammm.kav.Prefs
import uk.noammm.kav.data.Backup
import uk.noammm.kav.data.Updates

@Composable
fun SettingsScreen(model: KavModel, onClose: () -> Unit) {
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().background(K.bg).verticalScroll(rememberScrollState())
        .padding(bottom = LocalBottomBarInset.current)) {
        ScreenHeader(T("Your", "ההגדרות"), T("settings", "שלכם"), back = onClose)

        Group(T("beta", "בטא"))
        BetaChannelRow(model)
        if (uk.noammm.kav.ClaudeFeedback.on) ClaudeButtonRow(ctx)
        if (uk.noammm.kav.Beta.on) BetaSection(ctx)

        Group(T("language", "שפה"))
        LanguageRow(ctx)

        Group(T("theme pack", "ערכת עיצוב"))
        PackChoices(inset = K.gap4)

        Group(T("colour", "צבע"))
        AccentPreview(Modifier.padding(horizontal = K.gap4))
        Spacer(Modifier.height(K.gap4))
        AccentPicker(wheel = 200.dp) { Prefs.setAccent(ctx, it.toArgb()) }
        LookChoices(inset = K.gap4) { Group(it) }

        Group(T("what a plan may show", "מה מסלול יכול לכלול"))
        FilterRows(model.filters) { f, on -> model.setFilter(ctx, f, on) }

        Group(T("what a card shows", "מה מוצג בכרטיס"))
        Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3)) {
            SwitchRow(
                T("Emissions", "פליטות"),
                T(
                    "The CO2e figure on every plan and on the trip you open.",
                    "נתון ה-CO2e על כל מסלול ועל הנסיעה שאתם פותחים.",
                ),
                Shown.co2,
                { on -> Shown.co2 = on; Prefs.setShowCo2(ctx, on) },
            ) { GlobeGlyph(if (Shown.co2) K.text else K.dim, K.surface1, 18.dp) }
        }

        Group(T("notifications", "התראות"))
        Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
            var next by remember { mutableStateOf(uk.noammm.kav.Prefs.alertNext(ctx)) }
            SwitchRow(
                T("Get off at the next stop", "ירידה בתחנה הבאה"),
                T(
                    "On a trip, once the stop before yours is behind you. With no GPS signal: about a minute before.",
                    "בזמן נסיעה, אחרי שעברתם את התחנה שלפני שלכם. בלי קליטת GPS: כדקה לפני.",
                ),
                next,
                { on -> next = on; uk.noammm.kav.Prefs.setAlertNext(ctx, on) },
            ) { ModeGlyph(Mode.BUS, if (next) K.text else K.dim, 18.dp) }
            var here by remember { mutableStateOf(uk.noammm.kav.Prefs.alertHere(ctx)) }
            SwitchRow(
                T("Get off at this stop", "ירידה בתחנה הזאת"),
                T(
                    "On the way in to your stop, in time to get to the door.",
                    "כשמגיעים לתחנה שלכם, בזמן כדי להגיע לדלת.",
                ),
                here,
                { on -> here = on; uk.noammm.kav.Prefs.setAlertHere(ctx, on) },
            ) { ModeGlyph(Mode.BUS, if (here) K.text else K.dim, 18.dp) }
        }

        Group(T("search", "חיפוש"))
        var ownKey by remember { mutableStateOf(uk.noammm.kav.Prefs.placesKey(ctx) != null) }
        if (!ownKey) Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3)) {
            var shared by remember { mutableStateOf(uk.noammm.kav.Prefs.sharedPlaces(ctx)) }
            SwitchRow(
                T("Businesses from Google", "עסקים מ-Google"),
                T(
                    "Shops, restaurants and other places in search, through Kav's shared Google service. " +
                        "What you type goes to Google, along with your area unless private search is on. " +
                        "The service counts searches per phone (a random id), never what you search. " +
                        "If it's busy for the day, search finds Moovit's addresses and stops.",
                    "חנויות, מסעדות ומקומות נוספים בחיפוש, דרך שירות Google המשותף של Kav. " +
                        "מה שאתם מקלידים נשלח ל-Google, יחד עם האזור שלכם אלא אם חיפוש פרטי פועל. " +
                        "השירות סופר חיפושים לכל טלפון (מזהה אקראי), אף פעם לא את מה שחיפשתם. " +
                        "אם הוא עמוס להיום, החיפוש מוצא כתובות ותחנות מ-Moovit.",
                ),
                shared,
                { on -> shared = on; uk.noammm.kav.Prefs.setSharedPlaces(ctx, on) },
            ) { GlobeGlyph(if (shared) K.text else K.dim, K.surface1, 18.dp) }
        }
        PlacesKeyRow(ctx) { ownKey = it }

        if (uk.noammm.kav.DualGps.enabled) {
            Group(T("location", "מיקום"))
            LocationSourceRow(ctx)
        }

        Group(T("privacy", "פרטיות"))
        Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3)) {
            var priv by remember { mutableStateOf(uk.noammm.kav.Prefs.privateSearch(ctx)) }
            SwitchRow(
                T("Private search", "חיפוש פרטי"),
                T(
                    "Keep your location off search and off the anonymous registration Kav makes " +
                        "with Moovit. Planning a trip still sends the two points you pick, since that " +
                        "is the trip you asked it to find.",
                    "המיקום שלכם לא נשלח בחיפוש ולא ברישום האנונימי ש-Kav מבצעת מול Moovit. " +
                        "תכנון מסלול עדיין שולח את שתי הנקודות שאתם בוחרים, כי זו הנסיעה שביקשתם למצוא.",
                ),
                priv,
                { on ->
                    priv = on; uk.noammm.kav.Prefs.setPrivateSearch(ctx, on); uk.noammm.kav.data.Moovit.shareLocation = !on
                    Online.reset()
                },
            ) { ShieldGlyph(if (priv) K.text else K.dim, 18.dp) }
        }

        Group(T("your data", "הנתונים שלכם"))
        BackupSection(model)

        Group(T("updates", "עדכונים"))
        UpdateSection(model)

        Group(T("what is not in here", "מה לא נמצא כאן"))
        Absent(
            T("No account", "אין חשבון"),
            T(
                "There is no sign-in, no profile, no sync. Nothing identifies you to anyone.",
                "אין התחברות, אין פרופיל, אין סנכרון. שום דבר כאן לא מזהה אתכם בפני איש.",
            ),
        )
        Absent(
            T("No adverts", "אין פרסומות"),
            T(
                "The official app carries Vungle video ads (1,038 class references), " +
                    "AdMob and Facebook Audience Network. Kav calls none of the ad endpoints, and never " +
                    "requests ad targeting.",
                "האפליקציה הרשמית כוללת פרסומות וידאו של Vungle (1,038 הפניות למחלקות), " +
                    "AdMob ו־Facebook Audience Network. Kav לא פונה לאף אחת מנקודות הקצה הפרסומיות, " +
                    "ולעולם לא מבקשת מיקוד פרסומי.",
            ),
        )
        Absent(
            T("No analytics or attribution", "אין אנליטיקה או ייחוס"),
            T(
                "Braze (~1,100), AppsFlyer (~890), Adjust, " +
                    "Firebase Crashlytics (443) and Facebook SDK (~700) are all absent.",
                "Braze (כ־1,100), AppsFlyer (כ־890), Adjust, " +
                    "Firebase Crashlytics (443) ו־Facebook SDK (כ־700): כולם לא נמצאים כאן.",
            ),
        )
        Absent(
            T("No support chat", "אין צ'אט תמיכה"),
            T("Zendesk (~1,800 references) is not here either.", "גם Zendesk (כ־1,800 הפניות) לא נמצאת כאן."),
        )
        Absent(
            T("No upsell", "אין מכירה נוספת"),
            T(
                "There is no premium tier to be offered, so nothing in this app " +
                    "has a reason to interrupt you.",
                "אין גרסת פרימיום להציע, ולכן לשום דבר באפליקציה הזו אין סיבה להפריע לכם.",
            ),
        )
        Spacer(Modifier.height(K.gap8))
    }
}

@Composable
internal fun LookChoices(inset: Dp = 0.dp, heading: @Composable (String) -> Unit) {
    val ctx = LocalContext.current
    heading(T("look", "מראה"))
    Row(Modifier.padding(horizontal = inset).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        for ((look, name) in listOf(Look.OLED to "OLED", Look.LIGHT to T("Light", "בהיר"), Look.DARK to T("Dark", "כהה"))) {
            Chip(name, K.look == look) { K.applyTheme(look); Prefs.setLook(ctx, look) }
        }
    }
    if (!liquidGlassReady || K.pack != Pack.KAV) return
    heading(T("glass", "זכוכית"))
    Row(Modifier.padding(horizontal = inset).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        Chip(T("Liquid glass", "זכוכית נוזלית"), K.liquid, Modifier.border(1.5.dp, K.accent, RoundedCornerShape(22.dp))) {
            K.liquid = true; Prefs.setLiquidGlass(ctx, true)
        }
        Chip(T("Solid", "אחיד"), !K.liquid) { K.liquid = false; Prefs.setLiquidGlass(ctx, false) }
    }
    Text(
        T("Liquid glass is the one we recommend.", "זכוכית נוזלית היא האפשרות המומלצת."),
        fontSize = 11.sp, color = K.dim, modifier = Modifier.padding(horizontal = inset).padding(start = 2.dp, top = 6.dp),
    )
}

@Composable
private fun LanguageRow(ctx: android.content.Context) {
    Row(
        Modifier.padding(horizontal = K.gap4).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        for (l in Lang.entries) {
            Chip(l.label, T.lang == l) { T.switchTo(l); Prefs.setLang(ctx, l) }
        }
    }
}

@Composable
private fun BackupSection(model: KavModel) {
    val ctx = LocalContext.current
    fun toast(s: String) = android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show()

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(Backup.MIME)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        Backup.write(ctx, uri)
            .onSuccess { toast(T("Backup saved", "הגיבוי נשמר")) }
            .onFailure { toast(T("Couldn't write that file", "לא ניתן היה לכתוב את הקובץ")) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) PendingBackup.uri = uri
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap3),
        verticalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            ActionTile(
                Modifier.weight(1f),
                T("Import", "ייבוא"),
                T("from a .kav file", "מקובץ ‎.kav"),
            ) { open.launch(arrayOf("*/*")) }
            ActionTile(
                Modifier.weight(1f),
                T("Export", "ייצוא"),
                T("to a .kav file", "לקובץ ‎.kav"),
            ) { save.launch(Backup.suggestedName()) }
        }
        Text(
            T(
                "A .kav file holds your saved places, trip history, searches and settings. " +
                    "Importing replaces what is here; the map is not part of it.",
                "קובץ ‎.kav מכיל את המקומות השמורים, היסטוריית הנסיעות, החיפושים וההגדרות שלכם. " +
                    "ייבוא מחליף את מה שנמצא כאן; המפה אינה חלק ממנו.",
            ),
            fontSize = 11.sp, color = K.dim, lineHeight = 16.sp,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp),
        )
    }
}

internal fun importError(e: Throwable): String =
    if (e is Backup.NotABackup) T("That file isn't a Kav backup.", "הקובץ הזה אינו גיבוי של Kav.")
    else T("Couldn't read that file.", "לא ניתן היה לקרוא את הקובץ.")

@Composable
private fun ActionTile(modifier: Modifier, label: String, sub: String, onClick: () -> Unit) {
    Column(
        modifier.panel(14.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = K.gap3, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium)
        Text(sub, fontSize = 11.sp, color = K.dim, modifier = Modifier.padding(top = 2.dp))
    }
}

internal const val COFFEE_URL = "https://www.buymeacoffee.com/Noamm"
internal const val REPO_URL = "https://github.com/${Updates.OWNER}/${Updates.REPO}"

internal fun openLink(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
private fun ShieldGlyph(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = w * .09f
        val shield = Path().apply {
            moveTo(w * .5f, h * .08f)
            lineTo(w * .86f, h * .24f)
            lineTo(w * .86f, h * .52f)
            cubicTo(w * .86f, h * .78f, w * .70f, h * .90f, w * .5f, h * .96f)
            cubicTo(w * .30f, h * .90f, w * .14f, h * .78f, w * .14f, h * .52f)
            lineTo(w * .14f, h * .24f)
            close()
        }
        drawPath(shield, tint, style = Stroke(sw))
        drawCircle(tint, w * .085f, Offset(w * .5f, h * .46f))
        drawLine(tint, Offset(w * .5f, h * .46f), Offset(w * .5f, h * .66f), sw, StrokeCap.Round)
    }
}

@Composable
private fun Group(title: String) {
    if (Mv.on) return Box(Modifier.padding(top = K.gap4, bottom = K.gap2)) {
        MvSection(title.replaceFirstChar { it.titlecase(T.locale) })
    }
    Text(
        title, style = DisplayItalic, fontSize = 12.sp, color = K.dim,
        modifier = Modifier.padding(start = K.gap4, end = K.gap4, top = K.gap5, bottom = K.gap2),
    )
}

@Composable
private fun Absent(title: String, desc: String) {
    Row(
        Modifier.padding(horizontal = K.gap4, vertical = K.gap2).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        Box(
            Modifier.padding(top = 6.dp).width(14.dp).height(1.dp).background(K.borderStrong),
        )
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, color = K.text)
            Text(desc, fontSize = 11.sp, color = K.dim, lineHeight = 16.sp, modifier = Modifier.padding(top = 3.dp))
        }
    }
}



/** Paste-in Google Places key, used instead of the shared relay. Stored only on the phone. */
@Composable
private fun PlacesKeyRow(ctx: android.content.Context, onSet: (Boolean) -> Unit) {
    var saved by remember { mutableStateOf(uk.noammm.kav.Prefs.placesKey(ctx)) }
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = K.gap3).glassSurface(K.rCard)
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { open = !open; draft = "" }
            .padding(K.gap4),
    ) {
        Text(T("Google Places key", "מפתח Google Places"), fontSize = 16.sp, color = K.text)
        Text(
            saved?.let { T("Set (…${it.takeLast(4)}). Businesses come from Google.", "מוגדר (…${it.takeLast(4)}). עסקים מגיעים מ-Google.") }
                ?: T("Optional. Your own key, instead of the shared service.", "לא חובה. מפתח משלכם, במקום השירות המשותף."),
            fontSize = 13.sp, color = K.dim,
        )
        if (open) {
            Spacer(Modifier.height(K.gap3))
            Text(
                T(
                    "Kept only on this phone. Your searches go to Google while it's set; " +
                        "if the key fails or hits its daily quota, search falls back to Moovit.",
                    "נשמר רק בטלפון הזה. כל עוד הוא מוגדר החיפושים נשלחים ל-Google; " +
                        "אם המפתח נכשל או מגיע למכסה היומית, החיפוש חוזר ל-Moovit.",
                ),
                fontSize = 12.sp, color = K.dim,
            )
            Spacer(Modifier.height(K.gap2))
            KavField(draft, { draft = it.trim() }, T("Paste key (AIza…)", "הדביקו מפתח (AIza…)"), Modifier.fillMaxWidth())
            Spacer(Modifier.height(K.gap2))
            Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                Text(
                    T("Save", "שמירה"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    color = if (draft.isNotBlank()) K.onAccent else K.dim,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp))
                        .background(if (draft.isNotBlank()) K.accent else K.surface4)
                        .clickable(enabled = draft.isNotBlank()) {
                            uk.noammm.kav.Prefs.setPlacesKey(ctx, draft)
                            saved = uk.noammm.kav.Prefs.placesKey(ctx); open = false; draft = ""; onSet(saved != null)
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
                if (saved != null) Text(
                    T("Remove key", "הסרת המפתח"), fontSize = 14.sp, color = K.text,
                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(K.surface4)
                        .clickable {
                            uk.noammm.kav.Prefs.setPlacesKey(ctx, null)
                            saved = null; open = false; draft = ""; onSet(false)
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}


/**
 * Which location drives the app during trips: Kav's own (Android's GPS and network providers) or
 * Google's fused location. Both show on the trip map; Google's is the default.
 */
@Composable
private fun LocationSourceRow(ctx: android.content.Context) {
    Column(Modifier.padding(horizontal = K.gap4), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
        Text(T("Main location on trips", "מיקום ראשי בנסיעה"), fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium)
        Text(
            T("Google's (what Google Maps uses, usually about twice as precise) or Kav's own (Android's GPS and " +
                "network, nothing from Google). Both show on the trip map; this one drives the trip.",
                "של Google (מה שגוגל מפות משתמש בו, בדרך כלל מדויק פי שניים בערך) או של Kav (GPS ורשת של אנדרואיד, " +
                "בלי Google). שניהם מוצגים במפת הנסיעה; זה שנבחר מוביל את הנסיעה."),
            fontSize = 12.sp, color = K.dim, lineHeight = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            for (src in uk.noammm.kav.DualGps.Source.entries.reversed()) {
                Chip(src.label, uk.noammm.kav.DualGps.main == src) { uk.noammm.kav.DualGps.setMain(ctx, src) }
            }
        }
        if (!uk.noammm.kav.GoogleGps.available(ctx)) Text(
            T("Google location isn't available on this phone (no Play services), so Kav's own is used.",
                "המיקום של Google לא זמין בטלפון הזה, ולכן משתמשים במיקום של Kav."),
            fontSize = 12.sp, color = K.problem,
        )
    }
}

/**
 * The beta channel: Kav updates itself to beta builds of itself (same app, so places, widgets and
 * settings stay). Off again: experiments and the log stop at once; the next normal release replaces
 * the beta build.
 */
@Composable
private fun BetaChannelRow(model: KavModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val on = uk.noammm.kav.Beta.channel
    Column(Modifier.padding(horizontal = K.gap4), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(T("Beta channel", "ערוץ בטא"), fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium)
                Text(
                    T("Get test builds with new experiments. Same app: your places, widgets and settings stay. " +
                        "While on, the beta sends its full log, including your location, to a private topic for testing.",
                        "קבלו גרסאות ניסיון עם ניסויים חדשים. אותה אפליקציה: המקומות, הווידג׳טים וההגדרות נשארים. " +
                        "כשזה פעיל, הבטא שולחת את היומן המלא, כולל המיקום שלכם, לנושא פרטי לצורך בדיקות."),
                    fontSize = 12.sp, color = K.dim, lineHeight = 16.sp,
                )
            }
            Spacer(Modifier.width(K.gap3))
            androidx.compose.material3.Switch(
                checked = on,
                onCheckedChange = { want ->
                    uk.noammm.kav.Beta.setChannel(ctx, want)
                    // Fetch the build for the channel now rather than at the next background check.
                    model.updateDismissed = false
                    scope.launch { model.checkForUpdate(ctx) }
                    uk.noammm.kav.AutoUpdate.soon(ctx)
                },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = K.accent),
            )
        }
        val note = when {
            on && !uk.noammm.kav.BuildConfig.BETA ->
                T("Getting the beta build: it installs as an update, like any other.", "מורידים את גרסת הבטא: היא מותקנת כעדכון, כמו כל עדכון.")
            !on && uk.noammm.kav.BuildConfig.BETA ->
                T("Experiments are off. The next normal release replaces this beta build.", "הניסויים כבויים. הגרסה הרגילה הבאה תחליף את גרסת הבטא.")
            on -> T("Beta build ", "גרסת בטא ") + uk.noammm.kav.data.Updates.installedVersion(ctx)
            else -> null
        }
        if (note != null) Text(note, fontSize = 12.sp, color = if (on) K.accent else K.dim)
    }
}

/** Kav Beta: the floating button that tells Claude what to change; hidden until it's turned on here. */
@Composable
private fun ClaudeButtonRow(ctx: android.content.Context) {
    val on = uk.noammm.kav.ClaudeFeedback.wanted
    Column(Modifier.fillMaxWidth().padding(horizontal = K.gap3, vertical = K.gap3)) {
        SwitchRow(
            T("Claude button", "כפתור Claude"),
            T(
                "A round ✳ that floats over every screen: tap it, tap the part you mean, and tell Claude what to change.",
                "✳ עגול שצף מעל כל המסכים: מקישים עליו, מקישים על החלק הרצוי וכותבים ל-Claude מה לשנות.",
            ),
            on,
            { uk.noammm.kav.ClaudeFeedback.show(ctx, it) },
        ) { Text("✳", fontSize = 18.sp, color = if (on) K.text else K.dim, fontWeight = FontWeight.Bold) }
    }
}

/**
 * Kav Beta: the live log's secret topic (to copy to whoever is reading it), pausing it, and the
 * remote switches currently in force.
 */
@Composable
private fun BetaSection(ctx: android.content.Context) {
    val b = uk.noammm.kav.Beta
    val topic = remember { b.topic(ctx) }
    val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
    Column(Modifier.padding(horizontal = K.gap4), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
        Text(
            T("Live log", "יומן חי"), fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium,
        )
        Text(
            T("While sharing is on, this beta sends everything it does (its full log, crashes, Moovit requests, screens, " +
                "searches, trips, your location) to a private ntfy.sh topic. Copy its name to whoever reads it.",
                "כשהשיתוף פעיל, הבטא שולחת את כל מה שהיא עושה (היומן המלא, קריסות, בקשות ל-Moovit, מסכים, חיפושים, " +
                "נסיעות, המיקום שלכם) לנושא פרטי ב-ntfy.sh. העתיקו את שמו למי שקורא אותו."),
            fontSize = 12.sp, color = K.dim, lineHeight = 16.sp,
        )
        Text(
            topic, fontSize = 14.sp, color = K.text, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().panel(K.rControl)
                .clickable {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Kav Beta log", topic))
                    android.widget.Toast.makeText(ctx, T("Copied", "הועתק"), android.widget.Toast.LENGTH_SHORT).show()
                }
                .padding(K.gap3),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (b.sharing) T("Sharing", "משתף") else T("Paused", "מושהה"),
                fontSize = 14.sp, color = K.text, modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.Switch(
                checked = b.sharing, onCheckedChange = { b.setSharing(ctx, it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = K.accent),
            )
        }
        Text(
            (if (b.lastSent > 0) T("Last sent ", "נשלח לאחרונה ") + hm.format(java.util.Date(b.lastSent)) else T("Nothing sent yet", "עוד לא נשלח")) +
                " · " + uk.noammm.kav.data.Updates.installedVersion(ctx),
            fontSize = 12.sp, color = K.dim,
        )
        Spacer(Modifier.height(K.gap2))
        Text(T("Switches", "מתגים"), fontSize = 15.sp, color = K.text, fontWeight = FontWeight.Medium)
        Text(
            if (b.flags.isEmpty()) T("None set", "אין") else b.flags.entries.joinToString("\n") { "${it.key}: ${it.value}" },
            fontSize = 13.sp, color = K.muted, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )
        Text(
            if (b.flagsAt > 0) T("Checked ", "נבדק ") + hm.format(java.util.Date(b.flagsAt)) else T("Not checked yet", "עוד לא נבדק"),
            fontSize = 12.sp, color = K.dim,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            Chip(T("Check switches", "בדיקת מתגים"), false) { b.refreshFlags() }
            Chip(T("Send log now", "שליחת היומן"), false) { b.sendNow() }
        }
        Text(
            T("The full log stays on this phone for 7 days. Uploaded files are kept for 3 hours, so upload " +
                "after a trip you want looked at and say so.",
                "היומן המלא נשמר בטלפון 7 ימים. קבצים שהועלו נשמרים 3 שעות, אז העלו אחרי נסיעה שתרצו שייבדק ותגידו."),
            fontSize = 12.sp, color = K.dim, lineHeight = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
            for (h in listOf(3, 24)) Chip(T("Upload last $h h", "העלאת $h שע׳ אחרונות"), false) {
                b.uploadLast(h) { ok ->
                    android.widget.Toast.makeText(ctx, if (ok) T("Uploaded", "הועלה") else T("Upload failed", "ההעלאה נכשלה"),
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
private fun PackChoices(inset: Dp) {
    val ctx = LocalContext.current
    Row(Modifier.padding(horizontal = inset).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        for ((p, name) in listOf(Pack.KAV to "Kav", Pack.GOOGLE to "Google", Pack.MOOVIT to "Moovit")) {
            Chip(name, K.pack == p) {
                if (K.pack == p) return@Chip
                K.pack = p
                Prefs.setPack(ctx, p)
                K.applyTheme(K.look)
                K.liquid = Prefs.liquidGlass(ctx)
                // Each pack brings its own accent; the colour picker below can still change it.
                K.accent = p.accent
                Prefs.setAccent(ctx, p.accent.toArgb())
            }
        }
    }
    Text(
        if (Mv.on) T("Moovit's screens, layouts and colours, with everything Kav adds. Light, dark and OLED work with every pack.",
            "המסכים, הפריסות והצבעים של Moovit, עם כל מה ש-Kav מוסיפה. בהיר, כהה ו-OLED עובדים עם כל ערכה.")
        else T("Colours, corners and surfaces. Light, dark and OLED work with every pack.",
            "צבעים, פינות ומשטחים. בהיר, כהה ו-OLED עובדים עם כל ערכה."),
        fontSize = 11.sp, color = K.dim, modifier = Modifier.padding(horizontal = inset).padding(start = 2.dp, top = 6.dp),
    )
}
