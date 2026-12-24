package pe.simpac.app.ui.inicio

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio

/**
 * Inicio se publica sin esperar los trazos de los rios del pais (unos 0,8 MB) ni la tabla de estaciones de SENAMHI
 * (InicioViewModel.conLlegados): lo que sigue en camino queda pendiente y, mientras, la zona dice que lo consulta sin
 * afirmar calma; al llegar se vuelve a armar.
 */
class TrazosEnCaminoTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))
    private val CRISNEJAS = RioCauceResumen("crisnejas", "Río Crisnejas", "Cajamarca, La Libertad", "Crisnejas", listOf("San Marcos"))
    private val TRAZOS = mapOf(
        "crisnejas" to TrazoRio.de("crisnejas", JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-78.30,-7.20],[-78.00,-7.40],[-77.80,-7.60]]]}"""))!!,
    )
    private val SAN_MARCOS = CaudalActual(
        estacion = "San Marcos", rio = "Crisnejas", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00", valor = 50.0,
        unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -7.20, lon = -78.30,
    )
    private val LECTURA = LecturaRio(
        estacion = "San Marcos", departamento = "Cajamarca", valor = 50.0, unidad = "m3/s", umbral_alerta = 100.0,
        umbral_emergencia = 150.0, estado = "normal", fecha = "2026-12-18", hora = "14:00",
    )
    private val LATIDOS_OK = listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }

    private fun <T> bien(x: T): Consulta<T> = Consulta.Bien(Resultado(x, AHORA, false))

    /** Cajamarca en calma: el Crisnejas medido hoy en San Marcos (a 24 km), en normal. */
    private val DATOS = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO, titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(SAN_MARCOS)),
        vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()), rios = bien(listOf(CRISNEJAS)),
        senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(LECTURA)))), latidos = bien(LATIDOS_OK),
    )

    @Test
    fun inicio_no_espera_los_trazos_y_mientras_llegan_no_afirma_calma() = runBlocking {
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        // sin esperar: si conLlegados esperara los trazos, el plazo lo cortaria
        val pendiente = withTimeout(2_000) { InicioViewModel.conLlegados(DATOS, trazos, null) }
        assertTrue(pendiente.trazosPendientes)
        assertEquals(Consulta.NoPedida, pendiente.trazos)
        assertFalse(pendiente.estacionesPendientes)
        val e = ArmadoInicio.armar(pendiente, AHORA)
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals(Semaforo.CONSULTANDO_RIOS, e.frase)
        // con el texto de la web mientras carga la consulta de los trazos (zonaAhora.js cargandoRios)
        assertEquals("Consultando los ríos de ANA…", e.frase)
        // al llegar, la calma
        trazos.complete(bien(TRAZOS))
        val llegaron = InicioViewModel.conLlegados(pendiente, trazos, null)
        assertFalse(llegaron.trazosPendientes)
        assertEquals(TRAZOS, llegaron.trazos.dato)
        assertEquals(Nivel.NORMAL, ArmadoInicio.armar(llegaron, AHORA).nivel)
    }

    @Test
    fun mientras_se_consultan_los_rios_no_hay_nota_de_que_falta_la_medicion() = runBlocking {
        // el Mashcon (vigilado, el rio del medidor) medido hace dos dias: con los trazos en camino la frase dice "Consultando
        // los ríos de ANA…" y la nota espera (zonaAhora.js notas: no con el titular "cargando"); al llegar, se dice
        val vigilado = RioVigiladoMapa(
            id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon",
            centro_lat = -7.16, centro_lon = -78.51,
        )
        val vieja = SAN_MARCOS.copy(
            estacion = "Mashcón", rio = "Mashcon", fecha = "2026-12-16", valor = 0.34, umbral_alerta = 14.0, umbral_emergencia = 18.0,
            lat = -7.165, lon = -78.4783,
        )
        val datos = DATOS.copy(
            vigilados = bien(listOf(vigilado)), senalesVigilados = bien(listOf(RioSenal("mashcon"))), caudales = bien(listOf(SAN_MARCOS, vieja)),
        )
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val pendiente = withTimeout(2_000) { InicioViewModel.conLlegados(datos, trazos, null) }
        val e = ArmadoInicio.armar(pendiente, AHORA)
        assertEquals(Semaforo.CONSULTANDO_RIOS, e.frase)
        assertNull(e.notaMedicion)
        trazos.complete(bien(TRAZOS))
        val llego = ArmadoInicio.armar(InicioViewModel.conLlegados(pendiente, trazos, null), AHORA)
        assertEquals("Sin medición de ANA del río Mashcón desde el 16 dic.", llego.frase)
    }

    @Test
    fun con_la_tabla_lista_el_aviso_sin_ubicar_de_un_rio_corto_espera_los_trazos() = runBlocking {
        // un rio corto de Cajamarca (40 km) con un aviso cuya estacion no esta en la tabla (9 de 87 ce faltan en estacion) ni
        // en ANA: mientras llegan los trazos no se sabe si pasa por tu zona. Antes decia "puede ser de tu tramo" y subia la
        // zona a Aviso, y al llegar un trazo lejano se desdecia
        val corto = RioCauceResumen("llaucano", "Río Llaucano", "Cajamarca", "Llaucano", emptyList(), km = 40.0)
        val aviso = AvisoHidro(
            numero = 2001, titulo = "AVISO HIDROLÓGICO N° 2001 - ESTACIÓN PUENTE LLAUCANO", nivel = 3, sentido = "crecida",
            inicio = "2026-12-18T06:00:00-05:00", ce = "999999",
        )
        val tabla = CompletableDeferred(bien(TablaEstaciones(listOf(EstacionSenamhi("220405", "CACAO", lat = -5.8837, lon = -78.9625)))))
        val datos = DATOS.copy(
            rios = bien(listOf(CRISNEJAS, corto)),
            senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(LECTURA)), RioCauceSenal("llaucano", avisos_hidro = listOf(aviso)))),
        )
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val pendiente = withTimeout(2_000) { InicioViewModel.conLlegados(datos, trazos, tabla) }
        assertTrue(pendiente.trazosPendientes)
        assertFalse(pendiente.estacionesPendientes)
        val e = ArmadoInicio.armar(pendiente, AHORA)
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals(Semaforo.CONSULTANDO_RIOS, e.frase)
        val textos = listOfNotNull(e.frase, e.fraseDetalle, e.hidroTuRio?.texto, e.otraEstacion?.texto) + e.rios.map { it.texto }
        assertFalse(textos.toString(), textos.any { it.contains("no pudo ubicar") })
        // llegan los trazos y el Llaucano pasa a mas de 50 km: el aviso es de otro tramo y la calma vuelve
        val lejano = TrazoRio.de("llaucano", JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.95,-6.00],[-78.90,-5.95]]}"""))!!
        trazos.complete(bien(TRAZOS + ("llaucano" to lejano)))
        assertEquals(Nivel.NORMAL, ArmadoInicio.armar(InicioViewModel.conLlegados(pendiente, trazos, tabla), AHORA).nivel)
        // si pasa por tu zona, el aviso es de tu tramo: un rio corto cuenta entero
        val cercano = TrazoRio.de("llaucano", JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.52,-7.20],[-78.50,-7.10]]}"""))!!
        val conCercano = InicioViewModel.conLlegados(pendiente, CompletableDeferred(bien(TRAZOS + ("llaucano" to cercano))), tabla)
        assertEquals(Nivel.ALERTA, ArmadoInicio.armar(conCercano, AHORA).nivel)
    }

    @Test
    fun la_tabla_de_estaciones_en_camino_queda_pendiente_hasta_que_llega_o_falla() = runBlocking {
        val trazos = CompletableDeferred(bien(TRAZOS))
        val tabla = CompletableDeferred<Consulta<TablaEstaciones>>()
        val d = withTimeout(2_000) { InicioViewModel.conLlegados(DATOS, trazos, tabla) }
        assertFalse(d.trazosPendientes)
        assertTrue(d.estacionesPendientes)
        assertEquals(Consulta.NoPedida, d.estaciones)
        tabla.complete(Consulta.Fallo(SIN_RED))
        val f = InicioViewModel.conLlegados(d, trazos, tabla)
        assertFalse(f.estacionesPendientes)
        assertTrue(f.estaciones is Consulta.Fallo)
        // sin pedirla (ningun rio que cuenta tiene avisos), nada que esperar
        assertFalse(InicioViewModel.conLlegados(DATOS, trazos, null).estacionesPendientes)
    }
}
