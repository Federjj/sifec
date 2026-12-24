package pe.simpac.app.dominio

import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LluviaCuenca
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.ui.inicio.DistanciasRio

/** Estado del cauce y del disco de una estacion de rio (lib/lenguaje.js textoRio). "atento" es criterio de SIFEC. */
enum class EstadoCauce(val clave: String, val orden: Int, val etiqueta: String) {
    SD("sd", 0, "Sin nivel de alerta"),
    NORMAL("normal", 1, "Tranquilo"),
    ATENTO("atento", 2, "Atento"),
    ALERTA("alerta", 3, "En alerta"),
    EMERGENCIA("emergencia", 4, "En emergencia"),
}

/** Nivel de una zona que un rio podria afectar (lib/zonaRio.js estadoZona). */
enum class NivelZona(val clave: String, val orden: Int, val titulo: String) {
    SIN_SENALES("sin_senales", 0, "Sin señales ahora"),
    ATENTOS("atentos", 1, "Atentos"),
    ALERTA("alerta", 2, "El río pasó su nivel de alerta"),
    EMERGENCIA("emergencia", 3, "El río pasó su nivel de emergencia"),
}

/** Todo lo que el mapa dice de una estacion de rio: estado (color), etiqueta, frase, si vigila nivel bajo y los umbrales. */
data class TextoRio(
    val titulo: String,
    val estado: EstadoCauce,
    val etiqueta: String,
    val frase: String,
    val bajo: Boolean,
    val accion: String?,
    val ua: Double?,
    val ue: Double?,
    val esCaudal: Boolean,
)

/**
 * Una senal de la zona de un rio con su nivel y su explicacion. `color`: el del aviso de SENAMHI que la da ("naranja"), en
 * las senales de un aviso (la frase corta de la nota de la capa Zonas lo nombra); null en las demas. `indeterminado`: la
 * senal "hidro" de un aviso que no dice si es crecida o descenso (zonaRio.js estadoZona: la frase corta lo dice).
 * `telefonos`: la senal "ana" de una lectura que confirmaron telefonos con la app (FuenteTelefonos).
 */
data class SenalZona(
    val clave: String,
    val nivel: NivelZona,
    val titulo: String,
    val texto: String,
    val url: String? = null,
    val color: String? = null,
    val indeterminado: Boolean = false,
    val telefonos: Boolean = false,
)

/**
 * Otro aviso hidrologico vigente del rio que no es el que manda y no se calla (Cauces.estadoZona), ya dicho como mencion
 * (`texto`, tambien en EstadoZona.menciones) con su enlace: uno sin sentido de color mas alto que el que manda (la web:
 * zonaRio.js mencion "hidro_indeterminado") o, si el que manda no dice si es crecida, uno de crecida (el que dice que el
 * rio crece).
 */
data class OtroHidro(val texto: String, val url: String?, val aviso: AvisoHidro)

/**
 * Lo que dicen la hoja y la pastilla de un rio del pais sin una lectura de ANA (Cauces.textosSinLectura; lib/cauces.js):
 * `meta`, la etiqueta ("Sin medición reciente de ANA (estación Cacao)"), y `trazo`, la frase que sigue a lo que resalta
 * SIFEC ("su estación de ANA (Cacao) no tiene una medición reciente: ...", en minuscula: va dentro de otra frase).
 */
data class TextosSinLectura(val meta: String, val trazo: String)

/**
 * Resultado de estadoZona: nivel de la zona, senales ordenadas (la mas alta primero), menciones y el aviso
 * hidrologico que manda (`avisoHidro`, el de Cauces.hidroVigente: de crecida o uno que no dice si es crecida o descenso,
 * como la web: zonaRio.js `avisoHidro`). `hidro` es ese mismo aviso con su nivel de zona: es el que colorea el cauce
 * (estadoCauce; uno indeterminado, como mucho en "atento"). `otroHidro`: otro aviso vigente dicho como mencion (OtroHidro).
 * `medicionAlDia`: la estacion de ANA tiene una medicion de las ultimas 30 h; sin ella "sin senales" no es
 * calma (Nivel.deZona). `lecturaMs`: cuando se midio la lectura de ANA (null sin lectura o sin fecha).
 * `sinAna`: la mencion de lo que falta de ANA (la "sin_ana" de zonaRio.js estadoZona), tambien en `menciones`;
 * `sinAnaDesdeMs`: la fecha de la ultima lectura de su estacion que esa mencion dice (null si no dice una).
 * `urlMencion`: el enlace de la primera mencion que tiene uno (un aviso de SENAMHI).
 * `proximoHidro`: el aviso hidrologico que todavia no rige (Cauces.proximoHidro), el mismo de su mencion; no sube nada.
 * Los avisos de lluvias sobre la cuenca y la lluvia medida, con su color y sus fechas, para la linea "Cuenca:" del medidor
 * (zonaRio.js notaCuenca arma con los datos de las senales y menciones, no con sus textos): `lluviaHoy`, el naranja o rojo
 * en curso (la senal "aviso_lluvia"); `lluviaLuego`, el naranja o rojo que todavia no empieza (su mencion "Desde ...");
 * `lluviaAmarilla`, el amarillo en curso sin uno mas fuerte (su mencion "Hay un aviso amarillo..."); `lluviaMedida`, las
 * estaciones de la cuenca que pasan su referencia (la senal "lluvia_medida").
 */
data class EstadoZona(
    val nivel: NivelZona,
    val t: TextoRio?,
    val senales: List<SenalZona>,
    val menciones: List<String>,
    val avisoHidro: AvisoHidro?,
    val hidro: HidroVigente? = null,
    val medicionAlDia: Boolean = false,
    val lecturaMs: Long? = null,
    val sinAna: String? = null,
    val sinAnaDesdeMs: Long? = null,
    val urlMencion: String? = null,
    val proximoHidro: ProximoHidro? = null,
    val otroHidro: OtroHidro? = null,
    val lluviaHoy: AvisoLluviaSenal? = null,
    val lluviaLuego: AvisoLluviaSenal? = null,
    val lluviaAmarilla: AvisoLluviaSenal? = null,
    val lluviaMedida: List<LluviaCuenca> = emptyList(),
)

/**
 * El aviso hidrologico de SENAMHI que cuenta para un rio (Cauces.hidroVigente) y con que nivel de zona.
 * `indeterminado`: SENAMHI no dice si es crecida o descenso (titulos "SITUACIÓN ACTUAL DEL NIVEL ..." sin
 * detalle leido): un aviso asi, de cualquier color, deja la zona en "atentos", nunca en alerta ni emergencia, y
 * pinta el cauce, el rotulo y el disco como mucho en "atento" (estadoCauce, como zonaRio.js); pero no desaparece.
 */
data class HidroVigente(val aviso: AvisoHidro, val nivel: NivelZona, val indeterminado: Boolean)

/**
 * El aviso hidrologico de un rio que todavia no rige (Cauces.proximoHidro; zonaRio.js mencion "hidro_proximo"): su
 * `color` ("naranja"), desde cuando rige (`cuando`: "desde las 18:00" hoy, "desde el dom 20 07:00" otro dia, con la hora
 * en que se armo; Inicio se vuelve a armar cuando empieza), `inicioMs`, `indeterminado` (SENAMHI no dice si es crecida o
 * descenso), su numero y su enlace. No sube ningun nivel: se dice con desde cuando.
 */
data class ProximoHidro(
    val color: String,
    val cuando: String,
    val inicioMs: Long,
    val indeterminado: Boolean,
    val numero: String?,
    val url: String?,
)

/** Una lectura de ANA con su distancia al origen (GPS o ciudad elegida), en km. */
data class LecturaCercana(val lectura: CaudalActual, val km: Double)

/**
 * Estado que muestran el cauce, el rotulo y el disco: el de ANA o, si es mas alto, el del aviso hidrologico (zonaRio.js
 * estadoCauce). Con `porAviso`: `color`, el color real del aviso ("rojo"); `indeterminado`, el aviso no dice si es
 * crecida o descenso (pinta como mucho "atento" y el texto lo dice); `aviso`, el aviso que pinta (su numero y su enlace).
 */
data class EstadoCauceRio(
    val estado: EstadoCauce,
    val porAviso: Boolean,
    val color: String?,
    val indeterminado: Boolean = false,
    val aviso: AvisoHidro? = null,
)

/** Estado de un rio del pais con trazo (lib/cauces.js estadoRio). */
data class EstadoRio(val peor: CaudalActual?, val t: TextoRio?, val zona: EstadoZona, val cauce: EstadoCauceRio)

/** Un rio del pais emparejado con sus lecturas de ANA. */
data class RioConLecturas(val fila: RioCauceMapa, val lecturas: List<CaudalActual>)

data class Emparejados(val rios: List<RioConLecturas>, val sinTrazo: List<CaudalActual>)

/**
 * El tono de una zona en el mapa (lib/cauces.js tonoZona): con senales, el color de su nivel; sin senales, azul solo si una
 * medicion de ANA que vale dice que el rio esta tranquilo o, sin ella, la hidrometria de SENAMHI del rio cerca de ese pedazo
 * lo marca en nivel normal; si no, gris (SIN_DATO): no sabemos si el rio esta crecido.
 */
enum class TonoZona(val clave: String) {
    SIN_DATO("sin_dato"),
    SIN_SENALES("sin_senales"),
    ATENTOS("atentos"),
    ALERTA("alerta"),
    EMERGENCIA("emergencia"),
}

/** Las estaciones que nombra el trazo de un rio del pais (rio_cauce_mapa.estaciones y estaciones_senamhi; null: no se pudo leer). */
data class EstacionesTrazo(val ana: List<String>, val senamhi: List<String>?)

/** Por que una zona va en gris (lib/cauces.js motivoGris): sin_umbral, sin_estacion, solo_senamhi o sin_medicion. */
data class MotivoGris(val motivo: String, val etiqueta: String, val texto: String)

/** Las notas de una zona en gris, en orden, y el enlace del primer aviso que mencionan (lib/cauces.js lineasGris). */
data class LineasGris(val motivo: MotivoGris, val lineas: List<String>, val url: String?)

/** La etiqueta y la primera nota de una zona en azul por la hidrometria de SENAMHI (lib/cauces.js lineaSenamhiAzul). */
data class LineaAzul(val etiqueta: String, val texto: String)

/** Un rio con zonas que se ven en la vista, con su tono y si el azul es de SENAMHI (lib/cauces.js notaZonasPais `aLaVista`). */
data class RioALaVista(val nombre: String, val tono: TonoZona, val senamhi: Boolean = false)

/**
 * Lo que hay en la vista para la nota de la capa Zonas (lib/cauces.js notaZonasPais): el zoom, los rios con zonas que se
 * ven, si todavia se buscan o no se pudieron leer las de algun rio a la vista, si los rios a la vista no tienen zonas y si
 * se ven las del Mashcon (`otras`).
 */
data class VistaZonas(
    val zoom: Double,
    val aLaVista: List<RioALaVista> = emptyList(),
    val buscando: Boolean = false,
    val fallo: Boolean = false,
    val sinZonas: Boolean = false,
    val otras: Boolean = false,
)

/** Una parte de una zona (un poligono con sus huecos) y la caja de su borde (lib/cauces.js partesZona). */
data class ParteZona(val anillos: List<List<Coord>>, val caja: Caja)

/**
 * Los pedazos de una zona con lo que dice la hidrometria de SENAMHI en cada uno (zonasRio.js partirPorSenamhi). `partida`:
 * la zona quedo en mas de un pedazo y cada uno lleva su propia area.
 */
data class PiezaZona(val poligonos: List<List<List<Coord>>>, val senamhi: HidroSenamhi.DeZona?, val partida: Boolean)

/**
 * Los textos de la hoja de una zona (map/layers/zonasRio.js popupZonaPais y map/popups.js popupZonaRio): titulo, linea de
 * arriba (`meta`, unida con " · "), resumen, notas del estado, de donde sale la zona (`estimacion`: metodo, relieve, nota,
 * atribucion; en el Mashcon, la aclaracion y la firma; el limite de la estimacion va solo en "Cómo se lee esto") y el
 * enlace del aviso. Las del rio vigilado llevan ademas el
 * nombre del nivel (junto al cuadrito del tono de la zona) con su accion, las senales ("Por qué"), las menciones y el
 * enlace a la fuente.
 */
data class HojaZonaTextos(
    val titulo: String,
    val meta: List<String>,
    val resumen: String? = null,
    val notas: List<String> = emptyList(),
    val estimacion: List<String> = emptyList(),
    val url: String? = null,
    val nivel: String? = null,
    val accion: String? = null,
    val porQue: List<SenalZona> = emptyList(),
    val menciones: List<String> = emptyList(),
    val fuenteUrl: String? = null,
)

/**
 * Logica de los rios del mapa: el mismo criterio que la web (frontend/src/lib/lenguaje.js textoRio,
 * lib/zonaRio.js estadoZona/estadoCauce y lib/cauces.js estadoRio/emparejarCauces). Modulo puro.
 */
object Cauces {
    const val DETALLE_DESDE = 13      // trazo fino (~6 m) de los rios a la vista desde este zoom
    const val ROTULOS_DESDE = 11      // nombres de los rios a la vista desde este zoom
    const val MAX_ROTULOS = 8
    const val ZONAS_DESDE = 12        // zonas estimadas de los rios a la vista desde este zoom
    const val ESTACIONES_DESDE = 10   // estaciones de SENAMHI
    const val ACUDIR_DESDE = 11       // puntos de "A donde acudir"

    /**
     * Una medicion de ANA de mas de 30 h ya no dice como esta el rio hoy (Salud.VENTANA_CON_DATO_H, la de la web y la del
     * servidor, titular.py DIARIA_H): una estacion que reporta una vez al dia (Pucallpa, a las 07:00) vale hasta la
     * lectura del dia siguiente. caudal_actual guarda ayer y hoy.
     */
    const val MEDICION_VIEJA_MS = Salud.VENTANA_CON_DATO_H * 60 * 60_000L
    /** Hasta donde otra estacion del mismo rio en alerta importa a quien esta en el origen (rios1: 150 km). */
    const val CERCA_KM = 150.0

    private val COLOR = mapOf(2 to "amarillo", 3 to "naranja", 4 to "rojo")
    private val DE_AVISO = mapOf(2 to NivelZona.ATENTOS, 3 to NivelZona.ALERTA, 4 to NivelZona.EMERGENCIA)
    private val CAUCE_DE_AVISO = mapOf(2 to EstadoCauce.ATENTO, 3 to EstadoCauce.ALERTA, 4 to EstadoCauce.EMERGENCIA)
    private val TENDENCIA = mapOf("Ascendente" to "subiendo", "Descendente" to "bajando", "Estable" to "estable")
    const val NOTA_ATENTO = "“Cerca” es un criterio de SIFEC (80 % del caudal de alerta, o menos de 50 cm del nivel), no un aviso de ANA."
    const val ACCION_ALERTA = "Aléjate de la orilla y no cruces el río."
    const val ACCION_EMERGENCIA = "Aléjate de la orilla, no cruces el río y sigue las indicaciones de Defensa Civil."

    /** "938,54", "0,13", "8130,38", "12.345,6": la cifra de las mediciones y umbrales de la web (lenguaje.js num = cifra(v, 2)). */
    fun num(v: Double?): String = if (v == null) "" else cifra(v, 2)

    fun sinTildes(s: String?): String = Departamentos.sinTildes(s ?: "").lowercase().trim()

    fun colorAviso(nivel: Int?): String? = COLOR[nivel]

    private fun distancia(metros: Double): String =
        if (metros < 1) "${Math.round(metros * 100)} cm" else "${num(metros)} m"

    /** Una cota como la escribe ANA o SENAMHI: "msnm", "m.s.n.m", "M.S.N.M." (lib/lenguaje.js unidadRio). */
    private val COTA = Regex("^m\\.?\\s*s\\.?\\s*n\\.?\\s*m\\.?$", RegexOption.IGNORE_CASE)

    /**
     * La unidad de una lectura como se escribe en los textos (la web: lib/lenguaje.js unidadRio): "m3/s" pasa a "m³/s"; una
     * cota ("msnm", "m.s.n.m"), a "m s. n. m."; las demas, tal cual (sin espacios de mas); sin unidad, "".
     */
    fun unidadRio(u: String?): String {
        val t = u?.trim() ?: return ""
        return when {
            COTA.matches(t) -> "m s. n. m."
            t.equals("m3/s", ignoreCase = true) -> "m³/s"
            else -> t
        }
    }

    /**
     * La frase con su punto final, sin doblarlo: una cota ya termina en "m s. n. m." (la web: lib/zonaRio.js y
     * lib/lenguaje.js conPunto).
     */
    fun conPunto(t: String): String = if (t.endsWith(".")) t else "$t."

    /** Puerto de lib/lenguaje.js textoRio: estado (color), etiqueta y frase de una estacion de ANA. */
    fun textoRio(c: CaudalActual): TextoRio {
        val unidad = unidadRio(c.unidad)
        val esCaudal = unidad == "m³/s"
        val que = queEs(c.rio)
        val titulo = if (!c.rio.isNullOrBlank()) "$que ${c.rio} (${c.estacion})" else c.estacion
        val medida = c.valor?.let { "${num(it)} $unidad".trim() }
        val tendencia = TENDENCIA[c.tendencia]
        val va = if (tendencia != null) " Está $tendencia." else ""
        val ua = c.umbral_alerta
        val ue = c.umbral_emergencia
        fun base(estado: EstadoCauce, etiqueta: String, frase: String, bajo: Boolean = false, accion: String? = null) =
            TextoRio(titulo, estado, etiqueta, frase, bajo, accion, ua, ue, esCaudal)

        if (c.valor == null) return base(EstadoCauce.SD, "Sin medición", "ANA no tiene una medición reciente de esta estación.")
        if (ua == null) return base(EstadoCauce.SD, EstadoCauce.SD.etiqueta, "ANA no publica un nivel de alerta para esta estación. ${conPunto("Medida: $medida")}$va")

        // umbrales de nivel bajo (vaciante): el peligro es que el rio baje
        if (ue != null && ue < ua) {
            if (c.valor <= ue) return base(EstadoCauce.EMERGENCIA, "Río muy bajo", "Río muy bajo por la temporada seca: está por debajo de su nivel de emergencia por nivel bajo (${num(ue)} $unidad).$va", bajo = true, accion = "Puede dificultar la navegación y el transporte por río.")
            if (c.valor <= ua) return base(EstadoCauce.ALERTA, "Río muy bajo", "Río muy bajo por la temporada seca: está por debajo de su nivel de alerta por nivel bajo (${num(ua)} $unidad).$va", bajo = true, accion = "Puede dificultar la navegación y el transporte por río.")
            val sobra = c.valor - ua
            val atento = sobra <= 0.5 && c.tendencia == "Descendente"
            return base(
                if (atento) EstadoCauce.ATENTO else EstadoCauce.NORMAL,
                if (atento) EstadoCauce.ATENTO.etiqueta else EstadoCauce.NORMAL.etiqueta,
                "${if (atento) "Cerca de su nivel de alerta por nivel bajo" else "Tranquilo"}. Esta estación vigila que el río no baje demasiado: está ${distancia(sobra)} por encima de ese nivel (${num(ua)} $unidad).$va",
                bajo = true,
                accion = if (atento) "Revisa los avisos de SENAMHI por ríos bajos. $NOTA_ATENTO" else null,
            )
        }

        // umbrales de crecida
        if (ue != null && c.valor >= ue) return base(EstadoCauce.EMERGENCIA, EstadoCauce.EMERGENCIA.etiqueta, "Pasó su nivel de emergencia (${num(ue)} $unidad). ${conPunto("Lleva $medida")}$va", accion = ACCION_EMERGENCIA)
        if (c.valor >= ua) return base(EstadoCauce.ALERTA, EstadoCauce.ALERTA.etiqueta, "Pasó su nivel de alerta (${num(ua)} $unidad). ${conPunto("Lleva $medida")}$va", accion = ACCION_ALERTA)
        if (esCaudal) {
            val pct = c.valor / ua * 100
            val pctTxt = if (pct < 1) "menos del 1 %" else "el ${Math.round(pct)} %"
            val atento = pct >= 80
            return base(
                if (atento) EstadoCauce.ATENTO else EstadoCauce.NORMAL,
                if (atento) EstadoCauce.ATENTO.etiqueta else EstadoCauce.NORMAL.etiqueta,
                "${if (atento) "Cerca del nivel de alerta" else "Tranquilo"}. Lleva $medida, $pctTxt del caudal que activa la alerta (${num(ua)} m³/s).$va",
                accion = if (atento) NOTA_ATENTO else null,
            )
        }
        val faltan = ua - c.valor
        val atento = faltan <= 0.5 && c.rio != "Titicaca"
        return base(
            if (atento) EstadoCauce.ATENTO else EstadoCauce.NORMAL,
            if (atento) EstadoCauce.ATENTO.etiqueta else EstadoCauce.NORMAL.etiqueta,
            "${if (atento) "Cerca del nivel de alerta" else "Tranquilo"}. El agua está a $medida; le faltan ${distancia(faltan)} para el nivel de alerta (${num(ua)} $unidad).$va",
            accion = if (atento) NOTA_ATENTO else null,
        )
    }

    /** "hoy 20:00" / "4 nov 20:00": cuando se midio, sin la fuente (lenguaje.js cuandoLectura); null sin fecha. */
    fun cuandoLectura(c: CaudalActual, hoy: java.time.LocalDate = Tiempo.hoyPeru()): String? {
        val fecha = c.fecha ?: return null
        val dia = try {
            val f = java.time.LocalDate.parse(fecha.take(10))
            when (f.toEpochDay() - hoy.toEpochDay()) {
                0L -> "hoy"
                -1L -> "ayer"
                else -> Tiempo.fechaLarga(fecha).substringBeforeLast(' ')
            }
        } catch (_: Exception) { fecha }
        return "$dia ${c.hora ?: ""}".trim()
    }

    /** La misma con su fuente: "hoy 20:00 (ANA)" o "hoy 20:00 (ANA, desde teléfonos con la app SIFEC)" (lenguaje.js lecturaRio). */
    fun lecturaRio(c: CaudalActual, hoy: java.time.LocalDate = Tiempo.hoyPeru()): String? =
        cuandoLectura(c, hoy)?.let { "$it (${FuenteTelefonos.fuente(FuenteTelefonos.es(c))})" }

    /** Cuando midio ANA esa lectura (fecha + hora de Lima), en ms; null si no lo dice. */
    fun lecturaMs(c: CaudalActual): Long? = Tiempo.fechaHoraMs(c.fecha, c.hora)

    /**
     * La lectura dice como esta el rio hoy: tiene valor y se midio hace `ventanaMs` o menos (30 h; 3 h con ANA atrasada,
     * la ventana de Semaforo.zona, como zonaAhora.js estadoLectura). Sin fecha no se puede afirmar (lectura_caudal
     * siempre la trae; si falta, no se toma como al dia).
     */
    fun medicionAlDia(c: CaudalActual, ahoraMs: Long = System.currentTimeMillis(), ventanaMs: Long = MEDICION_VIEJA_MS): Boolean {
        if (c.valor == null) return false
        val ms = lecturaMs(c) ?: return false
        return ahoraMs - ms <= ventanaMs
    }

    /**
     * Una estacion sin medicion reciente, con la fecha de su propia ultima lectura: "Estación Mashcón (ANA): sin datos
     * desde el 18 dic 18:00." (la fecha ya dice cuanto hace); sin fecha, "Estación Mashcón (ANA): sin medición reciente."
     * (la web: lenguaje.js sinDatosEstacion). Sin estacion: "ANA no tiene datos de esta estación desde el 18 dic 18:00." o,
     * sin fecha, "ANA no tiene una medición reciente de esta estación.".
     */
    fun sinDatosEstacion(estacion: String?, ultimaMs: Long?, ahoraMs: Long): String {
        val desde = ultimaMs?.let { Tiempo.desdeLectura(it, ahoraMs) }
        val e = estacion?.takeIf { it.isNotBlank() }
            ?: return desde?.let { "ANA no tiene datos de esta estación $it." } ?: "ANA no tiene una medición reciente de esta estación."
        return "Estación $e (ANA): ${desde?.let { "sin datos $it" } ?: "sin medición reciente"}."
    }

    /** "Lago" para el Titicaca y "Río" para los demas, como la web nombra una estacion por su rio (lenguaje.js textoRio `que`). */
    fun queEs(rio: String?): String = if (rio == "Titicaca") "Lago" else "Río"

    // ---- la estacion que se muestra a quien esta en un lugar (rios1) ----

    /**
     * La lectura que corresponde a quien esta en (lat, lon): la estacion mas cercana con nivel de alerta o de
     * emergencia publicado; si ninguna lo tiene, la mas cercana con posicion. null si ninguna tiene posicion.
     * Asi el medidor no muestra una estacion de otra provincia (o en otra magnitud, la cota de una estacion de
     * nivel bajo) solo porque va primero en orden alfabetico. El color del trazo sigue con peorLectura.
     */
    fun lecturaParaOrigen(lecturas: List<CaudalActual>, lat: Double, lon: Double): LecturaCercana? {
        val con = lecturas.filter { it.lat != null && it.lon != null }
        val conUmbral = con.filter { it.umbral_alerta != null || it.umbral_emergencia != null }
        return conUmbral.ifEmpty { con }
            .map { LecturaCercana(it, Geo.distanciaKm(lat, lon, it.lat!!, it.lon!!)) }
            .minByOrNull { it.km }
    }

    /**
     * Otra estacion del mismo rio en alerta o emergencia de crecida, al dia y a `maxKm` o menos del origen, que
     * no es la que se muestra: la peor y, a igual estado, la mas cercana. null si no hay. Una estacion en
     * alerta mas lejos no se dice aqui: es de otra zona (y su departamento la tiene en alerta_actual).
     */
    fun otraEnAlerta(
        lecturas: List<CaudalActual>,
        mostrada: CaudalActual?,
        lat: Double,
        lon: Double,
        ahoraMs: Long = System.currentTimeMillis(),
        maxKm: Double = CERCA_KM,
    ): LecturaCercana? =
        lecturas.asSequence()
            .filter { it != mostrada && it.lat != null && it.lon != null && medicionAlDia(it, ahoraMs) }
            .map { it to estadoCauce(textoRio(it)).estado }
            .filter { (_, e) -> e == EstadoCauce.ALERTA || e == EstadoCauce.EMERGENCIA }
            .map { (c, e) -> Triple(c, e, Geo.distanciaKm(lat, lon, c.lat!!, c.lon!!)) }
            .filter { it.third <= maxKm }
            .sortedWith(compareByDescending<Triple<CaudalActual, EstadoCauce, Double>> { it.second.orden }.thenBy { it.third })
            .firstOrNull()
            ?.let { LecturaCercana(it.first, it.third) }

    /** "En Picota (a 120 km) el río Huallaga está en alerta (ANA)." para el chip de otra estacion en alerta. */
    fun textoOtraEnAlerta(o: LecturaCercana, nombreRio: String?): String {
        val nombre = (nombreRio?.trim()?.takeIf { it.isNotEmpty() } ?: o.lectura.rio?.trim()?.takeIf { it.isNotEmpty() })
            ?.replace(Regex("^r[ií]o\\s+", RegexOption.IGNORE_CASE), "")
        val rio = if (nombre != null) "el río $nombre" else "el río"
        val estado = if (estadoCauce(textoRio(o.lectura)).estado == EstadoCauce.EMERGENCIA) "emergencia" else "alerta"
        return "En ${o.lectura.estacion} (a ${Geo.distanciaTexto(o.km)}) $rio está en $estado (${FuenteTelefonos.fuente(FuenteTelefonos.es(o.lectura))})."
    }

    // ---- zona y cauce (lib/zonaRio.js) ----

    internal fun vencido(fin: String?, ahoraMs: Long): Boolean {
        val ms = Tiempo.parsearMs(fin) ?: return false
        return ms <= ahoraMs
    }

    /**
     * Un aviso que todavia no empieza (SENAMHI publica algunos con su inicio horas o dias despues): no enciende nada antes
     * de su inicio (la web: zonaRio.js porEmpezar; el servidor: titular.py).
     */
    internal fun porEmpezar(inicio: String?, ahoraMs: Long): Boolean {
        val ms = Tiempo.parsearMs(inicio) ?: return false
        return ms > ahoraMs
    }

    /**
     * El aviso hidrologico de SENAMHI que cuenta para el rio, con una sola regla para Inicio (Rios.resumir) y el
     * mapa (estadoZona), la de la web (zonaRio.js nivelDeAvisoHidro) y el servidor (titular.py): vigente (ya empezado,
     * sin `fin` o con `fin` por venir), con nivel 2 a 4 y que no sea de descenso (vaciante). De crecida: amarillo
     * "atentos", naranja "alerta", rojo "emergencia". Con sentido indeterminado (o sin sentido), de cualquier color,
     * "atentos": no se sabe si es crecida, pero no se calla. Uno que todavia no empieza no cuenta (estadoZona dice desde
     * cuando rige). Manda el de nivel de zona mas alto; a igual nivel, el de color mas alto (un rojo indeterminado antes
     * que un amarillo de crecida: los dos dejan "atentos"); a igual color, el de crecida.
     */
    fun hidroVigente(avisos: List<AvisoHidro>, ahoraMs: Long = System.currentTimeMillis()): HidroVigente? =
        avisos.asSequence()
            .filter { it.sentido != "descenso" && DE_AVISO.containsKey(it.nivel) && !vencido(it.fin, ahoraMs) && !porEmpezar(it.inicio, ahoraMs) }
            .map { a ->
                if (a.sentido == "crecida") HidroVigente(a, DE_AVISO.getValue(a.nivel!!), false)
                else HidroVigente(a, NivelZona.ATENTOS, true)
            }
            .sortedWith(
                compareByDescending<HidroVigente> { it.nivel.orden }
                    .thenByDescending { it.aviso.nivel ?: 0 }
                    .thenBy { if (it.indeterminado) 1 else 0 }
            )
            .firstOrNull()

    /**
     * El aviso hidrologico que viene (zonaRio.js estadoZona, mencion "hidro_proximo"): el mas alto de los que todavia no
     * empiezan (inicio que se entiende y por venir), sin los de descenso ni los vencidos y con nivel de 2 a 4; a igual
     * nivel, el que empieza antes. Solo si sube sobre el que rige (`vigente`): con el mismo color o menos ya se dice el
     * vigente. No enciende nada hasta su inicio. null si no hay.
     */
    fun proximoHidro(avisos: List<AvisoHidro>, vigente: HidroVigente?, ahoraMs: Long = System.currentTimeMillis()): ProximoHidro? =
        avisos.asSequence()
            .filter { it.sentido != "descenso" && DE_AVISO.containsKey(it.nivel) && !vencido(it.fin, ahoraMs) }
            .mapNotNull { a -> Tiempo.parsearMs(a.inicio)?.takeIf { it > ahoraMs }?.let { a to it } }
            .sortedWith(compareByDescending<Pair<AvisoHidro, Long>> { it.first.nivel ?: 0 }.thenBy { it.second })
            .firstOrNull { (a, _) -> (a.nivel ?: 0) > (vigente?.aviso?.nivel ?: 0) }
            ?.let { (a, inicioMs) ->
                ProximoHidro(
                    color = COLOR.getValue(a.nivel!!), cuando = Tiempo.desdeDiaHora(inicioMs, ahoraMs), inicioMs = inicioMs,
                    indeterminado = a.sentido != "crecida", numero = a.numero?.toString(), url = a.url,
                )
            }

    /**
     * "Aviso N.º 1645, vigente hasta el 15 oct 23:59. La estación registró 111,84 m s. n. m." (la web: zonaRio.js estadoZona,
     * con diaHora: la fecha sin coma y con el anio si no es el de ahora). La cota ya termina en punto: la frase no lleva otro
     * (conPunto); sin unidad, solo la cifra.
     */
    private fun textoAvisoHidro(h: AvisoHidro, ahoraMs: Long): String {
        val valor = h.valor?.let { v ->
            " " + conPunto("La estación registró " + listOf(num(v), unidadRio(h.unidad)).filter { it.isNotBlank() }.joinToString(" "))
        } ?: ""
        return conPunto("Aviso N.º ${h.numero ?: "?"}${vigenteHasta(h.fin, ahoraMs)}") + valor
    }

    /**
     * ", vigente hasta el 15 oct 23:59" ("2 ene 2027 23:59" si es de otro anio) para el fin de un aviso hidrologico dentro de
     * una frase (la web: zonaRio.js y map/layers/rios.js, con diaHora); "" sin un fin que se entienda.
     */
    fun vigenteHasta(fin: String?, ahoraMs: Long = System.currentTimeMillis()): String =
        Tiempo.parsearMs(fin)?.let { ", vigente hasta el ${Tiempo.diaMesHora(it, ahoraMs)}" } ?: ""

    /**
     * Nivel de la zona de un rio = la mas alta de sus senales: ANA (crecida), aviso hidrologico de
     * SENAMHI (hidroVigente: de crecida con su nivel; de sentido indeterminado, "atentos"; uno que todavia no
     * empieza solo se menciona, con desde cuando rige),
     * aviso de lluvias naranja o rojo en curso sobre la cuenca (deja "atentos") y lluvia medida sobre la
     * referencia (tambien "atentos"). Una medicion de ANA de mas de 30 h no cuenta como calma
     * (medicionAlDia = false y una mencion con su hora); su alerta si se dice, con la hora.
     * `corteLargo`: un corte largo de ANA (Salud.anaEnCorteLargo): la mencion nombra la estacion con la fecha de su
     * propia ultima lectura ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00."; la del pais la dice la nota del
     * corte, una vez); `estacion`, la del rio cuando no hay fila de caudal_actual (la web: zonaRio.js estadoZona).
     * `ventanaMs`: cuanto vale una medicion (30 h; con ANA atrasada, 3 h, como la zona: zonaAhora.js calcularZona).
     * `ultimaMs`: en un corte largo, la ultima lectura de `estacion` en el historial cuando no tiene fila en caudal_actual
     * (la web: `ultima`, de lib/consultasRio.js ultimaLecturaCaudal): la mencion dice desde cuando no hay datos de ella.
     */
    fun estadoZona(
        caudal: CaudalActual?,
        avisosHidro: List<AvisoHidro> = emptyList(),
        avisosLluvia: List<AvisoLluviaSenal> = emptyList(),
        lluviaCuenca: List<LluviaCuenca> = emptyList(),
        ahoraMs: Long = System.currentTimeMillis(),
        corteLargo: Boolean = false,
        estacion: String? = null,
        ventanaMs: Long = MEDICION_VIEJA_MS,
        ultimaMs: Long? = null,
    ): EstadoZona {
        val senales = mutableListOf<SenalZona>()
        val menciones = mutableListOf<String>()
        val t = caudal?.let { textoRio(it) }
        val unidad = unidadRio(caudal?.unidad)
        val lecturaMs = caudal?.let { lecturaMs(it) }
        val alDia = caudal != null && medicionAlDia(caudal, ahoraMs, ventanaMs)

        // 1. ANA (crecida; un rio muy bajo no se desborda). Una medicion de mas de 30 h no prueba calma, pero su
        //    alerta se sigue diciendo, en pasado y con su hora: es lo ultimo que se sabe del rio (la web: zonaRio.js `lleva`,
        //    "Su última medición de ANA (08:00) marcaba 120 m³/s; ...", con la fecha si no es de hoy). La que confirmaron
        //    telefonos con la app lo dice en el titulo y, vieja, en su hora.
        if (t != null && !t.bajo && caudal != null) {
            val medida = caudal.valor?.let { "${num(it)} $unidad".trim() }
            val vieja = !alDia && lecturaMs != null
            val tel = FuenteTelefonos.es(caudal)
            val fuente = FuenteTelefonos.fuente(tel)
            val lleva = if (vieja) "Su última medición de ANA (${Tiempo.horaPeru(lecturaMs, ahoraMs)}${FuenteTelefonos.yDesde(tel)}) marcaba $medida" else "Lleva $medida"
            val umbral = { v: Double? -> "${num(v)} $unidad".trim() }
            when (t.estado) {
                EstadoCauce.EMERGENCIA -> senales += SenalZona(
                    "ana", NivelZona.EMERGENCIA, "El río pasó su nivel de emergencia ($fuente)",
                    conPunto("$lleva; su nivel de emergencia es ${umbral(t.ue)}"), telefonos = tel,
                )
                EstadoCauce.ALERTA -> senales += SenalZona(
                    "ana", NivelZona.ALERTA, "El río pasó su nivel de alerta ($fuente)",
                    conPunto("$lleva; su nivel de alerta es ${umbral(t.ua)}"), telefonos = tel,
                )
                EstadoCauce.ATENTO -> senales += SenalZona(
                    "ana", NivelZona.ATENTOS, "El río está cerca de su nivel de alerta${if (tel) " ($fuente)" else ""}",
                    "${if (vieja) conPunto("$lleva, cerca de su nivel de alerta") else t.frase} “Cerca” es un criterio de SIFEC, no un aviso de ANA.",
                    telefonos = tel,
                )
                else -> {}
            }
        }
        // en un corte largo, la estacion con la fecha de su propia ultima lectura; si no, lo que falta sin culpar a nadie
        val deEstacion = if (corteLargo) caudal?.estacion?.takeIf { it.isNotBlank() } ?: estacion?.takeIf { it.isNotBlank() } else null
        // sin fila de caudal_actual, la fecha de la ultima lectura de su estacion (solo en el corte largo, como la web)
        val ultimaSinFila = if (caudal == null && deEstacion != null) ultimaMs else null
        val sinAnaDesde: Long? = when {
            caudal == null || caudal.valor == null -> ultimaSinFila
            !alDia && lecturaMs != null -> lecturaMs
            else -> null
        }
        val sinAna: String? = when {
            caudal == null || caudal.valor == null ->
                if (deEstacion != null) sinDatosEstacion(deEstacion, ultimaSinFila, ahoraMs) else "ANA no tiene una medición reciente de la estación de este río."
            !alDia && lecturaMs != null ->
                if (deEstacion != null) sinDatosEstacion(deEstacion, lecturaMs, ahoraMs)
                else "ANA no tiene una medición reciente de la estación de este río: la última es ${Tiempo.deCuando(lecturaMs, ahoraMs)}."
            !alDia -> "ANA no dice cuándo midió la estación de este río."
            else -> null
        }
        if (sinAna != null) menciones += sinAna
        // el enlace de la primera mencion que trae uno (lineasGris: "Ver el aviso de SENAMHI")
        val urls = mutableListOf<String?>()

        // 2. avisos hidrologicos de SENAMHI vigentes (hidroVigente: la misma regla que Inicio y la web, zonaRio.js
        //    estadoZona). Una sola senal "hidro", la del que manda: de crecida con su nivel; uno que no dice si es crecida o
        //    descenso deja "atentos" y lo dice delante (fraseIndeterminado). Otro vigente que no se calla va como mencion
        //    (otroHidro). Uno que todavia no empieza no enciende nada: se dice desde cuando rige
        val vigente = hidroVigente(avisosHidro, ahoraMs)
        if (vigente != null) {
            val h = vigente.aviso
            val color = COLOR.getValue(h.nivel!!)
            val texto = textoAvisoHidro(h, ahoraMs)
            senales += SenalZona(
                "hidro", vigente.nivel, "Aviso hidrológico $color de SENAMHI para el río",
                if (vigente.indeterminado) "${fraseIndeterminado(color)} $texto" else texto, h.url, color, vigente.indeterminado,
            )
        }
        vigente?.aviso?.visto_en?.let { Tiempo.parsearMs(it) }?.let { visto ->
            if (ahoraMs - visto > 3 * 3_600_000L) {
                menciones += "La web de SENAMHI no responde desde el ${Tiempo.diaMesHora(visto, ahoraMs)}: este es su último aviso conocido para el río."
                urls += vigente.aviso.url
            }
        }
        val otroHidro = vigente?.let { otroAvisoHidro(avisosHidro, it, ahoraMs) }
        if (otroHidro != null) {
            menciones += otroHidro.texto
            urls += otroHidro.url
        }
        // el que manda (`avisoHidro`, como la web), tambien uno indeterminado: es el que pinta el cauce (`hidro`)
        val hidro = vigente?.aviso
        val sinNivel = avisosHidro.firstOrNull { it.sentido == "crecida" && it.nivel == null && !vencido(it.fin, ahoraMs) && !porEmpezar(it.inicio, ahoraMs) }
        if (sinNivel != null && vigente == null) {
            menciones += "SENAMHI publicó un aviso hidrológico para el río (N.º ${sinNivel.numero ?: "?"}) sin indicar su nivel."
            urls += sinNivel.url
        }
        // el que viene: el mas alto de los que todavia no empiezan, si sube sobre el que rige (con el mismo color ya se dice
        // el vigente); no enciende la zona ni el rio hasta su inicio (zonaRio.js mencion "hidro_proximo")
        val proximo = proximoHidro(avisosHidro, vigente, ahoraMs)
        if (proximo != null) {
            val sinSentido = if (proximo.indeterminado) "; no indica si es crecida o descenso" else ""
            menciones += "SENAMHI emitió un aviso hidrológico ${proximo.color} para el río que rige ${proximo.cuando}$sinSentido (N.º ${proximo.numero ?: "?"})."
            urls += proximo.url
        }

        // 3. avisos de lluvia sobre la cuenca
        val fuerteHoy = avisosLluvia.filter { it.en_curso && (it.nivel ?: 0) >= 3 }.maxByOrNull { it.nivel ?: 0 }
        if (fuerteHoy != null) {
            val hasta = Tiempo.parsearMs(fuerteHoy.fin)?.let { "Vigente hasta el ${Tiempo.diaMesHora(it, ahoraMs)}." } ?: "Vigente hoy."
            senales += SenalZona(
                "aviso_lluvia", NivelZona.ATENTOS, "Aviso ${COLOR[fuerteHoy.nivel]} de SENAMHI por lluvias sobre la cuenca", hasta, fuerteHoy.url,
                COLOR[fuerteHoy.nivel],
            )
        }
        val manana = avisosLluvia.filter { !it.en_curso && (it.nivel ?: 0) >= 3 }.maxByOrNull { it.nivel ?: 0 }
        if (manana != null) {
            // sin un inicio que se entienda: "Desde mañana rige ..." (sin "el")
            val desde = Tiempo.parsearMs(manana.inicio)?.let { "el ${Tiempo.diaMesHora(it, ahoraMs)}" } ?: "mañana"
            menciones += "Desde $desde rige un aviso ${COLOR[manana.nivel]} de SENAMHI por lluvias sobre la cuenca."
            urls += Senamhi.urlAvisoLluvia(manana.tipo, manana.url)
        }
        val amarilloHoy = if (fuerteHoy == null) avisosLluvia.firstOrNull { it.en_curso && it.nivel == 2 } else null
        if (amarilloHoy != null) {
            menciones += "Hay un aviso amarillo de SENAMHI por lluvias sobre la cuenca."
            urls += Senamhi.urlAvisoLluvia(amarilloHoy.tipo, amarilloHoy.url)
        }

        // 4. lluvia medida en la cuenca sobre la referencia de SENAMHI
        val pasan = lluviaCuenca.filter { pasaReferencia(it) }
        if (pasan.isNotEmpty()) {
            val una = { e: LluviaCuenca ->
                if (pasa1h(e)) "${e.nombre}: ${num(e.pp_1h)} mm en la última hora (referencia de SENAMHI: ${num(e.umbral_1h)} mm)"
                else "${e.nombre}: ${num(e.pp_6h)} mm en 6 horas (referencia de SENAMHI: ${num(e.umbral_6h)} mm)"
            }
            val mas = if (pasan.size > 2) " y ${pasan.size - 2} más" else ""
            senales += SenalZona("lluvia_medida", NivelZona.ATENTOS, "Lluvia fuerte medida en la cuenca", "${pasan.take(2).joinToString("; ") { una(it) }}$mas. No es un aviso oficial.")
        }

        senales.sortByDescending { it.nivel.orden }
        val nivel = senales.maxByOrNull { it.nivel.orden }?.nivel ?: NivelZona.SIN_SENALES
        return EstadoZona(
            nivel, t, senales, menciones, hidro, vigente, alDia, lecturaMs,
            sinAna = sinAna, sinAnaDesdeMs = sinAnaDesde, urlMencion = urls.firstOrNull { !it.isNullOrBlank() }, proximoHidro = proximo,
            otroHidro = otroHidro, lluviaHoy = fuerteHoy, lluviaLuego = manana, lluviaAmarilla = amarilloHoy, lluviaMedida = pasan,
        )
    }

    /** "SENAMHI emitió un aviso hidrológico rojo para el río; no indica si es crecida o descenso." (zonaRio.js FRASE_INDETERMINADO). */
    private fun fraseIndeterminado(color: String): String = "SENAMHI emitió un aviso hidrológico $color para el río; $NO_INDICA."

    /**
     * El otro aviso hidrologico vigente que se dice aparte, como mencion (null si no hay): uno sin sentido de color mas alto
     * que el que manda (un rojo junto a un naranja de crecida; zonaRio.js mencion "hidro_indeterminado": "SENAMHI emitió
     * además un aviso hidrológico rojo para el río (N.º 13); no indica si es crecida o descenso.") o, si el que manda no
     * dice si es crecida, el de crecida mas alto (un amarillo de crecida junto a un rojo sin sentido: "SENAMHI emitió además
     * un aviso hidrológico amarillo por crecida del río (N.º 950)."; la web lo calla, pero es el que dice que el rio crece).
     * Ninguno sube la zona.
     */
    private fun otroAvisoHidro(avisos: List<AvisoHidro>, vigente: HidroVigente, ahoraMs: Long): OtroHidro? {
        val vigentes = avisos.filter { it.sentido != "descenso" && DE_AVISO.containsKey(it.nivel) && !vencido(it.fin, ahoraMs) && !porEmpezar(it.inicio, ahoraMs) }
        val manda = vigente.aviso
        val sinSentido = vigentes.firstOrNull { it !== manda && it.sentido != "crecida" && (it.nivel ?: 0) > (manda.nivel ?: 0) }
        if (sinSentido != null) {
            return OtroHidro(
                "SENAMHI emitió además un aviso hidrológico ${COLOR[sinSentido.nivel]} para el río (N.º ${sinSentido.numero ?: "?"}); $NO_INDICA.",
                sinSentido.url, sinSentido,
            )
        }
        if (!vigente.indeterminado) return null
        val crecida = vigentes.filter { it !== manda && it.sentido == "crecida" }.maxByOrNull { it.nivel ?: 0 } ?: return null
        return OtroHidro(
            "SENAMHI emitió además un aviso hidrológico ${COLOR[crecida.nivel]} por crecida del río (N.º ${crecida.numero ?: "?"}).",
            crecida.url, crecida,
        )
    }

    private fun pasa1h(e: LluviaCuenca): Boolean {
        val u = e.umbral_1h ?: return false
        val p = e.pp_1h ?: return false
        return u > 0 && p > u
    }

    private fun pasaReferencia(e: LluviaCuenca): Boolean {
        val evaluable = e.pp_1h != null && (e.umbral_1h ?: 0.0) > 0
        if (!evaluable) return false
        if (pasa1h(e)) return true
        val u6 = e.umbral_6h ?: return false
        val p6 = e.pp_6h ?: return false
        return u6 > 0 && p6 > u6
    }

    /**
     * Estado del cauce y el disco (zonaRio.js estadoCauce): ANA o, si es mas alto, el aviso hidrologico (`avisoHidro`:
     * EstadoZona.hidro, el vigente que cuenta para la zona). Uno de crecida pinta con su color; uno que no dice si es
     * crecida o descenso (o sin sentido), como mucho "atento", con su color real e `indeterminado` para que el texto lo
     * diga; uno de descenso, nada. Un rio muy bajo cuenta como normal. Con `alDia = false` (la medicion tiene mas de
     * 30 h) un rio tranquilo pasa a "sin dato": una medicion vieja no prueba calma. Su alerta, en cambio, se sigue
     * mostrando (es lo ultimo que se sabe).
     */
    fun estadoCauce(t: TextoRio?, avisoHidro: AvisoHidro? = null, alDia: Boolean = true): EstadoCauceRio {
        val ana = when {
            t == null -> EstadoCauce.SD
            t.bajo -> if (alDia) EstadoCauce.NORMAL else EstadoCauce.SD
            !alDia && t.estado == EstadoCauce.NORMAL -> EstadoCauce.SD
            else -> t.estado
        }
        val indeterminado = avisoHidro != null && avisoHidro.sentido != "crecida"
        val aviso = when {
            avisoHidro == null || avisoHidro.sentido == "descenso" || !CAUCE_DE_AVISO.containsKey(avisoHidro.nivel) -> null
            indeterminado -> EstadoCauce.ATENTO
            else -> CAUCE_DE_AVISO[avisoHidro.nivel]
        }
        if (aviso != null && aviso.orden > ana.orden) return EstadoCauceRio(aviso, true, COLOR[avisoHidro!!.nivel], indeterminado, avisoHidro)
        return EstadoCauceRio(ana, false, null)
    }

    /** "san regis": la estacion que nombra el titulo de un aviso hidrologico ("... - ESTACIÓN SAN REGIS"); null si no la nombra. */
    fun estacionDeAviso(aviso: AvisoHidro?): String? {
        val m = ESTACION_DEL_TITULO.find(aviso?.titulo ?: "") ?: return null
        return sinTildes(m.groupValues[1]).replace(ESPACIOS_SEGUIDOS, " ")
    }

    /** Si el aviso hidrologico es de esa estacion de ANA (mismo nombre, sin tildes). */
    fun avisoEsDeEstacion(aviso: AvisoHidro?, estacion: String?): Boolean {
        val de = estacionDeAviso(aviso) ?: return false
        return de == sinTildes(estacion).replace(ESPACIOS_SEGUIDOS, " ")
    }

    // compiladas una vez: el mapa las usa por cada estacion de cada rio con aviso
    private val ESTACION_DEL_TITULO = Regex("ESTACI[OÓ]N\\s+(.+?)\\s*$", RegexOption.IGNORE_CASE)
    private val ESPACIOS_SEGUIDOS = Regex("\\s+")

    // ---- rios del pais (lib/cauces.js) ----

    /** Fila de caudal_actual del rio vigilado (misma estacion y mismo rio, sin tildes). */
    fun caudalDelRio(rio: RioVigiladoMapa, caudales: List<CaudalActual>): CaudalActual? =
        caudales.firstOrNull { sinTildes(it.estacion) == sinTildes(rio.estacion_ana) && sinTildes(it.rio) == sinTildes(rio.rio_ana) }

    /**
     * Una estacion del mismo rio que no esta en la lista del trazo entra si queda a esto o menos de el (cauces.js
     * JUNTO_TRAZO_M): la lista se armo el 14-10 y las estaciones que ANA sumo despues quedaban sueltas (Puente Ñacara, a
     * 75 m del Piura, es la que avisa antes a la ciudad en un FEN).
     */
    const val JUNTO_TRAZO_M = 1000.0

    /** Un trazo sin lista de estaciones toma las de su rio que caen en su caja con este margen, unos 5 km (cauces.js). */
    private const val MARGEN_CAJA_GRADOS = 0.05

    /** ~1,1 km: la caja descarta rapido antes de medir hasta el trazo (cauces.js MARGEN_JUNTO_GRADOS). */
    private const val MARGEN_JUNTO_GRADOS = 0.01

    /**
     * Filas de caudal_actual de un trazo, como la web (cauces.js lecturasDelCauce): el mismo rio (HidroSenamhi.claveRio:
     * sin tildes, mayusculas ni puntuacion y con sus alias; ANA escribe "Biavo" y el trazo es el Biabo) y la estacion en su
     * lista o, si no esta en ella, a JUNTO_TRAZO_M o menos del trazo. Un trazo sin lista (bigote y biabo, hasta que el
     * cargador las vuelva a emparejar) toma las estaciones de su rio que caen en su caja, con ~5 km de margen. Sin el
     * trazo (`trazo` null: no se leyo su geometria) solo vale la lista. Es la regla del mapa (emparejarCauces), de
     * Semaforo.zona y del medidor de Inicio.
     */
    fun lecturasDelCauce(fila: RioCauceMapa, caudales: List<CaudalActual>, trazo: TrazoRio? = null): List<CaudalActual> =
        lecturasDelCauce(fila.rio, fila.estaciones, caudales, trazo)

    /** Lo mismo con el rio y las estaciones sueltos (rio_cauce_mapa sin geometria: RioCauceResumen) y su trazo, si se leyo. */
    fun lecturasDelCauce(rio: String?, estacionesDelRio: List<String>, caudales: List<CaudalActual>, trazo: TrazoRio? = null): List<CaudalActual> {
        val clave = HidroSenamhi.claveRio(rio)
        if (clave.isEmpty()) return emptyList()
        return delCauce(caudales.filter { HidroSenamhi.claveRio(it.rio) == clave }, estacionesDelRio, trazo)
    }

    /** De las estaciones de su rio (`delRio`), las del trazo: las de su lista o junto a el; sin lista, las de su caja. */
    private fun delCauce(delRio: List<CaudalActual>, estacionesDelRio: List<String>, trazo: TrazoRio?): List<CaudalActual> {
        if (delRio.isEmpty()) return emptyList()
        if (estacionesDelRio.isEmpty()) return if (trazo == null) emptyList() else delRio.filter { enCaja(it, trazo.caja, MARGEN_CAJA_GRADOS) }
        val lista = estacionesDelRio.mapTo(HashSet()) { sinTildes(it) }
        return delRio.filter { c -> sinTildes(c.estacion) in lista || (trazo != null && juntoAlTrazo(c, trazo)) }
    }

    /**
     * Las lecturas de cada rio con trazo (rio_cauce_mapa sin geometria) con la misma regla, por rio_ana: las estaciones se
     * agrupan por rio una sola vez (Semaforo.zona lo pide por cada rio del departamento). `trazos`: la geometria leida; un
     * rio sin ella, solo con su lista.
     */
    fun lecturasDeRios(filas: List<RioCauceResumen>, caudales: List<CaudalActual>, trazos: Map<String, TrazoRio> = emptyMap()): Map<String, List<CaudalActual>> {
        if (filas.isEmpty()) return emptyMap()
        val porRio = caudales.groupBy { HidroSenamhi.claveRio(it.rio) }
        return filas.associate { f ->
            val clave = HidroSenamhi.claveRio(f.rio)
            f.rio_ana to (if (clave.isEmpty()) emptyList() else delCauce(porRio[clave].orEmpty(), f.estaciones, trazos[f.rio_ana]))
        }
    }

    /** La estacion queda a JUNTO_TRAZO_M o menos del trazo (sin su punto no se puede medir). */
    private fun juntoAlTrazo(c: CaudalActual, trazo: TrazoRio): Boolean {
        if (!enCaja(c, trazo.caja, MARGEN_JUNTO_GRADOS)) return false
        val metros = DistanciasRio.metrosAlCauce(c.lat!!, c.lon!!, trazo.lineas) ?: return false
        return metros <= JUNTO_TRAZO_M
    }

    private fun enCaja(c: CaudalActual, caja: Caja, margen: Double): Boolean =
        c.lat != null && c.lon != null &&
            c.lon >= caja.oeste - margen && c.lon <= caja.este + margen && c.lat >= caja.sur - margen && c.lat <= caja.norte + margen

    /**
     * Empareja los trazos con las estaciones de ANA (con la regla de lecturasDelCauce; `trazos`, la geometria de cada uno,
     * ya convertida); salta los vigilados (el Mashcon se dibuja aparte). Las estaciones se agrupan por rio una sola vez.
     */
    fun emparejarCauces(
        cauces: List<RioCauceMapa>,
        caudales: List<CaudalActual>,
        vigilados: List<RioVigiladoMapa>,
        trazos: Map<String, TrazoRio> = emptyMap(),
    ): Emparejados {
        val porRio = caudales.groupBy { HidroSenamhi.claveRio(it.rio) }
        val conTrazo = HashSet<CaudalActual>()
        val rios = mutableListOf<RioConLecturas>()
        for (fila in cauces) {
            if (fila.vigilado) continue
            val clave = HidroSenamhi.claveRio(fila.rio)
            val lecturas = if (clave.isEmpty()) emptyList() else delCauce(porRio[clave].orEmpty(), fila.estaciones, trazos[fila.rio_ana])
            if (lecturas.any { c -> vigilados.any { v -> caudalDelRio(v, listOf(c)) != null } }) continue
            conTrazo += lecturas
            rios += RioConLecturas(fila, lecturas)
        }
        val sinTrazo = caudales.filter { c ->
            c.lat != null && c.lon != null && c !in conTrazo && vigilados.none { v -> caudalDelRio(v, listOf(c)) != null }
        }
        return Emparejados(rios, sinTrazo)
    }

    /**
     * La estacion que manda en el color de un rio con varias: la de peor estado de crecida (nivel bajo cuenta como
     * normal); en empate, la primera. Con `ahoraMs`, en empate gana una medicion al dia sobre una vieja (asi un
     * rio con una estacion al dia no se pinta "sin dato" por otra que dejo de medir).
     */
    fun peorLectura(lecturas: List<CaudalActual>, ahoraMs: Long? = null): CaudalActual? {
        var peor: CaudalActual? = null
        var orden = -1
        var peorAlDia = false
        for (c in lecturas) {
            val i = estadoCauce(textoRio(c)).estado.orden
            val alDia = ahoraMs != null && medicionAlDia(c, ahoraMs)
            if (i > orden || (i == orden && alDia && !peorAlDia)) { peor = c; orden = i; peorAlDia = alDia }
        }
        return peor
    }

    /**
     * Estado de un rio con trazo: zona (ANA, aviso hidrologico y, si llegan, las senales de la cuenca: avisos
     * de lluvia y lluvia medida, con la misma regla que el Mashcon) y cauce (color del trazo). Hoy
     * rio_cauce_senal no trae `avisos_lluvia` ni `lluvia_cuenca`; si el backend los llena, el mapa (halo que
     * late, hoja) dira lo mismo que Inicio (Rios.resumir). `ventanaMs`: cuanto vale una medicion para la zona (30 h;
     * con ANA atrasada, 3 h: la de las zonas del mapa, como la web zonasRio.js `ventanaH`).
     */
    fun estadoRio(
        lecturas: List<CaudalActual>,
        avisosHidro: List<AvisoHidro> = emptyList(),
        avisosLluvia: List<AvisoLluviaSenal> = emptyList(),
        lluviaCuenca: List<LluviaCuenca> = emptyList(),
        ahoraMs: Long = System.currentTimeMillis(),
        corteLargo: Boolean = false,
        ventanaMs: Long = MEDICION_VIEJA_MS,
    ): EstadoRio {
        val peor = peorLectura(lecturas, ahoraMs)
        val zona = estadoZona(peor, avisosHidro, avisosLluvia, lluviaCuenca, ahoraMs, corteLargo, ventanaMs = ventanaMs)
        val t = peor?.let { textoRio(it) }
        // el trazo (y con el su aura y su franja) sigue la lectura con las 30 h de siempre: la ventana corta es solo de las zonas
        val alDia = if (ventanaMs == MEDICION_VIEJA_MS) zona.medicionAlDia else peor != null && medicionAlDia(peor, ahoraMs)
        // el aviso que cuenta para la zona, de crecida o indeterminado (este, como mucho en "atento"), como la web
        return EstadoRio(peor, t, zona, estadoCauce(t, zona.hidro?.aviso, alDia))
    }

    /** En alerta o emergencia de crecida (el trazo se ve de color aun con el mapa alejado). */
    fun esFuerte(estado: EstadoRio?): Boolean =
        estado != null && (estado.cauce.estado == EstadoCauce.ALERTA || estado.cauce.estado == EstadoCauce.EMERGENCIA)

    fun detallePorZoom(zoom: Double): String = if (zoom >= DETALLE_DESDE) "cauce" else "lejos"

    /** Que rios (rio_ana) piden sus zonas con la vista en `caja` y ese zoom: los que la tocan, desde ZONAS_DESDE. */
    fun riosParaZonas(cajasPorRio: Map<String, Caja>, caja: Caja?, zoom: Double): List<String> {
        if (zoom < ZONAS_DESDE || caja == null) return emptyList()
        return cajasPorRio.filter { GeoJson.cajasSeCruzan(it.value, caja) }.keys.toList()
    }

    // ---- un aviso hidrologico que pinta un rio (map/layers/rios.js notaAviso, estacionDelAviso, popupCauce y
    // popupEstacion): lo que dicen la hoja del rio, la del disco, la de la franja y la de la zona ----

    /** Lo que dice todo texto de un aviso que pinta un rio sin decir si es crecida o descenso (rios.js NO_INDICA). */
    const val NO_INDICA = "no indica si es crecida o descenso"

    /**
     * "Aviso hidrológico rojo (SENAMHI, estación San Regis; no indica si es crecida o descenso)": la etiqueta de un rio o
     * de una estacion que pinta un aviso hidrologico (rios.js popupCauce y popupEstacion). `estacion`: la del aviso, si se
     * sabe (estacionDelAviso); la hoja de una estacion no la repite.
     */
    fun etiquetaAviso(cauce: EstadoCauceRio, estacion: String? = null): String =
        "Aviso hidrológico ${cauce.color} (SENAMHI${estacion?.let { ", estación $it" } ?: ""}${if (cauce.indeterminado) "; $NO_INDICA" else ""})"

    /**
     * "Hay un aviso hidrológico rojo de SENAMHI para este río (N.º 1854, vigente hasta el 15 oct 23:59); el aviso no
     * indica si es crecida o descenso." (rios.js notaAviso). Sin `sinAna` (el rio tiene una lectura de ANA que contrasta),
     * ademas: "Tenlo en cuenta aunque la última medición de ANA diga otra cosa: ...". null si el cauce no lo pinta un aviso.
     */
    fun notaAviso(cauce: EstadoCauceRio, sinAna: Boolean = false, ahoraMs: Long = System.currentTimeMillis()): String? {
        val h = cauce.aviso?.takeIf { cauce.porAviso } ?: return null
        return "Hay un aviso hidrológico ${cauce.color} de SENAMHI para este río (N.º ${h.numero ?: "?"}${vigenteHasta(h.fin, ahoraMs)})" +
            (if (cauce.indeterminado) "; el aviso $NO_INDICA." else ".") +
            (if (sinAna) "" else " Tenlo en cuenta aunque la última medición de ANA diga otra cosa: el aviso puede llegar antes que la lectura nueva.")
    }

    /**
     * Que tramo pinta el aviso en la hoja del rio: todo el trazo, con su color, con la frase de la web (rios.js popupCauce).
     * Uno naranja o rojo que no dice si es crecida o descenso lo pinta como mucho en "atento", no con su color, y la hoja no
     * dice otra cosa; uno amarillo asi pinta en atento, que es su mismo color: la frase de la web.
     */
    fun trazoDelAviso(cauce: EstadoCauceRio): String =
        if (!conColorDelAviso(cauce)) "SIFEC resalta todo el trazo como atento y no con el color del aviso; el aviso tampoco dice qué tramo abarca."
        else "SIFEC resalta todo el trazo del río con el color del aviso; el aviso de SENAMHI no dice qué tramo abarca."

    /**
     * El trazo lleva el color de su aviso (false: uno naranja o rojo que no dice si es crecida o descenso lo pinta como mucho
     * en "atento"). Lo usan trazoDelAviso y la frase sin lectura de la hoja del rio (HojaRioDatos.vista), para que la misma
     * hoja no diga una cosa y la contraria del color.
     */
    fun conColorDelAviso(cauce: EstadoCauceRio): Boolean = !(cauce.indeterminado && cauce.color != COLOR[2])

    /**
     * Lo que dicen la etiqueta y la hoja de un rio del pais sin una lectura de ANA (lib/cauces.js textosSinLectura): si su
     * trazo tiene estaciones de ANA (rio_cauce_mapa.estaciones), que no tienen una medicion reciente, con hasta 3 nombres en
     * la etiqueta y 4 en la frase ("Sin medición reciente de ANA (estación Cacao)"); "Sin estación de ANA" solo si no tiene
     * ninguna (el 22-12, con los caudales de ANA cortados, el Chunchuca decia que ANA no tenia estacion en el teniendo la
     * estacion Cacao). `porAviso`: el aviso hidrologico pinta el trazo; la frase dice que el color es el del aviso.
     */
    fun textosSinLectura(estaciones: List<String>?, porAviso: Boolean = false): TextosSinLectura {
        val unicas = estaciones.orEmpty().filter { it.isNotBlank() }.distinct()
        val color = if (porAviso) ": el color es el del aviso hidrológico de SENAMHI" else ""
        if (unicas.isEmpty()) return TextosSinLectura("Sin estación de ANA", "ANA no tiene una estación de caudal en este río$color.")
        val una = unicas.size == 1
        return TextosSinLectura(
            meta = "Sin medición reciente de ANA (${if (una) "estación" else "estaciones"} ${lista(unicas, 3)})",
            trazo = (if (una) "su estación de ANA (${unicas[0]}) no tiene" else "sus estaciones de ANA (${lista(unicas, 4)}) no tienen") +
                " una medición reciente$color.",
        )
    }

    /**
     * El titulo de la hoja de un rio del pais sin una lectura de ANA que pinta un aviso hidrologico, como la etiqueta del
     * trazo de la web (rios.js tooltipRio): "Río Huayllabamba - aviso hidrológico amarillo de SENAMHI en la estación Cacao" y,
     * si no dice si es crecida o descenso, eso al final. Sin un aviso que pinte, el nombre solo.
     */
    fun resumenSinLectura(nombreRio: String, cauce: EstadoCauceRio, estacionAviso: String?): String {
        if (!cauce.porAviso) return nombreRio
        return "$nombreRio - aviso hidrológico ${cauce.color} de SENAMHI${estacionAviso?.let { " en la estación $it" } ?: ""}" +
            (if (cauce.indeterminado) "; $NO_INDICA" else "")
    }

    /**
     * "San Regis": la estacion de ANA del rio a la que se refiere el aviso (si se llama igual) o, si no, la que nombra su
     * titulo, con mayuscula en cada palabra salvo "de", "del", "la", "las", "el", "los" e "y" (rios.js estacionDelAviso;
     * con sus tildes y eñes: "PUENTE ÑACARA" es "Puente Ñacara"); null si el titulo no nombra una.
     */
    fun estacionDelAviso(aviso: AvisoHidro?, lecturas: List<CaudalActual>): String? {
        lecturas.firstOrNull { avisoEsDeEstacion(aviso, it.estacion) }?.let { return it.estacion }
        return nombreEstacionDelTitulo(aviso)
    }

    /** "Cacao": la estacion que nombra el titulo de un aviso hidrologico ("... - ESTACIÓN CACAO"), como nombre propio; null si no nombra una. */
    fun nombreEstacionDelTitulo(aviso: AvisoHidro?): String? =
        ESTACION_DEL_TITULO.find(aviso?.titulo ?: "")?.let { nombrePropio(it.groupValues[1]) }

    /**
     * "Puente Ñacara": un nombre de SENAMHI o de ANA en mayusculas con mayuscula en cada palabra, salvo "de", "del", "la",
     * "las", "el", "los" e "y" despues de la primera (zonaAhora.js nombrePropio; rios.js estacionDelAviso). null sin nombre.
     */
    fun nombrePropio(nombre: String?): String? {
        val de = nombre?.replace(ESPACIOS_SEGUIDOS, " ")?.trim()?.lowercase()
        if (de.isNullOrEmpty()) return null
        return de.split(" ").mapIndexed { i, w -> if (i > 0 && w in MINUSCULAS) w else w.replaceFirstChar { it.uppercase() } }.joinToString(" ")
    }

    private val MINUSCULAS = setOf("de", "del", "la", "las", "el", "los", "y")

    /** La licencia corta para la hoja: hasta el primer punto y coma. */
    fun licenciaCorta(licencia: String?): String = (licencia ?: "").split(";")[0].trim()

    /** "A, B y C" / "A, B, C y 3 más". */
    fun lista(xs: List<String?>, maximo: Int = Int.MAX_VALUE): String {
        val u = xs.filterNotNull().filter { it.isNotBlank() }.distinct()
        val vistos = u.take(maximo)
        val resto = u.size - vistos.size
        if (resto > 0) return "${vistos.joinToString(", ")} y $resto más"
        return if (vistos.size > 1) "${vistos.dropLast(1).joinToString(", ")} y ${vistos.last()}" else vistos.firstOrNull() ?: ""
    }

    /**
     * "Río Huallaga - tranquilo 938,54 m³/s (ANA, hoy 20:00)" para la hoja de una estacion; con un aviso hidrologico que
     * pinta, el aviso primero y, si no dice si es crecida o descenso, eso al final (map/layers/rios.js tooltipRio).
     */
    fun resumenEstacion(nombreRio: String, c: CaudalActual, t: TextoRio, cauce: EstadoCauceRio?, hoy: java.time.LocalDate = Tiempo.hoyPeru()): String {
        val valor = c.valor?.let { "${num(it)} ${unidadRio(c.unidad)}".trim() }
        val cuando = cuandoLectura(c, hoy)
        val ana = if (valor != null) "${FuenteTelefonos.fuente(FuenteTelefonos.es(c))}${if (cuando != null) ", $cuando" else ""}" else null
        if (cauce != null && cauce.porAviso) {
            return "$nombreRio - aviso hidrológico ${cauce.color} de SENAMHI" + (if (valor != null) " ($ana: ${t.etiqueta.lowercase()}, $valor)" else "") +
                (if (cauce.indeterminado) "; $NO_INDICA" else "")
        }
        if (valor == null) return "$nombreRio - sin medición"
        return "$nombreRio - ${t.etiqueta.lowercase()} $valor ($ana)"
    }

    // ---- las zonas de los rios en el mapa: tono, por que van en gris o en azul, hojas y nota de la capa ----
    // (frontend/src/lib/cauces.js tonoZona, motivoGris, lineasGris, lineaSenamhiGris, lineaSenamhiAzul, partesZona,
    // zonaEnVista, notaZonasPais y notaAuras; map/layers/zonasRio.js popupZonaPais y partirPorSenamhi; map/popups.js
    // popupZonaRio). Nada de esto sube un nivel ni avisa a nadie: solo dice como se pinta una zona y que se lee de ella.

    /** Desde que zoom se ven las zonas (lib/cauces.js ZONAS_SE_VEN_DESDE); desde ZONAS_DESDE ya se piden y se dibujan. */
    const val ZONAS_SE_VEN_DESDE = 13
    /** Con el mapa en este zoom o mas lejos se quitan las zonas de todos los rios del pais (zonasRio.js SOLTAR_TODO_BAJO_ZOOM). */
    const val SOLTAR_ZONAS_HASTA = ZONAS_DESDE - 1
    /** Tambien las de un rio cuyo trazo queda fuera de la vista ampliada 3 veces, 100 % por lado (zonasRio.js MARGEN_SOLTAR). */
    const val MARGEN_SOLTAR = 1.0
    /** Hasta donde vale una estacion de SENAMHI para el tono de un pedazo de zona (lib/cauces.js SENAMHI_CERCA_KM). */
    const val SENAMHI_CERCA_KM = 40

    /** De donde sale una zona estimada (lenguaje.js FRASES_RIO_PAIS.metodo). */
    const val METODO_ZONA = "Estimación de SIFEC con el relieve; no es un mapa oficial."
    /**
     * El limite de una zona estimada (FRASES_RIO_PAIS.limite): va solo en "Cómo se lee esto" (PARRAFO_ZONAS), como en la web
     * (lenguaje.js: el popup dice el metodo y el panel, el limite); la hoja de la zona no lo repite.
     */
    const val LIMITE_ZONA = "En una crecida grande el agua puede llegar más lejos, y en las ciudades los techos pueden ocultar terreno bajo."
    const val INDECI = "Ante una emergencia sigue las indicaciones de Defensa Civil (INDECI)."
    /** La franja de atencion (FRASES_RIO_PAIS.franjaPopup). */
    const val FRANJA_POPUP =
        "La franja punteada es una banda de ancho fijo a cada lado del trazo de ANA que marca el entorno inmediato del río que hay que vigilar; no es un mapa de inundación ni dice hasta dónde llegaría el agua."

    /** Que es cada zona estimada (zonasRio.js QUE_ES). */
    val QUE_ES: Map<String, String> = mapOf(
        "bajo_2m" to "Terreno que queda menos de 2 m por encima del río: si el río se desborda, es lo primero que podría inundarse.",
        "bajo_3m" to "Terreno entre 2 y 3 m por encima del río: podría inundarse con una crecida mayor; es la franja más incierta.",
    )
    /** La aclaracion de una zona del rio vigilado por su tipo (map/popups.js ACLARA_ZONA) y su insignia (INSIGNIA_ZONA). */
    val ACLARA_ZONA: Map<String, String> = mapOf(
        "estimada" to "Es una estimación hecha con el relieve: marca dónde mirar, no hasta dónde llegará el agua.",
        "estudio" to "Es un mapa de 2005: la ciudad y el río cambiaron desde entonces; marca dónde mirar, no hasta dónde llegará el agua.",
    )
    val INSIGNIA_ZONA: Map<String, String> = mapOf("estimada" to "Estimado", "estudio" to "Estudio 2005")

    /** "Cómo se lee esto" de las zonas (components/PanelZona.jsx, el parrafo "Las zonas junto al río"). */
    const val PARRAFO_ZONAS =
        "Las zonas junto al río. Marcan lo que podría inundarse si el río se desborda. Con borde continuo vienen de un estudio " +
            "(en Cajamarca, el de INDECI de 2005); con borde punteado son una estimación de SIFEC hecha con el relieve. $LIMITE_ZONA " +
            "Ninguna es un mapa oficial vigente. Van en azul cuando una medición reciente de ANA dice que el río está tranquilo o, sin " +
            "ella, una estación de SENAMHI del mismo río, a 40 km o menos, lo marca en nivel normal, y en gris cuando no sabemos si está " +
            "crecido (por ejemplo, el río no tiene estación de medición, o no hay una medición reciente de ANA ni de SENAMHI cerca que lo " +
            "diga); en amarillo cuando hay señales en la cuenca (lluvia fuerte medida, aviso naranja o rojo por lluvias, el río cerca de " +
            "su nivel de alerta o un aviso hidrológico amarillo), y en naranja o rojo solo cuando ANA mide el río sobre su nivel de " +
            "alerta o de emergencia, o SENAMHI emite un aviso hidrológico naranja o rojo."

    /** La leyenda de la capa (map/layers/zonasRio.js legend y fuente). */
    object LeyendaZonas {
        const val PUNTEADA =
            "Línea punteada: zona que podría inundarse si el río se desborda (estimación SIFEC con el relieve; en el mapa, el relleno más tenue es terreno algo más alto; también en los ríos del país que la tienen, desde zoom 13)"
        const val CONTINUA =
            "Línea continua: zona inundable según el estudio INDECI-PNUD 2005 (Mashcón; en el mapa, el relleno más intenso es la de mayor inundación)"
        const val ROJO = "Rojo: el río pasó su nivel de emergencia (ANA) o hay aviso hidrológico rojo (SENAMHI)"
        const val NARANJA = "Naranja: pasó su nivel de alerta (ANA) o hay aviso hidrológico naranja"
        const val AMBAR = "Ámbar, atentos: señales de crecida o de lluvia fuerte en su cuenca"
        const val AZUL =
            "Azul: zona que podría inundarse si el río se desborda; hoy sin señales de crecida, según una medición reciente de ANA o, sin ella, la hidrometría de SENAMHI en nivel normal en una estación del río a 40 km o menos"
        const val GRIS =
            "Gris: no sabemos si el río está crecido (no tiene estación de medición, o no hay una medición reciente de ANA ni una estación de SENAMHI del río a 40 km o menos en nivel normal que diga que está tranquilo, y no hay aviso hidrológico); sigue siendo una zona que podría inundarse"
        const val FRANJA =
            "Franja de atención junto al río (referencial, no es un mapa de inundación); solo con el río en alerta o emergencia, desde zoom 13"
        const val FUENTE =
            "Zona baja: estimación de SIFEC con el relieve (Copernicus GLO-30 © DLR e.V. 2010-2014 y © Airbus Defence and " +
                "Space GmbH 2014-2018, provisto bajo COPERNICUS por la Unión Europea y la ESA); no es un mapa oficial de " +
                "inundación. Zona inundable: INDECI-PNUD (2005), digitalizado por SIFEC. Señales: ANA y SENAMHI. Trazo del " +
                "Mashcón: © colaboradores de OpenStreetMap (ODbL). Trazo y franja de los ríos del país: ANA - GeoSNIRH (la franja " +
                "es una banda de ancho fijo junto al trazo, referencial)."
    }

    /**
     * El nombre de la capa de los avisos de SENAMHI en la app (Capa.AVISOS): la web los reparte en dos capas («Avisos de
     * lluvia de SENAMHI» y «Avisos de temperatura y viento»); la app, en una sola. Los textos que mandan a mirar los avisos
     * la nombran asi, como se ve en la hoja Capas.
     */
    const val CAPA_AVISOS = "Avisos de SENAMHI (lluvia, calor, frío, viento)"

    /**
     * Los textos de una zona en gris (lib/cauces.js TEXTOS_GRIS): por que no tiene color, nunca "sin señales" ni "normal".
     * VER_SENAMHI manda a la capa «Estaciones de SENAMHI (ríos)» (HidroSenamhi.CAPA), con lo que miden las estaciones
     * hidrometricas de SENAMHI; VER_AVISOS nombra la capa de avisos de la app.
     */
    object TextosGris {
        const val SIN_ESTACION = "Este río no tiene estación de medición de ANA ni de SENAMHI."
        const val SIN_ESTACION_ANA = "Este río no tiene estación de medición de ANA: SIFEC no puede decir si está crecido."
        const val SIN_MEDICION = "Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido."
        const val SIN_UMBRAL = "ANA no publica un nivel de alerta para la estación de este río: no sabemos si está crecido."
        const val POR_ESO = "Por eso la zona va en gris."
        const val POR_ESO_NO_SABEMOS = "Por eso la zona va en gris: no sabemos si está crecido."
        const val VER_SENAMHI = "Lo que mide su estación de SENAMHI está en la capa «${HidroSenamhi.CAPA}»."
        // el nombre de la capa ya lleva parentesis: va entre comas, no dentro de otro parentesis
        const val VER_AVISOS =
            "Para saber si puede crecer, mira los avisos de SENAMHI por lluvias en su zona, en la capa «${Cauces.CAPA_AVISOS}», y lo que digan las autoridades del lugar."
        const val NO_ES_ALERTA = "Lo que marca la hidrometría de SENAMHI no es una alerta: no cambia el color de la zona."
    }

    /** "Río Ichu" -> "río Ichu". */
    private fun minuscula(t: String): String = t.replaceFirstChar { it.lowercase() }
    private fun mayuscula(t: String): String = t.replaceFirstChar { it.uppercase() }

    /**
     * La lectura de ANA tiene valor y vale todavia (lo contrario de `vieja` de la web, zonaRio.js estadoZona): de la
     * ventana de la capa (30 h; 3 h con ANA atrasada). Sin fecha no es vieja, como en la web.
     */
    private fun medida(zona: EstadoZona?, caudal: CaudalActual?): Boolean =
        caudal?.valor != null && !(zona != null && zona.lecturaMs != null && !zona.medicionAlDia)

    /** Una medicion de ANA que vale dice que el rio esta tranquilo, o muy bajo (lib/cauces.js anaDiceTranquilo). */
    fun anaDiceTranquilo(zona: EstadoZona?): Boolean {
        if (zona == null) return false
        val t = zona.t ?: return false
        return zona.medicionAlDia && t.estado != EstadoCauce.SD
    }

    /**
     * El tono de una zona (lib/cauces.js tonoZona): con senales, el de su nivel; sin senales, azul solo con una medicion de
     * ANA que vale o, sin ella, la hidrometria de SENAMHI del rio en nivel normal cerca de ese pedazo (`senamhi`:
     * HidroSenamhi.deZona). Si no, gris: no sabemos si el rio esta crecido.
     */
    fun tonoZona(zona: EstadoZona?, senamhi: HidroSenamhi.DeZona? = null): TonoZona = when (zona?.nivel ?: NivelZona.SIN_SENALES) {
        NivelZona.EMERGENCIA -> TonoZona.EMERGENCIA
        NivelZona.ALERTA -> TonoZona.ALERTA
        NivelZona.ATENTOS -> TonoZona.ATENTOS
        NivelZona.SIN_SENALES -> if (anaDiceTranquilo(zona) || senamhi?.normal != null) TonoZona.SIN_SENALES else TonoZona.SIN_DATO
    }

    /** La zona va en azul por la hidrometria de SENAMHI, sin una medicion de ANA que valga (lib/cauces.js azulPorSenamhi). */
    fun azulPorSenamhi(zona: EstadoZona?, senamhi: HidroSenamhi.DeZona? = null): Boolean =
        (zona?.nivel ?: NivelZona.SIN_SENALES) == NivelZona.SIN_SENALES && !anaDiceTranquilo(zona) && senamhi?.normal != null

    /** El nombre del nivel (lib/zonaRio.js tituloZona): sin senales y sin una medicion de ANA que valga no es calma. */
    fun tituloZona(zona: EstadoZona?): String {
        val nivel = zona?.nivel ?: NivelZona.SIN_SENALES
        return if (nivel == NivelZona.SIN_SENALES && zona?.medicionAlDia != true) "Sin medición reciente de ANA" else nivel.titulo
    }

    /**
     * Por que las zonas de un rio van en gris (lib/cauces.js motivoGris). `estaciones`: las del trazo de un rio del pais
     * (null en el Mashcon); `caudal`: la lectura de ANA que decidio (EstadoRio.peor o la del Mashcon), o null.
     *  - sin_umbral: ANA midio hace poco, pero no publica un nivel de alerta para la estacion;
     *  - sin_estacion: el trazo no tiene estacion de ANA ni de SENAMHI;
     *  - solo_senamhi: sin estacion de ANA (con la de SENAMHI, o sin saber si la tiene);
     *  - sin_medicion: tiene estacion de ANA, pero SIFEC no tiene una medicion que valga.
     */
    fun motivoGris(estaciones: EstacionesTrazo?, zona: EstadoZona?, caudal: CaudalActual?): MotivoGris {
        if (medida(zona, caudal) && zona?.t?.estado == EstadoCauce.SD) {
            return MotivoGris("sin_umbral", "Sin nivel de alerta de ANA", "${TextosGris.SIN_UMBRAL} ${TextosGris.POR_ESO}")
        }
        if (caudal == null && estaciones != null && estaciones.ana.isEmpty()) {
            // sin saber si tiene estacion de SENAMHI (no se pudo leer) no se dice que no la tiene
            if (estaciones.senamhi?.isEmpty() == true) {
                return MotivoGris("sin_estacion", "Sin estación de medición", "${TextosGris.SIN_ESTACION} ${TextosGris.POR_ESO_NO_SABEMOS}")
            }
            return MotivoGris("solo_senamhi", "Sin estación de ANA", "${TextosGris.SIN_ESTACION_ANA} ${TextosGris.POR_ESO}")
        }
        return MotivoGris("sin_medicion", "Sin medición reciente de ANA", "${TextosGris.SIN_MEDICION} ${TextosGris.POR_ESO}")
    }

    /** "su estación Charcani de SENAMHI marca nivel normal (07:00)" / "sus 3 estaciones de SENAMHI marcan nivel normal (la más reciente, X, 07:00)". */
    private fun enNormal(n: HidroSenamhi.EnNormal): String =
        if (n.estaciones > 1) "sus ${n.estaciones} estaciones de SENAMHI marcan nivel normal (la más reciente, ${n.estacion}, ${n.hora})"
        else "su estación ${n.estacion} de SENAMHI marca nivel normal (${n.hora})"

    /**
     * Lo que dice de la hidrometria de SENAMHI una zona en gris (lib/cauces.js lineaSenamhiGris), o null si no hay nada
     * fresco que decir: las del rio en normal pero lejos de este pedazo, lo que marca una estacion del rio (no es una
     * alerta) o, con las del rio en normal, la del departamento que no deja dar el rio por tranquilo.
     */
    fun lineaSenamhiGris(senamhi: HidroSenamhi.DeZona?): String? {
        if (senamhi == null) return null
        senamhi.lejos?.let { l ->
            val varias = l.estaciones > 1
            return "${mayuscula(enNormal(l))}, pero ${if (varias) "quedan" else "queda"} a más de $SENAMHI_CERCA_KM km de esta parte de la zona: " +
                "no ${if (varias) "dicen" else "dice"} cómo está el río aquí."
        }
        val marca = senamhi.marca ?: return null
        if (marca.texto.isBlank()) return null
        if (marca.delRio) return "${marca.texto}. ${TextosGris.NO_ES_ALERTA}"
        val enNormal = senamhi.enNormal?.let { mayuscula(enNormal(it)) + ", pero " } ?: ""
        val depto = marca.depto?.takeIf { it.isNotBlank() }?.let { " de $it" } ?: " del departamento"
        return "$enNormal${marca.texto}: sin una medición de ANA, SIFEC no da por tranquilos los ríos$depto."
    }

    /**
     * La etiqueta y la primera nota de una zona en azul por la hidrometria de SENAMHI (lib/cauces.js lineaSenamhiAzul): "Hoy
     * ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal (estación
     * Charcani, 07:00). La zona sigue siendo una zona que podría inundarse." null si SENAMHI no da la calma.
     */
    fun lineaSenamhiAzul(estaciones: EstacionesTrazo?, zona: EstadoZona?, caudal: CaudalActual?, senamhi: HidroSenamhi.DeZona?): LineaAzul? {
        val n = senamhi?.normal ?: return null
        val sinUmbral = medida(zona, caudal) && zona?.t?.estado == EstadoCauce.SD
        val ana = when {
            estaciones != null && estaciones.ana.isEmpty() -> "Este río no tiene estación de medición de ANA"
            sinUmbral -> "ANA no publica un nivel de alerta para la estación de este río"
            else -> "Hoy ANA no tiene una medición reciente de este río"
        }
        val otras = n.estaciones - 1
        val mas = if (otras > 0) ", y $otras ${if (otras == 1) "estación" else "estaciones"} más del río" else ""
        return LineaAzul(
            "Nivel normal (SENAMHI, ${n.estacion})",
            "$ana; según la hidrometría de SENAMHI está en nivel normal (estación ${n.estacion}, ${n.hora}$mas). La zona sigue siendo una zona que podría inundarse.",
        )
    }

    /**
     * Las notas de una zona en gris de un rio del pais, en orden (lib/cauces.js lineasGris): por que va en gris, lo que dice
     * SENAMHI o, si el rio tiene estacion de SENAMHI y no la de ANA y no hay nada fresco que decir de ella, que lo que mide
     * esta en la capa «Estaciones de SENAMHI (ríos)» (TextosGris.VER_SENAMHI); sin medicion la ultima lectura de su
     * estacion si se sabe y, en un corte largo de ANA, la frase del corte con la fecha del pais; los avisos que mencione su
     * estado y adonde mirar mientras tanto. `url`: el enlace del primero de esos avisos. Sin saber si el trazo tiene estacion
     * de SENAMHI (no se pudo leer: motivoGris lo deja en solo_senamhi) no se manda a esa capa: la web lo da por vacio.
     */
    fun lineasGris(
        estaciones: EstacionesTrazo?,
        zona: EstadoZona?,
        caudal: CaudalActual?,
        corteLargo: Boolean = false,
        anaUltimaMs: Long? = null,
        senamhi: HidroSenamhi.DeZona? = null,
        ahoraMs: Long = System.currentTimeMillis(),
    ): LineasGris {
        val m = motivoGris(estaciones, zona, caudal)
        val sinMedicion = m.motivo == "sin_medicion"
        val conFecha = if (sinMedicion && zona?.sinAnaDesdeMs != null) zona.sinAna else null
        val avisos = zona?.menciones.orEmpty().filter { it != zona?.sinAna && it.isNotBlank() }
        val deSenamhi = lineaSenamhiGris(senamhi)
        val conSenamhi = estaciones?.senamhi?.isNotEmpty() == true
        val lineas = listOfNotNull(
            m.texto,
            deSenamhi,
            if (m.motivo == "solo_senamhi" && deSenamhi == null && conSenamhi) TextosGris.VER_SENAMHI else null,
            conFecha,
            if (sinMedicion && corteLargo) Salud.textoCorteLargo(anaUltimaMs, ahoraMs) else null,
        ) + avisos + TextosGris.VER_AVISOS
        return LineasGris(m, lineas, if (avisos.isNotEmpty()) zona?.urlMencion else null)
    }

    /**
     * La oracion de los rios del pais con aura, en alerta o emergencia (lib/cauces.js notaAuras); "" si no hay. `franjas`:
     * los que ya tienen su franja de atencion dibujada.
     */
    fun notaAuras(fuertes: List<String>, franjas: List<String>): String {
        if (fuertes.isEmpty()) return ""
        val n = fuertes.size
        val rios = "$n ${if (n == 1) "río del país" else "ríos del país"} en alerta o emergencia: ${lista(fuertes, 3)}"
        val conFranja = fuertes.filter { it in franjas }
        if (conFranja.size == n) return "Aura y franja de atención referencial en $rios."
        return "Aura en el cauce de $rios${if (conFranja.isNotEmpty()) " (franja de atención referencial en ${lista(conFranja, 3)})" else ""}."
    }

    /**
     * La oracion de los rios vigilados en la nota de la capa Zonas, que va primero (la web: lib/zonaRio.js notaZonas, sin
     * "Toca una zona para ver qué pasó antes": la hoja de una zona de la app no tiene esa seccion). `rios`: el nombre de
     * cada uno ("Río Mashcón") con el estado de sus zonas.
     *  - con senales, la frase corta del de nivel mas alto (fraseCortaZona) y cuantos mas tienen senales;
     *  - sin senales y sin una medicion de ANA que valga: "Río Mashcón no tiene medición reciente de ANA: no se puede decir
     *    si tiene señales." (nunca "sin señales");
     *  - sin senales con su medicion al dia: "Ningún río vigilado tiene señales ahora.";
     *  - sin sus avisos de SENAMHI (rio_senal: `senalesLeidas` en false), no se afirma nada: "No se pudo leer el río Mashcón:
     *    no se puede decir si sus zonas tienen señales." (lo mismo dice la nota si no se pudo leer el rio: notaSinLeer);
     *  - sin caudal_actual (`caudalesLeidos` en false) no se culpa a ANA: "SIFEC no pudo leer las mediciones de ANA del río
     *    Mashcón: no se puede decir si tiene señales.";
     *  - con un lector de SIFEC caido o una falla que toca a las senales (`fallas`, Salud.fallasZonas): sin senales (aunque
     *    sin medicion reciente), "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar." y lo que
     *    fallo; con senales, la frase y lo que fallo (map/saludCapas.js notaZonasConFallas, con sinSenales).
     * null sin rios vigilados.
     */
    fun notaVigilados(
        rios: List<Pair<String, EstadoZona>>,
        ahoraMs: Long,
        senalesLeidas: Boolean = true,
        fallas: List<String> = emptyList(),
        caudalesLeidos: Boolean = true,
    ): String? {
        if (rios.isEmpty()) return null
        val activos = rios.filter { it.second.nivel != NivelZona.SIN_SENALES }.sortedByDescending { it.second.nivel.orden }
        val sinMedir = rios.filter { it.second.nivel == NivelZona.SIN_SENALES && !it.second.medicionAlDia }
        val base = when {
            activos.isNotEmpty() -> {
                val (nombre, estado) = activos[0]
                val frase = fraseCortaZona(nombre, estado, ahoraMs)
                val mas = activos.size - 1
                if (mas > 0) "$frase Y $mas ${if (mas == 1) "río" else "ríos"} más con señales." else frase
            }
            !senalesLeidas -> notaSinLeer(rios.map { it.first })
            sinMedir.isNotEmpty() && !caudalesLeidos -> {
                val uno = sinMedir.size == 1
                "SIFEC no pudo leer las mediciones de ANA ${if (uno) delNombre(sinMedir[0].first) else "de ${sinMedir.size} ríos vigilados"}: " +
                    "no se puede decir si tiene${if (uno) "" else "n"} señales."
            }
            fallas.isNotEmpty() -> "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar."
            sinMedir.isNotEmpty() -> {
                val uno = sinMedir.size == 1
                "${if (uno) "${sinMedir[0].first} no tiene" else "${sinMedir.size} ríos vigilados no tienen"} medición reciente de ANA: " +
                    "no se puede decir si tiene${if (uno) "" else "n"} señales."
            }
            else -> "Ningún río vigilado tiene señales ahora."
        }
        return (listOf(base) + fallas.filter { it.isNotBlank() && it != base }).joinToString(" ")
    }

    /** "del río Mashcón", "de la quebrada Ingenio" (dentro de una frase). */
    fun delNombre(nombre: String): String {
        val el = Semaforo.elRio(nombre)
        return if (el.startsWith("el ")) "del ${el.removePrefix("el ")}" else "de $el"
    }

    /**
     * La nota de la capa Zonas cuando no se pudo leer el rio vigilado o sus avisos de SENAMHI: "No se pudo leer el río
     * Mashcón: no se puede decir si sus zonas tienen señales." (sin rios, el Mashcon: el unico vigilado hoy).
     */
    fun notaSinLeer(nombres: List<String> = emptyList()): String = when (nombres.size) {
        0 -> "No se pudo leer el río Mashcón: no se puede decir si sus zonas tienen señales."
        1 -> "No se pudo leer ${Semaforo.elRio(nombres[0])}: no se puede decir si sus zonas tienen señales."
        else -> "No se pudieron leer ${nombres.size} ríos vigilados: no se puede decir si sus zonas tienen señales."
    }

    /**
     * La frase corta de la zona de un rio vigilado con senales (la web: lib/zonaRio.js fraseCorta, sin la accion): "Río
     * Mashcón: pasó su nivel de alerta (ANA).", de una medicion vieja "Río Mashcón: pasó su nivel de alerta en su última
     * medición de ANA (16 dic 14:00).", "Río Mashcón: aviso hidrológico naranja de SENAMHI." o, por la lluvia, "Río Mashcón:
     * tranquilo, pero hay aviso de SENAMHI por lluvia fuerte sobre su cuenca." ("tranquilo" solo con una medicion al dia).
     * La lectura que confirmaron telefonos con la app lo dice: "... (ANA, desde teléfonos con la app SIFEC).".
     */
    private fun fraseCortaZona(nombre: String, z: EstadoZona, ahoraMs: Long): String {
        val principal = z.senales.firstOrNull()
            ?: return "$nombre: ${if (z.medicionAlDia) "sin señales de crecida ahora" else "sin medición reciente de ANA"}."
        val nivel = principal.nivel
        val que = when (principal.clave) {
            "ana" -> {
                val desde = z.lecturaMs?.takeIf { !z.medicionAlDia }
                if (desde != null) {
                    val paso = when (nivel) {
                        NivelZona.EMERGENCIA -> "pasó su nivel de emergencia"
                        NivelZona.ALERTA -> "pasó su nivel de alerta"
                        else -> "estaba cerca de su nivel de alerta"
                    }
                    "$paso en su última medición de ANA (${Tiempo.horaPeru(desde, ahoraMs)})${FuenteTelefonos.yDesde(principal.telefonos)}"
                } else {
                    val paso = when (nivel) {
                        NivelZona.EMERGENCIA -> "pasó su nivel de emergencia"
                        NivelZona.ALERTA -> "pasó su nivel de alerta"
                        else -> "cerca de su nivel de alerta"
                    }
                    "$paso (${FuenteTelefonos.fuente(principal.telefonos)})"
                }
            }
            "hidro" -> {
                val color = principal.color ?: when (nivel) {
                    NivelZona.EMERGENCIA -> "rojo"
                    NivelZona.ALERTA -> "naranja"
                    else -> "amarillo"
                }
                "aviso hidrológico $color de SENAMHI${if (principal.indeterminado) " ($NO_INDICA)" else ""}"
            }
            else -> {
                // la lluvia: un aviso (pronostico) no dice que "llueve fuerte"; la medida, si. "Tranquilo" solo con una medicion
                // de ANA al dia que lo diga (una vieja no prueba calma)
                val t = z.t
                val tranquilo = z.medicionAlDia && t != null && !t.bajo && t.estado == EstadoCauce.NORMAL
                if (principal.clave == "lluvia_medida") "${if (tranquilo) "tranquilo, pero llovió" else "llovió"} fuerte en su cuenca"
                else "${if (tranquilo) "tranquilo, pero hay" else "hay"} aviso de SENAMHI por lluvia fuerte sobre su cuenca"
            }
        }
        return "$nombre: $que."
    }

    /**
     * La nota de la capa Zonas por los rios del pais, con lo que hay en la vista de ahora (lib/cauces.js notaZonasPais): se
     * vuelve a armar tras cada movimiento y cada respuesta. "" si no hay nada que decir.
     */
    fun notaZonasPais(v: VistaZonas): String {
        val partes = mutableListOf<String>()
        val nombres = v.aLaVista.map { it.nombre }.filter { it.isNotBlank() }.distinct()
        val n = nombres.size
        val rios = if (n == 1) "1 río" else "$n ríos"
        val leerOtras = "no se pudieron leer las zonas de otros ríos de esta parte del mapa: se vuelven a pedir al mover el mapa"
        if (v.zoom < ZONAS_DESDE) {
            partes += "Las zonas estimadas de los ríos se ven al acercar el mapa"
        } else if (n > 0 && v.zoom < ZONAS_SE_VEN_DESDE) {
            partes += "En esta parte del mapa hay zonas estimadas con el relieve de $rios (${lista(nombres, 3)}): se ven al acercar el mapa"
            if (v.fallo) partes += leerOtras
        } else if (n > 0) {
            fun deTono(f: (RioALaVista) -> Boolean) = v.aLaVista.filter(f).map { it.nombre }.filter { it.isNotBlank() }.distinct()
            // un rio puede tener a la vista pedazos en azul por SENAMHI y pedazos en gris (lejos de la estacion): van aparte
            val grises0 = deTono { it.tono == TonoZona.SIN_DATO }
            val porSenamhi0 = deTono { it.tono == TonoZona.SIN_SENALES && it.senamhi }
            val mixtos = grises0.filter { it in porSenamhi0 }
            val grises = grises0.filter { it !in mixtos }
            val porSenamhi = porSenamhi0.filter { it !in mixtos }
            fun crecido(k: Int) = if (k == 1) "está crecido" else "están crecidos"
            val base = "Zonas estimadas con el relieve de $rios a la vista"
            val senamhiTxt = "en azul por la hidrometría de SENAMHI (nivel normal)"
            fun mixtoTxt(k: Int) = "en azul cerca de una estación de SENAMHI en nivel normal y en gris más lejos de ella: no sabemos si ${crecido(k)}"
            when {
                grises0.isEmpty() && porSenamhi0.isEmpty() -> partes += "$base: ${lista(nombres, 3)}"
                grises.size == n -> partes += "$base (${lista(nombres, 3)}), en gris: no sabemos si ${crecido(n)}"
                porSenamhi.size == n -> partes += "$base (${lista(nombres, 3)}), $senamhiTxt"
                mixtos.size == n -> partes += "$base (${lista(nombres, 3)}), ${mixtoTxt(n)}"
                else -> {
                    partes += "$base (${lista(nombres, 3)})"
                    if (grises.isNotEmpty()) partes += "en gris las de ${lista(grises, 3)}: no sabemos si ${crecido(grises.size)}"
                    if (porSenamhi.isNotEmpty()) partes += "$senamhiTxt, las de ${lista(porSenamhi, 3)}"
                    if (mixtos.isNotEmpty()) partes += "las de ${lista(mixtos, 3)}, ${mixtoTxt(mixtos.size)}"
                }
            }
            if (v.fallo) partes += leerOtras
        } else if (v.fallo) {
            partes += "No se pudieron leer las zonas de los ríos de esta parte del mapa: se vuelven a pedir al mover el mapa"
        } else if (v.otras && v.zoom < ZONAS_SE_VEN_DESDE) {
            // las del Mashcon a la vista, todavia escondidas por el zoom
            partes += "Las zonas estimadas de los ríos se ven al acercar el mapa"
        } else if (!v.buscando && !v.otras) {
            partes += if (v.sinZonas) "Los ríos a la vista no tienen zonas estimadas" else "En esta parte del mapa no hay zonas estimadas de los ríos"
        }
        return if (partes.isEmpty()) "" else partes.joinToString("; ") + "."
    }

    /**
     * Una cifra con coma decimal y hasta `max` decimales, sin ceros de mas, con punto de miles desde 10 000 (lib/formato.js
     * cifra, formato "es"): cifra(5.398, 1) = "5,4"; cifra(0.13) = "0,13"; cifra(12345.6, 1) = "12.345,6". Redondea como
     * la web: cifra(1.005) = "1,01" y cifra(2.675) = "2,68" (ver [formatear]).
     */
    fun cifra(v: Double, max: Int = 2): String = formatear(v, 0, max)

    /**
     * Un numero con `d` decimales siempre (lib/formato.js num): numFijo(2.5, 2) = "2,50"; numFijo(45.67, 1) = "45,7";
     * numFijo(12345.6, 0) = "12.346". El mismo redondeo y los mismos miles que [cifra].
     */
    fun numFijo(v: Double, d: Int): String = formatear(v, d, d)

    /**
     * Intl.NumberFormat("es") con entre `min` y `max` decimales, como lib/formato.js. Intl redondea el numero que se
     * escribe, no su valor binario exacto: BigDecimal.valueOf parte del numero corto (Double.toString: 1.005 es "1.005",
     * mientras BigDecimal(1.005) es 1,00499... y daba "1") y HALF_UP lleva la mitad lejos del cero, como Intl (halfExpand),
     * tambien en los negativos. El punto de miles va desde 5 cifras enteras (es no agrupa 1234) y un negativo que
     * redondea a cero conserva su signo ("-0", como la web). "—" si no es un numero.
     */
    private fun formatear(v: Double, min: Int, max: Int): String {
        if (!v.isFinite()) return "—"
        val texto = java.math.BigDecimal.valueOf(v).setScale(max, java.math.RoundingMode.HALF_UP).abs().toPlainString()
        val entero = texto.substringBefore('.')
        val decimales = texto.substringAfter('.', "").trimEnd('0').padEnd(min, '0')
        val miles = if (entero.length >= 5) entero.reversed().chunked(3).joinToString(".").reversed() else entero
        return (if (Math.copySign(1.0, v) < 0) "-" else "") + miles + (if (decimales.isNotEmpty()) ",$decimales" else "")
    }

    /** El area de una zona para su hoja: "5,4 km²"; un pedazo chico, "menos de 0,1 km²" (nunca "0 km²"); null sin area. */
    fun textoArea(km2: Double?): String? = when {
        km2 == null || !km2.isFinite() -> null
        km2 < 0.1 -> "menos de 0,1 km²"
        else -> "${cifra(km2, 1)} km²"
    }

    /**
     * Area aproximada en km² de poligonos (anillos de Coord, el primero el borde y los demas huecos): proyeccion plana
     * alrededor de la latitud media de cada anillo, de sobra para pedazos de pocos km (lib/geo.js areaKm2).
     */
    fun areaKm2(poligonos: List<List<List<Coord>>>): Double {
        var total = 0.0
        for (anillos in poligonos) anillos.forEachIndexed { i, anillo -> total += (if (i == 0) 1 else -1) * areaAnillo(anillo) }
        return maxOf(0.0, total)
    }

    private fun areaAnillo(anillo: List<Coord>): Double {
        if (anillo.isEmpty()) return 0.0
        val kx = 111.32 * kotlin.math.cos(Math.toRadians(anillo.sumOf { it.lat } / anillo.size))
        val ky = 110.574
        var doble = 0.0
        var j = anillo.size - 1
        for (i in anillo.indices) {
            doble += anillo[j].lon * kx * anillo[i].lat * ky - anillo[i].lon * kx * anillo[j].lat * ky
            j = i
        }
        return kotlin.math.abs(doble) / 2
    }

    /** Las partes de una zona con la caja de su borde, para saber rapido si se ve en la vista (lib/cauces.js partesZona). */
    fun partesZona(poligonos: List<List<List<Coord>>>): List<ParteZona> = poligonos.mapNotNull { anillos ->
        val borde = anillos.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        GeoJson.cajaDe(borde.asSequence())?.let { ParteZona(anillos, it) }
    }

    /**
     * Si algo de una zona se ve en la vista (lib/cauces.js zonaEnVista): un vertice de su borde cae en la vista, o la vista
     * entera cae dentro de ella (su centro, dentro del poligono y fuera de sus huecos). Que la caja de la zona toque la vista
     * no alcanza: la de un tramo largo cubre pueblos por donde la zona no pasa.
     */
    fun zonaEnVista(partes: List<ParteZona>, vista: Caja?): Boolean {
        if (vista == null) return false
        val cx = (vista.oeste + vista.este) / 2
        val cy = (vista.sur + vista.norte) / 2
        for (p in partes) {
            if (!GeoJson.cajasSeCruzan(p.caja, vista)) continue
            for (anillo in p.anillos) for (c in anillo) {
                if (c.lon >= vista.oeste && c.lon <= vista.este && c.lat >= vista.sur && c.lat <= vista.norte) return true
            }
            var dentro = false
            for (anillo in p.anillos) if (dentroDeAnillo(cx, cy, anillo)) dentro = !dentro
            if (dentro) return true
        }
        return false
    }

    /** Par-impar sobre un anillo (lib/geo.js dentroDeAnillo). */
    private fun dentroDeAnillo(lon: Double, lat: Double, anillo: List<Coord>): Boolean {
        var dentro = false
        var j = anillo.size - 1
        for (i in anillo.indices) {
            val a = anillo[i]
            val b = anillo[j]
            if ((a.lat > lat) != (b.lat > lat) && lon < (b.lon - a.lon) * (lat - a.lat) / (b.lat - a.lat) + a.lon) dentro = !dentro
            j = i
        }
        return dentro
    }

    /**
     * Los pedazos de una zona por lo que dice la hidrometria de SENAMHI en cada uno (zonasRio.js partirPorSenamhi):
     * `senamhiEn` en el centro de la caja de cada poligono. Un pedazo cerca de una estacion en normal va en azul y uno lejos,
     * en gris, aunque sean de la misma zona. Con un solo resultado la zona queda entera (con su propia area).
     */
    fun partirPorSenamhi(poligonos: List<List<List<Coord>>>, senamhiEn: (Coord) -> HidroSenamhi.DeZona?): List<PiezaZona> {
        val porClave = LinkedHashMap<HidroSenamhi.DeZona?, MutableList<List<List<Coord>>>>()
        for (p in partesZona(poligonos)) {
            val centro = Coord((p.caja.sur + p.caja.norte) / 2, (p.caja.oeste + p.caja.este) / 2)
            porClave.getOrPut(senamhiEn(centro)) { mutableListOf() } += p.anillos
        }
        if (porClave.size <= 1) return listOf(PiezaZona(poligonos, porClave.keys.firstOrNull(), false))
        return porClave.map { (senamhi, pols) -> PiezaZona(pols, senamhi, true) }
    }

    /**
     * La hoja de una zona estimada de un rio del pais (zonasRio.js popupZonaPais): en gris, por que no tiene color
     * (lineasGris), nunca "sin señales" ni "normal"; en azul por SENAMHI, eso con su estacion y su hora; si no, la senal que
     * manda o que hoy el rio no tiene senales. Despues, de donde sale la estimacion (su limite va solo en "Cómo se lee esto",
     * PARRAFO_ZONAS, como en la web).
     */
    fun hojaZonaPais(
        subtipo: String,
        nombreRio: String,
        departamento: String?,
        areaKm2: Double?,
        metodo: String?,
        fuente: String?,
        licencia: String?,
        nota: String?,
        atribucion: String?,
        est: EstadoRio?,
        estaciones: EstacionesTrazo?,
        senamhi: HidroSenamhi.DeZona?,
        corteLargo: Boolean = false,
        anaUltimaMs: Long? = null,
        ahoraMs: Long = System.currentTimeMillis(),
    ): HojaZonaTextos {
        val titulo = "${if (subtipo == "bajo_2m") "Zona baja junto al río" else "Zona algo más alta"} · ${minuscula(nombreRio)}"
        val area = textoArea(areaKm2)
        val depto = departamento?.takeIf { it.isNotBlank() }
        val estimacion = listOfNotNull(
            METODO_ZONA + (metodo?.takeIf { it.isNotBlank() }?.let { " Método: $it." } ?: ""),
            fuente?.takeIf { it.isNotBlank() }?.let { f -> "Relieve: $f${licencia?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""}." },
            nota?.takeIf { it.isNotBlank() },
            atribucion?.takeIf { it.isNotBlank() },
            INDECI,
        )
        val zona = est?.zona
        val resumen = QUE_ES[subtipo]
        if (tonoZona(zona, senamhi) == TonoZona.SIN_DATO) {
            val gris = lineasGris(estaciones, zona, est?.peor, corteLargo, anaUltimaMs, senamhi, ahoraMs)
            return HojaZonaTextos(titulo, listOfNotNull(gris.motivo.etiqueta, area, depto), resumen, notas = gris.lineas, estimacion = estimacion, url = gris.url)
        }
        val azul = if (azulPorSenamhi(zona, senamhi)) lineaSenamhiAzul(estaciones, zona, est?.peor, senamhi) else null
        if (azul != null) {
            return HojaZonaTextos(titulo, listOfNotNull(NivelZona.SIN_SENALES.titulo, azul.etiqueta, area, depto), resumen, notas = listOf(azul.texto), estimacion = estimacion)
        }
        // el aviso que pinta el rio: de crecida o uno que no dice si es crecida o descenso (este, con eso dicho)
        val aviso = if (est?.cauce?.porAviso == true) est.cauce.aviso else null
        val senales = zona?.senales.orEmpty()
        val principal = senales.firstOrNull()
        val accion = when (zona?.nivel) {
            NivelZona.EMERGENCIA -> ACCION_EMERGENCIA
            NivelZona.ALERTA -> ACCION_ALERTA
            else -> null
        }
        val t = est?.t
        val peor = est?.peor
        val meta = listOfNotNull(
            tituloZona(zona),
            if (aviso != null) "aviso hidrológico ${est?.cauce?.color} (SENAMHI${if (est?.cauce?.indeterminado == true) "; $NO_INDICA" else ""})"
            else t?.let { "${it.etiqueta} (ANA${peor?.let { p -> ", ${p.estacion}" } ?: ""}${FuenteTelefonos.yDesde(FuenteTelefonos.es(peor))})" },
            area,
            depto,
        )
        // con dos avisos hidrologicos el que manda es la senal (el que pinta el rio) y el otro, su mencion (estadoZona
        // otroHidro), va despues: ninguno se calla
        val otroHidro = zona?.otroHidro?.takeIf { principal?.clave == "hidro" }
        val notas = listOfNotNull(
            principal?.let { "${it.titulo}. ${it.texto}" } ?: "Hoy el río no tiene señales de crecida: la zona sigue siendo una zona que podría inundarse.",
            otroHidro?.texto,
            accion,
        )
        return HojaZonaTextos(titulo, meta, resumen, notas = notas, estimacion = estimacion, url = aviso?.url)
    }

    /**
     * La hoja de una zona del rio vigilado (map/popups.js popupZonaRio): el nivel con el cuadrito del tono de la zona; sin
     * senales, por que (porQue: en gris el motivo y lo que diga SENAMHI; en azul por SENAMHI, eso; con una medicion de ANA
     * que vale, como estaba el rio); las menciones (en gris, la de su estacion con la fecha de su ultima lectura), la
     * aclaracion y la firma (el limite de la estimacion va solo en "Cómo se lee esto", PARRAFO_ZONAS, como en la web).
     */
    fun hojaZonaRio(
        nombre: String?,
        texto: String?,
        tipo: String,
        nombreRio: String,
        departamento: String?,
        atribucion: String?,
        fuenteUrl: String?,
        estado: EstadoZona,
        caudal: CaudalActual?,
        senamhi: HidroSenamhi.DeZona?,
        ahoraMs: Long = System.currentTimeMillis(),
    ): HojaZonaTextos {
        val tono = tonoZona(estado, senamhi)
        val porSenamhi = azulPorSenamhi(estado, senamhi)
        val accion = when (estado.nivel) {
            NivelZona.EMERGENCIA -> ACCION_EMERGENCIA
            NivelZona.ALERTA -> ACCION_ALERTA
            else -> null
        }
        val titulo = if (nombre.isNullOrBlank()) "Zona que podría afectar el ${minuscula(nombreRio)}" else "$nombre · ${minuscula(nombreRio)}"
        // sin senales y sin medicion, el porque ya dice que ANA no tiene medicion; en gris queda la de su estacion si trae
        // la fecha de su ultima lectura ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.")
        val menciones = estado.menciones.filter {
            estado.senales.isNotEmpty() || it != estado.sinAna || (tono == TonoZona.SIN_DATO && estado.sinAnaDesdeMs != null)
        }
        // en gris con una medicion sin nivel de alerta, tituloZona diria "Sin señales ahora"
        val nombreNivel = when {
            porSenamhi -> NivelZona.SIN_SENALES.titulo
            tono == TonoZona.SIN_DATO && estado.medicionAlDia -> motivoGris(null, estado, caudal).etiqueta
            else -> tituloZona(estado)
        }
        // "naranja o rojo" y no "lluvia fuerte": con un aviso amarillo en curso la hoja tambien dice "Hay un aviso amarillo de
        // SENAMHI por lluvias sobre la cuenca" (y SENAMHI suele anunciar ahi lluvia "de moderada a fuerte"); "rige" deja
        // fuera el que empieza despues, que va aparte ("Desde el ... rige un aviso naranja ...")
        val sinLluvia = "No rige ningún aviso naranja o rojo por lluvias en su cuenca."
        val porQue: String? = when {
            estado.senales.isNotEmpty() -> null
            tono == TonoZona.SIN_DATO -> "${motivoGris(null, estado, caudal).texto}${lineaSenamhiGris(senamhi)?.let { " $it" } ?: ""} $sinLluvia"
            porSenamhi -> lineaSenamhiAzul(null, estado, caudal, senamhi)?.let { "${it.texto} $sinLluvia" }
            caudal?.valor != null -> {
                val t = estado.t
                val cuando = cuandoLectura(caudal, Tiempo.hoyPeru(ahoraMs))?.takeIf { it.isNotEmpty() }
                // la que confirmaron telefonos con la app lo dice: "(2,5 m³/s, hoy 10:00, desde teléfonos con la app SIFEC)"
                val medida = "${cifra(caudal.valor, 2)} ${unidadRio(caudal.unidad)}".trim() + (cuando?.let { ", $it" } ?: "") +
                    FuenteTelefonos.yDesde(FuenteTelefonos.es(caudal))
                if (t != null && !t.bajo && t.estado == EstadoCauce.NORMAL) {
                    "El río estaba tranquilo en la última medición de ANA ($medida) y no rige ningún aviso naranja o rojo por lluvias en su cuenca."
                } else {
                    "En la última medición de ANA el río llevaba $medida, sin señales de crecida, y no rige ningún aviso naranja o rojo por lluvias en su cuenca."
                }
            }
            else -> null
        }
        val estimacion = listOfNotNull(
            "${ACLARA_ZONA[tipo] ?: ACLARA_ZONA.getValue("estimada")} $INDECI",
            atribucion?.takeIf { it.isNotBlank() },
        )
        val url = listOf(estado.avisoHidro?.url, estado.hidro?.aviso?.url, estado.senales.firstNotNullOfOrNull { it.url }, estado.urlMencion)
            .firstOrNull { !it.isNullOrBlank() }
        return HojaZonaTextos(
            titulo = titulo,
            meta = listOfNotNull(departamento?.takeIf { it.isNotBlank() }, INSIGNIA_ZONA[tipo]),
            resumen = texto?.takeIf { it.isNotBlank() },
            notas = listOfNotNull(porQue),
            estimacion = estimacion,
            url = url,
            nivel = nombreNivel,
            accion = accion,
            porQue = estado.senales,
            menciones = menciones,
            fuenteUrl = fuenteUrl,
        )
    }
}
