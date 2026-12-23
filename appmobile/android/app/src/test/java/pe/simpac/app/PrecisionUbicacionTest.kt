package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pe.simpac.app.ubicacion.Posicion
import pe.simpac.app.ubicacion.Ubicacion
import pe.simpac.app.ui.comunidad.EstadoGps
import pe.simpac.app.ui.comunidad.EstadoNuevo

/**
 * La precision del GPS como la web (frontend/src/lib/geolocalizacion.js textoMetrosPrecision, calidadPrecision y
 * textoPrecision): cada esperado sale de node con esas funciones.
 */
class PrecisionUbicacionTest {
    @Test
    fun los_metros_de_la_precision_se_redondean_para_leer() {
        // menos de 10 m, al metro (nunca "0 m"); menos de 100 m, de 5 en 5; desde ahi, como las distancias (Geo.textoMetros)
        assertEquals("unos 4 m", Ubicacion.textoMetros(4f))
        assertEquals("unos 1 m", Ubicacion.textoMetros(0f))
        assertEquals("unos 10 m", Ubicacion.textoMetros(9.5f))
        assertEquals("unos 25 m", Ubicacion.textoMetros(23f))
        assertEquals("unos 15 m", Ubicacion.textoMetros(12.5f))
        assertEquals("unos 95 m", Ubicacion.textoMetros(97.4f))
        assertEquals("unos 350 m", Ubicacion.textoMetros(347f))
        assertEquals("unos 990 m", Ubicacion.textoMetros(994f))
        assertEquals("unos 1,0 km", Ubicacion.textoMetros(1000f))
        assertEquals("unos 1,5 km", Ubicacion.textoMetros(1450f))
        assertEquals("unos 13 km", Ubicacion.textoMetros(12_900f))
        // sin un numero que valga no se inventa una precision
        assertNull(Ubicacion.textoMetros(Float.NaN))
        assertNull(Ubicacion.textoMetros(-1f))
        assertEquals("unos 1,2 km", Posicion(-7.16, -78.51, precisionM = 1200f).textoPrecision())
        assertNull(Posicion(-7.16, -78.51).textoPrecision())
    }

    @Test
    fun la_precision_dice_si_es_buena_regular_o_baja() {
        assertEquals("Precisión: unos 25 m (buena)", Ubicacion.textoPrecision(25f))
        assertEquals("Precisión: unos 30 m (buena)", Ubicacion.textoPrecision(30f))
        assertEquals("Precisión: unos 30 m (regular)", Ubicacion.textoPrecision(30.1f))
        assertEquals("Precisión: unos 150 m (regular)", Ubicacion.textoPrecision(150f))
        assertEquals("Precisión: unos 150 m (baja)", Ubicacion.textoPrecision(150.1f))
        assertEquals("Precisión: unos 350 m (baja)", Ubicacion.textoPrecision(347f))
        assertEquals("Precisión: unos 1,0 km (baja)", Ubicacion.textoPrecision(1000f))
        assertEquals("Precisión desconocida", Ubicacion.textoPrecision(null))
        assertEquals("Precisión desconocida", Ubicacion.textoPrecision(Float.NaN))
        assertEquals("buena", Ubicacion.calidadPrecision(4f))
        assertEquals("regular", Ubicacion.calidadPrecision(100f))
        assertEquals("baja", Ubicacion.calidadPrecision(2000f))
        assertNull(Ubicacion.calidadPrecision(null))
    }

    @Test
    fun con_precision_baja_o_desconocida_se_aconseja_mejorarla() {
        // geolocalizacion.js avisoPrecision, con "el teléfono" en vez de "el navegador"
        assertNull(Ubicacion.avisoPrecision(25f))
        assertNull(Ubicacion.avisoPrecision(150f))
        val baja = "Con esta precisión el reporte podría marcarse lejos de donde estás. Prueba Mejorar precisión o sal a cielo abierto."
        assertEquals(baja, Ubicacion.avisoPrecision(150.1f))
        assertEquals(baja, Ubicacion.avisoPrecision(400f))
        val desconocida = "El teléfono no informó la precisión: el punto puede quedar lejos de donde estás. Prueba Mejorar precisión."
        assertEquals(desconocida, Ubicacion.avisoPrecision(null))
        assertEquals(desconocida, Ubicacion.avisoPrecision(Float.NaN))
    }

    @Test
    fun el_texto_de_la_posicion_sigue_al_redondeo() {
        // los ejemplos del KDoc de Posicion.textoPrecision
        assertEquals("unos 10 m", Posicion(-7.16, -78.51, precisionM = 12f).textoPrecision())
        assertEquals("unos 350 m", Posicion(-7.16, -78.51, precisionM = 347f).textoPrecision())
        assertEquals("unos 2,0 km", Posicion(-7.16, -78.51, precisionM = 2000f).textoPrecision())
        assertNull(Posicion(-7.16, -78.51, precisionM = -3f).textoPrecision())
        assertNull(Posicion(-7.16, -78.51, precisionM = Float.POSITIVE_INFINITY).textoPrecision())
    }

    @Test
    fun el_consejo_de_la_precision_sale_solo_con_el_boton_para_mejorarla() {
        // con permiso aproximado (unos 2 km, baja) no hay boton "Mejorar precisión": lo que sirve es cambiar el permiso
        // (su texto lo dice), asi que el consejo no sale
        val aproximada = EstadoNuevo(gps = EstadoGps.LISTA, precisionM = 2000f, soloAproximada = true)
        assertNull(aproximada.consejoPrecision)
        // mientras afina tampoco hay boton (va "Afinando la posición...")
        assertNull(EstadoNuevo(gps = EstadoGps.LISTA, precisionM = 2000f, afinando = true).consejoPrecision)
        // con el boton a la vista, el consejo de la web
        val baja = EstadoNuevo(gps = EstadoGps.LISTA, precisionM = 2000f)
        assertEquals(true, baja.puedeMejorar)
        assertEquals("Con esta precisión el reporte podría marcarse lejos de donde estás. Prueba Mejorar precisión o sal a cielo abierto.", baja.consejoPrecision)
        assertEquals(
            "El teléfono no informó la precisión: el punto puede quedar lejos de donde estás. Prueba Mejorar precisión.",
            EstadoNuevo(gps = EstadoGps.LISTA, precisionM = null).consejoPrecision,
        )
        // buena o regular, sin consejo
        assertNull(EstadoNuevo(gps = EstadoGps.LISTA, precisionM = 20f).consejoPrecision)
        assertNull(EstadoNuevo(gps = EstadoGps.LISTA, precisionM = 150f).consejoPrecision)
    }
}
