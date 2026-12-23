package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pe.simpac.app.CopiasAna.AHORA
import pe.simpac.app.CopiasAna.AYER
import pe.simpac.app.CopiasAna.CAPTURA
import pe.simpac.app.CopiasAna.HOY
import pe.simpac.app.CopiasAna.de
import pe.simpac.app.CopiasAna.derivada
import pe.simpac.app.CopiasAna.fila
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.EstadoReporte
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.time.Instant
import java.time.LocalDate

/**
 * Los caudales de ANA que la app lee directo desde el telefono cuando el servidor de SIFEC no los tiene (dominio/AnaDirecta):
 * con las copias reales del reporte (CopiasAna), cada regla del servidor (backend/connectors/ana.py, recolectar.py _caudal,
 * guardar.py y alerts.py evaluar_caudal) y la union con caudal_actual.
 */
class AnaDirectaTest {
    private fun ms(iso: String) = Tiempo.parsearMs(iso)!!

    private fun latido(servicio: String, ts: String = "2026-12-22T21:00:00-05:00", resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    private val LATIDOS_OK = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    /** La ingesta de produccion del 22 dic: al dia, anotando que ANA no le respondio (el servidor corre fuera del Peru). */
    private val INGESTA_SIN_ANA = latido("ingesta", resumen = """{"fallas":["senamhi:series:18/18","ana:2026-12-21","ana:2026-12-22"]}""")

    /** Una fila del servidor (caudal_actual) del Mashcon, con otro valor para distinguirla de la del telefono. */
    private fun mashconServidor(fecha: String = "2026-12-22", hora: String = "18:00") = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = fecha, hora = hora, valor = 2.80, unidad = "m³/s",
        umbral_alerta = 14.0, umbral_emergencia = 18.0, tendencia = "Estable", estado = "normal", lat = -7.165, lon = -78.4783,
        ts_captura = "2026-12-22T23:30:00Z",
    )

    // ---- el pedido ----

    @Test
    fun el_pedido_es_el_del_servidor_y_solo_lleva_la_fecha() {
        // el cuerpo literal de connectors/ana.py (no es JSON estricto) y su Content-Type
        assertEquals("""{pTipoRPT:1, pFecha:"22/12/2026",pCodAAA:"00",pCodALA:"00",pCodUbigeo:"00"}""", AnaDirecta.cuerpo(HOY))
        assertEquals("""{pTipoRPT:1, pFecha:"05/01/2027",pCodAAA:"00",pCodALA:"00",pCodUbigeo:"00"}""", AnaDirecta.cuerpo(LocalDate.of(2027, 1, 5)))
        assertEquals("application/json; charset=UTF-8", AnaDirecta.TIPO)
        assertEquals("https://snirh.ana.gob.pe/onrh/ServicioReportes.asmx/ReporteNacionalCaudal", AnaDirecta.URL)
        assertEquals("ana_directo:2026-12-22", AnaDirecta.clave(HOY))
    }

    // ---- cada fila como caudal_actual ----

    @Test
    fun cada_fila_real_queda_como_caudal_actual() {
        val r = CopiasAna.reporte(HOY)
        assertEquals(EstadoReporte.COMPLETO, r.estado)
        assertEquals(129, r.caudales.size)
        assertEquals(CAPTURA, r.obtenidoEn)
        assertFalse(r.deCache)
        // el Mashcon del 22 dic: " -7.165000", "      2.83", "     14.00" y "Mashc\u00f3n" quedan limpios
        val mashcon = de(r.caudales, "Mashcón")
        assertEquals(
            CaudalActual(
                estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-22", hora = "18:00", valor = 2.83,
                unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, tendencia = "Estable", estado = "normal",
                lat = -7.165, lon = -78.4783, ts_captura = Instant.ofEpochMilli(CAPTURA).toString(),
            ),
            mashcon,
        )
        // en pantalla, con coma decimal
        assertEquals("2,83", Cauces.cifra(mashcon.valor!!))
        assertEquals(ms("2026-12-22T18:00:00-05:00"), Cauces.lecturaMs(mashcon))
        // Cacao (rio Chunchuca): 1,40 m, con umbrales de crecida 2,58 y 3,11
        val cacao = de(r.caudales, "Cacao")
        assertEquals("Chunchuca", cacao.rio)
        assertEquals(1.40, cacao.valor!!, 0.0)
        assertEquals("m", cacao.unidad)
        assertEquals(2.58, cacao.umbral_alerta!!, 0.0)
        assertEquals(3.11, cacao.umbral_emergencia!!, 0.0)
        assertEquals("06:00", cacao.hora)
        assertEquals("Ascendente", cacao.tendencia)
        assertEquals("normal", cacao.estado)
        // Requena (Ucayali), en m.s.n.m y con umbrales de crecida: 128,61 bajo 128,70
        val requena = de(r.caudales, "Requena")
        assertEquals("m.s.n.m", requena.unidad)
        assertEquals("Loreto", requena.departamento)
        assertFalse(AnaDirecta.deNivelBajo(requena.umbral_alerta, requena.umbral_emergencia))
        assertEquals("normal", requena.estado)
        // Pucallpa ("m.s.n.m.", con punto): 146,62 pasa su alerta de 146,00 y no la emergencia de 147,00
        val pucallpa = de(r.caudales, "Pucallpa")
        assertEquals("m.s.n.m.", pucallpa.unidad)
        assertEquals("alerta", pucallpa.estado)
        // una fila sin umbral (Rio Quiroz no trae niveles de alerta) queda sin estado, nunca normal
        assertEquals("s.d.", de(r.caudales, "Río Quiroz").estado)
    }

    @Test
    fun los_umbrales_de_nivel_bajo_siguen_la_regla_de_ana() {
        // San Regis (Maranon, Loreto): umbrales de vaciante (emergencia 115,91 bajo alerta 117,02); 122,61 esta por encima
        val sanRegis = de(CopiasAna.reporte(HOY).caudales, "San Regis")
        assertTrue(AnaDirecta.deNivelBajo(sanRegis.umbral_alerta, sanRegis.umbral_emergencia))
        assertEquals("m.s.n.m", sanRegis.unidad)
        assertEquals("normal", sanRegis.estado)
        // derivadas de la fila real de San Regis (solo cambia VALOR): bajo la alerta, alerta; bajo la emergencia, emergencia
        val real = fila(HOY, "San Regis")
        val alerta = AnaDirecta.convertir(listOf(derivada(real, "VALOR" to "    116.50")), HOY, CAPTURA).single()
        assertEquals("alerta", alerta.estado)
        val emergencia = AnaDirecta.convertir(listOf(derivada(real, "VALOR" to "    115.00")), HOY, CAPTURA).single()
        assertEquals("emergencia", emergencia.estado)
        // y sus alertas, como las arma el servidor: 'nivel_bajo' con el detalle de vaciante
        val a = AnaDirecta.alertas(listOf(alerta)).single()
        assertEquals("nivel_bajo", a.tipo)
        assertEquals("Río bajo (vaciante): nivel 116,5 m s. n. m., bajando", a.detalle)
        assertEquals(117.02, a.umbral!!, 0.0)
        assertEquals(115.91, AnaDirecta.alertas(listOf(emergencia)).single().umbral!!, 0.0)
        // la regla de crecida, en los bordes
        assertEquals("alerta", AnaDirecta.estado(14.0, 14.0, 18.0))
        assertEquals("emergencia", AnaDirecta.estado(18.0, 14.0, 18.0))
        assertEquals("normal", AnaDirecta.estado(13.99, 14.0, 18.0))
        assertEquals("alerta", AnaDirecta.estado(20.0, 14.0, null))
        assertEquals("s.d.", AnaDirecta.estado(null, 14.0, 18.0))
        assertEquals("s.d.", AnaDirecta.estado(2.0, null, 18.0))
    }

    @Test
    fun los_departamentos_quedan_con_su_nombre_y_las_filas_sin_coordenadas_quedan_sin_punto() {
        val todos = (CopiasAna.reporte(AYER).caudales + CopiasAna.reporte(HOY).caudales).map { it.departamento }.toSet()
        // "San Martin", "Huanuco", "Madre De Dios" y "\u00c1ncash" como los escribe ANA; ninguno queda sin reconocer
        assertFalse(todos.contains(null))
        assertTrue(todos.toString(), todos.containsAll(listOf("San Martín", "Huánuco", "Madre de Dios", "Áncash", "Apurímac", "Junín")))
        assertTrue(todos.all { Departamentos.porNombre(it)?.nombre == it })
        // derivadas de la fila real del Mashcon: sin LATITUD o con LONGITUD vacia quedan sin punto (sus alertas cuentan, como
        // en alerts.py; a la union con caudal_actual no entran, como guardar.py)
        val real = fila(HOY, "Mashcón")
        val sinLatitud = AnaDirecta.convertir(listOf(derivada(real, "LATITUD" to null)), HOY, CAPTURA).single()
        assertNull(sinLatitud.lat)
        assertEquals(-78.4783, sinLatitud.lon!!, 0.0)
        assertNull(AnaDirecta.convertir(listOf(derivada(real, "LONGITUD" to "  ")), HOY, CAPTURA).single().lon)
        // un departamento desconocido queda null (el servidor guarda NULL)
        assertNull(AnaDirecta.convertir(listOf(derivada(real, "DEPARTAMENTO" to "Atlantida")), HOY, CAPTURA).single().departamento)
        // sin valor ("s.d."), sin estado
        val sd = AnaDirecta.convertir(listOf(derivada(real, "VALOR" to "s.d.")), HOY, CAPTURA).single()
        assertNull(sd.valor)
        assertEquals("s.d.", sd.estado)
        assertNull(AnaDirecta.num(JsonSifec.parseToJsonElement("\"NaN\"")))
        assertNull(AnaDirecta.num(JsonSifec.parseToJsonElement("null")))
        assertEquals(2.83, AnaDirecta.num(JsonSifec.parseToJsonElement("\"      2.83\""))!!, 0.0)
    }

    // ---- ayer y hoy juntos ----

    @Test
    fun ayer_y_hoy_se_juntan_como_el_servidor() {
        val l = CopiasAna.lectura()
        assertTrue(l.respondio)
        assertEquals(EstadoReporte.COMPLETO, l.ayer.estado)
        assertEquals(EstadoReporte.COMPLETO, l.hoy.estado)
        // 129 de hoy y 14 que solo midieron ayer
        assertEquals(143, l.caudales.size)
        assertEquals(143, l.caudales.map { it.estacion to it.rio }.toSet().size)
        // Sauzal estaba en alerta ayer a las 23:00 (3,76 m); hoy a las 20:00 bajo a 3,66 m: vale la de hoy
        val sauzal = de(l.caudales, "Sauzal")
        assertEquals("2026-12-22", sauzal.fecha)
        assertEquals("20:00", sauzal.hora)
        assertEquals(3.66, sauzal.valor!!, 0.0)
        assertEquals("normal", sauzal.estado)
        assertEquals("Estable", de(l.caudales, "Mashcón").tendencia)
        // una estacion que hoy no midio queda con su lectura de ayer
        assertEquals("2026-12-21", de(l.caudales, "Cabo Inga").fecha)
        // una fila de hoy sin valor no pisa la de ayer con valor (derivada de la fila real del Mashcon)
        val real = fila(HOY, "Mashcón")
        val hoySinValor = AnaDirecta.reporte(HOY, CopiasAna.filas(HOY).map { if (it == real) derivada(it, "VALOR" to "s.d.") else it }, CAPTURA)
        val conHueco = AnaDirecta.lectura(CopiasAna.reporte(AYER), hoySinValor)
        val mashcon = de(conHueco.caudales, "Mashcón")
        assertEquals("2026-12-21", mashcon.fecha)
        assertEquals(2.83, mashcon.valor!!, 0.0)
    }

    @Test
    fun respondio_como_recolectar() {
        val ayer = CopiasAna.reporte(AYER)
        val hoy = CopiasAna.reporte(HOY)
        // hoy completo basta, aunque ayer no se pudo leer
        assertTrue(AnaDirecta.lectura(AnaDirecta.sinReporte(AYER), hoy).respondio)
        // de madrugada el reporte de hoy llega vacio: con ayer completo, respondio y quedan las de ayer
        val madrugada = AnaDirecta.lectura(ayer, AnaDirecta.reporte(HOY, AnaDirecta.filas("""{"d":[]}"""), CAPTURA))
        assertTrue(madrugada.respondio)
        assertEquals(EstadoReporte.VACIO, madrugada.hoy.estado)
        assertEquals(142, madrugada.caudales.size)
        // con el de hoy caido no alcanza el de ayer: nada de ANA
        val hoyCaido = AnaDirecta.lectura(ayer, AnaDirecta.sinReporte(HOY))
        assertFalse(hoyCaido.respondio)
        assertTrue(hoyCaido.caudales.isEmpty())
        // menos de 50 estaciones con dato no es un reporte completo; dos asi, no respondio
        val pocas = AnaDirecta.reporte(HOY, CopiasAna.filas(HOY).take(49), CAPTURA)
        assertEquals(EstadoReporte.VACIO, pocas.estado)
        assertFalse(AnaDirecta.lectura(AnaDirecta.reporte(AYER, CopiasAna.filas(AYER).take(10), CAPTURA), pocas).respondio)
        assertEquals(EstadoReporte.COMPLETO, AnaDirecta.reporte(HOY, CopiasAna.filas(HOY).take(50), CAPTURA).estado)
    }

    // ---- que respuesta vale ----

    @Test
    fun una_respuesta_rara_es_un_error_nunca_un_reporte_vacio() {
        val raras = listOf(
            "<!DOCTYPE html><html><head><title>Error</title></head><body>Servicio no disponible</body></html>",
            """{"d": null}""",
            """{"Message":"Error en el servidor"}""",
            """{"d": {"ESTACION": "Mashcón", "VALOR": "2.83"}}""",
            """{"d": [{"ESTACION": "Mashcón"}]}""",
            """{"d": [{"VALOR": "2.83"}]}""",
            """{"d": [1, 2]}""",
            """{"d": "no es una lista"}""",
            "null",
            "42",
            "",
            // la respuesta cortada a la mitad
            CopiasAna.texto(HOY).take(30_000),
            // mas de 5000 filas
            (1..5001).joinToString(",", """{"d":[""", "]}") { """{"ESTACION":"E$it","VALOR":"1"}""" },
        )
        for (r in raras) {
            try {
                AnaDirecta.filas(r)
                fail("debio rechazar: ${r.take(60)}")
            } catch (_: IllegalArgumentException) {
                // un error: el reporte no cuenta (nunca una lista vacia)
            }
        }
        // lo que si vale: la lista vacia (de madrugada), 5000 filas, "d" como texto JSON, la lista sola y el BOM
        assertTrue(AnaDirecta.filas("""{"d":[]}""").isEmpty())
        assertEquals(5000, AnaDirecta.filas((1..5000).joinToString(",", """{"d":[""", "]}") { """{"ESTACION":"E$it","VALOR":"1"}""" }).size)
        assertEquals(1, AnaDirecta.filas("""{"d":"[{\"ESTACION\":\"Mashcón\",\"VALOR\":\"2.83\"}]"}""").size)
        assertEquals(1, AnaDirecta.filas("""[{"ESTACION":"Mashcón","VALOR":null}]""").size)
        assertEquals(129, AnaDirecta.filas("\uFEFF" + CopiasAna.texto(HOY)).size)
        assertEquals(142, CopiasAna.filas(AYER).size)
    }

    // ---- la union con caudal_actual ----

    @Test
    fun la_union_con_el_servidor_gana_la_lectura_mas_nueva_y_en_empate_la_del_servidor() {
        val l = CopiasAna.lectura()
        // caudal_actual vacia (asi esta desde el 19 dic): todo lo del telefono
        val vacia = AnaDirecta.unir(emptyList(), l)
        assertTrue(vacia.enUso)
        assertEquals(143, vacia.caudales.size)
        assertEquals(vacia.caudales, vacia.telefono)
        assertTrue(vacia.servidor.isEmpty())
        // la misma hora: gana la del servidor
        val empate = AnaDirecta.unir(listOf(mashconServidor()), l)
        assertEquals(2.80, de(empate.caudales, "Mashcón").valor!!, 0.0)
        assertTrue(empate.telefono.none { it.estacion == "Mashcón" })
        assertEquals(143, empate.caudales.size)
        // el servidor mas viejo: gana la del telefono, en el lugar de la del servidor
        val viejo = AnaDirecta.unir(listOf(mashconServidor(hora = "14:00")), l)
        assertEquals(2.83, viejo.caudales.first().valor!!, 0.0)
        assertTrue(viejo.telefono.any { it.estacion == "Mashcón" })
        // el servidor mas nuevo (o de otro dia, mas nuevo): gana la del servidor
        assertEquals(2.80, de(AnaDirecta.unir(listOf(mashconServidor(hora = "20:00")), l).caudales, "Mashcón").valor!!, 0.0)
        assertEquals(2.83, de(AnaDirecta.unir(listOf(mashconServidor(fecha = "2026-12-21", hora = "23:00")), l).caudales, "Mashcón").valor!!, 0.0)
        // una estacion que el telefono no trae se queda; las del telefono van despues
        val otra = mashconServidor().copy(estacion = "Estación de prueba", rio = "Prueba")
        val conOtra = AnaDirecta.unir(listOf(otra), l)
        assertEquals(otra, conOtra.caudales.first())
        assertEquals(144, conOtra.caudales.size)
        // si el telefono no respondio, caudal_actual tal cual
        val servidor = listOf(mashconServidor())
        val caida = AnaDirecta.unir(servidor, AnaDirecta.lectura(CopiasAna.reporte(AYER), AnaDirecta.sinReporte(HOY)))
        assertSame(servidor, caida.caudales)
        assertFalse(caida.enUso)
        assertSame(servidor, AnaDirecta.unir(servidor, null).caudales)
        // con el servidor al dia en todas sus estaciones, no se usa lo del telefono
        val alDia = l.caudales.map { it.copy(ts_captura = "servidor") }
        val sinUso = AnaDirecta.unir(alDia, l)
        assertFalse(sinUso.enUso)
        assertSame(alDia, sinUso.caudales)
    }

    @Test
    fun solo_se_lee_ana_si_el_servidor_no_la_tiene_al_dia() {
        val ahora = AHORA
        // caudal_actual vacia
        assertTrue(AnaDirecta.necesita(emptyList(), LATIDOS_OK, ahora, ahora))
        // al dia (medido a las 20:00, son las 21:10) y sin fallas: no se gasta nada
        assertFalse(AnaDirecta.necesita(listOf(mashconServidor(hora = "20:00")), LATIDOS_OK, ahora, ahora))
        assertFalse(AnaDirecta.necesita(listOf(mashconServidor(hora = "20:00")), null, null, ahora))
        // la mas nueva con mas de 3 h
        assertTrue(AnaDirecta.necesita(listOf(mashconServidor(hora = "18:00")), LATIDOS_OK, ahora, ahora))
        // al dia, pero la ingesta anota que ANA no le respondio
        assertTrue(AnaDirecta.necesita(listOf(mashconServidor(hora = "20:00")), listOf(latido("avisos"), INGESTA_SIN_ANA, latido("rios")), ahora, ahora))
        // sin umbral no cuenta como lectura del pais (Salud.ultimaLecturaPais)
        assertTrue(AnaDirecta.necesita(listOf(mashconServidor(hora = "20:00").copy(umbral_alerta = null)), LATIDOS_OK, ahora, ahora))
    }

    @Test
    fun con_su_lectura_en_uso_el_telefono_hace_de_relevo_de_ana() {
        val ana = AnaDirecta.unir(emptyList(), CopiasAna.lectura())
        val latidos = listOf(latido("avisos"), INGESTA_SIN_ANA, latido("rios"))
        val con = AnaDirecta.latidosCon(latidos, AHORA, ana)!!
        assertEquals(4, con.size)
        val relevo = con.last()
        assertEquals("ana", relevo.servicio)
        assertEquals(CAPTURA, Tiempo.parsearMs(relevo.ts))
        val salud = Salud.deLatidos(con, AHORA)
        assertTrue(Salud.relevoAlDia(salud))
        // ya no hay quien diga que ANA no respondio
        assertNull(Salud.lectorSinAna(salud))
        assertNotNull(Salud.lectorSinAna(Salud.deLatidos(latidos, AHORA)))
        // una lectura que Salud ya daria por vieja (mas de 2 h antes de leer los latidos): lo que dicen los del servidor
        assertSame(latidos, AnaDirecta.latidosCon(latidos, CAPTURA + 3 * 60 * 60_000L, ana))
        // sin lectura en uso o sin latidos, nada
        assertSame(latidos, AnaDirecta.latidosCon(latidos, AHORA, null))
        assertSame(latidos, AnaDirecta.latidosCon(latidos, AHORA, AnaDirecta.unir(emptyList(), AnaDirecta.lectura(CopiasAna.reporte(AYER), AnaDirecta.sinReporte(HOY)))))
        assertNull(AnaDirecta.latidosCon(null, AHORA, ana))
    }

    // ---- las alertas de rio de lo que leyo el telefono ----

    @Test
    fun las_alertas_de_rio_se_arman_como_en_el_servidor() {
        // el 21 dic: Sauzal (Huancabamba, Cajamarca) en alerta a las 23:00; Pucallpa y Puerto Inca tambien
        val ayer = CopiasAna.reporte(AYER).caudales
        val alertas = AnaDirecta.alertas(ayer)
        assertEquals(listOf("Sauzal (Huancabamba)", "Pucallpa (Ucayali)", "Puerto Inca (Pachitea)").sorted(), alertas.mapNotNull { it.referencia }.sorted())
        val sauzal = alertas.single { it.referencia == "Sauzal (Huancabamba)" }
        assertEquals(
            AlertaActual(
                tipo = "caudal", referencia = "Sauzal (Huancabamba)", zona = "Cajamarca", nivel = "alerta", detalle = "Nivel 3,76 m, subiendo",
                valor = 3.76, umbral = 3.70, ts = "2026-12-21T23:00-05:00", lat = -5.77168, lon = -79.39769,
                // 7 h desde que el telefono leyo el reporte (el 22 dic a las 21:05), como alerta_actual con las del servidor
                hasta = "2026-12-23T04:05-05:00",
                // a 183 km de la ciudad de Cajamarca: no llega a la ciudad (cuenta como aviso en la zona: Alertas.llegaEntero)
                en_capital = false,
            ),
            sauzal,
        )
        // un caudal, con coma decimal y sin separador de miles en 4 cifras
        assertEquals("Caudal 4844,62 m³/s, subiendo", alertas.single { it.referencia == "Puerto Inca (Pachitea)" }.detalle)
        assertEquals("Huánuco", alertas.single { it.referencia == "Puerto Inca (Pachitea)" }.zona)
        // Pucallpa queda junto a su ciudad: llega entera
        val pucallpa = alertas.single { it.referencia == "Pucallpa (Ucayali)" }
        assertEquals("Nivel 146,37 m s. n. m., estable", pucallpa.detalle)
        assertEquals(true, pucallpa.en_capital)
        // hoy (22 dic), Pucallpa ("m.s.n.m.", con punto) sigue en alerta: su cota como en Inicio y el mapa
        assertEquals("Nivel 146,62 m s. n. m., estable", AnaDirecta.alertas(CopiasAna.reporte(HOY).caudales).single { it.referencia == "Pucallpa (Ucayali)" }.detalle)
        // un caudal en "m3/s" es un caudal (derivada de la fila real del Mashcon: 15,2 pasa su alerta de 14)
        val m3 = AnaDirecta.convertir(listOf(derivada(fila(HOY, "Mashcón"), "UNIDADMEDIDA" to "m3/s", "VALOR" to "     15.20")), HOY, CAPTURA)
        assertEquals("Caudal 15,2 m³/s, estable", AnaDirecta.alertas(m3).single().detalle)
        // una emergencia lleva el umbral de emergencia (derivada de la fila real de Sauzal)
        val emergencia = AnaDirecta.convertir(listOf(derivada(fila(AYER, "Sauzal"), "VALOR" to "      4.10")), AYER, CAPTURA)
        assertEquals(4.0, AnaDirecta.alertas(emergencia).single().umbral!!, 0.0)
        // lo normal no da alerta; lo que no tiene estado tampoco
        assertTrue(AnaDirecta.alertas(CopiasAna.reporte(HOY).caudales.filter { it.estado != "alerta" }).isEmpty())
    }

    @Test
    fun entre_25_y_100_km_llega_a_la_ciudad_si_su_rio_pasa_cerca() {
        // derivada de la fila real de Puente Crisnejas (a 55 km de la ciudad de Cajamarca): 250 m3/s pasa su alerta de 210
        val c = AnaDirecta.convertir(listOf(derivada(fila(HOY, "Puente Crisnejas"), "VALOR" to "    250.00")), HOY, CAPTURA).single()
        assertEquals("alerta", c.estado)
        val crisnejas = RioCauceResumen("crisnejas", "Río Crisnejas", "Cajamarca, La Libertad", "Crisnejas", listOf("Puente Crisnejas"))
        fun trazo(coordenadas: String) = TrazoRio.de("crisnejas", JsonSifec.parseToJsonElement("""{"type":"MultiLineString","coordinates":[$coordenadas]}"""))!!
        val porLaCiudad = mapOf("crisnejas" to trazo("[[-78.52,-7.17],[-78.30,-7.30],[-78.11,-7.46]]"))
        val lejos = mapOf("crisnejas" to trazo("[[-78.30,-7.40],[-78.11,-7.46]]"))
        // sin los rios o sus trazos no se sabe: null (la alerta cuenta entera)
        assertNull(AnaDirecta.enCapital(c, null, porLaCiudad))
        assertNull(AnaDirecta.enCapital(c, listOf(crisnejas), emptyMap()))
        assertEquals(true, AnaDirecta.enCapital(c, listOf(crisnejas), porLaCiudad))
        assertEquals(false, AnaDirecta.enCapital(c, listOf(crisnejas), lejos))
        // un rio que no nombra la estacion no cuenta
        assertEquals(false, AnaDirecta.enCapital(c, listOf(crisnejas.copy(estaciones = listOf("San Marcos"))), porLaCiudad))
        assertEquals(true, AnaDirecta.alertas(listOf(c), listOf(crisnejas), porLaCiudad).single().en_capital)
        // a 25 km o menos, siempre; sin coordenadas, no se sabe
        val mashcon = de(CopiasAna.reporte(HOY).caudales, "Mashcón")
        assertEquals(true, AnaDirecta.enCapital(mashcon, null, null))
        assertNull(AnaDirecta.enCapital(mashcon.copy(lat = null), null, null))
    }

    @Test
    fun las_alertas_de_rio_del_servidor_de_las_estaciones_releidas_ya_no_rigen() {
        val ana = AnaDirecta.unir(emptyList(), CopiasAna.lectura())
        val viejaSauzal = AlertaActual(tipo = "caudal", referencia = "Sauzal (Huancabamba)", zona = "Cajamarca", nivel = "alerta", ts = "2026-12-21T23:00:00-05:00")
        val aviso = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-522", zona = "Cajamarca", nivel = "alerta")
        val lluvia = AlertaActual(tipo = "lluvia", referencia = "SAUZAL@-5.77,-79.40", zona = "Cajamarca", nivel = "aviso")
        val servidor = listOf(viejaSauzal, aviso, lluvia)
        // Sauzal se volvio a medir hoy (3,66 m, normal): su alerta de ayer ya no rige; lo demas sigue
        assertEquals(listOf(aviso, lluvia), AnaDirecta.sinReleidas(servidor, ana))
        val con = AnaDirecta.alertasCon(servidor, ana, null, null)!!
        assertEquals(listOf(aviso, lluvia), con.take(2))
        assertEquals(listOf("Pucallpa (Ucayali)"), con.drop(2).map { it.referencia })
        // sin las del servidor no se arma nada (lo que falta nunca da la calma); sin lectura en uso, las del servidor
        assertNull(AnaDirecta.alertasCon(null, ana, null, null))
        assertSame(servidor, AnaDirecta.alertasCon(servidor, null, null, null))
        assertSame(servidor, AnaDirecta.sinReleidas(servidor, null))
    }

    @Test
    fun una_estacion_sin_coordenadas_en_alerta_da_su_alerta_sin_entrar_a_la_union() {
        // derivada de la fila real del Mashcon: sin coordenadas y con 15,2 m3/s, sobre su alerta de 14
        val real = fila(HOY, "Mashcón")
        val filas = CopiasAna.filas(HOY).map { if (it == real) derivada(it, "LATITUD" to null, "LONGITUD" to null, "VALOR" to "     15.20") else it }
        val ana = AnaDirecta.unir(emptyList(), AnaDirecta.lectura(AnaDirecta.sinReporte(AYER), AnaDirecta.reporte(HOY, filas, CAPTURA)))
        assertTrue(ana.enUso)
        // sin punto no va al mapa ni a la union (guardar.py no la guarda en lectura_caudal)
        assertTrue(ana.caudales.none { it.estacion == "Mashcón" })
        assertTrue(ana.telefono.none { it.estacion == "Mashcón" })
        assertEquals(listOf("Mashcón"), ana.sinPunto.map { it.estacion })
        // pero su alerta si, como alerts.py evaluar_caudal con todas las filas: sin punto ni ciudad (en_capital null)
        val vieja = AlertaActual(tipo = "caudal", referencia = "Mashcón (Mashcon)", zona = "Cajamarca", nivel = "emergencia", ts = "2026-12-19T00:00:00-05:00")
        val con = AnaDirecta.alertasCon(listOf(vieja), ana, null, null)!!
        val mashcon = con.single { it.referencia == "Mashcón (Mashcon)" }
        assertEquals("alerta", mashcon.nivel)
        assertEquals("Caudal 15,2 m³/s, estable", mashcon.detalle)
        assertEquals("Cajamarca", mashcon.zona)
        assertNull(mashcon.lat)
        assertNull(mashcon.en_capital)
        // la del servidor de esa estacion ya no rige: el telefono la volvio a medir
        assertTrue(AnaDirecta.sinReleidas(listOf(vieja), ana).isEmpty())
    }

    @Test
    fun las_alertas_del_telefono_caducan_a_las_7_h_de_leidas_como_las_del_servidor() {
        // alerta_actual deja de mostrar una de caudal o nivel_bajo 7 h despues de escrita; la del telefono, 7 h despues de
        // leer el reporte (ts_captura: la hora de la copia si es una copia de respaldo)
        val leida = Tiempo.parsearMs("2026-12-21T23:25:00-05:00")!!
        val sauzal = AnaDirecta.alertas(CopiasAna.reporte(AYER, leida).caudales).single { it.referencia == "Sauzal (Huancabamba)" }
        assertEquals(leida + 7 * 60 * 60_000L, Tiempo.parsearMs(sauzal.hasta))
        assertEquals(leida + 7 * 60 * 60_000L, AnaDirecta.hastaMs(de(CopiasAna.reporte(AYER, leida).caudales, "Sauzal")))
        // sin la hora de lectura no se inventa
        assertNull(AnaDirecta.hastaMs(de(CopiasAna.reporte(AYER, leida).caudales, "Sauzal").copy(ts_captura = null)))
    }

    // ---- lo que dice Fuentes ----

    @Test
    fun la_linea_de_fuentes_dice_de_donde_salen_los_caudales() {
        val ana = AnaDirecta.unir(emptyList(), CopiasAna.lectura())
        // la ultima lectura del servidor (el historial) es del 19 dic: un corte largo, con el dia
        assertEquals(
            "El servidor de SIFEC no recibe los caudales de ANA desde el 19 dic: la app los lee directo de ANA desde tu teléfono (última lectura hoy 21:00).",
            AnaDirecta.lineaFuente(ana, ms("2026-12-19T00:00:00-05:00"), AHORA),
        )
        // un corte corto, desde la hora
        assertEquals(
            "El servidor de SIFEC no recibe los caudales de ANA desde las 14:00: la app los lee directo de ANA desde tu teléfono (última lectura hoy 21:00).",
            AnaDirecta.lineaFuente(ana, ms("2026-12-22T14:00:00-05:00"), AHORA),
        )
        // sin ninguna lectura del servidor, sin fecha
        assertEquals(
            "El servidor de SIFEC no recibe los caudales de ANA: la app los lee directo de ANA desde tu teléfono (última lectura hoy 21:00).",
            AnaDirecta.lineaFuente(ana, null, AHORA),
        )
        // sin lectura del telefono en uso, nada
        assertNull(AnaDirecta.lineaFuente(null, null, AHORA))
        assertNull(AnaDirecta.lineaFuente(AnaDirecta.unir(emptyList(), AnaDirecta.lectura(CopiasAna.reporte(AYER), AnaDirecta.sinReporte(HOY))), null, AHORA))
        // nada tecnico en pantalla
        val linea = AnaDirecta.lineaFuente(ana, null, AHORA)!!
        listOf("IP", "bloque", "CORS", "servidores", "Railway").forEach { assertFalse(linea, linea.contains(it)) }
    }
}
