package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Senamhi
import pe.simpac.app.ui.alertas.EstadoAlertas
import pe.simpac.app.ui.alertas.TarjetasAlertas

/**
 * Las tarjetas de la pestana Alertas (alertas14, android8, alertas6, android15) con las filas de alerta_actual del
 * 18-12-2026: el aviso de lluvia de 24 h de SENAMHI en 19 departamentos (3 rojos, 6 naranjas y 10 amarillos), una
 * estacion de ANA en alerta (Pucallpa) y 8 estaciones de lluvia medida.
 */
class TarjetasAlertasTest {
    private val TS_AVISO = "2026-12-18T23:48:52.402156+00:00"
    private val ROJO = "Lluvia de intensidad extrema, con posibles inundaciones (pronóstico de 24 h), desde las 13:00 del 18 dic hasta las 13:00 del 19 dic"
    private val NARANJA = "Lluvia de intensidad fuerte, con posibles aniegos e inundaciones (pronóstico de 24 h), desde las 13:00 del 18 dic hasta las 13:00 del 19 dic"
    private val AMARILLO = "Lluvia de intensidad moderada (pronóstico de 24 h), desde las 13:00 del 18 dic hasta las 13:00 del 19 dic"

    private fun aviso24(zona: String, nivel: String) = AlertaActual(
        tipo = "aviso", referencia = "SENAMHI lluvia 24h", zona = zona, nivel = nivel,
        detalle = when (nivel) { "emergencia" -> ROJO; "alerta" -> NARANJA; else -> AMARILLO }, ts = TS_AVISO,
    )

    private fun lluvia(nombre: String, lat: Double, lon: Double, zona: String) = AlertaActual(
        tipo = "lluvia", referencia = "$nombre@$lat,$lon", zona = zona, nivel = "aviso",
        detalle = "En ${nombre.lowercase()} llovió más que su referencia. Es lo que midió la estación, no un aviso oficial.",
        ts = "2026-12-18T23:00:00+00:00",
    )

    private val PUCALLPA = AlertaActual(
        tipo = "caudal", referencia = "Pucallpa (Ucayali)", zona = "Ucayali", nivel = "alerta",
        detalle = "Nivel 146.15 m.s.n.m., estable", ts = "2026-12-18T23:48:51.747533+00:00",
    )

    /** Las 28 filas, en el orden en que llegan de alerta_actual. */
    private val HOY: List<AlertaActual> = listOf(
        aviso24("Áncash", "aviso"), aviso24("Loreto", "alerta"), aviso24("Madre de Dios", "alerta"), aviso24("Moquegua", "alerta"),
        aviso24("Pasco", "aviso"), aviso24("Piura", "emergencia"), aviso24("Puno", "aviso"), aviso24("San Martín", "aviso"),
        aviso24("Tacna", "alerta"), aviso24("Tumbes", "emergencia"), aviso24("Amazonas", "aviso"), aviso24("Arequipa", "alerta"),
        aviso24("Cajamarca", "aviso"), aviso24("Cusco", "alerta"), aviso24("Huancavelica", "aviso"), aviso24("Junín", "aviso"),
        aviso24("La Libertad", "aviso"), aviso24("Lambayeque", "emergencia"), aviso24("Lima", "aviso"),
        PUCALLPA,
        lluvia("CAÑAVERAL", -3.93911, -80.65058, "Tumbes"), lluvia("EL TIGRE", -3.7687, -80.45689, "Tumbes"),
        lluvia("MATAPALO", -3.68278, -80.19833, "Tumbes"), lluvia("CAMPAMENTO SEDE", -3.55117, -80.42964, "Tumbes"),
        lluvia("RICA PLAYA", -3.81333, -80.4575, "Tumbes"), lluvia("SAN JUAN DE LURIGANCHO", -11.98164, -76.99925, "Lima"),
        lluvia("PUENTE TUMBES", -3.5709, -80.4609, "Tumbes"), lluvia("SANTA CRUZ", -11.19827, -76.63487, "Lima"),
    )

    @Test
    fun todo_el_pais_muestra_un_aviso_por_tarjeta_con_sus_niveles() {
        val tarjetas = TarjetasAlertas.tarjetas(HOY, null)
        val oficiales = tarjetas.filter { it.oficial }
        // antes: 3 tarjetas del mismo aviso (una por nivel) y "28 alertas" en el encabezado
        assertEquals(2, oficiales.size)
        assertEquals(Alertas.contar(HOY), TarjetasAlertas.cuantasOficiales(tarjetas))
        assertEquals(8, tarjetas.count { !it.oficial })

        val aviso = tarjetas.first()
        assertEquals("aviso:SENAMHI lluvia 24h", aviso.clave)
        assertEquals(Nivel.EMERGENCIA, aviso.nivel)
        assertEquals("Aviso de SENAMHI por lluvia en las próximas 24 horas", aviso.titulo)
        assertEquals(19, aviso.zonas.size)
        assertEquals("", aviso.lineaZona)   // los departamentos van en cada nivel
        assertEquals(listOf(Nivel.EMERGENCIA, Nivel.ALERTA, Nivel.AVISO), aviso.tramos.map { it.nivel })
        assertEquals("Rojo (nivel 4 de 4)", aviso.tramos[0].nombre)
        assertEquals("Lambayeque, Piura y Tumbes", aviso.tramos[0].zonasTexto)
        assertEquals("Naranja (nivel 3 de 4)", aviso.tramos[1].nombre)
        assertEquals("Arequipa, Cusco, Loreto, Madre de Dios, Moquegua y Tacna", aviso.tramos[1].zonasTexto)
        assertEquals("Amarillo (nivel 2 de 4)", aviso.tramos[2].nombre)
        assertEquals(10, aviso.tramos[2].zonas.size)
        assertEquals("Amazonas", aviso.tramos[2].zonas.first())   // orden alfabetico sin tildes: Áncash va despues
        // cada nivel trae su texto: va en su tramo y no arriba
        assertNull(aviso.detalle)
        assertEquals(ROJO, aviso.tramos[0].detalle)
        assertEquals(AMARILLO, aviso.tramos[2].detalle)
        assertNull(aviso.masAltoEnOtrasZonas)
        assertEquals(Senamhi.AVISO_LLUVIAS_24H, aviso.enlace!!.url)

        // despues la alerta de ANA, despues la lluvia medida (no oficial)
        val rio = tarjetas[1]
        assertEquals(Nivel.ALERTA, rio.nivel)
        assertTrue(rio.oficial)
        assertEquals("Río Ucayali · estación Pucallpa", rio.titulo)
        assertEquals("Ucayali", rio.lineaZona)
        assertEquals(TarjetasAlertas.OBSERVATORIO_ANA, rio.enlace!!.url)
        assertTrue(tarjetas.drop(2).all { !it.oficial && it.nivel == Nivel.AVISO && it.tipoTexto == "No oficial" })
    }

    @Test
    fun en_mi_zona_el_aviso_dice_tu_nivel_y_aparte_el_mas_alto_de_otras_zonas() {
        val tarjetas = TarjetasAlertas.tarjetas(HOY, "Cajamarca")
        assertEquals(1, tarjetas.size)
        val t = tarjetas.single()
        assertEquals(Nivel.AVISO, t.nivel)   // amarillo en Cajamarca aunque el aviso sea rojo en Piura
        assertEquals("Aviso amarillo en Cajamarca (nivel 2 de 4)", t.lineaZona)
        assertEquals(listOf("Cajamarca"), t.zonas)
        assertTrue(t.tramos.isEmpty())
        assertEquals(AMARILLO, t.detalle)
        assertEquals(Nivel.EMERGENCIA, t.masAltoEnOtrasZonas!!.nivel)
        assertEquals("En otras zonas llega a rojo (nivel 4 de 4): Lambayeque, Piura y Tumbes.", TarjetasAlertas.textoOtrasZonas(t.masAltoEnOtrasZonas))
        // el numero del encabezado es el de Alertas.contar sobre las filas de tu departamento
        assertEquals(Alertas.contar(Alertas.deZona(HOY, "Cajamarca")), TarjetasAlertas.cuantasOficiales(tarjetas))
    }

    @Test
    fun en_mi_zona_el_nivel_mas_alto_no_tiene_otras_zonas_mas_altas_y_cuenta_igual_que_contar() {
        // sin tildes ni mayusculas: "PIURA" es Piura
        val piura = TarjetasAlertas.tarjetas(HOY, "PIURA").single()
        assertEquals(Nivel.EMERGENCIA, piura.nivel)
        assertEquals("Aviso rojo en Piura (nivel 4 de 4)", piura.lineaZona)
        assertNull(piura.masAltoEnOtrasZonas)

        for (d in listOf("Tumbes", "Ucayali", "Lima", "Loreto", "Cajamarca", "Huánuco")) {
            val tarjetas = TarjetasAlertas.tarjetas(HOY, d)
            assertEquals(d, Alertas.contar(Alertas.deZona(HOY, d)), TarjetasAlertas.cuantasOficiales(tarjetas))
        }
        // Tumbes: el aviso (oficial) y despues sus 6 estaciones de lluvia medida
        val tumbes = TarjetasAlertas.tarjetas(HOY, "Tumbes")
        assertEquals(7, tumbes.size)
        assertTrue(tumbes.first().oficial)
        assertTrue(tumbes.drop(1).none { it.oficial })
        // Huánuco: nada que lo cubra
        assertTrue(TarjetasAlertas.tarjetas(HOY, "Huánuco").isEmpty())
        // en blanco es "Todo el pais"
        assertEquals(TarjetasAlertas.tarjetas(HOY, null), TarjetasAlertas.tarjetas(HOY, " "))
    }

    @Test
    fun avisos_numerados_y_el_de_24_horas_son_tarjetas_distintas() {
        val a522 = "Lluvias de moderada a extrema intensidad en la costa norte y centro; y sierra, del 18 al 20 dic"
        val a528 = "Lluvias de ligera a fuerte intensidad en la selva, del 20 al 21 dic"
        val filas = listOf(
            AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 522", zona = "Áncash", nivel = "alerta", detalle = a522),
            AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 528", zona = "Cajamarca", nivel = "aviso", detalle = a528),
            AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 522", zona = "Cajamarca", nivel = "emergencia", detalle = a522),
            AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 522", zona = "La Libertad", nivel = "alerta", detalle = a522),
            aviso24("Cajamarca", "aviso"),
        )
        val pais = TarjetasAlertas.tarjetas(filas, null)
        assertEquals(3, pais.size)
        assertEquals(Alertas.contar(filas), TarjetasAlertas.cuantasOficiales(pais))
        val t522 = pais.first { it.titulo == "Aviso N.º 522 de SENAMHI" }
        assertEquals(Nivel.EMERGENCIA, t522.nivel)
        assertEquals(listOf(Nivel.EMERGENCIA, Nivel.ALERTA), t522.tramos.map { it.nivel })
        assertEquals("Áncash y La Libertad", t522.tramos[1].zonasTexto)
        // los dos niveles dicen lo mismo: el texto va una vez, arriba
        assertEquals(a522, t522.detalle)
        assertTrue(t522.tramos.all { it.detalle == null })
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, t522.enlace!!.url)
        // un solo nivel: sin tramos; los departamentos en la linea con el icono
        val t528 = pais.first { it.titulo == "Aviso N.º 528 de SENAMHI" }
        assertTrue(t528.tramos.isEmpty())
        assertEquals("Cajamarca", t528.lineaZona)
        assertEquals(a528, t528.detalle)

        val cajamarca = TarjetasAlertas.tarjetas(filas, "Cajamarca")
        assertEquals(listOf("Aviso rojo en Cajamarca (nivel 4 de 4)", "Aviso amarillo en Cajamarca (nivel 2 de 4)", "Aviso amarillo en Cajamarca (nivel 2 de 4)"), cajamarca.map { it.lineaZona })
        assertEquals(Alertas.contar(Alertas.deZona(filas, "Cajamarca")), TarjetasAlertas.cuantasOficiales(cajamarca))
        // en La Libertad el 522 es naranja y en Cajamarca llega a rojo
        val laLibertad = TarjetasAlertas.tarjetas(filas, "La Libertad").single()
        assertEquals("En otras zonas llega a rojo (nivel 4 de 4): Cajamarca.", TarjetasAlertas.textoOtrasZonas(laLibertad.masAltoEnOtrasZonas!!))
    }

    @Test
    fun titulos_en_lenguaje_claro() {
        assertEquals("Estación Cañaveral", TarjetasAlertas.titulo(lluvia("CAÑAVERAL", -3.93911, -80.65058, "Tumbes")))
        assertEquals("Estación San Juan De Lurigancho", TarjetasAlertas.titulo(lluvia("SAN JUAN DE LURIGANCHO", -11.98, -76.99, "Lima")))
        assertEquals("Estación de SENAMHI", TarjetasAlertas.titulo(AlertaActual(tipo = "lluvia", referencia = "@-3.9,-80.6")))
        assertEquals("Río Ucayali · estación Pucallpa", TarjetasAlertas.titulo(PUCALLPA))
        assertEquals("Lago Titicaca · estación Muelle Enafer", TarjetasAlertas.titulo(AlertaActual(tipo = "nivel_bajo", referencia = "Muelle Enafer (Titicaca)")))
        assertEquals("Aviso N.º 522 de SENAMHI", TarjetasAlertas.titulo(AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 522")))
        assertEquals("Aviso de SENAMHI", TarjetasAlertas.titulo(AlertaActual(tipo = "aviso", referencia = "SENAMHI")))
        assertEquals("Alerta", TarjetasAlertas.titulo(AlertaActual(tipo = "caudal", referencia = null)))
        assertEquals("Chosica", TarjetasAlertas.titulo(AlertaActual(tipo = "caudal", referencia = "Chosica")))
    }

    @Test
    fun los_enlaces_van_a_la_pagina_actual_de_la_fuente() {
        val aviso = TarjetasAlertas.enlace(aviso24("Lima", "aviso"))!!
        assertEquals("Ver el aviso oficial", aviso.texto)
        assertEquals(Senamhi.AVISO_LLUVIAS_24H, aviso.url)
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, TarjetasAlertas.enlace(AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 522"))!!.url)
        assertEquals(TarjetasAlertas.OBSERVATORIO_ANA, TarjetasAlertas.enlace(AlertaActual(tipo = "nivel_bajo"))!!.url)
        // la lluvia medida no es un aviso: el boton no dice "oficial"
        val red = TarjetasAlertas.enlace(lluvia("EL TIGRE", -3.7687, -80.45689, "Tumbes"))!!
        assertEquals(Senamhi.RED_ESTACIONES, red.url)
        assertFalse(red.texto.contains("oficial"))
        assertNull(TarjetasAlertas.enlace(AlertaActual(tipo = "otra")))
        // todas https y ya son la direccion actual (urlActual no las cambia)
        val urls = listOf(aviso.url, Senamhi.AVISOS_METEOROLOGICOS, TarjetasAlertas.OBSERVATORIO_ANA, red.url)
        for (u in urls) {
            assertTrue(u, u.startsWith("https://"))
            assertEquals(u, Senamhi.urlActual(u))
        }
    }

    @Test
    fun el_aviso_hidrologico_tiene_titulo_enlace_y_cuenta_una_vez() {
        val hidro = AlertaActual(
            tipo = "aviso_hidro", referencia = "SENAMHI hidro N.º 1935", zona = "Huánuco", nivel = "emergencia",
            detalle = "SENAMHI emitió un aviso hidrológico rojo por crecida del río Pachitea (estación Puerto Inca).",
            ts = "2026-12-18T20:00:00+00:00", en_capital = false,
        )
        assertEquals("Aviso hidrológico N.º 1935 de SENAMHI · río Pachitea", TarjetasAlertas.titulo(hidro))
        assertEquals("Aviso hidrológico N.º 1854 de SENAMHI", TarjetasAlertas.titulo(hidro.copy(referencia = "hidro-1854", detalle = null)))
        assertEquals("Aviso hidrológico N.º 7 de SENAMHI", TarjetasAlertas.titulo(hidro.copy(referencia = "SENAMHI hidro N.º 7 de 2025", detalle = null)))
        assertEquals("Aviso hidrológico de SENAMHI", TarjetasAlertas.titulo(hidro.copy(referencia = null, detalle = null)))
        val enlace = TarjetasAlertas.enlace(hidro)!!
        assertEquals("Ver el aviso oficial", enlace.texto)
        assertEquals(Senamhi.AVISOS_HIDROLOGICOS, enlace.url)
        assertEquals(enlace.url, Senamhi.urlActual(enlace.url))
        // la tarjeta lleva el nivel que publico SENAMHI (rojo), con nombre claro y no "aviso_hidro"
        val tarjeta = TarjetasAlertas.tarjetas(listOf(hidro, hidro.copy(ts = "2026-12-18T19:00:00+00:00")), "Huanuco").single()
        assertEquals(Nivel.EMERGENCIA, tarjeta.nivel)
        assertEquals("Aviso hidrológico de SENAMHI", tarjeta.tipoTexto)
        assertTrue(tarjeta.oficial)
        assertEquals(1, Alertas.contar(listOf(hidro, hidro.copy(ts = "2026-12-18T19:00:00+00:00"))))
    }

    @Test
    fun nombres_de_nivel_y_resumen_del_encabezado() {
        assertEquals("Rojo (nivel 4 de 4)", TarjetasAlertas.nombreNivel(Nivel.EMERGENCIA))
        assertEquals("Normal", TarjetasAlertas.nombreNivel(Nivel.NORMAL))
        assertEquals("Aviso naranja en Loreto (nivel 3 de 4)", TarjetasAlertas.avisoEnZona(Nivel.ALERTA, "Loreto"))
        assertEquals("Sin alertas ni avisos oficiales en Piura", TarjetasAlertas.resumen(0, "Piura"))
        assertEquals("1 alerta o aviso oficial en Cajamarca (tu ubicación)", TarjetasAlertas.resumen(1, "Cajamarca (tu ubicación)"))
        assertEquals("2 alertas y avisos oficiales en todo el país", TarjetasAlertas.resumen(2, "todo el país"))
        assertTrue(TarjetasAlertas.tarjetas(emptyList(), null).isEmpty())
    }

    @Test
    fun mi_zona_sigue_la_zona_efectiva_y_dice_si_es_por_tu_ubicacion() {
        val gps = EstadoAlertas(departamento = "Piura", zonaPorGps = true, zonaLeida = true, todas = HOY, cargando = false, cargadas = true)
        assertEquals("Piura (tu ubicación)", gps.ambito(true))
        assertEquals("todo el país", gps.ambito(false))
        assertEquals("Piura", gps.copy(zonaPorGps = false).ambito(true))
        assertEquals(TarjetasAlertas.tarjetas(HOY, "Piura"), gps.tarjetas)
        assertEquals(TarjetasAlertas.tarjetas(HOY, null), gps.copy(soloMiZona = false).tarjetas)
    }
}
