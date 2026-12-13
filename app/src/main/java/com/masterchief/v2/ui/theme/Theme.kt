package com.masterchief.v2.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.masterchief.v2.R

object Spartan {
    val Void = Color(0xFF020509)
    val Visor = Color(0xFF03070B)
    val Panel = Color(0xFF07131C)
    val PanelHi = Color(0xFF0B1E2A)
    val Holo = Color(0xFF4FD8FF)       // Cortana blue
    val HoloDeep = Color(0xFF1C7FD6)
    val HoloViolet = Color(0xFF8C7BFF)
    val Armor = Color(0xFF7FA650)      // Master Chief green
    val ArmorDark = Color(0xFF3E5A2A)
    val Visorgold = Color(0xFFE8B04A)  // visor gold
    val Text = Color(0xFFD9F4FF)
    val TextDim = Color(0xFF7FA3B5)
    val Danger = Color(0xFFFF4D5E)
    val Ok = Color(0xFF52F2A8)
}

val Orbitron = FontFamily(
    Font(R.font.orbitron_medium, FontWeight.Medium),
    Font(R.font.orbitron_bold, FontWeight.Bold),
    Font(R.font.orbitron_black, FontWeight.Black),
)

val Rajdhani = FontFamily(
    Font(R.font.rajdhani_regular, FontWeight.Normal),
    Font(R.font.rajdhani_medium, FontWeight.Medium),
    Font(R.font.rajdhani_semibold, FontWeight.SemiBold),
    Font(R.font.rajdhani_bold, FontWeight.Bold),
)

val TechMono = FontFamily(Font(R.font.sharetech_mono, FontWeight.Normal))

private val SpartanTypography = Typography(
    displayLarge = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Black, fontSize = 34.sp, letterSpacing = 4.sp),
    headlineMedium = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = 3.sp),
    titleLarge = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = 2.sp),
    titleMedium = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 2.sp),
    titleSmall = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 2.sp),
    bodyLarge = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Orbitron, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp),
    labelMedium = TextStyle(fontFamily = TechMono, fontSize = 12.sp, letterSpacing = 1.sp),
    labelSmall = TextStyle(fontFamily = TechMono, fontSize = 10.sp, letterSpacing = 1.sp),
)

@Composable
fun SpartanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Spartan.Holo,
            onPrimary = Spartan.Void,
            secondary = Spartan.Armor,
            tertiary = Spartan.Visorgold,
            background = Spartan.Visor,
            surface = Spartan.Panel,
            onSurface = Spartan.Text,
            onBackground = Spartan.Text,
            error = Spartan.Danger,
            outline = Spartan.Holo.copy(alpha = 0.4f),
        ),
        typography = SpartanTypography,
        content = content,
    )
}
