package pe.simpac.app.dominio

import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LluviaCuenca
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioVigiladoMapa
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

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

/** Una senal de la zona de un rio con su nivel y su explicacion. */
data class SenalZona(val clave: String, val nivel: NivelZona, val titulo: String, val texto: String, val url: String? = null)

/**
 * Resultado de estadoZona: nivel de la zona, senales ordenadas (la mas alta primero), menciones y el aviso
 * hidrologico de crecida que manda (`avisoHidro`, el que colorea el cauce). `hidro` es el aviso hidrologico
 * vigente que cuenta para la zona, de crecida o con sentido indeterminado (Cauces.hidroVigente).
 * `medicionAlDia`: la estacion de ANA tiene una medicion de las ultimas 30 h; sin ella "sin senales" no es
 * calma (Nivel.deZona). `lecturaMs`: cuando se midio la lectura de ANA (null sin lectura o sin fecha).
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
)

/**
 * El aviso hidrologico de SENAMHI que cuenta para un rio (Cauces.hidroVigente) y con que nivel de zona.
 * `indeterminado`: SENAMHI no dice si es crecida o descenso (titulos "SITUACIÓN ACTUAL DEL NIVEL ..." sin
 * detalle leido): un naranja o rojo asi deja la zona en "atentos", nunca en alerta ni emergencia, y no
 * colorea el cauce; pero no desaparece.
 */
data class HidroVigente(val aviso: AvisoHidro, val nivel: NivelZona, val indeterminado: Boolean)

/** Una lectura de ANA con su distancia al origen (GPS o ciudad elegida), en km. */
data class LecturaCercana(val lectura: CaudalActual, val km: Double)

/** Estado que muestran el cauce y el disco: el de ANA o, si es mas alto, el del aviso hidrologico. */
data class EstadoCauceRio(val estado: EstadoCauce, val porAviso: Boolean, val color: String?)

/** Estado de un rio del pais con trazo (lib/cauces.js estadoRio). */
data class EstadoRio(val peor: CaudalActual?, val t: TextoRio?, val zona: EstadoZona, val cauce: EstadoCauceRio)

/** Un rio del pais emparejado con sus lecturas de ANA. */
data class RioConLecturas(val fila: RioCauceMapa, val lecturas: List<CaudalActual>)

data class Emparejados(val rios: List<RioConLecturas>, val sinTrazo: List<CaudalActual>)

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

    private val formato = DecimalFormat("#,##0.##", DecimalFormatSymbols(Locale.US))

    /** "938.54", "0.13", "8,130.38" (como toLocaleString("es-PE") en la web). */
    fun num(v: Double?): String = if (v == null) "" else formato.format(v)

    fun sinTildes(s: String?): String = Departamentos.sinTildes(s ?: "").lowercase().trim()

    fun colorAviso(nivel: Int?): String? = COLOR[nivel]

    private fun distancia(metros: Double): String =
        if (metros < 1) "${Math.round(metros * 100)} cm" else "${num(metros)} m"

    /** Puerto de lib/lenguaje.js textoRio: estado (color), etiqueta y frase de una estacion de ANA. */
    fun textoRio(c: CaudalActual): TextoRio {
        val esCaudal = c.unidad == "m³/s" || c.unidad == "m3/s"
        val que = if (c.rio == "Titicaca") "Lago" else "Río"
        val titulo = if (!c.rio.isNullOrBlank()) "$que ${c.rio} (${c.estacion})" else c.estacion
        val medida = c.valor?.let { "${num(it)} ${c.unidad ?: ""}".trim() }
        val tendencia = TENDENCIA[c.tendencia]
        val va = if (tendencia != null) " Está $tendencia." else ""
        val ua = c.umbral_alerta
        val ue = c.umbral_emergencia
        val unidad = c.unidad ?: ""
        fun base(estado: EstadoCauce, etiqueta: String, frase: String, bajo: Boolean = false, accion: String? = null) =
            TextoRio(titulo, estado, etiqueta, frase, bajo, accion, ua, ue, esCaudal)

        if (c.valor == null) return base(EstadoCauce.SD, "Sin medición", "ANA no tiene una medición reciente de esta estación.")
        if (ua == null) return base(EstadoCauce.SD, EstadoCauce.SD.etiqueta, "ANA no publica un nivel de alerta para esta estación. Medida: $medida.$va")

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
        if (ue != null && c.valor >= ue) return base(EstadoCauce.EMERGENCIA, EstadoCauce.EMERGENCIA.etiqueta, "Pasó su nivel de emergencia (${num(ue)} $unidad). Lleva $medida.$va", accion = ACCION_EMERGENCIA)
        if (c.valor >= ua) return base(EstadoCauce.ALERTA, EstadoCauce.ALERTA.etiqueta, "Pasó su nivel de alerta (${num(ua)} $unidad). Lleva $medida.$va", accion = ACCION_ALERTA)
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

    /** "hoy 20:00 (ANA)" / "4 nov 20:00 (ANA)": cuando se midio. */
    fun lecturaRio(c: CaudalActual, hoy: java.time.LocalDate = Tiempo.hoyPeru()): String? {
        val fecha = c.fecha ?: return null
        val dia = try {
            val f = java.time.LocalDate.parse(fecha.take(10))
            when (f.toEpochDay() - hoy.toEpochDay()) {
                0L -> "hoy"
                -1L -> "ayer"
                else -> Tiempo.fechaLarga(fecha).substringBeforeLast(' ')
            }
        } catch (_: Exception) { fecha }
        return "$dia ${c.hora ?: ""} (ANA)".replace("  ", " ")
    }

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
     * (la web: lenguaje.js sinDatosEstacion).
     */
    fun sinDatosEstacion(estacion: String, ultimaMs: Long?, ahoraMs: Long): String =
        "Estación $estacion (ANA): ${ultimaMs?.let { "sin datos ${Tiempo.desdeLectura(it, ahoraMs)}" } ?: "sin medición reciente"}."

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
        return "En ${o.lectura.estacion} (a ${Geo.distanciaTexto(o.km)}) $rio está en $estado (ANA)."
    }

    // ---- zona y cauce (lib/zonaRio.js) ----

    private fun vencido(fin: String?, ahoraMs: Long): Boolean {
        val ms = Tiempo.parsearMs(fin) ?: return false
        return ms <= ahoraMs
    }

    /**
     * El aviso hidrologico de SENAMHI que cuenta para el rio, con una sola regla para Inicio (Rios.resumir) y el
     * mapa (estadoZona): vigente (sin `fin` o con `fin` por venir), con nivel 2 a 4 y que no sea de descenso
     * (vaciante). De crecida: amarillo "atentos", naranja "alerta", rojo "emergencia". Con sentido
     * indeterminado (o sin sentido): un naranja o rojo deja "atentos" (no se sabe si es crecida, pero no se
     * calla) y un amarillo no cuenta. Manda el de nivel de zona mas alto; a igual nivel, el de color mas alto
     * (un rojo indeterminado antes que un amarillo de crecida: los dos dejan "atentos"); a igual color, el de crecida.
     */
    fun hidroVigente(avisos: List<AvisoHidro>, ahoraMs: Long = System.currentTimeMillis()): HidroVigente? =
        avisos.asSequence()
            .filter { it.sentido != "descenso" && DE_AVISO.containsKey(it.nivel) && !vencido(it.fin, ahoraMs) }
            .mapNotNull { a ->
                if (a.sentido == "crecida") HidroVigente(a, DE_AVISO.getValue(a.nivel!!), false)
                else if (a.nivel!! >= 3) HidroVigente(a, NivelZona.ATENTOS, true)
                else null
            }
            .sortedWith(
                compareByDescending<HidroVigente> { it.nivel.orden }
                    .thenByDescending { it.aviso.nivel ?: 0 }
                    .thenBy { if (it.indeterminado) 1 else 0 }
            )
            .firstOrNull()

    /** "Aviso N.º 1645, vigente hasta el 15 oct, 23:59. La estación registró 111.84 m.s.n.m." */
    private fun textoAvisoHidro(h: AvisoHidro): String {
        val valor = h.valor?.let { " La estación registró ${num(it)} ${if (h.unidad == "m3/s") "m³/s" else h.unidad ?: ""}." } ?: ""
        val hasta = Tiempo.parsearMs(h.fin)?.let { ", vigente hasta el ${Tiempo.horaCorta(it)}" } ?: ""
        return "Aviso N.º ${h.numero ?: "?"}$hasta.$valor"
    }

    /**
     * Nivel de la zona de un rio = la mas alta de sus senales: ANA (crecida), aviso hidrologico de
     * SENAMHI (hidroVigente: de crecida con su nivel; naranja o rojo de sentido indeterminado, "atentos"),
     * aviso de lluvias naranja o rojo en curso sobre la cuenca (deja "atentos") y lluvia medida sobre la
     * referencia (tambien "atentos"). Una medicion de ANA de mas de 30 h no cuenta como calma
     * (medicionAlDia = false y una mencion con su hora); su alerta si se dice, con la hora.
     * `corteLargo`: un corte largo de ANA (Salud.anaEnCorteLargo): la mencion nombra la estacion con la fecha de su
     * propia ultima lectura ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00."; la del pais la dice la nota del
     * corte, una vez); `estacion`, la del rio cuando no hay fila de caudal_actual (la web: zonaRio.js estadoZona).
     * `ventanaMs`: cuanto vale una medicion (30 h; con ANA atrasada, 3 h, como la zona: zonaAhora.js calcularZona).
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
    ): EstadoZona {
        val senales = mutableListOf<SenalZona>()
        val menciones = mutableListOf<String>()
        val t = caudal?.let { textoRio(it) }
        val unidad = caudal?.unidad ?: ""
        val lecturaMs = caudal?.let { lecturaMs(it) }
        val alDia = caudal != null && medicionAlDia(caudal, ahoraMs, ventanaMs)

        // 1. ANA (crecida; un rio muy bajo no se desborda). Una medicion de mas de 30 h no prueba calma, pero su
        //    alerta se sigue diciendo con su hora: es lo ultimo que se sabe del rio.
        if (t != null && !t.bajo && caudal != null) {
            val medida = caudal.valor?.let { "${num(it)} $unidad" }
            val cuando = if (!alDia && lecturaMs != null) " Es su última medición, del ${Tiempo.horaCorta(lecturaMs)}." else ""
            when (t.estado) {
                EstadoCauce.EMERGENCIA -> senales += SenalZona("ana", NivelZona.EMERGENCIA, "El río pasó su nivel de emergencia (ANA)", "Lleva $medida; su nivel de emergencia es ${num(t.ue)} $unidad.$cuando")
                EstadoCauce.ALERTA -> senales += SenalZona("ana", NivelZona.ALERTA, "El río pasó su nivel de alerta (ANA)", "Lleva $medida; su nivel de alerta es ${num(t.ua)} $unidad.$cuando")
                EstadoCauce.ATENTO -> senales += SenalZona("ana", NivelZona.ATENTOS, "El río está cerca de su nivel de alerta", "${t.frase} “Cerca” es un criterio de SIFEC, no un aviso de ANA.$cuando")
                else -> {}
            }
        }
        // en un corte largo, la estacion con la fecha de su propia ultima lectura; si no, lo que falta sin culpar a nadie
        val deEstacion = if (corteLargo) caudal?.estacion?.takeIf { it.isNotBlank() } ?: estacion?.takeIf { it.isNotBlank() } else null
        when {
            caudal == null || caudal.valor == null ->
                menciones += if (deEstacion != null) sinDatosEstacion(deEstacion, null, ahoraMs) else "ANA no tiene una medición reciente de la estación de este río."
            !alDia && lecturaMs != null ->
                menciones += if (deEstacion != null) sinDatosEstacion(deEstacion, lecturaMs, ahoraMs)
                else "ANA no tiene una medición reciente de la estación de este río: la última es ${Tiempo.deCuando(lecturaMs, ahoraMs)}."
            !alDia -> menciones += "ANA no dice cuándo midió la estación de este río."
        }

        // 2. avisos hidrologicos de SENAMHI vigentes (hidroVigente: la misma regla que Inicio). El de crecida con su
        //    nivel; uno naranja o rojo de sentido indeterminado deja "atentos" y se dice aparte si es de color mas alto
        //    que el de crecida (nunca se calla un naranja o un rojo)
        val vigente = hidroVigente(avisosHidro, ahoraMs)
        val crecida = hidroVigente(avisosHidro.filter { it.sentido == "crecida" }, ahoraMs)
        val indeterminado = hidroVigente(avisosHidro.filter { it.sentido != "crecida" }, ahoraMs)
            ?.takeIf { i -> crecida == null || (i.aviso.nivel ?: 0) > (crecida.aviso.nivel ?: 0) }
        if (crecida != null) {
            val h = crecida.aviso
            senales += SenalZona("hidro", crecida.nivel, "Aviso hidrológico ${COLOR[h.nivel]} de SENAMHI para el río", textoAvisoHidro(h), h.url)
        }
        if (indeterminado != null) {
            val h = indeterminado.aviso
            val color = COLOR[h.nivel]
            senales += SenalZona(
                "hidro_indeterminado", indeterminado.nivel, "Aviso hidrológico $color de SENAMHI para el río",
                "SENAMHI emitió un aviso hidrológico $color para el río; no indica si es crecida o descenso. ${textoAvisoHidro(h)}", h.url,
            )
        }
        vigente?.aviso?.visto_en?.let { Tiempo.parsearMs(it) }?.let { visto ->
            if (ahoraMs - visto > 3 * 3_600_000L) {
                menciones += "La web de SENAMHI no responde desde el ${Tiempo.horaCorta(visto)}: este es su último aviso conocido para el río."
            }
        }
        // el que colorea el cauce y manda en la hoja: solo el de crecida
        val hidro = crecida?.aviso
        val sinNivel = avisosHidro.firstOrNull { it.sentido == "crecida" && it.nivel == null && !vencido(it.fin, ahoraMs) }
        if (sinNivel != null && vigente == null) menciones += "SENAMHI publicó un aviso hidrológico para el río (N.º ${sinNivel.numero ?: "?"}) sin indicar su nivel."
        val amarilloIndeterminado = avisosHidro.firstOrNull { it.sentido != "crecida" && it.sentido != "descenso" && it.nivel == 2 && !vencido(it.fin, ahoraMs) }
        if (amarilloIndeterminado != null && vigente == null) {
            menciones += "SENAMHI emitió un aviso hidrológico amarillo para el río (N.º ${amarilloIndeterminado.numero ?: "?"}); no indica si es crecida o descenso."
        }

        // 3. avisos de lluvia sobre la cuenca
        val fuerteHoy = avisosLluvia.filter { it.en_curso && (it.nivel ?: 0) >= 3 }.maxByOrNull { it.nivel ?: 0 }
        if (fuerteHoy != null) {
            val hasta = Tiempo.parsearMs(fuerteHoy.fin)?.let { "Vigente hasta el ${Tiempo.horaCorta(it)}." } ?: "Vigente hoy."
            senales += SenalZona("aviso_lluvia", NivelZona.ATENTOS, "Aviso ${COLOR[fuerteHoy.nivel]} de SENAMHI por lluvias sobre la cuenca", hasta, fuerteHoy.url)
        }
        val manana = avisosLluvia.filter { !it.en_curso && (it.nivel ?: 0) >= 3 }.maxByOrNull { it.nivel ?: 0 }
        if (manana != null) {
            val desde = Tiempo.parsearMs(manana.inicio)?.let { Tiempo.horaCorta(it) } ?: "mañana"
            menciones += "Desde el $desde rige un aviso ${COLOR[manana.nivel]} de SENAMHI por lluvias sobre la cuenca."
        }
        if (fuerteHoy == null && avisosLluvia.any { it.en_curso && it.nivel == 2 }) menciones += "Hay un aviso amarillo de SENAMHI por lluvias sobre la cuenca."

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
        return EstadoZona(nivel, t, senales, menciones, hidro, vigente, alDia, lecturaMs)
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
     * Estado del cauce y el disco: ANA o, si es mas alto, el aviso hidrologico. Un rio muy bajo cuenta como normal.
     * Con `alDia = false` (la medicion tiene mas de 30 h) un rio tranquilo pasa a "sin dato": una medicion vieja no
     * prueba calma. Su alerta, en cambio, se sigue mostrando (es lo ultimo que se sabe).
     */
    fun estadoCauce(t: TextoRio?, avisoHidro: AvisoHidro? = null, alDia: Boolean = true): EstadoCauceRio {
        val ana = when {
            t == null -> EstadoCauce.SD
            t.bajo -> if (alDia) EstadoCauce.NORMAL else EstadoCauce.SD
            !alDia && t.estado == EstadoCauce.NORMAL -> EstadoCauce.SD
            else -> t.estado
        }
        val aviso = avisoHidro?.let { CAUCE_DE_AVISO[it.nivel] }
        if (aviso != null && aviso.orden > ana.orden) return EstadoCauceRio(aviso, true, COLOR[avisoHidro.nivel])
        return EstadoCauceRio(ana, false, null)
    }

    /** "san regis": la estacion que nombra el titulo de un aviso hidrologico ("... - ESTACIÓN SAN REGIS"); null si no la nombra. */
    fun estacionDeAviso(aviso: AvisoHidro?): String? {
        val m = Regex("ESTACI[OÓ]N\\s+(.+?)\\s*$", RegexOption.IGNORE_CASE).find(aviso?.titulo ?: "") ?: return null
        return sinTildes(m.groupValues[1]).replace(Regex("\\s+"), " ")
    }

    /** Si el aviso hidrologico es de esa estacion de ANA (mismo nombre, sin tildes). */
    fun avisoEsDeEstacion(aviso: AvisoHidro?, estacion: String?): Boolean {
        val de = estacionDeAviso(aviso) ?: return false
        return de == sinTildes(estacion).replace(Regex("\\s+"), " ")
    }

    // ---- rios del pais (lib/cauces.js) ----

    /** Fila de caudal_actual del rio vigilado (misma estacion y mismo rio, sin tildes). */
    fun caudalDelRio(rio: RioVigiladoMapa, caudales: List<CaudalActual>): CaudalActual? =
        caudales.firstOrNull { sinTildes(it.estacion) == sinTildes(rio.estacion_ana) && sinTildes(it.rio) == sinTildes(rio.rio_ana) }

    /** Filas de caudal_actual de un trazo: mismo rio y la estacion en su lista, sin tildes ni mayusculas. */
    fun lecturasDelCauce(fila: RioCauceMapa, caudales: List<CaudalActual>): List<CaudalActual> =
        lecturasDelCauce(fila.rio, fila.estaciones, caudales)

    /** Lo mismo con el rio y las estaciones sueltos (rio_cauce_mapa sin geometria: RioCauceResumen). */
    fun lecturasDelCauce(rio: String?, estacionesDelRio: List<String>, caudales: List<CaudalActual>): List<CaudalActual> {
        val r = sinTildes(rio)
        val estaciones = estacionesDelRio.map { sinTildes(it) }
        return caudales.filter { sinTildes(it.rio) == r && sinTildes(it.estacion) in estaciones }
    }

    /** Empareja los trazos con las estaciones de ANA; salta los vigilados (el Mashcon se dibuja aparte). */
    fun emparejarCauces(cauces: List<RioCauceMapa>, caudales: List<CaudalActual>, vigilados: List<RioVigiladoMapa>): Emparejados {
        val conTrazo = mutableSetOf<CaudalActual>()
        val rios = mutableListOf<RioConLecturas>()
        for (fila in cauces) {
            if (fila.vigilado) continue
            val lecturas = lecturasDelCauce(fila, caudales)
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
     * late, hoja) dira lo mismo que Inicio (Rios.resumir).
     */
    fun estadoRio(
        lecturas: List<CaudalActual>,
        avisosHidro: List<AvisoHidro> = emptyList(),
        avisosLluvia: List<AvisoLluviaSenal> = emptyList(),
        lluviaCuenca: List<LluviaCuenca> = emptyList(),
        ahoraMs: Long = System.currentTimeMillis(),
        corteLargo: Boolean = false,
    ): EstadoRio {
        val peor = peorLectura(lecturas, ahoraMs)
        val zona = estadoZona(peor, avisosHidro, avisosLluvia, lluviaCuenca, ahoraMs, corteLargo)
        val t = peor?.let { textoRio(it) }
        return EstadoRio(peor, t, zona, estadoCauce(t, zona.avisoHidro, zona.medicionAlDia))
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

    /** "Río Huallaga - tranquilo 938.54 m³/s (ANA, hoy 20:00)" para la hoja de una estacion. */
    fun resumenEstacion(nombreRio: String, c: CaudalActual, t: TextoRio, cauce: EstadoCauceRio?, hoy: java.time.LocalDate = Tiempo.hoyPeru()): String {
        val valor = c.valor?.let { "${num(it)} ${c.unidad ?: ""}".trim() }
        val cuando = lecturaRio(c, hoy)?.removeSuffix(" (ANA)")?.trim()
        val ana = if (valor != null) "ANA${if (cuando != null) ", $cuando" else ""}" else null
        if (cauce != null && cauce.porAviso) {
            return "$nombreRio - aviso hidrológico ${cauce.color} de SENAMHI" + (if (valor != null) " ($ana: ${t.etiqueta.lowercase()}, $valor)" else "")
        }
        if (valor == null) return "$nombreRio - sin medición"
        return "$nombreRio - ${t.etiqueta.lowercase()} $valor ($ana)"
    }
}
