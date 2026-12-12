package com.example.librarysync.ui.components

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * EA sign-in.
 *
 * EA's own login page is opened in the view, and when it finishes EA redirects to
 * nucleus:rest#access_token=... - a custom scheme, so the token arrives in the URL and the app
 * never handles the password. Verified against the flow the open source EA integrations use:
 * accounts.ea.com/connect/auth with client_id ORIGIN_JS_SDK, response_type=token,
 * redirect_uri=nucleus:rest.
 */
@Composable
actual fun EaLoginDialog(
    onDismiss: () -> Unit,
    onEaSignedIn: (accessToken: String) -> Unit,
    onEaCode: (code: String, clientId: String, clientSecret: String) -> Unit,
    onError: (String) -> Unit,
) {
    var finished by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val clientIdentity = remember {
        runCatching {
            context.assets.open("secrets.properties").bufferedReader().useLines { lines ->
                val map = lines.mapNotNull { line ->
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
                        null
                    } else {
                        trimmed.substringBefore("=") to trimmed.substringAfter("=")
                    }
                }.toMap()
                (map["ea.client.id"].orEmpty() to map["ea.client.secret"].orEmpty())
            }
        }.getOrDefault("" to "")
    }
    // EA's juno login refuses this client with "Service limitations apply". So sign in on EA's
    // normal web login first, then ask for the token with the session that page leaves behind.
    var askedForToken by remember { mutableStateOf(false) }
    var triedWebLoginUrl by remember { mutableStateOf(false) }
    val logLines = remember { mutableStateListOf<String>() }
    val listState = rememberLazyListState()

    fun log(line: String) {
        if (logLines.size > 40) logLines.removeAt(0)
        logLines.add(line)
    }

    LaunchedEffect(logLines.size) {
        if (logLines.isNotEmpty()) listState.animateScrollToItem(logLines.size - 1)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.padding(8.dp).weight(1f)) {
                        ConnectSheetHeader("EA")
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    // Done is the completion path: if the redirect has not fired yet, ask EA for
                    // the token from whatever session the page holds instead of doing nothing.
                    TextButton(
                        onClick = {
                            if (finished) {
                                statusText = "Finishing the EA sign-in..."
                            } else {
                                statusText = "Checking the EA session on this page..."
                                log("Done: asking EA for the token")
                                webView?.loadUrl(EA_TOKEN_URL)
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
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.userAgentString = EA_CHROME_USER_AGENT
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    val url = request.url?.toString().orEmpty()
                                    if (url.startsWith("qrc:", ignoreCase = true)) {
                                        val code = Regex("code=([^&]+)").find(url)?.groupValues?.get(1)
                                        if (code != null) {
                                            log("authorization code received")
                                            finished = true
                                            onEaCode(code, clientIdentity.first, clientIdentity.second)
                                        } else {
                                            log("EA redirect arrived without a code")
                                            onError("EA returned without a code. Try signing in again.")
                                        }
                                        return true
                                    }
                                    if (url.startsWith("nucleus:rest", ignoreCase = true)) {
                                        val token = tokenFromRedirect(url)
                                        if (token != null) {
                                            // Say that a token arrived, never what it is.
                                            log("token received (" + token.length + " chars)")
                                            finished = true
                                            onEaSignedIn(token)
                                        } else {
                                            log("redirect arrived without a token")
                                            onError("EA returned without a token. Try signing in again.")
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    log("loaded " + safeUrl(url))
                                    super.onPageFinished(view, url)
                                    val current = url.orEmpty()
                                    if (finished || current.startsWith("nucleus:", ignoreCase = true)) return
                                    // If EA shows its refusal page again, say so in the log: that is
                                    // the difference between our request and the account/region.
                                    view.evaluateJavascript(
                                        "(document.body&&document.body.innerText||'').indexOf('Service limitations')>=0?'refused':'ok'",
                                    ) { result ->
                                        if (result.contains("refused")) log("EA showed its limitations page here")
                                    }
                                    val host = runCatching { java.net.URI(current).host.orEmpty() }.getOrDefault("")
                                    val onLoginPage = host.contains("signin.ea.com") ||
                                        host.contains("accounts.ea.com") ||
                                        current.contains("/login", ignoreCase = true)
                                    if (!onLoginPage && host.endsWith("ea.com") && !askedForToken) {
                                        // Signed in on EA's own pages: now ask for a token, silently.
                                        askedForToken = true
                                        log("signed in, asking for the token")
                                        view.loadUrl(EA_TOKEN_URL)
                                    }
                                    if (current.contains("accounts.ea.com/connect/auth") && !finished) {
                                        // The token request came back as a page: EA has no session
                                        // to answer from yet, so say that instead of staying silent.
                                        statusText = "EA has no signed-in session on this page yet. " +
                                            "Sign in above, then tap Done again."
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    errorResponse: WebResourceResponse,
                                ) {
                                    log("HTTP " + errorResponse.statusCode + " " + safeUrl(request.url?.toString()))
                                    super.onReceivedHttpError(view, request, errorResponse)
                                }
                            }

                            log("opening EA sign-in")
                            loadUrl(EA_PC_AUTH_URL)
                            webView = this
                        }
                    },
                    onRelease = { it.destroy() },
                )

                LocalOnlyDisclaimer("EA")

                statusText?.let { line ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                if (logLines.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ) {
                        LazyColumn(state = listState, modifier = Modifier.padding(8.dp)) {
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

/** The PC client's login: the one EA still serves an outside app. */
private const val EA_PC_AUTH_URL =
    "https://accounts.ea.com/connect/auth?response_type=code&client_id=JUNO_PC_CLIENT" +
        "&redirect_uri=qrc:///html/login_successful.html&display=junoClient/login&locale=en_US"

/** EA's ordinary web login, the page a person signs in on in a browser. */
private const val EA_LOGIN_URL = "https://www.ea.com/login"

/**
 * The token request, made after the web login has left its session cookies behind. prompt=none
 * asks EA to answer from that session instead of showing a login page again.
 */
private const val EA_TOKEN_URL =
    "https://accounts.ea.com/connect/auth?client_id=ORIGIN_JS_SDK&response_type=token" +
        "&redirect_uri=nucleus:rest&prompt=none&locale=en_US"

/** The first page this dialog used to open directly; kept for the record, not used. */
private const val EA_AUTH_URL =
    "https://accounts.ea.com/connect/auth?client_id=ORIGIN_JS_SDK&response_type=token" +
        "&redirect_uri=nucleus:rest&prompt=login&locale=en_US"

private const val EA_CHROME_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Mobile Safari/537.36"

/** nucleus:rest#access_token=...&token_type=Bearer&expires_in=... */
internal fun tokenFromRedirect(url: String): String? {
    val fragment = url.substringAfter('#', "")
    if (fragment.isBlank()) return null
    return fragment.split("&")
        .map { it.split("=", limit = 2) }
        .firstOrNull { it.size == 2 && it[0] == "access_token" }
        ?.get(1)
        ?.takeIf { it.isNotBlank() }
}
