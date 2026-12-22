@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import ua.brainopt.app.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun Root(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        snapshotFlow { vm.message }.collect { m ->
            if (m != null) { vm.message = null; snackbar.showSnackbar(m, withDismissAction = true, 
                duration = if (m.length > 60) SnackbarDuration.Long else SnackbarDuration.Short) }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (vm.login == null) Surface { LoginScreen(vm) } else {
            BackHandler(vm.stack.isNotEmpty() || vm.tab != Tab.Orders) {
                when {
                    vm.stack.isNotEmpty() -> vm.back()
                    vm.tab == Tab.Catalog && vm.shownSearch.isNotEmpty() -> { vm.clearSearch(); vm.runSearch() }
                    vm.tab == Tab.Catalog && vm.path.isNotEmpty() -> vm.categoryUp()
                    else -> vm.tab = Tab.Orders
                }
            }
            val holder = rememberSaveableStateHolder()
            val screen = vm.stack.lastOrNull()
            holder.SaveableStateProvider(screen?.let { "${vm.stack.size}$it" } ?: "home") {
                when (screen) {
                    null -> Home(vm)
                    is Screen.OrderDetail -> OrderDetailScreen(vm, screen.id)
                    is Screen.ReportOrderDetail -> ReportOrderScreen(vm, screen.number)
                    is Screen.ProductDetail -> ProductScreen(vm, screen.id)
                    is Screen.Report -> ReportScreen(vm, screen.type)
                    is Screen.Site -> SiteScreen(vm, screen.journal)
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
    Tab.Orders -> Icons.AutoMirrored.Outlined.ReceiptLong
    Tab.Shipments -> Icons.Outlined.LocalShipping
    Tab.Catalog -> Icons.Outlined.GridView
    Tab.Cart -> Icons.Outlined.ShoppingCart
    Tab.Reports -> Icons.Outlined.Assessment
}

@Composable
private fun Home(vm: MainViewModel) {
    LaunchedEffect(Unit) { if (!vm.cartLoaded) vm.loadCart() }
    val tabs = rememberSaveableStateHolder()
    Scaffold(
        topBar = {
            TopAppBar({ Text(vm.tab.title, fontWeight = FontWeight.SemiBold) }, actions = {
                IconButton({ vm.open(Screen.Account) }) {
                    BadgedBox({ if (vm.update != null) Badge() }) { Icon(Icons.Outlined.AccountCircle, "Обліковий запис") }
                }
            })
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(vm.tab == t, { vm.tab = t }, {
                        BadgedBox({ if (t == Tab.Cart && vm.cart.isNotEmpty()) Badge { Text("${vm.cart.size}") } }) { Icon(t.icon, null) }
                    }, label = { Text(t.title, maxLines = 1, softWrap = false, fontSize = 10.sp, letterSpacing = 0.sp) })
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            val u = vm.update
            if (u != null && !vm.updateBannerHidden) UpdateBanner(u.version, { vm.open(Screen.Account) }) { vm.updateBannerHidden = true }
            tabs.SaveableStateProvider(vm.tab.name) {
                when (vm.tab) {
                    Tab.Orders -> OrdersTab(vm, vm.orders, false)
                    Tab.Shipments -> OrdersTab(vm, vm.shipments, true)
                    Tab.Catalog -> CatalogTab(vm)
                    Tab.Cart -> CartTab(vm)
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
        Text("Опт Замовлення", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Muted("Увійдіть з логіном і паролем порталу opt.brain.com.ua. Потрібен обліковий запис зі статусом «Адміністратор».")
        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Логін або e-mail") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
        OutlinedTextField(pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Пароль") }, singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton({ visible = !visible }) {
                    Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (visible) "Сховати пароль" else "Показати пароль")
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
            Panel { Muted("Ви увійшли як"); Heading(vm.login.orEmpty()) }
            if (vm.currencies.isNotEmpty()) Panel { Heading("Курси Brain"); vm.currencies.forEach { Fact(it.name, it.value) } }
            if (vm.siteOn || vm.ordersDenied) Panel {
                Heading("Сайт Brain")
                Muted(if (vm.siteOn) "Вхід виконано. Замовлення і звіти, яких Brain не дає через API, додаток бере із сайту."
                    else "Увійдіть, щоб бачити всі замовлення з цінами та звіти, яких немає в API.", Modifier.padding(vertical = 6.dp))
                if (vm.siteOn) {
                    OutlinedButton({ vm.open(Screen.Site(journal = true)) }, Modifier.fillMaxWidth()) { Text("Відкрити сайт") }
                    TextButton(vm::siteSignOut, Modifier.fillMaxWidth()) { Text("Вийти із сайту") }
                } else Button({ vm.open(Screen.Site(journal = false)) }, Modifier.fillMaxWidth()) { Text("Увійти на сайт") }
            }
            UpdatePanel(vm)
            OutlinedButton({ leaving = true }, Modifier.fillMaxWidth()) { Text("Вийти") }
        }
    }
    if (leaving) Confirm("Вийти з облікового запису?", "Збережений вхід, вхід на сайт і завантажені звіти буде видалено з телефону.", "Вийти",
        { leaving = false }, vm::signOut)
}

@Composable
private fun UpdateBanner(version: String, onOpen: () -> Unit, onHide: () -> Unit) = Surface(color = MaterialTheme.colorScheme.primaryContainer) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.SystemUpdate, null, Modifier.size(20.dp))
        Text("Доступна версія $version", Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(onOpen) { Text("Оновити") }
        IconButton(onHide) { Icon(Icons.Outlined.Close, "Сховати") }
    }
}

@Composable
private fun UpdatePanel(vm: MainViewModel) = Panel {
    Heading("Оновлення")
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
        } else Button(vm::installUpdate, Modifier.fillMaxWidth().padding(top = 4.dp)) { Text("Завантажити й встановити") }
    }
    vm.updateError?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
    Muted("Нові версії публікуються на github.com/${BuildConfig.UPDATE_REPO}", Modifier.padding(top = 8.dp))
}

@Composable
private fun ReportsTab(vm: MainViewModel) = LazyColumn(Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    ReportType.entries.groupBy { it.group }.forEach { (group, types) ->
        item(key = group) { Heading(group, Modifier.padding(top = 10.dp, bottom = 2.dp)) }
        items(types, key = { it.name }) { t ->
            Panel(onClick = { vm.open(Screen.Report(t)) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.title, Modifier.weight(1f)); Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
                }
            }
        }
    }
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
private fun ReportScreen(vm: MainViewModel, type: ReportType) {
    val s = vm.report(type)
    val context = LocalContext.current
    LaunchedEffect(type, vm.siteOn) {
        when {
            // Користувач щойно ввійшов на сайт заради цього звіту.
            s.needSite -> if (vm.siteOn && !s.loading) vm.loadReport(type, true)
            s.html == null && !s.loading -> vm.openSaved(type)
        }
    }
    var asSite by rememberSaveable { mutableStateOf(false) }
    SubScreen(type.title, vm::back, bottom = {
        BottomActions {
            OutlinedButton({ vm.loadReport(type, true) }, Modifier.weight(1f), enabled = !s.loading) { Text(if (s.html == null) "Показати" else "Оновити") }
            Button({ vm.exportXls(type) { f -> shareXls(context, f) { vm.message = "На телефоні немає додатка для Excel-файлів" } } },
                Modifier.weight(1f), enabled = !vm.busy && !s.loading) { Text("Excel") }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PeriodChips(s.period, listOf(1, 7, 14, 30, 90), 92) { if (!s.loading && !vm.busy) { s.period = it; vm.openSaved(type) } }
            if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (s.needSite) Notice("Цей звіт Brain дає лише на сайті",
                "Увійдіть на сайт Brain у вікні додатка, і звіти, яких немає в API, додаток братиме звідти, лише для перегляду.",
                "Увійти на сайт") { vm.open(Screen.Site(journal = false)) }
            else s.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            if (s.html == null && !s.loading && !vm.busy && s.error == null) Notice("Оберіть період",
                "Brain видає один тип звіту раз на 5 хвилин, тому одразу вирішіть: переглянути тут чи отримати файл Excel.")
            val html = s.html
            val shown = s.shown
            // Картку розбираємо поза головним потоком: за три місяці це сотні рядків.
            val parsed by produceState<Pair<String, CustomerCard?>?>(null, html, type, shown) {
                value = if (html != null && type.card) html to withContext(Dispatchers.Default) { runCatching { ClientCardReport.parse(html, shown?.to) }.getOrNull() } else null
            }
            val card = parsed?.takeIf { it.first == html }
            if (html != null && shown != null) {
                val time = SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(Date(s.loadedAt))
                Muted("${shown.from.format(apiDate)} – ${shown.to.format(apiDate)}, станом на $time" + if (s.fromSite) ", із сайту Brain" else "",
                    Modifier.padding(horizontal = 16.dp))
                if (type.card && html.isNotBlank() && card != null) {
                    if (card.second == null) Muted("Не вдалося надійно розібрати картку, тому вона показана так, як її видає Brain.",
                        Modifier.padding(horizontal = 16.dp))
                    else Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!asSite, { asSite = false }, { Text("Картка") })
                        FilterChip(asSite, { asSite = true }, { Text("Як на сайті") })
                    }
                }
                val customer = card?.second
                if (type.card && html.isNotBlank() && card == null) Loading()
                else if (customer != null && !asSite) CustomerCardView(vm, type, customer, Modifier.weight(1f).fillMaxWidth())
                else if (html.isBlank()) Notice("За цей період даних немає") else AndroidView(
                    { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = false
                            settings.blockNetworkLoads = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                        }
                    },
                    Modifier.weight(1f).fillMaxWidth(),
                    update = { if (it.tag != html) { it.tag = html; it.loadDataWithBaseURL(null, page(html), "text/html", "utf-8", null) } },
                )
            }
        }
    }
}

/** Звіт із власними стилями Brain показуємо як є, лише вміщуємо в ширину екрана: наші стилі ламали б його розмітку. */
private fun page(body: String) = if (Regex("(?i)<style").containsMatchIn(body)) """<meta name="viewport" content="width=800,minimum-scale=0.2">$body"""
else """<meta name="viewport" content="width=device-width,initial-scale=1,minimum-scale=0.3">
<style>body{font:14px sans-serif;margin:12px;color:#1a211d;background:#fff}table{border-collapse:collapse}
td,th{border:1px solid #d3dcd7;padding:6px 8px;text-align:left;vertical-align:top}th{background:#ebf0ed}</style>$body"""
