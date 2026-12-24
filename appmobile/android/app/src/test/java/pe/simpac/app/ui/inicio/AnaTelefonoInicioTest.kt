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
import pe.simpac.app.CopiasAna
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import pe.simpac.app.ui.mapa.LecturasMapa
import pe.simpac.app.ui.mapa.Respaldo
import pe.simpac.app.ui.mapa.armarMapa
import pe.simpac.app.ui.mapa.conAnaDirecta

/**
 * Cajamarca de punta a punta con los caudales de ANA que lee el telefono (AnaDirecta), como estaba el 22 dic de 2026:
 * caudal_actual vacia desde el 19 dic (la ultima lectura del historial, Alamor a las 00:00 de ese dia) y la ingesta
 * anotando que ANA no le responde. Con la lectura del telefono, Inicio y el mapa usan el Mashcon con su lectura y dejan de
 * decir que los caudales no llegan; con el telefono fallando tambien, dicen lo de siempre.
 */
class AnaTelefonoInicioTest {
    private val AHORA = CopiasAna.AHORA
    private val CENTRO = Coord(-7.1617, -78.5127)
    private val CAUCE = """{"type":"LineString","coordinates":[[-78.55,-7.10],[-78.52,-7.14],[-78.50,-7.18]]}"""
    private val VIGILADO = RioVigiladoMapa(
        id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon",
        cauce = JsonSifec.parseToJsonElement(CAUCE),
    )
    private val ALAMOR = LecturaCaudalBreve("Alamor", "Alamor", "Piura", "2026-12-19", "00:00")
    private val ALAMOR_MS = Tiempo.fechaHoraMs("2026-12-19", "00:00")!!

    private fun latido(servicio: String, ts: String = "2026-12-22T21:00:00-05:00", resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    /** Los lectores al dia; la ingesta anota que ANA no le respondio hoy ni ayer (el servidor no esta en el Peru). */
    private val LATIDOS = listOf(latido("avisos"), latido("ingesta", resumen = """{"fallas":["ana:2026-12-21","ana:2026-12-22"]}"""), latido("rios"))

    private fun <T> bien(dato: T, en: Long = AHORA): Consulta<T> = Consulta.Bien(Resultado(dato, en, false))

    /** Lo que trae el servidor: sin caudales de ANA (con la fecha del historial) y sin alertas en Cajamarca. */
    private fun servidor(alertas: List<AlertaActual> = emptyList(), titular: TitularZona? = null, ahora: Long = AHORA) = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO, titular = bien(titular, ahora), alertas = bien(alertas, ahora), caudales = bien(emptyList(), ahora),
        vigilados = bien(listOf(VIGILADO), ahora), senalesVigilados = bien(listOf(RioSenal("mashcon")), ahora), rios = bien(emptyList(), ahora),
        senalesRios = bien(emptyList(), ahora), latidos = bien(LATIDOS, ahora), ultimaPais = bien(ALAMOR, ahora), ultimaDepto = bien(null, ahora),
    )

    /** `d` con lo que leyo el telefono, como lo deja InicioViewModel (conAnaLlegada). */
    private fun conTelefono(d: DatosInicio, ana: CaudalesAna) = d.copy(caudales = InicioViewModel.conUnion(d.caudales, ana), anaDirecta = ana)

    /** Lo que el telefono leyo bien de ANA el 22 dic a las 21:05. */
    private val LEYO = AnaDirecta.unir(emptyList(), CopiasAna.lectura())

    /** La lectura siguiente del telefono, 15 min despues (la recarga en que vence la copia de hoy). */
    private val LEYO_DESPUES = AnaDirecta.unir(emptyList(), CopiasAna.lectura(CopiasAna.CAPTURA + 15 * 60_000L))

    /** El telefono tampoco llego a ANA (fuera del Peru, ANA caida): el reporte de hoy no se pudo leer. */
    private val NO_LEYO = AnaDirecta.unir(emptyList(), AnaDirecta.lectura(CopiasAna.reporte(CopiasAna.AYER), AnaDirecta.sinReporte(CopiasAna.HOY)))

    /** Lo que se dice cuando los caudales de ANA no llegan (o ANA no responde), en Inicio y en el mapa. */
    private val NO_LLEGA = listOf("no llegan", "ANA no envía", "ANA no respond", "No sabemos", "sin caudales", "no responde", "sin datos de ANA")

    /** Todo lo que la tarjeta y las fuentes dicen de los rios y de ANA. */
    private fun textos(e: EstadoInicio): List<String> = listOfNotNull(
        e.frase, e.fraseDetalle, e.notaMedicion, e.avisoRios, e.notaAna, e.notaRios, e.otraEstacion?.texto, e.hidroTuRio?.texto, e.rioLejos?.texto,
        e.medidor?.sinMedicion, e.medidor?.ultimaLinea, e.titular?.titular_corto?.takeIf { e.titularUsable }, e.detalleResumen,
    ) + e.fuentes.map { "${it.nombre}: ${it.hora}" } + e.avisos + e.rios.map { it.texto }

    @Test
    fun con_ana_leida_desde_el_telefono_la_zona_usa_el_mashcon_y_no_dice_que_los_caudales_no_llegan() {
        val e = ArmadoInicio.armar(conTelefono(servidor(), LEYO), AHORA)
        // el Mashcon con su lectura de las 18:00: 2,83 m3/s, normal
        assertEquals(Nivel.NORMAL, e.nivel)
        val m = e.medidor!!
        assertEquals("Mashcón", m.lectura!!.estacion)
        assertEquals("2,83", Cauces.cifra(m.lectura!!.valor!!))
        assertTrue(m.alDia)
        assertFalse(m.atrasada)
        assertEquals("hoy 18:00", m.cuando)
        assertEquals("Río Mashcón", m.rio)
        // nada dice que los caudales no llegan, que ANA no responde ni que no se sabe como estan los rios
        val dichos = textos(e)
        for (t in NO_LLEGA) assertFalse("$t: $dichos", dichos.any { it.contains(t) })
        // y Fuentes dice de donde salen, sin nada tecnico
        assertEquals(
            "El servidor de SIFEC no recibe los caudales de ANA desde el 19 dic: la app los lee directo de ANA desde tu teléfono (última lectura hoy 21:00).",
            e.anaTelefono,
        )
    }

    @Test
    fun con_el_telefono_fallando_tambien_se_dice_lo_de_siempre() {
        val hoy = ArmadoInicio.armar(servidor(), AHORA)
        val fallando = ArmadoInicio.armar(conTelefono(servidor(), NO_LEYO), AHORA)
        // lo mismo, campo por campo
        assertEquals(hoy, fallando)
        assertEquals(Nivel.SIN_DATO, fallando.nivel)
        val frase = fallando.frase!!
        assertTrue(frase, frase.contains("los caudales de ANA no llegan a SIFEC desde el 19 dic"))
        assertNull(fallando.anaTelefono)
        // sin lectura del telefono (el servidor la tenia, o no se pidio), igual
        assertEquals(hoy, ArmadoInicio.armar(servidor().copy(anaDirecta = null), AHORA))
    }

    @Test
    fun el_resumen_del_servidor_armado_sin_ana_no_se_muestra_sobre_lo_que_mide_el_telefono() {
        // un aviso naranja de SENAMHI en Cajamarca: el servidor y la app dicen alerta, pero su resumen se armo sin ANA
        val aviso = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-522", zona = "Cajamarca", nivel = "alerta", ts = "2026-12-22T18:00:00-05:00")
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "alerta",
            titular_corto = "Alerta en Cajamarca por lluvias. No sabemos cómo están sus ríos: los caudales de ANA no llegan a SIFEC desde el 19 dic.",
            generado_en = "2026-12-23T01:50:00Z", revisado_en = "2026-12-23T01:50:00Z", origen = "reglas",
        )
        // sin el telefono, el resumen se muestra (fresco y del mismo nivel), como siempre
        val siempre = ArmadoInicio.armar(servidor(listOf(aviso), titular), AHORA)
        assertEquals(Nivel.ALERTA, siempre.nivel)
        assertTrue(siempre.titularUsable)
        assertFalse(siempre.resumenSinAna)
        assertEquals(siempre, ArmadoInicio.armar(conTelefono(servidor(listOf(aviso), titular), NO_LEYO), AHORA))
        // con lo que leyo el telefono, la frase de reglas y por que
        val e = ArmadoInicio.armar(conTelefono(servidor(listOf(aviso), titular), LEYO), AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertFalse(e.titularUsable)
        assertTrue(e.resumenSinAna)
        assertNull(e.detalleResumen)
        val frase = e.frase
        assertNotNull(frase)
        assertFalse(frase!!, frase.contains("no llegan"))
        assertEquals(
            "Frase de SIFEC con las alertas y los ríos de ahora: el resumen del servidor no incluye los caudales de ANA que leyó tu teléfono.",
            ArmadoInicio.fuenteFrase(e),
        )
        val resumen = e.fuentes.first { it.nombre.startsWith("Resumen ") }
        assertTrue(resumen.hora, resumen.hora.endsWith("; no se muestra porque no incluye los caudales de ANA que leyó tu teléfono"))
        assertFalse(textos(e).any { it.contains("no llegan") })
        // las otras razones siguen diciendo lo de antes
        assertEquals("Frase de SIFEC con las alertas y los ríos de ahora: el resumen guardado ya no está al día.", ArmadoInicio.fuenteFrase(e.copy(resumenSinAna = false)))
        assertEquals(
            "Frase de SIFEC con las alertas y los ríos de ahora: el resumen guardado dice otro nivel.",
            ArmadoInicio.fuenteFrase(e.copy(resumenSinAna = false, nivel = Nivel.NORMAL)),
        )
        assertEquals("Frase de SIFEC con las alertas y los ríos de ahora.", ArmadoInicio.fuenteFrase(e.copy(titular = null)))
        assertEquals("Sin resumen de SIFEC para esta zona.", ArmadoInicio.fuenteFrase(e.copy(frase = null)))
    }

    @Test
    fun una_alerta_que_ve_el_telefono_sube_la_zona_y_tapa_la_calma_del_servidor() {
        // la noche del 21 dic: el reporte de ese dia trae a Sauzal (Huancabamba, Cajamarca) en alerta a las 23:00
        val ahora = Tiempo.parsearMs("2026-12-21T23:30:00-05:00")!!
        val noche = AnaDirecta.unir(
            emptyList(),
            AnaDirecta.lectura(AnaDirecta.sinReporte(CopiasAna.AYER.minusDays(1)), CopiasAna.reporte(CopiasAna.AYER, ahora - 5 * 60_000L)),
        )
        assertTrue(noche.enUso)
        val calma = TitularZona(
            departamento = "Cajamarca", nivel = "normal", titular_corto = "Cajamarca en calma.",
            generado_en = "2026-12-22T04:20:00Z", revisado_en = "2026-12-22T04:20:00Z", origen = "reglas",
        )
        val e = ArmadoInicio.armar(conTelefono(servidor(titular = calma, ahora = ahora).copy(latidos = bien(LATIDOS.map { it.copy(ts = "2026-12-21T23:20:00-05:00") }, ahora)), noche), ahora)
        // la alerta de Sauzal (a 183 km de la ciudad: cuenta como aviso en la zona) entra como las del servidor
        val sauzal = e.alertasZona.single { it.referencia == "Sauzal (Huancabamba)" }
        assertEquals("caudal", sauzal.tipo)
        assertEquals("Nivel 3,76 m, subiendo", sauzal.detalle)
        assertEquals(Nivel.AVISO, e.nivel)
        // el resumen del servidor (en calma) no se muestra
        assertFalse(e.titularUsable)
        assertFalse(textos(e).any { it.contains("en calma") })
    }

    @Test
    fun la_alerta_que_ve_el_telefono_deja_de_contar_7_h_despues_de_leida() {
        // el telefono leyo el reporte del 21 dic a las 23:25 (Sauzal en alerta) y despues ya no llego a ANA: a las 06:25
        // del 22 su alerta deja de contar, como alerta_actual con las del servidor (antes seguia hasta la medianoche)
        val leida = Tiempo.parsearMs("2026-12-21T23:25:00-05:00")!!
        val hasta = leida + AnaDirecta.VIGENCIA_ALERTA_H * 60 * 60_000L
        val noche = AnaDirecta.unir(
            emptyList(),
            AnaDirecta.lectura(AnaDirecta.sinReporte(CopiasAna.AYER.minusDays(1)), CopiasAna.reporte(CopiasAna.AYER, leida)),
        )
        fun datos(ahora: Long) = conTelefono(
            servidor(ahora = ahora).copy(latidos = bien(LATIDOS.map { it.copy(ts = "2026-12-21T23:20:00-05:00") }, ahora)), noche,
        )
        fun sauzal(ahora: Long) = ArmadoInicio.armar(datos(ahora), ahora).alertasZona.orEmpty().filter { it.referencia == "Sauzal (Huancabamba)" }
        assertEquals(1, sauzal(leida + 5 * 60_000L).size)
        assertEquals(1, sauzal(hasta - 60_000L).size)
        assertTrue(sauzal(hasta + 1_000L).isEmpty())
        // sin red, Inicio se vuelve a armar a esa hora (ArmadoInicio.vencimientos), no a la medianoche
        val borde = hasta + ArmadoInicio.MARGEN_VENCE_MS
        assertTrue(ArmadoInicio.vencimientos(datos(leida)).contains(borde))
        assertFalse(ArmadoInicio.vencimientos(servidor(ahora = leida)).contains(borde))
    }

    @Test
    fun el_mapa_dice_lo_mismo_que_inicio() = runBlocking {
        fun <T> ok(x: T): Result<Resultado<T>> = Result.success(Resultado(x, AHORA, false))
        // como MapaViewModel.leer: caudal_actual vacia (con la fecha del historial) y la union con lo que leyo el telefono
        fun lecturas(ana: CaudalesAna) = LecturasMapa(
            departamento = "Cajamarca", centro = CENTRO, alertas = ok(emptyList()), lluvia = ok(emptyList()), latidos = ok(LATIDOS),
            hidro = ok(emptyList()), avisos = ok(emptyList()), caudales = ok(emptyList()), vigilados = ok(listOf(VIGILADO)),
            zonasVigilado = ok(emptyList()), senalesVigilado = ok(listOf(RioSenal("mashcon"))), cauces = ok(emptyList()),
            senalesCauces = ok(emptyList()), senamhiCauces = ok(emptyList()), respaldoPais = Respaldo(ALAMOR_MS, true),
            respaldoDepto = Respaldo(null, true), latidosHidro = null,
        ).conAnaDirecta(ana)
        val leyo = armarMapa(lecturas(LEYO), AHORA).estado
        val inicio = ArmadoInicio.armar(conTelefono(servidor(), LEYO), AHORA)
        val chip = leyo.chip!!
        assertEquals(inicio.nivel, chip.nivel)
        assertEquals(Nivel.NORMAL, chip.nivel)
        // el Mashcon con la lectura del telefono, y Fuentes con la misma linea que Inicio
        assertEquals(2.83, leyo.mashcon!!.caudal!!.valor!!, 0.0)
        assertTrue(leyo.fuentes.toString(), leyo.fuentes.contains(inicio.anaTelefono!!))
        val dichos = listOfNotNull(leyo.notaRios, leyo.notaVigilados, chip.texto) + leyo.fuentes
        for (t in NO_LLEGA) assertFalse("$t: $dichos", dichos.any { it.contains(t) })
        // con el telefono fallando, el mapa dice lo de siempre (el mismo nivel que Inicio)
        val fallando = armarMapa(lecturas(NO_LEYO), AHORA).estado
        assertEquals(Nivel.SIN_DATO, fallando.chip?.nivel)
        assertTrue(fallando.fuentes.none { it.contains("tu teléfono") })
        assertEquals(armarMapa(lecturas(NO_LEYO).copy(anaDirecta = null), AHORA).estado, fallando)
        // el mapa no espera a ANA: se arma con la lectura anterior del telefono unida a lo nuevo del servidor (lo mismo que
        // se veia) y se vuelve a armar cuando llega la nueva, con lo del servidor y no con la anterior
        val mientras = lecturas(NO_LEYO).copy(anaDirecta = null).conAnaDirecta(AnaDirecta.mientrasLlega(emptyList(), LEYO))
        assertEquals(leyo, armarMapa(mientras, AHORA).estado)
        val llego = mientras.conAnaDirecta(LEYO_DESPUES)
        assertSame(LEYO_DESPUES, llego.anaDirecta)
        assertEquals(LEYO_DESPUES.caudales, llego.caudales.getOrThrow().dato)
        // si la nueva no llego (null), lo del servidor, sin restos de la anterior
        val sinLectura = mientras.conAnaDirecta(null)
        assertNull(sinLectura.anaDirecta)
        assertEquals(emptyList<CaudalActual>(), sinLectura.caudales.getOrThrow().dato)
    }

    @Test
    fun con_la_union_en_pantalla_la_recarga_no_la_pierde_mientras_llega_la_lectura_nueva() = runBlocking {
        // en pantalla, la union con lo que leyo el telefono (la carga anterior o la copia del arranque)
        val publicado = conTelefono(servidor(), LEYO)
        val enPantalla = ArmadoInicio.armar(publicado, AHORA)
        assertEquals(Nivel.NORMAL, enPantalla.nivel)
        // la recarga en que vence la copia de hoy: caudal_actual sigue vacia y la lectura nueva de ANA va en camino
        val recarga = servidor().copy(anaPendiente = true)
        val enCamino = CompletableDeferred<CaudalesAna?>()
        val mientras = InicioViewModel.conAnaPublicada(InicioViewModel.conAnaLlegada(recarga, enCamino), publicado)
        // se arma con la lectura anterior unida a lo nuevo del servidor: lo mismo que se veia, sin pasar a gris con "los
        // caudales de ANA no llegan" ni volver al resumen del servidor; la lectura nueva sigue pendiente
        assertTrue(mientras.anaPendiente)
        assertEquals(enPantalla, ArmadoInicio.armar(mientras, AHORA))
        // al llegar la nueva, la union con lo del servidor (no con la anterior)
        enCamino.complete(LEYO_DESPUES)
        val llego = InicioViewModel.conAnaLlegada(mientras, enCamino)
        assertFalse(llego.anaPendiente)
        assertSame(LEYO_DESPUES, llego.anaDirecta)
        assertEquals(LEYO_DESPUES.caudales, llego.caudales.dato)
        // si la nueva fallo (null), lo del servidor, sin restos de la anterior
        val fallo = InicioViewModel.conAnaLlegada(mientras, CompletableDeferred<CaudalesAna?>().apply { complete(null) })
        assertFalse(fallo.anaPendiente)
        assertNull(fallo.anaDirecta)
        assertEquals(emptyList<CaudalActual>(), fallo.caudales.dato)
        // sin lectura del telefono en pantalla, o sin pedir ANA (el servidor la tiene al dia), tal cual
        assertSame(recarga, InicioViewModel.conAnaPublicada(recarga, servidor()))
        assertSame(recarga, InicioViewModel.conAnaPublicada(recarga, null))
        val sinPedir = servidor()
        assertSame(sinPedir, InicioViewModel.conAnaPublicada(sinPedir, publicado))
    }

    @Test
    fun completar_aplica_ana_apenas_llega_sin_esperar_los_trazos() = runBlocking {
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val ana = CompletableDeferred<CaudalesAna?>()
        val publicada = servidor().copy(trazosPendientes = true, anaPendiente = true)
        val aplicados = Channel<DatosInicio>(Channel.UNLIMITED)
        // completar ya esta esperando las dos (UNDISPATCHED: corre hasta suspenderse en esperarLoPrimero) cuando llega ANA
        val trabajo = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(publicada, trazos, null, ana, null) { aplicados.send(it); true }
        }
        assertTrue(aplicados.isEmpty)
        assertTrue(trabajo.isActive)
        // ANA llega despues de publicar y antes que los trazos: se aplica enseguida, sin esperarlos
        ana.complete(LEYO)
        val primero = withTimeout(5_000) { aplicados.receive() }
        assertFalse(primero.anaPendiente)
        assertSame(LEYO, primero.anaDirecta)
        assertTrue(primero.trazosPendientes)
        // despues los trazos, con ANA ya puesta
        trazos.complete(Consulta.Bien(Resultado(emptyMap(), AHORA, false)))
        val segundo = withTimeout(5_000) { aplicados.receive() }
        assertFalse(segundo.trazosPendientes)
        assertSame(LEYO, segundo.anaDirecta)
        withTimeout(5_000) { trabajo.join() }
        assertTrue(aplicados.isEmpty)
        // si otra carga ya reemplazo la pantalla (aplicar no siguio), no se aplica nada mas
        val otraVez = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        var veces = 0
        val corta = launch { InicioViewModel.completarCon(publicada, otraVez, null, CompletableDeferred(LEYO), null) { veces++; false } }
        withTimeout(5_000) { corta.join() }
        assertEquals(1, veces)
    }

    @Test
    fun una_carga_con_solo_ana_en_camino_sigue_hasta_aplicarla() = runBlocking {
        // los trazos y la tabla ya llegaron y ANA no: la carga sigue (InicioViewModel.cargar lanza completar con quedaPendiente)
        val soloAna = servidor().copy(anaPendiente = true)
        assertTrue(InicioViewModel.quedaPendiente(soloAna))
        assertFalse(InicioViewModel.quedaPendiente(servidor()))
        assertTrue(InicioViewModel.quedaPendiente(servidor().copy(trazosPendientes = true)))
        assertTrue(InicioViewModel.quedaPendiente(servidor().copy(estacionesPendientes = true)))
        assertTrue(InicioViewModel.quedaPendiente(servidor().copy(zonasCercanoPendiente = true)))
        // la ultima lectura del historial del medidor en camino tambien (MedidorZonaTest)
        assertTrue(InicioViewModel.quedaPendiente(servidor().copy(ultimaPendiente = true)))
        val ana = CompletableDeferred<CaudalesAna?>()
        val listos = CompletableDeferred(Consulta.Bien(Resultado(emptyMap<String, TrazoRio>(), AHORA, false)))
        val aplicados = Channel<DatosInicio>(Channel.UNLIMITED)
        val trabajo = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(soloAna, listos, null, ana, null) { aplicados.send(it); true }
        }
        assertTrue(aplicados.isEmpty)
        ana.complete(LEYO)
        val llego = withTimeout(5_000) { aplicados.receive() }
        assertFalse(InicioViewModel.quedaPendiente(llego))
        assertSame(LEYO, llego.anaDirecta)
        withTimeout(5_000) { trabajo.join() }
        assertTrue(aplicados.isEmpty)
    }

    @Test
    fun al_cambiar_a_una_zona_sin_copia_la_recarga_usa_la_ultima_lectura_publicada() {
        // Inicio estaba en Cajamarca con la union; se elige un departamento sin copia: lo publicado queda en null y la
        // carga nueva, con la lectura de ANA en camino, se arma con la ultima lectura que se publico (el reporte es del pais)
        val recarga = servidor().copy(anaPendiente = true)
        val conPantalla = InicioViewModel.conAnaPublicada(recarga, conTelefono(servidor(), LEYO))
        val sinPantalla = InicioViewModel.conAnaPublicada(recarga, null, LEYO)
        assertTrue(sinPantalla.anaPendiente)
        assertEquals(conPantalla, sinPantalla)
        assertEquals(ArmadoInicio.armar(conTelefono(servidor(), LEYO), AHORA), ArmadoInicio.armar(sinPantalla, AHORA))
        // la de la pantalla va antes que la ultima publicada
        val masNueva = InicioViewModel.conAnaPublicada(recarga, conTelefono(servidor(), LEYO_DESPUES), LEYO)
        assertSame(LEYO_DESPUES.lectura, masNueva.anaDirecta?.lectura)
        // sin ninguna lectura anterior, tal cual
        assertSame(recarga, InicioViewModel.conAnaPublicada(recarga, null, null))
    }

    @Test
    fun inicio_no_espera_la_lectura_de_ana_y_la_aplica_una_vez_cuando_llega() = runBlocking {
        val pendiente = servidor().copy(anaPendiente = true)
        val enCamino = CompletableDeferred<CaudalesAna?>()
        // mientras no llega: lo del servidor
        val antes = InicioViewModel.conAnaLlegada(pendiente, enCamino)
        assertTrue(antes.anaPendiente)
        assertEquals(emptyList<CaudalActual>(), antes.caudales.dato)
        // al llegar: la union, una sola vez
        enCamino.complete(LEYO)
        val llego = InicioViewModel.conAnaLlegada(antes, enCamino)
        assertFalse(llego.anaPendiente)
        assertEquals(LEYO.caudales, llego.caudales.dato)
        assertEquals(LEYO, llego.anaDirecta)
        assertEquals(AHORA, llego.caudales.obtenidoEn)
        assertEquals(llego, InicioViewModel.conAnaLlegada(llego, enCamino))
        // si la lectura fallo (null), lo del servidor, sin pendiente
        val fallo = InicioViewModel.conAnaLlegada(pendiente, CompletableDeferred<CaudalesAna?>().apply { complete(null) })
        assertFalse(fallo.anaPendiente)
        assertEquals(emptyList<CaudalActual>(), fallo.caudales.dato)
        // sin pedido, sin pendiente
        assertFalse(InicioViewModel.conAnaLlegada(pendiente, null).anaPendiente)
        // la consulta que fallo sigue fallando (no se inventan caudales)
        val sinCaudales = pendiente.copy(caudales = Consulta.NoPedida)
        assertEquals(Consulta.NoPedida, InicioViewModel.conAnaLlegada(sinCaudales, CompletableDeferred(LEYO)).caudales)
    }
}
