package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.dominio.AvisosHidro
import pe.simpac.app.dominio.AvisosTramo
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoTabla
import pe.simpac.app.dominio.LugarAviso
import pe.simpac.app.dominio.PasoRio
import pe.simpac.app.dominio.PasoTrazo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo

/**
 * Donde queda la estacion de un aviso hidrologico y si es de tu tramo (AvisosHidro; zonaAhora.js ubicarAvisoHidro y
 * avisosHidroCerca), con los avisos 1949 (Cacao) y 1924 (Requena) y las filas de la tabla estacion del 22 dic de 2026
 * (AvisosReales).
 */
class AvisosHidroTest {
    private val AHORA = Tiempo.parsearMs("2026-12-22T22:30:00-05:00")!!
    private val CAJAMARCA = Coord(-7.1617, -78.5128)
    private val REQUENA = Coord(-5.0630, -73.8560)   // el pueblo: la estacion queda a 3 km

    private val A1949 = AvisosReales.aviso(1949)
    private val A1924 = AvisosReales.aviso(1924)
    private val TABLA = AvisosReales.tabla()

    /** La lectura real de ANA de la estacion Cacao (con su posicion). */
    private val CACAO_ANA = AvisosReales.lecturas.first { it.estacion == "Cacao" }

    /** Un rio largo cuyo trazo pasa entre 30 y 50 km: lo que separar supone si no se le dice nada. */
    private val LARGO_MEDIO = PasoRio(corto = false, trazo = PasoTrazo.MEDIO)

    /** Un rio corto que pasa por tu zona. */
    private val CORTO_CERCA = PasoRio(corto = true, trazo = PasoTrazo.CERCA)

    private fun separar(
        avisos: List<AvisoHidro>,
        centro: Coord = CAJAMARCA,
        tabla: TablaEstaciones? = TABLA,
        estado: EstadoTabla = EstadoTabla.LISTA,
        lecturas: List<CaudalActual> = emptyList(),
        ahora: Long = AHORA,
        paso: () -> PasoRio = { LARGO_MEDIO },
    ): AvisosTramo = AvisosHidro.separar(avisos, centro, tabla, estado, lecturas, ahora, paso)

    /** Una lista que cuenta cuantas veces se lee una fila (los recorridos de AbstractList pasan por get). */
    private class ListaContada<T>(private val xs: List<T>) : AbstractList<T>() {
        var lecturas = 0
        override val size: Int get() = xs.size
        override fun get(index: Int): T {
            lecturas++
            return xs[index]
        }
    }

    @Test
    fun el_nombre_comparable_es_el_de_la_web() {
        assertEquals("cacao", AvisosHidro.claveNombre("CACAO"))
        assertEquals("cacao", AvisosHidro.claveNombre(" Cacao "))
        assertEquals("jesus tunel", AvisosHidro.claveNombre("JESÚS  TÚNEL"))
        // la puntuacion pasa a espacio (zonaRio.js claveNombre)
        assertEquals("pte coata unocolla", AvisosHidro.claveNombre("Pte. Coata-Unocolla"))
        assertEquals("", AvisosHidro.claveNombre(null))
    }

    @Test
    fun ubicar_248_avisos_no_recorre_la_tabla() {
        // las dos busquedas se arman una sola vez al convertirla: despues, ninguna fila se vuelve a leer
        val filas = ListaContada(AvisosReales.estaciones)
        val tabla = TablaEstaciones(filas)
        assertTrue(filas.lecturas > 0)
        filas.lecturas = 0
        val avisos = List(248) { i ->
            when (i % 3) {
                0 -> A1949.copy(numero = 3000 + i)                                    // por su codigo
                1 -> A1949.copy(numero = 3000 + i, ce = "999$i")                      // por el nombre del titulo
                else -> A1949.copy(numero = 3000 + i, ce = null, titulo = "AVISO HIDROLÓGICO N° $i - ESTACIÓN NINGUNA $i")
            }
        }
        avisos.forEach { AvisosHidro.ubicar(it, tabla, emptyList()) }
        val t = AvisosHidro.separar(avisos, CAJAMARCA, tabla, EstadoTabla.LISTA, emptyList(), AHORA)
        assertEquals(248, t.otros.size)
        assertEquals(0, filas.lecturas)
    }

    @Test
    fun la_tabla_busca_por_codigo_y_por_nombre() {
        assertEquals(10, TABLA.total)
        assertEquals("CACAO", TABLA.porCodigo("220405")?.nombre)
        assertEquals("REQUENA", TABLA.porCodigo(" 250101 ")?.nombre)
        assertNull(TABLA.porCodigo("999999"))
        assertNull(TABLA.porCodigo(""))
        assertNull(TABLA.porCodigo(null))
        // por nombre, la primera con posicion (hay dos CACAO y tres REQUENA)
        assertEquals("220405", TABLA.porNombre("cacao")?.cod)
        assertEquals("105095", TABLA.porNombre("requena")?.cod)
        // la primera fila de un codigo manda; sin posicion no se ubica, ni por codigo ni por nombre
        val t = TablaEstaciones(
            listOf(
                EstacionSenamhi("1", "SIN SITIO"), EstacionSenamhi("1", "OTRA", lat = -5.0, lon = -75.0),
                EstacionSenamhi("2", "SIN SITIO", lat = -6.0, lon = -76.0),
            ),
        )
        assertNull(t.porCodigo("1"))
        assertEquals("2", t.porNombre("sin sitio")?.cod)
    }

    @Test
    fun se_ubica_por_su_codigo_por_el_nombre_en_ana_o_por_el_nombre_en_la_tabla() {
        val cacao = LugarAviso("Cacao", -5.8837, -78.9625)
        // por su codigo (ce), en la tabla
        assertEquals(cacao, AvisosHidro.ubicar(A1949, TABLA, emptyList()))
        // el ce tambien llega como numero
        val numero = JsonSifec.decodeFromString(AvisoHidro.serializer(), """{"numero":1949,"titulo":"INCREMENTO DEL NIVEL DEL RÍO CHUNCHUCA - ESTACIÓN CACAO","ce":220405}""")
        assertEquals("220405", numero.ce)
        assertEquals(cacao, AvisosHidro.ubicar(numero, TABLA, emptyList()))
        // sin codigo (o con uno que la tabla no tiene): por el nombre del titulo entre las lecturas de ANA del rio, antes que en la tabla
        val sinCe = A1949.copy(ce = null)
        val anaMovida = CACAO_ANA.copy(lat = -5.90, lon = -78.95)
        assertEquals(LugarAviso("Cacao", -5.90, -78.95), AvisosHidro.ubicar(sinCe, TABLA, listOf(anaMovida)))
        assertEquals(LugarAviso("Cacao", -5.90, -78.95), AvisosHidro.ubicar(A1949.copy(ce = "999999"), TABLA, listOf(anaMovida)))
        // una lectura sin posicion no sirve: queda la tabla
        assertEquals(cacao, AvisosHidro.ubicar(sinCe, TABLA, listOf(CACAO_ANA.copy(lat = null, lon = null))))
        // sin la tabla, la lectura de ANA
        assertEquals(cacao, AvisosHidro.ubicar(A1949, null, listOf(CACAO_ANA)))
        // sin nada con que ubicarlo, o con un titulo que no nombra su estacion
        assertNull(AvisosHidro.ubicar(A1949, null, emptyList()))
        assertNull(AvisosHidro.ubicar(AvisoHidro(numero = 950, titulo = "AVISO HIDROLÓGICO N° 950 - RÍO NAMORA", nivel = 4), TABLA, listOf(CACAO_ANA)))
    }

    @Test
    fun el_1949_es_de_otro_tramo_para_cajamarca_y_el_1924_de_tu_tramo_en_requena() {
        // Cacao queda a 151 km de Cajamarca: otro tramo, con su estacion y su distancia
        val caj = separar(listOf(A1949))
        assertTrue(caj.locales.isEmpty() && caj.sinUbicar.isEmpty() && caj.pendientes.isEmpty())
        val otro = caj.otros.single()
        assertEquals("Cacao", otro.nombre)
        assertEquals(150.5, otro.km!!, 0.5)
        // la estacion de Requena queda a 3 km del pueblo: de tu tramo
        val req = separar(listOf(A1924), centro = REQUENA)
        val local = req.locales.single()
        assertEquals("Requena", local.nombre)
        assertEquals(3.0, local.km!!, 0.1)
        assertTrue(req.otros.isEmpty())
    }

    @Test
    fun sin_poder_ubicarlo_nunca_pasa_a_otro_tramo_por_falta_de_datos() {
        // la tabla no se pudo leer y ANA no tiene la estacion: puede ser de tu tramo (se dira que no se pudo ubicar)
        val caida = separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR)
        assertEquals(listOf("Cacao"), caida.sinUbicar.map { it.nombre })
        assertNull(caida.sinUbicar.single().km)
        assertTrue(caida.otros.isEmpty() && caida.locales.isEmpty())
        // "lista" sin la tabla no es lista
        assertEquals(1, separar(listOf(A1949), tabla = null, estado = EstadoTabla.LISTA).sinUbicar.size)
        // con la tabla caida, la lectura de ANA de Cacao (con su posicion) lo ubica: otro tramo
        assertEquals(1, separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, lecturas = listOf(CACAO_ANA)).otros.size)
        // mientras la tabla llega, espera
        val esperando = separar(listOf(A1949), tabla = null, estado = EstadoTabla.CARGANDO)
        assertEquals(listOf(A1949), esperando.pendientes)
        assertTrue(esperando.otros.isEmpty() && esperando.sinUbicar.isEmpty())
        // la tabla se leyo y no tiene su estacion: es de otro tramo, sin distancia
        val sinCacao = TablaEstaciones(AvisosReales.estaciones.filter { it.nombre != "CACAO" })
        val otro = separar(listOf(A1949), tabla = sinCacao).otros.single()
        assertEquals("Cacao", otro.nombre)
        assertNull(otro.km)
    }

    @Test
    fun un_rio_corto_que_pasa_por_tu_zona_cuenta_entero() {
        val sinCacao = TablaEstaciones(AvisosReales.estaciones.filter { it.nombre != "CACAO" })
        // corto y pasa por tu zona: de tu tramo aunque su estacion no se ubique
        assertEquals(1, separar(listOf(A1949), tabla = sinCacao, paso = { CORTO_CERCA }).locales.size)
        // corto pero sin su trazo no se sabe si pasa: puede ser de tu tramo
        assertEquals(1, separar(listOf(A1949), tabla = sinCacao, paso = { PasoRio(true, PasoTrazo.SIN_TRAZO) }).sinUbicar.size)
        // largo (o corto que no pasa por tu zona): otro tramo
        assertEquals(1, separar(listOf(A1949), tabla = sinCacao, paso = { LARGO_MEDIO }).otros.size)
        assertEquals(1, separar(listOf(A1949), tabla = sinCacao, paso = { PasoRio(true, PasoTrazo.MEDIO) }).otros.size)
        // ubicado no se pregunta (medir el trazo cuesta)
        var preguntas = 0
        separar(listOf(A1949), paso = { preguntas++; CORTO_CERCA })
        assertEquals(0, preguntas)
        // sin ubicar, se pregunta una sola vez por rio aunque tenga varios avisos
        separar(listOf(A1949, A1949.copy(numero = 1950), A1949.copy(numero = 1951)), tabla = sinCacao, paso = { preguntas++; CORTO_CERCA })
        assertEquals(1, preguntas)
        // ubicado a mas de 50 km es de otro tramo aunque el rio sea corto
        assertEquals(1, separar(listOf(A1949), paso = { CORTO_CERCA }).otros.size)
    }

    @Test
    fun el_aviso_sin_ubicar_de_un_rio_que_pasa_lejos_es_de_otro_tramo() {
        // todo el trazo a mas de 50 km (el Huayllabamba pasa a 140 km de Cajamarca): su estacion, sobre el rio, tambien;
        // ni con la tabla caida ni mientras llega se dice que puede ser de tu tramo (zonaAhora.js: solo traCerca)
        val lejos = { PasoRio(corto = true, trazo = PasoTrazo.LEJOS) }
        for (estado in EstadoTabla.entries) {
            val t = separar(listOf(A1949), tabla = null, estado = estado, paso = lejos)
            assertEquals(estado.name, 1, t.otros.size)
            assertTrue(estado.name, t.sinUbicar.isEmpty() && t.pendientes.isEmpty() && t.locales.isEmpty())
        }
        // un rio largo, igual
        assertEquals(1, separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, paso = { PasoRio(false, PasoTrazo.LEJOS) }).otros.size)
        // entre 30 y 50 km una estacion suya puede quedar a 50 km o menos: con la tabla caida, sin ubicar
        assertEquals(1, separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, paso = { LARGO_MEDIO }).sinUbicar.size)
        // y lo que viene tampoco se anuncia
        val antes = Tiempo.parsearMs("2026-12-22T05:00:00-05:00")!!
        assertTrue(separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, ahora = antes, paso = lejos).proximos.isEmpty())
    }

    @Test
    fun mientras_llegan_los_trazos_el_aviso_sin_ubicar_espera() {
        val sinCacao = TablaEstaciones(AvisosReales.estaciones.filter { it.nombre != "CACAO" })
        val corto = { PasoRio(corto = true, trazo = PasoTrazo.EN_CAMINO) }
        val largo = { PasoRio(corto = false, trazo = PasoTrazo.EN_CAMINO) }
        // un rio corto puede pasar por tu zona: espera aunque la tabla este lista (antes decia "puede ser de tu tramo" y
        // al llegar un trazo lejano la zona se desdecia)
        val t = separar(listOf(A1949), tabla = sinCacao, paso = corto)
        assertEquals(listOf(A1949), t.pendientes)
        assertTrue(t.sinUbicar.isEmpty() && t.otros.isEmpty() && t.locales.isEmpty())
        assertEquals(listOf(A1949), separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, paso = corto).pendientes)
        // uno largo con la tabla lista que no lo tiene: otro tramo, como siempre
        assertEquals(1, separar(listOf(A1949), tabla = sinCacao, paso = largo).otros.size)
        // uno largo con la tabla caida o en camino: espera el trazo (si pasa lejos sera de otro tramo)
        assertEquals(listOf(A1949), separar(listOf(A1949), tabla = null, estado = EstadoTabla.ERROR, paso = largo).pendientes)
        assertEquals(listOf(A1949), separar(listOf(A1949), tabla = null, estado = EstadoTabla.CARGANDO, paso = largo).pendientes)
    }

    @Test
    fun los_de_descenso_los_vencidos_y_los_que_vienen() {
        assertEquals(AvisosTramo(), separar(listOf(A1949.copy(sentido = "descenso"))))
        // el 1924 termina el 23 dic a las 12:00
        assertEquals(AvisosTramo(), separar(listOf(A1924), centro = REQUENA, ahora = Tiempo.parsearMs("2026-12-23T12:30:00-05:00")!!))
        assertFalse(AvisosHidro.hayVivos(listOf(A1949.copy(sentido = "descenso")), AHORA))
        assertTrue(AvisosHidro.hayVivos(listOf(A1949), AHORA))
        // el 1949 empieza el 22 dic a las 06:00: antes, solo se anuncia si es de tu tramo
        val antes = Tiempo.parsearMs("2026-12-22T05:00:00-05:00")!!
        assertTrue(separar(listOf(A1949), ahora = antes).proximos.isEmpty())
        val cerca = separar(listOf(A1949), centro = Coord(-5.90, -78.95), ahora = antes)
        assertEquals(listOf(A1949), cerca.proximos)
        assertTrue(cerca.locales.isEmpty() && cerca.otros.isEmpty())
        // sin estacion ubicable, el de un rio corto que pasa por tu zona
        val sinCacao = TablaEstaciones(AvisosReales.estaciones.filter { it.nombre != "CACAO" })
        assertEquals(listOf(A1949), separar(listOf(A1949), tabla = sinCacao, ahora = antes, paso = { CORTO_CERCA }).proximos)
        assertTrue(separar(listOf(A1949), tabla = sinCacao, ahora = antes).proximos.isEmpty())
    }
}
