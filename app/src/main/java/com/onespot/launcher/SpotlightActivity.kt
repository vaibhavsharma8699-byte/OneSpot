package com.onespot.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.telecom.TelecomManager
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SpotlightActivity : AppCompatActivity() {

    private lateinit var b: ActivitySpotlightBinding
    private lateinit var adapter: ResultAdapter
    private lateinit var gridLayoutManager: GridLayoutManager
    private var isLocked = false
    private var currentAppCols = 4
    private var webFetchJob: Job? = null
    private var shortcutsJob: Job? = null
    private var activeWebUrl: String? = null
    private var currentWebQuery: String = ""

    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var torchEnabled = false
    private val qrHandled = AtomicBoolean(false)
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()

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

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            openQrScanner()
        } else {
            Toast.makeText(this, "Camera permission is required to scan QR codes", Toast.LENGTH_SHORT).show()
        }
    }

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            val spoken = res.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                b.etSearch.setText(spoken)
                b.etSearch.setSelection(spoken.length)
                refreshResults(spoken)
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

        setupSandboxedWebView()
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
                    b.qrScannerCard.visibility == View.VISIBLE -> closeQrScanner()
                    b.contactActionsCard.visibility == View.VISIBLE -> hideContactSheet()
                    b.appShortcutsCard.visibility == View.VISIBLE -> hideShortcutsCard()
                    b.webSummaryCard.visibility == View.VISIBLE -> {
                        if (b.webBrowserPane.visibility == View.VISIBLE && b.webView.canGoBack()) {
                            b.webView.goBack()
                        } else {
                            hideWebCard()
                        }
                    }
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
                b.qrScannerCard.visibility == View.VISIBLE -> closeQrScanner()
                b.contactActionsCard.visibility == View.VISIBLE -> hideContactSheet()
                b.appShortcutsCard.visibility == View.VISIBLE -> hideShortcutsCard()
                b.webSummaryCard.visibility == View.VISIBLE -> hideWebCard()
                else -> dismissSmoothly()
            }
        }
        b.resultsContainer.setOnClickListener { handleOutsideTap() }
        b.rootScrim.setOnClickListener { handleOutsideTap() }

        b.btnCloseWeb.setOnClickListener { hideWebCard() }
        b.btnWebBack.setOnClickListener {
            if (b.webView.canGoBack()) {
                b.webView.goBack()
            } else {
                showWebTab(liveWeb = false)
            }
        }
        b.tabWebSummary.setOnClickListener { showWebTab(liveWeb = false) }
        b.tabWebLive.setOnClickListener {
            showWebTab(liveWeb = true)
            val url = activeWebUrl ?: "https://www.google.com/search?q=${URLEncoder.encode(currentWebQuery, "UTF-8")}"
            if (b.webView.url.isNullOrBlank()) {
                b.webView.loadUrl(url)
            }
        }
        b.btnWebBrowseInApp.setOnClickListener {
            showWebTab(liveWeb = true)
            val url = activeWebUrl ?: "https://www.google.com/search?q=${URLEncoder.encode(currentWebQuery, "UTF-8")}"
            b.webView.loadUrl(url)
        }

        b.btnWebOpenFull.setOnClickListener {
            val url = b.webView.url?.takeIf { b.webBrowserPane.visibility == View.VISIBLE }
                ?: activeWebUrl
                ?: return@setOnClickListener
            launchAfterUnlockIfNeeded {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                finish()
            }
        }

        b.btnCloseQr.setOnClickListener { closeQrScanner() }
        b.btnQrTorch.setOnClickListener {
            torchEnabled = !torchEnabled
            activeCamera?.cameraControl?.enableTorch(torchEnabled)
            b.btnQrTorch.setBackgroundResource(
                if (torchEnabled) R.drawable.bg_gradient_cyan_violet else R.drawable.bg_midnight_pill_inactive
            )
        }

        b.btnCloseShortcuts.setOnClickListener { hideShortcutsCard() }
        b.btnCloseContactSheet.setOnClickListener { hideContactSheet() }

        b.btnClear.setOnClickListener {
            hideOverlays()
            b.etSearch.setText("")
            b.etSearch.requestFocus()
        }

        b.btnVoice.setOnClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            launchAfterUnlockIfNeeded { launchVoiceSearch() }
        }

        b.btnQrScan.setOnClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED
            ) {
                openQrScanner()
            } else {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupSandboxedWebView() {
        b.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        b.webView.setBackgroundColor(Color.parseColor("#0F1528"))
        b.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                b.webProgress.progress = newProgress
                b.webProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank() && b.webBrowserPane.visibility == View.VISIBLE) {
                    b.tvWebTitle.text = title
                }
            }
        }
        b.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false // Load inside our sandboxed lockscreen WebView
                }
                if (!isLocked) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                } else {
                    Toast.makeText(
                        this@SpotlightActivity,
                        "Unlock phone to open external links",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                b.btnWebBack.visibility =
                    if (b.webBrowserPane.visibility == View.VISIBLE && b.webView.canGoBack()) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
            }
        }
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

    override fun onPause() {
        super.onPause()
        stopCamera()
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
                        ResultAdapter.TYPE_FILE,
                        ResultAdapter.TYPE_PLATFORM -> totalSpan / 2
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

        CookieManager.getInstance().setAcceptCookie(!isLocked)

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
            b.qrScannerCard.setBackgroundResource(R.drawable.bg_midnight_sheet_solid)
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
            b.qrScannerCard.setBackgroundResource(R.drawable.bg_midnight_sheet_glass)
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
        stopCamera()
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
            b.contactActionsCard.visibility != View.VISIBLE &&
            b.qrScannerCard.visibility != View.VISIBLE
        ) {
            b.rvResults.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun hideOverlays() {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        stopCamera()
        b.webSummaryCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun launchVoiceSearch() {
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search OneSpot")
        }
        try {
            voiceLauncher.launch(speechIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No voice input service installed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openQrScanner() {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        b.rvResults.visibility = View.GONE
        b.webSummaryCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.VISIBLE
        b.qrScannerCard.alpha = 0f
        b.qrScannerCard.translationY = 48f
        b.qrScannerCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())
        qrHandled.set(false)
        torchEnabled = false
        b.btnQrTorch.setBackgroundResource(R.drawable.bg_midnight_pill_inactive)

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = b.qrPreviewView.surfaceProvider
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analyzer ->
                        analyzer.setAnalyzer(cameraExecutor) { imageProxy ->
                            try {
                                if (!qrHandled.get()) {
                                    val decoded = QrActionHelper.decodeFromImageProxy(imageProxy)
                                    if (!decoded.isNullOrEmpty() && qrHandled.compareAndSet(false, true)) {
                                        runOnUiThread { onQrDecoded(decoded) }
                                    }
                                }
                            } finally {
                                imageProxy.close()
                            }
                        }
                    }
                provider.unbindAll()
                activeCamera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            } catch (e: Throwable) {
                Toast.makeText(this, "Could not start camera: ${e.message}", Toast.LENGTH_SHORT).show()
                closeQrScanner()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        torchEnabled = false
        activeCamera = null
        runCatching { cameraProvider?.unbindAll() }
    }

    private fun closeQrScanner() {
        stopCamera()
        b.qrScannerCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onQrDecoded(rawText: String) {
        b.root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        closeQrScanner()

        when (val payload = QrActionHelper.parse(rawText)) {
            is QrPayload.UpiPayment -> {
                val payee = payload.payeeName.ifEmpty { payload.vpa }.ifEmpty { "Merchant" }
                Toast.makeText(
                    this,
                    if (isLocked) "Unlock to pay $payee" else "Opening payment for $payee",
                    Toast.LENGTH_SHORT
                ).show()
                launchAfterUnlockIfNeeded {
                    val launchedVia = QrActionHelper.launchUpiPayment(this, payload)
                    if (launchedVia != null) {
                        finish()
                    } else {
                        Toast.makeText(this, "No UPI payment app found", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            is QrPayload.WifiConfig -> {
                Toast.makeText(this, "Wi-Fi: ${payload.ssid} (password copied)", Toast.LENGTH_SHORT).show()
                launchAfterUnlockIfNeeded {
                    if (QrActionHelper.launchWifiSave(this, payload)) {
                        finish()
                    }
                }
            }
            is QrPayload.WebUrl -> {
                openWebUrlInSandbox(payload.url)
            }
            is QrPayload.PhoneDial -> {
                placeCall(payload.number)
            }
            is QrPayload.PlainText -> {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Scanned QR", payload.text))
                b.etSearch.setText(payload.text)
                b.etSearch.setSelection(payload.text.length)
                Toast.makeText(this, "Copied scanned QR text", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showWebTab(liveWeb: Boolean) {
        if (liveWeb) {
            b.webSummaryPane.visibility = View.GONE
            b.webBrowserPane.visibility = View.VISIBLE
            b.tabWebSummary.setBackgroundResource(R.drawable.bg_midnight_pill_inactive)
            b.tabWebLive.setBackgroundResource(R.drawable.bg_gradient_cyan_violet)
            b.btnWebBack.visibility = if (b.webView.canGoBack()) View.VISIBLE else View.GONE
        } else {
            b.webBrowserPane.visibility = View.GONE
            b.webSummaryPane.visibility = View.VISIBLE
            b.tabWebSummary.setBackgroundResource(R.drawable.bg_gradient_cyan_violet)
            b.tabWebLive.setBackgroundResource(R.drawable.bg_midnight_pill_inactive)
            b.btnWebBack.visibility = View.GONE
        }
    }

    private fun openWebUrlInSandbox(url: String) {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        stopCamera()
        b.rvResults.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.GONE
        b.webSummaryCard.visibility = View.VISIBLE
        b.webSummaryCard.alpha = 0f
        b.webSummaryCard.translationY = 48f
        b.webSummaryCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        currentWebQuery = url
        activeWebUrl = url
        b.tvWebTitle.text = Uri.parse(url).host ?: "Web"
        b.btnWebOpenFull.text = if (isLocked) "Unlock to Open in Browser" else "Open in External Browser"
        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())
        showWebTab(liveWeb = true)
        b.webView.loadUrl(url)
    }

    private fun openWebSummary(query: String) {
        webFetchJob?.cancel()
        shortcutsJob?.cancel()
        stopCamera()
        b.rvResults.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.GONE
        b.webSummaryCard.visibility = View.VISIBLE
        b.webSummaryCard.alpha = 0f
        b.webSummaryCard.translationY = 48f
        b.webSummaryCard.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(fluidEase).start()

        currentWebQuery = query
        showWebTab(liveWeb = false)
        b.webView.loadUrl("about:blank")
        b.tvWebTitle.text = query
        b.tvWebSummary.text = "Fetching summary & images..."
        b.webImagesRow.visibility = View.GONE
        b.ivWebImg1.visibility = View.GONE
        b.ivWebImg2.visibility = View.GONE
        b.ivWebImg3.visibility = View.GONE

        val googleUrl = "https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}"
        activeWebUrl = googleUrl
        b.btnWebOpenFull.text = if (isLocked) "Unlock to Open in Browser" else "Open in External Browser"

        WindowInsetsControllerCompat(window, b.etSearch).hide(WindowInsetsCompat.Type.ime())

        webFetchJob = lifecycleScope.launch {
            val result = WebSearchClient.fetchSummary(query)
            if (result == null) {
                b.tvWebTitle.text = query
                activeWebUrl = googleUrl
                // Automatically switch to live sandboxed WebView when no instant summary exists
                showWebTab(liveWeb = true)
                b.webView.loadUrl(googleUrl)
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
        b.webView.stopLoading()
        b.webSummaryCard.visibility = View.GONE
        b.rvResults.visibility = if (adapter.currentList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openAppShortcutsSheet(item: SearchItem.AppItem) {
        shortcutsJob?.cancel()
        webFetchJob?.cancel()
        stopCamera()
        b.rvResults.visibility = View.GONE
        b.webSummaryCard.visibility = View.GONE
        b.contactActionsCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.GONE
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
        stopCamera()
        b.rvResults.visibility = View.GONE
        b.webSummaryCard.visibility = View.GONE
        b.appShortcutsCard.visibility = View.GONE
        b.qrScannerCard.visibility = View.GONE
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

    private fun openPlatformPrompt(item: SearchItem.PlatformPrompt) {
        val encoded = URLEncoder.encode(item.payload, "UTF-8")
        launchAfterUnlockIfNeeded {
            when (item.kind) {
                SearchPlatformKind.PLAY_STORE -> {
                    val marketIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("market://search?q=$encoded&c=apps")
                    ).setPackage("com.android.vending")
                    val webFallback = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/search?q=$encoded&c=apps")
                    )
                    tryLaunchWithFallback(marketIntent, webFallback)
                }
                SearchPlatformKind.YOUTUBE -> {
                    val ytIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=$encoded")
                    ).setPackage("com.google.android.youtube")
                    val webFallback = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=$encoded")
                    )
                    tryLaunchWithFallback(ytIntent, webFallback)
                }
                SearchPlatformKind.MAPS -> {
                    val mapsIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("geo:0,0?q=$encoded")
                    ).setPackage("com.google.android.apps.maps")
                    val webFallback = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded")
                    )
                    tryLaunchWithFallback(mapsIntent, webFallback)
                }
                SearchPlatformKind.SAVE_CONTACT -> {
                    val insertIntent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                        type = ContactsContract.RawContacts.CONTENT_TYPE
                        putExtra(ContactsContract.Intents.Insert.PHONE, item.payload)
                    }
                    tryLaunchWithFallback(insertIntent, null)
                }
            }
        }
    }

    private fun tryLaunchWithFallback(primary: Intent, fallback: Intent?) {
        primary.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(primary)
            finish()
        } catch (_: Throwable) {
            if (fallback != null) {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching {
                    startActivity(fallback)
                    finish()
                }
            }
        }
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
            try {
                val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (tm != null) {
                    tm.placeCall(Uri.fromParts("tel", sanitized, null), Bundle())
                    finish()
                    return
                }
            } catch (_: Throwable) {
            }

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
            is SearchItem.PlatformPrompt -> {
                openPlatformPrompt(item)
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
        stopCamera()
        cameraExecutor.shutdown()
        if (::b.isInitialized) {
            b.webView.destroy()
        }
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
