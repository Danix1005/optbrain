@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.composables.icons.lucide.*
import kotlinx.coroutines.launch
import ua.brainopt.app.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun OrdersTab(vm: MainViewModel, s: OrdersState, shipping: Boolean) {
    // Доступ до списку можуть відкрити й тоді, коли ця вкладка вже на екрані.
    LifecycleResumeEffect(s, vm.ordersDenied, vm.siteOn) { vm.renewOrders(s); onPauseOrDispose { } }
    if (vm.ordersDenied && !vm.siteOn) { ReportOrdersTab(vm, s, shipping); return }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Список попереднього фільтра прибираємо одразу: інакше без зв'язку він лишався б під новим.
    val reload = { scope.launch { list.scrollToItem(0) }; s.feed.reset(); vm.loadOrders(s, true) }
    // Brain віддає в «Броні» й закриті замовлення, а відвантажити їх уже не можна.
    val waiting = shipping && s.kind == OrderKind.Reserved
    val shown = if (waiting) s.feed.items.filterNot { it.closed } else s.feed.items
    val hidden = s.feed.items.size - shown.size
    Column(Modifier.fillMaxSize()) {
        if (!shipping) SearchField(s.query, "Номер замовлення", { s.query = it.filter(Char::isDigit) },
            reload, { s.query = ""; reload() }, KeyboardType.Number)
        val kinds: List<Pair<OrderKind?, String>> =
            if (shipping) listOf(OrderKind.Reserved to "До відвантаження", OrderKind.Shipped to "Відвантажені", OrderKind.Prepaid to "По передоплаті")
            else listOf<Pair<OrderKind?, String>>(null to "Усі") + OrderKind.entries.map { it to it.title }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            kinds.forEach { (k, title) ->
                Choice(s.kind == k, title) { s.kind = k; reload() }
            }
        }
        PeriodChips(s.period, listOf(7, 30, 90)) { s.period = it; reload() }
        Refreshable(s.feed.loading, s.feed.items.isNotEmpty(), { vm.loadOrders(s, true, recheck = true) }, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (shipping) item(key = "postal") {
                    Group { LinkRow(Lucide.Mail, "Поштові декларації", tint = SHIPPING) { vm.open(Screen.Report(ReportType.Postal)) } }
                }
                if (s.feed.items.isNotEmpty()) item(key = "total") {
                    Muted((if (vm.fromSite) "Показано: ${shown.size}, дані із сайту Brain" else "Знайдено: ${s.feed.total - hidden}") +
                        if (hidden > 0) ", закритих приховано: $hidden" else if (s.byNumber) ". Пошук за номером: усі типи за два роки" else "")
                }
                items(shown, key = { it.id }) { OrderCard(it) { vm.open(Screen.OrderDetail(it.id)) } }
                feedTail(s.feed, if (s.byNumber) "Такого замовлення немає" else "Замовлень немає",
                    if (s.byNumber) "Перевірте номер: шукаємо серед усіх типів за два роки." else "Змініть тип або оберіть більший період.",
                    { vm.loadOrders(s, false) }, { vm.loadOrders(s, true) })
            }
        }
    }
}

private val dateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

/** Замовлення зі звіту Brain, коли звичайний список закритий (помилка 34). Лише перегляд. */
@Composable
private fun ReportOrdersTab(vm: MainViewModel, s: OrdersState, shipping: Boolean) {
    val l = vm.logistics
    LaunchedEffect(s.period) { vm.loadLogistics(s.period, false) }
    val inPeriod = l.orders.orEmpty().filter { it.created.toLocalDate() in s.period.from..s.period.to }
    val shown = inPeriod.filter { (s.pending == null || (it.left > 0) == s.pending) && it.matches(s.query.trim()) }
        .sortedByDescending { it.created }
    // Новий фільтр показує список згори, а повернення із замовлення лишає його на місці.
    val list = rememberSaveable(s.period, s.pending, s.query, saver = LazyListState.Saver) { LazyListState() }
    Column(Modifier.fillMaxSize()) {
        SearchField(s.query, "Номер, код або назва товару", { s.query = it }, {}, { s.query = "" })
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            (if (shipping) listOf(true to "До відвантаження", false to "Відвантажені")
            else listOf(null to "Усі", true to "Не відвантажені", false to "Відвантажені")).forEach { (value, title) ->
                Choice(s.pending == value, title) { s.pending = value }
            }
        }
        PeriodChips(s.period, listOf(7, 30, 90), 92) { s.period = it }
        Refreshable(l.loading || s.feed.loading, l.orders != null || s.feed.loading, { vm.retryOrders(s) }, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "about") {
                    Panel(onClick = { vm.openLogisticsReport() }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            IconTile(Lucide.Eye, MaterialTheme.colorScheme.tertiary)
                            Column(Modifier.weight(1f)) {
                                Text("Лише перегляд, без цін", fontWeight = FontWeight.SemiBold)
                                Muted("Brain закрив список замовлень для вашого логіна, тому показуємо звіт «Замовлення (логістика)»" +
                                    if (l.loadedAt > 0) ", станом на ${stamp(l.loadedAt)}." else ".")
                            }
                            Chevron()
                        }
                    }
                }
                item(key = "site") {
                    Button({ vm.open(Screen.Site(journal = false)) }, Modifier.fillMaxWidth()) { ActionLabel(Lucide.LogIn, "Увійти на сайт, щоб бачити ціни") }
                }
                val error = l.error
                if (error != null && l.orders != null) item(key = "error") { Text(error, color = MaterialTheme.colorScheme.error) }
                if (shown.isNotEmpty()) item(key = "total") { Muted("Знайдено: ${shown.size}") }
                items(shown) { ReportOrderCard(it) { vm.open(Screen.ReportOrderDetail(it.number)) } }
                if (shown.isEmpty()) item {
                    when {
                        l.loading && l.orders == null -> Loading()
                        l.unreadable -> Notice("Не вдалося розібрати звіт", "Можливо, Brain змінив його вигляд. Звіт можна переглянути повністю.",
                            "Відкрити звіт", Lucide.TriangleAlert) { vm.openLogisticsReport() }
                        error != null -> if (l.orders == null) Notice("Не вдалося завантажити", error, "Повторити", Lucide.TriangleAlert) { vm.retryOrders(s) }
                        else -> Notice("Замовлень немає", "Змініть фільтр або оберіть більший період.", icon = Lucide.SearchX)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportOrderCard(o: ReportOrder, onClick: () -> Unit) = Panel(onClick = onClick) {
    OrderHead(if (o.left > 0) Lucide.Package else Lucide.PackageCheck, if (o.left > 0) MaterialTheme.colorScheme.tertiary else SHIPPING,
        o.number, "${o.created.format(dateTime)} · ${o.quantity} шт.")
    ReportOrderTags(o)
    if (o.left > 0 && o.reservedUntil.isNotBlank()) Muted("Бронь до ${o.reservedUntil}", Modifier.padding(top = 8.dp))
    if (o.shipping.isNotBlank()) Muted("Відвантаження ${o.shipping}", Modifier.padding(top = 8.dp))
}

@Composable
private fun ReportOrderTags(o: ReportOrder) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (o.status.isNotBlank()) Tag(o.status, strong = o.left == 0)
    if (o.left > 0) Tag("Залишилося ${o.left} шт.", warm = true)
}

@Composable
fun ReportOrderScreen(vm: MainViewModel, number: String) {
    val o = vm.logistics.orders?.firstOrNull { it.number == number }
    SubScreen("Замовлення №\u00A0$number", vm::back) { pad ->
        if (o == null) Box(Modifier.padding(pad)) { Notice("Замовлення немає у звіті", "Поверніться до списку й оновіть його.") }
        else LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Panel {
                    ReportOrderTags(o); Spacer(Modifier.height(8.dp))
                    Fact("Створено", o.created.format(dateTime))
                    Fact("Відвантаження", o.shipping)
                    Fact("Бронь до", o.reservedUntil)
                    Fact("Пункт видачі", o.target)
                    Fact("Клієнт", o.client)
                    Muted("Забронювати, відвантажити чи закрити це замовлення можна лише на сайті opt.brain.com.ua.", Modifier.padding(top = 8.dp))
                }
            }
            item { Heading("Товари: ${o.items.size}", Modifier.padding(top = 4.dp)) }
            items(o.items) { i ->
                Panel(onClick = { vm.openProductByCode(i.code) }) {
                    Text(i.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Muted(i.code)
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Muted("Замовлено ${i.ordered} · видано ${i.issued}", Modifier.weight(1f))
                        if (i.left > 0) Tag("Залишилося ${i.left}", warm = true)
                    }
                    i.supplies.forEach { p ->
                        Muted("${p.source} ${p.quantity} шт." + (if (p.place.isNotBlank()) ", ${p.place}" else "") +
                            if (p.arrival.isNotBlank()) ", прибуття ${p.arrival}" else "", Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

private fun shortDate(raw: String) = runCatching {
    LocalDateTime.parse(raw, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
}.getOrDefault(raw)

@Composable
private fun OrderHead(icon: ImageVector, tint: Color, number: String, about: String, amount: String = "") =
    Row(Modifier.padding(bottom = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        IconTile(icon, tint)
        Column(Modifier.weight(1f)) {
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Heading("№\u00A0$number", Modifier.padding(end = 12.dp)); if (amount.isNotEmpty()) Heading(amount) }
            Muted(about)
        }
    }

@Composable
private fun OrderCard(o: Order, onClick: () -> Unit) = Panel(onClick = onClick) {
    val c = MaterialTheme.colorScheme
    val (icon, tint) = when (o.kind) {
        OrderKind.Draft -> Lucide.FileText to c.secondary
        OrderKind.Invoice -> Lucide.ReceiptText to c.secondary
        OrderKind.Reserved -> Lucide.Clock to c.tertiary
        OrderKind.Shipped -> Lucide.Truck to SHIPPING
        OrderKind.Prepaid -> Lucide.CreditCard to SHIPPING
        OrderKind.Preorder -> Lucide.CalendarClock to c.secondary
        null -> Lucide.Package to c.secondary
    }
    OrderHead(icon, tint, o.id, "${shortDate(o.added)} · ${o.quantity} шт.", money(o.amount, o.currency))
    OrderTags(o)
    // Коли бронь закінчується сьогодні чи завтра, про це вже каже позначка.
    if (o.kind == OrderKind.Reserved && !o.closed && o.reservedDate.isNotBlank() && o.soon == null) Muted("Бронь до ${o.reservedDate}", Modifier.padding(top = 8.dp))
    if (o.shipped && o.shippingDate.isNotBlank()) Muted("Відвантаження ${o.shippingDate}", Modifier.padding(top = 8.dp))
}

@Composable
private fun OrderTags(o: Order) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Tag(o.type, warm = o.kind == OrderKind.Reserved, strong = o.kind == OrderKind.Shipped || o.kind == OrderKind.Prepaid)
    if (o.status.isNotBlank() && o.status != o.type) Tag(o.status)
    if (o.closed && !closedStatus(o.status)) Tag("Закрито")
    o.soon?.let { Tag(it, warm = true) }
    if (o.newComments > 0) Tag("Нові коментарі: ${o.newComments}", warm = true)
}

private val Order.reservedDay: LocalDate? get() = runCatching { LocalDate.parse(reservedDate.take(10), apiDate) }.getOrNull()

private val Order.soon get() = if (kind != OrderKind.Reserved || closed) null else when (reservedDay) {
    LocalDate.now() -> "Бронь лише до сьогодні"
    LocalDate.now().plusDays(1) -> "Бронь до завтра"
    else -> null
}

/** Куди їде замовлення: пункт видачі й адреса. */
private fun MainViewModel.place(o: Order): Pair<String, String> = Pair(
    dirs?.targets?.firstOrNull { it.id == o.targetId }?.let { listOf(it.name, it.region).filter(String::isNotBlank).joinToString(", ") }.orEmpty(),
    dirs?.addresses?.firstOrNull { it.id == o.addressId }?.address.orEmpty(),
)

private enum class OrderDialog { Reserve, Ship, Close }

@Composable
fun OrderDetailScreen(vm: MainViewModel, id: String) {
    LifecycleResumeEffect(id) { vm.loadOrder(id); onPauseOrDispose { } }
    val o = vm.known[id]
    var dialog by remember { mutableStateOf<OrderDialog?>(null) }
    SubScreen("Замовлення №\u00A0$id", vm::back, bottom = {
        if (o != null && o.open) BottomActions {
            OutlinedButton({ dialog = OrderDialog.Reserve }, Modifier.weight(1f), enabled = !vm.busy, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text(if (o.kind == OrderKind.Reserved) "Подовжити\u00A0бронь" else "Забронювати", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button({ dialog = OrderDialog.Ship }, Modifier.weight(1f), enabled = !vm.busy, contentPadding = PaddingValues(horizontal = 12.dp)) { ActionLabel(Lucide.Truck, "Відвантажити") }
        } else if (o != null && o.site) BottomActions {
            OutlinedButton({ vm.open(Screen.Site(journal = true)) }, Modifier.fillMaxWidth()) { ActionLabel(Lucide.Globe, "Відкрити журнал на сайті") }
        }
    }) { pad ->
        if (o == null) {
            Box(Modifier.padding(pad)) { Loading() }
        } else {
            Refreshable(vm.orderLoading, false, { vm.loadOrder(id, refresh = true) }, Modifier.padding(pad).fillMaxSize()) { OrderBody(vm, o) { dialog = OrderDialog.Close } }
            when (dialog) {
                OrderDialog.Reserve -> ReserveDialog(o, { dialog = null }) { vm.reserve(o, it) }
                OrderDialog.Ship -> ShipDialog(o, vm.place(o), { dialog = null }) { date, acc -> vm.ship(o, date, acc) }
                OrderDialog.Close -> Confirm("Закрити замовлення №\u00A0${o.id}?",
                    "Замовлення на ${money(o.amount, o.currency)} буде закрито. Відкрити його знову з додатка не можна.", "Закрити замовлення",
                    { dialog = null }) { vm.close(o) }
                null -> Unit
            }
        }
    }
}

@Composable
private fun OrderBody(vm: MainViewModel, o: Order, onClose: () -> Unit) {
    val comments = o.comments.filter { it.text.isNotBlank() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Panel {
                FitText(bigMoney(money(o.amount, o.currency)), 34.sp)
                Spacer(Modifier.height(8.dp)); OrderTags(o); Spacer(Modifier.height(8.dp))
                Fact("Зараз коштує", o.actualAmount?.let { money(it, o.currency) }.orEmpty())
                Fact("Документ", o.document)
                Fact("Створено", shortDate(o.added))
                Fact("Бронь до", o.reservedDate)
                if (o.reservedQuantity > 0) Fact("У броні", "${o.reservedQuantity} з ${o.quantity} шт.")
                // До відвантаження Brain дає лише оцінку: коли товар був би готовий, якби відвантажити його зараз.
                Fact(if (o.shipped) "Відвантаження" else "Готовність", o.shippingDate)
                val (target, address) = vm.place(o)
                Fact("Доставка", target)
                Fact("Адреса", address)
                Fact("Бухоблік", if (o.accounting) "Так" else "Ні")
                if (o.site) Muted("Забронювати, відвантажити, закрити замовлення чи прочитати коментарі можна на сайті.", Modifier.padding(top = 8.dp))
            }
        }
        item { Heading("Товари: ${o.items.size}", Modifier.padding(top = 4.dp)) }
        items(o.items) { i ->
            val ref = vm.names[i.productId]
            Panel(onClick = { vm.open(Screen.ProductDetail(i.productId)) }) {
                Text(i.name.ifBlank { ref?.name ?: "Товар ${i.productId}" }, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val code = i.code.ifBlank { ref?.code.orEmpty() }
                if (code.isNotBlank()) Muted(code)
                Row(Modifier.padding(top = 6.dp)) {
                    Muted("${i.quantity} × ${money(i.price, o.currency)}", Modifier.weight(1f))
                    Text(money(i.price * i.quantity.toBigDecimal(), o.currency), fontWeight = FontWeight.SemiBold)
                }
                if (i.reserved > 0) Muted("У броні ${i.reserved} шт.")
                if (i.blocked) Text("Brain заборонив вам купувати цю групу товарів. Зверніться до менеджера.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (comments.isNotEmpty()) {
            item { Heading("Коментарі", Modifier.padding(top = 4.dp)) }
            items(comments) { c ->
                Panel { Text(c.text); Muted("${c.author}, ${shortDate(c.time)}", Modifier.padding(top = 6.dp)) }
            }
        }
        if (o.open) item {
            TextButton(onClose, Modifier.fillMaxWidth(), enabled = !vm.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Закрити замовлення") }
        }
    }
}

@Composable
fun DateButton(text: String, onClick: () -> Unit) = OutlinedButton(onClick) {
    ActionLabel(Lucide.CalendarDays, text)
}

@Composable
private fun ReserveDialog(o: Order, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit) {
    val current = o.reservedDay.takeIf { o.kind == OrderKind.Reserved }
    // Пропонуємо дату, пізнішу за наявну: завтрашня скоротила б довгу бронь.
    var date by remember { mutableStateOf(maxOf(LocalDate.now(), current ?: LocalDate.MIN).plusDays(1)) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(onDismiss, { TextButton({ onDismiss(); onConfirm(date) }) { Text("Забронювати") } },
        dismissButton = { TextButton(onDismiss) { Text("Скасувати") } },
        title = { Text(if (current == null) "Забронювати №\u00A0${o.id}?" else "Подовжити бронь №\u00A0${o.id}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                current?.let { Text("Зараз бронь до ${it.format(apiDate)}.") }
                DateButton("До ${date.format(apiDate)}") { picking = true }
                if (current != null && date < current) Text("Це раніше, ніж зараз: бронь стане коротшою.", color = MaterialTheme.colorScheme.error)
                Muted(RESERVE_HINT)
            }
        })
    if (picking) DateDialog(date, { picking = false }) { date = it; picking = false }
}

const val RESERVE_HINT = "Деякі товари Brain бронює лише на поточний день. Фактичну дату покажемо після бронювання."

/** Умови відвантаження: ті самі в картці замовлення й під час оформлення кошика. */
@Stable
class ShipForm(accounting: Boolean, val time: TimePickerState) {
    var accounting by mutableStateOf(accounting)
    var custom by mutableStateOf(false)
    var date: LocalDate by mutableStateOf(LocalDate.now().plusDays(1))
    /** null, якщо час визначає Brain. */
    val at: LocalDateTime? get() = if (custom) date.atTime(time.hour, time.minute) else null
}

@Composable
fun rememberShipForm(accounting: Boolean): ShipForm {
    val time = rememberTimePickerState(12, 0, true)
    return remember { ShipForm(accounting, time) }
}

@Composable
fun ColumnScope.ShipFields(f: ShipForm, hint: String) {
    var picking by remember { mutableStateOf(false) }
    SwitchRow("Потрібен бухоблік", f.accounting) { f.accounting = it }
    SwitchRow("Вказати дату й час", f.custom) { f.custom = it }
    if (f.custom) {
        DateButton(f.date.format(apiDate)) { picking = true }
        TimeInput(f.time)
    } else Muted(hint)
    if (picking) DateDialog(f.date, { picking = false }) { f.date = it; picking = false }
}

@Composable
private fun ShipDialog(o: Order, place: Pair<String, String>, onDismiss: () -> Unit, onConfirm: (LocalDateTime?, Boolean?) -> Unit) {
    val form = rememberShipForm(o.accounting)
    AlertDialog(onDismiss, {
        TextButton({
            onDismiss()
            onConfirm(form.at, form.accounting.takeIf { it != o.accounting })
        }) { Text("Відвантажити") }
    }, dismissButton = { TextButton(onDismiss) { Text("Скасувати") } },
        title = { Text("Відвантажити №\u00A0${o.id}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${o.quantity} шт. на ${money(o.amount, o.currency)}")
                o.actualAmount?.let { Text("Ціни змінилися: зараз ці товари коштують ${money(it, o.currency)}.", color = MaterialTheme.colorScheme.tertiary) }
                val (target, address) = place
                if (target.isNotBlank()) Muted(target + if (address.isNotBlank()) "\n$address" else "")
                ShipFields(form, SHIP_HINT + if (o.shippingDate.isBlank()) "" else " Орієнтовно: ${o.shippingDate}.")
                Muted("Скасувати відвантаження в додатку не можна.")
            }
        })
}

const val SHIP_HINT = "Час відвантаження визначить Brain."
