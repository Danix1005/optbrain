package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.net.ConnectException

class CartTest {
    private fun row(id: String, n: Int) = CartItem(id, "U$id", "", n, BigDecimal.ONE, BigDecimal.ONE, "")

    @Test fun ownItemsSurviveRestart() {
        val own = listOf(OwnItem("1", 2, "для \"офісу\""), OwnItem("2", 1, ask = true), OwnItem("3", 1, back = true))
        assertEquals(own, OwnCart.read(OwnCart.write(own)))
        assertEquals(emptyList<OwnItem>(), OwnCart.read(null)); assertEquals(emptyList<OwnItem>(), OwnCart.read("{"))
    }

    @Test fun wipedItemsStayOursAndSiteItemsDoNot() {
        val own = listOf(OwnItem("1", 2), OwnItem("2", 1))
        // Сайт записав порожній список: обидва товари зникли, але лишаються нашими.
        assertEquals(own, OwnCart.matched(own, emptyList())); assertEquals(own, OwnCart.missing(own, emptyList()))
        // Товар 1 тепер у кошику з іншою кількістю, тобто з кошика сайту. Товар 3 ми не додавали.
        val cart = listOf(row("1", 5), row("2", 1), row("3", 1))
        assertEquals(listOf(OwnItem("2", 1)), OwnCart.matched(own, cart)); assertEquals(emptyList<OwnItem>(), OwnCart.missing(own, cart))
        // А щойно записане лишається нашим, навіть коли Brain поправив кількість.
        assertEquals(listOf(OwnItem("1", 5), OwnItem("2", 1)), OwnCart.matched(own, cart, setOf("1")))
    }

    @Test fun permissionIsNeededUntilAppWritesItemAgain() {
        // Відповідь на замовлення загубилася. Товар ще в кошику, але Brain може забрати його в замовлення будь-якої миті.
        val own = listOf(OwnItem("1", 2, ask = true), OwnItem("2", 1, ask = true))
        assertEquals(own, OwnCart.matched(own, listOf(row("1", 2))))
        // Відповідь на зміну кількості загубилася: товар наш, хоч яку кількість записав Brain.
        assertEquals(listOf(OwnItem("1", 5, ask = true), own[1]), OwnCart.matched(own, listOf(row("1", 5))))
        assertEquals(listOf(OwnItem("1", 5), own[1]), OwnCart.matched(own, listOf(row("1", 5)), setOf("1")))
    }

    @Test fun returnedItemStaysMarkedUntilUserConfirms() {
        val own = listOf(OwnItem("1", 2, back = true))
        assertEquals(own, OwnCart.matched(own, listOf(row("1", 2)))); assertEquals(own, OwnCart.matched(own, emptyList()))
        assertEquals(listOf(OwnItem("1", 3, back = true)), OwnCart.matched(own, listOf(row("1", 3)), setOf("1")))
    }

    @Test fun removedItemIsForgottenOnlyWhenItIsGone() {
        // Користувач прибрав товар 1, а відповідь загубилася. Додаток могли закрити раніше, ніж він перечитає кошик.
        val own = listOf(OwnItem("1", 2, ask = true, back = true, drop = true), OwnItem("2", 1, ask = true))
        assertEquals(own, OwnCart.read(OwnCart.write(own)))
        assertEquals(listOf(own[1]), OwnCart.matched(own, emptyList()))
        // Товар досі в кошику: застереження, що його повернув додаток, лишається.
        assertEquals(listOf(OwnItem("1", 2, ask = true, back = true), own[1]), OwnCart.matched(own, listOf(row("1", 2))))
    }

    @Test fun orderedItemsAreRememberedForTwoWeeks() {
        val now = 1_800_000_000_000; val day = 86_400_000L
        val saved = Ordered.write(mapOf("1" to now - day, "2" to now - 15 * day))
        assertEquals(mapOf("1" to now - day), Ordered.read(saved, now))
        assertEquals(emptyMap<String, Long>(), Ordered.read(null, now)); assertEquals(emptyMap<String, Long>(), Ordered.read("[", now))
    }

    @Test fun orderIsComparedWithConfirmedCart() {
        fun item(id: String, n: Int, code: String = "") = OrderItem(id, n, BigDecimal.ONE, 0, "", code = code)
        val sent = listOf(row("1", 2), row("2", 1))
        // Порядок, поділ на рядки й товар, відомий лише за кодом, різницею не вважаємо.
        assertFalse(Ordered.differs(sent, listOf(item("2", 1), item("1", 1), item("1", 1))))
        assertFalse(Ordered.differs(sent, listOf(item("", 2, "U1"), item("", 1, "U2"))))
        // Сайт встиг записати свій список: товару 1 немає, а товар 3 користувач не бачив.
        val made = listOf(item("2", 1), item("3", 2))
        assertTrue(Ordered.differs(sent, made)); assertEquals(listOf("1"), Ordered.left(sent, made).map { it.productId })
        assertTrue(Ordered.differs(sent, listOf(item("1", 2), item("2", 5)))); assertTrue(Ordered.differs(sent, listOf(item("1", 2), item("2", 1), item("3", 1))))
    }

    /** Відвантаження не скасувати, тож замовляємо лише за тими цінами, які користувач бачив. */
    @Test fun changedPriceNeedsNewConsent() {
        val cart = listOf(row("1", 2), row("2", 1))
        fun usd(price: String) = cart.map { it.copy(price = BigDecimal(price)) }
        assertTrue(OwnCart.same(cart, usd("1.00").reversed(), "USD"))
        assertFalse(OwnCart.same(cart, usd("1.01"), "USD"))
        assertTrue(OwnCart.same(cart, usd("1.01"), "UAH"))
        assertFalse(OwnCart.same(cart, cart.take(1), "UAH")); assertFalse(OwnCart.same(cart, listOf(row("1", 3), row("2", 1)), "UAH"))
    }

    @Test fun lostAnswerMayMeanCreatedOrder() {
        assertTrue(ApiException(46, "").surelyNotDone()); assertTrue(ConnectException().surelyNotDone())
        // Обрив, незрозуміла відповідь і збій сервера: замовлення могло створитися.
        for (e in listOf(UnknownOutcomeException(), ApiException(-1, ""), ApiException(0, ""), ApiException(45, ""), IOException()))
            assertFalse("$e", e.surelyNotDone())
    }
}
