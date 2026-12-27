package dev.lattice.edge.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

private const val BOARD_PREVIEW_URL = "https://lattice.local/board"
private const val BOARD_PREVIEW_ASSET = "board_v024.html"

/**
 * Offline sandboxed WebView preview of the verified `board_v024.html` 72-node visual board.
 *
 * All network and non-asset requests are fail-closed with HTTP 403, navigation is blocked,
 * file/content access is disabled, and zero `@JavascriptInterface` bridges are exposed.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BoardVisualPreviewScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val webView = remember(context) {
        WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse {
                    val requestedUrl = request?.url?.toString()
                    return if (requestedUrl == BOARD_PREVIEW_URL) {
                        WebResourceResponse(
                            "text/html",
                            "utf-8",
                            context.assets.open(BOARD_PREVIEW_ASSET),
                        )
                    } else {
                        blockedResponse()
                    }
                }

                @Suppress("DEPRECATION")
                override fun shouldInterceptRequest(
                    view: WebView?,
                    url: String?,
                ): WebResourceResponse {
                    return if (url == BOARD_PREVIEW_URL) {
                        WebResourceResponse(
                            "text/html",
                            "utf-8",
                            context.assets.open(BOARD_PREVIEW_ASSET),
                        )
                    } else {
                        blockedResponse()
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean = true

                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    url: String?,
                ): Boolean = true
            }
            loadUrl(BOARD_PREVIEW_URL)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
