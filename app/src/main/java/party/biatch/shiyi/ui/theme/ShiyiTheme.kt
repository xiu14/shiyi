package party.biatch.shiyi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import party.biatch.shiyi.R

val BrandSerif = FontFamily(Font(R.font.noto_serif_sc_semibold, FontWeight.SemiBold))
val CalendarDay = TextStyle(fontFamily = BrandSerif, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 32.sp)

data class ShiyiColors(val userBubble: Color, val sourceChip: Color)
val LocalShiyiColors = staticCompositionLocalOf { ShiyiColors(Color(0xFFE9DFCF), Color(0xFFEFE5D7)) }

private val Paper = lightColorScheme(
    background = Color(0xFFF5F0E6), surface = Color(0xFFFCF8F0), surfaceVariant = Color(0xFFF0E8DB),
    onBackground = Color(0xFF24221F), onSurface = Color(0xFF24221F), onSurfaceVariant = Color(0xFF746D63),
    outline = Color(0xFFDED5C6), outlineVariant = Color(0xFFDED5C6), primary = Color(0xFF8C6B4F),
    onPrimary = Color(0xFFFCF8F0), primaryContainer = Color(0xFFE9DFCF), onPrimaryContainer = Color(0xFF24221F),
    secondary = Color(0xFF63745E), onSecondary = Color(0xFFFCF8F0),
    // 分段按钮选中态、滑块未选中轨道用 secondaryContainer；不定义会落到 Material 默认的淡紫色
    secondaryContainer = Color(0xFFE9DFCF), onSecondaryContainer = Color(0xFF24221F), error = Color(0xFF8A5B50),
    surfaceContainer = Color(0xFFFCF8F0), surfaceContainerHigh = Color(0xFFF0E8DB), surfaceContainerHighest = Color(0xFFF0E8DB),
    surfaceContainerLow = Color(0xFFFCF8F0), surfaceContainerLowest = Color(0xFFF5F0E6), surfaceTint = Color(0xFF8C6B4F),
)
private val Night = darkColorScheme(
    background = Color(0xFF10161D), surface = Color(0xFF192129), surfaceVariant = Color(0xFF202A33),
    onBackground = Color(0xFFECE7DE), onSurface = Color(0xFFECE7DE), onSurfaceVariant = Color(0xFF9EA7AD),
    outline = Color(0xFF313D47), outlineVariant = Color(0xFF313D47), primary = Color(0xFFD1A36F),
    onPrimary = Color(0xFF10161D), primaryContainer = Color(0xFF3A3026), onPrimaryContainer = Color(0xFFECE7DE),
    secondary = Color(0xFF7E9B83), onSecondary = Color(0xFF10161D),
    secondaryContainer = Color(0xFF3A3026), onSecondaryContainer = Color(0xFFECE7DE), error = Color(0xFFD1907D),
    surfaceContainer = Color(0xFF192129), surfaceContainerHigh = Color(0xFF202A33), surfaceContainerHighest = Color(0xFF202A33),
    surfaceContainerLow = Color(0xFF192129), surfaceContainerLowest = Color(0xFF10161D), surfaceTint = Color(0xFFD1A36F),
)
private fun sans(size: Int, height: Float, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.Default, fontWeight = weight, fontSize = size.sp, lineHeight = height.sp, letterSpacing = 0.sp,
    fontFeatureSettings = "tnum",
)
private val Type = Typography(
    displayLarge = TextStyle(fontFamily = BrandSerif, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.2).sp),
    headlineLarge = sans(22, 28f, FontWeight.SemiBold), headlineMedium = sans(20, 26f, FontWeight.SemiBold),
    titleLarge = sans(18, 24f, FontWeight.Medium), titleMedium = sans(16, 22f, FontWeight.Medium),
    bodyLarge = sans(16, 25.6f), bodyMedium = sans(14, 21f),
    labelLarge = sans(13, 18f, FontWeight.Medium), labelMedium = sans(12, 16f, FontWeight.Medium), labelSmall = sans(11, 15f),
)
object Spacing {
    val xxs = 4.dp; val xs = 8.dp; val sm = 12.dp; val md = 16.dp
    val lg = 20.dp; val xl = 24.dp; val xxl = 32.dp; val xxxl = 40.dp
}
@Composable
fun ShiyiTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalShiyiColors provides if (darkTheme) ShiyiColors(Color(0xFF3A3026), Color(0xFF3A3026)) else ShiyiColors(Color(0xFFE9DFCF), Color(0xFFEFE5D7))) {
        MaterialTheme(colorScheme = if (darkTheme) Night else Paper, typography = Type, content = content)
    }
}
