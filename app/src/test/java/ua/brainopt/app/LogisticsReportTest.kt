package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class LogisticsReportTest {
    private val html = javaClass.getResource("/order_report_logistics.html")!!.readText()

    @Test fun readsOrdersAndItems() {
        val list = LogisticsReport.parse(html)!!
        assertEquals(listOf("40-00000101", "40-00000102", "40-00000103", "40-00000090"), list.map { it.number })
        val o = list[0]
        assertEquals(LocalDateTime.of(2026, 12, 11, 10, 40), o.created)
        assertEquals("Частково відвантажено", o.status)
        assertEquals("16.12.2026 18:00", o.shipping)
        assertEquals("22.12.2026", o.reservedUntil)
        assertEquals("Львів, Головний", o.target)
        assertEquals("Тестовий Покупець +380 (00) 000-00-00", o.client)
        assertEquals(7, o.quantity); assertEquals(2, o.left)
        // Дата справжня, щойно видано хоч щось: перше замовлення відвантажено частково, а третє ще в броні.
        assertEquals(listOf("Відвантаження", "Відвантаження", "Готовність", "Відвантаження"), list.map { it.dateLabel })
        assertEquals("Блок живлення 600W \"ATX\", 2x6+2 pin Тестовий товар 1", o.items[0].name)
        assertEquals(ReportItem("U0200003", "Перехідник HDMI M to VGA F Тестовий товар 3", 2, 0, 2,
            listOf(Supply("У дорозі", "Т-1", 2, "21.12.2026 14:00"))), o.items[2])
        assertEquals(listOf(Supply("У резерві", "Київ", 3, "21.12.2026 10:00"), Supply("Під замовлення", "", 5, "24.12.2026")), list[2].items[0].supplies)
        assertEquals(LocalDateTime.of(2026, 12, 14, 9, 4), list[1].created)
    }

    @Test fun itemWithSeveralReservesStaysOneItem() {
        // Другий резерв того самого товару займає окремий рядок: комірки товару в ньому порожні або об'єднані з попередніми.
        val row = html.lines().first { "U0200005" in it }
        val second = "<TD>Львів</TD><TD>4</TD>" + "<TD></TD>".repeat(9)
        val blank = html.replace(row, row + "\n</TR>\n<TR>" + "<TD><SPAN></SPAN></TD>".repeat(8) + second)
        var n = 0
        val merged = html.replace(row, Regex("<TD").replace(row) { if (n++ < 8) "<TD ROWSPAN=2" else it.value } + "\n</TR>\n<TR>" + second)
        for (report in listOf(blank, merged)) {
            val list = LogisticsReport.parse(report)!!
            assertEquals(4, list.size)
            val o = list[2]
            assertEquals(1, o.items.size); assertEquals(8, o.quantity)
            assertEquals(listOf("Київ" to 3, "" to 5, "Львів" to 4), o.items[0].supplies.map { it.place to it.quantity })
        }
    }

    @Test fun emptyAndUnknownReportsDiffer() {
        assertEquals(emptyList<ReportOrder>(), LogisticsReport.parse(""))
        assertEquals(emptyList<ReportOrder>(), LogisticsReport.parse("<h2>Звіт по замовленнях</h2>"))
        assertNull(LogisticsReport.parse("<div>Замовлення 40-1 від 11.12.2026 10:40:19</div>"))
        assertNull(LogisticsReport.parse(html.replace("Видано", "Інша назва")))
    }

    @Test fun searchCoversNumberCodeAndName() {
        val o = LogisticsReport.parse(html)!![0]
        assertTrue(o.matches("0101")); assertTrue(o.matches("u0200003")); assertTrue(o.matches("монітор")); assertTrue(o.matches(""))
        assertFalse(o.matches("Радіатор"))
    }
}
