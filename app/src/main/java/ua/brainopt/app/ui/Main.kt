@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.composables.icons.lucide.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.brainopt.app.*
import ua.brainopt.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun Root(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        while (true) {
            val m = snapshotFlow { vm.message }.filterNotNull().first()
            vm.message = null
            val shown = launch { snackbar.showSnackbar(m, withDismissAction = true, duration = if (m.length > 60) SnackbarDuration.Long else SnackbarDuration.Short) }
            // Нове повідомлення не чекає, доки згасне старе, але й старе лишається на екрані принаймні 3 секунди.
            val next = launch { delay(3_000); snapshotFlow { vm.message }.filterNotNull().first(); shown.cancel() }
            shown.join(); next.cancel()
        }
    }
    LifecycleResumeEffect(Unit) { vm.checkUpdatesAgain(); onPauseOrDispose { } }
    val context = LocalContext.current
    // Brain готує файл до трьох хвилин, а з фону Android вікна не відкриває. Тому чекаємо, доки користувач повернеться.
    vm.readyFile?.let { file ->
        LifecycleResumeEffect(file) {
            vm.readyFile = null
            shareXls(context, file) { vm.message = "На телефоні немає додатка для Excel-файлів" }
            onPauseOrDispose { }
        }
    }
    vm.notice?.let {
        // Дотик повз вікно його не закриває: воно з'являється саме, і попередження можна було б не помітити.
        AlertDialog({}, { TextButton(vm::noticeRead) { Text("Зрозуміло") } }, icon = { Icon(Lucide.TriangleAlert, null, tint = MaterialTheme.colorScheme.tertiary) },
            title = { Text("Перевірте замовлення") }, text = { Text(it, Modifier.verticalScroll(rememberScrollState())) })
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (vm.login == null) Surface { LoginScreen(vm) } else {
            BackHandler(vm.stack.isNotEmpty() || vm.tab != Tab.Home) {
                when {
                    vm.stack.isNotEmpty() -> vm.back()
                    vm.tab == Tab.Catalog && vm.shownSearch.isNotEmpty() -> { vm.clearSearch(); vm.runSearch() }
                    vm.tab == Tab.Catalog && vm.path.isNotEmpty() -> vm.categoryUp()
                    vm.tab == Tab.Orders && (vm.orders.query.isNotEmpty() || vm.orders.byNumber) -> vm.clearOrderSearch()
                    else -> vm.tab = Tab.Home
                }
            }
            val holder = rememberSaveableStateHolder()
            val screen = vm.stack.lastOrNull()
            val keys = vm.stack.mapIndexed { i, s -> "${i + 1}$s" }
            // Закритий екран забуває прокрутку й фільтр: наступного разу він відкриється так, як його попросили.
            val opened = remember { mutableSetOf<String>() }
            LaunchedEffect(keys) { (opened - keys.toSet()).forEach(holder::removeState); opened.clear(); opened += keys }
            holder.SaveableStateProvider(keys.lastOrNull() ?: "home") {
                when (screen) {
                    null -> Home(vm)
                    is Screen.OrderDetail -> OrderDetailScreen(vm, screen.id)
                    is Screen.ReportOrderDetail -> ReportOrderScreen(vm, screen.number)
                    is Screen.ProductDetail -> ProductScreen(vm, screen.id)
                    is Screen.Report -> ReportScreen(vm, screen.type, screen.filter)
                    is Screen.Site -> SiteScreen(vm, screen.journal)
                    Screen.Cart -> CartScreen(vm)
                    Screen.Checkout -> CheckoutScreen(vm)
                    Screen.Account -> AccountScreen(vm)
                }
            }
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth().statusBarsPadding().align(Alignment.TopCenter))
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp))
    }
}

private val Tab.icon: ImageVector get() = when (this) {
    Tab.Home -> Lucide.House
    Tab.Orders -> Lucide.ReceiptText
    Tab.Shipments -> Lucide.Truck
    Tab.Catalog -> Lucide.LayoutGrid
    Tab.Reports -> Lucide.ChartColumn
}

/** Кошик угорі, щоб він був під рукою на будь-якій вкладці. */
@Composable
fun CartButton(vm: MainViewModel) {
    val n = vm.cart.size
    // Для TalkBack кнопка й число — одне ціле, інакше число закривало б кнопку.
    Box(Modifier.clearAndSetSemantics {
        contentDescription = if (n > 0) "Кошик, товарів: $n" else "Кошик"
        role = Role.Button
        onClick { vm.open(Screen.Cart); true }
    }) {
        IconButton({ vm.open(Screen.Cart) }) { Icon(Lucide.ShoppingCart, null) }
        // Поруч із кнопкою, а не всередині: кругла кнопка обрізала б двозначне число.
        if (n > 0) Badge(Modifier.align(Alignment.TopStart).offset(24.dp, 8.dp),
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text("$n") }
    }
}

@Composable
private fun Home(vm: MainViewModel) {
    LaunchedEffect(Unit) { if (!vm.cartLoaded) vm.loadCart() }
    val tabs = rememberSaveableStateHolder()
    val c = MaterialTheme.colorScheme
    // П'ять підписів займають усю ширину, тож більший шрифт телефону їх обрізав би. «Відвантаження» на вузькому екрані
    // трохи ширше за свою вкладку й заходить у проміжок між ними.
    val label = with(LocalDensity.current) { (if (LocalConfiguration.current.screenWidthDp < 350) 9.dp else 10.dp).toSp() }
    Scaffold(
        topBar = {
            TopAppBar({ Text(if (vm.tab == Tab.Home) stringResource(R.string.app_name) else vm.tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, actions = {
                CartButton(vm)
                IconButton({ vm.open(Screen.Account) }) {
                    BadgedBox({ if (vm.update != null) Badge(containerColor = c.tertiary) }) { Icon(Lucide.CircleUserRound, "Обліковий запис") }
                }
            })
        },
        bottomBar = {
            Column {
                Hairline()
                NavigationBar(containerColor = c.surfaceContainerLow, tonalElevation = 0.dp) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(vm.tab == t, { vm.tab = t }, { Icon(t.icon, null, Modifier.size(22.dp)) },
                            label = { Text(t.title, Modifier.wrapContentWidth(unbounded = true), maxLines = 1, softWrap = false, fontSize = label, letterSpacing = 0.sp) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = c.primary, selectedTextColor = c.onSurface,
                                indicatorColor = c.primaryContainer, unselectedIconColor = c.onSurfaceVariant, unselectedTextColor = c.onSurfaceVariant))
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            val u = vm.update
            if (u != null && !vm.updateBannerHidden) UpdateBanner(u.version, { vm.open(Screen.Account) }) { vm.updateBannerHidden = true }
            tabs.SaveableStateProvider(vm.tab.name) {
                when (vm.tab) {
                    Tab.Home -> HomeTab(vm)
                    Tab.Orders -> OrdersTab(vm, vm.orders, false)
                    Tab.Shipments -> OrdersTab(vm, vm.shipments, true)
                    Tab.Catalog -> CatalogTab(vm)
                    Tab.Reports -> ReportsTab(vm)
                }
            }
        }
    }
}

@Composable
private fun LoginScreen(vm: MainViewModel) {
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val ready = user.isNotBlank() && pass.isNotEmpty() && !vm.busy
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Image(painterResource(R.drawable.ic_fg), null, Modifier.size(84.dp).clip(MaterialTheme.shapes.extraLarge).background(colorResource(R.color.icon_bg)))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Muted("Увійдіть з логіном і паролем порталу opt.brain.com.ua. Потрібен обліковий запис зі статусом «Адміністратор».")
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Логін або e-mail") }, singleLine = true,
            leadingIcon = { Icon(Lucide.User, null, Modifier.size(20.dp)) }, shape = MaterialTheme.shapes.medium, colors = fieldColors(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
        OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Пароль") }, singleLine = true,
            leadingIcon = { Icon(Lucide.Lock, null, Modifier.size(20.dp)) }, shape = MaterialTheme.shapes.medium, colors = fieldColors(),
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton({ visible = !visible }) {
                    Icon(if (visible) Lucide.EyeOff else Lucide.Eye, if (visible) "Сховати пароль" else "Показати пароль", Modifier.size(20.dp))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) vm.signIn(user, pass) }))
        vm.loginError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({ vm.signIn(user, pass) }, Modifier.fillMaxWidth().height(50.dp), enabled = ready) { Text(if (vm.busy) "Входимо…" else "Увійти") }
        Muted("Неофіційний додаток. Дані входу зберігаються зашифрованими лише на цьому телефоні й передаються тільки серверу Brain.")
        // Оновитися можна й без входу: на випадок, якщо стара версія вже не може увійти.
        if (vm.update != null) UpdatePanel(vm)
    }
}

@Composable
private fun AccountScreen(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.loadCurrencies() }
    var leaving by remember { mutableStateOf(false) }
    SubScreen("Обліковий запис", vm::back) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconTile(Lucide.User, size = 44.dp)
                    Column(Modifier.weight(1f)) { Muted("Ви увійшли як"); Heading(vm.login.orEmpty()) }
                }
            }
            if (vm.currencies.isNotEmpty()) Panel { IconHeading(Lucide.Coins, "Курси Brain"); vm.currencies.forEach { Fact(it.name, it.value) } }
            Panel {
                IconHeading(Lucide.Globe, "Сайт Brain")
                Muted((if (vm.siteOn) "Вхід виконано. " else "Увійдіть, щоб бачити термін доставки товарів. ") +
                    (if (vm.siteOn) "Звідти додаток бере термін доставки, а також " else "Звідти додаток братиме також ") +
                    (if (vm.ordersDenied) "замовлення і звіти, яких Brain не дає через API." else "звіти, коли API їх не дає або просить зачекати."), Modifier.padding(vertical = 6.dp))
                if (vm.siteOn) {
                    OutlinedButton({ vm.open(Screen.Site(journal = true)) }, Modifier.fillMaxWidth()) { ActionLabel(Lucide.Globe, "Відкрити сайт") }
                    TextButton(vm::siteSignOut, Modifier.fillMaxWidth()) { Text("Вийти із сайту") }
                } else Button({ vm.open(Screen.Site(journal = false)) }, Modifier.fillMaxWidth()) { ActionLabel(Lucide.LogIn, "Увійти на сайт") }
            }
            UpdatePanel(vm)
            OutlinedButton({ leaving = true }, Modifier.fillMaxWidth()) { ActionLabel(Lucide.LogOut, "Вийти") }
        }
    }
    if (leaving) Confirm("Вийти з облікового запису?", "Збережений вхід, вхід на сайт і завантажені звіти буде видалено з телефону.", "Вийти",
        { leaving = false }, vm::signOut)
}

@Composable
private fun IconHeading(icon: ImageVector, text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary); Heading(text)
}

@Composable
private fun UpdateBanner(version: String, onOpen: () -> Unit, onHide: () -> Unit) = Surface(Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Lucide.CloudDownload, null, Modifier.size(20.dp))
        Text("Доступна версія $version", Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(onOpen) { Text("Оновити") }
        IconButton(onHide) { Icon(Lucide.X, "Сховати", Modifier.size(20.dp)) }
    }
}

@Composable
private fun UpdatePanel(vm: MainViewModel) = Panel {
    IconHeading(Lucide.CloudDownload, "Оновлення")
    val u = vm.update
    val progress = vm.updateProgress
    if (u == null) {
        Muted("Встановлено версію ${BuildConfig.VERSION_NAME}" + if (vm.upToDate) ". Це остання версія." else "", Modifier.padding(vertical = 6.dp))
        OutlinedButton({ vm.checkUpdates(manual = true) }, Modifier.fillMaxWidth(), enabled = !vm.updateChecking) {
            Text(if (vm.updateChecking) "Перевіряємо…" else "Перевірити оновлення")
        }
    } else {
        Text("Доступна версія ${u.version}", Modifier.padding(top = 6.dp), fontWeight = FontWeight.SemiBold)
        Muted("Встановлено ${BuildConfig.VERSION_NAME}" + if (u.size > 0) ", розмір %.1f МБ".format(u.size / 1048576f) else "")
        if (u.notes.isNotBlank()) Text(u.notes, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        if (progress != null) {
            LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(vertical = 10.dp))
            Muted("Завантаження ${(progress * 100).toInt()}%")
        } else Button(vm::installUpdate, Modifier.fillMaxWidth().padding(top = 4.dp)) { ActionLabel(Lucide.Download, if (vm.updateFile != null) "Встановити" else "Завантажити й встановити") }
    }
    vm.updateError?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
    Muted("Нові версії публікуються на github.com/${BuildConfig.UPDATE_REPO}", Modifier.padding(top = 8.dp))
}

@Composable
private fun ReportsTab(vm: MainViewModel) = LazyColumn(Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    ReportType.entries.groupBy { it.group }.forEach { (group, types) ->
        item(key = group) {
            val c = MaterialTheme.colorScheme
            val tint = when (group) { "Відвантаження" -> SHIPPING; "Розрахунки" -> c.primary; "Комісія" -> c.tertiary; "Продажі" -> SELLING; else -> c.secondary }
            Column {
                Heading(group, Modifier.padding(4.dp, 10.dp, 4.dp, 10.dp))
                Group {
                    Column {
                        types.forEachIndexed { i, t ->
                            if (i > 0) Hairline(Modifier.padding(start = 66.dp))
                            LinkRow(t.icon, t.title, tint = tint) { vm.open(Screen.Report(t)) }
                        }
                    }
                }
            }
        }
    }
}

private val ReportType.icon: ImageVector get() = when (this) {
    ReportType.ShipBalanceShort -> Lucide.PackageCheck
    ReportType.ShipBalance -> Lucide.Package
    ReportType.Postal -> Lucide.Mail
    ReportType.Reserves -> Lucide.Clock
    ReportType.Logistics -> Lucide.Truck
    ReportType.PaymentSchedule -> Lucide.CalendarClock
    ReportType.ClientCard, ReportType.ComCard -> Lucide.Wallet
    ReportType.Payments, ReportType.ComPayments -> Lucide.Landmark
    ReportType.Bonuses -> Lucide.Gift
    ReportType.Warranty, ReportType.ComWarranty -> Lucide.ShieldCheck
    ReportType.Rejects, ReportType.ComRejects -> Lucide.PackageX
    ReportType.RejectMoves -> Lucide.Repeat
    ReportType.Serials -> Lucide.Barcode
    ReportType.B2b -> Lucide.Building2
    ReportType.Lenovo -> Lucide.Laptop
    ReportType.ComSales -> Lucide.BadgePercent
    ReportType.ComProcessing -> Lucide.Hourglass
    ReportType.ComBalance -> Lucide.PackageOpen
    ReportType.ComReturns -> Lucide.Undo2
    ReportType.ComDocs -> Lucide.FileClock
}

private fun shareXls(context: Context, file: File, onNoApp: () -> Unit) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val mime = "application/vnd.ms-excel"
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
    send.clipData = ClipData.newRawUri("", uri)
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
    listOf(send, view).forEach { it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    val chooser = Intent.createChooser(send, "Звіт Excel").putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(view))
    try { context.startActivity(chooser) } catch (e: ActivityNotFoundException) { onNoApp() }
}

@Composable
private fun ReportScreen(vm: MainViewModel, type: ReportType, filter: CardFilter) {
    val s = vm.report(type)
    val context = LocalContext.current
    // Екран могли лишити відкритим ще вчора, а «14 днів» мають закінчуватися сьогодні.
    LifecycleResumeEffect(type) { s.period = s.period.current(); onPauseOrDispose { } }
    LaunchedEffect(type, vm.siteOn) {
        when {
            // Користувач щойно ввійшов на сайт заради цього звіту.
            s.needSite -> if (vm.siteOn && !s.loading) vm.loadReport(type, true)
            s.html == null && !s.loading -> vm.openSaved(type)
        }
    }
    val paper = MaterialTheme.colorScheme.background.toArgb()
    val zoom = textZoom()
    var asSite by rememberSaveable { mutableStateOf(false) }
    /** Вікно перегляду закрилося. Самі його знову не відкриваємо: той самий звіт міг би закрити його ще раз. */
    var broken by remember(s.html, s.loadedAt) { mutableStateOf(false) }
    val choice = rememberSaveable(saver = CardChoice.Saver) { CardChoice(filter) }
    SubScreen(type.title, vm::back, bottom = {
        BottomActions {
            OutlinedButton({ vm.loadReport(type, true) }, Modifier.weight(1f), enabled = !s.loading) {
                if (s.html == null) ActionLabel(Lucide.Eye, "Показати") else ActionLabel(Lucide.RefreshCw, "Оновити")
            }
            Button({ vm.exportXls(type) }, Modifier.weight(1f), enabled = vm.exporting == null && !s.loading) { ActionLabel(Lucide.FileSpreadsheet, "Excel") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PeriodChips(s.period, listOf(1, 7, 14, 30, 90), 92) { if (!s.loading && vm.exporting != type) { s.period = it; vm.openSaved(type) } }
            if (s.loading || vm.exporting == type) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.exporting == type) Muted("Великий файл Brain готує до трьох хвилин. Не згортайте додаток надовго: Android може обірвати завантаження.",
                Modifier.padding(horizontal = 16.dp))
            if (s.needSite) ReportNotice("Цей звіт Brain дає лише на сайті",
                "Увійдіть на сайт Brain у вікні додатка, і звіти, яких немає в API, додаток братиме звідти, лише для перегляду.",
                "Увійти на сайт", Lucide.Globe) { vm.open(Screen.Site(journal = false)) }
            else s.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            if (s.html == null && !s.loading && vm.exporting != type && s.error == null) ReportNotice("Оберіть період",
                "Brain видає один тип звіту раз на 5 хвилин, тому одразу вирішіть: переглянути тут чи отримати файл Excel.", icon = Lucide.CalendarRange)
            val html = s.html
            val shown = s.shown
            // Картку розбираємо поза головним потоком: за три місяці це сотні рядків.
            val parsed by produceState<Pair<String, CustomerCard?>?>(null, html, type, shown) {
                value = if (html != null && type.card) html to withContext(Dispatchers.Default) { runCatching { ClientCardReport.parse(html, shown?.to) }.getOrNull() } else null
            }
            val card = parsed?.takeIf { it.first == html }
            if (html != null && shown != null) {
                Muted("${shown.from.format(apiDate)} – ${shown.to.format(apiDate)}, станом на ${stamp(s.loadedAt)}" + if (s.fromSite) ", із сайту Brain" else "",
                    Modifier.padding(horizontal = 16.dp))
                if (type.card && html.isNotBlank() && card != null) {
                    if (card.second == null) Muted("Не вдалося надійно розібрати картку, тому вона показана так, як її видає Brain.",
                        Modifier.padding(horizontal = 16.dp))
                    else Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Choice(!asSite, "Картка", Lucide.Wallet) { asSite = false }
                        Choice(asSite, "Як на сайті", Lucide.Globe) { asSite = true }
                    }
                }
                val customer = card?.second
                if (type.card && html.isNotBlank() && card == null) Loading()
                else if (customer != null && !asSite) CustomerCardView(vm, type, customer, shown, choice, Modifier.weight(1f).fillMaxWidth())
                else if (html.isBlank()) ReportNotice("За цей період даних немає", icon = Lucide.Inbox)
                else if (broken) ReportNotice("Вікно звіту закрилося", "Android закриває його, коли бракує пам'яті. Спробуйте ще раз або виберіть коротший період.",
                    "Показати ще раз", Lucide.TriangleAlert) { broken = false }
                // Новий звіт — нове вікно: старе могло закритися, поки додаток був згорнутий, а в закрите вже нічого не завантажиш.
                else key(html, s.loadedAt) {
                    AndroidView(
                        { ctx ->
                            WebView(ctx).apply {
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean { openLink(context, request.url, vm); return true }
                                    // Без цього разом із вікном звіту Android закрив би весь додаток.
                                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { broken = true; return true }
                                }
                                settings.javaScriptEnabled = false
                                settings.blockNetworkLoads = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                // Android 13+ сам затемнює звіт, на старіших він лишається білим аркушем.
                                if (Build.VERSION.SDK_INT >= 33) { settings.isAlgorithmicDarkeningAllowed = true; setBackgroundColor(paper) }
                                settings.textZoom = zoom
                                loadDataWithBaseURL(null, page(html), "text/html", "utf-8", null)
                            }
                        },
                        // WebView інколи малює й за своїми межами, поверх кнопок періоду.
                        Modifier.weight(1f).fillMaxWidth().clipToBounds(), onRelease = { it.destroy() }, update = { it.settings.textZoom = zoom },
                    )
                }
            }
        }
    }
}

/** Повідомлення на місці звіту. Коли телефон лежить горизонтально, усе не вміщується, тож його можна прокрутити. */
@Composable
private fun ColumnScope.ReportNotice(title: String, text: String = "", action: String? = null, icon: ImageVector, onAction: () -> Unit = {}) =
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Notice(title, text, action, icon, onAction) }

/** Звіт із власними стилями Brain показуємо як є, лише вміщуємо в ширину екрана: наші стилі ламали б його розмітку. */
private fun page(body: String) = if (Regex("(?i)<style").containsMatchIn(body)) """<meta name="viewport" content="width=800,minimum-scale=0.2">$body"""
else """<meta name="viewport" content="width=device-width,initial-scale=1,minimum-scale=0.3">
<style>body{font:14px sans-serif;margin:12px;color:#1a211d;background:#fff}table{border-collapse:collapse}
td,th{border:1px solid #d3dcd7;padding:6px 8px;text-align:left;vertical-align:top}th{background:#ebf0ed}</style>$body"""
