package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test

class CheckoutFormTest {
    private val now = 1_800_000_000_000L
    private val form = CheckoutForm("USD", "12", null, "7", "Подзвоніть \"зранку\"\nдякую")

    @Test fun survivesRestart() {
        assertEquals(form, CheckoutForm.read(form.write(now), now)); assertEquals(CheckoutForm(), CheckoutForm.read(CheckoutForm().write(now), now + 1))
    }

    /** Давній коментар не має потрапити в інше замовлення. */
    @Test fun isForgottenAfterADay() {
        val day = 24 * 3_600_000L
        assertEquals(form, CheckoutForm.read(form.write(now), now + day - 1)); assertNull(CheckoutForm.read(form.write(now), now + day))
        // Годинник телефону перевели назад.
        assertNull(CheckoutForm.read(form.write(now), now - 1))
    }

    @Test fun damagedRecordIsIgnored() = listOf(null, "", "{", "[]", "{}", """{"currency":"USD"}""").forEach { assertNull(it, CheckoutForm.read(it, now)) }
}
