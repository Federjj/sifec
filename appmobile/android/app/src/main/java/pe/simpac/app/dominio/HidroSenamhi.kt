package pe.simpac.app.dominio

import pe.simpac.app.data.HidroSenamhiActual

/**
 * La red hidrometrica de SENAMHI (hidro_senamhi_actual), puerto de frontend/src/lib/hidroSenamhi.js y de la parte de
 * zonaAhora.js y backend/ingesta/titular.py que la usa:
 *  - una lectura es fresca si tiene 3 h o menos (FRESCO_H);
 *  - el color de SENAMHI (normal, amarillo, naranja o rojo) nunca es una alerta de SIFEC: no sube el nivel de la zona;
 *  - con ANA sin medir el departamento, todas sus estaciones frescas con color en normal hacen las veces de ANA
 *    (titular.py senamhi_sin_marca); una en amarillo, naranja o rojo no deja decir que los rios estan bien y se
 *    muestra aparte ("SENAMHI marca en naranja su estación Huallape, del río Chinchipe").
 * Modulo puro.
 */
object HidroSenamhi {
    /** Una lectura de la red con mas de esto ya no dice como esta el rio (hidroSenamhi.js FRESCO_SENAMHI_H). */
    const val FRESCO_H = 3

    /** Los colores de SENAMHI, de menor a mayor. */
    val NIVELES = listOf("normal", "amarillo", "naranja", "rojo")

    private const val HORA_MS = 60 * 60_000L
    private val MENORES = setOf("de", "del", "la", "las", "los", "el", "y")
    private val SIGLAS = Regex("\\b(Unc|Gore|Senamhi)\\b")
    private val INICIAL = Regex("(^|[\\s(-])(\\p{Ll})")

    /** El color de la fila si es uno de NIVELES (sin mayusculas ni espacios); null si no trae uno conocido. */
    fun nivel(f: HidroSenamhiActual): String? = f.nivel_alerta?.trim()?.lowercase()?.takeIf { it in NIVELES }

    /** La lectura tiene 3 h o menos. */
    fun fresca(f: HidroSenamhiActual, ahoraMs: Long): Boolean =
        Tiempo.parsearMs(f.fecha_hora)?.let { ahoraMs - it <= FRESCO_H * HORA_MS } == true

    /**
     * "PUERTO INCA" -> "Puerto Inca", "PUENTE DE LA ESTRELLA" -> "Puente de la Estrella" (hidroSenamhi.js
     * nombreEstacionSenamhi, con lenguaje.js nombreEstacion: sin la letra final M o H del tipo de estacion).
     */
    fun nombreEstacion(nombre: String?): String {
        val base = (nombre ?: "").trim().replace(Regex("\\s+[MH]$", RegexOption.IGNORE_CASE), "").lowercase()
        val t = INICIAL.replace(base) { m -> m.groupValues[1] + m.groupValues[2].uppercase() }
            .let { SIGLAS.replace(it) { m -> m.value.uppercase() } }
        return t.split(" ").mapIndexed { i, p -> if (i > 0 && p.lowercase() in MENORES) p.lowercase() else p }.joinToString(" ")
    }

    /** "SENAMHI marca en naranja su estación Huallape, del río Chinchipe" (hidroSenamhi.js textoNivel). */
    fun textoMarca(f: HidroSenamhiActual, nivel: String): String {
        val nombre = nombreEstacion(f.estacion)
        val rio = f.rio?.trim().orEmpty()
        return "SENAMHI marca en $nivel ${if (nombre.isNotBlank()) "su estación $nombre" else "una estación"}" + (if (rio.isNotEmpty()) ", del río $rio" else "")
    }

    /** Las estaciones de `departamento` con lectura fresca y color conocido (las que cuentan para la regla). */
    fun frescasConNivel(filas: List<HidroSenamhiActual>, departamento: String, ahoraMs: Long): List<HidroSenamhiActual> =
        filas.filter { Departamentos.mismo(it.departamento, departamento) && nivel(it) != null && fresca(it, ahoraMs) }

    /**
     * Todas las estaciones frescas con color de `departamento` estan en normal (y hay al menos una): la red hace las veces
     * de ANA (titular.py senamhi_sin_marca). Devuelve cuantas son; null si no hay ninguna o alguna marca un color.
     */
    fun estacionesEnNormal(filas: List<HidroSenamhiActual>, departamento: String, ahoraMs: Long): Int? {
        val conNivel = frescasConNivel(filas, departamento, ahoraMs)
        return if (conNivel.isNotEmpty() && conNivel.all { nivel(it) == "normal" }) conNivel.size else null
    }

    /**
     * Lo que marca la red en `departamento` con lectura fresca (zonaAhora.js marcaSenamhiDepto y titular.py
     * _marca_senamhi): la estacion de color mas alto y, a igual color, por nombre, con cuantas mas y en que colores
     * ("SENAMHI marca en naranja su estación Puerto Inca, del río Pachitea (y 1 estación más en amarillo)"). null si
     * ninguna marca amarillo, naranja o rojo.
     */
    fun marcaDepto(filas: List<HidroSenamhiActual>, departamento: String, ahoraMs: Long): String? {
        val marcan = frescasConNivel(filas, departamento, ahoraMs).filter { nivel(it) != "normal" }
            .sortedWith(compareByDescending<HidroSenamhiActual> { NIVELES.indexOf(nivel(it)) }.thenBy { Cauces.sinTildes(nombreEstacion(it.estacion)) })
        val peor = marcan.firstOrNull() ?: return null
        val otras = marcan.drop(1)
        val colores = NIVELES.filter { c -> otras.any { nivel(it) == c } }.joinToString(" o ")
        val cola = if (otras.isEmpty()) "" else " (y ${otras.size} ${if (otras.size == 1) "estación" else "estaciones"} más en $colores)"
        return textoMarca(peor, nivel(peor)!!) + cola
    }

    /**
     * "Los ríos de Lima se revisan con la red hidrométrica de SENAMHI (12 estaciones): están en nivel normal." (la frase
     * de los rios cuando la red hace las veces de ANA: zonaAhora.js fraseSenamhi).
     */
    fun fraseNormal(departamento: String, estaciones: Int): String =
        "Los ríos de $departamento se revisan con la red hidrométrica de SENAMHI (${estaciones(estaciones)}): están en nivel normal."

    /** "1 estación", "12 estaciones". */
    fun estaciones(n: Int): String = "$n ${if (n == 1) "estación" else "estaciones"}"

    // ---- la red en tu rio (hidroSenamhi.js senamhiDelRio) ----

    /** La estacion de SENAMHI de tu rio que lo da en normal: la mas cercana, con su hora ("09:00"; de otro dia, "17 dic 09:00"). */
    data class EnRio(val rio: String, val estacion: String, val hora: String, val km: Double)

    /** Lo que dice la red en tu rio: todas en normal (`normal`, la mas cercana) o lo que marca la mas alta (`marca`). */
    data class DelRio(val normal: EnRio?, val marca: String?, val estaciones: Int)

    /** Rios que ANA escribe distinto que el trazo (zonaRio.js ALIAS_RIO). */
    private val ALIAS_RIO = mapOf("biavo" to "biabo")

    /**
     * Clave comparable de un rio (hidroSenamhi.js claveDe: lenguaje.js nombreRioAna y zonaRio.js claveRio): sin "Río"
     * delante, sin puntos al final, sin tildes, mayusculas ni puntuacion, con sus alias. "Río Mashcón" y "MASHCON" son
     * la misma.
     */
    fun claveRio(nombre: String?): String {
        val base = (nombre ?: "").replace(Regex("^R[ií]o\\s+", RegexOption.IGNORE_CASE), "").trim().replace(Regex("\\s*\\.+$"), "")
        val k = Departamentos.sinTildes(base).lowercase().trim()
        return ALIAS_RIO[k] ?: k
    }

    /**
     * Las estaciones de SENAMHI del mismo rio (claveRio) a `radioKm` o menos de `origen`, con lectura fresca y color
     * (hidroSenamhi.js senamhiDelRio). Hacen las veces de ANA en tu rio cuando ANA no tiene una medicion fresca de el:
     * todas en normal -> `normal`, la mas cercana con su hora; alguna en amarillo, naranja o rojo -> `marca`, lo que
     * marca la mas alta (y, a igual color, la mas cercana), sin subir ni bajar el nivel. null si no hay ninguna.
     */
    fun delRio(filas: List<HidroSenamhiActual>, rio: String, origen: Coord, ahoraMs: Long, radioKm: Double = 50.0): DelRio? {
        val clave = claveRio(rio)
        if (clave.isEmpty()) return null
        val cerca = filas.filter { claveRio(it.rio) == clave && it.lat != null && it.lon != null && nivel(it) != null && fresca(it, ahoraMs) }
            .map { it to Geo.distanciaKm(origen.lat, origen.lon, it.lat!!, it.lon!!) }
            .filter { it.second <= radioKm }
        if (cerca.isEmpty()) return null
        val marcan = cerca.filter { nivel(it.first) != "normal" }
            .sortedWith(compareByDescending<Pair<HidroSenamhiActual, Double>> { NIVELES.indexOf(nivel(it.first)) }.thenBy { it.second })
        marcan.firstOrNull()?.let { (m, _) ->
            val otras = marcan.size - 1
            val cola = if (otras > 0) " (y $otras ${if (otras == 1) "estación" else "estaciones"} más del río)" else ""
            return DelRio(null, textoMarca(m, nivel(m)!!) + cola, cerca.size)
        }
        val (x, km) = cerca.minBy { it.second }
        val hora = Tiempo.parsearMs(x.fecha_hora)?.let { ms ->
            Tiempo.diaHora(ms, ahoraMs).removePrefix("hoy ")
        }.orEmpty()
        return DelRio(EnRio(rio, nombreEstacion(x.estacion), hora, km), null, cerca.size)
    }

    /**
     * "El río Mashcón se revisa con la red hidrométrica de SENAMHI (estación Jesús Túnel, 09:00): está en nivel normal."
     * (zonaAhora.js fraseSenamhi con la estacion de tu rio).
     */
    fun fraseRio(e: EnRio): String =
        "${Semaforo.elRio(e.rio).replaceFirstChar { it.uppercase() }} se revisa con la red hidrométrica de SENAMHI (estación ${e.estacion}, ${e.hora}): está en nivel normal."
}
