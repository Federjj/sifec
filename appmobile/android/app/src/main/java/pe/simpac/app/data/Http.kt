package pe.simpac.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cliente HTTP unico de la app (OkHttp): tiempos cortos, TLS siempre verificado.
 *
 * Las lecturas (get, y post a una funcion de solo lectura) se pueden cancelar: si la corrutina se cancela (una
 * carga reemplazada por otra, CargaUnica) se corta la llamada con Call.cancel() y no queda un hilo esperando la
 * respuesta hasta 30 s. Si la conexion falla o el servicio responde 5xx se intenta una vez mas tras una espera
 * corta (una lectura es idempotente); un 4xx o un tiempo agotado no se repiten. Los errores son ErrorConsulta con un
 * mensaje sin host ni codigo; lo tecnico queda en ErrorConsulta.detalle para el registro. Lo unico que escribe por aca,
 * el relevo de los caudales de ANA, va con postUnaVez: un solo intento.
 */
object Http {
    /** Espera antes del segundo intento: alcanza para un corte breve y casi no se nota en la pantalla. */
    const val ESPERA_REINTENTO_MS = 1_500L

    val cliente: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            // con enqueue rige el limite del Dispatcher (5 llamadas por host): Inicio y el Mapa piden ~10
            // consultas a Supabase a la vez y las demas esperarian su turno
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .build()
    }

    /** GET que devuelve el cuerpo como texto; lanza ErrorConsulta con un mensaje en lenguaje claro. */
    suspend fun get(url: HttpUrl, cabeceras: Map<String, String> = emptyMap()): String =
        get(cliente, url, cabeceras, ESPERA_REINTENTO_MS)

    /** El mismo GET con otro cliente y otra espera: las pruebas JVM usan un servidor local y esperas cortas. */
    internal suspend fun get(cliente: OkHttpClient, url: HttpUrl, cabeceras: Map<String, String>, esperaMs: Long): String {
        val peticion = Request.Builder().url(url).get().apply {
            cabeceras.forEach { (k, v) -> header(k, v) }
            header("Accept", "application/json")
            header("User-Agent", "SIFEC-Android")
        }.build()
        return conReintento(cliente, peticion, esperaMs)
    }

    private val TIPO_JSON = "application/json; charset=utf-8".toMediaType()

    /**
     * POST con un cuerpo JSON a una funcion de solo lectura de la BD (PostgREST /rpc/...): como get, se puede cancelar y
     * se intenta una vez mas si la conexion falla o el servicio responde 5xx (la funcion no escribe: repetirla no cambia
     * nada). Los argumentos van en el cuerpo, no en la direccion: pueden ser la posicion de la persona.
     */
    suspend fun post(url: HttpUrl, cuerpoJson: String, cabeceras: Map<String, String> = emptyMap()): String =
        post(cliente, url, cuerpoJson, cabeceras, ESPERA_REINTENTO_MS)

    /** El mismo POST con otro cliente y otra espera (pruebas JVM). */
    internal suspend fun post(cliente: OkHttpClient, url: HttpUrl, cuerpoJson: String, cabeceras: Map<String, String>, esperaMs: Long): String =
        conReintento(cliente, conCuerpo(url, cuerpoJson, cabeceras), esperaMs)

    /**
     * POST a una funcion que si escribe (Repositorio.enviarRelevo): un solo intento, tambien con un 5xx o sin conexion. Si
     * fallo la respuesta el envio pudo haber llegado, y el servidor cuenta cada uno: cuando se vuelve a mandar lo decide
     * quien llama.
     */
    suspend fun postUnaVez(url: HttpUrl, cuerpoJson: String, cabeceras: Map<String, String> = emptyMap()): String =
        intentar(cliente, conCuerpo(url, cuerpoJson, cabeceras))

    private fun conCuerpo(url: HttpUrl, cuerpoJson: String, cabeceras: Map<String, String>): Request =
        Request.Builder().url(url).post(cuerpoJson.toRequestBody(TIPO_JSON)).apply {
            cabeceras.forEach { (k, v) -> header(k, v) }
            header("Accept", "application/json")
            header("User-Agent", "SIFEC-Android")
        }.build()

    /** Un intento y, si el fallo es de conexion o un 5xx, otro tras `esperaMs` (cancelable). */
    private suspend fun conReintento(cliente: OkHttpClient, peticion: Request, esperaMs: Long): String =
        try {
            intentar(cliente, peticion)
        } catch (e: ErrorConsulta) {
            if (!e.reintentable) throw e
            delay(esperaMs)   // cancelable: una carga reemplazada no espera ni reintenta
            intentar(cliente, peticion)
        }

    private suspend fun intentar(cliente: OkHttpClient, peticion: Request): String {
        // para el registro: metodo, host y ruta, sin la consulta ni el cuerpo (pueden traer coordenadas de la persona)
        val destino = "${peticion.method} ${peticion.url.host}${peticion.url.encodedPath}"
        val (codigo, cuerpo) = try {
            llamar(cliente, peticion)
        } catch (e: IOException) {
            throw ErrorConsulta.sinConexion(e, destino)
        }
        // el "code" de PostgREST de un 4xx (PGRST202: la funcion no existe) dice que fallo sin ir a la pantalla
        if (codigo !in 200..299) throw ErrorConsulta.porCodigo(codigo, "$destino -> $codigo", if (codigo in 400..499) ErrorConsulta.codigoDeCuerpo(cuerpo) else null)
        return cuerpo
    }

    /**
     * Una peticion cualquiera (un HEAD a GIBS, la imagen de prueba de un WMS) que se puede cancelar: devuelve lo que
     * `leer` saca de la respuesta (codigo, cabeceras) y cierra la respuesta. Cancelar la corrutina corta la llamada
     * (Call.cancel), como en get; un execute() bloqueante dejaba el hilo esperando hasta 30 s. Lanza IOException si
     * la conexion falla. Sin reintento: quien llama decide.
     */
    suspend fun <T> pedir(peticion: Request, leer: (Response) -> T): T = pedir(cliente, peticion, leer)

    internal suspend fun <T> pedir(cliente: OkHttpClient, peticion: Request, leer: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val llamada = cliente.newCall(peticion)
            cont.invokeOnCancellation { llamada.cancel() }
            llamada.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val leido = try {
                        response.use(leer)
                    } catch (e: Exception) {
                        cont.resumeWithException(e)
                        return
                    }
                    cont.resume(leido)
                }
            })
        }

    /** enqueue + suspendCancellableCoroutine: cancelar la corrutina corta la llamada (Call.cancel). */
    private suspend fun llamar(cliente: OkHttpClient, peticion: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val llamada = cliente.newCall(peticion)
            cont.invokeOnCancellation { llamada.cancel() }
            llamada.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(e)   // ya cancelada: se ignora
                }

                override fun onResponse(call: Call, response: Response) {
                    val leido = try {
                        response.use { it.code to (it.body?.string() ?: "") }
                    } catch (e: IOException) {
                        cont.resumeWithException(e)
                        return
                    }
                    cont.resume(leido)
                }
            })
        }
}

/**
 * API REST de Supabase (PostgREST) con la publishable key: solo lectura de las tablas y vistas
 * publicas (la RLS decide que se ve). Los filtros son los de PostgREST: "eq.Cajamarca", "gte.-7.5". La unica funcion que
 * escribe es la del relevo de ANA (rpcUnaVez): recibe el reporte nacional de caudales, nada de la persona.
 */
class ClienteSupabase(private val urlBase: String, private val clave: String) {
    val configurado: Boolean get() = urlBase.isNotBlank() && clave.isNotBlank()

    fun url(tabla: String, params: Map<String, String>): HttpUrl {
        val base = urlBase.trimEnd('/').toHttpUrlOrNull()
            ?: throw ErrorConsulta.sinConfigurar("la dirección de Supabase no es válida")
        val b = base.newBuilder().addPathSegments("rest/v1/$tabla")
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        return b.build()
    }

    suspend fun get(tabla: String, params: Map<String, String>): String {
        if (!configurado) throw ErrorConsulta.sinConfigurar("falta la dirección o la llave pública de Supabase")
        return Http.get(url(tabla, params), mapOf("apikey" to clave, "Authorization" to "Bearer $clave"))
    }

    /**
     * Llama a una funcion de solo lectura de la BD: POST /rest/v1/rpc/<funcion> con los argumentos en un cuerpo JSON
     * (fuera de la direccion). Devuelve el cuerpo de la respuesta; un 404 dice que la funcion no existe (PGRST202).
     */
    suspend fun rpc(funcion: String, argumentosJson: String): String {
        if (!configurado) throw ErrorConsulta.sinConfigurar("falta la dirección o la llave pública de Supabase")
        return Http.post(url("rpc/$funcion", emptyMap()), argumentosJson, mapOf("apikey" to clave, "Authorization" to "Bearer $clave"))
    }

    /** Como rpc, para una funcion que escribe: un solo intento (Http.postUnaVez). */
    suspend fun rpcUnaVez(funcion: String, argumentosJson: String): String {
        if (!configurado) throw ErrorConsulta.sinConfigurar("falta la dirección o la llave pública de Supabase")
        return Http.postUnaVez(url("rpc/$funcion", emptyMap()), argumentosJson, mapOf("apikey" to clave, "Authorization" to "Bearer $clave"))
    }
}

/** API de solo lectura de SIFEC (FastAPI): GET /health y GET /api/snapshot. */
class ClienteApi {
    fun urlSnapshot(apiBase: String): HttpUrl =
        (apiBase.trimEnd('/') + "/api/snapshot").toHttpUrlOrNull()
            ?: throw ErrorConsulta.sinConfigurar("la dirección de la API no es válida")

    suspend fun snapshot(apiBase: String): String = Http.get(urlSnapshot(apiBase))
}
