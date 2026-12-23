package pe.simpac.app.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import pe.simpac.app.dominio.AnaDirecta
import java.io.IOException
import java.time.LocalDate

/**
 * El reporte nacional de caudales de ANA pedido desde el telefono (dominio/AnaDirecta.kt): un POST al servicio de reportes
 * del Observatorio con el cuerpo literal y el Content-Type con que lo pide el servidor (backend/connectors/ana.py
 * reporte_caudal). No lleva nada de la persona: solo la fecha. Un solo intento (el Repositorio no vuelve a pedir enseguida
 * tras una falla), cancelable, con los plazos del cliente de la app (conectar 10 s, leer 20 s, 30 s en total: nadie espera
 * a ANA para publicar, Inicio, el mapa y Alertas la aplican al llegar, y con senal debil los dos reportes de ~75 kB tardan)
 * y a lo mas AnaDirecta.MAX_BYTES leidos: mas que eso no es el reporte. `url` vacia: sin configurar, falla sin ir a la red
 * (las pruebas). `cliente`: otro cliente HTTP (las pruebas); null, el de la app.
 */
class ClienteAna(private val url: String = AnaDirecta.URL, private val cliente: OkHttpClient? = null) {
    /** El cuerpo de la respuesta (sin leerlo: eso es AnaDirecta.filas); ErrorConsulta si no se pudo pedir o no es 2xx. */
    suspend fun reporte(fecha: LocalDate): String {
        val destino = url.takeIf { it.isNotBlank() }?.toHttpUrlOrNull() ?: throw ErrorConsulta.sinConfigurar("falta la direccion del reporte de ANA")
        val peticion = Request.Builder().url(destino)
            .post(AnaDirecta.cuerpo(fecha).toRequestBody(TIPO))
            .header("Accept", "application/json")
            .header("User-Agent", "SIFEC-Android")
            .build()
        // para el registro: metodo, host y ruta (el cuerpo solo trae la fecha)
        val que = "POST ${destino.host}${destino.encodedPath}"
        val (codigo, cuerpo) = try {
            Http.pedir(cliente ?: CLIENTE, peticion) { r -> r.code to (if (r.isSuccessful) leer(r) else "") }
        } catch (e: ErrorConsulta) {
            throw e
        } catch (e: IOException) {
            throw ErrorConsulta.sinConexion(e, que)
        }
        if (codigo !in 200..299) throw ErrorConsulta.porCodigo(codigo, "$que -> $codigo")
        return cuerpo
    }

    /** El cuerpo como texto UTF-8, leyendo a lo mas MAX_BYTES + 1 bytes (una respuesta enorme no llena la memoria). */
    private fun leer(r: Response): String {
        val fuente = r.body?.source() ?: return ""
        val buffer = Buffer()
        while (buffer.size <= AnaDirecta.MAX_BYTES) {
            if (fuente.read(buffer, BLOQUE) == -1L) break
        }
        if (buffer.size > AnaDirecta.MAX_BYTES) throw ErrorConsulta.respuestaIlegible(null, "ANA: mas de ${AnaDirecta.MAX_BYTES} bytes")
        return buffer.readString(Charsets.UTF_8)
    }

    internal companion object {
        private val TIPO = AnaDirecta.TIPO.toMediaType()
        private const val BLOQUE = 64 * 1024L

        /** El cliente de la app (sus conexiones, su Dispatcher y sus plazos: conectar 10 s, leer 20 s, 30 s en total). */
        val CLIENTE: OkHttpClient get() = Http.cliente
    }
}
