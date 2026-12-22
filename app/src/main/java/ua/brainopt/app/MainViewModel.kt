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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

val apiDate: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

enum class Tab(val title: String) {
    Home("Головна"), Orders("Замовлення"), Shipments("Відвантаження"), Catalog("Каталог"), Reports("Звіти")
}

sealed interface Screen {
    data class OrderDetail(val id: String) : Screen
    data class ReportOrderDetail(val number: String) : Screen
    data class ProductDetail(val id: String) : Screen
    /** filter: які документи картки клієнта показати одразу. */
    data class Report(val type: ReportType, val filter: CardFilter = CardFilter.All) : Screen
    data class Site(val journal: Boolean) : Screen
    data object Cart : Screen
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
    /** Фільтр замовлень зі звіту: true — є що відвантажити, false — усе видано, null — усі. */
    var pending by mutableStateOf(if (kind == null) null else true)
}

/** Замовлення зі звіту «Замовлення (логістика)» на випадок, коли Brain не дає списку замовлень. */
class LogisticsState {
    var orders by mutableStateOf<List<ReportOrder>?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** Звіт отримано, але розібрати його не вдалося. */
    var unreadable by mutableStateOf(false)
    var loadedAt by mutableStateOf(0L)
    var shown by mutableStateOf<Period?>(null)
    var job: Job? = null
    fun reset() { job?.cancel(); orders = null; loading = false; error = null; unreadable = false; loadedAt = 0; shown = null }
}

/** Картка клієнта на головному екрані: завжди за останні 30 днів, хоч який період обрано в самому звіті. */
class HomeState {
    var card by mutableStateOf<CustomerCard?>(null)
    var shown by mutableStateOf<Period?>(null)
    var loadedAt by mutableStateOf(0L)
    var fromSite by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** Свіжу картку можна взяти лише із сайту, а на сайт треба ввійти. */
    var needSite by mutableStateOf(false)
    /** Звіт отримано, але розібрати його не вдалося. */
    var unreadable by mutableStateOf(false)
    var job: Job? = null
    fun reset() {
        job?.cancel(); card = null; shown = null; loadedAt = 0; fromSite = false; loading = false; error = null; needSite = false; unreadable = false
    }
}

class ReportState(days: Long = 14) {
    var period by mutableStateOf(Period.last(days))
    /** Показаний звіт узято із сайту Brain, бо через API Brain його не дає. */
    var fromSite by mutableStateOf(false)
    /** Звіт можна взяти лише із сайту, а на сайт треба ввійти. */
    var needSite by mutableStateOf(false)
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
    var tab by mutableStateOf(Tab.Home)
    val stack = mutableStateListOf<Screen>()
    var message by mutableStateOf<String?>(null)
    /** Триває дія, яку не можна запускати двічі. */
    var busy by mutableStateOf(false); private set

    val orders = OrdersState(null)
    val shipments = OrdersState(OrderKind.Reserved)
    /** Brain відповів помилкою 34 на список замовлень: показуємо замовлення зі звіту, лише для перегляду. */
    var ordersDenied by mutableStateOf(false); private set
    val logistics = LogisticsState()
    val home = HomeState()
    private val site = SiteReader(app)
    /** Користувач увійшов на сайт, тож за помилки 34 замовлення читаємо звідти. */
    var siteOn by mutableStateOf(store.get("site") != null); private set
    val fromSite get() = ordersDenied && siteOn
    /**
     * Валюта картки з останнього звіту того самого типу, де її було видно: у короткому періоді може не бути перерахунків.
     * Окремо для кожного типу, бо комісійний договір може бути в іншій валюті.
     */
    private val cardForeign = mutableStateMapOf<ReportType, Boolean>()
    fun cardForeign(type: ReportType) = cardForeign[type] ?: (store.get("cardForeign.${type.api}") != null)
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
    /** Звіти, на які API відповіло помилкою 34: до кінця сеансу беремо їх одразу із сайту. */
    private val deniedReports = HashSet<ReportType>()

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

    init {
        checkUpdates(manual = false)
        // Версії до 1.3 не вміли прочитати відповідь Brain і зберігали замість звіту порожній файл.
        // Головний екран щодня зберігає картку клієнта, тому старі звіти прибираємо.
        val old = System.currentTimeMillis() - 60 * 86_400_000L
        store.reportsDir.listFiles()?.forEach { if (it.length() == 0L || it.lastModified() < old) it.delete() }
    }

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
    fun show(t: Tab) { stack.clear(); tab = t }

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
        site.stop(); Site.signOut(); siteOn = false
        login = null; loginError = reason
        show(Tab.Home); home.reset()
        listOf(orders, shipments).forEach { it.feed.reset(); it.query = "" }
        logistics.reset(); ordersDenied = false
        products.reset(); known.clear(); names.clear(); details.clear(); reports.clear(); deniedReports.clear(); downloads.clear(); path.clear()
        cart.clear(); cartLoaded = false; categories = emptyList(); dirs = null; currencies = emptyList()
        search = ""; shownSearch = ""; cardForeign.clear()
    }

    fun knowCardCurrency(type: ReportType, foreign: Boolean) {
        if (cardForeign[type] == foreign) return
        cardForeign[type] = foreign; store.put("cardForeign.${type.api}", if (foreign) "1" else null)
    }

    // Замовлення

    /** recheck: спершу ще раз спитати API, чи Brain уже відкрив список. */
    fun loadOrders(s: OrdersState, reset: Boolean, recheck: Boolean = false) {
        val f = s.feed
        if (reset) f.job?.cancel() else if (f.loading) return
        f.loading = true; f.error = null
        f.job = viewModelScope.launch {
            // Під час оновлення старий список лишається на екрані, тож помилку в його кінці не було б видно.
            val page = attempt({ if (reset && f.items.isNotEmpty()) message = it else f.error = it }) {
                val start = if (reset) 0 else f.offset
                // У режимі звіту в полі пошуку може бути назва товару, а звичайний список шукає лише за номером.
                val number = if (ordersDenied && !siteOn) null else s.query.trim().ifEmpty { null }
                if (fromSite && !recheck) return@attempt siteOrders(s.kind, s.period, start, number)
                try {
                    api.orders(s.kind?.api, s.period.from.format(apiDate), s.period.to.format(apiDate), PAGE, start, number).also {
                        if (ordersDenied) {
                            if (!siteOn) { orders.query = ""; shipments.query = "" }
                            ordersDenied = false
                            listOf(orders, shipments).filter { it !== s }.forEach { it.feed.reset() }
                        }
                    }
                } catch (e: ApiException) {
                    if (e.code != NO_RIGHTS) throw e
                    ordersDenied = true
                    if (siteOn) siteOrders(s.kind, s.period, start, number) else null
                }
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

    private suspend fun siteOrders(kind: OrderKind?, p: Period, offset: Int, number: String?): OrderPage? = try {
        SiteOrders.parse(site.read(SiteOrders.path(kind, p, offset, number)), offset)
    } catch (e: SiteLoginException) {
        if (siteOn) message = "Сайт Brain просить увійти ще раз. Поки що показуємо замовлення зі звіту."
        siteOn = false; store.put("site", null)
        null
    }

    /** Користувач увійшов на сайт у вікні додатка. */
    fun siteConnected(close: Boolean) {
        if (login == null) return
        if (!siteOn) {
            android.webkit.CookieManager.getInstance().flush()
            store.put("site", "1"); siteOn = true
            listOf(orders, shipments).forEach { it.feed.reset(); it.query = "" }
        }
        if (close && stack.lastOrNull() is Screen.Site) back()
    }

    /** На сайті користувач міг щось змінити. */
    fun siteClosed() {
        if (!fromSite) return
        (stack.lastOrNull() as? Screen.OrderDetail)?.let { screen ->
            viewModelScope.launch { attempt({ message = "Не вдалося оновити замовлення. $it" }) { refreshOrder(screen.id) } }
        }
        listOf(orders, shipments).filter { it.feed.loaded }.forEach { loadOrders(it, true) }
    }

    fun siteSignOut() {
        listOf(orders, shipments).forEach { it.feed.reset() }
        site.stop(); Site.signOut()
        siteOn = false; store.put("site", null)
    }

    override fun onCleared() = site.close()

    /**
     * Завантажує звіт одразу за 90 днів, а коротші періоди відбираємо на телефоні: Brain віддає звіт раз на 5 хвилин.
     * Спершу показуємо збережений на диску.
     */
    fun loadLogistics(period: Period, refresh: Boolean) {
        val l = logistics
        val p = Period.last(90).let { if (period.from >= it.from) it else period }
        if (l.shown == p && (l.loading || !refresh)) return
        if (l.shown == p && isFresh(l.loadedAt)) {
            message = "Дані щойно оновлено. Brain віддає цей звіт раз на 5 хвилин."
            return
        }
        l.job?.cancel()
        l.loading = true; l.error = null
        if (l.shown != p) { l.orders = null; l.unreadable = false; l.shown = p; l.loadedAt = 0 }
        l.job = viewModelScope.launch {
            val f = file(ReportType.Logistics, p, "html")
            suspend fun show() {
                val parsed = withContext(Dispatchers.Default) { runCatching { LogisticsReport.parse(f.readText()) }.getOrNull() }
                l.orders = parsed; l.unreadable = parsed == null; l.loadedAt = f.lastModified()
            }
            // Свіжіший файл міг з'явитися і з екрана звітів.
            if (f.lastModified() > l.loadedAt) show()
            if (!isFresh(f.lastModified())) attempt({ l.error = it }) {
                downloadReport(ReportType.Logistics, p)
                show()
            }
            l.loading = false
        }
    }

    private fun isFresh(time: Long) = System.currentTimeMillis() - time < 300_000

    /** Оновлення в режимі звіту: спершу перевіряємо, чи не відкрив Brain звичайний список. */
    fun retryOrders(s: OrdersState) {
        if (s.feed.loading) return
        loadOrders(s, true)
        viewModelScope.launch {
            s.feed.job?.join()
            if (ordersDenied && !siteOn) loadLogistics(s.period, true)
        }
    }

    /** Відкриває повний звіт за той самий період, щоб не витрачати ще один запит. */
    fun openLogisticsReport() {
        val r = report(ReportType.Logistics)
        logistics.shown?.takeIf { !r.loading }?.let { r.period = it; openSaved(ReportType.Logistics) }
        open(Screen.Report(ReportType.Logistics))
    }

    fun openProductByCode(code: String) = action {
        val p = api.productByCode(code)
        details[p.id] = p; rememberNames(listOf(p))
        open(Screen.ProductDetail(p.id))
    }

    /** Після зміни перечитуємо обидва списки: замовлення могло перейти з одного в інший. */
    private fun ordersChanged() {
        loadOrders(orders, true)
        if (shipments.feed.loaded) loadOrders(shipments, true)
        if (ordersDenied && !siteOn && !isFresh(logistics.loadedAt)) loadLogistics(orders.period, true)
    }

    /** since: коли замовлення створено, якщо це відомо з іншого джерела. Замовлення можуть відкрити й до того, як завантажено список. */
    private suspend fun refreshOrder(id: String, since: LocalDate? = null) {
        val added = known[id]?.added?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val from = added ?: since?.minusDays(1) ?: LocalDate.now().minusDays(90)
        val page = if (fromSite) siteOrders(null, Period(from, LocalDate.now()), 0, id) else try {
            api.orders(null, from.format(apiDate), LocalDate.now().format(apiDate), PAGE, 0, id)
        } catch (e: ApiException) {
            if (e.code != NO_RIGHTS) throw e
            ordersDenied = true
            if (!siteOn) throw e
            siteOrders(null, Period(from, LocalDate.now()), 0, id)
        }
        page?.list?.firstOrNull { it.id == id }?.let { known[id] = it }
    }

    /** Замовлення з картки клієнта: у документах номер має вигляд 40-26000000, а в журналі це замовлення 26000000. */
    fun openCardOrder(number: String, created: String) {
        val id = number.substringAfterLast('-')
        if (id.isEmpty() || !id.all(Char::isDigit)) return
        if (known[id] != null) { open(Screen.OrderDetail(id)); return }
        if (ordersDenied && !siteOn) { message = ORDER_ON_SITE; return }
        action {
            val hadSite = siteOn
            try { refreshOrder(id, runCatching { LocalDate.parse(created.take(10), apiDate) }.getOrNull()) }
            catch (e: ApiException) { if (e.code == NO_RIGHTS && !siteOn) { message = ORDER_ON_SITE; return@action } else throw e }
            when {
                known[id] != null -> open(Screen.OrderDetail(id))
                // Сеанс на сайті скінчився, і про це вже сказано: не підміняємо те повідомлення.
                hadSite && !siteOn -> Unit
                else -> message = "$number не знайдено в журналі замовлень"
            }
        }
    }

    fun loadOrder(id: String) {
        viewModelScope.launch {
            if (known[id] == null) attempt({ message = it }) { refreshOrder(id) }
            known[id]?.items?.filter { it.name.isBlank() }?.forEach { resolveName(it.productId) }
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
        show(Tab.Orders)
        orders.kind = null; orders.pending = null; orders.query = ""; orders.period = Period.last(30)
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

    fun report(type: ReportType) = reports.getOrPut(type) { ReportState(if (type.card) HOME_DAYS else 14) }

    private val downloads = HashMap<ReportType, Mutex>()

    /** Збережений звіт і чи взято його із сайту. */
    private suspend fun saved(type: ReportType, p: Period): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        file(type, p, "html").readText() to file(type, p, "site").exists()
    }

    /**
     * Зберігає звіт, навіть якщо він уже не потрібен екрану: Brain цей запит порахував. Після виходу з облікового запису не зберігає.
     * Той самий звіт можуть одночасно просити головний екран і екран звіту, тож другий чекає й бере завантажене першим.
     */
    private suspend fun downloadReport(type: ReportType, p: Period): Pair<String, Boolean> {
        val user = login
        val asked = System.currentTimeMillis() / 1000 * 1000 // час файлу буває з точністю до секунди
        val lock = downloads.getOrPut(type) { Mutex() }
        val waited = lock.isLocked
        try {
            return withContext(NonCancellable) {
                lock.withLock {
                    if (login != user) throw CancellationException("Користувач вийшов, поки звіт чекав своєї черги")
                    if (waited && file(type, p, "html").lastModified() >= asked) return@withLock saved(type, p)
                    fetchReport(type, p).also { (html, viaSite) ->
                        if (login == user) withContext(Dispatchers.IO) {
                            // Позначка, що звіт узято із сайту: після перезапуску збережений звіт так і підписано.
                            file(type, p, "site").let { if (viaSite) it.writeText("site") else it.delete() }
                            file(type, p, "html").writeText(html)
                        }
                    }
                }
            }
        } finally { currentCoroutineContext().ensureActive() }
    }

    /** Картка для головного екрана: спершу збережена, потім свіжа. Без refresh не турбує Brain частіше ніж раз на 15 хвилин. */
    fun loadHome(refresh: Boolean) {
        val h = home
        if (h.loading) return
        val p = Period.last(HOME_DAYS)
        // Обмеження в 5 хвилин має лише API, сайт його не ставить.
        if (refresh && h.shown == p && !h.fromSite && isFresh(h.loadedAt)) {
            message = "Дані щойно оновлено. Brain віддає цей звіт раз на 5 хвилин."
            return
        }
        h.loading = true; h.error = null
        h.job = viewModelScope.launch {
            suspend fun show(period: Period) {
                val (html, viaSite) = saved(ReportType.ClientCard, period)
                val card = withContext(Dispatchers.Default) { runCatching { ClientCardReport.parse(html, period.to) }.getOrNull() }
                h.unreadable = card == null; h.needSite = false
                h.card = card; h.shown = period; h.fromSite = viaSite
                h.loadedAt = file(ReportType.ClientCard, period, "html").lastModified()
                card?.foreign?.let { knowCardCurrency(ReportType.ClientCard, it) }
            }
            // Свіжіший файл міг з'явитися і з екрана звіту.
            withContext(Dispatchers.IO) { savedHome() }?.let { (period, time) -> if (time > h.loadedAt) runCatching { show(period) } }
            // needSite: користувач щойно ввійшов саме заради свіжої картки, хоч наявна й не стара.
            if (refresh || h.needSite || h.shown != p || System.currentTimeMillis() - h.loadedAt > HOME_STALE) attempt({ h.error = it }) {
                try { downloadReport(ReportType.ClientCard, p) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    h.needSite = e is SiteLoginException
                    // Ліміт звіту вже витрачено на інший період: наявна картка годиться, а помилка тут лише лякала б.
                    if (h.needSite || !refresh && h.card != null && e is ApiException && e.code == TOO_OFTEN) return@attempt
                    throw e
                }
                show(p)
            }
            h.loading = false
        }
    }

    /** Остання збережена картка за 30 днів і коли її отримано. */
    private fun savedHome(): Pair<Period, Long>? = store.reportsDir.listFiles().orEmpty().mapNotNull { f ->
        val m = HOME_FILE.matchEntire(f.name) ?: return@mapNotNull null
        val p = runCatching { Period(LocalDate.parse(m.groupValues[1], apiDate), LocalDate.parse(m.groupValues[2], apiDate)) }.getOrNull()
        // Період із майбутнім кінцем могли вибрати в самому звіті: він довго здавався б найновішим.
        p?.takeIf { it.days == HOME_DAYS && !it.to.isAfter(LocalDate.now()) }?.let { it to f.lastModified() }
    }.maxWithOrNull(compareBy({ it.first.to }, { it.second }))

    /** Відкриває картку клієнта з головного екрана без нового запиту. Якщо там ще вчорашня, «Оновити» візьме вже сьогоднішню. */
    fun openCard(filter: CardFilter = CardFilter.All) {
        val r = report(ReportType.ClientCard)
        home.shown?.takeIf { !r.loading }?.let { r.period = it; openSaved(ReportType.ClientCard); r.period = Period.last(HOME_DAYS) }
        open(Screen.Report(ReportType.ClientCard, filter))
    }

    /**
     * Спершу API. Якщо Brain цей звіт через API не дає (помилка 34), читаємо той самий звіт на сайті, куди користувач
     * увійшов сам. Якщо не ввійшов, SiteLoginException: екран запропонує ввійти. Друге значення: звіт узято із сайту.
     */
    private suspend fun fetchReport(type: ReportType, p: Period): Pair<String, Boolean> {
        if (type !in deniedReports) try {
            return api.reportHtml(type, p.from.format(apiDate), p.to.format(apiDate)) to false
        } catch (e: ApiException) {
            if (e.code != NO_RIGHTS || !type.site) throw e
            deniedReports += type
        }
        if (!siteOn) throw SiteLoginException()
        try {
            return SiteReports.parse(site.read(SiteReports.path(type, p))) to true
        } catch (e: SiteLoginException) {
            siteOn = false; store.put("site", null)
            throw e
        }
    }

    /** Показує збережений звіт за обраний період, не витрачаючи ліміт запитів. */
    fun openSaved(type: ReportType) {
        val s = report(type)
        s.error = null; s.needSite = false
        val f = file(type, s.period, "html")
        if (f.exists()) loadReport(type, false) else { s.html = null; s.shown = null }
    }

    fun loadReport(type: ReportType, force: Boolean) {
        val s = report(type)
        if (s.loading) return
        val p = s.period
        s.loading = true; s.error = null; s.needSite = false
        viewModelScope.launch {
            val f = file(type, p, "html")
            attempt({ s.error = it }) {
                val cached = if (!force && f.exists()) saved(type, p) else null
                val (html, viaSite) = cached ?: try { downloadReport(type, p) } catch (e: SiteLoginException) { s.needSite = true; throw e }
                s.html = html; s.loadedAt = f.lastModified(); s.shown = p; s.fromSite = viaSite
            }
            s.loading = false
        }
    }

    fun exportXls(type: ReportType, onReady: (File) -> Unit) {
        val p = report(type).period
        if (type in deniedReports) { message = EXCEL_ON_SITE; return }
        action {
            val f = file(type, p, "xls")
            if (!f.exists() || !isFresh(f.lastModified())) {
                val bytes = try {
                    api.reportXls(type, p.from.format(apiDate), p.to.format(apiDate))
                } catch (e: ApiException) {
                    if (e.code != NO_RIGHTS || !type.site) throw e
                    deniedReports += type; message = EXCEL_ON_SITE
                    return@action
                }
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
        const val NO_RIGHTS = 34
        const val TOO_OFTEN = 54
        const val HOME_DAYS = 30L
        const val HOME_STALE = 15 * 60_000L
        val HOME_FILE = Regex("""client_card_(\d{2}\.\d{2}\.\d{4})-(\d{2}\.\d{2}\.\d{4})\.html""")
        const val ORDER_ON_SITE = "Щоб відкрити замовлення, увійдіть на сайт Brain: «Обліковий запис» → «Увійти на сайт»."
        const val EXCEL_ON_SITE = "Файл Excel цього звіту Brain через API не дає. Його можна завантажити на сайті Brain: розділ «Звіти», значок Excel біля звіту."
        const val ROOT_CATEGORY = "1" // батько всіх категорій верхнього рівня
        val CODE = Regex("(?i)[A-Z]{1,2}\\d{6,8}")
        val NOT_FOUND = setOf(23, 32, 53)
    }
}
