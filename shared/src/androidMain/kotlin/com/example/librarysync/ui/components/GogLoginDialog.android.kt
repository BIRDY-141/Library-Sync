package com.example.librarysync.ui.components

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * GOG sign-in: the user signs in on gog.com inside a real browser view, and we keep the session
 * cookies it leaves behind. GOG offers no OAuth client for third-party apps, so this is the only
 * route that needs nothing from GOG and no borrowed client credentials.
 */
@Composable
actual fun GogLoginDialog(
    onDismiss: () -> Unit,
    onGogSignedIn: (cookies: String) -> Unit,
    onError: (String) -> Unit,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var finished by remember { mutableStateOf(false) }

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
                            // width and renders as one giant input and one giant button, which
                            // is exactly what the first build showed.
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
                            // A plain WebView user agent gets sniffed; present as Chrome mobile.
                            settings.userAgentString = CHROME_MOBILE_USER_AGENT
                            webViewClient = WebViewClient()
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            // Straight to GOG's own sign-in page, not the storefront.
                            loadUrl("https://login.gog.com/login")
                            webView = this
                        }
                    },
                    onRelease = { it.destroy() },
                )
            }
        }
    }
}

/**
 * The session cookie (gog-al) is set on the .gog.com domain, so reading it for either host returns
 * it. Both are merged and de-duplicated by name because the two hosts can disagree on order.
 */
private const val CHROME_MOBILE_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Mobile Safari/537.36"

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
