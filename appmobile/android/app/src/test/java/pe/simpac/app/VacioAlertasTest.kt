package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.alertas.FuentesRios
import pe.simpac.app.ui.alertas.RevisionRios
import pe.simpac.app.ui.alertas.VacioAlertas

/**
 * Lo que dice Alertas sin alertas oficiales (VacioAlertas, la web: lib/vacioAlertas.js): "Mi zona" mira las estaciones
 * de su departamento (un corte de un solo departamento no da calma), sin latidos la hora de ANA cuenta igual y "no hay
 * avisos" solo se afirma con el lector de avisos de SENAMHI al dia.
 */
class VacioAlertasTest {
    private fun ms(iso: String) = Tiempo.parsearMs(iso)!!

    private fun latido(servicio: String, ts: String, resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    private fun estacion(nombre: String, rio: String, depto: String, fecha: String, hora: String) = CaudalActual(
        estacion = nombre, rio = rio, departamento = depto, fecha = fecha, hora = hora, valor = 10.0, unidad = "m3/s",
        umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal",
    )

    // 18 dic a las 08:00 de Lima: Chosica midio a las 07:00; el Mashcon y San Marcos (Cajamarca), el 17 dic a las 00:00
    private val AHORA = ms("2026-12-18T08:00:00-05:00")
    private val CAUDALES = listOf(
        estacion("Mashcón", "Mashcon", "Cajamarca", "2026-12-17", "00:00"),
        estacion("San Marcos", "Crisnejas", "Cajamarca", "2026-12-17", "00:00"),
        estacion("Chosica", "Rimac", "Lima", "2026-12-18", "07:00"),
    )
    private val LATIDOS_OK = listOf(
        latido("avisos", "2026-12-18T07:50:00-05:00"),
        latido("ingesta", "2026-12-18T07:50:00-05:00"),
        latido("rios", "2026-12-18T07:50:00-05:00"),
    )
    private val FUENTES = FuentesRios(CAUDALES, LATIDOS_OK, AHORA, null)

    @Test
    fun mi_zona_con_sus_estaciones_sin_datos_hace_mas_de_30_h_no_es_calma() {
        // el pais esta al dia (Chosica, hace 1 h): en todo el pais los rios se revisaron
        assertTrue(VacioAlertas.revisionRios(FUENTES, AHORA).revisados)
        // Cajamarca no: sus estaciones no publican desde el 17 dic (32 h), un corte de un solo departamento
        val caj = VacioAlertas.revisionRios(FUENTES, AHORA, "Cajamarca")
        assertFalse(caj.revisados)
        assertEquals(listOf("En Cajamarca, los caudales de ANA no llegan a SIFEC desde el 17 dic."), caj.notas)
        assertEquals("No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 17 dic.", caj.lista)
        val (titulo, texto) = VacioAlertas.textos(true, "Cajamarca", caj, null, avisosConfirmados = true)
        assertEquals("Sin alertas registradas en tu zona", titulo)
        assertEquals(
            "No hay avisos oficiales de SENAMHI vigentes en Cajamarca. No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 17 dic.",
            texto,
        )
        // sobre una lista con alertas, la nota del corte (una vez)
        assertEquals(listOf("En Cajamarca, los caudales de ANA no llegan a SIFEC desde el 17 dic."), VacioAlertas.notasConLista(caj))
        // Lima, con Chosica al dia: revisada
        assertTrue(VacioAlertas.revisionRios(FUENTES, AHORA, "Lima").revisados)
    }

    @Test
    fun un_departamento_sin_rios_de_ana_no_habla_de_un_corte() {
        // el Callao y Pasco no tienen estaciones de ANA con nivel de alerta que SIFEC conozca: no hay alertas de rios posibles
        val callao = VacioAlertas.revisionRios(FUENTES, AHORA, "Callao")
        assertTrue(callao.revisados)
        assertTrue(callao.sinRios)
        assertNull(callao.lista)
        val (titulo, texto) = VacioAlertas.textos(true, "Callao", callao, null, avisosConfirmados = true)
        assertEquals("Sin alertas oficiales en tu zona", titulo)
        assertEquals(
            "No hay alertas ni avisos oficiales vigentes en Callao. SIFEC no tiene ríos con nivel de alerta de ANA en Callao. Si SENAMHI o ANA publican uno, aparecerá aquí.",
            texto,
        )
        // tampoco en un corte largo del pais (todo de hace 2 dias)
        val corte = FuentesRios(CAUDALES.map { it.copy(fecha = "2026-12-16") }, LATIDOS_OK, AHORA, null)
        val pasco = VacioAlertas.revisionRios(corte, AHORA, "Pasco")
        assertTrue(pasco.sinRios)
        assertTrue(pasco.notas.isEmpty())
        // si el historial del departamento no se pudo leer, no se sabe si tiene rios
        assertFalse(VacioAlertas.revisionRios(FUENTES, AHORA, "Pasco", respaldoDeptoLeido = false).revisados)
    }

    @Test
    fun sin_latidos_la_hora_de_ana_cuenta_y_no_se_afirma_que_no_haya_avisos() {
        // 15:00: lo mas nuevo de ANA es de las 07:00 (8 h): atrasada aunque no se sepa quien la lee
        val tarde = ms("2026-12-18T15:00:00-05:00")
        val sinLatidos = FuentesRios(CAUDALES, null, null, null)
        val pais = VacioAlertas.revisionRios(sinLatidos, tarde)
        assertFalse(pais.revisados)
        // sin culpar a nadie: no se sabe si la ingesta anoto una falla
        assertEquals(listOf("No llegan datos nuevos de ANA desde las 07:00."), pais.notas)
        assertFalse(VacioAlertas.avisosConfirmados(null, null, tarde))
        val (titulo, texto) = VacioAlertas.textos(false, "el país", pais, null, VacioAlertas.avisosConfirmados(null, null, tarde))
        assertEquals("Sin alertas registradas en el país", titulo)
        assertEquals(
            "No se ven avisos de SENAMHI en el país, pero SIFEC no puede confirmar que los haya leído en su última revisión: puede haber avisos que no se muestran. " +
                "No llegan datos nuevos de ANA desde las 07:00. SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.",
            texto,
        )
        // con los rios al dia y sin latidos, igual: "no hay avisos" no se afirma
        val temprano = VacioAlertas.textos(false, "el país", VacioAlertas.revisionRios(sinLatidos, AHORA), null, avisosConfirmados = false)
        assertEquals("Sin alertas registradas en el país", temprano.first)
        // con el lector de avisos al dia, si
        assertTrue(VacioAlertas.avisosConfirmados(LATIDOS_OK, AHORA, AHORA))
        assertEquals(
            "Sin alertas oficiales en el país" to "No hay alertas ni avisos oficiales vigentes en el país.",
            VacioAlertas.textos(false, "el país", VacioAlertas.revisionRios(FUENTES, AHORA), null, avisosConfirmados = true),
        )
        // el lector de avisos con una falla: no confirmados
        val caido = listOf(latido("avisos", "2026-12-18T07:50:00-05:00", """{"fallas":["tabla"]}""")) + LATIDOS_OK.drop(1)
        assertFalse(VacioAlertas.avisosConfirmados(caido, AHORA, AHORA))
    }

    @Test
    fun sin_la_fecha_del_historial_del_pais_se_dice_que_fallo_la_consulta() {
        // caudal_actual sin lecturas con nivel de alerta y la consulta del historial del pais fallo sin una fecha de antes:
        // no se sabe desde cuando no llegan (salud.js anaDelPais `error`): nunca "No llegan datos nuevos de ANA"
        val sinFecha = FuentesRios(emptyList(), LATIDOS_OK, AHORA, null, respaldoPaisLeido = false)
        assertEquals(RevisionRios(false, listOf(VacioAlertas.TEXTO_CONSULTA_RIOS)), VacioAlertas.revisionRios(sinFecha, AHORA))
        assertEquals(RevisionRios(false, listOf(VacioAlertas.TEXTO_CONSULTA_RIOS)), VacioAlertas.revisionRios(sinFecha, AHORA, "Cajamarca"))
        // con la fecha leida (o sin ninguna lectura en el historial), lo de siempre
        val leida = VacioAlertas.revisionRios(sinFecha.copy(respaldoPaisMs = AHORA - 40 * 3_600_000L, respaldoPaisLeido = true), AHORA)
        assertFalse(leida.revisados)
        assertFalse(leida.notas.contains(VacioAlertas.TEXTO_CONSULTA_RIOS))
    }

    @Test
    fun sin_la_revision_de_los_rios_no_se_dice_que_no_hay_alertas_de_rios() {
        // los rios del departamento nuevo todavia se revisan (se cambio la zona): ni "no hay alertas" ni "sin alertas
        // oficiales" (la web: vacioAlertas, "Revisando los ríos…"); de los avisos, lo que se sabe
        assertEquals(
            "Revisando los ríos…" to "No hay avisos oficiales de SENAMHI vigentes en Piura.",
            VacioAlertas.textos(true, "Piura", null, null, avisosConfirmados = true),
        )
        val (titulo, texto) = VacioAlertas.textos(true, "Piura", null, "SIFEC no pudo leer los avisos de SENAMHI desde las 08:00.", avisosConfirmados = false)
        assertEquals("Revisando los ríos…", titulo)
        assertEquals("SIFEC no pudo leer los avisos de SENAMHI desde las 08:00.", texto)
    }
}
