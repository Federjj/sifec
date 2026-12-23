package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.FaltaAna
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.MedicionAna
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Tiempo

/**
 * Inicio no dice "sin señales hoy" de un rio que ANA no mide (del 2 al 17 de diciembre ANA no respondio y
 * caudal_actual quedo vacia): sin una medicion de las ultimas 30 h no hay "tranquilo". Son las 15:00 del 18-12-2026.
 */
class RiosMedicionTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!

    private fun l(estacion: String, valor: Double?, estado: String?, fecha: String? = "2026-12-18", hora: String? = "14:00", ua: Double? = 8130.38, ue: Double? = 9883.48) =
        LecturaRio(estacion = estacion, valor = valor, unidad = "m3/s", umbral_alerta = ua, umbral_emergencia = ue, estado = estado, fecha = fecha, hora = hora)

    @Test
    fun una_medicion_de_hace_mas_de_30_h_no_es_tranquilo() {
        val r = Rios.resumir(RioCauceSenal("huallaga", listOf(l("Picota", 938.54, "normal", fecha = "2026-12-01", hora = "18:00"))), "Río Huallaga", AHORA)
        assertEquals(Nivel.SIN_DATO, r.nivel)
        assertEquals(MedicionAna.VIEJA, r.medicionAna)
        assertTrue(r.sinMedicion)
        assertEquals("ANA no envía mediciones (última: 1 dic, 18:00)", r.texto)
        assertEquals("Estación Picota (ANA): sin medición desde el 1 dic, 18:00", r.medicion)
        assertEquals(Tiempo.fechaHoraMs("2026-12-01", "18:00"), r.lecturaMs)
        assertEquals("1 dic, 18:00", Rios.cuandoMedido(r, AHORA))
        assertNull(Rios.destacado(listOf(r)))
        // la linea suelta bajo los chips nombra el rio: "de este río" no decia cual
        assertEquals("ANA no envía mediciones del río Huallaga (última: 1 dic, 18:00)", Rios.lineaSinDestacado(listOf(r)))
        // la misma lectura de hace una hora si es tranquilo
        val hoy = Rios.resumir(RioCauceSenal("huallaga", listOf(l("Picota", 938.54, "normal"))), "Río Huallaga", AHORA)
        assertEquals(Nivel.NORMAL, hoy.nivel)
        assertFalse(hoy.sinMedicion)
        assertEquals("hoy 14:00", Rios.cuandoMedido(hoy, AHORA))
    }

    @Test
    fun una_alerta_vieja_se_sigue_diciendo_con_su_hora() {
        val r = Rios.resumir(RioCauceSenal("huallaga", listOf(l("Picota", 8500.0, "alerta", fecha = "2026-12-16"))), "Río Huallaga", AHORA)
        assertEquals(Nivel.ALERTA, r.nivel)
        assertTrue(r.sinMedicion)
        assertEquals("alerta en Picota en su última medición (16 dic, 14:00)", r.texto)
        assertEquals("Estación Picota (ANA): en alerta, última medición (16 dic, 14:00)", r.medicion)
    }

    @Test
    fun sin_lecturas_o_sin_estaciones_se_dice_que_ana_no_mide() {
        val sinLecturas = Rios.resumir(RioCauceSenal("x"), "Río X", AHORA)
        assertEquals(MedicionAna.SIN_LECTURAS, sinLecturas.medicionAna)
        assertEquals("ANA no envía mediciones de este río", sinLecturas.texto)
        val sinEstacion = Rios.resumir(RioCauceSenal("y"), "Río Y", AHORA, sinEstacion = true)
        assertEquals(MedicionAna.SIN_ESTACION, sinEstacion.medicionAna)
        assertEquals("ANA no tiene estaciones en este río", sinEstacion.texto)
        assertEquals("ANA no tiene estaciones en el río Y", Rios.lineaSinDestacado(listOf(sinEstacion)))
        // varios: tambien por su nombre, no "de sus ríos" (la lista no trae todas las estaciones de ANA del departamento, y
        // la frase de la zona ya habla del departamento)
        assertEquals("ANA no envía mediciones de los ríos X y Y", Rios.lineaSinDestacado(listOf(sinLecturas, sinEstacion)))
        val otroSinEstacion = Rios.resumir(RioCauceSenal("w"), "Quebrada W", AHORA, sinEstacion = true)
        assertEquals("ANA no tiene estaciones en el río Y y la quebrada W", Rios.lineaSinDestacado(listOf(sinEstacion, otroSinEstacion)))
        assertEquals("ANA no tiene estaciones en la quebrada W", Rios.lineaSinDestacado(listOf(otroSinEstacion)))
        assertNull(Rios.lineaSinDestacado(emptyList()))
        // uno medido hoy sin nivel de alerta publicado y dos sin medicion: nunca "sin señales"
        val sinUmbral = Rios.resumir(RioCauceSenal("z", listOf(l("Z", 12.0, null, ua = null, ue = null))), "Río Z", AHORA)
        assertEquals(MedicionAna.AL_DIA, sinUmbral.medicionAna)
        assertEquals(Nivel.SIN_DATO, sinUmbral.nivel)
        val viejo = Rios.resumir(RioCauceSenal("v", listOf(l("V", 1.0, "normal", fecha = "2026-12-01", hora = "18:00"))), "Río V", AHORA)
        assertEquals(
            "1 río medido por ANA, sin nivel de alerta publicado; ANA no envía mediciones de los otros 2 (última: 1 dic, 18:00)",
            Rios.lineaSinDestacado(listOf(sinUmbral, sinLecturas, viejo)),
        )
        assertEquals(Tiempo.fechaHoraMs("2026-12-18", "14:00"), Rios.ultimaLectura(listOf(sinUmbral, viejo)))
    }

    @Test
    fun con_varios_rios_sin_medicion_la_linea_dice_cuales_y_no_repite_la_frase_de_la_zona() {
        // la frase de la zona ya dice "En Cajamarca ... no llegan mediciones de ANA de sus ríos desde ayer a las 08:00":
        // la linea de abajo nombra los rios de la lista, hasta dos y cuantos mas (Cauces.lista)
        val ayer = { id: String, nombre: String -> Rios.resumir(RioCauceSenal(id, listOf(l("E$id", 1.0, "normal", fecha = "2026-12-17", hora = "08:00"))), nombre, AHORA, falta = FaltaAna.SIN_LECTOR) }
        val rios = listOf(ayer("m", "Río Mashcón"), ayer("c", "Río Cajamarca"), ayer("h", "Chonta"), ayer("n", "Río Namora"))
        val linea = Rios.lineaSinDestacado(rios, FaltaAna.SIN_LECTOR)
        assertEquals("No llegan mediciones de ANA de los ríos Mashcón, Cajamarca y 2 más (última: 17 dic, 08:00)", linea)
        assertFalse(linea!!.contains("sus ríos"))
        assertEquals("ANA no envía mediciones de los ríos Mashcón y Cajamarca (última: 17 dic, 08:00)", Rios.lineaSinDestacado(rios.take(2)))
        // un nombre sin "Río" se nombra igual ("Chonta" es "el río Chonta")
        assertEquals("ANA no envía mediciones de los ríos Chonta y Namora (última: 17 dic, 08:00)", Rios.lineaSinDestacado(rios.drop(2)))
    }

    @Test
    fun en_un_corte_largo_cada_estacion_dice_desde_cuando_sin_culpar_a_ana() {
        // la web (lib/lenguaje.js sinDatosEstacion): la estacion con la fecha de su propia ultima lectura; la fecha del
        // pais la dice una sola vez la nota del corte
        val viejo = RioCauceSenal("huallaga", listOf(l("Picota", 938.54, "normal", fecha = "2026-12-01", hora = "18:00")))
        val r = Rios.resumir(viejo, "Río Huallaga", AHORA, falta = FaltaAna.CORTE_LARGO)
        assertEquals(Nivel.SIN_DATO, r.nivel)
        assertEquals("sin datos de ANA desde el 1 dic 18:00", r.texto)
        assertEquals("Estación Picota (ANA): sin datos desde el 1 dic 18:00", r.medicion)
        assertEquals("Sin caudales de ANA del río Huallaga", Rios.lineaSinDestacado(listOf(r), FaltaAna.CORTE_LARGO))
        val sinLecturas = Rios.resumir(RioCauceSenal("x"), "Río X", AHORA, falta = FaltaAna.CORTE_LARGO)
        assertEquals("sin caudales de ANA", sinLecturas.texto)
        // "Sin caudales de ANA de estos ríos" salia suelta bajo los chips sin decir de que rios
        assertEquals("Sin caudales de ANA de los ríos Huallaga y X", Rios.lineaSinDestacado(listOf(r, sinLecturas), FaltaAna.CORTE_LARGO))
        val sinUmbral = Rios.resumir(RioCauceSenal("z", listOf(l("Z", 12.0, null, ua = null, ue = null))), "Río Z", AHORA)
        assertEquals(
            "1 río medido por ANA, sin nivel de alerta publicado; sin caudales de ANA de los otros 2",
            Rios.lineaSinDestacado(listOf(sinUmbral, sinLecturas, r), FaltaAna.CORTE_LARGO),
        )
        // una alerta vieja se sigue diciendo con su hora, tambien en un corte largo
        val alerta = Rios.resumir(RioCauceSenal("huallaga", listOf(l("Picota", 8500.0, "alerta", fecha = "2026-12-16"))), "Río Huallaga", AHORA, falta = FaltaAna.CORTE_LARGO)
        assertEquals("alerta en Picota en su última medición (16 dic, 14:00)", alerta.texto)
        // con el relevo de ANA o la ingesta de SIFEC detenidos, la falla es de SIFEC: nunca "ANA no envía"
        val sifec = Rios.resumir(viejo, "Río Huallaga", AHORA, falta = FaltaAna.SIFEC)
        assertEquals("sin medición reciente de ANA (última: 1 dic, 18:00)", sifec.texto)
        assertEquals("Sin medición reciente de ANA del río Huallaga (última: 1 dic, 18:00)", Rios.lineaSinDestacado(listOf(sifec), FaltaAna.SIFEC))
        val sifecX = Rios.resumir(RioCauceSenal("x"), "Río X", AHORA, falta = FaltaAna.SIFEC)
        assertEquals("sin medición reciente de ANA", sifecX.texto)
        assertEquals("Sin medición reciente de ANA de los ríos Huallaga y X (última: 1 dic, 18:00)", Rios.lineaSinDestacado(listOf(sifec, sifecX), FaltaAna.SIFEC))
        // ANA atrasada sin que quien la lee anotara que no respondio: sin culpar a nadie (zonaAhora.js SIN_LECTOR)
        val sinLector = Rios.resumir(viejo, "Río Huallaga", AHORA, falta = FaltaAna.SIN_LECTOR)
        assertEquals("No llegan mediciones de ANA del río Huallaga (última: 1 dic, 18:00)", Rios.lineaSinDestacado(listOf(sinLector), FaltaAna.SIN_LECTOR))
        assertEquals(
            "No llegan mediciones de ANA de los ríos Huallaga y X (última: 1 dic, 18:00)",
            Rios.lineaSinDestacado(listOf(sinLector, Rios.resumir(RioCauceSenal("x"), "Río X", AHORA, falta = FaltaAna.SIN_LECTOR)), FaltaAna.SIN_LECTOR),
        )
    }

    @Test
    fun un_aviso_hidrologico_rojo_indeterminado_se_dice_como_aviso() {
        val rojo = AvisoHidro(numero = 1854, nivel = 4, sentido = "indeterminado", url = "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos")
        val r = Rios.resumir(RioCauceSenal("chicama", listOf(l("Salinar", 10.0, "normal")), listOf(rojo)), "Río Chicama", AHORA)
        assertEquals(Nivel.AVISO, r.nivel)   // atentos: no se sabe si es crecida, pero no se calla (antes salia EMERGENCIA en Inicio y nada en la web)
        assertEquals("aviso hidrológico rojo de SENAMHI N.º 1854; no indica si es crecida o descenso", r.texto)
        assertEquals("SENAMHI", r.fuente)
        assertEquals(rojo.url, r.urlAvisoHidro)
        // uno de crecida naranja: alerta
        val naranja = Rios.resumir(RioCauceSenal("chicama", listOf(l("Salinar", 10.0, "normal")), listOf(AvisoHidro(numero = 1850, nivel = 3, sentido = "crecida"))), "Río Chicama", AHORA)
        assertEquals(Nivel.ALERTA, naranja.nivel)
        assertEquals("aviso hidrológico naranja de SENAMHI N.º 1850", naranja.texto)
    }

    // ---- la estacion que corresponde a quien esta en un lugar (rios1) ----
    private fun caudal(estacion: String, departamento: String, valor: Double, ua: Double, ue: Double, estado: String, lat: Double, lon: Double, unidad: String = "m³/s") =
        CaudalActual(estacion = estacion, rio = "Huallaga", departamento = departamento, fecha = "2026-12-18", hora = "14:00", valor = valor, unidad = unidad,
            umbral_alerta = ua, umbral_emergencia = ue, estado = estado, lat = lat, lon = lon)

    private val CAUDALES = listOf(
        caudal("Lagunas", "Loreto", 111.84, 111.95, 111.21, "alerta", -5.23, -75.67, "m.s.n.m"),
        caudal("Picota", "San Martín", 938.54, 8130.38, 9883.48, "normal", -6.92, -76.33),
        caudal("Chazuta", "San Martín", 9000.0, 8130.38, 9883.48, "alerta", -7.3, -76.6),
        caudal("Tingo Maria", "Huánuco", 159.9, 1010.0, 1178.0, "normal", -9.3, -76.0),
    )
    private val SENAL = RioCauceSenal("huallaga", CAUDALES.map {
        LecturaRio(estacion = it.estacion, departamento = it.departamento, valor = it.valor, unidad = it.unidad, umbral_alerta = it.umbral_alerta,
            umbral_emergencia = it.umbral_emergencia, estado = it.estado, fecha = it.fecha, hora = it.hora)
    })

    @Test
    fun con_origen_se_muestra_la_estacion_mas_cercana_y_se_avisa_de_otra_en_alerta() {
        // sin origen: la peor del rio (Chazuta), aunque quede a 300 km de quien mira
        assertEquals("alerta en Chazuta (9000 m³/s)", Rios.resumir(SENAL, "Río Huallaga", AHORA).texto)
        // en Tarapoto: Picota (la mas cercana con nivel de alerta) y el aviso de Chazuta, a menos de 150 km
        val tarapoto = Coord(-6.49, -76.37)
        val r = Rios.resumir(SENAL, "Río Huallaga", AHORA, tarapoto, CAUDALES, "Huallaga")
        assertEquals(Nivel.NORMAL, r.nivel)
        assertEquals("tranquilo en Picota (938,54 m³/s)", r.texto)
        assertEquals(Geo.distanciaKm(tarapoto.lat, tarapoto.lon, -6.92, -76.33), r.km!!, 1e-9)
        val otra = r.otraEstacion ?: ""
        assertTrue(otra, otra.startsWith("En Chazuta (a ") && otra.endsWith(" km) el río Huallaga está en alerta (ANA)."))
        assertEquals(Nivel.AVISO, r.nivelDestacar)   // se destaca como "atentos"
        // en Huanuco: Tingo Maria; Chazuta queda a casi 300 km (es de otra zona)
        val h = Rios.resumir(SENAL, "Río Huallaga", AHORA, Coord(-9.93, -76.24), CAUDALES, "Huallaga")
        assertEquals("tranquilo en Tingo Maria (159,9 m³/s)", h.texto)
        assertNull(h.otraEstacion)
        assertEquals(Nivel.NORMAL, h.nivelDestacar)
    }

    @Test
    fun resumir_zona_marca_el_vigilado_y_usa_el_resumen_del_rio() {
        val vigilado = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
        val caudales = listOf(CaudalActual(estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00", valor = 0.34,
            unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal", lat = -7.1, lon = -78.5))
        val resumenes = listOf(RioCauceResumen("crisnejas", "Río Crisnejas", "Cajamarca, La Libertad", "Crisnejas", emptyList()))
        val rios = Rios.resumirZona("Cajamarca", listOf(vigilado), emptyList(), caudales, listOf(RioCauceSenal("crisnejas")), emptyMap(), AHORA, Coord(-7.16, -78.51), resumenes)
        assertEquals(listOf("mashcon", "crisnejas"), rios.map { it.rioAna })
        assertTrue(rios[0].vigilado)
        assertFalse(rios[1].vigilado)
        assertEquals(MedicionAna.AL_DIA, rios[0].medicionAna)
        assertTrue((rios[0].km ?: 99.0) < 10.0)
        assertEquals("Río Crisnejas", rios[1].nombre)   // sin nombre en el mapa, el del resumen
        assertEquals(MedicionAna.SIN_ESTACION, rios[1].medicionAna)
        assertEquals("mashcon", Rios.destacado(rios)?.rioAna)
    }

    @Test
    fun rios_del_departamento_nombre_por_nombre_y_cobertura_de_ana() {
        val rios = listOf(
            RioCauceResumen("huallaga", "Río Huallaga", "Huánuco, Loreto, San Martín"),
            RioCauceResumen("mantaro", "Río Mantaro", "Huancavelica, Junín"),
            RioCauceResumen("pisco", "Río Pisco", "Ica, Huancavelica"),
        )
        assertEquals(listOf("huallaga"), Rios.delDepartamento(rios, "Huánuco").map { it.rio_ana })
        assertEquals(listOf("huallaga"), Rios.delDepartamento(rios, "san martin").map { it.rio_ana })
        assertEquals(listOf("mantaro"), Rios.delDepartamento(rios, "Junín").map { it.rio_ana })
        assertEquals(listOf("pisco"), Rios.delDepartamento(rios, "Ica").map { it.rio_ana })
        assertEquals(listOf("mantaro", "pisco"), Rios.delDepartamento(rios, "Huancavelica").map { it.rio_ana })
        assertTrue(Rios.delDepartamento(rios, "Pasco").isEmpty())

        val caudales = listOf(
            CaudalActual(estacion = "A", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00", valor = 1.0, umbral_alerta = 10.0),
            CaudalActual(estacion = "B", departamento = "Cajamarca", fecha = "2026-12-16", hora = "14:00", valor = 1.0, umbral_alerta = 10.0),   // vieja
            CaudalActual(estacion = "C", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00", valor = 1.0),                           // sin umbral
            CaudalActual(estacion = "D", departamento = "CAJAMARCA", fecha = "2026-12-18", hora = "13:00", valor = 2.0, umbral_alerta = 10.0),
            CaudalActual(estacion = "E", departamento = "La Libertad", fecha = "2026-12-18", hora = "14:00", valor = 1.0, umbral_alerta = 10.0),
        )
        assertEquals(2, Rios.coberturaAna(caudales, "Cajamarca", AHORA))
        assertEquals(0, Rios.coberturaAna(caudales.map { it.copy(fecha = "2026-12-15") }, "Cajamarca", AHORA))
        assertEquals(0, Rios.coberturaAna(emptyList(), "Cajamarca", AHORA))
    }

    @Test
    fun la_cobertura_no_cuenta_estaciones_de_nivel_bajo_y_respeta_la_ventana() {
        // Loreto, Enapu: alerta por nivel bajo en 106 msnm y emergencia en 105 (vigila que el rio no baje)
        val enapu = CaudalActual(estacion = "Enapu", rio = "Amazonas", departamento = "Loreto", fecha = "2026-12-18", hora = "13:00", valor = 110.2, unidad = "msnm", umbral_alerta = 106.0, umbral_emergencia = 105.0)
        val crecida = enapu.copy(estacion = "Tamshiyacu", umbral_alerta = 115.0, umbral_emergencia = 117.0)
        val soloAlerta = enapu.copy(estacion = "Bellavista", umbral_alerta = 115.0, umbral_emergencia = null)
        assertTrue(Rios.deNivelBajo(enapu))
        assertFalse(Rios.deNivelBajo(crecida))
        assertFalse(Rios.deNivelBajo(soloAlerta))
        assertEquals(0, Rios.coberturaAna(listOf(enapu), "Loreto", AHORA))
        assertEquals(2, Rios.coberturaAna(listOf(enapu, crecida, soloAlerta), "Loreto", AHORA))
        // con ANA atrasada la ventana es de 6 h: la de las 08:00 ya no cuenta, la de las 13:00 si
        val temprano = crecida.copy(hora = "08:00")
        assertEquals(1, Rios.coberturaAna(listOf(temprano, soloAlerta), "Loreto", AHORA, ventanaMs = 6 * 3_600_000L))
        assertEquals(2, Rios.coberturaAna(listOf(temprano, soloAlerta), "Loreto", AHORA))
        assertTrue(Rios.medidaEn(temprano, AHORA, 24 * 3_600_000L))
        assertFalse(Rios.medidaEn(temprano, AHORA, 6 * 3_600_000L))
        assertFalse(Rios.medidaEn(temprano.copy(valor = null), AHORA, 24 * 3_600_000L))
    }
}
