package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.FallaFuente
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Paleta
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo
import java.time.Instant

/**
 * La capa «Estaciones de SENAMHI (ríos)» del mapa (frontend/src/lib/hidroSenamhi.js y map/layers/hidroSenamhi.js): el
 * estado de cada estacion (fresca hasta 3 h, con el color de su nivel; si no, gris), su ficha, su nombre accesible, la nota
 * de la capa, el orden de dibujo, la leyenda y lo que dice el latido 'hidrometria' (map/saludCapas.js fallasHidroSenamhi).
 * Los colores de SENAMHI nunca son una alerta de SIFEC.
 */
class HidroSenamhiCapaTest {
    // filas reales de hidro_senamhi_actual (23-12-2026, leidas a las 09:39 de Lima), recortadas
    private val EGUIGUREN = HidroSenamhiActual(
        codigo = "210503", estacion = "PUENTE EGUIGUREN", rio = "Piura", cuenca = "Cuenca Piura", departamento = "Piura",
        lat = -5.18792, lon = -80.625, fecha_hora = "2026-12-23T13:00:00+00:00", nivel_alerta = "normal", variable = "FLOW",
    )
    private val SAUZAL = HidroSenamhiActual(
        codigo = "105136", estacion = "SAUZAL", rio = "Huancabamba", cuenca = "Cuenca Chamaya", departamento = "Cajamarca",
        lat = -5.77168, lon = -79.39769, fecha_hora = "2026-12-23T13:00:00+00:00", nivel_alerta = "normal", variable = "LEVEL",
    )
    private val SIMON_RODRIGUEZ = HidroSenamhiActual(
        codigo = "47E0B1DE", estacion = "PTE. SIMÓN RODRÍGUEZ", rio = "Chira", cuenca = "Cuenca Chira", departamento = "Piura",
        lat = -4.8801, lon = -81.0216, fecha_hora = "2026-12-23T13:00:00+00:00", nivel_alerta = "naranja", variable = "FLOW",
    )
    private val REQUENA = HidroSenamhiActual(
        codigo = "250101", estacion = "REQUENA", rio = "Ucayali", cuenca = "Intercuenca 49911", departamento = "Loreto",
        lat = -5.041, lon = -73.84, fecha_hora = "2026-12-23T11:00:00+00:00", nivel_alerta = "amarillo", variable = "LEVEL",
    )
    private val NANAY = HidroSenamhiActual(
        codigo = "240001", estacion = "SANTA MARÍA DE NANAY", rio = "Nanay", cuenca = "Cuenca Nanay", departamento = "Loreto",
        lat = -3.8891, lon = -73.6961, fecha_hora = "2026-12-23T11:00:00+00:00", nivel_alerta = "amarillo", variable = "LEVEL",
    )
    private val CACAO = HidroSenamhiActual(
        codigo = "220405", estacion = "CACAO", rio = "Chunchuca", cuenca = "Cuenca Chamaya", departamento = "Cajamarca",
        lat = -5.8837, lon = -78.9625, fecha_hora = "2026-12-22T11:00:00+00:00", nivel_alerta = "amarillo", variable = "LEVEL",
    )
    // la unica de ese dia con valor: de anteayer, en normal
    private val AGUAYTIA = HidroSenamhiActual(
        codigo = "231201", estacion = "PTE. AGUAYTÍA", rio = "Aguaytía", cuenca = "Cuenca Aguaytía", departamento = "Ucayali",
        lat = -9.039, lon = -75.504, fecha_hora = "2026-12-21T15:00:00+00:00", valor = 0.94, unidad = "m", umbral_rojo = 5.0,
        tendencia = "descenso", nivel_alerta = "normal", variable = "BOTH",
    )
    // la de Puerto Inca de las pruebas de la web (19-12-2026): con caudal, umbral, tendencia y anomalia
    private val PUERTO_INCA = HidroSenamhiActual(
        codigo = "231101", estacion = "PUERTO INCA", rio = "Pachitea", departamento = "Huánuco", lat = -9.384, lon = -74.968,
        fecha_hora = "2026-12-18T15:00:00+00:00", valor = 4221.1148, unidad = "m3/s", umbral_rojo = 5109.0, tendencia = "estable",
        anomalia_pct = 47.9359, nivel_alerta = "amarillo", variable = "BOTH",
    )

    private val AHORA = Tiempo.parsearMs("2026-12-23T14:39:00Z")!!   // 09:39 de Lima
    private fun hora(f: HidroSenamhiActual, h: Double) = Tiempo.parsearMs(f.fecha_hora)!! + (h * 3_600_000).toLong()

    // ---------- estado de una estacion ----------

    @Test
    fun estado_fresca_hasta_3_h_con_el_color_de_su_nivel_y_despues_gris() {
        // Puente Eguiguren midio a las 08:00: fresca, en normal
        val normal = HidroSenamhi.estado(EGUIGUREN, AHORA)
        assertTrue(normal.fresca)
        assertEquals(1.65, normal.edadH!!, 1e-9)
        assertEquals("normal", normal.nivel)
        assertEquals(Nivel.NORMAL, normal.nivelSemaforo)
        assertEquals(Nivel.NORMAL, normal.color)
        assertEquals("nivel normal", normal.texto)
        // Requena en amarillo: a las 2 h, fresca y amarilla; justo a las 3 h sigue fresca (titular.py: >= ahora - 3 h)
        val amarilla = HidroSenamhi.estado(REQUENA, hora(REQUENA, 2.0))
        assertTrue(amarilla.fresca)
        assertEquals(Nivel.AVISO, amarilla.color)
        assertEquals("SENAMHI marca en amarillo su estación Requena, del río Ucayali", amarilla.texto)
        assertTrue(HidroSenamhi.estado(REQUENA, hora(REQUENA, 3.0)).fresca)
        // a las 09:39 (3,65 h): gris, aunque SENAMHI la siga marcando en amarillo (su color de semaforo sigue ahi)
        val vieja = HidroSenamhi.estado(REQUENA, AHORA)
        assertFalse(vieja.fresca)
        assertEquals(3.65, vieja.edadH!!, 1e-9)
        assertEquals(Nivel.SIN_DATO, vieja.color)
        assertEquals(Nivel.AVISO, vieja.nivelSemaforo)
        // naranja fresca
        val naranja = HidroSenamhi.estado(SIMON_RODRIGUEZ, AHORA)
        assertEquals(Nivel.ALERTA, naranja.color)
        assertEquals("SENAMHI marca en naranja su estación Pte. Simón Rodríguez, del río Chira", naranja.texto)
        // rojo: el color de emergencia; sin rio no inventa uno; el nivel con mayuscula y espacios igual vale
        assertEquals(Nivel.EMERGENCIA, HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = "rojo"), AHORA).color)
        assertEquals("SENAMHI marca en rojo su estación Puente Eguiguren", HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = "rojo", rio = null), AHORA).texto)
        assertEquals(Nivel.ALERTA, HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = "Naranja "), AHORA).color)
        // Cacao, de ayer a las 06:00
        val cacao = HidroSenamhi.estado(CACAO, AHORA)
        assertFalse(cacao.fresca)
        assertEquals(27.65, cacao.edadH!!, 1e-9)
        assertEquals(Nivel.SIN_DATO, cacao.color)
    }

    @Test
    fun estado_sin_nivel_o_sin_fecha_va_en_gris_y_no_dice_normal() {
        val sinNivel = HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = null), AHORA)
        assertNull(sinNivel.nivel)
        assertNull(sinNivel.nivelSemaforo)
        assertTrue(sinNivel.fresca)
        assertEquals(Nivel.SIN_DATO, sinNivel.color)
        assertEquals("sin nivel de alerta", sinNivel.texto)
        // un nivel que SIFEC no conoce es lo mismo que ninguno
        assertEquals(Nivel.SIN_DATO, HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = "morado"), AHORA).color)
        assertNull(HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = "morado"), AHORA).nivel)
        // sin fecha: sin edad, nunca fresca
        val sinFecha = HidroSenamhi.estado(EGUIGUREN.copy(fecha_hora = null), AHORA)
        assertNull(sinFecha.edadH)
        assertFalse(sinFecha.fresca)
        assertEquals(Nivel.SIN_DATO, sinFecha.color)
        // una hora futura cuenta como fresca (edad 0), como en titular.py
        val futura = HidroSenamhi.estado(EGUIGUREN, hora(EGUIGUREN, -1.0))
        assertEquals(0.0, futura.edadH!!, 0.0)
        assertTrue(futura.fresca)
    }

    // ---------- la ficha (la hoja al tocar el marcador) ----------

    @Test
    fun ficha_de_una_lectura_vieja_con_valor_dice_de_cuando_es_y_lo_que_era() {
        val f = HidroSenamhi.ficha(AGUAYTIA, AHORA)
        assertEquals("Pte. Aguaytía", f.titulo)
        assertEquals(listOf("Estación de SENAMHI", "Río Aguaytía", "Ucayali"), f.meta)
        assertEquals(
            "Sin datos recientes: la última lectura que tiene SIFEC es del 21 dic y, con más de 3 horas, ya no dice cómo está el río ahora. " +
                "Entonces su nivel era normal.",
            f.resumen,
        )
        // 15:00 UTC son las 10:00 de Lima; sin anomalia, esa fila no va
        assertEquals(
            listOf("Lectura" to "0,94 m, 21 dic 10:00", "Tendencia" to "bajando (frente al día anterior)", "Umbral rojo" to "5 m"),
            f.filas,
        )
        assertEquals(listOf("Fuente: SENAMHI, red hidrométrica."), f.notas)
        assertEquals("https://observatorio.senamhi.gob.pe/investigadores/agua/monitoreo-hidrologico", f.enlace.url)
        assertEquals(HidroSenamhi.ENLACE_MONITOREO, f.enlace.url)
        assertEquals("Ver el monitoreo hidrológico de SENAMHI", f.enlace.texto)
    }

    @Test
    fun ficha_de_una_estacion_que_senamhi_marca_fresca_o_vieja() {
        val naranja = HidroSenamhi.ficha(SIMON_RODRIGUEZ, AHORA)
        assertEquals("Pte. Simón Rodríguez", naranja.titulo)
        assertEquals(listOf("Estación de SENAMHI", "Río Chira", "Piura"), naranja.meta)
        assertEquals("SENAMHI marca en naranja su estación Pte. Simón Rodríguez, del río Chira.", naranja.resumen)
        assertEquals(listOf("Lectura" to "solo nivel de alerta, hoy 08:00"), naranja.filas)
        assertEquals(
            listOf(
                "Es el color que SENAMHI le da a la estación en su red hidrométrica: no es un aviso hidrológico ni una alerta de SIFEC.",
                "Fuente: SENAMHI, red hidrométrica.",
            ),
            naranja.notas,
        )
        // Cacao, en amarillo ayer a las 06:00: gris, con la hora y lo que SENAMHI marcaba entonces
        val vieja = HidroSenamhi.ficha(CACAO, AHORA)
        assertEquals(
            "Sin datos recientes: la última lectura que tiene SIFEC es de ayer a las 06:00 y, con más de 3 horas, ya no dice cómo está el río ahora. " +
                "Entonces SENAMHI la marcaba en amarillo.",
            vieja.resumen,
        )
        assertEquals(listOf("Lectura" to "solo nivel de alerta, ayer 06:00"), vieja.filas)
        assertEquals(listOf("Ese nivel de SENAMHI no es un aviso hidrológico ni una alerta de SIFEC.", "Fuente: SENAMHI, red hidrométrica."), vieja.notas)
        // Requena, de hoy 06:00 pero con 3,65 h
        assertTrue(HidroSenamhi.ficha(REQUENA, AHORA).resumen.startsWith("Sin datos recientes: la última lectura que tiene SIFEC es de las 06:00 y"))
    }

    @Test
    fun ficha_normal_sin_nivel_sin_fecha_y_sin_nombre() {
        val normal = HidroSenamhi.ficha(EGUIGUREN, AHORA)
        assertEquals("Puente Eguiguren", normal.titulo)
        assertEquals(listOf("Estación de SENAMHI", "Río Piura", "Piura"), normal.meta)
        assertEquals("Nivel normal según SENAMHI.", normal.resumen)
        assertEquals(listOf("Lectura" to "solo nivel de alerta, hoy 08:00"), normal.filas)
        assertEquals(listOf("Fuente: SENAMHI, red hidrométrica."), normal.notas)
        // fresca sin nivel: no se dice normal
        val sinNivel = HidroSenamhi.ficha(EGUIGUREN.copy(nivel_alerta = null), AHORA)
        assertEquals("SENAMHI no da un nivel de alerta para esta estación.", sinNivel.resumen)
        assertEquals(listOf("Fuente: SENAMHI, red hidrométrica."), sinNivel.notas)
        // sin fecha: no sabe de cuando es, y la lectura va sin hora
        val sinFecha = HidroSenamhi.ficha(EGUIGUREN.copy(fecha_hora = null), AHORA)
        assertEquals("SIFEC no sabe de cuándo es la última lectura de esta estación.", sinFecha.resumen)
        assertEquals(listOf("Lectura" to "solo nivel de alerta"), sinFecha.filas)
        // sin nombre ni rio
        val pelada = HidroSenamhi.ficha(HidroSenamhiActual(codigo = "X1", nivel_alerta = "rojo"), AHORA)
        assertEquals("Estación X1", pelada.titulo)
        assertEquals(listOf("Estación de SENAMHI"), pelada.meta)
        assertEquals("SIFEC no sabe de cuándo es la última lectura de esta estación.", pelada.resumen)
        assertEquals("Estación de SENAMHI", HidroSenamhi.ficha(HidroSenamhiActual(), AHORA).titulo)
    }

    @Test
    fun ficha_con_caudal_umbral_y_anomalia_con_coma_decimal_como_la_web() {
        val f = HidroSenamhi.ficha(PUERTO_INCA, hora(PUERTO_INCA, 1.0))
        assertEquals("SENAMHI marca en amarillo su estación Puerto Inca, del río Pachitea.", f.resumen)
        assertEquals(
            listOf(
                "Lectura" to "4221,11 m³/s, hoy 10:00",
                "Tendencia" to "estable (frente al día anterior)",
                "Umbral rojo" to "5109 m³/s",
                "Anomalía" to "48 % más que su normal histórica",
            ),
            f.filas,
        )
        assertEquals("69 % menos que su normal histórica", HidroSenamhi.textoAnomalia(-69.2))
        assertEquals("como su normal histórica", HidroSenamhi.textoAnomalia(0.3))
        assertNull(HidroSenamhi.textoAnomalia(Double.NaN))
        // una cota en m.s.n.m. y una tendencia de la leyenda del observatorio
        val cota = HidroSenamhi.ficha(REQUENA.copy(valor = 128.412, unidad = "m.s.n.m", tendencia = "ligero_ascenso", umbral_rojo = 129.22), hora(REQUENA, 14.0))
        assertEquals(
            listOf("Lectura" to "128,41 m s. n. m., hoy 06:00", "Tendencia" to "subiendo un poco (frente al día anterior)", "Umbral rojo" to "129,22 m s. n. m."),
            cota.filas,
        )
        // los cuerpos de agua (lib/hidroSenamhi.js cuerpoDeAgua)
        assertEquals("Río Ucayali", HidroSenamhi.cuerpoDeAgua("Río Ucayali"))
        assertEquals("Río Bigote", HidroSenamhi.cuerpoDeAgua("Bigote."))
        assertEquals("Lago Titicaca", HidroSenamhi.cuerpoDeAgua("Titicaca"))
        assertEquals("Laguna Parón", HidroSenamhi.cuerpoDeAgua("Laguna Parón"))
        assertNull(HidroSenamhi.cuerpoDeAgua(" "))
        assertNull(HidroSenamhi.cuerpoDeAgua(null))
    }

    // ---------- el nombre accesible del marcador ----------

    @Test
    fun etiqueta_dice_la_estacion_su_rio_y_su_estado() {
        assertEquals("Pte. Simón Rodríguez, río Chira: SENAMHI la marca en naranja", HidroSenamhi.etiqueta(SIMON_RODRIGUEZ, AHORA))
        assertEquals("Puente Eguiguren, río Piura: nivel normal según SENAMHI", HidroSenamhi.etiqueta(EGUIGUREN, AHORA))
        assertEquals("Cacao, río Chunchuca: sin datos recientes", HidroSenamhi.etiqueta(CACAO, AHORA))
        assertEquals("Requena, río Ucayali: sin datos recientes", HidroSenamhi.etiqueta(REQUENA, AHORA))
        assertEquals("Puente Eguiguren, río Piura: sin nivel de alerta", HidroSenamhi.etiqueta(EGUIGUREN.copy(nivel_alerta = null), AHORA))
        assertEquals("Puente Eguiguren, río Piura: sin datos recientes", HidroSenamhi.etiqueta(EGUIGUREN.copy(fecha_hora = null), AHORA))
        assertEquals("Estación X1: sin datos recientes", HidroSenamhi.etiqueta(HidroSenamhiActual(codigo = "X1"), AHORA))
        // el estado solo, para la pastilla de su hoja
        assertEquals("SENAMHI la marca en naranja", HidroSenamhi.textoEstado(HidroSenamhi.estado(SIMON_RODRIGUEZ, AHORA)))
        assertEquals("nivel normal según SENAMHI", HidroSenamhi.textoEstado(HidroSenamhi.estado(EGUIGUREN, AHORA)))
        assertEquals("sin datos recientes", HidroSenamhi.textoEstado(HidroSenamhi.estado(CACAO, AHORA)))
        assertEquals("sin nivel de alerta", HidroSenamhi.textoEstado(HidroSenamhi.estado(EGUIGUREN.copy(nivel_alerta = null), AHORA)))
    }

    // ---------- la nota de la capa ----------

    @Test
    fun nota_cuenta_dice_lo_que_marca_senamhi_y_las_marcadas_viejas_van_en_gris() {
        val red = listOf(EGUIGUREN, SAUZAL, SIMON_RODRIGUEZ, REQUENA, NANAY, CACAO, AGUAYTIA)
        assertEquals(
            "7 estaciones en el mapa; 3 con datos de las últimas 3 horas. SENAMHI marca en naranja su estación Pte. Simón Rodríguez, del río Chira. " +
                "Cacao, Requena y Santa María de Nanay estaban en amarillo en su última lectura, de hace más de 3 horas: van en gris. " +
                "Los colores son los de SENAMHI: no son avisos ni alertas.",
            HidroSenamhi.nota(red, AHORA),
        )
        // las frescas en normal, y una vieja marcada
        assertEquals(
            "3 estaciones en el mapa; 2 con datos de las últimas 3 horas. Las que tienen datos recientes están en nivel normal según SENAMHI. " +
                "Cacao estaba en amarillo en su última lectura, de hace más de 3 horas: va en gris. Los colores son los de SENAMHI: no son avisos ni alertas.",
            HidroSenamhi.nota(listOf(EGUIGUREN, SAUZAL, CACAO), AHORA),
        )
        // dos que marcan: la mas alta primero, con cuantas mas y en que colores; sin coordenadas no cuenta
        assertTrue(
            HidroSenamhi.nota(listOf(REQUENA.copy(fecha_hora = SIMON_RODRIGUEZ.fecha_hora), SIMON_RODRIGUEZ, EGUIGUREN.copy(lat = null)), AHORA).startsWith(
                "2 estaciones en el mapa; 2 con datos de las últimas 3 horas. SENAMHI marca en naranja su estación Pte. Simón Rodríguez, del río Chira " +
                    "(y 1 estación más en amarillo).",
            ),
        )
    }

    @Test
    fun nota_nunca_da_la_calma_sin_lecturas_frescas_con_nivel() {
        // frescas sin nivel: no se dicen normales
        assertTrue(
            HidroSenamhi.nota(listOf(EGUIGUREN, SAUZAL.copy(nivel_alerta = null)), AHORA)
                .contains("1 de ellas están en nivel normal según SENAMHI; las demás no traen nivel de alerta."),
        )
        assertTrue(HidroSenamhi.nota(listOf(SAUZAL.copy(nivel_alerta = null)), AHORA).contains("Las que tienen datos recientes no traen nivel de alerta."))
        // ninguna fresca: no dice "normal"
        val viejas = HidroSenamhi.nota(listOf(AGUAYTIA, REQUENA.copy(nivel_alerta = "normal")), AHORA)
        assertEquals(
            "2 estaciones en el mapa; 0 con datos de las últimas 3 horas. Ninguna tiene datos recientes: van en gris. " +
                "Los colores son los de SENAMHI: no son avisos ni alertas.",
            viejas,
        )
        assertFalse(viejas.contains("normal según"))
        // vacia, o sin coordenadas
        assertEquals("SIFEC no tiene lecturas de la red hidrométrica de SENAMHI de las últimas 48 horas.", HidroSenamhi.nota(emptyList(), AHORA))
        assertEquals(HidroSenamhi.SIN_LECTURAS, HidroSenamhi.nota(listOf(EGUIGUREN.copy(lon = null)), AHORA))
    }

    // ---------- el orden de dibujo y la leyenda ----------

    @Test
    fun se_dibujan_las_grises_abajo_y_encima_normal_amarillo_naranja_y_rojo() {
        val rojo = EGUIGUREN.copy(codigo = "R1", nivel_alerta = "rojo")
        val amarilla = REQUENA.copy(fecha_hora = "2026-12-23T13:00:00+00:00")
        val red = listOf(rojo, SIMON_RODRIGUEZ, CACAO, EGUIGUREN, amarilla, SAUZAL.copy(nivel_alerta = null), AGUAYTIA, NANAY.copy(lat = null))
        val dibujo = HidroSenamhi.paraDibujar(red, AHORA)
        // las grises (viejas o sin nivel) en el orden en que llegaron; Nanay sin coordenadas no se dibuja
        assertEquals(listOf("220405", "105136", "231201", "210503", "250101", "47E0B1DE", "R1"), dibujo.map { it.fila.codigo })
        assertEquals(
            listOf(Nivel.SIN_DATO, Nivel.SIN_DATO, Nivel.SIN_DATO, Nivel.NORMAL, Nivel.AVISO, Nivel.ALERTA, Nivel.EMERGENCIA),
            dibujo.map { it.estado.color },
        )
        assertEquals(HidroSenamhi.etiqueta(SIMON_RODRIGUEZ, AHORA), dibujo.first { it.fila.codigo == "47E0B1DE" }.etiqueta)
        assertEquals(HidroSenamhi.estado(CACAO, AHORA), dibujo.first().estado)
        assertEquals(emptyList<HidroSenamhi.EnMapa>(), HidroSenamhi.paraDibujar(emptyList(), AHORA))
    }

    @Test
    fun leyenda_con_sus_cinco_colores_y_la_linea_de_la_fuente() {
        assertEquals(
            listOf(
                Nivel.NORMAL to "Nivel normal según SENAMHI",
                Nivel.AVISO to "SENAMHI la marca en amarillo",
                Nivel.ALERTA to "SENAMHI la marca en naranja",
                Nivel.EMERGENCIA to "SENAMHI la marca en rojo",
                Nivel.SIN_DATO to "Sin datos de las últimas 3 horas, o sin nivel de alerta",
            ),
            HidroSenamhi.LEYENDA,
        )
        assertEquals(
            "SENAMHI, red hidrométrica: el color es el nivel que SENAMHI le da a cada estación frente a sus umbrales. " +
                "No es un aviso hidrológico ni una alerta de SIFEC.",
            HidroSenamhi.FUENTE_CAPA,
        )
        // el gris de la leyenda es el de los marcadores sin datos
        assertEquals(Paleta.SIN_DATO, Nivel.SIN_DATO.fondo)
        assertEquals("Estaciones de SENAMHI (ríos)", HidroSenamhi.CAPA)
        assertEquals("No se pudieron cargar las estaciones de río de SENAMHI.", HidroSenamhi.FALLO_CARGA)
    }

    // ---------- lo que dice el latido 'hidrometria' (map/saludHidro.test.js) ----------

    // 19 dic 2026, 12:07 en Lima (17:07 UTC): la ultima vuelta de 'hidrometria' fue a las 11:30
    private val AHORA_SALUD = Tiempo.parsearMs("2026-12-19T17:07:00Z")!!
    private val TS = "2026-12-19T16:30:00Z"
    private fun latido(servicio: String, fallas: List<String> = emptyList(), ts: String = TS, desde: String? = null): Latido {
        val lista = fallas.joinToString(",") { "\"$it\"" }
        val extra = desde?.let { ",\"fallando_desde\":\"$it\"" } ?: ""
        return Latido(servicio, ts, JsonSifec.parseToJsonElement("{\"fallas\":[$lista]$extra}"))
    }
    private val NUCLEO = listOf("ingesta", "avisos", "rios", "pronostico", "lluvia_nacional").map { latido(it) }
    private fun hace(h: Double) = Instant.ofEpochMilli(AHORA_SALUD - (h * 3_600_000).toLong()).toString()
    private fun fallas(latidos: List<Latido>, ahora: Long = AHORA_SALUD) = HidroSenamhi.fallas(Salud.deLatidos(latidos, ahora), ahora)

    @Test
    fun fallas_sin_latido_sin_el_de_la_red_o_con_todo_bien_no_dicen_nada() {
        assertEquals(emptyList<FallaFuente>(), HidroSenamhi.fallas(null, AHORA_SALUD))
        assertEquals(emptyList<FallaFuente>(), fallas(emptyList()))
        assertEquals(emptyList<FallaFuente>(), fallas(NUCLEO))
        assertEquals(emptyList<FallaFuente>(), fallas(NUCLEO + latido("hidrometria")))
    }

    @Test
    fun fallas_la_lista_de_estaciones_caida_y_las_menores_con_su_hora() {
        assertEquals(
            listOf(
                FallaFuente(
                    "hidrometria", "hidro_lista",
                    "SIFEC no pudo leer la red hidrométrica de SENAMHI en su última revisión (hoy 11:30): las lecturas pueden estar atrasadas.",
                ),
            ),
            fallas(NUCLEO + latido("hidrometria", listOf("estaciones"))),
        )
        assertTrue(fallas(listOf(latido("hidrometria", listOf("estaciones"), desde = hace(3.0))))[0].texto.contains("SENAMHI desde las 09:07: las lecturas"))
        val menores = fallas(listOf(latido("hidrometria", listOf("reporte", "nivel"))))
        assertEquals(listOf("hidro_valores", "hidro_nivel"), menores.map { it.codigo })
        assertTrue(menores[0].texto, menores[0].texto.endsWith("las lecturas nuevas traen solo el nivel de alerta."))
        assertEquals(
            "SIFEC no reconoce el nivel de alerta de algunas estaciones de SENAMHI en su última revisión (hoy 11:30): quedan sin nivel.",
            menores[1].texto,
        )
        // con el dia: a las 00:10 del 19, la vuelta de las 23:30 del 18 dice "ayer"
        val deAyer = fallas(listOf(latido("hidrometria", listOf("estaciones"), "2026-12-19T04:30:00Z")), Tiempo.parsearMs("2026-12-19T05:10:00Z")!!)
        assertTrue(deAyer[0].texto, deAyer[0].texto.contains("en su última revisión (ayer 23:30): las lecturas"))
        assertEquals(
            listOf(FallaFuente("hidrometria", "hidro_tablas", "SIFEC todavía no guarda la red hidrométrica de SENAMHI.")),
            fallas(listOf(latido("hidrometria", listOf("migracion")))),
        )
    }

    @Test
    fun fallas_la_tarea_parada_dice_desde_cuando_y_con_el_worker_caido_el_texto_de_siempre() {
        // 3 vueltas de 60 min sin latido
        assertEquals(
            listOf(
                FallaFuente(
                    "hidrometria", "hidro_viejo",
                    "SIFEC no actualiza la red hidrométrica de SENAMHI desde las 08:07: las lecturas pueden estar atrasadas.",
                ),
            ),
            fallas(NUCLEO + latido("hidrometria", ts = hace(4.0))),
        )
        // con el latido viejo no se repiten sus fallas de entonces
        assertEquals(listOf("hidro_viejo"), fallas(listOf(latido("hidrometria", listOf("reporte"), hace(5.0)))).map { it.codigo })
        val caido = fallas((NUCLEO.map { it.servicio } + "hidrometria").map { latido(it, ts = hace(5.0)) })
        assertEquals(listOf("sifec"), caido.map { it.codigo })
        assertEquals("SIFEC no actualiza sus datos desde las 07:07: lo que ves puede estar atrasado.", caido.single().texto)
    }

    @Test
    fun fallas_con_los_latidos_que_pide_la_capa_medidos_a_la_hora_en_que_se_leyeron() {
        // la capa pide el latido de la red y los de las tareas que, viejas, dicen que el worker entero no corre (la web lee todos)
        assertEquals(listOf("hidrometria", "ingesta", "lluvia_nacional", "avisos", "rios", "pronostico"), HidroSenamhi.LATIDOS)
        val caidos = HidroSenamhi.LATIDOS.map { latido(it, ts = hace(5.0)) }
        assertEquals(listOf("sifec"), HidroSenamhi.fallasDeLatidos(caidos, AHORA_SALUD, AHORA_SALUD).map { it.codigo })
        // una copia de hace 4 h se mide con la hora en que se leyo, como Semaforo.zona: entonces la red estaba al dia
        val red = listOf(latido("hidrometria", ts = hace(5.0)))
        val hace4 = AHORA_SALUD - 4 * 3_600_000L
        assertEquals(emptyList<FallaFuente>(), HidroSenamhi.fallasDeLatidos(red, hace4, AHORA_SALUD))
        assertEquals(listOf("hidro_viejo"), HidroSenamhi.fallasDeLatidos(red, null, AHORA_SALUD).map { it.codigo })
        // sin latidos (no se pudieron pedir) no se afirma nada; sin el de la red tampoco, aunque el worker este caido
        assertEquals(emptyList<FallaFuente>(), HidroSenamhi.fallasDeLatidos(null, null, AHORA_SALUD))
        assertEquals(emptyList<FallaFuente>(), HidroSenamhi.fallasDeLatidos(caidos.drop(1), AHORA_SALUD, AHORA_SALUD))
    }

    // ---------- "hoy 10:00", "mañana 13:00", "ayer 23:30" o "17 dic 10:00" (lib/tiempo.js momentoPeru) ----------

    @Test
    fun momento_peru_con_el_dia_y_la_hora() {
        assertEquals("hoy 11:30", Tiempo.momentoPeru(Tiempo.parsearMs("2026-12-19T16:30:00Z")!!, AHORA_SALUD))
        assertEquals("ayer 23:30", Tiempo.momentoPeru(Tiempo.parsearMs("2026-12-19T04:30:00Z")!!, AHORA_SALUD))
        assertEquals("mañana 13:00", Tiempo.momentoPeru(Tiempo.parsearMs("2026-12-20T18:00:00Z")!!, AHORA_SALUD))
        assertEquals("17 dic 10:00", Tiempo.momentoPeru(Tiempo.parsearMs("2026-12-17T15:00:00Z")!!, AHORA_SALUD))
        assertEquals("30 dic 2025 10:00", Tiempo.momentoPeru(Tiempo.parsearMs("2025-12-30T15:00:00Z")!!, AHORA_SALUD))
    }
}
