package ua.brainopt.app

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Дати й час у Brain київські. Телефон може бути в іншому часовому поясі, і за його «сьогодні» нових замовлень не було б видно. */
object Kyiv {
    private val zone = ZoneId.of("Europe/Kiev") // нову назву Europe/Kyiv знають не всі телефони
    fun today(): LocalDate = LocalDate.now(zone)
    fun now(): LocalDateTime = LocalDateTime.now(zone)
}

// API віддає числа то рядками, то числами, тому все читаємо через ці помічники.
fun JSONObject.str(key: String): String = if (isNull(key)) "" else opt(key)?.toString().orEmpty()
fun JSONObject.int(key: String): Int = dec(key).toInt()
fun JSONObject.dec(key: String): BigDecimal = str(key).trim().toBigDecimalOrNull() ?: BigDecimal.ZERO
fun JSONObject.flag(key: String): Boolean = str(key).let { it == "1" || it == "true" }
fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

private val moneyFormat = DecimalFormat("#,##0.00", DecimalFormatSymbols().apply {
    groupingSeparator = '\u00A0'; decimalSeparator = ','
})

fun money(value: BigDecimal, currency: String): String {
    val n = synchronized(moneyFormat) { moneyFormat.format(value.setScale(2, RoundingMode.HALF_UP)) }
    return when (currency.uppercase()) { "UAH" -> "$n ₴"; "USD" -> "$n $"; else -> "$n $currency" }
}

/** Стани, після яких замовлення вже не змінити. Назви в API й на сайті однакові. */
fun closedStatus(status: String) = status.lowercase() in setOf("закрите", "скасоване")
fun finishedStatus(status: String) = closedStatus(status) || status.lowercase() in setOf("відвантажене", "виконаний", "повернення")
const val BILLED = "Сформований рахунок"

/** У документах номер має вигляд 40-26000000, а замовлення шукають лише за останньою частиною. */
fun orderNumber(text: String) = text.filter(Char::isDigit).let { if (it.length == 10 && it.startsWith("40")) it.drop(2) else it }

enum class OrderKind(val api: String, val title: String, val names: List<String>) {
    Draft("new", "Чернетки", listOf("чернетка", "черновик")),
    Invoice("invoice", "Рахунки", listOf("рахунок", "счет", "счёт")),
    Reserved("reserved", "Бронь", listOf("бронь", "резерв")),
    Shipped("ordered", "Відвантаження", listOf("відвантаження", "отгрузка")),
    Prepaid("prepaid", "По передоплаті", listOf("відвантаження по передоплаті", "отгрузка по предоплате")),
    Preorder("preordered", "Попередні", listOf("попереднє замовлення", "предварительный заказ"));

    companion object {
        fun of(raw: String): OrderKind? {
            val s = raw.trim().lowercase()
            return entries.firstOrNull { s == it.api || s in it.names }
                ?: if (s == "quotation") Invoice else null
        }
    }
}

data class OrderItem(
    val productId: String, val quantity: Int, val price: BigDecimal, val reserved: Int, val deliveryTime: String,
    /** Назву й код дає лише сайт: API повертає самий ідентифікатор товару. */
    val name: String = "", val code: String = "",
) {
    /** Brain заборонив купувати цю групу товарів. */
    val blocked get() = deliveryTime == "blocked"
}

data class OrderComment(val time: String, val author: String, val text: String)

data class Order(
    val id: String, val type: String, val status: String, val currency: String, val quantity: Int,
    val amount: BigDecimal, val reservedDate: String, val reservedQuantity: Int, val shippingDate: String,
    val accounting: Boolean, val closed: Boolean, val targetId: String, val addressId: String,
    val added: String, val items: List<OrderItem>, val comments: List<OrderComment>,
    /** Прочитано із сайту: дії через API для такого замовлення недоступні. */
    val site: Boolean = false, val document: String = "", val actualAmount: BigDecimal? = null, val newComments: Int = 0,
) {
    val kind get() = OrderKind.of(type)
    val shipped get() = kind == OrderKind.Shipped || kind == OrderKind.Prepaid
    /** Чи можна ще забронювати, відвантажити або закрити через API. */
    val open get() = !site && !closed && !finishedStatus(status) && !shipped
    /**
     * Що означає shippingDate. Здебільшого це лише оцінка Brain: коли все було б готове, якби відвантажити зараз. Тоді вона дорівнює терміну
     * котрогось із товарів. Коли товар поїхав, термінів уже немає, а дату, яку призначив користувач, терміни не повторюють: в обох випадках
     * дата справжня. Сайт пише терміни іншими словами, тож там дивимося лише, чи вони є.
     */
    val dateLabel get() = if (shipped && (status.equals("Відвантажене", true) || items.isNotEmpty() &&
            items.none { if (site) it.deliveryTime.isNotBlank() else it.deliveryTime == shippingDate })) "Відвантаження" else "Готовність"

    /** Чи це те саме замовлення, що його бачив користувач, коли погоджувався на дію. */
    fun same(o: Order) = kind == o.kind && open == o.open && accounting == o.accounting && currency == o.currency && targetId == o.targetId && addressId == o.addressId &&
        amount.compareTo(o.amount) == 0 && (actualAmount ?: amount).compareTo(o.actualAmount ?: o.amount) == 0 && goods() == o.goods()
    private fun goods() = items.map { Triple(it.productId, it.quantity, it.price.stripTrailingZeros()) }.toSet()

    companion object {
        private val RULER = Regex("-{5,}")

        fun parse(o: JSONObject): Order {
            val kind = OrderKind.of(o.str("type"))
            val status = o.str("status").trim()
            val amount = o.dec("amount")
            // Поле closed у закритих замовлень буває порожнім і "0", тож головне тут стан.
            val closed = closedStatus(status) || o.flag("closed")
            val finished = closed || finishedStatus(status)
            return Order(
                id = o.str("orderID"), type = o.str("type"), status = status, currency = o.str("currency"), quantity = o.int("quantity"),
                // actual_amount — не сума замовлення, а скільки ці товари коштували б зараз. Те саме з actual_price.
                amount = amount,
                actualAmount = o.dec("actual_amount").takeIf {
                    !finished && kind != OrderKind.Shipped && kind != OrderKind.Prepaid && status != BILLED && it.signum() > 0 && it.compareTo(amount) != 0
                },
                reservedDate = o.str("reserveddate"), reservedQuantity = o.int("reservedquantity"),
                // Дата тут є завжди, але для рахунків і завершених замовлень це умовний час «якби відвантажити зараз». Справжня вона лише у відвантажених.
                shippingDate = o.str("shipingdate").takeUnless {
                    kind == OrderKind.Invoice || finished && !status.equals("Відвантажене", true) || it.contains(".1970")
                }.orEmpty(),
                accounting = o.flag("accounting"), closed = closed,
                targetId = o.str("targetID"), addressId = o.str("addressID"), added = o.str("add_time"),
                items = o.optJSONArray("items")?.objects().orEmpty().map {
                    OrderItem(it.str("productID"), it.int("quantity"), it.dec("price"), it.int("reservedquantity"), it.str("delivery_time"))
                },
                comments = o.optJSONArray("comments")?.objects().orEmpty().map {
                    OrderComment(it.str("publication_time"), it.str("author"), it.str("text").replace(RULER, "").trim())
                },
            )
        }
    }
}

data class OrderPage(val list: List<Order>, val total: Int)

data class Product(
    val id: String, val code: String, val articul: String, val name: String, val brief: String,
    val description: String, val price: BigDecimal, val priceUah: BigDecimal, val retailUah: BigDecimal,
    val warranty: String, val image: String, val largeImage: String, val archive: Boolean,
    val nonReturnable: Boolean, val packSize: Int, val available: Int?, val options: List<Pair<String, String>>,
    /** Є лише в картці товару: у списку Brain наявності не віддає. */
    val stock: Delivery.Stock? = null,
) {
    val buyable get() = price.signum() > 0 || priceUah.signum() > 0

    companion object {
        fun parse(o: JSONObject): Product {
            // Коли товару немає, замість об'єкта «склад: кількість» приходить порожній масив.
            val available = o.optJSONObject("available")?.let { a -> a.keys().asSequence().sumOf { a.int(it) } }
            val expected = o.optJSONObject("stocks_expected")?.let { a -> a.keys().asSequence().mapNotNull { stockTime(a.str(it)) }.toList() }.orEmpty()
            val stock = if (o.has("available") && o.has("stocks_expected")) Delivery.Stock(available ?: 0, expected.minOrNull()) else null
            return Product(
                id = o.str("productID"), code = o.str("product_code"), articul = o.str("articul"),
                name = o.str("name"), brief = o.str("brief_description"), description = o.str("description"),
                price = o.dec("price"), priceUah = o.dec("price_uah"),
                retailUah = o.dec("retail_price_uah").takeIf { it.signum() > 0 } ?: o.dec("recommendable_price"),
                warranty = o.str("warranty"), image = o.str("medium_image"), largeImage = o.str("large_image"),
                archive = o.flag("is_archive"), nonReturnable = o.flag("non_returnable"),
                packSize = o.int("quantity_package_sale"), available = available, stock = stock,
                options = o.optJSONArray("options")?.objects().orEmpty().map { it.str("name") to it.str("value") }
                    .filter { it.second.isNotBlank() },
            )
        }
    }
}

private fun stockTime(s: String) = runCatching { LocalDateTime.parse(s.trim().replace(' ', 'T')) }.getOrNull()

data class ProductPage(val list: List<Product>, val total: Int)

/** Мінімум про товар, щоб показати назву там, де API повертає лише ідентифікатор. */
data class ProductRef(val id: String, val code: String, val name: String)

data class CartItem(
    val productId: String, val code: String, val articul: String, val quantity: Int,
    val price: BigDecimal, val priceUah: BigDecimal, val comment: String,
) {
    val blocked get() = price.signum() == 0 && priceUah.signum() == 0
}

/** Коли товар можна отримати. */
sealed interface Delivery {
    val readAt: Long get() = 0
    /** Наявність змінюється протягом дня, тож довго не зберігаємо. */
    val fresh get() = System.currentTimeMillis() - readAt < 10 * 60_000
    /** Товару немає в наявності. */
    val gone get() = false

    data object Loading : Delivery
    data object Failed : Delivery

    /** Тексти сайту Brain для пункту видачі й служби доставки користувача, наприклад «23.12, після 18:25». Порожні: товару немає. */
    data class Known(val pickup: String, val courier: String, override val readAt: Long = System.currentTimeMillis()) : Delivery {
        override val gone get() = pickup.isBlank() && courier.isBlank()
    }

    /** З API, коли сайт недоступний: лише кількість на складах Brain і час найближчої поставки, без терміну для користувача. */
    data class Stock(val count: Int, val expected: LocalDateTime?, override val readAt: Long = System.currentTimeMillis()) : Delivery {
        override val gone get() = count <= 0 && expected == null
    }
}

data class Category(val id: String, val parent: String, val real: String, val name: String) {
    /** Віртуальна категорія показує товари тієї, на яку посилається realcat. */
    val productsId get() = if (real.isNotBlank() && real != "0") real else id
}

data class Target(val id: String, val name: String, val type: String, val region: String)
data class Address(val id: String, val name: String, val address: String, val targets: List<String>)
data class Contact(val id: String, val name: String, val position: String)
data class Currency(val name: String, val value: String)

/** site: сайт Brain уміє видати цей звіт, коли API відмовляє. */
enum class ReportType(val api: String, val title: String, val group: String, val site: Boolean = true) {
    ShipBalanceShort("shipment_balance_short", "Залишки по відвантаженнях (короткий)", "Відвантаження"),
    ShipBalance("shipment_balance", "Залишки по відвантаженнях (повний)", "Відвантаження"),
    Postal("postal_declarations", "Поштові декларації", "Відвантаження"),
    Reserves("reserves", "Резерви", "Відвантаження"),
    Logistics("order_report_logistics", "Замовлення (логістика)", "Відвантаження"),
    PaymentSchedule("payment_shedule", "Платіжний календар", "Розрахунки"),
    ClientCard("client_card", "Картка клієнта", "Розрахунки"),
    Payments("payments", "Безготівкові платежі", "Розрахунки"),
    Bonuses("bonuses", "Бонуси", "Розрахунки"),
    Warranty("warranty_list", "Гарантійна відомість", "Гарантія та брак"),
    Rejects("rejects_report", "Брак товару", "Гарантія та брак"),
    RejectMoves("rejects_movements", "Рух браку", "Гарантія та брак"),
    Serials("serial_numbers_by_dealer", "Серійні номери", "Гарантія та брак", site = false),
    B2b("b2bsales", "B2B продажі", "Продажі"),
    Lenovo("lenovo_sales", "Продажі Lenovo", "Продажі", site = false),
    ComSales("commission_sales", "Комісійні продажі (повний)", "Комісія"),
    ComProcessing("commission_sales_processing", "Комісійні продажі (у роботі)", "Комісія"),
    ComBalance("shipment_balance_commission", "Залишки з відвантажень", "Комісія"),
    ComCard("client_card_commission", "Картка клієнта", "Комісія"),
    ComPayments("payments_commission", "Безготівкові платежі", "Комісія"),
    ComWarranty("warranty_list_commission", "Гарантійна відомість", "Комісія"),
    ComRejects("rejects_report_commission", "Брак", "Комісія"),
    ComReturns("com_returns", "Незакриті повернення", "Комісія"),
    ComDocs("unclosed_com_docs", "Незакриті документи", "Комісія");

    /** Картку клієнта додаток показує по-своєму: сальдо, накладні, оплати й комісія. */
    val card get() = this == ClientCard || this == ComCard
}
