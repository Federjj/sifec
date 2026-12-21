package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.EstadoLector
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo

/**
 * La salud de los lectores de SIFEC a partir de sus latidos (puerto de frontend/src/lib/salud.js): si leyeron en su
 * ultima vuelta, desde cuando fallan, si ANA dejo de enviar datos y como se dice.
 */
class SaludTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!

    private fun latido(servicio: String, ts: String?, resumen: String? = """{"fallas":[]}""") =
        Latido(servicio, ts, resumen?.let { JsonSifec.parseToJsonElement(it) })

    @Test
    fun un_latido_al_dia_y_sin_fallas_esta_bien() {
        val s = Salud.deLatidos(listOf(latido("avisos", "2026-12-18T14:50:00-05:00")), AHORA).getValue("avisos")
        assertTrue(s.ok)
        assertFalse(s.viejo)
        assertNull(s.desdeMs)
        assertEquals(EstadoLector.OK, Salud.estadoLector(mapOf("avisos" to s), "avisos"))
        assertFalse(Salud.lectorSinConfirmar(mapOf("avisos" to s), "avisos"))
    }

    @Test
    fun una_falla_critica_dice_desde_cuando_y_una_menor_no_es_falla_del_lector() {
        // el 18 de diciembre: la tabla de avisos de SENAMHI no se pudo leer desde las 08:00
        val salud = Salud.deLatidos(
            listOf(latido("avisos", "2026-12-18T14:50:00-05:00", """{"fallas":["tabla"],"fallando_desde":"2026-12-18T08:00:00-05:00"}""")),
            AHORA,
        )
        val s = salud.getValue("avisos")
        assertFalse(s.ok)
        assertEquals(listOf("tabla"), s.fallas)
        assertEquals(Tiempo.parsearMs("2026-12-18T08:00:00-05:00"), s.desdeMs)
        assertTrue(Salud.lectorFalla(salud, "avisos"))
        assertEquals(EstadoLector.FALLA, Salud.estadoLector(salud, "avisos"))
        assertEquals(
            "SIFEC no pudo leer los avisos de SENAMHI desde las 08:00: puede haber avisos nuevos que no se muestran.",
            Salud.textoFalla(salud, "avisos", AHORA),
        )
        assertEquals("avisos de SENAMHI sin leer desde las 08:00", Salud.textoFallaCorto(salud, "avisos", AHORA))

        // un PDF que no se pudo leer no es la tabla: el lector leyo lo principal (pero ok es false)
        val menor = Salud.deLatidos(listOf(latido("avisos", "2026-12-18T14:50:00-05:00", """{"fallas":["pdf"]}""")), AHORA)
        assertFalse(menor.getValue("avisos").ok)
        assertFalse(Salud.lectorFalla(menor, "avisos"))
        assertEquals(EstadoLector.OK, Salud.estadoLector(menor, "avisos"))
        assertNull(Salud.textoFalla(menor, "avisos", AHORA))
        // 'migracion' (falta la tabla) tambien es critica, como en titular.py
        val migracion = Salud.deLatidos(listOf(latido("rios", "2026-12-18T14:50:00-05:00", """{"fallas":["migracion"]}""")), AHORA)
        assertTrue(Salud.lectorFalla(migracion, "rios"))
        assertEquals(
            "SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión (hoy 14:50): puede haber avisos de crecida que no se muestran.",
            Salud.textoFalla(migracion, "rios", AHORA),
        )
    }

    @Test
    fun un_latido_de_mas_de_tres_vueltas_es_una_tarea_detenida() {
        // avisos corre cada 60 min: a las 15:00, un latido de las 10:00 tiene 5 h
        val salud = Salud.deLatidos(listOf(latido("avisos", "2026-12-18T10:00:00-05:00")), AHORA)
        val s = salud.getValue("avisos")
        assertTrue(s.viejo)
        assertEquals(Tiempo.parsearMs("2026-12-18T10:00:00-05:00"), s.desdeMs)   // sin fallando_desde: su ultima vuelta
        assertTrue(Salud.lectorFalla(salud, "avisos"))
        assertEquals("SIFEC no revisa los avisos de SENAMHI desde las 10:00: puede haber avisos nuevos que no se muestran.", Salud.textoFalla(salud, "avisos", AHORA))
        assertEquals("avisos de SENAMHI sin revisar desde las 10:00", Salud.textoFallaCorto(salud, "avisos", AHORA))
        // dos vueltas y media no es viejo
        assertFalse(Salud.deLatidos(listOf(latido("avisos", "2026-12-18T12:30:00-05:00")), AHORA).getValue("avisos").viejo)
        // sin hora no se puede decir que corrio
        assertTrue(Salud.deLatidos(listOf(latido("avisos", null)), AHORA).getValue("avisos").viejo)
        // nowcast corre cada 10 min: 40 min sin latido ya es viejo
        assertTrue(Salud.deLatidos(listOf(latido("nowcast", "2026-12-18T14:20:00-05:00")), AHORA).getValue("nowcast").viejo)
    }

    @Test
    fun fallando_desde_puede_venir_por_parte_y_se_toma_la_mas_vieja() {
        val salud = Salud.deLatidos(
            listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"],"fallando_desde":{"ana":"2026-12-02T09:00:00-05:00","senamhi":"2026-12-17T10:00:00-05:00"}}""")),
            AHORA,
        )
        assertEquals(Tiempo.parsearMs("2026-12-02T09:00:00-05:00"), salud.getValue("ingesta").desdeMs)
        // una falla de ANA no es falla del lector (la ingesta no tiene fallas criticas): eso lo dice anaAtrasada
        assertFalse(Salud.lectorFalla(salud, "ingesta"))
        assertNull(Salud.textoFallaCorto(salud, "ingesta", AHORA))
        // en lista, igual: la mas vieja
        val lista = Salud.deLatidos(
            listOf(latido("avisos", "2026-12-18T14:50:00-05:00", """{"fallas":["tabla"],"fallando_desde":["2026-12-18T09:00:00-05:00","2026-12-18T07:30:00-05:00"]}""")),
            AHORA,
        )
        assertEquals(Tiempo.parsearMs("2026-12-18T07:30:00-05:00"), lista.getValue("avisos").desdeMs)
        // la ingesta detenida si se dice
        val detenida = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T09:00:00-05:00")), AHORA)
        assertEquals("ríos de ANA sin revisar desde las 09:00", Salud.textoFallaCorto(detenida, "ingesta", AHORA))
        assertEquals("SIFEC no revisa los ríos de ANA desde las 09:00.", Salud.textoFalla(detenida, "ingesta", AHORA))
    }

    @Test
    fun sin_latido_no_se_afirma_nada() {
        assertFalse(Salud.lectorFalla(null, "avisos"))
        assertEquals(EstadoLector.DESCONOCIDO, Salud.estadoLector(null, "avisos"))
        assertTrue(Salud.lectorSinConfirmar(emptyMap(), "avisos"))
        assertFalse(Salud.anaAtrasada(null, null, AHORA))
        assertTrue(Salud.deLatidos(null, AHORA).isEmpty())
    }

    @Test
    fun ana_atrasada_con_la_falla_de_la_ingesta_y_sin_lecturas_recientes() {
        val falla = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"]}""")), AHORA)
        val ok = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00")), AHORA)
        val hace8h = Tiempo.parsearMs("2026-12-18T07:00:00-05:00")
        val hace1h = Tiempo.parsearMs("2026-12-18T14:00:00-05:00")
        assertTrue(Salud.anaAtrasada(falla, hace8h, AHORA))
        assertTrue(Salud.anaAtrasada(falla, null, AHORA))        // caudal_actual vacia (2 al 17 de diciembre)
        assertFalse(Salud.anaAtrasada(falla, hace1h, AHORA))     // una lectura reciente desmiente la falla
        assertFalse(Salud.anaAtrasada(ok, hace8h, AHORA))        // sin falla de ANA, un dato viejo es de la estacion
        // la ingesta detenida tambien cuenta
        val detenida = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T09:00:00-05:00")), AHORA)
        assertTrue(Salud.anaAtrasada(detenida, hace8h, AHORA))
    }

    @Test
    fun la_lectura_mas_nueva_del_pais() {
        val c = CaudalActual(estacion = "A", fecha = "2026-12-18", hora = "09:00", valor = 1.0)
        val sinValor = CaudalActual(estacion = "B", fecha = "2026-12-18", hora = "14:00", valor = null)
        assertEquals(Tiempo.parsearMs("2026-12-18T09:00:00-05:00"), Salud.ultimaLecturaPais(listOf(c, sinValor)))
        assertNull(Salud.ultimaLecturaPais(emptyList()))
        assertNull(Salud.ultimaLecturaPais(null))
    }

    @Test
    fun un_momento_dicho_dentro_de_una_frase() {
        assertEquals("las 08:00", Tiempo.momentoFrase(Tiempo.parsearMs("2026-12-18T08:00:00-05:00")!!, AHORA))
        assertEquals("la 01:05", Tiempo.momentoFrase(Tiempo.parsearMs("2026-12-18T01:05:00-05:00")!!, AHORA))
        assertEquals("ayer a las 18:09", Tiempo.momentoFrase(Tiempo.parsearMs("2026-12-17T18:09:00-05:00")!!, AHORA))
        assertEquals("el 1 dic", Tiempo.momentoFrase(Tiempo.parsearMs("2026-12-01T10:00:00-05:00")!!, AHORA))
        assertEquals("el 28 set 2025", Tiempo.momentoFrase(Tiempo.parsearMs("2025-09-28T10:00:00-05:00")!!, AHORA))
        assertEquals("desde ayer a la 01:30", Tiempo.desdeCuando(Tiempo.parsearMs("2026-12-17T01:30:00-05:00")!!, AHORA))
    }
}
