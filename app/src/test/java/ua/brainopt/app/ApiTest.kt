package ua.brainopt.app

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class ApiTest {
    private val server = MockWebServer()
    private lateinit var api: BrainApi

    @Before fun start() {
        server.start()
        api = BrainApi(server.url("/").toString(), 0) { Credentials("user", md5("test")) }
    }
    @After fun stop() = server.shutdown()

    private fun reply(body: String) = server.enqueue(MockResponse().setBody(body))
    private fun path() = server.takeRequest().path
    private fun test(block: suspend () -> Unit) = runBlocking { block() }

    @Test fun loginSendsMd5() = test {
        reply("""{"status":1,"result":"sid1"}"""); reply("""{"status":1,"result":[]}""")
        api.cart()
        assertEquals("login=user&password=098f6bcd4621d373cade4e832627b4f6", server.takeRequest().body.readUtf8())
        assertEquals("/order/sid1", path())
    }

    @Test fun expiredSessionReloginsOnce() = test {
        reply("""{"status":1,"result":"old"}""")
        reply("""{"status":0,"error_code":5,"error_message":"Session identifier is outdate"}""")
        reply("""{"status":1,"result":"new"}""")
        reply("""{"status":1,"reserveddate":"21.12.2026"}""")
        assertEquals("21.12.2026", api.reserve("77", null))
        assertEquals(listOf("/auth", "/order/77/reserve/old", "/auth", "/order/77/reserve/new"), List(4) { path() })
    }

    @Test fun missingRightsAreExplainedWithoutRelogin() = test {
        reply("""{"status":1,"result":"sid1"}""")
        reply("""{"status":0,"error_code":34,"error_message":"Not enough permissions. Connect to administrator."}""")
        reply("""{"status":1,"result":[]}""")
        try { api.orders(null, "01.12.2026", "21.12.2026", 50, 0); fail() } catch (e: ApiException) {
            assertEquals(34, e.code)
            assertTrue(e.message, e.message!!.contains("«Адміністратор»"))
        }
        api.cart() // та сама сесія далі працює для дозволених розділів
        assertEquals(listOf("/auth", "/orders/sid1", "/order/sid1"), List(3) { path()!!.substringBefore("?") })
    }

    @Test fun lostResponseIsNotRetried() = test {
        reply("""{"status":1,"result":"s"}""")
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        try { api.ship("5", null, null); fail() } catch (e: UnknownOutcomeException) { }
        assertEquals(2, server.requestCount)
    }

    @Test fun shipSendsDateAndAccounting() = test {
        reply("""{"status":1,"result":"s"}"""); reply("""{"status":1}""")
        api.ship("5", "30.12.2026 16:30", true)
        server.takeRequest()
        val r = server.takeRequest()
        assertEquals("/order/5/ship/s", r.path)
        assertEquals("shipingdate=30.12.2026%2016%3A30&accounting=1", r.body.readUtf8())
    }

    @Test fun parsesOrdersFromDocs() = test {
        reply("""{"status":1,"result":"s"}""")
        reply("""{"status":1,"result":{"count":2,"list":[{"orderID":"297487","type":"Відвантаження","status":"Обробка","currency":"USD",
            "quantity":5,"amount":259.77,"actual_amount":259.77,"reserveddate":"25.12.2013","closed":null,"targetID":"65",
            "items":[{"productID":"1155","quantity":"2","price":"38.01","actual_price":"38.01","reservedquantity":"0"}],
            "comments":[{"author":"Веб","text":"Доставка\n------------------------\n"}]},
            {"orderID":"2","type":"Чернетка","amount":"10.5","items":[],"comments":[]}]}}""")
        val page = api.orders("ordered", "01.12.2026", "20.12.2026", 50, 0)
        val (a, b) = page.list
        assertEquals(2, page.total)
        assertEquals(OrderKind.Shipped, a.kind); assertFalse(a.canShip); assertFalse(a.closed)
        assertEquals(BigDecimal("38.01"), a.items[0].price); assertEquals("Доставка", a.comments[0].text)
        assertEquals(OrderKind.Draft, b.kind); assertTrue(b.canShip); assertEquals(BigDecimal("10.5"), b.amount)
        server.takeRequest()
        assertEquals("/orders/s?type=ordered&date_start=01.12.2026&date_finish=20.12.2026&limit=50&offset=0", path())
    }

    @Test fun reportIsReadFromEitherField() = test {
        reply("""{"status":1,"result":"s"}""")
        reply("""{"status":1,"report":"<b>справжній</b>"}""")
        assertEquals("<b>справжній</b>", api.reportHtml(ReportType.Reserves, "01.12.2026", "20.12.2026"))
        server.takeRequest()
        assertEquals("/report/reserves/s?date_from=01.12.2026&date_to=20.12.2026", path())
        reply("""{"status":1,"result":"<b>за документацією</b>"}""")
        assertEquals("<b>за документацією</b>", api.reportHtml(ReportType.Reserves, "a", "b"))
        // Відповідь без звіту не можна показувати як «даних немає».
        reply("""{"status":1}""")
        try { api.reportHtml(ReportType.Reserves, "a", "b"); fail() } catch (e: ApiException) { assertEquals(37, e.code) }
    }

    @Test fun xlsErrorIsReportedAndBinaryPasses() = test {
        reply("""{"status":1,"result":"s"}""")
        reply("""{"status":0,"error_code":54,"error_message":"x"}""")
        try { api.reportXls(ReportType.Reserves, "a", "b"); fail() } catch (e: ApiException) { assertEquals(54, e.code) }
        reply("PK-binary")
        assertEquals("PK-binary", String(api.reportXls(ReportType.Reserves, "a", "b")))
    }

    @Test fun rateLimitSpacesParallelCalls() = runBlocking {
        val slow = BrainApi(server.url("/").toString(), 200) { Credentials("u", "p") }
        reply("""{"status":1,"result":"s"}"""); repeat(3) { reply("""{"status":1,"result":[]}""") }
        val t = System.nanoTime()
        List(3) { async { slow.currencies() } }.awaitAll()
        assertTrue((System.nanoTime() - t) / 1_000_000 >= 580)
        assertEquals(4, server.requestCount)
    }

    @Test fun productReadsMixedTypes() {
        val p = Product.parse(JSONObject("""{"productID":101,"price":"1193.06","price_uah":"10916.54",
            "available":{"1":3,"2":1},"non_returnable":1,"is_archive":false}"""))
        assertEquals("101", p.id); assertEquals(4, p.available)
        assertTrue(p.nonReturnable); assertFalse(p.archive); assertTrue(p.buyable)
        // Без stocks_expected не можна сказати, що товару немає.
        assertNull(p.stock)
    }

    @Test fun stockIsKnownOnlyFromProductCard() {
        fun stock(fields: String) = Product.parse(JSONObject("""{"productID":1$fields}""")).stock
        assertNull(stock(""))
        assertTrue(stock(""","available":[],"stocks_expected":[]""")!!.gone)
        stock(""","available":[],"stocks_expected":{"19":"2026-12-25 05:30:00","29":"2026-12-23 14:00:00"}""")!!.run {
            assertFalse(gone); assertEquals(LocalDateTime.of(2026, 12, 23, 14, 0), expected)
        }
        stock(""","available":{"1":2,"58":3},"stocks_expected":[]""")!!.run { assertFalse(gone); assertEquals(5, count) }
    }
}
