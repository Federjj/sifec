package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LluviaCuenca
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Cauces.TextosGris
import pe.simpac.app.dominio.EstacionesTrazo
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Tiempo

/**
 * Los textos de la zona de un rio como los de la web: la fecha de los avisos (lib/zonaRio.js diaHora), una medicion vieja
 * en pasado con su hora (estadoZona `lleva`), la unidad (lib/lenguaje.js unidadRio), adonde mirar en una zona gris, el
 * limite de la estimacion solo en "Cómo se lee esto" y la oracion del rio vigilado en la nota de la capa Zonas
 * (zonaRio.js fraseCorta y notaZonas). Son las 15:00 del 22-12-2026 en Lima.
 */
class TextosZonaTest {
    private val AHORA = Tiempo.parsearMs("2026-12-22T15:00:00-05:00")!!
    private val TRES_H = 3 * 3_600_000L
    private val MASHCON = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-22", hora = "14:00",
        valor = 2.83, unidad = "m3/s", umbral_alerta = 14.0, umbral_emergencia = 18.0,
    )
    private val NOMBRE = "Río Mashcón"
    private val LLUVIA_NARANJA = AvisoLluviaSenal(tipo = "meteorologico", numero = 530, nivel = 3, en_curso = true, inicio = "2026-12-22T13:00:00Z", fin = "2026-12-23T12:00:00Z")

    @Test
    fun la_fecha_de_los_avisos_va_sin_coma_y_con_el_anio_si_no_es_el_de_ahora() {
        val fin = Tiempo.parsearMs("2026-12-23T07:00:00-05:00")!!
        assertEquals("23 dic 07:00", Tiempo.diaMesHora(fin, AHORA))
        assertEquals("2 ene 2027 23:59", Tiempo.diaMesHora(Tiempo.parsearMs("2027-01-02T23:59:00-05:00")!!, AHORA))
        // siempre con la fecha, aunque sea de hoy (el fin de un aviso puede ser hoy o manana)
        assertEquals("22 dic 01:05", Tiempo.diaMesHora(Tiempo.parsearMs("2026-12-22T01:05:00-05:00")!!, AHORA))
        // la hora de una medicion: sola si es de hoy (lib/tiempo.js horaPeru)
        assertEquals("08:00", Tiempo.horaPeru(Tiempo.parsearMs("2026-12-22T08:00:00-05:00")!!, AHORA))
        assertEquals("21 dic 18:00", Tiempo.horaPeru(Tiempo.parsearMs("2026-12-21T18:00:00-05:00")!!, AHORA))
        assertEquals("30 dic 2025 18:00", Tiempo.horaPeru(Tiempo.parsearMs("2025-12-30T18:00:00-05:00")!!, AHORA))
        // los demas textos siguen con horaCorta
        assertEquals("23 dic, 07:00", Tiempo.horaCorta(fin))
        // la vigencia de un aviso hidrologico (zonaRio.js y map/layers/rios.js)
        assertEquals(", vigente hasta el 2 ene 2027 23:59", Cauces.vigenteHasta("2027-01-03T04:59:00Z", AHORA))
        assertEquals("", Cauces.vigenteHasta(null, AHORA))
        assertEquals("", Cauces.vigenteHasta("mañana", AHORA))
    }

    @Test
    fun los_avisos_de_la_zona_dicen_su_fecha_como_la_web() {
        val hidro = AvisoHidro(
            numero = 1645, nivel = 3, sentido = "crecida", inicio = "2026-12-21T05:00:00Z", fin = "2027-01-03T04:59:00Z",
            valor = 111.84, unidad = "m.s.n.m", url = "https://www.senamhi.gob.pe/aviso-1645", visto_en = "2026-12-22T09:00:00Z",
        )
        val z = Cauces.estadoZona(MASHCON, listOf(hidro), ahoraMs = AHORA)
        val s = z.senales.single { it.clave == "hidro" }
        assertEquals("Aviso N.º 1645, vigente hasta el 2 ene 2027 23:59. La estación registró 111,84 m s. n. m.", s.texto)
        assertEquals("naranja", s.color)
        assertTrue(z.menciones.toString(), "La web de SENAMHI no responde desde el 22 dic 04:00: este es su último aviso conocido para el río." in z.menciones)
        // el de lluvias de hoy, hasta cuando; el que empieza manana, desde cuando
        val manana = AvisoLluviaSenal(tipo = "lluvia24h", numero = 7, nivel = 4, en_curso = false, inicio = "2026-12-23T12:00:00Z", fin = "2026-12-24T12:00:00Z")
        val zl = Cauces.estadoZona(MASHCON, avisosLluvia = listOf(LLUVIA_NARANJA, manana), ahoraMs = AHORA)
        assertEquals("Vigente hasta el 23 dic 07:00.", zl.senales.single { it.clave == "aviso_lluvia" }.texto)
        assertTrue(zl.menciones.toString(), "Desde el 23 dic 07:00 rige un aviso rojo de SENAMHI por lluvias sobre la cuenca." in zl.menciones)
        // sin un inicio que se entienda: "Desde mañana", nunca "Desde el mañana"
        val sinInicio = Cauces.estadoZona(MASHCON, avisosLluvia = listOf(manana.copy(inicio = null)), ahoraMs = AHORA)
        assertTrue(sinInicio.menciones.toString(), "Desde mañana rige un aviso rojo de SENAMHI por lluvias sobre la cuenca." in sinInicio.menciones)
        assertFalse(sinInicio.menciones.any { it.contains("el mañana") })
    }

    @Test
    fun una_medicion_vieja_se_dice_en_pasado_con_su_hora() {
        // con ANA atrasada (ventana de 3 h) la lectura de las 08:00 ya no dice como esta el rio a las 15:00
        val enAlerta = MASHCON.copy(hora = "08:00", valor = 15.0)
        val z = Cauces.estadoZona(enAlerta, ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals(NivelZona.ALERTA, z.nivel)
        assertEquals("Su última medición de ANA (08:00) marcaba 15 m³/s; su nivel de alerta es 14 m³/s.", z.senales.single().texto)
        // al dia, en presente
        assertEquals("Lleva 15 m³/s; su nivel de alerta es 14 m³/s.", Cauces.estadoZona(enAlerta, ahoraMs = AHORA).senales.single().texto)
        assertEquals(
            "Su última medición de ANA (08:00) marcaba 19 m³/s; su nivel de emergencia es 18 m³/s.",
            Cauces.estadoZona(enAlerta.copy(valor = 19.0), ahoraMs = AHORA, ventanaMs = TRES_H).senales.single().texto,
        )
        // cerca de su nivel de alerta, tambien en pasado
        val cerca = Cauces.estadoZona(enAlerta.copy(valor = 12.0), ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals(NivelZona.ATENTOS, cerca.nivel)
        assertEquals(
            "Su última medición de ANA (08:00) marcaba 12 m³/s, cerca de su nivel de alerta. “Cerca” es un criterio de SIFEC, no un aviso de ANA.",
            cerca.senales.single().texto,
        )
        // de otro dia, con su fecha
        val antes = enAlerta.copy(fecha = "2026-12-20", hora = "18:00")
        assertEquals("Su última medición de ANA (20 dic 18:00) marcaba 15 m³/s; su nivel de alerta es 14 m³/s.", Cauces.estadoZona(antes, ahoraMs = AHORA).senales.single().texto)
    }

    @Test
    fun la_unidad_cruda_m3s_se_escribe_como_en_la_web() {
        assertEquals("m³/s", Cauces.unidadRio("m3/s"))
        assertEquals("m³/s", Cauces.unidadRio(" M3/S "))
        assertEquals("m³/s", Cauces.unidadRio("m³/s"))
        assertEquals("", Cauces.unidadRio(null))
        val enAlerta = MASHCON.copy(valor = 15.0)
        val t = Cauces.textoRio(enAlerta)
        assertTrue(t.esCaudal)
        val z = Cauces.estadoZona(enAlerta, listOf(AvisoHidro(numero = 1, nivel = 2, sentido = "crecida", valor = 15.0, unidad = "m3/s")), ahoraMs = AHORA)
        val textos = z.senales.map { it.texto } + z.menciones + t.frase + Cauces.resumenEstacion(NOMBRE, enAlerta, t, null, Tiempo.hoyPeru(AHORA))
        textos.forEach { assertFalse(it, it.contains("m3/s")) }
        assertTrue(textos.toString(), "Lleva 15 m³/s; su nivel de alerta es 14 m³/s." in textos)
        assertTrue(textos.toString(), "Aviso N.º 1. La estación registró 15 m³/s." in textos)
        // la hoja de su zona sin senales
        val tranquilo = Cauces.estadoZona(MASHCON, ahoraMs = AHORA)
        val hoja = Cauces.hojaZonaRio("Zona baja", null, "estimada", NOMBRE, "Cajamarca", null, null, tranquilo, MASHCON, null, AHORA)
        assertEquals(
            "El río estaba tranquilo en la última medición de ANA (2,83 m³/s, hoy 14:00) y no rige ningún aviso naranja o rojo por lluvias en su cuenca.",
            hoja.notas.single(),
        )
    }

    @Test
    fun la_cota_se_escribe_m_s_n_m_y_la_frase_no_dobla_su_punto() {
        // como la web (lib/lenguaje.js unidadRio): ANA y SENAMHI la escriben de varias formas
        listOf("m.s.n.m", "msnm", "M.S.N.M.", "m.s.n.m.", "m s n m", " msnm ").forEach { assertEquals(it, "m s. n. m.", Cauces.unidadRio(it)) }
        assertEquals("m", Cauces.unidadRio("m"))
        assertEquals("cm", Cauces.unidadRio("cm"))
        assertEquals("Lleva 3 m.", Cauces.conPunto("Lleva 3 m"))
        assertEquals("Lleva 111 m s. n. m.", Cauces.conPunto("Lleva 111 m s. n. m."))
        // el aviso de una cota: un solo punto al final; sin unidad, la cifra sola (nunca "null")
        val cota = AvisoHidro(numero = 1645, nivel = 3, sentido = "crecida", inicio = "2026-12-21T05:00:00Z", valor = 111.84, unidad = "msnm")
        val texto = Cauces.estadoZona(MASHCON, listOf(cota), ahoraMs = AHORA).senales.single { it.clave == "hidro" }.texto
        assertEquals("Aviso N.º 1645. La estación registró 111,84 m s. n. m.", texto)
        assertFalse(texto, texto.contains(".."))
        val sinUnidad = Cauces.estadoZona(MASHCON, listOf(cota.copy(unidad = null)), ahoraMs = AHORA).senales.single { it.clave == "hidro" }.texto
        assertEquals("Aviso N.º 1645. La estación registró 111,84.", sinUnidad)
        // una estacion de cota de ANA: la medida y la zona tampoco doblan el punto
        val lagunas = CaudalActual(
            estacion = "Lagunas", rio = "Huallaga", departamento = "Loreto", fecha = "2026-12-22", hora = "14:00",
            valor = 112.5, unidad = "m.s.n.m", umbral_alerta = 112.0, umbral_emergencia = 113.0,
        )
        val t = Cauces.textoRio(lagunas)
        assertEquals("Pasó su nivel de alerta (112 m s. n. m.). Lleva 112,5 m s. n. m.", t.frase)
        val z = Cauces.estadoZona(lagunas, ahoraMs = AHORA)
        assertEquals("Lleva 112,5 m s. n. m.; su nivel de alerta es 112 m s. n. m.", z.senales.single().texto)
        val sinUmbral = Cauces.textoRio(lagunas.copy(umbral_alerta = null, umbral_emergencia = null))
        assertEquals("ANA no publica un nivel de alerta para esta estación. Medida: 112,5 m s. n. m.", sinUmbral.frase)
        (listOf(t.frase, sinUmbral.frase) + z.senales.map { it.texto }).forEach { assertFalse(it, it.contains("m..") || it.contains("m.s.n.m")) }
    }

    @Test
    fun adonde_mirar_en_una_zona_gris_sin_parentesis_dentro_de_parentesis() {
        assertEquals(
            "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona, en la capa «Avisos de SENAMHI (lluvia, calor, frío, viento)», " +
                "y lo que digan las autoridades del lugar.",
            TextosGris.VER_AVISOS,
        )
        assertFalse(TextosGris.VER_AVISOS.contains(")»)"))
    }

    @Test
    fun el_limite_de_la_estimacion_va_solo_en_como_se_lee_esto() {
        assertTrue(Cauces.LIMITE_ZONA in Cauces.PARRAFO_ZONAS)
        val est = Cauces.estadoRio(emptyList(), ahoraMs = AHORA)
        val pais = Cauces.hojaZonaPais("bajo_2m", "Río Ichu", "Huancavelica", 1.2, "HAND", null, null, null, null, est, EstacionesTrazo(emptyList(), emptyList()), null, ahoraMs = AHORA)
        assertFalse(pais.estimacion.toString(), pais.estimacion.any { Cauces.LIMITE_ZONA in it })
        val rio = Cauces.hojaZonaRio("Zona baja", null, "estimada", NOMBRE, "Cajamarca", null, null, Cauces.estadoZona(MASHCON, ahoraMs = AHORA), MASHCON, null, AHORA)
        assertFalse(rio.estimacion.toString(), rio.estimacion.any { Cauces.LIMITE_ZONA in it })
    }

    @Test
    fun la_nota_de_las_zonas_dice_como_esta_el_rio_vigilado() {
        // sin medicion reciente de ANA no se dice que no tiene senales
        assertEquals(
            "Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales.",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(null, ahoraMs = AHORA)), AHORA),
        )
        val vieja = Cauces.estadoZona(MASHCON.copy(hora = "08:00"), ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals("Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales.", Cauces.notaVigilados(listOf(NOMBRE to vieja), AHORA))
        // con su medicion al dia y sin senales; sin sus avisos de SENAMHI no se afirma
        val tranquilo = Cauces.estadoZona(MASHCON, ahoraMs = AHORA)
        assertEquals("Ningún río vigilado tiene señales ahora.", Cauces.notaVigilados(listOf(NOMBRE to tranquilo), AHORA))
        // sin sus avisos de SENAMHI (rio_senal no se pudo leer) no se dice nada de sus zonas
        assertEquals(
            "No se pudo leer el río Mashcón: no se puede decir si sus zonas tienen señales.",
            Cauces.notaVigilados(listOf(NOMBRE to tranquilo), AHORA, senalesLeidas = false),
        )
        assertEquals("No se pudo leer el río Mashcón: no se puede decir si sus zonas tienen señales.", Cauces.notaSinLeer())
        // con senales, su frase corta
        val alerta = Cauces.estadoZona(MASHCON.copy(valor = 15.0), ahoraMs = AHORA)
        assertEquals("Río Mashcón: pasó su nivel de alerta (ANA).", Cauces.notaVigilados(listOf(NOMBRE to alerta), AHORA))
        assertEquals("Río Mashcón: pasó su nivel de alerta (ANA).", Cauces.notaVigilados(listOf(NOMBRE to alerta), AHORA, senalesLeidas = false))
        // de una medicion vieja, de cuando es
        val emergenciaVieja = Cauces.estadoZona(MASHCON.copy(hora = "08:00", valor = 19.0), ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals("Río Mashcón: pasó su nivel de emergencia en su última medición de ANA (08:00).", Cauces.notaVigilados(listOf(NOMBRE to emergenciaVieja), AHORA))
        val cercaVieja = Cauces.estadoZona(MASHCON.copy(hora = "08:00", valor = 12.0), ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals(
            "Río Mashcón: estaba cerca de su nivel de alerta en su última medición de ANA (08:00).",
            Cauces.notaVigilados(listOf(NOMBRE to cercaVieja), AHORA),
        )
        // un aviso hidrologico, de crecida o sin sentido
        val naranja = AvisoHidro(numero = 1854, nivel = 3, sentido = "crecida", inicio = "2026-12-22T05:00:00Z")
        assertEquals(
            "Río Mashcón: aviso hidrológico naranja de SENAMHI.",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(MASHCON, listOf(naranja), ahoraMs = AHORA)), AHORA),
        )
        assertEquals(
            "Río Mashcón: aviso hidrológico rojo de SENAMHI (no indica si es crecida o descenso).",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(MASHCON, listOf(naranja.copy(nivel = 4, sentido = "indeterminado")), ahoraMs = AHORA)), AHORA),
        )
        // la lluvia: "tranquilo" solo con una medicion al dia que lo diga
        val conAviso = Cauces.estadoZona(MASHCON, avisosLluvia = listOf(LLUVIA_NARANJA), ahoraMs = AHORA)
        assertEquals("Río Mashcón: tranquilo, pero hay aviso de SENAMHI por lluvia fuerte sobre su cuenca.", Cauces.notaVigilados(listOf(NOMBRE to conAviso), AHORA))
        assertEquals(
            "Río Mashcón: hay aviso de SENAMHI por lluvia fuerte sobre su cuenca.",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(null, avisosLluvia = listOf(LLUVIA_NARANJA), ahoraMs = AHORA)), AHORA),
        )
        assertEquals(
            "Río Mashcón: hay aviso de SENAMHI por lluvia fuerte sobre su cuenca.",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(MASHCON.copy(hora = "08:00"), avisosLluvia = listOf(LLUVIA_NARANJA), ahoraMs = AHORA, ventanaMs = TRES_H)), AHORA),
        )
        val llovio = Cauces.estadoZona(MASHCON, lluviaCuenca = listOf(LluviaCuenca(nombre = "Weberbauer", pp_1h = 12.0, umbral_1h = 8.0)), ahoraMs = AHORA)
        assertEquals("Río Mashcón: tranquilo, pero llovió fuerte en su cuenca.", Cauces.notaVigilados(listOf(NOMBRE to llovio), AHORA))
        // el de nivel mas alto primero, y cuantos mas tienen senales
        assertEquals(
            "Río Mashcón: pasó su nivel de alerta (ANA). Y 1 río más con señales.",
            Cauces.notaVigilados(listOf("Río Chonta" to conAviso, NOMBRE to alerta), AHORA),
        )
        // sin rios vigilados, nada
        assertNull(Cauces.notaVigilados(emptyList(), AHORA))
    }

    @Test
    fun con_dos_avisos_hidrologicos_la_frase_nombra_el_de_color_mas_alto() {
        // un amarillo de crecida y un rojo que no dice si es crecida o descenso: los dos dejan la zona en atentos; rige el
        // rojo (el que pinta el cauce), como la web (zonaRio.js estadoZona: a igual nivel, el color mas alto)
        val amarillo = AvisoHidro(numero = 950, nivel = 2, sentido = "crecida", inicio = "2026-12-22T05:00:00Z", url = "https://www.senamhi.gob.pe/aviso-950")
        val rojo = AvisoHidro(numero = 951, nivel = 4, sentido = "indeterminado", inicio = "2026-12-22T05:00:00Z", url = "https://www.senamhi.gob.pe/aviso-951")
        val z = Cauces.estadoZona(MASHCON, listOf(amarillo, rojo), ahoraMs = AHORA)
        assertEquals(NivelZona.ATENTOS, z.nivel)
        // una sola senal, la del rojo; el amarillo de crecida va como mencion (no se calla el que dice que el rio crece)
        assertEquals(listOf("hidro"), z.senales.map { it.clave })
        assertEquals(951, z.hidro?.aviso?.numero)
        assertEquals(951, z.avisoHidro?.numero)
        assertTrue(z.menciones.toString(), "SENAMHI emitió además un aviso hidrológico amarillo por crecida del río (N.º 950)." in z.menciones)
        assertEquals(amarillo.url, z.otroHidro?.url)
        assertEquals("Río Mashcón: aviso hidrológico rojo de SENAMHI (no indica si es crecida o descenso).", Cauces.notaVigilados(listOf(NOMBRE to z), AHORA))
        // en el otro orden de llegada, lo mismo
        assertEquals(
            "Río Mashcón: aviso hidrológico rojo de SENAMHI (no indica si es crecida o descenso).",
            Cauces.notaVigilados(listOf(NOMBRE to Cauces.estadoZona(MASHCON, listOf(rojo, amarillo), ahoraMs = AHORA)), AHORA),
        )
        // un naranja de crecida sobre un amarillo sin sentido: el de crecida, solo
        val naranja = amarillo.copy(numero = 952, nivel = 3)
        val z2 = Cauces.estadoZona(MASHCON, listOf(naranja, rojo.copy(nivel = 2)), ahoraMs = AHORA)
        assertEquals(listOf("hidro"), z2.senales.map { it.clave })
        assertNull(z2.otroHidro)
        assertEquals("Río Mashcón: aviso hidrológico naranja de SENAMHI.", Cauces.notaVigilados(listOf(NOMBRE to z2), AHORA))
    }

    @Test
    fun la_nota_de_las_zonas_no_da_la_calma_si_algo_no_se_pudo_leer() {
        val tranquilo = Cauces.estadoZona(MASHCON, ahoraMs = AHORA)
        val falla = "SIFEC no pudo leer los avisos hidrológicos de SENAMHI desde las 08:00: puede haber avisos de crecida que no se muestran."
        // un lector de SIFEC caido (sus latidos): nunca "Ningún río vigilado tiene señales ahora."
        assertEquals(
            "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. $falla",
            Cauces.notaVigilados(listOf(NOMBRE to tranquilo), AHORA, fallas = listOf(falla)),
        )
        // con senales, la frase y lo que fallo
        val alerta = Cauces.estadoZona(MASHCON.copy(valor = 15.0), ahoraMs = AHORA)
        assertEquals("Río Mashcón: pasó su nivel de alerta (ANA). $falla", Cauces.notaVigilados(listOf(NOMBRE to alerta), AHORA, fallas = listOf(falla)))
        // caudal_actual sin leer: no se culpa a ANA
        val sinLeer = Cauces.estadoZona(null, ahoraMs = AHORA)
        assertEquals(
            "SIFEC no pudo leer las mediciones de ANA del río Mashcón: no se puede decir si tiene señales.",
            Cauces.notaVigilados(listOf(NOMBRE to sinLeer), AHORA, caudalesLeidos = false),
        )
        assertEquals(
            "Río Mashcón no tiene medición reciente de ANA: no se puede decir si tiene señales.",
            Cauces.notaVigilados(listOf(NOMBRE to sinLeer), AHORA, caudalesLeidos = true),
        )
        // sin medicion reciente y con un lector caido: lo de la web (notaZonasConFallas, sinSenales) y lo que fallo
        assertEquals(
            "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. $falla",
            Cauces.notaVigilados(listOf(NOMBRE to sinLeer), AHORA, fallas = listOf(falla)),
        )
    }
}
