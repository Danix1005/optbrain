@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import ua.brainopt.app.*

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
            IconButton(vm::categoryUp) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "До попередньої категорії") }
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
                            Text(c.name, Modifier.weight(1f)); Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
                        }
                    }
                }
                if (vm.categoriesLoading) item { Loading() }
                vm.categoriesError?.let { item { Notice("Не вдалося завантажити каталог", it, "Повторити", vm::loadCategories) } }
            }
        }
    }
}

@Composable
private fun ProductImage(url: String, modifier: Modifier) = AsyncImage(
    url.ifBlank { null }, null, modifier.clip(RoundedCornerShape(8.dp)).background(Color.White), contentScale = ContentScale.Fit)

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
    Row(Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ onChange(value - step) }, enabled = enabled && value - step >= 1) { Icon(Icons.Outlined.Remove, "Менше") }
        Text("$value", Modifier.widthIn(min = 32.dp).clickable(enabled) { editing = true }.padding(vertical = 12.dp),
            textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
        IconButton({ onChange(value + step) }, enabled = enabled) { Icon(Icons.Outlined.Add, "Більше") }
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
    SubScreen(p?.code ?: "Товар", vm::back, bottom = {
        if (p != null && p.buyable) BottomActions {
            QuantityStepper(qty, step, !vm.busy) { qty = it }
            Button({ vm.addToCart(p, qty) }, Modifier.weight(1f), enabled = !vm.busy) {
                Text(if (inCart > 0) "Додати ще" else "У кошик")
            }
        }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (p == null) item {
                val error = vm.detailError
                if (error != null) Notice("Не вдалося завантажити товар", error, "Повторити") { vm.loadProduct(id) } else Loading()
            } else {
                item { ProductImage(p.largeImage.ifBlank { p.image }, Modifier.fillMaxWidth().height(240.dp)) }
                item {
                    Text(p.name, style = MaterialTheme.typography.titleLarge)
                    Muted("Артикул ${p.articul}", Modifier.padding(top = 4.dp))
                }
                item { PricePanel(p, inCart) }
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
        Text(money(p.priceUah, "UAH"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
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

@Composable
fun CartTab(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.loadCart() }
    var clearing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PullToRefreshBox(vm.cartLoading && vm.cart.isNotEmpty(), vm::loadCart, Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(vm.cart, key = { it.productId }) { CartRow(vm, it) }
                val error = vm.cartError
                when {
                    error != null -> item { Notice("Не вдалося завантажити кошик", error, "Повторити", vm::loadCart) }
                    vm.cart.isNotEmpty() -> item {
                        TextButton({ clearing = true }, Modifier.fillMaxWidth(), enabled = !vm.busy) { Text("Очистити кошик") }
                    }
                    vm.cartLoaded && !vm.cartLoading -> item {
                        Notice("Кошик порожній", "Кошик спільний із сайтом opt.brain.com.ua.", "Відкрити каталог") { vm.tab = Tab.Catalog }
                    }
                    else -> item { Loading() }
                }
            }
        }
        if (vm.cart.isNotEmpty()) Surface(shadowElevation = 8.dp) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Heading(money(vm.cart.sumOf { it.priceUah * it.quantity.toBigDecimal() }, "UAH"))
                    Muted(money(vm.cart.sumOf { it.price * it.quantity.toBigDecimal() }, "USD"))
                }
                Button({ vm.open(Screen.Checkout) }, enabled = !vm.busy) { Text("Оформити") }
            }
        }
    }
    if (clearing) Confirm("Очистити кошик?", "Усі товари (${vm.cart.size}) буде видалено з кошика, також і на сайті.", "Очистити",
        { clearing = false }, vm::clearCart)
}

@Composable
private fun CartRow(vm: MainViewModel, i: CartItem) = Panel {
    Text(vm.names[i.productId]?.name ?: i.articul, Modifier.clickable { vm.open(Screen.ProductDetail(i.productId)) },
        maxLines = 3, overflow = TextOverflow.Ellipsis)
    Muted("${i.code} · ${if (i.blocked) "недоступно для купівлі" else money(i.priceUah, "UAH")}", Modifier.padding(vertical = 4.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        QuantityStepper(i.quantity, 1, !vm.busy) { vm.setQuantity(i, it) }
        Text(money(i.priceUah * i.quantity.toBigDecimal(), "UAH"), Modifier.weight(1f).padding(horizontal = 8.dp),
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
        IconButton({ vm.setQuantity(i, 0) }, enabled = !vm.busy) { Icon(Icons.Outlined.Delete, "Видалити") }
    }
}

@Composable
private fun <T> Picker(label: String, value: String, options: List<T>, title: (T) -> String, subtitle: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Panel(onClick = { open = true }) {
        Muted(label)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, Modifier.weight(1f)); Icon(Icons.Outlined.KeyboardArrowDown, null)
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
    LaunchedEffect(Unit) { vm.loadDirs() }
    val dirs = vm.dirs
    var currency by remember { mutableStateOf(vm.store.get("currency") ?: "UAH") }
    var target by remember(dirs) { mutableStateOf(dirs?.targets?.firstOrNull { it.id == vm.store.get("target") }) }
    val addresses = dirs?.addresses.orEmpty().filter { target?.id in it.targets }
    var picked by remember(dirs) { mutableStateOf(dirs?.addresses?.firstOrNull { it.id == vm.store.get("address") }) }
    val address = picked?.takeIf { it in addresses }
    var contact by remember(dirs) { mutableStateOf(dirs?.contacts?.firstOrNull { it.id == vm.store.get("contact") }) }
    var comment by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }
    val total = vm.cart.sumOf { (if (currency == "UAH") it.priceUah else it.price) * it.quantity.toBigDecimal() }
    SubScreen("Оформлення", vm::back, bottom = {
        BottomActions {
            Heading(money(total, currency), Modifier.weight(1f))
            Button({ confirming = true }, enabled = !vm.busy && target != null && vm.cart.isNotEmpty()) { Text("Створити замовлення") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (dirs == null) {
                val error = vm.dirsError
                if (error != null) Notice("Не вдалося завантажити способи доставки", error, "Повторити", vm::loadDirs) else Loading()
            } else {
                Muted("Валюта замовлення")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("UAH" to "Гривня", "USD" to "Долар").forEachIndexed { i, (c, t) ->
                        SegmentedButton(currency == c, { currency = c }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(t) }
                    }
                }
                Picker("Пункт видачі або служба доставки", target?.name ?: "Оберіть", dirs.targets, { it.name },
                    { listOf(it.region, it.type).filter(String::isNotBlank).joinToString(" · ") }) { target = it }
                if (addresses.isNotEmpty()) Picker("Адреса доставки", address?.let { "${it.name}: ${it.address}" } ?: "Не вказано",
                    listOf<Address?>(null) + addresses, { it?.name ?: "Не вказувати" }, { it?.address.orEmpty() }) { picked = it }
                if (dirs.contacts.isNotEmpty()) Picker("Контактна особа", contact?.name ?: "Не вказано",
                    listOf<Contact?>(null) + dirs.contacts, { it?.name ?: "Не вказувати" }, { it?.position.orEmpty() }) { contact = it }
                OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text("Коментар") }, minLines = 2)
                Muted(if (vm.fromSite) ACTIONS_ON_SITE else if (vm.ordersDenied) ORDERS_ON_SITE else "Забронювати або відвантажити замовлення можна на наступному екрані.")
            }
        }
    }
    val t = target
    if (confirming && t != null) Confirm("Створити замовлення?", "${vm.cart.sumOf { it.quantity }} шт. на ${money(total, currency)}\n${t.name}\n" +
        (address?.address ?: if (addresses.isNotEmpty()) "Увага: адресу доставки не вказано." else "") +
        if (vm.fromSite) "\n\n$ACTIONS_ON_SITE" else if (vm.ordersDenied) "\n\n$ORDERS_ON_SITE" else "",
        "Створити", { confirming = false }) { vm.checkout(currency, t, address, contact, comment.trim()) }
}

private const val ACTIONS_ON_SITE = "Забронювати або відвантажити нове замовлення можна на сайті: кнопка є в картці замовлення."
private const val ORDERS_ON_SITE = "Brain закрив для вашого логіна список замовлень в API. Нове замовлення може з'явитися в додатку із запізненням, " +
    "а забронювати й відвантажити його можна лише на сайті."
