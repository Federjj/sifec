package pe.simpac.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.HojaZonaTextos
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.TonoZona
import pe.simpac.app.ui.mapa.ComoSeLee
import pe.simpac.app.ui.mapa.HojaZona
import pe.simpac.app.ui.mapa.ZonaDibujo
import pe.simpac.app.ui.theme.SifecTheme

/**
 * La hoja de una zona del rio vigilado montada con Compose (sin red ni Supabase): el nivel y su accion se parten dentro
 * del ancho de la hoja con letra grande (un solo texto con Modifier.weight(1f) junto al cuadrito) y "Cómo se lee esto"
 * es un boton que TalkBack lee con su estado, antes y despues del toque. HojaZonaTextosTest prueba los textos; esta, el
 * armado.
 */
@RunWith(AndroidJUnit4::class)
class HojaZonaTest {
    @get:Rule
    val regla = createComposeRule()

    private val CUADRO = Geometria.Poligonos(
        listOf(listOf(listOf(Coord(-7.15, -78.53), Coord(-7.15, -78.51), Coord(-7.13, -78.51), Coord(-7.13, -78.53), Coord(-7.15, -78.53)))),
    )

    private val ZONA = ZonaDibujo(
        clave = "mashcon-bajo", rioAna = "mashcon", nombreRio = "Río Mashcón", tipo = "estimada", subtipo = "bajo_2m",
        nivel = NivelZona.EMERGENCIA, poligonos = CUADRO, caja = GeoJson.caja(CUADRO)!!, areaKm2 = 0.5, nombre = null, texto = null,
        metodo = null, fuente = null, licencia = null, nota = null, atribucion = null,
        estadoZona = EstadoZona(NivelZona.EMERGENCIA, null, emptyList(), emptyList(), null), estacion = "Mashcón", esMashcon = true,
        tono = TonoZona.EMERGENCIA,
        hoja = HojaZonaTextos(
            titulo = "Zona baja junto al río Mashcón", meta = listOf("Río Mashcón", "Cajamarca"),
            nivel = NivelZona.EMERGENCIA.titulo, accion = Cauces.ACCION_EMERGENCIA,
        ),
    )

    @Test
    fun el_nivel_y_su_accion_quedan_dentro_del_ancho_de_la_hoja_con_letra_grande() {
        regla.setContent {
            val d = LocalDensity.current
            // la letra al doble (Ajustes de Android, accesibilidad): el parrafo se parte, no se sale de la hoja
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                SifecTheme {
                    Box(Modifier.width(320.dp).testTag("hoja")) { HojaZona(ZONA, 1_792_501_500_000L) }
                }
            }
        }
        val hoja = regla.onNodeWithTag("hoja").getBoundsInRoot()
        val parrafo = regla.onNodeWithText(Cauces.ACCION_EMERGENCIA, substring = true)
        parrafo.assertIsDisplayed()
        val texto = parrafo.getBoundsInRoot()
        assertTrue("el parrafo $texto se sale de la hoja $hoja", texto.left >= hoja.left && texto.right <= hoja.right)
        // se parte en varios renglones (con letra grande no cabe en uno)
        assertTrue("el parrafo $texto quedo en un renglon", texto.bottom - texto.top > 48.dp)
    }

    @Test
    fun como_se_lee_esto_dice_si_esta_desplegado_antes_y_despues_del_toque() {
        regla.setContent { SifecTheme { ComoSeLee("Los colores de las zonas dicen cómo está el río.") } }
        val boton = regla.onNodeWithText("Cómo se lee esto")
        boton.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        boton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Plegado"))
        regla.onNodeWithText("Los colores de las zonas dicen cómo está el río.").assertDoesNotExist()
        boton.performClick()
        boton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Desplegado"))
        regla.onNodeWithText("Los colores de las zonas dicen cómo está el río.").assertIsDisplayed()
        boton.performClick()
        boton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Plegado"))
    }
}
