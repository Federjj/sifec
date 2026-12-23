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

    @Test
    fun el_nowcasting_corre_cada_5_minutos() {
        // backend/tareas.py intervalo_s=300 y salud.js CADENCIA_MIN.nowcast: 5 (SENAMHI lo publica cada 10)
        assertEquals(5, Salud.CADENCIA_MIN["nowcast"])
        // tres vueltas sin llegar (15 min) es un latido viejo
        assertFalse(Salud.deLatidos(listOf(latido("nowcast", "2026-12-18T14:46:00-05:00")), AHORA).getValue("nowcast").viejo)
        assertTrue(Salud.deLatidos(listOf(latido("nowcast", "2026-12-18T14:44:00-05:00")), AHORA).getValue("nowcast").viejo)
    }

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
        // sin latido de quien lee ANA no se culpa a nadie (lectorSinAna null), pero la hora cuenta igual: sin ninguna
        // lectura, ANA esta atrasada (la web y titular.py: solo la hora)
        assertNull(Salud.lectorSinAna(null))
        assertTrue(Salud.anaAtrasada(null, AHORA))
        assertTrue(Salud.deLatidos(null, AHORA).isEmpty())
    }

    @Test
    fun ana_atrasada_solo_por_la_hora_y_el_latido_solo_elige_a_quien_se_culpa() {
        // como titular.py ana_caida y la web (lib/salud.js anaAtrasada): la lectura mas nueva del pais con mas de 3 h. El
        // latido no decide: sin el, una lectura de hace 7 h seguia valiendo 30 h y daba la calma
        val hace8h = Tiempo.parsearMs("2026-12-18T07:00:00-05:00")
        val hace3h5 = Tiempo.parsearMs("2026-12-18T11:55:00-05:00")
        val hace2h50 = Tiempo.parsearMs("2026-12-18T12:10:00-05:00")
        val hace1h = Tiempo.parsearMs("2026-12-18T14:00:00-05:00")
        assertTrue(Salud.anaAtrasada(hace8h, AHORA))
        assertTrue(Salud.anaAtrasada(null, AHORA))        // caudal_actual vacia (2 al 17 de diciembre)
        assertFalse(Salud.anaAtrasada(hace1h, AHORA))     // una lectura reciente
        assertTrue(Salud.anaAtrasada(hace3h5, AHORA))     // la edad exacta: 3 h 5 min ya es mas de 3 h
        assertFalse(Salud.anaAtrasada(hace2h50, AHORA))
        // quien anoto que ANA no respondio: la ingesta al dia con una falla "ana:..."
        val falla = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"]}""")), AHORA)
        assertEquals("ingesta", Salud.lectorSinAna(falla)?.servicio)
        // la ingesta leyo ANA sin fallas: nadie la culpa (los textos dicen "no llegan datos nuevos de ANA")
        assertNull(Salud.lectorSinAna(Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00")), AHORA)))
        // la ingesta detenida no cuenta como quien la lee
        assertNull(Salud.lectorSinAna(Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T09:00:00-05:00", """{"fallas":["ana:timeout"]}""")), AHORA)))
        // el relevo al dia la leyo sin fallas: aunque la ingesta lo anote, no se culpa a ANA
        val relevoLee = Salud.deLatidos(
            listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"]}"""), latido("ana", "2026-12-18T14:30:00-05:00")),
            AHORA,
        )
        assertNull(Salud.lectorSinAna(relevoLee))
        // sin latido de la ingesta ni del relevo: nadie
        assertNull(Salud.lectorSinAna(Salud.deLatidos(listOf(latido("avisos", "2026-12-18T14:50:00-05:00")), AHORA)))
    }

    @Test
    fun la_lectura_mas_nueva_del_pais_solo_de_estaciones_con_nivel_de_alerta() {
        val c = CaudalActual(estacion = "A", fecha = "2026-12-18", hora = "09:00", valor = 1.0, umbral_alerta = 10.0)
        val sinValor = CaudalActual(estacion = "B", fecha = "2026-12-18", hora = "14:00", valor = null, umbral_alerta = 10.0)
        // una estacion sin nivel de alerta, medida hace 1 h, no dice que lleguen las que usa el semaforo (titular.py SQL_ANA)
        val sinUmbral = CaudalActual(estacion = "C", fecha = "2026-12-18", hora = "14:00", valor = 3.0)
        assertEquals(Tiempo.parsearMs("2026-12-18T09:00:00-05:00"), Salud.ultimaLecturaPais(listOf(c, sinValor, sinUmbral)))
        assertNull(Salud.ultimaLecturaPais(listOf(sinUmbral)))
        assertNull(Salud.ultimaLecturaPais(emptyList()))
        assertNull(Salud.ultimaLecturaPais(null))
        // caudal_actual sin ninguna con nivel de alerta: la ultima del historial (lectura_caudal), si es anterior a todo
        val respaldo = Tiempo.parsearMs("2026-12-17T08:00:00-05:00")!!
        assertEquals(respaldo, Salud.ultimaLecturaPais(emptyList(), respaldo))
        assertEquals(respaldo, Salud.ultimaLecturaPais(null, respaldo))
        // un respaldo no anterior a lo de caudal_actual seria de una estacion sin nivel de alerta: no se usa
        assertNull(Salud.ultimaLecturaPais(listOf(sinUmbral), Tiempo.parsearMs("2026-12-18T14:00:00-05:00")))
        assertEquals(respaldo, Salud.ultimaLecturaPais(listOf(sinUmbral), respaldo))
        // con alguna con nivel de alerta, el respaldo no hace falta
        assertEquals(Tiempo.parsearMs("2026-12-18T09:00:00-05:00"), Salud.ultimaLecturaPais(listOf(c), respaldo))
        assertTrue(Salud.sinLecturaConUmbral(listOf(sinUmbral, sinValor)))
        assertFalse(Salud.sinLecturaConUmbral(listOf(c)))
        assertTrue(Salud.sinLecturaConUmbral(listOf(c.copy(departamento = "Lima")), "Cajamarca"))
        assertFalse(Salud.sinLecturaConUmbral(listOf(c.copy(departamento = "Lima")), "Lima"))
        // cuando llego la lectura mas nueva a SIFEC (ts_captura), solo de estaciones con nivel de alerta
        assertEquals(
            Tiempo.parsearMs("2026-12-18T09:30:00-05:00"),
            Salud.capturaMasNueva(listOf(c.copy(ts_captura = "2026-12-18T14:30:00Z"), sinUmbral.copy(ts_captura = "2026-12-18T19:00:00Z"))),
        )
        assertNull(Salud.capturaMasNueva(listOf(c)))
    }

    @Test
    fun el_relevo_de_ana_al_dia_detenido_o_dejado_de_usar() {
        // el relevo de ANA (latido 'ana') esta viejo pasadas 2 h, no 3 vueltas
        val alDia = Salud.deLatidos(listOf(latido("ana", "2026-12-18T13:30:00-05:00")), AHORA)
        assertFalse(alDia.getValue("ana").viejo)
        assertTrue(Salud.relevoAlDia(alDia))
        val parado = Salud.deLatidos(listOf(latido("ana", "2026-12-18T12:30:00-05:00")), AHORA)
        assertTrue(parado.getValue("ana").viejo)
        assertFalse(Salud.relevoAlDia(parado))
        assertFalse(Salud.relevoAlDia(null))
        // detenido cuando todavia era el que leia: su ultima vuelta no es mas de 2 h anterior a lo ultimo que llego de ANA
        assertTrue(Salud.relevoDetenido(parado, Tiempo.parsearMs("2026-12-18T12:00:00-05:00")))
        assertTrue(Salud.relevoDetenido(parado, null))
        // dejado de usar hace tiempo (lo ultimo de ANA llego por otro lado despues): no cuenta
        assertFalse(Salud.relevoDetenido(parado, Tiempo.parsearMs("2026-12-18T14:45:00-05:00")))
        assertFalse(Salud.relevoDetenido(alDia, null))
        assertFalse(Salud.relevoDetenido(null, null))
        assertTrue("ana" in Salud.SERVICIOS)
    }

    @Test
    fun el_corte_largo_de_ana_se_dice_con_una_sola_fecha() {
        // el 22 dic: la lectura de ANA mas nueva del pais es del 19 dic, la ingesta corre y anota que ANA no responde
        val ahora = Tiempo.parsearMs("2026-12-22T04:40:00-05:00")!!
        val ultima = Tiempo.parsearMs("2026-12-19T00:00:00-05:00")!!
        val salud = Salud.deLatidos(listOf(latido("ingesta", "2026-12-22T04:34:56-05:00", """{"fallas":["ana:2026-12-21","ana:2026-12-22"]}""")), ahora)
        assertTrue(Salud.anaCorteLargo(ultima, ahora))
        assertFalse(Salud.anaCorteLargo(null, ahora))                               // sin fecha no se sabe desde cuando
        assertFalse(Salud.anaCorteLargo(Tiempo.parsearMs("2026-12-21T00:00:00-05:00"), ahora))   // 28 h: todavia no
        val atrasada = Salud.anaAtrasada(ultima, ahora)
        assertTrue(atrasada)
        assertTrue(Salud.anaEnCorteLargo(salud, ultima, null, atrasada, ahora))
        assertEquals("Los caudales de ANA no llegan a SIFEC desde el 19 dic.", Salud.textoCorteLargo(ultima, ahora))
        assertEquals("los caudales de ANA no llegan a SIFEC desde el 19 dic", Salud.caudalesNoLlegan(ultima, ahora))
        assertEquals("los caudales de ANA no llegan a SIFEC", Salud.caudalesNoLlegan(null, ahora))
        // la falla de ANA en un corte largo: el mismo texto, sin culpar a ANA
        val fallas = Salud.fallasAna(salud, ultima, null, atrasada, ahora)
        assertEquals(listOf("ana"), fallas.map { it.codigo })
        assertEquals("Los caudales de ANA no llegan a SIFEC desde el 19 dic.", fallas.single().texto)
        assertTrue(fallas.single().larga)
        assertEquals(listOf("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), Salud.notasRiosAna(salud, ultima, null, ahora))
        // los textos que ya lo dicen (la web y el servidor): la nota no se repite
        assertTrue(Salud.diceCorteAna("No sabemos cómo están los ríos de Junín: los caudales de ANA no llegan a SIFEC desde el 19 dic."))
        assertTrue(Salud.diceCorteAna("Sin datos de Cajamarca: ríos sin datos de ANA desde el 19 dic"))
        assertTrue(Salud.diceCorteAna("En Cajamarca: ANA no envía mediciones de sus ríos."))
        assertFalse(Salud.diceCorteAna("Tranquilo en Lima: no hay alertas de ríos."))
        assertFalse(Salud.diceCorteAna(null))
        // con el relevo de ANA detenido cuando la leia, la falla es de SIFEC: no es un corte largo
        val conRelevo = Salud.deLatidos(
            listOf(latido("ingesta", "2026-12-22T04:34:56-05:00"), latido("ana", "2026-12-19T01:00:00-05:00")),
            ahora,
        )
        assertFalse(Salud.anaEnCorteLargo(conRelevo, ultima, null, true, ahora))
        val relevo = Salud.fallasAna(conRelevo, ultima, Tiempo.parsearMs("2026-12-19T00:30:00-05:00"), true, ahora)
        assertEquals(listOf("relevo"), relevo.map { it.codigo })
        assertEquals("SIFEC no actualiza los ríos de ANA desde el 19 dic.", relevo.single().texto)
    }

    @Test
    fun las_fallas_de_ana_dicen_de_quien_es() {
        val hace8h = Tiempo.parsearMs("2026-12-18T07:00:00-05:00")
        // ANA no respondio a la ingesta (corte corto): la medicion mas nueva y de cuando es
        val falla = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"]}""")), AHORA)
        assertEquals(
            listOf("ANA no respondió en la última actualización: la medición más nueva de sus ríos es de las 07:00."),
            Salud.fallasAna(falla, hace8h, null, true, AHORA).map { it.texto },
        )
        // la ingesta leyo ANA sin fallas y no llego nada nuevo: nadie anoto falla; las notas lo dicen sin culpar
        val ok = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T14:50:00-05:00")), AHORA)
        assertTrue(Salud.fallasAna(ok, hace8h, null, true, AHORA).isEmpty())
        assertEquals(listOf("No llegan datos nuevos de ANA desde las 07:00."), Salud.notasRiosAna(ok, hace8h, null, AHORA))
        assertEquals(listOf("No llegan datos nuevos de ANA."), Salud.notasRiosAna(ok, null, null, AHORA))
        // la ingesta detenida sin relevo: la falla es de SIFEC
        val detenida = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T09:00:00-05:00")), AHORA)
        assertEquals(listOf("viejo"), Salud.fallasAna(detenida, hace8h, null, true, AHORA).map { it.codigo })
        assertEquals(listOf("SIFEC no actualiza los ríos de ANA desde las 09:00."), Salud.notasRiosAna(detenida, hace8h, null, AHORA))
        // la ingesta detenida con el relevo al dia: lo que no se actualiza es la lluvia de 24 h, no los rios
        val conRelevo = Salud.deLatidos(listOf(latido("ingesta", "2026-12-18T09:00:00-05:00"), latido("ana", "2026-12-18T14:30:00-05:00")), AHORA)
        assertEquals(
            listOf("SIFEC no actualiza la lluvia de las últimas 24 h desde las 09:00."),
            Salud.fallasAna(conRelevo, Tiempo.parsearMs("2026-12-18T14:00:00-05:00"), null, false, AHORA).map { it.texto },
        )
        // el relevo al dia leyo ANA sin fallas: no hay "ANA no respondió" aunque la ingesta lo anote
        val relevoLee = Salud.deLatidos(
            listOf(latido("ingesta", "2026-12-18T14:50:00-05:00", """{"fallas":["ana:timeout"]}"""), latido("ana", "2026-12-18T14:30:00-05:00")),
            AHORA,
        )
        assertTrue(Salud.fallasAna(relevoLee, hace8h, null, true, AHORA).none { it.codigo == "ana" })
        // sin latidos no se culpa a nadie, pero la hora de ANA cuenta igual (map/saludCapas.js fallasCapa): un texto neutro
        assertTrue(Salud.fallasAna(null, hace8h, null, true, AHORA).isEmpty())
        assertEquals(listOf("No llegan datos nuevos de ANA desde las 07:00."), Salud.notasRiosAna(null, hace8h, null, AHORA))
    }

    @Test
    fun las_fechas_de_ana_en_palabras() {
        assertEquals("el 19 dic", Tiempo.elDia(Tiempo.parsearMs("2026-12-19T00:00:00-05:00")!!, AHORA))
        assertEquals("el 18 dic", Tiempo.elDia(Tiempo.parsearMs("2026-12-18T09:00:00-05:00")!!, AHORA))   // hoy, igual con fecha
        assertEquals("el 28 dic 2025", Tiempo.elDia(Tiempo.parsearMs("2025-12-28T10:00:00-05:00")!!, AHORA))
        assertEquals("de las 07:00", Tiempo.deCuando(Tiempo.parsearMs("2026-12-18T07:00:00-05:00")!!, AHORA))
        assertEquals("de ayer a las 18:09", Tiempo.deCuando(Tiempo.parsearMs("2026-12-17T18:09:00-05:00")!!, AHORA))
        assertEquals("del 1 dic", Tiempo.deCuando(Tiempo.parsearMs("2026-12-01T10:00:00-05:00")!!, AHORA))
        assertEquals("desde las 07:00", Tiempo.desdeLectura(Tiempo.parsearMs("2026-12-18T07:00:00-05:00")!!, AHORA))
        assertEquals("desde el 16 dic 18:00", Tiempo.desdeLectura(Tiempo.parsearMs("2026-12-16T18:00:00-05:00")!!, AHORA))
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
