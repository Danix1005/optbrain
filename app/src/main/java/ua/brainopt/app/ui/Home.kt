@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.composables.icons.lucide.*
import ua.brainopt.app.*
import java.math.BigDecimal

private val dayMonth = java.time.format.DateTimeFormatter.ofPattern("dd.MM")

/** Головний екран: сальдо й документи з картки клієнта. */
@Composable
fun HomeTab(vm: MainViewModel) {
    val h = vm.home
    // Свіжа картка потрібна після входу на сайт і щоразу, коли повертаються в додаток.
    LifecycleResumeEffect(vm.siteOn) { vm.loadHome(false); onPauseOrDispose { } }
    val card = h.card
    val shown = h.shown
    val foreign = card?.foreign ?: vm.cardForeign(ReportType.ClientCard)
    val open = remember(card) { mutableStateMapOf<Int, Boolean>() }
    val docs = remember(card) { card?.let(::newestFirst).orEmpty() }
    Refreshable(h.loading, card != null, { vm.loadHome(true) }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (card != null && shown != null) {
                // Перші рядки без ключів: інакше список тримався б за сальдо, а повідомлення над ним лишилося б поза екраном.
                // Після входу картка ще вантажиться, а просити ввійти вже не треба.
                if (h.needSite && !vm.siteOn) item { SignInRow("Щоб оновити картку, увійдіть на сайт Brain") { vm.open(Screen.Site(journal = false)) } }
                h.error?.let { item { Text("Не вдалося оновити. $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
                if (card.contracts.isEmpty()) item {
                    Panel(onClick = { vm.openCard() }) { Heading("Картка клієнта"); Muted("За останні 30 днів документів немає.", Modifier.padding(top = 4.dp)) }
                }
                items(card.contracts) { c -> BalanceHero(c, shown, foreign) { vm.openCard() } }
                item { Muted("За 30 днів, станом на ${stamp(h.loadedAt)}" + if (h.fromSite) ", із сайту Brain" else "", Modifier.padding(horizontal = 4.dp)) }
                if (card.contracts.isNotEmpty()) item(key = "totals") { Totals(docs.map { it.doc }, foreign) { vm.openCard(it) } }
                if (docs.isNotEmpty()) {
                    item(key = "docs") {
                        Row(Modifier.padding(start = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Heading("Останні документи", Modifier.weight(1f))
                            TextButton({ vm.openCard() }) { Text("Усі ${docs.size}") }
                        }
                    }
                    items(docs.take(5), key = { "doc${it.index}" }) { d ->
                        DocRow(vm, d.doc, if (card.contracts.size > 1) d.contract else "", foreign, open[d.index] == true) { open[d.index] = open[d.index] != true }
                    }
                }
            } else item(key = "empty") {
                val error = h.error
                when {
                    h.loading -> Loading()
                    h.needSite -> Notice("Тут буде ваша картка клієнта", "Сальдо, накладні, оплати й комісію Brain показує лише на сайті. Увійдіть на сайт у вікні додатка, " +
                        "і картка завантажиться сама. Додаток її лише читає.", "Увійти на сайт", Lucide.Wallet) { vm.open(Screen.Site(journal = false)) }
                    h.unreadable -> Notice("Не вдалося розібрати картку", "Можливо, Brain змінив її вигляд. Звіт можна переглянути повністю.", "Відкрити звіт",
                        Lucide.TriangleAlert) { vm.openCard() }
                    error != null -> Notice("Не вдалося завантажити картку клієнта", error, "Повторити", Lucide.TriangleAlert) { vm.loadHome(true) }
                    else -> Loading()
                }
            }
            item(key = "links") {
                Group {
                    Column {
                        LinkRow(Lucide.BadgePercent, "Комісійна картка", "Картка клієнта з розділу «Комісія»") { vm.open(Screen.Report(ReportType.ComCard)) }
                        Hairline(Modifier.padding(start = 66.dp))
                        LinkRow(Lucide.Hourglass, "Комісійні продажі (у роботі)") { vm.open(Screen.Report(ReportType.ComProcessing)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SignInRow(text: String, onClick: () -> Unit) = Group(onClick = onClick) {
    Row(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        IconTile(Lucide.LogIn, MaterialTheme.colorScheme.tertiary, 36.dp); Text(text, Modifier.weight(1f)); Chevron()
    }
}

/** Сальдо договору великим числом і його зміна за період. */
@Composable
fun BalanceHero(c: CardContract, period: Period, foreign: Boolean, onClick: (() -> Unit)? = null) {
    val debt = c.balance.signum() < 0
    val accent = if (debt) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val shape = MaterialTheme.shapes.extraLarge
    Column(Modifier.fillMaxWidth().clip(shape).background(heroBrush(debt)).border(1.dp, accent.copy(alpha = 0.22f), shape)
        .then(if (onClick != null) Modifier.clickable(onClickLabel = "Відкрити картку клієнта", onClick = onClick) else Modifier).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(Lucide.Wallet, Color.White, 40.dp)
            Column(Modifier.weight(1f)) {
                Text("Сальдо", fontWeight = FontWeight.SemiBold)
                if (c.name.isNotBlank()) Text("Договір ${c.name}", color = Color.White.copy(alpha = 0.65f), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onClick != null) Icon(Lucide.ArrowUpRight, null, Modifier.size(22.dp), tint = Color.White.copy(alpha = 0.7f))
        }
        FitText(bigMoney(sum(c.balance, foreign)), 44.sp, Modifier.padding(top = 14.dp))
        Row(Modifier.padding(top = 8.dp).clip(CircleShape).background(accent.copy(alpha = 0.16f)).padding(10.dp, 5.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(when (c.balance.signum()) { -1 -> Lucide.CircleAlert; else -> Lucide.CircleCheck }, null, Modifier.size(16.dp), tint = accent)
            Text(when (c.balance.signum()) { 1 -> "Переплата на вашу користь"; -1 -> "Ваш борг перед Brain"; else -> "Розрахунки закрито" },
                style = MaterialTheme.typography.labelMedium)
        }
        if (c.docs.isNotEmpty() && period.days > 1) {
            val points = remember(c, period) { c.daily(period.from, period.to) }
            Trend(points, accent, Modifier.fillMaxWidth().height(64.dp).padding(top = 14.dp).semantics {
                contentDescription = "Зміна сальдо: від ${sum(c.opening, foreign)} до ${sum(c.balance, foreign)}"
            })
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween) {
                listOf(period.from, period.to).forEach {
                    Text(it.format(dayMonth), color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

/** Текст в один рядок, що зменшується, коли не вміщається. */
@Composable
fun FitText(text: androidx.compose.ui.text.AnnotatedString, max: TextUnit, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) =
    BasicText(text, modifier, TextStyle(color, max, FontWeight.SemiBold, letterSpacing = (-0.02).em), maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(12.sp, max, 1.sp))

/** Сальдо на кінець кожного дня. Пунктир — нуль, якщо сальдо його перетинало. */
@Composable
private fun Trend(points: List<BigDecimal>, color: Color, modifier: Modifier) = Canvas(modifier) {
    val v = points.map { it.toFloat() }
    val low = v.min(); val high = v.max()
    val inset = 5.dp.toPx() // щоб крапка на кінці не обрізалася
    val w = size.width - inset * 2; val h = size.height - inset * 2
    fun y(value: Float) = inset + if (high == low) h / 2 else h * (high - value) / (high - low)
    fun at(i: Int) = Offset(inset + w * i / (v.size - 1), y(v[i]))
    if (low < 0 && high > 0) drawLine(Color.White.copy(alpha = 0.25f), Offset(inset, y(0f)), Offset(inset + w, y(0f)), 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
    val line = Path().apply { v.indices.forEach { i -> at(i).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
    val area = Path().apply { addPath(line); lineTo(inset + w, size.height); lineTo(inset, size.height); close() }
    drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)))
    drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawCircle(color, 4.dp.toPx(), at(v.lastIndex))
}

/** Підсумки за видами документів. Дотик відкриває картку з потрібним фільтром. */
@Composable
fun Totals(docs: List<CardDoc>, foreign: Boolean, onOpen: (CardFilter) -> Unit) {
    val shown = CardFilter.entries.filter { f -> f != CardFilter.All && (f != CardFilter.Other || docs.any { it.kind in f.kinds }) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        shown.chunked(2).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) {
                pair.forEach { f ->
                    val list = docs.filter { it.kind in f.kinds }
                    val amount = bigMoney(signed(list.fold(BigDecimal.ZERO) { a, d -> a + d.amount }, foreign))
                    val hryvnia = if (f == CardFilter.Commission) uah(list) else ""
                    Panel(Modifier.weight(1f).fillMaxHeight(), { onOpen(f) }) {
                        // Непарна плитка займає весь рядок, тому сума в ній праворуч, а не під назвою.
                        val wide = pair.size == 1
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconTile(f.icon, f.tint, if (wide) 40.dp else 36.dp)
                            if (wide) {
                                Column(Modifier.weight(1f)) { Text(f.title, fontWeight = FontWeight.SemiBold); Muted(documents(list.size)) }
                                Column(horizontalAlignment = Alignment.End) { FitText(amount, 20.sp); if (hryvnia.isNotEmpty()) Muted(hryvnia) }
                            } else Muted("${list.size}", Modifier.weight(1f).wrapContentWidth(Alignment.End))
                        }
                        if (!wide) {
                            Muted(f.title, Modifier.padding(top = 12.dp, bottom = 2.dp))
                            FitText(amount, 20.sp)
                            if (hryvnia.isNotEmpty()) Muted(hryvnia, Modifier.padding(top = 2.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun documents(n: Int) = "$n " + when {
    n % 100 in 11..14 -> "документів"
    n % 10 == 1 -> "документ"
    n % 10 in 2..4 -> "документи"
    else -> "документів"
}

val CardFilter.icon: ImageVector get() = when (this) {
    CardFilter.All -> Lucide.Files
    CardFilter.Sales -> Lucide.Truck
    CardFilter.Payments -> Lucide.Banknote
    CardFilter.Commission -> Lucide.Percent
    CardFilter.Other -> Lucide.FileText
}

val CardFilter.tint: Color @Composable get() = when (this) {
    CardFilter.All, CardFilter.Payments -> MaterialTheme.colorScheme.primary
    CardFilter.Sales -> SHIPPING
    CardFilter.Commission -> MaterialTheme.colorScheme.tertiary
    CardFilter.Other -> MaterialTheme.colorScheme.secondary
}
