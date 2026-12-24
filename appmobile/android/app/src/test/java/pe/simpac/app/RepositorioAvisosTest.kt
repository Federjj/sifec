package pe.simpac.app

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.Repositorio
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Salud
import pe.simpac.app.ui.inicio.CopiaInicio

/**
 * Lo que Inicio pide para ubicar los avisos hidrologicos y medir los rios, contra un servidor local (nunca Supabase): la
 * tabla estacion entera por paginas, convertida fuera del hilo de quien la pide y guardada 12 h; los trazos del pais
 * bajados y convertidos una sola vez para Inicio y el mapa (cauces_pais, 12 h, como todo lo que casi no cambia); las
 * senales de los rios del pais convertidas en `calculo` y con sus plazos de siempre (5 y 10 min).
 */
class RepositorioAvisosTest {
    /** Una peticion: la tabla de la direccion y sus parametros ya decodificados. */
    private class Pedido(val tabla: String, val params: Map<String, String>)

    /** Responde segun la tabla y los parametros de cada GET, y guarda cada peticion. */
    private class Servidor(private val responder: (Pedido) -> String) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val base = "http://127.0.0.1:${socket.localPort}"
        val pedidos = CopyOnWriteArrayList<Pedido>()

        init {
            thread(isDaemon = true, name = "servidor-avisos") {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { atender(s) }
                }
            }
        }

        private fun atender(s: Socket) {
            try {
                s.use {
                    val entrada = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val primera = entrada.readLine()
                    if (primera.isNullOrEmpty()) return
                    while (true) {
                        val linea = entrada.readLine() ?: return
                        if (linea.isEmpty()) break
                    }
                    // "GET /rest/v1/estacion?select=...&offset=0 HTTP/1.1"
                    val ruta = primera.split(" ")[1]
                    val tabla = ruta.substringBefore('?').removePrefix("/rest/v1/")
                    val params = ruta.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { p ->
                        URLDecoder.decode(p.substringBefore('='), "UTF-8") to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8")
                    }
                    val pedido = Pedido(tabla, params)
                    pedidos.add(pedido)
                    val bytes = responder(pedido).toByteArray(Charsets.UTF_8)
                    val cabecera = "HTTP/1.1 200 Prueba\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().apply {
                        write(cabecera.toByteArray(Charsets.ISO_8859_1))
                        write(bytes)
                        flush()
                    }
                }
            } catch (_: Exception) {
                // el cliente corto la conexion
            }
        }

        override fun close() = socket.close()
    }

    /** Un despachador que cuenta los bloques que le llegan y los corre en Dispatchers.Default. */
    private class Contado : CoroutineDispatcher() {
        val veces = AtomicInteger()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            veces.incrementAndGet()
            Dispatchers.Default.dispatch(context, block)
        }
    }

    private lateinit var carpeta: File

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-avisos-prueba").toFile()
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String, calculo: CoroutineDispatcher = Dispatchers.Default) =
        Repositorio(ClienteSupabase(base, "clave-de-prueba"), ClienteApi(), CacheDisco(carpeta), calculo)

    /** Las 1011 filas de la tabla estacion: la 220405 es la real de CACAO; las demas, de prueba. */
    private val FILAS = (0 until 1011).map { i ->
        if (i == 400) """{"cod":"220405","nombre":"CACAO","lat":-5.8837,"lon":-78.9625}"""
        else """{"cod":"${"%06d".format(i)}","nombre":"ESTACION $i","lat":-5.0,"lon":-75.0}"""
    }

    /** Responde la tabla estacion como PostgREST: a lo mas `limit` filas desde `offset`. */
    private fun tablaEstacion(p: Pedido): String {
        val desde = p.params["offset"]?.toInt() ?: 0
        val cuantas = p.params["limit"]?.toInt() ?: 1000
        return FILAS.drop(desde).take(cuantas).joinToString(",", "[", "]")
    }

    @Test
    fun la_tabla_de_estaciones_se_pide_por_paginas_se_convierte_en_calculo_y_dura_12_horas() {
        Servidor { p -> if (p.tabla == "estacion") tablaEstacion(p) else "[]" }.use { s ->
            val calculo = Contado()
            val repo = repositorio(s.base, calculo)
            val r = runBlocking { repo.estacionesSenamhi() }
            assertFalse(r.deCache)
            assertEquals(1011, r.dato.total)
            assertEquals("CACAO", r.dato.porCodigo("220405")?.nombre)
            assertEquals("220405", r.dato.porNombre("cacao")?.cod)
            assertTrue(calculo.veces.get() > 0)
            // dos paginas de a lo mas 1000, ordenadas por codigo, solo con lo que hace falta
            assertEquals(listOf("0", "1000"), s.pedidos.map { it.params["offset"] })
            for (p in s.pedidos) {
                assertEquals("estacion", p.tabla)
                assertEquals("cod,nombre,lat,lon", p.params["select"])
                assertEquals("cod", p.params["order"])
                assertEquals("1000", p.params["limit"])
            }
            // la segunda vez no va a la red
            assertEquals(1011, runBlocking { repo.estacionesSenamhi() }.dato.total)
            assertEquals(2, s.pedidos.size)
            // otra apertura de la app dentro de las 12 h: la copia en disco (la tabla entera), sin ir a la red
            val otra = runBlocking { repositorio(s.base).estacionesSenamhi() }
            assertFalse(otra.deCache)
            assertEquals(1011, otra.dato.total)
            assertEquals(2, s.pedidos.size)
        }
    }

    /** rio_cauce_mapa como lo pide caucesPais (con su trazo) y sus estaciones de SENAMHI. */
    private val CAUCES = """[{"rio_ana":"crisnejas","rio":"Crisnejas","nombre":"Río Crisnejas","departamento":"Cajamarca, La Libertad","estaciones":["San Marcos"],"km":47.82,"vigilado":false,"cauce_lejos":{"type":"MultiLineString","coordinates":[[[-78.30,-7.20],[-78.00,-7.40],[-77.80,-7.60]]]}}]"""
    private val SENAMHI = """[{"rio_ana":"crisnejas","estaciones_senamhi":["221801"]}]"""

    @Test
    fun los_trazos_de_inicio_y_los_del_mapa_salen_de_una_sola_descarga() {
        Servidor { p ->
            when {
                p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                p.tabla == "rio_cauce_mapa" -> SENAMHI
                else -> "[]"
            }
        }.use { s ->
            val calculo = Contado()
            val repo = repositorio(s.base, calculo)
            val trazos = runBlocking { repo.trazosPais() }
            assertEquals(setOf("crisnejas"), trazos.dato.keys)
            assertEquals(listOf("221801"), trazos.dato.getValue("crisnejas").senamhi)
            assertTrue(calculo.veces.get() > 0)
            // el mapa lee las mismas filas (caucesPais) sin volver a bajarlas, e Inicio tampoco las vuelve a pedir
            val cauces = runBlocking { repo.caucesPais() }
            assertEquals(listOf("crisnejas"), cauces.dato.map { it.rio_ana })
            assertEquals(47.82, cauces.dato.single().km!!, 0.0)
            runBlocking { repo.trazosPais() }
            runBlocking { repositorio(s.base).trazosPais() }
            assertEquals(1, s.pedidos.count { it.params["select"].orEmpty().contains("cauce_lejos") })
            assertEquals(1, s.pedidos.count { it.params["select"] == "rio_ana,estaciones_senamhi" })
            // una sola copia en disco de la geometria
            val cache = CacheDisco(carpeta)
            assertNotNull(runBlocking { cache.leer("cauces_pais") })
            assertNull(runBlocking { cache.leer("trazos_pais") })
        }
    }

    @Test
    fun los_rios_del_pais_se_convierten_una_sola_vez_para_inicio_y_el_mapa() {
        Servidor { p ->
            when {
                p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                p.tabla == "rio_cauce_mapa" -> SENAMHI
                else -> "[]"
            }
        }.use { s ->
            val calculo = Contado()
            val repo = repositorio(s.base, calculo)
            val rios = runBlocking { repo.riosPais() }
            val veces = calculo.veces.get()
            assertTrue(veces > 0)
            // las filas del mapa sin la geometria cruda (va convertida en los trazos), con sus estaciones de SENAMHI
            val fila = rios.cauces.dato.single()
            assertNull(fila.cauce_lejos)
            assertEquals(listOf("San Marcos"), fila.estaciones)
            assertEquals(47.82, fila.km!!, 0.0)
            assertEquals(listOf("221801"), rios.senamhi.getOrNull()?.dato?.single()?.estaciones_senamhi)
            assertEquals(listOf(3), rios.trazos.getValue("crisnejas").lineas.partes.map { it.size })
            assertEquals(listOf("221801"), rios.trazos.getValue("crisnejas").senamhi)
            // Inicio (trazosPais) y la carga siguiente del mapa reciben lo mismo, sin volver a leer ni a convertir
            val trazos = runBlocking { repo.trazosPais() }
            assertSame(rios.trazos, trazos.dato)
            assertFalse(trazos.deCache)
            assertSame(rios, runBlocking { repo.riosPais() })
            assertEquals(veces, calculo.veces.get())
            assertEquals(2, s.pedidos.size)
        }
    }

    @Test
    fun sin_las_estaciones_de_senamhi_de_los_trazos_no_se_inventan_y_se_vuelven_a_pedir() {
        val senamhiBien = AtomicBoolean(false)
        Servidor { p ->
            when {
                p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                p.tabla == "rio_cauce_mapa" -> if (senamhiBien.get()) SENAMHI else "esto no es JSON"
                else -> "[]"
            }
        }.use { s ->
            val repo = repositorio(s.base)
            val mal = runBlocking { repo.riosPais() }
            assertTrue(mal.senamhi.isFailure)
            assertNull(mal.trazos.getValue("crisnejas").senamhi)   // no se sabe cuales tiene: no es "ninguna"
            senamhiBien.set(true)
            val bien = runBlocking { repo.riosPais() }
            assertEquals(listOf("221801"), bien.trazos.getValue("crisnejas").senamhi)
            // la geometria no se volvio a bajar (su copia en disco vale 12 h); sus estaciones de SENAMHI, si
            assertEquals(1, s.pedidos.count { it.params["select"].orEmpty().contains("cauce_lejos") })
            assertEquals(2, s.pedidos.count { it.params["select"] == "rio_ana,estaciones_senamhi" })
            // ni se volvio a leer del disco ni a convertir: las mismas filas y el mismo trazo, con sus codigos sumados
            assertSame(mal.cauces.dato, bien.cauces.dato)
            assertSame(mal.trazos.getValue("crisnejas").lineas, bien.trazos.getValue("crisnejas").lineas)
        }
    }

    @Test
    fun las_dos_consultas_de_los_rios_del_pais_van_a_la_vez() {
        val enVuelo = AtomicInteger()
        val maximo = AtomicInteger()
        Servidor { p ->
            maximo.accumulateAndGet(enVuelo.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                Thread.sleep(300)
                when {
                    p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                    p.tabla == "rio_cauce_mapa" -> SENAMHI
                    else -> "[]"
                }
            } finally {
                enVuelo.decrementAndGet()
            }
        }.use { s ->
            val rios = runBlocking { repositorio(s.base).riosPais() }
            assertEquals(listOf("221801"), rios.trazos.getValue("crisnejas").senamhi)
            // la geometria y las estaciones de SENAMHI se piden juntas, no una tras otra
            assertEquals(2, s.pedidos.size)
            assertEquals(2, maximo.get())
        }
    }

    @Test
    fun quien_espera_los_rios_del_pais_usa_lo_que_trajo_el_otro() {
        // las estaciones de SENAMHI no responden: Inicio y el mapa piden los rios a la vez y el segundo, que espero al
        // primero, usa lo suyo en vez de repetir las consultas
        Servidor { p ->
            Thread.sleep(300)
            when {
                p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                p.tabla == "rio_cauce_mapa" -> "esto no es JSON"
                else -> "[]"
            }
        }.use { s ->
            val repo = repositorio(s.base)
            val (a, b) = runBlocking(Dispatchers.Default) {
                val x = async { repo.riosPais() }
                val y = async { repo.riosPais() }
                x.await() to y.await()
            }
            assertSame(a, b)
            assertTrue(a.senamhi.isFailure)
            assertEquals(1, s.pedidos.count { it.params["select"].orEmpty().contains("cauce_lejos") })
            assertEquals(1, s.pedidos.count { it.params["select"] == "rio_ana,estaciones_senamhi" })
            // una llamada despues (la recarga de Inicio) si vuelve a pedirlas; la geometria no
            runBlocking { repo.riosPais() }
            assertEquals(2, s.pedidos.count { it.params["select"] == "rio_ana,estaciones_senamhi" })
            assertEquals(1, s.pedidos.count { it.params["select"].orEmpty().contains("cauce_lejos") })
        }
    }

    /** El trazo fino de un rio (rio_cauce_mapa.cauce), como lo pide cauceFino. */
    private val FINO = """[{"rio_ana":"crisnejas","cauce":{"type":"MultiLineString","coordinates":[[[-78.30,-7.20],[-78.29,-7.21]]]}}]"""
    private val ESTACION_CACAO = """[{"cod":"220405","nombre":"CACAO","lat":-5.8837,"lon":-78.9625}]"""

    /** Guarda en disco lo que casi no cambia, con `hace` ms de antiguedad. */
    private fun guardarFijos(hace: Long) = runBlocking {
        val cache = CacheDisco(carpeta)
        val guardado = System.currentTimeMillis() - hace
        cache.guardar("cauces_pais", CAUCES, guardado)
        cache.guardar("cauces_senamhi", SENAMHI, guardado)
        cache.guardar("estaciones_senamhi", ESTACION_CACAO, guardado)
        cache.guardar("cauce_fino:crisnejas", FINO, guardado)
    }

    @Test
    fun lo_que_casi_no_cambia_no_se_vuelve_a_pedir_en_12_horas() {
        Servidor { p ->
            when {
                p.tabla == "rio_cauce_mapa" && p.params["select"].orEmpty().contains("cauce_lejos") -> CAUCES
                p.tabla == "rio_cauce_mapa" && p.params["select"] == "rio_ana,cauce" -> FINO
                p.tabla == "rio_cauce_mapa" -> SENAMHI
                p.tabla == "estacion" -> ESTACION_CACAO
                else -> "[]"
            }
        }.use { s ->
            val hora = 3_600_000L
            // los trazos del pais, sus estaciones de SENAMHI, la tabla estacion y un trazo fino guardados hace 11 h: dentro
            // de su plazo (Repositorio.TTL_FIJOS_MS), ninguno va a la red
            guardarFijos(11 * hora)
            val repo = repositorio(s.base)
            runBlocking {
                assertEquals(setOf("crisnejas"), repo.riosPais().trazos.keys)
                assertEquals(1, repo.estacionesSenamhi().dato.total)
                assertNotNull(repo.cauceFino("crisnejas").dato?.cauce)
            }
            assertEquals(emptyList<String>(), s.pedidos.map { "${it.tabla}?select=${it.params["select"]}" })
            // guardados hace 13 h: una descarga de cada uno
            guardarFijos(13 * hora)
            val otro = repositorio(s.base)
            runBlocking {
                assertFalse(otro.riosPais().cauces.deCache)
                assertFalse(otro.estacionesSenamhi().deCache)
                assertFalse(otro.cauceFino("crisnejas").deCache)
            }
            assertEquals(1, s.pedidos.count { it.params["select"].orEmpty().contains("cauce_lejos") })
            assertEquals(1, s.pedidos.count { it.params["select"] == "rio_ana,estaciones_senamhi" })
            assertEquals(1, s.pedidos.count { it.tabla == "estacion" })
            assertEquals(1, s.pedidos.count { it.params["select"] == "rio_ana,cauce" })
            assertEquals(4, s.pedidos.size)
        }
    }

    @Test
    fun las_senales_conservan_sus_plazos_de_5_y_10_minutos() {
        Servidor { "[]" }.use { s ->
            val minuto = 60_000L
            fun guardar(senales: Long, caudales: Long) = runBlocking {
                val cache = CacheDisco(carpeta)
                val ahora = System.currentTimeMillis()
                cache.guardar("senales_cauces", "[]", ahora - senales)
                cache.guardar("avisos_vigentes", "[]", ahora - senales)
                cache.guardar(CopiaInicio.Claves.latidos(), "[]", ahora - senales)
                cache.guardar("caudales", "[]", ahora - caudales)
            }
            fun leer(repo: Repositorio) = runBlocking {
                repo.senalesCauces()
                repo.avisosVigentes()
                repo.latidos()
                repo.caudales()
            }
            // dentro de su plazo: sin red
            guardar(senales = 4 * minuto, caudales = 9 * minuto)
            leer(repositorio(s.base))
            assertEquals(0, s.pedidos.size)
            // pasado su plazo (5 min las senales de los rios, los avisos y los latidos; 10 min los caudales): a la red
            guardar(senales = 6 * minuto, caudales = 11 * minuto)
            leer(repositorio(s.base))
            assertEquals(listOf("aviso_vigente", "caudal_actual", "latido", "rio_cauce_senal"), s.pedidos.map { it.tabla }.sorted())
        }
    }

    @Test
    fun los_latidos_de_inicio_alertas_y_el_mapa_salen_de_una_sola_consulta() {
        Servidor { "[]" }.use { s ->
            val repo = repositorio(s.base)
            // Inicio, Alertas y el mapa piden lo mismo: la segunda vez sale de la copia de 5 min, con la misma clave que la copia
            // del arranque
            runBlocking {
                repo.latidos()
                repo.latidos()
            }
            assertEquals(1, s.pedidos.size)
            val p = s.pedidos.single()
            assertEquals("latido", p.tabla)
            // todos los que la app lee: los de la zona (Salud.SERVICIOS, con la tarea de los telefonos: ana_comunidad) y los de
            // la nota de la capa de SENAMHI del mapa
            assertEquals("in.(ana,ana_comunidad,avisos,hidrometria,ingesta,lluvia_nacional,pronostico,rios)", p.params["servicio"])
            assertEquals(Salud.LATIDOS.toSet(), (Salud.SERVICIOS + HidroSenamhi.LATIDOS).toSet())
            assertNotNull(runBlocking { CacheDisco(carpeta).leer(CopiaInicio.Claves.latidos()) })
        }
    }

    @Test
    fun las_senales_de_los_rios_del_pais_se_convierten_en_calculo() {
        val senales = """[{"rio_ana":"chunchuca","lecturas":[],"avisos_hidro":[{"numero":1949,"titulo":"INCREMENTO DEL NIVEL DEL RÍO CHUNCHUCA - ESTACIÓN CACAO","nivel":2,"sentido":"crecida","inicio":"2026-12-22T11:00:00+00:00","ce":"220405","url":"https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/71180?stationCode=220405"}]}]"""
        Servidor { p -> if (p.tabla == "rio_cauce_senal") senales else "[]" }.use { s ->
            val calculo = Contado()
            val r = runBlocking { repositorio(s.base, calculo).senalesCauces() }
            assertEquals("220405", r.dato.single().avisos_hidro.single().ce)
            assertTrue(calculo.veces.get() > 0)
        }
    }
}
