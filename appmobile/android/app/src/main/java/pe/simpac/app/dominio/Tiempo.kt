package pe.simpac.app.dominio

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** Fechas y horas en lenguaje claro, siempre en la hora del Peru. */
object Tiempo {
    val ZONA_PERU: ZoneId = ZoneId.of("America/Lima")
    const val DESACTUALIZADO_MS: Long = 3 * 60 * 60 * 1000L   // mas de 3 h sin dato nuevo

    private val MESES = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "set", "oct", "nov", "dic")
    private val DIAS = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")
    private val DIAS_CORTOS = listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom")
    private val HORA_DE_UN_DIGITO = Regex("^\\d:\\d\\d")   // "6:00": compilada una vez, fechaHoraMs corre por cada lectura

    /** Milisegundos de un timestamp ISO de la BD ("2026-10-20T14:05:11.123+00:00", con o sin zona); null si no se entiende. */
    fun parsearMs(texto: String?): Long? {
        if (texto.isNullOrBlank()) return null
        val t = texto.trim()
        return try {
            OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            try {
                Instant.parse(t).toEpochMilli()
            } catch (_: DateTimeParseException) {
                try {
                    // sin zona: se asume hora del Peru (asi guarda el worker fecha + hora)
                    LocalDateTime.parse(t).atZone(ZONA_PERU).toInstant().toEpochMilli()
                } catch (_: DateTimeParseException) {
                    null
                }
            }
        }
    }

    /**
     * Milisegundos de una fecha "2026-12-01" y una hora "18:00" (o "6:00", "18:00:00") de Lima, como las guarda
     * el worker para las lecturas de ANA; null si falta alguna o no se entiende.
     */
    fun fechaHoraMs(fecha: String?, hora: String?): Long? {
        val f = fecha?.trim()?.take(10)?.takeIf { it.length == 10 } ?: return null
        val h = hora?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val hh = if (HORA_DE_UN_DIGITO.containsMatchIn(h)) "0$h" else h
        return try {
            LocalDateTime.parse("${f}T$hh").atZone(ZONA_PERU).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            null
        }
    }

    /** "hoy 18:00", "ayer 18:00" o "1 dic, 18:00" en hora del Peru; "" sin hora. */
    fun diaHora(ms: Long?, ahoraMs: Long = System.currentTimeMillis()): String {
        if (ms == null) return ""
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        val hhmm = String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
        return when (hoyPeru(ahoraMs).toEpochDay() - f.toLocalDate().toEpochDay()) {
            0L -> "hoy $hhmm"
            1L -> "ayer $hhmm"
            else -> horaCorta(ms)
        }
    }

    /** "hace 5 min", "hace 2 h", "hace 3 días"; "recién" si tiene menos de un minuto; "" si no hay fecha. */
    fun haceTexto(ms: Long?, ahoraMs: Long = System.currentTimeMillis()): String {
        if (ms == null) return ""
        val dif = ahoraMs - ms
        if (dif < 0) return "recién"
        val min = dif / 60_000
        if (min < 1) return "recién"
        if (min < 60) return "hace $min min"
        val horas = min / 60
        if (horas < 24) return "hace $horas h"
        val dias = horas / 24
        return if (dias == 1L) "hace 1 día" else "hace $dias días"
    }

    /**
     * Cuanto tiempo es `duracionMs`, con horas y minutos (la web: lib/tiempo.js textoHace): "hace menos de 1 min",
     * "hace 25 min", "hace 1 h 31 min", "hace 3 h" o, desde 48 h, "hace 3 días".
     */
    fun textoHace(duracionMs: Long): String {
        val min = maxOf(0L, duracionMs / 60_000)
        if (min < 1) return "hace menos de 1 min"
        if (min < 60) return "hace $min min"
        val h = min / 60
        if (h >= 48) return "hace ${h / 24} días"
        return if (min % 60 != 0L) "hace $h h ${min % 60} min" else "hace $h h"
    }

    /**
     * "Última lectura: ayer 00:00 (hace 39 h)": la ultima lectura de una estacion con su edad (la web: zonaAhora.js
     * textoUltimaLectura, con lib/tiempo.js diaLegible: "hoy", "ayer" o "17 dic").
     */
    fun ultimaLectura(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        val hhmm = String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
        val dia = when (hoyPeru(ahoraMs).toEpochDay() - f.toLocalDate().toEpochDay()) {
            0L -> "hoy"
            1L -> "ayer"
            else -> "${f.dayOfMonth} ${MESES[f.monthValue - 1]}" + (if (f.year != hoyPeru(ahoraMs).year) " ${f.year}" else "")
        }
        return "Última lectura: $dia $hhmm (${textoHace(ahoraMs - ms)})"
    }

    /** "20 oct, 14:05" en hora del Peru. */
    fun horaCorta(ms: Long?): String {
        if (ms == null) return ""
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        return "${f.dayOfMonth} ${MESES[f.monthValue - 1]}, " + String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
    }

    /**
     * Un momento dicho dentro de una frase, en hora del Peru (frontend/src/lib/tiempo.js momentoFrase): "las 18:09"
     * (hoy), "la 01:05", "ayer a las 18:09" o "el 1 dic" ("el 28 dic 2025" si es de otro anio).
     */
    fun momentoFrase(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        val hhmm = String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
        val las = "${if (hhmm.startsWith("01:")) "la" else "las"} $hhmm"
        val hoy = hoyPeru(ahoraMs)
        return when (hoy.toEpochDay() - f.toLocalDate().toEpochDay()) {
            0L -> las
            1L -> "ayer a $las"
            else -> "el ${f.dayOfMonth} ${MESES[f.monthValue - 1]}" + (if (f.year != hoy.year) " ${f.year}" else "")
        }
    }

    /** "desde las 18:09", "desde ayer a las 18:09" o "desde el 1 dic" (tiempo.js desdeCuando). */
    fun desdeCuando(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String = "desde ${momentoFrase(ms, ahoraMs)}"

    /** "de las 18:09", "de ayer a las 18:09" o "del 1 dic" (la web: lib/tiempo.js deCuando). */
    fun deCuando(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String = "de ${momentoFrase(ms, ahoraMs)}".replace(Regex("^de el "), "del ")

    /**
     * "el 19 dic" ("el 19 dic 2025" si es de otro ano), en hora de Peru y sin la hora, aunque sea de ayer: la fecha de un
     * corte largo de ANA (la web: lib/salud.js elDia; el servidor: titular.py _dia_con_anio).
     */
    fun elDia(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        return "el ${f.dayOfMonth} ${MESES[f.monthValue - 1]}" + (if (f.year != hoyPeru(ahoraMs).year) " ${f.year}" else "")
    }

    /**
     * "23 dic 07:00" en hora del Peru, siempre con la fecha y sin coma ("2 ene 2027 23:59" si es de otro anio): la fecha
     * dentro de las frases de la zona de un rio y de sus avisos (la web: lib/zonaRio.js diaHora). No reemplaza a horaCorta
     * ("20 oct, 14:05"), que siguen usando las lineas de fuente.
     */
    fun diaMesHora(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String =
        "${elDia(ms, ahoraMs).removePrefix("el ")} ${hhmm(ms)}"

    /** "14:05" si es de hoy en el Peru; si no, "19 dic 14:05" ("19 dic 2025 14:05" si es de otro anio): lib/tiempo.js horaPeru. */
    fun horaPeru(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String =
        if (Instant.ofEpochMilli(ms).atZone(ZONA_PERU).toLocalDate() == hoyPeru(ahoraMs)) hhmm(ms) else diaMesHora(ms, ahoraMs)

    /**
     * "hoy 10:00", "mañana 13:00", "ayer 23:30" o "17 dic 10:00" ("30 dic 2025 10:00" si es de otro anio), en hora del Peru y
     * sin coma (la web: lib/tiempo.js momentoPeru): la hora de una lectura en la ficha de una estacion de SENAMHI.
     */
    fun momentoPeru(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val dia = Instant.ofEpochMilli(ms).atZone(ZONA_PERU).toLocalDate()
        val cual = when (dia.toEpochDay() - hoyPeru(ahoraMs).toEpochDay()) {
            0L -> "hoy"
            1L -> "mañana"
            -1L -> "ayer"
            else -> elDia(ms, ahoraMs).removePrefix("el ")
        }
        return "$cual ${hhmm(ms)}"
    }

    /** "07:00": la hora del Peru con el reloj de 24 h. */
    private fun hhmm(ms: Long): String {
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        return String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
    }

    /**
     * Desde la ultima lectura de una estacion, siempre con su hora: "desde las 18:00", "desde ayer a las 18:00" o
     * "desde el 18 dic 18:00" (la web: lib/lenguaje.js desdeLectura).
     */
    fun desdeLectura(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val d = desdeCuando(ms, ahoraMs)
        if (!d.startsWith("desde el ")) return d
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        return "$d " + String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
    }

    /**
     * Desde cuando rige algo que todavia no empieza (un aviso hidrologico que SENAMHI publica antes de su inicio), en hora
     * del Peru (la web: lib/zonaRio.js desdeDiaHora): "desde las 07:00" ("desde la 01:30") si es hoy; si no, "desde el
     * dom 20 07:00" (el dia de la semana evita confundir el dia del mes).
     */
    fun desdeDiaHora(ms: Long, ahoraMs: Long = System.currentTimeMillis()): String {
        val f = Instant.ofEpochMilli(ms).atZone(ZONA_PERU)
        val hhmm = String.format(Locale.US, "%02d:%02d", f.hour, f.minute)
        if (f.toLocalDate() == hoyPeru(ahoraMs)) return "desde ${if (hhmm.startsWith("01:")) "la" else "las"} $hhmm"
        return "desde el ${DIAS_CORTOS[f.dayOfWeek.value - 1]} ${f.dayOfMonth} $hhmm"
    }

    /** "20 oct, 14:05 (hace 2 h)". */
    fun horaConHace(ms: Long?, ahoraMs: Long = System.currentTimeMillis()): String {
        if (ms == null) return "sin hora"
        return "${horaCorta(ms)} (${haceTexto(ms, ahoraMs)})"
    }

    /** true si el dato tiene mas de 3 h (o no tiene hora). */
    fun desactualizado(ms: Long?, ahoraMs: Long = System.currentTimeMillis()): Boolean =
        ms == null || ahoraMs - ms > DESACTUALIZADO_MS

    /** Fecha de hoy en el Peru ("2026-10-20"). */
    fun hoyPeru(ahoraMs: Long = System.currentTimeMillis()): LocalDate =
        Instant.ofEpochMilli(ahoraMs).atZone(ZONA_PERU).toLocalDate()

    /** "Hoy", "Mañana" o el dia de la semana ("Jueves") para una fecha "AAAA-MM-DD". */
    fun etiquetaDia(fecha: String, hoy: LocalDate = hoyPeru()): String {
        val f = try { LocalDate.parse(fecha, DateTimeFormatter.ISO_LOCAL_DATE) } catch (_: DateTimeParseException) { return fecha }
        return when (f.toEpochDay() - hoy.toEpochDay()) {
            0L -> "Hoy"
            1L -> "Mañana"
            else -> DIAS[f.dayOfWeek.value - 1].replaceFirstChar { it.uppercase() }
        }
    }

    /** "20 oct 2026" para una fecha "AAAA-MM-DD"; el texto tal cual si no se entiende. */
    fun fechaLarga(fecha: String?): String {
        if (fecha.isNullOrBlank()) return ""
        val f = try { LocalDate.parse(fecha.take(10)) } catch (_: DateTimeParseException) { return fecha }
        return "${f.dayOfMonth} ${MESES[f.monthValue - 1]} ${f.year}"
    }
}
