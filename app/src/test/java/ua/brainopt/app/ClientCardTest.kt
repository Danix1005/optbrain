package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class ClientCardTest {
    // Git на Windows може видати файл із CRLF, а тести шукають у ньому рядки з \n.
    private val html = javaClass.getResource("/client_card.html")!!.readText().replace("\r\n", "\n")
    private fun d(s: String) = BigDecimal(s)

    @Test fun readsDocumentsAndBalances() {
        val card = ClientCardReport.parse(html)!!
        assertEquals(true, card.foreign)
        assertEquals(listOf("дилерський (Тест)", "комісійний (Тест)"), card.contracts.map { it.name })
        val c = card.contracts[0]
        assertEquals(listOf(CardKind.Sale, CardKind.Payment, CardKind.Commission, CardKind.Services, CardKind.Other, CardKind.Sale), c.docs.map { it.kind })
        assertEquals(d("1000.00"), c.opening)
        assertEquals(d("1200.00"), c.balance)

        val sale = c.docs[0]
        assertEquals(LocalDate.of(2026, 12, 1), sale.date)
        assertEquals("РТУК00000001", sale.number)
        assertEquals("Реалізація товарів і послуг", sale.title)
        assertEquals("Київ, Тестовий склад", sale.warehouse)
        assertEquals(d("520.50"), sale.expense); assertEquals(BigDecimal.ZERO, sale.income); assertEquals(d("479.50"), sale.balance)
        assertEquals("40-10000001", sale.order); assertEquals("30.11.2026 17:05", sale.orderDate)
        assertEquals("01.12.2026 11:00", sale.shipped)
        assertEquals(listOf(CardLine("U0000001", "Ноутбук тестовий 15.6\" FHD", d("1"), d("500.00")), CardLine("U0000002", "Миша тестова", d("2"), d("10.25"))), sale.lines)
        assertEquals("", sale.note); assertEquals("", sale.payer)

        val pay = c.docs[1]
        assertEquals(d("1000.00"), pay.income); assertEquals(d("12.50"), pay.expense)
        assertEquals(d("41500.00"), pay.uah); assertEquals("41,5", pay.rate)
        assertEquals("ТОВ \"ТЕСТОВИЙ ПЛАТНИК\"", pay.payer)
        assertEquals("40-10000002", pay.order); assertEquals("01.12.2026 10:00", pay.orderDate)
        assertEquals("", pay.note); assertEquals("", pay.warehouse); assertTrue(pay.lines.isEmpty())

        val commission = c.docs[2]
        assertEquals("Зарахована комісія по замовленнях до 28.11.2026", commission.note)
        assertEquals("Коригування взаєморозрахунків та балансів", commission.title)
        assertEquals(d("4150.00"), commission.uah); assertEquals(d("100.00"), commission.amount)

        val services = c.docs[3]
        assertEquals(d("-207.50"), services.uah); assertEquals(d("-5.00"), services.amount)
        assertEquals("Зараховано фін послуги по замовленнях до 28.11.2026", services.note)

        val other = c.docs[4]
        assertEquals("Коригування взаєморозрахунків та балансів", other.title); assertEquals("", other.note); assertNull(other.uah)

        assertEquals("Львів, Бузкова головний", c.docs[5].warehouse)
        assertEquals("04.12.2026 9:21", c.docs[5].orderDate)
        assertEquals(listOf(CardLine("U0000003", "Монітор тестовий 27\" IPS", d("3"), d("120.00"))), c.docs[5].lines)

        // Сальдо на початок, рух за період і поточне сальдо мають сходитися.
        assertEquals(c.balance, c.docs.fold(c.opening) { a, x -> a + x.amount })

        val second = card.contracts[1]
        assertEquals(1, second.docs.size); assertEquals(CardKind.Other, second.docs[0].kind)
        assertEquals("Повернення коштів покупцю", second.docs[0].title)
        assertEquals(d("-50.00"), second.balance); assertEquals(d("0.00"), second.opening)
    }

    @Test fun brokenRunningBalanceMeansUnreadable() {
        // Якщо сальдо документа не сходиться з попереднім, стовпці прочитано неправильно: краще показати звіт як є.
        assertNull(ClientCardReport.parse(html.replace("1&nbsp;467,00", "1&nbsp;468,00")))
    }

    @Test fun unknownLayoutIsUnreadableAndBlankIsEmpty() {
        assertNull(ClientCardReport.parse("<table><tr><td>Щось інше</td></tr></table>"))
        assertNull(ClientCardReport.parse(html.replace(">Сальдо<", ">Залишок<")))
        assertTrue(ClientCardReport.parse("")!!.contracts.isEmpty())
    }

    @Test fun periodWithoutDocumentsKeepsBalance() {
        val start = html.indexOf("<TR CLASS=R3>\n<TD CLASS=\"R6C0\"")
        val end = html.indexOf("<TR CLASS=R3>\n<TD CLASS=\"R170C0\"")
        val empty = html.removeRange(start, end).substringBefore("<TR CLASS=R5>\n<TD CLASS=\"R5C0\" COLSPAN=14><SPAN STYLE=\"white-space:nowrap;max-width:0px;\">По&nbsp;договору:&nbsp;комісійний") + "</TABLE>"
        val card = ClientCardReport.parse(empty)!!
        assertEquals(1, card.contracts.size)
        val c = card.contracts[0]
        assertTrue(c.docs.isEmpty())
        assertEquals(d("1200.00"), c.balance); assertEquals(d("1200.00"), c.opening)
        assertNull(card.foreign)
    }

    // Мінімальна картка в тих самих стовпцях, що й справжня: Дата 0, № 2, Документ 4, Прих. 10, Розх. 11, Сальдо 12.
    private fun card(vararg rows: String) =
        "<table><tr><td colspan=2>Дата</td><td colspan=2>№/Код</td><td colspan=6>Документ</td><td>Прих./К-сть</td><td>Розх./Ціна</td><td colspan=2>Сальдо</td></tr>" +
            "<tr><td colspan=14>По договору: дилерський (Тест)</td></tr>" + rows.joinToString("") + "</table>"
    private fun row(date: String, no: String, title: String, inc: String, out: String, saldo: String) =
        "<tr><td colspan=2>$date</td><td colspan=2>$no</td><td colspan=6>$title</td><td>$inc</td><td>$out</td><td colspan=2>$saldo</td></tr>"
    private fun total(saldo: String) =
        "<tr><td colspan=10>Поточне САЛЬДО по договору: дилерський (Тест)</td><td></td><td></td><td colspan=2>$saldo</td></tr>"
    private val pay = row("30.09.2026", "ППвК1", "Платіжне доручення вхідне (4 150,00 грн курс: 41,5)", "100,00", "", "100,00")
    private val sale = row("01.10.2026", "РТУК1", "Реалізація товарів і послуг (Київ__СКЛАД)", "", "100,00", "")
    private val invoice = "<tr><td></td><td>Рах.:</td><td colspan=4>№ 40-26000001 від 30.09.2026 10:00:00</td></tr>"

    @Test fun emptyBalanceCellIsZero() {
        val c = ClientCardReport.parse(card(pay, sale, invoice, total("")))!!.contracts.single()
        assertEquals(listOf(CardKind.Payment, CardKind.Sale), c.docs.map { it.kind })
        assertEquals(0, c.docs[1].balance.signum()); assertEquals(0, c.balance.signum()); assertEquals(0, c.opening.signum())
        // Рахунок належить накладній, а не попередній оплаті.
        assertEquals("40-26000001", c.docs[1].order); assertEquals("", c.docs[0].order)
        // Порожнє сальдо, яке насправді не нуль, ланцюжок не пропустить.
        assertNull(ClientCardReport.parse(card(pay, row("01.10.2026", "РТУК1", "Реалізація товарів і послуг", "", "50,00", ""))))
    }

    @Test fun dropsTheExtraDaySiteAddsToPeriod() {
        val html = card(pay, sale, total(""))
        val c = ClientCardReport.parse(html, LocalDate.of(2026, 9, 30))!!.contracts.single()
        assertEquals(listOf("ППвК1"), c.docs.map { it.number })
        assertEquals(d("100.00"), c.balance); assertEquals(0, c.opening.signum())
        // Усі документи після кінця періоду: сальдо на кінець періоду — це сальдо перед ними.
        val none = ClientCardReport.parse(html, LocalDate.of(2026, 9, 29))!!.contracts.single()
        assertTrue(none.docs.isEmpty()); assertEquals(0, none.balance.signum())
    }

    @Test fun totalMustMatchLastDocument() {
        assertNull(ClientCardReport.parse(card(pay, total("90,00"))))
        assertEquals(d("100.00"), ClientCardReport.parse(card(pay, total("100,00")))!!.contracts.single().balance)
    }

    @Test fun refundIsNotPayment() {
        val refund = row("02.10.2026", "ППвихК1", "Платіжне доручення вихідне (2 075,00 грн курс: 41,5)", "", "50,00", "50,00")
        val c = ClientCardReport.parse(card(pay, refund))!!.contracts.single()
        assertEquals(listOf(CardKind.Payment, CardKind.Other), c.docs.map { it.kind })
    }

    @Test fun siteReportAnswer() {
        assertEquals("<table></table>", SiteReports.parse("""{"status":1,"report":"<table></table>"}"""))
        assertEquals("", SiteReports.parse("""{"status":"1","report":""}"""))
        assertEquals("Тестова помилка", runCatching { SiteReports.parse("""{"status":0,"message":"Тестова помилка"}""") }.exceptionOrNull()?.message)
        assertTrue(runCatching { SiteReports.parse("Некоректний тип звіту") }.exceptionOrNull() is SiteException)
        assertTrue(runCatching { SiteReports.parse("""{"status":1}""") }.exceptionOrNull() is SiteException)
        assertEquals("get_report?reportType=client_card&startDate=01.12.2026&finishDate=07.12.2026",
            SiteReports.path(ReportType.ClientCard, Period(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7))))
    }

    @Test fun dailyBalanceKeepsLastValueOfEachDay() {
        fun doc(day: Int, income: Int, balance: Int) = CardDoc(LocalDate.of(2026, 9, day), "1", "Оплата", CardKind.Payment,
            BigDecimal(income), BigDecimal.ZERO, BigDecimal(balance))
        val c = CardContract("Тест", listOf(doc(2, 10, 110), doc(4, 20, 130), doc(4, 5, 135)), BigDecimal(135))
        assertEquals(listOf(100, 110, 110, 135, 135).map(::BigDecimal), c.daily(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 5)))
        val empty = CardContract("Тест", emptyList(), BigDecimal(7))
        assertEquals(List(2) { BigDecimal(7) }, empty.daily(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 2)))
    }
}
