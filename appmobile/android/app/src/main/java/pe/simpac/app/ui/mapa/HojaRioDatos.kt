package pe.simpac.app.ui.mapa

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Tiempo

/** Desde donde se mide la distancia en la hoja de un rio. */
enum class OrigenHoja(val frase: String) {
    TOQUE("de donde tocaste"),
    UBICACION("de ti"),
}

/** Una estacion de ANA en la hoja de un rio, con su distancia al origen (null sin origen). */
data class EstacionEnHoja(val lectura: CaudalActual, val km: Double?, val origen: OrigenHoja?) {
    /** "a 2.3 km de donde tocaste" o "a 450 m de ti"; null sin distancia. */
    val distancia: String? get() = if (km != null && origen != null) "a ${Geo.distanciaTexto(km)} ${origen.frase}" else null
}

/**
 * Las estaciones de ANA que dice la hoja de un rio (rios1):
 * - `mostrada`: la mas cercana a donde se toco el trazo (o a ti, si estas a 150 km o menos) con nivel de alerta
 *   publicado (Cauces.lecturaParaOrigen); sin origen, la que da el color al trazo.
 * - `peorEnAlerta`: la que da el color al trazo (Cauces.peorLectura, la de peor estado), solo si esta en alerta o
 *   emergencia de crecida y no es la mostrada.
 * - `alDia`: la mostrada tiene una medicion de las ultimas 30 h; si no, la hoja no la presenta como calma.
 */
data class EstacionesHojaRio(val mostrada: EstacionEnHoja?, val peorEnAlerta: EstacionEnHoja?, val alDia: Boolean)

/** Logica pura de la hoja de un rio del pais. */
object HojaRioDatos {
    /**
     * Antes la hoja mostraba siempre la peor estacion y, en empate, la primera por orden alfabetico: al tocar el
     * Huallaga en Huanuco salia Lagunas (Loreto, a mas de 500 km, en m.s.n.m). Ahora muestra la del lugar tocado y,
     * aparte, la peor si esta en alerta (sin el tope de 150 km de Inicio: aqui explica el color del trazo que se ve).
     */
    fun estaciones(r: RioDibujo, toque: Coord?, ubicacion: Coord?, ahoraMs: Long = System.currentTimeMillis()): EstacionesHojaRio {
        val peor = r.estado.peor
        val cercana = toque?.let { o -> Cauces.lecturaParaOrigen(r.lecturas, o.lat, o.lon)?.let { Triple(it, o, OrigenHoja.TOQUE) } }
            ?: ubicacion?.let { o -> Cauces.lecturaParaOrigen(r.lecturas, o.lat, o.lon)?.takeIf { it.km <= Cauces.CERCA_KM }?.let { Triple(it, o, OrigenHoja.UBICACION) } }
        val mostrada = cercana?.let { (l, _, origen) -> EstacionEnHoja(l.lectura, l.km, origen) }
            ?: peor?.let { EstacionEnHoja(it, null, null) }
        val enAlerta = peor
            ?.takeIf { p -> p != mostrada?.lectura && Cauces.estadoCauce(Cauces.textoRio(p)).estado.let { it == EstadoCauce.ALERTA || it == EstadoCauce.EMERGENCIA } }
            ?.let { p ->
                val o = cercana?.second
                val pLat = p.lat
                val pLon = p.lon
                if (o != null && pLat != null && pLon != null) EstacionEnHoja(p, Geo.distanciaKm(o.lat, o.lon, pLat, pLon), cercana.third)
                else EstacionEnHoja(p, null, null)
            }
        return EstacionesHojaRio(mostrada, enAlerta, mostrada?.let { Cauces.medicionAlDia(it.lectura, ahoraMs) } ?: false)
    }

    /**
     * Por que la medicion de una estacion no vale para hoy (la hoja lo dice antes que la medicion); null si esta al dia.
     * Sin culpar a nadie, como la mencion de la web (lib/zonaRio.js estadoZona): "ANA no tiene una medición reciente de
     * la estación Taruca: la última es del 1 dic, 18:00." En un corte largo de ANA (`corteLargo`), la estacion con la
     * fecha de su propia ultima lectura: "Estación Taruca (ANA): sin datos desde el 1 dic 18:00." (la del pais la dice
     * la nota de la capa, una vez).
     */
    fun medicionVieja(c: CaudalActual, ahoraMs: Long = System.currentTimeMillis(), corteLargo: Boolean = false): String? {
        if (Cauces.medicionAlDia(c, ahoraMs)) return null
        val ms = Cauces.lecturaMs(c)
        return when {
            corteLargo && c.valor == null -> Cauces.sinDatosEstacion(c.estacion, null, ahoraMs)
            c.valor == null -> "ANA no tiene una medición reciente de la estación ${c.estacion}."
            ms == null -> "ANA no dice cuándo midió la estación ${c.estacion}: su medición no se toma como de hoy."
            corteLargo -> Cauces.sinDatosEstacion(c.estacion, ms, ahoraMs)
            else -> "ANA no tiene una medición reciente de la estación ${c.estacion}: la última es del ${Tiempo.horaCorta(ms)}."
        }
    }

    /**
     * "En Pucallpa (a 126 km de donde tocaste) el río Ucayali está en alerta (ANA). El color del trazo es el de esa
     * estación." La segunda frase no va si el color lo pone un aviso hidrologico de SENAMHI. Si esa medicion tiene
     * mas de 30 h no se dice "está": "estaba en alerta en su última medición de ANA (1 dic, 18:00)".
     */
    fun textoPeor(p: EstacionEnHoja, r: RioDibujo, ahoraMs: Long = System.currentTimeMillis()): String {
        val nombre = r.nombre.trim().replace(Regex("^r[ií]o\\s+", RegexOption.IGNORE_CASE), "")
        val rio = if (nombre.isNotEmpty()) "el río $nombre" else "el río"
        val estado = if (Cauces.estadoCauce(Cauces.textoRio(p.lectura)).estado == EstadoCauce.EMERGENCIA) "emergencia" else "alerta"
        val donde = p.distancia?.let { " ($it)" } ?: ""
        val trazo = if (r.estado.cauce.porAviso) "" else " El color del trazo es el de esa estación."
        val ms = Cauces.lecturaMs(p.lectura)
        val como = when {
            Cauces.medicionAlDia(p.lectura, ahoraMs) -> "está en $estado (ANA)"
            ms != null -> "estaba en $estado en su última medición de ANA (${Tiempo.horaCorta(ms)})"
            else -> "estaba en $estado en su última medición de ANA, sin fecha"
        }
        return "En ${p.lectura.estacion}$donde $rio $como.$trazo"
    }
}
