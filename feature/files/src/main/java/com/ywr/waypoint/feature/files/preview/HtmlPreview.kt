package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.feature.files.R
import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ywr.waypoint.core.files.CodeLanguage
import com.ywr.waypoint.core.files.FileBackend
import com.ywr.waypoint.core.files.FileKinds
import com.ywr.waypoint.core.files.PosixPath
import com.ywr.waypoint.core.files.text.TextLoader
import com.ywr.waypoint.feature.files.CenterMessage
import com.ywr.waypoint.feature.files.ChromeAction
import com.ywr.waypoint.feature.files.LocalFilesStyle
import com.ywr.waypoint.feature.files.PreviewRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.URLDecoder

/**
 * HTML 预览用的沙箱规则（纯逻辑，可单测）：页面被放在一个不存在的虚拟源下，
 * 只有落在「HTML 文件所在目录」之内的相对资源才会从文件后端取，其余一律拒绝。
 */
internal object HtmlSandbox {
    /** `.invalid` 是保留顶级域，永远解析不到真实主机。 */
    const val ORIGIN = "https://waypoint-preview.invalid"

    /** 页面自己的地址：源 + 文件名（这样页面里的相对路径按所在目录解析）。 */
    fun pageUrl(fileName: String): String = "$ORIGIN/" + java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")

    /**
     * 把一个请求地址映射到后端路径。返回 null = 不允许（外部地址、越出目录、非 GET 之外的东西由调用方另行拦）。
     * [baseDir] 是 HTML 文件所在目录。
     */
    fun resolve(url: String, baseDir: String): String? {
        if (!url.startsWith("$ORIGIN/")) return null
        val raw = url.substring(ORIGIN.length).substringBefore('#').substringBefore('?')
        val decoded = try {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (decoded.contains('\u0000')) return null
        // 逐段检查：出现 .. 就拒绝（不靠规范化之后再比前缀，免得绕过）
        val parts = decoded.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        val resolved = PosixPath.normalize(baseDir + "/" + parts.joinToString("/"))
        return if (PosixPath.isSameOrInside(resolved, baseDir) && resolved != PosixPath.normalize(baseDir)) resolved else null
    }
}

/** 子资源单个文件的大小上限（防止一个页面把几百 MB 拉进 WebView）。 */
private const val MAX_SUBRESOURCE_BYTES = 32L * 1024 * 1024
private const val MAX_HTML_BYTES = 8 * 1024 * 1024

/**
 * 主文档的响应头：再加一层 CSP。即使拦截器有疏漏，引擎自己也不会去加载虚拟源之外的任何东西，
 * 表单也提交不出去。
 */
private val PAGE_HEADERS = mapOf(
    "Content-Security-Policy" to "default-src 'self' 'unsafe-inline' data: blob:; form-action 'none'; base-uri 'self'",
    "Cache-Control" to "no-store",
)

private class SandboxClient(
    private val backend: FileBackend,
    private val baseDir: String,
    private val pageUrl: String,
    private val pageBytes: ByteArray,
    private val onBlocked: () -> Unit,
) : WebViewClient() {

    /** 任何跳转（点链接、表单、重定向、window.location）都不放行：这是预览器，不是浏览器。 */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        onBlocked()
        return true
    }

    /**
     * 所有请求都在这里截住并**就地答复**：主文档来自已经读进内存的 HTML，子资源只能是同目录下的本地文件，
     * 其余一律给一个空的 403——没有任何请求会真的走到网络栈（另有 `blockNetworkLoads = true` 和 CSP 兜底）。
     * 只有 `data:` / `blob:` / `about:` 这类不出进程的内联地址交还给 WebView 自己处理（返回 null）。
     */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        when (request.url.scheme?.lowercase()) {
            "data", "blob", "about" -> return null
        }
        val get = request.method.equals("GET", true)
        if (get && url.substringBefore('#') == pageUrl) {
            return WebResourceResponse("text/html", "utf-8", 200, "OK", PAGE_HEADERS, ByteArrayInputStream(pageBytes))
        }
        val path = if (get) HtmlSandbox.resolve(url, baseDir) else null
        if (path != null) {
            try {
                val entry = backend.stat(path)
                if (!entry.isDirectory && entry.size <= MAX_SUBRESOURCE_BYTES) {
                    return WebResourceResponse(FileKinds.mime(entry.name), null, backend.openRead(path))
                }
            } catch (_: Exception) {
                // 不存在/读不了：按 404 处理
            }
            return empty(404, "Not Found")
        }
        onBlocked()
        return empty(403, "Blocked")
    }

    private fun empty(code: Int, reason: String) =
        WebResourceResponse("text/plain", "utf-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
}

/**
 * HTML 预览：沙箱 WebView。安全设置（逐条对应下面的代码）：
 *
 * 1. **JavaScript 默认关闭**；用户可以手动打开看动态页面，打开后仍受 2–7 约束
 * 2. **没有 JS 桥**：从不调用 `addJavascriptInterface`
 * 3. **禁用文件系统访问**：`allowFileAccess / allowContentAccess / allowFileAccessFromFileURLs /
 *    allowUniversalAccessFromFileURLs` 全部 false；页面不是用 `file://` 加载的，而是挂在虚拟源
 *    `https://waypoint-preview.invalid/` 下，内容由拦截器从文件后端喂给 WebView
 * 4. **不联网**：`blockNetworkLoads = true`；所有请求在 `shouldInterceptRequest` 里就被答复
 *    （主文档、同目录的本地资源，或 403）；主文档再带一条 CSP 响应头（`default-src 'self' …`）。
 *    外链图片/脚本/样式/追踪像素都加载不了
 * 5. **不能跳转**：`shouldOverrideUrlLoading` 一律拦下；不支持多窗口、不自动弹窗
 * 6. **不留痕**：DOM storage / 数据库 / 表单保存 / 缓存全关，定位关
 * 7. **不下载、不调起别的应用**：不设置 DownloadListener，链接不会变成 Intent
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun HtmlPreview(request: PreviewRequest) {
    val scheme = MaterialTheme.colorScheme
    var html by remember { mutableStateOf<TextLoader.Loaded?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSource by remember { mutableStateOf(false) }
    var scripts by remember { mutableStateOf(false) }
    var blocked by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val baseDir = remember(request) { PosixPath.parent(request.entry.path) ?: PosixPath.ROOT }
    val pageUrl = remember(request) { HtmlSandbox.pageUrl(request.entry.name) }

    LaunchedEffect(request) {
        try {
            html = withContext(Dispatchers.IO) {
                request.backend.openRandom(request.entry.path).use { TextLoader.load(it, MAX_HTML_BYTES) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
        }
    }

    val loaded = html
    when {
        error != null -> CenterMessage(tx(R.string.fm_can_t_read_this_file), detail = error, isError = true)
        loaded == null -> CenterMessage(tx(R.string.fm_opening))
        else -> Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().background(scheme.surface).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChromeAction(if (showSource) tx(R.string.fm_view_page) else tx(R.string.fm_view_source), emphasized = true) { showSource = !showSource }
                ChromeAction(if (scripts) tx(R.string.fm_scripts_on) else tx(R.string.fm_scripts_off)) {
                    scripts = !scripts
                    blocked = 0
                }
                Text(
                    tx(R.string.fm_sandbox_offline_no_file_access) + if (blocked > 0) tx(R.string.fm_html_blocked, blocked) else "",
                    modifier = Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (loaded.truncated) {
                Text(
                    tx(R.string.fm_the_file_is_over_mb_only, MAX_HTML_BYTES / 1024 / 1024),
                    modifier = Modifier.fillMaxWidth().background(scheme.surfaceVariant).padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (showSource) {
                TextPreview(request.backend, request.entry, CodeLanguage.Xml)
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.apply {
                                javaScriptEnabled = false
                                allowFileAccess = false
                                allowContentAccess = false
                                @Suppress("DEPRECATION")
                                allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                allowUniversalAccessFromFileURLs = false
                                blockNetworkLoads = true
                                domStorageEnabled = false
                                @Suppress("DEPRECATION")
                                databaseEnabled = false
                                @Suppress("DEPRECATION")
                                saveFormData = false
                                setGeolocationEnabled(false)
                                setSupportMultipleWindows(false)
                                javaScriptCanOpenWindowsAutomatically = false
                                mediaPlaybackRequiresUserGesture = true
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                // 普通网页的阅读体验：按内容宽度排版、允许双指缩放
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                builtInZoomControls = true
                                displayZoomControls = false
                            }
                            webViewClient = SandboxClient(
                                request.backend, baseDir, pageUrl, loaded.text.toByteArray(Charsets.UTF_8),
                            ) { post { blocked++ } }
                            webView = this
                        }
                    },
                    update = { view ->
                        // 首次进入、或切换了脚本开关：按新设置重新加载
                        val tag = if (scripts) 1 else 0
                        if (view.tag != tag) {
                            view.tag = tag
                            view.settings.javaScriptEnabled = scripts
                            // 不用 loadDataWithBaseURL（它在内部把主文档变成 data: 地址，相对路径和同源判断都会变味）：
                            // 直接加载虚拟源上的地址，主文档由 SandboxClient 答复
                            view.loadUrl(pageUrl)
                        }
                    },
                )
            }
        }
    }
}
