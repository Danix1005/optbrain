@file:OptIn(ExperimentalMaterial3Api::class)

package ua.brainopt.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import ua.brainopt.app.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val Light = lightColorScheme(
    primary = Color(0xFF17594A), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE9DE), onPrimaryContainer = Color(0xFF06251D),
    secondary = Color(0xFF4A635A), secondaryContainer = Color(0xFFDCEAE3), onSecondaryContainer = Color(0xFF142A22),
    tertiary = Color(0xFF8A5A00), tertiaryContainer = Color(0xFFFFE2B0), onTertiaryContainer = Color(0xFF2E1D00),
    background = Color(0xFFF4F7F5), surface = Color(0xFFF4F7F5), surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEBF0ED),
    surfaceContainerHigh = Color(0xFFF7FAF8), surfaceContainerHighest = Color(0xFFDFE7E3), outline = Color(0xFF8A9791), surfaceVariant = Color(0xFFE1E8E4), onSurfaceVariant = Color(0xFF4B5751),
    outlineVariant = Color(0xFFD3DCD7),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FD3BC), onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF1D4F41), onPrimaryContainer = Color(0xFFCFE9DE),
    secondary = Color(0xFFB3CCC1), secondaryContainer = Color(0xFF344C43), onSecondaryContainer = Color(0xFFDCEAE3),
    tertiary = Color(0xFFF4BE63), tertiaryContainer = Color(0xFF5C3F0A), onTertiaryContainer = Color(0xFFFFE2B0),
    background = Color(0xFF101512), surface = Color(0xFF101512), surfaceContainerLow = Color(0xFF1A211D),
    surfaceContainer = Color(0xFF1E2622),
    surfaceContainerHigh = Color(0xFF222B27), surfaceContainerHighest = Color(0xFF2E3934), outline = Color(0xFF7F8C86),
    surfaceVariant = Color(0xFF33403A), onSurfaceVariant = Color(0xFFB9C6C0), outlineVariant = Color(0xFF33403A),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) =
    MaterialTheme(if (isSystemInDarkTheme()) Dark else Light, content = content)

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier.fillMaxWidth().clip(shape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) { Column(Modifier.padding(14.dp), content = content) }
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
    Text(text, Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp),
        color = fg, style = MaterialTheme.typography.labelMedium)
}

@Composable
fun Notice(title: String, text: String = "", action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) FilledTonalButton(onAction, Modifier.padding(top = 8.dp)) { Text(action) }
    }
}

@Composable
fun Loading() = Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { CircularProgressIndicator() }

/** Кінець списку: завантаження наступної сторінки, помилка або порожній стан. */
fun <T> LazyListScope.feedTail(feed: Feed<T>, empty: String, hint: String, loadMore: () -> Unit, retry: () -> Unit) {
    // Без ключа: інакше список тримається за цей елемент і після завантаження опиняється внизу.
    item {
        when {
            feed.error != null -> Notice("Не вдалося завантажити", feed.error!!, "Повторити",
                if (feed.items.isEmpty()) retry else loadMore)
            feed.loading -> Loading()
            feed.loaded && feed.items.isEmpty() -> Notice(empty, hint)
            feed.hasMore -> LaunchedEffect(feed.items.size) { loadMore() }
        }
    }
}

private fun LocalDate.millis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.date(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@Composable
fun PeriodChips(period: Period, presets: List<Long>, maxDays: Long? = null, onChange: (Period) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val preset = presets.firstOrNull { Period.last(it) == period }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { d ->
            FilterChip(d == preset, { onChange(Period.last(d)) }, { Text(if (d == 1L) "Сьогодні" else "$d днів") })
        }
        FilterChip(preset == null, { picking = true },
            { Text(if (preset == null) "${period.from.format(apiDate)} – ${period.to.format(apiDate)}" else "Свій період") },
            leadingIcon = { Icon(Icons.Outlined.DateRange, null, Modifier.size(18.dp)) })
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
    dismissButton = { TextButton(onDismiss) { Text("Скасувати") } }, title = { Text(title) }, text = { Text(text) },
)

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, onSearch: () -> Unit, onClear: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) }, shape = RoundedCornerShape(12.dp),
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClear) { Icon(Icons.Outlined.Close, "Очистити") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch() }),
    )
}

/** Екран другого рівня з кнопкою «Назад». */
@Composable
fun SubScreen(title: String, onBack: () -> Unit, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) =
    Scaffold(
        topBar = {
            TopAppBar({ Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад") }
            })
        }, bottomBar = bottom, content = content,
    )

@Composable
fun BottomActions(content: @Composable RowScope.() -> Unit) = Surface(shadowElevation = 8.dp) {
    Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(16.dp, 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
fun SwitchRow(text: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f)); Switch(value, onChange)
    }
