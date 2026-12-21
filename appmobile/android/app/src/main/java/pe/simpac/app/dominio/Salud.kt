package pe.simpac.app.dominio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Latido

/**
 * Lo que dice el latido de una tarea del worker (tabla latido) en su ultima vuelta.
 *  - `ok`: sin fallas y con el latido al dia.
 *  - `viejo`: el latido tiene mas de VUELTAS vueltas sin llegar (la tarea dejo de correr) o no dice cuando corrio.
 *  - `desdeMs`: desde cuando falla, si se sabe (resumen.fallando_desde; con el latido viejo, su ultima vuelta).
 */
data class SaludServicio(
    val servicio: String,
    val tsMs: Long?,
    val ok: Boolean,
    val fallas: List<String>,
    val desdeMs: Long?,
    val viejo: Boolean,
)

/** Lo que se sabe del lector de una fuente: leyo lo principal (OK), fallo o dejo de correr (FALLA), o no se sabe. */
enum class EstadoLector { OK, FALLA, DESCONOCIDO }

/**
 * Salud de las fuentes (puerto de frontend/src/lib/salud.js). El latido de cada tarea dice si SIFEC pudo leer la
 * fuente en su ultima vuelta; se escribe en cada vuelta, aunque la fuente fallara. La lectura mas nueva de ANA
 * (fecha + hora de caudal_actual) dice de cuando es el dato: son dos relojes distintos.
 */
object Salud {
    /** Cada cuanto corre cada tarea (backend/celery_app.py), en minutos. */
    val CADENCIA_MIN: Map<String, Int> = mapOf(
        "ingesta" to 60, "avisos" to 60, "pronostico" to 60, "rios" to 60, "hidrometria" to 60,
        "lluvia_nacional" to 30, "titular" to 30, "nowcast" to 10, "push" to 5, "enfen" to 360,
    )

    /** Un latido con mas de 3 vueltas sin llegar esta viejo: la tarea se cayo. */
    const val VUELTAS = 3

    /** Con ANA sin enviar datos, una lectura vale 6 h (no 24): un dato de ayer no dice como esta el rio hoy. */
    const val VENTANA_MEDIDOS_H = 6

    /** Con la lectura mas nueva de ANA del pais mas vieja que esto, la falla de ANA del latido se cree. */
    const val ANA_ATRASADA_H = 3

    /**
     * Fallas que dicen que SIFEC no pudo leer lo principal de la fuente (no una parte menor). 'migracion' (falta la
     * tabla) tambien: el lector no pudo guardar nada (backend/ingesta/titular.py FALLAS_AVISOS y FALLAS_HIDRO).
     */
    val CRITICAS: Map<String, List<String>> = mapOf(
        "avisos" to listOf("tabla", "tabla incompleta", "migracion"),
        "pronostico" to listOf("pagina", "catalogo"),
        "rios" to listOf("lista", "lista_rara", "vigentes_ilegibles", "migracion"),
        "lluvia_nacional" to listOf("umbrales"),
    )

    /**
     * Los latidos que leen Inicio y el mapa: los avisos de SENAMHI, la ingesta (ANA), el pronostico (Inicio no culpa a
     * SENAMHI de un pronostico viejo si el que fallo fue el lector de SIFEC) y los avisos hidrologicos.
     */
    val SERVICIOS: List<String> = listOf("avisos", "ingesta", "pronostico", "rios")

    private const val HORA_MS = 60 * 60_000L

    /** La salud de cada tarea a partir de las filas de latido, medida en `ahoraMs` (la hora en que se leyeron). */
    fun deLatidos(latidos: List<Latido>?, ahoraMs: Long): Map<String, SaludServicio> {
        val salud = LinkedHashMap<String, SaludServicio>()
        for (l in latidos.orEmpty()) {
            if (l.servicio.isBlank()) continue
            val resumen = l.resumen as? JsonObject
            val fallas = (resumen?.get("fallas") as? JsonArray)?.mapNotNull { texto(it) } ?: emptyList()
            val t = Tiempo.parsearMs(l.ts)
            val viejo = t == null || ahoraMs - t > VUELTAS * (CADENCIA_MIN[l.servicio] ?: 60) * 60_000L
            val ok = fallas.isEmpty() && !viejo
            val desde = if (ok) null else fechaMinima(resumen?.get("fallando_desde")) ?: (if (viejo) t else null)
            salud[l.servicio] = SaludServicio(l.servicio, t, ok, fallas, desde, viejo)
        }
        return salud
    }

    /**
     * Si el lector de `servicio` fallo en su ultima vuelta (una falla CRITICAS) o dejo de correr. false sin latido: sirve
     * para decir "no se pudo leer", nunca para afirmar que se leyo bien (para eso, estadoLector).
     */
    fun lectorFalla(salud: Map<String, SaludServicio>?, servicio: String): Boolean {
        val s = salud?.get(servicio) ?: return false
        return s.viejo || s.fallas.any { it in CRITICAS[servicio].orEmpty() }
    }

    fun estadoLector(salud: Map<String, SaludServicio>?, servicio: String): EstadoLector = when {
        lectorFalla(salud, servicio) -> EstadoLector.FALLA
        salud?.get(servicio) != null -> EstadoLector.OK
        else -> EstadoLector.DESCONOCIDO
    }

    /** No se puede confirmar que el lector leyo bien (fallo o no se sabe): no se afirma "no hay avisos". */
    fun lectorSinConfirmar(salud: Map<String, SaludServicio>?, servicio: String): Boolean =
        estadoLector(salud, servicio) != EstadoLector.OK

    /**
     * ANA no esta enviando datos: la ingesta anoto una falla de ANA (cualquier dia) o dejo de correr, y ademas la
     * lectura mas nueva del pais tiene mas de 3 h (o no hay ninguna). Sin latido de la ingesta no se afirma nada.
     */
    fun anaAtrasada(salud: Map<String, SaludServicio>?, ultimaPaisMs: Long?, ahoraMs: Long): Boolean {
        val s = salud?.get("ingesta") ?: return false
        if (!(s.viejo || s.fallas.any { it.startsWith("ana:") })) return false
        return ultimaPaisMs == null || ahoraMs - ultimaPaisMs > ANA_ATRASADA_H * HORA_MS
    }

    /** La lectura de ANA con valor mas nueva del pais (fecha + hora de Lima); null si no hay ninguna. */
    fun ultimaLecturaPais(caudales: List<CaudalActual>?): Long? =
        caudales.orEmpty().filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull()

    /**
     * La falla de un lector en palabras (salud.js fallasDeSalud): "SIFEC no pudo leer los avisos de SENAMHI desde las
     * 08:00: puede haber avisos nuevos que no se muestran." Con la tarea detenida dice "no revisa"; sin saber desde
     * cuando, "en su última revisión (hoy 19:48)". null si el lector no falla.
     */
    fun textoFalla(salud: Map<String, SaludServicio>?, servicio: String, ahoraMs: Long): String? {
        if (!lectorFalla(salud, servicio)) return null
        val s = salud?.get(servicio) ?: return null
        val (que, cola) = QUE_LEE[servicio] ?: (servicio to null)
        val verbo = if (s.viejo) "no revisa" else "no pudo leer"
        val base = "SIFEC $verbo $que ${cuando(s, ahoraMs)}"
        return if (cola != null) "$base: $cola." else "$base."
    }

    /** La misma falla, corta (para un chip): "avisos de SENAMHI sin leer desde las 08:00". null si no falla. */
    fun textoFallaCorto(salud: Map<String, SaludServicio>?, servicio: String, ahoraMs: Long): String? {
        if (!lectorFalla(salud, servicio)) return null
        val s = salud?.get(servicio) ?: return null
        val que = QUE_CORTO[servicio] ?: servicio
        return "$que ${if (s.viejo) "sin revisar" else "sin leer"} ${cuando(s, ahoraMs)}"
    }

    private val QUE_LEE: Map<String, Pair<String, String?>> = mapOf(
        "ingesta" to ("los ríos de ANA" to null),
        "avisos" to ("los avisos de SENAMHI" to "puede haber avisos nuevos que no se muestran"),
        "rios" to ("los avisos hidrológicos de SENAMHI" to "puede haber avisos de crecida que no se muestran"),
        "pronostico" to ("el pronóstico de SENAMHI" to null),
    )

    private val QUE_CORTO: Map<String, String> = mapOf(
        "ingesta" to "ríos de ANA",
        "avisos" to "avisos de SENAMHI",
        "rios" to "avisos hidrológicos de SENAMHI",
        "pronostico" to "pronóstico de SENAMHI",
    )

    /** "desde las 14:05" si se sabe desde cuando falla; si no, "en su última revisión (hoy 19:48)". */
    private fun cuando(s: SaludServicio, ahoraMs: Long): String = when {
        s.desdeMs != null -> Tiempo.desdeCuando(s.desdeMs, ahoraMs)
        s.tsMs != null -> "en su última revisión (${Tiempo.diaHora(s.tsMs, ahoraMs)})"
        else -> "en su última revisión"
    }

    private fun texto(e: JsonElement): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    /** fallando_desde: un ISO o, si el worker lo guarda por parte, un objeto de ISO (se toma el mas viejo). */
    private fun fechaMinima(e: JsonElement?): Long? = when (e) {
        null, is JsonNull -> null
        is JsonPrimitive -> Tiempo.parsearMs(e.content)
        is JsonObject -> e.values.mapNotNull { fechaMinima(it) }.minOrNull()
        is JsonArray -> e.mapNotNull { fechaMinima(it) }.minOrNull()
    }
}
