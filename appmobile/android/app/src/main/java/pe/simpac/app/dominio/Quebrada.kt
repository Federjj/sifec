package pe.simpac.app.dominio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.data.JsonSifec
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/** Que dice el bloque del aviso de huaicos (lib/quebrada.js textoQuebrada: estado). */
enum class CasoQuebrada {
    /** Una zona del aviso a 0 m: dentro o a 225 m o menos de su borde (la precision del dato). */
    DENTRO,
    /** Una zona del aviso a 226-1000 m. */
    CERCA,
    /** El aviso tiene zonas, ninguna a 1 km o menos. */
    LEJOS,
    /** El aviso que rige no marco zonas. */
    SIN_ZONAS,
    /** De 13:00 a 15:30 el aviso del dia todavia no sale. */
    PENDIENTE,
    /** No se pudo leer: el servidor no lo leyo, la consulta fallo en este telefono o el aviso que se tenia ya vencio. */
    SIN_LECTURA,
}

/**
 * Lo que dice el bloque del aviso de huaicos de Inicio para una fila de quebrada_en (lib/quebrada.js textoQuebrada).
 *  - destacado: va arriba, bajo la tarjeta del nivel (DENTRO o CERCA)
 *  - tono: el tono del semaforo del color del aviso, solo para el icono y la franja del borde; null en gris
 *  - frase: la oracion principal; accion: que hacer (destacado); lugar: el distrito de la zona
 *  - aparte: que no cambia el nivel de la zona (destacado); nota: que un huaico puede bajar igual
 *  - datos: numero y vigencia del aviso; lectura: cuando se leyo ("Leído a las 04:34."; con mas de 90 min, con su
 *    edad: "Leído a las 03:14 (hace 1 h 31 min).") o, sin lectura, la ultima ("Última lectura: 04:34."); lecturaVieja:
 *    mas de 90 min
 *  - margen: la ubicacion del telefono no alcanza para afirmar una distancia de cientos de metros (su margen pasa de
 *    PRECISION_M): lo dice ("Tu ubicación tiene un margen de unos 2 km: las distancias de este aviso son
 *    aproximadas."); null si no hace falta
 *  - conFuente: se muestran datos del aviso: va la leyenda literal de SENAMHI
 */
data class TextoQuebrada(
    val caso: CasoQuebrada,
    val frase: String,
    val destacado: Boolean = false,
    val nivel: Int? = null,
    val color: String? = null,
    val tono: Nivel? = null,
    val accion: String? = null,
    val lugar: String? = null,
    val aparte: String? = null,
    val nota: String? = null,
    val datos: String? = null,
    val lectura: String? = null,
    val lecturaVieja: Boolean = false,
    val conFuente: Boolean = false,
    val margen: String? = null,
)

/**
 * El aviso oficial de SENAMHI de posibles huaicos (activacion de quebradas) en el punto de Inicio: lo que dice la app
 * con la fila de la funcion quebrada_en(lon, lat) de la BD (migracion 20261222000000_aviso_quebrada). Puerto de
 * frontend/src/lib/quebrada.js: los mismos textos con los mismos datos. Modulo puro.
 *
 * quebrada_en devuelve siempre una fila (FilaQuebrada): estado 'con_zonas' | 'sin_zonas' | 'pendiente' | 'sin_lectura';
 * nivel 2 | 3 | 4 (o null) de la zona de nivel mas alto a 1 km o menos; distancia_m 0 dentro de la zona o a 225 m o
 * menos (no es "exactamente dentro"), si no 226 a 1000; distrito y provincia tal como los da SENAMHI (sin tildes y a
 * veces cortados: "Santa Cruz de Toled"); fecha, numero, inicio y fin del aviso que rige (de las 13:00 de Lima de su
 * fecha a las 13:00 del dia siguiente); leido_en, la ultima vez que el servidor lo confirmo.
 *
 * Este aviso va aparte del nivel de la zona: no cambia el semaforo (Semaforo no lo lee) ni manda avisos al telefono.
 * Nada de lo que dice es verde ni calma: un aviso sin zonas, uno que todavia no sale o uno que no se pudo leer van en gris.
 */
object Quebrada {
    const val TITULO = "Aviso de posibles huaicos"
    /** Nivel del aviso -> el color que dice SENAMHI. */
    val COLOR: Map<Int, String> = mapOf(2 to "amarillo", 3 to "naranja", 4 to "rojo")
    /** Nivel del aviso -> el tono del semaforo, solo para el icono y la franja (nunca cambia el nivel de la zona). */
    val TONO: Map<Int, Nivel> = mapOf(2 to Nivel.AVISO, 3 to Nivel.ALERTA, 4 to Nivel.EMERGENCIA)
    /** Que hacer, por nivel: textos de la web y la app, no de SENAMHI (no se guardan los suyos). */
    val ACCION: Map<Int, String> = mapOf(
        2 to "Las lluvias podrían activar quebradas: ten cuidado cerca de cauces y quebradas secas.",
        3 to "Es probable que se activen quebradas: evita cauces y quebradas secas.",
        4 to "Es muy probable que se activen quebradas: aléjate de cauces y quebradas.",
    )
    const val APARTE = "Es un aviso aparte: no cambia el nivel de tu zona."
    const val SIN_LECTURA = "No pudimos leer el aviso de huaicos de SENAMHI."
    const val PENDIENTE = "Todavía no tenemos el aviso de huaicos de hoy de SENAMHI. Lo revisamos cada media hora."

    /** Lo que dice TalkBack del "Reintentar" del bloque: se distingue del de la zona, que vuelve a pedir todo Inicio. */
    const val REINTENTAR = "Reintentar el aviso de huaicos"
    const val CONSULTANDO = "Consultando el aviso de huaicos de SENAMHI…"
    const val NOTA_LEJOS = "Un huaico también puede bajar fuera de esas zonas."
    const val NOTA_SIN_ZONAS = "Aun así, puede bajar un huaico si llueve fuerte."

    /**
     * Una ubicacion del GPS con un margen mayor que esto no alcanza para "a 300 m o menos" ni para "estás en una zona": el
     * texto habla de tu ubicacion aproximada y dice su margen (el dato de SENAMHI ya tiene 225 m de precision).
     */
    const val PRECISION_M = 200.0

    /** El servidor lo confirma cada 30 min: tres vueltas sin confirmarlo es una lectura vieja (la hora se resalta). */
    const val LECTURA_VIEJA_MS = 90 * 60_000L
    /** Con Inicio a la vista se vuelve a pedir cada 30 min (el servidor lo revisa cada 30 min; hooks/useQuebrada.js). */
    const val CADA_MS = 30 * 60_000L
    /** ...y unos segundos despues de que vence el aviso que rige (13:00 de Lima), para no mostrar uno vencido. */
    const val TRAS_FIN_MS = 5_000L
    /** Si el servidor todavia da el aviso vencido (el reloj del telefono adelantado), cada minuto... */
    const val REINTENTO_FIN_MS = 60_000L
    /** ...hasta 15 min despues del fin. */
    const val VENCIDO_MAX_MS = 15 * 60_000L

    private val MESES = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "set", "oct", "nov", "dic")

    /**
     * La fila de la respuesta de PostgREST (una lista de una fila, o la fila sola); null si llega vacia. Lanza si el
     * cuerpo no es JSON o la fila no se entiende (el Repositorio lo da como respuesta ilegible: "No pudimos leer...").
     */
    fun fila(cuerpo: String): FilaQuebrada? {
        val e = JsonSifec.parseToJsonElement(cuerpo)
        val o = (if (e is JsonArray) e.firstOrNull() else e) as? JsonObject ?: return null
        return JsonSifec.decodeFromJsonElement(FilaQuebrada.serializer(), o)
    }

    /**
     * El punto que se consulta, redondeado a 4 decimales (~11 m, como la web); null sin un punto valido. Con el
     * centro del departamento el punto es siempre el mismo.
     */
    fun punto(lat: Double?, lon: Double?): Coord? {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite() || abs(lat) > 90 || abs(lon) > 180) return null
        fun r(v: Double): Double = Math.round(v * 1e4) / 1e4
        return Coord(r(lat), r(lon))
    }

    /** Metros redondeados hacia arriba a la centena: 226 -> 300, 461 -> 500, 954 -> 1000. */
    fun metrosHaciaArriba(m: Double): Int = (ceil(m / 100.0) * 100).toInt()

    /**
     * "a 300 m o menos" (el dato, redondeado hacia arriba a la centena: la zona puede estar mas cerca, nunca mas lejos);
     * de 901 a 1000 m, "a 1 km o menos". Sin metros (no deberia pasar con una zona), lo unico seguro: a 1 km o menos
     * (lib/quebrada.js aDistancia).
     */
    private fun aDistancia(m: Double?): String {
        if (m == null || !m.isFinite()) return "a 1 km o menos"
        val x = metrosHaciaArriba(m)
        return if (x >= 1000) "a 1 km o menos" else "a $x m o menos"
    }

    /** "unos 300 m", "unos 2 km" (el margen de la ubicacion, sin decimales de mas). */
    private fun metrosTexto(m: Double): String =
        if (m < 1000) "unos ${metrosHaciaArriba(m)} m" else "unos ${Math.round(m / 1000.0)} km"

    /** "20 dic" ("1 ene 2027" si es de otro anio que `hoy`). */
    private fun diaMes(dia: LocalDate, hoy: LocalDate): String =
        "${dia.dayOfMonth} ${MESES[dia.monthValue - 1]}" + (if (dia.year != hoy.year) " ${dia.year}" else "")

    private fun hhmm(ms: Long): String {
        val f = Instant.ofEpochMilli(ms).atZone(Tiempo.ZONA_PERU)
        return String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
    }

    private fun diaPeru(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(Tiempo.ZONA_PERU).toLocalDate()

    /**
     * "hoy a las 13:00", "ayer a las 13:00", "mañana a las 13:00" o "el 20 dic a las 13:00" (hora de Lima; la una lleva
     * articulo singular: "hoy a la 01:05"). null si la fecha no se entiende (lib/quebrada.js momentoAviso).
     */
    fun momentoAviso(fecha: String?, hoy: LocalDate): String? {
        val ms = Tiempo.parsearMs(fecha) ?: return null
        val h = hhmm(ms)
        val las = "${if (h.startsWith("01:")) "la" else "las"} $h"
        return when (val dia = diaPeru(ms)) {
            hoy -> "hoy a $las"
            hoy.minusDays(1) -> "ayer a $las"
            hoy.plusDays(1) -> "mañana a $las"
            else -> "el ${diaMes(dia, hoy)} a $las"
        }
    }

    /** "a las 04:34" (hoy), "ayer a las 23:34" o "el 20 dic a las 23:34". */
    private fun momentoLeido(fecha: String?, hoy: LocalDate): String? {
        val m = momentoAviso(fecha, hoy) ?: return null
        return if (m.startsWith("hoy ")) m.removePrefix("hoy ") else m
    }

    /** "14:05" si es de hoy; "21 dic 14:05" si es de otro dia ("21 dic 2025 14:05" si es de otro anio). */
    private fun horaPeru(ms: Long, hoy: LocalDate): String {
        val dia = diaPeru(ms)
        return if (dia == hoy) hhmm(ms) else "${diaMes(dia, hoy)} ${hhmm(ms)}"
    }

    /** "Aviso N.º 355, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima)." con lo que haya. */
    private fun datosAviso(f: FilaQuebrada, hoy: LocalDate): String? {
        val desde = momentoAviso(f.inicio, hoy)
        val hasta = momentoAviso(f.fin, hoy)
        val nombre = if (f.numero != null) "Aviso N.º ${f.numero}" else "Aviso de SENAMHI"
        return when {
            desde != null && hasta != null -> "$nombre, vigente desde $desde hasta $hasta (hora de Lima)."
            hasta != null -> "$nombre, vigente hasta $hasta (hora de Lima)."
            f.numero != null -> "$nombre."
            else -> null
        }
    }

    /**
     * Desde donde se mide: la ubicacion de la persona (la aproximada, si su margen no alcanza) o el centro de la ciudad
     * de la zona elegida (y entonces se dice).
     */
    private fun lugarDe(porGps: Boolean, ciudad: String?, aproximada: Boolean = false): Pair<String, String> {
        if (porGps && aproximada) return "Tu ubicación aproximada está" to "de tu ubicación aproximada"
        if (porGps) return "Estás" to "de tu ubicación"
        val centro = if (!ciudad.isNullOrBlank()) "centro de $ciudad" else "centro de la ciudad elegida"
        return "El $centro está" to "del $centro"
    }

    /** El distrito y la provincia de la zona, tal como los da SENAMHI. */
    private fun lugarZona(f: FilaQuebrada): String? {
        val distrito = f.distrito?.trim()?.takeIf { it.isNotEmpty() }
        val provincia = f.provincia?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            distrito != null -> "La zona está en el distrito de $distrito" + (provincia?.let { ", provincia de $it" } ?: "") + "."
            provincia != null -> "La zona está en la provincia de $provincia."
            else -> null
        }
    }

    /**
     * Lo que dice el bloque del aviso de huaicos para una fila de quebrada_en (null: no hay fila que mostrar). `porGps`:
     * el punto es la ubicacion de la persona, con `margenM` metros de margen (la precision del GPS; null si no se sabe);
     * si no, el centro de `ciudad` (la capital del departamento elegido). Con un margen de mas de PRECISION_M (o sin
     * saberlo) no se afirma "estás en una zona" ni "a 300 m o menos de tu ubicación": se habla de tu ubicacion
     * aproximada y se dice el margen. Un aviso que ya vencio no se muestra como el que rige; un estado desconocido es
     * como 'sin_lectura': nunca calma.
     */
    fun texto(
        fila: FilaQuebrada?,
        porGps: Boolean = false,
        ciudad: String? = null,
        ahoraMs: Long = System.currentTimeMillis(),
        margenM: Double? = 0.0,
    ): TextoQuebrada {
        val hoy = Tiempo.hoyPeru(ahoraMs)
        fun sinLeer(leido: String? = null) = TextoQuebrada(
            caso = CasoQuebrada.SIN_LECTURA,
            frase = SIN_LECTURA,
            lectura = Tiempo.parsearMs(leido)?.let { "Última lectura: ${horaPeru(it, hoy)}." },
        )
        val f = fila ?: return sinLeer()
        // un aviso que ya vencio no se muestra como el que rige: hasta la proxima consulta no se sabe el nuevo
        val finMs = Tiempo.parsearMs(f.fin)
        if (finMs != null && ahoraMs >= finMs) return sinLeer()

        val leidoMs = Tiempo.parsearMs(f.leido_en)
        val datos = datosAviso(f, hoy)
        // una lectura vieja dice su edad en el texto, no solo con el color y el reloj del bloque
        val vieja = leidoMs != null && ahoraMs - leidoMs > LECTURA_VIEJA_MS
        val lectura = leidoMs?.let { momentoLeido(f.leido_en, hoy) }
            ?.let { "Leído $it${if (vieja) " (${Tiempo.textoHace(ahoraMs - leidoMs)})" else ""}." }
        val aproximada = porGps && (margenM == null || !margenM.isFinite() || margenM > PRECISION_M)
        val (esta, de) = lugarDe(porGps, ciudad, aproximada)
        val margen = if (!aproximada) null else margenM?.takeIf { it.isFinite() && it > 0 }
            ?.let { "Tu ubicación tiene un margen de ${metrosTexto(it)}: las distancias de este aviso son aproximadas." }
            ?: "No sabemos con qué precisión se tomó tu ubicación: las distancias de este aviso son aproximadas."

        return when (f.estado) {
            "con_zonas" -> {
                val nivel = f.nivel?.takeIf { it in COLOR }
                if (nivel == null) {
                    TextoQuebrada(
                        caso = CasoQuebrada.LEJOS,
                        // en el pais: no se sabe donde (quebrada_en solo busca a 1 km o menos, con el borde incluido)
                        frase = "SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos $de.",
                        nota = NOTA_LEJOS,
                        datos = datos, lectura = lectura, lecturaVieja = vieja, conFuente = true, margen = margen,
                    )
                } else {
                    val color = COLOR.getValue(nivel)
                    val dentro = f.distancia_m != null && f.distancia_m == 0.0
                    TextoQuebrada(
                        caso = if (dentro) CasoQuebrada.DENTRO else CasoQuebrada.CERCA,
                        frase = if (dentro) "$esta en una zona de aviso $color por posible activación de quebradas (huaicos) de SENAMHI."
                        else "Hay una zona de aviso $color de huaicos ${aDistancia(f.distancia_m)} $de.",
                        destacado = true,
                        nivel = nivel,
                        color = color,
                        tono = TONO.getValue(nivel),
                        accion = ACCION.getValue(nivel),
                        lugar = lugarZona(f),
                        aparte = APARTE,
                        datos = datos, lectura = lectura, lecturaVieja = vieja, conFuente = true, margen = margen,
                    )
                }
            }
            "sin_zonas" -> {
                // antes de las 13:00 rige el de ayer: "de hoy" solo si es de hoy
                val cual = if (f.fecha?.take(10) == hoy.toString()) "de hoy" else "que rige ahora"
                TextoQuebrada(
                    caso = CasoQuebrada.SIN_ZONAS,
                    frase = "El aviso de huaicos de SENAMHI $cual no marca zonas.",
                    nota = NOTA_SIN_ZONAS,
                    datos = datos, lectura = lectura, lecturaVieja = vieja, conFuente = true,
                )
            }
            // no se muestra el aviso anterior, que ya vencio
            "pendiente" -> TextoQuebrada(caso = CasoQuebrada.PENDIENTE, frase = PENDIENTE)
            // 'sin_lectura' o un estado que esta version no conoce: nunca calma
            else -> sinLeer(f.leido_en)
        }
    }

    /**
     * Cuanto falta para volver a pedir el aviso con Inicio a la vista (hooks/useQuebrada.js): 30 min despues de la ultima
     * consulta (`consultadaMs`, haya salido bien o no) o, si antes vence el aviso que rige (`finMs`), 5 s despues de su
     * fin. Si al consultar despues del fin el servidor todavia dio el aviso vencido, se reintenta cada minuto hasta 15
     * min despues del fin. Entre 0 y 30 min.
     */
    fun esperaRecargaMs(finMs: Long?, consultadaMs: Long, ahoraMs: Long): Long {
        var proxima = consultadaMs + CADA_MS
        if (finMs != null) {
            proxima = when {
                consultadaMs < finMs + TRAS_FIN_MS -> minOf(proxima, finMs + TRAS_FIN_MS)
                consultadaMs - finMs < VENCIDO_MAX_MS -> minOf(proxima, consultadaMs + REINTENTO_FIN_MS)
                else -> proxima
            }
        }
        return (proxima - ahoraMs).coerceIn(0L, CADA_MS)
    }
}
