package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val CustomDarkColorScheme = darkColorScheme(
    primary = Color(0xFF00E676),
    onPrimary = Color.Black,
    secondary = Color(0xFFD3E3FD),
    onSecondary = Color.Black,
    tertiary = Color(0xFFFF5252),
    background = Color(0xFF111315),
    onBackground = Color(0xFFE1E2EC),
    surface = Color(0xFF1A1C1E),
    onSurface = Color(0xFFE1E2EC),
    surfaceVariant = Color(0xFF2E3133),
    onSurfaceVariant = Color(0xFFC4C7C5),
    outline = Color(0xFF444746)
)

private val CustomLightColorScheme = lightColorScheme(
    primary = Color(0xFF001D35), // Deep dark navy (Design HTML)
    onPrimary = Color.White,
    secondary = Color(0xFF0061A4),
    onSecondary = Color.White,
    tertiary = Color(0xFFD3E3FD), // Accent light blue container
    background = Color(0xFFFAF9F6), // Warm Bone / Editorial Background (Design HTML)
    onBackground = Color(0xFF1A1C1E), // Deep Charcoal Text (Design HTML)
    surface = Color.White, // White cards
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFF2F3F7), // Light grey highlights
    onSurfaceVariant = Color(0xFF444746), // Secondary body text (Design HTML)
    outline = Color(0xFFC4C7C5) // Dotted border / lines color
)

private val DarkColorScheme =
  darkColorScheme(primary = Purple80, secondary = PurpleGrey80, tertiary = Pink80)

private val LightColorScheme =
  lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40,
  )

@Composable
fun MyApplicationTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  // Dynamic color is disabled by default to force our premium curated theme,
  // but can be toggled if required.
  dynamicColor: Boolean = false,
  content: @Composable () -> Unit,
) {
  val colorScheme =
    when {
      dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      }

      darkTheme -> CustomDarkColorScheme
      else -> CustomLightColorScheme
    }

  MaterialTheme(colorScheme = colorScheme, typography = Typography, content = content)
}
