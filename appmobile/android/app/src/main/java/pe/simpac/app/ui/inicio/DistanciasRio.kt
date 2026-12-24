package pe.simpac.app.ui.inicio

import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.TrazoRio
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min

/**
 * Donde queda la persona respecto del rio mas cercano (un rio vigilado o uno del pais con trazo de ANA) y de sus zonas
 * (frontend/src/lib/zonaAhora.js metrosAlCauce, candidatosZona, distancias, zonaCubre, chipsDistancia y chipSinZonas,
 * con los textos de lenguaje.js FRASES_RIO_PAIS). Modulo puro.
 */
object DistanciasRio {
    /** Un rio a mas de 30 km ya no es "tu" rio (zonaAhora.js LEJOS_M). */
    const val LEJOS_M = 30_000.0
    /** La zona "cubre" el lugar si no queda mas de 2 km mas lejos que el propio rio (si no, es de otro tramo). */
    const val MARGEN_TRAMO_M = 2_000.0
    private const val PLANO_HASTA_M = 50_000.0
    /**
     * La caja de un trazo es una cota de su distancia (haversine al punto de la caja mas cercano); metrosAlCauce mide en
     * un plano local que puede dar hasta un 0,6 % menos: la cota se rebaja un 2 % para no saltar un trazo que si gana.
     */
    private const val HOLGURA_CAJA = 0.98

    // compiladas una vez: corren por cada rio y cada armado de Inicio
    private val PREFIJO = Regex("^(R[ií]o|Quebrada|Lago|Laguna)\\b")
    private val FEMENINO = Regex("^(quebrada|laguna)\\b")
    private val RIO_DELANTE = Regex("^R[ií]o ")

    /**
     * Metros de (lat, lon) al tramo mas cercano de las lineas (o de los bordes de los poligonos): proyeccion plana
     * local, que alcanza para unos pocos km; a mas de 50 km se mide a los vertices con haversine. null sin lineas.
     */
    fun metrosAlCauce(lat: Double, lon: Double, g: Geometria?): Double? {
        val lineas: List<List<Coord>> = when (g) {
            is Geometria.Lineas -> g.partes
            is Geometria.Poligonos -> g.poligonos.flatten()
            is Geometria.Punto -> listOf(listOf(g.punto))
            null -> return null
        }.filter { it.isNotEmpty() }
        if (lineas.isEmpty()) return null
        val kx = 111_320 * cos(Math.toRadians(lat))
        val ky = 110_574.0
        var minimo = Double.POSITIVE_INFINITY
        for (linea in lineas) {
            for (i in linea.indices) {
                val x2 = (linea[i].lon - lon) * kx
                val y2 = (linea[i].lat - lat) * ky
                if (i == 0) {
                    minimo = min(minimo, hypot(x2, y2))
                    continue
                }
                val x1 = (linea[i - 1].lon - lon) * kx
                val y1 = (linea[i - 1].lat - lat) * ky
                val dx = x2 - x1
                val dy = y2 - y1
                val t = if (dx != 0.0 || dy != 0.0) (-(x1 * dx + y1 * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0) else 0.0
                minimo = min(minimo, hypot(x1 + t * dx, y1 + t * dy))
            }
        }
        if (minimo > PLANO_HASTA_M) {
            minimo = Double.POSITIVE_INFINITY
            for (linea in lineas) for (p in linea) minimo = min(minimo, Geo.distanciaKm(lat, lon, p.lat, p.lon) * 1000)
        }
        return minimo.takeIf { it.isFinite() }
    }

    /** 0 si el punto esta dentro de los poligonos; si no, metros a su borde mas cercano. null sin poligonos. */
    fun metrosAZona(lat: Double, lon: Double, g: Geometria.Poligonos): Double? {
        val p = limpio(g) ?: return null
        if (GeoJson.contiene(p, lat, lon)) return 0.0
        return metrosAlCauce(lat, lon, p)
    }

    /**
     * Sin los poligonos que no tienen anillo exterior (GeoJson.contiene toma el primer anillo de cada uno y fallaria
     * con uno vacio); null si no queda ninguno.
     */
    private fun limpio(g: Geometria.Poligonos): Geometria.Poligonos? =
        Geometria.Poligonos(g.poligonos.filter { it.isNotEmpty() && it.first().size >= 3 }).takeIf { it.poligonos.isNotEmpty() }

    /** Metros de (lat, lon) a la caja (0 dentro): ningun punto del trazo queda mas cerca. */
    private fun metrosACaja(lat: Double, lon: Double, c: Caja): Double =
        Geo.distanciaKm(lat, lon, lat.coerceIn(c.sur, c.norte), lon.coerceIn(c.oeste, c.este)) * 1000

    /**
     * Los rios cerca de (lat, lon) (zonaAhora.js candidatosZona): el mas cercano de todos, entre los vigilados (ya medidos
     * hasta su cauce) y los trazos del pais (a igual distancia, el vigilado), y los trazos a LEJOS_M o menos, del mas
     * cercano al mas lejano, con sus metros. Los trazos se recorren por la distancia a su caja y solo se mide el que
     * todavia puede entrar o ganar: de los 124 del pais se miden unos pocos. `nombre`: como se lo nombra ("Río Rímac");
     * `soloTrazo`: el trazo no tiene estaciones de ANA ni de SENAMHI, lecturas ni avisos (no sabe nada del agua); `medir`:
     * los metros hasta un trazo (metrosAlCauce; las pruebas cuentan cuantos se miden).
     */
    fun cerca(
        lat: Double,
        lon: Double,
        vigilados: List<RioCerca>,
        trazos: Collection<TrazoRio>,
        nombre: (String) -> String = { it },
        soloTrazo: (String) -> Boolean = { false },
        medir: (TrazoRio) -> Double? = { metrosAlCauce(lat, lon, it.lineas) },
    ): RiosCerca {
        var mejor: RioCerca? = vigilados.minByOrNull { it.metros }
        val dentro = mutableListOf<RioCerca>()
        val porCaja = trazos.map { it to metrosACaja(lat, lon, it.caja) * HOLGURA_CAJA }.sortedBy { it.second }
        for ((t, piso) in porCaja) {
            val ganador = mejor
            if (piso > LEJOS_M && ganador != null && piso > ganador.metros) break
            val m = medir(t) ?: continue
            if (m > LEJOS_M && ganador != null && m >= ganador.metros) continue
            val r = RioCerca(t.rioAna, nombre(t.rioAna), m, trazado = true, soloTrazo = soloTrazo(t.rioAna))
            if (ganador == null || m < ganador.metros) mejor = r
            if (m <= LEJOS_M) dentro += r
        }
        return RiosCerca(mejor, dentro.sortedBy { it.metros })
    }

    /** El lado minimo de la caja de "tu y el rio", en grados: unos 300 m a cada lado (zonaAhora.js cajaTuYRio minLado). */
    const val LADO_MINIMO = 0.0027

    /**
     * El vertice del cauce mas cercano a (lat, lon), con haversine (zonaAhora.js puntoCercanoDelCauce: para encuadrar "tu y
     * el rio"); de unos poligonos, el de sus bordes. null sin cauce.
     */
    fun puntoCercanoDelCauce(lat: Double, lon: Double, g: Geometria?): Coord? {
        val puntos: Sequence<Coord> = when (g) {
            is Geometria.Lineas -> g.partes.asSequence().flatten()
            is Geometria.Poligonos -> g.poligonos.asSequence().flatten().flatten()
            is Geometria.Punto -> sequenceOf(g.punto)
            null -> return null
        }
        return puntos.minByOrNull { Geo.distanciaKm(lat, lon, it.lat, it.lon) }
    }

    /**
     * La caja que encuadra a la persona en (lat, lon) y el punto mas cercano del cauce (zonaAhora.js cajaTuYRio, la de "Ver
     * el río en el mapa" de un rio del pais): un margen del 25 % y nunca menos de LADO_MINIMO de lado, asi sobre el rio
     * igual se ve algo de el; no los 1700 km del Maranon. null sin cauce.
     */
    fun cajaTuYRio(lat: Double, lon: Double, g: Geometria?): Caja? {
        val cerca = puntoCercanoDelCauce(lat, lon, g) ?: return null
        val s = minOf(lat, cerca.lat)
        val n = maxOf(lat, cerca.lat)
        val o = minOf(lon, cerca.lon)
        val e = maxOf(lon, cerca.lon)
        val mLat = maxOf((n - s) * 0.25, (LADO_MINIMO - (n - s)) / 2, 0.0)
        val mLon = maxOf((e - o) * 0.25, (LADO_MINIMO - (e - o)) / 2, 0.0)
        return Caja(o - mLon, s - mLat, e + mLon, n + mLat)
    }

    /** "río Mashcón" / "quebrada Ingenio" para ir dentro de una frase (zonaAhora.js nombreRio); sin nombre, "el río". */
    fun enFrase(nombre: String?): String =
        (nombre ?: "el río").trim().replace(PREFIJO) { it.value.lowercase() }

    /**
     * "el río Mashcón" / "la quebrada Ingenio" (zonaAhora.js elRio): el nombre tal como viene, con su articulo; no le
     * agrega "río" si no lo trae ("Mantaro" -> "el Mantaro").
     */
    fun elRio(nombre: String?): String {
        val n = enFrase(nombre)
        return if (n.startsWith("el ")) n else "${if (FEMENINO.containsMatchIn(n)) "la" else "el"} $n"
    }

    /** "del río Mashcón" / "de la quebrada Ingenio" / "del Mantaro" (zonaAhora.js delRio). */
    fun delRio(nombre: String?): String {
        val e = elRio(nombre)
        return when {
            e.startsWith("el ") -> "del " + e.removePrefix("el ")
            e.startsWith("la ") -> "de la " + e.removePrefix("la ")
            else -> e
        }
    }

    /** Lo que sigue a la distancia en el chip de la zona (zonaAhora.js chipsDistancia; lenguaje.js FRASES_RIO_PAIS.aZona). */
    const val A_ZONA = "de la zona que podría inundarse"
    const val A_ZONA_ESTIMADA = "de la zona que podría inundarse (estimación SIFEC con el relieve)"
    /** El chip de adentro (FRASES_RIO_PAIS.dentroZona en un rio del pais con zonas estimadas). */
    const val DENTRO_ZONA = "Dentro de la zona que podría inundarse"
    const val DENTRO_ZONA_ESTIMADA = "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)"
    /** Junto a la distancia a un rio del pais (FRASES_RIO_PAIS.trazo). */
    const val TRAZO = "trazo de ANA"
    /** El rio mas cercano queda a mas de LEJOS_M: el vigilado, o uno del pais (FRASES_RIO_PAIS.lejosTrazo). */
    const val LEJOS_VIGILADO = "El río vigilado más cercano está a"
    const val LEJOS_TRAZO = "El río con trazo más cercano está a"
    /** El rio cercano sin mapa de zonas (zonaAhora.js chipSinZonas; FRASES_RIO_PAIS.sinZonas en un rio del pais). */
    const val SIN_ZONAS = "Este río aún no tiene mapa de la zona que podría inundarse"
    const val SIN_ZONAS_TRAZO = "Este río no tiene mapa de zonas; la franja junto al cauce es solo referencial"
    /** Su mapa de zonas es de otro tramo (a mas de MARGEN_TRAMO_M mas que el rio: FRASES_RIO_PAIS.otroTramo). */
    const val OTRO_TRAMO = "El mapa de la zona que podría inundarse es de otro tramo de este río"
    const val OTRO_TRAMO_TRAZO = "El mapa de zonas de este río es de otro tramo; aquí la franja junto al cauce es solo referencial"
    /** Un trazo sin estacion: "El río Ichu no tiene estación de medición de ANA ni de SENAMHI" (hidroSenamhi.js NO_TIENE_ESTACION). */
    const val NO_TIENE_ESTACION = "no tiene estación de medición de ANA ni de SENAMHI"

    /** Una distancia en metros como la escribe la web ("850 m", "1,1 km", "29 km"): la regla de toda la app, Geo.textoMetros. */
    fun textoMetros(m: Double): String = Geo.textoMetros(m)

    /**
     * Los chips de distancia del rio mas cercano (zonaAhora.js chipsDistancia, chipSinZonas y el de un trazo sin estacion):
     * a cuanto queda el rio y, si su mapa de zonas cubre el lugar, si estas dentro de la zona que podria inundarse o a
     * cuanto queda. `zonas` null = no se leyeron (o no se pudieron leer: no se dice nada de la zona); vacia = el rio no tiene
     * mapa de zonas (chip punteado); de otro tramo, tambien punteado. Fuera de la zona el chip solo dice a cuanto queda
     * ("A 940 m de la zona que podría inundarse"), sin color: nunca afirma que ahi no llega el agua. `nivelZona`: el nivel
     * de la zona del rio, que pinta el chip de adentro solo si es un peligro (aviso o mas); sin peligro va sin nivel y con
     * `dentro` (la pantalla le da un relleno neutro): nunca en verde. `trazado`: un rio del pais con trazo de ANA (zonaAhora.js
     * rio.trazado), que dice "(trazo de ANA)" junto a la distancia y "(estimación SIFEC con el relieve)" en su zona.
     * `sinEstacion`: ese trazo no tiene estacion de ANA ni de SENAMHI (el Ichu en Huancavelica): la distancia va sin "(trazo
     * de ANA)", no se dice nada del mapa de zonas que falta y un chip punteado dice que no tiene estacion.
     */
    fun chips(
        nombre: String?, lat: Double, lon: Double, cauce: Geometria?, zonas: List<Geometria.Poligonos>?, nivelZona: Nivel,
        trazado: Boolean = false, sinEstacion: Boolean = false,
    ): List<ChipDistancia> {
        val metrosRio = metrosAlCauce(lat, lon, cauce) ?: return emptyList()
        if (metrosRio > LEJOS_M) {
            val corto = (nombre ?: "").replace(RIO_DELANTE, "").ifEmpty { "sin nombre" }
            return listOf(ChipDistancia("${if (trazado) LEJOS_TRAZO else LEJOS_VIGILADO} ${texto(metrosRio)} ($corto)"))
        }
        val chips = mutableListOf<ChipDistancia>()
        chips += ChipDistancia("A ${texto(metrosRio)} ${delRio(nombre)}" + if (trazado && !sinEstacion) " ($TRAZO)" else "")
        if (zonas != null) chips.addAll(chipsZona(lat, lon, metrosRio, zonas, nivelZona, trazado, sinEstacion))
        if (sinEstacion) chips += ChipDistancia("${elRio(nombre).replaceFirstChar { it.uppercase() }} $NO_TIENE_ESTACION", punteado = true)
        return chips
    }

    /** El chip de la zona del rio a `metrosRio` (o el punteado de por que no hay), con las zonas ya leidas. */
    private fun chipsZona(
        lat: Double, lon: Double, metrosRio: Double, zonas: List<Geometria.Poligonos>, nivelZona: Nivel, trazado: Boolean, sinEstacion: Boolean,
    ): List<ChipDistancia> {
        if (zonas.isEmpty()) return if (sinEstacion) emptyList() else listOf(ChipDistancia(if (trazado) SIN_ZONAS_TRAZO else SIN_ZONAS, punteado = true))
        // zonas que llegaron sin un poligono que se pueda leer: no se dice nada de la zona (ni que no tiene mapa)
        val validas = zonas.mapNotNull { limpio(it) }.ifEmpty { return emptyList() }
        val dentro = validas.any { GeoJson.contiene(it, lat, lon) }
        val metrosZona = if (dentro) 0.0 else validas.mapNotNull { metrosAZona(lat, lon, it) }.minOrNull()
        val cubre = dentro || (metrosZona != null && metrosZona <= metrosRio + MARGEN_TRAMO_M)
        return when {
            dentro -> listOf(ChipDistancia(if (trazado) DENTRO_ZONA_ESTIMADA else DENTRO_ZONA, nivelZona.takeIf { it.orden <= Nivel.AVISO.orden }, dentro = true))
            // cubre: fuera de la zona sus metros siempre se conocen
            cubre -> listOf(ChipDistancia("A ${texto(metrosZona ?: 0.0)} ${if (trazado) A_ZONA_ESTIMADA else A_ZONA}"))
            sinEstacion -> emptyList()
            else -> listOf(ChipDistancia(if (trazado) OTRO_TRAMO_TRAZO else OTRO_TRAMO, punteado = true))
        }
    }

    private fun texto(metros: Double): String = textoMetros(metros)
}
