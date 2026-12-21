package pe.simpac.app.ui.inicio

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.ZonaAhora
import pe.simpac.app.ui.mapa.TextosMapa

/**
 * El chip "tu zona" del mapa y el disco de Inicio dicen el mismo nivel: los dos salen de Semaforo.zona. Inicio pide los
 * rios con trazo del departamento y sus senales; el mapa, los del pais (como MapaViewModel.armar). Cada caso es uno de
 * los de la auditoria de diciembre de 2026.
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

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""") =
        Latido(servicio, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement(resumen))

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
    private fun inicio(p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): EstadoInicio {
        val rios = p.rios?.let { Rios.delDepartamento(it, depto) }
        val ids = rios?.map { it.rio_ana }.orEmpty()
        val d = DatosInicio(
            departamento = depto, centro = centro, titular = Consulta.Bien(Resultado(null, AHORA, false)),
            alertas = consulta(p.alertas), caudales = consulta(p.caudales), vigilados = consulta(p.vigilados),
            senalesVigilados = consulta(p.senalesVigilados), rios = consulta(rios), senalesRios = consulta(p.senalesRios?.filter { it.rio_ana in ids }),
            lluvia = consulta(p.lluvia), latidos = consulta(p.latidos),
        )
        return ArmadoInicio.armar(d, AHORA)
    }

    /** El chip del mapa: las listas del pais enteras, como MapaViewModel.armar. */
    private fun mapa(p: Pais, depto: String = "Cajamarca", centro: Coord = CENTRO): ZonaAhora = Semaforo.zona(
        EntradaZona(
            departamento = depto, centro = centro, alertas = p.alertas, caudales = p.caudales, vigilados = p.vigilados,
            senalesVigilados = p.senalesVigilados, rios = p.rios, senalesRios = p.senalesRios, lluvia = p.lluvia,
            latidos = p.latidos, latidosEnMs = AHORA, ahoraMs = AHORA,
        ),
    )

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
        assertEquals("Sin datos de Cajamarca: ANA no envía mediciones", chip(z))
    }

    @Test
    fun caso2_el_mashcon_medido_hace_31_horas() {
        val viejos = listOf(MASHCON_HOY.copy(fecha = "2026-12-17", hora = "08:00"), sanMarcos(CERCA).copy(fecha = "2026-12-17", hora = "08:00"))
        val senal = listOf(RioCauceSenal("crisnejas", listOf(lecturaSanMarcos().copy(fecha = "2026-12-17", hora = "08:00"))), RioCauceSenal("rimac"))
        val z = mismoNivel(Nivel.SIN_DATO, BASE.copy(caudales = viejos, senalesRios = senal))
        assertEquals("Sin datos de Cajamarca: ANA no envía mediciones desde ayer a las 08:00", chip(z))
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
}
