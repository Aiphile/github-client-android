package com.aiphile.ghclient

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebStorage
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * GitHub 客户端（Android）：
 *  - 主区域：GitHub 网页浏览，域内同页、域外交给系统浏览器
 *  - 顶部：后退 / 前进 / 刷新 / 首页 / 地址栏 / 中文化开关 / 界面语言
 *  - 面板：网络加速（内置 DNS 优选 VPN）、下载管理（断点续传）、偏好设置
 *  - 打开自动开启加速；可随时「还原网络」；中英文界面即时切换
 */
class MainActivity : Activity() {

    companion object {
        private const val REQ_VPN = 4101
        private const val REQ_NOTIF = 4102
        private const val HOME = "https://github.com/"
        private const val PREFS = "ghclient"
        private const val VERSION = "3.0.0"

        private val BG = Color.parseColor("#F4F7FD")
        private val CARD = Color.WHITE
        private val INK = Color.parseColor("#0B1220")
        private val SUB = Color.parseColor("#64748B")
        private val LINE = Color.parseColor("#E2E8F0")
        private val BLUE = Color.parseColor("#2563EB")
        private val BLUE_SOFT = Color.parseColor("#E8F0FE")
        private val GREEN = Color.parseColor("#10B981")
        private val GREEN_SOFT = Color.parseColor("#E4F7EF")
        private val AMBER = Color.parseColor("#D97706")
        private val AMBER_SOFT = Color.parseColor("#FEF3C7")
        private val RED = Color.parseColor("#DC2626")
        private val RED_SOFT = Color.parseColor("#FDE8E8")
        private val SOFT = Color.parseColor("#F1F5F9")
    }

    private lateinit var prefs: android.content.SharedPreferences
    private var lang = "zh"
    private var translateEnabled = true
    private var autoStart = true
    private var userStopped = false
    private var consentPrompted = false
    private var drawerOpen = false
    private var currentUrl = HOME
    private var pageError: String? = null
    private var lastInjectedUrl = ""

    // 连通性检测状态：0 未检测 / 1 检测中 / 2 正常 / 3 失败
    private var checkState = 0
    private var checkMs = 0L

    private lateinit var webView: WebView
    private lateinit var addressView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var topStatusChip: TextView
    private lateinit var translateBtn: TextView
    private lateinit var langBtn: TextView
    private lateinit var menuBtn: TextView
    private lateinit var backBtn: TextView
    private lateinit var fwdBtn: TextView
    private lateinit var brandView: TextView

    private var rootFrame: FrameLayout? = null
    private var drawer: LinearLayout? = null
    private var drawerScroll: ScrollView? = null
    private var scrim: View? = null

    // 面板内动态控件引用
    private var dAccelChip: TextView? = null
    private var dAccelDesc: TextView? = null
    private var dStatDns: TextView? = null
    private var dStatQueries: TextView? = null
    private var dStatHit: TextView? = null
    private var dStatTime: TextView? = null
    private var dCheck: TextView? = null
    private var dToggle: TextView? = null
    private var dDlCount: TextView? = null
    private var dDlList: LinearLayout? = null
    private var dTransBtn: TextView? = null
    private var dAutoBtn: TextView? = null
    private var dlSignature = ""

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshTop()
            if (drawerOpen) refreshDrawerDynamic()
            handler.postDelayed(this, 1000)
        }
    }

    private data class PendingDownload(val url: String, val ua: String?, val mime: String?)

    // ────────────────────────────── 语言 ──────────────────────────────
    private fun t(zh: String, en: String): String = if (lang == "en") en else zh

    // ────────────────────────────── 生命周期 ──────────────────────────────
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        lang = if (prefs.getString("lang", "zh") == "en") "en" else "zh"
        translateEnabled = prefs.getBoolean("translate", lang == "zh")
        autoStart = prefs.getBoolean("autoStart", true)
        this.currentUrl = prefs.getString("lastUrl", HOME)?.takeIf { it.startsWith("https://") } ?: HOME

        setContentView(buildRoot())
        setupWebView()
        applyChromeLabels()

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(currentUrl)
        }
        handler.post(ticker)
        handler.postDelayed({ maybeAutoStartAccel() }, 500)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        try { webView.saveState(outState) } catch (_: Exception) {}
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val url = intent?.dataString
        if (!url.isNullOrBlank() && isAllowedHost(Uri.parse(url).host)) loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        refreshTop()
        webView.onResume()
    }

    override fun onPause() {
        try { webView.onPause() } catch (_: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { webView.destroy() } catch (_: Exception) {}
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerOpen) { closeDrawer(); return }
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    // ────────────────────────────── 顶部界面 ──────────────────────────────
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun tv(text: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(color)
            textSize = sp
            if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setLineSpacing(0f, 1.08f)
        }

    private fun bg(color: Int, stroke: Int? = null, radiusDp: Int = 10): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun clickable(v: View, onClick: () -> Unit) {
        v.isClickable = true
        v.setOnClickListener { onClick() }
    }

    private fun buildRoot(): View {
        val frame = FrameLayout(this)
        frame.setBackgroundColor(BG)
        rootFrame = frame

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        // 第一行：品牌 + 加速状态 + 语言 + 面板
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(12), dp(8), dp(12), dp(4))
        }
        brandView = tv(t("GitHub 客户端", "GitHub Client"), 17f, INK, true)
        row1.addView(brandView)
        topStatusChip = tv("", 11f, SUB, true).apply {
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = bg(SOFT, LINE, 20)
        }
        clickable(topStatusChip) { openDrawer() }
        row1.addView(topStatusChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        langBtn = tv(t("中文", "EN"), 12f, BLUE, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = bg(BLUE_SOFT, null, 16)
            gravity = Gravity.CENTER
        }
        clickable(langBtn) { toggleLanguage() }
        row1.addView(langBtn)
        menuBtn = tv(t("面板", "Panel"), 12f, INK, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = bg(SOFT, LINE, 16)
            gravity = Gravity.CENTER
        }
        clickable(menuBtn) { toggleDrawer() }
        row1.addView(menuBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        col.addView(row1)

        // 第二行：导航按钮 + 地址栏 + 翻译
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(6), dp(2), dp(10), dp(8))
        }
        fun navBtn(txt: String, size: Float = 22f): TextView =
            tv(txt, size, INK, true).apply {
                gravity = Gravity.CENTER
                width = dp(34); height = dp(34)
            }
        backBtn = navBtn("‹")
        clickable(backBtn) { if (webView.canGoBack()) webView.goBack() }
        fwdBtn = navBtn("›")
        clickable(fwdBtn) { if (webView.canGoForward()) webView.goForward() }
        val reloadBtn = navBtn("⟳", 18f)
        clickable(reloadBtn) { pageError = null; webView.reload() }
        val homeBtn = navBtn("⌂", 18f)
        clickable(homeBtn) { loadUrl(HOME) }
        row2.addView(backBtn); row2.addView(fwdBtn); row2.addView(reloadBtn); row2.addView(homeBtn)

        addressView = tv("", 12f, SUB).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setBackground(bg(SOFT, LINE, 10))
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        clickable(addressView) { editAddress() }
        row2.addView(addressView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4); marginEnd = dp(6)
        })
        translateBtn = tv("", 12f, BLUE, true).apply {
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = bg(BLUE_SOFT, null, 14)
            gravity = Gravity.CENTER
        }
        clickable(translateBtn) { setTranslate(!translateEnabled) }
        row2.addView(translateBtn)
        col.addView(row2)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(BLUE)
        }
        col.addView(progressBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))

        webView = WebView(this)
        webView.setBackgroundColor(CARD)
        col.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frame.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        scrim = View(this).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            visibility = View.GONE
        }
        clickable(scrim!!) { closeDrawer() }
        frame.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            visibility = View.GONE
            elevation = dp(18).toFloat()
        }
        frame.addView(drawer, FrameLayout.LayoutParams(dp(336), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        return frame
    }

    private fun setupWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.javaScriptCanOpenWindowsAutomatically = true
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.useWideViewPort = false
        s.loadWithOverviewMode = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.userAgentString = s.userAgentString + " GitHubClient/" + VERSION
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.setWebChromeClient(object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 0..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }
        })

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: ""
                if (scheme != "http" && scheme != "https") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                    return true
                }
                if (isAllowedHost(uri.host)) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    pageError = null
                    lastInjectedUrl = ""
                    updateAddress()
                    prefs.edit().putString("lastUrl", url).apply()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageError = null
                updateAddress()
                if (translateEnabled) injectTranslator()
                refreshTop()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) {
                    currentUrl = url
                    updateAddress()
                    prefs.edit().putString("lastUrl", url).apply()
                    // GitHub 是 SPA：路由切换不一定触发 onPageFinished，这里补注入一次（引擎自身有防重复）
                    if (translateEnabled && url != lastInjectedUrl) {
                        handler.postDelayed({ if (translateEnabled && currentUrl == url) injectTranslator() }, 500)
                    }
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    pageError = error?.description?.toString() ?: "NETWORK"
                }
            }
        }

        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("http://") || url.startsWith("https://")) {
                onDownloadRequested(url, userAgent, contentDisposition, mimeType)
            } else {
                toast(t("暂不支持这种下载链接（仅支持 http/https）", "Unsupported download link (http/https only)"))
            }
        })
    }

    private fun isAllowedHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase(Locale.ROOT)
        return h == "github.com" || h.endsWith(".github.com") ||
            h == "githubusercontent.com" || h.endsWith(".githubusercontent.com") ||
            h == "githubassets.com" || h.endsWith(".githubassets.com") ||
            h == "github.io" || h.endsWith(".github.io") ||
            h == "github.dev" || h.endsWith(".github.dev")
    }

    private fun loadUrl(url: String) {
        val uri = Uri.parse(url)
        if (!isAllowedHost(uri.host)) {
            toast(t("这里只浏览 GitHub 站点；其它网站请用系统浏览器", "This client browses GitHub only; other sites open in your browser"))
            return
        }
        webView.loadUrl(url)
    }

    private fun updateAddress() {
        addressView.text = currentUrl.removePrefix("https://").removePrefix("http://")
        backBtn.alpha = if (webView.canGoBack()) 1f else 0.35f
        fwdBtn.alpha = if (webView.canGoForward()) 1f else 0.35f
    }

    private fun editAddress() {
        val input = EditText(this).apply {
            setText(currentUrl)
            setSingleLine(true)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(t("打开 GitHub 地址", "Open GitHub URL"))
            .setView(box)
            .setPositiveButton(t("打开", "Go")) { _, _ ->
                var u = input.text.toString().trim()
                if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
                if (!u.contains("://")) return@setPositiveButton
                val parsed = Uri.parse(u)
                if (!isAllowedHost(parsed.host)) {
                    toast(t("请输入 github.com 或 githubusercontent.com 下的地址", "Enter an address on github.com or githubusercontent.com"))
                } else {
                    loadUrl(u)
                }
            }
            .setNegativeButton(t("取消", "Cancel"), null)
            .show()
    }

    private fun applyChromeLabels() {
        brandView.text = t("GitHub 客户端", "GitHub Client")
        langBtn.text = t("中文", "EN")
        menuBtn.text = t("面板", "Panel")
        translateBtn.text = if (translateEnabled) t("中文化 开", "译 开") else t("中文化 关", "译 关")
        translateBtn.setTextColor(if (translateEnabled) BLUE else SUB)
        translateBtn.background = bg(if (translateEnabled) BLUE_SOFT else SOFT, null, 14)
    }

    private fun toggleLanguage() {
        setLanguage(if (lang == "en") "zh" else "en")
    }

    private fun setLanguage(next: String) {
        lang = if (next == "en") "en" else "zh"
        // 切到中文默认开启网页中文化；切到英文默认关闭（仍可手动打开）
        translateEnabled = lang == "zh"
        prefs.edit().putString("lang", lang).putBoolean("translate", translateEnabled).apply()
        applyChromeLabels()
        updateAddress()
        if (translateEnabled) injectTranslator() else injectDisableTranslator()
        if (drawerOpen) rebuildDrawer()
        refreshTop()
    }

    private fun refreshTop() {
        val running = Engine.running
        val chipText = if (running) t("● 加速中", "● Accelerating") else t("○ 未加速", "○ Direct")
        topStatusChip.text = chipText
        topStatusChip.setTextColor(if (running) GREEN else SUB)
        topStatusChip.background = bg(if (running) GREEN_SOFT else SOFT, null, 20)
        val active = DownloadStore.activeCount()
        menuBtn.text = if (active > 0) t("面板 · $active 下载", "Panel · $active") else t("面板", "Panel")
        backBtn.alpha = if (webView.canGoBack()) 1f else 0.35f
        fwdBtn.alpha = if (webView.canGoForward()) 1f else 0.35f
    }

    // ────────────────────────────── 翻译注入 ──────────────────────────────
    private val translatorJs: String by lazy {
        try { assets.open("translator.js").bufferedReader().use { it.readText() } } catch (_: Exception) { "" }
    }

    private fun injectTranslator() {
        if (translatorJs.isBlank()) return
        lastInjectedUrl = currentUrl
        val js = "(function(){try{" + translatorJs + ";window.__ghTranslate&&window.__ghTranslate.enable();}catch(e){}})();"
        webView.evaluateJavascript(js, null)
    }

    private fun injectDisableTranslator() {
        webView.evaluateJavascript("(function(){try{if(window.__ghTranslate)window.__ghTranslate.disable();}catch(e){}})();", null)
    }

    private fun setTranslate(on: Boolean) {
        translateEnabled = on
        prefs.edit().putBoolean("translate", on).apply()
        applyChromeLabels()
        if (on) injectTranslator() else injectDisableTranslator()
        refreshDrawerDynamic()
    }

    // ────────────────────────────── 加速控制 ──────────────────────────────
    private fun maybeAutoStartAccel() {
        if (!autoStart || userStopped || Engine.running) return
        val prepare = VpnService.prepare(this)
        if (prepare == null) {
            startVpnService()
        } else if (!consentPrompted) {
            consentPrompted = true
            try { startActivityForResult(prepare, REQ_VPN) } catch (_: Exception) {}
        }
    }

    private fun startVpnService() {
        try {
            val i = Intent(this, GhVpnService::class.java).setAction(GhVpnService.ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            userStopped = false
            checkState = 0
            handler.postDelayed({ startCheckIfNeeded() }, 1800)
            toast(t("正在开启加速…", "Starting acceleration…"))
        } catch (e: Exception) {
            toast(t("开启失败：", "Failed to start: ") + (e.message ?: ""))
        }
        handler.postDelayed({ if (drawerOpen) refreshDrawerDynamic(); refreshTop() }, 900)
    }

    private fun stopVpnService() {
        userStopped = true
        try { stopService(Intent(this, GhVpnService::class.java)) } catch (_: Exception) {}
        try { startService(Intent(this, GhVpnService::class.java).setAction(GhVpnService.ACTION_STOP)) } catch (_: Exception) {}
        handler.postDelayed({
            if (drawerOpen) rebuildDrawer()
            refreshTop()
        }, 400)
    }

    private fun toggleAccel() {
        if (Engine.running) {
            stopVpnService()
            return
        }
        val prepare = VpnService.prepare(this)
        if (prepare == null) startVpnService()
        else try { startActivityForResult(prepare, REQ_VPN) } catch (_: Exception) {}
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                prefs.edit().putBoolean("consentAsked", true).apply()
                userStopped = false
                startVpnService()
            } else {
                toast(t("需要允许「连接请求」才能开启内置加速（仅本机 DNS 优选）", "VPN permission is required for built-in DNS acceleration"))
                if (drawerOpen) rebuildDrawer()
            }
        }
    }
    private fun startCheckIfNeeded() {
        if (checkState == 1 || Engine.running.not()) return
        checkState = 1
        refreshDrawerDynamic()
        Thread {
            var ok = false
            val t0 = SystemClock.elapsedRealtime()
            var conn: HttpURLConnection? = null
            try {
                conn = URL("https://github.com/").openConnection() as HttpURLConnection
                conn.connectTimeout = 7000
                conn.readTimeout = 7000
                conn.requestMethod = "HEAD"
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "GitHubClientAndroid/$VERSION")
                val code = conn.responseCode
                ok = code in 200..499
            } catch (_: Exception) {
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
            val ms = SystemClock.elapsedRealtime() - t0
            handler.post {
                checkState = if (ok) 2 else 3
                checkMs = ms
                if (drawerOpen) refreshDrawerDynamic()
            }
        }.start()
    }

    // ────────────────────────────── 抽屉面板 ──────────────────────────────
    private fun openDrawer() {
        drawerOpen = true
        rebuildDrawer()
        drawer?.visibility = View.VISIBLE
        scrim?.visibility = View.VISIBLE
        if (Engine.running && checkState == 0) startCheckIfNeeded()
    }

    private fun closeDrawer() {
        drawerOpen = false
        drawer?.visibility = View.GONE
        scrim?.visibility = View.GONE
    }

    private fun toggleDrawer() { if (drawerOpen) closeDrawer() else openDrawer() }

    private fun card(title: String, right: String? = null): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackground(bg(CARD, LINE, 14))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t1 = tv(title, 14f, INK, true)
        head.addView(t1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) head.addView(tv(right, 11.5f, SUB))
        c.addView(head)
        return c
    }

    private fun smallBtn(label: String, bgColor: Int, fg: Int, onClick: () -> Unit): TextView =
        tv(label, 12f, fg, true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = bg(bgColor, null, 8)
            gravity = Gravity.CENTER
            clickable(this) { onClick() }
        }

    private fun verticalGap(parent: LinearLayout, d: Int = 10) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(d)))
    }

    private fun rebuildDrawer() {
        val d = drawer ?: return
        val scrollY = drawerScroll?.scrollY ?: 0
        d.removeAllViews()
        dAccelChip = null; dAccelDesc = null; dStatDns = null; dStatQueries = null; dStatHit = null; dStatTime = null
        dCheck = null; dToggle = null; dDlCount = null; dDlList = null; dTransBtn = null; dAutoBtn = null
        dlSignature = ""

        // 头部
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CARD)
            setPadding(dp(16), dp(14), dp(10), dp(14))
        }
        head.addView(tv(t("控制面板", "Control panel"), 17f, INK, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = tv("✕", 16f, SUB, true).apply { gravity = Gravity.CENTER; width = dp(34); height = dp(34) }
        clickable(close) { closeDrawer() }
        head.addView(close)
        d.addView(head)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        drawerScroll = scroll
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(18))
        }

        // ── 加速卡片 ──
        val c1 = card(t("网络加速", "Network acceleration"))
        val statusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(this)
        val dotLp = LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) }
        statusRow.addView(dot, dotLp)
        dAccelChip = tv("", 18f, INK, true)
        statusRow.addView(dAccelChip)
        clickable(statusRow) { openDrawer() }
        c1.addView(statusRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        // 暂存状态球到 tag
        statusRow.tag = dot
        dAccelDesc = tv("", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(8)) }
        c1.addView(dAccelDesc)

        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun statCell(label: String): Pair<LinearLayout, TextView> {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(SOFT, null, 8)
                setPadding(dp(10), dp(8), dp(8), dp(8))
            }
            cell.addView(tv(label, 10.5f, SUB))
            val v = tv("—", 13f, INK, true).apply { setPadding(0, dp(2), 0, 0) }
            cell.addView(v)
            return Pair(cell, v)
        }
        val (cell1, v1) = statCell(t("DNS 接管", "DNS takeover")); dStatDns = v1
        val (cell2, v2) = statCell(t("优选命中", "Optimised hits")); dStatHit = v2
        val (cell3, v3) = statCell(t("处理查询", "DNS queries")); dStatQueries = v3
        val (cell4, v4) = statCell(t("加速时长", "Active time")); dStatTime = v4
        grid.addView(cell1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        grid.addView(cell3, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        c1.addView(grid)
        val row2grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2grid.addView(cell2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        row2grid.addView(cell4, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        c1.addView(row2grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })

        val checkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dCheck = tv("", 12f, SUB).apply { setPadding(0, dp(4), 0, dp(4)) }
        checkRow.addView(dCheck, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val recheck = tv(t("重新检测", "Re-check"), 12f, BLUE, true).apply {
            setPadding(dp(8), dp(8), dp(2), dp(8))
            clickable(this) { checkState = 0; startCheckIfNeeded() }
        }
        checkRow.addView(recheck)
        c1.addView(checkRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })

        dToggle = tv("", 14f, CARD, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(12), dp(12), dp(12))
            clickable(this) { toggleAccel() }
        }
        c1.addView(dToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        c1.addView(tv(t("打开客户端会自动开启加速；点「还原网络」会断开本机 DNS 优选，恢复直连，可随时再次开启。",
            "Acceleration starts automatically on launch. \u201CRestore network\u201D disables the local DNS optimiser and returns to a direct connection."), 11f, SUB).apply {
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(c1)
        verticalGap(body)

        // ── 下载卡片 ──
        val c2 = card(t("下载管理", "Downloads"))
        dDlCount = tv("", 12f, SUB)
        c2.addView(dDlCount, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        dDlList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c2.addView(dDlList, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val folderRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        folderRow.addView(smallBtn(t("清除已完成", "Clear finished"), SOFT, INK) {
            DownloadStore.clearFinished()
            dlSignature = ""
            refreshDrawerDynamic()
        })
        folderRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        folderRow.addView(tv(t("保存在客户端下载目录", "Saved in the client Downloads folder"), 11f, SUB))
        c2.addView(folderRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(c2)
        verticalGap(body)

        // ── 偏好卡片 ──
        val c3 = card(t("偏好设置", "Preferences"))
        // 语言
        c3.addView(tv(t("界面语言", "Interface language"), 12.5f, INK, true).apply { setPadding(0, dp(8), 0, 0) })
        c3.addView(tv(t("切换菜单、按钮与提示文字；切到中文会默认开启网页中文化", "Switches UI text; choosing Chinese enables page translation by default"), 10.5f, SUB))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val zhBtn = tv("中文", 12.5f, if (lang == "zh") CARD else INK, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = bg(if (lang == "zh") BLUE else SOFT, null, 10)
            clickable(this) { if (lang != "zh") setLanguage("zh") }
        }
        val enBtn = tv("English", 12.5f, if (lang == "en") CARD else INK, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = bg(if (lang == "en") BLUE else SOFT, null, 10)
            clickable(this) { if (lang != "en") setLanguage("en") }
        }
        langRow.addView(zhBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        langRow.addView(enBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        c3.addView(langRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // 网页中文化 / 自动加速 开关行
        fun switchRow(title: String, desc: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(tv(title, 12.5f, INK, true))
            texts.addView(tv(desc, 10.5f, SUB))
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val sw = tv("", 11.5f, CARD, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(5), dp(12), dp(5))
                clickable(this) { onClick() }
            }
            row.addView(sw)
            return Pair(row, sw)
        }
        val (transRow, transSw) = switchRow(t("网页中文化", "Translate pages"), t("把 GitHub 界面文字译成中文；关闭后还原英文", "Translate GitHub UI into Chinese; turn off to restore English")) { setTranslate(!translateEnabled) }
        dTransBtn = transSw
        c3.addView(transRow)
        val (autoRow, autoSw) = switchRow(t("打开时自动开启加速", "Auto-start acceleration"), t("每次打开客户端自动开启内置加速", "Start the built-in accelerator whenever the client opens")) {
            autoStart = !autoStart
            prefs.edit().putBoolean("autoStart", autoStart).apply()
            if (autoStart) { userStopped = false; maybeAutoStartAccel() }
            refreshDrawerDynamic()
        }
        dAutoBtn = autoSw
        c3.addView(autoRow)

        val uninstallRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        val uninstallTexts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        uninstallTexts.addView(tv(t("完全卸载", "Uninstall completely"), 12.5f, RED, true))
        uninstallTexts.addView(tv(t("停止加速并清除缓存、登录数据，再打开系统卸载确认", "Stop acceleration, clear cache and sign-in data, then open the system uninstaller"), 10.5f, SUB))
        uninstallRow.addView(uninstallTexts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        uninstallRow.addView(smallBtn(t("完全卸载", "Uninstall"), RED_SOFT, RED) { confirmUninstall() })
        c3.addView(uninstallRow)

        val miscRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        miscRow.addView(tv(t("GitHub 客户端 v$VERSION · Android", "GitHub Client v$VERSION · Android"), 10.5f, SUB), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        miscRow.addView(smallBtn(t("清除缓存", "Clear cache"), SOFT, INK) {
            webView.clearCache(true)
            toast(t("网页缓存已清除", "Web cache cleared"))
        })
        c3.addView(miscRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        body.addView(c3)

        scroll.addView(body)
        d.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        scroll.post { scroll.scrollTo(0, scrollY) }

        refreshDrawerDynamic()
    }

    private fun confirmUninstall() {
        AlertDialog.Builder(this)
            .setTitle(t("完全卸载 GitHub 客户端？", "Uninstall GitHub Client completely?"))
            .setMessage(t(
                "将先停止内置加速（断开 VPN）、清除网页缓存、Cookie、登录状态与下载记录，然后打开系统卸载确认。确认卸载后，应用及其数据会被系统彻底移除。",
                "This stops built-in acceleration (VPN), clears web cache, cookies, sessions and download records, then opens the system uninstall confirmation. Once confirmed, Android removes the app and all its data."
            ))
            .setNegativeButton(t("取消", "Cancel"), null)
            .setPositiveButton(t("继续卸载", "Continue")) { _, _ -> performFullUninstall() }
            .show()
    }

    private fun performFullUninstall() {
        try { stopVpnService() } catch (_: Exception) {}
        try {
            for (task in DownloadStore.list().toList()) {
                try { DownloadStore.cancel(task.id) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try { webView.stopLoading() } catch (_: Exception) {}
        try { webView.clearCache(true); webView.clearHistory(); webView.clearFormData() } catch (_: Exception) {}
        try { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() } catch (_: Exception) {}
        try { WebStorage.getInstance().deleteAllData() } catch (_: Exception) {}
        try { prefs.edit().clear().apply() } catch (_: Exception) {}
        try { cacheDir.deleteRecursively() } catch (_: Exception) {}
        try { getExternalFilesDir(null)?.deleteRecursively() } catch (_: Exception) {}
        handler.postDelayed({
            try {
                val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {
                toast(t("无法打开系统卸载界面，请到系统设置 → 应用管理中卸载", "Could not open the system uninstaller; uninstall from Settings → Apps"))
            }
        }, 350)
    }

    private fun refreshDrawerDynamic() {
        val running = Engine.running
        dAccelChip?.let {
            it.text = if (running) t("加速中", "Accelerating") else t("未加速", "Direct connection")
            it.setTextColor(if (running) GREEN else SUB)
            val row = it.parent as? LinearLayout
            val dot = row?.tag as? View
            dot?.background = bg(if (running) GREEN else SUB, null, 10)
        }
        dAccelDesc?.text = if (running) t("本机 DNS 优选已接管，GitHub 走当前最快线路", "Local DNS optimiser is active; GitHub uses the fastest route")
        else t("点下方按钮开启，自动为 GitHub 选择最快可达线路", "Tap below to start; the fastest reachable GitHub route is chosen automatically")
        dStatDns?.text = if (running) t("运行中", "Active") else t("未开启", "Off")
        dStatDns?.setTextColor(if (running) GREEN else SUB)
        dStatQueries?.text = Engine.queries.get().toString()
        dStatHit?.text = Engine.optimized.get().toString()
        val sec = if (running && Engine.startedAt > 0) ((System.currentTimeMillis() - Engine.startedAt) / 1000).coerceAtLeast(0) else 0
        dStatTime?.text = if (running) String.format(Locale.US, "%d:%02d", sec / 60, sec % 60) else "—"
        dStatTime?.setTextColor(if (running) INK else SUB)

        dCheck?.let { v ->
            when (checkState) {
                1 -> { v.text = t("正在检测 GitHub 连通性…", "Checking GitHub connectivity…"); v.setTextColor(SUB) }
                2 -> { v.text = t("● GitHub 连通正常", "● GitHub reachable") + " · ${checkMs} ms"; v.setTextColor(GREEN) }
                3 -> { v.text = t("● 连接 GitHub 失败，可尝试重新检测或还原网络", "● GitHub unreachable — retry or restore network"); v.setTextColor(RED) }
                else -> { v.text = t("尚未检测", "Not checked yet"); v.setTextColor(SUB) }
            }
        }
        dToggle?.let { b ->
            if (running) {
                b.text = t("还原网络", "Restore network")
                b.setTextColor(Color.parseColor("#7C4A03"))
                b.background = bg(AMBER_SOFT, Color.parseColor("#F5D28A"), 10)
            } else {
                b.text = t("开启加速", "Turn on acceleration")
                b.setTextColor(CARD)
                b.background = bg(BLUE, null, 10)
            }
        }
        dTransBtn?.let { sw ->
            sw.text = if (translateEnabled) t("已开启", "On") else t("已关闭", "Off")
            sw.background = bg(if (translateEnabled) GREEN else Color.parseColor("#CBD5E1"), null, 14)
        }
        dAutoBtn?.let { sw ->
            sw.text = if (autoStart) t("已开启", "On") else t("已关闭", "Off")
            sw.background = bg(if (autoStart) GREEN else Color.parseColor("#CBD5E1"), null, 14)
        }
        refreshDownloadRows()
    }

// ────────────────────────────── 下载管理 ──────────────────────────────
    private fun fileNameFromDisposition(cd: String?, url: String): String {
        if (!cd.isNullOrBlank()) {
            val star = Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)").find(cd)
            if (star != null) {
                try { return java.net.URLDecoder.decode(star.groupValues[1].trim('"'), "UTF-8") } catch (_: Exception) {}
            }
            val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?").find(cd)
            if (plain != null) {
                val raw = plain.groupValues[1].trim()
                try { return java.net.URLDecoder.decode(raw, "UTF-8") } catch (_: Exception) { return raw }
            }
        }
        val path = Uri.parse(url).lastPathSegment ?: return "download.bin"
        try { return java.net.URLDecoder.decode(path, "UTF-8") } catch (_: Exception) { return path }
    }

    private fun onDownloadRequested(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        try {
            val raw = fileNameFromDisposition(contentDisposition, url)
            val cookie = CookieManager.getInstance().getCookie(url)
            val task = DownloadStore.enqueue(this, url, raw, userAgent ?: webView.settings.userAgentString, cookie, mimeType)
            toast(t("已加入下载：", "Download started: ") + task.name)
            dlSignature = ""
            handler.postDelayed({ if (drawerOpen) { refreshDrawerDynamic(); refreshTop() } }, 200)
        } catch (e: Exception) {
            toast(t("下载失败：", "Download failed: ") + (e.message ?: ""))
        }
    }

    private fun refreshDownloadRows() {
        val listView = dDlList ?: return
        val tasks = DownloadStore.list()
        val active = DownloadStore.activeCount()
        dDlCount?.text = if (tasks.isEmpty()) t("暂无下载任务 · 在 GitHub 页面点击文件或 Release 即可下载", "No downloads yet — download any file or Release from a GitHub page")
        else t("进行中 $active 个 · 共 ${tasks.size} 个任务", "$active active · ${tasks.size} total")
        val sig = tasks.joinToString("|") { "${it.id}:${it.status}:${it.done}:${it.total}:${it.error}" }
        if (sig == dlSignature) return
        dlSignature = sig
        listView.removeAllViews()
        if (tasks.isEmpty()) {
            listView.addView(tv(t("暂无可显示的任务", "Nothing to show"), 11.5f, SUB).apply {
                setPadding(0, dp(8), 0, dp(2))
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return
        }
        for (task in tasks) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(SOFT, null, 10)
                setPadding(dp(10), dp(9), dp(10), dp(9))
            }
            val l1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val nameView = tv(task.name, 12.5f, INK, true).apply {
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            l1.addView(nameView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val statusText: String
            val statusColor: Int
            when (task.status) {
                DownloadStore.RUNNING -> { statusText = t("下载中", "Downloading"); statusColor = BLUE }
                DownloadStore.PENDING -> { statusText = t("等待中", "Queued"); statusColor = SUB }
                DownloadStore.PAUSED -> { statusText = t("已暂停", "Paused"); statusColor = AMBER }
                DownloadStore.DONE -> { statusText = t("已完成", "Done"); statusColor = GREEN }
                else -> { statusText = t("失败", "Failed"); statusColor = RED }
            }
            l1.addView(tv(statusText, 11f, statusColor, true).apply { setPadding(dp(6), 0, 0, 0) })
            item.addView(l1)

            val pct = task.percent()
            val detail = when {
                task.status == DownloadStore.DONE -> DownloadStore.formatBytes(if (task.total > 0) task.total else task.done)
                task.status == DownloadStore.FAILED -> DownloadStore.formatBytes(task.done) + " · " + (task.error ?: t("失败", "Failed"))
                task.total > 0 -> "${DownloadStore.formatBytes(task.done)} / ${DownloadStore.formatBytes(task.total)} · $pct%"
                task.done > 0 -> "${DownloadStore.formatBytes(task.done)} · " + t("总大小未知", "size unknown")
                else -> t("准备中…", "Preparing…")
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = if (task.status == DownloadStore.DONE) 100 else pct
                progressTintList = android.content.res.ColorStateList.valueOf(if (task.status == DownloadStore.DONE) GREEN else if (task.status == DownloadStore.FAILED) RED else BLUE)
            }
            item.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)).apply { topMargin = dp(5) })
            item.addView(tv(detail, 10.5f, SUB).apply { setPadding(0, dp(2), 0, dp(4)) })

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun act(label: String, color: Int, fg: Int, onClick: () -> Unit) {
                actions.addView(smallBtn(label, color, fg) { onClick() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
            }
            when (task.status) {
                DownloadStore.RUNNING, DownloadStore.PENDING -> {
                    act(t("暂停", "Pause"), BLUE_SOFT, BLUE) { DownloadStore.pause(task.id); dlSignature = ""; refreshDrawerDynamic(); refreshTop() }
                    act(t("取消", "Cancel"), RED_SOFT, RED) { DownloadStore.cancel(task.id); dlSignature = ""; refreshDrawerDynamic(); refreshTop() }
                }
                DownloadStore.PAUSED -> {
                    act(t("继续", "Resume"), GREEN_SOFT, Color.parseColor("#047857")) { DownloadStore.resume(applicationContext, task.id); dlSignature = ""; refreshDrawerDynamic() }
                    act(t("取消", "Cancel"), RED_SOFT, RED) { DownloadStore.cancel(task.id); dlSignature = ""; refreshDrawerDynamic(); refreshTop() }
                }
                DownloadStore.DONE -> {
                    act(t("打开", "Open"), BLUE_SOFT, BLUE) { openDownloaded(task) }
                }
                else -> {
                    act(t("重试", "Retry"), AMBER_SOFT, Color.parseColor("#7C4A03")) { DownloadStore.retry(applicationContext, task.id); dlSignature = ""; refreshDrawerDynamic() }
                    act(t("移除", "Remove"), SOFT, INK) { DownloadStore.discardRecord(task.id); dlSignature = ""; refreshDrawerDynamic() }
                }
            }
            item.addView(actions)
            listView.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
    }

    private fun openDownloaded(task: DownloadStore.Task) {
        try {
            if (!task.file.exists()) { toast(t("文件不存在或已被清理", "File does not exist")); return }
            val uri = Uri.Builder().scheme("content").authority("${packageName}.files").appendPath(task.file.name).build()
            val mime = DownloadFileProvider.guessMime(task.name)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {
            toast(t("没有可以打开这种文件的应用", "No app can open this file"))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
