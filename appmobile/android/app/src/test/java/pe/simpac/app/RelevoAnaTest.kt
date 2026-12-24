package pe.simpac.app

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.EnvioAna
import pe.simpac.app.dominio.RelevoAna

/**
 * Las reglas del relevo comunitario de ANA (dominio/RelevoAna.kt): lo que se manda, con las copias reales del reporte, y
 * cuando toca, con el contrato del servidor (la cabecera de la migracion 20261222220000_relevo_ana_comunidad.sql y el
 * docstring de backend/ingesta/relevo_comunidad.py).
 */
class RelevoAnaTest {
    private companion object {
        const val MIN = 60_000L
        val HOY: LocalDate = CopiasAna.HOY
        val AYER: LocalDate = CopiasAna.AYER
        val AHORA: Long = CopiasAna.AHORA

        /** Las claves de una fila en supabase/pruebas/relevo_ana.sql, en su orden. */
        val CLAVES = listOf(
            "ESTACION", "RIO", "DEPARTAMENTO", "PROVINCIA", "DISTRITO", "OPERADOR", "VALOR", "UNIDADMEDIDA", "UALERTA",
            "UEMERGENCIA", "TENDENCIA", "HORA", "LATITUD", "LONGITUD", "IDESTACION",
        )
    }

    /** Un intento de mandar el reporte de `fecha` hace `min` minutos. */
    private fun hace(min: Long, fecha: LocalDate = HOY, ok: Boolean = true) = EnvioAna(fecha.toString(), AHORA - min * MIN, ok)

    private fun latido(servicio: String, haceMin: Long, resumen: String): Latido =
        Latido(servicio, java.time.Instant.ofEpochMilli(AHORA - haceMin * MIN).toString(), Json.parseToJsonElement(resumen))

    // ---- lo que se manda ----

    @Test
    fun una_fila_va_exactamente_como_la_espera_el_servidor() {
        // la primera fila real del reporte del 22 dic: la misma de supabase/pruebas/relevo_ana.sql ('palmales')
        val palmales = CopiasAna.filas(HOY).first()
        assertEquals(
            """{"p_fecha":"2026-12-22","p_filas":[{"ESTACION":"Palmales","RIO":"Zarumilla","DEPARTAMENTO":"Tumbes",""" +
                """"PROVINCIA":"Zarumilla","DISTRITO":"Matapalo","OPERADOR":"PEBPT","VALOR":"     61.85","UNIDADMEDIDA":"m³/s",""" +
                """"UALERTA":"    600.00","UEMERGENCIA":"    800.00","TENDENCIA":"Descendente","HORA":"08:00",""" +
                """"LATITUD":" -3.652913","LONGITUD":"-80.187063","IDESTACION":6262}],"p_version":"2.3"}""",
            RelevoAna.cuerpo(HOY, listOf(palmales), "2.3"),
        )
    }

    @Test
    fun el_reporte_entero_va_con_los_valores_tal_como_vinieron_de_ana() {
        for ((fecha, cuantas) in listOf(AYER to 142, HOY to 129)) {
            val filas = CopiasAna.filas(fecha)
            val texto = RelevoAna.cuerpo(fecha, filas, "2.3")
            val cuerpo = Json.parseToJsonElement(texto).jsonObject
            // nada mas que esto: ni la zona, ni la ubicacion, ni un identificador del telefono
            assertEquals(listOf("p_fecha", "p_filas", "p_version"), cuerpo.keys.toList())
            assertEquals(JsonPrimitive(fecha.toString()), cuerpo["p_fecha"])
            assertEquals(JsonPrimitive("2.3"), cuerpo["p_version"])
            val mandadas = cuerpo.getValue("p_filas").jsonArray
            assertEquals(cuantas, mandadas.size)
            mandadas.forEachIndexed { i, f ->
                assertEquals(CLAVES, f.jsonObject.keys.toList())
                // el mismo valor JSON (texto con sus espacios, numero como numero): sin convertir ni recortar nada
                for (k in CLAVES) assertEquals("${filas[i]["ESTACION"]} $k", filas[i][k], f.jsonObject[k])
            }
            // los limites de la funcion: a lo mas 200 filas y 100 kB
            assertTrue(mandadas.size <= 200)
            assertTrue(texto.toByteArray(Charsets.UTF_8).size < 100 * 1024)
        }
        // de verdad hay espacios que se conservan
        assertTrue(RelevoAna.cuerpo(HOY, CopiasAna.filas(HOY), "2.3").contains("\"VALOR\":\"     61.85\""))
    }

    @Test
    fun el_reporte_vacio_de_la_madrugada_va_como_lista_vacia() {
        val hoy = LocalDate.of(2026, 12, 23)
        assertEquals("""{"p_fecha":"2026-12-23","p_filas":[],"p_version":"2.3"}""", RelevoAna.cuerpo(hoy, AnaDirecta.filas("[]"), "2.3"))
        assertEquals("""{"p_fecha":"2026-12-23","p_filas":[],"p_version":"2.3"}""", RelevoAna.cuerpo(hoy, AnaDirecta.filas("""{"d":[]}"""), "2.3"))
    }

    @Test
    fun lo_que_ana_no_trae_no_se_inventa_y_un_nulo_sigue_siendo_nulo() {
        val fila = Json.parseToJsonElement("""{"__type":"x","ESTACION":" Santa Rosa ","VALOR":null,"HORA":"7:00","ALA":"Tumbes"}""") as JsonObject
        assertEquals(
            """{"p_fecha":"2026-12-22","p_filas":[{"ESTACION":" Santa Rosa ","VALOR":null,"HORA":"7:00"}],"p_version":"2.3"}""",
            RelevoAna.cuerpo(HOY, listOf(fila), "2.3"),
        )
    }

    @Test
    fun la_lectura_directa_conserva_las_filas_crudas_y_la_de_las_pantallas_no_las_carga() {
        val r = CopiasAna.reporte(HOY)
        assertEquals(CopiasAna.filas(HOY), r.crudas)
        assertEquals(r.caudales.size, r.crudas.size)
        // Inicio, el mapa y Alertas guardan la lectura unida: sin el JSON de las filas
        val l = CopiasAna.lectura()
        assertTrue(l.hoy.crudas.isEmpty() && l.ayer.crudas.isEmpty())
        assertEquals(129, l.hoy.caudales.size)
    }

    @Test
    fun solo_un_ok_true_del_servidor_cuenta_como_aceptado() {
        for (si in listOf("""{"ok": true, "nuevos": 129}""", """{"ok": true, "nuevos": 0}""", """{"ok": true, "repetido": true}""")) {
            assertTrue(si, RelevoAna.aceptado(si))
        }
        for (no in listOf(
            """{"ok": false, "motivo": "limite"}""", """{"ok": false, "motivo": "fuera_del_peru"}""", """{"ok": "true"}""", """{"ok": 1}""",
            """{"ok": null}""", "{}", "[]", """[{"ok": true}]""", "true", "null", "", "<html>ok</html>", """{"ok": true""",
        )) assertFalse(no, RelevoAna.aceptado(no))
    }

    // ---- cuando toca ----

    @Test
    fun el_de_hoy_toca_al_abrir_no_antes_de_50_min_y_si_a_la_hora() {
        assertEquals(0L, RelevoAna.faltaParaHoy(emptyList(), HOY, AHORA))
        // recien mandado: a la hora
        assertEquals(60 * MIN, RelevoAna.faltaParaHoy(listOf(hace(0)), HOY, AHORA))
        assertEquals(11 * MIN, RelevoAna.faltaParaHoy(listOf(hace(49)), HOY, AHORA))
        assertEquals(0L, RelevoAna.faltaParaHoy(listOf(hace(50)), HOY, AHORA))
        assertEquals(0L, RelevoAna.faltaParaHoy(listOf(hace(60)), HOY, AHORA))
        // el de ayer no cuenta para el de hoy
        assertEquals(0L, RelevoAna.faltaParaHoy(listOf(hace(5, AYER)), HOY, AHORA))
        // manda el ultimo intento de esa fecha
        assertEquals(50 * MIN, RelevoAna.faltaParaHoy(listOf(hace(10), hace(75)), HOY, AHORA))
    }

    @Test
    fun un_envio_que_no_llego_no_se_repite_en_esa_hora() {
        assertEquals(10 * MIN, RelevoAna.faltaParaHoy(listOf(hace(50, ok = false)), HOY, AHORA))
        assertEquals(1 * MIN, RelevoAna.faltaParaHoy(listOf(hace(59, ok = false)), HOY, AHORA))
        assertEquals(0L, RelevoAna.faltaParaHoy(listOf(hace(60, ok = false)), HOY, AHORA))
        assertFalse(RelevoAna.tocaAyer(listOf(hace(59, AYER, ok = false)), AYER, hoyVacio = true, ahoraMs = AHORA))
        assertTrue(RelevoAna.tocaAyer(listOf(hace(60, AYER, ok = false)), AYER, hoyVacio = false, ahoraMs = AHORA))
    }

    @Test
    fun el_de_ayer_toca_cada_6_horas_o_con_el_de_hoy_vacio() {
        assertTrue(RelevoAna.tocaAyer(emptyList(), AYER, hoyVacio = false, ahoraMs = AHORA))
        // el de hoy no cuenta para el de ayer
        assertTrue(RelevoAna.tocaAyer(listOf(hace(1, HOY)), AYER, hoyVacio = false, ahoraMs = AHORA))
        assertFalse(RelevoAna.tocaAyer(listOf(hace(60, AYER)), AYER, hoyVacio = false, ahoraMs = AHORA))
        assertFalse(RelevoAna.tocaAyer(listOf(hace(359, AYER)), AYER, hoyVacio = false, ahoraMs = AHORA))
        assertTrue(RelevoAna.tocaAyer(listOf(hace(360, AYER)), AYER, hoyVacio = false, ahoraMs = AHORA))
        // de madrugada, con el de hoy vacio, va antes de cada "[]" (no antes de 50 min del ultimo de esa fecha)
        assertFalse(RelevoAna.tocaAyer(listOf(hace(49, AYER)), AYER, hoyVacio = true, ahoraMs = AHORA))
        assertTrue(RelevoAna.tocaAyer(listOf(hace(50, AYER)), AYER, hoyVacio = true, ahoraMs = AHORA))
        // un intento que no llego no cuenta como mandado en las ultimas 6 h
        assertTrue(RelevoAna.tocaAyer(listOf(hace(120, AYER, ok = false)), AYER, hoyVacio = false, ahoraMs = AHORA))
        assertFalse(RelevoAna.tocaAyer(listOf(hace(70, AYER, ok = false), hace(130, AYER)), AYER, hoyVacio = false, ahoraMs = AHORA))
    }

    @Test
    fun a_lo_mas_6_envios_por_hora_de_cualquier_fecha() {
        val cinco = listOf(hace(55, AYER), hace(50, AYER), hace(40, AYER), hace(30, AYER, ok = false), hace(20, AYER))
        assertEquals(0L, RelevoAna.faltaPorTope(cinco, AHORA))
        val seis = cinco + hace(10, AYER)
        // el mas viejo de la hora sale a los 5 min
        assertEquals(5 * MIN, RelevoAna.faltaPorTope(seis, AHORA))
        assertEquals(5 * MIN, RelevoAna.faltaParaHoy(seis, HOY, AHORA))
        assertEquals(0L, RelevoAna.faltaPorTope(seis, AHORA + 5 * MIN))
        // los de hace una hora o mas ya no cuentan
        assertEquals(0L, RelevoAna.faltaPorTope(cinco + hace(60, AYER) + hace(90, AYER), AHORA))
    }

    // ---- ANA directo al dia en el servidor (relevo_comunidad.py _salto) ----

    @Test
    fun solo_ana_directo_al_dia_apaga_el_relevo() {
        fun alDia(vararg l: Latido) = RelevoAna.anaDirectaAlDia(l.toList(), AHORA)
        // sin latidos (o sin poder leerlos) no se sabe: el relevo sigue
        assertFalse(RelevoAna.anaDirectaAlDia(null, AHORA))
        assertFalse(alDia())
        // el relevo 'ana' que lee ANA directo: con caudal, sin fallas y de los ultimos 90 min
        assertTrue(alDia(latido("ana", 30, """{"caudal": 142, "fallas": []}""")))
        assertTrue(alDia(latido("ana", 90, """{"caudal": 142, "fallas": []}""")))
        assertFalse(alDia(latido("ana", 91, """{"caudal": 142, "fallas": []}""")))
        assertFalse(alDia(latido("ana", 30, """{"caudal": 142, "fallas": ["ana:2026-12-22"]}""")))
        assertFalse(alDia(latido("ana", 30, """{"caudal": 142}""")))
        assertFalse(alDia(latido("ana", 30, """{"caudal": 142, "fallas": null}""")))
        assertFalse(alDia(latido("ana", 30, """{"caudal": null, "fallas": []}""")))
        assertFalse(alDia(latido("ana", 30, """{"fallas": []}""")))
        // el que escribe la tarea de los telefonos nunca lo apaga, aunque este al dia
        assertFalse(alDia(latido("ana", 5, """{"caudal": 138, "fallas": [], "fuente": "comunidad", "al_dia_en": "2026-12-22T21:05:00-05:00"}""")))
        // la ingesta que leyo ANA directo, con fallas o sin ellas
        assertTrue(alDia(latido("ingesta", 90, """{"caudal": 142, "fallas": []}""")))
        assertTrue(alDia(latido("ingesta", 20, """{"caudal": 142, "fallas": ["ana:2026-12-22", "senamhi:lluvia"]}""")))
        assertFalse(alDia(latido("ingesta", 91, """{"caudal": 142, "fallas": []}""")))
        // la de Railway, que no llega a ANA, no trae caudal
        assertFalse(alDia(latido("ingesta", 20, """{"caudal": null, "fallas": ["ana:timeout"]}""")))
        assertFalse(alDia(latido("ingesta", 20, """{"fallas": ["ana:timeout"]}""")))
        // las demas tareas no dicen nada de ANA
        assertFalse(alDia(latido("ana_comunidad", 5, """{"caudal": 138, "fallas": []}""")))
        // con el de los telefonos y la ingesta que si la leyo: directo al dia
        assertTrue(
            alDia(
                latido("ana", 5, """{"caudal": 138, "fallas": [], "fuente": "comunidad"}"""),
                latido("ingesta", 20, """{"caudal": 142, "fallas": []}"""),
            ),
        )
        assertFalse(alDia(Latido("ingesta", null, Json.parseToJsonElement("""{"caudal": 142}""")), Latido("ana", "ayer", null)))
    }

    // ---- lo que se guarda en disco ----

    @Test
    fun el_registro_de_envios_se_guarda_y_se_lee_igual() {
        val lista = listOf(hace(70, AYER), hace(69), hace(9, ok = false))
        assertEquals(lista, RelevoAna.leerRegistro(RelevoAna.escribirRegistro(lista), AHORA))
        // nada guardado o ilegible: como si nunca se hubiera mandado
        for (t in listOf(null, "", "   ", "{}", "[{\"fecha\":1}]", "<html>")) assertEquals(emptyList<EnvioAna>(), RelevoAna.leerRegistro(t, AHORA))
        // los de hace 6 h o mas ya no deciden nada; uno "del futuro" (se cambio la hora del telefono) no puede apagar el relevo
        val conViejos = listOf(hace(360), hace(359), hace(-5))
        assertEquals(listOf(hace(359)), RelevoAna.leerRegistro(RelevoAna.escribirRegistro(conViejos), AHORA))
    }
}
