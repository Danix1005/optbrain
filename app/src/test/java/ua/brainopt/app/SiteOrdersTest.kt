package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class SiteOrdersTest {
    private val period = Period(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 21))
    private fun item(name: String, quantity: Int, price: String) =
        """{"ProductID":"101","ProductCode":"U0200001","Name":"ru","NameUa":"$name","Quantity":"$quantity","Price":"$price","ActualPrice":"1.00","Reservedquantity":"","DeliveryTime":"В будь-який час"}"""
    private fun order(type: String, status: Int, amount: String = "200.5", actual: String = "190", extra: String = "") =
        """{"OrderID":"26000001","Type":"$type","StatusID":"$status","DocumentNumber":"40-26000001  ","Currency":"UAH","AddDate":"2026-12-16 16:54:33",
        "Amount":$amount,"ActualAmount":$actual,"Quantity":3,"Reserveddate":"24.12.2026","Reservedquantity":"","Shipingdate":"23.12, після 11:00","Accounting":"1",
        "Closed":null,"TargetID":"14","AddressID":"0","NewCommentsCount":2,"Items":[${item("Кабель \\\"тест\\\"", 3, "66.83")}]$extra}"""
    private fun page(vararg orders: String, pages: String = "[]") = """{"status":1,"orders":[${orders.joinToString(",")}],"pages":$pages}"""

    @Test fun readsOrder() {
        val o = SiteOrders.parse(page(order("reserved", 12)), 0).list.single()
        assertEquals("26000001", o.id); assertEquals("40-26000001", o.document); assertTrue(o.site)
        assertEquals(OrderKind.Reserved, o.kind); assertEquals("Бронь", o.type); assertEquals("Частково заброньоване", o.status)
        assertEquals(BigDecimal("200.5"), o.amount); assertEquals(BigDecimal("190"), o.actualAmount)
        assertEquals("23.12, після 11:00", o.shippingDate); assertEquals("24.12.2026", o.reservedDate); assertEquals("14", o.targetId)
        assertEquals(3, o.quantity); assertTrue(o.accounting); assertEquals(2, o.newComments)
        assertEquals(OrderItem("101", 3, BigDecimal("66.83"), 0, "В будь-який час", "Кабель \"тест\"", "U0200001"), o.items.single())
    }

    @Test fun siteOrdersAreReadOnly() = listOf("new", "invoice", "quotation", "reserved", "ordered", "prepaid").forEach { type ->
        val o = SiteOrders.parse(page(order(type, 1)), 0).list.single()
        assertNotNull(type, o.kind); assertFalse(type, o.canReserve || o.canShip || o.canClose)
    }

    @Test fun finishedOrdersHideEstimates() {
        for ((type, status) in listOf("ordered" to 14, "ordered" to 47, "invoice" to 10, "reserved" to 5)) {
            val o = SiteOrders.parse(page(order(type, status)), 0).list.single()
            assertEquals("", o.shippingDate); assertNull(o.actualAmount); assertEquals(status in listOf(5, 10), o.closed)
        }
        // Для виставленого рахунку сайт сам не показує актуальної ціни.
        assertNull(SiteOrders.parse(page(order("invoice", 9)), 0).list.single().actualAmount)
        assertNull(SiteOrders.parse(page(order("reserved", 11, "190.00", "190")), 0).list.single().actualAmount)
        assertEquals("", SiteOrders.parse(page(order("reserved", 99)), 0).list.single().status)
    }

    @Test fun nextPageIsKnownOnlyFromPaginator() {
        val pages = """[{"pageName":1,"pageNum":1,"isCurrent":true},{"pageName":"Наступна","pageNum":2,"isCurrent":false,"isNext":true}]"""
        assertEquals(12, SiteOrders.parse(page(order("new", 34), pages = pages), 10).total)
        assertEquals(11, SiteOrders.parse(page(order("new", 34)), 10).total)
        assertEquals(OrderPage(emptyList(), 0), SiteOrders.parse(page(), 0))
    }

    @Test fun changedOrFailedAnswerIsAnError() {
        fun fails(text: String) = try { SiteOrders.parse(text, 0); fail(text) } catch (e: SiteException) { assertTrue(e.message!!.isNotBlank()) }
        fails("{"); fails("""{"status":1}"""); fails("""{"status":0}""")
        fails(page(order("new", 1).replace("\"Amount\"", "\"Sum\""))); fails(page(order("new", 1).replace("OrderID", "Id")))
        try { SiteOrders.parse("""{"status":0,"message":"Немає доступу"}""", 0); fail() } catch (e: SiteException) { assertEquals("Немає доступу", e.message) }
    }

    @Test fun deliveryIsEmptyOnlyWhenProductIsGone() {
        fun parse(self: String, home: String) = SiteProducts.parse("""{"status":1,"product":{"delivery_time_self":"$self","delivery_time_home":"$home"}}""")
        parse("23.12, після 18:25", "<b>за графіком</b> 24.12").run { assertFalse(gone); assertEquals("за графіком 24.12", courier) }
        assertFalse(parse("В будь-який час", "").gone)
        assertTrue(parse("", "").gone); assertTrue(parse("недоступний", "-").gone)
        // Невідомий термін не має виглядати як відсутність товару.
        for (text in listOf("{", """{"status":0}""", """{"status":1,"product":{"delivery_time_self":""}}"""))
            try { SiteProducts.parse(text); fail(text) } catch (e: SiteException) { assertTrue(e.message!!.isNotBlank()) }
    }

    @Test fun requestMatchesSiteFilters() {
        assertEquals("get_orders?dateStart=01.12.2026&dateFinish=21.12.2026&type=&orderSearch=&subsidiaryFilter=all&sortorder=desc&page=1",
            SiteOrders.path(null, period, 0, null))
        assertTrue(SiteOrders.path(OrderKind.Invoice, period, 20, null).run { contains("type=invoice%2Cquotation") && endsWith("page=3") })
        assertTrue(SiteOrders.path(OrderKind.Shipped, period, 0, "26000001").contains("type=ordered&orderSearch=26000001&"))
        assertTrue(SiteOrders.path(null, period, 0, "4026000001").contains("orderSearch=26000001&"))
    }
}
