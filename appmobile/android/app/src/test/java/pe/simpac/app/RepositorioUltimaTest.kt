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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.Repositorio
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.UltimasLecturas

/**
 * La ultima lectura del historial de ANA (lectura_caudal) que pide el medidor de Inicio sin lectura en caudal_actual, contra
 * un servidor local (nunca Supabase; solo lecturas): la de una estacion y la de cada estacion de un rio en los ultimos 60
 * dias, con las que faltan pedidas una por una y sin las que fallan (la web: lib/consultasRio.js y lib/lecturasRio.js).
 */
class RepositorioUltimaTest {
    /** Una peticion: la tabla de la direccion y sus parametros ya decodificados. */
    private class Pedido(val tabla: String, val params: Map<String, String>)

    /** Responde segun cada GET (codigo y cuerpo) y guarda cada peticion. */
    private class Servidor(private val responder: (Pedido) -> Pair<Int, String>) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val base = "http://127.0.0.1:${socket.localPort}"
        val pedidos = CopyOnWriteArrayList<Pedido>()

        init {
            thread(isDaemon = true, name = "servidor-ultima") {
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
        carpeta = Files.createTempDirectory("sifec-ultima-prueba").toFile()
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String) = Repositorio(ClienteSupabase(base, "clave-de-prueba"), ClienteApi(), CacheDisco(carpeta))

    private val AHORA = Tiempo.parsearMs("2026-12-23T10:00:00-05:00")!!

    /** Una fila de lectura_caudal del Mantaro como la devuelve PostgREST. */
    private fun fila(estacion: String, fecha: String, hora: String, valor: Double) =
        """{"estacion":"$estacion","rio":"Mantaro","departamento":"Huancavelica","fecha":"$fecha","hora":"$hora","valor":$valor,""" +
            """"unidad":"m³/s","umbral_alerta":700,"umbral_emergencia":1000,"tendencia":"Descendente","estado":"normal","lat":-12.528056,"lon":-74.921111}"""

    @Test
    fun la_ultima_lectura_de_una_estacion_con_su_valor_y_su_posicion() {
        Servidor { p ->
            if (p.params["estacion"] == "eq.Mashcón") 200 to """[{"estacion":"Mashcón","rio":"Mashcon","departamento":"Cajamarca","fecha":"2026-12-18","hora":"18:00","valor":2.83,"unidad":"m³/s","umbral_alerta":14,"umbral_emergencia":18,"tendencia":"Ascendente","estado":"normal","lat":-7.165,"lon":-78.4783}]"""
            else 200 to "[]"
        }.use { s ->
            val repo = repositorio(s.base)
            val r = runBlocking { repo.ultimaLecturaDeEstacion("Mashcón", "Mashcon") }
            val c = r.dato!!
            assertEquals(2.83, c.valor!!, 1e-9)
            assertEquals("2026-12-18", c.fecha)
            assertEquals(-7.165, c.lat!!, 1e-9)
            val p = s.pedidos.single()
            assertEquals("lectura_caudal", p.tabla)
            assertEquals("eq.Mashcón", p.params["estacion"])
            assertEquals("eq.Mashcon", p.params["rio"])
            assertEquals("fecha.desc,hora.desc", p.params["order"])
            assertEquals("1", p.params["limit"])
            assertEquals("estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,lat,lon,origen", p.params["select"])
            // una estacion que nunca midio: null
            assertNull(runBlocking { repo.ultimaLecturaDeEstacion("Otra") }.dato)
            assertNull(s.pedidos.last().params["rio"])
            // dentro de los 30 min no se vuelve a pedir
            runBlocking { repo.ultimaLecturaDeEstacion("Mashcón", "Mashcon") }
            assertEquals(2, s.pedidos.size)
        }
    }

    @Test
    fun las_ultimas_de_un_rio_con_las_que_faltan_pedidas_una_por_una() {
        Servidor { p ->
            when {
                // la consulta del rio: dos lecturas de La Mejorada y una de Pongor (de la mas nueva a la mas vieja)
                p.params["rio"] == "eq.Mantaro" && p.params["estacion"] == null -> 200 to listOf(
                    fila("La Mejorada", "2026-12-17", "23:00", 109.48), fila("Pongor", "2026-12-17", "22:00", 128.8),
                    fila("La Mejorada", "2026-12-17", "22:00", 110.0),
                ).joinToString(",", "[", "]")
                // Puente Stuart callo hace 10 dias; Puente Chulec no responde (500); Vieja, de antes de los 60 dias
                p.params["estacion"] == "eq.Puente Stuart" -> 200 to "[${fila("Puente Stuart", "2026-12-13", "07:00", 62.99)}]"
                p.params["estacion"] == "eq.Puente Chulec" -> 500 to """{"message":"error"}"""
                p.params["estacion"] == "eq.Vieja" -> 200 to "[${fila("Vieja", "2026-09-01", "07:00", 1.0)}]"
                else -> 200 to "[]"
            }
        }.use { s ->
            val repo = repositorio(s.base)
            val r = runBlocking { repo.ultimasLecturasRio("Mantaro", listOf("Pongor", "Puente Stuart", "La Mejorada", "Puente Chulec", "Vieja", "Pongor"), AHORA) }
            // una por estacion, de la mas nueva a la mas vieja; la que fallo y la de antes de los 60 dias no entran
            assertEquals(listOf("La Mejorada", "Pongor", "Puente Stuart"), r.dato.map { it.estacion })
            assertEquals(109.48, r.dato.first().valor!!, 1e-9)
            val delRio = s.pedidos.first { it.params["estacion"] == null }
            assertEquals("lectura_caudal", delRio.tabla)
            assertEquals("gte.2026-10-24", delRio.params["fecha"])
            assertEquals("500", delRio.params["limit"])
            assertEquals("fecha.desc,hora.desc", delRio.params["order"])
            // solo las que faltaban se pidieron una por una, cada una con su rio
            val unaPorUna = s.pedidos.filter { it.params["estacion"] != null }
            assertEquals(setOf("eq.Puente Stuart", "eq.Puente Chulec", "eq.Vieja"), unaPorUna.map { it.params["estacion"] }.toSet())
            assertTrue(unaPorUna.all { it.params["rio"] == "eq.Mantaro" && it.params["limit"] == "1" })
        }
    }

    @Test
    fun si_falla_la_consulta_del_rio_no_hay_ultimas() {
        Servidor { _ -> 500 to """{"message":"error"}""" }.use { s ->
            val repo = repositorio(s.base)
            val fallo = runCatching { runBlocking { repo.ultimasLecturasRio("Mantaro", listOf("La Mejorada"), AHORA) } }
            assertTrue(fallo.isFailure)
        }
    }

    @Test
    fun una_por_estacion_sin_tildes_y_de_la_mas_nueva_a_la_mas_vieja() {
        fun c(estacion: String, fecha: String?, hora: String?) = CaudalActual(estacion = estacion, rio = "Mantaro", fecha = fecha, hora = hora)
        val filas = listOf(c("La Mejorada", "2026-12-17", "23:00"), c("LA MEJORADA", "2026-12-17", "22:00"), c("", "2026-12-17", "21:00"), c("Pongor", "2026-12-16", "9:00"))
        assertEquals(listOf("La Mejorada", "Pongor"), UltimasLecturas.deCadaEstacion(filas).map { it.estacion })
        assertEquals(listOf("Puente Stuart"), UltimasLecturas.queFaltan(UltimasLecturas.deCadaEstacion(filas), listOf("la mejorada", "Puente Stuart", "puente stuart", "")))
        // la hora "9:00" se ordena como "09:00"; una sin fecha no entra
        val juntas = UltimasLecturas.juntar(
            UltimasLecturas.deCadaEstacion(filas),
            listOf(c("Puente Stuart", "2026-12-16", "10:00"), c("Sin fecha", null, null), c("Vieja", "2026-01-01", "00:00")),
            "2026-10-24",
        )
        assertEquals(listOf("La Mejorada", "Puente Stuart", "Pongor"), juntas.map { it.estacion })
    }
}
