package pe.simpac.app.data

import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Error de una consulta, en lenguaje claro y sin detalles tecnicos.
 *
 * `message` nunca trae el host, el codigo HTTP ni el nombre de una clase. Las lecturas (Http,
 * Repositorio) lo dan como un fragmento en minuscula para ir entre parentesis en la pantalla ("No se
 * pudieron leer las alertas (no hubo conexión)."); las escrituras de Comunidad y Auth lo dan como una
 * frase completa ("La foto pesa demasiado (máximo 3 MB)."), con motivo OTRO.
 *
 * `motivo` dice que paso, para elegir el consejo (paraPersona) y para saber si vale otro intento.
 * `codigo` y `detalle` son solo para el registro (registrar, Log): nunca van a la pantalla. `codigoBd`: el "code" que
 * PostgREST pone en el cuerpo de un 4xx ("PGRST202": la funcion no existe; "42883": Postgres no la encuentra), para
 * distinguir una funcion que falta de otro 404 (una ruta mal escrita, un proxy).
 *
 * El constructor de siempre sigue sirviendo: ErrorConsulta(mensaje) es OTRO y ErrorConsulta(mensaje,
 * causa) con un IOException de causa es SIN_CONEXION (asi lo usa TransporteOkHttp).
 */
open class ErrorConsulta(
    mensaje: String,
    causa: Throwable? = null,
    val motivo: Motivo = if (causa is IOException) Motivo.SIN_CONEXION else Motivo.OTRO,
    val codigo: Int? = null,
    val detalle: String? = null,
    val codigoBd: String? = null,
) : IOException(mensaje, causa) {

    enum class Motivo {
        /** No hubo conexion (sin red, DNS, conexion rechazada o cortada). */
        SIN_CONEXION,
        /** Se agoto el tiempo de espera. */
        TIEMPO,
        /** El servicio respondio con un error suyo (5xx). */
        SERVIDOR,
        /** El servicio no acepto la consulta (4xx): repetirla no sirve; suele pedir una app nueva. */
        RECHAZADA,
        /** Llego una respuesta que no se pudo leer (la BD cambio de forma o llego otra cosa). */
        RESPUESTA,
        /** La instalacion no tiene la direccion o la llave del servicio. */
        CONFIGURACION,
        /** El mensaje ya es la frase para la persona (escrituras de Comunidad y Auth). */
        OTRO,
    }

    /** Fallo la red del telefono o la conexion con el servicio: el consejo es revisar la conexion. */
    val esDeRed: Boolean get() = motivo == Motivo.SIN_CONEXION || motivo == Motivo.TIEMPO

    /**
     * Vale la pena un segundo intento de un GET (idempotente): la conexion fallo o el servicio fallo
     * (5xx). Nunca un 4xx (la misma consulta da lo mismo) ni un tiempo agotado (otra espera igual de
     * larga antes de mostrar la copia en disco).
     */
    val reintentable: Boolean get() = motivo == Motivo.SIN_CONEXION || motivo == Motivo.SERVIDOR

    companion object {
        private const val ETIQUETA_LOG = "SIFEC"

        const val REVISA_CONEXION = "Revisa tu conexión e inténtalo de nuevo."
        const val EN_UN_MOMENTO = "Inténtalo de nuevo en un momento."
        const val ACTUALIZA_APP = "Si sigue pasando, actualiza la app."
        const val SIN_CONFIGURAR = "Esta instalación no tiene configurada la conexión con SIFEC."

        /** Sin conexion o tiempo agotado (OkHttp lanza InterruptedIOException por el callTimeout y SocketTimeoutException). */
        fun sinConexion(causa: IOException, detalle: String? = null): ErrorConsulta {
            val tiempo = causa is InterruptedIOException
            return ErrorConsulta(
                if (tiempo) "la conexión tardó demasiado" else "no hubo conexión",
                causa,
                if (tiempo) Motivo.TIEMPO else Motivo.SIN_CONEXION,
                null,
                detalle,
            )
        }

        /**
         * El servicio respondio con un codigo que no es 2xx: 5xx es un error suyo; lo demas, que no acepto la consulta.
         * `codigoBd`: el "code" de PostgREST en el cuerpo, si lo trae (codigoDeCuerpo).
         */
        fun porCodigo(codigo: Int, detalle: String? = null, codigoBd: String? = null): ErrorConsulta =
            if (codigo in 500..599) ErrorConsulta("el servicio no está disponible ahora", null, Motivo.SERVIDOR, codigo, detalle, codigoBd)
            else ErrorConsulta("el servicio no aceptó la consulta", null, Motivo.RECHAZADA, codigo, detalle, codigoBd)

        private val CODIGO_BD = Regex("\"code\"\\s*:\\s*\"([^\"]{1,16})\"")

        /**
         * El "code" del cuerpo de error de PostgREST ({"code":"PGRST202","message":...}); null si no lo trae. Solo se
         * mira el comienzo del cuerpo: el resto no se guarda (puede traer datos de la consulta).
         */
        fun codigoDeCuerpo(cuerpo: String?): String? = cuerpo?.take(2048)?.let { CODIGO_BD.find(it)?.groupValues?.get(1) }

        /** La respuesta llego pero no se entiende (JSON con otra forma, cuerpo vacio). */
        fun respuestaIlegible(causa: Throwable?, detalle: String? = null): ErrorConsulta =
            ErrorConsulta("la respuesta no se pudo leer", causa, Motivo.RESPUESTA, null, detalle)

        /** Falta la direccion o la llave del servicio en esta instalacion (build sin configurar). */
        fun sinConfigurar(detalle: String? = null): ErrorConsulta =
            ErrorConsulta("falta configurar la conexión", null, Motivo.CONFIGURACION, null, detalle)

        /** true si el fallo fue de red: un ErrorConsulta SIN_CONEXION o TIEMPO, o un IOException suelto. */
        fun esDeRed(e: Throwable?): Boolean = when (e) {
            null -> false
            is ErrorConsulta -> e.esDeRed
            is IOException -> true
            else -> false
        }

        /**
         * Frase para la pantalla, sin hosts, codigos ni nombres de clases. Con `base` ("No se pudieron leer
         * las alertas.") la completa con el consejo: revisar la conexion si fallo la red, intentar en un
         * momento si fallo el servicio, actualizar la app si el servicio no acepta la consulta o no se entiende
         * su respuesta. Sin `base`, dice que paso y el consejo. Un ErrorConsulta OTRO (frase de Comunidad o
         * Auth) se dice tal cual. Cualquier otra excepcion no muestra su mensaje: puede traer detalles tecnicos.
         */
        fun paraPersona(e: Throwable?, base: String? = null): String {
            val motivo = when (e) {
                is ErrorConsulta -> e.motivo
                is IOException -> Motivo.SIN_CONEXION
                else -> null
            }
            if (e is ErrorConsulta && motivo == Motivo.OTRO) {
                val frase = frase(e.message) ?: EN_UN_MOMENTO
                return if (base.isNullOrBlank()) frase else "${frase(base)} $frase"
            }
            val consejo = when (motivo) {
                Motivo.SIN_CONEXION, Motivo.TIEMPO -> REVISA_CONEXION
                Motivo.RECHAZADA, Motivo.RESPUESTA -> ACTUALIZA_APP
                Motivo.CONFIGURACION -> SIN_CONFIGURAR
                else -> EN_UN_MOMENTO
            }
            if (!base.isNullOrBlank()) return "${frase(base)} $consejo"
            val que = when (motivo) {
                Motivo.SIN_CONEXION -> "No se pudo conectar."
                Motivo.TIEMPO -> "La conexión tardó demasiado."
                Motivo.SERVIDOR -> "El servicio no está disponible ahora."
                Motivo.RECHAZADA -> "El servicio no aceptó la consulta."
                Motivo.RESPUESTA -> "No se pudo leer la respuesta."
                Motivo.CONFIGURACION -> return SIN_CONFIGURAR
                else -> "No se pudieron leer los datos."
            }
            return "$que $consejo"
        }

        /** "algo" -> "Algo."; null o en blanco -> null. */
        private fun frase(texto: String?): String? {
            val t = texto?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val mayuscula = t.replaceFirstChar { it.uppercase() }
            return if (mayuscula.last() in ".!?…") mayuscula else "$mayuscula."
        }

        /**
         * Lo tecnico va solo al registro del sistema (adb logcat -s SIFEC): donde, la clase, el motivo, el
         * codigo y el detalle. `donde` es una etiqueta sin datos de la persona (el nombre de la consulta,
         * nunca coordenadas ni tokens). En las pruebas JVM android.util.Log no existe: se ignora.
         */
        fun registrar(donde: String, e: Throwable) {
            val c = e as? ErrorConsulta
            val texto = buildString {
                append(donde).append(": ").append(e.javaClass.simpleName)
                if (c != null) append(" ").append(c.motivo.name)
                c?.codigo?.let { append(" ").append(it) }
                (c?.detalle ?: e.message)?.let { append(" - ").append(it) }
                e.cause?.let { append(" (causa: ").append(it.javaClass.simpleName).append(")") }
            }
            try {
                Log.w(ETIQUETA_LOG, texto)
            } catch (_: RuntimeException) {
                // pruebas JVM: "Method w in android.util.Log not mocked"
            }
        }
    }
}
