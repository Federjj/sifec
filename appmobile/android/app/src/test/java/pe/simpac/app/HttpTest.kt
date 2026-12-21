package pe.simpac.app

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Http

/**
 * Http.get contra un servidor local de verdad (un ServerSocket que responde lo que se le pide; sin MockWebServer):
 * un reintento ante 5xx o falta de conexion, ninguno ante 4xx o tiempo agotado, y cancelar corta la llamada.
 */
class HttpTest {
    private class Respuesta(val codigo: Int = 200, val cuerpo: String = "[]", val colgarMs: Long = 0)

    /** Responde en orden (la ultima se repite) y cuenta las peticiones que llegaron completas. */
    private class ServidorFalso(private val respuestas: List<Respuesta>) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val pedidos = AtomicInteger(0)
        val url: HttpUrl = "http://127.0.0.1:${socket.localPort}/rest/v1/prueba?select=a&lat=gte.-7.5".toHttpUrl()

        init {
            thread(isDaemon = true, name = "servidor-falso") {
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
                    if (entrada.readLine().isNullOrEmpty()) return
                    while (true) {
                        val linea = entrada.readLine() ?: return
                        if (linea.isEmpty()) break
                    }
                    val r = respuestas.getOrElse(pedidos.getAndIncrement()) { respuestas.last() }
                    if (r.colgarMs > 0) {
                        Thread.sleep(r.colgarMs)
                        return
                    }
                    val cuerpo = r.cuerpo.toByteArray(Charsets.UTF_8)
                    val cabecera = "HTTP/1.1 ${r.codigo} Prueba\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${cuerpo.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().apply {
                        write(cabecera.toByteArray(Charsets.ISO_8859_1))
                        write(cuerpo)
                        flush()
                    }
                }
            } catch (_: Exception) {
                // el cliente corto la conexion (cancelacion o tiempo agotado)
            }
        }

        override fun close() = socket.close()
    }

    private fun cliente(lecturaMs: Long = 5_000): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)   // en Windows una conexion rechazada a 127.0.0.1 tarda ~2 s
        .readTimeout(lecturaMs, TimeUnit.MILLISECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .dispatcher(Dispatcher())
        .build()

    private fun fallo(bloque: suspend () -> Unit): ErrorConsulta = runBlocking {
        val e = runCatching { bloque() }.exceptionOrNull()
        assertTrue("debia fallar con ErrorConsulta, fue $e", e is ErrorConsulta)
        e as ErrorConsulta
    }

    private suspend fun esperarHasta(maxMs: Long = 5_000, condicion: () -> Boolean) {
        val fin = System.currentTimeMillis() + maxMs
        while (!condicion() && System.currentTimeMillis() < fin) delay(10)
    }

    @Test
    fun un_503_se_reintenta_una_vez_y_vale_la_segunda_respuesta() {
        ServidorFalso(listOf(Respuesta(503, "{}"), Respuesta(200, """[{"a":1}]"""))).use { s ->
            val cuerpo = runBlocking { Http.get(cliente(), s.url, emptyMap(), 10) }
            assertEquals("""[{"a":1}]""", cuerpo)
            assertEquals(2, s.pedidos.get())
        }
    }

    @Test
    fun un_404_no_se_reintenta_y_el_mensaje_no_dice_host_ni_codigo() {
        ServidorFalso(listOf(Respuesta(404, """{"message":"relation does not exist"}"""))).use { s ->
            val e = fallo { Http.get(cliente(), s.url, emptyMap(), 10) }
            assertEquals(ErrorConsulta.Motivo.RECHAZADA, e.motivo)
            assertEquals(404, e.codigo)
            assertEquals(1, s.pedidos.get())
            val m = e.message ?: ""
            assertFalse(m, m.contains("127.0.0.1") || m.contains("404") || m.contains("rest/v1"))
            // lo tecnico queda para el registro, sin la consulta (puede traer coordenadas de la persona)
            val d = e.detalle ?: ""
            assertTrue(d, d.contains("404") && d.contains("/rest/v1/prueba"))
            assertFalse(d, d.contains("select=") || d.contains("lat="))
        }
    }

    @Test
    fun dos_500_seguidos_dan_servicio_no_disponible() {
        ServidorFalso(listOf(Respuesta(500, "{}"))).use { s ->
            val e = fallo { Http.get(cliente(), s.url, emptyMap(), 10) }
            assertEquals(ErrorConsulta.Motivo.SERVIDOR, e.motivo)
            assertEquals(2, s.pedidos.get())
        }
    }

    @Test
    fun sin_servidor_es_sin_conexion() {
        val puerto = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }   // cerrado: nadie escucha
        val e = fallo { Http.get(cliente(), "http://127.0.0.1:$puerto/rest/v1/prueba".toHttpUrl(), emptyMap(), 10) }
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, e.motivo)
        assertTrue(e.esDeRed)
        assertEquals("no hubo conexión", e.message)
    }

    @Test
    fun un_tiempo_agotado_no_se_reintenta() {
        ServidorFalso(listOf(Respuesta(colgarMs = 3_000))).use { s ->
            val e = fallo { Http.get(cliente(lecturaMs = 300), s.url, emptyMap(), 10) }
            assertEquals(ErrorConsulta.Motivo.TIEMPO, e.motivo)
            assertEquals(1, s.pedidos.get())
        }
    }

    @Test
    fun cancelar_la_corrutina_corta_la_llamada() {
        ServidorFalso(listOf(Respuesta(colgarMs = 10_000))).use { s ->
            val c = cliente(lecturaMs = 20_000)
            runBlocking {
                val trabajo = launch(Dispatchers.IO) { Http.get(c, s.url, emptyMap(), 10) }
                esperarHasta { s.pedidos.get() == 1 }
                assertEquals(1, s.pedidos.get())
                val inicio = System.nanoTime()
                trabajo.cancelAndJoin()
                val ms = (System.nanoTime() - inicio) / 1_000_000
                assertTrue("tardo $ms ms en cancelar", ms < 2_000)
                assertTrue(trabajo.isCancelled)
                // la llamada de OkHttp tambien termino: no queda un hilo esperando la respuesta
                esperarHasta { c.dispatcher.runningCallsCount() == 0 }
                assertEquals(0, c.dispatcher.runningCallsCount())
            }
        }
    }

    @Test
    fun pedir_lee_la_respuesta_y_cancelar_corta_la_llamada() {
        // Http.pedir (la hora del satelite y la prueba del WMS): un HEAD que lee el codigo y una cabecera
        ServidorFalso(listOf(Respuesta(200, """{"a":1}"""))).use { s ->
            val leido = runBlocking { Http.pedir(cliente(), Request.Builder().url(s.url).head().build()) { r -> r.code to r.header("Content-Type") } }
            assertEquals(200 to "application/json", leido)
        }
        // lo que falla al leer sale tal cual (el Repositorio decide el mensaje)
        ServidorFalso(listOf(Respuesta(200, "{}"))).use { s ->
            val e = runBlocking { runCatching { Http.pedir(cliente(), Request.Builder().url(s.url).build()) { error("sin cabecera") } }.exceptionOrNull() }
            assertTrue("fue $e", e is IllegalStateException)
        }
        // sin servidor: el IOException de OkHttp
        val puerto = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val sinServidor = runBlocking { runCatching { Http.pedir(cliente(), Request.Builder().url("http://127.0.0.1:$puerto/x").head().build()) { it.code } }.exceptionOrNull() }
        assertTrue("fue $sinServidor", sinServidor is IOException)
        // cancelar ya no deja un hilo bloqueado en execute(): la llamada se corta
        ServidorFalso(listOf(Respuesta(colgarMs = 10_000))).use { s ->
            val c = cliente(lecturaMs = 20_000)
            runBlocking {
                val trabajo = launch(Dispatchers.IO) { Http.pedir(c, Request.Builder().url(s.url).head().build()) { it.code } }
                esperarHasta { s.pedidos.get() == 1 }
                assertEquals(1, s.pedidos.get())
                val inicio = System.nanoTime()
                trabajo.cancelAndJoin()
                val ms = (System.nanoTime() - inicio) / 1_000_000
                assertTrue("tardo $ms ms en cancelar", ms < 2_000)
                esperarHasta { c.dispatcher.runningCallsCount() == 0 }
                assertEquals(0, c.dispatcher.runningCallsCount())
            }
        }
    }
}
