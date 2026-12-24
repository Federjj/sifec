package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.ProximasReales.LEIDO
import pe.simpac.app.ProximasReales.filas
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Proximas
import pe.simpac.app.dominio.TarjetaProxima
import pe.simpac.app.dominio.Tiempo

/**
 * Los avisos de SENAMHI por lluvias que empiezan en los proximos dias (lib/nivel.js previsionDe, lib/zonaAhora.js
 * proximaZona y lib/alertas.js prepararProximas, frasePrevista, cuotaColor y textoZonas) con las filas reales del 23 dic
 * de 2026 a las 13:46 (ProximasReales). Los textos esperados son los que da la web con esas mismas filas a esa hora.
 */
class ProximasTest {
    /** Lo que muestra una fila de "Próximos días": nivel, rotulo, referencia, frase con su punto, zonas y cuota. */
    private data class Vista(val nivel: Nivel, val etiqueta: String, val referencia: String?, val frase: String, val zonas: String?, val cuota: String?)

    private fun vista(t: TarjetaProxima, depto: String?) = Vista(
        t.nivel, Proximas.etiqueta(t), t.alerta.referencia, Proximas.frasePrevista(t, depto) + ".",
        if (depto == null) Proximas.textoZonas(t.zonas) else null, if (depto != null) Proximas.cuotaColor(t, depto) else null,
    )

    private val A533 = "SENAMHI aviso 533"
    private val A532 = "SENAMHI aviso 532"

    @Test
    fun lo_que_viene_se_corta_a_la_hora_en_que_se_leyeron_las_alertas() {
        val min = 60_000L
        assertEquals(LEIDO - 4 * min, Proximas.corte(LEIDO - 4 * min, LEIDO))
        // unas alertas viejas (la copia guardada) lo sostienen a lo mas 90 min
        assertEquals(LEIDO - 90 * min, Proximas.corte(LEIDO - 5 * 60 * min, LEIDO))
        // sin esa hora, o con el reloj del telefono corrido hacia atras, ahora
        assertEquals(LEIDO, Proximas.corte(null, LEIDO))
        assertEquals(LEIDO, Proximas.corte(LEIDO + 10 * min, LEIDO))
    }

    @Test
    fun las_filas_reales_son_las_de_la_consulta() {
        assertEquals(24, filas.size)
        assertEquals(Tiempo.parsearMs("2026-12-23T18:46:00Z"), LEIDO)
        assertTrue(filas.all { it.tipo == "aviso" && Tiempo.parsearMs(it.desde)!! > LEIDO })
        assertEquals(6, ProximasReales.de("Cajamarca").size)
    }

    @Test
    fun cajamarca_en_mi_zona_como_la_web() {
        val l = Proximas.preparar(filas, "Cajamarca", LEIDO)
        assertEquals(
            listOf(
                Vista(
                    Nivel.ALERTA, "Aviso naranja", A533, "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca).",
                    null, "Rojo: 12 % de sus estaciones de lluvia",
                ),
                Vista(Nivel.ALERTA, "Aviso naranja", A533, "SENAMHI prevé lluvias de nivel naranja el viernes 25.", null, null),
                Vista(Nivel.AVISO, "Aviso amarillo", A533, "SENAMHI prevé lluvias de nivel amarillo el sábado 26.", null, null),
            ),
            l.aqui.map { vista(it, "Cajamarca") },
        )
        val jueves = l.aqui.first()
        assertEquals("aviso|SENAMHI aviso 533|2026-12-24|emergencia|alerta", jueves.clave)
        assertEquals("2026-12-24", jueves.dia)
        assertEquals(Nivel.EMERGENCIA, jueves.nivelOficial)
        assertTrue(jueves.parcial)
        assertEquals(listOf("Cajamarca"), jueves.zonas)
    }

    @Test
    fun cajamarca_el_resto_del_pais_por_dia_y_nivel_como_la_web() {
        val resto = Proximas.preparar(filas, "Cajamarca", LEIDO).resto
        assertEquals(
            listOf(
                Vista(Nivel.EMERGENCIA, "Aviso rojo", A533, "SENAMHI prevé lluvias de nivel rojo el jueves 24.", "Piura", null),
                Vista(Nivel.ALERTA, "Aviso naranja", A533, "SENAMHI prevé lluvias de nivel naranja el jueves 24.", "Lima", null),
                Vista(Nivel.AVISO, "Aviso naranja en parte", A532, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Lima.", "Lima", null),
                Vista(
                    Nivel.AVISO, "Aviso naranja en parte", A533, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ayacucho y Ica.",
                    "Ayacucho y Ica", null,
                ),
                Vista(Nivel.AVISO, "Aviso amarillo", A532, "SENAMHI prevé lluvias de nivel amarillo el jueves 24.", "Callao", null),
                Vista(Nivel.AVISO, "Aviso amarillo", A533, "SENAMHI prevé lluvias de nivel amarillo el jueves 24.", "Apurímac, Huánuco y Pasco", null),
                Vista(Nivel.EMERGENCIA, "Aviso rojo", A532, "SENAMHI prevé lluvias de nivel rojo el viernes 25.", "Tacna", null),
            ),
            resto.map { vista(it, null) },
        )
    }

    @Test
    fun sin_avisos_en_el_departamento_todo_va_al_resto_en_el_orden_de_la_web() {
        val l = Proximas.preparar(filas, "Loreto", LEIDO)
        assertTrue(l.aqui.isEmpty())
        assertEquals(
            listOf(
                "aviso|SENAMHI aviso 533|2026-12-24|emergencia|emergencia",
                "aviso|SENAMHI aviso 533|2026-12-24|emergencia|alerta",
                "aviso|SENAMHI aviso 533|2026-12-24|alerta|alerta",
                "aviso|SENAMHI aviso 532|2026-12-24|alerta|aviso",
                "aviso|SENAMHI aviso 533|2026-12-24|alerta|aviso",
                "aviso|SENAMHI aviso 532|2026-12-24|aviso|aviso",
                "aviso|SENAMHI aviso 533|2026-12-24|aviso|aviso",
                "aviso|SENAMHI aviso 532|2026-12-25|emergencia|emergencia",
                "aviso|SENAMHI aviso 533|2026-12-25|alerta|alerta",
                "aviso|SENAMHI aviso 533|2026-12-26|aviso|aviso",
            ),
            l.resto.map { it.clave },
        )
        // sin departamento (aun no se sabe la zona) no hay "aqui": todo es el resto
        assertEquals(l.resto.map { it.clave }, Proximas.preparar(filas, null, LEIDO).resto.map { it.clave })
        assertTrue(Proximas.preparar(filas, null, LEIDO).aqui.isEmpty())
        // la del 24 en Cajamarca en el resto del pais: "rojo en parte de Cajamarca" (sus zonas)
        assertEquals(
            "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca)",
            Proximas.frasePrevista(l.resto[1]),
        )
    }

    @Test
    fun lima_e_ica_con_la_parte_de_su_color() {
        assertEquals(
            listOf(
                Vista(Nivel.ALERTA, "Aviso naranja", A533, "SENAMHI prevé lluvias de nivel naranja el jueves 24.", null, null),
                Vista(
                    Nivel.AVISO, "Aviso naranja en parte", A532, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Lima.",
                    null, "Naranja: menos del 1 % de sus estaciones de lluvia",
                ),
            ),
            Proximas.preparar(filas, "Lima", LEIDO).aqui.map { vista(it, "Lima") },
        )
        val ica = Proximas.preparar(filas, "Ica", LEIDO)
        assertEquals(
            listOf(
                Vista(
                    Nivel.AVISO, "Aviso naranja en parte", A533, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ica.",
                    null, "Naranja: 9 % de sus estaciones de lluvia",
                ),
            ),
            ica.aqui.map { vista(it, "Ica") },
        )
        // en el resto del pais de Ica, el mismo aviso queda solo con Ayacucho
        val ayacucho = ica.resto.single { it.clave == "aviso|SENAMHI aviso 533|2026-12-24|alerta|aviso" }
        assertEquals("SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ayacucho", Proximas.frasePrevista(ayacucho))
        assertEquals("Ayacucho", Proximas.textoZonas(ayacucho.zonas))
        // Tacna: el rojo del viernes llega entero (con la ciudad)
        assertEquals(
            listOf(Vista(Nivel.EMERGENCIA, "Aviso rojo", A532, "SENAMHI prevé lluvias de nivel rojo el viernes 25.", null, null)),
            Proximas.preparar(filas, "Tacna", LEIDO).aqui.map { vista(it, "Tacna") },
        )
    }

    @Test
    fun la_linea_de_la_zona_solo_si_sube_el_nivel() {
        val texto = "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca)"
        for (n in listOf(Nivel.SIN_DATO, Nivel.NORMAL, Nivel.AVISO)) {
            val p = Proximas.zona(filas, "Cajamarca", n, LEIDO)
            assertEquals("con $n", texto, p?.texto)
            assertEquals(Nivel.ALERTA, p?.nivel)
            assertEquals("2026-12-24", p?.dia)
        }
        assertNull(Proximas.zona(filas, "Cajamarca", Nivel.ALERTA, LEIDO))
        assertNull(Proximas.zona(filas, "Cajamarca", Nivel.EMERGENCIA, LEIDO))
        // Lima: el naranja del 533 llega entero; con la zona en alerta ya no sube
        assertEquals("SENAMHI prevé lluvias de nivel naranja el jueves 24", Proximas.zona(filas, "Lima", Nivel.AVISO, LEIDO)?.texto)
        assertNull(Proximas.zona(filas, "Lima", Nivel.ALERTA, LEIDO))
        // Ica: el naranja llega a una parte y alli cuenta como aviso: con la zona en aviso, no sube
        val ica = Proximas.zona(filas, "Ica", Nivel.NORMAL, LEIDO)
        assertEquals("SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ica", ica?.texto)
        assertEquals(Nivel.AVISO, ica?.nivel)
        assertNull(Proximas.zona(filas, "Ica", Nivel.AVISO, LEIDO))
        // Tacna: el rojo del viernes sube aun con la zona en alerta
        assertEquals("SENAMHI prevé lluvias de nivel rojo el viernes 25", Proximas.zona(filas, "Tacna", Nivel.ALERTA, LEIDO)?.texto)
        assertNull(Proximas.zona(filas, "Tacna", Nivel.EMERGENCIA, LEIDO))
        // sin avisos que vengan en el departamento, nada
        assertNull(Proximas.zona(filas, "Loreto", Nivel.NORMAL, LEIDO))
    }

    @Test
    fun la_prevision_con_todo_lo_que_da_la_web() {
        val p = Proximas.prevision(filas, "Cajamarca", Nivel.NORMAL, LEIDO)!!
        assertEquals("SENAMHI aviso 533|2026-12-24|alerta", p.clave)
        assertEquals(A533, p.referencia)
        assertEquals("2026-12-24", p.dia)
        assertEquals("jueves 24", p.diaTexto)
        assertEquals(Nivel.ALERTA, p.nivel)
        assertEquals(Nivel.EMERGENCIA, p.nivelOficial)
        assertTrue(p.parcial)
        assertEquals("Lluvias de nivel rojo el jueves 24 dic. Lluvias, del 24 al 26 dic", p.detalle)
        val ica = Proximas.prevision(filas, "Ica", Nivel.NORMAL, LEIDO)!!
        assertEquals("SENAMHI aviso 533|2026-12-24|aviso", ica.clave)
        assertEquals(Nivel.AVISO, ica.nivel)
        assertEquals(Nivel.ALERTA, ica.nivelOficial)
        assertEquals("Lluvias de nivel naranja el jueves 24 dic. Lluvias, del 24 al 26 dic", ica.detalle)
        val tacna = Proximas.prevision(filas, "Tacna", Nivel.NORMAL, LEIDO)!!
        assertEquals("SENAMHI aviso 532|2026-12-25|emergencia", tacna.clave)
        assertFalse(tacna.parcial)
        assertEquals(
            "Lluvias de nivel rojo el viernes 25 dic. Lluvias de moderada a extrema intensidad en la costa centro y sur, del 23 al 25 dic",
            tacna.detalle,
        )
        // el departamento se compara sin tildes ni mayusculas; la frase lo nombra como se pidio (la web: previsionDe con depto)
        assertEquals(
            p.copy(texto = "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de CAJAMARCA)"),
            Proximas.prevision(filas, "CAJAMARCA", Nivel.NORMAL, LEIDO),
        )
    }

    @Test
    fun lo_que_ya_empezo_ya_no_es_de_los_proximos_dias() {
        val luego = Tiempo.parsearMs("2026-12-24T00:01:00-05:00")!!
        assertEquals(
            listOf("SENAMHI prevé lluvias de nivel naranja el viernes 25", "SENAMHI prevé lluvias de nivel amarillo el sábado 26"),
            Proximas.preparar(filas, "Cajamarca", luego).aqui.map { Proximas.frasePrevista(it, "Cajamarca") },
        )
        assertEquals("SENAMHI prevé lluvias de nivel naranja el viernes 25", Proximas.zona(filas, "Cajamarca", Nivel.NORMAL, luego)?.texto)
        // el mismo instante en que empieza ya no es proximo
        val empieza = Tiempo.parsearMs("2026-12-24T05:00:00Z")!!
        assertTrue(Proximas.preparar(filas, "Cajamarca", empieza).aqui.none { it.dia == "2026-12-24" })
    }

    @Test
    fun sin_filas_no_hay_nada() {
        assertNull(Proximas.zona(null, "Cajamarca", Nivel.NORMAL, LEIDO))
        assertNull(Proximas.zona(emptyList(), "Cajamarca", Nivel.NORMAL, LEIDO))
        assertNull(Proximas.zona(filas, null, Nivel.NORMAL, LEIDO))
        assertNull(Proximas.prevision(emptyList(), "Cajamarca", Nivel.NORMAL, LEIDO))
        val nada = Proximas.preparar(null, "Cajamarca", LEIDO)
        assertTrue(nada.aqui.isEmpty() && nada.resto.isEmpty())
        assertTrue(Proximas.preparar(emptyList(), "Cajamarca", LEIDO).resto.isEmpty())
        // una fila que no es un aviso por lluvias, sin fecha o sin nivel de aviso no se dice
        val raras = listOf(
            AlertaActual(tipo = "aviso_hidro", referencia = "SENAMHI hidro N.º 9", zona = "Cajamarca", nivel = "alerta", desde = "2026-12-24T05:00:00+00:00"),
            AlertaActual(tipo = "aviso", referencia = A533, zona = "Cajamarca", nivel = "alerta", desde = null),
            AlertaActual(tipo = "aviso", referencia = A533, zona = "Cajamarca", nivel = "normal", desde = "2026-12-24T05:00:00+00:00"),
        )
        assertNull(Proximas.zona(raras, "Cajamarca", Nivel.NORMAL, LEIDO))
        assertTrue(Proximas.preparar(raras, "Cajamarca", LEIDO).aqui.isEmpty())
    }

    @Test
    fun el_filtro_de_nivel_como_la_web() {
        fun claves(n: Nivel) = Proximas.preparar(filas, "Cajamarca", LEIDO, n).let { l -> l.aqui.map { it.clave } to l.resto.map { it.clave } }
        assertEquals(
            listOf("aviso|SENAMHI aviso 533|2026-12-24|emergencia|alerta", "aviso|SENAMHI aviso 533|2026-12-25|alerta|alerta") to
                listOf("aviso|SENAMHI aviso 533|2026-12-24|alerta|alerta"),
            claves(Nivel.ALERTA),
        )
        assertEquals(
            listOf("aviso|SENAMHI aviso 533|2026-12-26|aviso|aviso") to listOf(
                "aviso|SENAMHI aviso 532|2026-12-24|alerta|aviso",
                "aviso|SENAMHI aviso 533|2026-12-24|alerta|aviso",
                "aviso|SENAMHI aviso 532|2026-12-24|aviso|aviso",
                "aviso|SENAMHI aviso 533|2026-12-24|aviso|aviso",
            ),
            claves(Nivel.AVISO),
        )
        assertEquals(
            emptyList<String>() to listOf("aviso|SENAMHI aviso 533|2026-12-24|emergencia|emergencia", "aviso|SENAMHI aviso 532|2026-12-25|emergencia|emergencia"),
            claves(Nivel.EMERGENCIA),
        )
    }

    @Test
    fun porcentajes_dias_y_zonas_como_la_web() {
        assertEquals(
            listOf("12 %", "menos del 1 %", null, null, "30 %", "24 %", "25 %", "100 %", "menos del 1 %", "10 %", "58 %"),
            listOf(0.12, 0.009, 0.0, null, 0.3, 0.249, 0.2496, 1.0, 0.005, 0.0999, 0.587).map { Proximas.textoPorcentaje(it) },
        )
        assertEquals("Cajamarca, Piura y 2 más", Proximas.textoZonas(listOf("Piura", "Tumbes", "Cajamarca", "Lima"), "Cajamarca"))
        assertEquals("A, B y C", Proximas.textoZonas(listOf("A", "B", "C")))
        assertEquals("A y B", Proximas.textoZonas(listOf("A", "B")))
        assertEquals("", Proximas.textoZonas(emptyList()))
        assertEquals("miércoles 23", Proximas.textoDia("2026-12-23"))
        assertEquals("sábado 26", Proximas.textoDia("2026-12-26"))
        assertEquals("domingo 27", Proximas.textoDia("2026-12-27"))
        assertEquals("SENAMHI prevé lluvias de nivel rojo el domingo 20", Proximas.frase(Nivel.EMERGENCIA, Nivel.EMERGENCIA, "2026-12-20", "Cajamarca"))
        assertEquals(
            "SENAMHI prevé lluvias de nivel rojo el domingo 20 en parte de Piura y Tumbes",
            Proximas.frase(Nivel.AVISO, Nivel.EMERGENCIA, "2026-12-20", "Piura y Tumbes"),
        )
        assertEquals(
            "SENAMHI prevé lluvias de nivel naranja el domingo 20 (rojo en parte de Cajamarca)",
            Proximas.frase(Nivel.ALERTA, Nivel.EMERGENCIA, "2026-12-20", "Cajamarca"),
        )
    }
}
