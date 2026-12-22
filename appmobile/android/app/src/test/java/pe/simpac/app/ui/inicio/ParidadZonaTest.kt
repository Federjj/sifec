package pe.simpac.app.ui.inicio

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.ZonaAhora
import pe.simpac.app.ui.mapa.TextosMapa

/**
 * El chip "tu zona" del mapa y el disco de Inicio dicen el mismo nivel: los dos salen de Semaforo.zona. Inicio pide los
 * rios con trazo del departamento y sus senales; el mapa, los del pais (como MapaViewModel.armar). Cada caso es uno de
 * los de la auditoria de diciembre de 2026; los del corte largo de ANA (desde el 19 dic de 2026) y de la red
 * hidrometrica de SENAMHI dicen lo mismo que la web (lib/zonaAhora.js) y el servidor (titular.py) con los mismos datos.
 */
class ParidadZonaTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca (capital)
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))

    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
    private val MASHCON_HOY = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 0.34, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )
    private val CHOSICA = CaudalActual(
        estacion = "Chosica", rio = "Rimac", departamento = "Lima", fecha = "2026-12-18", hora = "14:00",
        valor = 30.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -11.93, lon = -76.69,
    )
    private val CRISNEJAS = RioCauceResumen("crisnejas", "Río Crisnejas", "Cajamarca, La Libertad", "Crisnejas", listOf("San Marcos"))
    private val RIMAC = RioCauceResumen("rimac", "Río Rímac", "Lima", "Rimac", listOf("Chosica"))
    private val CERCA = Coord(-7.20, -78.30)   // San Marcos, a 24 km del centro
    private val LEJOS = Coord(-8.00, -77.50)   // a unos 145 km
    private val HIDRO_900 = AvisoHidro(
        numero = 900, titulo = "AVISO HIDROLÓGICO N° 900 - ESTACIÓN SAN MARCOS", nivel = 3, sentido = "crecida",
        inicio = "2026-12-18T05:00:00Z", url = "https://www.senamhi.gob.pe/aviso-900",
    )
    private val LLUVIA = listOf(
        LluviaSenamhiActual(clave = "c1", nombre = "AUGUSTO WEBERBAUER", departamento = "Cajamarca", pp_1h = 0.0, umbral_1h = 10.0, pp_6h = 0.0, umbral_6h = 20.0, medido_en = "2026-12-18T19:00:00Z", lat = -7.17, lon = -78.49),
        LluviaSenamhiActual(clave = "l1", nombre = "CAMPO DE MARTE", departamento = "Lima", pp_1h = 0.0, umbral_1h = 4.0, pp_6h = 0.0, umbral_6h = 10.0, medido_en = "2026-12-18T19:00:00Z", lat = -12.07, lon = -77.04),
    )
    private val ALERTA_LIMA = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-420", zona = "Lima", nivel = "alerta")

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""", ts: String = "2026-12-18T14:50:00-05:00") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    private val LATIDOS_OK = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    private fun sanMarcos(donde: Coord, valor: Double = 50.0, estado: String = "normal") = CaudalActual(
        estacion = "San Marcos", rio = "Crisnejas", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = valor, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = estado, lat = donde.lat, lon = donde.lon,
    )

    private fun lecturaSanMarcos(valor: Double = 50.0, estado: String = "normal") = LecturaRio(
        estacion = "San Marcos", departamento = "Cajamarca", valor = valor, unidad = "m3/s", umbral_alerta = 100.0,
        umbral_emergencia = 150.0, estado = estado, fecha = "2026-12-18", hora = "14:00",
    )

    /** Lo que leen del pais Inicio y el mapa (null: esa consulta fallo). */
    private data class Pais(
        val alertas: List<AlertaActual>?,
        val caudales: List<CaudalActual>?,
        val vigilados: List<RioVigiladoMapa>?,
        val senalesVigilados: List<RioSenal>?,
        val rios: List<RioCauceResumen>?,
        val senalesRios: List<RioCauceSenal>?,
        val lluvia: List<LluviaSenamhiActual>?,
        val latidos: List<Latido>?,
        /** hidro_senamhi_actual (la red hidrometrica de SENAMHI) del pais. */
        val hidro: List<HidroSenamhiActual>? = emptyList(),
        /** La ultima lectura de ANA del historial del pais y del departamento (lectura_caudal), si caudal_actual no tiene. */
        val ultimaPais: LecturaCaudalBreve? = null,
        val ultimaDepto: LecturaCaudalBreve? = null,
        /** La consulta de la ultima lectura del departamento fallo. */
        val ultimaDeptoFallo: Boolean = false,
    )

    /** Un dia tranquilo en Cajamarca (con una alerta en Lima, que no es de la zona). */
    private val BASE = Pais(
        alertas = listOf(ALERTA_LIMA),
        caudales = listOf(MASHCON_HOY, sanMarcos(CERCA), CHOSICA),
        vigilados = listOf(VIGILADO),
        senalesVigilados = listOf(RioSenal("mashcon")),
        rios = listOf(CRISNEJAS, RIMAC),
        senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos())), RioCauceSenal("rimac")),
        lluvia = LLUVIA,
        latidos = LATIDOS_OK,
    )

    private fun <T> consulta(x: T?): Consulta<T> = if (x == null) Consulta.Fallo(SIN_RED) else Consulta.Bien(Resultado(x, AHORA, false))

    /** Inicio: los rios del departamento y sus senales (InicioViewModel los filtra asi). */
    private fun inicio(p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): EstadoInicio = ArmadoInicio.armar(datos(p, depto, centro), AHORA)

    /** El chip del mapa: las listas del pais enteras, como MapaViewModel.armar (con la ultima lectura del historial). */
    private fun mapa(p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): ZonaAhora {
        val respaldoPais = p.caudales?.takeIf { Salud.sinLecturaConUmbral(it) }?.let { p.ultimaPais?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) } }
        val pedirDepto = p.caudales != null && Salud.sinLecturaConUmbral(p.caudales, depto)
        val respaldoDepto = if (pedirDepto && !p.ultimaDeptoFallo) p.ultimaDepto?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) } else null
        return Semaforo.zona(
            EntradaZona(
                departamento = depto, centro = centro, alertas = p.alertas, caudales = p.caudales, vigilados = p.vigilados,
                senalesVigilados = p.senalesVigilados, rios = p.rios, senalesRios = p.senalesRios, lluvia = p.lluvia,
                latidos = p.latidos, latidosEnMs = AHORA, hidro = p.hidro, respaldoPaisMs = respaldoPais, respaldoDeptoMs = respaldoDepto,
                respaldoDeptoLeido = !(pedirDepto && p.ultimaDeptoFallo), ahoraMs = AHORA,
            ),
        )
    }

    private fun chip(z: ZonaAhora, depto: String = "Cajamarca") = TextosMapa.chipZona(z.nivel, depto, Semaforo.motivoChip(z)).texto

    private fun mismoNivel(esperado: Nivel, p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): ZonaAhora {
        val e = inicio(p, depto, centro)
        val z = mapa(p, depto, centro)
        assertEquals("disco de Inicio", esperado, e.nivel)
        assertEquals("chip del mapa", esperado, z.nivel)
        return z
    }

    @Test
    fun un_dia_tranquilo_es_normal_en_los_dos() {
        val z = mismoNivel(Nivel.NORMAL, BASE)
        assertEquals("Normal en Cajamarca", chip(z))
        // la alerta de Lima es de Lima
        assertEquals("Alerta en Lima", chip(mismoNivel(Nivel.ALERTA, BASE, "Lima", Coord(-12.0464, -77.0428)), "Lima"))
    }

    @Test
    fun caso1_apagon_de_ana() {
        // caudal_actual vacia (guarda solo ayer y hoy) y rio_cauce_senal sin lecturas; la lluvia de SENAMHI si llega
        val apagon = BASE.copy(caudales = emptyList(), senalesRios = listOf(RioCauceSenal("crisnejas"), RioCauceSenal("rimac")))
        val z = mismoNivel(Nivel.SIN_DATO, apagon)
        // la ingesta no anoto que ANA no respondiera: sin culpar a nadie (zonaAhora.js SIN_LECTOR)
        assertEquals("Sin datos de Cajamarca: no llegan datos nuevos de ANA", chip(z))
        assertEquals("En Cajamarca: no llegan mediciones de ANA de sus ríos.", Semaforo.fraseRios(z))
        // con la falla anotada por la ingesta, si: "ANA no envía"
        val conFalla = apagon.copy(latidos = listOf(latido("avisos"), latido("ingesta", """{"fallas":["ana:timeout"]}"""), latido("rios")))
        assertEquals("Sin datos de Cajamarca: ANA no envía mediciones", chip(mismoNivel(Nivel.SIN_DATO, conFalla)))
    }

    @Test
    fun caso2_el_mashcon_medido_hace_31_horas() {
        // la lectura mas nueva del pais tiene 31 h: un corte largo de ANA, con una sola fecha y sin culpar a ANA
        val viejos = listOf(MASHCON_HOY.copy(fecha = "2026-12-17", hora = "08:00"), sanMarcos(CERCA).copy(fecha = "2026-12-17", hora = "08:00"))
        val senal = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(fecha = "2026-12-17", hora = "08:00"))), RioCauceSenal("rimac"))
        val z = mismoNivel(Nivel.SIN_DATO, BASE.copy(caudales = viejos, senalesRios = senal))
        assertEquals("Sin datos de Cajamarca: ríos sin datos de ANA desde el 17 dic", chip(z))
    }

    @Test
    fun una_lectura_de_7_horas_es_un_corte_corto_y_se_dice_desde_cuando() {
        val viejos = listOf(MASHCON_HOY.copy(hora = "08:00"), sanMarcos(CERCA).copy(hora = "08:00"), CHOSICA.copy(hora = "08:00"))
        val senal = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(hora = "08:00"))), RioCauceSenal("rimac"))
        val z = mismoNivel(Nivel.SIN_DATO, BASE.copy(caudales = viejos, senalesRios = senal))
        assertEquals("Sin datos de Cajamarca: no llegan datos nuevos de ANA desde las 08:00", chip(z))
        val e = inicio(BASE.copy(caudales = viejos, senalesRios = senal))
        assertNull(e.notaAna)
        // la lista de rios y el medidor miden con la misma ventana que la zona (3 h con ANA atrasada): nada "al dia"
        val crisnejas = e.rios.first { it.nombre.contains("Crisnejas") }
        assertTrue(crisnejas.sinMedicion)
        assertEquals("sin medición reciente de ANA desde las 08:00", crisnejas.texto)
        assertTrue(e.rios.all { it.sinMedicion })
        val m = e.medidor!!
        assertFalse(m.alDia)
        // como la web (textosSinMedicion + textoUltimaLectura): la estacion, sin medicion reciente, y su ultima lectura
        assertTrue(m.sinMedicion, m.sinMedicion!!.startsWith("Estación ${m.estacion} (ANA): sin medición reciente. Última lectura: hoy 08:00 (hace 7 h) · "))
        assertEquals(
            "no llegan datos nuevos de ANA desde las 08:00",
            e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora,
        )
        assertFalse(listOfNotNull(e.frase, e.fraseDetalle, e.lineaRios).any { it.contains("ANA no envía") })
    }

    @Test
    fun el_medidor_sin_medicion_reciente_dice_la_estacion_y_su_ultima_lectura() {
        assertEquals(
            "Estación Mashcón (ANA): sin medición reciente. Última lectura: ayer 00:00 (hace 39 h) · 0.34 m³/s",
            ArmadoInicio.sinMedicionReciente("Mashcón", Tiempo.parsearMs("2026-12-17T00:00:00-05:00"), "0.34 m³/s", AHORA),
        )
        assertEquals(
            "Estación Mashcón (ANA): sin medición reciente. Última lectura: 1 dic 19:00 (hace 16 días)",
            ArmadoInicio.sinMedicionReciente("Mashcón", Tiempo.parsearMs("2026-12-01T19:00:00-05:00"), null, AHORA),
        )
        assertEquals("ANA no tiene una medición reciente de esta estación.", ArmadoInicio.sinMedicionReciente(null, null, null, AHORA))
    }

    // ---- el corte largo de ANA (desde el 19 dic de 2026: ANA no responde al servidor, fuera del Peru) ----

    /**
     * caudal_actual vacia (guarda solo ayer y hoy), la ultima lectura de ANA del pais (lectura_caudal) de hace 45 h y la
     * ingesta anotando que ANA no responde: como produccion el 22 dic, corrido al 18 dic.
     */
    private val CORTE = BASE.copy(
        caudales = emptyList(),
        senalesRios = listOf(RioCauceSenal("crisnejas"), RioCauceSenal("rimac")),
        latidos = listOf(latido("avisos"), latido("ingesta", """{"fallas":["ana:2026-12-17","ana:2026-12-18"]}"""), latido("rios")),
        ultimaPais = LecturaCaudalBreve(estacion = "Alamor", rio = "Alamor", departamento = "Piura", fecha = "2026-12-16", hora = "18:00"),
        ultimaDepto = LecturaCaudalBreve(estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-16", hora = "17:00"),
    )

    @Test
    fun corte_largo_el_mismo_nivel_y_la_frase_de_la_web_y_del_servidor() {
        val z = mismoNivel(Nivel.SIN_DATO, CORTE)
        assertTrue(z.corteLargo)
        val frase = "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 16 dic."
        assertEquals(frase, Semaforo.fraseZona(z))
        // el corto del servidor (titular.py _falta_larga) en el chip del mapa
        assertEquals("Sin datos de Cajamarca: ríos sin datos de ANA desde el 16 dic", chip(z))
        val e = inicio(CORTE)
        assertEquals(frase, e.frase)
        // la frase ya lo dice: la nota del corte no se repite; los rios, sin fecha ni culpa
        assertNull(e.notaAna)
        assertEquals("Sin caudales de ANA de estos ríos", e.lineaRios)
        assertEquals("sin caudales de ANA", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        assertFalse(listOfNotNull(e.frase, e.fraseDetalle, e.lineaRios).any { it.contains("ANA no envía") })
    }

    @Test
    fun corte_largo_con_una_alerta_la_nota_va_una_sola_vez() {
        val alerta = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-412", zona = "Cajamarca", nivel = "alerta")
        val conAlerta = CORTE.copy(alertas = listOf(alerta, ALERTA_LIMA))
        assertEquals("Alerta en Cajamarca", chip(mismoNivel(Nivel.ALERTA, conAlerta)))
        val e = inicio(conAlerta)
        // como la web (nivel.js textoAvisos): sin "vigente o por empezar"
        assertEquals("En Cajamarca: aviso naranja de SENAMHI por lluvias.", e.frase)
        assertEquals("Los caudales de ANA no llegan a SIFEC desde el 16 dic.", e.notaAna)
        // con el titular del servidor, que ya lo dice con sus palabras, tampoco se repite
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "alerta", revisado_en = "2026-12-18T19:30:00Z",
            titular_corto = "Alerta en Cajamarca: aviso naranja de SENAMHI; ríos sin datos de ANA desde el 16 dic",
        )
        val conTitular = ArmadoInicio.armar(datos(conAlerta).copy(titular = Consulta.Bien(Resultado(titular, AHORA, false))), AHORA)
        assertTrue(conTitular.titularUsable)
        assertNull(conTitular.notaAna)
    }

    @Test
    fun corte_largo_de_un_solo_departamento_con_su_fecha() {
        // ANA llega al resto del pais (Chosica, 14:00) y las estaciones de Tacna no publican desde el 15 dic: la frase del
        // corte con la fecha de Tacna (titular.py _falta_larga); la lluvia de SENAMHI no la da por normal
        val tacna = Coord(-18.0, -70.25)
        val lluviaTacna = LluviaSenamhiActual(
            clave = "t1", nombre = "JORGE BASADRE", departamento = "Tacna", pp_1h = 0.0, umbral_1h = 8.0, pp_6h = 0.0, umbral_6h = 20.0,
            medido_en = "2026-12-18T19:00:00Z", lat = -18.0, lon = -70.25,
        )
        val conLluvia = BASE.copy(lluvia = LLUVIA + lluviaTacna)
        val sinDatos = conLluvia.copy(ultimaDepto = LecturaCaudalBreve(estacion = "Calientes", rio = "Caplina", departamento = "Tacna", fecha = "2026-12-15", hora = "07:00"))
        val z = mismoNivel(Nivel.SIN_DATO, sinDatos, "Tacna", tacna)
        assertFalse(z.corteLargo)
        assertTrue(z.deptoSinDatos)
        assertEquals("No sabemos cómo están los ríos de Tacna: los caudales de ANA no llegan a SIFEC desde el 15 dic.", Semaforo.fraseZona(z))
        assertEquals("Sin datos de Tacna: ríos sin datos de ANA desde el 15 dic", chip(z, "Tacna"))
        // sin estaciones de ANA en el historial de Tacna, su lluvia revisada si sostiene la calma
        assertEquals("Normal en Tacna", chip(mismoNivel(Nivel.NORMAL, conLluvia, "Tacna", tacna), "Tacna"))
        // la consulta del historial fallo: no se sabe si Tacna tiene rios de ANA
        assertEquals("Sin datos de Tacna: ríos de ANA sin leer", chip(mismoNivel(Nivel.SIN_DATO, conLluvia.copy(ultimaDeptoFallo = true), "Tacna", tacna), "Tacna"))
    }

    @Test
    fun el_relevo_de_ana_detenido_es_falla_de_sifec() {
        // el relevo de ANA (latido 'ana') dejo de escribir a las 11:00; lo ultimo que llego de ANA, a las 10:40
        val captura = "2026-12-18T15:40:00Z"
        val p = BASE.copy(
            caudales = listOf(MASHCON_HOY.copy(hora = "10:00", ts_captura = captura), sanMarcos(CERCA).copy(hora = "10:00", ts_captura = captura), CHOSICA.copy(hora = "10:00", ts_captura = captura)),
            senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(hora = "10:00"))), RioCauceSenal("rimac")),
            latidos = LATIDOS_OK + latido("ana", ts = "2026-12-18T11:00:00-05:00"),
        )
        val z = mismoNivel(Nivel.SIN_DATO, p)
        assertTrue(z.sifecDetenido)
        assertEquals("Sin datos de Cajamarca: ríos de ANA sin actualizar desde las 10:40", chip(z))
        val e = inicio(p)
        assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 10:40.", e.frase)
        assertEquals("SIFEC no actualiza los ríos de ANA desde las 10:40", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        assertNull(e.notaAna)
    }

    // ---- la red hidrometrica de SENAMHI: cubre los rios cuando ANA falta; sus colores no suben el nivel ----

    private fun senamhi(estacion: String, rio: String, depto: String, nivel: String, hora: String = "2026-12-18T19:00:00Z") = HidroSenamhiActual(
        codigo = estacion.take(6), estacion = estacion, rio = rio, departamento = depto, fecha_hora = hora, valor = 1.5, unidad = "m",
        nivel_alerta = nivel, variable = "nivel",
    )

    private val RED = listOf(
        senamhi("HUALLAPE", "Chinchipe", "Cajamarca", "naranja"),
        senamhi("CHIRINOS", "Chinchipe", "Cajamarca", "normal"),
        senamhi("PUERTO INCA", "Pachitea", "Huánuco", "naranja"),
        senamhi("CHOSICA H", "Rímac", "Lima", "normal"),
        senamhi("SANTA EULALIA", "Santa Eulalia", "Lima", "normal"),
        // una lectura de hace 6 h ya no cuenta
        senamhi("OYOTUN", "Zaña", "Lima", "rojo", "2026-12-18T14:00:00Z"),
    )

    @Test
    fun la_marca_de_senamhi_se_muestra_aparte_y_no_sube_el_nivel() {
        // ANA cubre Cajamarca: sigue normal, y la marca de SENAMHI va en su chip (la web: marcaSenamhiDepto)
        val p = BASE.copy(hidro = RED)
        val z = mismoNivel(Nivel.NORMAL, p)
        val marca = "SENAMHI marca en naranja su estación Huallape, del río Chinchipe"
        assertEquals(marca, z.marcaSenamhi)
        assertEquals(marca, inicio(p).marcaSenamhi)
        // con otra estacion en amarillo, cuantas mas y en que color
        val dos = p.copy(hidro = RED + senamhi("TABACONAS", "Tabaconas", "Cajamarca", "amarillo"))
        assertEquals("$marca (y 1 estación más en amarillo)", inicio(dos).marcaSenamhi)
        // en el corte largo tampoco sube el nivel: los rios siguen sin datos
        val corte = mismoNivel(Nivel.SIN_DATO, CORTE.copy(hidro = RED))
        assertEquals("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 16 dic.", Semaforo.fraseZona(corte))
        assertEquals(marca, inicio(CORTE.copy(hidro = RED)).marcaSenamhi)
        // si el titular ya dice "SENAMHI marca en naranja", el chip no lo repite
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "sin_dato", revisado_en = "2026-12-18T19:30:00Z",
            titular_corto = "Sin datos de Cajamarca: ríos sin datos de ANA desde el 16 dic; SENAMHI marca en naranja el río Chinchipe",
        )
        val conTitular = ArmadoInicio.armar(datos(CORTE.copy(hidro = RED)).copy(titular = Consulta.Bien(Resultado(titular, AHORA, false))), AHORA)
        assertTrue(conTitular.titularUsable)
        assertNull(conTitular.marcaSenamhi)
        // el detalle del titular va plegado (puede no verse): si solo el lo dice, la marca se muestra igual
        val plegado = TitularZona(
            departamento = "Cajamarca", nivel = "sin_dato", revisado_en = "2026-12-18T19:30:00Z",
            titular_corto = "Sin datos de Cajamarca: ríos sin datos de ANA desde el 16 dic",
            detalle = "SENAMHI marca en naranja su estación Huallape, del río Chinchipe.",
        )
        val conPlegado = ArmadoInicio.armar(datos(CORTE.copy(hidro = RED)).copy(titular = Consulta.Bien(Resultado(plegado, AHORA, false))), AHORA)
        assertTrue(conPlegado.titularUsable)
        assertEquals(marca, conPlegado.marcaSenamhi)
    }

    @Test
    fun con_ana_atrasada_la_red_de_senamhi_en_normal_cubre_los_rios() {
        // la lectura mas nueva de ANA tiene 7 h: ANA atrasada (ventana de 3 h); en Lima todas las estaciones frescas de
        // SENAMHI estan en normal: los rios cuentan como cubiertos (titular.py senamhi_sin_marca)
        val viejos = listOf(MASHCON_HOY.copy(hora = "08:00"), sanMarcos(CERCA).copy(hora = "08:00"), CHOSICA.copy(hora = "08:00"))
        val p = BASE.copy(
            alertas = emptyList(), caudales = viejos, hidro = RED,
            senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(hora = "08:00"))), RioCauceSenal("rimac")),
        )
        val lima = Coord(-12.0464, -77.0428)
        val z = mismoNivel(Nivel.NORMAL, p, "Lima", lima)
        assertTrue(z.anaAtrasada)
        assertEquals(2, z.senamhiEstaciones)
        assertNull(z.marcaSenamhi)
        assertEquals("Los ríos de Lima se revisan con la red hidrométrica de SENAMHI (2 estaciones): están en nivel normal.", Semaforo.fraseRios(z))
        assertEquals(
            "Tranquilo en Lima: los ríos de Lima están en nivel normal según la hidrometría de SENAMHI (2 estaciones) y no hay avisos de SENAMHI.",
            inicio(p, "Lima", lima).frase,
        )
        assertEquals("Normal en Lima", chip(z, "Lima"))
        // en Cajamarca una estacion marca naranja: la red no cubre, ANA sigue faltando y la marca va aparte
        val caj = mismoNivel(Nivel.SIN_DATO, p)
        assertNull(caj.senamhiEstaciones)
        assertEquals("Sin datos de Cajamarca: no llegan datos nuevos de ANA desde las 08:00", chip(caj))
        assertEquals("SENAMHI marca en naranja su estación Huallape, del río Chinchipe", inicio(p).marcaSenamhi)
        // la red sin leer: no hay reemplazo de ANA
        mismoNivel(Nivel.SIN_DATO, p.copy(hidro = null), "Lima", lima)
    }

    /** Los datos de Inicio de un caso, para cambiarles el titular. */
    private fun datos(p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): DatosInicio {
        val rios = p.rios?.let { Rios.delDepartamento(it, depto) }
        val ids = rios?.map { it.rio_ana }.orEmpty()
        return DatosInicio(
            departamento = depto, centro = centro, titular = Consulta.Bien(Resultado(null, AHORA, false)),
            alertas = consulta(p.alertas), caudales = consulta(p.caudales), vigilados = consulta(p.vigilados),
            senalesVigilados = consulta(p.senalesVigilados), rios = consulta(rios), senalesRios = consulta(p.senalesRios?.filter { it.rio_ana in ids }),
            lluvia = consulta(p.lluvia), latidos = consulta(p.latidos), hidroSenamhi = consulta(p.hidro),
            ultimaPais = Consulta.Bien(Resultado(p.ultimaPais, AHORA, false)),
            ultimaDepto = if (p.ultimaDeptoFallo) Consulta.Fallo(SIN_RED) else Consulta.Bien(Resultado(p.ultimaDepto, AHORA, false)),
        )
    }

    @Test
    fun caso3_los_caudales_no_se_pudieron_leer() {
        val z = mismoNivel(Nivel.SIN_DATO, BASE.copy(caudales = null))
        assertEquals("Sin datos de Cajamarca: ríos de ANA sin leer", chip(z))
    }

    @Test
    fun caso4_el_aviso_hidrologico_900_en_san_marcos_a_24_km() {
        val conAviso = BASE.copy(senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos()), listOf(HIDRO_900)), RioCauceSenal("rimac")))
        assertEquals("Alerta en Cajamarca", chip(mismoNivel(Nivel.ALERTA, conAviso)))
        // la misma estacion a unos 145 km es de otro tramo: no sube la zona en ninguno de los dos
        val lejos = conAviso.copy(caudales = listOf(MASHCON_HOY, sanMarcos(LEJOS), CHOSICA))
        mismoNivel(Nivel.NORMAL, lejos)
        // la estacion de ANA cercana pasa su nivel de alerta
        val enAlerta = BASE.copy(
            caudales = listOf(MASHCON_HOY, sanMarcos(CERCA, 120.0, "alerta"), CHOSICA),
            senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta"))), RioCauceSenal("rimac")),
        )
        mismoNivel(Nivel.ALERTA, enAlerta)
    }

    @Test
    fun caso5_el_lector_de_avisos_no_pudo_leer_la_tabla() {
        val caido = LATIDOS_OK.map { if (it.servicio == "avisos") latido("avisos", """{"fallas":["tabla"],"fallando_desde":"2026-12-18T08:00:00-05:00"}""") else it }
        val z = mismoNivel(Nivel.SIN_DATO, BASE.copy(latidos = caido))
        assertEquals("Sin datos de Cajamarca: avisos de SENAMHI sin leer desde las 08:00", chip(z))
        // Inicio pone lo mismo en su chip de alertas
        assertEquals("Avisos de SENAMHI sin leer desde las 08:00", inicio(BASE.copy(latidos = caido)).avisosSinLeer)
    }

    @Test
    fun las_alertas_sin_leer_y_los_latidos_sin_leer() {
        assertEquals("Sin datos de Cajamarca: alertas oficiales sin leer", chip(mismoNivel(Nivel.SIN_DATO, BASE.copy(alertas = null))))
        // sin latidos no se confirma "no hay avisos", pero el nivel queda (como la web)
        mismoNivel(Nivel.NORMAL, BASE.copy(latidos = null))
    }

    // ---- la red de SENAMHI no calma por las estaciones de otros rios si tu rio no tiene la suya (zonaAhora.js senamhiNormal) ----

    @Test
    fun la_red_de_senamhi_no_calma_tu_rio_con_las_estaciones_de_otros_rios() {
        // ANA atrasada (todo de las 08:00); en Cajamarca la unica estacion fresca de SENAMHI esta en el Chinchipe, en normal
        val viejos = listOf(MASHCON_HOY.copy(hora = "08:00"), sanMarcos(CERCA).copy(hora = "08:00"), CHOSICA.copy(hora = "08:00"))
        val p = BASE.copy(
            alertas = emptyList(), caudales = viejos, hidro = listOf(senamhi("CHIRINOS", "Chinchipe", "Cajamarca", "normal")),
            senalesRios = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(hora = "08:00"))), RioCauceSenal("rimac")),
        )
        // tu rio (el Crisnejas, medido en San Marcos a 24 km) no tiene medicion reciente de ANA ni estacion de SENAMHI:
        // el Chinchipe en normal no dice nada de el, no hay "Tranquilo"
        val z = mismoNivel(Nivel.SIN_DATO, p)
        assertNull(z.senamhiEstaciones)
        assertNull(z.senamhiRio)
        assertEquals("Sin datos de Cajamarca: no llegan datos nuevos de ANA desde las 08:00", chip(z))
        assertFalse(inicio(p).frase.orEmpty().startsWith("Tranquilo"))
        // lo mismo con el rio vigilado junto al centro (el Mashcon)
        val conVigilado = p.copy(vigilados = listOf(VIGILADO.copy(centro_lat = -7.16, centro_lon = -78.51)))
        assertFalse(inicio(conVigilado).frase.orEmpty().startsWith("Tranquilo"))
        mismoNivel(Nivel.SIN_DATO, conVigilado)
        // con una estacion de SENAMHI en tu rio, en normal: la calma de la web, con la estacion y su hora
        val sanJuan = senamhi("SAN JUAN", "Crisnejas", "Cajamarca", "normal").copy(lat = -7.20, lon = -78.32)
        val conEstacion = p.copy(hidro = p.hidro!! + sanJuan)
        val r = mismoNivel(Nivel.NORMAL, conEstacion)
        assertEquals("San Juan", r.senamhiRio?.estacion)
        val frase = "Tranquilo en Cajamarca: el río Crisnejas está en nivel normal según la hidrometría de SENAMHI (estación San Juan, 14:00) y no hay avisos de SENAMHI."
        assertEquals(frase, Semaforo.fraseZona(r))
        assertEquals(frase, inicio(conEstacion).frase)
        assertEquals("Normal en Cajamarca", chip(r))
        // si esa estacion marca naranja, no calma (y la marca va aparte)
        val marcada = p.copy(hidro = p.hidro!! + sanJuan.copy(nivel_alerta = "naranja"))
        mismoNivel(Nivel.SIN_DATO, marcada)
    }

    // ---- el corte de un solo departamento: los rios y las fuentes lo dicen como corte, sin culpar a ANA ----

    @Test
    fun el_corte_de_un_departamento_con_ana_al_dia_en_el_pais() {
        // Chosica midio a las 14:00 (ANA llega al pais); el Mashcon y San Marcos, el 17 dic a las 00:00 (39 h)
        val viejos = listOf(MASHCON_HOY.copy(fecha = "2026-12-17", hora = "00:00"), sanMarcos(CERCA).copy(fecha = "2026-12-17", hora = "00:00"), CHOSICA)
        val senal = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(fecha = "2026-12-17", hora = "00:00"))), RioCauceSenal("rimac"))
        val p = BASE.copy(caudales = viejos, senalesRios = senal)
        val z = mismoNivel(Nivel.SIN_DATO, p)
        assertFalse(z.corteLargo)
        assertTrue(z.deptoSinDatos)
        assertEquals("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 17 dic.", Semaforo.fraseZona(z))
        assertEquals("Sin datos de Cajamarca: ríos sin datos de ANA desde el 17 dic", chip(z))
        val e = inicio(p)
        assertEquals("sin caudales de ANA", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        // cada rio con la fecha de su propia ultima lectura, sin "ANA no envía"
        assertTrue(e.rios.all { it.texto.startsWith("sin datos de ANA") || it.texto.startsWith("sin caudales de ANA") })
        assertFalse(listOfNotNull(e.frase, e.fraseDetalle, e.lineaRios, e.notaAna).any { it.contains("ANA no envía") })
        // el medidor, como en el corte (zonaAhora.js anaLarga incluye el de la zona sola): la estacion y su fecha
        assertEquals("Estación Mashcón (ANA): sin datos desde ayer a las 00:00. Última lectura: 0.34 m³/s.", e.medidor?.sinMedicion)
    }

    // ---- un aviso de SENAMHI que llega solo a una parte del departamento cuenta como aviso (nivel.js nivelEfectivo) ----

    @Test
    fun un_aviso_naranja_en_parte_de_lima_es_aviso_en_el_disco_y_en_el_chip() {
        val lima = Coord(-12.0464, -77.0428)
        // naranja en el 10 % de las estaciones de Lima, sin llegar a la ciudad: aviso, como la web y titular.py
        val parcial = ALERTA_LIMA.copy(cobertura = 0.1, en_capital = false)
        val p = BASE.copy(alertas = listOf(parcial))
        val z = mismoNivel(Nivel.AVISO, p, "Lima", lima)
        assertEquals("Aviso en Lima", chip(z, "Lima"))
        assertEquals("En Lima: aviso naranja de SENAMHI por lluvias en parte de Lima.", inicio(p, "Lima", lima).frase)
        // un cuarto de las estaciones o la ciudad: naranja entero
        mismoNivel(Nivel.ALERTA, BASE.copy(alertas = listOf(parcial.copy(cobertura = 0.25))), "Lima", lima)
        mismoNivel(Nivel.ALERTA, BASE.copy(alertas = listOf(parcial.copy(en_capital = true))), "Lima", lima)
        // dos avisos y el mas alto en parte: como el servidor
        val amarillo = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-421", zona = "Lima", nivel = "aviso", cobertura = 0.9, en_capital = true)
        val dos = BASE.copy(alertas = listOf(parcial, amarillo))
        mismoNivel(Nivel.AVISO, dos, "Lima", lima)
        assertEquals("En Lima: 2 avisos de SENAMHI por lluvias (el más alto, naranja, en parte de Lima).", inicio(dos, "Lima", lima).frase)
        // un aviso hidrologico o un rio de ANA en alerta en otro tramo del departamento tambien bajan a aviso
        val hidro = AlertaActual(tipo = "aviso_hidro", referencia = "hidrologico-2026-901", zona = "Lima", nivel = "alerta", en_capital = false)
        mismoNivel(Nivel.AVISO, BASE.copy(alertas = listOf(hidro)), "Lima", lima)
        val caudal = AlertaActual(tipo = "caudal", referencia = "caudal-chosica", zona = "Lima", nivel = "emergencia", en_capital = false)
        mismoNivel(Nivel.AVISO, BASE.copy(alertas = listOf(caudal)), "Lima", lima)
    }

    // ---- el Callao: la lluvia de las estaciones de Lima a 15 km o menos es la suya (titular.py CALLAO_LLUVIA_KM) ----

    @Test
    fun el_callao_cuenta_la_lluvia_de_lima_a_15_km_o_menos() {
        val callao = Coord(-12.0566, -77.1181)
        // Campo de Marte esta a unos 9 km del Callao: su lluvia revisada sostiene la calma (el Callao no tiene rios de ANA)
        assertEquals("Normal en Callao", chip(mismoNivel(Nivel.NORMAL, BASE, "Callao", callao), "Callao"))
        // sin esa estacion, sin lluvia que revisar
        val sinLima = BASE.copy(lluvia = LLUVIA.filter { it.departamento != "Lima" })
        assertEquals("Sin datos de Callao: sin ríos ni lluvia que SIFEC pueda revisar", chip(mismoNivel(Nivel.SIN_DATO, sinLima, "Callao", callao), "Callao"))
        // la lluvia medida sobre su referencia en esa estacion tambien es la del Callao; una de Lima lejos, no
        val cerca = AlertaActual(tipo = "lluvia", referencia = "lluvia-campo-de-marte", zona = "Lima", nivel = "aviso", lat = -12.07, lon = -77.04)
        val lejos = AlertaActual(tipo = "lluvia", referencia = "lluvia-matucana", zona = "Lima", nivel = "aviso", lat = -11.84, lon = -76.39)
        mismoNivel(Nivel.AVISO, BASE.copy(alertas = listOf(cerca)), "Callao", callao)
        mismoNivel(Nivel.NORMAL, BASE.copy(alertas = listOf(lejos)), "Callao", callao)
    }
}
