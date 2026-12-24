package pe.simpac.app.ui.mapa

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RiosPais
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio

/**
 * Un rio del pais dibujado por su aviso hidrologico sin una lectura de ANA (el Chunchuca el 22-12, con los caudales de ANA
 * cortados): su dibujo lleva las estaciones de ANA de su trazo (rio_cauce_mapa.estaciones), asi su hoja dice que no tienen
 * una medicion reciente y no "Sin estación de ANA" (HojaRioDatos.vista con Cauces.textosSinLectura, como la web). Y los
 * trazos que ya llegan convertidos del Repositorio (riosPais) no se vuelven a convertir al armar (LecturasMapa.livianas).
 */
class HojaRioSinLecturaTest {
    private val LEIDO = Tiempo.parsearMs("2026-12-22T15:00:00-05:00")!!
    private val CHUNCHUCA = RioCauceMapa(
        rio_ana = "chunchuca", rio = "Chunchuca", nombre = "Río Huayllabamba", departamento = "Cajamarca", estaciones = listOf("Cacao"),
        cauce_lejos = JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-78.96,-5.88],[-78.90,-5.95],[-78.85,-6.00]]]}"""),
    )
    private val AVISO = AvisoHidro(
        numero = 1949, titulo = "INCREMENTO DEL NIVEL DEL RÍO CHUNCHUCA - ESTACIÓN CACAO", nivel = 2, sentido = "crecida",
        inicio = "2026-12-22T11:00:00Z", ce = "220405",
    )

    private fun <T> bien(x: T): Result<Resultado<T>> = Result.success(Resultado(x, LEIDO, false))

    private fun leidas(cauces: List<RioCauceMapa> = listOf(CHUNCHUCA), trazos: Map<String, TrazoRio>? = null) = LecturasMapa(
        departamento = "Cajamarca", centro = Coord(-7.1617, -78.5127), alertas = bien(emptyList()), lluvia = bien(emptyList()),
        latidos = bien(emptyList()), hidro = bien(emptyList()), avisos = bien(emptyList()), caudales = bien(emptyList()),
        vigilados = bien(emptyList()), zonasVigilado = bien(emptyList()), senalesVigilado = bien(emptyList()), cauces = bien(cauces),
        senalesCauces = bien(listOf(RioCauceSenal("chunchuca", avisos_hidro = listOf(AVISO)))),
        senamhiCauces = bien(listOf(RioCauceSenamhi("chunchuca"))), trazos = trazos, latidosHidro = null,
    )

    @Test
    fun el_rio_dibujado_por_su_aviso_lleva_las_estaciones_de_su_trazo() = runTest {
        val r = armarMapa(leidas(), LEIDO).estado.rios.single()
        assertTrue(r.lecturas.isEmpty())
        assertTrue(r.estado.cauce.porAviso)
        assertEquals(listOf("Cacao"), r.estaciones)
        val v = HojaRioDatos.vista(r, HojaRioDatos.estaciones(r, null, null, LEIDO), LEIDO)
        assertEquals("Aviso hidrológico amarillo (SENAMHI, estación Cacao)", v.pastilla)
        assertEquals("Sin medición reciente de ANA (estación Cacao) · Cajamarca", v.meta)
        assertEquals("Su estación de ANA (Cacao) no tiene una medición reciente: el color es el del aviso hidrológico de SENAMHI.", v.sinLectura)
    }

    @Test
    fun los_trazos_que_llegan_convertidos_no_se_vuelven_a_convertir() = runTest {
        // lo crudo se convierte una vez al armar
        val livianas = leidas().livianas()
        val trazos = livianas.trazos!!
        val filas = livianas.cauces.getOrThrow().dato
        assertNull(filas.single().cauce_lejos)
        // lo que ya llega convertido (Repositorio.riosPais: las filas sin su geometria y sus trazos) queda tal cual
        val otra = leidas(filas, trazos).livianas()
        assertSame(trazos, otra.trazos)
        assertSame(filas, otra.cauces.getOrThrow().dato)
        // y arma el mismo rio
        assertEquals(listOf("Cacao"), armarMapa(otra, LEIDO).estado.rios.single().estaciones)
    }

    @Test
    fun los_rios_de_riospais_llegan_al_mapa_con_sus_trazos() = runTest {
        // como los entrega Repositorio.riosPais: las filas sin cauce_lejos y los trazos ya convertidos
        val trazos = TrazoRio.deCauces(listOf(CHUNCHUCA), mapOf("chunchuca" to listOf("220405")))
        val rios = RiosPais(
            Resultado(listOf(CHUNCHUCA.copy(cauce_lejos = null)), LEIDO, false),
            bien(listOf(RioCauceSenamhi("chunchuca", listOf("220405")))),
            trazos,
        )
        val l = leidas(emptyList()).conRios(Result.success(rios))
        assertSame(trazos, l.trazos)
        assertEquals(listOf("220405"), l.senamhiCauces.getOrThrow().dato.single().estaciones_senamhi)
        val r = armarMapa(l, LEIDO).estado.rios.single()
        assertEquals("chunchuca", r.rioAna)
        assertEquals(listOf("Cacao"), r.estaciones)
        // sin los trazos, esas filas no dibujarian ningun rio: por eso van juntos
        assertTrue(armarMapa(leidas(rios.cauces.dato), LEIDO).estado.rios.isEmpty())
        // si la lectura fallo, ni filas ni trazos
        val fallo = leidas().conRios(Result.failure(IllegalStateException("sin red")))
        assertTrue(fallo.cauces.isFailure && fallo.senamhiCauces.isFailure)
        assertNull(fallo.trazos)
    }
}
