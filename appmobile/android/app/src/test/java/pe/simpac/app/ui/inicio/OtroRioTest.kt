package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Nivel

/** La linea del medidor cuando es de otro rio que el del chip (los casos de zonaAhora.test.js lineaOtroRio). */
class OtroRioTest {
    private val ichu = RioLinea("ichu", "Río Ichu", 150.0)
    private val mantaro = RioLinea("mantaro", "Río Mantaro", 25_000.0, trazado = true)

    @Test
    fun el_rio_con_medicion_mas_cercano_o_con_estacion_de_ana() {
        assertEquals(
            "El río con medición más cercano: el Mantaro, estación La Mejorada de ANA, a 29 km.",
            OtroRio.linea(ichu, mantaro, listOf(mantaro), "La Mejorada", 28.7, fresca = true),
        )
        assertEquals("El río con medición más cercano: el Mantaro.", OtroRio.linea(ichu, mantaro, listOf(mantaro), fresca = true))
        // sin una lectura que valga hoy (el corte de ANA): no se dice "medición" ni se repite "de ANA" (Huancavelica hoy)
        assertEquals(
            "El río con estación de ANA más cercano: el Mantaro, estación La Mejorada, a 29 km.",
            OtroRio.linea(ichu, mantaro, listOf(mantaro), "La Mejorada", 28.7, fresca = false),
        )
        assertEquals(
            OtroRio.linea(ichu, mantaro, listOf(mantaro), "La Mejorada", 28.7, fresca = false),
            OtroRio.linea(ichu, mantaro, listOf(mantaro), "La Mejorada", 28.7),
        )
    }

    @Test
    fun un_rio_sin_estacion_elegido_por_su_aviso_hidrologico() {
        val biabo = RioLinea("biabo", "Río Biabo", 9_000.0, trazado = true, nivel = Nivel.ALERTA, conEstacion = false, conAviso = true)
        assertEquals("El río más cercano con aviso hidrológico de SENAMHI: el Biabo.", OtroRio.linea(ichu, biabo, listOf(biabo)))
    }

    @Test
    fun el_mismo_rio_o_un_chip_sin_rio_cercano_no_tienen_linea() {
        assertNull(OtroRio.linea(RioLinea("mantaro", "Río Mantaro", 25_000.0), mantaro, listOf(mantaro), "La Mejorada", 28.7))
        assertNull(OtroRio.linea(ichu.copy(metros = 40_000.0), mantaro, listOf(mantaro), "La Mejorada", 28.7))
        assertNull(OtroRio.linea(null, mantaro))
        assertNull(OtroRio.linea(ichu, null))
    }

    @Test
    fun el_de_nivel_mas_alto_o_el_vigilado_a_igual_nivel() {
        // otro rio con medicion mas cerca, pero el del medidor tiene el nivel mas alto
        val cachi = RioLinea("cachi", "Río Cachi", 5_000.0, trazado = true)
        val enAlerta = mantaro.copy(nivel = Nivel.ALERTA)
        assertEquals(
            "El río cercano con el nivel más alto: el Mantaro, estación La Mejorada de ANA, a 29 km.",
            OtroRio.linea(ichu, enAlerta, listOf(cachi, enAlerta), "La Mejorada", 28.7),
        )
        // a igual nivel manda el rio vigilado (el Mashcon), aunque un trazo con medicion quede mas cerca
        val chonta = RioLinea("chonta", "Río Chonta", 500.0, trazado = true)
        val mashcon = RioLinea("mashcon", "Río Mashcón", 3_000.0)
        assertEquals(
            "El río vigilado más cercano: el Mashcón, estación Mashcón de ANA, a 3,8 km.",
            OtroRio.linea(chonta, mashcon, listOf(mashcon, chonta), "Mashcón", 3.8, fresca = true),
        )
        // "sin datos" no es un nivel mas alto que "sin señales" (los dos cuentan como normal)
        assertEquals(
            "El río vigilado más cercano: el Mashcón, estación Mashcón de ANA, a 3,8 km.",
            OtroRio.linea(chonta, mashcon.copy(nivel = Nivel.SIN_DATO), listOf(mashcon, chonta), "Mashcón", 3.8, fresca = true),
        )
    }

    @Test
    fun sin_un_nivel_mas_alto_no_se_dice_el_nivel_mas_alto() {
        // el Mashcon sin datos (su ultima lectura tiene mas de 30 h) a 1,4 km y el Crisnejas en normal a 24 km: los dos
        // cuentan como normal. La web deja al Mashcon en el medidor; la app mide el Crisnejas y no dice "el nivel más alto"
        // (queda la linea de su estacion de siempre)
        val mashcon = RioLinea("mashcon", "Río Mashcón", 1_400.0)
        val crisnejas = RioLinea("crisnejas", "Río Crisnejas", 24_000.0, trazado = true, nivel = Nivel.NORMAL)
        assertNull(OtroRio.linea(mashcon, crisnejas, listOf(mashcon.copy(nivel = Nivel.SIN_DATO), crisnejas), "San Marcos", 24.0, fresca = true))
        // uno mas cerca con el mismo nivel (aviso) o con uno mas alto, tampoco
        val enAviso = crisnejas.copy(nivel = Nivel.AVISO)
        assertNull(OtroRio.linea(mashcon, enAviso, listOf(mashcon.copy(nivel = Nivel.AVISO), enAviso), "San Marcos", 24.0))
        assertNull(OtroRio.linea(mashcon, crisnejas, listOf(mashcon.copy(nivel = Nivel.ALERTA), crisnejas), "San Marcos", 24.0))
    }

    @Test
    fun un_rio_mas_alto_sin_estacion_de_ana_no_deja_decir_el_nivel_mas_alto() {
        // Cajamarca a 1 km del Mashcon: el medidor es del Crisnejas en alerta (San Marcos, a 24 km), el Chonta (a 10 km)
        // esta en normal y el Namora, sin estacion de ANA, tiene un aviso hidrologico rojo de crecida. El Namora no entra
        // entre los candidatos (no tiene medicion de ANA ni distancia), pero esta mas alto: la frase no seria cierta
        val mashcon = RioLinea("mashcon", "Río Mashcón", 1_000.0)
        val chonta = RioLinea("chonta", "Río Chonta", 10_000.0, trazado = true, nivel = Nivel.NORMAL, conEstacion = true)
        val crisnejas = RioLinea("crisnejas", "Río Crisnejas", 24_000.0, trazado = true, nivel = Nivel.ALERTA, conEstacion = true)
        val namora = RioLinea("namora", "Río Namora", null, trazado = true, nivel = Nivel.EMERGENCIA, conAviso = true)
        assertEquals(
            "El río cercano con el nivel más alto: el Crisnejas, estación San Marcos de ANA, a 24 km.",
            OtroRio.linea(mashcon, crisnejas, listOf(chonta, crisnejas), "San Marcos", 24.0, otros = listOf(mashcon, chonta, crisnejas)),
        )
        assertNull(OtroRio.linea(mashcon, crisnejas, listOf(chonta, crisnejas), "San Marcos", 24.0, otros = listOf(mashcon, chonta, crisnejas, namora)))
        // el vigilado mas alto que el del medidor, aunque no tenga lectura, tampoco
        assertNull(OtroRio.linea(mashcon, crisnejas, listOf(chonta, crisnejas), "San Marcos", 24.0, otros = listOf(mashcon.copy(nivel = Nivel.EMERGENCIA), chonta, crisnejas)))
        // uno al mismo nivel que el del medidor (y mas lejos) no lo cambia
        assertEquals(
            "El río cercano con el nivel más alto: el Crisnejas, estación San Marcos de ANA, a 24 km.",
            OtroRio.linea(mashcon, crisnejas, listOf(chonta, crisnejas), "San Marcos", 24.0, otros = listOf(chonta, crisnejas, namora.copy(nivel = Nivel.ALERTA))),
        )
    }

    @Test
    fun la_estacion_suelta_y_la_quebrada() {
        // sin rio con medicion a 30 km o menos: la estacion suelta (el lago Titicaca en Puno)
        val titicaca = RioLinea(null, "Lago Titicaca", null, suelta = true)
        val coata = RioLinea("coata", "Río Coata", 9_000.0)
        assertEquals(
            "La medición más cercana: el lago Titicaca, estación Muelle Enafer de ANA, a 800 m.",
            OtroRio.linea(coata, titicaca, emptyList(), "Muelle Enafer", 0.8, fresca = true),
        )
        assertEquals(
            "La estación de ANA más cercana: el lago Titicaca, estación Muelle Enafer, a 800 m.",
            OtroRio.linea(coata, titicaca, emptyList(), "Muelle Enafer", 0.8, fresca = false),
        )
        // una quebrada se nombra como tal
        assertEquals(
            "El río con medición más cercano: la quebrada Ingenio.",
            OtroRio.linea(ichu, mantaro.copy(id = "ingenio", nombre = "Quebrada Ingenio"), emptyList(), fresca = true),
        )
        assertEquals("el Mantaro", OtroRio.cual("Río Mantaro"))
        assertEquals("el lago Titicaca", OtroRio.cual("Lago Titicaca"))
        assertTrue(OtroRio.cual(null) == "el río")
    }
}
