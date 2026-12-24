package pe.simpac.app.dominio

import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.Latido
import pe.simpac.app.data.RioVigiladoMapa
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * La red hidrometrica de SENAMHI (hidro_senamhi_actual), puerto de frontend/src/lib/hidroSenamhi.js y de la parte de
 * zonaAhora.js y backend/ingesta/titular.py que la usa:
 *  - una lectura es fresca si tiene 3 h o menos (FRESCO_H);
 *  - el color de SENAMHI (normal, amarillo, naranja o rojo) nunca es una alerta de SIFEC: no sube el nivel de la zona;
 *  - con ANA sin medir el departamento, todas sus estaciones frescas con color en normal hacen las veces de ANA
 *    (titular.py senamhi_sin_marca); una en amarillo, naranja o rojo no deja decir que los rios estan bien y se
 *    muestra aparte ("SENAMHI marca en naranja su estación Huallape, del río Chinchipe");
 *  - la capa «Estaciones de SENAMHI (ríos)» del mapa dibuja cada estacion con su color y su ficha (map/layers/hidroSenamhi.js):
 *    solo muestra lo que marca SENAMHI, no cambia ningun nivel, zona ni chip.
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

    // ---- la capa «Estaciones de SENAMHI (ríos)» del mapa (map/layers/hidroSenamhi.js; hidroSenamhi.js estadoHidroSenamhi,
    // fichaHidroSenamhi, etiquetaHidroSenamhi y notaHidroSenamhi; map/saludCapas.js fallasHidroSenamhi) ----

    /** El nombre de la capa en la hoja Capas, el de la web (map/layers/hidroSenamhi.js label). */
    const val CAPA = "Estaciones de SENAMHI (ríos)"

    /** El color del semaforo que toca a cada nivel de SENAMHI, solo para pintar el mapa: nunca un nivel de SIFEC. */
    val SEMAFORO: Map<String, Nivel> = mapOf("normal" to Nivel.NORMAL, "amarillo" to Nivel.AVISO, "naranja" to Nivel.ALERTA, "rojo" to Nivel.EMERGENCIA)

    /** La tendencia frente al dia anterior (la leyenda del observatorio: A, LA, E, LD y D), en palabras. */
    private val TENDENCIA = mapOf(
        "ascenso" to "subiendo", "ligero_ascenso" to "subiendo un poco", "estable" to "estable",
        "ligero_descenso" to "bajando un poco", "descenso" to "bajando",
    )

    /** La pagina del observatorio donde SENAMHI publica esta red («Monitoreo hidrológico»; map/enlacesSenamhi.js). */
    const val ENLACE_MONITOREO = "https://observatorio.senamhi.gob.pe/investigadores/agua/monitoreo-hidrologico"
    const val TEXTO_ENLACE = "Ver el monitoreo hidrológico de SENAMHI"

    /** La fuente en la ficha de una estacion (hidroSenamhi.js FUENTE_RED_HIDRO). */
    const val FUENTE_RED_HIDRO = "SENAMHI, red hidrométrica"

    /** La linea de la fuente bajo la leyenda de la capa (map/layers/hidroSenamhi.js fuente). */
    const val FUENTE_CAPA = "SENAMHI, red hidrométrica: el color es el nivel que SENAMHI le da a cada estación frente a sus umbrales. " +
        "No es un aviso hidrológico ni una alerta de SIFEC."

    /** La leyenda de la capa (map/layers/hidroSenamhi.js legend): el color de cada estado y lo que dice. */
    val LEYENDA: List<Pair<Nivel, String>> = listOf(
        Nivel.NORMAL to "Nivel normal según SENAMHI",
        Nivel.AVISO to "SENAMHI la marca en amarillo",
        Nivel.ALERTA to "SENAMHI la marca en naranja",
        Nivel.EMERGENCIA to "SENAMHI la marca en rojo",
        Nivel.SIN_DATO to "Sin datos de las últimas $FRESCO_H horas, o sin nivel de alerta",
    )

    /** La nota de la capa sin ninguna estacion con coordenadas (notaHidroSenamhi). */
    const val SIN_LECTURAS = "SIFEC no tiene lecturas de la red hidrométrica de SENAMHI de las últimas 48 horas."

    /** El comienzo de la nota de la capa si no se pudo leer la red (ErrorConsulta le suma el consejo). */
    const val FALLO_CARGA = "No se pudieron cargar las estaciones de río de SENAMHI."

    /**
     * Lo primero de la nota de la capa si su refresco fallo y se ve la copia guardada en disco (map/estadoCapas.js
     * textoFalloCapa, "atrasada"): las lecturas igual pasan a gris a las 3 h, pero la nota no las cuenta como recien leidas.
     */
    const val ATRASADA = "No se pudieron actualizar las estaciones de río de SENAMHI: lo que ves puede estar atrasado."

    /**
     * Los latidos de la nota de la capa: el de la red ('hidrometria') y los de las tareas que, viejas, dicen que el worker
     * entero no corre (salud.js NUCLEO), para el texto de siempre. La capa no hace su propia consulta: salen de la de todos
     * los latidos de la app (Salud.LATIDOS, la misma de Inicio y Alertas) que hace cada carga del mapa (lecturasDeCarga).
     * La web lee todos los latidos.
     */
    val LATIDOS: List<String> = listOf("hidrometria", "ingesta", "lluvia_nacional", "avisos", "rios", "pronostico")

    // compilada una vez: cuerpoDeAgua corre por cada estacion de la red en cada carga del mapa
    private val YA_DICE_QUE_ES = Regex("^(lago|laguna|trasvase|canal|represa|embalse)\\b", RegexOption.IGNORE_CASE)

    /**
     * El estado de una estacion para el mapa y los textos (hidroSenamhi.js estadoHidroSenamhi):
     *  - `nivel`: el de SENAMHI (normal, amarillo, naranja o rojo) o null si no trae uno conocido;
     *  - `nivelSemaforo`: el color del semaforo de ese nivel aunque la lectura no sea fresca (null sin nivel): solo para el
     *    color, nunca un nivel de SIFEC;
     *  - `fresca`: la lectura tiene 3 h o menos (una hora futura cuenta como fresca, como en titular.py); sin fecha, no;
     *  - `edadH`: las horas desde la lectura (null sin fecha);
     *  - `texto`: lo que marca SENAMHI, literal ("SENAMHI marca en rojo su estación Puerto Inca, del río Pachitea", "nivel
     *    normal" o "sin nivel de alerta"), sin decir de cuando es.
     * `color`: el del disco: el de su nivel con la lectura fresca; si no, o sin nivel, el gris de "sin datos".
     */
    data class Estado(val nivel: String?, val nivelSemaforo: Nivel?, val fresca: Boolean, val edadH: Double?, val texto: String) {
        val color: Nivel get() = if (fresca && nivelSemaforo != null) nivelSemaforo else Nivel.SIN_DATO
    }

    fun estado(f: HidroSenamhiActual, ahoraMs: Long): Estado {
        val edadH = Tiempo.parsearMs(f.fecha_hora)?.let { maxOf(0.0, (ahoraMs - it).toDouble() / HORA_MS) }
        val n = nivel(f)
        val texto = if (n == null) "sin nivel de alerta" else if (n == "normal") "nivel normal" else textoMarca(f, n)
        return Estado(n, n?.let { SEMAFORO[it] }, edadH != null && edadH <= FRESCO_H, edadH, texto)
    }

    /**
     * El estado en pocas palabras (hidroSenamhi.js etiquetaHidroSenamhi): "SENAMHI la marca en amarillo", "nivel normal según
     * SENAMHI", "sin nivel de alerta" o "sin datos recientes". Con mayuscula, la pastilla de su hoja.
     */
    fun textoEstado(e: Estado): String = when {
        !e.fresca -> "sin datos recientes"
        e.nivel == null -> "sin nivel de alerta"
        e.nivel == "normal" -> "nivel normal según SENAMHI"
        else -> "SENAMHI la marca en ${e.nivel}"
    }

    /** "Río Pachitea", "Lago Titicaca" o el nombre tal cual si ya dice que es ("Trasvase Río Maure-Sama-Locumba"); null sin rio. */
    fun cuerpoDeAgua(rio: String?): String? {
        val r = (rio ?: "").replace(PREFIJO_RIO, "").trim().replace(PUNTOS_AL_FINAL, "")
        if (r.isEmpty()) return null
        if (YA_DICE_QUE_ES.containsMatchIn(r)) return r
        return if (r == "Titicaca") "Lago Titicaca" else "Río $r"
    }

    /** "48 % más que su normal histórica" (anomalia_pct: el % frente a la normal historica, solo en las de caudal); null si no es un numero. */
    fun textoAnomalia(p: Double?): String? {
        if (p == null || !p.isFinite()) return null
        if (abs(p) < 0.5) return "como su normal histórica"
        return "${Cauces.cifra(abs(p), 0)} % ${if (p > 0) "más" else "menos"} que su normal histórica"
    }

    /** El boton de la ficha: la pagina y su texto. */
    data class Enlace(val url: String, val texto: String)

    /**
     * La ficha de una estacion, la hoja al tocar su disco (hidroSenamhi.js fichaHidroSenamhi, con la forma del popup de la
     * web): `meta` bajo el titulo (sin vacios); `resumen`, el estado en palabras (con una lectura vieja, de cuando es y que ya
     * no dice como esta el rio); `filas`, etiqueta y valor, solo las que tienen valor (la lectura con su unidad y su hora, o
     * "solo nivel de alerta, hoy 10:00", la tendencia, el umbral rojo y la anomalia); `notas`, lo que el color es y no es y la
     * fuente; `enlace`, el observatorio. Las cifras con coma decimal (Cauces.cifra), como la web.
     */
    data class Ficha(
        val titulo: String,
        val meta: List<String>,
        val resumen: String,
        val filas: List<Pair<String, String>>,
        val notas: List<String>,
        val enlace: Enlace,
    )

    fun ficha(f: HidroSenamhiActual, ahoraMs: Long): Ficha {
        val e = estado(f, ahoraMs)
        val ms = Tiempo.parsearMs(f.fecha_hora)
        val nombre = nombreEstacion(f.estacion).ifBlank { f.codigo?.takeIf { it.isNotBlank() }?.let { "Estación $it" } ?: "Estación de SENAMHI" }
        val cuando = ms?.let { ", ${Tiempo.momentoPeru(it, ahoraMs)}" } ?: ""
        val unidad = Cauces.unidadRio(f.unidad)
        fun conUnidad(v: Double) = Cauces.cifra(v, 2) + (if (unidad.isNotEmpty()) " $unidad" else "")
        val marca = e.nivel != null && e.nivel != "normal"
        val resumen = when {
            ms == null -> "SIFEC no sabe de cuándo es la última lectura de esta estación."
            !e.fresca -> "Sin datos recientes: la última lectura que tiene SIFEC es ${Tiempo.deCuando(ms, ahoraMs)} y, con más de " +
                "$FRESCO_H horas, ya no dice cómo está el río ahora." +
                (if (marca) " Entonces SENAMHI la marcaba en ${e.nivel}." else if (e.nivel == "normal") " Entonces su nivel era normal." else "")
            marca -> "${e.texto}."
            e.nivel == "normal" -> "Nivel normal según SENAMHI."
            else -> "SENAMHI no da un nivel de alerta para esta estación."
        }
        val valor = f.valor
        val filas = listOfNotNull(
            "Lectura" to (if (valor != null) conUnidad(valor) else "solo nivel de alerta") + cuando,
            TENDENCIA[f.tendencia]?.let { "Tendencia" to "$it (frente al día anterior)" },
            f.umbral_rojo?.let { "Umbral rojo" to conUnidad(it) },
            textoAnomalia(f.anomalia_pct)?.let { "Anomalía" to it },
        )
        val notas = listOfNotNull(
            // con la lectura vieja el disco va en gris: la nota no habla de "el color"
            when {
                !marca -> null
                e.fresca -> "Es el color que SENAMHI le da a la estación en su red hidrométrica: no es un aviso hidrológico ni una alerta de SIFEC."
                else -> "Ese nivel de SENAMHI no es un aviso hidrológico ni una alerta de SIFEC."
            },
            "Fuente: $FUENTE_RED_HIDRO.",
        )
        val meta = listOfNotNull("Estación de SENAMHI", cuerpoDeAgua(f.rio), f.departamento?.trim()?.takeIf { it.isNotEmpty() })
        return Ficha(nombre, meta, resumen, filas, notas, Enlace(ENLACE_MONITOREO, TEXTO_ENLACE))
    }

    /**
     * La etiqueta del disco (hidroSenamhi.js etiquetaHidroSenamhi, su aria-label en la web; en la app TalkBack no la
     * anuncia: el mapa no tiene un nodo por marcador): "Puerto Inca, río Pachitea: SENAMHI la marca en amarillo" (o "nivel
     * normal según SENAMHI", "sin nivel de alerta", "sin datos recientes").
     */
    fun etiqueta(f: HidroSenamhiActual, ahoraMs: Long): String = etiqueta(f, estado(f, ahoraMs))

    private fun etiqueta(f: HidroSenamhiActual, e: Estado): String {
        val nombre = nombreEstacion(f.estacion).ifBlank { "Estación ${f.codigo ?: ""}".trim() }
        val cuerpo = cuerpoDeAgua(f.rio)?.replaceFirstChar { it.lowercase() }
        return nombre + (if (cuerpo != null) ", $cuerpo" else "") + ": " + textoEstado(e)
    }

    private fun conCoordenadas(f: HidroSenamhiActual): Boolean = f.lat?.isFinite() == true && f.lon?.isFinite() == true

    /** La mas alta primero y, a igual nivel, por nombre (como titular.py y marcaDe). */
    private fun porNivel(xs: List<Pair<HidroSenamhiActual, Estado>>): List<Pair<HidroSenamhiActual, Estado>> =
        xs.sortedWith(compareByDescending<Pair<HidroSenamhiActual, Estado>> { NIVELES.indexOf(it.second.nivel) }.thenBy { Cauces.sinTildes(nombreEstacion(it.first.estacion)) })

    /** "amarillo o naranja": los niveles de `xs`, de menor a mayor. */
    private fun colores(xs: List<Pair<HidroSenamhiActual, Estado>>): String =
        NIVELES.filter { c -> xs.any { it.second.nivel == c } }.joinToString(" o ")

    /**
     * La nota de la capa (hidroSenamhi.js notaHidroSenamhi): cuantas estaciones hay en el mapa, cuantas con datos de las
     * ultimas 3 horas, que marca SENAMHI en las frescas (la mas alta primero) y cuales estaban marcadas en una lectura vieja
     * (van en gris). Nunca "todo normal" sin lecturas frescas con nivel.
     */
    fun nota(filas: List<HidroSenamhiActual>, ahoraMs: Long): String {
        val con = filas.filter { conCoordenadas(it) }
        if (con.isEmpty()) return SIN_LECTURAS
        val todas = con.map { it to estado(it, ahoraMs) }
        val frescas = todas.filter { it.second.fresca }
        val conNivel = frescas.filter { it.second.nivel != null }
        val marcan = porNivel(conNivel.filter { it.second.nivel != "normal" })
        val viejas = porNivel(todas.filter { !it.second.fresca && it.second.nivel != null && it.second.nivel != "normal" })
        val partes = mutableListOf("${estaciones(con.size)} en el mapa; ${frescas.size} con datos de las últimas $FRESCO_H horas.")
        partes += when {
            marcan.isNotEmpty() -> {
                val otras = marcan.drop(1)
                marcan[0].second.texto + (if (otras.isNotEmpty()) " (y ${estaciones(otras.size)} más en ${colores(otras)})" else "") + "."
            }
            conNivel.isNotEmpty() && conNivel.size == frescas.size -> "Las que tienen datos recientes están en nivel normal según SENAMHI."
            conNivel.isNotEmpty() -> "${conNivel.size} de ellas están en nivel normal según SENAMHI; las demás no traen nivel de alerta."
            frescas.isNotEmpty() -> "Las que tienen datos recientes no traen nivel de alerta."
            else -> "Ninguna tiene datos recientes: van en gris."
        }
        if (viejas.isNotEmpty()) {
            val nombres = Cauces.lista(viejas.map { nombreEstacion(it.first.estacion) }, 3)
            val una = viejas.size == 1
            partes += "$nombres ${if (una) "estaba" else "estaban"} en ${colores(viejas)} en su última lectura, de hace más de $FRESCO_H horas: " +
                "${if (una) "va" else "van"} en gris."
        }
        partes += "Los colores son los de SENAMHI: no son avisos ni alertas."
        return partes.joinToString(" ")
    }

    /**
     * El tamano del disco de una estacion segun el zoom del mapa (map/acomodo.js ESCALA_MK con escalaDeZoom): la mitad en
     * vista pais (zoom 6 o menos), tres cuartos en region (8 o menos) y entero de cerca. Enteros, los 140 discos tapaban en
     * vista pais rios, avisos y otros discos.
     */
    fun escalaDisco(zoom: Double): Float = when {
        zoom <= 6.0 -> 0.5f
        zoom <= 8.0 -> 0.75f
        else -> 1f
    }

    /** Una estacion lista para dibujar con la hora de la carga: su fila, su punto, su estado y su etiqueta. */
    data class EnMapa(val fila: HidroSenamhiActual, val lat: Double, val lon: Double, val estado: Estado, val etiqueta: String)

    /**
     * El orden de dibujo de una estacion (map/layers/hidroSenamhi.js zIndexOffset): las grises (lectura vieja o sin nivel)
     * abajo; encima normal, amarillo, naranja y rojo. Mas alto, mas arriba.
     */
    fun ordenDibujo(e: Estado): Int = if (e.color == Nivel.SIN_DATO) 0 else 1 + NIVELES.indexOf(e.nivel)

    /**
     * Las estaciones con coordenadas listas para la capa, en su orden de dibujo (ordenDibujo; a igual orden, como llegaron),
     * con su estado y su etiqueta de `ahoraMs`. La carga del mapa lo arma fuera del hilo principal.
     */
    fun paraDibujar(filas: List<HidroSenamhiActual>, ahoraMs: Long): List<EnMapa> =
        filas.mapNotNull { f ->
            val lat = f.lat?.takeIf { it.isFinite() } ?: return@mapNotNull null
            val lon = f.lon?.takeIf { it.isFinite() } ?: return@mapNotNull null
            val e = estado(f, ahoraMs)
            EnMapa(f, lat, lon, e, etiqueta(f, e))
        }.sortedBy { ordenDibujo(it.estado) }

    /**
     * Lo que SIFEC no pudo leer de la red (map/saludCapas.js fallasHidroSenamhi, latido 'hidrometria' de
     * backend/ingesta/hidrometria.py); [] si anda bien o sin su latido (sin latido no se afirma nada):
     *  - 'sifec': el worker entero no corre (el texto de siempre, Salud.fallasAna);
     *  - 'hidro_viejo': la tarea no corre hace mas de 3 vueltas: las lecturas pueden estar atrasadas;
     *  - 'hidro_tablas': faltan las tablas (falla 'migracion');
     *  - 'hidro_lista': no se pudo leer la lista de estaciones (falla 'estaciones');
     *  - 'hidro_valores': sin los valores de la hora (falla 'reporte'): las lecturas nuevas traen solo el nivel de alerta;
     *  - 'hidro_nivel': un nivel de alerta que SIFEC no conoce (falla 'nivel'): esas estaciones quedan sin nivel.
     * Con el latido viejo no se repiten sus fallas de entonces.
     */
    fun fallas(salud: Map<String, SaludServicio>?, ahoraMs: Long): List<FallaFuente> {
        val s = salud?.get("hidrometria") ?: return emptyList()
        if (s.viejo) {
            Salud.fallasAna(salud, null, null, false, ahoraMs).firstOrNull { it.codigo == "sifec" }
                ?.let { return listOf(FallaFuente("hidrometria", "sifec", it.texto)) }
            val texto = s.tsMs?.let { "SIFEC no actualiza la red hidrométrica de SENAMHI ${Tiempo.desdeCuando(it, ahoraMs)}: las lecturas pueden estar atrasadas." }
                ?: "SIFEC no está actualizando la red hidrométrica de SENAMHI: las lecturas pueden estar atrasadas."
            return listOf(FallaFuente("hidrometria", "hidro_viejo", texto))
        }
        // "desde las 14:05" si se sabe desde cuando falla; si no, "en su última revisión (hoy 19:48)", con el dia
        val cuando = when {
            s.desdeMs != null -> Tiempo.desdeCuando(s.desdeMs, ahoraMs)
            s.tsMs != null -> "en su última revisión (${Tiempo.momentoPeru(s.tsMs, ahoraMs)})"
            else -> "en su última revisión"
        }
        val out = mutableListOf<FallaFuente>()
        if ("migracion" in s.fallas) out += FallaFuente("hidrometria", "hidro_tablas", "SIFEC todavía no guarda la red hidrométrica de SENAMHI.")
        if ("estaciones" in s.fallas) {
            out += FallaFuente("hidrometria", "hidro_lista", "SIFEC no pudo leer la red hidrométrica de SENAMHI $cuando: las lecturas pueden estar atrasadas.")
        }
        if ("reporte" in s.fallas) {
            out += FallaFuente(
                "hidrometria", "hidro_valores",
                "SIFEC no pudo leer los valores de la red hidrométrica de SENAMHI $cuando: las lecturas nuevas traen solo el nivel de alerta.",
            )
        }
        if ("nivel" in s.fallas) {
            out += FallaFuente("hidrometria", "hidro_nivel", "SIFEC no reconoce el nivel de alerta de algunas estaciones de SENAMHI $cuando: quedan sin nivel.")
        }
        return out
    }

    /**
     * fallas con los latidos de la capa (LATIDOS, de la consulta de latidos de la carga del mapa: LecturasMapa.latidosHidro),
     * medidos a la hora en que se leyeron (`leidosEnMs`; null: ahora), como Semaforo.zona. Sin latidos (la consulta fallo),
     * [].
     */
    fun fallasDeLatidos(latidos: List<Latido>?, leidosEnMs: Long?, ahoraMs: Long): List<FallaFuente> =
        if (latidos == null) emptyList() else fallas(Salud.deLatidos(latidos, leidosEnMs ?: ahoraMs), ahoraMs)
}
