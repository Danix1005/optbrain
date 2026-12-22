package ua.brainopt.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Сайт просить увійти або підтвердити, що це людина. Зробити це може лише користувач у видимому вікні. */
class SiteLoginException : Exception("Сайт Brain просить увійти")

class SiteException(message: String) : Exception(message)

/**
 * Журнал замовлень сайту opt.brain.com.ua. Звідси додаток лише читає: GET /get_orders. Дії над замовленнями користувач виконує на самому сайті.
 */
object SiteOrders {
    const val PAGE = 10

    fun path(kind: OrderKind?, period: Period, offset: Int, number: String?): String = "get_orders?" + listOf(
        "dateStart" to period.from.format(apiDate), "dateFinish" to period.to.format(apiDate),
        "type" to when (kind) { null -> ""; OrderKind.Invoice -> "invoice,quotation"; else -> kind.api },
        // У документах номер має вигляд 40-26000000, а журнал шукає лише за останньою частиною.
        "orderSearch" to number.orEmpty().let { if (it.length == 10 && it.startsWith("40")) it.drop(2) else it },
        "subsidiaryFilter" to "all", "sortorder" to "desc", "page" to "${offset / PAGE + 1}",
    ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    /** total — не точна кількість, а ознака, чи є ще сторінка: загальної кількості сайт не повідомляє. */
    fun parse(text: String, offset: Int): OrderPage {
        val json = try { JSONObject(text) } catch (e: JSONException) { throw SiteException(CHANGED) }
        if (!json.flag("status")) throw SiteException(json.str("message").ifBlank { "Сайт Brain не зміг показати замовлення. Спробуйте пізніше." })
        val list = (json.optJSONArray("orders") ?: throw SiteException(CHANGED)).objects()
        // Без цих полів картка показувала б нулі замість справжніх даних.
        if (list.any { it.str("OrderID").isBlank() || !it.has("Amount") || !it.has("Type") || !it.has("Items") }) throw SiteException(CHANGED)
        val more = json.optJSONArray("pages")?.objects().orEmpty().any { it.flag("isNext") }
        return OrderPage(list.map(::order), offset + list.size + if (more) 1 else 0)
    }

    private fun order(o: JSONObject): Order {
        val kind = OrderKind.of(o.str("Type"))
        val status = o.int("StatusID")
        val done = status in DONE
        val amount = o.dec("Amount")
        return Order(
            id = o.str("OrderID"),
            type = kind?.names?.first()?.replaceFirstChar(Char::uppercase) ?: o.str("Type"),
            status = STATUSES[status].orEmpty(), currency = o.str("Currency"), quantity = o.int("Quantity"), amount = amount,
            reservedDate = o.str("Reserveddate"), reservedQuantity = o.int("Reservedquantity"),
            // Для рахунків і завершених замовлень сайт рахує умовний час «якби замовити зараз».
            shippingDate = if (done || kind == OrderKind.Invoice) "" else o.str("Shipingdate"),
            accounting = o.flag("Accounting"), closed = status == CLOSED || status == CANCELLED,
            targetId = o.str("TargetID"), addressId = o.str("AddressID"), added = o.str("AddDate"),
            items = o.optJSONArray("Items")?.objects().orEmpty().map {
                OrderItem(it.str("ProductID"), it.int("Quantity"), it.dec("Price"), it.int("Reservedquantity"), it.str("DeliveryTime"),
                    name = it.str("NameUa").ifBlank { it.str("Name") }, code = it.str("ProductCode"))
            },
            comments = emptyList(), site = true, document = o.str("DocumentNumber").trim(),
            actualAmount = o.dec("ActualAmount").takeIf {
                !done && kind != OrderKind.Shipped && kind != OrderKind.Prepaid && status != BILLED && it.signum() > 0 && it.compareTo(amount) != 0
            },
            newComments = o.int("NewCommentsCount"),
        )
    }

    private const val CHANGED = "Сайт Brain змінив вигляд журналу, і додаток не може його прочитати. Перевірте, чи є оновлення додатка."
    private const val CANCELLED = 5
    private const val BILLED = 9
    private const val CLOSED = 10
    private val DONE = setOf(CANCELLED, CLOSED, 14, 47, 49)

    /** Назви станів, як їх показує сайт. */
    private val STATUSES = mapOf(
        1 to "Нове", 2 to "Обробляється", 3 to "Оплачене", 4 to "Відправлене", 5 to "Скасоване", 6 to "Сервіс", 7 to "Еквайринг",
        8 to "Відправлене поштою", 9 to "Сформований рахунок", 10 to "Закрите", 11 to "Заброньоване", 12 to "Частково заброньоване",
        13 to "Підготовка до відвантаження", 14 to "Відвантажене", 15 to "Частково відвантажене", 16 to "Готове до відвантаження",
        17 to "Передане до служби", 18 to "Передане кур'єру", 19 to "Логістика", 34 to "Чернетка", 36 to "Очікування поставки",
        37 to "Дата поставки підтверджена", 38 to "Ціна поставки підтверджена", 39 to "Підтвердження броні", 40 to "Помилка оплати",
        41 to "Закупка", 42 to "Збій закупки", 43 to "Збій приймання закупки", 45 to "Збій відвантаження", 46 to "Збій надходження",
        47 to "Виконаний", 48 to "Проблема з відвантаженням", 49 to "Повернення", 50 to "Часткове повернення",
    )
}

/** Звіти сайту: та сама адреса, з якої сайт будує звіт у своєму розділі «Звіти». Лише читання. */
object SiteReports {
    fun path(type: ReportType, period: Period) =
        "get_report?reportType=${type.api}&startDate=${period.from.format(apiDate)}&finishDate=${period.to.format(apiDate)}"

    /** Повертає HTML звіту; порожній рядок означає, що даних за період немає. */
    fun parse(text: String): String {
        val json = try { JSONObject(text) } catch (e: JSONException) { throw SiteException(CHANGED) }
        if (!json.flag("status")) throw SiteException(json.str("message").ifBlank { "Сайт Brain не зміг сформувати звіт. Спробуйте пізніше." })
        if (!json.has("report")) throw SiteException(CHANGED)
        return json.str("report")
    }

    private const val CHANGED = "Сайт Brain змінив вигляд звітів, і додаток не може їх прочитати. Перевірте, чи є оновлення додатка."
}

/** Картка товару на сайті: звідси беремо лише термін доставки, якого API для звичайного користувача не дає. Лише читання. */
object SiteProducts {
    fun path(id: String) = "get_product/$id?lang=ua"

    fun parse(text: String): Delivery.Known {
        val p = try { JSONObject(text).optJSONObject("product") } catch (e: JSONException) { null }
        // Без цих полів товар здавався б недоступним, хоч насправді термін просто невідомий.
        if (p == null || !p.has("delivery_time_self") || !p.has("delivery_time_home")) throw SiteException("Сайт Brain не показав термін доставки.")
        return Delivery.Known(time(p.str("delivery_time_self")), time(p.str("delivery_time_home")))
    }

    private fun time(html: String) = Jsoup.parse(html).text().trim().takeUnless { it == "-" || it.startsWith("недоступ", true) }.orEmpty()
}

object Site {
    val base: Uri = Uri.parse(BuildConfig.SITE_URL)
    val journal get() = "${BuildConfig.SITE_URL}orders"

    fun isOwn(uri: Uri) = uri.scheme == base.scheme && uri.host == base.host && uri.port == base.port
    fun isLogin(url: String?) = Uri.parse(url.orEmpty()).path.orEmpty().startsWith("/dealer/login")

    /** Забуває вхід на сайт. */
    fun signOut() {
        // Помилка можлива, лише якщо на телефоні вимкнено Android WebView, а тоді й забувати нічого.
        runCatching {
            CookieManager.getInstance().run { removeAllCookies(null); flush() }
            WebStorage.getInstance().deleteAllData()
        }
    }
}

/**
 * Читає дані сайту в тому самому браузерному сеансі, у якому ввійшов користувач. Це звичайна вкладка браузера, лише невидима:
 * якщо сайт просить увійти або пройти перевірку, читання зупиняється, і далі діє користувач.
 */
class SiteReader(private val context: Context) {
    private val lock = Mutex()
    private var view: WebView? = null
    private var number = 0

    suspend fun read(path: String): String = withContext(Dispatchers.Main) {
        lock.withLock {
            // Прочитана чи невдала сторінка не має далі працювати там, де користувач її не бачить.
            try { withTimeoutOrNull(45_000) { load(path) } ?: throw SocketTimeoutException() } finally { stop() }
        }
    }

    /** Обриває читання. Перед виходом це не дає запізнілій відповіді повернути щойно видалений сеанс. */
    fun stop() { view?.run { stopLoading(); loadUrl("about:blank") } }

    @SuppressLint("SetJavaScriptEnabled") // Без JavaScript не можна дістати текст сторінки.
    private fun create() = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkImage = true
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
    }

    private suspend fun load(path: String): String = suspendCancellableCoroutine { c ->
        val v = view ?: create().also { view = it }
        // Номер робить адресу унікальною: так запізніла подія попереднього запиту не видасть чужі дані за ці.
        val address = "${BuildConfig.SITE_URL}$path&_=${++number}"
        fun fail(e: Exception) { if (c.isActive) c.resumeWithException(e) }
        v.webViewClient = object : WebViewClient() {
            private var status = 200
            // Сюди потрапляють лише перенаправлення. Інших сторінок сайту додаток сам не відкриває.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame) fail(if (Site.isLogin(request.url.toString())) SiteLoginException() else SiteException(OTHER_PAGE))
                return true
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (Site.isLogin(url) && c.isActive) { view.stopLoading(); fail(SiteLoginException()) }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url.toString() == address) fail(IOException(error.description.toString()))
            }
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame || request.url.toString() != address) return
                status = response.statusCode
                // Перевірка браузера: її проходить користувач у видимому вікні, тож тут зупиняємо її одразу.
                if (response.responseHeaders.orEmpty().keys.any { it.equals("cf-mitigated", true) }) { view.stopLoading(); fail(SiteLoginException()) }
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (!c.isActive) return
                // Третє значення: сторінка — голий текст без розмітки. Так сайт відповідає, наприклад, на завеликий період звіту.
                view.evaluateJavascript("[location.href,(document.querySelector('pre')||document.body||{}).textContent||''," +
                    "!!document.body&&!document.body.querySelector('*')]") { raw ->
                    val page = runCatching { JSONArray(raw) }.getOrNull()
                    if (page == null || page.optString(0) != address) return@evaluateJavascript
                    val text = page.optString(1).trim()
                    when {
                        text.startsWith("{") -> if (c.isActive) c.resume(text)
                        status == 200 && page.optBoolean(2) && text.length in 1..200 -> fail(SiteException("Сайт Brain відповів: $text"))
                        status == 401 -> fail(SiteLoginException())
                        status == 429 -> fail(SiteException("Забагато запитів до сайту Brain. Зачекайте хвилину."))
                        status >= 500 -> fail(SiteException("Сайт Brain тимчасово не працює. Спробуйте пізніше."))
                        else -> fail(SiteException(OTHER_PAGE))
                    }
                }
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (this@SiteReader.view === view) this@SiteReader.view = null
                view.destroy()
                fail(IOException("Вікно сайту закрилося"))
                return true
            }
        }
        v.stopLoading()
        v.loadUrl(address)
    }

    fun close() { view?.destroy(); view = null }

    private companion object {
        const val OTHER_PAGE = "Сайт Brain показав іншу сторінку замість даних. Подивіться, що він просить: «Обліковий запис», «Відкрити сайт»."
    }
}
