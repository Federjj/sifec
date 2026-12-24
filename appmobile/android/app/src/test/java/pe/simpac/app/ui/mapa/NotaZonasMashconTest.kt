package pe.simpac.app.ui.mapa

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Tiempo

/**
 * La oracion del Mashcon en la nota de la capa Zonas (armarMapa): nunca "Ningún río vigilado tiene señales ahora." si algo
 * de donde salen sus senales no se pudo leer: los latidos de los lectores de SIFEC (avisos hidrologicos, avisos por lluvias,
 * ANA; map/saludCapas.js fallasCapa con la capa "zona" y notaZonasConFallas), el rio, sus avisos de SENAMHI o caudal_actual.
 * Tambien: lo que el mapa guarda para volver a armar (LecturasMapa.livianas) arma lo mismo sin los GeoJSON crudos.
 */
class NotaZonasMashconTest {
    private val LEIDO = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val CAUCE = """{"type":"LineString","coordinates":[[-78.55,-7.10],[-78.52,-7.14],[-78.50,-7.18]]}"""
    private val VIGILADO = RioVigiladoMapa(
        id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon",
        cauce = JsonSifec.parseToJsonElement(CAUCE),
    )
    private val MASHCON = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 0.34, unidad = "m3/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal", lat = -7.14, lon = -78.52,
    )
    private val ZONA = RioZonaMapa(
        clave = "mashcon-bajo", rio = "mashcon", tipo = "estimada", subtipo = "bajo_2m", nombre = "Zona baja",
        geojson = JsonSifec.parseToJsonElement("""{"type":"Polygon","coordinates":[[[-78.53,-7.15],[-78.51,-7.15],[-78.51,-7.13],[-78.53,-7.13],[-78.53,-7.15]]]}"""),
    )
    private val JEQUETEPEQUE = RioCauceMapa(
        rio_ana = "jequetepeque", rio = "Jequetepeque", nombre = "Río Jequetepeque", departamento = "Cajamarca", estaciones = listOf("Yonán"),
        cauce_lejos = JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-79.30,-7.30],[-79.10,-7.25],[-78.90,-7.20]]]}"""),
    )
    private val YONAN = CaudalActual(
        estacion = "Yonán", rio = "Jequetepeque", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 20.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -7.25, lon = -79.10,
    )

    private fun <T> bien(x: T): Result<Resultado<T>> = Result.success(Resultado(x, LEIDO, false))
    private fun <T> fallo(): Result<Resultado<T>> = Result.failure(IOException("sin red"))

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""", ts: String = "2026-12-18T14:50:00-05:00") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    private val LATIDOS_OK = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    private val LEIDAS = LecturasMapa(
        departamento = "Cajamarca", centro = Coord(-7.1617, -78.5127), alertas = bien(emptyList()), lluvia = bien(emptyList()),
        latidos = bien(LATIDOS_OK), hidro = bien(emptyList()), avisos = bien(emptyList()), caudales = bien(listOf(MASHCON, YONAN)),
        vigilados = bien(listOf(VIGILADO)), zonasVigilado = bien(listOf(ZONA)), senalesVigilado = bien(listOf(RioSenal("mashcon"))),
        cauces = bien(listOf(JEQUETEPEQUE)), senalesCauces = bien(listOf(RioCauceSenal("jequetepeque"))),
        senamhiCauces = bien(listOf(RioCauceSenamhi("jequetepeque"))), latidosHidro = null,
    )

    private suspend fun nota(l: LecturasMapa): String? = armarMapa(l, LEIDO).estado.notaVigilados

    @Test
    fun con_todo_leido_y_sin_senales_se_dice_que_no_tiene() = runTest {
        assertEquals("Ningún río vigilado tiene señales ahora.", nota(LEIDAS))
    }

    @Test
    fun con_un_lector_de_sifec_caido_no_se_dice_que_no_tiene_senales() = runTest {
        // el lector de avisos hidrologicos no pudo leer la lista de SENAMHI desde las 08:00
        val rios = LATIDOS_OK.map { if (it.servicio == "rios") latido("rios", """{"fallas":["lista"],"fallando_desde":"2026-12-18T08:00:00-05:00"}""") else it }
        val conRios = nota(LEIDAS.copy(latidos = bien(rios)))
        assertEquals(
            "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. " +
                "SIFEC no pudo leer los avisos hidrológicos de SENAMHI desde las 08:00: puede haber avisos de crecida que no se muestran.",
            conRios,
        )
        // el de avisos por lluvias, detenido desde las 09:00 (su latido tiene mas de 3 vueltas)
        val avisos = LATIDOS_OK.map { if (it.servicio == "avisos") latido("avisos", ts = "2026-12-18T09:00:00-05:00") else it }
        val conAvisos = nota(LEIDAS.copy(latidos = bien(avisos)))!!
        assertTrue(conAvisos, conAvisos.startsWith("Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. SIFEC no revisa los avisos de SENAMHI"))
        // la ingesta de ANA detenida sin el relevo: tampoco
        val ingesta = LATIDOS_OK.map { if (it.servicio == "ingesta") latido("ingesta", ts = "2026-12-18T09:00:00-05:00") else it }
        val conIngesta = nota(LEIDAS.copy(latidos = bien(ingesta)))!!
        assertTrue(conIngesta, conIngesta.startsWith("Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. SIFEC no actualiza los ríos de ANA"))
        // una falla menor (el aviso de 24 h) no quita la calma de lo que si se leyo
        val menor = LATIDOS_OK.map { if (it.servicio == "avisos") latido("avisos", """{"fallas":["aviso24h"]}""") else it }
        assertEquals("Ningún río vigilado tiene señales ahora.", nota(LEIDAS.copy(latidos = bien(menor))))
        listOf(conRios, conAvisos, conIngesta).forEach { assertFalse(it, it!!.contains("tiene señales ahora")) }
    }

    @Test
    fun sin_el_rio_o_sus_avisos_no_se_dice_nada_de_sus_zonas() = runTest {
        val sinLeer = "No se pudo leer el río Mashcón: no se puede decir si sus zonas tienen señales."
        // rio_vigilado sin leer: antes la nota no decia nada del Mashcon
        assertEquals(sinLeer, nota(LEIDAS.copy(vigilados = fallo())))
        // rio_senal sin leer
        assertEquals(sinLeer, nota(LEIDAS.copy(senalesVigilado = fallo())))
    }

    @Test
    fun sin_caudal_actual_no_se_culpa_a_ana() = runTest {
        val n = nota(LEIDAS.copy(caudales = fallo()))
        assertEquals("SIFEC no pudo leer las mediciones de ANA del río Mashcón: no se puede decir si tiene señales.", n)
        // leida, sin la fila de su estacion: eso si es que no hay medicion reciente de ANA
        assertEquals(
            "Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales.",
            nota(LEIDAS.copy(caudales = bien(listOf(YONAN)))),
        )
    }

    @Test
    fun lo_que_se_guarda_para_volver_a_armar_no_lleva_los_geojson_crudos_y_arma_lo_mismo() = runTest {
        val livianas = LEIDAS.livianas()
        assertTrue(livianas.cauces.getOrThrow().dato.all { it.cauce_lejos == null })
        assertTrue(livianas.zonasVigilado.getOrThrow().dato.all { it.geojson == null })
        assertEquals(setOf("jequetepeque"), livianas.trazos?.keys)
        assertEquals(setOf("mashcon-bajo"), livianas.formasZonas?.keys)
        // ya livianas, igual
        assertEquals(livianas, livianas.livianas())
        val antes = armarMapa(LEIDAS, LEIDO)
        val despues = armarMapa(livianas, LEIDO)
        assertEquals(antes.estado, despues.estado)
        assertEquals(antes.riosZonas, despues.riosZonas)
        assertEquals(1, despues.estado.zonas.size)
        assertEquals(1, despues.estado.rios.size)
        // con 31 h mas (al volver al mapa), lo mismo que con las originales
        assertEquals(armarMapa(LEIDAS, LEIDO + 31 * 3_600_000L).estado, armarMapa(livianas, LEIDO + 31 * 3_600_000L).estado)
        // sin los trazos leidos, nada que convertir
        val sinCauces = LEIDAS.copy(cauces = fallo()).livianas()
        assertNull(sinCauces.trazos)
        assertEquals(armarMapa(LEIDAS.copy(cauces = fallo()), LEIDO).estado, armarMapa(sinCauces, LEIDO).estado)
    }
}
