package com.example.ui.screens.downloader

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.downloader.BrowserBookmarksStore
import com.example.downloader.BrowserUrlHelper
import com.example.downloader.DownloadableMedia
import com.example.downloader.MediaKind
import com.example.downloader.MediaUrlResolver
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SmartBrowserTab(
    initialUrl: String,
    requestNonce: Long,
    browserTitle: String,
    progress: Int,
    detectedMedia: List<DownloadableMedia>,
    onMetaChanged: (url: String, title: String, progress: Int) -> Unit,
    onMediaDetected: (DownloadableMedia) -> Unit,
    onClearDetected: () -> Unit,
    onDownloadItem: (DownloadableMedia) -> Unit,
    onDownloadAll: (List<DownloadableMedia>) -> Unit,
    onShowMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val bookmarksStore = remember { BrowserBookmarksStore(context) }
    var bookmarks by remember { mutableStateOf(bookmarksStore.load()) }

    var activeUrl by remember { mutableStateOf(initialUrl.ifBlank { BrowserUrlHelper.HOME_URL }) }
    var addressText by remember {
        mutableStateOf(if (activeUrl == BrowserUrlHelper.HOME_URL) "" else activeUrl)
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var customFullscreenView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    var showMediaSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var desktopMode by remember { mutableStateOf(false) }
    var rendererCrashed by remember { mutableStateOf(false) }
    var useSoftwareLayer by remember { mutableStateOf(false) }
    var browserSessionKey by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }

    val latestPageUrl = remember { AtomicReference(activeUrl) }
    val latestPageTitle = remember { AtomicReference(browserTitle.ifBlank { "Captured Media" }) }
    val scope = rememberCoroutineScope()

    val isHomePage = activeUrl == BrowserUrlHelper.HOME_URL
    val isCurrentBookmarked = !isHomePage && bookmarks.any { it.url == activeUrl }

    fun navigateTo(rawInput: String) {
        focusManager.clearFocus()
        val resolved = BrowserUrlHelper.resolveBrowserInput(rawInput)
        activeUrl = resolved
        if (resolved == BrowserUrlHelper.HOME_URL) {
            addressText = ""
            onMetaChanged(BrowserUrlHelper.HOME_URL, "New Tab", 100)
            return
        }
        addressText = resolved
        latestPageUrl.set(resolved)
        onMetaChanged(resolved, "", 10)
        if (rendererCrashed) {
            rendererCrashed = false
            browserSessionKey++
        } else {
            webViewRef?.loadUrl(resolved)
        }
    }

    LaunchedEffect(requestNonce, initialUrl) {
        if (requestNonce > 0L) {
            navigateTo(initialUrl)
        }
    }

    fun safelyDestroyWebView(target: WebView?, crashed: Boolean = false) {
        if (target == null) return
        runCatching {
            if (!crashed) {
                target.stopLoading()
                target.onPause()
            }
            target.webChromeClient = null
            target.webViewClient = WebViewClient()
            (target.parent as? ViewGroup)?.removeView(target)
            target.removeAllViews()
            target.destroy()
        }
    }

    DisposableEffect(browserSessionKey) {
        onDispose {
            safelyDestroyWebView(webViewRef, crashed = rendererCrashed)
            webViewRef = null
        }
    }

    BackHandler(enabled = customFullscreenView != null || (!isHomePage && canGoBack)) {
        if (customFullscreenView != null) {
            runCatching { customViewCallback?.onCustomViewHidden() }
            customFullscreenView = null
            customViewCallback = null
        } else if (webViewRef?.canGoBack() == true) {
            webViewRef?.goBack()
        }
    }

    fun scanDomForMedia(wv: WebView) {
        if (rendererCrashed || isHomePage) return
        val currentPageUrl = runCatching { wv.url.orEmpty() }.getOrDefault(latestPageUrl.get())
        val pageTitle = runCatching { wv.title.orEmpty() }.getOrDefault(latestPageTitle.get()).ifBlank { "Captured Media" }
        latestPageUrl.set(currentPageUrl)
        latestPageTitle.set(pageTitle)
        val platform = MediaUrlResolver.detectPlatform(currentPageUrl)
        val cookies = runCatching { CookieManager.getInstance().getCookie(currentPageUrl).orEmpty() }.getOrDefault("")
        val js = """
            (function() {
              var out = [];
              var vids = document.querySelectorAll('video');
              for (var i = 0; i < vids.length; i++) {
                var v = vids[i];
                if (v.currentSrc && v.currentSrc.indexOf('http') === 0) out.push({t:'v', u:v.currentSrc});
                else if (v.src && v.src.indexOf('http') === 0) out.push({t:'v', u:v.src});
                var ss = v.querySelectorAll('source');
                for (var j = 0; j < ss.length; j++) {
                  if (ss[j].src && ss[j].src.indexOf('http') === 0) out.push({t:'v', u:ss[j].src});
                }
              }
              var imgs = document.querySelectorAll('img');
              for (var k = 0; k < imgs.length; k++) {
                var im = imgs[k];
                var w = im.naturalWidth || im.width || 0;
                var h = im.naturalHeight || im.height || 0;
                var src = im.currentSrc || im.src || '';
                if (im.srcset) {
                  var parts = im.srcset.split(',');
                  var bestW = -1;
                  for (var p = 0; p < parts.length; p++) {
                    var seg = parts[p].trim().split(/\s+/);
                    if (seg.length >= 1 && seg[0].indexOf('http') === 0) {
                      var pw = seg.length >= 2 ? parseInt(seg[1], 10) || 0 : 0;
                      if (pw >= bestW) {
                        bestW = pw;
                        src = seg[0];
                      }
                    }
                  }
                }
                if (src.indexOf('http') === 0 && (w >= 320 || h >= 320)) {
                  out.push({t:'p', u:src});
                }
              }
              return JSON.stringify(out.slice(0, 24));
            })();
        """.trimIndent()
        runCatching {
            wv.evaluateJavascript(js) { rawJson ->
                if (rawJson.isNullOrBlank() || rawJson == "null") return@evaluateJavascript
                runCatching {
                    val unquoted = if (rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
                        org.json.JSONTokener(rawJson).nextValue().toString()
                    } else rawJson
                    val arr = JSONArray(unquoted)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val u = obj.optString("u")
                        val t = obj.optString("t")
                        if (u.startsWith("http://") || u.startsWith("https://")) {
                            val isPhoto = t == "p"
                            if (isPhoto && shouldIgnoreImageUrl(u)) continue
                            val ua = if (desktopMode) MediaUrlResolver.DESKTOP_UA else MediaUrlResolver.MOBILE_UA
                            val hdrs = buildMap {
                                put("User-Agent", ua)
                                if (currentPageUrl.isNotBlank()) put("Referer", currentPageUrl)
                                if (cookies.isNotBlank()) put("Cookie", cookies)
                            }
                            onMediaDetected(
                                DownloadableMedia(
                                    id = MediaUrlResolver.shortHash(u),
                                    title = if (isPhoto) "${pageTitle}_photo_${i + 1}" else pageTitle,
                                    mediaUrl = u,
                                    thumbnailUrl = if (isPhoto) u else "",
                                    mimeType = if (isPhoto) "image/jpeg" else "video/mp4",
                                    qualityLabel = if (isPhoto) "Detected Photo" else "Detected Video",
                                    formatLabel = if (isPhoto) "PHOTO" else "MP4",
                                    kind = if (isPhoto) MediaKind.PHOTO else MediaKind.VIDEO,
                                    headers = hdrs,
                                    platform = platform,
                                    pageUrl = currentPageUrl
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Chrome-Style Toolbar
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { navigateTo(BrowserUrlHelper.HOME_URL) },
                            modifier = Modifier.testTag("browser_home_button")
                        ) {
                            Icon(Icons.Rounded.Home, contentDescription = "Browser Home")
                        }

                        OutlinedTextField(
                            value = addressText,
                            onValueChange = { addressText = it },
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            placeholder = { Text("Search Google or URL") },
                            leadingIcon = {
                                Icon(
                                    imageVector = when {
                                        isHomePage -> Icons.Rounded.Search
                                        BrowserUrlHelper.isSecureUrl(activeUrl) -> Icons.Rounded.Lock
                                        else -> Icons.Rounded.Public
                                    },
                                    contentDescription = null,
                                    tint = if (!isHomePage && BrowserUrlHelper.isSecureUrl(activeUrl)) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                if (addressText.isNotBlank()) {
                                    IconButton(onClick = { addressText = "" }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                                    }
                                }
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { navigateTo(addressText) }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("browser_url_input")
                        )

                        Box {
                            IconButton(
                                onClick = { showMenu = true },
                                modifier = Modifier.testTag("browser_menu_button")
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Browser Menu")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            if (webViewRef?.canGoBack() == true) webViewRef?.goBack()
                                        },
                                        enabled = canGoBack && !isHomePage
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            if (webViewRef?.canGoForward() == true) webViewRef?.goForward()
                                        },
                                        enabled = canGoForward && !isHomePage
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            webViewRef?.let { if (progress in 1..99) it.stopLoading() else it.reload() }
                                        },
                                        enabled = !isHomePage
                                    ) {
                                        Icon(
                                            if (progress in 1..99) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                            contentDescription = if (progress in 1..99) "Stop" else "Reload"
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            showMenu = false
                                            if (!isHomePage) {
                                                bookmarks = bookmarksStore.toggleBookmark(latestPageTitle.get(), activeUrl)
                                                onShowMessage(if (isCurrentBookmarked) "Bookmark removed" else "Bookmarked!")
                                            }
                                        },
                                        enabled = !isHomePage
                                    ) {
                                        Icon(
                                            if (isCurrentBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                            contentDescription = "Bookmark page"
                                        )
                                    }
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Bookmarks (${bookmarks.size})") },
                                    leadingIcon = { Icon(Icons.Rounded.Bookmark, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        showBookmarksSheet = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (desktopMode) "Switch to Mobile Site" else "Desktop Site") },
                                    leadingIcon = { Icon(Icons.Rounded.DesktopWindows, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        desktopMode = !desktopMode
                                        webViewRef?.let { wv ->
                                            wv.settings.userAgentString = if (desktopMode) {
                                                MediaUrlResolver.DESKTOP_UA
                                            } else {
                                                MediaUrlResolver.MOBILE_UA
                                            }
                                            wv.settings.useWideViewPort = true
                                            wv.settings.loadWithOverviewMode = desktopMode
                                            wv.reload()
                                        }
                                        onShowMessage(if (desktopMode) "Desktop site enabled" else "Mobile site enabled")
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy Link") },
                                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                    enabled = !isHomePage,
                                    onClick = {
                                        showMenu = false
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("URL", activeUrl))
                                        onShowMessage("Link copied")
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share Link") },
                                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                    enabled = !isHomePage,
                                    onClick = {
                                        showMenu = false
                                        runCatching {
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, activeUrl)
                                            }
                                            context.startActivity(Intent.createChooser(share, "Share link"))
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Open in External Browser") },
                                    leadingIcon = { Icon(Icons.Rounded.OpenInBrowser, contentDescription = null) },
                                    enabled = !isHomePage,
                                    onClick = {
                                        showMenu = false
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activeUrl)))
                                        }.onFailure {
                                            onShowMessage("No external browser found.")
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Clear Cache & History") },
                                    leadingIcon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null) },
                                    onClick = {
                                        showMenu = false
                                        runCatching {
                                            webViewRef?.clearCache(true)
                                            webViewRef?.clearHistory()
                                            WebStorage.getInstance().deleteAllData()
                                        }
                                        canGoBack = false
                                        canGoForward = false
                                        onShowMessage("Browser cache & history cleared")
                                    }
                                )
                            }
                        }
                    }

                    if (!isHomePage && progress in 1..99) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Main Browser Area
            when {
                isHomePage -> {
                    BrowserStartPage(
                        bookmarks = bookmarks,
                        onSearchOrNavigate = { navigateTo(it) },
                        onRemoveBookmark = { url -> bookmarks = bookmarksStore.remove(url) }
                    )
                }

                rendererCrashed -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .background(MaterialTheme.colorScheme.background)
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = "Browser Renderer Restarted",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "This device's web graphics process stopped unexpectedly. Tap below to reopen the page safely in compatibility mode.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        rendererCrashed = false
                                        browserSessionKey++
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("browser_reload_safe_mode_button")
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Reload Browser (Safe Mode)", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                else -> {
                    key(browserSessionKey) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    webViewRef = this
                                    if (useSoftwareLayer) {
                                        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        runCatching {
                                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
                                        }
                                    }
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.mediaPlaybackRequiresUserGesture = false
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.setSupportZoom(true)
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    settings.useWideViewPort = true
                                    settings.loadWithOverviewMode = desktopMode
                                    settings.setSupportMultipleWindows(true)
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    settings.userAgentString = if (desktopMode) {
                                        MediaUrlResolver.DESKTOP_UA
                                    } else {
                                        MediaUrlResolver.MOBILE_UA
                                    }
                                    runCatching {
                                        CookieManager.getInstance().setAcceptCookie(true)
                                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                    }

                                    setDownloadListener { dlUrl, userAgent, _, mimeType, contentLength ->
                                        if (dlUrl.startsWith("http://") || dlUrl.startsWith("https://")) {
                                            val page = latestPageUrl.get()
                                            val cookies = runCatching { CookieManager.getInstance().getCookie(dlUrl).orEmpty() }.getOrDefault("")
                                            val kind = when {
                                                mimeType?.startsWith("image/") == true -> MediaKind.PHOTO
                                                mimeType?.startsWith("audio/") == true -> MediaKind.AUDIO
                                                else -> MediaKind.VIDEO
                                            }
                                            val safeMime = mimeType?.takeIf { it.isNotBlank() } ?: when (kind) {
                                                MediaKind.PHOTO -> "image/jpeg"
                                                MediaKind.AUDIO -> "audio/mpeg"
                                                MediaKind.VIDEO -> "video/mp4"
                                            }
                                            val fileStem = dlUrl.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
                                                .ifBlank { latestPageTitle.get().ifBlank { "download" } }
                                            onDownloadItem(
                                                DownloadableMedia(
                                                    id = MediaUrlResolver.shortHash(dlUrl),
                                                    title = fileStem,
                                                    mediaUrl = dlUrl,
                                                    mimeType = safeMime,
                                                    qualityLabel = "Browser Download",
                                                    formatLabel = safeMime.substringAfter('/').uppercase(Locale.US),
                                                    kind = kind,
                                                    sizeBytesEstimate = contentLength,
                                                    headers = buildMap {
                                                        put("User-Agent", userAgent.ifBlank { MediaUrlResolver.MOBILE_UA })
                                                        if (page.isNotBlank()) put("Referer", page)
                                                        if (cookies.isNotBlank()) put("Cookie", cookies)
                                                    },
                                                    platform = MediaUrlResolver.detectPlatform(page),
                                                    pageUrl = page
                                                )
                                            )
                                        }
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            val u = view?.url.orEmpty()
                                            val t = view?.title.orEmpty()
                                            if (u.isNotBlank()) latestPageUrl.set(u)
                                            if (t.isNotBlank()) latestPageTitle.set(t)
                                            canGoBack = view?.canGoBack() == true
                                            canGoForward = view?.canGoForward() == true
                                            onMetaChanged(u, t, newProgress)
                                        }

                                        override fun onReceivedTitle(view: WebView?, title: String?) {
                                            val u = view?.url.orEmpty()
                                            val t = title.orEmpty()
                                            if (u.isNotBlank()) latestPageUrl.set(u)
                                            if (t.isNotBlank()) latestPageTitle.set(t)
                                            onMetaChanged(u, t, progress)
                                        }

                                        override fun onCreateWindow(
                                            view: WebView?,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: Message?
                                        ): Boolean {
                                            val hit = view?.hitTestResult
                                            val target = hit?.extra
                                            if (!target.isNullOrBlank() && (target.startsWith("http://") || target.startsWith("https://"))) {
                                                view.loadUrl(target)
                                            }
                                            return false
                                        }

                                        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                                            if (customFullscreenView != null) {
                                                runCatching { callback?.onCustomViewHidden() }
                                                return
                                            }
                                            customFullscreenView = view
                                            customViewCallback = callback
                                        }

                                        override fun onHideCustomView() {
                                            customFullscreenView = null
                                            customViewCallback = null
                                        }
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                            url?.let {
                                                activeUrl = it
                                                addressText = it
                                                latestPageUrl.set(it)
                                                canGoBack = view?.canGoBack() == true
                                                canGoForward = view?.canGoForward() == true
                                                onMetaChanged(it, view?.title.orEmpty(), 10)
                                            }
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            url?.let {
                                                activeUrl = it
                                                addressText = it
                                                latestPageUrl.set(it)
                                                canGoBack = view?.canGoBack() == true
                                                canGoForward = view?.canGoForward() == true
                                                onMetaChanged(it, view?.title.orEmpty(), 100)
                                            }
                                            if (view != null) {
                                                scanDomForMedia(view)
                                                view.postDelayed({ scanDomForMedia(view) }, 1500L)
                                                view.postDelayed({ scanDomForMedia(view) }, 3500L)
                                            }
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val u = request?.url?.toString().orEmpty()
                                            val scheme = request?.url?.scheme?.lowercase(Locale.ROOT).orEmpty()
                                            return scheme != "http" && scheme != "https" && u.isNotBlank()
                                        }

                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): WebResourceResponse? {
                                            val reqUrl = request?.url?.toString().orEmpty()
                                            if (reqUrl.startsWith("http://") || reqUrl.startsWith("https://")) {
                                                val lowerFull = reqUrl.lowercase(Locale.ROOT)
                                                val lower = reqUrl.substringBefore('?').lowercase(Locale.ROOT)
                                                val isSegmentNoise = lowerFull.contains("bytestart=") ||
                                                    lower.contains("init") ||
                                                    lower.contains("segment")
                                                val isDirectVideo = lower.endsWith(".mp4") ||
                                                    lower.endsWith(".m4v") ||
                                                    lower.endsWith(".webm") ||
                                                    lower.endsWith(".mov") ||
                                                    (lowerFull.contains("fbcdn.net") && lowerFull.contains(".mp4")) ||
                                                    (lowerFull.contains("cdninstagram.com") && lowerFull.contains(".mp4")) ||
                                                    (lowerFull.contains("tiktokcdn") && lowerFull.contains("video")) ||
                                                    (lowerFull.contains("googlevideo.com/videoplayback") && lowerFull.contains("mime=video"))
                                                if (isDirectVideo && !isSegmentNoise) {
                                                    val page = latestPageUrl.get()
                                                    val title = latestPageTitle.get().ifBlank { "Captured Video" }
                                                    val cookies = runCatching {
                                                        if (page.isNotBlank()) CookieManager.getInstance().getCookie(page).orEmpty() else ""
                                                    }.getOrDefault("")
                                                    val hdrs = buildMap {
                                                        put("User-Agent", if (desktopMode) MediaUrlResolver.DESKTOP_UA else MediaUrlResolver.MOBILE_UA)
                                                        if (page.isNotBlank()) put("Referer", page)
                                                        if (cookies.isNotBlank()) put("Cookie", cookies)
                                                    }
                                                    scope.launch {
                                                        onMediaDetected(
                                                            DownloadableMedia(
                                                                id = MediaUrlResolver.shortHash(reqUrl),
                                                                title = title,
                                                                mediaUrl = reqUrl,
                                                                mimeType = if (lower.endsWith(".webm")) "video/webm" else "video/mp4",
                                                                qualityLabel = "Captured Video Stream",
                                                                formatLabel = if (lower.endsWith(".webm")) "WEBM" else "MP4",
                                                                kind = MediaKind.VIDEO,
                                                                headers = hdrs,
                                                                platform = MediaUrlResolver.detectPlatform(page),
                                                                pageUrl = page
                                                            )
                                                        )
                                                    }
                                                }
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun onRenderProcessGone(
                                            view: WebView?,
                                            detail: RenderProcessGoneDetail?
                                        ): Boolean {
                                            val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                                detail?.didCrash() == true
                                            } else {
                                                true
                                            }
                                            Log.w("SmartBrowserTab", "WebView renderer gone (didCrash=$didCrash); recovering in software mode.")
                                            // Detach immediately and destroy asynchronously to avoid re-entrant native crashes inside Chromium's callback.
                                            runCatching { (view?.parent as? ViewGroup)?.removeView(view) }
                                            webViewRef = null
                                            useSoftwareLayer = true
                                            rendererCrashed = true
                                            view?.post { safelyDestroyWebView(view, crashed = true) }
                                            return true
                                        }
                                    }

                                    latestPageUrl.set(activeUrl)
                                    loadUrl(activeUrl)
                                }
                            }
                        )
                    }
                }
            }
        }

        // Floating Found Media Pill (visible whenever browsing a web page)
        if (!isHomePage) {
            ExtendedFloatingActionButton(
                onClick = {
                    webViewRef?.let { scanDomForMedia(it) }
                    showMediaSheet = true
                },
                icon = {
                    Icon(Icons.Rounded.DownloadForOffline, contentDescription = null)
                },
                text = {
                    Text(
                        text = if (detectedMedia.isEmpty()) "Scan Page" else "Found ${detectedMedia.size}",
                        fontWeight = FontWeight.Bold
                    )
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .testTag("browser_found_fab")
            )
        }

        // Fullscreen HTML5 Video Overlay
        customFullscreenView?.let { fsView ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { fsView },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    if (showMediaSheet) {
        DetectedMediaSheet(
            detectedMedia = detectedMedia,
            onClearDetected = onClearDetected,
            onDownloadItem = onDownloadItem,
            onDownloadAll = onDownloadAll,
            onDismiss = { showMediaSheet = false }
        )
    }

    if (showBookmarksSheet) {
        BookmarksBottomSheet(
            bookmarks = bookmarks,
            onOpenBookmark = { navigateTo(it) },
            onRemoveBookmark = { url -> bookmarks = bookmarksStore.remove(url) },
            onDismiss = { showBookmarksSheet = false }
        )
    }
}

private fun shouldIgnoreImageUrl(url: String): Boolean {
    val lower = url.lowercase(Locale.ROOT)
    return lower.contains("avatar") ||
        lower.contains("emoji") ||
        lower.contains("rsrc.php") ||
        lower.contains("static.cdninstagram.com") ||
        lower.endsWith(".svg") ||
        lower.endsWith(".ico")
}
