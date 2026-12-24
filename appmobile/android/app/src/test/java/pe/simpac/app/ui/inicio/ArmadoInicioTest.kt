package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.io.IOException
import java.time.LocalDate

/**
 * Inicio armado a partir de lo que llego de cada consulta (ArmadoInicio.armar): el nivel de la zona sin
 * titular_zona.nivel, el texto, que hacer en alerta, la copia guardada, los rios, el pronostico y la ubicacion.
 */
class ArmadoInicioTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!   // viernes
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
    private val MASHCON_HOY = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 0.34, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )
    private val NARANJA_HIDRO = AvisoHidro(numero = 1854, nivel = 3, sentido = "crecida", inicio = "2026-12-18T05:00:00Z")
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))
    private val CAIDO = ErrorConsulta.porCodigo(503)

    // un rio con trazo de Cajamarca y su estacion de ANA (San Marcos): cerca (24 km del centro) o lejos (unos 145 km)
    private val CRISNEJAS = RioCauceResumen(rio_ana = "crisnejas", nombre = "Río Crisnejas", departamento = "Cajamarca, La Libertad", rio = "Crisnejas", estaciones = listOf("San Marcos"))
    private val CERCA = Coord(-7.20, -78.30)
    private val LEJOS = Coord(-8.00, -77.50)
    private val HIDRO_SAN_MARCOS = AvisoHidro(
        numero = 900, titulo = "AVISO HIDROLÓGICO N° 900 - ESTACIÓN SAN MARCOS", nivel = 3, sentido = "crecida",
        inicio = "2026-12-18T05:00:00Z", url = "https://www.senamhi.gob.pe/aviso-900",
    )

    private fun ms(iso: String) = Tiempo.parsearMs(iso)!!

    private fun latido(servicio: String, ts: String = "2026-12-18T14:50:00-05:00", resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    /** Los lectores de avisos de SENAMHI, de ANA y de avisos hidrologicos al dia y sin fallas. */
    private val LATIDOS_OK = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    private fun <T> bien(dato: T, en: Long = AHORA, cache: Boolean = false): Consulta<T> = Consulta.Bien(Resultado(dato, en, cache))

    /** Cajamarca sin alertas, con el Mashcon medido hoy (tranquilo) y sin senales: la base de cada caso. */
    private fun datos() = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO,
        titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(MASHCON_HOY)),
        vigilados = bien(listOf(VIGILADO)), senalesVigilados = bien(listOf(RioSenal("mashcon"))),
        rios = bien(emptyList()), senalesRios = bien(emptyList()), latidos = bien(LATIDOS_OK),
    )

    private fun sanMarcos(donde: Coord?, valor: Double = 50.0, estado: String = "normal") = CaudalActual(
        estacion = "San Marcos", rio = "Crisnejas", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = valor, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = estado, lat = donde?.lat, lon = donde?.lon,
    )

    private fun lecturaSanMarcos(valor: Double = 50.0, estado: String = "normal", fecha: String = "2026-12-18") = LecturaRio(
        estacion = "San Marcos", departamento = "Cajamarca", valor = valor, unidad = "m3/s", umbral_alerta = 100.0,
        umbral_emergencia = 150.0, estado = estado, fecha = fecha, hora = "14:00",
    )

    /** Cajamarca sin rio vigilado, con el Crisnejas y su estacion donde se pida. */
    private fun conCrisnejas(estacion: CaudalActual, senal: RioCauceSenal) = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO,
        titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(estacion)),
        vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()),
        rios = bien(listOf(CRISNEJAS)), senalesRios = bien(listOf(senal)), latidos = bien(LATIDOS_OK),
    )

    private fun km(a: Coord) = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, a.lat, a.lon))

    // ---- la firma del resumen, con el texto de la web (TuZona.jsx y PanelZona.jsx) ----

    @Test
    fun la_firma_del_resumen_dice_lo_mismo_que_la_web() {
        val revisado = ms("2026-12-18T14:30:00-05:00")
        // TuZona.jsx: "Resumen redactado automáticamente con las cifras oficiales" o "Resumen del servidor de SIFEC", y "el
        // nivel lo calcula SIFEC con los datos de ANA y SENAMHI"; la app conserva cuando se reviso
        assertEquals(
            "Resumen redactado automáticamente con las cifras oficiales, revisado hoy 14:30 (hace 30 min); el nivel lo calcula SIFEC con los datos de ANA y SENAMHI.",
            ArmadoInicio.firmaResumen("llm", revisado, AHORA),
        )
        assertEquals(
            "Resumen del servidor de SIFEC, revisado hoy 14:30 (hace 30 min); el nivel lo calcula SIFEC con los datos de ANA y SENAMHI.",
            ArmadoInicio.firmaResumen("reglas", revisado, AHORA),
        )
        // cualquier origen que no sea "llm" es del servidor (la web no dice "por reglas")
        assertEquals(ArmadoInicio.firmaResumen("reglas", revisado, AHORA), ArmadoInicio.firmaResumen(null, revisado, AHORA))
        // sin hora de revision no queda "revisado  ()"
        assertEquals("Resumen del servidor de SIFEC; el nivel lo calcula SIFEC con los datos de ANA y SENAMHI.", ArmadoInicio.firmaResumen("reglas", null, AHORA))
        // en Fuentes, el mismo texto (PanelZona.jsx: "(resumen del servidor de SIFEC)")
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "normal", titular_corto = "Cajamarca en calma.",
            generado_en = "2026-12-18T19:30:00Z", revisado_en = "2026-12-18T19:30:00Z", origen = "llm",
        )
        val e = ArmadoInicio.armar(datos().copy(titular = bien(titular)), AHORA)
        assertEquals("Resumen redactado automáticamente con las cifras oficiales", e.fuentes.first { it.nombre.startsWith("Resumen ") }.nombre)
        val reglas = ArmadoInicio.armar(datos().copy(titular = bien(titular.copy(origen = "reglas"))), AHORA)
        assertEquals("Resumen del servidor de SIFEC", reglas.fuentes.first { it.nombre.startsWith("Resumen ") }.nombre)
        assertFalse(reglas.fuentes.any { it.nombre.contains("reglas") })
    }

    // ---- android1: el disco sale de la zona de ahora, no de titular_zona.nivel ----

    @Test
    fun un_aviso_hidrologico_naranja_da_alerta_aunque_el_titular_diga_normal() {
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = "normal", titular_corto = "Cajamarca en calma.",
            generado_en = "2026-12-18T19:30:00Z", revisado_en = "2026-12-18T19:30:00Z", origen = "reglas",
        )
        val e = ArmadoInicio.armar(
            datos().copy(titular = bien(titular), senalesVigilados = bien(listOf(RioSenal("mashcon", avisos_hidro = listOf(NARANJA_HIDRO))))),
            AHORA,
        )
        assertEquals(Nivel.ALERTA, e.nivel)
        // el titular dice otro nivel: no pone el texto; lo explica la frase del rio
        assertFalse(e.titularUsable)
        assertEquals("Río Mashcón: aviso hidrológico naranja de SENAMHI para el río.", e.frase)
        assertTrue(e.fuentes.first { it.nombre.startsWith("Resumen ") }.hora.contains("dice otro nivel"))
        // android6: la causa es un rio, asi que la accion es la del rio
        assertTrue(e.fuerte)
        assertTrue(e.causaRio)
        assertEquals(Cauces.ACCION_ALERTA, e.accion)
    }

    @Test
    fun si_falla_el_titular_con_una_alerta_oficial_no_es_sin_datos() {
        val alerta = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-412", zona = "Cajamarca", nivel = "alerta")
        val e = ArmadoInicio.armar(DatosInicio("Cajamarca", CENTRO, titular = Consulta.Fallo(SIN_RED), alertas = bien(listOf(alerta))), AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertNull(e.error)
        assertTrue(e.tieneDatos)
        assertEquals("En Cajamarca: aviso naranja de SENAMHI por lluvias.", e.frase)
        // la causa es un aviso de SENAMHI por lluvias: la accion es la del aviso
        assertFalse(e.causaRio)
        assertEquals(AvisosMapa.accion(3), e.accion)
        assertTrue(e.avisos.contains("No se pudo leer el resumen de SIFEC para Cajamarca. Revisa tu conexión e inténtalo de nuevo."))
    }

    @Test
    fun un_aviso_hidrologico_de_alerta_actual_da_alerta_con_la_accion_del_rio() {
        val hidro = AlertaActual(tipo = "aviso_hidro", referencia = "hidro-1854", zona = "Cajamarca", nivel = "alerta")
        val e = ArmadoInicio.armar(datos().copy(alertas = bien(listOf(hidro))), AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertTrue(e.causaRio)
        assertEquals(Cauces.ACCION_ALERTA, e.accion)
        // se dice por su nombre, no como "alerta de otro tipo"
        assertEquals("En Cajamarca: aviso hidrológico naranja de SENAMHI.", e.frase)
        val conLluvia = listOf(hidro, AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-412", zona = "Cajamarca", nivel = "aviso"))
        assertEquals(
            "En Cajamarca: aviso amarillo de SENAMHI por lluvias y aviso hidrológico naranja de SENAMHI.",
            ArmadoInicio.armar(datos().copy(alertas = bien(conLluvia)), AHORA).frase,
        )
    }

    @Test
    fun en_emergencia_por_lluvias_la_accion_es_la_del_aviso_rojo() {
        val rojo = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-420", zona = "Cajamarca", nivel = "emergencia")
        val e = ArmadoInicio.armar(datos().copy(alertas = bien(listOf(rojo))), AHORA)
        assertEquals(Nivel.EMERGENCIA, e.nivel)
        assertEquals(AvisosMapa.accion(4), e.accion)
        // sin alerta ni emergencia no hay accion
        assertNull(ArmadoInicio.armar(datos(), AHORA).accion)
    }

    @Test
    fun el_titular_pone_el_texto_solo_si_es_fresco_y_del_mismo_nivel() {
        val fresco = TitularZona(
            departamento = "Cajamarca", nivel = "normal", titular_corto = "Cajamarca sin avisos.",
            generado_en = "2026-12-18T19:30:00Z", revisado_en = "2026-12-18T19:30:00Z", origen = "reglas",
        )
        val e = ArmadoInicio.armar(datos().copy(titular = bien(fresco)), AHORA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertTrue(e.titularUsable)
        assertFalse(e.desactualizado)
        assertFalse(e.fuentes.first { it.nombre.startsWith("Resumen ") }.hora.contains("no se muestra"))

        // revisado hace 3 h y media (11:30): no pone el texto y el aviso de resumen atrasado se muestra
        val viejo = ArmadoInicio.armar(datos().copy(titular = bien(fresco.copy(revisado_en = "2026-12-18T16:30:00Z"))), AHORA)
        assertFalse(viejo.titularUsable)
        assertTrue(viejo.desactualizado)
        assertTrue(viejo.fuentes.first { it.nombre.startsWith("Resumen ") }.hora.contains("ya no está al día"))
        assertEquals(UNA_ESTACION, viejo.frase)
    }

    /** La frase de Cajamarca sin alertas, con los avisos de SENAMHI leidos y su estacion de ANA medida. */
    private val UNA_ESTACION =
        "En Cajamarca no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; su estación de ANA con nivel de alerta, medida en las últimas 30 horas, no lo pasa."

    @Test
    fun nada_que_falte_se_dice_como_calma() {
        // sin alertas y sin estaciones de ANA medidas hoy: sin datos, y la frase lo dice
        val e = ArmadoInicio.armar(DatosInicio("Cajamarca", CENTRO, titular = bien(null), alertas = bien(emptyList())), AHORA)
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertTrue(e.frase!!.endsWith("no se puede decir que los ríos estén normales."))
        // las alertas no se pudieron leer: nunca "normal", y se dice
        val sinAlertas = ArmadoInicio.armar(datos().copy(alertas = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals(Nivel.SIN_DATO, sinAlertas.nivel)
        assertFalse(sinAlertas.alertasLeidas)
        assertEquals("No se pudieron leer las alertas oficiales de Cajamarca.", sinAlertas.frase)
    }

    // ---- blocker 3: lo que dicen los latidos se nombra en la frase, el chip y Fuentes ----

    @Test
    fun fuentes_dicen_si_sifec_reviso_los_avisos_o_desde_cuando_no_pudo() {
        val ok = ArmadoInicio.armar(datos(), AHORA)
        assertEquals("ninguna vigente; SIFEC revisó los avisos de SENAMHI hoy 14:50", ok.fuentes.first { it.nombre.startsWith("Alertas oficiales") }.hora)
        assertNull(ok.avisosSinLeer)
        val caidos = datos().copy(
            latidos = bien(
                listOf(
                    latido("avisos", resumen = """{"fallas":["tabla"],"fallando_desde":"2026-12-18T08:00:00-05:00"}"""),
                    latido("ingesta"),
                    latido("rios", resumen = """{"fallas":["lista"],"fallando_desde":"2026-12-18T09:00:00-05:00"}"""),
                ),
            ),
        )
        val e = ArmadoInicio.armar(caidos, AHORA)
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals("Avisos de SENAMHI sin leer desde las 08:00", e.avisosSinLeer)
        assertTrue(e.frase!!.startsWith("SIFEC no pudo leer los avisos de SENAMHI desde las 08:00"))
        assertEquals("ninguna registrada; avisos de SENAMHI sin leer desde las 08:00", e.fuentes.first { it.nombre.startsWith("Alertas oficiales") }.hora)
        assertTrue(e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora.endsWith("; avisos hidrológicos de SENAMHI sin leer desde las 09:00"))
        // sin latidos no se afirma que SIFEC reviso los avisos (el nivel queda, como en la web)
        val sinLatidos = ArmadoInicio.armar(datos().copy(latidos = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals(Nivel.NORMAL, sinLatidos.nivel)
        assertEquals("ninguna registrada; leídas hoy 15:00", sinLatidos.fuentes.first { it.nombre.startsWith("Alertas oficiales") }.hora)
        assertNull(sinLatidos.avisosSinLeer)
    }

    @Test
    fun caso1_sin_ana_la_lluvia_sola_no_da_normal_en_inicio() {
        val lluvia = LluviaSenamhiActual(
            clave = "c1", nombre = "AUGUSTO WEBERBAUER", departamento = "Cajamarca", pp_1h = 0.0, umbral_1h = 10.0, pp_6h = 0.0,
            umbral_6h = 20.0, medido_en = "2026-12-18T19:00:00Z", lat = -7.17, lon = -78.49,
        )
        // apagon de ANA, la lectura del Mashcon de hace 31 h y caudal_actual sin leer: nunca "Normal"
        val casos = listOf(
            datos().copy(caudales = bien(emptyList()), lluvia = bien(listOf(lluvia))),
            datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-17", hora = "08:00"))), lluvia = bien(listOf(lluvia))),
            datos().copy(caudales = Consulta.Fallo(SIN_RED), lluvia = bien(listOf(lluvia))),
        )
        for (d in casos) assertEquals(Nivel.SIN_DATO, ArmadoInicio.armar(d, AHORA).nivel)
        // la lectura mas nueva del pais tiene 31 h: un corte largo de ANA, dicho como la web y el servidor
        assertEquals(
            "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 17 dic.",
            ArmadoInicio.armar(casos[1], AHORA).frase,
        )
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no se pudieron leer los ríos de ANA: no se puede decir que los ríos estén normales.",
            ArmadoInicio.armar(casos[2], AHORA).frase,
        )
    }

    @Test
    fun sin_la_fecha_del_historial_del_pais_no_se_dice_que_ana_no_envia() {
        // caudal_actual vacia: la fecha de ANA sale del historial del pais (salud.js anaDelPais). Si esa consulta fallo
        // sin una fecha de antes, se dice que no se pudieron leer los rios; nunca "ANA no envía... desde el 16 dic" con la
        // fecha del departamento
        val vacia = datos().copy(caudales = bien(emptyList()), ultimaDepto = bien(LecturaCaudalBreve("Mashcón", "Mashcon", "Cajamarca", "2026-12-16", "18:00")))
        val fallo = ArmadoInicio.armar(vacia.copy(ultimaPais = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals(Nivel.SIN_DATO, fallo.nivel)
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no se pudieron leer los ríos de ANA: no se puede decir que los ríos estén normales.",
            fallo.frase,
        )
        val dichos = listOfNotNull(fallo.frase, fallo.fraseDetalle, fallo.notaMedicion) + fallo.fuentes.map { it.hora }
        assertTrue(dichos.toString(), dichos.none { it.contains("ANA no envía") || it.contains("16 dic") })
        // la copia guardada del arranque sin esa fecha: se esta leyendo, sin los textos de ANA atrasada
        val copia = ArmadoInicio.armar(vacia, AHORA, copia = true)
        assertEquals(Nivel.SIN_DATO, copia.nivel)
        assertFalse(copia.frase.orEmpty(), copia.frase.orEmpty().contains("ANA no envía"))
        // con la fecha leida, el corte de ANA con su fecha
        val leida = ArmadoInicio.armar(vacia.copy(ultimaPais = bien(LecturaCaudalBreve("Alamor", "Alamor", "Piura", "2026-12-17", "08:00"))), AHORA)
        assertEquals("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 17 dic.", leida.frase)
    }

    // ---- rios con trazo: lo que pasa a 50 km o menos sube la zona ----

    @Test
    fun el_aviso_hidrologico_de_un_rio_con_trazo_sube_la_zona_si_su_estacion_queda_cerca() {
        val e = ArmadoInicio.armar(conCrisnejas(sanMarcos(CERCA), RioCauceSenal("crisnejas", listOf(lecturaSanMarcos()), listOf(HIDRO_SAN_MARCOS))), AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertEquals("Río Crisnejas: aviso hidrológico naranja de SENAMHI N.º 900, en San Marcos, a ${km(CERCA)}.", e.frase)
        assertEquals(Cauces.ACCION_ALERTA, e.accion)
        // la frase ya dice el aviso de tu rio y su estacion: no va otra vez en un chip (zonaAhora.js, chip "hidro")
        assertNull(e.hidroTuRio)
        assertNull(e.otraEstacion)
    }

    @Test
    fun el_aviso_hidrologico_de_otro_tramo_no_sube_la_zona_ni_se_dice_como_de_tu_rio() {
        val e = ArmadoInicio.armar(conCrisnejas(sanMarcos(LEJOS), RioCauceSenal("crisnejas", listOf(lecturaSanMarcos()), listOf(HIDRO_SAN_MARCOS))), AHORA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertEquals(UNA_ESTACION, e.frase)
        assertNull(e.accion)
        // su estacion queda a 145 km: ni el chip del aviso de tu rio ni el de otra estacion (el Crisnejas no pasa por tu zona)
        assertNull(e.hidroTuRio)
        assertNull(e.otraEstacion)
    }

    @Test
    fun un_aviso_hidrologico_que_no_se_puede_ubicar_cuenta_como_aviso() {
        val senal = RioCauceSenal("crisnejas", listOf(lecturaSanMarcos()), listOf(HIDRO_SAN_MARCOS))
        // la tabla de estaciones no se pudo leer: puede ser de tu tramo, a lo mas aviso (es naranja) y se dice
        val caida = ArmadoInicio.armar(conCrisnejas(sanMarcos(null), senal).copy(estaciones = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals(Nivel.AVISO, caida.nivel)
        // con la estacion que nombra el aviso, como el titular de la web
        assertEquals("Río Crisnejas: aviso hidrológico naranja de SENAMHI N.º 900 en San Marcos; SIFEC no pudo ubicar su estación.", caida.frase)
        // sin rio del medidor (el Crisnejas no tiene trazo aqui y su estacion no tiene posicion) no hay chip del aviso de tu
        // rio: el de la web es el del rio principal (zonaAhora.js, chip "hidro"); la frase ya dice el aviso
        assertNull(caida.hidroTuRio)
        // un rojo sin ubicar tampoco da emergencia
        val rojo = senal.copy(avisos_hidro = listOf(HIDRO_SAN_MARCOS.copy(nivel = 4)))
        assertEquals(Nivel.AVISO, ArmadoInicio.armar(conCrisnejas(sanMarcos(null), rojo).copy(estaciones = Consulta.Fallo(SIN_RED)), AHORA).nivel)
        // la tabla se leyo y no tiene su estacion: es de otro tramo, no sube nada ni se dice "no pudo ubicar"
        val tabla = TablaEstaciones(listOf(EstacionSenamhi("220405", "CACAO", lat = -5.8837, lon = -78.9625)))
        val leida = ArmadoInicio.armar(conCrisnejas(sanMarcos(null), senal).copy(estaciones = bien(tabla)), AHORA)
        assertEquals(Nivel.NORMAL, leida.nivel)
        assertEquals(UNA_ESTACION, leida.frase)
        assertNull(leida.hidroTuRio)
        // mientras la tabla llega, la zona espera: nunca "Normal"
        val esperando = ArmadoInicio.armar(conCrisnejas(sanMarcos(null), senal).copy(estacionesPendientes = true), AHORA)
        assertEquals(Nivel.SIN_DATO, esperando.nivel)
        assertEquals(Semaforo.CONSULTANDO_HIDRO, esperando.frase)
        // la tabla tiene su estacion a 24 km: sube con su color y dice donde queda
        val cerca = TablaEstaciones(listOf(EstacionSenamhi("107006", "SAN MARCOS", lat = CERCA.lat, lon = CERCA.lon)))
        val ubicado = ArmadoInicio.armar(conCrisnejas(sanMarcos(null), senal).copy(estaciones = bien(cerca)), AHORA)
        assertEquals(Nivel.ALERTA, ubicado.nivel)
        assertEquals("Río Crisnejas: aviso hidrológico naranja de SENAMHI N.º 900, en San Marcos, a ${km(CERCA)}.", ubicado.frase)
    }

    @Test
    fun la_estacion_de_ana_cercana_en_alerta_sube_la_zona_y_una_lejana_no() {
        val cerca = ArmadoInicio.armar(conCrisnejas(sanMarcos(CERCA, 120.0, "alerta"), RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta")))), AHORA)
        assertEquals(Nivel.ALERTA, cerca.nivel)
        assertEquals("Río Crisnejas: el río pasó su nivel de alerta (ANA), en San Marcos, a ${km(CERCA)}.", cerca.frase)
        assertTrue(cerca.causaRio)
        assertEquals(Cauces.ACCION_ALERTA, cerca.accion)
        // la frase ya dice la estacion y a cuanto queda: ningun chip lo repite (la web no tiene el chip del rio destacado)
        assertNull(cerca.otraEstacion)
        assertNull(cerca.rioLejos)

        // a mas de 50 km es de otra zona: la trae alerta_actual en el departamento de su estacion
        val lejos = ArmadoInicio.armar(conCrisnejas(sanMarcos(LEJOS, 120.0, "alerta"), RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta")))), AHORA)
        assertEquals(Nivel.NORMAL, lejos.nivel)
    }

    @Test
    fun la_estacion_que_decide_el_nivel_es_la_del_medidor_aunque_su_alerta_sea_vieja() {
        // el Crisnejas pasa por tu zona con dos estaciones de ANA: San Marcos, a 24 km, marco alerta el 16 dic y dejo de
        // transmitir (pasa en una crecida); Cajabamba, a mas de 50 km, esta al dia en normal. El medidor es el de San Marcos
        // (Cauces.lecturaParaOrigen entre todas las lecturas del rio, como estadoLocalTrazado de la web) y la zona sale de
        // la misma estacion: alerta, con la hora de su ultimo dato (zonaAhora.js titularCorto, paso 1). Antes la zona miraba
        // solo las estaciones al dia, se quedaba con Cajabamba y decia "Normal" bajo un medidor en alerta
        val crisnejas = CRISNEJAS.copy(estaciones = listOf("San Marcos", "Cajabamba"))
        val vieja = sanMarcos(CERCA, 120.0, "alerta").copy(fecha = "2026-12-16")
        val cajabamba = sanMarcos(LEJOS).copy(estacion = "Cajabamba")
        val d = conCrisnejas(vieja, RioCauceSenal("crisnejas")).copy(
            caudales = bien(listOf(vieja, cajabamba)), rios = bien(listOf(crisnejas)), trazos = bien(mapOf("crisnejas" to TRAZO_CRISNEJAS)),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("San Marcos", e.medidor?.estacion)
        assertFalse(e.medidor!!.alDia)
        assertEquals(Nivel.ALERTA, e.nivel)
        val dato = Tiempo.deCuando(ms("2026-12-16T14:00:00-05:00"), AHORA)
        assertEquals(
            "Río Crisnejas: el río pasó su nivel de alerta (ANA), en San Marcos, a ${km(CERCA)}. Último dato de ANA $dato; puede haber cambiado.",
            e.frase,
        )
        // "Último dato de ANA ..." ya dice que no hay una medicion reciente: sin la nota
        assertNull(e.notaMedicion)
        // al dia, sin la hora
        val hoy = ArmadoInicio.armar(d.copy(caudales = bien(listOf(sanMarcos(CERCA, 120.0, "alerta"), cajabamba))), AHORA)
        assertEquals("Río Crisnejas: el río pasó su nivel de alerta (ANA), en San Marcos, a ${km(CERCA)}.", hoy.frase)
        // una calma vieja de San Marcos no calma, y Cajabamba no habla por ella: tu rio queda sin medir y la zona lo dice en vez
        // de "Normal" (zonaAhora.js titularCorto, paso 7)
        val dVieja = d.copy(caudales = bien(listOf(sanMarcos(CERCA).copy(fecha = "2026-12-16"), cajabamba)))
        val calmaVieja = ArmadoInicio.armar(dVieja, AHORA)
        assertEquals("San Marcos", calmaVieja.medidor?.estacion)
        assertEquals(Nivel.SIN_DATO, calmaVieja.nivel)
        assertEquals("Sin medición de ANA del río Crisnejas desde el 16 dic.", calmaVieja.frase)
        assertNull(calmaVieja.notaMedicion)
        // con una estacion de SENAMHI de tu rio en normal, la calma es la de esa estacion (paso 6), aunque ANA cubra el resto
        // del departamento
        val sanJuan = HidroSenamhiActual(
            codigo = "107010", estacion = "SAN JUAN", rio = "Crisnejas", departamento = "Cajamarca", fecha_hora = "2026-12-18T19:00:00Z",
            valor = 1.5, unidad = "m", nivel_alerta = "normal", variable = "nivel", lat = -7.20, lon = -78.32,
        )
        val conRed = ArmadoInicio.armar(dVieja.copy(hidroSenamhi = bien(listOf(sanJuan))), AHORA)
        assertEquals(Nivel.NORMAL, conRed.nivel)
        assertEquals(
            "Tranquilo en Cajamarca: el río Crisnejas está en nivel normal según la hidrometría de SENAMHI (estación San Juan, 14:00) y no hay avisos de SENAMHI.",
            conRed.frase,
        )
        // si esa estacion marca naranja, no calma
        assertEquals(Nivel.SIN_DATO, ArmadoInicio.armar(dVieja.copy(hidroSenamhi = bien(listOf(sanJuan.copy(nivel_alerta = "naranja")))), AHORA).nivel)
    }

    /** Una fila de ANA en alerta del departamento, lejos (Cacao, del Huayllabamba, a unos 151 km de Cajamarca). */
    private val CACAO_EN_ALERTA = AlertaActual(
        tipo = "caudal", referencia = "Cacao (Huayllabamba)", zona = "Cajamarca", nivel = "alerta", detalle = "Nivel 4,1 m, estable",
        ts = "2026-12-18T14:00:00-05:00", lat = -5.8837, lon = -78.9625, en_capital = false,
    )

    @Test
    fun tu_rio_va_primero_y_debajo_las_demas_alertas_sin_repetir_la_suya() {
        // zonaAhora.js titularCorto, paso 1 antes que el 2: con el Crisnejas en alerta en San Marcos (a 24 km) y su fila en
        // alerta_actual, la tarjeta habla de tu rio y no de "1 río en alerta según ANA", que dice lo mismo con menos
        val crisnejas = CRISNEJAS.copy(estaciones = listOf("San Marcos"))
        val alta = sanMarcos(CERCA, 120.0, "alerta")
        val fila = AlertaActual(
            tipo = "caudal", referencia = "San Marcos (Crisnejas)", zona = "Cajamarca", nivel = "alerta", detalle = "Caudal 120 m³/s, estable",
            ts = "2026-12-18T14:00:00-05:00", lat = CERCA.lat, lon = CERCA.lon, en_capital = false,
        )
        val d = conCrisnejas(alta, RioCauceSenal("crisnejas")).copy(
            rios = bien(listOf(crisnejas)), trazos = bien(mapOf("crisnejas" to TRAZO_CRISNEJAS)), alertas = bien(listOf(fila)),
        )
        val deTuRio = "Río Crisnejas: el río pasó su nivel de alerta (ANA), en San Marcos, a ${km(CERCA)}."
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertEquals(deTuRio, e.frase)
        assertNull(e.fraseDetalle)
        // con otra alerta en el departamento, esa va debajo, sin contar otra vez la de tu rio
        val aCacao = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -5.8837, -78.9625))
        val conLejana = ArmadoInicio.armar(d.copy(alertas = bien(listOf(fila, CACAO_EN_ALERTA))), AHORA)
        assertEquals(deTuRio, conLejana.frase)
        assertEquals("El río Huayllabamba está en alerta en Cacao (a $aCacao), según ANA.", conLejana.fraseDetalle)
        assertNull(conLejana.rioLejos)
        // un aviso rojo que rige aqui es mas grave: va primero y tu rio debajo
        val rojo = AlertaActual(
            tipo = "aviso", referencia = "531", zona = "Cajamarca", nivel = "emergencia", ts = "2026-12-18T14:00:00-05:00",
            hasta = "2026-12-19T14:00:00-05:00", cobertura = 0.9, en_capital = true,
        )
        val conRojo = ArmadoInicio.armar(d.copy(alertas = bien(listOf(fila, rojo))), AHORA)
        assertEquals(Nivel.EMERGENCIA, conRojo.nivel)
        assertTrue(conRojo.frase.orEmpty(), conRojo.frase.orEmpty().startsWith("En Cajamarca: aviso rojo de SENAMHI"))
        assertEquals(deTuRio, conRojo.fraseDetalle)
    }

    @Test
    fun atentos_por_tu_rio_antes_que_un_rio_lejano_en_alerta() {
        // zonaAhora.js titularCorto: tu rio cerca de su nivel (paso 5) antes que uno en alerta lejos de ti (paso 5b), que cuenta
        // igual ("atentos"). Un aviso de SENAMHI que rige aqui sigue primero
        val crisnejas = CRISNEJAS.copy(estaciones = listOf("San Marcos"))
        val d = conCrisnejas(sanMarcos(CERCA, 95.0, "normal"), RioCauceSenal("crisnejas")).copy(
            rios = bien(listOf(crisnejas)), trazos = bien(mapOf("crisnejas" to TRAZO_CRISNEJAS)), alertas = bien(listOf(CACAO_EN_ALERTA)),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        val aCacao = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -5.8837, -78.9625))
        val lejano = "El río Huayllabamba está en alerta en Cacao (a $aCacao), según ANA."
        assertEquals(Nivel.AVISO, e.nivel)
        assertTrue(e.frase.orEmpty(), e.frase.orEmpty().startsWith("Río Crisnejas: "))
        assertTrue(e.frase.orEmpty(), e.frase.orEmpty().contains("en San Marcos, a ${km(CERCA)}."))
        assertEquals(lejano, e.fraseDetalle)
        val amarillo = AlertaActual(
            tipo = "aviso", referencia = "530", zona = "Cajamarca", nivel = "aviso", ts = "2026-12-18T14:00:00-05:00", hasta = "2026-12-19T14:00:00-05:00",
        )
        val conAviso = ArmadoInicio.armar(d.copy(alertas = bien(listOf(CACAO_EN_ALERTA, amarillo))), AHORA)
        assertEquals("En Cajamarca: aviso amarillo de SENAMHI por lluvias. $lejano", conAviso.frase)
        assertEquals(e.frase, conAviso.fraseDetalle)
    }

    @Test
    fun un_aviso_hidrologico_naranja_lejos_va_en_su_chip_si_el_texto_habla_de_otra_cosa() {
        // zonaAhora.js alertasRioLejanas: tambien los avisos hidrologicos naranjas o rojos del departamento que quedan lejos de
        // ti y no son de uno de tus rios. Con el color de "atentos", sin subir el nivel
        val hidro = AlertaActual(
            tipo = "aviso_hidro", referencia = "SENAMHI hidro N.º 1950", zona = "Cajamarca", nivel = "alerta",
            detalle = "Aviso hidrológico naranja: crecida del río Huayllabamba (estación CACAO)", ts = "2026-12-18T14:00:00-05:00",
            lat = -5.8837, lon = -78.9625, en_capital = false,
        )
        val amarillo = AlertaActual(
            tipo = "aviso", referencia = "530", zona = "Cajamarca", nivel = "aviso", ts = "2026-12-18T14:00:00-05:00", hasta = "2026-12-19T14:00:00-05:00",
        )
        val deLluvias = TitularZona(
            departamento = "Cajamarca", nivel = "aviso", titular_corto = "Atentos en Cajamarca: aviso amarillo de SENAMHI por lluvias.",
            generado_en = "2026-12-18T19:30:00Z", revisado_en = "2026-12-18T19:30:00Z", origen = "reglas",
        )
        val aCacao = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -5.8837, -78.9625))
        val d = datos().copy(alertas = bien(listOf(hidro, amarillo)), titular = bien(deLluvias))
        val e = ArmadoInicio.armar(d, AHORA)
        assertTrue(e.titularUsable)
        assertEquals(Nivel.AVISO, e.nivel)
        assertEquals(ChipRioZona("Aviso hidrológico naranja de SENAMHI para el río Huayllabamba en Cacao (a $aCacao)", Nivel.AVISO), e.rioLejos)
        // un amarillo no (la web solo lleva los naranjas y rojos), ni si el texto ya habla de ese aviso
        assertNull(ArmadoInicio.armar(d.copy(alertas = bien(listOf(hidro.copy(nivel = "aviso"), amarillo))), AHORA).rioLejos)
        val loDice = deLluvias.copy(titular_corto = "Atentos en Cajamarca: aviso hidrológico naranja de SENAMHI para el río Huayllabamba.")
        assertNull(ArmadoInicio.armar(d.copy(titular = bien(loDice)), AHORA).rioLejos)
        // junto a Cacao es tu tramo: no es un rio lejano
        assertNull(ArmadoInicio.armar(d.copy(centro = Coord(-5.90, -78.95)), AHORA).rioLejos)
    }

    @Test
    fun una_estacion_lejana_al_dia_no_habla_por_la_cercana_sin_lectura() {
        // San Marcos (a 24 km) sin valor publicado y Cajabamba (a mas de 50 km) al dia en alerta, con el trazo del Crisnejas a
        // menos de 30 km: la estacion de tu tramo es San Marcos (la del medidor, vacio) y la zona no sube por Cajabamba ni
        // la nombra (la web tampoco: estadoLocalTrazado mira la mas cercana con nivel de alerta, tenga o no lectura)
        val crisnejas = CRISNEJAS.copy(estaciones = listOf("San Marcos", "Cajabamba"))
        val sinValor = sanMarcos(CERCA).copy(valor = null, estado = null)
        val enAlerta = sanMarcos(LEJOS, 120.0, "alerta").copy(estacion = "Cajabamba")
        val d = conCrisnejas(sinValor, RioCauceSenal("crisnejas")).copy(
            caudales = bien(listOf(sinValor, enAlerta)), rios = bien(listOf(crisnejas)), trazos = bien(mapOf("crisnejas" to TRAZO_CRISNEJAS)),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("San Marcos", e.medidor?.estacion)
        assertFalse(e.medidor!!.alDia)
        assertFalse(e.frase.orEmpty().contains("Cajabamba"))
        assertTrue(e.nivel != Nivel.AVISO)
    }

    @Test
    fun el_lago_titicaca_es_el_sujeto_de_su_frase() {
        // Puno: Muelle Enafer (rio "Titicaca" en ANA, a menos de 1 km del centro) sobre su nivel de alerta, sin rio con trazo
        // ni vigilado a 30 km o menos: la estacion suelta da el medidor y la frase nombra al lago como sujeto, como el titular
        // de la web (zonaAhora.js titularCorto con elRio); nunca "el río" para el lago
        val puno = Coord(-15.8402, -70.0219)
        val enafer = CaudalActual(
            estacion = "Muelle Enafer", rio = "Titicaca", departamento = "Puno", fecha = "2026-12-18", hora = "14:00", valor = 3809.4,
            unidad = "m.s.n.m", umbral_alerta = 3809.0, umbral_emergencia = 3810.25, estado = "alerta", lat = -15.83647, lon = -70.016,
        )
        val d = DatosInicio(
            departamento = "Puno", centro = puno, titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(enafer)),
            vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()), rios = bien(emptyList()), senalesRios = bien(emptyList()),
            trazos = bien(emptyMap()), latidos = bien(LATIDOS_OK),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("Lago Titicaca", e.medidor?.rio)
        assertEquals(Nivel.ALERTA, e.nivel)
        val aEnafer = Geo.distanciaTexto(Geo.distanciaKm(puno.lat, puno.lon, -15.83647, -70.016))
        assertEquals("El lago Titicaca pasó su nivel de alerta (ANA), en Muelle Enafer, a $aEnafer.", e.frase)
        // en emergencia, igual
        val emergencia = ArmadoInicio.armar(d.copy(caudales = bien(listOf(enafer.copy(valor = 3810.5, estado = "emergencia")))), AHORA)
        assertEquals(Nivel.EMERGENCIA, emergencia.nivel)
        assertEquals("El lago Titicaca pasó su nivel de emergencia (ANA), en Muelle Enafer, a $aEnafer.", emergencia.frase)
        // con su fila en alerta_actual (lo de siempre en alerta), la misma frase y no "En Puno: 1 río en alerta según ANA."
        val fila = AlertaActual(
            tipo = "caudal", referencia = "Muelle Enafer (Titicaca)", zona = "Puno", nivel = "alerta", detalle = "Nivel 3809,4 m s. n. m., estable",
            ts = "2026-12-18T14:00:00-05:00", lat = -15.83647, lon = -70.016, en_capital = true,
        )
        val conFila = ArmadoInicio.armar(d.copy(alertas = bien(listOf(fila))), AHORA)
        assertEquals(e.frase, conFila.frase)
        assertNull(conFila.fraseDetalle)
        // su alerta de hace dos dias, con la hora de su ultimo dato
        val vieja = ArmadoInicio.armar(d.copy(caudales = bien(listOf(enafer.copy(fecha = "2026-12-16")))), AHORA)
        assertEquals(
            "El lago Titicaca pasó su nivel de alerta (ANA), en Muelle Enafer, a $aEnafer. " +
                "Último dato de ANA ${Tiempo.deCuando(ms("2026-12-16T14:00:00-05:00"), AHORA)}; puede haber cambiado.",
            vieja.frase,
        )
        // que lo diga la frase basta: sin la nota de que no hay una medicion reciente
        assertNull(vieja.notaMedicion)
    }

    // ---- un rio vigilado o una fila de ANA lejos de tu zona no es tu rio (zonaAhora.js calcularZona y filasEnPunto) ----

    /** El cauce del Mashcon (rio_vigilado_mapa, recortado a sus extremos y su centro): pasa junto a la ciudad de Cajamarca. */
    private val CAUCE_MASHCON = JsonSifec.parseToJsonElement(
        """{"type":"LineString","coordinates":[[-78.5275,-7.18491],[-78.49459,-7.14987],[-78.46168,-7.11483]]}""",
    )
    private val JAEN = Coord(-5.708, -78.808)
    private val MASHCON_EN_ALERTA = MASHCON_HOY.copy(valor = 15.2, estado = "alerta", lat = -7.165, lon = -78.4783)

    /** La fila 'caudal' de alerta_actual del Mashcon en alerta, como la escribe el worker (con su punto y si llega a la ciudad). */
    private fun filaMashcon(enCapital: Boolean? = true) = AlertaActual(
        tipo = "caudal", referencia = "Mashcón (Mashcon)", zona = "Cajamarca", nivel = "alerta", detalle = "Caudal 15,2 m³/s, estable",
        valor = 15.2, umbral = 14.0, ts = "2026-12-18T14:00:00-05:00", lat = -7.165, lon = -78.4783, en_capital = enCapital,
    )

    @Test
    fun el_mashcon_en_alerta_a_166_km_deja_a_jaen_atentos_y_a_cajamarca_en_alerta() {
        // Jaen (Cajamarca) queda a unos 166 km de la estacion del Mashcon: un vigilado a mas de 30 km no es tu rio y la fila
        // 'caudal' de su estacion, a mas de 50 km, cuenta a lo mas como "aviso", con el texto de la web (zonaAhora.js
        // titularCorto, paso 5b). Antes Jaen salia en Alerta y con "aléjate de la orilla"
        val d = datos().copy(
            centro = JAEN, alertas = bien(listOf(filaMashcon())), caudales = bien(listOf(MASHCON_EN_ALERTA)),
            vigilados = bien(listOf(VIGILADO.copy(cauce = CAUCE_MASHCON))), trazos = bien(emptyMap()), zonasVigilado = bien(emptyList()),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.AVISO, e.nivel)
        assertNull(e.accion)
        assertFalse(e.causaRio)
        val aMashcon = Geo.distanciaTexto(Geo.distanciaKm(JAEN.lat, JAEN.lon, -7.165, -78.4783))
        assertEquals("Atentos en Cajamarca: el río Mashcon está en alerta en Mashcón (a $aMashcon), según ANA.", e.frase)
        // el chip de alertas se pinta con lo que la fila pone en tu zona (atentos), no con su nivel en el departamento
        assertEquals(Nivel.AVISO, e.nivelAlertas)
        // en la ciudad de Cajamarca, el Mashcon en alerta sigue en Alerta (la fila y el vigilado cuentan enteros)
        val cajamarca = ArmadoInicio.armar(d.copy(centro = CENTRO), AHORA)
        assertEquals(Nivel.ALERTA, cajamarca.nivel)
        assertEquals(Cauces.ACCION_ALERTA, cajamarca.accion)
        assertEquals(Nivel.ALERTA, cajamarca.nivelAlertas)
        // con otra alerta en el departamento, la frase la dice y nombra al rio lejano aparte
        val amarillo = AlertaActual(
            tipo = "aviso", referencia = "530", zona = "Cajamarca", nivel = "aviso", ts = "2026-12-18T14:00:00-05:00", hasta = "2026-12-19T14:00:00-05:00",
        )
        val conAviso = ArmadoInicio.armar(d.copy(alertas = bien(listOf(filaMashcon(), amarillo))), AHORA)
        assertEquals(Nivel.AVISO, conAviso.nivel)
        assertEquals(
            "En Cajamarca: aviso amarillo de SENAMHI por lluvias. El río Mashcon está en alerta en Mashcón (a $aMashcon), según ANA.",
            conAviso.frase,
        )
        // la fila sin su punto se ubica por su estacion en caudal_actual (zonaAhora.js estacionDeAlerta); sin poder ubicarla,
        // cuenta como antes en todo el departamento
        val sinPunto = filaMashcon().copy(lat = null, lon = null)
        assertEquals(Nivel.AVISO, ArmadoInicio.armar(d.copy(alertas = bien(listOf(sinPunto))), AHORA).nivel)
        val sinUbicar = sinPunto.copy(referencia = "Otra estación (Otro)")
        assertEquals(Nivel.ALERTA, ArmadoInicio.armar(d.copy(alertas = bien(listOf(sinUbicar))), AHORA).nivel)
    }

    @Test
    fun una_fila_de_ana_cerca_cuenta_entera_aunque_no_llegue_a_la_capital() {
        // a 50 km o menos de su estacion, la fila 'caudal' cuenta con su nivel oficial en tu zona aunque no llegue a la ciudad
        // de referencia (zonaAhora.js filasEnPunto "cerca"): en el departamento cuenta como aviso (Alertas.nivelEnZona), pero
        // ahi esta tu rio. A unos 29 km de la estacion del Mashcon (no es la estacion suelta del medidor: pasa de 15 km)
        val cerca = Coord(-7.40, -78.60)
        val d = datos().copy(
            centro = cerca, alertas = bien(listOf(filaMashcon(enCapital = false))), caudales = bien(listOf(MASHCON_EN_ALERTA)),
            vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()), trazos = bien(emptyMap()), zonasVigilado = bien(emptyList()),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.ALERTA, e.nivel)
        assertEquals(Cauces.ACCION_ALERTA, e.accion)
        assertEquals(Nivel.ALERTA, e.nivelAlertas)
        // la frase cuenta la fila con lo que pone en tu zona: "en alerta", no "sobre su nivel en otra parte del departamento"
        assertEquals("En Cajamarca: 1 río en alerta según ANA.", e.frase)
    }

    @Test
    fun un_vigilado_cercano_con_su_estacion_lejos_cuenta_como_atentos() {
        // el cauce del vigilado pasa junto a tu zona, pero su estacion de ANA queda a mas de 50 km: su alerta no es la de tu
        // tramo y cuenta como "atentos" (PrincipalZona.acotarLejana, la misma regla del medidor), diciendo donde queda
        val lejos = MASHCON_EN_ALERTA.copy(lat = -7.60, lon = -78.00)
        val d = datos().copy(
            caudales = bien(listOf(lejos)), vigilados = bien(listOf(VIGILADO.copy(cauce = CAUCE_MASHCON))), trazos = bien(emptyMap()),
            zonasVigilado = bien(emptyList()),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.AVISO, e.nivel)
        assertNull(e.accion)
        val aEstacion = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -7.60, -78.00))
        assertEquals("Río Mashcón: está en alerta en Mashcón (a $aEstacion), según ANA.", e.frase)
    }

    // ---- android5: rios sin "sin señales hoy", con la hora de la medicion ----

    @Test
    fun sin_medicion_reciente_del_rio_del_medidor_la_nota_dice_desde_cuando_como_la_web() {
        // caudal_actual (ayer y hoy) solo trae la lectura de ayer de San Marcos: ANA atrasada, sin latido que culpe a ANA
        val ayer = sanMarcos(CERCA).copy(fecha = "2026-12-17")
        val viejo = DatosInicio(
            departamento = "Cajamarca", centro = CENTRO, titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(ayer)),
            ultimaPais = bien(null),
            vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()), rios = bien(listOf(CRISNEJAS)),
            senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(fecha = "2026-12-17"))))),
        )
        val e = ArmadoInicio.armar(viejo, AHORA)
        // sin rio del medidor (el Crisnejas no tiene trazo aqui ni hay vigilado) no hay nota de un rio: la de la web es la del
        // rio principal (zonaAhora.js notas, tieneEstacion); lo que falta de ANA lo dicen el texto y Fuentes
        assertNull(e.notaMedicion)
        // Fuentes dice cuando midio ANA, no cuando leyo la app
        assertEquals("no llegan datos nuevos de ANA desde ayer a las 14:00", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        // y la zona no queda "normal" por eso
        assertEquals(Nivel.SIN_DATO, e.nivel)

        // la fila sigue a caudal_actual con la regla del mapa (como la zona y el medidor): una lectura que solo trae
        // rio_cauce_senal (la vista sale de caudal_actual) no se muestra; sin ninguna, sin hora y sin culpar a nadie
        val soloVista = viejo.copy(
            caudales = bien(emptyList()),
            senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(fecha = "2026-12-16"))))),
        )
        val v = ArmadoInicio.armar(soloVista, AHORA)
        assertNull(v.notaMedicion)
        // sin "de sus ríos" (sin el "En Cajamarca:" de la web, "sus" no tenia a que referirse): el rotulo "Ríos (ANA)" ya
        // dice de que rios habla, como las otras ramas de la fila
        assertEquals("no llegan mediciones de ANA", v.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        assertEquals(Nivel.SIN_DATO, v.nivel)

        // el Mashcon (vigilado, el rio del medidor) medido ayer a las 14:00: la nota de la web (zonaAhora.js notas), con el
        // rio y desde cuando, sin culpar a nadie
        val mashcon = ArmadoInicio.armar(datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-17")))), AHORA)
        assertFalse(mashcon.medidor!!.alDia)
        assertEquals("Sin medición reciente de ANA del río Mashcón desde ayer a las 14:00.", mashcon.notaMedicion)
        // si ademas no se pudieron leer sus senales, las dos cosas: una no tapa a la otra (la web las lista)
        val sinSenales = ArmadoInicio.armar(
            datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-17"))), senalesVigilados = Consulta.Fallo(SIN_RED)), AHORA,
        )
        assertEquals("No se pudieron leer todos los ríos de Cajamarca. Revisa tu conexión e inténtalo de nuevo.", sinSenales.avisoRios)
        assertEquals(mashcon.notaMedicion, sinSenales.notaMedicion)
        // al dia, sin nota
        assertNull(ArmadoInicio.armar(datos(), AHORA).notaMedicion)
    }

    @Test
    fun si_no_se_pudieron_leer_los_rios_se_dice_en_vez_de_la_linea() {
        val e = ArmadoInicio.armar(datos().copy(rios = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals("No se pudieron leer todos los ríos de Cajamarca. Revisa tu conexión e inténtalo de nuevo.", e.avisoRios)
        assertNull(e.notaMedicion)
    }

    @Test
    fun el_medidor_dice_cuando_se_midio_y_marca_la_hora_solo_si_sifec_no_actualiza_los_rios() {
        // medido a las 11:00 y la ingesta de SIFEC detenida desde las 11:30, sin el relevo de ANA: la falla es de SIFEC. Lo
        // mas nuevo del pais es de las 11:00 (ANA atrasada): una lectura vale 3 h, como en la zona (zonaAhora.js ventanaH),
        // asi que el medidor va vacio, con su ultima lectura y su edad
        val detenida = latido("ingesta", ts = "2026-12-18T11:30:00-05:00")
        val once = datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(hora = "11:00"))))
        val e = ArmadoInicio.armar(once.copy(latidos = bien(listOf(latido("avisos"), detenida, latido("rios")))), AHORA)
        assertEquals("SIFEC no actualiza los ríos de ANA desde las 11:30", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 11:30.", e.frase)
        val vacio = e.medidor!!
        assertFalse(vacio.alDia)
        assertFalse(vacio.atrasada)
        // como la web (textosSinMedicion): la frase y, en su linea, la ultima lectura con su edad; sin hora de "medido"
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", vacio.sinMedicion)
        assertEquals("Última lectura: hoy 11:00 (hace 4 h) · 0,34 m³/s", vacio.ultimaLinea)
        assertNull(vacio.cuando)
        assertEquals(ModoMedidor.SIN_MEDICION, vacio.escala.modo)
        // su fila vieja de caudal_actual es su ultima lectura: no se pide nada al historial
        assertNull(e.pedirUltima)
        // con otra estacion del pais medida a las 14:00 (ANA no esta atrasada) la del Mashcon vale 30 h: de hoy, y con la
        // ingesta detenida la hora va marcada (zonaAhora.js riosDesactualizados)
        val otra = CaudalActual(
            estacion = "Chosica", rio = "Rimac", departamento = "Lima", fecha = "2026-12-18", hora = "14:00",
            valor = 30.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal",
        )
        val conPais = once.copy(caudales = bien(listOf(MASHCON_HOY.copy(hora = "11:00"), otra)), latidos = bien(listOf(latido("avisos"), detenida, latido("rios"))))
        val marcada = ArmadoInicio.armar(conPais, AHORA)
        val m = marcada.medidor!!
        assertTrue(m.alDia)
        assertTrue(m.atrasada)
        assertEquals("hoy 11:00", m.cuando)
        // con la ingesta al dia, ANA esta atrasada (mas de 3 h) sin culpa de SIFEC: la hora no se marca y el nivel no es normal
        val sinCulpa = ArmadoInicio.armar(once, AHORA)
        assertEquals(Nivel.SIN_DATO, sinCulpa.nivel)
        assertFalse(sinCulpa.medidor!!.atrasada)
        // la ingesta no anoto que ANA no respondiera: sin culpar a nadie
        assertEquals("no llegan datos nuevos de ANA desde las 11:00", sinCulpa.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        // con el relevo de ANA al dia, la ingesta detenida no toca a los rios
        val conRelevo = ArmadoInicio.armar(
            once.copy(latidos = bien(listOf(latido("avisos"), detenida, latido("rios"), latido("ana", ts = "2026-12-18T14:30:00-05:00")))),
            AHORA,
        )
        assertFalse(conRelevo.medidor!!.atrasada)
        // medido a las 14:00 no esta atrasado
        val alDia = ArmadoInicio.armar(datos(), AHORA)
        assertFalse(alDia.medidor!!.atrasada)
    }

    @Test
    fun en_un_corte_largo_de_ana_el_medidor_nombra_su_estacion_con_su_fecha() {
        // la lectura mas nueva del pais (y del Mashcon) es del 16 dic: el texto dice el corte una vez, con la fecha del pais
        val e = ArmadoInicio.armar(datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-16")))), AHORA)
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals("No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 16 dic.", e.frase)
        assertNull(e.notaAna)
        // en un corte largo lo dicen el medidor (con la fecha de su estacion) y el texto: sin la nota del rio
        assertNull(e.notaMedicion)
        assertEquals("sin caudales de ANA", e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora)
        // el medidor, con la fecha de su propia ultima lectura y cuanto marco (lib/lenguaje.js textosSinMedicion)
        val m = e.medidor!!
        assertFalse(m.alDia)
        assertEquals("Estación Mashcón (ANA): sin datos desde el 16 dic 14:00.", m.sinMedicion)
        assertEquals("Última lectura: 0,34 m³/s", m.ultimaLinea)
        // sin latidos ANA se juzga por la hora, como en la web y el servidor (lib/salud.js anaEnCorteLargo): el mismo corte
        val sinLatidos = ArmadoInicio.armar(datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-16"))), latidos = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals("Estación Mashcón (ANA): sin datos desde el 16 dic 14:00.", sinLatidos.medidor!!.sinMedicion)
        assertEquals("Última lectura: 0,34 m³/s", sinLatidos.medidor!!.ultimaLinea)
        // fuera de un corte (San Marcos midio hoy en Cajamarca), el texto de siempre: su ultima lectura con su edad
        val sinCorte = ArmadoInicio.armar(datos().copy(caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-16"), sanMarcos(CERCA)))), AHORA)
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", sinCorte.medidor!!.sinMedicion)
        assertEquals("Última lectura: 16 dic 14:00 (hace 2 días) · 0,34 m³/s", sinCorte.medidor!!.ultimaLinea)
    }

    // ---- android9: la copia guardada y el aviso ----

    @Test
    fun sin_conexion_el_aviso_dice_la_hora_de_la_copia_mas_vieja_del_resumen_y_las_alertas() {
        val despues = ms("2026-12-20T10:00:00-05:00")
        val d = datos().copy(
            titular = bien(null, ms("2026-12-18T14:10:00-05:00"), cache = true),
            alertas = bien(emptyList(), ms("2026-12-18T14:05:00-05:00"), cache = true),
            caudales = bien(listOf(MASHCON_HOY), ms("2026-12-18T14:00:00-05:00"), cache = true),
        )
        val e = ArmadoInicio.armar(d, despues, hayInternet = false)
        assertEquals("Sin conexión: datos guardados el 18 dic a las 14:05.", e.banner)
        assertTrue(e.deCache)
        assertEquals("Ríos: datos guardados el 18 dic a las 14:00.", e.notaRios)
        // con internet en el telefono pero sin un 5xx no se culpa a SIFEC (un tiempo agotado, un portal cautivo)
        val conRed = ArmadoInicio.armar(d, despues, hayInternet = true)
        assertEquals("No se pudo actualizar: datos guardados el 18 dic a las 14:05.", conRed.banner)
        assertFalse(conRed.servidorCaido)
        // si el sistema no dice nada de la red, no se culpa a la conexion
        assertEquals("No se pudo actualizar: datos guardados el 18 dic a las 14:05.", ArmadoInicio.armar(d, despues, hayInternet = null).banner)
        // un 5xx de otra consulta tambien es SIFEC
        assertEquals(
            "SIFEC no responde: datos guardados el 18 dic a las 14:05.",
            ArmadoInicio.armar(d.copy(lluvia = Consulta.Fallo(CAIDO)), despues, hayInternet = null).banner,
        )
    }

    @Test
    fun una_copia_guardada_por_un_5xx_dice_que_sifec_no_responde() {
        val despues = ms("2026-12-20T10:00:00-05:00")
        val guardadaEn = ms("2026-12-18T14:05:00-05:00")
        // el Repositorio devolvio la copia porque Supabase respondio 503 (Resultado.motivoCopia): el sistema no dijo nada de la red
        val porServidor = Consulta.Bien(Resultado(emptyList<AlertaActual>(), guardadaEn, true, ErrorConsulta.Motivo.SERVIDOR))
        val d = datos().copy(titular = bien(null, ms("2026-12-18T14:10:00-05:00"), cache = true), alertas = porServidor)
        assertEquals("SIFEC no responde: datos guardados el 18 dic a las 14:05.", ArmadoInicio.armar(d, despues, hayInternet = null).banner)
        // una copia por tiempo agotado: la conexion esta lenta (no se culpa a SIFEC), tambien con la red validada
        val porTiempo = Consulta.Bien(Resultado(emptyList<AlertaActual>(), guardadaEn, true, ErrorConsulta.Motivo.TIEMPO))
        for (red in listOf(null, true)) {
            val lenta = ArmadoInicio.armar(d.copy(alertas = porTiempo), despues, hayInternet = red)
            assertEquals("La conexión está lenta: datos guardados el 18 dic a las 14:05.", lenta.banner)
            assertTrue(lenta.conexionLenta)
            assertFalse(lenta.servidorCaido)
        }
        // un tiempo agotado como error de otra consulta, igual
        assertEquals(
            "La conexión está lenta: datos guardados el 18 dic a las 14:05.",
            ArmadoInicio.armar(
                d.copy(alertas = bien(emptyList(), guardadaEn, cache = true), lluvia = Consulta.Fallo(ErrorConsulta("se agotó el tiempo de espera", motivo = ErrorConsulta.Motivo.TIEMPO))),
                despues, hayInternet = true,
            ).banner,
        )
        // sin internet comprobado y sin 5xx, es la conexion
        assertEquals("Sin conexión: datos guardados el 18 dic a las 14:05.", ArmadoInicio.armar(d.copy(alertas = porTiempo), despues, hayInternet = false).banner)
    }

    @Test
    fun la_copia_de_otras_secciones_no_pone_el_aviso_principal() {
        val d = datos().copy(caudales = bien(listOf(MASHCON_HOY), ms("2026-12-18T13:00:00-05:00"), cache = true))
        val e = ArmadoInicio.armar(d, AHORA, hayInternet = false)
        assertNull(e.banner)
        assertFalse(e.deCache)
        assertEquals("Ríos: datos guardados hoy a las 13:00.", e.notaRios)
    }

    @Test
    fun la_copia_del_arranque_dice_actualizando_y_no_pone_notas() {
        // guardada hace 30 min: se pinta tal cual, con "Actualizando…"
        val reciente = datos().copy(
            titular = bien(null, ms("2026-12-18T14:30:00-05:00"), cache = true),
            alertas = bien(emptyList(), ms("2026-12-18T14:30:00-05:00"), cache = true),
            caudales = bien(listOf(MASHCON_HOY), ms("2026-12-18T14:30:00-05:00"), cache = true),
        )
        val e = ArmadoInicio.armar(reciente, AHORA, copia = true)
        assertEquals("Datos guardados hoy a las 14:30. Actualizando…", e.banner)
        assertTrue(e.copiaGuardada)
        assertFalse(e.copiaVieja)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertNull(e.notaRios)
    }

    @Test
    fun una_copia_de_mas_de_90_minutos_no_dice_normal_y_el_aviso_va_fuerte() {
        val d = datos().copy(
            titular = bien(null, ms("2026-12-16T14:05:00-05:00"), cache = true),
            alertas = bien(emptyList(), ms("2026-12-16T14:05:00-05:00"), cache = true),
            caudales = bien(listOf(MASHCON_HOY), ms("2026-12-16T14:00:00-05:00"), cache = true),
        )
        val e = ArmadoInicio.armar(d, AHORA, copia = true)
        assertTrue(e.copiaVieja)
        assertEquals("Datos guardados el 16 dic a las 14:05, que pueden no estar al día. Actualizando…", e.banner)
        // la calma de hace dos dias no se pinta como de ahora
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals("Estos datos de Cajamarca se guardaron el 16 dic a las 14:05: no dicen cómo está ahora.", e.frase)
        assertNull(e.fraseDetalle)
        // un nivel mas alto se mantiene (es prudente, no calma), con la hora de la copia en el aviso
        val hidro = d.copy(senalesVigilados = bien(listOf(RioSenal("mashcon", avisos_hidro = listOf(NARANJA_HIDRO))), ms("2026-12-16T14:05:00-05:00"), cache = true))
        assertEquals(Nivel.ALERTA, ArmadoInicio.armar(hidro, AHORA, copia = true).nivel)
        // una alerta guardada cuyo fin ya paso no se pinta
        val vencida = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-400", zona = "Cajamarca", nivel = "alerta", hasta = "2026-12-17T08:00:00-05:00")
        val conVencida = ArmadoInicio.armar(d.copy(alertas = bien(listOf(vencida), ms("2026-12-16T14:05:00-05:00"), cache = true)), AHORA, copia = true)
        assertTrue(conVencida.alertasZona.isEmpty())
        assertEquals(Nivel.SIN_DATO, conVencida.nivel)
    }

    @Test
    fun sin_resumen_ni_alertas_el_error_dice_si_fue_la_red_o_sifec() {
        val sinRed = ArmadoInicio.armar(DatosInicio("Cajamarca", CENTRO, titular = Consulta.Fallo(SIN_RED), alertas = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals("No se pudieron leer las alertas ni el resumen de Cajamarca. Revisa tu conexión e inténtalo de nuevo.", sinRed.error)
        assertFalse(sinRed.tieneDatos)
        assertEquals(Nivel.SIN_DATO, sinRed.nivel)
        assertNull(sinRed.banner)
        val caido = ArmadoInicio.armar(DatosInicio("Cajamarca", CENTRO, titular = Consulta.Fallo(CAIDO), alertas = Consulta.Fallo(CAIDO)), AHORA)
        assertEquals("SIFEC no responde: no se pudieron leer las alertas ni el resumen de Cajamarca. Inténtalo de nuevo en un momento.", caido.error)
    }

    @Test
    fun cuando_se_guardo_en_palabras() {
        assertEquals("hoy a las 14:05", ArmadoInicio.cuandoGuardado(ms("2026-12-18T14:05:00-05:00"), AHORA))
        assertEquals("ayer a las 09:30", ArmadoInicio.cuandoGuardado(ms("2026-12-17T09:30:00-05:00"), AHORA))
        assertEquals("hoy a la 01:15", ArmadoInicio.cuandoGuardado(ms("2026-12-18T01:15:00-05:00"), AHORA))
        assertEquals("el 16 dic a las 14:05", ArmadoInicio.cuandoGuardado(ms("2026-12-16T14:05:00-05:00"), AHORA))
    }

    // ---- android11: el pronostico con su emision, su atraso y los dias que faltan ----

    @Test
    fun el_pronostico_dice_cuando_se_emitio_si_esta_atrasado_y_que_dia_falta() {
        fun fila(fecha: String) = PronosticoVigente(codigo = "06-0011", nombre = "Cajamarca", lat = -7.16, lon = -78.51, fecha = fecha, emision = "2026-12-14", tipo = "lluvia", tmax = 21, tmin = 7)
        val e = ArmadoInicio.armar(datos().copy(pronostico = bien(listOf(fila("2026-12-17"), fila("2026-12-18"), fila("2026-12-19")))), AHORA)
        assertEquals(listOf("2026-12-18", "2026-12-19"), e.pronostico.map { it.fecha })   // el de ayer no se muestra
        assertEquals("Cajamarca", e.localidad)
        assertEquals("Emitido el 14 dic 2026", e.pronosticoEmitido)
        assertEquals("SENAMHI no publica un pronóstico más nuevo desde el 14 dic (no lo actualiza los fines de semana ni feriados).", e.pronosticoAtraso)
        assertEquals("SENAMHI no publicó pronóstico para el domingo 20.", e.pronosticoFalta)
        assertTrue(e.pronosticoLeido)
    }

    @Test
    fun si_fallo_el_lector_de_pronosticos_no_se_culpa_a_senamhi() {
        fun fila(fecha: String) = PronosticoVigente(codigo = "06-0011", nombre = "Cajamarca", lat = -7.16, lon = -78.51, fecha = fecha, emision = "2026-12-14", tipo = "lluvia", tmax = 21, tmin = 7)
        val base = datos().copy(pronostico = bien(listOf(fila("2026-12-18"), fila("2026-12-19"))))
        // la pagina de SENAMHI no se pudo leer desde las 08:00 (backend6): lo dice SIFEC, sin "no lo actualiza los fines de semana"
        val caido = base.copy(latidos = bien(LATIDOS_OK + latido("pronostico", resumen = """{"fallas":["pagina"],"fallando_desde":"2026-12-18T08:00:00-05:00"}""")))
        assertEquals("SIFEC no pudo leer el pronóstico de SENAMHI desde las 08:00.", ArmadoInicio.armar(caido, AHORA).pronosticoAtraso)
        // ni se dice que SENAMHI no publico el del domingo: no se sabe
        assertEquals("SIFEC todavía no tiene pronóstico para el domingo 20.", ArmadoInicio.armar(caido, AHORA).pronosticoFalta)
        // y cuando se acaban los dias guardados, tampoco que no tiene
        val vacio = ArmadoInicio.armar(caido.copy(pronostico = bien(emptyList())), AHORA)
        assertEquals("El pronóstico de SENAMHI para tu zona no está disponible ahora.", ArmadoInicio.sinPronostico(vacio.pronosticoAtraso))
        assertEquals("SIFEC no pudo leer el pronóstico de SENAMHI desde las 08:00.", vacio.pronosticoAtraso)
        // una falla menor: no se explica el atraso con los fines de semana, pero tampoco se culpa al lector
        val menor = base.copy(latidos = bien(LATIDOS_OK + latido("pronostico", resumen = """{"fallas":["emision"]}""")))
        assertEquals("No hay un pronóstico de SENAMHI más nuevo desde el 14 dic.", ArmadoInicio.armar(menor, AHORA).pronosticoAtraso)
        assertEquals("SIFEC todavía no tiene pronóstico para el domingo 20.", ArmadoInicio.armar(menor, AHORA).pronosticoFalta)
        // el lector bien: el atraso es de SENAMHI
        val ok = base.copy(latidos = bien(LATIDOS_OK + latido("pronostico")))
        assertEquals(
            "SENAMHI no publica un pronóstico más nuevo desde el 14 dic (no lo actualiza los fines de semana ni feriados).",
            ArmadoInicio.armar(ok, AHORA).pronosticoAtraso,
        )
        assertEquals("SENAMHI no publicó pronóstico para el domingo 20.", ArmadoInicio.armar(ok, AHORA).pronosticoFalta)
        val sinFilas = ArmadoInicio.armar(ok.copy(pronostico = bien(emptyList())), AHORA)
        assertEquals("SENAMHI no tiene pronóstico para una localidad cercana.", ArmadoInicio.sinPronostico(sinFilas.pronosticoAtraso))
        // el nivel de la zona no depende del pronostico
        assertEquals(Nivel.NORMAL, ArmadoInicio.armar(caido, AHORA).nivel)
    }

    @Test
    fun los_dias_que_faltan_y_el_pronostico_que_no_se_pudo_leer() {
        val hoy = LocalDate.of(2026, 12, 18)
        val soloHoy = listOf(PronosticoVigente(codigo = "06-0011", fecha = "2026-12-18"))
        assertEquals("SENAMHI no publicó pronóstico para mañana ni el domingo 20.", ArmadoInicio.diasQueFaltan(soloHoy, hoy, lectorBien = true))
        val tres = listOf("2026-12-18", "2026-12-19", "2026-12-20").map { PronosticoVigente(codigo = "06-0011", fecha = it) }
        assertNull(ArmadoInicio.diasQueFaltan(tres, hoy, lectorBien = false))

        val e = ArmadoInicio.armar(datos().copy(pronostico = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals("No se pudo leer el pronóstico de SENAMHI. Revisa tu conexión e inténtalo de nuevo.", e.errorPronostico)
        assertFalse(e.pronosticoLeido)
        assertTrue(e.pronostico.isEmpty())
    }

    // ---- android21: sin GPS, por que y que zona se ve ----

    @Test
    fun cada_estado_del_gps_tiene_su_aviso() {
        assertEquals(
            "SIFEC no tiene permiso para usar tu ubicación: se muestra Cajamarca, donde te ubicó el GPS la última vez.",
            ArmadoInicio.avisoGps(EstadoGps.SIN_PERMISO, "Cajamarca", deUltimaVez = true),
        )
        assertEquals(
            "La ubicación del teléfono está apagada: se muestra Lima, tu departamento guardado. Actívala para ver la zona donde estás.",
            ArmadoInicio.avisoGps(EstadoGps.UBICACION_APAGADA, "Lima", deUltimaVez = false),
        )
        assertEquals(
            "No se pudo leer tu ubicación a tiempo: se muestra Cajamarca, donde te ubicó el GPS la última vez.",
            ArmadoInicio.avisoGps(EstadoGps.SIN_SENAL, "Cajamarca", deUltimaVez = true),
        )
        assertEquals(
            "Tu ubicación queda fuera del Perú: se muestra Lima, tu departamento guardado.",
            ArmadoInicio.avisoGps(EstadoGps.FUERA_DEL_PERU, "Lima", deUltimaVez = false),
        )
        assertNull(ArmadoInicio.avisoGps(EstadoGps.UBICADO, "Lima", deUltimaVez = false))
        assertNull(ArmadoInicio.avisoGps(EstadoGps.SIN_USAR, "Lima", deUltimaVez = false))

        val apagada = ArmadoInicio.armar(datos().copy(gps = EstadoGps.UBICACION_APAGADA), AHORA)
        assertTrue(apagada.ubicacionApagada)
        assertEquals(EstadoGps.UBICACION_APAGADA, apagada.gps)
        assertNotNull(apagada.avisoGps)
    }

    // ---- el medidor de otro rio que el del chip de distancia (zonaAhora.js lineaOtroRio) ----

    /** Un trazo de prueba (rio_cauce_mapa.cauce_lejos) con sus puntos [lon, lat]. */
    private fun trazo(rioAna: String, coordenadas: String): TrazoRio =
        TrazoRio.de(rioAna, JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[$coordenadas]}"""), emptyList())!!

    /** El Crisnejas pasa por San Marcos (a unos 24 km del centro de Cajamarca) y sigue al este. */
    private val TRAZO_CRISNEJAS = trazo("crisnejas", "[[-78.30,-7.20],[-78.00,-7.40],[-77.80,-7.60]]")

    @Test
    fun el_medidor_de_otro_rio_dice_cual_es_y_por_que() {
        val cauce = JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.50,-7.20],[-78.50,-7.10]]}""")
        val v = VIGILADO.copy(cauce = cauce)
        // el Crisnejas en alerta en San Marcos (a unos 24 km) manda en el medidor; el chip habla del Mashcon (a 1,4 km)
        val enAlerta = datos().copy(
            caudales = bien(listOf(MASHCON_HOY, sanMarcos(CERCA, 120.0, "alerta"))), vigilados = bien(listOf(v)), zonasVigilado = bien(emptyList()),
            rios = bien(listOf(CRISNEJAS)), senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta"))))),
            trazos = bien(mapOf("crisnejas" to TRAZO_CRISNEJAS)),
        )
        val e = ArmadoInicio.armar(enAlerta, AHORA)
        assertEquals("San Marcos", e.medidor?.estacion)
        val aSanMarcos = DistanciasRio.textoMetros(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, CERCA.lat, CERCA.lon) * 1000)
        assertEquals("El río cercano con el nivel más alto: el Crisnejas, estación San Marcos de ANA, a $aSanMarcos.", e.medidor?.otroRio)
        // la linea de otro rio no se lleva la hora de la medicion (la web: MedidorCaudal.jsx "Medido: hoy 14:00 (ANA)")
        assertEquals(listOf(e.medidor?.otroRio, "Medido: hoy 14:00 (ANA)"), lineasFuente(e.medidor!!, Tiempo.hoyPeru(AHORA)))
        // el medidor del rio del chip (el Mashcon): la linea de siempre
        val tranquilo = ArmadoInicio.armar(datos().copy(vigilados = bien(listOf(v)), zonasVigilado = bien(emptyList())), AHORA)
        assertEquals("Mashcón", tranquilo.medidor?.estacion)
        assertNull(tranquilo.medidor?.otroRio)
        // el vigilado sin trazo: el chip es del Crisnejas, el mismo rio del medidor: sin linea
        assertNull(ArmadoInicio.armar(enAlerta.copy(vigilados = bien(listOf(VIGILADO))), AHORA).medidor?.otroRio)
        // el Mashcon sin lectura de ANA (sin datos cuenta como normal) y el Crisnejas en normal: empatan y gana el vigilado
        // (zonaAhora.js calcularZona, paso 2): su medidor va vacio y pide su ultima lectura al historial
        val sinMashcon = enAlerta.copy(caudales = bien(listOf(sanMarcos(CERCA)))).copy(
            senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos())))),
        )
        val vacio = ArmadoInicio.armar(sinMashcon, AHORA)
        assertEquals("Mashcón", vacio.medidor?.estacion)
        assertFalse(vacio.medidor!!.alDia)
        assertNull(vacio.medidor?.otroRio)
        assertEquals(PedidoUltima("Mashcón", "Mashcon"), vacio.pedirUltima)
        // el Mashcon sin datos (su ultima lectura es del 16 dic) y el Crisnejas en normal: los dos cuentan como normal y
        // queda el vigilado, el rio del chip: sin linea
        val viejo = enAlerta.copy(
            caudales = bien(listOf(MASHCON_HOY.copy(fecha = "2026-12-16"), sanMarcos(CERCA))),
            senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos())))),
        )
        val conViejo = ArmadoInicio.armar(viejo, AHORA)
        assertEquals("Mashcón", conViejo.medidor?.estacion)
        assertNull(conViejo.medidor?.otroRio)
    }

    @Test
    fun el_rio_de_nivel_mas_alto_da_el_medidor_aunque_no_tenga_estacion_de_ana() {
        // el Mashcon (a 1,4 km) sin fila en caudal_actual; el Crisnejas en alerta en San Marcos (a 24 km), el Chonta en
        // normal a unos 10 km y el Namora, sin estacion de ANA, con un aviso hidrologico rojo de crecida de su estacion de
        // SENAMHI Namora Bocatoma (a unos 25 km: de tu tramo). El de nivel mas alto es el Namora: el medidor es el suyo,
        // vacio, sin estacion que nombrar (zonaAhora.js calcularZona; antes pasaba al Crisnejas y callaba la linea)
        val cauce = JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.50,-7.20],[-78.50,-7.10]]}""")
        val v = VIGILADO.copy(cauce = cauce)
        val chonta = RioCauceResumen(rio_ana = "chonta", nombre = "Río Chonta", departamento = "Cajamarca", rio = "Chonta", estaciones = listOf("Baños"))
        val namora = RioCauceResumen(rio_ana = "namora", nombre = "Río Namora", departamento = "Cajamarca", rio = "Namora")
        val banos = CaudalActual(
            estacion = "Baños", rio = "Chonta", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
            valor = 5.0, unidad = "m3/s", umbral_alerta = 50.0, umbral_emergencia = 80.0, estado = "normal", lat = -7.15, lon = -78.42,
        )
        val lecturaBanos = LecturaRio(
            estacion = "Baños", departamento = "Cajamarca", valor = 5.0, unidad = "m3/s", umbral_alerta = 50.0,
            umbral_emergencia = 80.0, estado = "normal", fecha = "2026-12-18", hora = "14:00",
        )
        val rojo = AvisoHidro(
            numero = 950, titulo = "AVISO HIDROLÓGICO N° 950 - RÍO NAMORA", nivel = 4, sentido = "crecida", inicio = "2026-12-18T05:00:00Z",
            url = "https://www.senamhi.gob.pe/aviso-950", ce = "220206",
        )
        val d = datos().copy(
            caudales = bien(listOf(sanMarcos(CERCA, 120.0, "alerta"), banos)), vigilados = bien(listOf(v)), zonasVigilado = bien(emptyList()),
            estaciones = bien(TablaEstaciones(listOf(EstacionSenamhi("220206", "NAMORA BOCATOMA", lat = -7.24262, lon = -78.29472)))),
            rios = bien(listOf(CRISNEJAS, chonta, namora)),
            senalesRios = bien(
                listOf(
                    RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta"))),
                    RioCauceSenal("chonta", listOf(lecturaBanos)),
                    RioCauceSenal("namora", avisos_hidro = listOf(rojo)),
                ),
            ),
            trazos = bien(
                mapOf(
                    "crisnejas" to TRAZO_CRISNEJAS,
                    "chonta" to trazo("chonta", "[[-78.42,-7.15],[-78.40,-7.20]]"),
                    "namora" to trazo("namora", "[[-78.29,-7.24],[-78.25,-7.30]]"),
                ),
            ),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        val m = e.medidor!!
        assertEquals("Río Namora", m.rio)
        assertNull(m.estacion)
        assertFalse(m.alDia)
        assertEquals("ANA no tiene una medición reciente de esta estación.", m.sinMedicion)
        assertNull(m.ultimaLinea)
        assertEquals("El río cercano con el nivel más alto: el Namora.", m.otroRio)
        // su ultima lectura se pide al historial por su rio (no tiene estaciones en su lista)
        assertEquals(PedidoUltima(null, "Namora"), e.pedirUltima)
        // la linea "Cuenca:" dice por que es el de nivel mas alto: su aviso rojo de crecida, sin lectura que diga si es caudal
        // o nivel, con su enlace (zonaRio.js notaCuenca con conHidro; MedidorCaudal.jsx "Ver el aviso de SENAMHI")
        assertEquals("Cuenca: aviso hidrológico rojo de SENAMHI para el río; el río puede subir.", m.cuenca)
        assertEquals("https://www.senamhi.gob.pe/aviso-950", m.urlCuenca)
        // sin el aviso del Namora (sin estacion ni lecturas: no puede dar el medidor), el Crisnejas es el de nivel mas alto
        val sinAviso = d.copy(senalesRios = bien(listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos(120.0, "alerta"))), RioCauceSenal("chonta", listOf(lecturaBanos)), RioCauceSenal("namora"))))
        val conCrisnejas = ArmadoInicio.armar(sinAviso, AHORA).medidor!!
        assertEquals("San Marcos", conCrisnejas.estacion)
        assertTrue(conCrisnejas.otroRio.orEmpty().startsWith("El río cercano con el nivel más alto: el Crisnejas, estación San Marcos de ANA, a "))
    }

    @Test
    fun con_caudal_actual_caido_no_hay_medidor_solo_la_nota_del_fallo() {
        // caudal_actual agoto su tiempo sin copia y lo demas llego: hay rio principal (el Mashcon), pero lo que no se pudo
        // consultar no es "sin medición": no hay medidor y se dice que fallo (PanelZona.jsx ocultarMedidor). Su ultima
        // lectura se pide igual al historial (zonaAhora.js calcularZona, paso 10: el medidor de la zona se arma igual)
        val d = datos().copy(caudales = Consulta.Fallo(SIN_RED), zonasVigilado = bien(emptyList()))
        val e = ArmadoInicio.armar(d, AHORA)
        assertNull(e.medidor)
        assertEquals(PedidoUltima("Mashcón", "Mashcon"), e.pedirUltima)
        // la frase ya dice que no se pudieron leer los rios de ANA: sin la nota de la medicion (zonaAhora.js titularDiceRio)
        assertTrue(e.frase.orEmpty().contains("no se pudieron leer los ríos de ANA"))
        assertTrue(e.notasDistancias.isEmpty())
        // tampoco la linea de los rios: seria la misma falla dos veces
        assertNull(e.avisoRios)
        // con una alerta oficial en la frase, solo la nota de la web: la medicion no se pudo consultar
        val aviso = AlertaActual(tipo = "aviso", referencia = "530", zona = "Cajamarca", nivel = "aviso", ts = "2026-12-18T14:00:00-05:00", hasta = "2026-12-19T14:00:00-05:00")
        val conAviso = ArmadoInicio.armar(d.copy(alertas = bien(listOf(aviso))), AHORA)
        assertNull(conAviso.medidor)
        assertEquals(listOf("No se pudo consultar la medición de ANA. Revisa tu conexión."), conAviso.notasDistancias)
        assertNull(conAviso.avisoRios)
        // si ademas fallo otra consulta de los rios, esa si se dice
        val masFallas = ArmadoInicio.armar(d.copy(alertas = bien(listOf(aviso)), senalesRios = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals("No se pudieron leer todos los ríos de Cajamarca. Revisa tu conexión e inténtalo de nuevo.", masFallas.avisoRios)
        // con caudal_actual leido, el medidor y nada de eso
        val leido = ArmadoInicio.armar(datos().copy(alertas = bien(listOf(aviso)), zonasVigilado = bien(emptyList())), AHORA)
        assertEquals("Mashcón", leido.medidor?.estacion)
        assertTrue(leido.notasDistancias.isEmpty())
        // leido (con otra estacion del departamento al dia: no es un corte de ANA), pero sin la fila de su estacion: el
        // medidor vacio con "sin medición reciente" (eso si se sabe)
        val sinFila = ArmadoInicio.armar(datos().copy(caudales = bien(listOf(sanMarcos(CERCA))), zonasVigilado = bien(emptyList())), AHORA)
        assertEquals("Estación Mashcón (ANA): sin medición reciente.", sinFila.medidor?.sinMedicion)
        assertFalse(sinFila.medidorCargando)
        // la frase dice que no se pudieron leer los rios porque falta la fecha del historial del pais: el medidor se dibuja
        // igual; si lo que fallo es la consulta de los trazos de los rios, no (la web: titularDiceRios con "cauces")
        val sinFecha = datos().copy(caudales = bien(emptyList()), zonasVigilado = bien(emptyList()))
        assertTrue(ArmadoInicio.armar(sinFecha, AHORA).frase.orEmpty().lowercase().contains("no se pudieron leer los ríos de ana"))
        assertNotNull(ArmadoInicio.armar(sinFecha, AHORA).medidor)
        assertNull(ArmadoInicio.armar(sinFecha.copy(trazos = Consulta.Fallo(SIN_RED)), AHORA).medidor)
    }

    @Test
    fun en_la_copia_del_arranque_sin_caudal_actual_el_medidor_espera_con_su_esqueleto() {
        // la copia guardada no tiene caudal_actual (CopiaInicio lo deja sin pedir) y la consulta va en camino: el rio del
        // medidor (el Mashcon) ya se sabe, asi que va su esqueleto y nunca "sin medición reciente" (PanelZona.jsx EsqMedidor)
        val d = datos().copy(caudales = Consulta.NoPedida, zonasVigilado = bien(emptyList()))
        val copia = ArmadoInicio.armar(d, AHORA, copia = true)
        assertNull(copia.medidor)
        assertTrue(copia.medidorCargando)
        assertTrue(copia.notasDistancias.isEmpty())
        // sin rio para el medidor, nada: ni medidor ni esqueleto
        val sinRio = ArmadoInicio.armar(d.copy(vigilados = bien(emptyList())), AHORA, copia = true)
        assertNull(sinRio.medidor)
        assertFalse(sinRio.medidorCargando)
        // con caudal_actual en la copia, el medidor con su lectura y sin esqueleto
        val conCaudales = ArmadoInicio.armar(datos().copy(zonasVigilado = bien(emptyList())), AHORA, copia = true)
        assertEquals("Mashcón", conCaudales.medidor?.estacion)
        assertFalse(conCaudales.medidorCargando)
    }

    @Test
    fun el_chip_de_alertas_cuenta_cada_aviso_una_vez_como_la_frase_y_la_pestana_alertas() {
        // Huancavelica el 23 dic: el aviso N.º 529 cubre el departamento en naranja y en amarillo (dos filas con la misma
        // referencia) y otro aviso de 24 h en amarillo: 3 filas, 2 avisos (zonaAhora.js contar; Alertas > Mi zona dice 2)
        fun aviso(ref: String, nivel: String) = AlertaActual(
            tipo = "aviso", referencia = ref, zona = "Huancavelica", nivel = nivel, ts = "2026-12-23T06:00:00-05:00", hasta = "2026-12-24T06:00:00-05:00",
        )
        val filas = listOf(aviso("529", "alerta"), aviso("529 ", "aviso"), aviso("531", "aviso"))
        assertEquals("2 alertas oficiales", ArmadoInicio.chipAlertas(filas, null, huaicos = false))
        assertEquals("1 alerta oficial", ArmadoInicio.chipAlertas(filas.take(2), null, huaicos = false))
        // una estacion con dos filas cuenta una; la lluvia medida no cuenta
        val sauzal = AlertaActual(tipo = "caudal", referencia = "Sauzal (Chicama)", zona = "Huancavelica", nivel = "alerta", ts = "2026-12-23T06:00:00-05:00")
        val lluvia = AlertaActual(tipo = "lluvia", referencia = "Lircay", zona = "Huancavelica", nivel = "aviso", ts = "2026-12-23T06:00:00-05:00")
        assertEquals("3 alertas oficiales", ArmadoInicio.chipAlertas(filas + sauzal + sauzal.copy(nivel = "emergencia") + lluvia, null, huaicos = false))
        assertEquals("Sin alertas oficiales vigentes", ArmadoInicio.chipAlertas(listOf(lluvia), null, huaicos = false))
    }

    /** Sauzal, la unica estacion de ANA del Chicama: a unos 65 km del centro de Cajamarca, en La Libertad, en alerta hoy. */
    private val SAUZAL = CaudalActual(
        estacion = "Sauzal", rio = "Chicama", departamento = "La Libertad", fecha = "2026-12-18", hora = "14:00",
        valor = 120.0, unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "alerta", lat = -7.60, lon = -78.90,
    )
    private val CHICAMA = RioCauceResumen(rio_ana = "chicama", nombre = "Río Chicama", departamento = "La Libertad", rio = "Chicama", estaciones = listOf("Sauzal"))

    @Test
    fun la_alerta_lejana_del_rio_del_medidor_tambien_sube_la_zona() {
        // Cajamarca con el Mashcon medido hoy en normal y sin alertas. El Chicama pasa a unos 10 km y su unica estacion de
        // ANA, Sauzal, queda a unos 65 km en otro departamento, en alerta (ni alerta_actual de Cajamarca la trae). El medidor
        // es el del Chicama, en rojo (PrincipalZona.acotarLejana: "atentos"); la zona dice lo mismo que la web
        // (zonaAhora.js titularCorto, paso 5): "aviso", nunca "Normal" bajo un medidor en rojo
        val d = datos().copy(
            caudales = bien(listOf(MASHCON_HOY, SAUZAL)), zonasVigilado = bien(emptyList()),
            rios = bien(listOf(CHICAMA)), senalesRios = bien(emptyList()),
            trazos = bien(mapOf("chicama" to trazo("chicama", "[[-78.52,-7.25],[-78.70,-7.40],[-78.90,-7.60]]"))),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        val m = e.medidor!!
        assertEquals("Río Chicama", m.rio)
        assertEquals("Sauzal", m.estacion)
        assertTrue(m.alDia)
        assertEquals(EstadoCauce.ALERTA, m.texto?.estado)
        val aSauzal = Geo.distanciaTexto(Geo.distanciaKm(CENTRO.lat, CENTRO.lon, -7.60, -78.90))
        assertEquals(Nivel.AVISO, e.nivel)
        assertEquals("Río Chicama: está en alerta en Sauzal (a $aSauzal), según ANA.", e.frase)
        // el chip del mapa sale de la misma zona (Semaforo.zona): el mismo nivel
        // un rio del departamento con la misma estacion lejana: igual, con su fila de senales (entra en los aportes de la
        // zona) y sin ella (esa consulta no la trajo: se calcula como uno de afuera)
        val delDepto = ArmadoInicio.armar(
            d.copy(rios = bien(listOf(CHICAMA.copy(departamento = "Cajamarca"))), senalesRios = bien(listOf(RioCauceSenal("chicama")))), AHORA,
        )
        assertEquals("Río Chicama", delDepto.medidor?.rio)
        assertEquals(Nivel.AVISO, delDepto.nivel)
        assertEquals("Río Chicama: está en alerta en Sauzal (a $aSauzal), según ANA.", delDepto.frase)
        val sinSuFila = ArmadoInicio.armar(d.copy(rios = bien(listOf(CHICAMA.copy(departamento = "Cajamarca")))), AHORA)
        assertEquals("Río Chicama", sinSuFila.medidor?.rio)
        assertEquals(Nivel.AVISO, sinSuFila.nivel)
        assertEquals("Río Chicama: está en alerta en Sauzal (a $aSauzal), según ANA.", sinSuFila.frase)
        // en emergencia, lo dice; sigue siendo "aviso" (no es tu tramo)
        val emergencia = d.copy(caudales = bien(listOf(MASHCON_HOY, SAUZAL.copy(valor = 160.0, estado = "emergencia"))))
        val enEmergencia = ArmadoInicio.armar(emergencia, AHORA)
        assertEquals(Nivel.AVISO, enEmergencia.nivel)
        assertEquals("Río Chicama: está en emergencia en Sauzal (a $aSauzal), según ANA.", enEmergencia.frase)
        // con su trazo a mas de 30 km no es tu rio ni da el medidor: su estacion lejana no sube nada (alerta_actual la trae
        // en su departamento)
        val lejos = ArmadoInicio.armar(d.copy(trazos = bien(mapOf("chicama" to trazo("chicama", "[[-78.80,-7.50],[-78.90,-7.60]]")))), AHORA)
        assertEquals("Mashcón", lejos.medidor?.estacion)
        assertEquals(Nivel.NORMAL, lejos.nivel)
        // en normal, la estacion lejana no dice nada de tu tramo
        val normal = ArmadoInicio.armar(d.copy(caudales = bien(listOf(MASHCON_HOY, SAUZAL.copy(valor = 50.0, estado = "normal")))), AHORA)
        assertEquals(Nivel.NORMAL, normal.nivel)
    }

    @Test
    fun la_estacion_suelta_del_medidor_sube_la_zona_como_un_rio() {
        // sin rio a 30 km o menos, la estacion de ANA sin trazo a 15 km o menos da el medidor (zonaAhora.js calcularZona,
        // paso 3); en alerta y de otro departamento (alerta_actual de Cajamarca no la trae), sube la zona como un rio
        val llanguat = CaudalActual(
            estacion = "Llanguat", rio = "Cajamarquino", departamento = "La Libertad", fecha = "2026-12-18", hora = "14:00",
            valor = 30.0, unidad = "m3/s", umbral_alerta = 25.0, umbral_emergencia = 40.0, estado = "alerta", lat = -7.20, lon = -78.45,
        )
        val d = datos().copy(
            caudales = bien(listOf(MASHCON_HOY, llanguat)), vigilados = bien(emptyList()), senalesVigilados = bien(emptyList()),
            rios = bien(emptyList()), senalesRios = bien(emptyList()), trazos = bien(emptyMap()),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("Río Cajamarquino", e.medidor?.rio)
        assertEquals(Nivel.ALERTA, e.nivel)
        // la frase nombra al rio como sujeto, como el titular de la web (zonaAhora.js titularCorto con elRio)
        assertEquals("El río Cajamarquino pasó su nivel de alerta (ANA), en Llanguat, a ${km(Coord(-7.20, -78.45))}.", e.frase)
        // en normal no sube nada
        val normal = ArmadoInicio.armar(d.copy(caudales = bien(listOf(MASHCON_HOY, llanguat.copy(valor = 5.0, estado = "normal")))), AHORA)
        assertEquals("Río Cajamarquino", normal.medidor?.rio)
        assertEquals(Nivel.NORMAL, normal.nivel)
        // sin los trazos leidos no se sabe si es suelta: ni medidor ni aporte
        val sinTrazos = ArmadoInicio.armar(d.copy(trazos = Consulta.NoPedida), AHORA)
        assertNull(sinTrazos.medidor)
        assertEquals(Nivel.NORMAL, sinTrazos.nivel)
    }

    // ---- android7: distancias y lluvia cercana ----

    @Test
    fun las_distancias_dicen_desde_donde_se_miden() {
        val cauce = JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.50,-7.20],[-78.50,-7.10]]}""")
        val v = VIGILADO.copy(cauce = cauce)
        val metros = DistanciasRio.metrosAlCauce(CENTRO.lat, CENTRO.lon, GeoJson.parsear(cauce))!!
        val porGps = ArmadoInicio.armar(datos().copy(vigilados = bien(listOf(v)), zonasVigilado = bien(emptyList()), gps = EstadoGps.UBICADO, porGps = true), AHORA)
        assertEquals(
            listOf("A ${DistanciasRio.textoMetros(metros)} del río Mashcón", "Este río aún no tiene mapa de la zona que podría inundarse"),
            porGps.distancias.map { it.texto },
        )
        assertEquals("Distancias desde tu ubicación (GPS).", porGps.origenDistancias)
        // la copia del arranque no guarda la posicion: mide desde la capital y lo dice
        val copia = ArmadoInicio.armar(datos().copy(vigilados = bien(listOf(v)), porGps = true), AHORA, copia = true)
        assertEquals("Distancias desde el centro de Cajamarca.", copia.origenDistancias)
        assertEquals(1, copia.distancias.size)   // sin el mapa de zonas leido no se dice nada de la zona
    }

    @Test
    fun la_lluvia_de_la_estacion_mas_cercana_en_palabras() {
        val estacion = LluviaSenamhiActual(
            clave = "x1", nombre = "AUGUSTO WEBERBAUER", departamento = "Cajamarca", pp_1h = 2.1, umbral_1h = 10.0,
            pp_6h = 5.0, umbral_6h = 20.0, medido_en = "2026-12-18T19:00:00Z", lat = -7.17, lon = -78.49,
        )
        val l = ArmadoInicio.armar(datos().copy(lluvia = bien(listOf(estacion))), AHORA).lluvia!!
        assertEquals(
            "Estación Augusto Weberbauer (SENAMHI), a ${km(Coord(-7.17, -78.49))}: 2,1 mm en la última hora (lluvia moderada); 5 mm en 6 horas.",
            l.texto,
        )
        assertNull(l.referencia)
        assertEquals("Medido hoy 14:00.", l.cuando)
        // a mas de 30 km no se muestra
        assertNull(ArmadoInicio.lluviaCerca(listOf(estacion.copy(lat = -8.0, lon = -77.5)), CENTRO, AHORA))
    }
}
