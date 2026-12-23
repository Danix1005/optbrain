@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import ua.brainopt.app.*
import java.math.BigDecimal

/** index: місце документа у звіті, воно не змінюється від фільтра. */
class CardRow(val index: Int, val contract: String, val doc: CardDoc)

/** За датою, щоб документи кількох договорів ішли разом; у межах дня як у звіті. Найновіші перші. */
fun newestFirst(card: CustomerCard): List<CardRow> = card.contracts.flatMap { c -> c.docs.map { c.name to it } }
    .mapIndexed { i, (contract, d) -> CardRow(i, contract, d) }.sortedWith(compareBy({ it.doc.date }, { it.index })).asReversed()

/** Вибір на екрані картки. Живе довше за саму картку: під час оновлення звіту її на екрані немає. */
class CardChoice(filter: CardFilter) {
    var filter by mutableStateOf(filter)
    /** З головного екрана відкрили накладні чи оплати: показуємо одразу їх, а не сальдо, яке там щойно бачили. */
    var jump = filter != CardFilter.All
    companion object {
        val Saver = listSaver<CardChoice, Any>({ listOf(it.filter.name, it.jump) }, { (f, j) -> CardChoice(CardFilter.valueOf(f as String)).apply { jump = j as Boolean } })
    }
}

/** Картка клієнта: сальдо й підсумки за період, нижче документи від найновішого. */
@Composable
fun CustomerCardView(vm: MainViewModel, type: ReportType, card: CustomerCard, period: Period, choice: CardChoice, modifier: Modifier = Modifier) {
    var filter by choice::filter
    val open = remember(card) { mutableStateMapOf<Int, Boolean>() }
    val many = card.contracts.size > 1
    LaunchedEffect(card) { card.foreign?.let { vm.knowCardCurrency(type, it) } }
    val foreign = card.foreign ?: vm.cardForeign(type)
    val all = remember(card) { newestFirst(card) }
    val counts = remember(card) { CardFilter.entries.associateWith { f -> all.count { it.doc.kind in f.kinds } } }
    val shown = all.filter { it.doc.kind in filter.kinds }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { if (choice.jump && all.isNotEmpty()) { choice.jump = false; list.scrollToItem(card.contracts.size) } }
    LazyColumn(modifier, list, PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (card.contracts.isEmpty()) item { Notice("За цей період документів немає", icon = Lucide.Inbox) }
        card.contracts.forEachIndexed { i, c ->
            item(key = "sum$i") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { BalanceHero(c, period, foreign); if (c.docs.isNotEmpty()) Summary(c, foreign) }
            }
        }
        if (all.isNotEmpty()) item(key = "filters") {
            val filters = CardFilter.entries.filter { it == CardFilter.All || it == filter || counts[it]!! > 0 }
            // З головного екрана приходять із готовим фільтром, а його кнопка могла б лишитися за краєм.
            LazyRow(state = rememberLazyListState(filters.indexOf(filter)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters, key = { it.name }) { f -> Choice(filter == f, "${f.title} ${counts[f]}", f.icon) { filter = f } }
            }
        }
        if (all.isNotEmpty() && shown.isEmpty()) item(key = "nothing") { Notice("Таких документів за цей період немає", icon = Lucide.Inbox) }
        items(shown, key = { it.index }) { r ->
            DocRow(vm, r.doc, if (many) r.contract else "", foreign, open[r.index] == true) { open[r.index] = open[r.index] != true }
        }
    }
}

@Composable
private fun Summary(c: CardContract, foreign: Boolean) = Panel {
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
    fun both(kind: CardKind) = listOf(signed(total(kind), foreign), uah(c.of(kind))).filter { it.isNotEmpty() }.joinToString("\n")
    if (count(CardKind.Commission) > 0) Fact("Комісія зарахована (${count(CardKind.Commission)})", both(CardKind.Commission))
    if (count(CardKind.Services) > 0) Fact("Фін. послуги (${count(CardKind.Services)})", both(CardKind.Services))
    if (count(CardKind.Other) > 0) Fact("Інше (${count(CardKind.Other)})", signed(total(CardKind.Other), foreign))
}

@Composable
fun DocRow(vm: MainViewModel, d: CardDoc, contract: String, foreign: Boolean, expanded: Boolean, onToggle: () -> Unit) = Panel(onClick = onToggle) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val filter = CardFilter.entries.first { it != CardFilter.All && d.kind in it.kinds }
        IconTile(if (d.kind == CardKind.Services) Lucide.HandCoins else filter.icon, filter.tint, 36.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(headline(d), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(signed(d.amount, foreign), fontWeight = FontWeight.SemiBold,
                    color = if (d.amount.signum() > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Muted(d.date.format(apiDate), Modifier.padding(end = 12.dp)); Muted("сальдо ${sum(d.balance, foreign)}")
            }
            subline(d).takeIf { it.isNotEmpty() }?.let { Muted(it, maxLines = if (expanded) Int.MAX_VALUE else 1) }
        }
    }
    if (contract.isNotBlank()) Row(Modifier.padding(top = 6.dp)) { Tag(contract) }
    if (!expanded) return@Panel
    Hairline(Modifier.padding(vertical = 10.dp))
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
        Chevron()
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
    val uah = d.uah?.let { "${sum(it, false, "UAH")} за курсом ${d.rate}" }
    // «Зарахована комісія по замовленнях до 19.09.2026» → «по замовленнях до 19.09.2026».
    val note = d.note.indexOf(" по ").takeIf { it >= 0 && d.kind != CardKind.Other }?.let { d.note.substring(it + 1) } ?: d.note
    val parts = when (d.kind) {
        CardKind.Sale -> listOf(d.warehouse, "${d.lines.size} поз.".takeIf { d.lines.isNotEmpty() })
        CardKind.Payment -> listOf(uah, d.payer)
        else -> listOf(note, uah)
    }
    return parts.filterNot { it.isNullOrBlank() }.joinToString(" · ")
}

/** Мінус — типографський, як і в сумах зі знаком, щоб стовпець читався однаково. */
fun sum(v: BigDecimal, foreign: Boolean, currency: String = if (foreign) "USD" else ""): String =
    if (v.signum() < 0) "−" + sum(v.negate(), foreign, currency) else money(v, currency).trim()

fun signed(v: BigDecimal, foreign: Boolean, currency: String = if (foreign) "USD" else "") =
    (if (v.signum() > 0) "+" else "") + sum(v, foreign, currency)

/** Сума тих самих документів у гривнях, якщо Brain її вказав. */
fun uah(docs: List<CardDoc>): String {
    if (docs.none { it.uah != null }) return ""
    return signed(docs.fold(BigDecimal.ZERO) { a, d -> a + (d.uah ?: BigDecimal.ZERO) }, false, "UAH")
}
