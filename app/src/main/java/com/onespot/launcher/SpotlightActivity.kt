package com.onespot.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.onespot.launcher.databinding.ActivitySpotlightBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.net.URLEncoder

class SpotlightActivity : AppCompatActivity() {

    private lateinit var b: ActivitySpotlightBinding
    private lateinit var adapter: ResultAdapter
    private lateinit var gridLayoutManager: GridLayoutManager
    private var isLocked = false
    private var currentAppCols = 4
    private var webFetchJob: Job? = null
    private var shortcutsJob: Job? = null
    private var activeWebUrl: String? = null

    private val fluidEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                ShizukuBridge.ensureBound()
            }
            updateStatusBadge()
        }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (ShizukuBridge.isShizukuReady()) {
            ShizukuBridge.ensureBound()
        }
        runOnUiThread { updateStatusBadge() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { updateStatusBadge() }
    }

    private val runtimePermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { it }) {
            lifecycleScope.launch {
                SearchEngine.warmUp(applicationContext, force = true)
                refreshResults(b.etSearch.text?.toString().orEmpty())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        refreshLockState()
        val allowLockscreen = OneSpotPrefs.isAllowOnLockscreen(this)
        setShowWhenLocked(allowLockscreen)
        setTurnScreenOn(allowLockscreen)
        if (isLocked && !allowLockscreen) {
            finish()
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivitySpotlightBinding.inflate(layoutInflater)
        setContentView(b.root)

        applySurfaceTheme()

        val density = resources.displayMetrics.density
        val baseHoriz = (14 * density).toInt()
        val baseBottom = (14 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(b.bottomContainer) { v, insets ->
            val barsAndIme = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.updatePadding(
                left = baseHoriz + barsAndIme.left,
                top = barsAndIme.top,
                right = baseHoriz + barsAndIme.right,
                bottom = baseBottom + barsAndIme.bottom
            )
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    b.contactActionsCard.visibility == View.VISIBLE -> hideContactSheet()
                    b.appShortcutsCard.visibility == View.VISIBLE -> hideShortcutsCard()
                    b.webSummaryCard.visibility == View.VISIBLE -> hideWebCard()
                    else -> dismissSmoothly()
                }
            }
        })

        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        checkShizukuAndPermissions()

        adapter = ResultAdapter(
            onClick = { handleItemClick(it) },
            onLongClick = { handleItemLongClick(it) }
        )

        setupGridLayoutManager()
        b.rvResults.adapter = adapter
        b.rvResults.itemAnimator = null

        val emptyTapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (b.rvResults.findChildViewUnder(e.x, e.y) == null) {
                    dismissSmoothly()
                    return true
                }
                return false
            }
        })
        b.rvResults.setOnTouchListener { _, event ->
            emptyTapDetector.onTouchEvent(event)
            false
        }

        val handleOutsideTap = {
            when {
                b.contactActionsCard.visibility == View.VISIBLE -> hideContactSheet()
                b.appShortcutsCard.visibility == View.VISIBLE -> hideShortcutsCard()
                b.webSummaryCard.visibility == View.VISIBLE -> hideWebCard()
                else -> dismissSmoothly()
            }
        }
        b.resultsContainer.setOnClickListener { handleOutsideTap() }
        b.rootScrim.setOnClickListener { handleOutsideTap() }

        b.btnCloseWeb.setOnClickListener { hideWebCard() }
        b.btnCloseShortcuts.setOnClickListener { hideShortcutsCard() }
        b.btnCloseContactSheet.setOnClickListener { hideContactSheet() }

        b.btnWebOpenFull.setOnClickListener {
            val url = activeWebUrl ?: return@setOnClickListener
            launchAfterUnlockIfNeeded {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                finish()
            }
        }

        b.btnClear.setOnClickListener {
            hideOverlays()
            b.etSearch.setText("")
            b.etSearch.requestFocus()
        }

        b.btnSettings.setOnClickListener {
            startActivity(
                Intent(this, SettingsActivity::class.java).apply {
                    putExtra(SettingsActivity.EXTRA_FORCE_SETTINGS, true)
                }
            )
            finish()
        }

        b.etSearch.doAfterTextChanged { text ->
            val q = text?.toString().orEmpty()
            b.btnClear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            hideOverlays()
            refreshResults(q)
        }

        b.etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO) {
                val top = adapter.currentList
                    .filter { it !is SearchItem.SectionHeader }
                    .maxByOrNull { it.score }
                top?.let { handleItemClick(it) }
                true
            } else {
                false
            }
        }

        updateStatusBadge()

        lifecycleScope.launch {
            SearchEngine.warmUp(applicationContext)
            refreshResults(b.etSearch.text?.toString().orEmpty())
        }

        animateEntrance()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshLockState()
        val allowLockscreen = OneSpotPrefs.isAllowOnLockscreen(this)
        setShowWhenLocked(allowLockscreen)
        setTurnScreenOn(allowLockscreen)
        if (isLocked && !allowLockscreen) {
            finish()
            return
        }

        hideOverlays()
        applySurfaceTheme()
        setupGridLayoutManager()
        checkShizukuAndPermissions()
        updateStatusBadge()
        b.etSearch.setText("")
        lifecycleScope.launch {
            SearchEngine.warmUp(applicationContext)
            refreshResults(b.etSearch.text?.toString().orEmpty())
        }
        animateEntrance()
    }

    override fun onResume() {
        super.onResume()
        refreshLockState()
        applySurfaceTheme()
        setupGridLayoutManager()
        updateStatusBadge()
        refreshResults(b.etSearch.text?.toString().orEmpty())
    }

    private fun setupGridLayoutManager() {
        currentAppCols = OneSpotPrefs.getAppColumns(this)
        val totalSpan = if (currentAppCols == 5) 10 else 4
        if (!::gridLayoutManager.isInitialized || gridLayoutManager.spanCount != totalSpan) {
            gridLayoutManager = GridLayoutManager(this, totalSpan)
            gridLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    if (position !in 0 until adapter.itemCount) return totalSpan
                    return when (adapter.getItemViewType(position)) {
                        ResultAdapter.TYPE_APP -> if (currentAppCols == 5) 2 else 1
                        ResultAdapter.TYPE_CONTACT,
                        ResultAdapter.TYPE_ACTION,
                        ResultAdapter.TYPE_FILE -> totalSpan / 2
                        else -> totalSpan
                    }
                }
            }
            b.rvResults.layoutManager = gridLayoutManager
        }
    }

    private fun refreshLockState() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        isLocked = km.isKeyguardLocked
    }

    private fun applySurfaceTheme() {
        val style = OneSpotPrefs.getSurfaceStyle(this)
        if (::adapter.isInitialized) {
            adapter.surfaceStyle = style
        }
        b.btnSettings.visibility = if (isLocked) View.GONE else View.VISIBLE

        val crossBlurEnabled = try {
            windowManager.isCrossWindowBlurEnabled
        } catch (_: Throwable) {
            false
        }

        if (style == SurfaceStyle.SOLID_ONEUI) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.setBackgroundBlurRadius(0)
            window.attributes = window.attributes.apply {
                blurBehindRadius = 0
                dimAmount = 0.72f
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            b.rootScrim.setBackgroundColor(Color.parseColor("#CC070912"))
            b.rvResults.setBackgroundResource(R.drawable.bg_midnight_sheet_solid)
            b.webSummaryCard.setBackgroundResource(R.drawable.bg_midnight_sheet_solid)
            b.appShortcutsCard.setBackgroundResource(R.drawable.bg_midnight_sheet_solid)
            b.contactActionsCard.setBackgroundResource(R.drawable.bg_midnight_sheet_solid)
            b.searchPill.setBackgroundResource(R.drawable.bg_solid_pill)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND or WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setBackgroundBlurRadius(80)
            window.attributes = window.attributes.apply {
                blurBehindRadius = 80
                dimAmount = 0.45f
            }
            val scrimColor = if (crossBlurEnabled) "#8A070912" else "#DB070912"
            b.rootScrim.setBackgroundColor(Color.parseColor(scrimColor))
            b.rvResults.setBackgroundResource(R.drawable.bg_midnight_sheet_glass)
            b.webSummaryCard.setBackgroundResource(R.drawable.bg_midnight_sheet_glass)
            b.appShortcutsCard.setBackgroundResource(R.drawable.bg_midnight_sheet_glass)
            b.contactActionsCard.setBackgroundResource(R.drawable.bg_midnight_sheet_glass)
            b.searchPill.setBackgroundResource(R.drawable.bg_glass_pill)
        }
    }

    private fun animateEntrance() {
        b.rootScrim.animate().cancel()
        b.searchPill.animate().cancel()
        b.resultsContainer.animate().cancel()
        b.tvModeBadge.animate().cancel()

        b.rootScrim.alpha = 0f

        b.searchPill.translationY = 240f
        b.searchPill.scaleX = 0.86f
        b.searchPill.scaleY = 0.86f
        b.searchPill.alpha = 0f

        b.resultsContainer.translationY = 200f
        b.resultsContainer.scaleX = 0.90f
        b.resultsContainer.scaleY = 0.90f
        b.resultsContainer.alpha = 0f

        b.tvModeBadge.translationY = 90f
        b.tvModeBadge.alpha = 0f

        b.bottomContainer.invalidate()
        b.bottomContainer.doOnPreDraw {
            b.rootScrim.animate()
                .alpha(1f)
                .setDuration(300)
                .setInterpolator(fluidEase)
                .start()

            b.searchPill.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(400)
                .setInterpolator(OvershootInterpolator(0.85f))
                .start()

            b.resultsContainer.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setStartDelay(55)
                .setDuration(420)
                .setInterpolator(OvershootInterpolator(0.6f))
                .start()

            b.tvModeBadge.animate()
                .translationY(0f)
                .alpha(1f)
                .setStartDelay(70)
                .setDuration(320)
                .setInterpolator(fluidEase)
                .start()

            b.etSearch.requestFocus()
            if (OneSpotPrefs.isAutoOpenKeyboard(this)) {
                WindowInsetsControllerCompat(window, b.etSearch).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private fun dismissSmoothly() {
        b.resultsContainer.animate()
            .translationY(120f)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .alpha(0f)
            .setDuration(190)
            .setInterpolator(fluidEase)
            .start()

        b.searchPill.animate()
            .translationY(140f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .alpha(0f)
            .setDuration(210)
            .setInterpolator(fluidEase)
            .start()

        b.rootScrim.animate()
            .alpha(0f)
            .setDuration(215)
            .setInterpolator(fluidEase)
            .withEndAction {
                finish()
                if (Build.VERSION.SDK_INT < 34) {
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, 0)
                }
            }
            .start()
    }

    private fun launchAfterUnlockIfNeeded(action: () -> Unit) {
        refreshLockState()
        if (!isLocked) {
            action()
            return
        }
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    runOnUiThread {
                        isLocked = false
                        action()
                    }
                }

                override fun onDismissError() {
                    runOnUiThread {
                        Toast.makeText(
                            this@SpotlightActivity,
                            "Please unlock your phone to continue",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }

    private fun checkShizukuAndPermissions() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    ShizukuBridge.ensureBound()
                } else if (!isLocked) {
                    Shizuku.requestPermission(1001)
                }
            }
        } catch (_: Throwable) {
        }
        if (!isLocked) {
            val missing = buildList {
                if (ContextCompat.checkSelfPermission(this@SpotlightActivity, Manifest.permission.READ_CONTACTS)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.READ_CONTACTS)
                if (ContextCompat.checkSelfPermission(this@SpotlightActivity, Manifest.permission.CALL_PHONE)
                    != PackageManager.PERMISSION_GRANTED
                ) add(Manifest.permission.CALL_PHONE)
            }
            if (missing.isNotEmpty()) {
                runtimePermsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    private fun updateStatusBadge() {
        val shizukuReady = ShizukuBridge.isShizukuReady()
        val hasCallPerm = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        val styleLabel = if (OneSpotPrefs.getSurfaceStyle(this) == SurfaceStyle.SOLID_ONEUI) "SOLID" else "GLASS"
        b.tvModeBadge.text = when {
            isLocked && OneSpotPrefs.isLockscreenDirectCall(this) && (shizukuReady || hasCallPerm) ->
                "LOCKSCREEN SAFE MODE • DIRECT CALL READY"
            isLocked ->
                "LOCKSCREEN MODE • GRANT CALL PERM FOR DIRECT CALL"
            shizukuReady ->
                "ONESPOT $styleLabel • SHIZUKU ACTIVE"
            else ->
                "ONESPOT $styleLabel • READY"
        }
    }

    private fun refreshResults(query: String) {
        val items = SearchEngine.query(applicationContext, query, isLocked)
        adapter.submitList(items)
        if (b.webSummaryCard.visibility != View.VISIBLE &&
            b.appShortcutsCard.visibility != View.VISIBLE &&
            b.contactActionsCard.visibility != View.VISIBLE
        ) {
            b.rvResults.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun hideOverlays() {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        b.webSummaryCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openWebSummary(query: String) {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        b.rvResults.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.webSummaryCard.visibility = View.VISIBLE
        b.webSummaryCard.alpha = 0f
        b.webSummaryCard.translationY = 48f
        b.webSummaryCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        b.tvWebTitle.text = query
        b.tvWebSummary.text = "Fetching summary & images..."
        b.webImagesRow.visibility = View.GONE
        b.ivWebImg1.visibility = View.GONE
        b.ivWebImg2.visibility = View.GONE
        b.ivWebImg3.visibility = View.GONE

        val fallbackUrl = "https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}"
        activeWebUrl = fallbackUrl
        b.btnWebOpenFull.text = if (isLocked) "Unlock to Open Full Results" else "Open Full Results"

        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())

        webFetchJob = lifecycleScope.launch {
            val result = WebSearchClient.fetchSummary(query)
            if (result == null) {
                b.tvWebTitle.text = query
                b.tvWebSummary.text = "No instant summary found. Tap below to view full web results."
                activeWebUrl = fallbackUrl
            } else {
                b.tvWebTitle.text = result.title
                b.tvWebSummary.text = result.summary
                activeWebUrl = result.sourceUrl

                val imgViews = listOf(b.ivWebImg1, b.ivWebImg2, b.ivWebImg3)
                if (result.images.isNotEmpty()) {
                    b.webImagesRow.visibility = View.VISIBLE
                    imgViews.forEachIndexed { idx, iv ->
                        val bmp = result.images.getOrNull(idx)
                        if (bmp != null) {
                            iv.setImageBitmap(bmp)
                            iv.visibility = View.VISIBLE
                        } else {
                            iv.visibility = View.GONE
                        }
                    }
                }
            }
        }
    }

    private fun hideWebCard() {
        webFetchJob?.cancel()
        b.webSummaryCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openAppShortcutsSheet(item: SearchItem.AppItem) {
        shortcutsJob?.cancel()
        webFetchJob?.cancel()
        b.rvResults.visibility = View.GONE
        b.webSummaryCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.VISIBLE
        b.appShortcutsCard.alpha = 0f
        b.appShortcutsCard.translationY = 48f
        b.appShortcutsCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())

        b.ivShortcutAppIcon.setImageDrawable(item.icon)
        b.tvShortcutAppName.text = item.label
        b.shortcutsListContainer.removeAllViews()

        b.btnShortcutForceStop.visibility = if (isLocked) View.GONE else View.VISIBLE

        b.btnShortcutAppInfo.setOnClickListener {
            launchAfterUnlockIfNeeded {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", item.packageName, null)
                    }
                )
                finish()
            }
        }

        b.btnShortcutForceStop.setOnClickListener {
            lifecycleScope.launch {
                val out = ShizukuBridge.forceStopApp(item.packageName)
                val msg = if (out.startsWith("ERR") || out == "Shizuku not connected") {
                    "Start Shizuku to force-stop apps"
                } else {
                    "Force-stopped ${item.label}"
                }
                Toast.makeText(this@SpotlightActivity, msg, Toast.LENGTH_SHORT).show()
                if (!msg.startsWith("Start Shizuku")) hideShortcutsCard()
            }
        }

        shortcutsJob = lifecycleScope.launch {
            val shortcuts = AppShortcutManager.loadShortcutsForApp(applicationContext, item.packageName)
            b.shortcutsListContainer.removeAllViews()
            if (shortcuts.isEmpty()) {
                val emptyTv = TextView(this@SpotlightActivity).apply {
                    text = "No extra shortcuts exposed — tap below to open app."
                    setTextColor(Color.parseColor("#8A99B8"))
                    textSize = 12.5f
                    setPadding(4, 8, 4, 16)
                }
                b.shortcutsListContainer.addView(emptyTv)
            } else {
                for (sc in shortcuts) {
                    val row = layoutInflater.inflate(
                        R.layout.item_app_shortcut_row,
                        b.shortcutsListContainer,
                        false
                    )
                    row.findViewById<TextView>(R.id.tvShortcutLabel).text = sc.label
                    row.setOnClickListener {
                        b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        launchAfterUnlockIfNeeded {
                            lifecycleScope.launch {
                                val launched = AppShortcutManager.launchShortcut(this@SpotlightActivity, sc)
                                if (launched) {
                                    finish()
                                } else {
                                    packageManager.getLaunchIntentForPackage(item.packageName)?.let {
                                        startActivity(it)
                                        finish()
                                    } ?: Toast.makeText(
                                        this@SpotlightActivity,
                                        "Could not open shortcut",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                    b.shortcutsListContainer.addView(row)
                }
            }
        }
    }

    private fun hideShortcutsCard() {
        shortcutsJob?.cancel()
        b.appShortcutsCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openContactActionsSheet(item: SearchItem.ContactItem) {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        b.rvResults.visibility = View.GONE
        b.webSummaryCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.VISIBLE
        b.contactActionsCard.alpha = 0f
        b.contactActionsCard.translationY = 48f
        b.contactActionsCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())

        val initial = item.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
        b.tvContactSheetAvatar.text = if (item.isStarred) "★" else initial
        b.tvContactSheetName.text = item.name
        b.tvContactSheetNumber.text = item.number

        b.btnContactWaCall.setOnClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            launchAfterUnlockIfNeeded {
                val ok = ContactActionHelper.callOnWhatsApp(this, item.name, item.number)
                if (ok) {
                    finish()
                } else {
                    Toast.makeText(this, "WhatsApp is not installed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        b.btnContactWaText.setOnClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            launchAfterUnlockIfNeeded {
                val ok = ContactActionHelper.textOnWhatsApp(this, item.number)
                if (ok) {
                    finish()
                } else {
                    Toast.makeText(this, "WhatsApp is not installed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        b.btnContactSms.setOnClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            launchAfterUnlockIfNeeded {
                val ok = ContactActionHelper.textOnGoogleMessages(this, item.number)
                if (ok) {
                    finish()
                } else {
                    Toast.makeText(this, "No messaging app found", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun hideContactSheet() {
        b.contactActionsCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openFile(file: IndexedFile) {
        launchAfterUnlockIfNeeded {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(file.contentUri, file.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                startActivity(viewIntent)
                finish()
            } catch (_: Throwable) {
                try {
                    startActivity(Intent.createChooser(viewIntent, "Open ${file.name}"))
                    finish()
                } catch (_: Throwable) {
                    Toast.makeText(this, "No app found to open ${file.name}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun placeCall(rawNumber: String) {
        val sanitized = rawNumber.replace(Regex("[^0-9+*#-]"), "")
        if (sanitized.isBlank()) return

        if (isLocked && !OneSpotPrefs.isLockscreenDirectCall(this)) {
            launchAfterUnlockIfNeeded {
                placeDirectViaTelecomOrDialer(sanitized)
            }
            return
        }

        if (ShizukuBridge.isShizukuReady()) {
            lifecycleScope.launch {
                val out = ShizukuBridge.placeDirectCall(sanitized)
                if (out.startsWith("ERR") || out == "Shizuku not connected") {
                    placeDirectViaTelecomOrDialer(sanitized)
                } else {
                    finish()
                }
            }
        } else {
            placeDirectViaTelecomOrDialer(sanitized)
        }
    }

    @SuppressLint("MissingPermission")
    private fun placeDirectViaTelecomOrDialer(sanitized: String) {
        val hasCallPerm = ContextCompat.checkSelfPermission(
            this, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        if (hasCallPerm) {
            // Try TelecomManager.placeCall directly first (works even when locked without Shizuku)
            try {
                val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (tm != null) {
                    tm.placeCall(Uri.fromParts("tel", sanitized, null), Bundle())
                    finish()
                    return
                }
            } catch (_: Throwable) {
            }

            // Fallback to Intent.ACTION_CALL directly
            try {
                startActivity(
                    Intent(Intent.ACTION_CALL, Uri.parse("tel:$sanitized")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
                finish()
                return
            } catch (_: Throwable) {
            }
        }

        // Last resort if CALL_PHONE is missing or blocked
        launchAfterUnlockIfNeeded {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$sanitized")))
            finish()
        }
    }

    private fun handleItemClick(item: SearchItem) {
        b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        when (item) {
            is SearchItem.SectionHeader -> Unit
            is SearchItem.AppItem -> {
                launchAfterUnlockIfNeeded {
                    packageManager.getLaunchIntentForPackage(item.packageName)?.let {
                        startActivity(it)
                        finish()
                    }
                }
            }
            is SearchItem.ContactItem -> {
                placeCall(item.number)
            }
            is SearchItem.OneUiAction -> {
                if (isLocked && item.isRadio && item.isActive && !OneSpotPrefs.isLockscreenAllowRadioOff(this)) {
                    Toast.makeText(this, "Unlock phone to turn off ${item.title}", Toast.LENGTH_SHORT).show()
                    return
                }
                val targetState = !item.isActive
                lifecycleScope.launch {
                    val out = item.toggle(applicationContext, targetState)
                    if (out.startsWith("ERR") || out == "Shizuku not connected") {
                        Toast.makeText(this@SpotlightActivity, "Shizuku required: $out", Toast.LENGTH_SHORT).show()
                    } else {
                        SearchEngine.setOptimisticActionState(item.key, targetState)
                        refreshResults(b.etSearch.text?.toString().orEmpty())
                    }
                }
            }
            is SearchItem.InstantAnswer -> {
                if (item.dialNumber != null) {
                    placeCall(item.dialNumber)
                } else {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("OneSpot", item.result.removePrefix("= ")))
                    Toast.makeText(this, "Copied ${item.result}", Toast.LENGTH_SHORT).show()
                }
            }
            is SearchItem.WebQueryItem -> {
                openWebSummary(item.queryText)
            }
            is SearchItem.FileItem -> {
                openFile(item.file)
            }
        }
    }

    private fun handleItemLongClick(item: SearchItem) {
        when (item) {
            is SearchItem.AppItem -> {
                b.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openAppShortcutsSheet(item)
            }
            is SearchItem.ContactItem -> {
                b.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                openContactActionsSheet(item)
            }
            else -> Unit
        }
    }

    override fun onDestroy() {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
