package ua.brainopt.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Звідки ще надійде товар: резерв на складі, транзит або замовлення в постачальника. */
data class Supply(val source: String, val place: String, val quantity: Int, val arrival: String)

data class ReportItem(
    val code: String, val name: String, val ordered: Int, val issued: Int, val left: Int, val supplies: List<Supply>,
)

/**
 * Замовлення зі звіту «Замовлення (логістика)». Звіт не містить ні ідентифікатора замовлення для API, ні цін,
 * тому таке замовлення можна лише переглядати.
 */
data class ReportOrder(
    val number: String, val created: LocalDateTime, val status: String, val shipping: String,
    val reservedUntil: String, val target: String, val client: String, val items: List<ReportItem>,
) {
    val quantity get() = items.sumOf { it.ordered }
    val left get() = items.sumOf { it.left }
    /** Поки нічого не видано, дата відвантаження — лише план: див. [Order.dateLabel]. */
    val dateLabel get() = if (items.any { it.issued > 0 }) "Відвантаження" else "Готовність"

    fun matches(query: String) = query.isBlank() || number.contains(query, true) ||
        items.any { it.name.contains(query, true) || it.code.contains(query, true) }
}

object LogisticsReport {
    private val TITLE = Regex("""(?:Замовлення|Заказ)\s+(\S+)\s+(?:від|от)\s+(\d{2}\.\d{2}\.\d{4})\s+(\d{1,2}):(\d{2})(?::\d{2})?""")
    private val CODE = Regex("""\p{Lu}{1,3}\d{5,}""")
    private const val DATE = """(\d{2}\.\d{2}\.\d{4})(?:\s+(\d{1,2}:\d{2})(?::\d{2})?)?"""
    private val SHIPPING = Regex("""(?:Дата відвантаження|Дата отгрузки):\s*$DATE""")
    private val RESERVED = Regex("""(?:Бронь до|Резерв до):\s*$DATE""")
    private val WHEN = Regex(DATE)
    private val day = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    /** null означає, що Brain змінив вигляд звіту й розібрати його не вдалося. */
    fun parse(html: String): List<ReportOrder>? {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html)
        val table = doc.select("table").firstOrNull { t -> rows(t).any { r -> cells(r).any { it.text().trim() in NAME } } }
            ?: return if (TITLE.containsMatchIn(doc.text())) null else emptyList()
        val grid = grid(rows(table))
        val nameRow = grid.indexOfFirst { r -> r.any { it?.text()?.trim() in NAME } }
        val firstData = grid.indexOfFirst { r -> TITLE.containsMatchIn(text(r)) }
        if (firstData < 0) return emptyList()
        if (nameRow > firstData) return null
        val columns = Columns.of(grid.subList(0, firstData)) ?: return null

        val orders = mutableListOf<ReportOrder>()
        var head = mutableListOf<Element>()
        var items = mutableListOf<ReportItem>()
        fun flush() { order(head, items)?.let(orders::add); head = mutableListOf(); items = mutableListOf() }
        var lastCode: Element? = null
        var lastTitle: Element? = null
        for (row in grid.drop(firstData)) {
            val code = row.getOrNull(columns.code)
            val name = row.getOrNull(columns.name)
            val title = row.firstOrNull { it != null && TITLE.containsMatchIn(it.text()) }
            when {
                // Заголовок може тягнутися на кілька рядків (rowspan): нове замовлення починає лише нова комірка.
                title != null && title !== lastTitle -> { flush(); head += row.filterNotNull().distinct(); lastCode = null; lastTitle = title }
                // Другий резерв того самого товару займає окремий рядок: код у ньому порожній або об'єднаний з попереднім.
                items.isNotEmpty() && (code === lastCode || code?.text().isNullOrBlank() && columns.number(row, columns.ordered) == 0) ->
                    items[items.lastIndex] = items.last().let { it.copy(supplies = it.supplies + columns.supplies(row)) }
                code != null && name != null && code !== name && CODE.matches(code.text().trim()) -> {
                    items += ReportItem(code.text().trim(), name.text().trim(), columns.number(row, columns.ordered),
                        columns.number(row, columns.issued), columns.number(row, columns.left), columns.supplies(row))
                    lastCode = code
                }
                items.isEmpty() -> head += row.filterNotNull().distinct().filter { c -> head.none { it === c } }
            }
        }
        flush()
        return orders
    }

    private val NAME = setOf("Найменування", "Наименование")

    private fun rows(table: Element) = table.children().flatMap { if (it.normalName() == "tr") listOf(it) else it.children().filter { r -> r.normalName() == "tr" } }
    private fun cells(row: Element) = row.children().filter { it.normalName() == "td" || it.normalName() == "th" }
    private fun text(row: List<Element?>) = row.filterNotNull().distinct().joinToString(" ") { it.text() }

    /** Розгортає colspan і rowspan, щоб номер стовпця в кожному рядку означав те саме. */
    private fun grid(rows: List<Element>): List<List<Element?>> {
        val carried = HashMap<Int, Pair<Element, Int>>() // стовпець -> комірка й скільки рядків їй ще тривати
        return rows.map { row ->
            val out = ArrayList<Element?>()
            val next = ArrayDeque(cells(row))
            while (next.isNotEmpty() || (carried.keys.maxOrNull() ?: -1) >= out.size) {
                val c = carried[out.size]
                if (c != null) {
                    if (c.second > 1) carried[out.size] = c.first to c.second - 1 else carried.remove(out.size)
                    out.add(c.first)
                    continue
                }
                val cell = next.removeFirstOrNull()
                if (cell == null) { out.add(null); continue }
                val down = (cell.attr("rowspan").trim().toIntOrNull() ?: 1).coerceIn(1, 1000)
                repeat((cell.attr("colspan").trim().toIntOrNull() ?: 1).coerceIn(1, 100)) {
                    if (down > 1) carried[out.size] = cell to down - 1
                    out.add(cell)
                }
            }
            out
        }
    }

    private class Columns(val code: Int, val name: Int, val ordered: Int, val issued: Int, val left: Int, val groups: List<Group>) {
        class Group(val source: String, val place: Int, val quantity: Int, val time: Int)

        fun number(row: List<Element?>, column: Int): Int =
            row.getOrNull(column)?.text()?.replace(Regex("""[\s\u00A0]"""), "")?.replace(',', '.')?.toBigDecimalOrNull()?.toInt() ?: 0

        fun supplies(row: List<Element?>) = groups.mapNotNull { g ->
            val n = number(row, g.quantity)
            if (n <= 0) null else Supply(g.source, row.getOrNull(g.place)?.text()?.trim().orEmpty(), n,
                time(WHEN.find(row.getOrNull(g.time)?.text().orEmpty())))
        }

        companion object {
            fun of(header: List<List<Element?>>): Columns? {
                val width = header.maxOf { it.size }
                val labels = (0 until width).map { c ->
                    header.mapNotNull { it.getOrNull(c) }.distinct().joinToString(" ") { it.text().trim() }.lowercase()
                }
                fun find(vararg names: String) = labels.indexOfFirst { l -> names.any { l.endsWith(it) } }
                fun group(source: String, vararg prefix: String): Group? {
                    val mine = labels.indices.filter { i -> prefix.any { labels[i].contains(it) } }
                    fun column(vararg names: String) = mine.firstOrNull { i -> names.any { labels[i].endsWith(it) } } ?: -1
                    val quantity = column("кількість", "количество")
                    return if (quantity < 0) null else Group(source, column("склад", "док."), quantity, column("час прибуття", "время прибытия"))
                }
                val code = find("код"); val name = find("найменування", "наименование")
                val ordered = find("кількість у замовленні", "количество в заказе")
                val issued = find("видано", "выдано"); val left = find("залишилося відвантажити", "осталось отгрузить")
                if (listOf(code, name, ordered, issued, left).any { it < 0 }) return null
                return Columns(code, name, ordered, issued, left, listOfNotNull(
                    group("У резерві", "резерви", "резервы"), group("У дорозі", "транзит"), group("Під замовлення", "під замовлення", "под заказ")))
            }
        }
    }

    private fun time(m: MatchResult?): String {
        if (m == null) return ""
        val t = m.groupValues[2]
        return m.groupValues[1] + if (t.isBlank() || t.matches(Regex("0?0:00"))) "" else " $t"
    }

    private fun order(head: List<Element>, items: List<ReportItem>): ReportOrder? {
        val text = head.joinToString(" ") { it.text() }
        val t = TITLE.find(text) ?: return null
        val (number, date, hour, minute) = t.destructured
        val created = runCatching { LocalDate.parse(date, day).atTime(hour.toInt(), minute.toInt()) }.getOrNull() ?: return null
        // Підпис і значення можуть бути в одній комірці або в сусідніх, тому читаємо комірки по порядку.
        val parts = head.flatMap(::leaves).map { it.trim() }.filter { it.isNotEmpty() }
        fun after(vararg labels: String): String {
            val i = parts.indexOfFirst { p -> labels.any { p.startsWith("$it:") } }
            if (i < 0) return ""
            return parts[i].substringAfter(':').trim().ifEmpty { parts.getOrNull(i + 1)?.takeIf { !it.endsWith(":") }.orEmpty() }
        }
        val target = after("Пункт видачі", "Пункт выдачи")
        val client = after("Клієнт", "Клиент").trimEnd('.')
        val status = parts.lastOrNull { p ->
            ':' !in p && p != target && p.trimEnd('.') != client && !TITLE.containsMatchIn(p) && !WHEN.containsMatchIn(p) && p.any(Char::isLetter)
        }.orEmpty()
        return ReportOrder(number, created, status, time(SHIPPING.find(text)), time(RESERVED.find(text)), target, client, items)
    }

    /** Найдрібніші шматки тексту в порядку появи. */
    private fun leaves(e: Element): List<String> =
        e.select("*").flatMap { x -> x.textNodes().map { it.text() } }.ifEmpty { listOf(e.text()) }
}
