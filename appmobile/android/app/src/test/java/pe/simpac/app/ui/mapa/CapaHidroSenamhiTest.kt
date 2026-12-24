package pe.simpac.app.ui.mapa

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RiosPais
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.FallaFuente
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo

/**
 * La capa «Estaciones de SENAMHI (ríos)» en el mapa: sus discos salen de la lectura de hidro_senamhi_actual que la carga ya
 * hace para las zonas (armarMapa, sin otra consulta), en su orden de dibujo y con la hora de la carga; su nota cuenta lo que
 * marca SENAMHI y suma lo que dice el latido 'hidrometria'; si la consulta falla, la capa lo dice. Nunca cambia el chip de tu
 * zona, el estado de un rio ni el de sus zonas: SENAMHI marcando en rojo no sube nada.
 */
class CapaHidroSenamhiTest {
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

    // filas reales de hidro_senamhi_actual (23-12-2026) con la hora corrida a esa tarde: Sauzal (Cajamarca, lejos del
    // Jequetepeque) en rojo hace 1 h, Puente Eguiguren en normal y Cacao en amarillo de anteayer
    private val ROJA = HidroSenamhiActual(
        codigo = "105136", estacion = "SAUZAL", rio = "Huancabamba", cuenca = "Cuenca Chamaya", departamento = "Cajamarca",
        lat = -5.77168, lon = -79.39769, fecha_hora = "2026-12-18T19:00:00+00:00", nivel_alerta = "rojo", variable = "LEVEL",
    )
    private val NORMAL = HidroSenamhiActual(
        codigo = "210503", estacion = "PUENTE EGUIGUREN", rio = "Piura", cuenca = "Cuenca Piura", departamento = "Piura",
        lat = -5.18792, lon = -80.625, fecha_hora = "2026-12-18T19:00:00+00:00", nivel_alerta = "normal", variable = "FLOW",
    )
    private val VIEJA = HidroSenamhiActual(
        codigo = "220405", estacion = "CACAO", rio = "Chunchuca", cuenca = "Cuenca Chamaya", departamento = "Cajamarca",
        lat = -5.8837, lon = -78.9625, fecha_hora = "2026-12-16T11:00:00+00:00", nivel_alerta = "amarillo", variable = "LEVEL",
    )
    private val RED = listOf(ROJA, NORMAL, VIEJA)

    private val LEIDAS = LecturasMapa(
        departamento = "Cajamarca", centro = Coord(-7.1617, -78.5127), alertas = bien(emptyList()), lluvia = bien(emptyList()),
        latidos = bien(listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }),
        hidro = bien(RED), avisos = bien(emptyList()), caudales = bien(listOf(YONAN)), vigilados = bien(emptyList()),
        zonasVigilado = bien(emptyList()), senalesVigilado = bien(emptyList()), cauces = bien(listOf(JEQUETEPEQUE)),
        senalesCauces = bien(listOf(RioCauceSenal("jequetepeque"))), senamhiCauces = bien(listOf(RioCauceSenamhi("jequetepeque"))),
        latidosHidro = null,
    )

    @Test
    fun los_discos_y_la_nota_salen_de_lo_ya_leido_con_la_hora_de_la_carga() = runTest {
        val e = armarMapa(LEIDAS, LEIDO).estado
        // gris abajo, encima normal y rojo
        assertEquals(listOf("220405", "210503", "105136"), e.hidroSenamhi.map { it.fila.codigo })
        assertEquals(listOf(Nivel.SIN_DATO, Nivel.NORMAL, Nivel.EMERGENCIA), e.hidroSenamhi.map { it.estado.color })
        assertEquals(HidroSenamhi.paraDibujar(RED, LEIDO), e.hidroSenamhi)
        assertEquals("Sauzal, río Huancabamba: SENAMHI la marca en rojo", e.hidroSenamhi.last().etiqueta)
        assertEquals(HidroSenamhi.nota(RED, LEIDO), e.notaHidro)
        assertTrue(e.notaHidro!!.startsWith("3 estaciones en el mapa; 2 con datos de las últimas 3 horas. SENAMHI marca en rojo su estación Sauzal"))
        assertEquals(LEIDO, e.obtenidoHidroEn)
        // lo mismo armado 4 h despues (al volver al mapa): la roja ya no dice como esta el rio y va en gris
        val despues = armarMapa(LEIDAS, LEIDO + 4 * HORA).estado
        assertEquals(Nivel.SIN_DATO, despues.hidroSenamhi.single { it.fila.codigo == "105136" }.estado.color)
        assertTrue(despues.notaHidro!!.contains("Ninguna tiene datos recientes: van en gris."))
    }

    @Test
    fun la_nota_suma_lo_que_dice_el_latido_y_un_fallo_de_la_consulta_va_primero() = runTest {
        val e = armarMapa(LEIDAS, LEIDO).estado.copy(capas = setOf(Capa.HIDRO_SENAMHI))
        assertEquals(e.notaHidro, e.nota(Capa.HIDRO_SENAMHI))
        val menor = FallaFuente(
            "hidrometria", "hidro_valores",
            "SIFEC no pudo leer los valores de la red hidrométrica de SENAMHI en su última revisión (hoy 14:30): las lecturas nuevas traen solo el nivel de alerta.",
        )
        val conFalla = e.copy(fallasHidro = listOf(menor))
        assertEquals("${e.notaHidro} ${menor.texto}", conFalla.nota(Capa.HIDRO_SENAMHI))
        // lo que dice el latido va en la nota, sin marcar la capa como caida
        assertTrue(conFalla.capasConFallo.isEmpty())
        assertNull(conFalla.chipFallo)
        // la consulta de la red fallo: sin discos ni nota propia; el fallo que anota la carga (fallosDeCarga, con la frase
        // de la capa) es su nota y, prendida, el chip
        val sinRed = LEIDAS.copy(hidro = Result.failure(RuntimeException("sin red")))
        val fallida = armarMapa(sinRed, LEIDO).estado
        assertTrue(fallida.hidroSenamhi.isEmpty())
        assertNull(fallida.notaHidro)
        val fallos = fallosDeCarga(sinRed) { _, base, _ -> base }
        assertEquals(HidroSenamhi.FALLO_CARGA, fallos[Origen.HIDRO_SENAMHI])
        val anotados = fallos.mapNotNull { (origen, texto) -> texto?.let { origen to it } }.toMap()
        val notaFallo = notaDeFallos(anotados, Capa.HIDRO_SENAMHI)
        assertEquals(HidroSenamhi.FALLO_CARGA, notaFallo)
        // con la red leida, la carga anota que ya no falla (borra el fallo de antes)
        val leida = fallosDeCarga(LEIDAS) { _, base, _ -> base }
        assertTrue(leida.containsKey(Origen.HIDRO_SENAMHI))
        assertNull(leida[Origen.HIDRO_SENAMHI])
        val conError = fallida.copy(capas = setOf(Capa.HIDRO_SENAMHI), errores = mapOf(Capa.HIDRO_SENAMHI to notaFallo!!), fallasHidro = listOf(menor))
        assertEquals(HidroSenamhi.FALLO_CARGA, conError.nota(Capa.HIDRO_SENAMHI))
        assertEquals(listOf(Capa.HIDRO_SENAMHI), conError.capasConFallo)
        assertEquals("No se pudo cargar la capa Ríos SENAMHI: abre Capas para ver qué pasó.", conError.chipFallo)
        assertNull(conError.copy(capas = emptySet()).chipFallo)
        // antes de la primera carga, nada
        assertNull(EstadoMapa().nota(Capa.HIDRO_SENAMHI))
    }

    @Test
    fun senamhi_en_rojo_no_cambia_el_chip_ni_los_rios_ni_sus_zonas() = runTest {
        val sin = armarMapa(LEIDAS.copy(hidro = bien(emptyList())), LEIDO)
        val con = armarMapa(LEIDAS, LEIDO)
        assertEquals(sin.estado.chip, con.estado.chip)
        assertEquals(sin.estado.rios, con.estado.rios)
        assertEquals(sin.estado.estacionesRio, con.estado.estacionesRio)
        assertEquals(sin.estado.zonas, con.estado.zonas)
        assertEquals(sin.riosZonas, con.riosZonas)
        assertEquals(sin.estado.notaRios, con.estado.notaRios)
        assertTrue(sin.estado.hidroSenamhi.isEmpty())
        assertEquals(HidroSenamhi.SIN_LECTURAS, sin.estado.notaHidro)
    }

    @Test
    fun la_hoja_abierta_de_una_estacion_sigue_a_cada_carga_o_se_cierra() = runTest {
        val antes = armarMapa(LEIDAS, LEIDO).estado
        val tocada = Seleccion.EstacionHidro(antes.hidroSenamhi.single { it.fila.codigo == "105136" })
        assertSame(tocada, seleccionVigente(tocada, antes))
        // 4 h despues, la misma estacion con su estado de ahora (en gris)
        val despues = armarMapa(LEIDAS, LEIDO + 4 * HORA).estado
        val vigente = seleccionVigente(tocada, despues) as Seleccion.EstacionHidro
        assertSame(despues.hidroSenamhi.single { it.fila.codigo == "105136" }, vigente.estacion)
        assertEquals(Nivel.SIN_DATO, vigente.estacion.estado.color)
        // la red nueva ya no la trae: la hoja se cierra
        assertNull(seleccionVigente(tocada, armarMapa(LEIDAS.copy(hidro = bien(listOf(NORMAL, VIEJA))), LEIDO).estado))
        // sin codigo, la misma estacion es la del mismo nombre en el mismo punto
        val sinCodigo = ROJA.copy(codigo = null)
        val t1 = Seleccion.EstacionHidro(armarMapa(LEIDAS.copy(hidro = bien(listOf(sinCodigo))), LEIDO).estado.hidroSenamhi.single())
        val e2 = armarMapa(LEIDAS.copy(hidro = bien(listOf(NORMAL, sinCodigo.copy(nivel_alerta = "naranja")))), LEIDO + HORA).estado
        assertEquals(Nivel.ALERTA, (seleccionVigente(t1, e2) as Seleccion.EstacionHidro).estacion.estado.color)
        assertNull(seleccionVigente(t1, armarMapa(LEIDAS.copy(hidro = bien(listOf(sinCodigo.copy(lat = -5.9)))), LEIDO).estado))
    }

    @Test
    fun cada_carga_trae_sus_estaciones_y_lo_que_dice_su_latido() = runTest {
        // el latido 'hidrometria' llega en la consulta de latidos de la carga (la unica de la app, Salud.LATIDOS: sin otra
        // consulta aparte): su ultima vuelta fue a las 10:00, 5 h antes de la carga
        val viejo = Latido("hidrometria", "2026-12-18T10:00:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}"""))
        val falla = FallaFuente(
            "hidrometria", "hidro_viejo",
            "SIFEC no actualiza la red hidrométrica de SENAMHI desde las 10:00: las lecturas pueden estar atrasadas.",
        )
        val conLatido = LEIDAS.copy(latidosHidro = bien(listOf(viejo)))
        val e = armarMapa(conLatido, LEIDO).estado.copy(capas = setOf(Capa.HIDRO_SENAMHI))
        assertEquals(listOf(falla), e.fallasHidro)
        assertEquals("${e.notaHidro} ${falla.texto}", e.nota(Capa.HIDRO_SENAMHI))
        // sin sus latidos (no se pidieron o la consulta fallo), la nota no afirma nada de la red
        assertTrue(armarMapa(LEIDAS, LEIDO).estado.fallasHidro.isEmpty())
        assertTrue(armarMapa(LEIDAS.copy(latidosHidro = Result.failure(RuntimeException("sin red"))), LEIDO).estado.fallasHidro.isEmpty())
        // una sola consulta trae los de la zona y los de la capa; cada uso ve solo los suyos (la zona, los mismos de Inicio)
        assertTrue(Salud.LATIDOS.containsAll(Salud.SERVICIOS) && Salud.LATIDOS.containsAll(HidroSenamhi.LATIDOS))
        val todos = bien(listOf(viejo, Latido("rios", "2026-12-18T14:50:00-05:00"), Latido("lluvia_nacional", "2026-12-18T14:50:00-05:00")))
        assertEquals(listOf("rios"), latidosDe(todos, Salud.SERVICIOS).getOrThrow().dato.map { it.servicio })
        assertEquals(listOf("hidrometria", "rios", "lluvia_nacional"), latidosDe(todos, HidroSenamhi.LATIDOS).getOrThrow().dato.map { it.servicio })
        assertEquals(LEIDO, latidosDe(todos, Salud.SERVICIOS).getOrThrow().obtenidoEn)
        assertTrue(latidosDe(Result.failure(RuntimeException("sin red")), Salud.SERVICIOS).isFailure)
        // tras una carga (completa o refresco), lo de la carga nueva: la falla de ahora no se pierde ni la de antes se queda
        val actual = e.copy(fallasHidro = emptyList())
        val base = armarMapa(conLatido, LEIDO + 4 * HORA).estado
        for (refresco in listOf(true, false)) {
            val r = estadoTrasCarga(base, actual, emptyList(), Coord(-7.1617, -78.5127), refresco)
            assertEquals(listOf(falla), r.fallasHidro)
            assertEquals(base.hidroSenamhi, r.hidroSenamhi)
            assertEquals(base.notaHidro, r.notaHidro)
            assertEquals(base.obtenidoHidroEn, r.obtenidoHidroEn)
            assertEquals(setOf(Capa.HIDRO_SENAMHI), r.capas)
        }
        assertTrue(estadoTrasCarga(armarMapa(LEIDAS, LEIDO).estado, e, emptyList(), Coord(-7.1617, -78.5127), true).fallasHidro.isEmpty())
    }

    @Test
    fun la_carga_reparte_los_latidos_de_su_unica_consulta() = runTest {
        // MapaViewModel.leer arma lo leido con lecturasDeCarga: de la consulta de latidos (todos los de la app, la misma de
        // Inicio y Alertas), la zona ve solo los de Inicio y la nota de la capa los suyos. Sin los de la capa, la nota no
        // diria que SIFEC no actualiza la red; con los de la capa en la zona, el chip veria latidos que Inicio no lee
        fun latido(servicio: String, ts: String = "2026-12-18T14:50:00-05:00") = Latido(servicio, ts, JsonSifec.parseToJsonElement("""{"fallas":[]}"""))
        val todos = bien(listOf(latido("hidrometria", "2026-12-18T10:00:00-05:00"), latido("rios"), latido("avisos"), latido("lluvia_nacional")))
        val rios = Result.success(RiosPais(Resultado(listOf(JEQUETEPEQUE), LEIDO, false), bien(listOf(RioCauceSenamhi("jequetepeque"))), emptyMap()))
        fun carga(latidos: Result<Resultado<List<Latido>>>) = lecturasDeCarga(
            departamento = LEIDAS.departamento, centro = LEIDAS.centro, alertas = LEIDAS.alertas, lluvia = LEIDAS.lluvia, latidosTodos = latidos,
            hidro = LEIDAS.hidro, avisos = LEIDAS.avisos, caudales = LEIDAS.caudales, vigilados = LEIDAS.vigilados,
            zonasVigilado = LEIDAS.zonasVigilado, senalesVigilado = LEIDAS.senalesVigilado, rios = rios, senalesCauces = LEIDAS.senalesCauces,
            respaldoPais = Respaldo(null, true), respaldoDepto = Respaldo(null, true), estaciones = null, mientras = null,
        )
        val l = carga(todos)
        assertEquals(listOf("rios", "avisos"), l.latidos.getOrThrow().dato.map { it.servicio })
        assertEquals(listOf("hidrometria", "rios", "avisos", "lluvia_nacional"), l.latidosHidro!!.getOrThrow().dato.map { it.servicio })
        assertEquals(LEIDO, l.latidos.getOrThrow().obtenidoEn)
        assertEquals(LEIDO, l.latidosHidro.getOrThrow().obtenidoEn)
        assertEquals(listOf("hidro_viejo"), armarMapa(l, LEIDO).estado.fallasHidro.map { it.codigo })
        // los rios del pais con sus filas, las estaciones de SENAMHI de cada trazo y sus trazos (conRios); sin la lectura
        // del telefono (conAnaDirecta con null)
        assertEquals(listOf(JEQUETEPEQUE), l.cauces.getOrThrow().dato)
        assertEquals(listOf("jequetepeque"), l.senamhiCauces.getOrThrow().dato.map { it.rio_ana })
        assertEquals(emptyMap<String, Any>(), l.trazos)
        assertNull(l.anaDirecta)
        // la consulta fallo: la zona y la capa lo saben (la nota no afirma nada de la red)
        val fallo = carga(Result.failure(RuntimeException("sin red")))
        assertTrue(fallo.latidos.isFailure)
        assertTrue(fallo.latidosHidro?.isFailure == true)
        assertTrue(armarMapa(fallo, LEIDO).estado.fallasHidro.isEmpty())
    }

    @Test
    fun la_red_de_la_copia_en_disco_lo_dice_en_la_nota() = runTest {
        // el refresco de hidro_senamhi_actual fallo y se ve la copia de hace 1 h (map/estadoCapas.js, "atrasada")
        val copia = LEIDAS.copy(hidro = Result.success(Resultado(RED, LEIDO - HORA, true)))
        val nota = armarMapa(copia, LEIDO).estado.notaHidro!!
        assertEquals("${HidroSenamhi.ATRASADA} ${HidroSenamhi.nota(RED, LEIDO)}", nota)
        assertEquals("No se pudieron actualizar las estaciones de río de SENAMHI: lo que ves puede estar atrasado.", HidroSenamhi.ATRASADA)
        // leida de la red, sin eso
        assertEquals(HidroSenamhi.nota(RED, LEIDO), armarMapa(LEIDAS, LEIDO).estado.notaHidro)
    }

    @Test
    fun las_marcadas_van_sobre_los_discos_de_ana_y_bajo_las_insignias_y_los_discos_fuertes() {
        // el orden de las carpetas del mapa (GestorMapa las agrega asi; el toque sigue el mismo orden), como el zIndexOffset
        // de la web: gris -100 y normal 0 bajo ANA (0), marcadas 300 a 500, insignias 800 + nivel x 10, ANA fuerte 950
        val orden = CarpetaMapa.entries
        fun abajo(a: CarpetaMapa, b: CarpetaMapa) = assertTrue("$a bajo $b", orden.indexOf(a) < orden.indexOf(b))
        abajo(CarpetaMapa.AVISOS, CarpetaMapa.HIDRO_SENAMHI_ABAJO)
        abajo(CarpetaMapa.RIOS, CarpetaMapa.HIDRO_SENAMHI_ABAJO)
        abajo(CarpetaMapa.HIDRO_SENAMHI_ABAJO, CarpetaMapa.ESTACIONES_RIO)
        abajo(CarpetaMapa.ESTACIONES_RIO, CarpetaMapa.HIDRO_SENAMHI_MARCADAS)
        abajo(CarpetaMapa.HIDRO_SENAMHI_MARCADAS, CarpetaMapa.INSIGNIAS_AVISOS)
        abajo(CarpetaMapa.INSIGNIAS_AVISOS, CarpetaMapa.ESTACIONES_RIO_FUERTES)
        // cada estacion en la suya: la roja fresca encima de ANA; la normal y la vieja (gris), debajo
        val carpetas = HidroSenamhi.paraDibujar(RED, LEIDO).associate { it.fila.codigo to CarpetaMapa.deHidroSenamhi(it) }
        assertEquals(CarpetaMapa.HIDRO_SENAMHI_MARCADAS, carpetas["105136"])
        assertEquals(CarpetaMapa.HIDRO_SENAMHI_ABAJO, carpetas["210503"])
        assertEquals(CarpetaMapa.HIDRO_SENAMHI_ABAJO, carpetas["220405"])
        // amarilla y naranja frescas tambien encima; la roja de hace 4 h (gris), debajo
        for (n in listOf("amarillo", "naranja")) {
            assertEquals(CarpetaMapa.HIDRO_SENAMHI_MARCADAS, CarpetaMapa.deHidroSenamhi(HidroSenamhi.paraDibujar(listOf(ROJA.copy(nivel_alerta = n)), LEIDO).single()))
        }
        assertEquals(CarpetaMapa.HIDRO_SENAMHI_ABAJO, CarpetaMapa.deHidroSenamhi(HidroSenamhi.paraDibujar(listOf(ROJA), LEIDO + 4 * HORA).single()))
        // los discos de ANA en alerta o emergencia, en la de arriba de todo
        assertEquals(CarpetaMapa.ESTACIONES_RIO_FUERTES, CarpetaMapa.deEstacionRio(fuerte = true))
        assertEquals(CarpetaMapa.ESTACIONES_RIO, CarpetaMapa.deEstacionRio(fuerte = false))
    }

    @Test
    fun el_disco_se_achica_con_el_mapa_alejado_como_en_la_web() {
        // map/acomodo.js ESCALA_MK: 0,5 en vista pais (zoom 6 o menos), 0,75 en region (8 o menos), entero de cerca
        assertEquals(0.5f, HidroSenamhi.escalaDisco(5.0))
        assertEquals(0.5f, HidroSenamhi.escalaDisco(6.0))
        assertEquals(0.75f, HidroSenamhi.escalaDisco(6.4))
        assertEquals(0.75f, HidroSenamhi.escalaDisco(8.0))
        assertEquals(1f, HidroSenamhi.escalaDisco(8.2))
        assertEquals(1f, HidroSenamhi.escalaDisco(13.0))
    }
}
