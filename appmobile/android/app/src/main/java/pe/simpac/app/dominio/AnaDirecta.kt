package pe.simpac.app.dominio

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Latido
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.ui.inicio.DistanciasRio
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lo que dejo el reporte de ANA de una fecha (recolectar.py _caudal): completo (MIN_ESTACIONES con dato o mas), vacio o error. */
enum class EstadoReporte { COMPLETO, VACIO, ERROR }

/**
 * El reporte nacional de caudales de ANA de una fecha, leido desde el telefono (o su copia en disco): sus filas ya como
 * caudal_actual (tambien las que no tienen coordenadas: sus alertas cuentan), cuando se obtuvo y si es una copia de
 * respaldo. ERROR: no se pudo leer ni habia copia. `crudas`: las mismas filas tal como las mando ANA, para el relevo
 * (RelevoAna.cuerpo); las lecturas de las pantallas no las cargan (AnaDirecta.lectura).
 */
data class ReporteAna(
    val fecha: LocalDate,
    val estado: EstadoReporte,
    val caudales: List<CaudalActual> = emptyList(),
    val obtenidoEn: Long? = null,
    val deCache: Boolean = false,
    val crudas: List<JsonObject> = emptyList(),
)

/**
 * Lo que el telefono leyo de ANA: el reporte de ayer y el de hoy (fecha del Peru). `respondio` (recolectar.py _caudal):
 * alguno completo y el de hoy sin error; si no, nada de ANA se usa. `caudales`: la ultima lectura de cada estacion (por
 * estacion y rio) de los dos reportes, la de hoy sobre la de ayer salvo que no traiga valor; vacia si no respondio.
 */
data class LecturaAna(
    val ayer: ReporteAna,
    val hoy: ReporteAna,
    val respondio: Boolean,
    val caudales: List<CaudalActual>,
)

/**
 * caudal_actual con lo que el telefono leyo de ANA (AnaDirecta.unir): `caudales`, lo que usan Inicio, el mapa y Alertas;
 * `servidor`, lo que trajo caudal_actual; `lectura`, lo que leyo el telefono (null si el servidor tenia ANA al dia);
 * `telefono`, las filas del telefono que quedaron en la union (el servidor no tenia la estacion o la tenia mas vieja);
 * `sinPunto`, las que leyo sin coordenadas: no van a la union (caudal_actual tampoco las tiene: guardar.py no las guarda),
 * pero sus alertas si cuentan, como en el servidor (alerts.py evaluar_caudal recibe todas las filas).
 */
data class CaudalesAna(
    val caudales: List<CaudalActual>,
    val servidor: List<CaudalActual>,
    val lectura: LecturaAna? = null,
    val telefono: List<CaudalActual> = emptyList(),
    val sinPunto: List<CaudalActual> = emptyList(),
) {
    /** Lo que se ve de ANA sale, al menos en parte, de lo que leyo el telefono. */
    val enUso: Boolean get() = telefono.isNotEmpty()

    /** Las filas del telefono de las que salen sus alertas de rio: las de la union y las sin coordenadas. */
    val conAlertas: List<CaudalActual> get() = if (sinPunto.isEmpty()) telefono else telefono + sinPunto
}

/**
 * Los caudales de ANA leidos directo desde el telefono, para cuando el servidor de SIFEC no los tiene (desde el 19 dic ANA
 * solo atiende pedidos desde el Peru y el servidor corre afuera). Es el mismo reporte que lee el servidor
 * (backend/connectors/ana.py reporte_caudal), con sus mismas reglas: como se pide, que respuesta vale (filas), como queda
 * cada fila (convertir, estado), como se juntan ayer y hoy (lectura) y cuando cuenta (necesita, unir). Lo de aca es para
 * la pantalla del telefono; el mismo reporte, tal como vino, lo manda aparte el relevo (RelevoAna) si la persona no lo apago
 * en Cuenta. Modulo puro (las pruebas JVM lo usan con las copias reales del reporte).
 */
object AnaDirecta {
    const val URL = "https://snirh.ana.gob.pe/onrh/ServicioReportes.asmx/ReporteNacionalCaudal"

    /** El Content-Type con que el servidor pide el reporte (connectors/ana.py _pedir). */
    const val TIPO = "application/json; charset=UTF-8"

    /** Un reporte trae ~150 filas y pesa ~80 kB: mucho mas que esto no es el reporte (connectors/ana.py). */
    const val MAX_FILAS = 5000
    const val MAX_BYTES = 10 * 1024 * 1024

    /** Un reporte con al menos esto de estaciones con dato esta completo (recolectar.py MIN_ESTACIONES_ANA). */
    const val MIN_ESTACIONES = 50

    /** Plazo de la copia en disco: el reporte de hoy cambia cada hora; el de ayer, casi nada. */
    const val PLAZO_HOY_MS = 15 * 60_000L
    const val PLAZO_AYER_MS = 6 * 60 * 60_000L

    /**
     * Cuanto vale la copia del reporte de `fecha` guardada en `guardadaMs`, si su plazo es `plazoMs`: una guardada antes de que
     * terminara ese dia en el Peru no trae sus ultimas horas (la de las 20:00, leida como la de ayer a las 00:30) y vale lo que
     * la de hoy.
     */
    fun plazoCopia(fecha: LocalDate, guardadaMs: Long, plazoMs: Long): Long =
        if (guardadaMs < fecha.plusDays(1).atStartOfDay(Tiempo.ZONA_PERU).toInstant().toEpochMilli()) minOf(plazoMs, PLAZO_HOY_MS) else plazoMs

    /** El latido con que el telefono hace de relevo de ANA en su pantalla (latidosCon), el del relevo del servidor. */
    const val SERVICIO = "ana"

    /** guardar.py en_capital (departamentos.py CIUDAD_CERCA_KM, CIUDAD_RIO_KM y RIO_CIUDAD_KM). */
    const val CIUDAD_CERCA_KM = 25.0
    const val CIUDAD_RIO_KM = 100.0
    const val RIO_CIUDAD_KM = 10.0

    private const val HORA_MS = 60 * 60_000L

    /**
     * Cuanto vale una alerta de rio del telefono desde que leyo el reporte: alerta_actual deja de mostrar una de caudal o
     * nivel_bajo 7 h despues de escrita si nadie la vuelve a escribir (20261219010000_alerta_desde.sql).
     */
    const val VIGENCIA_ALERTA_H = 7

    /** Las claves que necesita cada fila para contar las estaciones con dato (connectors/ana.py CLAVES). */
    private val CLAVES = listOf("ESTACION", "VALOR")
    private val SIN_DATO = setOf("s.d.", "sd", "n.d.", "nd", "null")
    private val FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US)
    private val TENDENCIA = mapOf("Ascendente" to "subiendo", "Descendente" to "bajando", "Estable" to "estable")

    /** Sin isLenient (JsonSifec lo tiene): lo que no es JSON (una pagina HTML, una respuesta cortada) no se lee. */
    private val ESTRICTO: Json = Json.Default

    private val RESUMEN_TELEFONO: JsonElement = buildJsonObject {
        putJsonArray("fallas") { }
        put("telefono", true)
    }

    /** El cuerpo literal del pedido (no es JSON estricto: asi lo manda el servidor), con la fecha dd/mm/aaaa. */
    fun cuerpo(fecha: LocalDate): String =
        "{pTipoRPT:1, pFecha:\"${fecha.format(FECHA)}\",pCodAAA:\"00\",pCodALA:\"00\",pCodUbigeo:\"00\"}"

    /** La clave de la copia en disco del reporte de `fecha` ("ana_directo:2026-12-22"). */
    fun clave(fecha: LocalDate): String = "ana_directo:$fecha"

    /**
     * Las filas de una respuesta de ANA (connectors/ana.py filas_del_reporte): una lista o {"d": [...]} (con "d" como lista
     * o como texto JSON de una lista). Cualquier otra cosa lanza IllegalArgumentException: lo que no es JSON (una pagina
     * HTML), {"d": null}, otro objeto, filas que no son objetos o sin ESTACION y VALOR, mas de MAX_FILAS filas o de
     * MAX_BYTES. Nunca devuelve un reporte vacio que ANA no mando; la lista vacia si vale (ANA la manda para una fecha sin
     * lecturas, el reporte de hoy de madrugada).
     */
    fun filas(cuerpo: String): List<JsonObject> {
        val texto = cuerpo.removePrefix("\uFEFF")
        require(texto.length <= MAX_BYTES) { "ANA respondio mas de $MAX_BYTES bytes: no es el reporte de caudales" }
        var datos = json(texto)
        if (datos is JsonObject) {
            val d = datos["d"] ?: throw IllegalArgumentException("ANA respondio un objeto sin 'd'")
            datos = if (d is JsonPrimitive && d.isString) json(d.content) else d
        }
        val lista = datos as? JsonArray ?: throw IllegalArgumentException("ANA respondio algo que no es la lista de estaciones")
        require(lista.size <= MAX_FILAS) { "ANA respondio ${lista.size} filas (mas de $MAX_FILAS): no es el reporte de caudales" }
        val raras = lista.count { f -> f !is JsonObject || CLAVES.any { it !in f } }
        require(raras == 0) { "ANA respondio $raras de ${lista.size} filas que no son objetos con ESTACION y VALOR" }
        return lista.map { it as JsonObject }
    }

    private fun json(texto: String): JsonElement = try {
        ESTRICTO.parseToJsonElement(texto)
    } catch (e: SerializationException) {
        throw IllegalArgumentException("ANA respondio algo que no es JSON", e)
    }

    /** Un numero de ANA (connectors/ana.py _num): "s.d.", "", "null" o lo que no es un numero finito, null. */
    fun num(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        val s = p.content.trim()
        if (s.isEmpty() || s.lowercase() in SIN_DATO) return null
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun texto(e: JsonElement?): String = when (e) {
        null, is JsonNull -> ""
        is JsonPrimitive -> e.content.trim()
        else -> e.toString().trim()
    }

    /** Umbrales de nivel bajo (vaciante): el de emergencia queda por debajo del de alerta (EstacionCaudal.umbral_bajo). */
    fun deNivelBajo(alerta: Double?, emergencia: Double?): Boolean = alerta != null && emergencia != null && emergencia < alerta

    /**
     * normal, alerta, emergencia o "s.d." (sin valor o sin umbral de alerta), con la regla de EstacionCaudal.estado: con
     * umbrales de nivel bajo el peligro es que el rio baje.
     */
    fun estado(valor: Double?, alerta: Double?, emergencia: Double?): String {
        if (valor == null || alerta == null) return "s.d."
        if (emergencia != null && emergencia < alerta) return when {
            valor <= emergencia -> "emergencia"
            valor <= alerta -> "alerta"
            else -> "normal"
        }
        return when {
            emergencia != null && valor >= emergencia -> "emergencia"
            valor >= alerta -> "alerta"
            else -> "normal"
        }
    }

    /**
     * Las filas del reporte de `fecha` como caudal_actual (guardar.py y la vista): estacion, rio, hora, unidad y tendencia
     * sin espacios de mas, el departamento con su nombre canonico (null si no se reconoce, como el servidor), la fecha del
     * reporte, valor y umbrales con num, el estado de la regla de ANA y ts_captura = `capturaMs` (cuando se leyo). Una fila
     * sin coordenadas queda sin punto (lat o lon null): el servidor tambien arma sus alertas (alerts.py) y solo no la guarda
     * en lectura_caudal; unir la deja fuera de la union.
     */
    fun convertir(filas: List<JsonObject>, fecha: LocalDate, capturaMs: Long): List<CaudalActual> {
        val captura = Instant.ofEpochMilli(capturaMs).toString()
        val dia = fecha.toString()
        return filas.map { r ->
            val lat = num(r["LATITUD"])
            val lon = num(r["LONGITUD"])
            val valor = num(r["VALOR"])
            val alerta = num(r["UALERTA"])
            val emergencia = num(r["UEMERGENCIA"])
            CaudalActual(
                estacion = texto(r["ESTACION"]), rio = texto(r["RIO"]), departamento = Departamentos.canonico(texto(r["DEPARTAMENTO"])),
                fecha = dia, hora = texto(r["HORA"]), valor = valor, unidad = texto(r["UNIDADMEDIDA"]),
                umbral_alerta = alerta, umbral_emergencia = emergencia, tendencia = texto(r["TENDENCIA"]),
                estado = estado(valor, alerta, emergencia), lat = lat, lon = lon, ts_captura = captura,
            )
        }
    }

    /** El reporte de `fecha` con sus filas ya leidas (filas): completo con MIN_ESTACIONES estaciones con dato o mas. */
    fun reporte(fecha: LocalDate, filas: List<JsonObject>, obtenidoEn: Long, deCache: Boolean = false): ReporteAna {
        val conDato = filas.count { num(it["VALOR"]) != null }
        val estado = if (conDato >= MIN_ESTACIONES) EstadoReporte.COMPLETO else EstadoReporte.VACIO
        return ReporteAna(fecha, estado, convertir(filas, fecha, obtenidoEn), obtenidoEn, deCache, filas)
    }

    /** El reporte de `fecha` que no se pudo leer y no tiene copia. */
    fun sinReporte(fecha: LocalDate): ReporteAna = ReporteAna(fecha, EstadoReporte.ERROR)

    /**
     * Los dos reportes juntos como recolectar.py _caudal: con alguno completo y el de hoy sin error, la ultima lectura de
     * cada estacion (por estacion y rio), ayer primero y hoy despues; una fila sin valor no pisa una con valor. Con el de
     * hoy caido no alcanza el de ayer: las estaciones que hoy ya midieron se verian con su lectura de ayer. Los reportes
     * quedan sin sus filas crudas: las pantallas guardan esta lectura y solo las usa el relevo.
     */
    fun lectura(ayer: ReporteAna, hoy: ReporteAna): LecturaAna {
        val respondio = (ayer.estado == EstadoReporte.COMPLETO || hoy.estado == EstadoReporte.COMPLETO) && hoy.estado != EstadoReporte.ERROR
        if (!respondio) return LecturaAna(sinCrudas(ayer), sinCrudas(hoy), false, emptyList())
        val ultimas = LinkedHashMap<Pair<String, String>, CaudalActual>()
        for (c in ayer.caudales + hoy.caudales) {
            val k = claveEstacion(c)
            if (c.valor != null || k !in ultimas) ultimas[k] = c
        }
        return LecturaAna(sinCrudas(ayer), sinCrudas(hoy), true, ultimas.values.toList())
    }

    private fun sinCrudas(r: ReporteAna): ReporteAna = if (r.crudas.isEmpty()) r else r.copy(crudas = emptyList())

    private fun claveEstacion(c: CaudalActual): Pair<String, String> = c.estacion.trim() to c.rio.orEmpty().trim()

    /**
     * Hace falta leer ANA desde el telefono: el servidor no la tiene al dia. caudal_actual vacia, su lectura mas nueva con
     * valor y nivel de alerta (Salud.ultimaLecturaPais) con mas de 3 h (Salud.anaAtrasada), o los latidos ya leidos dicen
     * que ANA no respondio a quien la lee (Salud.lectorSinAna). Con el servidor al dia no se gastan datos.
     */
    fun necesita(servidor: List<CaudalActual>, latidos: List<Latido>?, latidosEnMs: Long?, ahoraMs: Long): Boolean {
        if (servidor.isEmpty()) return true
        if (Salud.anaAtrasada(Salud.ultimaLecturaPais(servidor), ahoraMs)) return true
        val salud = latidos?.let { Salud.deLatidos(it, latidosEnMs ?: ahoraMs) }
        return Salud.lectorSinAna(salud) != null
    }

    /**
     * La union de caudal_actual con lo que leyo el telefono, el unico lugar donde se arma (Inicio, el mapa y Alertas usan
     * esta): por estacion y rio gana la lectura de fecha y hora mas nueva; en un empate, la del servidor. Las filas del
     * servidor quedan en su orden y las estaciones que solo leyo el telefono van al final. Las del telefono sin coordenadas
     * no entran (caudal_actual no las tiene): quedan aparte, en `sinPunto`, para sus alertas. Si el telefono no respondio
     * (o no hizo falta), caudal_actual tal cual.
     */
    fun unir(servidor: List<CaudalActual>, lectura: LecturaAna?): CaudalesAna {
        if (lectura == null || !lectura.respondio) return CaudalesAna(servidor, servidor, lectura)
        val union = ArrayList(servidor)
        val indice = HashMap<Pair<String, String>, Int>()
        servidor.forEachIndexed { i, c -> val k = claveEstacion(c); if (k !in indice) indice[k] = i }
        val telefono = ArrayList<CaudalActual>()
        val sinPunto = ArrayList<CaudalActual>()
        for (c in lectura.caudales) {
            if (c.lat == null || c.lon == null) {
                sinPunto += c
                continue
            }
            val k = claveEstacion(c)
            val i = indice[k]
            if (i == null) {
                indice[k] = union.size
                union += c
                telefono += c
            } else if (masNueva(c, union[i])) {
                union[i] = c
                telefono += c
            }
        }
        return CaudalesAna(if (telefono.isEmpty()) servidor else union, servidor, lectura, telefono, sinPunto)
    }

    /**
     * Mientras llega una lectura nueva del telefono: la anterior (la de la pantalla) con lo nuevo del servidor, con las
     * mismas reglas (unir). Asi una recarga no muestra por unos segundos solo lo del servidor (los caudales que no llegan,
     * su calma) entre dos uniones. null sin lectura anterior.
     */
    fun mientrasLlega(servidor: List<CaudalActual>, previa: CaudalesAna?): CaudalesAna? = previa?.lectura?.let { unir(servidor, it) }

    /** `a` se midio despues que `b` (fecha y hora de Lima); sin hora no es mas nueva; en un empate gana `b` (el servidor). */
    private fun masNueva(a: CaudalActual, b: CaudalActual): Boolean {
        val ta = Cauces.lecturaMs(a) ?: return false
        val tb = Cauces.lecturaMs(b) ?: return true
        return ta > tb
    }

    /**
     * Los latidos con el del telefono: con su lectura en uso, el telefono hace de relevo de ANA en su pantalla (un latido
     * 'ana' sin fallas, de cuando leyo el reporte de hoy). Asi Salud no repite que ANA no respondio (lo anoto el servidor,
     * que no llega a ANA) ni que SIFEC dejo de actualizar sus rios, y con ANA atrasada (de noche no hay lecturas nuevas)
     * dice que no llegan datos nuevos de ANA, sin culpar a nadie. No se agrega si esa lectura ya estaria vieja para Salud
     * (RELEVO_VIEJO_H antes de que se leyeran los latidos): ahi vale lo que dicen los del servidor. Sin latidos, null.
     */
    fun latidosCon(latidos: List<Latido>?, latidosEnMs: Long?, ana: CaudalesAna?): List<Latido>? {
        if (latidos == null) return null
        val leida = ana?.takeIf { it.enUso }?.lectura?.hoy?.obtenidoEn ?: return latidos
        if (latidosEnMs != null && latidosEnMs - leida > Salud.RELEVO_VIEJO_H * HORA_MS) return latidos
        return latidos + Latido(SERVICIO, Instant.ofEpochMilli(leida).toString(), RESUMEN_TELEFONO)
    }

    /** "Mashcón (Mashcon)": como el servidor nombra la alerta de una estacion de ANA (alerts.py referencia_caudal). */
    fun referencia(c: CaudalActual): String = "${c.estacion} (${c.rio.orEmpty()})"

    /**
     * Las alertas de rio de las estaciones que leyo el telefono, como las arma el servidor (alerts.py evaluar_caudal): una
     * por estacion en alerta o emergencia; 'nivel_bajo' con umbrales de vaciante ("Río bajo (vaciante): nivel 108,2 m,
     * bajando") y 'caudal' si no ("Caudal 2,83 m³/s, estable"; "Nivel 146,62 m s. n. m., estable"), con coma decimal y la
     * unidad como la escriben Inicio y el mapa (Cauces.unidadRio); el umbral que paso, la hora de la lectura, si llega a la
     * ciudad de su departamento (enCapital) y hasta cuando vale (hastaMs, como alerta_actual). Ninguna va como notificacion.
     */
    fun alertas(caudales: List<CaudalActual>, resumenes: List<RioCauceResumen>? = null, trazos: Map<String, TrazoRio>? = null): List<AlertaActual> =
        caudales.mapNotNull { c ->
            val estado = c.estado
            if (estado != "alerta" && estado != "emergencia") return@mapNotNull null
            val tendencia = TENDENCIA[c.tendencia] ?: c.tendencia?.lowercase()?.takeIf { it.isNotBlank() } ?: "sin tendencia"
            val valor = c.valor?.let { Cauces.cifra(it, 2) } ?: ""
            val unidad = Cauces.unidadRio(c.unidad)
            val bajo = deNivelBajo(c.umbral_alerta, c.umbral_emergencia)
            val detalle = if (bajo) "Río bajo (vaciante): nivel $valor $unidad, $tendencia"
            else "${if (unidad == "m³/s") "Caudal" else "Nivel"} $valor $unidad, $tendencia"
            AlertaActual(
                tipo = if (bajo) "nivel_bajo" else "caudal",
                referencia = referencia(c),
                zona = c.departamento?.takeIf { it.isNotBlank() },
                nivel = estado,
                detalle = detalle.replace("  ", " "),
                valor = c.valor,
                umbral = if (estado == "emergencia") c.umbral_emergencia else c.umbral_alerta,
                ts = Cauces.lecturaMs(c)?.let { isoPeru(it) } ?: c.ts_captura,
                lat = c.lat,
                lon = c.lon,
                hasta = hastaMs(c)?.let { isoPeru(it) },
                en_capital = enCapital(c, resumenes, trazos),
            )
        }

    /**
     * Hasta cuando vale la alerta de rio de una fila que leyo el telefono: VIGENCIA_ALERTA_H despues de leer el reporte
     * (ts_captura; la hora de la copia si es una copia de respaldo), como alerta_actual con las del servidor. Asi el
     * semaforo (Semaforo.vencida) y Alertas la dejan de contar a tiempo aunque el telefono ya no llegue a ANA. null sin
     * esa hora.
     */
    fun hastaMs(c: CaudalActual): Long? = Tiempo.parsearMs(c.ts_captura)?.let { it + VIGENCIA_ALERTA_H * HORA_MS }

    /** Una hora como la escriben las alertas del telefono: con el desfase del Peru ("2026-12-21T23:00-05:00"). */
    private fun isoPeru(ms: Long): String = Instant.ofEpochMilli(ms).atZone(Tiempo.ZONA_PERU).toOffsetDateTime().toString()

    /**
     * Si la alerta de la estacion llega a la ciudad de referencia de su departamento (guardar.py en_capital): null sin
     * coordenadas; true a CIUDAD_CERCA_KM o menos, o a CIUDAD_RIO_KM o menos si el trazo de su rio (el de ANA con la estacion
     * en su lista, como rio_cauce) pasa a RIO_CIUDAD_KM o menos de la ciudad; false si no, tambien sin departamento
     * conocido. Sin los rios o sin sus trazos (aun no llegan) no se sabe: null, y la alerta cuenta entera
     * (Alertas.llegaEntero), nunca menos.
     */
    fun enCapital(c: CaudalActual, resumenes: List<RioCauceResumen>?, trazos: Map<String, TrazoRio>?): Boolean? {
        val lat = c.lat ?: return null
        val lon = c.lon ?: return null
        val ciudad = Departamentos.porNombre(c.departamento) ?: return false
        val km = Geo.distanciaKm(lat, lon, ciudad.lat, ciudad.lon)
        if (km <= CIUDAD_CERCA_KM) return true
        if (km > CIUDAD_RIO_KM) return false
        if (resumenes == null || trazos == null) return null
        var sinTrazo = false
        for (r in resumenes) {
            if (r.rio != c.rio || c.estacion !in r.estaciones) continue
            val t = trazos[r.rio_ana]
            if (t == null) {
                sinTrazo = true
                continue
            }
            val m = DistanciasRio.metrosAlCauce(ciudad.lat, ciudad.lon, t.lineas) ?: continue
            if (m <= RIO_CIUDAD_KM * 1000) return true
        }
        return if (sinTrazo) null else false
    }

    /**
     * Las alertas del servidor sin las de rio (caudal y nivel_bajo) de las estaciones que el telefono volvio a leer con
     * valor (tambien las sin coordenadas): cada pasada del servidor borra las de las estaciones que trajeron dato y escribe
     * las nuevas (guardar.py), y lo que leyo el telefono hace lo mismo en su pantalla.
     */
    fun sinReleidas(servidor: List<AlertaActual>, ana: CaudalesAna?): List<AlertaActual> {
        if (ana == null || !ana.enUso) return servidor
        val releidas = ana.conAlertas.filter { it.valor != null }.mapTo(HashSet()) { referencia(it) }
        return servidor.filterNot { (it.tipo == "caudal" || it.tipo == "nivel_bajo") && it.referencia in releidas }
    }

    /**
     * Las alertas con las de lo que leyo el telefono (sinReleidas y alertas, de las filas de la union y las sin
     * coordenadas): las que usa el semaforo de Inicio y del mapa, con las mismas reglas que las del servidor. null si las
     * del servidor no se pudieron leer: lo que falta nunca da la calma.
     */
    fun alertasCon(servidor: List<AlertaActual>?, ana: CaudalesAna?, resumenes: List<RioCauceResumen>?, trazos: Map<String, TrazoRio>?): List<AlertaActual>? {
        if (servidor == null || ana == null || !ana.enUso) return servidor
        return sinReleidas(servidor, ana) + alertas(ana.conAlertas, resumenes, trazos)
    }

    /**
     * La linea de Fuentes con la lectura del telefono en uso (null si no): "El servidor de SIFEC no recibe los caudales de
     * ANA desde el 19 dic: la app los lee directo de ANA desde tu teléfono (última lectura hoy 20:05)." `servidorMs`: la
     * lectura mas nueva que tiene el servidor (Salud.ultimaLecturaPais, con su historial): en un corte largo el dia, si no
     * desde cuando ("desde las 14:00"); sin ninguna, sin fecha. La ultima lectura: la mas nueva del telefono con valor y
     * nivel de alerta.
     */
    fun lineaFuente(ana: CaudalesAna?, servidorMs: Long?, ahoraMs: Long): String? {
        if (ana == null || !ana.enUso) return null
        val desde = when {
            servidorMs == null -> ""
            Salud.anaCorteLargo(servidorMs, ahoraMs) -> Salud.desdeElDia(servidorMs, ahoraMs)
            else -> " ${Tiempo.desdeCuando(servidorMs, ahoraMs)}"
        }
        val ultima = Salud.ultimaLecturaPais(ana.lectura?.caudales)?.let { " (última lectura ${Tiempo.diaHora(it, ahoraMs)})" } ?: ""
        return "El servidor de SIFEC no recibe los caudales de ANA$desde: la app los lee directo de ANA desde tu teléfono$ultima."
    }
}
