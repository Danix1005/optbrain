@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.composables.icons.lucide.*
import ua.brainopt.app.*

/**
 * Справжній сайт Brain у вікні додатка. Пароль і перевірку «я не робот» вводить користувач: додаток їх не бачить і не зберігає.
 * journal: показати журнал замовлень, а не лише ввійти.
 */
@Composable
fun SiteScreen(vm: MainViewModel, journal: Boolean) {
    var progress by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val zoom = textZoom()
    BackHandler { web?.takeIf { it.canGoBack() }?.goBack() ?: vm.back() }
    DisposableEffect(Unit) { onDispose { if (vm.stack.lastOrNull() !is Screen.Site) vm.siteClosed(journal) } }
    SubScreen(if (journal) "Сайт Brain" else "Вхід на сайт Brain", vm::back) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            Muted(if (journal) "Це сам сайт: бронювання, відвантаження й закриття тут справжні."
                else "Увійдіть на сайті Brain. Додаток не бачить і не зберігає цей пароль, а лише читає ваш журнал замовлень і звіти.",
                Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp))
            if (progress < 100) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth())
            if (error) Notice("Сайт не відкрився", "Перевірте інтернет і спробуйте ще раз.", "Повторити", Lucide.TriangleAlert) { error = false; web?.loadUrl(Site.journal) }
            AndroidView({ context -> siteView(context, vm, journal, { progress = it }, { error = it }).also { web = it; it.loadUrl(Site.journal) } },
                Modifier.weight(1f).fillMaxWidth().clipToBounds(), onRelease = { web = null; it.destroy() }) { it.settings.textZoom = zoom }
        }
    }
}

/** Чужу адресу відкриває інший додаток, наприклад браузер. */
fun openLink(context: Context, url: Uri, vm: MainViewModel) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (e: ActivityNotFoundException) { vm.message = "Немає додатка, щоб відкрити це посилання" }
}

/** WebView бере розмір шрифту телефону лише під час створення, а додаток після зміни шрифту вже не перезапускає екран. */
@Composable
fun textZoom() = (LocalConfiguration.current.fontScale * 100).toInt()

@SuppressLint("SetJavaScriptEnabled")
private fun siteView(
    context: Context, vm: MainViewModel, journal: Boolean, onProgress: (Int) -> Unit, onError: (Boolean) -> Unit,
) = WebView(context).apply {
    // Без цього сайт вважає висоту вікна нульовою, і його діалоги не видно.
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.useWideViewPort = true
    settings.loadWithOverviewMode = true
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    setDownloadListener { _, _, _, _, _ -> vm.message = "Файли із сайту завантажуйте у звичайному браузері." }
    // Без нього сайт не може показати свої запитання й попередження.
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)
    }
    webViewClient = object : WebViewClient() {
        private var login = false

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || Site.isOwn(request.url)) return false
            openLink(context, request.url, vm)
            return true
        }
        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onError(false)
        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
            if (request.isForMainFrame) onError(true)
        }
        override fun onPageCommitVisible(view: WebView, url: String?) = shown(view, url)
        override fun onPageFinished(view: WebView, url: String?) = shown(view, url)

        private fun shown(view: WebView, url: String?) {
            if (url == null || !Site.isOwn(Uri.parse(url))) return
            if (Site.isLogin(url)) {
                // Форма входу на сторінці нижче, ніж видно на телефоні.
                if (!login) view.evaluateJavascript("document.querySelector('input[type=password]')?.scrollIntoView({block:'center'})", null)
                login = true
                return
            }
            // Сторінка перевірки браузера має ту саму адресу, тому вхід підтверджує лише посилання «Вихід», яке є тільки на порталі.
            view.evaluateJavascript("!!document.querySelector('a[href*=\"/dealer/logout\"]')") { signedIn ->
                if (signedIn != "true") return@evaluateJavascript
                vm.siteConnected(close = !journal)
                // Після входу сайт відкриває головну сторінку, а тут потрібен журнал.
                if (journal && login) { login = false; view.loadUrl(Site.journal) }
            }
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            vm.message = "Вікно сайту закрилося. Відкрийте його ще раз."
            vm.back()
            return true
        }
    }
}
