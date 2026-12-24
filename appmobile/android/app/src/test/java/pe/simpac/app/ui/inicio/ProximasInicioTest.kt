package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.ProximasReales
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.io.IOException

/**
 * La linea de lo que viene en la tarjeta de la zona (TuZona.jsx con lib/zonaAhora.js proximaLinea) con las filas reales
 * del 23 dic de 2026 a las 13:46 (ProximasReales): en Cajamarca, "SENAMHI prevé lluvias de nivel naranja el jueves 24
 * (rojo en parte de Cajamarca).", solo si sube el nivel de la tarjeta y el texto de la zona no lo dice ya. Nunca cambia el
 * nivel ni el chip de alertas; con un aviso que viene la calma habla de los avisos "vigentes ahora". La consulta no frena
 * a Inicio: se aplica al llegar (InicioViewModel).
 */
class ProximasInicioTest {
    private val AHORA = ProximasReales.LEIDO
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val LINEA = "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca)."
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
    private val MASHCON_HOY = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-23", hora = "13:00",
        valor = 0.34, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )

    private fun latido(servicio: String) = Latido(servicio, "2026-12-23T13:40:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}"""))

    private fun <T> bien(dato: T, en: Long = AHORA): Consulta<T> = Consulta.Bien(Resultado(dato, en, false))

    /** Cajamarca sin alertas que rijan, con el Mashcon medido hoy (tranquilo) y los lectores al dia. */
    private fun datos(alertas: List<AlertaActual> = emptyList()) = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO,
        titular = bien(null), alertas = bien(alertas), caudales = bien(listOf(MASHCON_HOY)),
        vigilados = bien(listOf(VIGILADO)), senalesVigilados = bien(listOf(RioSenal("mashcon"))),
        rios = bien(emptyList()), senalesRios = bien(emptyList()), latidos = bien(listOf(latido("avisos"), latido("ingesta"), latido("rios"))),
    )

    private fun conProximas(d: DatosInicio, filas: List<AlertaActual>? = ProximasReales.filas) = d.copy(proximas = bien(filas))

    /** Un aviso por lluvias que ya rige en todo Cajamarca (con la ciudad), del color que se pida. */
    private fun rige(nivel: String) = AlertaActual(
        tipo = "aviso", referencia = "SENAMHI aviso 530", zona = "Cajamarca", nivel = nivel, detalle = "Lluvias de moderada a fuerte intensidad.",
        ts = "2026-12-23T10:00:00-05:00", desde = "2026-12-23T05:00:00Z", hasta = "2026-12-24T04:59:00Z", cobertura = 0.9, en_capital = true,
    )

    @Test
    fun la_linea_de_cajamarca_como_la_web_sin_tocar_el_nivel_ni_las_alertas() {
        val sin = ArmadoInicio.armar(datos(), AHORA)
        val con = ArmadoInicio.armar(conProximas(datos()), AHORA)
        assertEquals(Nivel.NORMAL, sin.nivel)
        assertNull(sin.proxima)
        assertEquals(LINEA, con.proxima)
        // lo que viene no sube el nivel de hoy ni entra en las alertas de la zona, su color ni el chip de alertas
        assertEquals(sin.nivel, con.nivel)
        assertEquals(sin.alertasZona, con.alertasZona)
        assertEquals(sin.nivelAlertas, con.nivelAlertas)
        assertEquals(
            ArmadoInicio.chipAlertas(sin.alertasZona, sin.avisosSinLeer, huaicos = false),
            ArmadoInicio.chipAlertas(con.alertasZona, con.avisosSinLeer, huaicos = false),
        )
        assertTrue(con.alertasZona.isEmpty())
    }

    @Test
    fun la_linea_solo_si_sube_el_nivel_de_la_tarjeta() {
        // con un aviso amarillo que ya rige, el naranja del jueves sube el nivel: se dice
        val amarillo = ArmadoInicio.armar(conProximas(datos(listOf(rige("aviso")))), AHORA)
        assertEquals(Nivel.AVISO, amarillo.nivel)
        assertEquals(LINEA, amarillo.proxima)
        assertEquals(Nivel.AVISO, ArmadoInicio.armar(datos(listOf(rige("aviso"))), AHORA).nivel)
        // con un naranja que ya rige, nada de lo que viene lo sube (el rojo del jueves llega solo a una parte): no se dice
        val naranja = ArmadoInicio.armar(conProximas(datos(listOf(rige("alerta")))), AHORA)
        assertEquals(Nivel.ALERTA, naranja.nivel)
        assertNull(naranja.proxima)
        // y el aviso que rige es el unico en las alertas de la zona
        assertEquals(listOf("SENAMHI aviso 530"), naranja.alertasZona.map { it.referencia })
        assertEquals(listOf("SENAMHI aviso 530"), amarillo.alertasZona.map { it.referencia })
    }

    @Test
    fun nada_sin_filas_de_cajamarca_ni_si_la_consulta_fallo() {
        val sin = ArmadoInicio.armar(datos(), AHORA)
        val casos = listOf(
            datos(),                                                              // no se pidio (la copia sin ellas)
            conProximas(datos(), emptyList()),                                    // ningun aviso empieza en los proximos dias
            conProximas(datos(), null),                                           // la base no tiene esas columnas
            conProximas(datos(), ProximasReales.filas.filter { it.zona != "Cajamarca" }),   // solo en otros departamentos
            datos().copy(proximas = Consulta.Fallo(ErrorConsulta.sinConexion(IOException("sin red")))),
            datos().copy(proximasPendiente = true),                               // aun en camino
        )
        for (d in casos) {
            val e = ArmadoInicio.armar(d, AHORA)
            assertNull(e.proxima)
            assertEquals(sin.nivel, e.nivel)
            assertEquals(sin.frase, e.frase)
        }
    }

    @Test
    fun la_calma_habla_de_los_avisos_vigentes_ahora() {
        // zonaAhora.js hayProximo: con un aviso que viene, "no hay avisos de SENAMHI ... vigentes ahora"
        val sin = ArmadoInicio.armar(datos(), AHORA).frase!!
        val con = ArmadoInicio.armar(conProximas(datos()), AHORA).frase!!
        assertFalse(sin, sin.contains("vigentes ahora"))
        assertTrue(con, con.contains("vigentes ahora"))
        assertEquals(sin, con.replace(" vigentes ahora", ""))
    }

    @Test
    fun si_el_texto_de_la_zona_ya_lo_dice_no_se_repite() {
        // el titular del servidor ya dice lo que SENAMHI preve (el filtro /prevé/i de la web): sin linea aparte
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "normal",
            titular_corto = "Tranquilo en Cajamarca. SENAMHI prevé lluvias de nivel naranja el jueves 24.",
            generado_en = "2026-12-23T18:30:00Z", revisado_en = "2026-12-23T18:30:00Z", origen = "reglas",
        )
        val dice = ArmadoInicio.armar(conProximas(datos()).copy(titular = bien(titular)), AHORA)
        assertTrue(dice.titularUsable)
        assertNull(dice.proxima)
        // con un titular que no lo dice, la linea
        val calla = ArmadoInicio.armar(conProximas(datos()).copy(titular = bien(titular.copy(titular_corto = "Tranquilo en Cajamarca."))), AHORA)
        assertTrue(calla.titularUsable)
        assertEquals(LINEA, calla.proxima)
        // tambien en mayusculas
        val mayusculas = ArmadoInicio.armar(conProximas(datos()).copy(titular = bien(titular.copy(titular_corto = "SENAMHI PREVÉ LLUVIAS."))), AHORA)
        assertNull(mayusculas.proxima)
    }

    @Test
    fun lo_que_empieza_sigue_hasta_que_las_alertas_se_vuelvan_a_leer() {
        // el jueves 24 a las 00:00 de Peru empieza el 533 de ese dia. Las alertas leidas a las 23:58 no lo traen (alerta_actual
        // solo da lo que rige): hasta la recarga sigue siendo lo que viene. Si saliera de aqui a las 00:00, el naranja que
        // acaba de empezar no estaria en ningun lado
        val jueves = Tiempo.parsearMs("2026-12-24T05:00:00Z")!!
        val leidas = jueves - 2 * 60_000L
        val d = conProximas(datos()).copy(alertas = bien(emptyList(), en = leidas))
        assertEquals(LINEA, ArmadoInicio.armar(d, jueves + 1_000L).proxima)
        assertEquals(LINEA, ArmadoInicio.armar(d, jueves + 10 * 60_000L).proxima)
        // por eso esa hora no pide volver a armar con lo ya leido: la recarga la trae
        assertFalse(ArmadoInicio.vencimientos(d).contains(jueves + ArmadoInicio.MARGEN_VENCE_MS))
        // leidas otra vez despues de empezar, lo que viene es el viernes 25
        val recargadas = d.copy(alertas = bien(emptyList(), en = jueves + 60_000L))
        assertEquals("SENAMHI prevé lluvias de nivel naranja el viernes 25.", ArmadoInicio.armar(recargadas, jueves + 2 * 60_000L).proxima)
        // sin poder recargar, a los 90 min unas alertas viejas dejan de sostenerlo
        assertEquals("SENAMHI prevé lluvias de nivel naranja el viernes 25.", ArmadoInicio.armar(d, jueves + 91 * 60_000L).proxima)
        assertEquals("SENAMHI prevé lluvias de nivel amarillo el sábado 26.", ArmadoInicio.armar(d, Tiempo.parsearMs("2026-12-25T07:01:00Z")!!).proxima)
        assertNull(ArmadoInicio.armar(d, Tiempo.parsearMs("2026-12-26T07:01:00Z")!!).proxima)
    }

    @Test
    fun el_detalle_del_resumen_no_repite_la_linea_de_lo_que_viene() {
        // el detalle de titular.py tambien trae la prevision: va en su linea y una sola vez en la tarjeta
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "normal", titular_corto = "Tranquilo en Cajamarca.",
            detalle = "Los ríos con medición están en nivel normal. $LINEA",
            generado_en = "2026-12-23T18:30:00Z", revisado_en = "2026-12-23T18:30:00Z", origen = "reglas",
        )
        val e = ArmadoInicio.armar(conProximas(datos()).copy(titular = bien(titular)), AHORA)
        assertTrue(e.titularUsable)
        assertEquals(LINEA, e.proxima)
        assertEquals("Los ríos con medición están en nivel normal.", e.detalleResumen)
    }

    // ---- la consulta no frena a Inicio: se aplica al llegar (InicioViewModel) ----

    @Test
    fun la_consulta_en_camino_se_aplica_al_llegar() = runBlocking {
        val d = datos().copy(proximasPendiente = true)
        assertTrue(InicioViewModel.quedaPendiente(d))
        assertFalse(InicioViewModel.quedaPendiente(datos()))
        // aun en camino: tal cual
        val enCamino = CompletableDeferred<Consulta<List<AlertaActual>?>>()
        assertSame(d, InicioViewModel.conProximasLlegadas(d, enCamino))
        // sin consulta, deja de esperar
        assertFalse(InicioViewModel.conProximasLlegadas(d, null).proximasPendiente)
        // sin nada pendiente, tal cual
        val nada = datos()
        assertSame(nada, InicioViewModel.conProximasLlegadas(nada, enCamino))
        // llego
        enCamino.complete(bien(ProximasReales.filas))
        val llego = InicioViewModel.conProximasLlegadas(d, enCamino)
        assertFalse(llego.proximasPendiente)
        assertEquals(ProximasReales.filas, llego.proximas.dato)
        assertEquals(LINEA, ArmadoInicio.armar(llego, AHORA).proxima)
        // si falla con las que ya se veian, quedan esas; sin ellas, el fallo (sin linea)
        val fallo = CompletableDeferred<Consulta<List<AlertaActual>?>>(Consulta.Fallo(ErrorConsulta.porCodigo(503)))
        val conVistas = InicioViewModel.conProximasLlegadas(d.copy(proximas = bien(ProximasReales.filas)), fallo)
        assertEquals(ProximasReales.filas, conVistas.proximas.dato)
        assertFalse(conVistas.proximasPendiente)
        val sinVistas = InicioViewModel.conProximasLlegadas(d, fallo)
        assertTrue(sinVistas.proximas is Consulta.Fallo)
        assertNull(ArmadoInicio.armar(sinVistas, AHORA).proxima)
    }

    @Test
    fun mientras_llegan_las_nuevas_se_ven_las_de_la_pantalla() {
        val publicado = conProximas(datos())
        val nueva = datos().copy(proximasPendiente = true)
        assertEquals(ProximasReales.filas, InicioViewModel.conProximasPublicadas(nueva, publicado).proximas.dato)
        assertEquals(LINEA, ArmadoInicio.armar(InicioViewModel.conProximasPublicadas(nueva, publicado), AHORA).proxima)
        // sin nada en pantalla, sin las de la pantalla o ya llegadas, tal cual
        assertSame(nueva, InicioViewModel.conProximasPublicadas(nueva, null))
        assertSame(nueva, InicioViewModel.conProximasPublicadas(nueva, datos()))
        val llegada = conProximas(datos(), emptyList()).copy(proximasPendiente = true)
        assertSame(llegada, InicioViewModel.conProximasPublicadas(llegada, publicado))
        val sinPendiente = datos()
        assertSame(sinPendiente, InicioViewModel.conProximasPublicadas(sinPendiente, publicado))
    }

    @Test
    fun completar_aplica_la_consulta_cuando_llega_sin_esperar_lo_demas() = runBlocking {
        val publicada = datos().copy(trazosPendientes = true, proximasPendiente = true)
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val proximas = CompletableDeferred<Consulta<List<AlertaActual>?>>()
        val aplicados = Channel<DatosInicio>(Channel.UNLIMITED)
        val trabajo = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(publicada, trazos, null, null, proximas) { aplicados.send(it); true }
        }
        assertTrue(aplicados.isEmpty)
        assertTrue(trabajo.isActive)
        // llegan los avisos de los proximos dias antes que los trazos: se aplican enseguida
        proximas.complete(bien(ProximasReales.filas))
        val primero = withTimeout(5_000) { aplicados.receive() }
        assertFalse(primero.proximasPendiente)
        assertTrue(primero.trazosPendientes)
        assertEquals(ProximasReales.filas, primero.proximas.dato)
        // despues los trazos, con los avisos ya puestos
        trazos.complete(bien(emptyMap()))
        val segundo = withTimeout(5_000) { aplicados.receive() }
        assertFalse(segundo.trazosPendientes)
        assertEquals(ProximasReales.filas, segundo.proximas.dato)
        withTimeout(5_000) { trabajo.join() }
        assertTrue(aplicados.isEmpty)
        assertNotNull(ArmadoInicio.armar(segundo, AHORA).proxima)
    }
}
