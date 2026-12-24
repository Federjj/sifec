package pe.simpac.app.ui.mapa

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TonoZona

/**
 * Lo ya leido (las LecturasMapa de la ultima carga) se vuelve a armar con otra hora y sin red (armarMapa): lo que dependia
 * de la hora (el disco de una estacion, el tono de las zonas, el chip) cambia con ella y no se ve como si fuera de ahora.
 * Que el mapa lo haga al volver despues de mas de 5 min, y antes de avisar al sondeo que lanza el refresco, lo prueba
 * CableadoMapaTest (debeRearmarAlVolver, avisarVisible).
 */
class RearmadoMapaTest {
    private val HORA = 60 * 60_000L
    private val LEIDO = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val YONAN = CaudalActual(
        estacion = "Yonán", rio = "Jequetepeque", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 20.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -7.25, lon = -79.10,
    )
    private val JEQUETEPEQUE = RioCauceMapa(
        rio_ana = "jequetepeque", rio = "Jequetepeque", nombre = "Río Jequetepeque", departamento = "Cajamarca", estaciones = listOf("Yonán"),
        cauce_lejos = JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-79.30,-7.30],[-79.10,-7.25],[-78.90,-7.20]]]}"""),
    )

    private fun <T> bien(x: T): Result<Resultado<T>> = Result.success(Resultado(x, LEIDO, false))

    private val LEIDAS = LecturasMapa(
        departamento = "Cajamarca", centro = Coord(-7.1617, -78.5127), alertas = bien(emptyList()), lluvia = bien(emptyList()),
        latidos = bien(listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }),
        hidro = bien(emptyList()), avisos = bien(emptyList()), caudales = bien(listOf(YONAN)), vigilados = bien(emptyList()),
        zonasVigilado = bien(emptyList()), senalesVigilado = bien(emptyList()), cauces = bien(listOf(JEQUETEPEQUE)),
        senalesCauces = bien(listOf(RioCauceSenal("jequetepeque"))), senamhiCauces = bien(listOf(RioCauceSenamhi("jequetepeque"))),
        latidosHidro = null,
    )

    @Test
    fun lo_ya_leido_se_vuelve_a_armar_con_la_hora_de_ahora() = runTest {
        // recien leido: Yonan midio hace 1 h; su disco y las zonas del Jequetepeque, tranquilos
        val recien = armarMapa(LEIDAS, LEIDO)
        val yonan = recien.estado.estacionesRio.single()
        assertTrue(yonan.alDia)
        assertEquals(EstadoCauce.NORMAL, yonan.estado)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(recien.riosZonas.getValue("jequetepeque").estado.zona))
        // lo mismo 31 h despues (la app al fondo desde ayer): esa medicion ya no prueba calma
        val despues = armarMapa(LEIDAS, LEIDO + 31 * HORA)
        val vieja = despues.estado.estacionesRio.single()
        assertFalse(vieja.alDia)
        assertEquals(EstadoCauce.SD, vieja.estado)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(despues.riosZonas.getValue("jequetepeque").estado.zona))
        assertEquals(Nivel.SIN_DATO, despues.estado.chip?.nivel)
        assertNotEquals(recien.estado.chip, despues.estado.chip)
        // las hojas de las zonas que se vuelvan a armar dicen la hora de ahora
        assertEquals(LEIDO + 31 * HORA, despues.ctxZonas.ahoraMs)
    }
}
