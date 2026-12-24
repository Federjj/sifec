package pe.simpac.app

import java.time.Instant
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.SaludServicio
import pe.simpac.app.dominio.Tiempo

/**
 * La salud de ANA cuando la traen los telefonos con la app (el relevo comunitario): el latido 'ana' con fuente 'comunidad' y
 * el de su tarea, 'ana_comunidad'. Los mismos casos y los mismos textos de frontend/src/lib/salud.test.js.
 */
class SaludTelefonosTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T19:55:00-05:00")!!
    private val MIN = 60_000L
    private val SIN = "Ningún teléfono con la app SIFEC confirma los caudales de ANA"

    private fun hace(min: Long): Long = AHORA - min * MIN
    private fun latido(servicio: String, min: Long, resumen: String) = Latido(servicio, Instant.ofEpochMilli(hace(min)).toString(), Json.parseToJsonElement(resumen))
    private fun ingesta(min: Long, fallas: String = "") = latido("ingesta", min, """{"fallas":[$fallas]}""")
    /** El relevo de un equipo en el Peru (sin fuente) y el de los telefonos, con las fallas que anotaron. */
    private fun relevo(min: Long, fallas: String = "") = latido("ana", min, """{"fallas":[$fallas],"caudal":120}""")
    private fun comunidad(min: Long, fallas: String = "") = latido("ana", min, """{"fallas":[$fallas],"caudal":120,"fuente":"comunidad"}""")
    /** El de los telefonos con lo ultimo que mandaron dos redes distintas (al_dia_en). */
    private fun comunidadAlDia(min: Long, alDiaMin: Long) =
        latido("ana", min, """{"fallas":[],"caudal":120,"fuente":"comunidad","al_dia_en":"${Instant.ofEpochMilli(hace(alDiaMin))}"}""")
    /** El latido de la tarea de los telefonos: si hoy faltan. */
    private fun telefonos(min: Long = 5, sin: String = "true") = latido("ana_comunidad", min, """{"fallas":[],"sin_telefonos":$sin}""")
    private fun telefonosCon(min: Long, resumen: String) = latido("ana_comunidad", min, """{"fallas":[],"sin_telefonos":false,$resumen}""")

    private fun salud(vararg l: Latido): Map<String, SaludServicio> = Salud.deLatidos(l.toList(), AHORA)
    private val ANA_CAIDA = "\"ana:2026-12-18\""

    /** (codigo, texto, comunidad) de cada falla. */
    private fun fallas(s: Map<String, SaludServicio>, ultima: Long?, captura: Long? = null, atrasada: Boolean = true) =
        Salud.fallasAna(s, ultima, captura, atrasada, AHORA).map { Triple(it.codigo, it.texto, it.comunidad) }

    @Test
    fun el_latido_de_los_telefonos_lleva_su_fuente_y_sin_ella_es_como_siempre() {
        assertEquals("comunidad", Salud.FUENTE_COMUNIDAD)
        val s = salud(comunidad(30), ingesta(5))
        assertEquals("comunidad", s.getValue("ana").fuente)
        assertTrue(Salud.relevoComunidad(s))
        assertTrue(Salud.relevoAlDia(s))
        // viejo a las 2 h, como el otro relevo
        assertFalse(salud(comunidad(119)).getValue("ana").viejo)
        assertTrue(salud(comunidad(121)).getValue("ana").viejo)
        val equipo = salud(relevo(30))
        assertNull(equipo.getValue("ana").fuente)
        assertNull(equipo.getValue("ana").alDiaMs)
        assertFalse(Salud.relevoComunidad(equipo))
        assertFalse(Salud.relevoComunidad(null))
        // una fuente que no es un texto no cuenta
        for (fuente in listOf("1", "\"\"", "null", "{\"nombre\":\"comunidad\"}")) {
            assertNull(fuente, salud(latido("ana", 30, """{"fallas":[],"fuente":$fuente}""")).getValue("ana").fuente)
        }
    }

    @Test
    fun se_mide_desde_lo_ultimo_que_mandaron_dos_redes_y_no_desde_su_corrida() {
        // escribio hace 10 min, pero lo ultimo que mandaron dos redes es de hace 2 h y 1 min: viejo
        val s = salud(comunidadAlDia(10, 121))
        val ana = s.getValue("ana")
        assertTrue(ana.viejo)
        assertEquals(hace(121), ana.alDiaMs)
        assertEquals(hace(121), ana.desdeMs)
        assertEquals(hace(10), ana.tsMs)
        assertEquals(hace(121), Salud.tsRelevo(s))
        assertFalse(Salud.relevoAlDia(s))
        assertFalse(salud(comunidadAlDia(10, 119)).getValue("ana").viejo)
        // sin zona horaria no se sabe a que hora es: desde su corrida
        val sinZona = salud(latido("ana", 10, """{"fallas":[],"fuente":"comunidad","al_dia_en":"2026-12-18T10:00:00"}"""))
        assertNull(sinZona.getValue("ana").alDiaMs)
        assertFalse(sinZona.getValue("ana").viejo)
        assertEquals(hace(10), Salud.tsRelevo(sinZona))
        // con el desfase del Peru si
        assertEquals(
            Tiempo.parsearMs("2026-12-18T18:00:00-05:00"),
            salud(latido("ana", 10, """{"fallas":[],"fuente":"comunidad","al_dia_en":"2026-12-18T18:00:00-05:00"}""")).getValue("ana").alDiaMs,
        )
        // el otro relevo no la usa
        val equipo = salud(latido("ana", 10, """{"fallas":[],"al_dia_en":"${Instant.ofEpochMilli(hace(300))}"}"""))
        assertNull(equipo.getValue("ana").alDiaMs)
        assertFalse(equipo.getValue("ana").viejo)
        assertNull(Salud.tsRelevo(null))
    }

    @Test
    fun la_tarea_de_los_telefonos_corre_cada_10_minutos_y_dice_si_hoy_faltan() {
        assertEquals(10, Salud.CADENCIA_MIN["ana_comunidad"])
        assertTrue("ana_comunidad" in Salud.SERVICIOS && "ana_comunidad" in Salud.LATIDOS)
        assertFalse(salud(telefonos(30)).getValue("ana_comunidad").viejo)
        assertTrue(salud(telefonos(31)).getValue("ana_comunidad").viejo)
        assertTrue(salud(telefonos()).getValue("ana_comunidad").sinTelefonos)
        for (sin in listOf("false", "\"sí\"", "\"true\"", "1", "null")) assertFalse(sin, salud(telefonos(5, sin)).getValue("ana_comunidad").sinTelefonos)

        assertTrue(Salud.faltanTelefonos(salud(comunidad(7 * 60), telefonos())))
        val no = listOf(
            salud(comunidad(7 * 60)),                         // sin el latido de la tarea
            salud(comunidad(7 * 60), telefonos(31)),          // la tarea no corre
            salud(comunidad(7 * 60), telefonos(5, "false")),  // los telefonos mandan pero no coinciden
            salud(relevo(7 * 60), telefonos()),               // el otro relevo
            salud(telefonos()),
        )
        for (s in no) assertFalse("$s", Salud.faltanTelefonos(s))
        assertFalse(Salud.faltanTelefonos(null))
    }

    @Test
    fun con_el_reporte_de_hoy_vacio_no_se_culpa_a_nadie() {
        // de madrugada ANA todavia no trae nada de hoy: la ingesta no llega a ANA y el relevo no escribe hace 3 h
        val s = salud(ingesta(18, ANA_CAIDA), comunidad(3 * 60), telefonosCon(5, "\"hoy_vacio\":true"))
        assertTrue(Salud.hoyVacio(s))
        assertFalse(Salud.relevoDetenido(s, hace(3 * 60)))
        assertNull(Salud.lectorSinAna(s))
        assertTrue(fallas(s, hace(5 * 60)).isEmpty())
        // lo que se dice es que no llegan datos nuevos, sin culpar a ANA ni a SIFEC ni a los telefonos
        assertEquals(listOf("No llegan datos nuevos de ANA desde las 14:55."), Salud.notasRiosAna(s, hace(5 * 60), null, AHORA))
        val comoSiempre = listOf(
            salud(comunidad(3 * 60), telefonosCon(31, "\"hoy_vacio\":true")),
            salud(comunidad(3 * 60), telefonosCon(5, "\"hoy_vacio\":\"sí\"")),
            salud(comunidad(3 * 60), telefonosCon(5, "\"otra\":1")),
            salud(relevo(3 * 60), telefonosCon(5, "\"hoy_vacio\":true")),
        )
        for (t in comoSiempre) {
            assertFalse(Salud.hoyVacio(t))
            assertTrue(Salud.relevoDetenido(t, hace(3 * 60)))
        }
        assertFalse(Salud.hoyVacio(null))
    }

    @Test
    fun sin_telefonos_que_confirmen_se_dice_desde_cuando_y_no_se_culpa_a_sifec_ni_a_ana() {
        assertEquals("ningún teléfono con la app SIFEC confirma los caudales de ANA", Salud.SIN_TELEFONOS)
        val s = salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60), telefonos())
        assertEquals(listOf(Triple("relevo", "$SIN desde las 12:55.", true)), fallas(s, hace(7 * 60)))
        assertEquals(listOf("$SIN desde las 12:55."), Salud.notasRiosAna(s, hace(7 * 60), null, AHORA))
        // la hora es la de lo ultimo que llego
        assertEquals(
            listOf(Triple("relevo", "$SIN desde las 13:35.", true)),
            fallas(salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60 - 40), telefonos()), hace(7 * 60), hace(7 * 60 - 40)),
        )
        // escribio hace 10 min, pero lo ultimo de dos redes es de hace 7 h: detenido desde entonces
        assertEquals(
            listOf(Triple("relevo", "$SIN desde las 12:55.", true)),
            fallas(salud(ingesta(18, ANA_CAIDA), comunidadAlDia(10, 7 * 60), telefonos()), null),
        )
        // alguien trajo datos despues: ya no era el que los traia
        assertTrue(fallas(s, hace(60), atrasada = false).isEmpty())
        // en un corte largo tampoco se dice como corte de ANA
        val largo = salud(ingesta(18, ANA_CAIDA), comunidad(31 * 60), telefonos())
        assertEquals(listOf(Triple("relevo", "$SIN desde ayer a las 12:55.", true)), fallas(largo, hace(31 * 60)))
        assertFalse(Salud.anaEnCorteLargo(largo, hace(31 * 60), null, true, AHORA))
        // con la ingesta detenida, los rios son de los telefonos: lo que deja de llegar es la lluvia de 24 h
        assertEquals(listOf("lluvia24h", "relevo"), fallas(salud(ingesta(8 * 60), comunidad(7 * 60), telefonos()), hace(7 * 60)).map { it.first })
    }

    @Test
    fun el_relevo_de_los_telefonos_detenido_por_otra_causa_es_una_falla_de_sifec() {
        val casos = listOf(
            salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60)),
            salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60), telefonos(31)),
            salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60), telefonos(5, "false")),
            salud(ingesta(18, ANA_CAIDA), relevo(7 * 60), telefonos()),
        )
        for (s in casos) assertEquals(listOf(Triple("relevo", "SIFEC no actualiza los ríos de ANA desde las 12:55.", false)), fallas(s, hace(7 * 60)))
    }

    @Test
    fun con_los_telefonos_al_dia_no_se_culpa_a_ana_aunque_anoten_fallas() {
        // sus fallas son fechas que no mandaron bastantes telefonos; la ingesta que consulta a ANA igual no llega
        val conFalla = salud(comunidad(30, "\"ana:2026-12-17\""), ingesta(5, ANA_CAIDA))
        assertNull(Salud.lectorSinAna(conFalla))
        assertTrue(fallas(conFalla, hace(300)).isEmpty())
        assertNull(Salud.lectorSinAna(salud(comunidad(30), ingesta(5, ANA_CAIDA))))
        // detenido no cuenta: la ingesta al dia que anoto la falla, si
        val viejo = salud(comunidad(3 * 24 * 60), ingesta(5, ANA_CAIDA))
        assertEquals(viejo["ingesta"], Salud.lectorSinAna(viejo))
        // el otro relevo al dia con la falla: como siempre
        val equipo = salud(relevo(30, ANA_CAIDA))
        assertEquals(equipo["ana"], Salud.lectorSinAna(equipo))
    }

    @Test
    fun con_el_servidor_al_dia_por_los_telefonos_la_pantalla_no_lee_ana_directo() {
        val medido = CaudalActual(
            estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "19:00", valor = 2.83, unidad = "m³/s",
            umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal", origen = "comunidad",
        )
        val latidos = listOf(comunidadAlDia(10, 20), telefonos(5, "false"), ingesta(5, ANA_CAIDA))
        assertFalse(AnaDirecta.necesita(listOf(medido), latidos, AHORA, AHORA))
        // si lo que mandan los telefonos ya es viejo, otra vez la lectura propia
        assertTrue(AnaDirecta.necesita(listOf(medido.copy(hora = "10:00")), latidos, AHORA, AHORA))
    }

    @Test
    fun la_nota_de_fuentes_dice_de_donde_llegan_los_caudales() {
        val nota = "Los caudales de ANA llegan desde teléfonos con la app SIFEC en el Perú: cada lectura se usa solo si llega igual desde al menos dos redes de internet distintas."
        assertEquals(nota, Salud.NOTA_COMUNIDAD)
        assertEquals(nota, Salud.notaCaudalesComunidad(salud(comunidad(30)), null, false))
        assertEquals(nota, Salud.notaCaudalesComunidad(salud(comunidad(30, "\"ana:2026-12-17\"")), hace(300), true))
        // detenido cuando todavia los traia, con ANA atrasada: dice de que telefonos se habla
        val parado = salud(ingesta(18, ANA_CAIDA), comunidad(7 * 60))
        assertEquals(nota, Salud.notaCaudalesComunidad(parado, hace(7 * 60), true))
        assertNull(Salud.notaCaudalesComunidad(parado, hace(7 * 60), false))
        assertNull(Salud.notaCaudalesComunidad(parado, hace(60), true))
        for (s in listOf(salud(relevo(30)), salud(relevo(7 * 60)), salud(ingesta(5)), emptyMap(), null)) {
            assertNull(Salud.notaCaudalesComunidad(s, hace(7 * 60), true))
        }
    }

    @Test
    fun las_estaciones_con_otros_niveles_de_alerta_se_nombran() {
        val s = salud(comunidad(20), telefonosCon(5, "\"umbrales\":[\"Biavo (Biavo)\", 3, \"Pucallpa (Ucayali)\"]"))
        assertEquals(listOf("Biavo (Biavo)", "Pucallpa (Ucayali)"), Salud.umbralesPorRevisar(s))
        val dos = "No sabemos cómo están las estaciones Biavo (río Biavo) y Pucallpa (río Ucayali): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos."
        assertEquals(listOf(Triple("umbrales", dos, false)), fallas(s, null, atrasada = false))
        assertEquals(
            "No sabemos cómo está la estación Biavo (río Biavo): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos.",
            Salud.textoUmbrales(listOf("Biavo (Biavo)")),
        )
        assertEquals(
            "No sabemos cómo están las estaciones A (río a), B y C (río c): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos.",
            Salud.textoUmbrales(listOf("A (a)", "B", "C (c)")),
        )
        // con la tarea vieja, sin la lista o sin su latido: nada
        val nada = listOf(
            salud(comunidad(20), telefonosCon(31, "\"umbrales\":[\"Biavo (Biavo)\"]")), salud(comunidad(20), telefonosCon(5, "\"umbrales\":\"Biavo (Biavo)\"")),
            salud(comunidad(20), telefonosCon(5, "\"otra\":1")), salud(comunidad(20)),
        )
        for (t in nada) assertTrue(Salud.umbralesPorRevisar(t).isEmpty() && fallas(t, null, atrasada = false).isEmpty())
        assertTrue(Salud.umbralesPorRevisar(null).isEmpty())
        // las notas de los rios (mapa y Alertas) siguen con lo suyo: esto va en las fuentes de Inicio
        assertTrue(Salud.notasRiosAna(s, hace(30), null, AHORA).isEmpty())
    }

    @Test
    fun los_textos_no_llevan_tecnicismos() {
        for (t in listOf(Salud.NOTA_COMUNIDAD, Salud.SIN_TELEFONOS, Salud.SIN_TELEFONOS_CORTO, Salud.textoUmbrales(listOf("Biavo (Biavo)")))) {
            assertFalse(t, Regex("relevo|\\bPC\\b|\\bIP\\b|servidor|conexi|umbral", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
    }
}
