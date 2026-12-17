package com.onespot.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.onespot.launcher.databinding.ActivitySettingsBinding
import rikka.shizuku.Shizuku

class SettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FORCE_SETTINGS = "force_settings"
    }

    private lateinit var b: ActivitySettingsBinding

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            ShizukuBridge.ensureBound()
        }
        refreshStatuses()
    }

    private val runtimePermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatuses()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val forceSettings = intent.getBooleanExtra(EXTRA_FORCE_SETTINGS, false)
        if (!forceSettings && OneSpotPrefs.isLauncherOpensSearch(this)) {
            startActivity(Intent(this, SpotlightActivity::class.java).apply {
                action = "com.onespot.launcher.ACTION_SPOTLIGHT"
            })
            finish()
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        val density = resources.displayMetrics.density
        val padH = (18 * density).toInt()
        val padTop = (18 * density).toInt()
        val padBottom = (36 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(b.settingsContent) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                left = padH + sys.left,
                top = padTop + sys.top,
                right = padH + sys.right,
                bottom = padBottom + sys.bottom
            )
            insets
        }

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {
        }

        bindActions()
        renderAllSettings()
        refreshStatuses()
    }

    override fun onResume() {
        super.onResume()
        renderAllSettings()
        refreshStatuses()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun bindActions() {
        b.btnTestSpotlight.setOnClickListener {
            startActivity(Intent(this, SpotlightActivity::class.java).apply {
                action = "com.onespot.launcher.ACTION_SPOTLIGHT"
            })
        }

        b.btnShizukuAction.setOnClickListener {
            try {
                if (Shizuku.pingBinder()) {
                    if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                        ShizukuBridge.ensureBound()
                        Toast.makeText(this, "Shizuku is active and bound", Toast.LENGTH_SHORT).show()
                    } else {
                        Shizuku.requestPermission(1001)
                    }
                } else {
                    val launchShizuku = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    if (launchShizuku != null) {
                        startActivity(launchShizuku)
                    } else {
                        Toast.makeText(this, "Shizuku is not running or not installed", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Throwable) {
                Toast.makeText(this, "Shizuku error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        b.btnGrantPerms.setOnClickListener {
            val needed = buildList {
                if (ContextCompat.checkSelfPermission(this@SettingsActivity, Manifest.permission.READ_CONTACTS)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.READ_CONTACTS)
                if (ContextCompat.checkSelfPermission(this@SettingsActivity, Manifest.permission.CALL_PHONE)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.CALL_PHONE)
            }
            if (needed.isEmpty()) {
                Toast.makeText(this, "Contacts & Call permissions granted", Toast.LENGTH_SHORT).show()
            } else {
                runtimePermsLauncher.launch(needed.toTypedArray())
            }
        }

        b.rowBatterySettings.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
            )
        }

        b.btnFilesAccess.setOnClickListener {
            if (Environment.isExternalStorageManager()) {
                Toast.makeText(this, "All Files & Photos access enabled", Toast.LENGTH_SHORT).show()
            } else {
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.fromParts("package", packageName, null)
                        }
                    )
                } catch (_: Throwable) {
                    val mediaPerms = if (Build.VERSION.SDK_INT >= 33) {
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_AUDIO
                        )
                    } else {
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                    runtimePermsLauncher.launch(mediaPerms)
                }
            }
        }

        b.btnPinShortcut.setOnClickListener {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
                Toast.makeText(this, "Launcher does not support pinned shortcuts", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val launchIntent = Intent(this, SpotlightActivity::class.java).apply {
                action = "com.onespot.launcher.ACTION_SPOTLIGHT"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val shortcut = ShortcutInfoCompat.Builder(this, "onespot_search_pinned")
                .setShortLabel("OneSpot Search")
                .setLongLabel("Open OneSpot Spotlight")
                .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(launchIntent)
                .build()
            ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
        }

        b.btnSetAssistant.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        }

        b.pillLauncherMode.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLauncherOpensSearch(this, !OneSpotPrefs.isLauncherOpensSearch(this))
            renderAllSettings()
        }

        b.tileAllowLockscreen.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setAllowOnLockscreen(this, !OneSpotPrefs.isAllowOnLockscreen(this))
            renderAllSettings()
        }
        b.tileLockDirectCall.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenDirectCall(this, !OneSpotPrefs.isLockscreenDirectCall(this))
            renderAllSettings()
        }
        b.tileLockNumericDial.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenNumericDial(this, !OneSpotPrefs.isLockscreenNumericDial(this))
            renderAllSettings()
        }
        b.tileLockShowActions.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenShowActions(this, !OneSpotPrefs.isLockscreenShowActions(this))
            renderAllSettings()
        }
        b.tileLockShowApps.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenShowApps(this, !OneSpotPrefs.isLockscreenShowApps(this))
            renderAllSettings()
        }
        b.tileLockCalc.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenCalculator(this, !OneSpotPrefs.isLockscreenCalculator(this))
            renderAllSettings()
        }
        b.tileLockRadioOff.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenAllowRadioOff(this, !OneSpotPrefs.isLockscreenAllowRadioOff(this))
            renderAllSettings()
        }
        b.tileLockWebSearch.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenWebSearch(this, !OneSpotPrefs.isLockscreenWebSearch(this))
            renderAllSettings()
        }
        b.tileLockShowFiles.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setLockscreenShowFiles(this, !OneSpotPrefs.isLockscreenShowFiles(this))
            renderAllSettings()
        }

        b.pillContactsStarred.setOnClickListener {
            OneSpotPrefs.setLockscreenContactsMode(this, LockscreenContactsMode.STARRED)
            renderAllSettings()
        }
        b.pillContactsAll.setOnClickListener {
            OneSpotPrefs.setLockscreenContactsMode(this, LockscreenContactsMode.ALL)
            renderAllSettings()
        }
        b.pillContactsHidden.setOnClickListener {
            OneSpotPrefs.setLockscreenContactsMode(this, LockscreenContactsMode.HIDDEN)
            renderAllSettings()
        }

        b.pillStyleGlass.setOnClickListener {
            OneSpotPrefs.setSurfaceStyle(this, SurfaceStyle.LIQUID_GLASS)
            renderAllSettings()
        }
        b.pillStyleSolid.setOnClickListener {
            OneSpotPrefs.setSurfaceStyle(this, SurfaceStyle.SOLID_ONEUI)
            renderAllSettings()
        }

        b.pillCols4.setOnClickListener {
            OneSpotPrefs.setAppColumns(this, 4)
            renderAllSettings()
        }
        b.pillCols5.setOnClickListener {
            OneSpotPrefs.setAppColumns(this, 5)
            renderAllSettings()
        }

        b.tileAutoKeyboard.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setAutoOpenKeyboard(this, !OneSpotPrefs.isAutoOpenKeyboard(this))
            renderAllSettings()
        }
        b.tileShowSuggestions.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            OneSpotPrefs.setShowSuggestions(this, !OneSpotPrefs.isShowSuggestions(this))
            renderAllSettings()
        }
    }

    private fun renderAllSettings() {
        val launcherSearch = OneSpotPrefs.isLauncherOpensSearch(this)
        b.pillLauncherMode.setBackgroundResource(
            if (launcherSearch) R.drawable.bg_gradient_cyan_violet else R.drawable.bg_midnight_pill_inactive
        )
        b.tvLauncherModeBadge.text = if (launcherSearch) "ON" else "OFF"
        b.tvLauncherModeBadge.setTextColor(Color.parseColor(if (launcherSearch) "#FFFFFF" else "#8A99B8"))

        val allowLock = OneSpotPrefs.isAllowOnLockscreen(this)
        val directCall = OneSpotPrefs.isLockscreenDirectCall(this)
        val numericDial = OneSpotPrefs.isLockscreenNumericDial(this)
        val showActions = OneSpotPrefs.isLockscreenShowActions(this)
        val showApps = OneSpotPrefs.isLockscreenShowApps(this)
        val calc = OneSpotPrefs.isLockscreenCalculator(this)
        val radioOff = OneSpotPrefs.isLockscreenAllowRadioOff(this)
        val webSearch = OneSpotPrefs.isLockscreenWebSearch(this)
        val showFiles = OneSpotPrefs.isLockscreenShowFiles(this)

        renderFeatureTile(b.iconAllowLockscreen, b.checkAllowLockscreen, allowLock)
        renderFeatureTile(b.iconLockDirectCall, b.checkLockDirectCall, directCall)
        renderFeatureTile(b.iconLockNumericDial, b.checkLockNumericDial, numericDial)
        renderFeatureTile(b.iconLockShowActions, b.checkLockShowActions, showActions)
        renderFeatureTile(b.iconLockShowApps, b.checkLockShowApps, showApps)
        renderFeatureTile(b.iconLockCalc, b.checkLockCalc, calc)

        b.tvLockWebBadge.text = if (webSearch) "ON" else "OFF"
        b.tvLockWebBadge.setBackgroundResource(
            if (webSearch) R.drawable.bg_green_pill else R.drawable.bg_midnight_inner_tile
        )
        b.tvLockWebBadge.setTextColor(Color.parseColor(if (webSearch) "#FFFFFF" else "#8A99B8"))

        b.tvLockFilesBadge.text = if (showFiles) "ON" else "OFF"
        b.tvLockFilesBadge.setBackgroundResource(
            if (showFiles) R.drawable.bg_green_pill else R.drawable.bg_midnight_inner_tile
        )
        b.tvLockFilesBadge.setTextColor(Color.parseColor(if (showFiles) "#FFFFFF" else "#8A99B8"))

        b.tvLockRadioOffBadge.text = if (radioOff) "ALLOWED" else "LOCKED"
        b.tvLockRadioOffBadge.setBackgroundResource(
            if (radioOff) R.drawable.bg_green_pill else R.drawable.bg_midnight_inner_tile
        )
        b.tvLockRadioOffBadge.setTextColor(Color.parseColor(if (radioOff) "#FFFFFF" else "#8A99B8"))

        val enabledCount = listOf(allowLock, directCall, numericDial, showActions, showApps, calc, webSearch, showFiles, radioOff).count { it }
        val pct = (enabledCount * 100) / 9
        b.tvLockProgressPct.text = "$pct%"
        b.lockProgressTrack.post {
            val w = b.lockProgressTrack.width
            if (w > 0) {
                val lp = b.lockProgressFill.layoutParams
                lp.width = ((w * pct) / 100).coerceAtLeast((16 * resources.displayMetrics.density).toInt())
                b.lockProgressFill.layoutParams = lp
            }
        }

        val contactsMode = OneSpotPrefs.getLockscreenContactsMode(this)
        renderPillChoice(b.pillContactsStarred, contactsMode == LockscreenContactsMode.STARRED)
        renderPillChoice(b.pillContactsAll, contactsMode == LockscreenContactsMode.ALL)
        renderPillChoice(b.pillContactsHidden, contactsMode == LockscreenContactsMode.HIDDEN)

        val style = OneSpotPrefs.getSurfaceStyle(this)
        renderPillChoice(b.pillStyleGlass, style == SurfaceStyle.LIQUID_GLASS)
        renderPillChoice(b.pillStyleSolid, style == SurfaceStyle.SOLID_ONEUI)

        val cols = OneSpotPrefs.getAppColumns(this)
        renderPillChoice(b.pillCols4, cols == 4)
        renderPillChoice(b.pillCols5, cols == 5)

        renderBadgeToggle(b.badgeAutoKeyboard, OneSpotPrefs.isAutoOpenKeyboard(this))
        renderBadgeToggle(b.badgeShowSuggestions, OneSpotPrefs.isShowSuggestions(this))
    }

    private fun renderFeatureTile(icon: ImageView, check: ImageView, enabled: Boolean) {
        icon.setBackgroundResource(
            if (enabled) R.drawable.bg_gradient_squircle else R.drawable.bg_slate_squircle
        )
        check.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
    }

    private fun renderPillChoice(pill: TextView, selected: Boolean) {
        pill.setBackgroundResource(
            if (selected) R.drawable.bg_gradient_cyan_violet else R.drawable.bg_midnight_pill_inactive
        )
        pill.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#C9D6EE"))
    }

    private fun renderBadgeToggle(badge: TextView, enabled: Boolean) {
        badge.text = if (enabled) "Active" else "Off"
        badge.setBackgroundResource(
            if (enabled) R.drawable.bg_green_pill else R.drawable.bg_midnight_pill_inactive
        )
        badge.setTextColor(Color.parseColor(if (enabled) "#FFFFFF" else "#8A99B8"))
    }

    private fun refreshStatuses() {
        val shizukuRunning = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        val shizukuGranted = shizukuRunning && try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

        when {
            shizukuGranted -> {
                b.tvShizukuValue.text = "Active"
                b.tvShizukuValue.setTextColor(Color.parseColor("#28D57C"))
                b.tvShizukuSub.text = "Shizuku Ready"
                b.dotHeroStatus.visibility = View.VISIBLE
            }
            shizukuRunning -> {
                b.tvShizukuValue.text = "Grant"
                b.tvShizukuValue.setTextColor(Color.parseColor("#24C8FF"))
                b.tvShizukuSub.text = "Tap to Authorize"
                b.dotHeroStatus.visibility = View.INVISIBLE
            }
            else -> {
                b.tvShizukuValue.text = "Off"
                b.tvShizukuValue.setTextColor(Color.parseColor("#FFFFFF"))
                b.tvShizukuSub.text = "Tap to Open"
                b.dotHeroStatus.visibility = View.INVISIBLE
            }
        }

        val hasContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED
        val hasCall = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) ==
            PackageManager.PERMISSION_GRANTED

        when {
            hasContacts && hasCall -> {
                b.tvPermsValue.text = "Ready"
                b.tvPermsValue.setTextColor(Color.parseColor("#28D57C"))
                b.tvPermsSub.text = "Contacts & Call"
            }
            hasContacts -> {
                b.tvPermsValue.text = "Partial"
                b.tvPermsValue.setTextColor(Color.parseColor("#24C8FF"))
                b.tvPermsSub.text = "Tap for Call Perm"
            }
            else -> {
                b.tvPermsValue.text = "Grant"
                b.tvPermsValue.setTextColor(Color.parseColor("#FFFFFF"))
                b.tvPermsSub.text = "Tap to Allow"
            }
        }

        val allFiles = Environment.isExternalStorageManager()
        val anyMedia = FileIndexer.hasAnyFileAccess(this)
        when {
            allFiles -> {
                b.btnFilesAccess.text = "Files ✓"
                b.btnFilesAccess.setBackgroundResource(R.drawable.bg_green_pill)
                b.btnFilesAccess.setTextColor(Color.WHITE)
            }
            anyMedia -> {
                b.btnFilesAccess.text = "Media"
                b.btnFilesAccess.setBackgroundResource(R.drawable.bg_midnight_pill_inactive)
                b.btnFilesAccess.setTextColor(Color.parseColor("#24C8FF"))
            }
            else -> {
                b.btnFilesAccess.text = "Files"
                b.btnFilesAccess.setBackgroundResource(R.drawable.bg_midnight_pill_inactive)
                b.btnFilesAccess.setTextColor(Color.parseColor("#D9E4F7"))
            }
        }
    }
}
