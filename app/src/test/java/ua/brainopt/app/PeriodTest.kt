package ua.brainopt.app

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PeriodTest {
    private val day = LocalDate.of(2026, 12, 23)

    /** Додаток, який не закривали з учора, просив би в Brain замовлення лише по вчорашній день. */
    @Test fun lastDaysMoveWithCalendar() {
        val p = Period.last(30, day)
        assertEquals(Period(LocalDate.of(2026, 11, 24), day), p)
        assertEquals(p, p.current(day))
        val next = p.current(day.plusDays(1))
        assertEquals(Period(LocalDate.of(2026, 11, 25), day.plusDays(1)), next)
        assertEquals(day.plusDays(5), next.current(day.plusDays(5)).to)
    }

    @Test fun pickedDatesStay() {
        val p = Period(day.minusDays(29), day)
        assertEquals(p, p.current(day.plusDays(1)))
    }

    /** Дати ті самі, але «30 днів» після них має знову рухатися з календарем, а дати з календаря після «30 днів» — ні. */
    @Test fun lastChoiceWinsForSameDates() {
        val s = OrdersState(null)
        val p = s.period
        s.period = Period(p.from, p.to)
        assertFalse(s.period.rolling)
        s.period = Period.last(30, p.to)
        assertTrue(s.period.rolling)
    }

    /** Збережений звіт шукаємо за датами, хоч би як їх вибрали. */
    @Test fun sameDatesAreSamePeriod() = assertEquals(Period.last(7, day), Period(day.minusDays(6), day))
}
