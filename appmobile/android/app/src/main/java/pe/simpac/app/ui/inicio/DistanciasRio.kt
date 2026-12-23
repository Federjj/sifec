package pe.simpac.app.ui.inicio

import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.Nivel
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min

/**
 * Donde queda la persona respecto del rio vigilado y de sus zonas (frontend/src/lib/zonaAhora.js metrosAlCauce,
 * distancias, zonaCubre, chipsDistancia y chipSinZonas, con los textos del rio vigilado). Modulo puro.
 */
object DistanciasRio {
    /** Un rio a mas de 30 km ya no es "tu" rio (zonaAhora.js LEJOS_M). */
    const val LEJOS_M = 30_000.0
    /** La zona "cubre" el lugar si no queda mas de 2 km mas lejos que el propio rio (si no, es de otro tramo). */
    const val MARGEN_TRAMO_M = 2_000.0
    private const val PLANO_HASTA_M = 50_000.0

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

    /** "río Mashcón" / "quebrada Ingenio" para ir dentro de una frase. */
    fun enFrase(nombre: String): String =
        nombre.trim().replace(Regex("^(R[ií]o|Quebrada|Lago|Laguna)\\b")) { it.value.lowercase() }

    /** "del río Mashcón" / "de la quebrada Ingenio". */
    fun delRio(nombre: String): String {
        val n = enFrase(nombre)
        return if (n.startsWith("quebrada") || n.startsWith("laguna")) "de la $n" else if (n.startsWith("río") || n.startsWith("rio") || n.startsWith("lago")) "del $n" else "del río $n"
    }

    /** Lo que sigue a la distancia en el chip de la zona (zonaAhora.js chipsDistancia; lenguaje.js FRASES_RIO_PAIS.aZona). */
    const val A_ZONA = "de la zona que podría inundarse"
    const val A_ZONA_ESTIMADA = "de la zona que podría inundarse (estimación SIFEC con el relieve)"
    /** El chip de adentro (FRASES_RIO_PAIS.dentroZona en un rio del pais con zonas estimadas). */
    const val DENTRO_ZONA = "Dentro de la zona que podría inundarse"
    const val DENTRO_ZONA_ESTIMADA = "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)"

    /** Una distancia en metros como la escribe la web ("850 m", "1,1 km", "29 km"): la regla de toda la app, Geo.textoMetros. */
    fun textoMetros(m: Double): String = Geo.textoMetros(m)

    /**
     * Los chips de distancia del rio vigilado: a cuanto queda el rio y, si su mapa de zonas cubre el lugar, si
     * estas dentro de la zona que podria inundarse o a cuanto queda. `zonas` null = no se pudieron leer (no se dice
     * nada de la zona); vacia = el rio aun no tiene mapa de zonas. Fuera de la zona el chip solo dice a cuanto queda
     * ("A 940 m de la zona que podría inundarse"), sin color: nunca afirma que ahi no llega el agua (zonaAhora.js
     * chipsDistancia). `nivelZona`: el nivel de la zona del rio, que pinta el chip de adentro solo si es un peligro
     * (aviso o mas); sin peligro va sin nivel y con `dentro` (la pantalla le da un relleno neutro): nunca en verde.
     * `estimada`: la zona es una estimacion de SIFEC con el relieve de un rio del pais (zonaAhora.js rio.trazado),
     * que el chip de la zona dice entre parentesis.
     */
    fun chips(
        nombre: String, lat: Double, lon: Double, cauce: Geometria?, zonas: List<Geometria.Poligonos>?, nivelZona: Nivel,
        estimada: Boolean = false,
    ): List<ChipDistancia> {
        val metrosRio = metrosAlCauce(lat, lon, cauce) ?: return emptyList()
        val corto = nombre.trim().replace(Regex("^R[ií]o\\s+"), "")
        val chips = mutableListOf<ChipDistancia>()
        if (metrosRio > LEJOS_M) {
            chips += ChipDistancia("El río vigilado más cercano está a ${texto(metrosRio)} ($corto)")
            return chips
        }
        chips += ChipDistancia("A ${texto(metrosRio)} ${delRio(nombre)}")
        if (zonas == null) return chips
        if (zonas.isEmpty()) {
            chips += ChipDistancia("Este río aún no tiene mapa de la zona que podría inundarse")
            return chips
        }
        // zonas que llegaron sin un poligono que se pueda leer: no se dice nada de la zona (ni que no tiene mapa)
        val validas = zonas.mapNotNull { limpio(it) }.ifEmpty { return chips }
        val dentro = validas.any { GeoJson.contiene(it, lat, lon) }
        val metrosZona = if (dentro) 0.0 else validas.mapNotNull { metrosAZona(lat, lon, it) }.minOrNull()
        val cubre = dentro || (metrosZona != null && metrosZona <= metrosRio + MARGEN_TRAMO_M)
        chips += when {
            !cubre -> ChipDistancia("El mapa de la zona que podría inundarse es de otro tramo de este río")
            dentro -> ChipDistancia(
                if (estimada) DENTRO_ZONA_ESTIMADA else DENTRO_ZONA,
                nivelZona.takeIf { it.orden <= Nivel.AVISO.orden },
                dentro = true,
            )
            // cubre: fuera de la zona sus metros siempre se conocen
            else -> ChipDistancia("A ${texto(metrosZona ?: 0.0)} ${if (estimada) A_ZONA_ESTIMADA else A_ZONA}")
        }
        return chips
    }

    private fun texto(metros: Double): String = textoMetros(metros)
}
