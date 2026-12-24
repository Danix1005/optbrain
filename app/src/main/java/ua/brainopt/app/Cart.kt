package ua.brainopt.app

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Товар, який поклав у кошик сам додаток.
 *
 * У Brain один кошик API на користувача, але сайт у кожному вході тримає власний список. Доданого через API він не показує,
 * а завантажуючи будь-яку свою сторінку, записує цей список поверх кошика API, і додане зникає. Тому додаток пам'ятає,
 * що додав, і повертає втрачене. Товари, додані на сайті, сюди не потрапляють: ними керує сайт.
 *
 * ask: повертати лише з дозволу користувача. Або Brain не прийняв товар назад, або він міг уже потрапити в замовлення.
 * Позначка лишається, навіть коли товар видно в кошику: Brain міг ще не завершити замовлення, відповідь на яке загубилася.
 *
 * back: товар зникав, і додаток його повернув, а користувач цього ще не підтвердив. Товар міг зникнути й тому, що його вже
 * замовили на сайті чи з іншого телефона, тож без попередження його замовили б удруге.
 *
 * drop: користувач прибрав товар або сказав його забути, а кошика ми відтоді не бачили. Якщо товару там немає, забуваємо його
 * мовчки. Якщо є, він лишається нашим з усіма позначками.
 */
data class OwnItem(val id: String, val quantity: Int, val comment: String = "", val ask: Boolean = false, val back: Boolean = false,
    val drop: Boolean = false)

object OwnCart {
    fun read(text: String?): List<OwnItem> = try {
        JSONArray(text ?: "[]").objects().map { OwnItem(it.str("id"), it.int("n"), it.str("c"), it.flag("ask"), it.flag("back"), it.flag("drop")) }
            .filter { it.id.isNotEmpty() && it.quantity > 0 }
    } catch (e: JSONException) { emptyList() }

    fun write(items: List<OwnItem>): String =
        JSONArray(items.map {
            JSONObject().put("id", it.id).put("n", it.quantity).put("c", it.comment).put("ask", it.ask).put("back", it.back).put("drop", it.drop)
        }).toString()

    /**
     * Що з нашого лишається нашим, коли в кошику Brain лежить cart. Інша кількість означає, що товар туди записав сайт.
     * written: це щойно записав додаток, тож інша кількість — поправка самого Brain. Коли ask, ми могли не дізнатися,
     * чи виконав Brain нашу зміну, тож нашою вважаємо будь-яку кількість.
     */
    fun matched(own: List<OwnItem>, cart: List<CartItem>, written: Set<String> = emptySet()): List<OwnItem> = own.mapNotNull { o ->
        val row = cart.firstOrNull { it.productId == o.id } ?: return@mapNotNull o.takeIf { !it.drop }
        if (row.quantity == o.quantity || o.ask || o.id in written) OwnItem(o.id, row.quantity, row.comment, o.ask && o.id !in written, o.back) else null
    }

    /** Чи кошик лишився тим, з яким погодився користувач: ті самі товари, кількість і ціна у валюті замовлення. */
    fun same(a: List<CartItem>, b: List<CartItem>, currency: String): Boolean {
        fun List<CartItem>.key() = map { Triple(it.productId, it.quantity, (if (currency == "UAH") it.priceUah else it.price).stripTrailingZeros()) }.toSet()
        return a.key() == b.key()
    }

    fun missing(own: List<OwnItem>, cart: List<CartItem>) = own.filter { o -> cart.none { it.productId == o.id } }
}

/**
 * Що й коли замовлено з додатка: ідентифікатор товару й час. Сайт про ці замовлення не знає: у браузері товар лишається
 * в «Поточному замовленні», і сайт знову записує його в кошик. Без попередження його замовили б удруге.
 */
object Ordered {
    private const val KEEP = 14 * 86_400_000L

    fun read(text: String?, now: Long): Map<String, Long> = try {
        JSONObject(text ?: "{}").let { o -> o.keys().asSequence().associateWith { o.optLong(it) } }.filterValues { now - it < KEEP }
    } catch (e: JSONException) { emptyMap() }

    fun write(items: Map<String, Long>): String = JSONObject(items).toString()

    /** Скільки товару row в замовленні. Сайт може знати товар лише за кодом. */
    private fun List<OrderItem>.count(row: CartItem) =
        filter { it.productId == row.productId || it.code.isNotEmpty() && it.code == row.code }.sumOf { it.quantity }

    /** Чи замовлення відрізняється від кошика, з яким погодився користувач: сайт міг змінити кошик за мить до замовлення. */
    fun differs(sent: List<CartItem>, made: List<OrderItem>) =
        sent.any { made.count(it) != it.quantity } || made.sumOf { it.quantity } != sent.sumOf { it.quantity }

    /** Товари з кошика, які в замовлення не потрапили. */
    fun left(sent: List<CartItem>, made: List<OrderItem>) = sent.filter { made.count(it) == 0 }
}

/** Чи точно Brain не виконав запит на зміну: він прямо відмовив або запит до нього не дійшов. Код 45 — збій на самому сервері Brain. */
fun Throwable.surelyNotDone() = this is ApiException && code > 0 && code != 45 || this is SignedOutException ||
    this is java.net.UnknownHostException || this is java.net.ConnectException || this is javax.net.ssl.SSLHandshakeException
