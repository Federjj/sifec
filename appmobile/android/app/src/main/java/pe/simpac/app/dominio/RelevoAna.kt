package pe.simpac.app.dominio

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pe.simpac.app.data.Latido

/** Un intento de mandar el reporte de ANA de `fecha` ("2026-12-22"): cuando empezo y si el servidor lo acepto. */
@Serializable
data class EnvioAna(val fecha: String, val ms: Long, val ok: Boolean)

/**
 * El relevo comunitario de ANA del lado del telefono, sus reglas (data/RelevoAna.kt las aplica). ANA solo atiende pedidos
 * desde el Peru y el servidor de SIFEC corre afuera: la app, que si la lee (AnaDirecta), le manda ese reporte tal cual. El
 * servidor no usa lo que manda un telefono solo: cada lectura cuenta cuando llega igual desde dos redes distintas. La app
 * no decide nada, solo manda.
 *
 * El contrato es del servidor (supabase/migrations/20261222220000_relevo_ana_comunidad.sql, su cabecera y su comment on
 * function; backend/ingesta/relevo_comunidad.py). Con la app abierta y en pantalla:
 *  1. lee el reporte de hoy y lo manda al abrir y despues cada hora (no antes de 50 min desde su ultimo envio de esa fecha),
 *     aunque no haya cambiado y aunque el servidor ya tenga datos al dia por los telefonos. Solo deja de leer y mandar si el
 *     servidor ya tiene ANA directo al dia (anaDirectaAlDia);
 *  2. antes del de hoy manda el de ayer si el de hoy viene vacio ("[]", de madrugada) o si no mando el de ayer en 6 h;
 *  3. a lo mas 6 envios por hora; uno rechazado o que no llego no se repite en esa hora;
 *  4. con la app cerrada no manda nada.
 * Lo que va es solo el reporte nacional de ANA: nada de la persona ni del telefono. Modulo puro.
 */
object RelevoAna {
    /** La funcion de la base que recibe el reporte: POST /rest/v1/rpc/relevo_ana. */
    const val FUNCION = "relevo_ana"

    /** Donde quedan en disco los intentos de las ultimas horas (CacheDisco). */
    const val CLAVE = "relevo_ana"

    private const val MIN_MS = 60_000L

    /** Con la app en pantalla, el reporte de hoy va cada hora; uno que no llego se repite recien a la hora. */
    const val CADA_MS = 60 * MIN_MS

    /**
     * Si no se pudo leer ANA (la app abierta sin senal), cuando se vuelve a intentar: sin reporte no hubo envio, no hay que
     * esperar a la hora. Un poco mas que la pausa que deja una falla en las pantallas (Repositorio.PAUSA_ANA_MS).
     */
    const val RELEE_MS = 12 * MIN_MS

    /** Al abrir la app no se vuelve a mandar una fecha antes de esto desde su ultimo envio. */
    const val MINIMO_MS = 50 * MIN_MS

    /** El reporte de ayer va antes del de hoy si no se mando en este plazo. */
    const val AYER_MS = 6 * 60 * MIN_MS

    /** Cuantos envios como mucho en una hora, de cualquier fecha (el servidor rechaza el septimo). */
    const val TOPE = 6

    /** Cuanto vale un latido de quien lee ANA directo (relevo_ana.py RELEVO_FRESCO_MIN). */
    const val DIRECTA_FRESCA_MS = 90 * MIN_MS

    /** Con ANA directo al dia en el servidor, cada cuanto se vuelve a mirar si sigue asi (sin leer ANA ni mandar nada). */
    const val REVISA_MS = 15 * MIN_MS

    /** Lo que va de cada fila del reporte, con los nombres de ANA y en el orden de supabase/pruebas/relevo_ana.sql. */
    val CLAVES: List<String> = listOf(
        "ESTACION", "RIO", "DEPARTAMENTO", "PROVINCIA", "DISTRITO", "OPERADOR", "VALOR", "UNIDADMEDIDA", "UALERTA", "UEMERGENCIA",
        "TENDENCIA", "HORA", "LATITUD", "LONGITUD", "IDESTACION",
    )

    /** Sin isLenient: lo que no es JSON (una pagina HTML, una respuesta cortada) no se lee. */
    private val ESTRICTO: Json = Json.Default
    private val REGISTRO = ListSerializer(EnvioAna.serializer())

    /**
     * El cuerpo del envio: la fecha del reporte, sus filas y la version de la app. Cada fila va con las CLAVES que ANA trajo
     * y sus valores tal como vinieron, espacios incluidos: nada se convierte, se recorta ni se completa.
     */
    fun cuerpo(fecha: LocalDate, filas: List<JsonObject>, version: String): String = buildJsonObject {
        put("p_fecha", fecha.toString())
        put("p_filas", JsonArray(filas.map { f -> JsonObject(CLAVES.filter { it in f }.associateWith { f.getValue(it) }) }))
        put("p_version", version)
    }.toString()

    /** El servidor acepto el envio: {"ok": true, ...}. Un {"ok": false, ...} o cualquier otra respuesta, no. */
    fun aceptado(respuesta: String): Boolean {
        val r = try {
            ESTRICTO.parseToJsonElement(respuesta) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
        return (r?.get("ok") as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
    }

    /**
     * El servidor ya tiene ANA leida directo y al dia: lo mismo que hace saltar a su tarea de los telefonos
     * (relevo_comunidad.py _salto). El latido 'ingesta' con caudal, con fallas o sin ellas, o el latido 'ana' con caudal, sin
     * fallas y que no sea de los telefonos (fuente 'comunidad': ese no apaga el relevo), de los ultimos 90 min. Sin latidos
     * no se sabe: el relevo sigue.
     */
    fun anaDirectaAlDia(latidos: List<Latido>?, ahoraMs: Long): Boolean = latidos.orEmpty().any { l ->
        val r = l.resumen as? JsonObject
        val ts = Tiempo.parsearMs(l.ts)
        if (r == null || ts == null || ahoraMs - ts > DIRECTA_FRESCA_MS || !tieneValor(r["caudal"])) false
        else when (l.servicio) {
            "ingesta" -> true
            "ana" -> (r["fuente"] as? JsonPrimitive)?.content != FuenteTelefonos.ORIGEN && (r["fallas"] as? JsonArray)?.isEmpty() == true
            else -> false
        }
    }

    private fun tieneValor(e: JsonElement?): Boolean = e != null && e !is JsonNull

    // ---- cuando toca, con los intentos guardados (`registro`) ----

    /** Los intentos que todavia deciden algo: de las ultimas 6 h; uno con una hora futura (se cambio la del telefono), no. */
    fun vigentes(registro: List<EnvioAna>, ahoraMs: Long): List<EnvioAna> = registro.filter { ahoraMs - it.ms in 0 until AYER_MS }

    /**
     * Cuanto falta para leer y mandar el reporte de `hoy`; 0, ya toca: sin ningun envio de esa fecha, con el ultimo aceptado
     * hace 50 min o mas, o con el ultimo que no llego hace una hora o mas. Si no toca, se espera a la hora del ultimo. Con el
     * tope de la hora lleno, ademas, hasta que quepa otro.
     */
    fun faltaParaHoy(registro: List<EnvioAna>, hoy: LocalDate, ahoraMs: Long): Long {
        val ultimo = ultimoDe(registro, hoy, ahoraMs)
        val porHora = if (ultimo == null || (ultimo.ok && ahoraMs - ultimo.ms >= MINIMO_MS)) 0L else ultimo.ms + CADA_MS - ahoraMs
        return maxOf(0L, porHora, faltaPorTope(registro, ahoraMs))
    }

    /**
     * Toca mandar el reporte de `ayer` antes del de hoy: el de hoy viene vacio (`hoyVacio`) o ningun envio de ayer se acepto
     * en las ultimas 6 h (el que se mando cuando esa fecha era hoy tambien cuenta). Nunca antes de 50 min del ultimo aceptado
     * ni en la hora de uno que no llego.
     */
    fun tocaAyer(registro: List<EnvioAna>, ayer: LocalDate, hoyVacio: Boolean, ahoraMs: Long): Boolean {
        val ultimo = ultimoDe(registro, ayer, ahoraMs)
        if (ultimo != null && ahoraMs - ultimo.ms < (if (ultimo.ok) MINIMO_MS else CADA_MS)) return false
        return hoyVacio || vigentes(registro, ahoraMs).none { it.ok && it.fecha == ayer.toString() }
    }

    /** Cuanto falta para que quepa otro envio en la hora (TOPE, de cualquier fecha); 0, ya cabe. */
    fun faltaPorTope(registro: List<EnvioAna>, ahoraMs: Long): Long {
        val enLaHora = registro.filter { ahoraMs - it.ms in 0 until CADA_MS }.map { it.ms }.sorted()
        return if (enLaHora.size < TOPE) 0L else enLaHora[enLaHora.size - TOPE] + CADA_MS - ahoraMs
    }

    private fun ultimoDe(registro: List<EnvioAna>, fecha: LocalDate, ahoraMs: Long): EnvioAna? =
        vigentes(registro, ahoraMs).filter { it.fecha == fecha.toString() }.maxByOrNull { it.ms }

    // ---- el registro en disco ----

    fun escribirRegistro(registro: List<EnvioAna>): String = ESTRICTO.encodeToString(REGISTRO, registro)

    /** Los intentos guardados que siguen vigentes; sin nada guardado o ilegible, ninguno. */
    fun leerRegistro(texto: String?, ahoraMs: Long): List<EnvioAna> {
        if (texto.isNullOrBlank()) return emptyList()
        val lista = try {
            ESTRICTO.decodeFromString(REGISTRO, texto)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
        return vigentes(lista, ahoraMs)
    }
}
