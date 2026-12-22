package ua.brainopt.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class CardKind { Sale, Payment, Commission, Services, Other }

enum class CardFilter(val title: String, val kinds: Set<CardKind>) {
    All("Усі", CardKind.entries.toSet()),
    Sales("Накладні", setOf(CardKind.Sale)),
    Payments("Оплати", setOf(CardKind.Payment)),
    Commission("Комісія", setOf(CardKind.Commission, CardKind.Services)),
    Other("Інше", setOf(CardKind.Other)),
}

data class CardLine(val code: String, val name: String, val quantity: BigDecimal, val price: BigDecimal)

/** Документ картки клієнта. Суми у валюті договору: прихід збільшує сальдо, розхід зменшує. */
data class CardDoc(
    val date: LocalDate, val number: String, val title: String, val kind: CardKind,
    val income: BigDecimal, val expense: BigDecimal, val balance: BigDecimal,
    /** Склад, з якого відвантажено товар за накладною. */
    val warehouse: String = "",
    /** Документ у гривнях: сума і курс, за яким її перераховано у валюту договору. */
    val uah: BigDecimal? = null, val rate: String = "",
    /** Пояснення до коригування, наприклад «Зарахована комісія по замовленнях до 19.09.2026». */
    val note: String = "",
    /** Замовлення Brain (40-26000000), до якого належить накладна чи оплата, і коли його створено. */
    val order: String = "", val orderDate: String = "",
    val payer: String = "",
    /** Коли товар відвантажили. */
    val shipped: String = "",
    val lines: List<CardLine> = emptyList(),
) {
    val amount: BigDecimal get() = income - expense
}

data class CardContract(val name: String, val docs: List<CardDoc>, val balance: BigDecimal) {
    /** Сальдо перед першим документом періоду. */
    val opening: BigDecimal get() = docs.firstOrNull()?.let { it.balance - it.income + it.expense } ?: balance

    fun of(kind: CardKind) = docs.filter { it.kind == kind }

    /** Сальдо на кінець кожного дня періоду. Документи в звіті йдуть за датою. */
    fun daily(from: LocalDate, to: LocalDate): List<BigDecimal> {
        val end = docs.associate { it.date to it.balance }
        var now = opening
        return generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.map { day -> now = end[day] ?: now; now }.toList()
    }
}

/**
 * foreign: true, коли суми в іноземній валюті, а гривні Brain перераховує за курсом. null, коли за період
 * перерахунків не було й валюти зі звіту не видно.
 */
class CustomerCard(val contracts: List<CardContract>, val foreign: Boolean?)

/** Звіт «Картка клієнта»: накладні, оплати, нарахування й сальдо за договорами. */
object ClientCardReport {
    private val DAY = Regex("""\d{2}\.\d{2}\.\d{4}""")
    private val WHEN = Regex("""(\d{2}\.\d{2}\.\d{4})(?:\s+(\d{1,2}:\d{2}))?""")
    private val ORDER = Regex("""№\s*(\S+)\s+(?:від|от)\s+(\d{2}\.\d{2}\.\d{4}(?:\s+\d{1,2}:\d{2})?)""")
    private val UAH = Regex("""\((-?[\d\s]+(?:,\d+)?)\s*(?:грн|uah)\.?\s*(?:курс|kurs):\s*([\d,.]+)\s*\)""", RegexOption.IGNORE_CASE)
    private val NOTE = Regex("""\(\s*([^()]*?)\s*\)\s*$""")
    private val PAYER = Regex("""(?:платник|плательщик):\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s+""")
    private val day = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    /**
     * null означає, що Brain змінив вигляд звіту й розібрати його надійно не вдалося.
     * until: останній день обраного періоду. Сайт додає до звіту ще й наступний день, тож його документи відкидаємо,
     * щоб сальдо й підсумки відповідали обраним датам.
     */
    fun parse(html: String, until: LocalDate? = null): CustomerCard? {
        if (html.isBlank()) return CustomerCard(emptyList(), null)
        val rows = Jsoup.parse(html).select("tr").map(::cells)
        val head = rows.indexOfFirst { r -> r.values.any { it.startsWith("Сальдо") } && r.values.any { it == "Дата" } }
        if (head < 0) return null
        val labels = rows[head]
        fun column(vararg names: String) = labels.entries.firstOrNull { (_, v) -> names.any { v.startsWith(it) } }?.key ?: -1
        val date = column("Дата"); val number = column("№"); val title = column("Документ")
        val income = column("Прих"); val expense = column("Розх", "Расх"); val balance = column("Сальдо")
        if (listOf(date, number, title, income, expense, balance).any { it < 0 }) return null

        val contracts = mutableListOf<CardContract>()
        var name: String? = null
        var docs = mutableListOf<CardDoc>()
        var total: BigDecimal? = null
        /** false, якщо «Поточне САЛЬДО» не збіглося з сальдо останнього документа: тоді звіт прочитано неправильно. */
        fun flush(): Boolean {
            val n = name
            val t = total
            val last = docs.lastOrNull()
            if (t != null && last != null && (t - last.balance).abs() > CENT) return false
            if (n != null || docs.isNotEmpty()) {
                val kept = if (until == null) docs else docs.filter { !it.date.isAfter(until) }
                val end = kept.lastOrNull()?.balance ?: docs.firstOrNull()?.let { it.balance - it.income + it.expense } ?: t ?: BigDecimal.ZERO
                contracts += CardContract(n.orEmpty(), kept, end)
            }
            name = null; docs = mutableListOf(); total = null
            return true
        }
        for (row in rows.drop(head + 1)) {
            val text = row.values.joinToString(" ")
            val first = row.values.firstOrNull().orEmpty()
            when {
                first.startsWith("По договору:") || first.startsWith("По договору ") -> { if (!flush()) return null; name = first.substringAfter("договору").trimStart(':', ' ') }
                first.startsWith("Поточне САЛЬДО", true) || first.startsWith("Текущее САЛЬДО", true) -> total = amount(row[balance]) ?: return null
                first.startsWith("Обороти") || first.startsWith("Обороты") -> Unit
                DAY.matches(row[date].orEmpty()) -> {
                    val d = doc(row, date, number, title, income, expense, balance) ?: return null
                    // Кожен документ має зводитися з попереднім, інакше стовпці прочитано неправильно.
                    val before = docs.lastOrNull()
                    if (before != null && (before.balance + d.income - d.expense - d.balance).abs() > CENT) return null
                    docs += d
                }
                docs.isEmpty() -> Unit
                text.startsWith("Рах") || text.startsWith("Сч") -> docs[docs.lastIndex] = invoice(docs.last(), text)
                text.startsWith("Дата відвантаження") || text.startsWith("Дата отгрузки") -> {
                    val m = WHEN.find(text.substringAfter(':')) ?: continue
                    docs[docs.lastIndex] = docs.last().copy(shipped = m.groupValues[1] + m.groupValues[2].let { if (it.isBlank()) "" else " $it" })
                }
                row[number]?.all(Char::isDigit) == true && row[title] != null && row[date] == null -> {
                    val code = row.entries.firstOrNull { (k, v) -> k > number && k < title && v.isNotBlank() }?.value.orEmpty()
                    val line = CardLine(code, row[title].orEmpty(), money(row[income]) ?: BigDecimal.ZERO, money(row[expense]) ?: BigDecimal.ZERO)
                    docs[docs.lastIndex] = docs.last().let { it.copy(lines = it.lines + line) }
                }
            }
        }
        if (!flush()) return null
        val all = contracts.flatMap { it.docs }
        return CustomerCard(contracts.filter { it.name.isNotBlank() || it.docs.isNotEmpty() }, if (all.any { it.uah != null }) true else null)
    }

    private fun doc(row: Map<Int, String>, date: Int, number: Int, title: Int, income: Int, expense: Int, balance: Int): CardDoc? {
        val text = row[title].orEmpty()
        val lower = text.lowercase()
        val uah = UAH.find(text)
        // Останні дужки — це пояснення, якщо тільки в них не сума в гривнях.
        val tail = NOTE.find(text)
        val note = tail?.takeIf { uah == null || it.range.first > uah.range.first }?.groupValues?.get(1).orEmpty()
        val kind = when {
            lower.startsWith("реалізація") || lower.startsWith("реализация") -> CardKind.Sale
            // Лише гроші від клієнта: вихідне доручення чи видатковий ордер — це повернення, а не оплата.
            INCOMING.any { lower.startsWith(it) } -> CardKind.Payment
            note.contains("коміс", true) || note.contains("комисс", true) -> CardKind.Commission
            note.contains("фін", true) && note.contains("послуг", true) || note.contains("фин", true) && note.contains("услуг", true) -> CardKind.Services
            else -> CardKind.Other
        }
        return CardDoc(
            date = runCatching { LocalDate.parse(row[date], day) }.getOrNull() ?: return null,
            number = row[number].orEmpty(),
            title = text.substringBefore('(').trim().ifEmpty { text },
            kind = kind,
            income = money(row[income]) ?: BigDecimal.ZERO,
            expense = money(row[expense]) ?: BigDecimal.ZERO,
            balance = amount(row[balance]) ?: return null,
            warehouse = if (kind == CardKind.Sale) warehouse(note) else "",
            uah = uah?.let { money(it.groupValues[1]) },
            rate = uah?.groupValues?.get(2).orEmpty(),
            note = if (kind == CardKind.Sale) "" else note,
        )
    }

    private fun invoice(d: CardDoc, text: String): CardDoc {
        val m = ORDER.find(text)
        return d.copy(
            order = m?.groupValues?.get(1)?.trimEnd(',').orEmpty(), orderDate = m?.groupValues?.get(2).orEmpty(),
            payer = PAYER.find(text)?.groupValues?.get(1)?.trim().orEmpty(),
        )
    }

    /** «Львів__БУЗКОВА_ГОЛОВНИЙ» → «Львів, Бузкова головний». */
    private fun warehouse(raw: String): String = raw.split("__").joinToString(", ") { part ->
        part.replace('_', ' ').trim().split(' ').joinToString(" ") { w ->
            if (w.length > 2 && w.none(Char::isLowerCase) && w.any(Char::isLetter)) w.lowercase() else w
        }.replaceFirstChar(Char::uppercase)
    }

    /** Текст комірок за номером стовпця з урахуванням colspan; порожні пропущено. */
    private fun cells(tr: Element): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        var column = 0
        for (td in tr.children()) {
            if (td.normalName() != "td" && td.normalName() != "th") continue
            val t = td.text().replace('\u00A0', ' ').replace(SPACES, " ").trim()
            if (t.isNotEmpty()) out[column] = t
            column += (td.attr("colspan").trim().toIntOrNull() ?: 1).coerceIn(1, 100)
        }
        return out
    }

    private fun money(s: String?): BigDecimal? = s?.replace(SPACES, "")?.replace(',', '.')?.toBigDecimalOrNull()

    /** Сальдо: порожня комірка — це нуль, бо нулі 1С друкує порожніми. Перевірка ланцюжка сальдо це підтвердить. */
    private fun amount(s: String?): BigDecimal? = if (s == null) BigDecimal.ZERO else money(s)

    private val INCOMING = listOf("платіжне доручення вхідне", "платежное поручение входящее", "прибутковий касовий ордер", "приходный кассовый ордер")

    private val CENT = BigDecimal("0.011")
}
