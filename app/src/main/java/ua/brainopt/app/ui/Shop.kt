@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil.compose.AsyncImage
import com.composables.icons.lucide.*
import ua.brainopt.app.*
import java.time.format.DateTimeFormatter

@Composable
fun CatalogTab(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.loadCategories() }
    val current = vm.path.lastOrNull()
    val children = vm.categories.filter { it.parent == (current?.id ?: "1") }
    val showProducts = vm.products.loading || vm.products.loaded || vm.products.error != null
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SearchField(vm.search, if (current == null) "Назва, артикул або код" else "Пошук у «${current.name}»",
            { vm.search = it }, vm::runSearch, { vm.clearSearch(); vm.runSearch() })
        if (current != null) Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::categoryUp) { Icon(Lucide.ArrowLeft, "До попередньої категорії") }
            Heading(current.name, Modifier.weight(1f))
            if (children.isNotEmpty() && !showProducts) TextButton(vm::showAllInCategory) { Text("Усі товари") }
        }
        // Кожна категорія та кожен пошук мають власну позицію прокрутки.
        val list = key(vm.path.joinToString { it.id }, vm.shownSearch, showProducts) { rememberLazyListState() }
        LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (showProducts) {
                if (vm.products.items.isNotEmpty()) item(key = "total") { Muted("Знайдено: ${vm.products.total}") }
                items(vm.products.items, key = { it.id }) { ProductCard(it) { vm.open(Screen.ProductDetail(it.id)) } }
                feedTail(vm.products, "Нічого не знайдено", "Спробуйте коротший запит, артикул або код товару.",
                    { vm.loadProducts(false) }, { vm.loadProducts(true) })
            } else {
                items(children, key = { it.id }) { c ->
                    Panel(onClick = { vm.openCategory(c) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, Modifier.weight(1f)); Chevron()
                        }
                    }
                }
                if (vm.categoriesLoading) item { Loading() }
                vm.categoriesError?.let { item { Notice("Не вдалося завантажити каталог", it, "Повторити", Lucide.TriangleAlert, vm::loadCategories) } }
            }
        }
    }
}

/** Фото Brain зняті на білому тлі, тож біле воно лише тоді, коли фото вже є. */
@Composable
private fun ProductImage(url: String, modifier: Modifier) {
    var loaded by remember(url) { mutableStateOf(false) }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(if (loaded) Color.White else MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
        if (!loaded) Icon(Lucide.Image, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.outline)
        if (url.isNotBlank()) AsyncImage(url, null, Modifier.fillMaxSize(), onSuccess = { loaded = true }, contentScale = ContentScale.Fit)
    }
}

@Composable
private fun ProductCard(p: Product, onClick: () -> Unit) = Panel(onClick = onClick) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ProductImage(p.image, Modifier.size(76.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Muted("${p.code} · ${p.articul}", Modifier.padding(vertical = 4.dp), 1)
            if (p.buyable) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Heading(money(p.priceUah, "UAH")); Muted(money(p.price, "USD"))
            } else Muted("Недоступно для купівлі")
            p.available?.let { Muted("На складах: $it") }
        }
    }
}

@Composable
fun QuantityStepper(value: Int, step: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Row(Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ onChange(value - step) }, enabled = enabled && value - step >= 1) { Icon(Lucide.Minus, "Менше", Modifier.size(20.dp)) }
        Text("$value", Modifier.widthIn(min = 32.dp).clickable(enabled) { editing = true }.padding(vertical = 12.dp),
            textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
        IconButton({ onChange(value + step) }, enabled = enabled) { Icon(Lucide.Plus, "Більше", Modifier.size(20.dp)) }
    }
    if (editing) {
        var text by remember { mutableStateOf("$value") }
        val n = text.toIntOrNull()
        AlertDialog({ editing = false }, { TextButton({ editing = false; onChange(n!!) }, enabled = n != null && n >= 1) { Text("Зберегти") } },
            dismissButton = { TextButton({ editing = false }) { Text("Скасувати") } }, title = { Text("Кількість") },
            text = {
                OutlinedTextField(text, { t -> text = t.filter(Char::isDigit).take(5) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            })
    }
}

@Composable
fun ProductScreen(vm: MainViewModel, id: String) {
    LaunchedEffect(id) { vm.loadProduct(id) }
    val p = vm.details[id] ?: vm.products.items.firstOrNull { it.id == id }
    val step = p?.packSize?.coerceAtLeast(1) ?: 1
    var qty by remember(step) { mutableIntStateOf(step) }
    val inCart = vm.cart.firstOrNull { it.productId == id }?.quantity ?: 0
    // Без сайту наявність прийде разом із карткою товару.
    // Додаток могли згорнути на кілька годин, тому перевіряємо щоразу, коли екран знову видно.
    LifecycleResumeEffect(id, vm.siteOn) {
        if (vm.siteOn || vm.delivery[id] != null) vm.loadDelivery(listOf(id), first = true)
        onPauseOrDispose { }
    }
    DisposableEffect(id) { onDispose { vm.doubtful = null } }
    val gone = (vm.delivery[id] as? Delivery.Known)?.gone == true
    vm.doubtful?.takeIf { it.first.id == id }?.let { (product, n) ->
        Confirm("Схоже, товару немає", "Brain не показує його ні на складах, ні в очікуваних поставках. Усе одно додати в кошик?", "Додати",
            { vm.doubtful = null }) { vm.addToCart(product, n, sure = true) }
    }
    SubScreen(p?.code ?: "Товар", vm::back, actions = { CartButton(vm) }, bottom = {
        if (p != null && p.buyable) BottomActions {
            if (!gone) QuantityStepper(qty, step, !vm.busy) { qty = it }
            Button({ vm.addToCart(p, qty) }, Modifier.weight(1f), enabled = !vm.busy && !gone) {
                if (gone) Text("Немає в наявності") else ActionLabel(Lucide.ShoppingCart, if (inCart > 0) "Додати ще" else "У кошик")
            }
        }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (p == null) item {
                val error = vm.detailError
                if (error != null) Notice("Не вдалося завантажити товар", error, "Повторити", Lucide.TriangleAlert) { vm.loadProduct(id) } else Loading()
            } else {
                item { ProductImage(p.largeImage.ifBlank { p.image }, Modifier.fillMaxWidth().height(240.dp)) }
                item {
                    Text(p.name, style = MaterialTheme.typography.titleLarge)
                    Muted("Артикул ${p.articul}", Modifier.padding(top = 4.dp))
                }
                item { PricePanel(p, inCart) }
                if (p.buyable) item { DeliveryPanel(vm, id) }
                if (p.options.isNotEmpty()) item {
                    Panel { Heading("Характеристики"); Spacer(Modifier.height(6.dp)); p.options.forEach { Fact(it.first, it.second) } }
                }
                val text = AnnotatedString.fromHtml(p.description.ifBlank { p.brief })
                if (text.isNotBlank()) item { Panel { Heading("Опис"); Text(text, Modifier.padding(top = 6.dp)) } }
            }
        }
    }
}

@Composable
private fun PricePanel(p: Product, inCart: Int) = Panel {
    if (p.buyable) {
        FitText(bigMoney(money(p.priceUah, "UAH")), 34.sp)
        Muted(money(p.price, "USD"))
    } else Text("Brain не дозволяє вам купувати цю групу товарів. Зверніться до менеджера.")
    if (p.retailUah.signum() > 0) Fact("Роздрібна ціна", money(p.retailUah, "UAH"))
    p.available?.let { Fact("На складах", "$it шт.") }
    if (inCart > 0) Fact("У кошику", "$inCart шт.")
    if (p.packSize > 1) Fact("Продаж упаковками", "по ${p.packSize} шт.")
    if (p.warranty.isNotBlank() && p.warranty != "0") Fact("Гарантія", "${p.warranty} міс.")
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.nonReturnable) Tag("Не підлягає поверненню", warm = true)
        if (p.archive) Tag("Архівний товар", warm = true)
    }
}

private const val PICKUP = "Самовивіз"
private const val COURIER = "Доставка"

private const val SITE_TIME = "Точний термін показує лише сайт Brain. Увійдіть, щоб бачити."

/** Те, що про товар знає API: без терміну для користувача, тому обережніше, ніж слова сайту. */
private fun Delivery.Stock.text() = when {
    gone -> "Схоже, немає в наявності"
    count > 0 -> "Є на складах Brain"
    else -> "Очікується ${expected!!.format(STOCK_TIME)}"
}
private val STOCK_TIME = DateTimeFormatter.ofPattern("dd.MM, HH:mm")

/** Термін доставки на екрані товару. */
@Composable
private fun DeliveryPanel(vm: MainViewModel, id: String) {
    val d = vm.delivery[id]
    val c = MaterialTheme.colorScheme
    val signIn = d !is Delivery.Known && !vm.siteOn
    Panel(onClick = when {
        signIn -> { { vm.open(Screen.Site(journal = false)) } }
        d is Delivery.Stock || d == Delivery.Failed -> { { vm.retryDelivery(id) } }
        else -> null
    }) {
        val gone = d?.gone == true
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(if (gone) Lucide.PackageX else Lucide.Truck, if (gone) c.error else SHIPPING, 36.dp)
            Column(Modifier.weight(1f)) {
                Heading(when (d) { is Delivery.Known -> if (gone) "Немає в наявності" else "Термін доставки"; is Delivery.Stock -> d.text(); else -> "Термін доставки" })
                when {
                    d is Delivery.Known -> if (gone) Muted("Зараз Brain не може відвантажити цей товар.")
                    signIn -> Muted(SITE_TIME)
                    d is Delivery.Stock || d == Delivery.Failed -> Muted("Не вдалося дізнатися термін. Торкніться, щоб повторити.")
                    else -> Muted("Дізнаємося…")
                }
            }
            if (signIn) Chevron()
        }
        if (d is Delivery.Known && !gone) Column(Modifier.padding(top = 6.dp)) { Fact(PICKUP, d.pickup.ifEmpty { "недоступний" }); Fact(COURIER, d.courier.ifEmpty { "недоступна" }) }
    }
}

/** Термін доставки в рядку кошика. */
@Composable
private fun DeliveryLine(vm: MainViewModel, id: String) {
    val d = vm.delivery[id] ?: return
    val c = MaterialTheme.colorScheme
    val text = when (d) {
        is Delivery.Known -> if (d.gone) "Немає в наявності" else listOf(PICKUP to d.pickup, COURIER to d.courier).filter { it.second.isNotEmpty() }
            .joinToString("\n") { (k, v) -> "$k: $v" }
        is Delivery.Stock -> d.text()
        Delivery.Failed -> "Термін доставки невідомий"
        Delivery.Loading -> "Дізнаємося термін доставки…"
    }
    Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
        Icon(if (d.gone) Lucide.PackageX else Lucide.Truck, null, Modifier.padding(top = 2.dp).size(16.dp), tint = if (d.gone) c.error else SHIPPING)
        Text(text, color = if (d.gone) c.error else c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Товари кошика, яких зараз немає в наявності. */
private fun MainViewModel.gone() = cart.filter { delivery[it.productId]?.gone == true }

private fun goods(n: Int) = "$n ${if (n % 10 == 1 && n % 100 != 11) "товар" else if (n % 10 in 2..4 && n % 100 !in 12..14) "товари" else "товарів"}"

/** Про що попередити перед створенням замовлення. */
private fun MainViewModel.warnings() = listOf(
    "Немає в наявності" to gone().size,
    "Наявність не перевірено" to cart.count { row -> delivery[row.productId].let { it == null || it == Delivery.Loading || it == Delivery.Failed } },
    "Зникли з кошика й не ввійдуть у замовлення" to cartMissing.size,
    "Повернуто додатком (перевірте, чи ще не замовлено)" to returned.size,
    "Схоже, уже замовлено раніше" to repeated.size,
).filter { it.second > 0 }.joinToString("") { (text, n) -> "\n\n$text: ${goods(n)}." }

@Composable
fun CartScreen(vm: MainViewModel) {
    // Поки користувач був у браузері, сайт міг змінити кошик.
    LifecycleResumeEffect(Unit) { vm.loadCart(); onPauseOrDispose { } }
    val gone = vm.gone()
    val returned = vm.returned
    val repeated = vm.repeated
    LaunchedEffect(vm.siteOn) { vm.loadDelivery(vm.cart.map { it.productId }) }
    var clearing by remember { mutableStateOf(false) }
    SubScreen("Кошик", vm::back, actions = {
        if (vm.cart.isNotEmpty()) IconButton({ clearing = true }, enabled = !vm.busy) { Icon(Lucide.Trash2, "Очистити кошик") }
    }, bottom = {
        if (vm.cart.isNotEmpty()) BottomActions {
            Column(Modifier.weight(1f)) {
                Heading(money(vm.cart.sumOf { it.priceUah * it.quantity.toBigDecimal() }, "UAH"))
                Muted(money(vm.cart.sumOf { it.price * it.quantity.toBigDecimal() }, "USD"))
            }
            Button(vm::openCheckout, enabled = !vm.busy) { Text("Оформити") }
        }
    }) { pad ->
        Refreshable(vm.cartLoading, vm.cart.isNotEmpty(), vm::loadCart, Modifier.padding(pad).fillMaxSize()) {
            val list = rememberLazyListState()
            // Попередження з'являються над товарами, тож без цього лишилися б поза екраном.
            LaunchedEffect(gone.isEmpty(), vm.cartMissing.isEmpty(), returned.isEmpty(), repeated.isEmpty()) { if (list.firstVisibleItemIndex <= 1) list.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (vm.cart.isNotEmpty() && !vm.siteOn) item {
                    Group { LinkRow(Lucide.Truck, "Показати термін доставки", "Увійдіть на сайт Brain: його показує лише сайт", SHIPPING) { vm.open(Screen.Site(journal = false)) } }
                }
                if (vm.cartMissing.isNotEmpty()) item {
                    AskPanel(vm, "Ці товари зникли з кошика", vm.cartMissing.map { it.id to it.quantity },
                        "Їх прибрав сайт, не прийняв Brain, або з ними вже створено замовлення. Перевірте список замовлень, перш ніж повертати.",
                        "Забути", { vm.resolveMissing(false) }, "Повернути") { vm.resolveMissing(true) }
                }
                if (returned.isNotEmpty()) item {
                    AskPanel(vm, "Додаток повернув у кошик", returned.map { it.id to it.quantity },
                        "Ці товари зникли з кошика Brain. Зазвичай їх прибирає сайт. Але якщо ви їх уже замовили на сайті чи з іншого телефона, приберіть.",
                        "Прибрати", { vm.removeFromCart(vm.cart.filter { row -> returned.any { it.id == row.productId } }) }, "Залишити", vm::keepReturned)
                }
                if (repeated.isNotEmpty()) item {
                    AskPanel(vm, "Схоже, це вже замовлено", repeated.map { it.productId to it.quantity },
                        "Ці товари були в замовленні, яке ви створювали в додатку. Перевірте список замовлень. Якщо вони там є, приберіть їх тут і в «Поточному замовленні» на сайті, інакше сайт знову покладе їх у кошик.",
                        "Прибрати", { vm.removeFromCart(repeated) }, "Залишити", vm::keepRepeated)
                }
                if (gone.isNotEmpty()) item {
                    Panel {
                        Text("Немає в наявності: ${goods(gone.size)}", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                        Muted("Поки товару немає на складах, Brain його не відвантажить.", Modifier.padding(vertical = 4.dp))
                        OutlinedButton({ vm.removeFromCart(gone) }, Modifier.fillMaxWidth(), enabled = !vm.busy) { ActionLabel(Lucide.Trash2, "Прибрати з кошика") }
                    }
                }
                items(vm.cart, key = { it.productId }) { CartRow(vm, it) }
                if (vm.cart.isNotEmpty()) item {
                    Muted("Сайт Brain у кожному браузері має власне «Поточне замовлення» і доданого тут не показує. Додаток береже ці товари й повертає, якщо сайт їх прибрав. Товари, додані на сайті, змінюйте теж на сайті.",
                        Modifier.padding(4.dp, 4.dp))
                }
                val error = vm.cartError
                when {
                    error != null -> item { Notice("Не вдалося завантажити кошик", error, "Повторити", Lucide.TriangleAlert, vm::loadCart) }
                    vm.cart.isNotEmpty() -> Unit
                    vm.cartLoaded && !vm.cartLoading -> item {
                        Notice("Кошик порожній", "Знайдіть товар у каталозі за назвою, артикулом або кодом.", "Відкрити каталог", Lucide.ShoppingCart) { vm.show(Tab.Catalog) }
                    }
                    else -> item { Loading() }
                }
            }
        }
    }
    if (clearing) Confirm("Очистити кошик?", "Буде видалено: ${goods(vm.cart.size)}. Додані на сайті приберіть і там, інакше сайт їх поверне.", "Очистити",
        { clearing = false }, vm::clearCart)
}

/** Товари кошика, про які має вирішити користувач. */
@Composable
private fun AskPanel(vm: MainViewModel, title: String, items: List<Pair<String, Int>>, text: String, no: String, onNo: () -> Unit, yes: String, onYes: () -> Unit) = Panel {
    Heading(title)
    items.forEach { (id, n) -> Text("${vm.names[id]?.name ?: "Товар $id"}, $n шт.", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium) }
    Muted(text, Modifier.padding(vertical = 8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onNo, Modifier.weight(1f), enabled = !vm.busy) { Text(no) }
        FilledTonalButton(onYes, Modifier.weight(1f), enabled = !vm.busy) { Text(yes) }
    }
}

@Composable
private fun CartRow(vm: MainViewModel, i: CartItem) = Panel {
    Text(vm.names[i.productId]?.name ?: i.articul, Modifier.clickable { vm.open(Screen.ProductDetail(i.productId)) },
        maxLines = 3, overflow = TextOverflow.Ellipsis)
    Muted("${i.code} · ${if (i.blocked) "недоступно для купівлі" else money(i.priceUah, "UAH")}", Modifier.padding(vertical = 4.dp))
    DeliveryLine(vm, i.productId)
    Row(verticalAlignment = Alignment.CenterVertically) {
        QuantityStepper(i.quantity, 1, !vm.busy) { vm.setQuantity(i, it) }
        Text(money(i.priceUah * i.quantity.toBigDecimal(), "UAH"), Modifier.weight(1f).padding(horizontal = 8.dp),
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
        IconButton({ vm.setQuantity(i, 0) }, enabled = !vm.busy) { Icon(Lucide.Trash2, "Видалити", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun <T> Picker(label: String, value: String, options: List<T>, title: (T) -> String, subtitle: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Panel(onClick = { open = true }) {
        Muted(label)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.weight(1f)); Icon(Lucide.ChevronDown, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.outline)
        }
    }
    if (open) ModalBottomSheet({ open = false }, sheetState = rememberModalBottomSheetState(true)) {
        var q by remember { mutableStateOf("") }
        val shown = options.filter { q.isBlank() || "${title(it)} ${subtitle(it)}".contains(q.trim(), true) }
        Heading(label, Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp))
        if (options.size > 8) SearchField(q, "Пошук", { q = it }, {}, { q = "" })
        LazyColumn(Modifier.fillMaxWidth()) {
            items(shown) { o ->
                Column(Modifier.fillMaxWidth().clickable { open = false; onPick(o) }.padding(16.dp, 12.dp)) {
                    Text(title(o)); if (subtitle(o).isNotBlank()) Muted(subtitle(o))
                }
            }
        }
    }
}

@Composable
fun CheckoutScreen(vm: MainViewModel) {
    // Адресу могли щойно додати на сайті в браузері.
    LifecycleResumeEffect(Unit) { vm.loadDirs(60_000); onPauseOrDispose { } }
    LaunchedEffect(Unit) {
        // Підказка внизу залежить від того, чи дає Brain список замовлень, а вкладку «Замовлення» могли ще не відкривати.
        if (!vm.orders.feed.loaded && !vm.orders.feed.loading && !vm.ordersDenied) vm.loadOrders(vm.orders, true)
    }
    val dirs = vm.dirs
    val form = vm.form
    val currency = form.currency
    val target = dirs?.targets?.firstOrNull { it.id == form.target }
    val addresses = dirs?.addresses.orEmpty().filter { target?.id in it.targets }
    val address = addresses.firstOrNull { it.id == form.address }
    val contact = dirs?.contacts?.firstOrNull { it.id == form.contact }
    var confirming by remember { mutableStateOf(false) }
    // Щоразу починаємо з чернетки: забронювати чи відвантажити можна, лише вибравши це саме для цього замовлення.
    var chosen by remember { mutableStateOf(CheckoutAction.Draft) }
    val action = if (vm.ordersDenied && !vm.siteOn) CheckoutAction.Draft else chosen
    var reserveDate by remember { mutableStateOf(Kyiv.today().plusDays(1)) }
    var picking by remember { mutableStateOf(false) }
    val ship = rememberShipForm(false)
    val total = vm.agreed.sumOf { (if (currency == "UAH") it.priceUah else it.price) * it.quantity.toBigDecimal() }
    SubScreen("Оформлення", vm::back, bottom = {
        BottomActions {
            Heading(money(total, currency), Modifier.weight(1f))
            Button({ confirming = true }, enabled = !vm.busy && target != null && vm.agreed.isNotEmpty()) { Text(action.button, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (dirs?.targets.isNullOrEmpty()) {
                if (vm.dirsLoading || dirs == null && vm.dirsError == null) Loading()
                else Notice("Не вдалося завантажити способи доставки", vm.dirsError ?: "Brain повернув порожній перелік.", "Повторити", Lucide.TriangleAlert) { vm.loadDirs() }
            } else {
                Muted("Валюта замовлення")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("UAH" to "Гривня", "USD" to "Долар").forEachIndexed { i, (c, t) ->
                        SegmentedButton(currency == c, { vm.editForm { copy(currency = c) } }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(t) }
                    }
                }
                Picker("Пункт видачі або служба доставки", target?.name ?: "Оберіть", dirs.targets, { it.name },
                    { listOf(it.region, it.type).filter(String::isNotBlank).joinToString(" · ") }) { vm.editForm { copy(target = it.id) } }
                if (addresses.isNotEmpty()) Picker("Адреса доставки", address?.let { "${it.name}: ${it.address}" } ?: "Не вказано",
                    listOf<Address?>(null) + addresses, { it?.name ?: "Не вказувати" }, { it?.address.orEmpty() }) { vm.editForm { copy(address = it?.id) } }
                if (dirs.contacts.isNotEmpty()) Picker("Контактна особа", contact?.name ?: "Не вказано",
                    listOf<Contact?>(null) + dirs.contacts, { it?.name ?: "Не вказувати" }, { it?.position.orEmpty() }) { vm.editForm { copy(contact = it?.id) } }
                OutlinedTextField(form.comment, { vm.editForm { copy(comment = it) } }, Modifier.fillMaxWidth(), label = { Text("Коментар") }, minLines = 2,
                    shape = MaterialTheme.shapes.medium, colors = fieldColors())
                Muted("Що зробити із замовленням")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CheckoutAction.entries.forEach { a ->
                        if (a == CheckoutAction.Draft || !vm.ordersDenied || vm.siteOn) Choice(action == a, a.title, a.icon) { chosen = a }
                    }
                }
                when (action) {
                    CheckoutAction.Draft -> {
                        Muted(if (vm.fromSite) ACTIONS_ON_SITE else if (vm.ordersDenied) ORDERS_ON_SITE
                            else "Товар не резервується. Забронювати або відвантажити чернетку можна пізніше в картці замовлення.")
                        if (vm.ordersDenied && !vm.siteOn) OutlinedButton(vm::signInFromCheckout, enabled = !vm.busy) { ActionLabel(Lucide.LogIn, "Увійти на сайт") }
                    }
                    CheckoutAction.Reserve -> { DateButton("До ${reserveDate.format(apiDate)}") { picking = true }; Muted(RESERVE_HINT) }
                    CheckoutAction.Ship -> ShipFields(ship, SHIP_HINT)
                }
            }
        }
    }
    if (picking) DateDialog(reserveDate, { picking = false }) { reserveDate = it; picking = false }
    if (confirming && target != null) {
        val how = when (action) {
            CheckoutAction.Draft -> Finish.Draft
            CheckoutAction.Reserve -> Finish.Reserve(reserveDate)
            CheckoutAction.Ship -> Finish.Ship(ship.at, ship.accounting)
        }
        val comment = form.comment.trim()
        // Застереження стоять перед умовами дії: на малому екрані кінець тексту видно лише після прокручування.
        Confirm(action.question, "${vm.agreed.sumOf { it.quantity }} шт. на ${money(total, currency)}\n${target.name}" +
            (address?.let { "\n${it.address}" } ?: if (addresses.isNotEmpty()) "\nУвага: адресу доставки не вказано." else "") +
            (contact?.let { "\nКонтакт: ${it.name}" } ?: "") + (if (comment.isNotEmpty()) "\nКоментар: $comment" else "") +
            vm.warnings() +
            when (how) {
                Finish.Draft -> if (vm.fromSite) "\n\n$ACTIONS_ON_SITE" else if (vm.ordersDenied) "\n\n$ORDERS_ON_SITE" else ""
                is Finish.Reserve -> "\n\nБронь до ${how.date.format(apiDate)}."
                is Finish.Ship -> "\n\n" + (how.at?.let { "Відвантаження: ${it.format(shipTime)}." } ?: SHIP_HINT) + (if (how.accounting) " З бухобліком." else " Без бухобліку.") +
                    " Скасувати відвантаження в додатку не можна."
            },
            action.button, { confirming = false }) { vm.checkout(currency, target, address, contact, comment, how) }
    }
}

private enum class CheckoutAction(val title: String, val button: String, val question: String, val icon: ImageVector) {
    Draft("Чернетка", "Зберегти чернетку", "Зберегти чернетку?", Lucide.Save),
    Reserve("Бронь", "Забронювати", "Створити й забронювати?", Lucide.Hourglass),
    Ship("Відвантаження", "Відвантажити", "Створити й відвантажити?", Lucide.Truck),
}

private const val ACTIONS_ON_SITE = "Товар не резервується. Забронювати або відвантажити чернетку можна пізніше на сайті: кнопка є в картці замовлення."
private const val ORDERS_ON_SITE = "Brain закрив для вашого логіна список замовлень в API, тож звідси можна зберегти лише чернетку. " +
    "Щоб бронювати й відвантажувати, увійдіть на сайт: додаток має спершу звірити замовлення з кошиком."
