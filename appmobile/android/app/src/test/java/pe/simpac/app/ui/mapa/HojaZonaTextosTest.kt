package pe.simpac.app.ui.mapa

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord

/**
 * Lo que el mapa muestra de la zona del rio vigilado: el nivel y su accion en un solo parrafo (map/popups.js popupZonaRio),
 * el estado del plegable "Cómo se lee esto" para TalkBack y la oracion del rio vigilado al comienzo de la nota de la capa
 * Zonas (map/layers/zonasRio.js render).
 */
class HojaZonaTextosTest {
    @Test
    fun el_nivel_y_la_accion_van_en_un_solo_parrafo_con_la_accion_en_negrita() {
        val nivel = "El río pasó su nivel de emergencia"
        val t = nivelConAccion(nivel, Cauces.ACCION_EMERGENCIA)
        assertEquals("$nivel. ${Cauces.ACCION_EMERGENCIA}", t.text)
        val negrita = t.spanStyles.single()
        assertEquals(FontWeight.SemiBold, negrita.item.fontWeight)
        assertEquals("$nivel. ".length, negrita.start)
        assertEquals(t.text.length, negrita.end)
        // sin accion, solo el nivel y sin negrita
        val sinAccion = nivelConAccion("Sin medición reciente de ANA", null)
        assertEquals("Sin medición reciente de ANA", sinAccion.text)
        assertEquals(0, sinAccion.spanStyles.size)
    }

    @Test
    fun como_se_lee_esto_dice_si_esta_desplegado() {
        assertEquals("Desplegado", estadoPlegable(abierto = true))
        assertEquals("Plegado", estadoPlegable(abierto = false))
    }

    @Test
    fun la_nota_de_zonas_empieza_por_el_rio_vigilado() {
        val sinMedicion = "Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales."
        val estado = EstadoMapa(
            capas = setOf(Capa.ZONAS), notaVigilados = sinMedicion,
            errores = mapOf(Capa.ZONAS to "No se pudieron leer las zonas del río Mashcón."),
        )
        assertEquals("$sinMedicion No se pudieron leer las zonas del río Mashcón.", estado.nota(Capa.ZONAS))
        assertEquals(sinMedicion, estado.copy(errores = emptyMap()).nota(Capa.ZONAS))
        assertEquals("No se pudieron leer las zonas del río Mashcón.", estado.copy(notaVigilados = null).nota(Capa.ZONAS))
        assertNull(EstadoMapa().nota(Capa.ZONAS))
        // un refresco toma la de la carga nueva
        val nueva = EstadoMapa(cargando = false, notaVigilados = "Ningún río vigilado tiene señales ahora.")
        assertEquals(
            "Ningún río vigilado tiene señales ahora.",
            estadoTrasCarga(nueva, estado, emptyList(), Coord(-7.16, -78.51), refresco = true).notaVigilados,
        )
    }
}
