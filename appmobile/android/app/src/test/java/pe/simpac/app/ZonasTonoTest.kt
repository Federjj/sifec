package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Cauces.LeyendaZonas
import pe.simpac.app.dominio.Cauces.TextosGris
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstacionesTrazo
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.HidroSenamhi.DeZona
import pe.simpac.app.dominio.HidroSenamhi.EnNormal
import pe.simpac.app.dominio.LineaAzul
import pe.simpac.app.dominio.MotivoGris
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Paleta
import pe.simpac.app.dominio.RioALaVista
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TonoZona
import pe.simpac.app.dominio.VistaZonas
import pe.simpac.app.ui.mapa.Capa

/**
 * El tono y los textos de las zonas que un rio podria afectar, con los casos de frontend/src/lib/cauces.test.js (tonoZona,
 * motivoGris, lineasGris, lineaSenamhiGris, lineaSenamhiAzul, partesZona, zonaEnVista, notaZonasPais y notaAuras) y de
 * map/zonasRio.test.js (la hidrometria de SENAMHI cerca de cada pedazo, los pedazos y su area, las hojas de las zonas y la
 * leyenda). La regla: ninguna zona va en azul sin una medicion que lo respalde; ante la duda, gris. Las lecturas llevan
 * fecha y hora (sin fecha la app no da una medicion por al dia).
 */
class ZonasTonoTest {
    // 14-10-2026 a las 07:00 de Lima; las lecturas de ANA son de las 06:00 (al dia)
    private val AHORA = Tiempo.parsearMs("2026-10-14T12:00:00Z")!!
    private val LAGUNAS = CaudalActual(estacion = "Lagunas", rio = "Huallaga", fecha = "2026-10-14", hora = "06:00", valor = 111.84, unidad = "m.s.n.m", umbral_alerta = 111.95, umbral_emergencia = 111.21, tendencia = "Ascendente", lat = -5.23, lon = -75.67)
    private val PICOTA = CaudalActual(estacion = "Picota", rio = "Huallaga", fecha = "2026-10-14", hora = "06:00", valor = 938.54, unidad = "m³/s", umbral_alerta = 8130.38, umbral_emergencia = 9883.48, tendencia = "Ascendente", lat = -6.92, lon = -76.33)
    private val YONAN = CaudalActual(estacion = "Yonán", rio = "Jequetepeque", fecha = "2026-10-14", hora = "06:00", valor = 12.0, unidad = "m³/s", umbral_alerta = 400.0, umbral_emergencia = 600.0, lat = -7.25, lon = -79.0)
    private val MASHCON = CaudalActual(estacion = "Mashcón", rio = "Mashcon", fecha = "2026-10-14", hora = "06:00", valor = 0.13, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, lat = -7.1, lon = -78.5)
    // de hace mas de 30 h (la ventana de una lectura de ANA) y sin nivel de alerta
    private val YONAN_VIEJA = YONAN.copy(fecha = "2026-10-12", hora = "08:00")
    private val YONAN_SIN_UMBRAL = YONAN.copy(umbral_alerta = null, umbral_emergencia = null)
    private val AVISO_NARANJA = AvisoHidro(numero = 1645, titulo = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO HUALLAGA - ESTACIÓN LAGUNAS", nivel = 3, sentido = "crecida", inicio = "2026-10-12T05:00:00+00:00", fin = null, url = "https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=70609&ce=230603", visto_en = "2026-10-14T10:58:09+00:00")

    // las estaciones que nombra el trazo de cada rio: de ANA y de SENAMHI (rio_cauce_mapa)
    private val HUALLAGA = EstacionesTrazo(listOf("Lagunas", "Picota", "Puente Pérez", "Tingo María"), listOf("230603"))
    private val JEQUETEPEQUE = EstacionesTrazo(listOf("Yonán"), emptyList())
    private val ICHU = EstacionesTrazo(emptyList(), emptyList())
    private val SOLO_SENAMHI = EstacionesTrazo(emptyList(), listOf("230601"))

    private fun zonaDe(lecturas: List<CaudalActual>, avisos: List<AvisoHidro> = emptyList()) =
        Cauces.estadoRio(lecturas, avisos, ahoraMs = AHORA).zona

    // la red hidrometrica de SENAMHI el 14 oct a las 06:00 de Lima (1 h antes de AHORA)
    private fun hidro(
        codigo: String, estacion: String, rio: String, departamento: String, nivel: String?,
        fechaHora: String = "2026-10-14T11:00:00Z", lat: Double? = null, lon: Double? = null,
    ) = HidroSenamhiActual(
        codigo = codigo, estacion = estacion, rio = rio, departamento = departamento, nivel_alerta = nivel, fecha_hora = fechaHora,
        lat = lat, lon = lon, valor = 1.0, unidad = "m",
    )
    private val CHARCANI = hidro("SEN-1", "CHARCANI", "Chili", "Arequipa", "normal")
    private val DIABLO = hidro("SEN-2", "PUENTE DEL DIABLO", "Chili", "Arequipa", "normal", "2026-10-14T10:00:00Z")
    private val HUALLAPE = hidro("SEN-3", "HUALLAPE", "Chinchipe", "Cajamarca", "amarillo")

    /** Un cuadro (oeste, sur, este, norte) como anillo cerrado. */
    private fun cuadro(o: Double, s: Double, e: Double, n: Double) = listOf(Coord(s, o), Coord(s, e), Coord(n, e), Coord(n, o), Coord(s, o))

    private fun sinCalma(texto: String) = assertFalse(texto, Regex("sin señales|normal", RegexOption.IGNORE_CASE).containsMatchIn(texto))

    // ---------- tono de las zonas: gris si no se sabe como esta el rio ----------

    @Test
    fun sin_lectura_vieja_o_sin_nivel_de_alerta_la_zona_va_en_gris_nunca_en_azul() {
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(emptyList())))   // sin estacion, o sin lectura (el corte de ANA)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(listOf(YONAN_VIEJA))))   // lectura vieja: no dice como esta hoy
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(listOf(YONAN_SIN_UMBRAL))))   // ANA midio, sin nivel de alerta
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(null))
        // sin decir si hubo medicion no se afirma calma
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(EstadoZona(NivelZona.SIN_SENALES, null, emptyList(), emptyList(), null)))
        // una lectura sin fecha tampoco: no se sabe si es de hoy
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(listOf(YONAN.copy(fecha = null, hora = null)))))
    }

    @Test
    fun con_medicion_que_vale_azul_y_con_senales_el_color_de_su_nivel() {
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(listOf(YONAN))))
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(listOf(LAGUNAS))))   // muy bajo (vaciante): medido y sin crecida
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(zonaDe(emptyList(), listOf(AVISO_NARANJA))))   // aviso sin lectura: su color
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(zonaDe(listOf(YONAN_VIEJA), listOf(AVISO_NARANJA))))
        assertEquals(TonoZona.EMERGENCIA, Cauces.tonoZona(zonaDe(listOf(PICOTA.copy(valor = 9900.0)))))
        assertEquals(TonoZona.ATENTOS, Cauces.tonoZona(zonaDe(listOf(PICOTA.copy(valor = 8000.0)))))
        // una lectura vieja que avisaba se sigue diciendo: no pasa a gris
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(zonaDe(listOf(YONAN_VIEJA.copy(valor = 450.0)))))
    }

    @Test
    fun con_ana_atrasada_una_lectura_de_10_h_ya_no_pinta_de_azul_y_el_trazo_no_cambia() {
        // AHORA son las 07:00 de Lima: la lectura de Yonan es de las 21:00 del 13 oct (10 h)
        val de10h = YONAN.copy(fecha = "2026-10-13", hora = "21:00")
        val normal = Cauces.estadoRio(listOf(de10h), ahoraMs = AHORA)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(normal.zona))   // ANA al dia: vale 30 h
        val atrasada = Cauces.estadoRio(listOf(de10h), ahoraMs = AHORA, ventanaMs = VENTANA_3H)
        assertFalse(atrasada.zona.medicionAlDia)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(atrasada.zona))
        assertEquals("Sin medición reciente de ANA", Cauces.tituloZona(atrasada.zona))
        // el trazo, el aura y la franja no cambian (siguen la lectura tal cual)
        assertEquals(normal.cauce, atrasada.cauce)
        // una lectura de 2 h si vale con ANA atrasada
        val de2h = Cauces.estadoRio(listOf(YONAN.copy(fecha = "2026-10-14", hora = "05:00")), ahoraMs = AHORA, ventanaMs = VENTANA_3H)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(de2h.zona))
    }

    /** La ventana de las zonas con ANA atrasada (Salud.VENTANA_MEDIDOS_H). */
    private val VENTANA_3H = 3 * 3_600_000L

    @Test
    fun el_mashcon_sin_medicion_va_en_gris_aunque_haya_aviso_amarillo_de_lluvia() {
        val amarillo = AvisoLluviaSenal(tipo = "meteorologico", numero = 1, nivel = 2, en_curso = true, inicio = "2026-10-14T05:00:00Z", fin = "2026-10-15T05:00:00Z", url = null)
        val sinAna = Cauces.estadoZona(
            null, emptyList(), listOf(amarillo), emptyList(), AHORA, corteLargo = true, estacion = "Mashcón",
            ultimaMs = Tiempo.parsearMs("2026-10-12T23:00:00Z"),
        )
        assertEquals(NivelZona.SIN_SENALES, sinAna.nivel)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(sinAna))
        assertEquals("Estación Mashcón (ANA): sin datos desde el 12 oct 18:00.", sinAna.sinAna)
        assertEquals(Tiempo.parsearMs("2026-10-12T23:00:00Z"), sinAna.sinAnaDesdeMs)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(Cauces.estadoZona(MASHCON, avisosLluvia = listOf(amarillo), ahoraMs = AHORA)))
        // con un aviso hidrologico vigente, su color, como hoy
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(Cauces.estadoZona(null, listOf(AVISO_NARANJA), listOf(amarillo), ahoraMs = AHORA)))
        // con ANA atrasada (3 h), su lectura de 10 h tampoco lo pinta de azul
        val de10h = MASHCON.copy(fecha = "2026-10-13", hora = "21:00")
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(Cauces.estadoZona(de10h, ahoraMs = AHORA)))
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(Cauces.estadoZona(de10h, ahoraMs = AHORA, ventanaMs = VENTANA_3H)))
    }

    // ---------- los avisos hidrologicos de SENAMHI (zonaRio.js nivelDeAvisoHidro y porEmpezar) ----------

    @Test
    fun un_aviso_hidrologico_amarillo_sin_sentido_deja_atentos_como_la_web() {
        // la web y titular.py dan "atentos" a todo aviso de nivel 2 a 4 que no sea de crecida ni de descenso
        val amarillo = AVISO_NARANJA.copy(nivel = 2, sentido = "indeterminado")
        for (a in listOf(amarillo, amarillo.copy(sentido = null))) {
            val z = zonaDe(listOf(YONAN), listOf(a))
            assertEquals(NivelZona.ATENTOS, z.nivel)
            assertEquals(TonoZona.ATENTOS, Cauces.tonoZona(z))
            assertTrue(z.hidro!!.indeterminado)
            val s = z.senales.single()
            assertTrue(s.texto, s.texto.startsWith("SENAMHI emitió un aviso hidrológico amarillo para el río; no indica si es crecida o descenso. Aviso N.º 1645."))
            // sin medicion de ANA tampoco queda en gris
            assertEquals(TonoZona.ATENTOS, Cauces.tonoZona(zonaDe(emptyList(), listOf(a))))
        }
        // uno de descenso (vaciante) no cuenta
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(listOf(YONAN), listOf(amarillo.copy(sentido = "descenso")))))
    }

    @Test
    fun un_aviso_hidrologico_que_todavia_no_rige_no_pinta_la_zona_y_se_dice_desde_cuando() {
        // empieza el jueves 15 a las 00:00 de Lima; AHORA es el miercoles 14 a las 07:00 (cauces.test.js y zonaRio.test.js)
        val proximo = AVISO_NARANJA.copy(inicio = "2026-10-15T05:00:00+00:00")
        val z = zonaDe(emptyList(), listOf(proximo))
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(z))
        assertNull(z.hidro)
        assertNull(z.avisoHidro)
        assertNull(Cauces.hidroVigente(listOf(proximo), AHORA))   // Inicio tampoco lo cuenta antes de su inicio
        val texto = "SENAMHI emitió un aviso hidrológico naranja para el río que rige desde el jue 15 00:00 (N.º 1645)."
        val g = Cauces.lineasGris(HUALLAGA, z, null, ahoraMs = AHORA)
        assertTrue(g.lineas.toString(), texto in g.lineas)
        assertEquals(AVISO_NARANJA.url, g.url)
        g.lineas.forEach { sinCalma(it) }
        // con una medicion de ANA al dia: azul, con la mencion
        val conAna = zonaDe(listOf(YONAN), listOf(proximo))
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(conAna))
        assertTrue(conAna.menciones.toString(), texto in conAna.menciones)
        // empezado, pinta como siempre y ya no se dice como proximo
        val ya = Cauces.estadoRio(emptyList(), listOf(proximo), ahoraMs = Tiempo.parsearMs("2026-10-15T06:00:00Z")!!).zona
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(ya))
        assertTrue(ya.menciones.none { it.contains("que rige desde") })
        // hoy mas tarde: "desde las 18:00"; uno sin sentido lo dice
        val rojo = AVISO_NARANJA.copy(numero = 1700, nivel = 4, sentido = "indeterminado", inicio = "2026-10-14T23:00:00Z")
        assertTrue(
            "SENAMHI emitió un aviso hidrológico rojo para el río que rige desde las 18:00; no indica si es crecida o descenso (N.º 1700)." in
                zonaDe(emptyList(), listOf(rojo)).menciones,
        )
        // a la 01:30 de hoy: "desde la 01:30"
        val madrugada = Cauces.estadoRio(emptyList(), listOf(proximo.copy(inicio = "2026-10-14T06:30:00Z")), ahoraMs = Tiempo.parsearMs("2026-10-14T05:00:00Z")!!).zona
        assertTrue(madrugada.menciones.toString(), "SENAMHI emitió un aviso hidrológico naranja para el río que rige desde la 01:30 (N.º 1645)." in madrugada.menciones)
        // con uno naranja vigente, el rojo que viene se dice; uno del mismo color, no
        val conNaranja = zonaDe(emptyList(), listOf(AVISO_NARANJA, rojo.copy(sentido = "crecida")))
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(conNaranja))
        assertTrue("SENAMHI emitió un aviso hidrológico rojo para el río que rige desde las 18:00 (N.º 1700)." in conNaranja.menciones)
        assertTrue(zonaDe(emptyList(), listOf(AVISO_NARANJA, proximo.copy(numero = 1701))).menciones.none { it.contains("que rige desde") })
        // uno sin nivel que todavia no empieza tampoco se dice como publicado para hoy
        assertTrue(zonaDe(emptyList(), listOf(proximo.copy(nivel = null))).menciones.none { it.contains("sin indicar su nivel") })
    }

    @Test
    fun las_lineas_de_una_zona_gris_solo_nombran_capas_que_la_app_tiene() {
        val capas = Capa.entries.map { it.etiqueta }
        fun nombradas(lineas: List<String>) = Regex("capa «([^»]+)»").findAll(lineas.joinToString(" ")).map { it.groupValues[1] }.toList()
        assertTrue(nombradas(listOf(TextosGris.VER_AVISOS)).single() in capas)
        assertTrue(nombradas(listOf(TextosGris.VER_SENAMHI)).single() in capas)
        for (estaciones in listOf(SOLO_SENAMHI, HUALLAGA, ICHU, JEQUETEPEQUE, EstacionesTrazo(emptyList(), null))) {
            val l = Cauces.lineasGris(estaciones, zonaDe(emptyList()), null, ahoraMs = AHORA).lineas
            assertTrue(l.toString(), nombradas(l).isNotEmpty() && nombradas(l).all { it in capas })
        }
    }

    // ---------- la hidrometria de SENAMHI: la calma de la tarjeta ----------

    @Test
    fun sin_medicion_de_ana_las_estaciones_de_senamhi_en_normal_pintan_de_azul() {
        val sinAna = zonaDe(emptyList())
        val normal = HidroSenamhi.deZona(listOf(CHARCANI, DIABLO), listOf(CHARCANI, DIABLO), AHORA)
        assertEquals(DeZona(EnNormal("Charcani", "06:00", 2), null, null), normal)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(sinAna))
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(sinAna, normal))
        assertTrue(Cauces.azulPorSenamhi(sinAna, normal))
        // con una medicion de ANA que vale, el azul es de ANA
        assertFalse(Cauces.azulPorSenamhi(zonaDe(listOf(YONAN)), normal))
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(listOf(YONAN)), normal))
        // ANA sin nivel de alerta: SENAMHI en normal sostiene el azul
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(listOf(YONAN_SIN_UMBRAL)), normal))
        // nunca baja un nivel: con aviso hidrologico, su color
        assertEquals(TonoZona.ALERTA, Cauces.tonoZona(zonaDe(emptyList(), listOf(AVISO_NARANJA)), normal))
        // una estacion de su departamento en amarillo: gris, como la tarjeta
        val conMarca = HidroSenamhi.deZona(listOf(CHARCANI), listOf(CHARCANI, hidro("SEN-4", "CHIVAY", "Colca", "Arequipa", "amarillo")), AHORA)!!
        assertNull(conMarca.normal)
        assertEquals(false, conMarca.marca?.delRio)
        assertEquals(EnNormal("Charcani", "06:00", 1), conMarca.enNormal)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(sinAna, conMarca))
        // la del rio en naranja: gris
        val propia = HidroSenamhi.deZona(listOf(CHARCANI, hidro("SEN-5", "TINGO", "Chili", "Arequipa", "naranja")), emptyList(), AHORA)!!
        assertEquals(true, propia.marca?.delRio)
        assertEquals("naranja", propia.marca?.nivel)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(sinAna, propia))
        // lecturas de mas de 3 h o sin color: no dicen nada
        assertNull(HidroSenamhi.deZona(listOf(CHARCANI.copy(fecha_hora = "2026-10-14T07:00:00Z")), emptyList(), AHORA))
        assertNull(HidroSenamhi.deZona(listOf(CHARCANI.copy(nivel_alerta = null)), emptyList(), AHORA))
        assertNull(HidroSenamhi.deZona(emptyList(), listOf(CHARCANI), AHORA))
    }

    @Test
    fun la_hora_de_la_estacion_es_la_de_lima_y_de_otro_dia_lleva_la_fecha() {
        assertEquals("06:00", HidroSenamhi.horaPeru(Tiempo.parsearMs("2026-10-14T11:00:00Z")!!, AHORA))
        assertEquals("13 oct 21:00", HidroSenamhi.horaPeru(Tiempo.parsearMs("2026-10-14T02:00:00Z")!!, AHORA))
        assertEquals("19 dic 2025 06:00", HidroSenamhi.horaPeru(Tiempo.parsearMs("2025-12-19T11:00:00Z")!!, AHORA))
    }

    @Test
    fun las_lineas_de_senamhi_de_la_hoja_son_literales() {
        val normal = HidroSenamhi.deZona(listOf(CHARCANI), listOf(CHARCANI), AHORA)!!
        assertEquals(
            LineaAzul(
                "Nivel normal (SENAMHI, Charcani)",
                "Hoy ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación Charcani, 06:00). " +
                    "La zona sigue siendo una zona que podría inundarse.",
            ),
            Cauces.lineaSenamhiAzul(HUALLAGA, zonaDe(emptyList()), null, normal),
        )
        assertTrue(Cauces.lineaSenamhiAzul(SOLO_SENAMHI, zonaDe(emptyList()), null, normal)!!.texto.startsWith("Este río no tiene estación de medición de ANA; según"))
        val sinUmbral = Cauces.estadoRio(listOf(YONAN_SIN_UMBRAL), ahoraMs = AHORA)
        assertTrue(Cauces.lineaSenamhiAzul(JEQUETEPEQUE, sinUmbral.zona, sinUmbral.peor, normal)!!.texto.startsWith("ANA no publica un nivel de alerta para la estación de este río; según"))
        val dos = HidroSenamhi.deZona(listOf(CHARCANI, DIABLO), emptyList(), AHORA)!!
        assertTrue(Cauces.lineaSenamhiAzul(null, null, null, dos)!!.texto.contains("(estación Charcani, 06:00, y 1 estación más del río)"))
        assertNull(Cauces.lineaSenamhiAzul(null, null, null, null))
        // en gris: lo que marca, literal
        val propia = HidroSenamhi.deZona(listOf(hidro("SEN-6", "PUERTO INCA", "Pachitea", "Huánuco", "amarillo")), emptyList(), AHORA)
        assertEquals(
            "SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea. Lo que marca la hidrometría de SENAMHI no es una alerta: no cambia el color de la zona.",
            Cauces.lineaSenamhiGris(propia),
        )
        val delDepto = HidroSenamhi.deZona(listOf(CHARCANI), listOf(CHARCANI, HUALLAPE), AHORA)
        assertEquals(
            "Su estación Charcani de SENAMHI marca nivel normal (06:00), pero SENAMHI marca en amarillo su estación Huallape, del río Chinchipe: " +
                "sin una medición de ANA, SIFEC no da por tranquilos los ríos de Cajamarca.",
            Cauces.lineaSenamhiGris(delDepto),
        )
        // sin departamento en la fila: "del departamento"
        val sinDepto = HidroSenamhi.deZona(listOf(CHARCANI), listOf(CHARCANI, HUALLAPE.copy(departamento = " ")), AHORA)
        assertTrue(Cauces.lineaSenamhiGris(sinDepto)!!.endsWith("SIFEC no da por tranquilos los ríos del departamento."))
        assertNull(Cauces.lineaSenamhiGris(normal))
        assertNull(Cauces.lineaSenamhiGris(null))
        // las del rio en normal quedan lejos de este pedazo de la zona
        assertEquals(
            "Su estación Charcani de SENAMHI marca nivel normal (06:00), pero queda a más de 40 km de esta parte de la zona: no dice cómo está el río aquí.",
            Cauces.lineaSenamhiGris(DeZona(null, null, null, lejos = normal.normal)),
        )
        assertEquals(
            "Sus 2 estaciones de SENAMHI marcan nivel normal (la más reciente, Charcani, 06:00), pero quedan a más de 40 km de esta parte de la zona: " +
                "no dicen cómo está el río aquí.",
            Cauces.lineaSenamhiGris(DeZona(null, null, null, lejos = dos.normal)),
        )
        // nunca en azul: no hay `normal`
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(emptyList()), DeZona(null, null, null, lejos = normal.normal)))
        // va despues del motivo y, como ya dice lo que marca su estacion, no manda ademas a la capa «Estaciones de SENAMHI
        // (ríos)» (lib/cauces.js lineasGris)
        val l = Cauces.lineasGris(SOLO_SENAMHI, zonaDe(emptyList()), null, senamhi = propia, ahoraMs = AHORA)
        assertEquals(Cauces.lineaSenamhiGris(propia), l.lineas[1])
        assertFalse(l.lineas.toString(), TextosGris.VER_SENAMHI in l.lineas)
    }

    // ---------- por que una zona va en gris ----------

    @Test
    fun motivo_gris_con_los_textos_de_la_hoja() {
        assertEquals(
            MotivoGris("sin_estacion", "Sin estación de medición", "Este río no tiene estación de medición de ANA ni de SENAMHI. Por eso la zona va en gris: no sabemos si está crecido."),
            Cauces.motivoGris(ICHU, zonaDe(emptyList()), null),
        )
        assertEquals(
            MotivoGris("sin_medicion", "Sin medición reciente de ANA", "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris."),
            Cauces.motivoGris(HUALLAGA, zonaDe(emptyList()), null),
        )
        assertEquals(
            "Este río no tiene estación de medición de ANA: SIFEC no puede decir si está crecido. Por eso la zona va en gris.",
            Cauces.motivoGris(SOLO_SENAMHI, zonaDe(emptyList()), null).texto,
        )
        // sin saber si tiene estacion de SENAMHI (no se pudo leer) no se dice que no la tiene
        assertEquals("solo_senamhi", Cauces.motivoGris(EstacionesTrazo(emptyList(), null), zonaDe(emptyList()), null).motivo)
        val vieja = Cauces.estadoRio(listOf(YONAN_VIEJA), ahoraMs = AHORA)
        assertEquals("sin_medicion", Cauces.motivoGris(JEQUETEPEQUE, vieja.zona, vieja.peor).motivo)
        val sinUmbral = Cauces.estadoRio(listOf(YONAN_SIN_UMBRAL), ahoraMs = AHORA)
        assertEquals(
            MotivoGris("sin_umbral", "Sin nivel de alerta de ANA", "ANA no publica un nivel de alerta para la estación de este río: no sabemos si está crecido. Por eso la zona va en gris."),
            Cauces.motivoGris(JEQUETEPEQUE, sinUmbral.zona, sinUmbral.peor),
        )
        // el Mashcon (sin fila de rio_cauce_mapa): sin medicion
        assertEquals("sin_medicion", Cauces.motivoGris(null, Cauces.estadoZona(null, ahoraMs = AHORA), null).motivo)
        // ningun texto de una zona en gris dice "sin señales" ni "normal"
        listOf(
            TextosGris.SIN_ESTACION, TextosGris.SIN_ESTACION_ANA, TextosGris.SIN_MEDICION, TextosGris.SIN_UMBRAL, TextosGris.POR_ESO,
            TextosGris.POR_ESO_NO_SABEMOS, TextosGris.VER_AVISOS, TextosGris.NO_ES_ALERTA, TextosGris.VER_SENAMHI,
        ).forEach { sinCalma(it) }
    }

    @Test
    fun lineas_gris_en_el_corte_largo_con_la_fecha_del_pais_y_adonde_mirar() {
        val ultima = Tiempo.parsearMs("2026-12-19T05:00:00.000Z")
        val ahora = Tiempo.parsearMs("2026-12-22T15:00:00Z")!!
        val enCorte = Cauces.estadoRio(emptyList(), ahoraMs = ahora, corteLargo = true)
        assertEquals(
            listOf(
                "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris.",
                "Los caudales de ANA no llegan a SIFEC desde el 19 dic.",
                TextosGris.VER_AVISOS,
            ),
            Cauces.lineasGris(HUALLAGA, enCorte.zona, null, corteLargo = true, anaUltimaMs = ultima, ahoraMs = ahora).lineas,
        )
        // un rio sin estacion no depende de ANA: sin la frase del corte
        assertEquals(
            listOf(
                "Este río no tiene estación de medición de ANA ni de SENAMHI. Por eso la zona va en gris: no sabemos si está crecido.",
                "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona, en la capa «Avisos de SENAMHI (lluvia, calor, frío, viento)», y lo que digan las autoridades del lugar.",
            ),
            Cauces.lineasGris(ICHU, enCorte.zona, null, corteLargo = true, anaUltimaMs = ultima, ahoraMs = ahora).lineas,
        )
        // fuera del corte, sin esa frase; con una lectura vieja, de cuando es
        val vieja = Cauces.estadoRio(listOf(YONAN_VIEJA), ahoraMs = AHORA)
        val l = Cauces.lineasGris(JEQUETEPEQUE, vieja.zona, vieja.peor, ahoraMs = AHORA)
        assertEquals(3, l.lineas.size)
        assertTrue(l.lineas[1], l.lineas[1].startsWith("ANA no tiene una medición reciente de la estación de este río: la última es "))
        assertNull(l.url)
        // solo SENAMHI y nada que decir de su estacion: despues del motivo, que lo que mide esta en la capa «Estaciones de
        // SENAMHI (ríos)» y adonde mirar, en el orden de la web (lib/cauces.js lineasGris)
        assertEquals("Lo que mide su estación de SENAMHI está en la capa «Estaciones de SENAMHI (ríos)».", TextosGris.VER_SENAMHI)
        assertEquals(
            listOf(Cauces.motivoGris(SOLO_SENAMHI, zonaDe(emptyList()), null).texto, TextosGris.VER_SENAMHI, TextosGris.VER_AVISOS),
            Cauces.lineasGris(SOLO_SENAMHI, zonaDe(emptyList()), null, ahoraMs = AHORA).lineas,
        )
        // sin saber si el trazo tiene estacion de SENAMHI (no se pudo leer) no se dice que la tiene; con estacion de ANA o sin
        // ninguna, tampoco
        for (e in listOf(EstacionesTrazo(emptyList(), null), HUALLAGA, ICHU, JEQUETEPEQUE)) {
            val lineas = Cauces.lineasGris(e, zonaDe(emptyList()), null, ahoraMs = AHORA).lineas
            assertFalse("$e: $lineas", TextosGris.VER_SENAMHI in lineas)
        }
        // un aviso de lluvia que rige manana no pinta la zona, pero se dice, con su enlace
        val manana = AvisoLluviaSenal(tipo = "lluvia24h", numero = 7, nivel = 3, en_curso = false, inicio = "2026-10-15T05:00:00Z", fin = "2026-10-16T05:00:00Z", url = null)
        val conManana = Cauces.estadoRio(emptyList(), avisosLluvia = listOf(manana), ahoraMs = AHORA)
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(conManana.zona))
        val g = Cauces.lineasGris(HUALLAGA, conManana.zona, null, ahoraMs = AHORA)
        assertTrue(g.lineas.toString(), "Desde el 15 oct 00:00 rige un aviso naranja de SENAMHI por lluvias sobre la cuenca." in g.lineas)
        assertEquals(TextosGris.VER_AVISOS, g.lineas.last())
        assertNotNull(g.url)
        g.lineas.forEach { sinCalma(it) }
    }

    // ---------- que se ve de una zona ----------

    @Test
    fun partes_y_zona_en_vista_miran_cada_parte_no_la_caja_de_toda_la_zona() {
        // dos tramos lejanos, como el Mantaro en Huancayo y en La Oroya; el primero con un hueco
        val zona = listOf(
            listOf(cuadro(-75.3, -12.2, -75.1, -12.0), cuadro(-75.25, -12.15, -75.15, -12.05)),
            listOf(cuadro(-75.95, -11.55, -75.85, -11.45)),
        )
        val partes = Cauces.partesZona(zona)
        assertEquals(2, partes.size)
        assertEquals(Caja(-75.95, -11.55, -75.85, -11.45), partes[1].caja)
        assertTrue(Cauces.zonaEnVista(partes, Caja(-75.32, -12.03, -75.28, -11.98)))   // un vertice a la vista
        assertTrue(Cauces.zonaEnVista(partes, Caja(-75.29, -12.19, -75.26, -12.16)))   // la vista dentro de la zona
        assertFalse(Cauces.zonaEnVista(partes, Caja(-75.21, -12.11, -75.19, -12.09)))   // dentro del hueco
        assertFalse(Cauces.zonaEnVista(partes, Caja(-75.6, -11.8, -75.5, -11.7)))   // entre los dos tramos
        assertTrue(Cauces.zonaEnVista(partes, Caja(-75.9, -11.5, -75.88, -11.48)))
        assertFalse(Cauces.zonaEnVista(partes, null))
        assertEquals(emptyList<Any>(), Cauces.partesZona(emptyList()))
    }

    // ---------- la nota de la capa ----------

    @Test
    fun la_nota_dice_cuantas_zonas_hay_a_la_vista_de_que_rios_y_cuales_van_en_gris() {
        assertEquals(13, Cauces.ZONAS_SE_VEN_DESDE)
        assertEquals(11, Cauces.SOLTAR_ZONAS_HASTA)
        val ichu = RioALaVista("Río Ichu", TonoZona.SIN_DATO)
        assertEquals("Las zonas estimadas de los ríos se ven al acercar el mapa.", Cauces.notaZonasPais(VistaZonas(9.0)))
        assertEquals("Las zonas estimadas de los ríos se ven al acercar el mapa.", Cauces.notaZonasPais(VistaZonas(11.0, listOf(ichu))))
        // en zoom 12 ya estan dibujadas, pero no se ven
        assertEquals(
            "En esta parte del mapa hay zonas estimadas con el relieve de 1 río (Río Ichu): se ven al acercar el mapa.",
            Cauces.notaZonasPais(VistaZonas(12.0, listOf(ichu))),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista (Río Ichu), en gris: no sabemos si está crecido.",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(ichu))),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 2 ríos a la vista (Río Chonta y Río Cajamarca), en gris: no sabemos si están crecidos.",
            Cauces.notaZonasPais(VistaZonas(14.0, listOf(RioALaVista("Río Chonta", TonoZona.SIN_DATO), RioALaVista("Río Cajamarca", TonoZona.SIN_DATO)))),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 2 ríos a la vista (Río Mantaro y Río Yauli); en gris las de Río Yauli: no sabemos si está crecido.",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(RioALaVista("Río Mantaro", TonoZona.SIN_SENALES), RioALaVista("Río Yauli", TonoZona.SIN_DATO)))),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista: Río Piura.",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(RioALaVista("Río Piura", TonoZona.ALERTA)))),
        )
    }

    @Test
    fun la_nota_dice_cuando_el_azul_es_de_senamhi() {
        val chili = RioALaVista("Río Chili", TonoZona.SIN_SENALES, senamhi = true)
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista (Río Chili), en azul por la hidrometría de SENAMHI (nivel normal).",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(chili))),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 3 ríos a la vista (Río Chili, Río Yauli y Río Piura); en gris las de Río Yauli: no sabemos si está crecido; " +
                "en azul por la hidrometría de SENAMHI (nivel normal), las de Río Chili.",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(chili, RioALaVista("Río Yauli", TonoZona.SIN_DATO), RioALaVista("Río Piura", TonoZona.ALERTA)))),
        )
        // azul por ANA: como siempre
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista: Río Mantaro.",
            Cauces.notaZonasPais(VistaZonas(13.0, listOf(RioALaVista("Río Mantaro", TonoZona.SIN_SENALES, senamhi = false)))),
        )
        // un rio con pedazos en azul (cerca de su estacion de SENAMHI) y en gris (lejos): una sola vez
        val vilcanota = listOf(RioALaVista("Río Vilcanota", TonoZona.SIN_SENALES, true), RioALaVista("Río Vilcanota", TonoZona.SIN_DATO, false))
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista (Río Vilcanota), en azul cerca de una estación de SENAMHI en nivel normal y en gris " +
                "más lejos de ella: no sabemos si está crecido.",
            Cauces.notaZonasPais(VistaZonas(13.0, vilcanota)),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 3 ríos a la vista (Río Vilcanota, Río Huatanay y Río Chili); en gris las de Río Huatanay: no sabemos si está crecido; " +
                "en azul por la hidrometría de SENAMHI (nivel normal), las de Río Chili; las de Río Vilcanota, en azul cerca de una estación de SENAMHI en nivel " +
                "normal y en gris más lejos de ella: no sabemos si está crecido.",
            Cauces.notaZonasPais(VistaZonas(13.0, vilcanota + RioALaVista("Río Huatanay", TonoZona.SIN_DATO) + chili)),
        )
    }

    @Test
    fun la_nota_dice_no_tienen_zonas_solo_si_es_cierto_y_nada_mientras_se_buscan() {
        assertEquals("Los ríos a la vista no tienen zonas estimadas.", Cauces.notaZonasPais(VistaZonas(13.0, sinZonas = true)))
        // los rios a la vista tienen zonas en otro tramo
        assertEquals("En esta parte del mapa no hay zonas estimadas de los ríos.", Cauces.notaZonasPais(VistaZonas(13.0)))
        assertEquals("", Cauces.notaZonasPais(VistaZonas(13.0, buscando = true, sinZonas = true)))
        assertEquals("", Cauces.notaZonasPais(VistaZonas(13.0, otras = true)))
        // las del Mashcon a la vista en zoom 12: dibujadas, pero se ven al acercar
        assertEquals("Las zonas estimadas de los ríos se ven al acercar el mapa.", Cauces.notaZonasPais(VistaZonas(12.0, otras = true)))
        assertEquals(
            "No se pudieron leer las zonas de los ríos de esta parte del mapa: se vuelven a pedir al mover el mapa.",
            Cauces.notaZonasPais(VistaZonas(14.0, fallo = true)),
        )
        assertEquals(
            "Zonas estimadas con el relieve de 1 río a la vista (Río Ichu), en gris: no sabemos si está crecido; no se pudieron leer las zonas de otros ríos de esta parte del mapa: se vuelven a pedir al mover el mapa.",
            Cauces.notaZonasPais(VistaZonas(14.0, listOf(RioALaVista("Río Ichu", TonoZona.SIN_DATO)), fallo = true)),
        )
        assertEquals("", Cauces.notaZonasPais(VistaZonas(13.0, buscando = true)))
    }

    @Test
    fun la_franja_va_en_la_oracion_del_aura() {
        assertEquals("", Cauces.notaAuras(emptyList(), emptyList()))
        assertEquals("Aura en el cauce de 1 río del país en alerta o emergencia: Río Nanay.", Cauces.notaAuras(listOf("Río Nanay"), emptyList()))
        assertEquals(
            "Aura en el cauce de 5 ríos del país en alerta o emergencia: Río Nanay, Río Huallaga, Río Marañón y 2 más.",
            Cauces.notaAuras(listOf("Río Nanay", "Río Huallaga", "Río Marañón", "Río Amazonas", "Río Napo"), emptyList()),
        )
        assertEquals(
            "Aura y franja de atención referencial en 2 ríos del país en alerta o emergencia: Río Tumbes y Río Piura.",
            Cauces.notaAuras(listOf("Río Tumbes", "Río Piura"), listOf("Río Piura", "Río Tumbes")),
        )
        assertEquals(
            "Aura en el cauce de 2 ríos del país en alerta o emergencia: Río Tumbes y Río Piura (franja de atención referencial en Río Piura).",
            Cauces.notaAuras(listOf("Río Tumbes", "Río Piura"), listOf("Río Piura")),
        )
    }

    // ---------- la red cerca de cada pedazo de zona (40 km) ----------

    // Charcani y Puente del Diablo, a unos 6 km de la zona del Chili; el trazo llega hasta unos 60 km mas al sur
    private val CHARCANI_P = hidro("SEN-1", "CHARCANI", "Chili", "Arequipa", "normal", "2026-10-14T11:00:00Z", -16.35, -71.52)
    private val DIABLO_P = hidro("SEN-2", "PUENTE DEL DIABLO", "Chili", "Arequipa", "normal", "2026-10-14T10:00:00Z", -16.42, -71.56)
    private val CHIVAY_P = hidro("SEN-9", "CHIVAY", "Colca", "Arequipa", "amarillo", "2026-10-14T11:00:00Z", -15.64, -71.6)
    private val TRAZO_CHILI = HidroSenamhi.TrazoSenamhi("chili", "Chili", "Arequipa", listOf("SEN-1", "SEN-2"), Caja(-71.6, -17.0, -71.5, -16.3))
    private val TRAZO_ICHU = HidroSenamhi.TrazoSenamhi("ichu", "Ichu", "Huancavelica", emptyList(), Caja(-75.0, -12.9, -74.95, -12.7))

    @Test
    fun la_hidrometria_de_senamhi_vale_cerca_40_km_y_lejos_lo_dice() {
        val red = HidroSenamhi.porRio(listOf(TRAZO_CHILI, TRAZO_ICHU), emptyList(), listOf(CHARCANI_P, DIABLO_P), AHORA)
        assertTrue(red.tiene("chili"))
        assertFalse(red.tiene("ichu"))
        assertEquals("Charcani", red.cerca("chili", Coord(-16.4, -71.54))?.normal?.estacion)
        assertNull(red.cerca("chili", Coord(-16.95, -71.5))?.normal)
        assertEquals("Charcani", red.cerca("chili", Coord(-16.95, -71.5))?.lejos?.estacion)
        // a 44 km de Puente del Diablo (y 52 de Charcani): ya no lo pinta de azul
        assertNull(red.cerca("chili", Coord(-16.82, -71.5))?.normal)
        assertEquals("Puente del Diablo", red.cerca("chili", Coord(-16.73, -71.5))?.normal?.estacion)
        assertNull(red.cerca("ichu", Coord(-12.8, -74.97)))
        // una estacion del departamento en amarillo, a cualquier distancia: gris, con lo que marca
        val conMarca = HidroSenamhi.porRio(listOf(TRAZO_CHILI), emptyList(), listOf(CHARCANI_P, DIABLO_P, CHIVAY_P), AHORA)
        val gris = conMarca.cerca("chili", Coord(-16.4, -71.54))
        assertNull(gris?.normal)
        assertEquals(
            "Sus 2 estaciones de SENAMHI marcan nivel normal (la más reciente, Charcani, 06:00), pero SENAMHI marca en amarillo su estación Chivay, del río Colca: " +
                "sin una medición de ANA, SIFEC no da por tranquilos los ríos de Arequipa.",
            Cauces.lineaSenamhiGris(gris),
        )
        // lecturas de mas de 3 h no sostienen nada
        val viejas = HidroSenamhi.porRio(listOf(TRAZO_CHILI), emptyList(), listOf(CHARCANI_P.copy(fecha_hora = "2026-10-14T08:00:00Z")), AHORA)
        assertNull(viejas.cerca("chili", Coord(-16.4, -71.54)))
        // sin la red, nada en azul por SENAMHI
        assertFalse(HidroSenamhi.porRio(listOf(TRAZO_CHILI), emptyList(), null, AHORA).tiene("chili"))
        assertFalse(HidroSenamhi.porRio(listOf(TRAZO_CHILI), emptyList(), emptyList(), AHORA).tiene("chili"))
    }

    @Test
    fun sin_sus_codigos_en_la_red_valen_las_del_mismo_rio_en_la_caja_del_trazo() {
        val otro = TRAZO_CHILI.copy(codigos = listOf("OTRO"))
        val lejos = hidro("SEN-7", "OTRA DEL CHILI", "Chili", "Arequipa", "normal", "2026-10-14T11:00:00Z", -14.0, -71.5)
        assertEquals(listOf("SEN-1", "SEN-2"), HidroSenamhi.delTrazo(otro, listOf(CHARCANI_P, DIABLO_P, lejos, CHIVAY_P)).map { it.codigo })
        // con sus codigos, esas (con espacios y minusculas da igual)
        assertEquals(listOf("SEN-1"), HidroSenamhi.delTrazo(TRAZO_CHILI.copy(codigos = listOf(" sen-1 ")), listOf(CHARCANI_P, DIABLO_P)).map { it.codigo })
        // el rio vigilado usa todas las de su rio (por nombre) y las de su departamento
        val mashcon = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
        val tunel = hidro("SEN-8", "JESUS TUNEL", "Mashcón", "Cajamarca", "normal", "2026-10-14T11:00:00Z", -7.2, -78.4)
        val red = HidroSenamhi.porRio(emptyList(), listOf(mashcon), listOf(tunel), AHORA)
        assertEquals(DeZona(EnNormal("Jesus Tunel", "06:00", 1), null, null), red.vigilados["mashcon"])
        assertNull(HidroSenamhi.porRio(emptyList(), listOf(mashcon), listOf(tunel, HUALLAPE), AHORA).vigilados["mashcon"]?.normal)
    }

    @Test
    fun la_zona_se_parte_por_tono_y_cada_pedazo_dice_su_area() {
        val red = HidroSenamhi.porRio(listOf(TRAZO_CHILI), emptyList(), listOf(CHARCANI_P, DIABLO_P), AHORA)
        val cerca = listOf(cuadro(-71.55, -16.41, -71.53, -16.39))
        val lejos = listOf(cuadro(-71.51, -16.96, -71.49, -16.94))
        val piezas = Cauces.partirPorSenamhi(listOf(cerca, lejos)) { red.cerca("chili", it) }
        assertEquals(2, piezas.size)
        val azul = piezas.single { it.senamhi?.normal != null }
        val gris = piezas.single { it.senamhi?.lejos != null }
        assertTrue(azul.partida && gris.partida)
        assertEquals(listOf(cerca), azul.poligonos)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(zonaDe(emptyList()), azul.senamhi))
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(zonaDe(emptyList()), gris.senamhi))
        // cada pedazo con su area: 0,02 x 0,02 grados a 16,4 S, unos 4,7 km²
        assertEquals("4,7 km²", Cauces.textoArea(Cauces.areaKm2(azul.poligonos)))
        assertEquals("4,7 km²", Cauces.textoArea(Cauces.areaKm2(gris.poligonos)))
        // con un solo resultado, la zona entera
        val entera = Cauces.partirPorSenamhi(listOf(cerca)) { red.cerca("chili", it) }
        assertEquals(1, entera.size)
        assertFalse(entera[0].partida)
        // un pedazo chico nunca dice "0 km²"
        assertEquals("menos de 0,1 km²", Cauces.textoArea(0.03))
        assertEquals("5,4 km²", Cauces.textoArea(5.398))
        assertNull(Cauces.textoArea(null))
        assertEquals("0,13", Cauces.cifra(0.13))
        assertEquals("12.345,6", Cauces.cifra(12345.6, 1))
        assertEquals("1234,5", Cauces.cifra(1234.5, 1))
        assertEquals("3", Cauces.cifra(3.0, 1))
    }

    // ---------- las hojas de las zonas ----------

    private fun textos(h: pe.simpac.app.dominio.HojaZonaTextos) =
        listOfNotNull(h.titulo, h.resumen, h.nivel, h.accion) + h.meta + h.notas + h.estimacion + h.menciones + h.porQue.flatMap { listOf(it.titulo, it.texto) }

    @Test
    fun hoja_de_una_zona_en_gris_de_un_rio_sin_estacion_ichu() {
        val est = Cauces.estadoRio(emptyList(), ahoraMs = AHORA, corteLargo = true)
        val h = Cauces.hojaZonaPais(
            "bajo_2m", "Río Ichu", "Huancavelica", 1.2, "HAND", "Copernicus GLO-30", "Copernicus", null, null, est, ICHU, null,
            corteLargo = true, anaUltimaMs = Tiempo.parsearMs("2026-10-11T05:00:00Z"), ahoraMs = AHORA,
        )
        assertEquals("Zona baja junto al río · río Ichu", h.titulo)
        assertEquals(listOf("Sin estación de medición", "1,2 km²", "Huancavelica"), h.meta)
        assertEquals(Cauces.QUE_ES["bajo_2m"], h.resumen)
        assertEquals("Este río no tiene estación de medición de ANA ni de SENAMHI. Por eso la zona va en gris: no sabemos si está crecido.", h.notas.first())
        assertEquals(TextosGris.VER_AVISOS, h.notas.last())
        assertEquals(
            listOf(
                "Estimación de SIFEC con el relieve; no es un mapa oficial. Método: HAND.",
                "Relieve: Copernicus GLO-30 (Copernicus).",
                Cauces.INDECI,
            ),
            h.estimacion,
        )
        textos(h).forEach { sinCalma(it) }
        assertFalse("un río sin estación no depende de ANA", textos(h).any { it.contains("no llegan a SIFEC") })
        assertNull(h.nivel)
        // un pedazo chico
        val chico = Cauces.hojaZonaPais("bajo_3m", "Río Ichu", "Huancavelica", 0.03, null, null, null, null, null, est, ICHU, null, ahoraMs = AHORA)
        assertEquals("Zona algo más alta · río Ichu", chico.titulo)
        assertEquals(listOf("Sin estación de medición", "menos de 0,1 km²", "Huancavelica"), chico.meta)
    }

    @Test
    fun hoja_de_una_zona_en_gris_con_estacion_de_ana_sin_medicion_en_el_corte() {
        val ahora = Tiempo.parsearMs("2026-12-22T15:00:00Z")!!
        val est = Cauces.estadoRio(emptyList(), ahoraMs = ahora, corteLargo = true)
        val h = Cauces.hojaZonaPais(
            "bajo_2m", "Río Yauli", "Junín", 0.8, null, null, null, null, null, est, EstacionesTrazo(listOf("La Mejorada"), emptyList()), null,
            corteLargo = true, anaUltimaMs = Tiempo.parsearMs("2026-12-19T05:00:00Z"), ahoraMs = ahora,
        )
        assertEquals(listOf("Sin medición reciente de ANA", "0,8 km²", "Junín"), h.meta)
        assertEquals(
            listOf(
                "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris.",
                "Los caudales de ANA no llegan a SIFEC desde el 19 dic.",
                TextosGris.VER_AVISOS,
            ),
            h.notas,
        )
        textos(h).forEach { sinCalma(it) }
    }

    @Test
    fun hoja_de_una_zona_en_azul_por_senamhi_y_en_gris_si_el_departamento_marca() {
        val est = Cauces.estadoRio(emptyList(), ahoraMs = AHORA)
        val chili = EstacionesTrazo(listOf("Charcani"), listOf("SEN-1", "SEN-2"))
        val normal = HidroSenamhi.deZona(listOf(CHARCANI, DIABLO), listOf(CHARCANI, DIABLO), AHORA)
        val azul = Cauces.hojaZonaPais("bajo_2m", "Río Chili", "Arequipa", 3.0, null, null, null, null, null, est, chili, normal, ahoraMs = AHORA)
        assertEquals(listOf("Sin señales ahora", "Nivel normal (SENAMHI, Charcani)", "3 km²", "Arequipa"), azul.meta)
        assertEquals(
            "Hoy ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación Charcani, 06:00, y 1 estación más del río). " +
                "La zona sigue siendo una zona que podría inundarse.",
            azul.notas.single(),
        )
        // el limite de la estimacion no se repite: va en "Cómo se lee esto" (PARRAFO_ZONAS)
        assertFalse(Cauces.LIMITE_ZONA in azul.estimacion)
        // una del departamento en amarillo: gris, con lo que marca despues del motivo
        val conMarca = HidroSenamhi.deZona(listOf(CHARCANI, DIABLO), listOf(CHARCANI, DIABLO, hidro("SEN-9", "CHIVAY", "Colca", "Arequipa", "amarillo")), AHORA)
        val gris = Cauces.hojaZonaPais("bajo_2m", "Río Chili", "Arequipa", 3.0, null, null, null, null, null, est, chili, conMarca, ahoraMs = AHORA)
        assertEquals("Sin medición reciente de ANA", gris.meta.first())
        assertEquals("Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris.", gris.notas[0])
        assertEquals(
            "Sus 2 estaciones de SENAMHI marcan nivel normal (la más reciente, Charcani, 06:00), pero SENAMHI marca en amarillo su estación Chivay, del río Colca: " +
                "sin una medición de ANA, SIFEC no da por tranquilos los ríos de Arequipa.",
            gris.notas[1],
        )
        assertFalse(gris.meta.any { it.startsWith("Nivel normal") || it == "Sin señales ahora" })
    }

    @Test
    fun hoja_de_una_zona_con_aviso_hidrologico_dice_el_aviso_y_que_hacer() {
        val est = Cauces.estadoRio(emptyList(), listOf(AVISO_NARANJA), ahoraMs = AHORA)
        val h = Cauces.hojaZonaPais("bajo_2m", "Río Huallaga", "Loreto", 4.1, null, null, null, null, null, est, HUALLAGA, null, ahoraMs = AHORA)
        assertEquals(listOf(NivelZona.ALERTA.titulo, "aviso hidrológico naranja (SENAMHI)", "4,1 km²", "Loreto"), h.meta)
        assertEquals(Cauces.ACCION_ALERTA, h.notas[1])
        assertEquals(AVISO_NARANJA.url, h.url)
        // uno que no dice si es crecida o descenso pinta el rio como mucho atento: la hoja lo dice y lleva al aviso
        val rojo = AVISO_NARANJA.copy(numero = 1700, nivel = 4, sentido = "indeterminado", url = "https://www.senamhi.gob.pe/?p=aviso-1700")
        val indet = Cauces.estadoRio(listOf(YONAN), listOf(rojo), ahoraMs = AHORA)
        val hi = Cauces.hojaZonaPais("bajo_2m", "Río Jequetepeque", null, 2.0, null, null, null, null, null, indet, JEQUETEPEQUE, null, ahoraMs = AHORA)
        assertEquals(listOf(NivelZona.ATENTOS.titulo, "aviso hidrológico rojo (SENAMHI; no indica si es crecida o descenso)", "2 km²"), hi.meta)
        assertEquals(rojo.url, hi.url)
        assertTrue(hi.notas.first(), hi.notas.first().contains("no indica si es crecida o descenso"))
        // con ANA midiendo tranquilo, la etiqueta de ANA
        val tranquilo = Cauces.estadoRio(listOf(YONAN), ahoraMs = AHORA)
        val t = Cauces.hojaZonaPais("bajo_3m", "Río Jequetepeque", null, 2.0, null, null, null, null, null, tranquilo, JEQUETEPEQUE, null, ahoraMs = AHORA)
        assertEquals(listOf("Sin señales ahora", "Tranquilo (ANA, Yonán)", "2 km²"), t.meta)
        assertEquals("Hoy el río no tiene señales de crecida: la zona sigue siendo una zona que podría inundarse.", t.notas.single())
    }

    @Test
    fun hoja_de_una_zona_con_dos_avisos_hidrologicos_dice_primero_el_que_pinta_el_rio() {
        // San Regis (ANA) tranquila, un amarillo de crecida y un rojo que no dice si es crecida o descenso: el rojo pinta el
        // rio (como mucho atento) y es el que nombran la meta, la primera nota y el boton; el amarillo va despues (la mencion
        // de la zona: no es otra senal)
        val sanRegis = CaudalActual(
            estacion = "San Regis", rio = "Marañón", fecha = "2026-10-14", hora = "06:00", valor = 120.0, unidad = "m.s.n.m",
            umbral_alerta = 125.0, umbral_emergencia = 126.0, lat = -4.51, lon = -73.95,
        )
        val titulo = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO MARAÑÓN - ESTACIÓN SAN REGIS"
        val amarillo = AVISO_NARANJA.copy(numero = 950, titulo = titulo, nivel = 2, sentido = "crecida", url = "https://www.senamhi.gob.pe/?p=aviso-950")
        val rojo = AVISO_NARANJA.copy(numero = 951, titulo = titulo, nivel = 4, sentido = "indeterminado", url = "https://www.senamhi.gob.pe/?p=aviso-951")
        val maranon = EstacionesTrazo(listOf("San Regis"), emptyList())
        for (avisos in listOf(listOf(amarillo, rojo), listOf(rojo, amarillo))) {
            val est = Cauces.estadoRio(listOf(sanRegis), avisos, ahoraMs = AHORA)
            assertEquals(951, est.cauce.aviso?.numero)
            val h = Cauces.hojaZonaPais("bajo_2m", "Río Marañón", "Loreto", 3.0, null, null, null, null, null, est, maranon, null, ahoraMs = AHORA)
            assertEquals(listOf(NivelZona.ATENTOS.titulo, "aviso hidrológico rojo (SENAMHI; no indica si es crecida o descenso)", "3 km²", "Loreto"), h.meta)
            assertEquals(rojo.url, h.url)
            assertEquals(2, h.notas.size)
            assertTrue(h.notas[0], h.notas[0].startsWith("Aviso hidrológico rojo de SENAMHI para el río.") && "N.º 951" in h.notas[0])
            assertEquals("SENAMHI emitió además un aviso hidrológico amarillo por crecida del río (N.º 950).", h.notas[1])
            assertEquals(listOf("hidro"), est.zona.senales.map { it.clave })
        }
    }

    @Test
    fun hoja_del_mashcon_en_gris_dice_por_que_y_desde_cuando_no_hay_datos_de_su_estacion() {
        val ahora = Tiempo.parsearMs("2026-12-22T15:00:00Z")!!
        val amarillo = AvisoLluviaSenal(tipo = "meteorologico", numero = 529, nivel = 2, en_curso = true, inicio = "2026-12-22T13:00:00Z", fin = "2026-12-23T01:00:00Z", url = null)
        val estado = Cauces.estadoZona(
            null, emptyList(), listOf(amarillo), emptyList(), ahora, corteLargo = true, estacion = "Mashcón",
            ventanaMs = 3 * 3_600_000L, ultimaMs = Tiempo.parsearMs("2026-12-18T23:00:00Z"),
        )
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(estado))
        val h = Cauces.hojaZonaRio("Zona baja", null, "estimada", "Río Mashcón", "Cajamarca", null, null, estado, null, null, ahora)
        assertEquals("Zona baja · río Mashcón", h.titulo)
        assertEquals(listOf("Cajamarca", "Estimado"), h.meta)
        assertEquals("Sin medición reciente de ANA", h.nivel)
        assertNull(h.accion)
        assertEquals(
            listOf("Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris. No rige ningún aviso naranja o rojo por lluvias en su cuenca."),
            h.notas,
        )
        assertTrue("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00." in h.menciones)
        assertTrue("Hay un aviso amarillo de SENAMHI por lluvias sobre la cuenca." in h.menciones)
        assertFalse(Cauces.LIMITE_ZONA in h.estimacion)
        textos(h).forEach { sinCalma(it) }
        // el cuadrito del nivel, del gris de la zona
        assertEquals("#8A97A8", Paleta.hex(Paleta.zonaTono(Cauces.tonoZona(estado))))
        // con la hidrometria de SENAMHI de su rio en normal: azul, y lo dice
        val senamhi = DeZona(EnNormal("Jesús Túnel", "09:00", 1), null, null)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(estado, senamhi))
        val azul = Cauces.hojaZonaRio("Zona baja", null, "estimada", "Río Mashcón", "Cajamarca", null, null, estado, null, senamhi, ahora)
        assertEquals("Sin señales ahora", azul.nivel)
        assertEquals(
            "Hoy ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación Jesús Túnel, 09:00). " +
                "La zona sigue siendo una zona que podría inundarse. No rige ningún aviso naranja o rojo por lluvias en su cuenca.",
            azul.notas.single(),
        )
        assertFalse(azul.menciones.any { it.startsWith("Estación Mashcón (ANA)") })
        // en gris con lo que marca una estacion del departamento
        val marca = HidroSenamhi.deZona(listOf(hidro("SEN-8", "JESUS TUNEL", "Mashcón", "Cajamarca", "normal", "2026-12-22T14:00:00Z")), listOf(HUALLAPE.copy(fecha_hora = "2026-12-22T14:00:00Z")), ahora)
        val gris = Cauces.hojaZonaRio("Zona baja", null, "estimada", "Río Mashcón", "Cajamarca", null, null, estado, null, marca, ahora)
        assertEquals("Sin medición reciente de ANA", gris.nivel)
        assertEquals(
            "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido. Por eso la zona va en gris. " +
                "Su estación Jesus Tunel de SENAMHI marca nivel normal (09:00), pero SENAMHI marca en amarillo su estación Huallape, del río Chinchipe: " +
                "sin una medición de ANA, SIFEC no da por tranquilos los ríos de Cajamarca. No rige ningún aviso naranja o rojo por lluvias en su cuenca.",
            gris.notas.single(),
        )
    }

    @Test
    fun hoja_del_mashcon_medido_sin_nivel_de_alerta_o_con_aviso() {
        // medido y tranquilo: azul de ANA, con la medicion
        val medido = Cauces.estadoZona(MASHCON, ahoraMs = AHORA)
        val h = Cauces.hojaZonaRio("Zona inundable", "Texto del estudio.", "estudio", "Río Mashcón", "Cajamarca", "INDECI-PNUD", "https://ejemplo.pe/estudio", medido, MASHCON, null, AHORA)
        assertEquals("Sin señales ahora", h.nivel)
        assertEquals(listOf("Cajamarca", "Estudio 2005"), h.meta)
        assertEquals("Texto del estudio.", h.resumen)
        assertTrue(h.notas.single(), h.notas.single().startsWith("El río estaba tranquilo en la última medición de ANA (0,13 m³/s"))
        assertTrue(h.estimacion.first().startsWith("Es un mapa de 2005"))
        assertFalse("el límite es de la estimación con el relieve", Cauces.LIMITE_ZONA in h.estimacion)
        assertEquals("https://ejemplo.pe/estudio", h.fuenteUrl)
        // medido sin nivel de alerta: gris, y el nivel lo dice
        val sinUmbral = MASHCON.copy(umbral_alerta = null, umbral_emergencia = null)
        val e2 = Cauces.estadoZona(sinUmbral, ahoraMs = AHORA)
        val h2 = Cauces.hojaZonaRio(null, null, "estimada", "Río Mashcón", "Cajamarca", null, null, e2, sinUmbral, null, AHORA)
        assertEquals("Sin nivel de alerta de ANA", h2.nivel)
        assertEquals("Zona que podría afectar el río Mashcón", h2.titulo)
        assertEquals(
            "ANA no publica un nivel de alerta para la estación de este río: no sabemos si está crecido. Por eso la zona va en gris. No rige ningún aviso naranja o rojo por lluvias en su cuenca.",
            h2.notas.single(),
        )
        // con aviso hidrologico naranja: su nivel, la accion y el aviso
        val conAviso = Cauces.estadoZona(MASHCON, listOf(AVISO_NARANJA), ahoraMs = AHORA)
        val h3 = Cauces.hojaZonaRio("Zona baja", null, "estimada", "Río Mashcón", "Cajamarca", null, null, conAviso, MASHCON, null, AHORA)
        assertEquals(NivelZona.ALERTA.titulo, h3.nivel)
        assertEquals(Cauces.ACCION_ALERTA, h3.accion)
        assertTrue(h3.notas.isEmpty())
        assertEquals("hidro", h3.porQue.first().clave)
        assertEquals(AVISO_NARANJA.url, h3.url)
    }

    // ---------- colores y leyenda ----------

    @Test
    fun los_tonos_de_las_zonas_son_los_de_la_web() {
        val relleno = mapOf(
            TonoZona.SIN_DATO to "#8A97A8", TonoZona.SIN_SENALES to "#1D4ED8", TonoZona.ATENTOS to "#EAB308",
            TonoZona.ALERTA to "#F58E27", TonoZona.EMERGENCIA to "#DB0404",
        )
        val trazo = mapOf(
            TonoZona.SIN_DATO to "#5F6068", TonoZona.SIN_SENALES to "#1E3A8A", TonoZona.ATENTOS to "#A16207",
            TonoZona.ALERTA to "#C2410C", TonoZona.EMERGENCIA to "#991B1B",
        )
        for (t in TonoZona.entries) {
            assertEquals(relleno.getValue(t), Paleta.hex(Paleta.zonaTono(t)))
            assertEquals(trazo.getValue(t), Paleta.hex(Paleta.zonaTonoOscuro(t)))
        }
        // los tonos con color son los de su nivel
        assertEquals(Paleta.zona(NivelZona.ALERTA), Paleta.zonaTono(TonoZona.ALERTA))
        assertEquals(Paleta.zonaOscuro(NivelZona.SIN_SENALES), Paleta.zonaTonoOscuro(TonoZona.SIN_SENALES))
        assertEquals("#6B6B6B", Paleta.hex(Paleta.MUESTRA_FORMA))
    }

    @Test
    fun leyenda_parrafo_y_franja_con_los_textos_de_la_web() {
        assertEquals(
            "Línea punteada: zona que podría inundarse si el río se desborda (estimación SIFEC con el relieve; en el mapa, el relleno más tenue es terreno algo más alto; también en los ríos del país que la tienen, desde zoom 13)",
            LeyendaZonas.PUNTEADA,
        )
        assertEquals(
            "Línea continua: zona inundable según el estudio INDECI-PNUD 2005 (Mashcón; en el mapa, el relleno más intenso es la de mayor inundación)",
            LeyendaZonas.CONTINUA,
        )
        assertEquals(
            "Azul: zona que podría inundarse si el río se desborda; hoy sin señales de crecida, según una medición reciente de ANA o, sin ella, la hidrometría de SENAMHI en nivel normal en una estación del río a 40 km o menos",
            LeyendaZonas.AZUL,
        )
        assertEquals(
            "Gris: no sabemos si el río está crecido (no tiene estación de medición, o no hay una medición reciente de ANA ni una estación de SENAMHI del río a 40 km o menos en nivel normal que diga que está tranquilo, y no hay aviso hidrológico); sigue siendo una zona que podría inundarse",
            LeyendaZonas.GRIS,
        )
        assertEquals(
            "Franja de atención junto al río (referencial, no es un mapa de inundación); solo con el río en alerta o emergencia, desde zoom 13",
            LeyendaZonas.FRANJA,
        )
        assertEquals("En una crecida grande el agua puede llegar más lejos, y en las ciudades los techos pueden ocultar terreno bajo.", Cauces.LIMITE_ZONA)
        assertEquals(
            "Las zonas junto al río. Marcan lo que podría inundarse si el río se desborda. Con borde continuo vienen de un estudio (en Cajamarca, el de INDECI de 2005); " +
                "con borde punteado son una estimación de SIFEC hecha con el relieve. En una crecida grande el agua puede llegar más lejos, y en las ciudades los techos " +
                "pueden ocultar terreno bajo. Ninguna es un mapa oficial vigente. Van en azul cuando una medición reciente de ANA dice que el río está tranquilo o, sin " +
                "ella, una estación de SENAMHI del mismo río, a 40 km o menos, lo marca en nivel normal, y en gris cuando no sabemos si está crecido (por ejemplo, el río " +
                "no tiene estación de medición, o no hay una medición reciente de ANA ni de SENAMHI cerca que lo diga); en amarillo cuando hay señales en la cuenca " +
                "(lluvia fuerte medida, aviso naranja o rojo por lluvias, el río cerca de su nivel de alerta o un aviso hidrológico amarillo), y en naranja o rojo solo " +
                "cuando ANA mide el río sobre su nivel de alerta o de emergencia, o SENAMHI emite un aviso hidrológico naranja o rojo.",
            Cauces.PARRAFO_ZONAS,
        )
        assertEquals(
            "La franja punteada es una banda de ancho fijo a cada lado del trazo de ANA que marca el entorno inmediato del río que hay que vigilar; no es un mapa de inundación ni dice hasta dónde llegaría el agua.",
            Cauces.FRANJA_POPUP,
        )
        assertEquals(40, Cauces.SENAMHI_CERCA_KM)
    }

    // ---------- casos como los de produccion (22-12-2026, corte largo de ANA) ----------

    @Test
    fun produccion_ichu_gris_rimac_azul_por_senamhi_y_vilcanota_en_dos_tonos() {
        val ahora = Tiempo.parsearMs("2026-12-22T16:00:00Z")!!
        val sinAna = Cauces.estadoRio(emptyList(), ahoraMs = ahora, corteLargo = true, ventanaMs = 3 * 3_600_000L)
        // Ichu: sin estacion de ANA ni de SENAMHI
        val ichu = HidroSenamhi.porRio(listOf(HidroSenamhi.TrazoSenamhi("ichu", "Ichu", "Huancavelica", emptyList(), Caja(-75.1, -13.0, -74.9, -12.6))), emptyList(), emptyList(), ahora)
        assertFalse(ichu.tiene("ichu"))
        assertEquals("sin_estacion", Cauces.motivoGris(ICHU, sinAna.zona, null).motivo)
        // Rimac: Puente Huachipa de SENAMHI en normal a las 10:00 de Lima, cerca de la zona
        val huachipa = hidro("SEN-R", "PUENTE HUACHIPA", "Rimac", "Lima", "normal", "2026-12-22T15:00:00Z", -12.02, -76.93)
        val rimac = HidroSenamhi.porRio(listOf(HidroSenamhi.TrazoSenamhi("rimac", "Rímac", "Lima", listOf("SEN-R"), Caja(-77.15, -12.1, -76.1, -11.6))), emptyList(), listOf(huachipa), ahora)
        val aqui = rimac.cerca("rimac", Coord(-12.03, -76.95))
        assertEquals(EnNormal("Puente Huachipa", "10:00", 1), aqui?.normal)
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(sinAna.zona, aqui))
        // Vilcanota: Chilca en normal junto a sus pedazos; los de mas arriba, a mas de 40 km, en gris
        val chilca = hidro("SEN-C", "CHILCA", "Vilcanota", "Cusco", "normal", "2026-12-22T15:00:00Z", -13.327, -72.0473)
        val km105 = hidro("SEN-K", "INTIHUATANA KM105", "Vilcanota", "Cusco", "normal", "2026-12-22T15:30:00Z", -13.17, -72.55)
        val vilcanota = HidroSenamhi.porRio(listOf(HidroSenamhi.TrazoSenamhi("vilcanota", "Vilcanota", "Cusco", listOf("SEN-C", "SEN-K"), Caja(-72.7, -14.6, -71.0, -12.9))), emptyList(), listOf(chilca, km105), ahora)
        val junto = vilcanota.cerca("vilcanota", Coord(-13.33, -72.05))
        val arriba = vilcanota.cerca("vilcanota", Coord(-14.0, -71.4))
        assertEquals(TonoZona.SIN_SENALES, Cauces.tonoZona(sinAna.zona, junto))
        assertEquals(TonoZona.SIN_DATO, Cauces.tonoZona(sinAna.zona, arriba))
        assertEquals("Intihuatana Km105", arriba?.lejos?.estacion)
        assertEquals(2, arriba?.lejos?.estaciones)
    }
}
