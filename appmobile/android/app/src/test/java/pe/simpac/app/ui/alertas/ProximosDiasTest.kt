package pe.simpac.app.ui.alertas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.ProximasReales.LEIDO
import pe.simpac.app.ProximasReales.filas
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo

/**
 * El bloque "Próximos días" de Alertas (pages/Alertas.jsx ProximosDias y ListaProximas) con las filas reales del 23 dic de
 * 2026 a las 13:46 (ProximasReales): los textos son los de la web con esas filas a esa hora. En "Mi zona", los del
 * departamento con la parte de su color; en "Todo el país", primero "En Cajamarca" y despues "En el resto del país" con sus
 * departamentos. En silencio sin filas; si la consulta fallo, lo dice. Nunca cuentan en la lista ni en su resumen.
 */
class ProximosDiasTest {
    private val T533 = "Aviso N.º 533 de SENAMHI"
    private val T532 = "Aviso N.º 532 de SENAMHI"

    /** Las tres de Cajamarca, con la parte del rojo del jueves (en los dos filtros: la web les pasa el departamento). */
    private val CAJAMARCA = listOf(
        FilaProxima(
            "aviso|SENAMHI aviso 533|2026-12-24|emergencia|alerta", Nivel.ALERTA, "Aviso naranja", T533,
            "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca).", null, "Rojo: 12 % de sus estaciones de lluvia.",
        ),
        FilaProxima(
            "aviso|SENAMHI aviso 533|2026-12-25|alerta|alerta", Nivel.ALERTA, "Aviso naranja", T533,
            "SENAMHI prevé lluvias de nivel naranja el viernes 25.", null, null,
        ),
        FilaProxima(
            "aviso|SENAMHI aviso 533|2026-12-26|aviso|aviso", Nivel.AVISO, "Aviso amarillo", T533,
            "SENAMHI prevé lluvias de nivel amarillo el sábado 26.", null, null,
        ),
    )

    /** Lo que muestra una fila sin su clave: nivel, rotulo, titulo, frase, departamentos y cuota. */
    private fun vista(f: FilaProxima) = listOf(f.nivel, f.etiqueta, f.titulo, f.frase, f.zonas, f.cuota)

    @Test
    fun mi_zona_cajamarca_como_la_web() {
        val b = ProximosDias.bloque(filas, fallo = false, departamento = "Cajamarca", miZona = true, ahoraMs = LEIDO)!!
        assertFalse(b.fallo)
        assertNull(b.subtituloAqui)
        assertEquals(CAJAMARCA, b.aqui)
        // en "Mi zona" no va el resto del pais
        assertNull(b.subtituloResto)
        assertTrue(b.resto.isEmpty())
        assertTrue(b.pie)
        // los textos fijos de la web
        assertEquals("Próximos días", ProximosDias.TITULO)
        assertEquals("Todavía no rigen: el nivel de hoy no los cuenta. Fuente: SENAMHI (avisos oficiales).", ProximosDias.PIE)
        assertEquals("Ver los avisos", ProximosDias.VER_AVISOS)
        assertEquals("https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos", ProximosDias.ENLACE)
    }

    @Test
    fun todo_el_pais_primero_el_departamento_y_despues_el_resto() {
        val b = ProximosDias.bloque(filas, fallo = false, departamento = "Cajamarca", miZona = false, ahoraMs = LEIDO)!!
        assertEquals("En Cajamarca", b.subtituloAqui)
        assertEquals(CAJAMARCA, b.aqui)
        assertEquals("En el resto del país", b.subtituloResto)
        assertEquals(
            listOf(
                listOf(Nivel.EMERGENCIA, "Aviso rojo", T533, "SENAMHI prevé lluvias de nivel rojo el jueves 24.", "Piura", null),
                listOf(Nivel.ALERTA, "Aviso naranja", T533, "SENAMHI prevé lluvias de nivel naranja el jueves 24.", "Lima", null),
                listOf(Nivel.AVISO, "Aviso naranja en parte", T532, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Lima.", "Lima", null),
                listOf(
                    Nivel.AVISO, "Aviso naranja en parte", T533, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ayacucho y Ica.",
                    "Ayacucho y Ica", null,
                ),
                listOf(Nivel.AVISO, "Aviso amarillo", T532, "SENAMHI prevé lluvias de nivel amarillo el jueves 24.", "Callao", null),
                listOf(Nivel.AVISO, "Aviso amarillo", T533, "SENAMHI prevé lluvias de nivel amarillo el jueves 24.", "Apurímac, Huánuco y Pasco", null),
                listOf(Nivel.EMERGENCIA, "Aviso rojo", T532, "SENAMHI prevé lluvias de nivel rojo el viernes 25.", "Tacna", null),
            ),
            b.resto.map { vista(it) },
        )
        assertTrue(b.pie)
    }

    @Test
    fun sin_avisos_en_el_departamento() {
        // Loreto: nada en "Mi zona" (en silencio); en "Todo el país", solo el resto, sin "En Loreto"
        assertNull(ProximosDias.bloque(filas, false, "Loreto", miZona = true, ahoraMs = LEIDO))
        val pais = ProximosDias.bloque(filas, false, "Loreto", miZona = false, ahoraMs = LEIDO)!!
        assertNull(pais.subtituloAqui)
        assertTrue(pais.aqui.isEmpty())
        assertEquals("En el resto del país", pais.subtituloResto)
        assertEquals(10, pais.resto.size)
        assertEquals("SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca).", pais.resto[1].frase)
        assertEquals("Cajamarca", pais.resto[1].zonas)
        assertTrue(pais.pie)
        // sin la zona todavia, lo mismo
        assertNull(ProximosDias.bloque(filas, false, "", miZona = true, ahoraMs = LEIDO))
        assertEquals(pais.resto, ProximosDias.bloque(filas, false, "", miZona = false, ahoraMs = LEIDO)!!.resto)
    }

    @Test
    fun lima_e_ica_con_la_parte_de_su_color() {
        assertEquals(
            listOf(
                listOf(Nivel.ALERTA, "Aviso naranja", T533, "SENAMHI prevé lluvias de nivel naranja el jueves 24.", null, null),
                listOf(
                    Nivel.AVISO, "Aviso naranja en parte", T532, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Lima.", null,
                    "Naranja: menos del 1 % de sus estaciones de lluvia.",
                ),
            ),
            ProximosDias.bloque(filas, false, "Lima", miZona = true, ahoraMs = LEIDO)!!.aqui.map { vista(it) },
        )
        assertEquals(
            listOf(
                listOf(
                    Nivel.AVISO, "Aviso naranja en parte", T533, "SENAMHI prevé lluvias de nivel naranja el jueves 24 en parte de Ica.", null,
                    "Naranja: 9 % de sus estaciones de lluvia.",
                ),
            ),
            ProximosDias.bloque(filas, false, "Ica", miZona = true, ahoraMs = LEIDO)!!.aqui.map { vista(it) },
        )
    }

    @Test
    fun en_silencio_sin_filas_y_con_la_consulta_fallida_lo_dice() {
        // sin filas (ningun aviso empieza en los proximos dias, la base sin esas columnas o aun sin leer): nada
        for (f in listOf<List<AlertaActual>?>(emptyList(), null)) {
            assertNull(ProximosDias.bloque(f, false, "Cajamarca", miZona = true, ahoraMs = LEIDO))
            assertNull(ProximosDias.bloque(f, false, "Cajamarca", miZona = false, ahoraMs = LEIDO))
        }
        // lo que ya empezo tampoco (esta en la lista de arriba)
        assertNull(ProximosDias.bloque(filas, false, "Cajamarca", miZona = false, ahoraMs = filas.maxOf { Tiempo.parsearMs(it.desde)!! }))
        // la consulta fallo: el texto de la web con su "Reintentar", sin filas ni pie, en los dos filtros
        for (miZona in listOf(true, false)) {
            val b = ProximosDias.bloque(null, fallo = true, departamento = "Cajamarca", miZona = miZona, ahoraMs = LEIDO)!!
            assertTrue(b.fallo)
            assertTrue(b.aqui.isEmpty() && b.resto.isEmpty())
            assertNull(b.subtituloAqui)
            assertNull(b.subtituloResto)
            assertFalse(b.pie)
        }
        assertEquals("No se pudo consultar los avisos de SENAMHI que empiezan en los próximos días.", ProximosDias.FALLO)
    }

    @Test
    fun lo_que_queda_en_pantalla_con_cada_respuesta_de_la_consulta() {
        val vacio = EstadoAlertas(departamento = "Cajamarca", zonaLeida = true)
        // llegaron: las filas, sin fallo
        val llegaron = AlertasViewModel.conProximas(vacio, Resultado(filas, LEIDO, false))
        assertEquals(filas, llegaron.proximas)
        assertFalse(llegaron.falloProximas)
        assertEquals(CAJAMARCA, llegaron.proximos(soloMiZona = true, ahoraMs = LEIDO)!!.aqui)
        // fallo sin filas que mostrar: lo dice
        val fallo = AlertasViewModel.conProximas(vacio, null)
        assertTrue(fallo.falloProximas)
        assertTrue(fallo.proximos(soloMiZona = true, ahoraMs = LEIDO)!!.fallo)
        // fallo con las de antes en pantalla: quedan esas, sin fallo
        val recarga = AlertasViewModel.conProximas(llegaron, null)
        assertEquals(filas, recarga.proximas)
        assertFalse(recarga.falloProximas)
        // una consulta que vuelve a responder borra el fallo
        assertFalse(AlertasViewModel.conProximas(fallo, Resultado(filas, LEIDO, false)).falloProximas)
        // la base sin esas columnas: en silencio
        val sinColumna = AlertasViewModel.conProximas(fallo, Resultado(null, LEIDO, false))
        assertNull(sinColumna.proximas)
        assertFalse(sinColumna.falloProximas)
        assertNull(sinColumna.proximos(soloMiZona = false, ahoraMs = LEIDO))
    }

    @Test
    fun lo_que_empezo_despues_de_leer_la_lista_sigue_en_el_bloque_hasta_recargar() {
        // el 533 del jueves 24 empieza a las 00:00; la lista se leyo a las 23:58 y no lo trae: sigue en "Próximos días"
        val jueves = Tiempo.parsearMs("2026-12-24T05:00:00Z")!!
        val leida = AlertasViewModel.conProximas(
            EstadoAlertas(departamento = "Cajamarca", zonaLeida = true, obtenidoEn = jueves - 2 * 60_000L), Resultado(filas, jueves - 2 * 60_000L, false),
        )
        assertEquals(CAJAMARCA, leida.proximos(soloMiZona = true, ahoraMs = jueves + 10 * 60_000L)!!.aqui)
        // leida otra vez, ya esta en la lista: el bloque empieza en el viernes 25
        val recargada = leida.copy(obtenidoEn = jueves + 9 * 60_000L)
        assertEquals(CAJAMARCA.drop(1), recargada.proximos(soloMiZona = true, ahoraMs = jueves + 10 * 60_000L)!!.aqui)
        // y una lista vieja no lo sostiene mas de 90 min
        assertEquals(CAJAMARCA.drop(1), leida.proximos(soloMiZona = true, ahoraMs = jueves + 91 * 60_000L)!!.aqui)
    }

    @Test
    fun no_cuentan_en_la_lista_ni_en_su_resumen() {
        // un aviso que ya rige en Cajamarca: es lo unico que cuenta, con o sin los de los proximos dias
        val rige = AlertaActual(
            tipo = "aviso", referencia = "SENAMHI aviso 530", zona = "Cajamarca", nivel = "aviso", ts = "2026-12-23T10:00:00-05:00",
            desde = "2026-12-23T05:00:00Z", hasta = "2026-12-24T04:59:00Z", cobertura = 0.9, en_capital = true,
        )
        val sin = EstadoAlertas(departamento = "Cajamarca", zonaLeida = true, todas = listOf(rige))
        val con = AlertasViewModel.conProximas(sin, Resultado(filas, LEIDO, false))
        for (miZona in listOf(true, false)) {
            assertEquals(sin.tarjetasCon(miZona), con.tarjetasCon(miZona))
            val oficiales = con.tarjetasCon(miZona).count { it.oficial }
            assertEquals(1, oficiales)
            assertEquals("1 alerta o aviso oficial en ${con.ambito(miZona)}", TarjetasAlertas.resumen(oficiales, con.ambito(miZona)))
        }
        assertEquals(listOf(rige), con.todas)
        assertEquals(Alertas.contar(sin.todas), Alertas.contar(con.todas))
        // tampoco cambian el nivel de las alertas de la zona
        assertEquals(Nivel.AVISO, Alertas.nivelEnZona(rige))
    }

    @Test
    fun el_filtro_de_nivel_como_la_web() {
        // con el filtro de nivel (el nivel con el que cuentan), solo los de ese nivel; sin ninguno, en silencio
        val amarillo = ProximosDias.bloque(filas, false, "Cajamarca", miZona = false, ahoraMs = LEIDO, nivel = Nivel.AVISO)!!
        assertEquals(listOf("SENAMHI prevé lluvias de nivel amarillo el sábado 26."), amarillo.aqui.map { it.frase })
        assertTrue(amarillo.resto.all { it.nivel == Nivel.AVISO })
        assertEquals(4, amarillo.resto.size)
        assertNull(ProximosDias.bloque(filas, false, "Cajamarca", miZona = true, ahoraMs = LEIDO, nivel = Nivel.NORMAL))
    }
}
