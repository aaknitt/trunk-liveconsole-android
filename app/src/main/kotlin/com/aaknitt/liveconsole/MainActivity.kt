package com.aaknitt.liveconsole

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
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
import android.widget.TextView
import android.widget.Toast
import android.util.Base64

/**
 * The whole app: a page to enter the recorder's address once, then the Live console in a WebView.
 * Playback survives the screen turning off because [PlaybackService] keeps the process alive.
 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_SETUP = "setup"
        private const val REQUEST_PICK = 10
        private const val REQUEST_SAVE = 11
        private const val PREFS = "liveconsole"
        private const val KEY_URL = "url"
        private const val BG = 0xFF0D1117.toInt()
        private const val FG = 0xFFE6EDF3.toInt()
        private const val MUTED = 0xFF8B949E.toInt()

        /** The running activity, so the notification's Stop action can close it. */
        @Volatile
        var current: MainActivity? = null
    }

    private var web: WebView? = null
    private var chooser: ValueCallback<Array<Uri>>? = null
    private var pendingSave: ByteArray? = null
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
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
        val url = prefs.getString(KEY_URL, null)
        if (url == null || intent?.getBooleanExtra(EXTRA_SETUP, false) == true) {
            intent?.removeExtra(EXTRA_SETUP)
            showSetup(null)
        } else if (web == null) {
            showConsole(url)
        }
    }

    // ---- setup ----------------------------------------------------------------------------

    private fun showSetup(error: String?) {
        destroyWeb()
        stopService(Intent(this, PlaybackService::class.java))

        val pad = dp(24)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_VERTICAL
        }
        fun text(s: String, size: Float, color: Int) = TextView(this).apply {
            this.text = s
            textSize = size
            setTextColor(color)
            setPadding(0, 0, 0, dp(12))
        }
        column.addView(text("Live console", 28f, FG))
        column.addView(
            text(
                "Enter the address of your Trunk Recorder Pro's Live console. With Tailscale " +
                    "that is the https address from `tailscale serve`, e.g. " +
                    "https://my-pc.tailnet.ts.net:8443",
                15f, MUTED,
            ),
        )
        val input = EditText(this).apply {
            setText(prefs.getString(KEY_URL, ""))
            hint = "https://my-pc.tailnet.ts.net:8443"
            setTextColor(FG)
            setHintTextColor(MUTED)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
        }
        column.addView(input)
        if (error != null) {
            column.addView(text(error, 14f, 0xFFFF7B72.toInt()).apply { setPadding(0, dp(12), 0, 0) })
        }
        val connect = Button(this).apply {
            text = "Connect"
            setOnClickListener {
                val url = normalize(input.text.toString())
                if (url == null) {
                    showSetup("That doesn't look like an address.")
                } else {
                    prefs.edit().putString(KEY_URL, url).apply()
                    showConsole(url)
                }
            }
        }
        input.setOnEditorActionListener { _, _, _ -> connect.performClick(); true }
        column.addView(connect)
        column.addView(
            Button(this).apply {
                text = "Allow background use (battery)"
                setOnClickListener { allowBackground() }
            },
        )
        setContentView(inset(column))
    }

    /** Fills in a scheme: https for a Tailscale name, http for anything else (a LAN address). */
    private fun normalize(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.contains(' ')) return null
        val withScheme = when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains(".ts.net") -> "https://$s"
            else -> "http://$s"
        }
        val uri = Uri.parse(withScheme)
        return if (uri.host.isNullOrEmpty()) null else withScheme
    }

    private fun allowBackground() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    // ---- console --------------------------------------------------------------------------

    private fun showConsole(url: String) {
        destroyWeb()
        startForegroundService(Intent(this, PlaybackService::class.java))

        if (0 != applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        val host = Uri.parse(url).host
        val view = WebView(this).apply {
            setBackgroundColor(BG)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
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
                val name = if (dl.startsWith("blob:") && mime.contains("json")) "liveconsole-layout.json"
                else URLUtil.guessFileName(dl, disposition, mime)
                if (dl.startsWith("blob:")) {
                    val js = "(async()=>{const b=await (await fetch(${quote(dl)})).blob();" +
                        "const r=new FileReader();" +
                        "r.onload=()=>LiveConsoleApp.save(${quote(name)},${quote(mime)},r.result);" +
                        "r.readAsDataURL(b)})()"
                    evaluateJavascript(js, null)
                }
            })
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    if (r.url.host == host) return false
                    startActivity(Intent(Intent.ACTION_VIEW, r.url))
                    return true
                }

                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) showSetup("Couldn't load $url: ${e.description}")
                }

                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                    h.cancel()
                    showSetup("The certificate for $url isn't trusted.")
                }
            }
            loadUrl(url)
        }
        web = view
        setContentView(inset(view))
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

    private fun destroyWeb() {
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        web = null
    }

    // ---- plumbing -------------------------------------------------------------------------

    /** Edge-to-edge is forced from API 35, so pad the content clear of the bars. */
    private fun inset(content: View): View {
        val root = FrameLayout(this)
        root.setBackgroundColor(BG)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { v, insets ->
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
            WindowInsets.CONSUMED
        }
        return root
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        when {
            w != null && w.canGoBack() -> w.goBack()
            // Leave the page running: back means "put it away", Stop in the notification ends it.
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        destroyWeb()
        if (isFinishing) stopService(Intent(this, PlaybackService::class.java))
        super.onDestroy()
    }
}
