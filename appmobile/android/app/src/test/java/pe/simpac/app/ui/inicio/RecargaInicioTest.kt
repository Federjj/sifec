package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import kotlin.coroutines.CoroutineContext

/**
 * Inicio a la vista se vuelve a cargar cada 5 min, como la web (useZonaAhora.js CADA_MS: el sondeo de init,
 * InicioViewModel.recargarMientrasSeVe, que no corta una carga que ya va: puedeRecargarEnSilencio), y sin red lo ya leido
 * se vuelve a armar con la hora de ahora cuando vence la lectura que sostiene la calma (rearmarAlVencer, con lo que hace
 * el ViewModel con lo publicado en rearmarMientrasSeVe; lo rearmado se aplica solo si sigue siendo lo publicado y de la
 * misma zona: aplicarSiSigue, aplicarRearmado): un "Tranquilo" de la red hidrometrica de SENAMHI pasa a sin datos a las
 * 3 h de su lectura aunque la red no responda. Que init lance esos dos sondeos no se prueba aqui: el ViewModel necesita
 * Android (su Application y la red).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecargaInicioTest {
    private val HORA = 60 * 60_000L
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val LIMA = Coord(-12.0464, -77.0428)
    // SENAMHI midio a las 14:00: su lectura sostiene la calma hasta las 17:00
    private val VENCE_SENAMHI = Tiempo.parsearMs("2026-12-18T17:00:00-05:00")!! + 1_000L

    private fun senamhi(estacion: String, rio: String) = HidroSenamhiActual(
        codigo = estacion.take(6), estacion = estacion, rio = rio, departamento = "Lima", fecha_hora = "2026-12-18T19:00:00Z",
        valor = 1.5, unidad = "m", nivel_alerta = "normal", variable = "nivel",
    )

    /**
     * ANA atrasada (Chosica midio a las 08:00) y las dos estaciones de SENAMHI de Lima en normal: "Tranquilo en Lima" por
     * la hidrometria de SENAMHI (ParidadZonaTest, con ANA atrasada).
     */
    private fun datos(alertas: Consulta<List<AlertaActual>>? = null, titular: TitularZona? = null): DatosInicio {
        val chosica = CaudalActual(
            estacion = "Chosica", rio = "Rimac", departamento = "Lima", fecha = "2026-12-18", hora = "08:00",
            valor = 30.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -11.93, lon = -76.69,
        )
        val rimac = RioCauceResumen("rimac", "Río Rímac", "Lima", "Rimac", listOf("Chosica"))
        val trazo = TrazoRio.de(
            "rimac", JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-76.69,-11.93],[-76.45,-11.85],[-76.20,-11.75]]]}"""), emptyList(),
        )!!
        val lluvia = LluviaSenamhiActual(
            clave = "l1", nombre = "CAMPO DE MARTE", departamento = "Lima", pp_1h = 0.0, umbral_1h = 4.0, pp_6h = 0.0, umbral_6h = 10.0,
            medido_en = "2026-12-18T19:00:00Z", lat = -12.07, lon = -77.04,
        )
        val latidos = listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }
        fun <T> bien(x: T): Consulta<T> = Consulta.Bien(Resultado(x, AHORA, false))
        return DatosInicio(
            departamento = "Lima", centro = LIMA, titular = bien(titular), alertas = alertas ?: bien(emptyList()),
            caudales = bien(listOf(chosica)), vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()), rios = bien(listOf(rimac)),
            senalesRios = bien(listOf(RioCauceSenal("rimac"))), trazos = bien(mapOf("rimac" to trazo)), lluvia = bien(listOf(lluvia)),
            latidos = bien(latidos), hidroSenamhi = bien(listOf(senamhi("CHOSICA H", "Rímac"), senamhi("SANTA EULALIA", "Santa Eulalia"))),
            ultimaPais = bien(null), ultimaDepto = bien(null),
        )
    }

    @Test
    fun el_tranquilo_de_senamhi_vence_a_las_3_horas_de_su_lectura() {
        val d = datos()
        val antes = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.NORMAL, antes.nivel)
        assertTrue(antes.frase.orEmpty(), antes.frase.orEmpty().startsWith("Tranquilo en Lima"))
        // lo proximo que vence: las lecturas de SENAMHI (y la lluvia) de las 14:00, a las 17:00
        assertEquals(VENCE_SENAMHI, ArmadoInicio.proximoVencimiento(d, AHORA))
        // hasta entonces sigue tranquilo; al vencer, sin datos: nunca "Tranquilo" con una lectura vieja
        assertEquals(Nivel.NORMAL, ArmadoInicio.armar(d, VENCE_SENAMHI - 2_000L).nivel)
        val despues = ArmadoInicio.armar(d, VENCE_SENAMHI)
        assertEquals(Nivel.SIN_DATO, despues.nivel)
        assertFalse(despues.frase.orEmpty(), despues.frase.orEmpty().startsWith("Tranquilo"))
        // despues, la ventana de 30 h de la lectura de ANA de las 08:00 (al dia siguiente a las 14:00), y nada mas
        val venceAna = Tiempo.parsearMs("2026-12-19T14:00:00-05:00")!! + 1_000L
        assertEquals(venceAna, ArmadoInicio.proximoVencimiento(d, VENCE_SENAMHI))
        assertNull(ArmadoInicio.proximoVencimiento(d, venceAna))
    }

    @Test
    fun tambien_vencen_un_aviso_las_alertas_guardadas_y_el_titular() {
        // un aviso de SENAMHI que termina a las 16:00
        val aviso = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-420", zona = "Lima", nivel = "alerta", hasta = "2026-12-18T16:00:00-05:00")
        val conAviso = datos(alertas = Consulta.Bien(Resultado(listOf(aviso), AHORA, false)))
        assertEquals(Tiempo.parsearMs("2026-12-18T16:00:00-05:00")!! + 1_000L, ArmadoInicio.proximoVencimiento(conAviso, AHORA))
        // las alertas de la copia en disco (la red fallo) dejan de valer para la calma a los 90 min de guardadas
        val guardadas = datos(alertas = Consulta.Bien(Resultado(emptyList(), AHORA - HORA, true)))
        assertEquals(AHORA + 30 * 60_000L + 1_000L, ArmadoInicio.proximoVencimiento(guardadas, AHORA))
        // el titular deja de usarse a los 90 min de revisado (y pasa a desactualizado a las 3 h)
        val titular = TitularZona(departamento = "Lima", nivel = "normal", revisado_en = "2026-12-18T19:30:00Z", titular_corto = "Tranquilo en Lima")
        val revisado = Tiempo.parsearMs("2026-12-18T19:30:00Z")!!
        assertEquals(revisado + 90 * 60_000L + 1_000L, ArmadoInicio.proximoVencimiento(datos(titular = titular), AHORA))
        assertEquals(revisado + 3 * HORA + 1_000L, ArmadoInicio.proximoVencimiento(datos(titular = titular), VENCE_SENAMHI))
    }

    @Test
    fun sin_red_lo_ya_leido_se_vuelve_a_armar_al_vencer() = runTest {
        val d = datos()
        val armados = mutableListOf<Pair<Long, Nivel>>()
        backgroundScope.launch {
            InicioViewModel.rearmarAlVencer(ArmadoInicio.vencimientos(d), AHORA, { AHORA + currentTime }) { t -> armados += t to ArmadoInicio.armar(d, t).nivel }
        }
        runCurrent()
        assertEquals(emptyList<Pair<Long, Nivel>>(), armados)   // todavia no vence nada
        advanceTimeBy(VENCE_SENAMHI - AHORA - 1); runCurrent()
        assertEquals(emptyList<Pair<Long, Nivel>>(), armados)
        advanceTimeBy(1); runCurrent()
        // a las 17:00, sin pedir nada: sin datos
        assertEquals(listOf(VENCE_SENAMHI to Nivel.SIN_DATO), armados)
    }

    @Test
    fun lo_que_vence_casi_junto_se_arma_de_una_vez() = runTest {
        // la segunda estacion de SENAMHI midio 10 s despues: su lectura vence a las 17:00:11
        val tarde = senamhi("SANTA EULALIA", "Santa Eulalia").copy(fecha_hora = "2026-12-18T19:00:10Z")
        val d = datos().copy(hidroSenamhi = Consulta.Bien(Resultado(listOf(senamhi("CHOSICA H", "Rímac"), tarde), AHORA, false)))
        val armados = mutableListOf<Long>()
        backgroundScope.launch { InicioViewModel.rearmarAlVencer(ArmadoInicio.vencimientos(d), AHORA, { AHORA + currentTime }) { t -> armados += t } }
        advanceTimeBy(VENCE_SENAMHI - AHORA); runCurrent()
        assertEquals(listOf(VENCE_SENAMHI), armados)
        // no se vuelve a armar a los 10 s: lo que vence en medio entra en el armado siguiente, 30 s despues del primero
        advanceTimeBy(29_999L); runCurrent()
        assertEquals(listOf(VENCE_SENAMHI), armados)
        advanceTimeBy(1L); runCurrent()
        assertEquals(listOf(VENCE_SENAMHI, VENCE_SENAMHI + 30_000L), armados)
    }

    @Test
    fun al_volver_a_inicio_lo_que_vencio_mientras_tanto_se_vuelve_a_armar_enseguida() = runTest {
        val d = datos()
        // armado a las 15:00 y otra vez a la vista a las 18:00: la lectura de SENAMHI vencio mientras tanto
        val reloj = { AHORA + 3 * HORA + currentTime }
        val armados = mutableListOf<Long>()
        backgroundScope.launch { InicioViewModel.rearmarAlVencer(ArmadoInicio.vencimientos(d), AHORA, reloj) { t -> armados += t } }
        runCurrent()
        assertEquals(listOf(AHORA + 3 * HORA), armados)
        // ya armado despues de que vencio: no se vuelve a armar hasta lo siguiente que vence
        val otra = mutableListOf<Long>()
        backgroundScope.launch { InicioViewModel.rearmarAlVencer(ArmadoInicio.vencimientos(d), AHORA + 3 * HORA, reloj) { t -> otra += t } }
        runCurrent()
        assertEquals(emptyList<Long>(), otra)
    }

    /** Lo publicado en pantalla, como InicioViewModel.Publicado: cuando vence lo que lo sostiene y con que hora se armo. */
    private class Publicado(val bordes: LongArray, var armadoEn: Long)

    @Test
    fun a_la_vista_se_rearma_al_vencer_oculto_no_y_otra_carga_corta_la_espera() = runTest {
        val aLaVista = MutableStateFlow(false)
        val publicado = MutableStateFlow<Publicado?>(null)
        val armados = mutableListOf<Pair<Publicado, Long>>()
        backgroundScope.launch {
            InicioViewModel.rearmarMientrasSeVe(aLaVista, publicado, { it.bordes }, { it.armadoEn }, { AHORA + currentTime }) { p, t ->
                armados += p to t
                p.armadoEn = t
            }
        }
        // armado a las 15:00, con lecturas que vencen a las 16:00 y a las 18:00, e Inicio oculto (otra pestana)
        val p = Publicado(longArrayOf(AHORA + HORA, AHORA + 3 * HORA), AHORA)
        publicado.value = p; runCurrent()
        advanceTimeBy(2 * HORA); runCurrent()
        assertEquals(emptyList<Pair<Publicado, Long>>(), armados)
        // a la vista a las 17:00: lo que vencio a las 16:00 se arma enseguida y lo de las 18:00, a su hora
        aLaVista.value = true; runCurrent()
        assertEquals(listOf(p to AHORA + 2 * HORA), armados)
        advanceTimeBy(HORA - 1); runCurrent()
        assertEquals(1, armados.size)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(p to AHORA + 2 * HORA, p to AHORA + 3 * HORA), armados)
        // una carga nueva publicada mientras se espera corta la espera de la anterior: se arma la nueva, a su hora
        val vieja = Publicado(longArrayOf(AHORA + 4 * HORA), AHORA + 3 * HORA)
        publicado.value = vieja; runCurrent()
        advanceTimeBy(HORA / 2); runCurrent()
        val nueva = Publicado(longArrayOf(AHORA + 5 * HORA), AHORA + 3 * HORA + HORA / 2)
        publicado.value = nueva; runCurrent()
        advanceTimeBy(HORA); runCurrent()
        assertEquals(2, armados.size)
        advanceTimeBy(HORA / 2); runCurrent()
        assertEquals(nueva to AHORA + 5 * HORA, armados.last())
        assertEquals(3, armados.size)
        // oculto en medio de una espera: no se arma; al volver, enseguida lo que vencio mientras tanto
        val otra = Publicado(longArrayOf(AHORA + 6 * HORA, AHORA + 7 * HORA), AHORA + 5 * HORA)
        publicado.value = otra; runCurrent()
        advanceTimeBy(HORA / 2); runCurrent()
        aLaVista.value = false; runCurrent()
        advanceTimeBy(HORA); runCurrent()
        assertEquals(3, armados.size)
        aLaVista.value = true; runCurrent()
        assertEquals(otra to AHORA + 6 * HORA + HORA / 2, armados.last())
        advanceTimeBy(HORA / 2); runCurrent()
        assertEquals(listOf(otra to AHORA + 6 * HORA + HORA / 2, otra to AHORA + 7 * HORA), armados.takeLast(2))
        // sin nada publicado (el esqueleto, la explicacion del GPS), nada que armar
        publicado.value = null; runCurrent()
        advanceTimeBy(10 * HORA); runCurrent()
        assertEquals(5, armados.size)
    }

    @Test
    fun a_la_vista_se_recarga_cada_5_min_y_al_volver_si_ya_paso_ese_tiempo() = runTest {
        val cinco = 5 * 60_000L
        val visible = MutableStateFlow(true)
        val reloj = { AHORA + currentTime }
        // cuando empezo la ultima carga (cargar la anota al empezar): la del arranque
        var ultimaCarga = AHORA
        val recargas = mutableListOf<Long>()
        // el sondeo que lanza init, con su intervalo y la ultima carga de fuera del sondeo
        backgroundScope.launch {
            InicioViewModel.recargarMientrasSeVe(visible, { ultimaCarga }, reloj) {
                recargas += currentTime
                ultimaCarga = reloj()
            }
        }
        runCurrent()
        assertEquals(emptyList<Long>(), recargas)          // recien cargado
        advanceTimeBy(cinco); runCurrent()
        assertEquals(listOf(cinco), recargas)
        advanceTimeBy(cinco); runCurrent()
        assertEquals(listOf(cinco, 2 * cinco), recargas)
        // oculto (otra pestana, la app al fondo) no recarga; al volver despues de 5 min o mas, enseguida
        visible.value = false; runCurrent()
        advanceTimeBy(30 * 60_000L); runCurrent()
        assertEquals(2, recargas.size)
        visible.value = true; runCurrent()
        assertEquals(40 * 60_000L, recargas.last())
        // al volver antes de los 5 min espera lo que falta
        advanceTimeBy(60_000L); runCurrent()
        visible.value = false; runCurrent()
        advanceTimeBy(60_000L); runCurrent()
        visible.value = true; runCurrent()
        assertEquals(3, recargas.size)
        advanceTimeBy(3 * 60_000L); runCurrent()
        assertEquals(45 * 60_000L, recargas.last())
        // una carga de fuera del sondeo (otra zona, tirar para actualizar) vuelve a contar los 5 min desde ella
        advanceTimeBy(2 * 60_000L); runCurrent()
        ultimaCarga = reloj()
        advanceTimeBy(3 * 60_000L); runCurrent()
        assertEquals(45 * 60_000L, recargas.last())
        advanceTimeBy(2 * 60_000L); runCurrent()
        assertEquals(52 * 60_000L, recargas.last())
        assertEquals(5, recargas.size)
    }

    @Test
    fun la_recarga_en_silencio_no_corta_una_carga_que_va_ni_recarga_sin_zona() {
        val listo = EstadoInicio(cargando = false, departamento = "Lima")
        assertTrue(InicioViewModel.puedeRecargarEnSilencio(listo, cargaActiva = false))
        // una carga que ya va (la del arranque, una zona elegida, tirar para actualizar) no se corta ni se repite
        assertFalse(InicioViewModel.puedeRecargarEnSilencio(listo, cargaActiva = true))
        // sin los ajustes leidos o con la explicacion del GPS en pantalla no hay zona que recargar
        assertFalse(InicioViewModel.puedeRecargarEnSilencio(listo.copy(leyendoAjustes = true), cargaActiva = false))
        assertFalse(InicioViewModel.puedeRecargarEnSilencio(listo.copy(explicarGps = true), cargaActiva = false))
    }

    @Test
    fun lo_rearmado_no_pisa_otra_zona_ni_cambia_entre_la_copia_y_lo_nuevo() {
        val d = datos()
        val nuevo = ArmadoInicio.armar(d, VENCE_SENAMHI)
        val actual = ArmadoInicio.armar(d, AHORA)
        // la misma zona en pantalla: queda lo rearmado (el "Tranquilo" de SENAMHI ya vencio)
        val r = InicioViewModel.aplicarRearmado(actual, nuevo, comoCopia = false)
        assertEquals(InicioViewModel.rearmado(actual, nuevo), r)
        assertEquals(Nivel.SIN_DATO, r.nivel)
        // mientras se armaba se eligio otra zona, faltan los ajustes o se explica el GPS: queda lo que se ve
        for (e in listOf(actual.copy(departamento = "Cusco"), actual.copy(leyendoAjustes = true), actual.copy(explicarGps = true))) {
            assertSame(e, InicioViewModel.aplicarRearmado(e, nuevo, comoCopia = false))
        }
        // armado como la copia del arranque, pero ya llego la carga nueva: no vuelve el aviso de copia
        assertSame(actual, InicioViewModel.aplicarRearmado(actual, nuevo, comoCopia = true))
        // armado sin la copia mientras la copia sigue en pantalla: tampoco
        val copia = actual.copy(copiaGuardada = true)
        assertSame(copia, InicioViewModel.aplicarRearmado(copia, nuevo, comoCopia = false))
    }

    /** Un despachador que cuenta lo que se le manda a hacer: lo que se arma fuera del hilo que lo pide. */
    private class Contado(private val base: CoroutineDispatcher) : CoroutineDispatcher() {
        var veces = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            veces++
            base.dispatch(context, block)
        }
    }

    @Test
    fun lo_rearmado_se_aplica_solo_si_sigue_siendo_lo_publicado() = runTest {
        val p = Publicado(longArrayOf(AHORA + HORA), AHORA)
        val publicado = MutableStateFlow<Publicado?>(p)
        val calculo = Contado(StandardTestDispatcher(testScheduler))
        val aplicados = mutableListOf<String>()
        // se arma fuera del hilo que lo pide (`calculo`) y, con lo publicado igual, se aplica
        InicioViewModel.aplicarSiSigue(p, publicado, calculo, { "rearmado" }) { aplicados += it }
        assertEquals(listOf("rearmado"), aplicados)
        assertEquals(1, calculo.veces)
        // una carga publico otra cosa mientras se armaba: lo armado con lo de antes no la pisa
        val otra = Publicado(longArrayOf(AHORA + 2 * HORA), AHORA)
        InicioViewModel.aplicarSiSigue(p, publicado, calculo, { publicado.value = otra; "viejo" }) { aplicados += it }
        assertEquals(listOf("rearmado"), aplicados)
        // lo publicado ahora si se aplica
        InicioViewModel.aplicarSiSigue(otra, publicado, calculo, { "nuevo" }) { aplicados += it }
        assertEquals(listOf("rearmado", "nuevo"), aplicados)
        // sin nada publicado (el esqueleto, la explicacion del GPS), nada
        publicado.value = null
        InicioViewModel.aplicarSiSigue(otra, publicado, calculo, { "sin nada" }) { aplicados += it }
        assertEquals(listOf("rearmado", "nuevo"), aplicados)
    }

    @Test
    fun al_volver_a_armar_lo_de_la_carga_sigue_como_estaba() {
        val d = datos()
        val nuevo = ArmadoInicio.armar(d, VENCE_SENAMHI)
        val quebrada = QuebradaInicio(punto = LIMA, ciudad = "Lima", consultadaEn = AHORA)
        // actualizandose: la zona del armado nuevo, con la rueda y el aviso de huaicos que se veia
        val actualizando = ArmadoInicio.armar(d, AHORA).copy(cargando = true, quebrada = quebrada)
        val r = InicioViewModel.rearmado(actualizando, nuevo)
        assertEquals(Nivel.SIN_DATO, r.nivel)
        assertEquals(nuevo.frase, r.frase)
        assertTrue(r.cargando)
        assertEquals(quebrada, r.quebrada)
        // la ultima recarga fallo y quedo lo de antes: su error y su aviso siguen, con la zona armada a la hora de ahora
        val fallida = ArmadoInicio.armar(d, AHORA).copy(
            cargando = false, quebrada = quebrada, banner = "Sin conexión: datos guardados hoy a las 14:05.",
            error = "No se pudieron leer las alertas ni el resumen de Lima. Revisa tu conexión e inténtalo de nuevo.",
        )
        val f = InicioViewModel.rearmado(fallida, nuevo)
        assertEquals(Nivel.SIN_DATO, f.nivel)
        assertEquals(fallida.error, f.error)
        assertEquals(fallida.banner, f.banner)
        assertFalse(f.cargando)
        assertEquals(quebrada, f.quebrada)
    }
}
