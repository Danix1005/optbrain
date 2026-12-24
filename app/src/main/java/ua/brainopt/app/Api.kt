package ua.brainopt.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, message: String) : Exception(message)

/** Запит на зміну пішов, але відповіді немає: невідомо, чи сервер його виконав. */
class UnknownOutcomeException : Exception(
    "Відповідь від Brain не надійшла. Дія могла виконатися: перевірте список замовлень, перш ніж повторювати."
)

/** Користувач вийшов, поки тривав запит: відповідь уже не для того, хто тепер користується додатком. */
class SignedOutException : Exception("Увійдіть у систему")

data class Credentials(val login: String, val passwordMd5: String)

fun md5(s: String): String =
    MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

class BrainApi(
    baseUrl: String,
    private val minGapMs: Long = 360, // ліміт API: 3 запити на секунду
    private val credentials: () -> Credentials?,
) {
    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val reads = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    // Зміни не можна повторювати автоматично, інакше можливі дублі замовлень. Тому нове з'єднання
    // на кожен запит і вимкнений повтор на рівні OkHttp.
    private val writes = reads.newBuilder().retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()

    /** Щоб перевірити, чи виконалася зміна, довго не чекаємо. */
    private val quickReads = reads.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    // Brain формує великі звіти довше за хвилину. Обірваний запит він однаково рахує, і наступний можна зробити лише за 5 хвилин.
    private val reports = reads.newBuilder().readTimeout(180, TimeUnit.SECONDS).build()

    private val gate = Mutex()
    private val authLock = Mutex()
    private var lastCall = 0L
    @Volatile private var sid: String? = null
    /** Скільки разів виходили. Запит попереднього користувача не має ні взяти сеанс наступного, ні підмінити його своїм. */
    @Volatile private var exits = 0

    private class Raw(val bytes: ByteArray, val code: Int)

    private suspend fun send(url: HttpUrl, form: Map<String, String>?, client: OkHttpClient = if (form != null) writes else reads): Raw {
        repeat(3) { attempt ->
            gate.withLock {
                val wait = lastCall + minGapMs - System.nanoTime() / 1_000_000
                if (wait > 0) delay(wait)
                lastCall = System.nanoTime() / 1_000_000
            }
            val raw = withContext(Dispatchers.IO) {
                val req = Request.Builder().url(url).apply {
                    if (form != null) post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build())
                }.build()
                client.newCall(req).execute().use { Raw(it.body!!.bytes(), it.code) }
            }
            // 429 означає, що сервер відхилив запит до виконання, тож повтор безпечний.
            if (raw.code != 429 || attempt == 2) return raw
            delay(1200L * (attempt + 1))
        }
        error("unreachable")
    }

    /** Відповідь на сотні кілобайтів розбираємо поза головним потоком. */
    private suspend fun parse(raw: Raw): JSONObject = withContext(Dispatchers.Default) {
        val json = try {
            JSONObject(raw.bytes.toString(Charsets.UTF_8))
        } catch (e: JSONException) {
            throw ApiException(-1, "Сервер Brain повернув незрозумілу відповідь (HTTP ${raw.code})")
        }
        if (json.str("status") != "1") {
            val code = json.int("error_code")
            throw ApiException(code, errorText(code, json.str("error_message")))
        }
        json
    }

    suspend fun login(c: Credentials): String {
        val before = exits
        val url = base.newBuilder().addPathSegment("auth").build()
        val reply = runCatching { parse(send(url, mapOf("login" to c.login, "password" to c.passwordMd5))).str("result") }
        // Скасований запит має просто закінчитися, а не продовжити роботу з екраном наступного сеансу.
        (reply.exceptionOrNull() as? CancellationException)?.let { throw it }
        // Відмова теж уже нікого не стосується: через неї вийшов би той, хто ввійшов після.
        if (before != exits) throw SignedOutException()
        return reply.getOrThrow().also { sid = it }
    }

    fun forgetSession() { exits++; sid = null }

    suspend fun logout() {
        val s = sid ?: return
        sid = null
        runCatching { send(url("logout", s), emptyMap()) }
    }

    /** before: скільки разів уже виходили, коли почався запит. */
    private suspend fun session(stale: String?, before: Int): String = authLock.withLock {
        val c = credentials() ?: throw ApiException(6, "Увійдіть у систему")
        if (before != exits) throw SignedOutException()
        sid?.takeIf { it != stale } ?: login(c)
    }

    private fun url(path: String, sid: String, query: Map<String, String> = emptyMap()) = base.newBuilder()
        .addPathSegments(path).addPathSegment(sid)
        .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    private suspend fun raw(path: String, query: Map<String, String>, form: Map<String, String>?, client: OkHttpClient? = null): Pair<Raw, JSONObject?> {
        val before = exits
        // Кошик Brain очищує GET-запитом, але це така сама зміна, як і POST.
        val changes = form != null || path == "clear_cart"
        var s = session(null, before)
        repeat(2) { attempt ->
            val raw = try {
                if (client != null) send(url(path, s, query), form, client) else send(url(path, s, query), form)
            } catch (e: IOException) {
                // Якщо з'єднання взагалі не встановилось, запит точно не виконано.
                val neverSent = e is java.net.UnknownHostException || e is java.net.ConnectException ||
                    e is javax.net.ssl.SSLHandshakeException
                if (changes && !neverSent) throw UnknownOutcomeException()
                throw e
            }
            // Чи виконано зміну, треба знати й після виходу, а прочитане для попереднього користувача наступному не показуємо.
            if (!changes && before != exits) throw SignedOutException()
            // Файл звіту приходить не як JSON.
            if (raw.bytes.firstOrNull { it > 32 } != '{'.code.toByte() && raw.code == 200 && raw.bytes.isNotEmpty())
                return raw to null
            try {
                return raw to parse(raw)
            } catch (e: ApiException) {
                // Помилки сесії 3, 4, 5 приходять до виконання дії, тому після входу повторюємо один раз.
                if (e.code !in 3..5 || attempt == 1) throw e
                s = session(stale = s, before)
            }
        }
        error("unreachable")
    }

    private suspend fun get(path: String, query: Map<String, String> = emptyMap(), client: OkHttpClient? = null): JSONObject =
        raw(path, query, null, client).let { (r, j) -> j ?: parse(r) }

    private suspend fun post(path: String, form: Map<String, String> = emptyMap()): JSONObject =
        raw(path, emptyMap(), form).let { (r, j) -> j ?: parse(r) }

    private fun JSONObject.rows() = optJSONArray("result")?.objects().orEmpty()

    // Замовлення

    suspend fun orders(type: String?, from: String, to: String, limit: Int, offset: Int, orderId: String? = null): OrderPage {
        val q = buildMap {
            type?.let { put("type", it) }
            put("date_start", from); put("date_finish", to)
            put("limit", "$limit"); put("offset", "$offset")
            orderId?.let { put("orderID", it) }
        }
        val r = get("orders", q).optJSONObject("result") ?: return OrderPage(emptyList(), 0)
        return withContext(Dispatchers.Default) { OrderPage(r.optJSONArray("list")?.objects().orEmpty().map(Order::parse), r.int("count")) }
    }

    suspend fun reserve(orderId: String, date: String?): String =
        post("order/$orderId/reserve", listOfNotNull(date?.let { "reserveddate" to it }).toMap()).str("reserveddate")

    suspend fun ship(orderId: String, dateTime: String?, accounting: Boolean?) {
        post("order/$orderId/ship", buildMap {
            dateTime?.let { put("shipingdate", it) }
            accounting?.let { put("accounting", if (it) "1" else "0") }
        })
    }

    suspend fun close(orderId: String) { post("order/$orderId/close") }

    // Кошик

    suspend fun cart(quick: Boolean = false): List<CartItem> = get("order", client = quickReads.takeIf { quick }).rows().map {
        CartItem(it.str("productID"), it.str("product_code"), it.str("articul"), it.int("quantity"),
            it.dec("price"), it.dec("price_uah"), it.str("comment"))
    }

    /** Кількість абсолютна: наявний у кошику товар оновлюється, а не додається. */
    suspend fun setCart(items: List<OwnItem>) {
        val rows = items.map { JSONObject().put("productID", it.id).put("quantity", "${it.quantity}").put("comment", it.comment) }
        post("order", mapOf("data" to JSONArray(rows).toString()))
    }

    suspend fun removeFromCart(productIds: List<String>) {
        post("order/delete", mapOf("data" to JSONArray(productIds.map { JSONObject().put("productID", it) }).toString()))
    }

    suspend fun clearCart() { get("clear_cart") }

    suspend fun putOrder(currency: String, targetId: String, addressId: String?, contactId: String?, comment: String): String =
        post("order/put", buildMap {
            put("currency", currency); put("targetID", targetId)
            addressId?.let { put("addressID", it) }
            contactId?.let { put("contactID", it) }
            if (comment.isNotBlank()) put("comment", comment)
        }).optJSONObject("result")?.str("orderID").orEmpty()

    // Каталог і довідники

    suspend fun categories() = get("categories").rows()
        .map { Category(it.str("categoryID"), it.str("parentID"), it.str("realcat"), it.str("name")) }

    /** words: шукати кожне слово окремо. Голий текст Brain шукає цілим рядком, а для слів потрібен JSON. */
    suspend fun products(categoryId: String, search: String, limit: Int, offset: Int, words: Boolean = false): ProductPage {
        val q = buildMap {
            if (words) { put("search", JSONObject().put("and", JSONArray(searchWords(search))).toString()); put("lang", "ua") }
            else if (search.isNotBlank()) put("search", search)
            put("limit", "$limit"); put("offset", "$offset")
        }
        val r = get("products/$categoryId", q).optJSONObject("result") ?: return ProductPage(emptyList(), 0)
        return withContext(Dispatchers.Default) { ProductPage(r.optJSONArray("list")?.objects().orEmpty().map(Product::parse), r.int("count")) }
    }

    /** Кілька товарів одним запитом, без цін і наявності: лише щоб дізнатися назви. Яких товарів Brain не знає, тих у відповіді немає. */
    suspend fun contents(ids: List<String>): List<Product> {
        val r = post("products/content", mapOf("productIDs" to ids.joinToString(","))).optJSONObject("result") ?: return emptyList()
        return withContext(Dispatchers.Default) { r.optJSONArray("list")?.objects().orEmpty().map(Product::parse) }
    }

    private suspend fun one(path: String): Product =
        Product.parse(get(path).optJSONObject("result") ?: throw ApiException(23, errorText(23, "")))

    suspend fun product(id: String) = one("product/$id")
    suspend fun productByCode(code: String) = one("product/product_code/$code")

    suspend fun targets() = get("targets").rows()
        .map { Target(it.str("targetID"), it.str("name"), it.str("type"), it.str("region")) }

    suspend fun addresses() = get("addresses").rows().map {
        Address(it.str("addressID"), it.str("name"), it.str("address"),
            it.str("targets").split(",").map(String::trim).filter(String::isNotEmpty))
    }

    suspend fun contacts() = get("contacts").rows()
        .map { Contact(it.str("contactID"), it.str("fullname"), it.str("position")) }

    suspend fun currencies() = get("currencies").rows().map { Currency(it.str("name"), it.str("value")) }

    // Звіти

    suspend fun reportHtml(type: ReportType, from: String, to: String): String {
        val (raw, json) = raw("report/${type.api}", mapOf("date_from" to from, "date_to" to to), null, reports)
        if (json == null) return raw.bytes.toString(Charsets.UTF_8)
        // У документації поле зветься result, а насправді Brain віддає звіт у полі report.
        val field = listOf("report", "result").firstOrNull(json::has) ?: throw ApiException(37, errorText(37, ""))
        return json.str(field)
    }

    suspend fun reportXls(type: ReportType, from: String, to: String): ByteArray {
        val (raw, json) = raw("report/${type.api}", mapOf("date_from" to from, "date_to" to to, "file_type" to "xls"), null, reports)
        if (json != null || raw.bytes.isEmpty()) throw ApiException(37, errorText(37, ""))
        return raw.bytes
    }

    companion object {
        fun errorText(code: Int, original: String): String = when (code) {
            6, 58 -> "Неправильний логін або пароль"
            7 -> "Користувача заблоковано"
            23, 53 -> "Товар не знайдено або він недоступний"
            34 -> "Brain не дає доступу до цих даних через API. Перевірте роль у кабінеті opt.brain.com.ua, вкладка «Користувачі»: " +
                "потрібна «Адміністратор». Якщо вона вже є, зверніться до менеджера Brain або на support_b2b@brain.ua."
            35, 50 -> "Неправильна дата"
            36 -> "Завеликий період. Для звітів максимум 92 дні."
            37 -> "Brain не зміг сформувати дані"
            42 -> "Для цього способу доставки потрібно вказати адресу"
            43 -> "Неправильна адреса доставки"
            44 -> "Ця адреса не підходить для обраного способу доставки"
            45 -> "На сервері Brain виникла помилка. Зверніться до менеджера."
            46 -> "Кошик порожній"
            47, 66 -> "Замовлення не знайдено"
            48 -> "Операція недоступна для цього замовлення"
            49 -> "Вкажіть дату відвантаження"
            52 -> "Тип замовлення не дозволяє цю дію"
            54 -> "Brain дозволяє запитувати один тип звіту раз на 5 хвилин. Спробуйте пізніше."
            72 -> "Перевищено максимальну кількість товарів"
            87 -> "Замовлення не відповідає вимогам пункту видачі"
            106 -> "На цю дату товару ще не буде в наявності. Виберіть пізнішу."
            109 -> "Товари від різних продавців мають бути в різних замовленнях"
            110 -> "Brain не приймає цю адресу"
            113 -> "Цей товар можна бронювати лише до кінця поточного дня"
            115 -> "Забагато запитів. Спробуйте за кілька секунд."
            else -> original.ifBlank { "Помилка Brain" } + " (код $code)"
        }
    }
}

/** Слова без розділових знаків по краях: з комою чи лапками Brain їх не знайшов би. */
fun searchWords(text: String) = text.split(Regex("\\s+")).map { w -> w.trim { !it.isLetterOrDigit() } }.filter(String::isNotEmpty).distinct()

fun Throwable.userText(): String = when (this) {
    is ApiException, is UnknownOutcomeException, is SignedOutException, is SiteException, is SiteLoginException -> message.orEmpty()
    is java.net.SocketTimeoutException -> "Brain не відповідає. Спробуйте ще раз."
    is IOException -> "Немає зв'язку з Brain. Перевірте інтернет."
    else -> "Помилка: ${message ?: javaClass.simpleName}"
}
