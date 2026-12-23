package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.dominio.CasoQuebrada
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.Tiempo
import java.time.LocalDate

/**
 * El aviso de huaicos de SENAMHI en Inicio (Quebrada.texto) con las filas de quebrada_en: los mismos casos y los mismos
 * textos que frontend/src/lib/quebrada.test.js, mas la lectura de la respuesta, el punto y cuando volver a pedirlo.
 */
class QuebradaTest {
    private fun ms(iso: String) = Tiempo.parsearMs(iso)!!

    // 22-12-2026 a las 04:45 de Lima: rige el aviso 355 (del 21 dic a las 13:00 al 22 dic a las 13:00), como lo
    // devolvio quebrada_en en produccion ese dia
    private val AHORA = ms("2026-12-22T09:45:00Z")
    private val LEIDO_355 = "2026-12-22T09:34:26.229007+00:00"
    private val DATOS_355 = "Aviso N.º 355, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima)."

    private fun fila(
        estado: String? = "con_zonas",
        nivel: Int? = null,
        color: String? = null,
        distancia: Double? = null,
        provincia: String? = null,
        distrito: String? = null,
        fecha: String? = "2026-12-21",
        numero: Int? = 355,
        inicio: String? = "2026-12-21T18:00:00+00:00",
        fin: String? = "2026-12-22T18:00:00+00:00",
        leido: String? = LEIDO_355,
    ) = FilaQuebrada(
        estado = estado, nivel = nivel, color = color, distancia_m = distancia, provincia = provincia, distrito = distrito,
        fecha = fecha, numero = numero, inicio = inicio, fin = fin, leido_en = leido,
    )

    /** Dentro de una zona naranja (-77.2018, -10.8571, distrito Ambar). */
    private fun ambar(leido: String? = LEIDO_355) =
        fila(nivel = 3, color = "naranja", distancia = 0.0, provincia = "Huaura", distrito = "Ambar", leido = leido)
            .copy(departamento = "Lima")

    private fun texto(f: FilaQuebrada?, porGps: Boolean = false, ciudad: String? = null, ahora: Long = AHORA) =
        Quebrada.texto(f, porGps, ciudad, ahora)

    @Test
    fun dentro_de_una_zona_con_gps_destacado_con_el_color_que_hacer_el_distrito_y_que_es_aparte() {
        val t = texto(ambar(), porGps = true)
        assertEquals(CasoQuebrada.DENTRO, t.caso)
        assertTrue(t.destacado)
        assertEquals(3, t.nivel)
        assertEquals("naranja", t.color)
        assertEquals(Nivel.ALERTA, t.tono)
        assertEquals("Estás en una zona de aviso naranja por posible activación de quebradas (huaicos) de SENAMHI.", t.frase)
        assertEquals(Quebrada.ACCION[3], t.accion)
        assertEquals("Es probable que se activen quebradas: evita cauces y quebradas secas.", t.accion)
        assertEquals("La zona está en el distrito de Ambar, provincia de Huaura.", t.lugar)
        assertEquals("Es un aviso aparte: no cambia el nivel de tu zona.", t.aparte)
        assertEquals(DATOS_355, t.datos)
        assertEquals("Leído a las 04:34.", t.lectura)
        assertFalse(t.lecturaVieja)
        assertTrue(t.conFuente)
        assertNull(t.nota)
    }

    @Test
    fun dentro_de_una_zona_desde_el_centro_de_la_ciudad_lo_dice() {
        assertEquals(
            "El centro de Cajamarca está en una zona de aviso naranja por posible activación de quebradas (huaicos) de SENAMHI.",
            texto(ambar(), ciudad = "Cajamarca").frase,
        )
        // sin la ciudad (no deberia pasar) no se dice "Estás"
        assertTrue(texto(ambar()).frase.startsWith("El centro de la ciudad elegida está en una zona"))
    }

    @Test
    fun distancia_0_es_dentro_nunca_a_unos_0_m() {
        val t = texto(ambar(), porGps = true)
        assertEquals(CasoQuebrada.DENTRO, t.caso)
        assertFalse(t.frase, Regex("""\d+ m\b""").containsMatchIn(t.frase))
    }

    @Test
    fun cerca_la_distancia_va_a_la_centena_de_arriba_y_desde_901_m_es_a_1_km_o_menos() {
        fun cerca(m: Double, porGps: Boolean = true, ciudad: String? = null) =
            texto(fila(nivel = 2, color = "amarillo", distancia = m, provincia = "Piura", distrito = "Las Lomas"), porGps, ciudad)
        val t = cerca(226.0)
        assertEquals(CasoQuebrada.CERCA, t.caso)
        assertTrue(t.destacado)
        assertEquals(Nivel.AVISO, t.tono)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 300 m o menos de tu ubicación.", t.frase)
        assertEquals(Quebrada.ACCION[2], t.accion)
        assertEquals("Las lluvias podrían activar quebradas: ten cuidado cerca de cauces y quebradas secas.", t.accion)
        assertEquals("La zona está en el distrito de Las Lomas, provincia de Piura.", t.lugar)
        assertEquals(Quebrada.APARTE, t.aparte)
        // una cota (como la web): 301 m es "a 400 m o menos", nunca "a unos 400 m", que agrandaba la distancia
        assertEquals("Hay una zona de aviso amarillo de huaicos a 400 m o menos de tu ubicación.", cerca(301.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 500 m o menos de tu ubicación.", cerca(461.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 300 m o menos de tu ubicación.", cerca(300.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 900 m o menos de tu ubicación.", cerca(900.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 1 km o menos de tu ubicación.", cerca(999.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 1 km o menos de tu ubicación.", cerca(1000.0).frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 1 km o menos del centro de Piura.", cerca(954.0, porGps = false, ciudad = "Piura").frase)
        assertEquals("Hay una zona de aviso amarillo de huaicos a 500 m o menos del centro de Piura.", cerca(461.0, porGps = false, ciudad = "Piura").frase)
    }

    @Test
    fun metros_hacia_arriba_siempre_a_la_centena_de_arriba() {
        assertEquals(listOf(300, 300, 400, 500, 1000, 1000, 1000), listOf(226.0, 300.0, 301.0, 461.0, 954.0, 999.0, 1000.0).map { Quebrada.metrosHaciaArriba(it) })
    }

    @Test
    fun una_zona_sin_distancia_no_se_da_por_dentro() {
        val t = texto(fila(nivel = 4, color = "rojo", distancia = null), porGps = true)
        assertEquals(CasoQuebrada.CERCA, t.caso)
        assertEquals(Nivel.EMERGENCIA, t.tono)
        assertEquals("Hay una zona de aviso rojo de huaicos a 1 km o menos de tu ubicación.", t.frase)
        assertEquals("Es muy probable que se activen quebradas: aléjate de cauces y quebradas.", t.accion)
    }

    @Test
    fun el_color_sale_del_nivel_y_sin_distrito_ni_provincia_no_hay_lugar() {
        val t = texto(fila(nivel = 3, color = null, distancia = 0.0), porGps = true)
        assertEquals("naranja", t.color)
        assertTrue(t.frase.contains("zona de aviso naranja"))
        assertNull(t.lugar)
        assertEquals("La zona está en la provincia de Oyon.", texto(fila(nivel = 3, distancia = 0.0, provincia = "Oyon")).lugar)
    }

    @Test
    fun los_nombres_de_senamhi_van_tal_cual_aunque_vengan_cortados_o_sin_tildes() {
        val t = texto(fila(nivel = 2, distancia = 0.0, provincia = "Santa Cruz", distrito = "Santa Cruz de Toled"), porGps = true)
        assertEquals("La zona está en el distrito de Santa Cruz de Toled, provincia de Santa Cruz.", t.lugar)
    }

    @Test
    fun con_zonas_pero_ninguna_a_1_km_o_menos_va_abajo_sin_calma() {
        val t = texto(fila(), ciudad = "Cajamarca")
        assertEquals(CasoQuebrada.LEJOS, t.caso)
        assertFalse(t.destacado)
        assertNull(t.tono)
        // donde: en el pais; la distancia con el borde incluido (quebrada_en: 1000 m o menos)
        assertEquals("SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos del centro de Cajamarca.", t.frase)
        assertEquals("Un huaico también puede bajar fuera de esas zonas.", t.nota)
        assertNull(t.accion)
        assertNull(t.aparte)
        assertEquals(DATOS_355, t.datos)
        assertEquals("Leído a las 04:34.", t.lectura)
        assertTrue(t.conFuente)
        assertEquals(
            "SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos de tu ubicación.",
            texto(fila(), porGps = true).frase,
        )
        // un nivel que no es 2, 3 ni 4 tampoco se da por cerca
        assertEquals(CasoQuebrada.LEJOS, texto(fila(nivel = 1, distancia = 0.0)).caso)
    }

    @Test
    fun sin_zonas_de_hoy_solo_si_el_aviso_es_de_hoy() {
        val ayer = texto(fila(estado = "sin_zonas"), porGps = true)
        assertEquals(CasoQuebrada.SIN_ZONAS, ayer.caso)
        assertFalse(ayer.destacado)
        assertNull(ayer.tono)
        assertEquals("El aviso de huaicos de SENAMHI que rige ahora no marca zonas.", ayer.frase)
        assertEquals("Aun así, puede bajar un huaico si llueve fuerte.", ayer.nota)
        assertEquals(DATOS_355, ayer.datos)
        assertTrue(ayer.conFuente)

        // 22 dic a las 16:10 de Lima: rige el 356, de hoy
        val hoy = texto(
            FilaQuebrada(
                estado = "sin_zonas", fecha = "2026-12-22", numero = 356, inicio = "2026-12-22T18:00:00+00:00",
                fin = "2026-12-23T18:00:00+00:00", leido_en = "2026-12-22T20:05:00+00:00",
            ),
            porGps = true,
            ahora = ms("2026-12-22T21:10:00Z"),
        )
        assertEquals("El aviso de huaicos de SENAMHI de hoy no marca zonas.", hoy.frase)
        assertEquals("Aviso N.º 356, vigente desde hoy a las 13:00 hasta mañana a las 13:00 (hora de Lima).", hoy.datos)
        assertEquals("Leído a las 15:05.", hoy.lectura)
    }

    @Test
    fun pendiente_sin_datos_del_anterior_ni_leyenda() {
        val t = texto(
            FilaQuebrada(estado = "pendiente", fecha = "2026-12-22", numero = 356, inicio = "2026-12-22T18:00:00+00:00", fin = "2026-12-23T18:00:00+00:00"),
            ahora = ms("2026-12-22T19:00:00Z"),
        )
        assertEquals(CasoQuebrada.PENDIENTE, t.caso)
        assertEquals(Quebrada.PENDIENTE, t.frase)
        // lo que SIFEC sabe (no tiene el aviso de hoy), sin afirmar que SENAMHI no lo publico
        assertEquals("Todavía no tenemos el aviso de huaicos de hoy de SENAMHI. Lo revisamos cada media hora.", t.frase)
        assertNull(t.datos)
        assertNull(t.lectura)
        assertFalse(t.conFuente)
        assertFalse(t.destacado)
    }

    @Test
    fun sin_lectura_lo_dice_con_la_ultima_lectura_si_la_hay() {
        val hoy = texto(fila(estado = "sin_lectura", leido = "2026-12-22T07:10:00Z"))
        assertEquals(CasoQuebrada.SIN_LECTURA, hoy.caso)
        assertEquals("No pudimos leer el aviso de huaicos de SENAMHI.", hoy.frase)
        assertEquals("Última lectura: 02:10.", hoy.lectura)
        assertNull(hoy.datos)
        assertFalse(hoy.conFuente)
        assertFalse(hoy.destacado)
        assertEquals("Última lectura: 21 dic 23:10.", texto(fila(estado = "sin_lectura", leido = "2026-12-22T04:10:00Z")).lectura)
        val nunca = texto(fila(estado = "sin_lectura", leido = null))
        assertEquals(Quebrada.SIN_LECTURA, nunca.frase)
        assertNull(nunca.lectura)
    }

    @Test
    fun sin_fila_no_pudimos_leerlo_sin_calma() {
        for (f in listOf(null, Quebrada.fila("[]"), Quebrada.fila("null"))) {
            val t = texto(f, porGps = true)
            assertEquals(CasoQuebrada.SIN_LECTURA, t.caso)
            assertEquals(Quebrada.SIN_LECTURA, t.frase)
            assertNull(t.lectura)
            assertFalse(t.destacado)
        }
    }

    @Test
    fun un_estado_que_esta_version_no_conoce_es_como_sin_lectura() {
        val t = texto(fila(estado = "otro"))
        assertEquals(CasoQuebrada.SIN_LECTURA, t.caso)
        assertEquals(Quebrada.SIN_LECTURA, t.frase)
        assertEquals("Última lectura: 04:34.", t.lectura)
        assertEquals(CasoQuebrada.SIN_LECTURA, texto(fila(estado = null)).caso)
    }

    @Test
    fun un_aviso_que_ya_vencio_no_se_muestra_como_el_que_rige() {
        val t = texto(ambar(), porGps = true, ahora = ms("2026-12-22T18:00:00Z"))
        assertEquals(CasoQuebrada.SIN_LECTURA, t.caso)
        assertFalse(t.destacado)
        assertEquals(Quebrada.SIN_LECTURA, t.frase)
        assertNull(t.lectura)
        // un minuto antes, todavia rige
        assertEquals(CasoQuebrada.DENTRO, texto(ambar(), porGps = true, ahora = ms("2026-12-22T17:59:00Z")).caso)
    }

    @Test
    fun una_lectura_de_mas_de_90_min_se_marca() {
        val vieja = texto(ambar(leido = "2026-12-22T08:14:00Z"), porGps = true)
        assertEquals(CasoQuebrada.DENTRO, vieja.caso)
        assertTrue(vieja.lecturaVieja)
        // la edad va en el texto, no solo en el color y el reloj del bloque (como la web)
        assertEquals("Leído a las 03:14 (hace 1 h 31 min).", vieja.lectura)
        val justa = texto(ambar(leido = "2026-12-22T08:15:00Z"), porGps = true)
        assertFalse(justa.lecturaVieja)
        assertEquals("Leído a las 03:15.", justa.lectura)
        val deAyer = texto(ambar(leido = "2026-12-21T23:50:00Z"), porGps = true)
        assertEquals("Leído ayer a las 18:50 (hace 9 h 55 min).", deAyer.lectura)
        assertTrue(deAyer.lecturaVieja)
        assertEquals("Leído a la 01:45 (hace 3 h).", texto(fila(leido = "2026-12-22T06:45:00Z")).lectura)
        assertEquals("Leído a la 01:45 (hace 3 h).", texto(fila(estado = "sin_zonas", leido = "2026-12-22T06:45:00Z")).lectura)
    }

    @Test
    fun fechas_de_hoy_ayer_manana_otra_fecha_y_otro_anio() {
        val d22 = LocalDate.parse("2026-12-22")
        assertEquals("hoy a las 13:00", Quebrada.momentoAviso("2026-12-22T18:00:00Z", d22))
        assertEquals("ayer a las 13:00", Quebrada.momentoAviso("2026-12-21T18:00:00Z", d22))
        assertEquals("mañana a las 13:00", Quebrada.momentoAviso("2026-12-23T18:00:00Z", d22))
        assertEquals("el 20 dic a las 13:00", Quebrada.momentoAviso("2026-12-20T18:00:00Z", d22))
        assertEquals("mañana a las 13:00", Quebrada.momentoAviso("2027-01-01T18:00:00Z", LocalDate.parse("2026-12-31")))
        assertEquals("el 1 ene 2027 a las 13:00", Quebrada.momentoAviso("2027-01-01T18:00:00Z", LocalDate.parse("2026-12-29")))
        // la una, en singular
        assertEquals("hoy a la 01:05", Quebrada.momentoAviso("2026-12-22T06:05:00Z", d22))
        // 23:30 de Lima ya es otro dia en UTC: cuenta el dia de Lima
        assertEquals("hoy a las 23:30", Quebrada.momentoAviso("2026-12-23T04:30:00Z", d22))
        assertNull(Quebrada.momentoAviso(null, d22))
        assertNull(Quebrada.momentoAviso("no es fecha", d22))

        // el aviso del 31 dic, visto esa tarde: rige hasta el 1 de enero
        val t = texto(
            fila(estado = "sin_zonas", fecha = "2026-12-31", numero = 365, inicio = "2026-12-31T18:00:00Z", fin = "2027-01-01T18:00:00Z", leido = "2026-12-31T19:00:00Z"),
            ahora = ms("2026-12-31T20:00:00Z"),
        )
        assertEquals("Aviso N.º 365, vigente desde hoy a las 13:00 hasta mañana a las 13:00 (hora de Lima).", t.datos)
    }

    @Test
    fun datos_del_aviso_con_lo_que_falte() {
        assertEquals("Aviso de SENAMHI, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima).", texto(fila(numero = null)).datos)
        assertEquals("Aviso N.º 355, vigente hasta hoy a las 13:00 (hora de Lima).", texto(fila(inicio = null)).datos)
        assertEquals("Aviso N.º 355.", texto(fila(inicio = null, fin = null)).datos)
        assertNull(texto(fila(numero = null, inicio = null, fin = null)).datos)
        assertNull(texto(fila(leido = null)).lectura)
        assertFalse(texto(fila(leido = null)).lecturaVieja)
    }

    @Test
    fun ningun_estado_dice_verde_ni_calma_y_solo_dentro_o_cerca_llevan_color() {
        val calma = Regex("verde|calma|tranquil|sin peligro|no hay peligro|segur", RegexOption.IGNORE_CASE)
        val filas = listOf(
            ambar(), fila(nivel = 2, distancia = 461.0), fila(), fila(estado = "sin_zonas"), fila(estado = "pendiente"),
            fila(estado = "sin_lectura"), null,
        )
        for (f in filas) {
            for ((porGps, ciudad) in listOf(true to null, false to "Lima")) {
                val t = texto(f, porGps, ciudad)
                val todo = listOfNotNull(t.frase, t.accion, t.lugar, t.aparte, t.nota, t.datos, t.lectura).joinToString(" ")
                assertFalse(todo, calma.containsMatchIn(todo))
                assertEquals(todo, t.tono != null, t.destacado)
                assertEquals(todo, t.caso == CasoQuebrada.DENTRO || t.caso == CasoQuebrada.CERCA, t.destacado)
            }
        }
    }

    @Test
    fun la_respuesta_de_postgrest_es_una_lista_de_una_fila() {
        assertEquals(FilaQuebrada(estado = "sin_zonas"), Quebrada.fila("""[{"estado":"sin_zonas"}]"""))
        assertEquals(FilaQuebrada(estado = "pendiente"), Quebrada.fila("""{"estado":"pendiente"}"""))
        assertNull(Quebrada.fila("[]"))
        assertNull(Quebrada.fila("null"))
        // la fila que dio produccion el 22 dic para el distrito de Ambar (con una columna que esta version no conoce)
        val f = Quebrada.fila(
            """[{"estado":"con_zonas","nivel":3,"color":"naranja","distancia_m":0,"departamento":"Lima","provincia":"Huaura",""" +
                """"distrito":"Ambar","fecha":"2026-12-21","numero":355,"inicio":"2026-12-21T18:00:00+00:00",""" +
                """"fin":"2026-12-22T18:00:00+00:00","leido_en":"2026-12-22T10:04:14.717586+00:00","otra":1}]""",
        )
        assertNotNull(f)
        assertEquals(3, f!!.nivel)
        assertEquals(0.0, f.distancia_m!!, 0.0)
        assertEquals("Ambar", f.distrito)
        assertEquals(355, f.numero)
        assertEquals(CasoQuebrada.DENTRO, texto(f, porGps = true).caso)
        // lo que no es JSON no se da por "sin fila": falla (el Repositorio lo dice como respuesta ilegible)
        assertTrue(runCatching { Quebrada.fila("""[{"estado":""") }.isFailure)
    }

    @Test
    fun el_punto_va_a_4_decimales_y_sin_un_punto_valido_no_se_consulta() {
        assertEquals(Coord(-7.1611, -78.5126), Quebrada.punto(-7.16114, -78.51263))
        // el GPS que afina unos metros no cambia el punto
        assertEquals(Quebrada.punto(-12.05001, -77.03002), Quebrada.punto(-12.04996, -77.02998))
        assertEquals(Coord(-12.05, -77.03), Quebrada.punto(-12.05, -77.03))
        assertNull(Quebrada.punto(null, -77.0))
        assertNull(Quebrada.punto(-12.0, null))
        assertNull(Quebrada.punto(Double.NaN, -77.0))
        assertNull(Quebrada.punto(-95.0, -77.0))
        assertNull(Quebrada.punto(-12.0, 190.0))
    }

    @Test
    fun se_vuelve_a_pedir_cada_30_min_y_5_s_despues_de_que_vence_el_aviso() {
        val min = 60_000L
        // sin fin conocido (fallo, sin lectura): 30 min despues de la consulta
        assertEquals(30 * min, Quebrada.esperaRecargaMs(null, AHORA, AHORA))
        assertEquals(20 * min, Quebrada.esperaRecargaMs(null, AHORA, AHORA + 10 * min))
        // el aviso vence en 2 h: 30 min
        assertEquals(30 * min, Quebrada.esperaRecargaMs(AHORA + 120 * min, AHORA, AHORA))
        // vence en 10 min: 5 s despues de que vence
        assertEquals(10 * min + 5_000, Quebrada.esperaRecargaMs(AHORA + 10 * min, AHORA, AHORA))
        // consultado 2 s despues del fin (el servidor dio el vencido): a los 5 s del fin
        val fin = AHORA
        assertEquals(3_000L, Quebrada.esperaRecargaMs(fin, fin + 2_000, fin + 2_000))
        // consultado 1 min despues del fin y todavia vencido: cada minuto...
        assertEquals(min, Quebrada.esperaRecargaMs(fin, fin + min, fin + min))
        // ...hasta 15 min despues del fin; despues, cada 30 min
        assertEquals(30 * min, Quebrada.esperaRecargaMs(fin, fin + 20 * min, fin + 20 * min))
        // ya paso la hora: enseguida; un reloj que retrocede no espera mas de 30 min
        assertEquals(0L, Quebrada.esperaRecargaMs(null, AHORA, AHORA + 40 * min))
        assertEquals(30 * min, Quebrada.esperaRecargaMs(null, AHORA, AHORA - 60 * min))
    }
}
