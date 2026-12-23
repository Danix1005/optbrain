package ua.brainopt.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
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
    /** Вибрано «N днів», а не дати. На рівність не впливає: за ті самі дати й дані ті самі. */
    var rolling = false; private set
    /** Додаток може не закриватися кілька днів, а «30 днів» мають закінчуватися сьогодні, а не тоді, коли їх вибрали. */
    fun current(today: LocalDate = LocalDate.now()) = if (rolling) last(days, today) else this
    companion object {
        fun last(days: Long, today: LocalDate = LocalDate.now()) = Period(today.minusDays(days - 1), today).apply { rolling = true }
    }
}

/** Звичайний стан не помітив би, що замість вибраних у календарі дат натиснули «30 днів» із тими самими датами. */
private fun periodState(days: Long) = mutableStateOf(Period.last(days), referentialEqualityPolicy())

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
    var period by periodState(30)
    var query by mutableStateOf("")
    val feed = Feed<Order>()
    /** Скільки з перших у списку прийшло окремим запитом: на місце в решті сторінок вони не впливають. */
    var quotations = 0
    var loadedAt = 0L
    /** За який період список на екрані: якщо оновити не вдалося, він відстає від вибраного. */
    var shown: Period? = null
    /** Список на екрані знайдено за номером, без огляду на вибрані тип і період. */
    var number by mutableStateOf<String?>(null)
    val byNumber get() = number != null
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
    var period by periodState(days)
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
    /** Те, що не можна проґавити: незрозумілий чи неповний результат дії над замовленням. Лишається, поки користувач не прочитає. */
    var notice by mutableStateOf<String?>(null); private set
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
    var orderLoading by mutableStateOf(false); private set
    val names = mutableStateMapOf<String, ProductRef>()

    val cart = mutableStateListOf<CartItem>()
    var cartLoading by mutableStateOf(false)
    var cartError by mutableStateOf<String?>(null)
    var cartLoaded by mutableStateOf(false)
    /** Що поклав у кошик додаток: див. [OwnItem]. */
    private var own by mutableStateOf(OwnCart.read(store.get("cart")))
    /** Товари, які додаток сам повернув у кошик і про які користувач ще не сказав, чи вони потрібні. */
    val returned get() = own.filter { o -> o.back && cart.any { it.productId == o.id } }
    private var ordered by mutableStateOf(Ordered.read(store.get("ordered"), System.currentTimeMillis()))
    /** Уже замовлене з додатка, що знову з'явилося в кошику без нас або лишилося там, коли відповідь загубилася: див. [Ordered]. */
    val repeated get() = cart.filter { row -> row.productId in ordered && own.none { it.id == row.productId && !it.ask } }
    /**
     * Не наші товари, що були в кошику, коли відкрили вікно сайту. У цього вікна свій список, тож його сторінка їх затирає.
     * Самі їх не повертаємо, бо ними керує сайт в іншому браузері, але користувачеві про них кажемо.
     */
    private var others = emptyList<OwnItem>()
    private var othersUntil = 0L
    /** Товари, яких у кошику вже немає і які без дозволу користувача не повертаємо. */
    val cartMissing = mutableStateListOf<OwnItem>()
    private val cartLock = Mutex()
    /** Кошик, який користувач бачив, коли перейшов до оформлення. Лише його й замовляємо. */
    var agreed by mutableStateOf<List<CartItem>>(emptyList()); private set
    var form by mutableStateOf(CheckoutForm(store)); private set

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
    /** Коли API востаннє віддало звіт: наступний цього типу воно дасть лише за 5 хвилин. */
    private val reportAt = HashMap<ReportType, Long>()
    /** Звіт, файл Excel якого зараз завантажується. */
    var exporting by mutableStateOf<ReportType?>(null); private set
    private var exportJob: Job? = null

    private val updater = Updater(app)
    var update by mutableStateOf<Release?>(null); private set
    var updateChecking by mutableStateOf(false); private set
    var updateProgress by mutableStateOf<Float?>(null); private set
    var updateError by mutableStateOf<String?>(null); private set
    /** Перевірку вже зроблено й новішої версії немає. */
    var upToDate by mutableStateOf(false); private set
    var updateBannerHidden by mutableStateOf(false)
    /** Файл уже завантажено й перевірено, лишилося встановити. */
    var updateFile by mutableStateOf<File?>(null); private set
    private var updateCheckedAt = 0L
    private var downloadJob: Job? = null

    init {
        checkUpdates(manual = false)
        if (login != null) notice = store.get("unfinished") else store.put("unfinished", null)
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

    /** Результат дії, який не можна проґавити: покажемо й після перезапуску, якщо його не встигли прочитати. */
    private fun warn(text: String) { notice = text; store.put("unfinished", text) }
    fun noticeRead() { notice = null; store.put("unfinished", null) }

    fun open(s: Screen) {
        if (s is Screen.Site) {
            others = others.filter { o -> cartMissing.any { it.id == o.id } } +
                cart.filter { row -> own.none { it.id == row.productId } }.map { OwnItem(it.productId, it.quantity, it.comment, ask = true) }
            othersUntil = Long.MAX_VALUE
        }
        stack.add(s)
    }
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
                    // Кошик лишається тільки тому, кого Brain попросив увійти ще раз, наприклад після зміни пароля.
                    // В інших випадках тут могли лишитися товари попереднього користувача.
                    val same = store.get("cartUser") == md5(c.login)
                    own = if (same) OwnCart.read(store.get("cart")) else emptyList()
                    ordered = if (same) Ordered.read(store.get("ordered"), System.currentTimeMillis()) else emptyMap()
                    store.put("cart", OwnCart.write(own)); store.put("ordered", Ordered.write(ordered)); store.put("cartUser", null)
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
        api.forgetSession(); exportJob?.cancel()
        val user = login
        store.wipe()
        if (reason != null && user != null) {
            store.put("cart", OwnCart.write(own)); store.put("ordered", Ordered.write(ordered)); store.put("cartUser", md5(user))
        }
        site.stop(); Site.signOut(); siteOn = false
        login = null; loginError = reason
        show(Tab.Home); home.reset()
        listOf(orders, shipments).forEach { it.feed.reset(); it.query = "" }
        logistics.reset(); ordersDenied = false
        products.reset(); known.clear(); names.clear(); details.clear(); reports.clear(); deniedReports.clear(); reportAt.clear(); notice = null; downloads.clear(); path.clear()
        agreed = emptyList(); form = CheckoutForm(store)
        cart.clear(); cartLoaded = false; own = emptyList(); ordered = emptyMap(); others = emptyList(); cartMissing.clear()
        deliveryJob?.cancel(); deliveryQueue.clear(); delivery.clear(); sitePause = 0; doubtful = null; categories = emptyList(); dirs = null; currencies = emptyList()
        search = ""; shownSearch = ""; cardForeign.clear()
    }

    fun knowCardCurrency(type: ReportType, foreign: Boolean) {
        if (cardForeign[type] == foreign) return
        cardForeign[type] = foreign; store.put("cardForeign.${type.api}", if (foreign) "1" else null)
    }

    // Замовлення

    /** recheck: спершу ще раз спитати API, чи Brain уже відкрив список. quiet: на екрані важливіше повідомлення, тож не заміняти його помилкою. */
    fun loadOrders(s: OrdersState, reset: Boolean, recheck: Boolean = false, quiet: Boolean = false) {
        val f = s.feed
        if (reset) f.job?.cancel() else if (f.loading) return
        if (reset) s.period = s.period.current()
        f.loading = true; f.error = null
        val asked = s.query
        val wanted = s.period
        var number: String? = null
        f.job = viewModelScope.launch {
            // Під час оновлення старий список лишається на екрані, тож помилку в його кінці не було б видно.
            val page = attempt({ if (reset && f.items.isNotEmpty()) { if (!quiet) message = it } else f.error = it }) {
                val start = if (reset) 0 else f.offset
                // У режимі звіту в полі пошуку може бути назва товару, а звичайний список шукає лише за номером.
                // Наступні сторінки — за тим самим номером, що й перша, хоч би що тим часом набрали в полі.
                number = if (!reset) s.number else if (ordersDenied && !siteOn) null else orderNumber(asked).ifEmpty { null }
                // Хто шукає за номером, не мусить знати, коли й якого типу було замовлення.
                val kind = s.kind.takeIf { number == null }
                val period = if (number == null) s.period else SEARCH_PERIOD
                if (fromSite && !recheck) return@attempt siteOrders(kind, period, start, number, quiet)
                try {
                    val before = if (reset) 0 else s.quotations
                    val (from, to) = period.from.format(apiDate) to period.to.format(apiDate)
                    val list = api.orders(kind?.api, from, to, PAGE, start - before, number)
                    val more = if (reset && kind == OrderKind.Invoice) quotations(from, to) else emptyList()
                    OrderPage(list.list + more, list.total + before + more.size).also {
                        s.quotations = before + more.size
                        if (ordersDenied) {
                            if (!siteOn) { orders.query = ""; shipments.query = "" }
                            ordersDenied = false
                            // Доступ відкрили: замовлення із сайту не мають кнопок, а звіти знову можна питати в API.
                            known.values.removeAll { o -> o.site }; deniedReports.clear()
                            listOf(orders, shipments).filter { it !== s }.forEach { it.feed.reset() }
                        }
                    }
                } catch (e: ApiException) {
                    if (e.code != NO_RIGHTS) throw e
                    ordersDenied = true
                    if (siteOn) siteOrders(kind, period, start, number, quiet) else null
                }
            }
            if (page != null) {
                if (reset) { f.items.clear(); f.offset = 0; s.loadedAt = System.currentTimeMillis(); s.shown = wanted }
                f.offset += page.list.size
                f.total = if (page.list.isEmpty()) f.offset else page.total
                val have = f.items.mapTo(HashSet()) { it.id }
                f.items.addAll(page.list.filter { it.id !in have })
                if (s.quotations > 0) f.items.sortByDescending { it.id.toLongOrNull() ?: 0 }
                page.list.forEach { known[it.id] = it }
                f.loaded = true; s.number = number
            }
            f.loading = false
        }
    }

    /**
     * Екран знову видно. Список міг лишитися від учора чи від ранку, тож нових замовлень у ньому немає.
     * Лише за віком не оновлюємо довгий список, бо користувач загубив би в ньому місце, і сайт, бо він повільний.
     */
    fun renewOrders(s: OrdersState) {
        val f = s.feed
        if (ordersDenied && !siteOn) { s.period = s.period.current(); return }
        if (f.loading) return
        val typed = orderNumber(s.query).ifEmpty { null }
        // У полі вже інший номер, якого ще не шукали. А якщо номер стерли, то потрібен звичайний список.
        if (f.loaded && typed != null && typed != s.number) return
        val old = System.currentTimeMillis() - s.loadedAt > REPORT_GAP && f.offset - s.quotations <= PAGE && !fromSite
        if (!f.loaded || old || typed != s.number || s.shown != s.period.current()) loadOrders(s, true, quiet = busy)
    }

    fun clearOrderSearch() {
        orders.query = ""
        // Пошук міг ще не закінчитися: його відповідь лягла б під порожнє поле.
        if (orders.byNumber || orders.feed.loading) { orders.number = null; orders.feed.reset(); loadOrders(orders, true) }
    }

    /** Частину рахунків Brain вважає окремим типом і за type=invoice не віддає, хоч і називає їх так само. Їх небагато, тож беремо всі. */
    private suspend fun quotations(from: String, to: String): List<Order> {
        val all = ArrayList<Order>()
        do {
            val p = api.orders("quotation", from, to, 100, all.size, null)
            all += p.list
        } while (p.list.isNotEmpty() && all.size < p.total)
        return all
    }

    private suspend fun siteOrders(kind: OrderKind?, p: Period, offset: Int, number: String?, quiet: Boolean = false): OrderPage? = try {
        SiteOrders.parse(site.read(SiteOrders.path(kind, p, offset, number)), offset)
    } catch (e: SiteLoginException) {
        if (siteOn && !quiet) message = "Сайт Brain просить увійти ще раз. Поки що показуємо замовлення зі звіту."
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
    fun siteClosed(journal: Boolean) {
        // Сторінка сайту записує свій список поверх кошика не одразу, а за кілька секунд. Тому звіряємо кошик двічі.
        othersUntil = System.currentTimeMillis() + 60_000
        loadCart()
        viewModelScope.launch { delay(6_000); loadCart() }
        if (!journal) return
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

    private fun isFresh(time: Long) = System.currentTimeMillis() - time < REPORT_GAP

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
    private fun ordersChanged(quiet: Boolean = false) {
        loadOrders(orders, true, quiet = quiet)
        if (shipments.feed.loaded) loadOrders(shipments, true, quiet = quiet)
        if (ordersDenied && !siteOn && !isFresh(logistics.loadedAt)) loadLogistics(orders.period, true)
    }

    /**
     * Повертає, чи вдалося прочитати. За самим known цього не видно: незмінене замовлення лишається там тим самим об'єктом.
     * since: коли замовлення створено, якщо це відомо з іншого джерела. Замовлення можуть відкрити й до того, як завантажено список.
     */
    private suspend fun refreshOrder(id: String, since: LocalDate? = null): Boolean {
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
        known[id] = page?.list?.firstOrNull { it.id == id } ?: return false
        return true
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

    /** Копія зі списку могла застаріти, тому щоразу перечитуємо замовлення, а поки що показуємо її. refresh: користувач сам потягнув екран донизу. */
    fun loadOrder(id: String, refresh: Boolean = false) {
        viewModelScope.launch {
            val copy = known[id] != null
            // Під час дії замовлення перечитає вона сама. Сайт повільніший, тож без прохання його не турбуємо.
            if (!copy || refresh || !fromSite && !busy) {
                orderLoading = true
                try { attempt({ if (!copy || refresh) message = it }) { refreshOrder(id) } } finally { orderLoading = false }
            }
            resolveNames(known[id]?.items.orEmpty().filter { it.name.isBlank() }.map { it.productId })
        }
        loadDirs()
    }

    private val resolving = mutableSetOf<String>()

    /** Замовлення й кошик не містять назв товарів, тому беремо їх із пам'яті телефону, а решту питаємо одним запитом. */
    private suspend fun resolveNames(ids: List<String>) {
        val wanted = ids.distinct().filter { id -> names[id] == null && store.productRef(id)?.also { names[id] = it } == null && resolving.add(id) }
        try {
            wanted.chunked(50).forEach { part -> attempt({}) { api.contents(part) }?.let(::rememberNames) }
            wanted.filter { names[it] == null }.forEach { id -> attempt({}) { api.product(id) }?.let { rememberNames(listOf(it)) } }
        } finally { resolving -= wanted.toSet() }
    }

    fun reserve(o: Order, date: LocalDate) = change(o, Finish.Reserve(date)) { reserved(o.id, date) }

    fun ship(o: Order, at: LocalDateTime?, accounting: Boolean?) = change(o, Finish.Ship(at, accounting == true)) {
        api.ship(o.id, at?.format(shipTime), accounting)
        message = "Замовлення ${o.id} передано на відвантаження"
    }

    fun close(o: Order) = change(o) {
        api.close(o.id)
        message = "Замовлення ${o.id} закрито"
    }

    /** Бронює й каже, до якої дати: для деяких товарів Brain не зважає на вибрану. */
    private suspend fun reserved(id: String, date: LocalDate) {
        val actual = api.reserve(id, date.format(apiDate))
        if (actual.isBlank() || actual == date.format(apiDate)) message = "Замовлення $id заброньовано до ${date.format(apiDate)}"
        else warn("Brain забронював замовлення $id лише до $actual, а не до ${date.format(apiDate)}: у ньому є товар, який довше не бронюють.")
    }

    /**
     * Дія над замовленням з його картки. Перед нею перечитуємо замовлення: якщо воно вже не таке, як бачив користувач, нічого не робимо.
     * Дію не повторюємо. Чим би вона не скінчилася, показуємо справжній стан замовлення.
     */
    private fun change(o: Order, how: Finish? = null, act: suspend () -> Unit) = action {
        how?.expired(LocalDateTime.now())?.let { message = it; return@action }
        if (!refreshOrder(o.id)) { message = "Не вдалося перечитати замовлення ${o.id}, тому нічого не зроблено. Спробуйте ще раз."; return@action }
        if (known[o.id]?.same(o) != true) {
            message = "Замовлення ${o.id} змінилося, поки було відкрите. Перевірте його й повторіть."
            ordersChanged(quiet = true); return@action
        }
        val error = try { act(); null } catch (e: CancellationException) { throw e } catch (e: Exception) { e }
        val lost = "Brain не підтвердив дію над замовленням ${o.id}, але вона могла виконатися."
        val unknown = error != null && !error.surelyNotDone()
        if (unknown) warn("$lost Перевірте його стан, перш ніж повторювати.")
        else if (error != null) attempt({ message = it }) { throw error }
        if (login == null) return@action
        // Помилка оновлення не має виглядати як помилка дії.
        val read = attempt({ if (error == null) message = "Дію виконано, але оновити дані не вдалося. $it" }) { refreshOrder(o.id) } == true
        if (unknown && !read && login != null) warn("$lost Оновити його не вдалося: на екрані стан до цієї дії. Перевірте замовлення, перш ніж повторювати.")
        ordersChanged(quiet = true)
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
            attempt({ detailError = it }) { api.product(id) }?.let {
                details[id] = it; rememberNames(listOf(it))
                if (!siteOn) it.stock?.let { stock -> delivery[id] = stock }
            }
        }
        if (!cartLoaded) loadCart()
    }

    // Кошик

    fun loadCart() {
        if (cartLoading || login == null) return
        cartLoading = true; cartError = null
        viewModelScope.launch {
            attempt({ cartError = it }) { cartLock.withLock { tell(syncCart()) } }
            cartLoading = false
            loadDelivery(cart.map { it.productId })
            resolveNames(cart.map { it.productId } + cartMissing.map { it.id })
        }
    }

    private fun saveOrdered(items: Map<String, Long>) {
        if (ordered == items) return
        ordered = items; store.put("ordered", Ordered.write(items))
    }

    private fun saveOwn(items: List<OwnItem>) {
        if (own == items) return
        own = items; store.put("cart", OwnCart.write(items))
    }

    /**
     * Читає кошик Brain і повертає в нього наші товари, які звідти зникли. Викликати лише під cartLock, щоб не повернути
     * товар, який саме видаляють. written: товари, які додаток щойно записав. Результат: що довелося повернути.
     */
    private suspend fun syncCart(written: Set<String> = emptySet()): List<OwnItem> {
        val user = login
        val fresh = api.cart()
        if (login != user) return emptyList()
        saveOwn(OwnCart.matched(own, fresh, written))
        showCart(fresh)
        val lost = OwnCart.missing(own, fresh).filter { !it.ask }
        if (lost.isEmpty()) return lost
        val ids = lost.mapTo(HashSet()) { it.id }
        // Позначаємо ще до запиту: якщо зв'язок обірветься, товар уже може бути в кошику, а користувач про це не знатиме.
        saveOwn(own.map { if (it.id in ids) it.copy(back = true) else it })
        putBack(lost)
        val again = api.cart()
        if (login != user) return emptyList()
        val refused = OwnCart.missing(lost, again)
        saveOwn(OwnCart.matched(own, again, ids).map { o -> if (refused.any { it.id == o.id }) o.copy(ask = true, back = false) else o })
        showCart(again)
        return lost - refused.toSet()
    }

    private fun showCart(fresh: List<CartItem>) {
        cart.clear(); cart.addAll(fresh); cartLoaded = true
        val gone = OwnCart.missing(own + others.filter { o -> own.none { it.id == o.id } }, fresh)
        if (System.currentTimeMillis() > othersUntil) others = others.filter { it in gone }
        // Ті, що без ask, зараз повернемо самі.
        cartMissing.clear(); cartMissing.addAll(gone.filter { it.ask })
    }

    private suspend fun putBack(items: List<OwnItem>) {
        val user = login
        try {
            api.setCart(items)
        } catch (e: ApiException) {
            if (e.code <= 0 || e.code in NOT_ABOUT_ITEM) throw e
            // Через один відхилений товар Brain міг не прийняти весь перелік.
            if (items.size > 1) items.forEach { if (login == user) putBack(listOf(it)) }
        }
    }

    private fun tell(restored: List<OwnItem>) {
        if (restored.isEmpty()) return
        message = "Повернуто в кошик: ${titles(restored)}. Якщо ви це вже замовили на сайті чи з іншого телефона, приберіть."
    }

    private fun titles(items: List<OwnItem>) = items.joinToString(limit = 3, truncated = "ще ${items.size - 3}") { i ->
        names[i.id]?.name ?: cart.firstOrNull { it.productId == i.id }?.code ?: i.id
    }

    /** Записує кількість. Про свій товар пам'ятаємо ще до запиту: відповідь може загубитися, хоча Brain зміну виконав. */
    private suspend fun writeCart(id: String, quantity: Int, comment: String) {
        val before = own
        val mine = before.firstOrNull { it.id == id }
        // Товар, який потрапив у кошик без нас, своїм не вважаємо: після замовлення на сайті додаток повернув би його.
        val ours = mine != null || cart.none { it.productId == id }
        val item = OwnItem(id, quantity, comment, back = mine?.back == true)
        if (ours) saveOwn(own.filter { it.id != id } + item.copy(ask = true))
        try { api.setCart(listOf(item)) } catch (e: Exception) { if (e.surelyNotDone()) saveOwn(before); throw e }
        if (ours) { saveOwn(own.map { if (it.id == id) item else it }); saveOrdered(ordered - id) }
    }

    /** Користувач побачив, що додаток повернув ці товари, і хоче їх залишити. */
    fun keepReturned() {
        val ids = returned.mapTo(HashSet()) { it.id }
        saveOwn(own.map { if (it.id in ids) it.copy(back = false) else it })
    }

    /** Користувач справді хоче замовити ці товари ще раз. */
    fun keepRepeated() = saveOrdered(ordered - repeated.mapTo(HashSet()) { it.productId })

    // Термін доставки. Його дає лише сайт і по одному товару за запит, тому читаємо тільки для відкритого товару й кошика.

    val delivery = mutableStateMapOf<String, Delivery>()
    private val deliveryQueue = LinkedHashSet<String>()
    private var deliveryJob: Job? = null
    /** Сайт не відповів або попросив зачекати: до цього часу беремо дані API. */
    private var sitePause = 0L
    private val siteReady get() = siteOn && System.currentTimeMillis() > sitePause

    /** Свіже знання про доставку. Дані API замінюємо даними сайту, щойно він доступний. */
    private fun knownDelivery(id: String) = delivery[id]?.takeIf { it.fresh && (it is Delivery.Known || !siteReady) }

    /** first: користувач саме дивиться на цей товар, тож він не чекає на решту кошика. */
    fun loadDelivery(ids: List<String>, first: Boolean = false) {
        val wanted = ids.filter { knownDelivery(it) == null }
        wanted.forEach { if (delivery[it]?.fresh != true || siteReady) delivery[it] = Delivery.Loading }
        val rest = if (first) deliveryQueue.toList().also { deliveryQueue.clear() } else emptyList()
        deliveryQueue += wanted; deliveryQueue += rest
        if (deliveryJob?.isActive == true) return
        deliveryJob = viewModelScope.launch {
            while (true) {
                val id = deliveryQueue.firstOrNull() ?: break
                deliveryQueue -= id
                if (knownDelivery(id) != null) continue
                val paused = !siteReady
                readDelivery(id)
                if (!paused) delay(400)
            }
        }
    }

    fun retryDelivery(id: String) { sitePause = 0; delivery -= id; loadDelivery(listOf(id), first = true) }

    private suspend fun readDelivery(id: String): Delivery {
        val user = login
        var found: Delivery? = null
        if (siteReady) try {
            val text = site.read(SiteProducts.path(id))
            // Незрозуміла відповідь про один товар ще не означає, що сайт не працює.
            found = try { SiteProducts.parse(text) } catch (e: SiteException) { null }
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) pauseSite()
            throw e
        } catch (e: SiteLoginException) {
            if (login == user) {
                if (siteOn) message = "Сайт Brain просить увійти ще раз. Без цього термін доставки не видно."
                siteOn = false; store.put("site", null)
            }
        } catch (e: Exception) {
            // Нижче беремо хоча б наявність на складах.
            pauseSite()
        }
        if (found == null && login == user) found = attempt({}) { api.product(id) }?.stock
        // Застарілий термін гірший за чесне «невідомо».
        return (found ?: Delivery.Failed).also { if (login == user) delivery[id] = it }
    }

    private fun pauseSite() { sitePause = System.currentTimeMillis() + 90_000 }

    /** Додати товар, якого за даними API немає на складах: потрібна згода користувача. */
    var doubtful by mutableStateOf<Pair<Product, Int>?>(null)

    fun addToCart(p: Product, quantity: Int, sure: Boolean = false) = action {
        // Brain приймає в кошик і те, чого немає в наявності, тому перевіряємо самі.
        val d = knownDelivery(p.id) ?: withTimeoutOrNull(12_000) { readDelivery(p.id) }?.takeIf { it != Delivery.Failed }
            ?: details[p.id]?.stock?.takeIf { it.fresh } ?: Delivery.Failed
        if (d is Delivery.Known && d.gone) { message = "Цього товару зараз немає в наявності, тому в кошик його не додано."; return@action }
        if (d.gone && !sure) {
            // Користувач міг уже піти з екрана товару, а запитання видно лише там.
            if (stack.lastOrNull() == Screen.ProductDetail(p.id)) doubtful = p to quantity
            return@action
        }
        cartLock.withLock {
            // API задає кількість абсолютно, тому спершу читаємо поточний стан.
            val restored = syncCart()
            val current = cart.firstOrNull { it.productId == p.id }
            val foreign = current != null && own.none { it.id == p.id }
            writeCart(p.id, (current?.quantity ?: 0) + quantity, current?.comment.orEmpty())
            val more = attempt({ message = "Brain прийняв товар, але оновити кошик не вдалося. $it" }) { syncCart(setOf(p.id)) } ?: return@action
            // Про успіх кажемо лише тоді, коли товар справді видно в кошику Brain.
            val now = cart.firstOrNull { it.productId == p.id }?.quantity ?: 0
            message = when {
                now == 0 -> "Brain прийняв запит, але товару в кошику немає. Спробуйте додати його на сайті."
                foreign -> "У кошику тепер $now шт. Товар був там і раніше, тож якщо сайт його змінить, додаток сам не виправить."
                current == null -> "Додано в кошик: $now шт."
                else -> "У кошику тепер $now шт."
            } + (if (d == Delivery.Failed && now > 0) " Наявність перевірити не вдалося." else "") +
                if (restored.isNotEmpty() || more.isNotEmpty()) " Ще додаток повернув товари, які звідти зникли. Перевірте кошик." else ""
        }
        loadDelivery(listOf(p.id))
    }

    fun setQuantity(item: CartItem, quantity: Int) {
        if (quantity <= 0) return removeFromCart(listOf(item))
        action {
            cartLock.withLock {
                // На екрані міг лишитися старий кошик, а товар тим часом уже замовили.
                val restored = syncCart()
                if (cart.none { it.productId == item.productId }) {
                    message = "Цього товару вже немає в кошику Brain. Можливо, його замовлено: перевірте список замовлень."
                    return@action
                }
                writeCart(item.productId, quantity, item.comment)
                tell(restored + syncCart(setOf(item.productId)))
            }
        }
    }

    fun removeFromCart(items: List<CartItem>) = action {
        cartLock.withLock {
            val ids = items.map { it.productId }
            // Спершу забуваємо самі, щоб товар не повернувся, навіть якщо зв'язок обірветься посередині.
            saveOwn(own.filter { it.id !in ids }); others = others.filter { it.id !in ids }
            api.removeFromCart(ids)
            tell(syncCart())
        }
    }

    fun clearCart() = action {
        cartLock.withLock { saveOwn(emptyList()); others = emptyList(); cartMissing.clear(); api.clearCart(); syncCart() }
    }

    /** Користувач вирішив, що робити з товарами, яких немає в кошику Brain. */
    fun resolveMissing(putBack: Boolean) = action {
        // Рішення стосується лише того, що користувач бачив, а не всього, що могло зникнути, поки він думав.
        val shown = cartMissing.toList()
        val ids = shown.mapTo(HashSet()) { it.id }
        cartLock.withLock {
            saveOwn(own.filter { it.id !in ids } + if (putBack) shown.map { it.copy(ask = false) } else emptyList())
            others = others.filter { it.id !in ids }
            if (!putBack) { cartMissing.removeAll { it.id in ids }; return@withLock }
            syncCart()
            // Про ці товари користувач щойно вирішив, тож удруге не питаємо.
            saveOwn(own.map { if (it.id in ids) it.copy(back = false) else it })
            val refused = shown.filter { o -> cart.none { it.productId == o.id } }
            message = if (refused.isEmpty()) "Товари повернуто в кошик." else "Brain не прийняв у кошик: ${titles(refused)}."
        }
        loadDelivery(cart.map { it.productId })
    }

    fun loadDirs() {
        if (dirs != null) return
        dirsError = null
        viewModelScope.launch {
            attempt({ dirsError = it }) { Directories(api.targets(), api.addresses(), api.contacts()) }?.let { dirs = it }
        }
    }

    fun openCheckout() { agreed = cart.toList(); open(Screen.Checkout) }

    /** Сторінка сайту може змінити кошик, тож після входу повертаємося в кошик, де видно товари, а не в оформлення. */
    fun signInFromCheckout() { back(); open(Screen.Site(journal = false)) }

    fun checkout(currency: String, target: Target, address: Address?, contact: Contact?, comment: String, how: Finish) = action {
        how.expired(LocalDateTime.now())?.let { message = it; return@action }
        val warned = returned.mapTo(HashSet()) { it.id }
        val leave = { if (stack.lastOrNull() == Screen.Checkout) back() }
        var sent = emptyList<CartItem>()
        var mine = emptyList<OwnItem>()
        val id = cartLock.withLock {
            // Товари могли зникнути тому, що їх щойно замовили з іншого телефона. Друге таке замовлення лише з нової згоди.
            val restored = syncCart() + returned.filter { it.id !in warned }
            if (restored.isNotEmpty()) {
                message = "Ці товари зникли з кошика, і додаток їх повернув: ${titles(restored.distinctBy { it.id })}. Якщо ви їх ще не замовили, оформте ще раз."
                leave(); return@action
            }
            // Сайт міг змінити кошик, а Brain ціни, поки користувач заповнював замовлення.
            if (agreed.isEmpty() || !OwnCart.same(cart, agreed, currency)) {
                message = "Кошик у Brain змінився: товари, кількість або ціни. Перевірте його й оформте ще раз."
                leave(); return@action
            }
            // Якщо відповідь загубиться, замовлення могло створитися. Тоді ці товари не можна повертати в кошик самим,
            // навіть після перезапуску додатка.
            val before = own
            val orderedBefore = ordered
            sent = cart.toList(); mine = before.filter { o -> sent.any { it.productId == o.id } }
            own = before.map { it.copy(ask = true) }
            ordered = ordered + sent.associate { it.productId to System.currentTimeMillis() }
            withContext(Dispatchers.IO) { store.putNow("cart" to OwnCart.write(own), "ordered" to Ordered.write(ordered), "unfinished" to if (how == Finish.Draft) null else how.lost) }
            try { api.putOrder(currency, target.id, address?.id, contact?.id, comment) }
            catch (e: CancellationException) { throw e } catch (e: Exception) {
                store.put("unfinished", null)
                // 46 — кошик порожній: можливо, його щойно замовили без нас.
                if (e.surelyNotDone() && (e as? ApiException)?.code != 46) { saveOwn(before); saveOrdered(orderedBefore) }
                if (e.surelyNotDone()) throw e
                // Список завантажено ще до замовлення. Показуємо лише свіжий, інакше його створили б удруге.
                warn(how.lost); showOrders(); orders.feed.reset(); ordersChanged(quiet = true)
                return@action
            }
            // Замовлено все, що було в кошику. Решта, про яку ще питаємо, лишається.
            .also { saveOwn(OwnCart.missing(before, cart)); others = OwnCart.missing(others, cart) }
        }
        store.put("currency", currency); store.put("target", target.id)
        store.put("address", address?.id); store.put("contact", contact?.id)
        val number = id.ifBlank { "(номер невідомий)" }
        message = if (how == Finish.Draft) "Замовлення $number збережено чернеткою" else how.started(number)
        if (how != Finish.Draft) withContext(Dispatchers.IO) { store.putNow("unfinished" to how.interrupted(number)) }
        showOrders(); form = CheckoutForm(store)
        attempt({}) { cartLock.withLock { syncCart() } }
        if (id.isNotBlank()) {
            attempt({}) { refreshOrder(id) }
            // Нове замовлення може з'явитися в журналі не одразу, а без звірки його не бронюємо й не відвантажуємо.
            if (how != Finish.Draft) repeat(2) { if (known[id] == null) { delay(2_000); attempt({}) { refreshOrder(id) } } }
            // Поки замовлення читалося, користувач міг перейти на інший екран.
            if (known[id] != null && stack.isEmpty() && tab == Tab.Orders) open(Screen.OrderDetail(id))
        }
        if (checkOrder(id, sent, mine, how) && how != Finish.Draft) finishOrder(id, how)
        store.put("unfinished", notice)
        ordersChanged(quiet = how != Finish.Draft)
    }

    /** Усі свіжі замовлення: нове має бути вгорі, хоч який фільтр стояв раніше. */
    private fun showOrders() {
        show(Tab.Orders)
        orders.kind = null; orders.pending = null; orders.query = ""; orders.period = Period.last(30)
    }

    /** Другий крок після створення чернетки. Не повторюється: якщо відповіді немає, дія могла виконатися. */
    private suspend fun finishOrder(id: String, how: Finish) {
        val draft = known[id]
        var done = false
        try {
            if (how is Finish.Reserve) reserved(id, how.date) else {
                val ship = how as Finish.Ship
                // Чернетку Brain міг створити і з бухобліком, і без нього.
                api.ship(id, ship.at?.format(shipTime), ship.accounting.takeIf { it != draft?.accounting })
                message = "Замовлення $id передано на відвантаження"
            }
            done = true
            store.put("unfinished", notice)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { warn(how.failed(id, e)) }
        val read = attempt({}) { refreshOrder(id) } == true
        if (read || draft == null || login == null) return
        if (done) message = "Дію над замовленням $id виконано, але оновити його не вдалося: на екрані стан до цієї дії."
        else notice?.let { warn("$it Оновити замовлення не вдалося: на екрані його стан до цієї дії.") }
    }

    /**
     * Між останнім читанням кошика й замовленням минає мить, і сайт може встигнути записати свій список. Тому звіряємо замовлене.
     * Повертає true, лише коли в замовленні саме те, з чим погодився користувач.
     */
    private suspend fun checkOrder(id: String, sent: List<CartItem>, mine: List<OwnItem>, how: Finish): Boolean {
        val made = known[id]?.items.orEmpty()
        if (made.isEmpty()) {
            warn("Створено замовлення ${id.ifBlank { "(номер невідомий)" }}. Додаток не зміг прочитати його товари, тож звірте їх на сайті." + how.held)
            return false
        }
        if (!Ordered.differs(sent, made)) return true
        val left = Ordered.left(sent, made).mapTo(HashSet()) { it.productId }
        attempt({}) {
            cartLock.withLock {
                // Замовленим вважаємо й те, що підклав сайт: воно лишилося в його списку й повернеться в кошик.
                saveOrdered(ordered - left + made.filter { it.productId.isNotEmpty() }.associate { it.productId to System.currentTimeMillis() })
                saveOwn(own + mine.filter { o -> o.id in left && own.none { it.id == o.id } }.map { it.copy(ask = true, back = false) })
                syncCart()
            }
        }
        warn("Замовлення $id відрізняється від кошика: сайт змінив кошик під час оформлення." + how.held + " Перевірте товари в замовленні." +
            if (cartMissing.isNotEmpty()) " Те, що до нього не потрапило, можна повернути в кошику." else "")
        return false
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
            if (refresh) deniedReports -= ReportType.ClientCard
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
        var tooOften: ApiException? = null
        if (type !in deniedReports) try {
            return limited(type) { api.reportHtml(type, p.from.format(apiDate), p.to.format(apiDate)) } to false
        } catch (e: ApiException) {
            when {
                !type.site -> throw e
                e.code == NO_RIGHTS -> deniedReports += type
                // Сайт такого обмеження не має.
                e.code == TOO_OFTEN && siteOn -> tooOften = e
                else -> throw e
            }
        }
        if (!siteOn) throw SiteLoginException()
        try {
            val text = site.read(SiteReports.path(type, p))
            return withContext(Dispatchers.Default) { SiteReports.parse(text) } to true
        } catch (e: SiteLoginException) {
            siteOn = false; store.put("site", null)
            // Через API звіт доступний, лише зачекати: вхід на сайт тут не обов'язковий.
            tooOften?.let { message = "Сайт Brain просить увійти ще раз. ${it.message}" }
            throw tooOften ?: e
        } catch (e: CancellationException) { throw e } catch (e: Exception) { throw tooOften ?: e }
    }

    /** Запит звіту до API. Якщо Brain просить зачекати, кажемо, до котрої години. */
    private suspend fun <T> limited(type: ReportType, request: suspend () -> T): T = try {
        request().also { reportAt[type] = System.currentTimeMillis() }
    } catch (e: ApiException) {
        val next = (reportAt[type] ?: 0) + REPORT_GAP
        if (e.code != TOO_OFTEN || next <= System.currentTimeMillis()) throw e
        val time = java.time.Instant.ofEpochMilli(next + 60_000).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
        throw ApiException(TOO_OFTEN, "Brain віддає через API один звіт раз на 5 хвилин, на екран чи в Excel. Наступний раз можна о $time.")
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
        if (force) s.period = s.period.current()
        val p = s.period
        s.loading = true; s.error = null; s.needSite = false
        // Користувач просить свіжий звіт: можливо, доступ до нього вже відкрили.
        if (force) deniedReports -= type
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

    /** Великий файл Brain готує до трьох хвилин, тому кошик і замовлення тим часом працюють. */
    fun exportXls(type: ReportType, onReady: (File) -> Unit) {
        if (exporting != null) return
        val p = report(type).run { period = period.current(); period }
        exporting = type
        exportJob = viewModelScope.launch {
            try {
                attempt({ message = it }) {
                    val f = file(type, p, "xls")
                    if (!f.exists() || !isFresh(f.lastModified())) {
                        val bytes = try {
                            limited(type) { api.reportXls(type, p.from.format(apiDate), p.to.format(apiDate)) }
                        } catch (e: ApiException) {
                            if (e.code != NO_RIGHTS || !type.site) throw e
                            message = EXCEL_ON_SITE
                            return@attempt
                        }
                        withContext(Dispatchers.IO) { f.writeBytes(bytes) }
                    }
                    onReady(f)
                }
            } finally { exporting = null }
        }
    }

    // Оновлення додатка

    fun checkUpdates(manual: Boolean) {
        if (updateChecking || downloadJob?.isActive == true) return
        updateChecking = true; updateError = null
        viewModelScope.launch {
            try {
                val r = updater.check()
                // Файл міг лишитися від минулого запуску: Android інколи закриває додаток, коли дозволяють встановлення.
                if (r?.version != update?.version) { updateBannerHidden = false; updateFile = r?.let { updater.ready(it) } }
                update = r; upToDate = r == null; updateCheckedAt = System.currentTimeMillis()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Автоматична перевірка мовчить: без інтернету додаток має просто працювати.
                if (manual) updateError = e.updateText()
            } finally { updateChecking = false }
        }
    }

    /** Додаток може не закриватися кілька днів, тож перевіряємо не лише під час запуску. */
    fun checkUpdatesAgain() { if (System.currentTimeMillis() - updateCheckedAt > 12 * 3_600_000L) checkUpdates(manual = false) }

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
        const val REPORT_GAP = 300_000L
        val SEARCH_PERIOD get() = Period.last(730)
        const val HOME_DAYS = 30L
        const val HOME_STALE = 15 * 60_000L
        val HOME_FILE = Regex("""client_card_(\d{2}\.\d{2}\.\d{4})-(\d{2}\.\d{2}\.\d{4})\.html""")
        const val ORDER_ON_SITE = "Щоб відкрити замовлення, увійдіть на сайт Brain: «Обліковий запис» → «Увійти на сайт»."
        const val EXCEL_ON_SITE = "Файл Excel цього звіту Brain через API не дає. Його можна завантажити на сайті Brain: розділ «Звіти», значок Excel біля звіту."
        const val ROOT_CATEGORY = "1" // батько всіх категорій верхнього рівня
        val CODE = Regex("(?i)[A-Z]{1,2}\\d{6,8}")
        val NOT_FOUND = setOf(23, 32, 53)
        /** Помилки сеансу, входу й частоти запитів: товар у кошику тут ні до чого. */
        val NOT_ABOUT_ITEM = setOf(3, 4, 5, 6, 7, 58, 115)
    }
}
