package ua.brainopt.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

val apiDate: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

enum class Tab(val title: String) {
    Orders("Замовлення"), Shipments("Відвантаження"), Catalog("Каталог"), Cart("Кошик"), Reports("Звіти")
}

sealed interface Screen {
    data class OrderDetail(val id: String) : Screen
    data class ProductDetail(val id: String) : Screen
    data class Report(val type: ReportType) : Screen
    data object Checkout : Screen
    data object Account : Screen
}

data class Period(val from: LocalDate, val to: LocalDate) {
    val days get() = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1
    companion object { fun last(days: Long) = LocalDate.now().let { Period(it.minusDays(days - 1), it) } }
}

/** Список із дозавантаженням. */
class Feed<T> {
    val items = mutableStateListOf<T>()
    var total by mutableStateOf(0)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)
    var offset = 0
    var job: Job? = null
    val hasMore get() = loaded && offset < total
    fun reset() { job?.cancel(); items.clear(); total = 0; offset = 0; loading = false; error = null; loaded = false }
}

class OrdersState(kind: OrderKind?) {
    var kind by mutableStateOf(kind)
    var period by mutableStateOf(Period.last(30))
    var query by mutableStateOf("")
    val feed = Feed<Order>()
}

class ReportState {
    var period by mutableStateOf(Period.last(14))
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var html by mutableStateOf<String?>(null)
    var loadedAt by mutableStateOf(0L)
    var shown by mutableStateOf<Period?>(null)
}

class Directories(
    val targets: List<Target> = emptyList(), val addresses: List<Address> = emptyList(),
    val contacts: List<Contact> = emptyList(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    private val api = BrainApi(BuildConfig.API_URL) { store.credentials() }

    var login by mutableStateOf(store.credentials()?.login); private set
    var tab by mutableStateOf(Tab.Orders)
    val stack = mutableStateListOf<Screen>()
    var message by mutableStateOf<String?>(null)
    /** Триває дія, яку не можна запускати двічі. */
    var busy by mutableStateOf(false); private set

    val orders = OrdersState(null)
    val shipments = OrdersState(OrderKind.Reserved)
    val known = mutableStateMapOf<String, Order>()
    val names = mutableStateMapOf<String, ProductRef>()

    val cart = mutableStateListOf<CartItem>()
    var cartLoading by mutableStateOf(false)
    var cartError by mutableStateOf<String?>(null)
    var cartLoaded by mutableStateOf(false)

    var categories by mutableStateOf<List<Category>>(emptyList())
    var categoriesError by mutableStateOf<String?>(null)
    var categoriesLoading by mutableStateOf(false)
    val path = mutableStateListOf<Category>()
    var search by mutableStateOf("")
    var shownSearch by mutableStateOf("")
    val products = Feed<Product>()
    val details = mutableStateMapOf<String, Product>()
    var detailError by mutableStateOf<String?>(null)

    var dirs by mutableStateOf<Directories?>(null)
    var dirsError by mutableStateOf<String?>(null)
    var currencies by mutableStateOf<List<Currency>>(emptyList())
    val reports = mutableStateMapOf<ReportType, ReportState>()

    private val updater = Updater(app)
    var update by mutableStateOf<Release?>(null); private set
    var updateChecking by mutableStateOf(false); private set
    var updateProgress by mutableStateOf<Float?>(null); private set
    var updateError by mutableStateOf<String?>(null); private set
    /** Перевірку вже зроблено й новішої версії немає. */
    var upToDate by mutableStateOf(false); private set
    var updateBannerHidden by mutableStateOf(false)
    private var updateFile: File? = null
    private var downloadJob: Job? = null

    init { checkUpdates(manual = false) }

    private suspend fun <T> attempt(onError: (String) -> Unit, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 6 і 58 — неправильні дані входу, 7 — користувача заблоковано.
        if (e is ApiException && e.code in setOf(6, 7, 58) && login != null) {
            signedOut("Brain не прийняв збережений пароль. Увійдіть ще раз.")
        } else onError(e.userText())
        null
    }

    private fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try { attempt({ message = it }) { block() } } finally { busy = false }
        }
    }

    fun open(s: Screen) { stack.add(s) }
    fun back() { stack.removeLastOrNull() }

    // Вхід

    var loginError by mutableStateOf<String?>(null)

    fun signIn(user: String, password: String) {
        if (busy) return
        busy = true; loginError = null
        viewModelScope.launch {
            try {
                attempt({ loginError = it }) {
                    val c = Credentials(user.trim(), md5(password))
                    api.login(c)
                    withContext(Dispatchers.IO) { store.saveCredentials(c) }
                    login = c.login
                }
            } finally { busy = false }
        }
    }

    fun signOut() {
        viewModelScope.launch { api.logout() }
        signedOut(null)
    }

    private fun signedOut(reason: String?) {
        api.forgetSession()
        store.wipe()
        login = null; loginError = reason
        stack.clear(); tab = Tab.Orders
        listOf(orders, shipments).forEach { it.feed.reset(); it.query = "" }
        products.reset(); known.clear(); names.clear(); details.clear(); reports.clear(); path.clear()
        cart.clear(); cartLoaded = false; categories = emptyList(); dirs = null; currencies = emptyList()
        search = ""; shownSearch = ""
    }

    // Замовлення

    fun loadOrders(s: OrdersState, reset: Boolean) {
        val f = s.feed
        if (reset) f.job?.cancel() else if (f.loading) return
        f.loading = true; f.error = null
        f.job = viewModelScope.launch {
            val page = attempt({ f.error = it }) {
                val start = if (reset) 0 else f.offset
                api.orders(s.kind?.api, s.period.from.format(apiDate), s.period.to.format(apiDate),
                    PAGE, start, s.query.trim().ifEmpty { null })
            }
            if (page != null) {
                if (reset) { f.items.clear(); f.offset = 0 }
                f.offset += page.list.size
                f.total = if (page.list.isEmpty()) f.offset else page.total
                val have = f.items.mapTo(HashSet()) { it.id }
                f.items.addAll(page.list.filter { it.id !in have })
                page.list.forEach { known[it.id] = it }
                f.loaded = true
            }
            f.loading = false
        }
    }

    /** Після зміни перечитуємо обидва списки: замовлення могло перейти з одного в інший. */
    private fun ordersChanged() {
        loadOrders(orders, true)
        if (shipments.feed.loaded) loadOrders(shipments, true)
    }

    private suspend fun refreshOrder(id: String) {
        val added = known[id]?.added?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val from = added ?: LocalDate.now().minusDays(90)
        api.orders(null, from.format(apiDate), LocalDate.now().format(apiDate), PAGE, 0, id)
            .list.firstOrNull { it.id == id }?.let { known[id] = it }
    }

    fun loadOrder(id: String) {
        viewModelScope.launch {
            if (known[id] == null) attempt({ message = it }) { refreshOrder(id) }
            known[id]?.items?.forEach { resolveName(it.productId) }
        }
        loadDirs()
    }

    private val resolving = mutableSetOf<String>()

    /** Замовлення й кошик не містять назв товарів, тому беремо їх із кешу або з картки товару. */
    private suspend fun resolveName(id: String) {
        if (names[id] != null || !resolving.add(id)) return
        try {
            store.productRef(id)?.let { names[id] = it; return }
            attempt({}) { api.product(id) }?.let { store.remember(listOf(it)); names[id] = ProductRef(id, it.code, it.name) }
        } finally { resolving.remove(id) }
    }

    fun reserve(o: Order, date: LocalDate?) = action {
        val actual = api.reserve(o.id, date?.format(apiDate))
        message = "Замовлення ${o.id} заброньовано" + if (actual.isNotBlank()) " до $actual" else ""
        afterOrderChange(o.id)
    }

    fun ship(o: Order, dateTime: String?, accounting: Boolean?) = action {
        api.ship(o.id, dateTime, accounting)
        message = "Замовлення ${o.id} передано на відвантаження"
        afterOrderChange(o.id)
    }

    fun close(o: Order) = action {
        api.close(o.id)
        message = "Замовлення ${o.id} закрито"
        afterOrderChange(o.id)
    }

    private suspend fun afterOrderChange(id: String) {
        // Дію вже виконано, тож помилка оновлення не має виглядати як помилка дії.
        attempt({ message = "Дію виконано, але оновити дані не вдалося. $it" }) { refreshOrder(id) }
        ordersChanged()
    }

    // Каталог

    fun loadCategories() {
        if (categories.isNotEmpty() || categoriesLoading) return
        categoriesLoading = true; categoriesError = null
        viewModelScope.launch {
            attempt({ categoriesError = it }) { api.categories() }?.let { categories = it }
            categoriesLoading = false
        }
    }

    fun openCategory(c: Category) {
        path.add(c); clearSearch()
        if (categories.none { it.parent == c.id }) loadProducts(true) else products.reset()
    }

    fun categoryUp() {
        path.removeLastOrNull(); clearSearch(); products.reset()
    }

    fun clearSearch() { search = ""; shownSearch = ""; products.reset() }

    fun runSearch() {
        shownSearch = search.trim()
        if (shownSearch.isEmpty()) {
            products.reset()
            path.lastOrNull()?.let { c -> if (categories.none { it.parent == c.id }) loadProducts(true) }
        } else loadProducts(true)
    }

    fun showAllInCategory() = loadProducts(true)

    fun loadProducts(reset: Boolean) {
        val f = products
        if (reset) f.reset() else if (f.loading) return
        f.loading = true; f.error = null
        val q = shownSearch
        val category = path.lastOrNull()?.productsId ?: ROOT_CATEGORY
        f.job = viewModelScope.launch {
            val page = attempt({ f.error = it }) {
                if (CODE.matches(q)) {
                    try { ProductPage(listOf(api.productByCode(q.uppercase())), 1) }
                    catch (e: ApiException) { if (e.code in NOT_FOUND) ProductPage(emptyList(), 0) else throw e }
                } else api.products(category, q, PAGE, f.offset)
            }
            if (page != null) {
                f.offset += page.list.size
                f.total = if (page.list.isEmpty()) f.offset else page.total
                val have = f.items.mapTo(HashSet()) { it.id }
                f.items.addAll(page.list.filter { it.id !in have })
                rememberNames(page.list)
                f.loaded = true
            }
            f.loading = false
        }
    }

    private fun rememberNames(list: List<Product>) {
        store.remember(list)
        list.forEach { names[it.id] = ProductRef(it.id, it.code, it.name) }
    }

    fun loadProduct(id: String) {
        detailError = null
        viewModelScope.launch {
            attempt({ detailError = it }) { api.product(id) }?.let { details[id] = it; rememberNames(listOf(it)) }
        }
        if (!cartLoaded) loadCart()
    }

    // Кошик

    fun loadCart() {
        if (cartLoading) return
        cartLoading = true; cartError = null
        viewModelScope.launch {
            attempt({ cartError = it }) { refreshCart() }
            cartLoading = false
            cart.toList().forEach { resolveName(it.productId) }
        }
    }

    private suspend fun refreshCart() {
        val fresh = api.cart()
        cart.clear(); cart.addAll(fresh); cartLoaded = true
    }

    fun addToCart(p: Product, quantity: Int) = action {
        // Кошик спільний із сайтом, а API задає кількість абсолютно, тому спершу читаємо поточний стан.
        refreshCart()
        val current = cart.firstOrNull { it.productId == p.id }
        val total = (current?.quantity ?: 0) + quantity
        api.setCart(p.id, total, current?.comment.orEmpty())
        message = if (current == null) "Додано в кошик: $quantity шт." else "У кошику тепер $total шт."
        refreshCart()
    }

    fun setQuantity(item: CartItem, quantity: Int) = action {
        if (quantity <= 0) api.removeFromCart(item.productId) else api.setCart(item.productId, quantity, item.comment)
        refreshCart()
    }

    fun clearCart() = action { api.clearCart(); refreshCart() }

    fun loadDirs() {
        if (dirs != null) return
        dirsError = null
        viewModelScope.launch {
            attempt({ dirsError = it }) { Directories(api.targets(), api.addresses(), api.contacts()) }?.let { dirs = it }
        }
    }

    fun checkout(currency: String, target: Target, address: Address?, contact: Contact?, comment: String) = action {
        val id = api.putOrder(currency, target.id, address?.id, contact?.id, comment)
        store.put("currency", currency); store.put("target", target.id)
        store.put("address", address?.id); store.put("contact", contact?.id)
        message = if (id.isNotBlank()) "Створено замовлення $id" else "Замовлення створено"
        back(); tab = Tab.Orders
        orders.kind = null; orders.query = ""; orders.period = Period.last(30)
        attempt({}) { refreshCart() }
        if (id.isNotBlank()) {
            attempt({}) { refreshOrder(id) }
            if (known[id] != null) open(Screen.OrderDetail(id))
        }
        ordersChanged()
    }

    fun loadCurrencies() {
        viewModelScope.launch { attempt({}) { api.currencies() }?.let { currencies = it } }
    }

    // Звіти. Brain приймає один запит на тип раз на 5 хвилин, тому результат зберігаємо на диску.

    private fun file(type: ReportType, p: Period, ext: String) =
        File(store.reportsDir, "${type.api}_${p.from.format(apiDate)}-${p.to.format(apiDate)}.$ext")

    fun report(type: ReportType) = reports.getOrPut(type) { ReportState() }

    /** Показує збережений звіт за обраний період, не витрачаючи ліміт запитів. */
    fun openSaved(type: ReportType) {
        val s = report(type)
        s.error = null
        val f = file(type, s.period, "html")
        if (f.exists()) loadReport(type, false) else { s.html = null; s.shown = null }
    }

    fun loadReport(type: ReportType, force: Boolean) {
        val s = report(type)
        if (s.loading) return
        val p = s.period
        s.loading = true; s.error = null
        viewModelScope.launch {
            val f = file(type, p, "html")
            attempt({ s.error = it }) {
                val cached = withContext(Dispatchers.IO) { if (!force && f.exists()) f.readText() else null }
                val html = cached ?: api.reportHtml(type, p.from.format(apiDate), p.to.format(apiDate)).also {
                    withContext(Dispatchers.IO) { f.writeText(it) }
                }
                s.html = html; s.loadedAt = f.lastModified(); s.shown = p
            }
            s.loading = false
        }
    }

    fun exportXls(type: ReportType, onReady: (File) -> Unit) {
        val p = report(type).period
        action {
            val f = file(type, p, "xls")
            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 300_000) {
                val bytes = api.reportXls(type, p.from.format(apiDate), p.to.format(apiDate))
                withContext(Dispatchers.IO) { f.writeBytes(bytes) }
            }
            onReady(f)
        }
    }

    // Оновлення додатка

    fun checkUpdates(manual: Boolean) {
        if (updateChecking || downloadJob?.isActive == true) return
        updateChecking = true; updateError = null
        viewModelScope.launch {
            try {
                val r = updater.check()
                if (r?.version != update?.version) updateFile = null
                update = r; upToDate = r == null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Автоматична перевірка мовчить: без інтернету додаток має просто працювати.
                if (manual) updateError = e.updateText()
            } finally { updateChecking = false }
        }
    }

    fun installUpdate() {
        val r = update ?: return
        updateFile?.takeIf { it.exists() }?.let { startInstall(it); return }
        if (downloadJob?.isActive == true) return
        updateError = null; updateProgress = 0f
        downloadJob = viewModelScope.launch {
            try {
                val f = updater.download(r) { updateProgress = it }
                updateFile = f
                startInstall(f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateError = e.updateText()
            } finally { updateProgress = null }
        }
    }

    private fun startInstall(f: File) {
        if (updater.canInstall()) updater.install(f) else {
            message = "Дозвольте встановлення з цього додатка, поверніться і натисніть «Встановити» ще раз"
            updater.openInstallPermission()
        }
    }

    private fun Throwable.updateText() =
        if (this is UpdateException) message.orEmpty() else "Не вдалося зв'язатися з GitHub. Перевірте інтернет."

    private companion object {
        const val PAGE = 50
        const val ROOT_CATEGORY = "1" // батько всіх категорій верхнього рівня
        val CODE = Regex("(?i)[A-Z]{1,2}\\d{6,8}")
        val NOT_FOUND = setOf(23, 32, 53)
    }
}
