package com.onespot.launcher

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

enum class SearchPlatformKind {
    PLAY_STORE,
    YOUTUBE,
    MAPS,
    SAVE_CONTACT
}

sealed class SearchItem(val id: String, val title: String, val subtitle: String, val score: Int) {
    class SectionHeader(val label: String) :
        SearchItem("hdr_$label", label, "", 0)

    class InstantAnswer(
        val expression: String,
        val result: String,
        val dialNumber: String? = null
    ) : SearchItem("inst_${expression}_$dialNumber", result, expression, 1000)

    class WebQueryItem(
        val queryText: String
    ) : SearchItem("web_$queryText", "Web: $queryText", "Tap for summary & images", 10)

    class OneUiAction(
        val key: String,
        title: String,
        val isActive: Boolean,
        val keywords: String,
        val isRadio: Boolean = false,
        @DrawableRes val iconRes: Int,
        val toggle: suspend (Context, Boolean) -> String,
        score: Int = 0
    ) : SearchItem("act_$key", title, if (isActive) "On" else "Off", score)

    class ContactItem(
        val name: String,
        val number: String,
        val isStarred: Boolean,
        score: Int = 0
    ) : SearchItem("con_${name}_$number", name, number, score)

    class AppItem(
        val label: String,
        val packageName: String,
        val icon: Drawable?,
        score: Int = 0
    ) : SearchItem("app_$packageName", label, packageName, score)

    class FileItem(
        val file: IndexedFile,
        score: Int = 0
    ) : SearchItem("file_${file.id}", file.name, file.formattedMeta, score)

    class PlatformPrompt(
        val kind: SearchPlatformKind,
        title: String,
        subtitle: String,
        val payload: String,
        val badge: String,
        score: Int = 0
    ) : SearchItem("plat_${kind.name}_$payload", title, subtitle, score)
}

private data class ActionSpec(
    val key: String,
    val title: String,
    val keywords: String,
    val isRadio: Boolean = false,
    @DrawableRes val iconRes: Int,
    val readState: (Context) -> Boolean,
    val toggle: suspend (Context, Boolean) -> String
)

object SearchEngine {
    private var cachedApps: List<SearchItem.AppItem> = emptyList()
    private var cachedContacts: List<SearchItem.ContactItem> = emptyList()
    private var cachedFiles: List<IndexedFile> = emptyList()
    @Volatile private var indexed = false
    @Volatile private var lastIndexedAtMs = 0L

    private val optimisticStates = ConcurrentHashMap<String, Pair<Boolean, Long>>()

    fun setOptimisticActionState(key: String, active: Boolean) {
        optimisticStates[key] = active to System.currentTimeMillis()
    }

    private fun resolveActionState(context: Context, spec: ActionSpec): Boolean {
        val optimistic = optimisticStates[spec.key]
        if (optimistic != null && (System.currentTimeMillis() - optimistic.second) < 1_500L) {
            return optimistic.first
        }
        return try {
            spec.readState(context)
        } catch (_: Throwable) {
            false
        }
    }

    private val actionSpecs = listOf(
        ActionSpec(
            key = "dark",
            title = "Dark Mode",
            keywords = "dark mode light night theme",
            iconRes = R.drawable.ic_theme,
            readState = { ctx ->
                (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            },
            toggle = { _, on -> ShizukuBridge.setDarkMode(on) }
        ),
        ActionSpec(
            key = "hz",
            title = "120Hz Smooth",
            keywords = "120hz 60hz refresh smooth motion",
            iconRes = R.drawable.ic_bolt,
            readState = { ctx ->
                Settings.Secure.getInt(ctx.contentResolver, "refresh_rate_mode", 0) != 0
            },
            toggle = { ctx, on -> ShizukuBridge.setRefreshRate(ctx, on) }
        ),
        ActionSpec(
            key = "dim",
            title = "Extra Dim",
            keywords = "extra dim night brightness screen",
            iconRes = R.drawable.ic_dim,
            readState = { ctx ->
                Settings.Secure.getInt(ctx.contentResolver, "reduce_bright_colors_activated", 0) != 0
            },
            toggle = { ctx, on -> ShizukuBridge.setExtraDim(ctx, on) }
        ),
        ActionSpec(
            key = "eye",
            title = "Eye Comfort",
            keywords = "eye comfort blue light shield warm",
            iconRes = R.drawable.ic_eye,
            readState = { ctx ->
                Settings.System.getInt(ctx.contentResolver, "blue_light_filter", 0) != 0
            },
            toggle = { ctx, on -> ShizukuBridge.setEyeComfort(ctx, on) }
        ),
        ActionSpec(
            key = "pwr",
            title = "Power Saving",
            keywords = "power saving battery saver",
            iconRes = R.drawable.ic_battery,
            readState = { ctx ->
                (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
            },
            toggle = { ctx, on -> ShizukuBridge.setPowerSaving(ctx, on) }
        ),
        ActionSpec(
            key = "wifi",
            title = "Wi-Fi",
            keywords = "wifi wireless network",
            isRadio = true,
            iconRes = R.drawable.ic_wifi,
            readState = { ctx ->
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.WIFI_ON, 0) != 0
            },
            toggle = { _, on -> ShizukuBridge.toggleWifi(on) }
        ),
        ActionSpec(
            key = "bt",
            title = "Bluetooth",
            keywords = "bluetooth bt buds audio",
            isRadio = true,
            iconRes = R.drawable.ic_bluetooth,
            readState = { ctx ->
                Settings.Global.getInt(ctx.contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0
            },
            toggle = { _, on -> ShizukuBridge.toggleBluetooth(on) }
        ),
        ActionSpec(
            key = "rot",
            title = "Auto-Rotate",
            keywords = "auto rotate orientation portrait landscape",
            iconRes = R.drawable.ic_rotate,
            readState = { ctx ->
                Settings.System.getInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 0
            },
            toggle = { ctx, on -> ShizukuBridge.setAutoRotate(ctx, on) }
        ),
        ActionSpec(
            key = "dnd",
            title = "Do Not Disturb",
            keywords = "dnd do not disturb mute silent",
            iconRes = R.drawable.ic_dnd,
            readState = { ctx ->
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            },
            toggle = { _, on -> ShizukuBridge.setDnd(on) }
        )
    )

    suspend fun warmUp(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (indexed && !force && (now - lastIndexedAtMs) < 15_000L) return@withContext
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        cachedApps = pm.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                SearchItem.AppItem(
                    label = it.loadLabel(pm).toString(),
                    packageName = it.activityInfo.packageName,
                    icon = it.loadIcon(pm)
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            val contacts = mutableListOf<SearchItem.ContactItem>()
            val seen = HashSet<String>()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                ),
                null, null,
                "${ContactsContract.CommonDataKinds.Phone.STARRED} DESC, ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val num = c.getString(1)?.trim() ?: continue
                    val starred = c.getInt(2) == 1
                    val key = "$name|${num.replace(Regex("\\s+"), "")}"
                    if (seen.add(key)) {
                        contacts.add(SearchItem.ContactItem(name, num, starred))
                    }
                }
            }
            cachedContacts = contacts
        }
        cachedFiles = FileIndexer.indexFiles(context)
        lastIndexedAtMs = System.currentTimeMillis()
        indexed = true
    }

    fun query(context: Context, raw: String, isLocked: Boolean): List<SearchItem> {
        val q = raw.trim()
        val appCols = OneSpotPrefs.getAppColumns(context)
        val lockContactsMode = OneSpotPrefs.getLockscreenContactsMode(context)
        val allowLockApps = OneSpotPrefs.isLockscreenShowApps(context)
        val allowLockActions = OneSpotPrefs.isLockscreenShowActions(context)
        val allowLockCalc = OneSpotPrefs.isLockscreenCalculator(context)
        val allowLockDial = OneSpotPrefs.isLockscreenNumericDial(context)
        val allowLockWeb = OneSpotPrefs.isLockscreenWebSearch(context)
        val allowLockFiles = OneSpotPrefs.isLockscreenShowFiles(context)

        fun isContactAllowed(c: SearchItem.ContactItem): Boolean {
            if (!isLocked) return true
            return when (lockContactsMode) {
                LockscreenContactsMode.STARRED -> c.isStarred
                LockscreenContactsMode.ALL -> true
                LockscreenContactsMode.HIDDEN -> false
            }
        }

        val actionsAllowed = !isLocked || allowLockActions
        val appsAllowed = !isLocked || allowLockApps

        fun toActionItem(spec: ActionSpec, score: Int = 0): SearchItem.OneUiAction {
            val active = resolveActionState(context, spec)
            return SearchItem.OneUiAction(
                key = spec.key,
                title = spec.title,
                isActive = active,
                keywords = spec.keywords,
                isRadio = spec.isRadio,
                iconRes = spec.iconRes,
                toggle = spec.toggle,
                score = score
            )
        }

        if (q.isEmpty()) {
            if (!OneSpotPrefs.isShowSuggestions(context)) return emptyList()
            val out = mutableListOf<SearchItem>()

            val apps = if (appsAllowed) cachedApps.take(appCols * 2) else emptyList()
            val contacts = cachedContacts.filter(::isContactAllowed).take(4)
            val actions = if (actionsAllowed) actionSpecs.take(6).map { toActionItem(it) } else emptyList()

            if (apps.isNotEmpty()) {
                out.add(SearchItem.SectionHeader("APPS"))
                out.addAll(apps)
            }
            if (contacts.isNotEmpty()) {
                out.add(SearchItem.SectionHeader(if (isLocked && lockContactsMode == LockscreenContactsMode.STARRED) "STARRED CONTACTS" else "CONTACTS"))
                out.addAll(contacts)
            }
            if (actions.isNotEmpty()) {
                out.add(SearchItem.SectionHeader("ONE UI ACTIONS"))
                out.addAll(actions)
            }
            return out
        }

        val isCallPrefix = q.startsWith("call ", ignoreCase = true)
        val cleanQuery = q.replaceFirst(Regex("^call\\s+", RegexOption.IGNORE_CASE), "").trim().lowercase()

        val apps = if (appsAllowed) {
            cachedApps.asSequence()
                .mapNotNull { app ->
                    val s = fuzzyScore(app.label, cleanQuery)
                    if (s > 0) SearchItem.AppItem(app.label, app.packageName, app.icon, s) else null
                }
                .sortedByDescending { it.score }
                .take(appCols * 2)
                .toList()
        } else emptyList()

        val contacts = cachedContacts.asSequence()
            .filter(::isContactAllowed)
            .mapNotNull { c ->
                val s = fuzzyScore(c.name, cleanQuery)
                val bonus = if (isCallPrefix) 120 else 0
                if (s > 0) SearchItem.ContactItem(c.name, c.number, c.isStarred, s + bonus) else null
            }
            .sortedByDescending { it.score }
            .take(4)
            .toList()

        val actions = if (actionsAllowed) {
            actionSpecs.asSequence()
                .mapNotNull { spec ->
                    val s = maxOf(fuzzyScore(spec.title, cleanQuery), fuzzyScore(spec.keywords, cleanQuery))
                    if (s > 0) toActionItem(spec, s) else null
                }
                .sortedByDescending { it.score }
                .take(4)
                .toList()
        } else emptyList()

        val files = if (!isLocked || allowLockFiles) {
            cachedFiles.asSequence()
                .mapNotNull { f ->
                    val s = fuzzyScore(f.name, cleanQuery)
                    if (s > 0) SearchItem.FileItem(f, s) else null
                }
                .sortedByDescending { it.score }
                .take(4)
                .toList()
        } else emptyList()

        val instantItems = mutableListOf<SearchItem.InstantAnswer>()
        val platformPrompts = mutableListOf<SearchItem.PlatformPrompt>()
        if (!isLocked || allowLockCalc) {
            evalQuickUtility(q)?.let { instantItems.add(it) }
        }
        val digitsOnly = q.replace(Regex("[\\s-]"), "")
        val isPureNumber = digitsOnly.matches(Regex("^[+*#0-9]+$"))
        if ((!isLocked || allowLockDial) && digitsOnly.matches(Regex("^[+*#0-9]{3,16}$"))) {
            instantItems.add(
                SearchItem.InstantAnswer(
                    expression = "Direct Call",
                    result = "Call $q",
                    dialNumber = digitsOnly
                )
            )
            platformPrompts.add(
                SearchItem.PlatformPrompt(
                    kind = SearchPlatformKind.SAVE_CONTACT,
                    title = "Save to Contacts",
                    subtitle = q,
                    payload = digitsOnly,
                    badge = "SAVE",
                    score = 850
                )
            )
        }

        val out = mutableListOf<SearchItem>()
        if (apps.isNotEmpty()) {
            out.add(SearchItem.SectionHeader("APPS"))
            out.addAll(apps)
        }
        if (contacts.isNotEmpty()) {
            out.add(SearchItem.SectionHeader("CONTACTS"))
            out.addAll(contacts)
        }
        if (actions.isNotEmpty()) {
            out.add(SearchItem.SectionHeader("ONE UI ACTIONS"))
            out.addAll(actions)
        }
        if (files.isNotEmpty()) {
            out.add(SearchItem.SectionHeader("FILES & PHOTOS"))
            out.addAll(files)
        }
        if (instantItems.isNotEmpty()) {
            out.addAll(instantItems)
        }

        if (q.length >= 2 && !isPureNumber && evalQuickUtility(q) == null) {
            val rankedPlatforms = buildPlatformPrompts(q, appsEmpty = apps.isEmpty())
            platformPrompts.addAll(rankedPlatforms)
        }

        if (platformPrompts.isNotEmpty()) {
            out.add(
                SearchItem.SectionHeader(
                    if (isPureNumber) "NUMBER ACTIONS" else "SEARCH ON"
                )
            )
            out.addAll(platformPrompts)
        }

        val webAllowed = !isLocked || allowLockWeb
        if (webAllowed && q.length >= 2 && !isPureNumber) {
            out.add(SearchItem.SectionHeader("WEB RESULTS"))
            out.add(SearchItem.WebQueryItem(q))
        }
        return out
    }

    private fun buildPlatformPrompts(query: String, appsEmpty: Boolean): List<SearchItem.PlatformPrompt> {
        val lower = query.lowercase()
        val addressHints = listOf(
            "road", "rd", "street", "st ", "avenue", "ave", "lane", "sector", "phase",
            "block", "nagar", "colony", "market", "mall", "airport", "station",
            "hospital", "hotel", "cafe", "restaurant", "near", "nearby", "directions", "pin"
        )
        val videoHints = listOf(
            "channel", "video", "podcast", "song", "music", "lyrics", "trailer",
            "episode", "review", "vlog", "shorts", "tutorial", "reaction", "live", "yt"
        )

        val looksAddress = addressHints.any { lower.contains(it) } ||
            Regex("""\b\d{5,6}\b""").containsMatchIn(lower) ||
            Regex("""^\d+\s+[a-z]{3,}""").containsMatchIn(lower)

        val looksVideo = lower.startsWith("@") || videoHints.any { lower.contains(it) }

        val playScore = if (appsEmpty) 320 else 140
        val mapsScore = if (looksAddress) 340 else 130
        val ytScore = if (looksVideo) 340 else 135

        return listOf(
            SearchItem.PlatformPrompt(
                kind = SearchPlatformKind.PLAY_STORE,
                title = if (appsEmpty) "Install \"$query\"" else "Play Store",
                subtitle = "Search Google Play Store",
                payload = query,
                badge = "GET",
                score = playScore
            ),
            SearchItem.PlatformPrompt(
                kind = SearchPlatformKind.YOUTUBE,
                title = "YouTube",
                subtitle = "Search videos & channels",
                payload = query,
                badge = "WATCH",
                score = ytScore
            ),
            SearchItem.PlatformPrompt(
                kind = SearchPlatformKind.MAPS,
                title = "Google Maps",
                subtitle = "Find place or address",
                payload = query,
                badge = "GO",
                score = mapsScore
            )
        ).sortedByDescending { it.score }
    }

    private fun fuzzyScore(target: String, query: String): Int {
        if (query.isEmpty()) return 0
        val t = target.lowercase()
        if (t == query) return 500
        if (t.startsWith(query)) return 400 - (t.length - query.length)
        if (t.contains(" $query")) return 320
        if (t.contains(query)) return 240
        val tokens = query.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size > 1 && tokens.all { t.contains(it) }) return 260
        var qi = 0
        for (ch in t) {
            if (ch == query[qi]) {
                qi++
                if (qi == query.length) return 150
            }
        }
        return 0
    }

    private fun evalQuickUtility(input: String): SearchItem.InstantAnswer? {
        val unitRegex = Regex(
            """^(-?\d+(?:\.\d+)?)\s*(kg|lbs|lb|cm|in|km|mi|c|f)\s*(?:to|in)\s*(kg|lbs|lb|cm|in|km|mi|c|f)$""",
            RegexOption.IGNORE_CASE
        )
        unitRegex.matchEntire(input)?.let { m ->
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            val from = m.groupValues[2].lowercase()
            val to = m.groupValues[3].lowercase()
            val converted = when ("$from->$to") {
                "kg->lbs", "kg->lb" -> v * 2.20462
                "lbs->kg", "lb->kg" -> v / 2.20462
                "cm->in" -> v / 2.54
                "in->cm" -> v * 2.54
                "km->mi" -> v * 0.621371
                "mi->km" -> v / 0.621371
                "c->f" -> (v * 9.0 / 5.0) + 32.0
                "f->c" -> (v - 32.0) * 5.0 / 9.0
                else -> null
            } ?: return null
            val fmt = DecimalFormat("#.##").format(converted)
            return SearchItem.InstantAnswer("$v $from", "$fmt $to")
        }

        val normalized = input.replace('×', '*').replace('÷', '/')
        if (!normalized.any { it in "+-*/^()" } || !normalized.any { it.isDigit() }) return null
        return try {
            val res = MiniMathParser(normalized).parse()
            if (!res.isFinite()) return null
            val fmt = DecimalFormat("#.####").format(res)
            SearchItem.InstantAnswer(input, "= $fmt")
        } catch (_: Exception) {
            null
        }
    }

    private class MiniMathParser(private val s: String) {
        private var pos = -1
        private var ch = 0
        private fun nextChar() { ch = if (++pos < s.length) s[pos].code else -1 }
        private fun eat(c: Int): Boolean {
            while (ch == ' '.code) nextChar()
            if (ch == c) { nextChar(); return true }
            return false
        }
        fun parse(): Double {
            nextChar()
            val x = parseExpression()
            if (pos < s.length) throw IllegalArgumentException()
            return x
        }
        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    eat('+'.code) -> x + parseTerm()
                    eat('-'.code) -> x - parseTerm()
                    else -> return x
                }
            }
        }
        private fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                x = when {
                    eat('*'.code) -> x * parseFactor()
                    eat('/'.code) -> x / parseFactor()
                    else -> return x
                }
            }
        }
        private fun parseFactor(): Double {
            if (eat('+'.code)) return parseFactor()
            if (eat('-'.code)) return -parseFactor()
            var x: Double
            val start = pos
            if (eat('('.code)) {
                x = parseExpression()
                if (!eat(')'.code)) throw IllegalArgumentException()
            } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                x = s.substring(start, pos).toDouble()
            } else throw IllegalArgumentException()
            if (eat('^'.code)) x = x.pow(parseFactor())
            return x
        }
    }
}
