package com.aaknitt.liveconsole

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The whole app: a list of recorders (instances), and the Live console of the chosen one in a
 * WebView. Playback survives the screen turning off because [PlaybackService] keeps the process
 * alive. The list opens over the running console, so looking at it doesn't interrupt the audio.
 */
class MainActivity : Activity() {

    companion object {
        /** Extra: open the list of instances (the notification's action). */
        const val EXTRA_LIST = "list"
        private const val REQUEST_PICK = 10
        private const val REQUEST_SAVE = 11
        private const val BG = 0xFF0D1117.toInt()
        private const val PANEL = 0xFF161B22.toInt()
        private const val FG = 0xFFE6EDF3.toInt()
        private const val MUTED = 0xFF8B949E.toInt()
        private const val BAD = 0xFFFF7B72.toInt()

        /** The running activity, so the notification's Stop action can close it. */
        @Volatile
        var current: MainActivity? = null
    }

    private val store by lazy { InstanceStore(this) }
    private lateinit var root: FrameLayout

    /** The console on screen (or behind the list), and the instance it shows. */
    private var web: WebView? = null
    private var running: Instance? = null

    /** What is laid over the console (the list, the form), and what Back does there. */
    private var overlay: View? = null
    private var onBack: () -> Unit = {}

    private var chooser: ValueCallback<Array<Uri>>? = null
    private var pendingSave: ByteArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        root = FrameLayout(this).apply {
            setBackgroundColor(BG)
            setOnApplyWindowInsetsListener { v, insets -> pad(v, insets) }
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        route(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        route(intent)
    }

    private fun route(intent: Intent?) {
        val list = intent?.getBooleanExtra(EXTRA_LIST, false) == true
        intent?.removeExtra(EXTRA_LIST)
        when {
            list -> showList()
            web != null || overlay != null -> {} // coming back to what was on screen
            store.all().isEmpty() -> showForm(null)
            else -> showList()
        }
    }

    // ---- the list of instances ------------------------------------------------------------

    private fun showList(error: String? = null) {
        val all = store.all()
        if (all.isEmpty()) return showForm(null)

        val column = column()
        column.addView(text("Live console", 28f, FG))
        if (error != null) column.addView(text(error, 14f, BAD))
        web?.let { w ->
            column.addView(
                button("Back to ${running?.name}") { hideOverlay() },
            )
        }
        column.addView(text("Instances", 14f, MUTED).apply { setPadding(0, dp(12), 0, dp(4)) })
        for (i in all) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(PANEL)
                setPadding(dp(14), dp(10), dp(6), dp(10))
                isClickable = true
                setOnClickListener { open(i) }
            }
            val label = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val playing = if (running?.id == i.id && web != null) "  ●" else ""
            label.addView(text(i.name + playing, 18f, FG).apply { setPadding(0, 0, 0, dp(2)) })
            label.addView(text(i.url, 13f, MUTED).apply { setPadding(0, 0, 0, 0) })
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                text = "Edit"
                setOnClickListener { showForm(i) }
            })
            column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        column.addView(button("Add instance") { showForm(null) })
        column.addView(button("Allow background use (battery)") { allowBackground() })

        onBack = { if (web != null) hideOverlay() else moveTaskToBack(true) }
        showOverlay(column)
    }

    private fun showForm(existing: Instance?) {
        val column = column()
        column.addView(text(if (existing == null) "Add an instance" else "Edit instance", 24f, FG))
        column.addView(
            text(
                "The address of a Trunk Recorder Pro's Live console. With Tailscale that is the " +
                    "https address from tailscale serve, e.g. https://my-pc.tailnet.ts.net:8443. " +
                    "Each instance keeps its own saved layouts.",
                14f, MUTED,
            ),
        )
        fun field(hint: String, value: String, type: Int) = EditText(this).apply {
            setText(value)
            this.hint = hint
            setTextColor(FG)
            setHintTextColor(MUTED)
            inputType = type
            setSingleLine()
        }
        val name = field("Name (e.g. Home)", existing?.name ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val url = field("https://my-pc.tailnet.ts.net:8443", existing?.url ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        url.imeOptions = EditorInfo.IME_ACTION_GO
        val message = text("", 14f, BAD)
        val save = button(if (existing == null) "Add and connect" else "Save") {
            val address = InstanceStore.normalize(url.text.toString())
            if (address == null) {
                message.text = "That doesn't look like an address."
                return@button
            }
            val instance = Instance(
                existing?.id ?: InstanceStore.newId(),
                name.text.toString().trim().ifEmpty { Uri.parse(address).host ?: address },
                address,
            )
            store.save(instance)
            if (existing == null) {
                open(instance)
            } else {
                // A new address is a new page: the console on screen is no longer this one.
                if (running?.id == existing.id && existing.url != address) closeConsole()
                showList()
            }
        }
        url.setOnEditorActionListener { _, _, _ -> save.performClick(); true }
        column.addView(name)
        column.addView(url)
        column.addView(message)
        column.addView(save)
        val back: () -> Unit = { if (store.all().isNotEmpty()) showList() else moveTaskToBack(true) }
        if (store.all().isNotEmpty()) column.addView(button("Cancel") { back() })
        if (existing != null) {
            column.addView(
                button("Delete") {
                    AlertDialog.Builder(this)
                        .setMessage("Delete \"${existing.name}\"? Its saved layouts stay in the app's storage for that address.")
                        .setPositiveButton("Delete") { _, _ ->
                            store.delete(existing.id)
                            if (running?.id == existing.id) closeConsole()
                            showList()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }.apply { setTextColor(BAD) },
            )
        }
        onBack = back
        showOverlay(column)
    }

    private fun allowBackground() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    // ---- the console ----------------------------------------------------------------------

    /** Shows [instance]'s console: the one already running if it is that one, else a new page. */
    private fun open(instance: Instance) {
        if (running?.id == instance.id && web != null) hideOverlay() else showConsole(instance)
    }

    private fun showConsole(instance: Instance) {
        closeConsole()
        running = instance
        startForegroundService(
            Intent(this, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_NAME, instance.name),
        )

        if (0 != applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        val host = Uri.parse(instance.url).host
        val view = WebView(this).apply {
            setBackgroundColor(BG)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // The audio needs no tap here, and the console knows this app by its user agent.
                mediaPlaybackRequiresUserGesture = false
                userAgentString = "$userAgentString LiveConsoleApp/${BuildConfig.VERSION_NAME}"
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webChromeClient = object : WebChromeClient() {
                // <input type="file">: the console's "Import layout".
                override fun onShowFileChooser(
                    v: WebView,
                    callback: ValueCallback<Array<Uri>>,
                    params: FileChooserParams,
                ): Boolean {
                    chooser?.onReceiveValue(null)
                    chooser = callback
                    return try {
                        startActivityForResult(params.createIntent(), REQUEST_PICK)
                        true
                    } catch (e: Exception) {
                        chooser = null
                        callback.onReceiveValue(null)
                        false
                    }
                }
            }
            // Saving a file: the console's "Export layout" is a blob: link, which the platform
            // can't download itself, so the page reads it back to us and the user picks where.
            addJavascriptInterface(Saver(), "LiveConsoleApp")
            setDownloadListener(DownloadListener { dl, _, disposition, mime, _ ->
                if (!dl.startsWith("blob:")) return@DownloadListener
                val name = if (mime.contains("json")) "liveconsole-layout.json" else URLUtil.guessFileName(dl, disposition, mime)
                val js = "(async()=>{const b=await (await fetch(${quote(dl)})).blob();" +
                    "const r=new FileReader();" +
                    "r.onload=()=>LiveConsoleApp.save(${quote(name)},${quote(mime)},r.result);" +
                    "r.readAsDataURL(b)})()"
                evaluateJavascript(js, null)
            })
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    if (r.url.host == host) return false
                    startActivity(Intent(Intent.ACTION_VIEW, r.url))
                    return true
                }

                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) failed("Couldn't load ${instance.name}: ${e.description}")
                }

                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                    h.cancel()
                    failed("The certificate for ${instance.url} isn't trusted.")
                }
            }
            loadUrl(instance.url)
        }
        web = view
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        hideOverlay()
    }

    private fun failed(message: String) = root.post {
        closeConsole()
        showList(message)
    }

    /** Ends the console on screen and its playback service. */
    private fun closeConsole() {
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
            stopService(Intent(this, PlaybackService::class.java))
        }
        web = null
        running = null
    }

    private fun quote(s: String) = "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"

    /** Called from the page with a file it wants saved (as a data: URL). */
    private inner class Saver {
        @JavascriptInterface
        fun save(name: String, mime: String, dataUrl: String) {
            val bytes = Base64.decode(dataUrl.substringAfter("base64,"), Base64.DEFAULT)
            runOnUiThread {
                pendingSave = bytes
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(mime.ifEmpty { "application/octet-stream" })
                    .putExtra(Intent.EXTRA_TITLE, name)
                startActivityForResult(intent, REQUEST_SAVE)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        when (requestCode) {
            REQUEST_PICK -> {
                chooser?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
                chooser = null
            }
            REQUEST_SAVE -> {
                val bytes = pendingSave
                val uri = data?.data
                pendingSave = null
                if (resultCode == RESULT_OK && uri != null && bytes != null) {
                    try {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            else -> super.onActivityResult(requestCode, resultCode, data)
        }
    }

    // ---- plumbing -------------------------------------------------------------------------

    private fun showOverlay(view: View) {
        hideOverlay()
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(view)
        }
        overlay = scroll
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    private fun hideOverlay() {
        overlay?.let { root.removeView(it) }
        overlay = null
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(20)
        setPadding(p, p, p, p)
    }

    private fun text(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setPadding(0, 0, 0, dp(12))
    }

    private fun button(label: String, click: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { click() }
    }

    /** Edge-to-edge is forced from API 35, so pad the content clear of the bars. */
    private fun pad(v: View, insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        } else {
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
            )
        }
        return WindowInsets.CONSUMED
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        when {
            overlay != null -> onBack()
            w != null && w.canGoBack() -> w.goBack()
            // Leave the page running: back means "put it away", Stop in the notification ends it.
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        closeConsole()
        super.onDestroy()
    }
}
