package ua.brainopt.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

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

    /** Перший користувач вийшов, поки Brain ще відповідав на його вхід, а другий уже ввійшов. */
    @Test fun lateLoginDoesNotReplaceNextUser() = runBlocking {
        var user: Credentials? = Credentials("first", "1")
        val shared = BrainApi(server.url("/").toString(), 0) { user }
        server.enqueue(MockResponse().setBody("""{"status":1,"result":"first"}""").setBodyDelay(600, TimeUnit.MILLISECONDS))
        reply("""{"status":1,"result":"second"}"""); reply("""{"status":1,"result":[]}""")
        val late = async(Dispatchers.Default) { runCatching { shared.cart() }.exceptionOrNull() }
        assertEquals("/auth", path())
        user = null; shared.forgetSession()
        Credentials("second", "2").let { shared.login(it); user = it }
        assertTrue(late.await() is SignedOutException)
        shared.cart()
        assertEquals(listOf("/auth", "/order/second"), List(2) { path() }); assertEquals(3, server.requestCount)
    }

    /** Після виходу прочитане нікому не потрібне, а результат зміни треба знати: замовлення могло створитися. */
    @Test fun replyAfterSignOut() = runBlocking {
        fun late(body: String) = server.enqueue(MockResponse().setBody(body).setBodyDelay(400, TimeUnit.MILLISECONDS))
        reply("""{"status":1,"result":"s"}"""); api.login(Credentials("user", "1")); path()
        late("""{"status":1,"result":[]}""")
        val read = async(Dispatchers.Default) { runCatching { api.cart() }.exceptionOrNull() }
        path(); api.forgetSession()
        assertTrue(read.await() is SignedOutException)
        reply("""{"status":1,"result":"s"}"""); api.login(Credentials("user", "1")); path()
        late("""{"status":1,"reserveddate":"21.12.2026"}""")
        val change = async(Dispatchers.Default) { api.reserve("77", null) }
        path(); api.forgetSession()
        assertEquals("21.12.2026", change.await())
        // Кошик очищує GET-запит, але це теж зміна.
        reply("""{"status":1,"result":"s"}"""); api.login(Credentials("user", "1")); path()
        late("""{"status":1}""")
        val clear = async(Dispatchers.Default) { runCatching { api.clearCart() }.exceptionOrNull() }
        assertEquals("/clear_cart/s", path()); api.forgetSession()
        assertNull(clear.await())
    }

    /** Скасований запит просто закінчується. Інакше його код пішов би далі й чіпав екран наступного сеансу. */
    @Test fun cancelledRequestStaysCancelled() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":1,"result":"s"}""").setBodyDelay(400, TimeUnit.MILLISECONDS))
        var error: Throwable? = null
        val read = launch(Dispatchers.Default) { try { api.cart() } catch (e: Throwable) { error = e; throw e } }
        assertEquals("/auth", path()); api.forgetSession(); read.cancelAndJoin()
        assertTrue("$error", error is CancellationException)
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
        assertEquals(OrderKind.Shipped, a.kind); assertFalse(a.open); assertFalse(a.closed)
        assertEquals(BigDecimal("38.01"), a.items[0].price); assertEquals("Доставка", a.comments[0].text)
        assertEquals(OrderKind.Draft, b.kind); assertTrue(b.open); assertEquals(BigDecimal("10.5"), b.amount)
        server.takeRequest()
        assertEquals("/orders/s?type=ordered&date_start=01.12.2026&date_finish=20.12.2026&limit=50&offset=0", path())
    }

    private fun order(type: String, status: String, vararg fields: Pair<String, Any>) = Order.parse(JSONObject("""{"orderID":"1","type":"$type","status":"$status",
        "currency":"UAH","quantity":2,"amount":1269,"actual_amount":1242.12,"shipingdate":"24.12.2026 16:25","closed":null,"targetID":"65","addressID":"0",
        "items":[{"productID":"1155","quantity":"2","price":"634.50","actual_price":"621.06","invoice_price":"0.00","delivery_time":"24.12.2026 16:25"}]}""").apply { fields.forEach { (k, v) -> put(k, v) } })

    /** Сума замовлення — amount. actual_amount показує лише, скільки ті самі товари коштували б зараз. */
    @Test fun amountIsNotTheCurrentPrice() {
        val draft = order("Чернетка", "Нове")
        assertEquals(BigDecimal("1269"), draft.amount); assertEquals(BigDecimal("1242.12"), draft.actualAmount)
        assertEquals(BigDecimal("634.50"), draft.items[0].price)
        for ((type, status) in listOf("Рахунок" to "Сформований рахунок", "Рахунок" to "Закрите", "Бронь" to "Закрите", "Відвантаження" to "Виконаний", "Відвантаження" to "Логістика")) {
            val o = order(type, status)
            assertEquals(BigDecimal("1269"), o.amount); assertNull("$type $status", o.actualAmount)
        }
    }

    /** Brain не заповнює closed у закритих замовленнях: про це каже лише стан. */
    @Test fun finishedOrdersOfferNoActions() {
        for ((type, status) in listOf("Рахунок" to "Закрите", "Бронь" to "Закрите", "Бронь" to "Скасоване", "Рахунок" to "Виконаний"))
            for (closed in listOf(JSONObject.NULL, "0")) assertFalse("$type $status", order(type, status, "closed" to closed).open)
        assertTrue(order("Бронь", "Закрите").closed); assertFalse(order("Відвантаження", "Виконаний").open)
        for ((type, status) in listOf("Чернетка" to "Нове", "Бронь" to "Заброньоване", "Рахунок" to "Сформований рахунок")) assertTrue("$type $status", order(type, status).open)
    }

    @Test fun shippingDateIsShownOnlyWhenItMeansSomething() {
        assertEquals("24.12.2026 16:25", order("Відвантаження", "Відвантажене").shippingDate)
        assertEquals("24.12.2026 16:25", order("Чернетка", "Нове").shippingDate)
        for ((type, status) in listOf("Відвантаження" to "Виконаний", "Рахунок" to "Закрите", "Рахунок" to "Сформований рахунок", "Бронь" to "Закрите"))
            assertEquals("$type $status", "", order(type, status).shippingDate)
        assertEquals("", order("Чернетка", "Нове", "shipingdate" to "01.01.1970 00:00").shippingDate)
    }

    /** Поки в товарах є термін, дата замовлення — лише оцінка, навіть якщо його вже передано на відвантаження. */
    @Test fun estimateIsNotCalledShipping() {
        val noTime = JSONArray("""[{"productID":"1155","quantity":"2","price":"634.50","delivery_time":""}]""")
        assertEquals("Готовність", order("Чернетка", "Нове").dateLabel); assertEquals("Готовність", order("Відвантаження", "Логістика").dateLabel)
        assertEquals("Готовність", order("Відвантаження", "Частково відвантажене").dateLabel); assertEquals("Готовність", order("Відвантаження", "Логістика", "items" to JSONArray()).dateLabel)
        assertEquals("Відвантаження", order("Відвантаження", "Відвантажене").dateLabel)
        assertEquals("Відвантаження", order("Відвантаження", "Частково відвантажене", "items" to noTime).dateLabel)
        assertEquals("Готовність", order("Чернетка", "Нове", "items" to noTime).dateLabel)
        // Дату призначив користувач: терміни товарів інші.
        assertEquals("Відвантаження", order("Відвантаження", "Логістика", "shipingdate" to "30.12.2026 16:30").dateLabel)
    }

    @Test fun severalWordsAreSearchedSeparately() = test {
        reply("""{"status":1,"result":"s"}""")
        repeat(2) { reply("""{"status":1,"result":{"list":[],"count":0}}""") }
        api.products("1", "монітор,  \"Samsung\" 27 27", 50, 0, words = true); api.products("1", "NVMe SSD", 50, 50)
        server.takeRequest()
        server.takeRequest().requestUrl!!.run {
            assertEquals("""{"and":["монітор","Samsung","27"]}""", queryParameter("search")); assertEquals("ua", queryParameter("lang"))
        }
        server.takeRequest().requestUrl!!.run { assertEquals("NVMe SSD", queryParameter("search")); assertNull(queryParameter("lang")); assertEquals("50", queryParameter("offset")) }
        assertEquals(listOf("Wi-Fi", "2.5"), searchWords(" «Wi-Fi» / 2.5\" ")); assertEquals(emptyList<String>(), searchWords(" - "))
    }

    @Test fun changedOrderNeedsNewConsent() {
        val seen = order("Чернетка", "Нове")
        assertTrue(seen.same(order("Чернетка", "Нове", "comments" to JSONArray("""[{"text":"новий"}]"""))))
        assertFalse(seen.same(order("Бронь", "Заброньоване"))); assertFalse(seen.same(order("Чернетка", "Закрите")))
        assertFalse(seen.same(order("Чернетка", "Нове", "amount" to 1300))); assertFalse(seen.same(order("Чернетка", "Нове", "actual_amount" to 1300)))
        assertFalse(seen.same(order("Чернетка", "Нове", "targetID" to "4"))); assertFalse(seen.same(order("Чернетка", "Нове", "accounting" to "1"))); assertFalse(seen.same(order("Чернетка", "Нове", "items" to JSONArray())))
    }

    @Test fun numberFromDocumentIsShortened() {
        assertEquals("26000001", orderNumber("40-26000001")); assertEquals("26000001", orderNumber("4026000001"))
        assertEquals("26000001", orderNumber(" 26000001 ")); assertEquals("40260001", orderNumber("40260001")); assertEquals("", orderNumber("№"))
    }

    @Test fun namesComeInOneRequest() = test {
        reply("""{"status":1,"result":"s"}""")
        reply("""{"status":1,"result":{"list":[{"productID":"7","product_code":"U0000007","name":"Кабель"}]}}""")
        val p = api.contents(listOf("7", "8")).single()
        assertEquals("7", p.id); assertEquals("U0000007", p.code); assertEquals("Кабель", p.name)
        server.takeRequest()
        server.takeRequest().run { assertEquals("/products/content/s", path); assertEquals("productIDs=7%2C8", body.readUtf8()) }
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
