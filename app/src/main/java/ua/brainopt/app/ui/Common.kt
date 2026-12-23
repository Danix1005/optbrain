@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.composables.icons.lucide.*
import ua.brainopt.app.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) =
    Group(modifier, onClick) { Column(Modifier.padding(16.dp), content = content) }

/** Панель без внутрішніх відступів: для рядків, які натискаються на всю ширину. */
@Composable
fun Group(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = MaterialTheme.shapes.large
    Surface(
        modifier.fillMaxWidth().clip(shape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), content = content,
    )
}

/** Іконка на підкладці того самого кольору. */
@Composable
fun IconTile(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.primary, size: Dp = 40.dp) =
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(tint.copy(alpha = 0.13f)), Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.5f), tint = tint)
    }

/** Стрілка в кінці рядка, який щось відкриває. */
@Composable
fun Chevron() = Icon(Lucide.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.outline)

/** Рядок-посилання з іконкою. Кілька таких рядків складають у Group і розділяють Hairline. */
@Composable
fun LinkRow(icon: ImageVector, title: String, subtitle: String = "", tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp, 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        IconTile(icon, tint, 36.dp)
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle.isNotBlank()) Muted(subtitle)
        }
        Chevron()
    }

@Composable
fun Hairline(modifier: Modifier = Modifier) = HorizontalDivider(modifier, color = MaterialTheme.colorScheme.outlineVariant)

/** Вміст кнопки з іконкою. */
@Composable
fun ActionLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Choice(selected: Boolean, text: String, icon: ImageVector? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    FilterChip(selected, onClick, { Text(text) }, shape = CircleShape,
        leadingIcon = icon?.let { { Icon(it, null, Modifier.size(16.dp)) } },
        colors = FilterChipDefaults.filterChipColors(containerColor = c.surfaceContainerLow, labelColor = c.onSurfaceVariant, iconColor = c.onSurfaceVariant,
            selectedContainerColor = c.primaryContainer, selectedLabelColor = c.onPrimaryContainer, selectedLeadingIconColor = c.onPrimaryContainer),
        border = FilterChipDefaults.filterChipBorder(true, selected, borderColor = c.outlineVariant, selectedBorderColor = c.primary.copy(alpha = 0.35f),
            selectedBorderWidth = 1.dp))
}

/** Велика сума: копійки й валюта дрібніші та тьмяніші за цілу частину. */
fun bigMoney(text: String): AnnotatedString = buildAnnotatedString {
    val cents = text.lastIndexOf(',').let { if (it < 0) text.length else it }
    append(text.substring(0, cents))
    withStyle(SpanStyle(fontSize = 0.62.em, color = Color.White.copy(alpha = 0.62f))) { append(text.substring(cents)) }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) = Text(
    text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = maxLines, overflow = TextOverflow.Ellipsis,
)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
fun Fact(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Muted(label, Modifier.weight(0.42f))
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

@Composable
fun Tag(text: String, warm: Boolean = false, strong: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val (bg, fg) = when {
        warm -> c.tertiaryContainer to c.onTertiaryContainer
        strong -> c.primaryContainer to c.onPrimaryContainer
        else -> c.surfaceVariant to c.onSurfaceVariant
    }
    Text(text, Modifier.clip(CircleShape).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
        color = fg, style = MaterialTheme.typography.labelMedium)
}

@Composable
fun Notice(title: String, text: String = "", action: String? = null, icon: ImageVector = Lucide.Info, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IconTile(icon, MaterialTheme.colorScheme.secondary, 56.dp); Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) FilledTonalButton(onAction, Modifier.padding(top = 8.dp)) { Text(action) }
    }
}

@Composable
fun Loading() = Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator() }

/** Потягнути, щоб оновити. Значок ховається лише після зміни стану, тож pulled потрібен і тоді, коли завантаження не почалося. */
@Composable
fun Refreshable(loading: Boolean, visible: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled, loading) { if (!loading) pulled = false }
    PullToRefreshBox(pulled || loading && visible, { pulled = true; onRefresh() }, modifier, content = content)
}

/** Кінець списку: завантаження наступної сторінки, помилка або порожній стан. */
fun <T> LazyListScope.feedTail(feed: Feed<T>, empty: String, hint: String, loadMore: () -> Unit, retry: () -> Unit) {
    // Без ключа: інакше список тримається за цей елемент і після завантаження опиняється внизу.
    item {
        when {
            feed.error != null -> Notice("Не вдалося завантажити", feed.error!!, "Повторити", Lucide.TriangleAlert,
                if (feed.items.isEmpty()) retry else loadMore)
            feed.loading -> Loading()
            feed.loaded && feed.items.isEmpty() -> Notice(empty, hint, icon = Lucide.SearchX)
            feed.hasMore -> LaunchedEffect(feed.items.size) { loadMore() }
        }
    }
}

fun stamp(time: Long): String = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))

private fun LocalDate.millis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.date(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@Composable
fun PeriodChips(period: Period, presets: List<Long>, maxDays: Long? = null, onChange: (Period) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val preset = presets.firstOrNull { it == period.days && (period.rolling || Period.last(it) == period) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { d ->
            Choice(d == preset, if (d == 1L) "Сьогодні" else "$d днів") { onChange(Period.last(d)) }
        }
        Choice(preset == null, if (preset == null) "${period.from.format(apiDate)} – ${period.to.format(apiDate)}" else "Свій період",
            Lucide.CalendarRange) { picking = true }
    }
    if (picking) {
        val state = rememberDateRangePickerState(period.from.millis(), period.to.millis())
        val from = state.selectedStartDateMillis?.date()
        val to = state.selectedEndDateMillis?.date()
        val picked = if (from != null && to != null) Period(from, to) else null
        val tooLong = maxDays != null && picked != null && picked.days > maxDays
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({ picking = false; picked?.let(onChange) }, enabled = picked != null && !tooLong) { Text("Показати") }
            },
            dismissButton = { TextButton({ picking = false }) { Text("Скасувати") } },
        ) {
            DateRangePicker(state, Modifier.weight(1f), title = {
                Text(if (tooLong) "Максимум $maxDays днів" else "Оберіть період", Modifier.padding(24.dp, 16.dp),
                    color = if (tooLong) MaterialTheme.colorScheme.error else Color.Unspecified)
            }, headline = {
                // Власний заголовок Material не вміщає двох українських дат і ламає їх посередині.
                Text("${from?.format(apiDate) ?: "…"} – ${to?.format(apiDate) ?: "…"}",
                    Modifier.padding(start = 24.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleLarge, fontSize = 18.sp)
            })
        }
    }
}

@Composable
fun DateDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val today = LocalDate.now().millis()
    val state = rememberDatePickerState(maxOf(initial.millis(), today), selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
    })
    DatePickerDialog(onDismiss, {
        TextButton({ state.selectedDateMillis?.let { onPick(it.date()) } }, enabled = state.selectedDateMillis != null) { Text("Обрати") }
    }, dismissButton = { TextButton(onDismiss) { Text("Скасувати") } }) { DatePicker(state) }
}

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismiss, { TextButton({ onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onDismiss) { Text("Скасувати") } }, title = { Text(title) },
    text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
)

@Composable
fun fieldColors() = MaterialTheme.colorScheme.let { c ->
    OutlinedTextFieldDefaults.colors(focusedContainerColor = c.surfaceContainerLow, unfocusedContainerColor = c.surfaceContainerLow,
        unfocusedBorderColor = c.outlineVariant, focusedBorderColor = c.primary.copy(alpha = 0.7f),
        unfocusedLeadingIconColor = c.onSurfaceVariant, unfocusedPlaceholderColor = c.onSurfaceVariant)
}

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, onSearch: () -> Unit, onClear: () -> Unit, type: KeyboardType = KeyboardType.Text) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) }, shape = MaterialTheme.shapes.medium, colors = fieldColors(),
        leadingIcon = { Icon(Lucide.Search, null, Modifier.size(20.dp)) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClear) { Icon(Lucide.X, "Очистити", Modifier.size(20.dp)) } },
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch() }),
    )
}

/** Екран другого рівня з кнопкою «Назад». */
@Composable
fun SubScreen(
    title: String, onBack: () -> Unit, bottom: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) =
    Scaffold(
        topBar = {
            TopAppBar({ Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
                IconButton(onBack) { Icon(Lucide.ArrowLeft, "Назад") }
            }, actions = actions)
        }, bottomBar = bottom, content = content,
    )

/** Кнопки внизу екрана. Якщо в один рядок не вміщаються, наприклад через великий шрифт, переходять на наступний. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BottomActions(content: @Composable RowScope.() -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        Hairline()
        FlowRow(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp, 12.dp), Arrangement.spacedBy(10.dp),
            Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
fun SwitchRow(text: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f)); Switch(value, onChange)
    }
