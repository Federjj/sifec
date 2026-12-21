package pe.simpac.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Colores de SIFEC: el azul de la marca y una escala de grises azulados (slate: #F8FAFC, #F1F5F9, #E2E8F0,
 * #94A3B8, #475569, #0F172A). La web usa grises neutros (frontend/src/index.css, hsl 0 0 %); aqui los
 * grises tiran a azul a proposito, para que fondos, bordes y contenedores acompanen al azul. Sin colores
 * dinamicos del sistema para que el semaforo (dominio/Nivel.kt) sea siempre el mismo.
 */
val AzulSifec = Color(0xFF1D4ED8)
val AzulOscuro = Color(0xFF0F172A)
val FondoClaro = Color(0xFFF8FAFC)
val TextoOscuro = Color(0xFF0F172A)
val GrisTexto = Color(0xFF475569)
val GrisBorde = Color(0xFFE2E8F0)

/* Los contenedores (surfaceContainer*, secondaryContainer, inverseSurface...) se fijan a la misma
 * escala de grises azulados (slate) que el resto: sin ellos Material 3 usaria sus neutros con tinte
 * lila en la barra inferior, los chips seleccionados, el snackbar y el indicador de "tirar para
 * actualizar".
 * `secondary` es el mismo azul que `primary`: Material 3 pinta con el la etiqueta de la pestana
 * activa de la barra inferior (el icono y el indicador van con secondaryContainer), y con otro color
 * la etiqueta salia de un tono distinto al del resto de la barra.
 * `outline` es un gris medio: lo usan los controles que no tienen otra senal (el boton y el borde del
 * interruptor apagado, el borde de los campos de texto, de los botones y chips con borde).
 * `outlineVariant` es el gris fino de las tarjetas (`bordeTarjeta`) y de los separadores. */
private val EsquemaClaro = lightColorScheme(
    primary = AzulSifec,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = AzulSifec,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    background = FondoClaro,
    onBackground = TextoOscuro,
    surface = Color.White,
    onSurface = TextoOscuro,
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = GrisTexto,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = FondoClaro,
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE8EDF3),
    surfaceContainerHighest = GrisBorde,
    outline = Color(0xFF94A3B8),
    outlineVariant = GrisBorde,
    inverseSurface = AzulOscuro,
    inverseOnSurface = FondoClaro,
    inversePrimary = Color(0xFF93C5FD),
    error = Color(0xFFB91C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B),
)

private val EsquemaOscuro = darkColorScheme(
    primary = Color(0xFF93C5FD),
    onPrimary = AzulOscuro,
    primaryContainer = Color(0xFF1E40AF),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF93C5FD),
    onSecondary = AzulOscuro,
    secondaryContainer = Color(0xFF1E3A8A),
    onSecondaryContainer = Color(0xFFDBEAFE),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFE5E7EB),
    surface = Color(0xFF111827),
    onSurface = Color(0xFFE5E7EB),
    surfaceVariant = Color(0xFF1F2937),
    onSurfaceVariant = Color(0xFFCBD5E1),
    surfaceContainerLowest = Color(0xFF0B1220),
    surfaceContainerLow = Color(0xFF111827),
    surfaceContainer = Color(0xFF1F2937),
    surfaceContainerHigh = Color(0xFF273445),
    surfaceContainerHighest = Color(0xFF334155),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF334155),
    inverseSurface = Color(0xFFE5E7EB),
    inverseOnSurface = AzulOscuro,
    inversePrimary = AzulSifec,
    error = Color(0xFFFCA5A5),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFECACA),
)

/** Cifras tabulares (OpenType "tnum"): cada digito ocupa lo mismo, asi horas, distancias y contadores no bailan al cambiar. */
private const val CIFRAS_TABULARES = "tnum"

private val BaseMaterial = Typography()

private fun estilo(peso: FontWeight?, tamano: TextUnit, alto: TextUnit): TextStyle =
    TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = peso, fontSize = tamano, lineHeight = alto, fontFeatureSettings = CIFRAS_TABULARES)

private fun TextStyle.deSifec(): TextStyle = copy(fontFamily = FontFamily.SansSerif, fontFeatureSettings = CIFRAS_TABULARES)

/**
 * Tipografia: la sans del sistema (Roboto), pesos hasta SemiBold (600; los titulares eran Bold) y cifras
 * tabulares en todos los estilos: Roboto ya trae los digitos del mismo ancho, pero las fuentes de algunos
 * fabricantes no. Los estilos que la app no define (display, headlineSmall, titleSmall, labelMedium,
 * labelSmall) son los de Material 3 con la misma familia y las cifras tabulares.
 */
val TipografiaSifec = Typography(
    displayLarge = BaseMaterial.displayLarge.deSifec(),
    displayMedium = BaseMaterial.displayMedium.deSifec(),
    displaySmall = BaseMaterial.displaySmall.deSifec(),
    headlineLarge = estilo(FontWeight.SemiBold, 30.sp, 36.sp),
    headlineMedium = estilo(FontWeight.SemiBold, 24.sp, 30.sp),
    headlineSmall = BaseMaterial.headlineSmall.deSifec(),
    titleLarge = estilo(FontWeight.SemiBold, 20.sp, 26.sp),
    titleMedium = estilo(FontWeight.SemiBold, 16.sp, 22.sp),
    titleSmall = BaseMaterial.titleSmall.deSifec(),
    bodyLarge = estilo(null, 16.sp, 24.sp),
    bodyMedium = estilo(null, 14.sp, 20.sp),
    bodySmall = estilo(null, 12.sp, 16.sp),
    labelLarge = estilo(FontWeight.Medium, 14.sp, TextUnit.Unspecified),
    labelMedium = BaseMaterial.labelMedium.deSifec(),
    labelSmall = BaseMaterial.labelSmall.deSifec(),
)

/** Esquinas: small 8 dp (franjas, chips de texto), medium 14 dp (tarjetas), large 20 dp (hojas, fotos). */
val FormasSifec = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun SifecTheme(oscuro: Boolean = isSystemInDarkTheme(), contenido: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (oscuro) EsquemaOscuro else EsquemaClaro,
        typography = TipografiaSifec,
        shapes = FormasSifec,
        content = contenido,
    )
}
