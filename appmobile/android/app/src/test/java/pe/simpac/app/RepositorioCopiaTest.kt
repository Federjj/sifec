package pe.simpac.app

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Repositorio

/**
 * La copia en disco lleva el motivo del fallo (Resultado.motivoCopia): Inicio dice "SIFEC no responde" con un 5xx
 * aunque haya copia, en vez de culpar a la conexion. Contra un servidor local (ServerSocket, como HttpTest), nunca
 * contra Supabase.
 */
class RepositorioCopiaTest {
    /** Responde siempre lo mismo a cualquier GET. */
    private class ServidorFijo(private val codigo: Int, private val cuerpo: String) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val base = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true, name = "servidor-fijo") {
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
                    val bytes = cuerpo.toByteArray(Charsets.UTF_8)
                    val cabecera = "HTTP/1.1 $codigo Prueba\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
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
    private lateinit var cache: CacheDisco

    // una fila guardada de alerta_actual con las columnas nuevas (en_capital, cobertura, hasta, desde)
    private val GUARDADO = """[{"tipo":"aviso_hidro","referencia":"SENAMHI hidro N.º 1935","zona":"Huánuco","nivel":"emergencia",""" +
        """"detalle":"SENAMHI emitió un aviso hidrológico rojo por crecida del río Pachitea","ts":"2026-12-18T20:00:00+00:00",""" +
        """"hasta":"2026-12-19T20:00:00+00:00","cobertura":null,"en_capital":false,"desde":"2026-12-18T19:00:00+00:00"}]"""
    private val GUARDADO_EN = 1_766_000_000_000L

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-cache-prueba").toFile()
        cache = CacheDisco(carpeta)
        runBlocking { cache.guardar("alertas", GUARDADO, GUARDADO_EN) }
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String) = Repositorio(ClienteSupabase(base, "clave-de-prueba"), ClienteApi(), cache)

    @Test
    fun un_5xx_devuelve_la_copia_con_el_motivo_servidor() {
        ServidorFijo(503, "{}").use { s ->
            val r = runBlocking { repositorio(s.base).alertas() }
            assertTrue(r.deCache)
            assertEquals(ErrorConsulta.Motivo.SERVIDOR, r.motivoCopia)
            assertEquals(GUARDADO_EN, r.obtenidoEn)
            val fila = r.dato.single()
            assertEquals("aviso_hidro", fila.tipo)
            assertEquals(false, fila.en_capital)
            assertNull(fila.cobertura)
            assertEquals("2026-12-19T20:00:00+00:00", fila.hasta)
            assertEquals("2026-12-18T19:00:00+00:00", fila.desde)
        }
    }

    @Test
    fun una_respuesta_que_no_se_entiende_devuelve_la_copia_con_el_motivo_respuesta() {
        ServidorFijo(200, "esto no es json").use { s ->
            val r = runBlocking { repositorio(s.base).alertas() }
            assertTrue(r.deCache)
            assertEquals(ErrorConsulta.Motivo.RESPUESTA, r.motivoCopia)
            assertEquals(1, r.dato.size)
        }
    }

    @Test
    fun sin_servidor_la_copia_dice_sin_conexion_y_con_respuesta_no_hay_motivo() {
        val puerto = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }   // cerrado: nadie escucha
        val sinRed = runBlocking { repositorio("http://127.0.0.1:$puerto").alertas() }
        assertTrue(sinRed.deCache)
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, sinRed.motivoCopia)
        ServidorFijo(200, "[]").use { s ->
            val r = runBlocking { repositorio(s.base).alertas() }
            assertFalse(r.deCache)
            assertNull(r.motivoCopia)
            assertTrue(r.dato.isEmpty())
        }
    }
}
