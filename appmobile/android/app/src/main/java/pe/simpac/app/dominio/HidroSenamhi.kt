package pe.simpac.app.dominio

import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.RioVigiladoMapa
import java.util.concurrent.ConcurrentHashMap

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
    // compiladas una vez: nombreEstacion y claveRio corren por cada estacion de la red y por cada rio del mapa
    private val TIPO_AL_FINAL = Regex("\\s+[MH]$", RegexOption.IGNORE_CASE)
    private val PREFIJO_RIO = Regex("^R[ií]o\\s+", RegexOption.IGNORE_CASE)
    private val PUNTOS_AL_FINAL = Regex("\\s*\\.+$")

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
        val base = (nombre ?: "").trim().replace(TIPO_AL_FINAL, "").lowercase()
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
    fun marcaDepto(filas: List<HidroSenamhiActual>, departamento: String, ahoraMs: Long): String? =
        marcaDe(frescasConNivel(filas, departamento, ahoraMs), ahoraMs)?.texto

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
        val n = nombre ?: ""
        clavesRio[n]?.let { return it }
        val base = n.replace(PREFIJO_RIO, "").trim().replace(PUNTOS_AL_FINAL, "")
        val k = Departamentos.sinTildes(base).lowercase().trim()
        val clave = ALIAS_RIO[k] ?: k
        if (clavesRio.size > 2000) clavesRio.clear()
        clavesRio[n] = clave
        return clave
    }

    // Lo que ya respondio claveRio: se pide por cada estacion de la red y por cada rio del mapa con unos pocos cientos de
    // nombres; si pasan de 2000, se vacia.
    private val clavesRio = ConcurrentHashMap<String, String>()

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

    // ---- la red en las zonas del mapa (zonaAhora.js senamhiDeZona; map/layers/zonasRio.js senamhiPorRio y senamhiCerca) ----

    /** Las estaciones del rio en nivel normal: la de lectura mas nueva, su hora ("07:00"; de otro dia, "19 dic 07:00") y cuantas son. */
    data class EnNormal(val estacion: String, val hora: String, val estaciones: Int = 1)

    /** Lo que marca SENAMHI: el texto, el color, si es una estacion del rio (`delRio`) o de su departamento, y el departamento de la estacion. */
    data class Marca(val texto: String, val nivel: String, val delRio: Boolean, val depto: String?)

    /**
     * Lo que dice la red de un rio para el tono de sus zonas (zonaAhora.js senamhiDeZona): `normal` si vale la calma (todas
     * las del rio, frescas y con color, en normal, y ninguna del departamento marcando); `enNormal`, las del rio en normal con
     * una del departamento que marca; `marca`, lo que marca; `lejos`, las del rio estan en normal pero a mas de 40 km de ese
     * pedazo de la zona (senamhiCerca). Solo `normal` pinta una zona de azul; lo demas se dice y la deja en gris.
     */
    data class DeZona(val normal: EnNormal?, val enNormal: EnNormal?, val marca: Marca?, val lejos: EnNormal? = null)

    /** "14:05" si es de hoy en el Peru; "19 dic 14:05" si es de otro dia ("19 dic 2025 14:05" de otro año): tiempo.js horaPeru. */
    fun horaPeru(ms: Long, ahoraMs: Long): String = Tiempo.horaPeru(ms, ahoraMs)

    /** Lo que marca la estacion de color mas alto de `filas` con lectura fresca (zonaAhora.js marcaSenamhi); null si ninguna marca. */
    private fun marcaDe(filas: List<HidroSenamhiActual>, ahoraMs: Long): Marca? {
        val marcan = filas.filter { nivel(it).let { n -> n != null && n != "normal" } && fresca(it, ahoraMs) }
            .sortedWith(compareByDescending<HidroSenamhiActual> { NIVELES.indexOf(nivel(it)) }.thenBy { Cauces.sinTildes(nombreEstacion(it.estacion)) })
        val peor = marcan.firstOrNull() ?: return null
        val otras = marcan.drop(1)
        val colores = NIVELES.filter { c -> otras.any { nivel(it) == c } }.joinToString(" o ")
        val cola = if (otras.isEmpty()) "" else " (y ${otras.size} ${if (otras.size == 1) "estación" else "estaciones"} más en $colores)"
        val n = nivel(peor) ?: return null
        return Marca(textoMarca(peor, n) + cola, n, delRio = false, depto = peor.departamento?.trim()?.takeIf { it.isNotEmpty() })
    }

    /**
     * Lo que dice la red de un rio para el tono de sus zonas (zonaAhora.js senamhiDeZona, la regla de la calma de la tarjeta
     * y del titular): `delRio`, las estaciones del rio; `deptos`, las de su departamento (o departamentos). null si ninguna
     * del rio tiene lectura fresca y color.
     */
    fun deZona(delRio: List<HidroSenamhiActual>, deptos: List<HidroSenamhiActual>, ahoraMs: Long): DeZona? {
        val frescas = delRio.filter { nivel(it) != null && fresca(it, ahoraMs) }
        if (frescas.isEmpty()) return null
        marcaDe(frescas, ahoraMs)?.let { return DeZona(null, null, it.copy(delRio = true)) }
        var nueva = frescas.first()
        for (f in frescas) if ((Tiempo.parsearMs(f.fecha_hora) ?: 0L) > (Tiempo.parsearMs(nueva.fecha_hora) ?: 0L)) nueva = f
        val hora = Tiempo.parsearMs(nueva.fecha_hora)?.let { horaPeru(it, ahoraMs) }.orEmpty()
        val normal = EnNormal(nombreEstacion(nueva.estacion), hora, frescas.size)
        marcaDe(deptos, ahoraMs)?.let { return DeZona(null, normal, it) }
        return DeZona(normal, null, null)
    }

    /** Las filas de la red del mismo rio (claveRio), de cualquier lugar (hidroSenamhi.js estacionesDelRio sin punto). */
    fun estacionesDelRio(filas: List<HidroSenamhiActual>, rio: String?): List<HidroSenamhiActual> {
        val clave = claveRio(rio)
        if (clave.isEmpty()) return emptyList()
        return filas.filter { claveRio(it.rio) == clave }
    }

    /** Un rio del pais con trazo para la red: sus codigos de SENAMHI (rio_cauce_mapa.estaciones_senamhi; null: no se leyeron) y la caja del trazo. */
    data class TrazoSenamhi(val rioAna: String, val rio: String?, val departamento: String?, val codigos: List<String>?, val caja: Caja?)

    /**
     * Las estaciones de la red que miden el trazo (map/luzRio.js estacionesSenamhiDelTrazo): las de sus codigos; si ninguna
     * esta en la red, las del mismo rio dentro de la caja del trazo con 0,1 grados de margen.
     */
    fun delTrazo(t: TrazoSenamhi, filas: List<HidroSenamhiActual>): List<HidroSenamhiActual> {
        val codigos = t.codigos.orEmpty().map { it.trim().uppercase() }.toSet()
        val cand = filas.filter { f -> f.codigo?.trim()?.uppercase()?.let { it in codigos } == true }
        val caja = t.caja
        if (cand.isEmpty() && caja != null && !t.rio.isNullOrBlank()) {
            return estacionesDelRio(filas, t.rio).filter { f ->
                val lat = f.lat
                val lon = f.lon
                lat != null && lon != null && lon >= caja.oeste - MARGEN_CAJA && lon <= caja.este + MARGEN_CAJA &&
                    lat >= caja.sur - MARGEN_CAJA && lat <= caja.norte + MARGEN_CAJA
            }
        }
        return cand
    }
    private const val MARGEN_CAJA = 0.1

    /** Las filas de la red de un rio del pais: las de su trazo y las de su departamento. */
    data class RioSenamhi(val delRio: List<HidroSenamhiActual>, val deptos: List<HidroSenamhiActual>)

    /**
     * Lo que dice la red de los rios del pais y de los vigilados con la hora de la carga (zonasRio.js senamhiPorRio). Los del
     * pais se deciden pedazo por pedazo de sus zonas (cerca); los vigilados (el Mashcon, un rio corto), con todas las de su rio.
     */
    class PorRio(private val pais: Map<String, RioSenamhi>, val vigilados: Map<String, DeZona>, private val ahoraMs: Long) {
        private val memo = HashMap<String, DeZona?>()

        /** El rio tiene estaciones de la red en su trazo: sus zonas en gris se miran pedazo por pedazo. */
        fun tiene(rioAna: String): Boolean = rioAna in pais

        /**
         * Lo que dice la red del rio `rioAna` en `punto` (un pedazo de su zona: zonasRio.js senamhiCerca): deZona con las
         * estaciones del trazo a SENAMHI_CERCA_KM o menos del punto y las de su departamento. Sin estaciones frescas cerca
         * pero con las del rio en normal mas lejos, `lejos`. Una vez por rio y estaciones cercanas.
         */
        fun cerca(rioAna: String, punto: Coord): DeZona? {
            val r = pais[rioAna] ?: return null
            val cerca = r.delRio.filter { f ->
                val lat = f.lat
                val lon = f.lon
                lat != null && lon != null && Geo.distanciaKm(punto.lat, punto.lon, lat, lon) <= Cauces.SENAMHI_CERCA_KM
            }
            val clave = rioAna + "|" + cerca.joinToString(",") { it.codigo.orEmpty() }
            synchronized(memo) { if (memo.containsKey(clave)) return memo[clave] }
            val aqui = deZona(cerca, r.deptos, ahoraMs)
            val todo = if (aqui == null) deZona(r.delRio, r.deptos, ahoraMs) else null
            val dice = aqui ?: todo?.normal?.let { DeZona(null, null, null, lejos = it) } ?: todo
            synchronized(memo) { memo[clave] = dice }
            return dice
        }

        companion object {
            val VACIO = PorRio(emptyMap(), emptyMap(), 0L)
        }
    }

    /**
     * La red de los rios del pais con trazo y de los vigilados (zonasRio.js senamhiPorRio): solo los del pais con alguna
     * estacion de la red en el trazo. Sin la red (null o vacia), nada.
     */
    fun porRio(trazos: List<TrazoSenamhi>, vigilados: List<RioVigiladoMapa>, hidro: List<HidroSenamhiActual>?, ahoraMs: Long): PorRio {
        if (hidro.isNullOrEmpty()) return PorRio(emptyMap(), emptyMap(), ahoraMs)
        // El departamento de cada estacion se normaliza una vez, y cada lista de departamentos una vez: antes se hacia por
        // cada estacion y por cada rio (Departamentos.enLista) y el mapa tardaba minutos en un telefono lento. Mismo
        // resultado: dos nombres son el mismo departamento si y solo si tienen la misma Departamentos.claveDepto.
        val deptoDe = hidro.map { Departamentos.claveDepto(it.departamento) }
        val porLista = HashMap<String, List<HidroSenamhiActual>>()
        fun deDeptos(texto: String?): List<HidroSenamhiActual> {
            if (texto.isNullOrBlank()) return emptyList()
            return porLista.getOrPut(texto) {
                val buscadas = texto.split(',', ';').mapNotNull { Departamentos.claveDepto(it.trim()) }.toSet()
                hidro.filterIndexed { i, _ -> deptoDe[i]?.let { it in buscadas } == true }
            }
        }
        val pais = HashMap<String, RioSenamhi>()
        for (t in trazos) {
            val delRio = delTrazo(t, hidro)
            if (delRio.isNotEmpty()) pais[t.rioAna] = RioSenamhi(delRio, deDeptos(t.departamento))
        }
        val vig = HashMap<String, DeZona>()
        for (r in vigilados) {
            deZona(estacionesDelRio(hidro, r.rio_ana ?: r.nombre), deDeptos(r.departamento), ahoraMs)?.let { vig[r.id] = it }
        }
        return PorRio(pais, vig, ahoraMs)
    }
}
