package ua.brainopt.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Додаток завжди темний, незалежно від теми телефону. Тло вікна в res/values/strings.xml має збігатися з background. */
private val Night = darkColorScheme(
    primary = Color(0xFF5CE0B4), onPrimary = Color(0xFF00281B),
    primaryContainer = Color(0xFF143A2F), onPrimaryContainer = Color(0xFFA9F0D6),
    secondary = Color(0xFF9DB8AE), onSecondary = Color(0xFF0E1F19),
    secondaryContainer = Color(0xFF1B3A31), onSecondaryContainer = Color(0xFFBDF3DF),
    tertiary = Color(0xFFF4C063), onTertiary = Color(0xFF2A1C00),
    tertiaryContainer = Color(0xFF3A2C10), onTertiaryContainer = Color(0xFFFFDD9E),
    error = Color(0xFFFF8F84), onError = Color(0xFF3B0906),
    errorContainer = Color(0xFF43201D), onErrorContainer = Color(0xFFFFC9C2),
    background = Color(0xFF0A0F0D), onBackground = Color(0xFFE9F0ED),
    surface = Color(0xFF0A0F0D), onSurface = Color(0xFFE9F0ED),
    surfaceDim = Color(0xFF0A0F0D), surfaceBright = Color(0xFF2B3833),
    surfaceContainerLowest = Color(0xFF070B0A), surfaceContainerLow = Color(0xFF121917),
    surfaceContainer = Color(0xFF161E1B), surfaceContainerHigh = Color(0xFF1B2521), surfaceContainerHighest = Color(0xFF24302B),
    surfaceVariant = Color(0xFF212B27), onSurfaceVariant = Color(0xFF94A59E),
    outline = Color(0xFF5B6B65), outlineVariant = Color(0xFF212C28),
    inverseSurface = Color(0xFF2B3833), inverseOnSurface = Color(0xFFE9F0ED), inversePrimary = Color(0xFF5CE0B4),
)

/** Кольори розділів, яких немає в палітрі Material: відвантаження й продажі. */
val SHIPPING = Color(0xFF8AB8FF)
val SELLING = Color(0xFFBBA7FF)

private val Type = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = t.titleMedium.copy(letterSpacing = 0.sp),
        bodyLarge = t.bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = t.bodyMedium.copy(letterSpacing = 0.sp),
        labelMedium = t.labelMedium.copy(letterSpacing = 0.1.sp),
    )
}

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(Night, Corners, Type, content)

/** Тло картки із сальдо: зелене для переплати, червоне для боргу. */
fun heroBrush(debt: Boolean) = Brush.linearGradient(
    if (debt) listOf(Color(0xFF5A2824), Color(0xFF2E1816), Color(0xFF171312))
    else listOf(Color(0xFF17594A), Color(0xFF10332A), Color(0xFF101A17)),
)
