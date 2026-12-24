package ua.brainopt.app

import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

val shipTime: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

/**
 * Що зробити з кошика: ті самі дії, що й кнопки «Зберегти», «Бронювати» та «Відвантажити» в «Поточному замовленні» на сайті.
 * API вміє лише створити чернетку, а бронює й відвантажує окремим запитом. Тому відмова на другому кроці лишає чернетку.
 */
sealed class Finish(private val done: String, private val action: String) {
    data object Draft : Finish("", "")
    data class Reserve(val date: LocalDate) : Finish("заброньовано", "бронювання")
    /** at: null, якщо час визначає Brain. */
    data class Ship(val at: LocalDateTime?, val accounting: Boolean) : Finish("відвантажено", "відвантаження")

    /** Чому цього вже не можна зробити. Перевіряємо до створення замовлення, інакше даремно лишилася б чернетка. */
    fun expired(now: LocalDateTime): String? = when {
        this is Reserve && date < now.toLocalDate() -> "Дата броні вже минула. Виберіть іншу."
        this is Ship && at != null && at <= now -> "Час відвантаження вже минув. Виберіть інший."
        else -> null
    }

    /** Чернетку створено, попереду другий крок. */
    fun started(id: String) = "Створено чернетку $id. Звіряємо її з кошиком, далі $action. Не закривайте додаток."

    /** Доповнення до повідомлення, коли до другого кроку не дійшло. */
    val held get() = if (this == Draft) "" else " Воно лишилося чернеткою, його не $done."

    /** Відповідь на створення замовлення загубилася, тож другого кроку не було. */
    val lost get() = "Brain не підтвердив, чи створив замовлення." + (if (this == Draft) "" else " Якщо створив, це чернетка: її точно не $done.") +
        " Перевірте список замовлень: якщо воно там є, не створюйте його вдруге."

    /** Показуємо під час наступного запуску, якщо додаток закрили посеред роботи. */
    fun interrupted(id: String) = "Замовлення $id створено, але додаток закрився раніше, ніж дізнався, чи його $done. Перевірте стан замовлення."

    fun failed(id: String, e: Throwable): String = when {
        !e.surelyNotDone() -> "Замовлення $id створено, але Brain не підтвердив $action. Перевірте його стан, перш ніж повторювати."
        e is ApiException && e.code == 34 -> "Замовлення $id збережено чернеткою, його не $done: Brain не дає вашому логіну робити це через API. Завершіть на сайті."
        else -> "Замовлення $id збережено чернеткою, його не $done. ${e.userText()}"
    }
}

/**
 * Заповнене під час оформлення: лишається, поки замовлення не створено, навіть якщо вийти в кошик чи на сайт або Android закриє додаток.
 * Через добу забуваємо, щоб давній коментар не потрапив в інше замовлення.
 * Дії «Бронь» і «Відвантаження» тут немає навмисно: щоразу починаємо з чернетки.
 */
data class CheckoutForm(
    val currency: String = "UAH", val target: String? = null, val address: String? = null, val contact: String? = null, val comment: String = "",
) {
    fun write(now: Long): String = JSONObject().put("at", now).put("currency", currency).put("target", target).put("address", address)
        .put("contact", contact).put("comment", comment).toString()

    companion object {
        private const val KEEP = 86_400_000L

        fun read(text: String?, now: Long): CheckoutForm? = try {
            JSONObject(text ?: "{}").takeIf { now - it.optLong("at") in 0 until KEEP }?.run {
                CheckoutForm(str("currency").ifEmpty { "UAH" }, str("target").ifEmpty { null }, str("address").ifEmpty { null }, str("contact").ifEmpty { null }, str("comment"))
            }
        } catch (e: JSONException) { null }
    }
}
