package pe.simpac.app

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Repositorio
import pe.simpac.app.ui.inicio.QuebradaInicio

/**
 * Repositorio.quebradaEn contra un servidor local (como HttpTest), nunca contra Supabase: POST a /rest/v1/rpc/quebrada_en
 * con el punto en el cuerpo (nada en la direccion), un 404 dice que la funcion falta, un 5xx se reintenta una vez y nada
 * queda en el disco (el punto puede ser la posicion de la persona).
 */
class RepositorioQuebradaTest {
    private class Pedido(val linea: String, val cabeceras: Map<String, String>, val cuerpo: String)

    /** Responde en orden (la ultima se repite) y guarda cada peticion con su cuerpo. */
    private class Servidor(private val respuestas: List<Pair<Int, String>>) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val base = "http://127.0.0.1:${socket.localPort}"
        val pedidos = CopyOnWriteArrayList<Pedido>()

        init {
            thread(isDaemon = true, name = "servidor-quebrada") {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { atender(s) }
                }
            }
        }

        private fun atender(s: Socket) {
            try {
                s.use {
                    // ISO-8859-1: un caracter por byte, asi el cuerpo se lee con su Content-Length
                    val entrada = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val primera = entrada.readLine()
                    if (primera.isNullOrEmpty()) return
                    val cabeceras = mutableMapOf<String, String>()
                    while (true) {
                        val linea = entrada.readLine() ?: return
                        if (linea.isEmpty()) break
                        val i = linea.indexOf(':')
                        if (i > 0) cabeceras[linea.substring(0, i).trim().lowercase()] = linea.substring(i + 1).trim()
                    }
                    val largo = cabeceras["content-length"]?.toIntOrNull() ?: 0
                    val leido = CharArray(largo)
                    var n = 0
                    while (n < largo) {
                        val r = entrada.read(leido, n, largo - n)
                        if (r < 0) break
                        n += r
                    }
                    val cuerpo = String(leido, 0, n).toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_8)
                    val indice = pedidos.size
                    pedidos.add(Pedido(primera, cabeceras, cuerpo))
                    val (codigo, respuesta) = respuestas.getOrElse(indice) { respuestas.last() }
                    val bytes = respuesta.toByteArray(Charsets.UTF_8)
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

    // la fila que dio produccion el 22 dic para un punto del distrito de Ambar
    private val AMBAR = """[{"estado":"con_zonas","nivel":3,"color":"naranja","distancia_m":0,"departamento":"Lima",""" +
        """"provincia":"Huaura","distrito":"Ambar","fecha":"2026-12-21","numero":355,"inicio":"2026-12-21T18:00:00+00:00",""" +
        """"fin":"2026-12-22T18:00:00+00:00","leido_en":"2026-12-22T10:04:14.717586+00:00"}]"""

    private lateinit var carpeta: File

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-quebrada-prueba").toFile()
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String) = Repositorio(ClienteSupabase(base, "clave-de-prueba"), ClienteApi(), CacheDisco(carpeta))

    private fun fallo(bloque: suspend () -> Unit): ErrorConsulta = runBlocking {
        val e = runCatching { bloque() }.exceptionOrNull()
        assertTrue("debia fallar con ErrorConsulta, fue $e", e is ErrorConsulta)
        e as ErrorConsulta
    }

    @Test
    fun va_por_post_con_el_punto_en_el_cuerpo_nada_en_la_direccion_y_nada_en_el_disco() {
        Servidor(listOf(200 to AMBAR)).use { s ->
            val r = runBlocking { repositorio(s.base).quebradaEn(-10.8571, -77.2018) }
            assertFalse(r.deCache)
            assertEquals("con_zonas", r.dato?.estado)
            assertEquals(3, r.dato?.nivel)
            assertEquals("Ambar", r.dato?.distrito)
            val p = s.pedidos.single()
            assertEquals("POST /rest/v1/rpc/quebrada_en HTTP/1.1", p.linea)
            val cuerpo = JsonSifec.parseToJsonElement(p.cuerpo).jsonObject
            assertEquals(-77.2018, cuerpo.getValue("lon").jsonPrimitive.double, 0.0)
            assertEquals(-10.8571, cuerpo.getValue("lat").jsonPrimitive.double, 0.0)
            assertEquals("clave-de-prueba", p.cabeceras["apikey"])
            assertEquals("Bearer clave-de-prueba", p.cabeceras["authorization"])
            assertTrue(p.cabeceras["content-type"].orEmpty(), p.cabeceras["content-type"].orEmpty().startsWith("application/json"))
            // SIFEC no guarda la posicion: ni una copia en disco
            assertTrue(carpeta.walk().none { it.isFile })
        }
    }

    @Test
    fun una_lista_vacia_es_sin_fila() {
        Servidor(listOf(200 to "[]")).use { s ->
            assertNull(runBlocking { repositorio(s.base).quebradaEn(-7.1617, -78.5127) }.dato)
        }
    }

    @Test
    fun un_404_dice_que_la_funcion_falta_y_no_se_reintenta() {
        val cuerpo = """{"code":"PGRST202","message":"Could not find the function public.quebrada_en(lat, lon) in the schema cache"}"""
        Servidor(listOf(404 to cuerpo)).use { s ->
            val e = fallo { repositorio(s.base).quebradaEn(-7.1617, -78.5127) }
            assertEquals(404, e.codigo)
            assertTrue(QuebradaInicio.faltaFuncion(e))
            assertEquals(1, s.pedidos.size)
            // el registro dice que funcion fallo, sin el punto
            val d = e.detalle.orEmpty()
            assertTrue(d, d.contains("/rest/v1/rpc/quebrada_en"))
            assertFalse(d, d.contains("-7.1617") || d.contains("-78.5127"))
        }
    }

    @Test
    fun solo_el_codigo_de_postgrest_o_de_postgres_dice_que_la_funcion_falta() {
        // 42883: Postgres no encuentra la funcion (la web: lib/quebrada.js faltaQuebrada)
        Servidor(listOf(404 to """{"code":"42883","message":"function public.quebrada_en does not exist"}""")).use { s ->
            val e = fallo { repositorio(s.base).quebradaEn(-7.1617, -78.5127) }
            assertEquals("42883", e.codigoBd)
            assertTrue(QuebradaInicio.faltaFuncion(e))
        }
        // otro 404 (una ruta mal escrita, un proxy, otro error de PostgREST): es un fallo que se dice, no se oculta el bloque
        for (cuerpo in listOf("<html>Not Found</html>", "", """{"code":"PGRST205","message":"Could not find the table"}""")) {
            Servidor(listOf(404 to cuerpo)).use { s ->
                val e = fallo { repositorio(s.base).quebradaEn(-7.1617, -78.5127) }
                assertEquals(404, e.codigo)
                assertFalse(cuerpo, QuebradaInicio.faltaFuncion(e))
                assertEquals(ErrorConsulta.Motivo.RECHAZADA, e.motivo)
            }
        }
    }

    @Test
    fun un_5xx_se_reintenta_una_vez() {
        Servidor(listOf(503 to "{}", 200 to AMBAR)).use { s ->
            val r = runBlocking { repositorio(s.base).quebradaEn(-10.8571, -77.2018) }
            assertEquals(355, r.dato?.numero)
            assertEquals(2, s.pedidos.size)
        }
        Servidor(listOf(500 to "{}")).use { s ->
            val e = fallo { repositorio(s.base).quebradaEn(-10.8571, -77.2018) }
            assertEquals(ErrorConsulta.Motivo.SERVIDOR, e.motivo)
            assertFalse(QuebradaInicio.faltaFuncion(e))
            assertEquals(2, s.pedidos.size)
        }
    }

    @Test
    fun una_respuesta_que_no_se_entiende_es_ilegible_y_sin_servidor_es_sin_conexion() {
        Servidor(listOf(200 to """[{"estado":""")).use { s ->
            val e = fallo { repositorio(s.base).quebradaEn(-10.8571, -77.2018) }
            assertEquals(ErrorConsulta.Motivo.RESPUESTA, e.motivo)
        }
        val puerto = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }   // cerrado: nadie escucha
        val e = fallo { repositorio("http://127.0.0.1:$puerto").quebradaEn(-10.8571, -77.2018) }
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, e.motivo)
        assertFalse(QuebradaInicio.faltaFuncion(e))
    }
}
