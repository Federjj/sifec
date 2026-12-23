package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El detalle del resumen de SIFEC sin repetir lo que la tarjeta ya dice (zonaAhora.test.js resumenServidor y
 * lenguaje.js resumenSinRepetir).
 */
class ResumenSifecTest {
    private val marca = "SENAMHI marca en naranja su estación Huallape, del río Chinchipe."
    private val lluvia = "En la última hora llovió en 1 de sus 26 estaciones de SENAMHI (lo más: 0,2 mm en JAEN GORE)."
    private val corto = "Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo); ríos sin datos de ANA desde el 19 dic."
    private val detalle = "Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo). No sabemos cómo están los ríos de Cajamarca: " +
        "los caudales de ANA no llegan a SIFEC desde el 19 dic. $marca $lluvia"

    @Test
    fun no_repite_lo_que_ya_dicen_los_chips_y_las_notas_de_la_tarjeta() {
        // produccion, Cajamarca 22 dic: el chip "SENAMHI marca en naranja su estación Huallape, del río Chinchipe" y la
        // misma oracion en el detalle; el corte de ANA, en la nota de la tarjeta: solo queda la lluvia
        val chip = marca.removeSuffix(".")
        val nota = "Los caudales de ANA no llegan a SIFEC desde el 19 dic."
        assertEquals(lluvia, ResumenSifec.sinRepetir(detalle, listOf(corto, chip, nota), omitirCorte = true))
        // una nota de la tarjeta tampoco se repite: no queda nada nuevo
        assertNull(ResumenSifec.sinRepetir(detalle, listOf(corto, chip, nota, lluvia), omitirCorte = true))
        // sin el chip (el titular ya nombra la marca), la marca va en el detalle
        assertEquals("$marca $lluvia", ResumenSifec.sinRepetir(detalle, listOf(corto, nota), omitirCorte = true))
        // sin corte largo, la oracion del corte que la tarjeta no dice va
        assertEquals(
            "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic. $lluvia",
            ResumenSifec.sinRepetir(detalle, listOf(corto, chip)),
        )
        // sin detalle, nada
        assertNull(ResumenSifec.sinRepetir(null, listOf(corto)))
        assertNull(ResumenSifec.sinRepetir("  ", listOf(corto)))
    }

    @Test
    fun la_misma_oracion_aunque_cambien_las_mayusculas_el_en_o_la_fuente_al_final() {
        assertNull(ResumenSifec.sinRepetir("Cajamarca: 1 río en alerta según ANA.", listOf("En Cajamarca: 1 río en alerta.")))
        assertNull(ResumenSifec.sinRepetir("CAJAMARCA:  1 río en alerta (ANA).", listOf("Cajamarca: 1 río en alerta")))
        // una oracion repetida dentro del detalle va una sola vez
        assertEquals(lluvia, ResumenSifec.sinRepetir("$lluvia $lluvia", emptyList()))
        // otra oracion que empieza igual no es la misma
        assertEquals(
            "Cajamarca: 1 río en alerta y 2 avisos.",
            ResumenSifec.sinRepetir("Cajamarca: 1 río en alerta y 2 avisos.", listOf("Cajamarca: 1 río en alerta")),
        )
    }

    @Test
    fun las_oraciones_se_cortan_como_en_la_web() {
        assertEquals(
            listOf("Cajamarca: 2 avisos.", "En la última hora llovió 0,2 mm.", "¿Qué hacer?"),
            ResumenSifec.oraciones(" Cajamarca: 2 avisos. En la última hora llovió 0,2 mm. ¿Qué hacer? "),
        )
        // tras un punto con minuscula no se corta ("aprox. a las 08:00")
        assertEquals(1, ResumenSifec.oraciones("Medido aprox. a las 08:00.").size)
        assertEquals(emptyList<String>(), ResumenSifec.oraciones(null))
    }

    @Test
    fun el_detalle_no_repite_el_corte_que_la_tarjeta_ya_dijo() {
        // zonaAhora.test.js "CORTE_ANA: el resumen del servidor no repite el corte que la tarjeta ya dijo"
        val titular = "Atentos en Cajamarca: 3 avisos de SENAMHI por lluvias."
        val detalle = "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic. " +
            "En la última hora no llovió en ninguna de sus 4 estaciones de SENAMHI con dato."
        val r = ResumenSifec.sinRepetir(detalle, listOf(titular), omitirCorte = true).orEmpty()
        assertFalse(r, r.contains("ANA"))
        assertTrue(r, r.contains("no llovió en ninguna de sus 4 estaciones"))
        for (t in listOf(
            "ANA no responde desde las 07:36", "ANA no publica datos de sus estaciones en Piura", "ríos sin datos de ANA desde el 19 dic",
            "No llegan datos nuevos de ANA desde ayer.", "En Lima: ANA no envía mediciones de sus ríos.",
            "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic.",
        )) assertTrue(t, ResumenSifec.CORTE_ANA.containsMatchIn(t))
        assertFalse(ResumenSifec.CORTE_ANA.containsMatchIn("El río Mashcón pasó su nivel de alerta (ANA)."))
    }
}
