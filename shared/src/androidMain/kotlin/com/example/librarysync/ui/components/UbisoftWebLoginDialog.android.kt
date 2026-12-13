package com.example.librarysync.ui.components

import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.librarysync.domain.model.UbisoftSession
import org.json.JSONObject

/**
 * Ubisoft sign-in on Ubisoft's own page, the same shape as EA's and GOG's.
 *
 * The page signs in on connect.ubisoft.com and keeps the session in its own local storage
 * (`PRODloginData`). When the page reaches its own /ready address, this view moves it to
 * connect.ubisoft.com/change_domain and reads that storage back, which is the route Ubisoft's
 * other clients use. The password never touches a field this app draws.
 */
@Composable
actual fun UbisoftWebLoginDialog(
    loginUrl: String,
    onDismiss: () -> Unit,
    onSignedIn: (UbisoftSession) -> Unit,
    onError: (String) -> Unit,
) {
    var status by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Box(modifier = Modifier.padding(8.dp).weight(1f)) {
                        ConnectSheetHeader("Ubisoft")
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = "Sign in on Ubisoft's own page below. This window closes by itself " +
                            "when Ubisoft hands the session back.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                status?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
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
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.userAgentString = CHROME_ANDROID_UA
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            CookieManager.getInstance().flush()

                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (finished) return
                                    val current = url.orEmpty()
                                    if (current.contains("connect.ubisoft.com/ready")) {
                                        // Ubisoft's own page says the sign-in is done; move to the
                                        // address its clients read the session from.
                                        view.evaluateJavascript(UBISOFT_TO_CHANGE_DOMAIN_JS, null)
                                        return
                                    }
                                    if (current.contains("connect.ubisoft.com/change_domain")) {
                                        view.evaluateJavascript(UBISOFT_READ_STORAGE_JS) { result ->
                                            if (finished) return@evaluateJavascript
                                            val raw = runCatching {
                                                org.json.JSONTokener(result).nextValue() as? String
                                            }.getOrNull()
                                            val session = parseUbisoftLoginData(raw)
                                            if (session == null) {
                                                status = "Ubisoft has not finished signing you in yet."
                                                return@evaluateJavascript
                                            }
                                            finished = true
                                            onSignedIn(session)
                                        }
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    status = "The Ubisoft page could not load (code " +
                                        error.errorCode + "). Check the connection and try again."
                                    super.onReceivedError(view, request, error)
                                }
                            }

                            loadUrl(loginUrl)
                        }
                    },
                    onRelease = { it.destroy() },
                )

                LocalOnlyDisclaimer("Ubisoft")
            }
        }
    }
}

/** Ubisoft's page reports completion at /ready; its clients read the session from this address. */
private const val UBISOFT_TO_CHANGE_DOMAIN_JS =
    "window.location.replace('https://connect.ubisoft.com/change_domain/');"

/**
 * Returns PRODloginData (the session) as a JSON string. `loginData` inside it is what the other
 * clients parse; the remember-me ticket rides along for a silent renewal.
 */
private const val UBISOFT_READ_STORAGE_JS = """
(function(){
  try {
    var raw = localStorage.getItem('PRODloginData');
    if (!raw) return null;
    var parsed = JSON.parse(raw);
    var data = parsed && parsed.loginData ? parsed.loginData : parsed;
    var rm = localStorage.getItem('PRODrememberMe');
    if (rm && !data.rememberMeTicket) {
      try { var r = JSON.parse(rm); data.rememberMeTicket = r.rememberMeTicket || ''; } catch (e) {}
    }
    return JSON.stringify(data);
  } catch (e) { return null; }
})()
"""

private const val CHROME_ANDROID_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/131.0.0.0 Mobile Safari/537.36"
