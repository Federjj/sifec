package pe.simpac.app.ui.mapa

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.FuenteTelefonos
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.TextoRio
import pe.simpac.app.dominio.Tiempo

/** Desde donde se mide la distancia en la hoja de un rio. */
enum class OrigenHoja(val frase: String) {
    TOQUE("de donde tocaste"),
    UBICACION("de ti"),
}

/** Una estacion de ANA en la hoja de un rio, con su distancia al origen (null sin origen). */
data class EstacionEnHoja(val lectura: CaudalActual, val km: Double?, val origen: OrigenHoja?) {
    /** "a 2,3 km de donde tocaste" o "a 450 m de ti"; null sin distancia. */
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

/**
 * Lo que dice la hoja de un rio del pais a una hora (HojaRioDatos.vista); HojasMapa.HojaRio lo pinta tal cual.
 * - `datos`: las estaciones del toque con `alDia` decidido a esa hora (conHora).
 * - `t`: la medicion de la estacion mostrada (null sin estacion que mostrar).
 * - `sinMedicion`: la mostrada no tiene una medicion de las ultimas 30 h y su estado queda en "sin dato" (nunca calma).
 * - `vieja`: por que su medicion no vale para hoy (medicionVieja), o null.
 * - `titulo`; `pastilla` y `estadoPastilla`, su color.
 * - `meta`: la linea debajo de la pastilla: el departamento y, sin ninguna lectura de ANA con un aviso que pinta el trazo,
 *   antes lo que falta de ANA (la meta de map/layers/rios.js popupCauce: "Sin medición reciente de ANA (estación Cacao)").
 * - `sinLectura`: sin ninguna lectura de ANA, que sus estaciones no tienen una medicion reciente o, si el trazo no tiene
 *   ninguna, que ANA no tiene estacion en el rio (Cauces.textosSinLectura, como la web); null con lectura.
 */
data class VistaHojaRio(
    val datos: EstacionesHojaRio,
    val t: TextoRio?,
    val sinMedicion: Boolean,
    val vieja: String?,
    val titulo: String,
    val pastilla: String,
    val estadoPastilla: EstadoCauce,
    val meta: String?,
    val sinLectura: String?,
)

/** Logica pura de la hoja de un rio del pais. */
object HojaRioDatos {
    /** "Río " al inicio del nombre de un rio (textoPeor dice "el río Ucayali"). */
    private val PREFIJO_RIO = Regex("^r[ií]o\\s+", RegexOption.IGNORE_CASE)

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
        return conHora(EstacionesHojaRio(mostrada, enAlerta, false), ahoraMs)
    }

    /**
     * Las mismas estaciones con `alDia` decidido a la hora `ahoraMs`: la hoja abierta elige sus estaciones una vez por
     * toque (remember) y llama a esto cada vez que se pinta, para que una medicion que vencio con la hoja abierta deje de
     * presentarse como al dia.
     */
    fun conHora(e: EstacionesHojaRio, ahoraMs: Long): EstacionesHojaRio {
        val alDia = e.mostrada?.let { Cauces.medicionAlDia(it.lectura, ahoraMs) } ?: false
        return if (alDia == e.alDia) e else e.copy(alDia = alDia)
    }

    /**
     * Lo que dice la hoja de `r` a la hora `ahoraMs` con las estaciones `elegidas` en el toque (estaciones; HojaRio las
     * recuerda por toque y llama a esto cada vez que se pinta: el titulo, la pastilla y el parrafo de una medicion que
     * vencio con la hoja abierta dejan de presentarla como al dia). `corteLargo`: un corte largo de ANA (medicionVieja).
     * Sin ninguna lectura de ANA (el 22-12, con los caudales de ANA cortados, todos los rios del pais), la hoja dice que sus
     * estaciones no tienen una medicion reciente y no "Sin estación de ANA" si el trazo las tiene (rio_cauce_mapa
     * .estaciones; rios.js popupCauce con lib/cauces.js textosSinLectura).
     */
    fun vista(r: RioDibujo, elegidas: EstacionesHojaRio, ahoraMs: Long, corteLargo: Boolean = false): VistaHojaRio {
        val cauce = r.estado.cauce
        // el aviso que pinta el trazo: de crecida o uno que no dice si es crecida o descenso (este, como mucho "atento")
        val aviso = if (cauce.porAviso) cauce.aviso else null
        val estacionAviso = aviso?.let { Cauces.estacionDelAviso(it, r.lecturas) }
        val datos = conHora(elegidas, ahoraMs)
        val c = datos.mostrada?.lectura
        val t = c?.let { Cauces.textoRio(it) }
        if (c == null || t == null) {
            // "el color es el del aviso" solo si el trazo lo lleva: uno naranja o rojo sin sentido pinta en atento, y el
            // parrafo de antes (Cauces.trazoDelAviso) ya lo dice
            val sin = Cauces.textosSinLectura(r.estaciones, porAviso = aviso != null && Cauces.conColorDelAviso(cauce))
            val parrafo = sin.trazo.replaceFirstChar { it.uppercase() }
            return if (aviso != null) {
                VistaHojaRio(
                    datos, null, false, null, Cauces.resumenSinLectura(r.nombre, cauce, estacionAviso),
                    Cauces.etiquetaAviso(cauce, estacionAviso), cauce.estado,
                    listOfNotNull(sin.meta, r.departamento).joinToString(" · "), parrafo,
                )
            } else {
                VistaHojaRio(datos, null, false, null, r.nombre, sin.meta, EstadoCauce.SD, r.departamento, parrafo)
            }
        }
        // el estado de la estacion que se muestra: una medicion vieja y tranquila es "sin dato", no calma
        val cauceMostrada = Cauces.estadoCauce(t, null, datos.alDia)
        val sinMedicion = !datos.alDia && cauceMostrada.estado == EstadoCauce.SD
        val vieja = if (!datos.alDia) medicionVieja(c, ahoraMs, corteLargo) else null
        val titulo = if (sinMedicion && aviso == null) "${r.nombre} - sin medición reciente de ANA"
        else Cauces.resumenEstacion(r.nombre, c, t, cauce, Tiempo.hoyPeru(ahoraMs))
        val (pastilla, estado) = when {
            aviso != null -> Cauces.etiquetaAviso(cauce, estacionAviso) to cauce.estado
            sinMedicion -> "Sin medición reciente" to cauceMostrada.estado
            else -> t.etiqueta to cauceMostrada.estado
        }
        return VistaHojaRio(datos, t, sinMedicion, vieja, titulo, pastilla, estado, r.departamento, null)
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
     * mas de 30 h no se dice "está": "estaba en alerta en su última medición de ANA (1 dic, 18:00)". La que confirmaron
     * telefonos con la app lo dice: "(ANA, desde teléfonos con la app SIFEC)".
     */
    fun textoPeor(p: EstacionEnHoja, r: RioDibujo, ahoraMs: Long = System.currentTimeMillis()): String {
        val nombre = r.nombre.trim().replace(PREFIJO_RIO, "")
        val rio = if (nombre.isNotEmpty()) "el río $nombre" else "el río"
        val estado = if (Cauces.estadoCauce(Cauces.textoRio(p.lectura)).estado == EstadoCauce.EMERGENCIA) "emergencia" else "alerta"
        val donde = p.distancia?.let { " ($it)" } ?: ""
        val trazo = if (r.estado.cauce.porAviso) "" else " El color del trazo es el de esa estación."
        val ms = Cauces.lecturaMs(p.lectura)
        val como = when {
            Cauces.medicionAlDia(p.lectura, ahoraMs) -> "está en $estado (${FuenteTelefonos.fuente(p.lectura)})"
            ms != null -> "estaba en $estado en su última medición de ANA (${Tiempo.horaCorta(ms)}${FuenteTelefonos.yDesde(FuenteTelefonos.es(p.lectura))})"
            else -> "estaba en $estado en su última medición de ANA, sin fecha"
        }
        return "En ${p.lectura.estacion}$donde $rio $como.$trazo"
    }
}
