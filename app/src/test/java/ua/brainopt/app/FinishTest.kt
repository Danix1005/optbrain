package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.net.ConnectException
import java.time.LocalDate
import java.time.LocalDateTime

class FinishTest {
    private val reserve = Finish.Reserve(LocalDate.of(2026, 12, 23))
    private val ship = Finish.Ship(null, false)

    @Test fun draftAddsNothingToMessage() = assertEquals("", Finish.Draft.held)

    @Test fun refusalSaysThatDraftIsLeft() {
        for (e in listOf(ApiException(48, "відмова"), ConnectException())) {
            val text = ship.failed("77", e)
            assertTrue(text, "77 збережено чернеткою, його не відвантажено" in text)
            assertTrue(text, e.userText() in text)
        }
        assertTrue("на сайті" in reserve.failed("77", ApiException(34, "")))
    }

    /** Замовлення створюється до броні чи відвантаження, тож минулий час треба помітити раніше. */
    @Test fun pastTimeIsRefusedBeforeOrdering() {
        val now = LocalDateTime.of(2026, 12, 23, 12, 0)
        assertNull(reserve.expired(now))
        assertNotNull(reserve.expired(now.plusDays(1)))
        assertNull(ship.expired(now))
        assertNull(Finish.Ship(now.plusMinutes(1), true).expired(now))
        assertNotNull(Finish.Ship(now, true).expired(now))
        assertNull(Finish.Draft.expired(now))
        assertEquals("23.12.2026 12:00", now.format(shipTime))
    }

    @Test fun lostDraftIsNotCalledUnfinished() {
        assertFalse(Finish.Draft.lost, "точно не" in Finish.Draft.lost); assertTrue(ship.lost, "точно не відвантажено" in ship.lost)
    }

    /** Коли відповіді немає або Brain зламався посередині, не можна казати, що замовлення лишилося чернеткою. */
    @Test fun lostAnswerAsksToCheck() {
        for (e in listOf(UnknownOutcomeException(), ApiException(45, ""), ApiException(-1, ""))) {
            val text = ship.failed("77", e)
            assertFalse(text, "чернеткою" in text)
            assertTrue(text, "не підтвердив відвантаження" in text && "перш ніж повторювати" in text)
        }
    }
}
