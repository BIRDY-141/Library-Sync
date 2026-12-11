package com.example.librarysync.ui.components

import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * GOG sign-in: the user signs in on gog.com inside a real browser view, and we keep the session
 * cookies it leaves behind. GOG offers no OAuth client for third-party apps, so this is the only
 * route that needs nothing from GOG and no borrowed client credentials.
 *
 * The page has been rendering badly in the view, so the dialog also carries a small on-screen log
 * of load errors, HTTP errors and console messages. A screenshot of it says what the view is
 * failing on instead of leaving us to guess.
 */
@Composable
actual fun GogLoginDialog(
    onDismiss: () -> Unit,
    onGogSignedIn: (cookies: String) -> Unit,
    onError: (String) -> Unit,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }
    val logLines = remember { mutableStateListOf<String>() }
    val listState = rememberLazyListState()

    fun log(line: String) {
        if (logLines.size > 60) logLines.removeAt(0)
        logLines.add(line)
    }

    // Finishing should not need a tap: the moment the session cookie lands, the sign-in is done.
    LaunchedEffect(Unit) {
        while (!finished) {
            delay(700)
            val cookies = collectGogCookies()
            if (cookies.contains("gog-al=") || cookies.contains("gog_us=")) {
                finished = true
                onGogSignedIn(cookies)
            }
        }
    }

    LaunchedEffect(logLines.size) {
        if (logLines.isNotEmpty()) listState.animateScrollToItem(logLines.size - 1)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Sign in to GOG",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(8.dp).weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    // Fallback only: the dialog closes itself as soon as the session appears.
                    TextButton(
                        onClick = {
                            val cookies = collectGogCookies()
                            if (cookies.isBlank()) {
                                onError("No GOG session found yet. Finish signing in, then tap Done.")
                            } else {
                                finished = true
                                onGogSignedIn(cookies)
                            }
                        },
                    ) {
                        Text("Done")
                    }
                }

                AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { context ->
                        WebView(context).apply {
                            // GOG's login page is a normal web app that expects a real browser
                            // viewport. Without the wide-viewport pair it lays out at its own
                            // width and renders as one giant input and one giant button.
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            settings.userAgentString = CHROME_MOBILE_USER_AGENT

                            // Third-party cookies first: the sign-in widget runs on its own host.
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView, url: String?) {
                                    log("loaded " + shorten(url))
                                    super.onPageFinished(view, url)
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    log(
                                        "ERR " + error.errorCode + " " + shorten(request.url?.toString()) +
                                            " " + error.description,
                                    )
                                    super.onReceivedError(view, request, error)
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    errorResponse: WebResourceResponse,
                                ) {
                                    log(
                                        "HTTP " + errorResponse.statusCode + " " +
                                            shorten(request.url?.toString()),
                                    )
                                    super.onReceivedHttpError(view, request, errorResponse)
                                }
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                    log(
                                        "JS " + shorten(message.message()) + " @" + message.lineNumber(),
                                    )
                                    return true
                                }
                            }

                            log("opening login.gog.com")
                            // Straight to GOG's own sign-in page, not the storefront.
                            loadUrl("https://login.gog.com/login")
                            webView = this
                        }
                    },
                    onRelease = { it.destroy() },
                )

                if (logLines.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.padding(8.dp),
                        ) {
                            items(logLines) { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val CHROME_MOBILE_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Mobile Safari/537.36"

private fun shorten(value: String?): String {
    if (value == null) return "-"
    val trimmed = value.substringAfter("://", value)
    return if (trimmed.length <= 70) trimmed else trimmed.take(70) + "..."
}

/**
 * The session cookie (gog-al) is set on the .gog.com domain, so reading it for either host returns
 * it. Both are merged and de-duplicated by name because the two hosts can disagree on order.
 */
private fun collectGogCookies(): String {
    val manager = CookieManager.getInstance()
    val seen = LinkedHashMap<String, String>()
    for (host in listOf("https://www.gog.com", "https://embed.gog.com", "https://login.gog.com")) {
        val raw = manager.getCookie(host) ?: continue
        for (pair in raw.split(";")) {
            val trimmed = pair.trim()
            val name = trimmed.substringBefore("=", "")
            if (name.isNotEmpty() && name !in seen) seen[name] = trimmed
        }
    }
    return seen.values.joinToString("; ")
}
