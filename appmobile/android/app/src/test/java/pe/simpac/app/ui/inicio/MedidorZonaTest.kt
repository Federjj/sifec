package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.CopiasAna
import pe.simpac.app.RiosCercanosReales
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.io.IOException

/**
 * El medidor de Inicio elegido y mostrado como la web (zonaAhora.js calcularZona, pasos 1 a 3 y 10; MedidorCaudal.jsx):
 * el del rio principal, con la lectura que ya se ve (con ANA leida por el telefono, la union) o, sin ninguna, vacio y con
 * la ultima lectura del historial pedida en un segundo paso (InicioViewModel.completarCon), que no frena la primera
 * pintura. Una respuesta que ya no es del rio del medidor se descarta; si la consulta falla, no se inventa nada.
 */
class MedidorZonaTest {
    private val AHORA = CopiasAna.AHORA   // 22 dic de 2026, 21:10: caudal_actual vacia desde el 19 dic
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val CAUCE = """{"type":"LineString","coordinates":[[-78.55,-7.10],[-78.52,-7.14],[-78.50,-7.18]]}"""
    private val VIGILADO = RioVigiladoMapa(
        id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon",
        cauce = JsonSifec.parseToJsonElement(CAUCE),
    )
    private val ALAMOR = LecturaCaudalBreve("Alamor", "Alamor", "Piura", "2026-12-19", "00:00")
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""") =
        Latido(servicio, "2026-12-22T21:00:00-05:00", JsonSifec.parseToJsonElement(resumen))

    /** La ingesta anota que ANA no le respondio hoy ni ayer (el servidor no esta en el Peru). */
    private val LATIDOS = listOf(latido("avisos"), latido("ingesta", """{"fallas":["ana:2026-12-21","ana:2026-12-22"]}"""), latido("rios"))

    private fun <T> bien(dato: T, en: Long = AHORA): Consulta<T> = Consulta.Bien(Resultado(dato, en, false))

    /** Lo que trae el servidor el 22 dic: sin caudales de ANA (con la fecha del historial) y sin alertas en Cajamarca. */
    private fun servidor() = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO, titular = bien(null), alertas = bien(emptyList()), caudales = bien(emptyList()),
        vigilados = bien(listOf(VIGILADO)), senalesVigilados = bien(listOf(RioSenal("mashcon"))), rios = bien(emptyList()),
        senalesRios = bien(emptyList()), latidos = bien(LATIDOS), ultimaPais = bien(ALAMOR), ultimaDepto = bien(null),
    )

    /** Lo que el telefono leyo bien de ANA el 22 dic a las 21:05 (el Mashcon a las 18:00: 2,83 m3/s). */
    private val LEYO: CaudalesAna = AnaDirecta.unir(emptyList(), CopiasAna.lectura())

    private fun conTelefono(d: DatosInicio) = d.copy(caudales = InicioViewModel.conUnion(d.caudales, LEYO), anaDirecta = LEYO)

    /** La fila real del Mashcon en lectura_caudal: la ultima que llego al servidor antes del corte (18 dic 18:00). */
    private val MASHCON_HISTORIAL = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "18:00", valor = 2.83, unidad = "m³/s",
        umbral_alerta = 14.0, umbral_emergencia = 18.0, tendencia = "Ascendente", estado = "normal", lat = -7.165, lon = -78.4783,
    )

    /** `d` con la respuesta del historial para `clave` (InicioViewModel.conUltimaLlegada). */
    private fun conHistorial(d: DatosInicio, clave: String, c: Consulta<List<CaudalActual>>) = d.copy(ultimaMedidor = c, claveUltima = clave)

    @Test
    fun cajamarca_con_ana_leida_desde_el_telefono_el_medidor_es_del_mashcon_con_su_lectura() {
        val e = ArmadoInicio.armar(conTelefono(servidor()), AHORA)
        val m = e.medidor!!
        assertEquals("Río Mashcón", m.rio)
        assertEquals("Mashcón", m.estacion)
        assertTrue(m.alDia)
        assertEquals("hoy 18:00", m.cuando)
        assertEquals("2,83 m³/s", numeroMedidor(m))
        assertNull(m.sinMedicion)
        assertNull(m.ultimaLinea)
        // con una lectura que vale no se pide nada al historial
        assertNull(e.pedirUltima)
        // y un historial de una carga anterior no cambia nada: manda la lectura de hoy
        val conViejo = ArmadoInicio.armar(conHistorial(conTelefono(servidor()), "Mashcón|Mashcon", bien(listOf(MASHCON_HISTORIAL))), AHORA)
        assertEquals(m, conViejo.medidor)
    }

    @Test
    fun cajamarca_sin_ana_el_medidor_va_vacio_y_pide_su_ultima_lectura_al_historial() {
        val d = servidor()
        val primero = ArmadoInicio.armar(d, AHORA)
        val m = primero.medidor!!
        assertEquals("Mashcón", m.estacion)
        assertFalse(m.alDia)
        assertNull(m.lectura)
        assertEquals(SIN_NUMERO, numeroMedidor(m))
        assertEquals(ModoMedidor.SIN_MEDICION, m.escala.modo)
        // mientras llega: solo la primera linea, sin fecha ni valor inventados
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", m.sinMedicion)
        assertNull(m.ultimaLinea)
        assertNull(m.km)
        val pedido = primero.pedirUltima!!
        assertEquals(PedidoUltima("Mashcón", "Mashcon"), pedido)
        assertEquals("Mashcón|Mashcon", pedido.clave)
        assertEquals(pedido, ArmadoInicio.ultimaPorPedir(d, primero, AHORA))
        // llega la fila del 18 dic 18:00: en el corte largo, desde cuando no hay datos y cuanto marco, a cuanto queda
        val conFila = conHistorial(d, pedido.clave, bien(listOf(MASHCON_HISTORIAL)))
        val despues = ArmadoInicio.armar(conFila, AHORA)
        val m2 = despues.medidor!!
        assertFalse(m2.alDia)
        assertEquals("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.", m2.sinMedicion)
        assertEquals("Última lectura: 2,83 m³/s", m2.ultimaLinea)
        assertEquals(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -7.165, -78.4783), m2.km!!, 1e-9)
        assertEquals(SIN_NUMERO, numeroMedidor(m2))
        // ya se sabe su ultima: no se vuelve a pedir
        assertNull(despues.pedirUltima)
        assertNull(ArmadoInicio.ultimaPorPedir(conFila, despues, AHORA))
        // el nivel de la zona no cambia con el historial (la regla es la de siempre)
        assertEquals(primero.nivel, despues.nivel)
    }

    @Test
    fun sin_rio_a_30_km_ni_estacion_suelta_a_15_km_no_hay_medidor_ni_pedido() {
        // en Lima, sin vigilados del departamento ni rios con trazo, y una estacion de ANA sin rio trazado a 20 km
        val lima = Coord(-12.0464, -77.0428)
        val unGradoKm = 111.195 * Math.cos(Math.toRadians(lima.lat))
        fun aKm(km: Double) = CaudalActual(
            estacion = "Puente Uno", rio = "Prueba", departamento = "Lima", fecha = "2026-12-22", hora = "20:00", valor = 5.0, unidad = "m3/s",
            umbral_alerta = 50.0, umbral_emergencia = 80.0, estado = "normal", lat = lima.lat, lon = lima.lon + km / unGradoKm,
        )
        val d = servidor().copy(departamento = "Lima", centro = lima, caudales = bien(listOf(aKm(20.0))), trazos = bien(emptyMap()))
        val e = ArmadoInicio.armar(d, AHORA)
        assertNull(e.medidor)
        assertNull(e.pedirUltima)
        assertNull(ArmadoInicio.ultimaPorPedir(d, e, AHORA))
        // a 10 km si: la estacion suelta da el medidor, con su lectura (no pide nada al historial)
        val conSuelta = ArmadoInicio.armar(d.copy(caudales = bien(listOf(aKm(10.0)))), AHORA)
        val m = conSuelta.medidor!!
        assertEquals("Río Prueba", m.rio)
        assertEquals("Puente Uno", m.estacion)
        assertTrue(m.alDia)
        assertEquals(10.0, m.km!!, 0.01)
        assertNull(conSuelta.pedirUltima)
    }

    @Test
    fun sin_medicion_que_valga_la_ultima_lectura_es_la_mas_nueva_que_se_conoce() {
        // el telefono leyo el Mashcon hoy a las 08:00 (13 h: no vale con ANA atrasada) y el historial de una carga anterior
        // trae la del 18 dic: manda la de hoy, sin pedir nada
        val hoy = MASHCON_HISTORIAL.copy(fecha = "2026-12-22", hora = "08:00", valor = 1.5)
        val p = PrincipalZona.vigilado(VIGILADO, Cauces.estadoZona(hoy, ahoraMs = AHORA), listOf(hoy), CENTRO, 3_000.0)!!
        val tresHoras = 3 * 3_600_000L
        val m = ArmadoInicio.medidorDe(p, listOf(MASHCON_HISTORIAL), CENTRO, AHORA, tresHoras, corteLargo = false)
        assertFalse(m.medidor.alDia)
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", m.medidor.sinMedicion)
        assertEquals("Última lectura: hoy 08:00 (hace 13 h 10 min) · 1,5 m³/s", m.medidor.ultimaLinea)
        assertNull(m.pedido)
        // si la del historial es la mas nueva, esa
        val antes = hoy.copy(fecha = "2026-12-17")
        val p2 = p.copy(lectura = antes)
        val m2 = ArmadoInicio.medidorDe(p2, listOf(MASHCON_HISTORIAL), CENTRO, AHORA, tresHoras, corteLargo = false)
        assertEquals("Última lectura: 18 dic 18:00 (hace 4 días) · 2,83 m³/s", m2.medidor.ultimaLinea)
        // sin historial, la fila vieja
        assertEquals("Última lectura: hoy 08:00 (hace 13 h 10 min) · 1,5 m³/s", ArmadoInicio.medidorDe(p, null, CENTRO, AHORA, tresHoras, false).medidor.ultimaLinea)
    }

    @Test
    fun si_el_historial_falla_no_se_inventa_nada_y_se_vuelve_a_pedir_en_la_carga_siguiente() {
        val d = servidor()
        val sin = ArmadoInicio.armar(d, AHORA)
        val pedido = sin.pedirUltima!!
        val fallo = conHistorial(d, pedido.clave, Consulta.Fallo(SIN_RED))
        val e = ArmadoInicio.armar(fallo, AHORA)
        assertEquals(sin.medidor, e.medidor)
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", e.medidor?.sinMedicion)
        assertNull(e.medidor?.ultimaLinea)
        assertEquals(pedido, ArmadoInicio.ultimaPorPedir(fallo, e, AHORA))
        // nunca midio (una respuesta vacia): lo mismo, y no se vuelve a pedir hasta que pase su plazo
        val vacia = conHistorial(d, pedido.clave, bien(emptyList()))
        val ev = ArmadoInicio.armar(vacia, AHORA)
        assertEquals(sin.medidor, ev.medidor)
        assertNull(ArmadoInicio.ultimaPorPedir(vacia, ev, AHORA))
        assertEquals(pedido, ArmadoInicio.ultimaPorPedir(vacia, ev, AHORA + ArmadoInicio.ULTIMA_VIGENTE_MS))
        // en camino: no se pide otra vez
        assertNull(ArmadoInicio.ultimaPorPedir(d.copy(claveUltima = pedido.clave, ultimaPendiente = true), sin, AHORA))
    }

    @Test
    fun la_respuesta_vieja_del_historial_se_descarta() = runBlocking {
        val d = servidor()
        val sin = ArmadoInicio.armar(d, AHORA)
        // la respuesta de otro pedido (otro rio, otra zona) no se usa
        val otra = MASHCON_HISTORIAL.copy(estacion = "Jesús Túnel", rio = "Cajamarca", valor = 9.9)
        val ajena = ArmadoInicio.armar(conHistorial(d, "Jesús Túnel|Cajamarca", bien(listOf(otra))), AHORA)
        assertEquals(sin.medidor, ajena.medidor)
        assertEquals(sin.pedirUltima, ajena.pedirUltima)
        // la que llega de un pedido anterior no entra: `d` espera la de otra clave
        val vieja = InicioViewModel.UltimaEnCamino("Jesús Túnel|Cajamarca", CompletableDeferred(bien(listOf(otra))))
        val esperando = d.copy(claveUltima = "Mashcón|Mashcon", ultimaPendiente = true)
        assertSame(esperando, InicioViewModel.conUltimaLlegada(esperando, vieja))
        // la suya si
        val suya = InicioViewModel.UltimaEnCamino("Mashcón|Mashcon", CompletableDeferred(bien(listOf(MASHCON_HISTORIAL))))
        val llego = InicioViewModel.conUltimaLlegada(esperando, suya)
        assertFalse(llego.ultimaPendiente)
        assertEquals(listOf(MASHCON_HISTORIAL), llego.ultimaMedidor.dato)
        // al pedir otra, la de la clave anterior deja de verse; la del mismo pedido sigue mientras tanto
        assertEquals(Consulta.NoPedida, InicioViewModel.conUltimaPedida(llego, vieja).ultimaMedidor)
        assertEquals(llego.ultimaMedidor, InicioViewModel.conUltimaPedida(llego, suya).ultimaMedidor)
        // una carga nueva conserva la que se ve (si se leyo), no la que fallo
        assertEquals(llego.ultimaMedidor, InicioViewModel.conUltimaPublicada(d, llego).ultimaMedidor)
        assertEquals("Mashcón|Mashcon", InicioViewModel.conUltimaPublicada(d, llego).claveUltima)
        assertSame(d, InicioViewModel.conUltimaPublicada(d, d.copy(claveUltima = "Mashcón|Mashcon", ultimaMedidor = Consulta.Fallo(SIN_RED))))
    }

    @Test
    fun completar_aplica_la_ultima_lectura_al_llegar_sin_frenar_la_primera_pintura() = runBlocking {
        val publicada = servidor()
        val primero = ArmadoInicio.armar(publicada, AHORA)
        assertFalse(InicioViewModel.quedaPendiente(publicada))
        val pedido = primero.pedirUltima!!
        val consulta = CompletableDeferred<Consulta<List<CaudalActual>>>()
        val sinTrazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>(Consulta.NoPedida)
        val aplicados = Channel<DatosInicio>(Channel.UNLIMITED)
        var pedidas = 0
        val trabajo = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(
                publicada, sinTrazos, null, null, null,
                ultima = InicioViewModel.UltimaEnCamino(pedido.clave, consulta),
                pedirUltima = { pedidas++; null },
            ) { aplicados.send(it); true }
        }
        // lo publicado ya esta en pantalla y la consulta sigue en camino: nada se aplica todavia
        assertTrue(aplicados.isEmpty)
        assertTrue(trabajo.isActive)
        consulta.complete(bien(listOf(MASHCON_HISTORIAL)))
        val llego = withTimeout(5_000) { aplicados.receive() }
        assertFalse(llego.ultimaPendiente)
        assertEquals(pedido.clave, llego.claveUltima)
        assertEquals("Última lectura: 2,83 m³/s", ArmadoInicio.armar(llego, AHORA).medidor?.ultimaLinea)
        withTimeout(5_000) { trabajo.join() }
        assertEquals(1, pedidas)
        assertTrue(aplicados.isEmpty)
        // si con lo que llega el rio del medidor cambia, se pide la del nuevo y la del anterior ya no entra
        val primera = CompletableDeferred<Consulta<List<CaudalActual>>>()
        val segunda = CompletableDeferred<Consulta<List<CaudalActual>>>()
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val conTrazos = publicada.copy(trazosPendientes = true)
        val otros = Channel<DatosInicio>(Channel.UNLIMITED)
        var veces = 0
        val cambio = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(
                conTrazos, trazos, null, null, null,
                ultima = InicioViewModel.UltimaEnCamino("Mashcón|Mashcon", primera),
                pedirUltima = { if (veces++ == 0) InicioViewModel.UltimaEnCamino("rio:Cajamarca", segunda) else null },
            ) { otros.send(it); true }
        }
        trazos.complete(bien(emptyMap()))
        val conLosTrazos = withTimeout(5_000) { otros.receive() }
        assertFalse(conLosTrazos.trazosPendientes)
        // la del Mashcon llega tarde: ya no se espera esa
        primera.complete(bien(listOf(MASHCON_HISTORIAL)))
        segunda.complete(bien(emptyList()))
        val final = withTimeout(5_000) { otros.receive() }
        assertEquals("rio:Cajamarca", final.claveUltima)
        assertEquals(emptyList<CaudalActual>(), final.ultimaMedidor.dato)
        withTimeout(5_000) { cambio.join() }
        assertTrue(otros.isEmpty)
    }

    // ---- con las filas reales de la base (RiosCercanosReales) ----

    private val R = RiosCercanosReales
    private val EN_HUANCAVELICA = Tiempo.parsearMs("2026-12-23T10:00:00-05:00")!!

    /** Un dia sin caudales en caudal_actual, con los rios del pais y sus trazos reales. */
    private fun huancavelica() = DatosInicio(
        departamento = "Huancavelica", centro = R.HUANCAVELICA, titular = bien(null, EN_HUANCAVELICA), alertas = bien(emptyList(), EN_HUANCAVELICA),
        caudales = bien(emptyList(), EN_HUANCAVELICA), vigilados = bien(listOf(R.vigilado), EN_HUANCAVELICA),
        senalesVigilados = bien(listOf(RioSenal("mashcon")), EN_HUANCAVELICA), rios = bien(R.resumenes, EN_HUANCAVELICA),
        senalesRios = bien(emptyList(), EN_HUANCAVELICA), trazos = bien(R.trazos, EN_HUANCAVELICA), zonasVigilado = bien(R.zonasVigilado, EN_HUANCAVELICA),
        latidos = bien(emptyList(), EN_HUANCAVELICA), hidroSenamhi = bien(emptyList(), EN_HUANCAVELICA),
    )

    /** La ultima lectura de cada estacion del Mantaro en lectura_caudal (filas reales, 17 dic 23:00). */
    private fun mantaro(estacion: String, depto: String, valor: Double, ua: Double, ue: Double, tendencia: String, lat: Double, lon: Double) = CaudalActual(
        estacion = estacion, rio = "Mantaro", departamento = depto, fecha = "2026-12-17", hora = "23:00", valor = valor, unidad = "m³/s",
        umbral_alerta = ua, umbral_emergencia = ue, tendencia = tendencia, estado = "normal", lat = lat, lon = lon,
    )

    private val HISTORIAL_MANTARO = listOf(
        mantaro("Puente Chulec", "Junín", 51.19, 250.0, 300.0, "Descendente", -11.513056, -75.922778),
        mantaro("La Mejorada", "Huancavelica", 109.48, 700.0, 1000.0, "Descendente", -12.528056, -74.921111),
        mantaro("Puente Stuart", "Junín", 62.99, 300.0, 350.0, "Descendente", -11.8, -75.486667),
        mantaro("Pongor", "Huancavelica", 128.8, 1000.0, 1400.0, "Ascendente", -12.35, -74.65),
    )

    @Test
    fun en_huancavelica_el_medidor_es_del_mantaro_y_no_del_ichu_sin_estacion() {
        val d = huancavelica()
        val e = ArmadoInicio.armar(d, EN_HUANCAVELICA)
        // el chip es del Ichu (a 150 m, sin estacion); el Mantaro, a 28 km y con cuatro estaciones de ANA, da el medidor
        assertEquals("ichu", e.rioCercano?.id)
        val m = e.medidor!!
        assertEquals("Río Mantaro", m.rio)
        assertEquals("La Mejorada", m.estacion)
        assertFalse(m.alDia)
        assertEquals("El río con estación de ANA más cercano: el Mantaro, estación La Mejorada.", m.otroRio)
        assertNull(m.ultimaLinea)
        // pide la ultima de cada estacion de su rio
        val pedido = e.pedirUltima!!
        assertEquals("rio:Mantaro", pedido.clave)
        assertNull(pedido.estacion)
        assertEquals(listOf("La Mejorada", "Pongor", "Puente Chulec", "Puente Stuart"), pedido.estaciones.sorted())
        // llegan: la estacion mas cercana segun el historial (La Mejorada, a 29 km) con su ultima lectura
        val despues = ArmadoInicio.armar(conHistorial(d, pedido.clave, bien(HISTORIAL_MANTARO, EN_HUANCAVELICA)), EN_HUANCAVELICA)
        val m2 = despues.medidor!!
        assertEquals("La Mejorada", m2.estacion)
        assertEquals(29.25, m2.km!!, 0.01)
        assertEquals("El río con estación de ANA más cercano: el Mantaro, estación La Mejorada, a 29 km.", m2.otroRio)
        assertEquals("Estación La Mejorada (ANA): sin medición reciente.", m2.sinMedicion)
        assertEquals("Última lectura: 17 dic 23:00 (hace 5 días) · 109,48 m³/s", m2.ultimaLinea)
        assertNull(despues.pedirUltima)
        // el nivel y los chips no cambian con el historial
        assertEquals(e.nivel, despues.nivel)
        assertEquals(e.distancias, despues.distancias)
    }
}
