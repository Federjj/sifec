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
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Repositorio

/**
 * La consulta de los avisos por lluvias que empiezan en los proximos dias (Repositorio.alertasProximas, la de
 * lib/queries.js getAlertasProximas) contra un servidor local (nunca Supabase; solo lecturas): la tabla alerta con los
 * filtros, las columnas y el orden de la web, por paginas, con su plazo de 5 min y su copia en disco; null si la base no
 * tiene la columna (faltaColumna) y un error si falla de otra forma sin copia. Las filas son las reales del 23 dic.
 */
class RepositorioProximasTest {
    /** Una peticion: la tabla de la direccion y sus parametros ya decodificados. */
    private class Pedido(val tabla: String, val params: Map<String, String>)

    /** Responde segun cada GET (codigo y cuerpo) y guarda cada peticion. */
    private class Servidor(private val responder: (Pedido) -> Pair<Int, String>) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val base = "http://127.0.0.1:${socket.localPort}"
        val pedidos = CopyOnWriteArrayList<Pedido>()

        init {
            thread(isDaemon = true, name = "servidor-proximas") {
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
                    val ruta = primera.split(" ")[1]
                    val tabla = ruta.substringBefore('?').removePrefix("/rest/v1/")
                    val params = ruta.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { p ->
                        URLDecoder.decode(p.substringBefore('='), "UTF-8") to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8")
                    }
                    val pedido = Pedido(tabla, params)
                    pedidos.add(pedido)
                    val (codigo, cuerpo) = responder(pedido)
                    val bytes = cuerpo.toByteArray(Charsets.UTF_8)
                    val cabecera = "HTTP/1.1 $codigo Prueba\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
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

    private lateinit var carpeta: File

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-proximas-prueba").toFile()
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String) = Repositorio(ClienteSupabase(base, "clave-de-prueba"), ClienteApi(), CacheDisco(carpeta))

    /** El cuerpo de PostgREST cuando la columna no existe (un esquema de antes de `desde`). */
    private val SIN_DESDE = """{"code":"42703","details":null,"hint":null,"message":"column alerta.desde does not exist"}"""

    @Test
    fun pide_la_tabla_alerta_como_la_web_y_convierte_las_filas_reales() {
        Servidor { p -> if (p.tabla == "alerta") 200 to ProximasReales.json else 404 to "{}" }.use { s ->
            val repo = repositorio(s.base)
            val r = runBlocking { repo.alertasProximas(ProximasReales.LEIDO) }
            assertFalse(r.deCache)
            assertEquals(ProximasReales.filas, r.dato)
            val p = s.pedidos.single()
            assertEquals("alerta", p.tabla)
            assertEquals(
                mapOf(
                    "select" to "tipo,referencia,zona,nivel,detalle,desde,hasta,cobertura,en_capital",
                    "vigente" to "eq.true",
                    "tipo" to "eq.aviso",
                    // despues de ahora (13:46 del 23 en el Peru) y hasta 3 dias despues
                    "desde" to "gt.2026-12-23T18:46:00Z",
                    "and" to "(desde.lte.2026-12-26T18:46:00Z)",
                    "order" to "desde,id",
                    "limit" to "1000",
                    "offset" to "0",
                ),
                p.params,
            )
            // la copia en disco, con su clave (la que lee CopiaInicio)
            assertNotNull(runBlocking { CacheDisco(carpeta).leer(Repositorio.CLAVE_PROXIMAS) })
            // dentro del plazo de 5 min no se vuelve a pedir
            val otra = runBlocking { repo.alertasProximas(ProximasReales.LEIDO + 60_000L) }
            assertEquals(ProximasReales.filas, otra.dato)
            assertEquals(1, s.pedidos.size)
            assertEquals(5 * 60_000L, Repositorio.TTL_AVISOS_MS)
        }
    }

    @Test
    fun pide_de_mil_en_mil_hasta_la_ultima_pagina() {
        val fila = ProximasReales.json.removePrefix("[").substringBefore("},{") + "}"
        val pagina = (1..1000).joinToString(",", "[", "]") { fila }
        Servidor { p -> if (p.params["offset"] == "0") 200 to pagina else 200 to "[$fila,$fila,$fila]" }.use { s ->
            val r = runBlocking { repositorio(s.base).alertasProximas(ProximasReales.LEIDO) }
            assertEquals(1003, r.dato?.size)
            assertEquals(listOf("0", "1000"), s.pedidos.map { it.params["offset"] })
            assertTrue(s.pedidos.all { it.params["order"] == "desde,id" })
        }
    }

    @Test
    fun sin_la_columna_es_null_como_la_web_y_no_una_falla() {
        Servidor { 400 to SIN_DESDE }.use { s ->
            val repo = repositorio(s.base)
            val r = runBlocking { repo.alertasProximas(ProximasReales.LEIDO) }
            assertNull(r.dato)
            assertFalse(r.deCache)
            // la copia dice lo mismo
            assertNull(Repositorio.filasProximas(runBlocking { CacheDisco(carpeta).leer(Repositorio.CLAVE_PROXIMAS) }!!.first))
            assertNull(runBlocking { repo.alertasProximas(ProximasReales.LEIDO) }.dato)
        }
    }

    @Test
    fun otra_falla_sin_copia_es_un_error_y_con_copia_la_copia() {
        for ((codigo, cuerpo) in listOf(500 to "{}", 400 to """{"code":"PGRST100","message":"failed to parse filter"}""")) {
            Servidor { codigo to cuerpo }.use { s ->
                try {
                    runBlocking { repositorio(s.base).alertasProximas(ProximasReales.LEIDO) }
                    fail("con $codigo y sin copia tenia que fallar")
                } catch (e: ErrorConsulta) {
                    assertEquals(codigo, e.codigo)
                }
            }
        }
        // con una copia de hace 1 h (fuera del plazo) y el servidor caido, la copia
        runBlocking { CacheDisco(carpeta).guardar(Repositorio.CLAVE_PROXIMAS, ProximasReales.json, System.currentTimeMillis() - 60 * 60_000L) }
        Servidor { 503 to "{}" }.use { s ->
            val r = runBlocking { repositorio(s.base).alertasProximas(ProximasReales.LEIDO) }
            assertTrue(r.deCache)
            assertEquals(ProximasReales.filas, r.dato)
            assertTrue(s.pedidos.isNotEmpty())
        }
    }
}
