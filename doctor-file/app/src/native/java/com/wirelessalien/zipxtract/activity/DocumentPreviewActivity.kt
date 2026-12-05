package com.wirelessalien.zipxtract.activity

import com.wirelessalien.zipxtract.nativeui.AndroidFolderAccess
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.wirelessalien.zipxtract.nativeui.DocumentPdfPages
import com.wirelessalien.zipxtract.nativeui.DocumentTextEncoding
import com.wirelessalien.zipxtract.nativeui.FileHandoff
import com.wirelessalien.zipxtract.nativeui.Palette
import com.wirelessalien.zipxtract.nativeui.dp
import com.wirelessalien.zipxtract.nativeui.iconButton
import com.wirelessalien.zipxtract.nativeui.label
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

internal class DocumentPreviewActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val palette by lazy { Palette(this) }
    private lateinit var body: FrameLayout
    private lateinit var status: TextView
    private var viewer: WebView? = null
    private var pdfPages: DocumentPdfPages? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = intent.getStringExtra(EXTRA_PATH)?.let(AndroidFolderAccess::file)
        val type = file?.let(::pageFor)
        if (file == null || type == null) {
            finish()
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !palette.dark
            isAppearanceLightNavigationBars = !palette.dark
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.page)
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(iconButton("back", "返回") { finish() }, LinearLayout.LayoutParams(dp(48), -1))
            addView(label(file.name, 16f, palette.text, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(label("打开方式", 13f, palette.blue, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
                background = palette.pressable(Color.TRANSPARENT, dp(16).toFloat())
                setOnClickListener { openElsewhere(file) }
            }, LinearLayout.LayoutParams(-2, -1))
        }
        status = label("正在打开…", 15f, palette.secondary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), 0, dp(24), 0)
        }
        body = FrameLayout(this).apply { addView(status, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { checkFile(file, type) }.getOrElse { it.message ?: "当前无法读取文件" }
            }
            if (failure == null) showDocument(file, type) else status.text = failure
        }
    }

    private fun checkFile(file: File, page: String): String? = when {
        !file.isFile || !file.canRead() -> "文件已移动或当前无法读取"
        page != "pdfsimple" && file.length() > MAX_DOCUMENT_BYTES -> "此文件较大，请使用打开方式选择其他应用"
        !withinUnpackedLimit(file) -> "此文档展开后较大，请使用打开方式选择其他应用"
        else -> null
    }

    private fun withinUnpackedLimit(file: File): Boolean {
        // Binary Word and Excel documents also use this viewer. Only inspect a ZIP directory
        // for ZIP-backed formats, and leave parse errors to the corresponding format reader.
        if (file.extension.lowercase(Locale.ROOT) in setOf("doc", "xls", "rtf", "pdf", "csv", "txt")) return true
        return runCatching {
            AndroidFolderAccess.withLocalInput(file) { local -> ZipFile(local).use { zip ->
                var total = 0L
                for (entry in zip.entries()) {
                    val size = entry.size.coerceAtLeast(0)
                    if (size > MAX_UNPACKED_BYTES - total) return@use false
                    total += size
                }
                true
            } }
        }.getOrDefault(!AndroidFolderAccess.remote(file))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showDocument(file: File, page: String) {
        val web = runCatching { WebView(this) }.getOrElse {
            status.text = "系统WebView不可用，可使用打开方式选择其他应用"
            return
        }
        viewer = web
        val extension = file.extension.lowercase(Locale.ROOT)
        val documentPath = "/doc/file.$extension"
        val pdf = if (page == "pdfsimple") DocumentPdfPages(file) else null
        pdfPages = pdf
        val pageUrl = Uri.parse("https://$OFFICE_HOST$ASSET_PATH$page.html").buildUpon()
            .appendQueryParameter("name", file.name)
            .appendQueryParameter("ext", extension)
            .appendQueryParameter("type", page)
            .appendQueryParameter("night", if (palette.dark) "1" else "0")
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = true
        }
        web.setBackgroundColor(palette.page)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.scheme == "data" || url.scheme == "blob") return null
                if (request.method != "GET" || url.scheme != "https" || url.host != OFFICE_HOST ||
                    url.port != -1 || url.userInfo != null) return missing()
                val path = url.path ?: return missing()
                if (path.startsWith("/render/") && pdf != null) {
                    return runCatching { pdf.respond(url) }.getOrNull() ?: missing()
                }
                if (path == documentPath && pdf == null) {
                    return runCatching {
                        val encoding = if (extension == "txt" || extension == "csv") DocumentTextEncoding.guess(file) else null
                        resource("application/octet-stream", AndroidFolderAccess.input(file), encoding)
                    }.getOrElse { missing() }
                }
                if (!path.startsWith(ASSET_PATH)) return missing()
                val asset = path.removePrefix(ASSET_PATH)
                if (!ASSET_FILE.matches(asset)) return missing()
                val mime = when (asset.substringAfterLast('.')) {
                    "html" -> "text/html"
                    "js" -> "text/javascript"
                    "css" -> "text/css"
                    else -> return missing()
                }
                return runCatching { resource(mime, assets.open("office/$asset")) }.getOrElse { missing() }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                releaseViewer()
                status.visibility = View.VISIBLE
                status.text = "文档预览已中断，可使用打开方式选择其他应用"
                return true
            }
        }
        status.visibility = View.GONE
        body.addView(web, FrameLayout.LayoutParams(-1, -1))
        web.loadUrl(pageUrl.toString())
    }

    private fun openElsewhere(file: File) {
        scope.launch {
            try {
                val outgoing = withContext(Dispatchers.IO) {
                    FileHandoff(this@DocumentPreviewActivity).viewIntent(file, preferMediaStore = false)
                }
                val chooser = Intent.createChooser(outgoing, "打开方式").apply {
                    putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                        arrayOf(ComponentName(this@DocumentPreviewActivity, MainActivity::class.java)))
                }
                startActivity(chooser)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(this@DocumentPreviewActivity, "当前无法交给其他应用打开", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun releaseViewer() {
        val web = viewer ?: return
        viewer = null
        body.removeView(web)
        web.destroy()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseViewer()
        pdfPages?.let { pages -> CoroutineScope(Dispatchers.IO).launch { pages.close() } }
        pdfPages = null
        super.onDestroy()
    }

    private fun resource(mime: String, input: InputStream, encoding: String? = null): WebResourceResponse {
        val headers = mutableMapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store")
        if (encoding != null) headers["X-Gander-Encoding"] = encoding
        return WebResourceResponse(mime, if (mime == "application/octet-stream") null else "UTF-8",
            200, "OK", headers, input)
    }

    private fun missing() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
        emptyMap(), ByteArrayInputStream(ByteArray(0)))

    companion object {
        private const val EXTRA_PATH = "document.path"
        private const val OFFICE_HOST = "appassets.androidplatform.net"
        private const val ASSET_PATH = "/assets/office/"
        private const val MAX_DOCUMENT_BYTES = 64L * 1024 * 1024
        private const val MAX_UNPACKED_BYTES = 192L * 1024 * 1024
        private val ASSET_FILE = Regex("(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\\.(?:html|js|css)")

        private fun pageFor(file: File): String? = when (file.extension.lowercase(Locale.ROOT)) {
            "docx", "docm", "dotx", "dotm" -> "docx"
            "doc", "rtf" -> "prose"
            "xlsx", "xls", "xlsm", "xlsb", "xltx", "xltm", "csv" -> "xlsx"
            "pdf" -> "pdfsimple"
            "txt" -> "text"
            "pptx", "pptm", "ppsx", "potx" -> "pptx"
            else -> null
        }

        fun intentFor(context: Context, file: File): Intent? =
            pageFor(file)?.let { Intent(context, DocumentPreviewActivity::class.java).putExtra(EXTRA_PATH, file.path) }
    }
}
