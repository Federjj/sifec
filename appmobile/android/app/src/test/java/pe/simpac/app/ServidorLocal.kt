package pe.simpac.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Un servidor HTTP en la propia PC para las pruebas del relevo de ANA: lee cada peticion entera (tambien su cuerpo), la
 * guarda y responde lo que diga `responder`; con null corta la conexion sin responder. Nunca Supabase ni ANA.
 */
class ServidorLocal(private val responder: (Peticion) -> Respuesta?) : AutoCloseable {
    /** Una peticion: metodo, ruta sin sus parametros, parametros decodificados, cabeceras (en minusculas) y cuerpo. */
    class Peticion(val metodo: String, val ruta: String, val params: Map<String, String>, val cabeceras: Map<String, String>, val cuerpo: String)

    class Respuesta(val codigo: Int, val cuerpo: String)

    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val base = "http://127.0.0.1:${socket.localPort}"
    val peticiones = CopyOnWriteArrayList<Peticion>()

    init {
        thread(isDaemon = true, name = "servidor-local") {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) { atender(s) }
            }
        }
    }

    /** Una linea terminada en CRLF, en ISO-8859-1 (sin leer de mas: despues viene el cuerpo). */
    private fun linea(entrada: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = entrada.read()
            if (c == -1) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) return b.toString("ISO-8859-1").removeSuffix("\r")
            b.write(c)
        }
    }

    private fun atender(s: Socket) {
        try {
            s.use {
                val entrada = s.getInputStream()
                val primera = linea(entrada)
                if (primera.isNullOrEmpty()) return
                val cabeceras = LinkedHashMap<String, String>()
                while (true) {
                    val l = linea(entrada) ?: return
                    if (l.isEmpty()) break
                    cabeceras[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim()
                }
                val largo = cabeceras["content-length"]?.toIntOrNull() ?: 0
                val cuerpo = ByteArray(largo)
                var leidos = 0
                while (leidos < largo) {
                    val n = entrada.read(cuerpo, leidos, largo - leidos)
                    if (n == -1) break
                    leidos += n
                }
                val (metodo, destino) = primera.split(" ")
                val params = destino.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { p ->
                    URLDecoder.decode(p.substringBefore('='), "UTF-8") to URLDecoder.decode(p.substringAfter('=', ""), "UTF-8")
                }
                val peticion = Peticion(metodo, destino.substringBefore('?'), params, cabeceras, String(cuerpo, 0, leidos, Charsets.UTF_8))
                peticiones.add(peticion)
                val r = responder(peticion) ?: return
                val bytes = r.cuerpo.toByteArray(Charsets.UTF_8)
                val cabecera = "HTTP/1.1 ${r.codigo} Prueba\r\nContent-Type: application/json; charset=utf-8\r\n" +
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
