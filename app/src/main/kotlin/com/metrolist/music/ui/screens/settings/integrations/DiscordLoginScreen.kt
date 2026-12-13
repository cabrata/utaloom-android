package com.metrolist.music.ui.screens.settings.integrations

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.metrolist.music.R
import com.metrolist.music.constants.DiscordAvatarKey
import com.metrolist.music.constants.DiscordNameKey
import com.metrolist.music.constants.DiscordUsernameKey
import com.metrolist.music.discord.DiscordRpcManager
import com.metrolist.music.ui.screens.WebLoginHeader
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.launch
import timber.log.Timber
import java.net.URI

private const val TOKEN_SNIPPET = """
    (function () {
      try {
        var frame = document.createElement('iframe');
        document.body.appendChild(frame);
        var token = frame.contentWindow.localStorage.token;
        document.body.removeChild(frame);
        alert(token ? token.slice(1, -1) : '');
      } catch (e) {
        alert('');
      }
    })()
"""

private const val MAX_TOKEN_ATTEMPTS = 12
private const val TOKEN_RETRY_MS = 500L

private val DISCORD_SESSION_ORIGINS = listOf(
    "https://discord.com",
    "https://ptb.discord.com",
    "https://canary.discord.com",
    "https://discordapp.com",
)

private val DISCORD_TOKEN_REGEX = Regex("^(mfa\\.[A-Za-z0-9_-]{20,}|[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{20,})$")

/** Discord WebView login may only navigate on Discord's own hosts. */
internal fun isAllowedDiscordWebUrl(url: String?): Boolean {
    val host = runCatching { URI(url ?: return false).host?.lowercase() }.getOrNull() ?: return false
    return host == "discord.com" ||
        host.endsWith(".discord.com") ||
        host == "discordapp.com" ||
        host.endsWith(".discordapp.com")
}

/** Checks that a candidate string looks like a Discord user token. */
internal fun isDiscordTokenShape(token: String): Boolean {
    val trimmed = token.trim().removeSurrounding("\"")
    if (trimmed.length < 24 || trimmed.length > 256) return false
    return DISCORD_TOKEN_REGEX.matches(trimmed)
}

private fun isSignedInDiscordUrl(url: String?): Boolean {
    val path = runCatching { URI(url ?: return false).path }.getOrNull() ?: return false
    return path.startsWith("/app") || path.startsWith("/channels")
}

/**
 * Clears Discord's WebView cookies and storage without touching other providers
 * (e.g., Google / Spotify) stored in the shared CookieManager.
 */
fun clearDiscordWebSession() {
    runCatching {
        val cookies = CookieManager.getInstance()
        DISCORD_SESSION_ORIGINS.forEach { origin ->
            cookies.getCookie(origin)?.split(";")
                ?.map { it.substringBefore("=").trim() }
                ?.filter { it.isNotEmpty() }
                ?.forEach { name ->
                    cookies.setCookie(origin, "$name=; Max-Age=0; path=/")
                }
        }
        cookies.flush()
    }
    runCatching {
        val storage = WebStorage.getInstance()
        DISCORD_SESSION_ORIGINS.forEach { origin ->
            storage.deleteOrigin(origin)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DiscordLoginScreen(
    navController: NavController,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var hasError by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    fun goBack() {
        if (webViewRef?.canGoBack() == true) {
            webViewRef?.goBack()
        } else {
            navController.navigateUp()
        }
    }

    fun reload() {
        webViewRef?.let { view ->
            hasError = false
            progress = 0
            isLoading = true
            view.reload()
        }
    }

    BackHandler(onBack = ::goBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        WebLoginHeader(
            title = stringResource(R.string.discord_login_title),
            subtitle = stringResource(
                when {
                    isSaving -> R.string.discord_status_authorizing
                    hasError -> R.string.discord_login_error
                    else -> R.string.discord_connect_description
                },
            ),
            onBack = navController::navigateUp,
        ) {
            IconButton(onClick = ::reload, enabled = webViewRef != null && !isSaving) {
                Icon(
                    painter = painterResource(R.drawable.sync),
                    contentDescription = stringResource(R.string.discord_retry),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )

                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowFileAccess = false
                            allowContentAccess = false
                            userAgentString = settings.userAgentString
                                .replace("; wv", "")
                                .replace(Regex("Version/[0-9.]+ "), "")
                        }

                        var captured = false
                        var attempts = 0

                        fun harvestToken() {
                            if (captured || attempts >= MAX_TOKEN_ATTEMPTS) return
                            attempts++
                            evaluateJavascript(TOKEN_SNIPPET, null)
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val url = request.url.toString()
                                if (!isAllowedDiscordWebUrl(url)) return true
                                if (isSignedInDiscordUrl(url)) harvestToken()
                                return false
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                hasError = false
                                progress = 0
                                isLoading = true
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                if (isAllowedDiscordWebUrl(url) && isSignedInDiscordUrl(url)) {
                                    harvestToken()
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                if (isAllowedDiscordWebUrl(url) && isSignedInDiscordUrl(url)) {
                                    harvestToken()
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    isLoading = false
                                    hasError = true
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?,
                            ) {
                                if (request?.isForMainFrame == true && (errorResponse?.statusCode ?: 0) >= 500) {
                                    isLoading = false
                                    hasError = true
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView?,
                                handler: SslErrorHandler?,
                                error: SslError?,
                            ) {
                                handler?.cancel()
                                isLoading = false
                                hasError = true
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }

                            override fun onJsAlert(
                                view: WebView,
                                url: String,
                                message: String,
                                result: JsResult,
                            ): Boolean {
                                result.confirm()
                                if (captured) return true
                                val candidate = message.trim().removeSurrounding("\"")
                                if (!isAllowedDiscordWebUrl(view.url) || !isDiscordTokenShape(candidate)) {
                                    view.postDelayed({ harvestToken() }, TOKEN_RETRY_MS)
                                    return true
                                }

                                captured = true
                                isSaving = true
                                view.visibility = View.GONE
                                coroutineScope.launch {
                                    val loginResult = DiscordRpcManager.loginWithToken(candidate)
                                    loginResult.onSuccess { user ->
                                        context.safeDataStoreEdit { prefs ->
                                            prefs[DiscordUsernameKey] = user.username
                                            prefs[DiscordNameKey] = user.name
                                            prefs[DiscordAvatarKey] = user.avatar.orEmpty()
                                        }
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.discord_login_success),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                        navController.navigateUp()
                                    }.onFailure { err ->
                                        Timber.tag("DiscordSvc").w(err, "Discord WebView login failed")
                                        isSaving = false
                                        captured = false
                                        hasError = true
                                    }
                                }
                                return true
                            }
                        }

                        webViewRef = this
                        loadUrl("https://discord.com/login")
                    }
                },
                update = { view ->
                    view.visibility = if (!hasError && !isSaving) View.VISIBLE else View.INVISIBLE
                },
                onRelease = { view ->
                    if (webViewRef === view) webViewRef = null
                    view.destroy()
                },
            )

            if (!hasError && (isLoading || isSaving)) {
                val progressModifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                if (isSaving || progress == 0) {
                    LinearProgressIndicator(modifier = progressModifier)
                } else {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = progressModifier,
                    )
                }
            }

            if (hasError) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.error),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.discord_login_error),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = ::reload) {
                        Text(stringResource(R.string.discord_retry))
                    }
                }
            }
        }
    }
}
