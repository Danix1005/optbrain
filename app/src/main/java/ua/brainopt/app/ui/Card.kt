@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ua.brainopt.app.*
import java.math.BigDecimal

private enum class CardFilter(val title: String, val kinds: Set<CardKind>) {
    All("Усі", CardKind.entries.toSet()),
    Sales("Накладні", setOf(CardKind.Sale)),
    Payments("Оплати", setOf(CardKind.Payment)),
    Commission("Комісія", setOf(CardKind.Commission, CardKind.Services)),
    Other("Інше", setOf(CardKind.Other)),
}

/** Картка клієнта: сальдо й підсумки за період, нижче документи від найновішого. */
@Composable
fun CustomerCardView(vm: MainViewModel, type: ReportType, card: CustomerCard, modifier: Modifier = Modifier) {
    var filter by rememberSaveable { mutableStateOf(CardFilter.All) }
    val open = remember(card) { mutableStateMapOf<Int, Boolean>() }
    val many = card.contracts.size > 1
    LaunchedEffect(card) { card.foreign?.let { vm.knowCardCurrency(type, it) } }
    val foreign = card.foreign ?: vm.cardForeign(type)
    // За датою, щоб документи кількох договорів ішли разом; у межах дня — як у звіті.
    val all = remember(card) {
        card.contracts.flatMap { c -> c.docs.map { c.name to it } }.withIndex().sortedWith(compareBy({ it.value.second.date }, { it.index }))
    }
    val counts = remember(card) { CardFilter.entries.associateWith { f -> all.count { it.value.second.kind in f.kinds } } }
    val shown = all.filter { it.value.second.kind in filter.kinds }.asReversed()
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (card.contracts.isEmpty()) item { Notice("За цей період документів немає") }
        card.contracts.forEachIndexed { i, c -> item(key = "sum$i") { Summary(c, foreign) } }
        if (all.isNotEmpty()) item(key = "filters") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CardFilter.entries.filter { it == CardFilter.All || counts[it]!! > 0 }.forEach { f ->
                    FilterChip(filter == f, { filter = f }, { Text("${f.title} ${counts[f]}") })
                }
            }
        }
        items(shown, key = { it.index }) { (i, pair) ->
            val (contract, d) = pair
            DocRow(vm, d, if (many) contract else "", foreign, open[i] == true) { open[i] = open[i] != true }
        }
    }
}

@Composable
private fun Summary(c: CardContract, foreign: Boolean) = Panel {
    if (c.name.isNotBlank()) Muted("Договір: ${c.name}")
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Сальдо", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(sum(c.balance, foreign), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            color = if (c.balance.signum() < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    }
    Muted(when (c.balance.signum()) { 1 -> "Переплата на вашу користь"; -1 -> "Ваш борг перед Brain"; else -> "Розрахунки закрито" },
        Modifier.fillMaxWidth().padding(bottom = 6.dp))
    HorizontalDivider(Modifier.padding(bottom = 4.dp))
    Fact("На початок періоду", sum(c.opening, foreign))
    fun total(kind: CardKind) = c.of(kind).fold(BigDecimal.ZERO) { a, d -> a + d.amount }
    fun count(kind: CardKind) = c.of(kind).size
    val sales = c.of(CardKind.Sale)
    if (sales.isNotEmpty()) Fact("Накладні (${sales.size})", signed(total(CardKind.Sale), foreign))
    val payments = c.of(CardKind.Payment)
    if (payments.isNotEmpty()) {
        Fact("Оплати (${payments.size})", signed(payments.fold(BigDecimal.ZERO) { a, d -> a + d.income }, foreign))
        val held = payments.fold(BigDecimal.ZERO) { a, d -> a + d.expense }
        if (held.signum() != 0) Fact("Утримано з оплат", signed(held.negate(), foreign))
    }
    if (count(CardKind.Commission) > 0) Fact("Комісія зарахована (${count(CardKind.Commission)})",
        signed(total(CardKind.Commission), foreign) + uah(c.of(CardKind.Commission)))
    if (count(CardKind.Services) > 0) Fact("Фін. послуги (${count(CardKind.Services)})",
        signed(total(CardKind.Services), foreign) + uah(c.of(CardKind.Services)))
    if (count(CardKind.Other) > 0) Fact("Інше (${count(CardKind.Other)})", signed(total(CardKind.Other), foreign))
}

@Composable
private fun DocRow(vm: MainViewModel, d: CardDoc, contract: String, foreign: Boolean, expanded: Boolean, onToggle: () -> Unit) = Panel(onClick = onToggle) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(headline(d), fontWeight = FontWeight.SemiBold, maxLines = 2)
            Muted(subline(d), maxLines = if (expanded) Int.MAX_VALUE else 2)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(signed(d.amount, foreign), fontWeight = FontWeight.SemiBold,
                color = if (d.amount.signum() > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Muted("сальдо ${sum(d.balance, foreign)}")
        }
    }
    if (contract.isNotBlank()) Row(Modifier.padding(top = 6.dp)) { Tag(contract) }
    if (!expanded) return@Panel
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    d.lines.forEach { l ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(l.name, style = MaterialTheme.typography.bodyMedium)
                if (l.code.isNotBlank()) Muted(l.code)
            }
            Text("${l.quantity.stripTrailingZeros().toPlainString()} × ${sum(l.price, foreign)}", style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End)
        }
    }
    Fact("Документ", d.number)
    if (d.kind != CardKind.Sale && d.kind != CardKind.Payment) Fact("Підстава", listOf(d.title, d.note).filter { it.isNotBlank() }.joinToString(". "))
    if (d.shipped.isNotBlank()) Fact("Відвантажено", d.shipped)
    if (d.payer.isNotBlank()) Fact("Платник", d.payer)
    if (d.kind == CardKind.Payment && d.expense.signum() != 0) {
        Fact("Надійшло", sum(d.income, foreign)); Fact("Утримано", sum(d.expense, foreign))
    }
    if (d.order.isNotBlank()) TextButton({ vm.openCardOrder(d.order, d.orderDate) }, Modifier.fillMaxWidth()) {
        Text(listOf(if (d.kind == CardKind.Payment) "Рахунок ${d.order}" else "Замовлення ${d.order}", d.orderDate.takeIf { it.isNotBlank() }?.let { "від $it" })
            .filterNotNull().joinToString(" "), Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
    }
}

private fun headline(d: CardDoc) = when (d.kind) {
    CardKind.Sale -> "Накладна ${d.number}"
    CardKind.Payment -> "Оплата"
    CardKind.Commission -> "Зарахована комісія"
    CardKind.Services -> "Фінансові послуги"
    CardKind.Other -> d.title
}

private fun subline(d: CardDoc): String {
    val date = d.date.format(apiDate)
    val uah = d.uah?.let { "${sum(it, false, "UAH")} за курсом ${d.rate}" }
    // «Зарахована комісія по замовленнях до 19.09.2026» → «по замовленнях до 19.09.2026».
    val note = d.note.indexOf(" по ").takeIf { it >= 0 && d.kind != CardKind.Other }?.let { d.note.substring(it + 1) } ?: d.note
    val parts = when (d.kind) {
        CardKind.Sale -> listOf(date, d.warehouse, "${d.lines.size} поз.".takeIf { d.lines.isNotEmpty() })
        CardKind.Payment -> listOf(date, uah, d.payer)
        else -> listOf(date, note, uah)
    }
    return parts.filterNot { it.isNullOrBlank() }.joinToString(" · ")
}

/** Мінус — типографський, як і в сумах зі знаком, щоб стовпець читався однаково. */
private fun sum(v: BigDecimal, foreign: Boolean, currency: String = if (foreign) "USD" else ""): String =
    if (v.signum() < 0) "−" + sum(v.negate(), foreign, currency) else money(v, currency).trim()

private fun signed(v: BigDecimal, foreign: Boolean, currency: String = if (foreign) "USD" else "") =
    (if (v.signum() > 0) "+" else "") + sum(v, foreign, currency)

/** Сума тих самих документів у гривнях, якщо Brain її вказав. */
private fun uah(docs: List<CardDoc>): String {
    if (docs.none { it.uah != null }) return ""
    return "\n" + signed(docs.fold(BigDecimal.ZERO) { a, d -> a + (d.uah ?: BigDecimal.ZERO) }, false, "UAH")
}
