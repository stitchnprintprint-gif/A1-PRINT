package com.richie.a1print

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("a1print", Context.MODE_PRIVATE) }

    private lateinit var ipField: EditText
    private lateinit var codeField: EditText
    private lateinit var serialField: EditText
    private lateinit var fileLabel: TextView
    private lateinit var supports: CheckBox
    private lateinit var brim: CheckBox
    private lateinit var ams: CheckBox
    private lateinit var printButton: Button
    private lateinit var saveButton: Button
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var web: WebView

    private var modelName: String? = null
    private var pageReady = false
    private var busy = false
    private var gcodeWriter: Writer? = null
    private var sendAfterSlice = true

    private val modelFile by lazy { File(cacheDir, "model.stl") }
    private val gcodeFile by lazy { File(cacheDir, "plate_1.gcode") }
    private val threeMfFile by lazy { File(cacheDir, "print.3mf") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        setupWebView()
        handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "A1 Print"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Bambu A1 · 0.4 mm nozzle · textured PEI · PLA"
            setTextColor(Color.GRAY)
        })

        root.addView(label("Printer IP address"))
        ipField = field(prefs.getString("ip", "") ?: "", "e.g. 192.168.1.50", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        root.addView(ipField)
        root.addView(label("Access code (LAN mode)"))
        codeField = field(prefs.getString("code", "") ?: "", "8 characters from the printer screen", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        root.addView(codeField)
        root.addView(label("Serial number"))
        serialField = field(prefs.getString("serial", "") ?: "", "e.g. 03919A3B1234567", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        root.addView(serialField)

        root.addView(Button(this).apply {
            text = "Choose STL file"
            setOnClickListener { pickFile() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })

        fileLabel = TextView(this).apply { text = "No file chosen"; textSize = 16f; setPadding(0, dp(8), 0, dp(8)) }
        root.addView(fileLabel)

        supports = CheckBox(this).apply { text = "Supports (automatic)"; isChecked = prefs.getBoolean("supports", false) }
        brim = CheckBox(this).apply { text = "Brim (helps small or tall parts stick)"; isChecked = prefs.getBoolean("brim", false) }
        ams = CheckBox(this).apply { text = "Feed from AMS lite slot 1 (off = external spool)"; isChecked = prefs.getBoolean("ams", false) }
        root.addView(supports); root.addView(brim); root.addView(ams)

        printButton = Button(this).apply {
            text = "Slice & Print"
            textSize = 18f
            setOnClickListener { startJob(send = true) }
        }
        root.addView(printButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(12) })

        saveButton = Button(this).apply {
            text = "Slice only & save .3mf"
            setOnClickListener { startJob(send = false) }
        }
        root.addView(saveButton)

        status = TextView(this).apply { textSize = 18f; setPadding(0, dp(12), 0, dp(4)); text = "Loading slicer…" }
        root.addView(status)

        logView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.DKGRAY)
        }
        root.addView(logView)

        // The slicer runs inside a (practically invisible) WebView.
        web = WebView(this)
        root.addView(web, LinearLayout.LayoutParams(1, 1))

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun label(t: String) = TextView(this).apply { text = t; setPadding(0, dp(10), 0, 0) }

    private fun field(value: String, hint: String, type: Int) = EditText(this).apply {
        setText(value); this.hint = hint; inputType = type; isSingleLine = true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun setStatus(s: String) {
        ui.post { status.text = s }
    }

    private fun log(s: String) {
        ui.post {
            val lines = (logView.text.toString() + "\n" + s).lines().takeLast(60)
            logView.text = lines.joinToString("\n").trim()
        }
    }

    private fun setBusy(b: Boolean) {
        busy = b
        ui.post {
            printButton.isEnabled = !b
            saveButton.isEnabled = !b
            if (b) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---------------------------------------------------------- files in

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return
        when (requestCode) {
            REQ_PICK -> importModel(uri)
            REQ_SAVE -> saveThreeMfTo(uri)
        }
    }

    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND ->
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri != null) importModel(uri)
    }

    private fun importModel(uri: Uri) {
        try {
            val name = displayName(uri) ?: "model.stl"
            contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Could not open file" }
                FileOutputStream(modelFile).use { input.copyTo(it) }
            }
            if (!looksLikeStl(modelFile)) {
                modelName = null
                fileLabel.text = "That doesn't look like an STL file"
                return
            }
            modelName = name
            val kb = modelFile.length() / 1024
            fileLabel.text = "$name  ($kb KB)"
            setStatus(if (pageReady) "Ready to print" else "Loading slicer…")
        } catch (e: Exception) {
            fileLabel.text = "Couldn't read file: ${e.message}"
        }
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    private fun looksLikeStl(f: File): Boolean {
        if (f.length() < 84) return false
        FileInputStream(f).use { s ->
            val head = ByteArray(84)
            s.read(head)
            val txt = String(head, 0, 5, Charsets.US_ASCII)
            if (txt.equals("solid", true)) return true
            // binary STL: 80 byte header + uint32 triangle count, 50 bytes each
            val n = (head[80].toLong() and 0xFF) or ((head[81].toLong() and 0xFF) shl 8) or
                ((head[82].toLong() and 0xFF) shl 16) or ((head[83].toLong() and 0xFF) shl 24)
            return 84 + n * 50 == f.length()
        }
    }

    // ------------------------------------------------------------ slicer

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.addJavascriptInterface(Bridge(), "Android")
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) log("JS: ${m.message()}")
                return true
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host != HOST) return null
                return serveLocal(url.path ?: "/")
            }
        }
        web.loadUrl("https://$HOST/kiri/slicer.html")
    }

    /** Serves the bundled slicer files (and the chosen STL) to the WebView. */
    private fun serveLocal(path: String): WebResourceResponse {
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cross-Origin-Opener-Policy" to "same-origin",
            "Cross-Origin-Embedder-Policy" to "require-corp",
            "Cross-Origin-Resource-Policy" to "same-origin",
            "Cache-Control" to "no-store"
        )
        return try {
            val stream = if (path == "/input/model.stl") FileInputStream(modelFile)
            else assets.open("www" + path)
            WebResourceResponse(mimeFor(path), null, 200, "OK", headers, stream)
        } catch (e: Exception) {
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, "not found".byteInputStream())
        }
    }

    private fun mimeFor(path: String) = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "json" -> "application/json"
        "wasm" -> "application/wasm"
        "css" -> "text/css"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    private fun startJob(send: Boolean) {
        if (busy) return
        val ip = ipField.text.toString().trim()
        val code = codeField.text.toString().trim()
        val serial = serialField.text.toString().trim().uppercase()
        prefs.edit()
            .putString("ip", ip).putString("code", code).putString("serial", serial)
            .putBoolean("supports", supports.isChecked).putBoolean("brim", brim.isChecked)
            .putBoolean("ams", ams.isChecked)
            .apply()

        if (modelName == null || !modelFile.exists()) { toast("Choose an STL file first"); return }
        if (send && (ip.isEmpty() || code.isEmpty() || serial.isEmpty())) {
            toast("Fill in the printer IP, access code and serial number"); return
        }
        if (!pageReady) { toast("Slicer is still loading, try again in a moment"); return }

        sendAfterSlice = send
        setBusy(true)
        logView.text = ""
        setStatus("Slicing…")
        val opts = JSONObject()
            .put("supports", supports.isChecked)
            .put("brim", brim.isChecked)
            .put("name", modelName)
        web.evaluateJavascript("startSlice(${JSONObject.quote(opts.toString())})", null)
    }

    /** Called from JavaScript. */
    inner class Bridge {
        @JavascriptInterface fun ready() {
            pageReady = true
            setStatus(if (modelName != null) "Ready to print" else "Choose an STL to print")
            log("Slicer loaded")
        }

        @JavascriptInterface fun log(msg: String) {
            this@MainActivity.log(msg)
        }

        @JavascriptInterface fun progress(text: String) {
            setStatus(text)
        }

        @JavascriptInterface fun gcodeBegin() {
            gcodeWriter?.close()
            gcodeWriter = OutputStreamWriter(FileOutputStream(gcodeFile), Charsets.UTF_8).buffered(256 * 1024)
        }

        @JavascriptInterface fun gcodeChunk(s: String) {
            gcodeWriter?.write(s)
        }

        @JavascriptInterface fun gcodeEnd(infoJson: String) {
            gcodeWriter?.close()
            gcodeWriter = null
            val info = try { JSONObject(infoJson) } catch (_: Exception) { JSONObject() }
            Thread { afterSlice(info) }.start()
        }

        @JavascriptInterface fun fail(msg: String) {
            try { gcodeWriter?.close() } catch (_: Exception) {}
            gcodeWriter = null
            setStatus("Slicing failed")
            log(msg)
            setBusy(false)
        }
    }

    private fun afterSlice(info: JSONObject) {
        try {
            val title = (modelName ?: "print").substringBeforeLast('.')
            val seconds = info.optDouble("time", 0.0).let { if (it.isNaN()) 0L else it.toLong() }
            val grams = info.optDouble("weight", 0.0).let { if (it.isNaN()) 0.0 else it }
            log("Gcode ${gcodeFile.length() / 1024} KB, est. ${seconds / 60} min, ${"%.1f".format(grams)} g")
            setStatus("Packaging…")
            ThreeMf.build(gcodeFile, threeMfFile, title, seconds, grams)

            if (!sendAfterSlice) {
                setBusy(false)
                ui.post {
                    setStatus("Sliced. Choose where to save the .3mf")
                    val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_TITLE, "$title.3mf")
                    }
                    startActivityForResult(i, REQ_SAVE)
                }
                return
            }

            val ip = prefs.getString("ip", "")!!
            val code = prefs.getString("code", "")!!
            val serial = prefs.getString("serial", "")!!
            val remote = safeName(title) + ".3mf"

            setStatus("Uploading to printer…")
            BambuFtps(ip, code, ::log).upload(remote, threeMfFile) { sent, total ->
                setStatus("Uploading to printer… ${(sent * 100 / maxOf(total, 1L))}%")
            }
            log("Uploaded $remote")

            setStatus("Starting print…")
            val result = BambuMqtt(ip, code, serial, ::log)
                .startPrint(remote, title, prefs.getBoolean("ams", false)) { log(it) }
            setStatus(result)
        } catch (e: Exception) {
            setStatus("Failed: ${e.message ?: e.javaClass.simpleName}")
            log(e.toString())
            if (e is java.net.ConnectException || e is java.net.SocketTimeoutException) {
                log("Can't reach the printer. Check the IP, that the phone is on the same Wi-Fi, and that LAN mode is on.")
            }
        } finally {
            setBusy(false)
        }
    }

    private fun saveThreeMfTo(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.use { out -> FileInputStream(threeMfFile).use { it.copyTo(out) } }
            setStatus("Saved .3mf")
        } catch (e: Exception) {
            setStatus("Save failed: ${e.message}")
        }
    }

    private fun safeName(s: String): String {
        val clean = s.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_')
        return clean.ifEmpty { "print" }.take(40)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val HOST = "appassets.androidplatform.net"
        const val REQ_PICK = 1
        const val REQ_SAVE = 2
    }
}
