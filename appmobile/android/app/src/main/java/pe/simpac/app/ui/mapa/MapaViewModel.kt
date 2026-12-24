package pe.simpac.app.ui.mapa

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoVigente
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.NowcastEstado
import pe.simpac.app.data.NowcastMancha
import pe.simpac.app.data.PronosticoLocalidad
import pe.simpac.app.data.PuntoAcudir
import pe.simpac.app.data.ReporteVigente
import pe.simpac.app.data.Repositorio
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.data.RioIncidente
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.DiaMapa
import pe.simpac.app.dominio.EstacionesTrazo
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.EstadoRio
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.FallaFuente
import pe.simpac.app.dominio.Fen
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.HojaZonaTextos
import pe.simpac.app.dominio.Incidentes
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Nowcast
import pe.simpac.app.dominio.ParteZona
import pe.simpac.app.dominio.PiezaZona
import pe.simpac.app.dominio.PronosticoMapa
import pe.simpac.app.dominio.RioALaVista
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TextoRio
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TonoZona
import pe.simpac.app.dominio.VistaZonas
import pe.simpac.app.ubicacion.Lectura
import pe.simpac.app.ubicacion.Posicion
import pe.simpac.app.ubicacion.Ubicacion

/** Los grupos del panel de capas, en el orden de la web (map/layers/index.js GRUPOS). */
object GruposCapa {
    const val ALERTAS = "Alertas y avisos"
    const val PRONOSTICO = "Pronóstico"
    const val LLUVIA = "Lluvia"
    const val RIOS = "Ríos y estaciones"
    const val NINO = "El Niño"
    const val COMUNIDAD = "Comunidad"
    const val ACUDIR = "A dónde acudir"
    val ORDEN = listOf(ALERTAS, PRONOSTICO, LLUVIA, RIOS, NINO, COMUNIDAD, ACUDIR)
}

/**
 * Las capas del mapa, con la clave que se guarda en Ajustes, su grupo, desde que zoom se dibujan y si
 * arrancan encendidas (como la web). `nuevaV2`: capas que no existian en la primera version de la app;
 * si Ajustes guardo capas sin la marca "v2", las de fabrica se encienden una vez.
 */
enum class Capa(
    val clave: String, val etiqueta: String, val corta: String, val grupo: String, val desdeZoom: Double,
    val deFabrica: Boolean, val insignia: String? = null, val nuevaV2: Boolean = false,
) {
    AVISOS("avisos", Cauces.CAPA_AVISOS, "Avisos", GruposCapa.ALERTAS, 0.0, true, "Oficial"),
    ZONAS("zonas", "Zonas que un río podría afectar", "Zonas", GruposCapa.ALERTAS, Cauces.ZONAS_SE_VEN_DESDE.toDouble(), true),
    PRONOSTICO("pronostico", "Pronóstico por localidad (SENAMHI)", "Pronóstico", GruposCapa.PRONOSTICO, 0.0, true, "Oficial", nuevaV2 = true),
    NOWCAST("nowcast", "Lluvia en las próximas 2 horas", "Próximas 2 h", GruposCapa.PRONOSTICO, 0.0, false, "Experimental", nuevaV2 = true),
    LLUVIA_AHORA("lluvia_ahora", "Lluvia de la última hora (estaciones)", "Lloviendo ahora", GruposCapa.LLUVIA, 0.0, false, nuevaV2 = true),
    LLUVIA_OBSERVADA("lluvia_observada", "Lluvia de ayer / de la semana", "Lluvia ayer", GruposCapa.LLUVIA, 0.0, false, nuevaV2 = true),
    SATELITE("satelite", "Lluvia por satélite (NASA)", "Satélite", GruposCapa.LLUVIA, 0.0, false, nuevaV2 = true),
    RIOS("rios", "Ríos", "Ríos", GruposCapa.RIOS, 0.0, true),
    // apagada de fabrica, como en la web; sus estaciones llegan con la carga del mapa (las usan las zonas)
    HIDRO_SENAMHI("hidro_senamhi", HidroSenamhi.CAPA, "Ríos SENAMHI", GruposCapa.RIOS, 0.0, false),
    DESBORDES("desbordes", "Desbordes y daños pasados", "Desbordes", GruposCapa.RIOS, Incidentes.DESDE_ZOOM, true, nuevaV2 = true),
    ESTACIONES("estaciones", "Estaciones SENAMHI", "Estaciones", GruposCapa.RIOS, Cauces.ESTACIONES_DESDE.toDouble(), false),
    FEN("fen", "Eventos El Niño pasados", "El Niño", GruposCapa.NINO, 0.0, false, nuevaV2 = true),
    REPORTES("reportes", "Reportes ciudadanos", "Reportes", GruposCapa.COMUNIDAD, 0.0, true, nuevaV2 = true),
    ACUDIR("acudir", "Salud, comisarías y bomberos", "Acudir", GruposCapa.ACUDIR, Cauces.ACUDIR_DESDE.toDouble(), false);

    companion object {
        const val MARCA_V2 = "v2"
        const val PREFIJO_OPCION = "op:"

        /** Capas encendidas a partir de lo guardado; sin la marca v2 se suman las nuevas de fabrica. */
        fun desdeClaves(claves: Set<String>): Set<Capa> {
            val capas = entries.filter { it.clave in claves }.toMutableSet()
            if (MARCA_V2 !in claves) capas += entries.filter { it.nuevaV2 && it.deFabrica }
            return capas
        }

        /** Opciones guardadas junto a las capas ("op:fen=1997-1998|DEF"). */
        fun opcionesDesdeClaves(claves: Set<String>): Map<String, String> =
            claves.filter { it.startsWith(PREFIJO_OPCION) && it.contains("=") }
                .associate { it.removePrefix(PREFIJO_OPCION).substringBefore("=") to it.substringAfter("=") }

        /** Lo que se guarda en Ajustes: claves de las capas, opciones y la marca v2 (sin comas: Ajustes las separa por coma). */
        fun aClaves(capas: Set<Capa>, opciones: Map<String, String>): Set<String> =
            capas.map { it.clave }.toSet() + opciones.map { (k, v) -> "$PREFIJO_OPCION$k=${v.replace(",", "")}" } + MARCA_V2
    }
}

/** Un aviso de SENAMHI listo para dibujar: su area, su caja y el punto de la insignia. */
data class AvisoDibujo(val aviso: AvisoVigente, val poligonos: Geometria.Poligonos, val caja: Caja, val centro: Coord?, val glifo: String?)

/**
 * Un rio del pais con trazo: estado de hoy y el trazo en tres detalles (el fino llega aparte). `estaciones`: las estaciones
 * de ANA de su trazo (rio_cauce_mapa.estaciones), midan o no hoy: sin lecturas, la hoja dice que no tienen una medicion
 * reciente y no que el rio no tiene estacion (HojaRioDatos.vista).
 */
data class RioDibujo(
    val rioAna: String,
    val nombre: String,
    val departamento: String?,
    val estado: EstadoRio,
    val lecturas: List<CaudalActual>,
    val lejos: List<List<Coord>>,            // ~50 m (zoom 10 a 12)
    val medio: List<List<Coord>>,            // simplificado (zoom 8 y 9)
    val grueso: List<List<Coord>>,           // muy simplificado (pais entero)
    val caja: Caja,
    val fuente: String?,
    val fuenteUrl: String?,
    val licencia: String?,
    val km: Double?,
    val estaciones: List<String> = emptyList(),
)

/**
 * El rio vigilado (Mashcon) con cauce, afluentes y estado de la zona de hoy. `estadoZonas`: el de sus zonas, con la ventana
 * de la capa (3 h con ANA atrasada, como la tarjeta y el titular); `senamhi`: lo que dice la red de SENAMHI de su rio.
 */
data class MashconDibujo(
    val rio: RioVigiladoMapa,
    val nombre: String,
    val cauce: List<List<Coord>>,
    val afluentes: List<List<Coord>>,
    val caja: Caja?,
    val estado: EstadoZona,
    val cauceEstado: EstadoCauceRio,
    val caudal: CaudalActual?,
    val fuenteCauce: String,
    val estadoZonas: EstadoZona = estado,
    val senamhi: HidroSenamhi.DeZona? = null,
)

/** Una zona que un rio podria afectar, lista para dibujar con el nivel de hoy. */
data class ZonaDibujo(
    val clave: String,
    val rioAna: String,
    val nombreRio: String,
    val tipo: String,                 // estimada | estudio
    val subtipo: String,              // bajo_2m | bajo_3m | menor | mayor
    val nivel: NivelZona,
    val poligonos: Geometria.Poligonos,
    val caja: Caja,
    val areaKm2: Double?,
    val nombre: String?,
    val texto: String?,
    val metodo: String?,
    val fuente: String?,
    val licencia: String?,
    val nota: String?,
    val atribucion: String?,
    val estadoZona: EstadoZona,
    val estacion: String?,
    val esMashcon: Boolean,
    /** El tono en el mapa (Cauces.tonoZona): el de su nivel; azul solo con una medicion que lo respalde; si no, gris. */
    val tono: TonoZona = Cauces.tonoZona(estadoZona),
    /** Va en azul por la hidrometria de SENAMHI, sin una medicion de ANA que valga (Cauces.azulPorSenamhi). */
    val porSenamhi: Boolean = false,
    /** Los textos de su hoja (Cauces.hojaZonaPais o Cauces.hojaZonaRio). */
    val hoja: HojaZonaTextos? = null,
    /** Sus partes con su caja, para saber si se ve en la vista (Cauces.zonaEnVista). */
    val partes: List<ParteZona> = Cauces.partesZona(poligonos.poligonos),
)

/**
 * Un rio del pais con trazo cuyas zonas se piden desde zoom 12, con o sin lectura de ANA (zonasRio.js `nacionales`): su
 * estado con la ventana de las zonas, las estaciones que nombra su trazo y la caja del trazo.
 */
data class RioZonas(
    val rioAna: String,
    val nombre: String,
    val departamento: String?,
    val caja: Caja,
    val estado: EstadoRio,
    val estaciones: EstacionesTrazo,
)

/** Lo que las hojas de las zonas del pais toman de la carga: si hay un corte largo de ANA, su fecha y la hora de la carga. */
data class CtxZonas(val corteLargo: Boolean = false, val anaUltimaMs: Long? = null, val ahoraMs: Long = System.currentTimeMillis())

/** Una zona estimada de un rio del pais ya leida (rio_cauce_zona_mapa), con su forma: se vuelve a pintar sin pedirla. */
data class ZonaLeida(
    val clave: String,
    val rioAna: String,
    val subtipo: String,
    val areaKm2: Double?,
    val metodo: String?,
    val fuente: String?,
    val licencia: String?,
    val nota: String?,
    val atribucion: String?,
    val poligonos: Geometria.Poligonos,
)

/** La fila leida, si es una zona que se dibuja (bajo_2m o bajo_3m con forma; lib/cauces.js zonasDeCauce). */
internal fun zonaLeida(z: RioCauceZonaMapa): ZonaLeida? {
    val subtipo = z.subtipo?.takeIf { it == "bajo_2m" || it == "bajo_3m" } ?: return null
    val geo = GeoJson.parsear(z.geojson) as? Geometria.Poligonos ?: return null
    if (geo.poligonos.none { it.firstOrNull()?.isNotEmpty() == true }) return null
    return ZonaLeida(z.clave, z.rio_ana, subtipo, z.area_km2, z.metodo, z.fuente, z.licencia, z.nota, z.atribucion, geo)
}

/**
 * Las zonas de un rio del pais listas para dibujar con su estado de hoy (zonasRio.js pedirZonas): bajo_3m debajo y bajo_2m
 * encima; sin una medicion de ANA que decida el tono y con estaciones de SENAMHI en el trazo, cada zona se parte por lo que
 * dice la red cerca de cada pedazo (Cauces.partirPorSenamhi): unos pedazos en azul y otros en gris. Cada pedazo lleva su
 * propia area y su hoja.
 */
internal fun zonasDelRio(rio: RioZonas, filas: List<ZonaLeida>, red: HidroSenamhi.PorRio, ctx: CtxZonas): List<ZonaDibujo> {
    val est = rio.estado
    val partir = Cauces.tonoZona(est.zona) == TonoZona.SIN_DATO && red.tiene(rio.rioAna)
    val salida = ArrayList<ZonaDibujo>()
    for (z in filas.sortedBy { if (it.subtipo == "bajo_3m") 0 else 1 }) {
        val piezas = if (partir) Cauces.partirPorSenamhi(z.poligonos.poligonos) { punto -> red.cerca(rio.rioAna, punto) }
        else listOf(PiezaZona(z.poligonos.poligonos, null, false))
        piezas.forEachIndexed { i, pieza ->
            val geo = if (pieza.partida) Geometria.Poligonos(pieza.poligonos) else z.poligonos
            val caja = GeoJson.caja(geo) ?: return@forEachIndexed
            val area = if (pieza.partida) Cauces.areaKm2(pieza.poligonos) else z.areaKm2
            val hoja = Cauces.hojaZonaPais(
                z.subtipo, rio.nombre, rio.departamento, area, z.metodo, z.fuente, z.licencia, z.nota, z.atribucion,
                est, rio.estaciones, pieza.senamhi, ctx.corteLargo, ctx.anaUltimaMs, ctx.ahoraMs,
            )
            salida += ZonaDibujo(
                clave = if (pieza.partida) "${z.clave}#$i" else z.clave, rioAna = rio.rioAna, nombreRio = rio.nombre,
                tipo = "estimada", subtipo = z.subtipo, nivel = est.zona.nivel, poligonos = geo, caja = caja, areaKm2 = area,
                nombre = null, texto = null, metodo = z.metodo, fuente = z.fuente, licencia = z.licencia, nota = z.nota,
                atribucion = z.atribucion, estadoZona = est.zona, estacion = est.peor?.estacion, esMashcon = false,
                tono = Cauces.tonoZona(est.zona, pieza.senamhi), porSenamhi = Cauces.azulPorSenamhi(est.zona, pieza.senamhi), hoja = hoja,
            )
        }
    }
    return salida
}

/**
 * El estado del mapa tras una carga completa o un refresco (MapaViewModel.aplicar): lo que armo la carga (`base`: avisos,
 * rios, zonas, chip y notas, con la hora de ahora) con lo que el mapa ya tenia de la vista y de las demas capas (`actual`),
 * que cada una pide por su cuenta. `repintadas`: las zonas del pais que ya se veian, armadas de nuevo con el estado nuevo.
 * Un refresco deja los trazos finos (solo la forma: el color es el del rio) y solo las franjas de los rios que siguen en
 * alerta o emergencia, con su estado de ahora; una carga completa los vuelve a pedir. Si un refresco sigue en camino (la
 * barra fina), sigue en camino.
 */
internal fun estadoTrasCarga(base: EstadoMapa, actual: EstadoMapa, repintadas: List<ZonaDibujo>, centro: Coord, refresco: Boolean): EstadoMapa {
    val delDia = PronosticoMapa.avisosDelDia(base.avisosTodos.map { it.aviso }, actual.dia).toSet()
    val fuertes = base.rios.filter { Cauces.esFuerte(it.estado) }.associateBy { it.rioAna }
    return base.copy(
        capas = actual.capas, centro = actual.centro, ubicacion = actual.ubicacion, departamento = actual.departamento,
        zoomInicial = actual.zoomInicial, estaciones = actual.estaciones, acudir = actual.acudir,
        obtenidoAcudirEn = actual.obtenidoAcudirEn, obtenidoEstacionesEn = actual.obtenidoEstacionesEn,
        dia = actual.dia, avisos = base.avisosTodos.filter { a -> a.aviso in delDia },
        nowcastHorizonte = actual.nowcastHorizonte, nowcast = actual.nowcast, pronostico = actual.pronostico,
        obtenidoPronosticoEn = actual.obtenidoPronosticoEn, lluviaAhora = actual.lluviaAhora, obtenidoLluviaEn = actual.obtenidoLluviaEn,
        lluviaObsOpcion = actual.lluviaObsOpcion, lluviaObsNota = actual.lluviaObsNota, lluviaObsSinServidor = actual.lluviaObsSinServidor,
        // el dia de la lluvia observada es la clave de sus imagenes: sin el, cada refresco volvia a armar la capa sin dia
        lluviaObsDia = actual.lluviaObsDia,
        sateliteHora = actual.sateliteHora, sateliteNota = actual.sateliteNota, fenOpcion = actual.fenOpcion, fen = actual.fen,
        fenCargando = actual.fenCargando, incidentes = actual.incidentes, obtenidoIncidentesEn = actual.obtenidoIncidentesEn,
        reportes = actual.reportes, obtenidoReportesEn = actual.obtenidoReportesEn, errores = actual.errores,
        cargandoCapas = actual.cargandoCapas, zonas = base.zonas + repintadas, vistaZonas = actual.vistaZonas,
        localidadTuya = actual.pronostico.takeIf { it.isNotEmpty() }?.let { p -> PronosticoMapa.localidadCercana(p, centro.lat, centro.lon) },
        cauceFino = if (refresco) actual.cauceFino else base.cauceFino,
        franjas = if (refresco) actual.franjas.mapNotNull { f -> fuertes[f.rio.rioAna]?.let { r -> f.copy(rio = r) } } else base.franjas,
        refrescando = actual.refrescando,
        // las estaciones de SENAMHI, su nota y lo que dice su latido vienen con la carga (base)
    )
}

/**
 * Las franjas cuando llega de la red la de un rio (pedirFranjas): con el rio del estado de ahora, no con el del momento del
 * pedido. Si en medio un refresco lo dejo fuera de alerta o emergencia (o ya no esta), no se agrega y se quita la que
 * tenia: una franja naranja y su hoja diciendo "alerta" quedaban hasta el refresco siguiente.
 */
internal fun franjasConLlegada(e: EstadoMapa, llegada: FranjaDibujo): List<FranjaDibujo> {
    val otras = e.franjas.filter { it.rio.rioAna != llegada.rio.rioAna }
    val ahora = e.rios.firstOrNull { it.rioAna == llegada.rio.rioAna }?.takeIf { Cauces.esFuerte(it.estado) } ?: return otras
    return otras + llegada.copy(rio = ahora)
}

/**
 * La fecha de la ultima lectura de ANA del historial (lectura_caudal) y si se pudo leer: `consulta` null (no hizo falta
 * pedirla), con su fila, sin fila o fallida. Fallida no hay fecha ni se sabe si la hay: `leido` en false, y Semaforo.zona
 * no decide con la fecha que falta (EntradaZona.respaldoPaisLeido y respaldoDeptoLeido), como Inicio con Consulta.Fallo.
 */
internal data class Respaldo(val ms: Long?, val leido: Boolean)

internal fun respaldoDe(consulta: Result<Resultado<LecturaCaudalBreve?>>?): Respaldo =
    Respaldo(consulta?.getOrNull()?.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) }, consulta?.isSuccess != false)

/**
 * Lo que hay en la vista de ahora para la nota de la capa (zonasRio.js contar, sin margen): los rios con zonas que se ven
 * (un rio puede venir dos veces, con pedazos en azul por SENAMHI y en gris), si todavia se esperan o no se pudieron leer
 * las de algun rio a la vista, si los rios a la vista no tienen zonas y si se ven las del Mashcon.
 */
internal fun vistaDeZonas(
    vista: Caja,
    zoom: Double,
    rios: Collection<RioZonas>,
    zonas: List<ZonaDibujo>,
    esperando: Set<String>,
    fallidas: Set<String>,
    sinZonas: Set<String>,
): VistaZonas {
    val ids = if (zoom >= Cauces.ZONAS_DESDE) rios.filter { GeoJson.cajasSeCruzan(it.caja, vista) }.map { it.rioAna } else emptyList()
    val aLaVista = zonas.filter { !it.esMashcon && Cauces.zonaEnVista(it.partes, vista) }
        .map { RioALaVista(it.nombreRio, it.tono, it.porSenamhi) }.distinct()
    val vigiladas = zonas.filter { it.esMashcon }.flatMap { it.partes }
    return VistaZonas(
        zoom = zoom,
        aLaVista = aLaVista,
        buscando = ids.any { it in esperando },
        fallo = ids.any { it in fallidas },
        // "no tienen zonas" solo si ninguno las tiene (ni el Mashcon cerca: sus zonas son de otra vista)
        sinZonas = ids.isNotEmpty() && ids.all { it in sinZonas } && vigiladas.none { GeoJson.cajasSeCruzan(it.caja, vista) },
        otras = Cauces.zonaEnVista(vigiladas, vista),
    )
}

/**
 * Disco de una estacion de rio de ANA con su estado (o el del aviso hidrologico de su rio). `alDia`: la medicion
 * tiene 30 h o menos; si no, un disco tranquilo pasa a gris ("sin dato"): una medicion vieja no prueba calma.
 * `indeterminado`: el aviso que lo pinta no dice si es crecida o descenso (como mucho "atento"; la hoja lo dice).
 */
data class EstacionRioDibujo(
    val caudal: CaudalActual,
    val t: TextoRio,
    val estado: EstadoCauce,
    val fuerte: Boolean,
    val nombreRio: String,
    val porAviso: Boolean,
    val aviso: AvisoHidro?,
    val colorAviso: String?,
    val fuenteTrazo: String?,
    val alDia: Boolean = true,
    val indeterminado: Boolean = false,
)

/** La franja de atencion referencial de un rio del pais en alerta o emergencia (rio_cauce_mapa.franja). */
data class FranjaDibujo(val rio: RioDibujo, val anchoM: Int?, val poligonos: Geometria.Poligonos, val caja: Caja)

/** Una mancha del nowcasting (un nivel) con su geometria. */
data class ManchaDibujo(val nivel: Int, val mancha: NowcastMancha, val poligonos: Geometria.Poligonos, val caja: Caja)

/** El nowcasting del horizonte elegido: estado, manchas y la nota (fresco, vacio, viejo, error). */
data class NowcastDibujo(val horizonte: Int, val estado: NowcastEstado?, val manchas: List<ManchaDibujo>, val nota: Nowcast.Nota, val obtenidoEn: Long)

/** Una estacion con lluvia de la ultima hora, con su intensidad y si paso la referencia. */
data class LluviaDibujo(val e: LluviaSenamhiActual, val intensidad: String, val ref: Lluvia.Referencia)

/** El mapa de un evento El Nino y un trimestre, con sus poligonos listos. */
data class FenDibujo(val opcion: String, val periodo: String?, val trimestre: String?, val meses: String?, val poligonos: List<Fen.PoligonoFen>, val nota: String)

data class ChipNivel(val nivel: Nivel, val texto: String)

/** Todo lo que pinta la pestana Mapa. */
data class EstadoMapa(
    val cargando: Boolean = true,
    val error: String? = null,
    val capas: Set<Capa> = emptySet(),
    val centro: Posicion? = null,
    val zoomInicial: Double = 13.0,
    val ubicacion: Posicion? = null,
    val chip: ChipNivel? = null,
    val departamento: String = Departamentos.POR_DEFECTO.nombre,
    val dia: DiaMapa = DiaMapa.HOY,
    val avisosTodos: List<AvisoDibujo> = emptyList(),   // todos los vigentes; `avisos` son los del dia elegido
    val avisos: List<AvisoDibujo> = emptyList(),
    val rios: List<RioDibujo> = emptyList(),
    val mashcon: MashconDibujo? = null,
    val estacionesRio: List<EstacionRioDibujo> = emptyList(),
    val zonas: List<ZonaDibujo> = emptyList(),
    val cauceFino: Map<String, List<List<Coord>>> = emptyMap(),
    val estaciones: List<EstacionSenamhi> = emptyList(),
    val acudir: List<PuntoAcudir> = emptyList(),
    val fuentes: List<String> = emptyList(),
    val notaRios: String? = null,                         // si los niveles de ANA estan al dia (TextosMapa.notaRios)
    val corteAna: Boolean = false,                        // un corte largo de ANA (ZonaAhora.corteLargo): las hojas nombran la estacion con su fecha
    val deCache: Boolean = false,
    val obtenidoEn: Long? = null,
    val copiaEn: Long? = null,                            // la fecha mas vieja de las copias en disco que se muestran (avisos, niveles, cauces)
    val obtenidoAvisosEn: Long? = null,
    val obtenidoAcudirEn: Long? = null,
    val obtenidoEstacionesEn: Long? = null,
    // capas nuevas
    val pronostico: List<PronosticoLocalidad> = emptyList(),
    val localidadTuya: String? = null,
    val obtenidoPronosticoEn: Long? = null,
    val nowcastHorizonte: Int = Nowcast.DEFECTO,
    val nowcast: NowcastDibujo? = null,
    val lluviaAhora: List<LluviaDibujo> = emptyList(),
    val obtenidoLluviaEn: Long? = null,
    val lluviaObsOpcion: String = "ayer",
    val lluviaObsNota: String? = null,
    val lluviaObsDia: String? = null,              // dia procesado por SENAMHI (clave de la cache de imagenes)
    val lluviaObsSinServidor: Boolean = false,
    val sateliteHora: String? = null,
    val sateliteNota: String? = null,
    val fenOpcion: String = Fen.DEFECTO,
    val fen: FenDibujo? = null,
    val fenCargando: Boolean = false,
    val incidentes: List<RioIncidente> = emptyList(),
    val obtenidoIncidentesEn: Long? = null,
    val riosVigiladosNombres: Map<String, String> = emptyMap(),
    val reportes: List<ReporteVigente> = emptyList(),
    val obtenidoReportesEn: Long? = null,
    val franjas: List<FranjaDibujo> = emptyList(),
    /** Lo que hay de las zonas de los rios del pais en la vista de ahora (null sin rios del pais o antes de la primera vista). */
    val vistaZonas: VistaZonas? = null,
    /** La oracion del rio vigilado en la nota de la capa Zonas (Cauces.notaVigilados), armada con la carga; null sin el. */
    val notaVigilados: String? = null,
    /**
     * La capa «Estaciones de SENAMHI (ríos)», armada con la carga desde la misma lectura de la red que usan las zonas: sus
     * estaciones en su orden de dibujo (HidroSenamhi.paraDibujar), su nota (null si la red no se pudo leer) y cuando se leyo.
     */
    val hidroSenamhi: List<HidroSenamhi.EnMapa> = emptyList(),
    val notaHidro: String? = null,
    val obtenidoHidroEn: Long? = null,
    /**
     * Lo que dice el latido de la red (HidroSenamhi.fallasDeLatidos), de la consulta de latidos de la misma carga
     * (LecturasMapa.latidosHidro): sin otra consulta ni pedidos que compitan.
     */
    val fallasHidro: List<FallaFuente> = emptyList(),
    val errores: Map<Capa, String> = emptyMap(),          // "No se pudo cargar ..." por capa (su nota en la hoja Capas)
    val cargandoCapas: Set<Capa> = emptySet(),            // capas que estan pidiendo datos ahora mismo (solo para el indicador)
    /** Un refresco de las capas base esta en camino (cada 5 min y al volver al mapa): sin "cargando", solo la barra fina. */
    val refrescando: Boolean = false,
) {
    /** Verdadero mientras el mapa, un refresco o alguna capa pide datos (la barra fina bajo el selector de dia). */
    val cargandoAlgo: Boolean get() = cargando || refrescando || fenCargando || cargandoCapas.isNotEmpty()

    /** Si la capa esta pidiendo datos ahora (para la rueda chica junto a su interruptor). */
    fun cargandoCapa(capa: Capa): Boolean = capa in cargandoCapas || (capa == Capa.FEN && fenCargando)

    /** Lo que la hoja "Capas" dice bajo cada interruptor (la nota de render() de la web); un fallo de la capa va primero. */
    fun nota(capa: Capa): String? {
        if (capa == Capa.ZONAS) return notaZonas()
        errores[capa]?.let { return it }
        return when (capa) {
            Capa.RIOS -> notaRios
            Capa.AVISOS -> if (avisosTodos.isEmpty() && cargando) null else PronosticoMapa.notaAvisos(avisos.map { it.aviso }, dia)
            Capa.PRONOSTICO -> if (pronostico.isEmpty()) null else PronosticoMapa.nota(pronostico, dia.fechaIso())
            Capa.NOWCAST -> if (dia != DiaMapa.HOY) "El nowcasting solo vale para hoy: elige \"Hoy\" arriba del mapa para verlo." else nowcast?.nota?.texto
            Capa.LLUVIA_AHORA -> if (obtenidoLluviaEn == null) null else Lluvia.nota(lluviaAhora.map { it.e })
            Capa.LLUVIA_OBSERVADA -> if (lluviaObsSinServidor) Lluvia.SIN_SERVIDOR else lluviaObsNota
            Capa.SATELITE -> sateliteNota
            Capa.FEN -> if (fenCargando) "Leyendo el mapa del evento..." else fen?.nota
            Capa.DESBORDES -> if (obtenidoIncidentesEn == null) null else Incidentes.nota(incidentes, riosVigiladosNombres)
            Capa.REPORTES -> if (obtenidoReportesEn == null) null else if (reportes.isEmpty()) "No hay reportes vigentes de la comunidad a la vista." else "${reportes.size} ${if (reportes.size == 1) "reporte vigente" else "reportes vigentes"} de la comunidad a la vista (leídos ${Tiempo.horaCorta(obtenidoReportesEn)})."
            // lo que marca la red y, despues, lo que dice su latido (map/saludCapas.js notaConFallas): sin marcar la capa como caida
            Capa.HIDRO_SENAMHI -> (listOfNotNull(notaHidro) + fallasHidro.map { it.texto }).joinToString(" ").ifBlank { null }
            else -> null
        }
    }

    /**
     * La nota de la capa Zonas (render() de map/layers/zonasRio.js): primero la oracion del rio vigilado (Cauces.notaVigilados:
     * sus senales, o que no tiene medicion reciente de ANA), lo que no se pudo cargar, la oracion de los rios del pais en
     * alerta o emergencia con aura y franja (Cauces.notaAuras) y lo que hay de las zonas de los rios del pais en la vista de
     * ahora (Cauces.notaZonasPais; sigue a la vista tambien tras una recarga).
     */
    private fun notaZonas(): String? {
        val fuertes = rios.filter { Cauces.esFuerte(it.estado) }.map { it.nombre }
        return listOfNotNull(
            notaVigilados,
            errores[Capa.ZONAS],
            Cauces.notaAuras(fuertes, franjas.map { it.rio.nombre }),
            vistaZonas?.let { Cauces.notaZonasPais(it) },
        ).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
    }

    /** Chip corto sobre el mapa del nowcasting (solo con la capa prendida y "Hoy"). */
    val chipNowcast: String? get() = if (Capa.NOWCAST in capas && dia == DiaMapa.HOY) nowcast?.nota?.corto else null

    /** Las capas prendidas que no se pudieron cargar (o solo en parte), en el orden del panel. */
    val capasConFallo: List<Capa> get() = Capa.entries.filter {
        it in capas && (errores.containsKey(it) || (it == Capa.ZONAS && vistaZonas?.fallo == true))
    }

    /** Chip sobre el mapa si falla una capa prendida (android18); el detalle es la nota de la capa en la hoja Capas. */
    val chipFallo: String? get() = TextosMapa.chipFallo(capasConFallo)
}

/**
 * De donde puede fallar cada capa: una capa puede tener varios origenes (las zonas del Mashcon y las franjas son la capa
 * Zonas) y su nota junta los fallos de todos, sin que el exito de uno borre el fallo de otro. Las zonas de los rios del pais
 * no van aqui: su nota dice si no se pudieron leer las de la vista de ahora (Cauces.notaZonasPais).
 */
internal enum class Origen(val capa: Capa) {
    AVISOS(Capa.AVISOS),
    CAUDALES(Capa.RIOS),
    CAUCES(Capa.RIOS),
    MASHCON(Capa.RIOS),
    ZONAS_MASHCON(Capa.ZONAS),
    FRANJAS(Capa.ZONAS),
    HIDRO_SENAMHI(Capa.HIDRO_SENAMHI),
    ESTACIONES(Capa.ESTACIONES),
    ACUDIR(Capa.ACUDIR),
}

/**
 * Los fallos de las consultas de una carga por origen: cada fallo parcial es la nota de su capa (android18; antes solo
 * salia al pie de la hoja Capas, entre las fuentes). `fallo` arma el texto para la persona con la etiqueta del registro, la
 * frase y la causa (MapaViewModel.fallo: ErrorConsulta.paraPersona). Un origen que se leyo queda en null (borra su fallo).
 */
internal fun fallosDeCarga(l: LecturasMapa, fallo: (donde: String, base: String, causa: Throwable?) -> String): Map<Origen, String?> = mapOf(
    Origen.AVISOS to l.avisos.exceptionOrNull()?.let { fallo("avisos", "No se pudieron leer los avisos de SENAMHI.", it) },
    Origen.CAUDALES to l.caudales.exceptionOrNull()?.let { fallo("caudales", "No se pudieron leer los niveles de los ríos de ANA.", it) },
    Origen.CAUCES to l.cauces.exceptionOrNull()?.let { fallo("cauces", "No se pudieron leer los trazos de los ríos.", it) },
    Origen.MASHCON to (l.vigilados.exceptionOrNull() ?: l.senalesVigilado.exceptionOrNull())?.let { fallo("mashcon", "No se pudo leer el río Mashcón.", it) },
    Origen.ZONAS_MASHCON to l.zonasVigilado.exceptionOrNull()?.let { fallo("zonas_mashcon", "No se pudieron leer las zonas del río Mashcón.", it) },
    Origen.HIDRO_SENAMHI to l.hidro.exceptionOrNull()?.let { fallo("hidro_senamhi", HidroSenamhi.FALLO_CARGA, it) },
)

/** La nota de fallo de `capa` con los fallos de sus origenes (`fallos`; sin ninguno, null): no se borran entre si. */
internal fun notaDeFallos(fallos: Map<Origen, String>, capa: Capa): String? =
    Origen.entries.filter { it.capa == capa }.mapNotNull { fallos[it] }.distinct().joinToString(" ").ifEmpty { null }

/**
 * Lo que arma una carga completa fuera del hilo principal: el estado y lo que el ViewModel aplica en el hilo
 * principal (los fallos por origen y lo que usan las zonas de los rios del pais: sus rios, la red de SENAMHI y el corte de ANA).
 */
private class Armado(
    val estado: EstadoMapa,
    val fallos: Map<Origen, String?>,
    val riosZonas: Map<String, RioZonas> = emptyMap(),
    val senamhi: HidroSenamhi.PorRio = HidroSenamhi.PorRio.VACIO,
    val ctxZonas: CtxZonas = CtxZonas(),
    /** Lo que se leyo para armarlo: con esto se vuelve a armar con otra hora sin red (null si no se pudo leer nada). */
    val lecturas: LecturasMapa? = null,
) {
    constructor(a: ArmadoMapa, fallos: Map<Origen, String?>, lecturas: LecturasMapa?) :
        this(a.estado, fallos, a.riosZonas, a.senamhi, a.ctxZonas, lecturas)
}

/**
 * ViewModel del mapa nativo: baja los datos (Supabase), los convierte a geometria fuera del hilo
 * principal y sigue la vista (zonas, trazo fino, estaciones, puntos de acudir y reportes solo para lo
 * que se ve). Las capas apagadas no piden nada; al prenderlas se pide lo suyo una vez (el nowcasting
 * cada 2 min y el satelite cada 30 min mientras sigan prendidos). Las capas base (avisos, rios, zonas y el
 * nivel de tu zona) se vuelven a armar cada 5 min con la hora de ahora, como la web. El ViewModel sobrevive
 * al cambio de pestana y a la app en segundo plano (Navigation guarda la entrada con saveState): por eso
 * esos sondeos solo corren con el mapa a la vista (`visible`, que MapaScreen marca en ON_START y ON_STOP)
 * y, al volver, se refrescan una vez si ya toca (android14).
 */
class MapaViewModel(app: Application) : AndroidViewModel(app) {
    private val contenedor = (app as SifecApp).contenedor
    private val repo = contenedor.repositorio
    private val ajustes = contenedor.ajustes

    private val _estado = MutableStateFlow(EstadoMapa())
    val estado: StateFlow<EstadoMapa> = _estado

    private var trabajoVista: Job? = null
    /** Los rios del pais cuyas zonas ya estan pintadas o pedidas, cada uno con el pedido que lo marco (MarcasPedido). */
    private val zonasPedidas = MarcasPedido()
    private val finosPedidos = mutableSetOf<String>()
    private val franjasPedidas = mutableSetOf<String>()
    private var ultimaCajaAcudir: Caja? = null
    private var ultimaCajaEstaciones: Caja? = null
    private var ultimaCajaReportes: Caja? = null
    private var reportesPedidosEn = 0L

    // ---- zonas de los rios del pais (zonasRio.js seguirZonas); todo se toca solo en el hilo principal ----
    /** Los rios del pais con trazo (todos, con o sin lectura de ANA) y lo que necesitan sus zonas; los arma cada carga. */
    private var riosZonas: Map<String, RioZonas> = emptyMap()
    private var redSenamhi: HidroSenamhi.PorRio = HidroSenamhi.PorRio.VACIO
    private var ctxZonas = CtxZonas()
    /**
     * Sube cuando una carga pone su estado (aplicar, junto con riosZonas, redSenamhi y ctxZonas): unas zonas armadas con el
     * estado anterior ya no se pintan (se vuelven a pedir de lo ya leido).
     */
    private var generacionZonas = 0
    /** Sube al empezar cada aplicar: uno que empezo antes y sigue armando ya no escribe (la carga mas nueva manda). */
    private var turnoAplicar = 0
    /** Lo ya leido de las zonas de cada rio: al volver a la vista y con cada carga se pintan sin pedirlas. */
    private val memoriaZonas = MemoriaZonas(MAX_RIOS_LEIDOS)
    private val esperandoZonas = MarcasPedido()           // pedidas sin respuesta todavia
    private val fallidasZonas = mutableSetOf<String>()    // fallaron: se vuelven a pedir al mover el mapa
    private val sinZonasRios = mutableSetOf<String>()     // respondieron sin zonas
    private var ultimaVista: Pair<Caja, Double>? = null
    private var trabajoNotaZonas: Job? = null

    private var trabajoCarga: Job? = null
    private var trabajoNowcast: Job? = null
    private var trabajoFen: Job? = null
    private var trabajoSatelite: Job? = null
    private var pronosticoPedido = false
    private var lluviaPedida = false
    private var incidentesPedidos = false
    private var opciones: Map<String, String> = emptyMap()
    /** El mapa se ve (entre ON_START y ON_STOP de la pantalla): los sondeos solo corren asi. */
    private val visible = MutableStateFlow(true)
    /** El ultimo fallo de cada origen (Origen); la nota de una capa los junta. Solo se toca en el hilo principal. */
    private val fallos = HashMap<Origen, String>()
    /** El departamento y el centro de la ultima carga completa: el refresco vuelve a armar lo mismo con la hora de ahora. */
    private var cargaDe: Pair<String, Coord>? = null
    /** Cuando empezo la ultima carga completa o el ultimo refresco: el refresco siguiente va RECARGA_CADA_MS despues. */
    private var cargadoEn: Long? = null
    /**
     * Lo que leyo la ultima carga aplicada, ya liviano (LecturasMapa.livianas: los trazos y las zonas del Mashcon
     * convertidos, sin sus GeoJSON crudos): al volver al mapa se vuelve a armar con la hora de ahora, sin red.
     */
    private var ultimasLecturas: LecturasMapa? = null
    /** Cuantos pedidos de cada capa estan en curso (conCarga): el indicador se apaga con el ultimo. Solo en el hilo principal. */
    private var cargasCapa: Map<Capa, Int> = emptyMap()
    private var trabajoRearmado: Job? = null

    private companion object {
        /** Cuantos rios con zonas guardan sus zonas ya leidas (con su forma) ademas de los pintados, que nunca se sueltan. */
        const val MAX_RIOS_LEIDOS = 8
        const val REPORTES_CADA_MS = 2 * 60_000L
        const val NOWCAST_CADA_MS = 2 * 60_000L
        const val SATELITE_CADA_MS = 30 * 60_000L
        /** Cada cuanto se vuelven a armar las capas base con el mapa a la vista (la web: zonasRio.js refreshMs, 5 min). */
        const val RECARGA_CADA_MS = 5 * 60_000L
    }

    init {
        cargar()
        // El ViewModel sobrevive al cambio de pestana (Navigation guarda la entrada con saveState): si la
        // persona cambia de ciudad o prende "Usar mi ubicacion" en Inicio, el mapa se recarga y se recentra.
        viewModelScope.launch {
            ajustes.zona.drop(1).collect { cargar() }
        }
        // cada 5 min con el mapa a la vista (y al volver, si ya paso ese tiempo desde la ultima carga) se vuelve a armar todo
        // con la hora de ahora, como la web recarga sus capas: una lectura de ANA o de SENAMHI que dejo de ser fresca ya no
        // sostiene una zona en azul ni un "nivel normal" en su hoja
        viewModelScope.launch {
            Sondeo.repetir(visible, RECARGA_CADA_MS, System::currentTimeMillis, ultimaFuera = { cargadoEn }) { refrescar() }
        }
    }

    fun cargar() {
        trabajoCarga?.cancel()
        trabajoRearmado?.cancel()
        cargadoEn = System.currentTimeMillis()
        trabajoCarga = viewModelScope.launch {
            _estado.update { it.copy(cargando = true, error = null) }
            val conf = ajustes.actual()
            val app = getApplication<Application>()
            val posicion = (if (conf.usarGps && Ubicacion.tienePermiso(app)) Ubicacion.actual(app) else null)?.takeIf { Ubicacion.enPeru(it) }
            // departamentoDe ya cae solo en la capital mas cercana si la consulta falla y deja pasar unicamente la
            // cancelacion: sin runCatching aqui, una carga reemplazada (otra zona elegida mientras esperaba la red)
            // se detiene en vez de seguir con su centro y su posicion viejos
            // sin posicion (sin permiso o sin senal), la zona efectiva: con "Usar mi ubicacion", el ultimo departamento
            // donde el GPS ubico el telefono (Inicio lo guarda); si no, el elegido. Es la "Mi zona" de Alertas.
            val departamento = posicion?.let { repo.departamentoDe(it.lat, it.lon) } ?: conf.zonaEfectiva
            val depto = Departamentos.porNombre(departamento) ?: Departamentos.POR_DEFECTO
            val centro = posicion ?: Posicion(depto.lat, depto.lon)
            opciones = Capa.opcionesDesdeClaves(conf.capasMapa)
            val capas = Capa.desdeClaves(conf.capasMapa)
            ensureActive()   // reemplazada por otra carga: no escribe su centro (la nueva copia centro y ubicacion de aqui)
            _estado.update {
                it.copy(
                    capas = capas, centro = centro, ubicacion = posicion, departamento = departamento, zoomInicial = 13.0,
                    nowcastHorizonte = opciones["nowcast"]?.toIntOrNull()?.takeIf { h -> Nowcast.HORIZONTES.any { x -> x.minutos == h } } ?: Nowcast.DEFECTO,
                    lluviaObsOpcion = Lluvia.observada(opciones["lluviaobs"]).clave,
                    fenOpcion = Fen.normalizar(opciones["fen"]),
                )
            }
            val centroCarga = Coord(centro.lat, centro.lon)
            cargaDe = departamento to centroCarga
            val previa = ultimasLecturas?.anaDirecta
            val (armado, tAna) = withContext(Dispatchers.IO) { armar(departamento, centroCarga, this@launch, previa) }
            ensureActive()
            aplicar(armado, centroCarga, refresco = false)
            conAnaAlLlegar(tAna, armado.lecturas, centroCarga)
        }
    }

    /**
     * Vuelve a armar la ultima carga completa (el mismo departamento y el mismo centro) con la hora de ahora: sin mover el
     * mapa, sin "cargando" y sin cerrar la hoja abierta (MapaScreen la vuelve a buscar en el estado nuevo), con la barra
     * fina mientras llega. Aunque el Repositorio sirva su copia, la hora nueva decide si una lectura sigue siendo fresca.
     * Con una carga completa en curso no hace nada: esa ya trae la hora nueva.
     */
    private fun refrescar() {
        if (trabajoCarga?.isActive == true) return
        val (departamento, centro) = cargaDe ?: return
        cargadoEn = System.currentTimeMillis()
        trabajoCarga = viewModelScope.launch {
            _estado.update { it.copy(refrescando = true) }
            val (armado, tAna) = try {
                val previa = ultimasLecturas?.anaDirecta
                val leido = withContext(Dispatchers.IO) { armar(departamento, centro, this@launch, previa) }
                ensureActive()
                aplicar(leido.first, centro, refresco = true)
                leido
            } finally {
                _estado.update { it.copy(refrescando = false) }
            }
            conAnaAlLlegar(tAna, armado.lecturas, centro)
        }
    }

    /**
     * La lectura de ANA desde el telefono de una carga ya aplicada (la carga no la espera: leer), cuando llega: lo leido se
     * vuelve a armar con ella (conAnaDirecta: la union de caudales, sus alertas de rio y su linea de Fuentes, fuera del hilo
     * principal) y se aplica como un refresco, si mientras se armaba no empezo a aplicarse otra carga.
     */
    private suspend fun conAnaAlLlegar(tAna: Deferred<CaudalesAna?>?, leidas: LecturasMapa?, centro: Coord) {
        if (tAna == null || leidas == null) return
        val ana = tAna.await()
        val turno = turnoAplicar
        armarEnSuTurno(turno, { turnoAplicar }, Dispatchers.Default, { leidas.conAnaDirecta(ana).let { l -> l to armarMapa(l, System.currentTimeMillis()) } }) { (l, a) ->
            aplicar(Armado(a, emptyMap(), l), centro, refresco = true)
        }
    }

    /**
     * Pone en el estado, en el hilo principal, lo que armo una carga completa o un refresco. Las zonas del pais que ya se
     * ven se vuelven a pintar con el estado nuevo desde lo ya leido (sin parpadeo, sin red y sin cerrar la hoja abierta);
     * las demas se piden al revisar la vista. Una carga completa pide de nuevo los trazos finos y las franjas de los rios
     * recien armados y lo que necesitan las capas prendidas. Un refresco deja los trazos finos (son solo la forma: el color
     * es el del rio) y las franjas de los rios que siguen en alerta o emergencia, con su estado de ahora, y pide las que
     * falten; no toca las demas capas (cada una tiene su propio sondeo).
     */
    private suspend fun aplicar(armado: Armado, centro: Coord, refresco: Boolean) {
        val base = armado.estado
        val turno = ++turnoAplicar
        // las zonas del pais que se ven, armadas con el estado nuevo desde lo ya leido; un rio pintado sin su memoria se arma
        // con sus pedazos sin la hidrometria de SENAMHI (nunca con el tono viejo ni quitandolo) y se vuelve a pedir. Si
        // mientras se arman se pinta otro rio (un pedido de la vista que termino en medio), tambien se arma
        val conMemoria = HashSet<String>()
        val repintadas = rearmarPintados(::riosPintados) { faltan ->
            val pintadasPorRio = _estado.value.zonas.asSequence().filter { !it.esMashcon && it.rioAna in faltan }.groupBy { it.rioAna }
            val entradas = faltan.map { id -> Triple(id, memoriaZonas.filas(id), pintadasPorRio[id].orEmpty()) }
            val armadas = withContext(Dispatchers.Default) {
                entradas.associate { (id, filas, pintadas) ->
                    val rio = armado.riosZonas[id]
                    id to when {
                        rio == null -> emptyList()
                        filas != null -> zonasDelRio(rio, filas, armado.senamhi, armado.ctxZonas)
                        else -> zonasSinMemoria(rio, pintadas, armado.ctxZonas)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            // otra carga empezo a aplicarse mientras tanto: manda esa
            if (turno != turnoAplicar) null else armadas.also { conMemoria += entradas.filter { it.second != null }.map { it.first } }
        } ?: return
        // recien aqui el estado nuevo de las zonas, junto con la escritura: un pintarZonas que empezo mientras se armaban
        // tomo la generacion vieja y no pinta (sus rios se vuelven a pintar de lo ya leido con el estado nuevo)
        riosZonas = armado.riosZonas; redSenamhi = armado.senamhi; ctxZonas = armado.ctxZonas
        ++generacionZonas
        armado.lecturas?.let { ultimasLecturas = it }
        if (!refresco) { franjasPedidas.clear(); finosPedidos.clear() }
        zonasPedidas.limpiar(); zonasPedidas.marcar(repintadas.keys.filter { it in conMemoria })
        esperandoZonas.limpiar(); fallidasZonas.clear(); sinZonasRios.clear()
        _estado.update { actual -> estadoTrasCarga(base, actual, repintadas.values.flatten(), centro, refresco) }
        // las franjas que ya no estan se vuelven a pedir si su rio vuelve a estar en alerta o emergencia
        if (refresco) franjasPedidas.retainAll(_estado.value.franjas.map { it.rio.rioAna }.toSet())
        for ((origen, texto) in armado.fallos) anotar(origen, texto)
        if (!refresco) cargarCapasActivas() else {
            if (Capa.ZONAS in _estado.value.capas) pedirFranjas()
        }
        // la vista de ahora con los datos nuevos: pide lo que falte y la nota de las zonas vuelve a decir lo que se ve
        ultimaVista?.let { (caja, zoom) -> vistaCambio(caja, zoom) }
    }

    /** Los rios del pais con zonas pintadas (sin el Mashcon). */
    private fun riosPintados(): Set<String> = _estado.value.zonas.asSequence().filter { !it.esMashcon }.map { it.rioAna }.toSet()

    /**
     * MapaScreen avisa si el mapa se ve (ON_START) o no (ON_STOP): los sondeos se pausan con el mapa oculto. Al volver,
     * si la ultima carga tiene mas de RECARGA_CADA_MS, lo ya leido se vuelve a armar enseguida con la hora de ahora
     * mientras el sondeo trae el refresco (rearmarAlVolver).
     */
    fun visible(si: Boolean) = avisarVisible(visible, si, ::rearmarAlVolver)

    /**
     * Al volver al mapa despues de mas de RECARGA_CADA_MS (otra pestana, la app al fondo): vuelve a armar enseguida y sin
     * red lo ultimo leido con la hora de ahora (los tonos de las zonas, el chip, las estaciones), para que el estado de hace
     * horas no se vea como si fuera de ahora mientras llega el refresco que lanza el sondeo, con la barra fina. Con una
     * carga completa en curso (otra zona) no hace nada, y si en medio se aplica otra carga, no escribe: manda esa.
     */
    private fun rearmarAlVolver() {
        val l = ultimasLecturas ?: return
        val ahora = System.currentTimeMillis()
        val e = _estado.value
        if (!debeRearmarAlVolver(ahora, cargadoEn, e.cargando, e.departamento, l.departamento, RECARGA_CADA_MS)) return
        val turno = turnoAplicar
        trabajoRearmado?.cancel()
        trabajoRearmado = viewModelScope.launch {
            armarEnSuTurno(turno, { turnoAplicar }, Dispatchers.Default, { armarMapa(l, ahora) }) { a ->
                aplicar(Armado(a, emptyMap(), l), l.centro, refresco = true)
            }
        }
    }

    /** Pide una vez lo que necesitan las capas prendidas que no dependen de la vista. */
    private fun cargarCapasActivas() {
        val capas = _estado.value.capas
        if (Capa.PRONOSTICO in capas) pedirPronostico()
        if (Capa.NOWCAST in capas) seguirNowcast()
        if (Capa.LLUVIA_AHORA in capas) pedirLluviaAhora()
        if (Capa.LLUVIA_OBSERVADA in capas) pedirLluviaObservada()
        if (Capa.SATELITE in capas) pedirSatelite()
        if (Capa.FEN in capas) pedirFen()
        if (Capa.DESBORDES in capas) pedirIncidentes()
        if (Capa.ZONAS in capas) pedirFranjas()
    }

    private fun guardarCapas() {
        val e = _estado.value
        val ops = mapOf("nowcast" to e.nowcastHorizonte.toString(), "lluviaobs" to e.lluviaObsOpcion, "fen" to e.fenOpcion)
        opciones = ops
        viewModelScope.launch { ajustes.guardarCapasMapa(Capa.aClaves(e.capas, ops)) }
    }

    /**
     * "Ver el río en el mapa" desde Inicio enciende las capas de los rios y de sus zonas si estaban apagadas (App.jsx verRio:
     * mostrar("rio") y mostrar("zona")): el rio que se pide ver se ve.
     */
    fun encenderCapasDelRio() {
        listOf(Capa.RIOS, Capa.ZONAS).filter { it !in _estado.value.capas }.forEach { alternarCapa(it) }
    }

    /** Apaga o prende una capa y lo recuerda en Ajustes; al prender, pide lo suyo (si aun no esta). */
    fun alternarCapa(capa: Capa) {
        val prende = capa !in _estado.value.capas
        val nuevas = _estado.value.capas.let { if (prende) it + capa else it - capa }
        _estado.update { it.copy(capas = nuevas) }
        guardarCapas()
        if (prende) when (capa) {
            Capa.PRONOSTICO -> pedirPronostico()
            Capa.NOWCAST -> seguirNowcast()
            Capa.LLUVIA_AHORA -> pedirLluviaAhora()
            Capa.LLUVIA_OBSERVADA -> pedirLluviaObservada()
            Capa.SATELITE -> pedirSatelite()
            Capa.FEN -> pedirFen()
            Capa.DESBORDES -> pedirIncidentes()
            Capa.ZONAS -> {
                pedirFranjas()
                // las zonas de los rios del pais de la vista de ahora, sin esperar a que se mueva el mapa
                ultimaVista?.let { (caja, zoom) -> vistaCambio(caja, zoom) }
            }
            else -> {}
        } else when (capa) {
            Capa.NOWCAST -> { trabajoNowcast?.cancel(); trabajoNowcast = null }
            Capa.FEN -> { trabajoFen?.cancel(); trabajoFen = null; _estado.update { it.copy(fenCargando = false) } }
            Capa.SATELITE -> { trabajoSatelite?.cancel(); trabajoSatelite = null }
            else -> {}
        }
    }

    /** Vuelve a las capas de fabrica (boton "Restablecer" de la hoja Capas); cada cambio pasa por alternarCapa. */
    fun restablecerCapas() {
        for (capa in Capa.entries) if ((capa in _estado.value.capas) != capa.deFabrica) alternarCapa(capa)
    }

    /** El selector Hoy / Manana / Pasado: mueve a la vez los avisos (por su fecha) y el pronostico. */
    fun elegirDia(dia: DiaMapa) {
        _estado.update { e ->
            val delDia = PronosticoMapa.avisosDelDia(e.avisosTodos.map { it.aviso }, dia).toSet()
            e.copy(dia = dia, avisos = e.avisosTodos.filter { it.aviso in delDia })
        }
    }

    fun elegirHorizonteNowcast(min: Int) {
        if (min == _estado.value.nowcastHorizonte) return
        _estado.update { it.copy(nowcastHorizonte = min, nowcast = null) }
        guardarCapas()
        if (Capa.NOWCAST in _estado.value.capas) seguirNowcast()
    }

    fun elegirLluviaObservada(clave: String) {
        val c = Lluvia.observada(clave)
        if (c.clave == _estado.value.lluviaObsOpcion) return
        _estado.update { it.copy(lluviaObsOpcion = c.clave, lluviaObsNota = null, lluviaObsSinServidor = false) }
        guardarCapas()
        if (Capa.LLUVIA_OBSERVADA in _estado.value.capas) pedirLluviaObservada()
    }

    fun elegirFen(valor: String) {
        val v = Fen.normalizar(valor)
        if (v == _estado.value.fenOpcion) return
        _estado.update { it.copy(fenOpcion = v, fen = null) }
        guardarCapas()
        if (Capa.FEN in _estado.value.capas) pedirFen()
    }

    private fun conError(capa: Capa, texto: String?) = _estado.update { e -> e.copy(errores = if (texto == null) e.errores - capa else e.errores + (capa to texto)) }

    /** Fallo (o exito, con null) de un origen: la nota de su capa junta los fallos de todos sus origenes. */
    private fun anotar(origen: Origen, texto: String?) {
        if (texto == null) fallos.remove(origen) else fallos[origen] = texto
        conError(origen.capa, notaDeFallos(fallos, origen.capa))
    }

    /**
     * Texto de un fallo para la pantalla (ErrorConsulta.paraPersona): la frase y el consejo justo (revisar la
     * conexion, intentar en un momento, actualizar la app), nunca el host de Supabase ni el detalle de la
     * excepcion, que va solo al registro del sistema con la etiqueta `donde`.
     */
    private fun fallo(donde: String, base: String, e: Throwable?): String {
        // una carga reemplazada no es un fallo (runCatching de armar tambien atrapa la cancelacion): no se registra
        if (e != null && e !is CancellationException) ErrorConsulta.registrar("mapa.$donde", e)
        return ErrorConsulta.paraPersona(e, base)
    }

    /** Marca (o desmarca) que la capa esta pidiendo datos; solo mueve el indicador, no cambia ningun dato. */
    private fun cargandoCapa(capa: Capa, si: Boolean) {
        // un contador por capa: un pedido viejo que termina (su finally) no apaga el indicador de uno nuevo de la misma capa
        cargasCapa = conCarga(cargasCapa, capa, si)
        val activas = cargasCapa.keys
        _estado.update { e -> if (e.cargandoCapas == activas) e else e.copy(cargandoCapas = activas) }
    }

    // ---- pronostico por localidad ----
    private fun pedirPronostico() {
        if (pronosticoPedido) return
        pronosticoPedido = true
        viewModelScope.launch {
            cargandoCapa(Capa.PRONOSTICO, true)
            try {
                val r = withContext(Dispatchers.IO) { repo.pronosticoMapa() }
                val filas = r.dato.filter { it.lat != null && it.lon != null && it.fecha != null }
                _estado.update { e ->
                    val c = e.centro
                    e.copy(pronostico = filas, obtenidoPronosticoEn = r.obtenidoEn, localidadTuya = c?.let { PronosticoMapa.localidadCercana(filas, it.lat, it.lon) })
                }
                conError(Capa.PRONOSTICO, null)
            } catch (ex: CancellationException) {
                pronosticoPedido = false
                throw ex
            } catch (ex: Exception) {
                pronosticoPedido = false
                conError(Capa.PRONOSTICO, fallo("pronostico", "No se pudo cargar el pronóstico por localidad.", ex))
            } finally {
                cargandoCapa(Capa.PRONOSTICO, false)
            }
        }
    }

    // ---- nowcasting (cada 2 min mientras la capa este prendida y el mapa se vea) ----
    private fun seguirNowcast() {
        trabajoNowcast?.cancel()
        trabajoNowcast = viewModelScope.launch {
            Sondeo.repetir(visible, NOWCAST_CADA_MS, System::currentTimeMillis) { pedirNowcast() }
        }
    }

    private suspend fun pedirNowcast() {
        val h = _estado.value.nowcastHorizonte
        // el indicador solo la primera vez (o al cambiar de horizonte): el refresco de cada 2 min es silencioso
        val primera = _estado.value.nowcast == null
        if (primera) cargandoCapa(Capa.NOWCAST, true)
        try {
            val rEstado = runCatching { withContext(Dispatchers.IO) { repo.nowcastEstado() } }
            val rManchas = runCatching { withContext(Dispatchers.IO) { repo.nowcastVigente(h) } }
            // runCatching tambien atrapa la cancelacion (capa apagada u otro horizonte): esa consulta ya no escribe
            currentCoroutineContext().ensureActive()
            val ahora = System.currentTimeMillis()
            val e = rEstado.getOrNull()?.dato?.firstOrNull { it.horizonte_min == h }
            val manchas = rManchas.getOrNull()?.dato
            val nota = Nowcast.nota(e, manchas?.size, h, ahora)
            val dibujos = if (nota.estado == Nowcast.EstadoNota.FRESCO) withContext(Dispatchers.Default) {
                (manchas ?: emptyList()).mapNotNull { m ->
                    val geo = GeoJson.parsear(m.geojson) as? Geometria.Poligonos ?: return@mapNotNull null
                    val caja = GeoJson.caja(geo) ?: return@mapNotNull null
                    ManchaDibujo(m.nivel, m, geo, caja)
                }.sortedBy { it.nivel }
            } else emptyList()
            _estado.update { it.copy(nowcast = NowcastDibujo(h, e, dibujos, nota, ahora)) }
        } finally {
            if (primera) cargandoCapa(Capa.NOWCAST, false)
        }
    }

    // ---- lluvia de la ultima hora ----
    private fun pedirLluviaAhora() {
        if (lluviaPedida && System.currentTimeMillis() - (_estado.value.obtenidoLluviaEn ?: 0L) < 5 * 60_000L) return
        lluviaPedida = true
        viewModelScope.launch {
            cargandoCapa(Capa.LLUVIA_AHORA, true)
            try {
                val r = withContext(Dispatchers.IO) { repo.lluviaAhora() }
                val lista = withContext(Dispatchers.Default) {
                    r.dato.filter { it.lat != null && it.lon != null && it.pp_1h != null }
                        .map { LluviaDibujo(it, Lluvia.intensidad(it.pp_1h) ?: "sin lluvia", Lluvia.referencia(it)) }
                        .sortedWith(compareBy<LluviaDibujo> { if (it.ref.pasa) 1 else 0 }.thenBy { it.e.pp_1h ?: 0.0 })
                }
                _estado.update { it.copy(lluviaAhora = lista, obtenidoLluviaEn = r.obtenidoEn) }
                conError(Capa.LLUVIA_AHORA, null)
            } catch (ex: CancellationException) {
                lluviaPedida = false
                throw ex
            } catch (ex: Exception) {
                lluviaPedida = false
                conError(Capa.LLUVIA_AHORA, fallo("lluvia_ahora", "No se pudo cargar la lluvia de las estaciones.", ex))
            } finally {
                cargandoCapa(Capa.LLUVIA_AHORA, false)
            }
        }
    }

    // ---- lluvia observada (WMS de SENAMHI): de que dias es (latido) y si el servidor responde ----
    private fun pedirLluviaObservada() {
        viewModelScope.launch {
            cargandoCapa(Capa.LLUVIA_OBSERVADA, true)
            try {
                val c = Lluvia.observada(_estado.value.lluviaObsOpcion)
                val resumen = runCatching { withContext(Dispatchers.IO) { repo.latido("lluvia_nacional") } }.getOrNull()?.dato?.resumen as? JsonObject
                fun campo(k: String) = (resumen?.get(k) as? JsonPrimitive)?.content?.takeIf { it != "null" }
                val nota = Lluvia.notaObservada(c, campo("prec_1"), campo("prec_1_ac07d_desde"), campo("prec_1_ac07d"))
                _estado.update { it.copy(lluviaObsNota = nota, lluviaObsDia = campo("prec_1"), lluviaObsSinServidor = false) }
                // una imagen de prueba (el pais a zoom 5): si falla, la capa lo dice (como tileerror en la web)
                val responde = repo.pruebaWms(FuenteWmsSenamhi.urlPrueba(c))
                if (!responde) _estado.update { it.copy(lluviaObsSinServidor = true) }
            } finally {
                cargandoCapa(Capa.LLUVIA_OBSERVADA, false)
            }
        }
    }

    // ---- lluvia por satelite (NASA GIBS): la hora del dato mas reciente, cada 30 min mientras el mapa se vea ----
    private fun pedirSatelite() {
        trabajoSatelite?.cancel()
        trabajoSatelite = viewModelScope.launch {
            Sondeo.repetir(visible, SATELITE_CADA_MS, System::currentTimeMillis) { consultarSatelite() }
        }
    }

    private suspend fun consultarSatelite() {
        cargandoCapa(Capa.SATELITE, true)
        try {
            val hora = repo.horaSatelite()
            _estado.update { it.copy(sateliteHora = hora, sateliteNota = Lluvia.notaSatelite(hora, 13.0)) }
            conError(Capa.SATELITE, null)
        } catch (ex: CancellationException) {
            throw ex   // capa apagada o ViewModel limpiado: no es un fallo de NASA
        } catch (ex: Exception) {
            _estado.update { it.copy(sateliteHora = null, sateliteNota = null) }
            conError(Capa.SATELITE, fallo("satelite", "No se pudo consultar las imágenes de NASA GIBS.", ex))
        } finally {
            cargandoCapa(Capa.SATELITE, false)
        }
    }

    /** La nota del satelite menciona el zoom ("aleja el mapa"): se recalcula al parar el mapa. */
    fun zoomSatelite(zoom: Double) {
        val e = _estado.value
        if (Capa.SATELITE !in e.capas || e.errores.containsKey(Capa.SATELITE)) return
        val nota = Lluvia.notaSatelite(e.sateliteHora, zoom)
        if (nota != e.sateliteNota) _estado.update { it.copy(sateliteNota = nota) }
    }

    // ---- El Nino pasados ----
    private fun pedirFen() {
        trabajoFen?.cancel()
        val opcion = _estado.value.fenOpcion
        if (_estado.value.fen?.opcion == opcion) return
        trabajoFen = viewModelScope.launch {
            _estado.update { it.copy(fenCargando = true) }
            try {
                val (periodo, trimestre) = Fen.partir(opcion)
                val r = withContext(Dispatchers.IO) { repo.mapaFen(periodo ?: "", trimestre ?: "") }
                val m = r.dato
                val poligonos = withContext(Dispatchers.Default) { Fen.poligonos(m?.geojson) }
                val dibujo = if (m == null || poligonos.isEmpty()) FenDibujo(opcion, periodo, trimestre, null, emptyList(), "No hay mapa para ese evento y trimestre.")
                else FenDibujo(opcion, m.periodo ?: periodo, m.trimestre ?: trimestre, m.meses, poligonos, Fen.nota(m.periodo ?: periodo, m.trimestre ?: trimestre, m.meses))
                _estado.update { it.copy(fen = dibujo, fenCargando = false) }
                conError(Capa.FEN, null)
            } catch (ex: CancellationException) {
                throw ex   // otro evento elegido o capa apagada: el pedido nuevo (o alternarCapa) pone fenCargando
            } catch (ex: Exception) {
                _estado.update { it.copy(fenCargando = false) }
                conError(Capa.FEN, fallo("fen", "No se pudo cargar el mapa del evento.", ex))
            }
        }
    }

    // ---- desbordes y danos pasados ----
    private fun pedirIncidentes() {
        if (incidentesPedidos) return
        incidentesPedidos = true
        viewModelScope.launch {
            cargandoCapa(Capa.DESBORDES, true)
            try {
                val r = withContext(Dispatchers.IO) { repo.incidentesRio() }
                _estado.update { it.copy(incidentes = r.dato, obtenidoIncidentesEn = r.obtenidoEn) }
                conError(Capa.DESBORDES, null)
            } catch (ex: CancellationException) {
                incidentesPedidos = false
                throw ex
            } catch (ex: Exception) {
                incidentesPedidos = false
                conError(Capa.DESBORDES, fallo("desbordes", "No se pudieron cargar los desbordes pasados.", ex))
            } finally {
                cargandoCapa(Capa.DESBORDES, false)
            }
        }
    }

    // ---- franja de atencion de los rios del pais en alerta o emergencia ----
    private fun pedirFranjas() {
        val fuertes = _estado.value.rios.filter { Cauces.esFuerte(it.estado) && it.rioAna !in franjasPedidas }
        if (fuertes.isEmpty()) return
        viewModelScope.launch {
            cargandoCapa(Capa.ZONAS, true)
            val sinFranja = mutableListOf<String>()
            var causa: Exception? = null
            try {
                for (r in fuertes) {
                    // marcada mientras se pide; si falla (o la cancelan) se desmarca y se vuelve a pedir al prender la capa
                    val dibujo = PedidoMarcado.correr(franjasPedidas, listOf(r.rioAna), alFallar = { sinFranja += r.nombre; causa = it }) {
                        val f = withContext(Dispatchers.IO) { repo.franjaRio(r.rioAna) }.dato
                        val geo = withContext(Dispatchers.Default) { GeoJson.parsear(f?.franja) as? Geometria.Poligonos }
                        val caja = geo?.let { GeoJson.caja(it) }
                        if (geo != null && caja != null) FranjaDibujo(r, f?.ancho_m, geo, caja) else null
                    } ?: continue
                    // con el rio del estado de ahora: si un refresco en medio lo dejo fuera de alerta o emergencia, no queda
                    // (y se vuelve a pedir si vuelve a estarlo)
                    _estado.update { e -> e.copy(franjas = franjasConLlegada(e, dibujo)) }
                    if (_estado.value.franjas.none { it.rio.rioAna == r.rioAna }) franjasPedidas -= r.rioAna
                }
                anotar(
                    Origen.FRANJAS,
                    if (sinFranja.isEmpty()) null
                    else fallo("franjas", "No se pudo leer la franja de atención de ${Cauces.lista(sinFranja, 3)}.", causa),
                )
            } finally {
                cargandoCapa(Capa.ZONAS, false)
            }
        }
    }

    /**
     * Vuelve a leer la ubicacion (boton "Centrar en tu ubicacion"): una lectura activa de alta precision
     * de hasta 20 s. Devuelve la posicion o el motivo exacto de que no la haya (sin permiso, ubicacion
     * del telefono apagada, sin senal), para que la pantalla diga y ofrezca lo justo. Si llega y esta en
     * el Peru, se guarda para el punto azul. Quien llama cancela la espera al irse la app al fondo.
     */
    suspend fun ubicacionAhora(): Lectura {
        val lectura = Ubicacion.leer(getApplication<Application>(), Ubicacion.ESPERA_BOTON_MS)
        if (lectura is Lectura.Hecha && Ubicacion.enPeru(lectura.posicion)) _estado.update { it.copy(ubicacion = lectura.posicion) }
        return lectura
    }

    /**
     * La vista cambio (tras 250 ms quieta): pide lo que falte para lo que se ve. Un movimiento nuevo
     * cancela el pedido anterior; nunca se pide el pais entero.
     */
    fun vistaCambio(caja: Caja, zoom: Double) {
        trabajoVista?.cancel()
        zoomSatelite(zoom)
        ultimaVista = caja to zoom
        trabajoVista = viewModelScope.launch {
            delay(250)
            val capas = _estado.value.capas
            val conMargen = GeoJson.cajaConMargen(caja, 0.2)
            // las zonas de los rios que quedaron lejos salen del mapa (y se vuelven a pintar de lo ya leido al volver)
            soltarZonasLejanas(caja, zoom)
            contarZonas()
            coroutineScope {
                if (Capa.ZONAS in capas && zoom >= Cauces.ZONAS_DESDE) launch { pedirZonas(conMargen, zoom) }
                if (Capa.RIOS in capas && zoom >= Cauces.DETALLE_DESDE) launch { pedirFinos(caja) }
                if (Capa.ESTACIONES in capas && zoom >= Cauces.ESTACIONES_DESDE) launch { pedirEstaciones(conMargen) }
                if (Capa.ACUDIR in capas && zoom >= Cauces.ACUDIR_DESDE) launch { pedirAcudir(conMargen) }
                if (Capa.REPORTES in capas) launch { pedirReportes(conMargen) }
            }
        }
    }

    private suspend fun pedirReportes(caja: Caja) {
        val redonda = GeoJson.cajaRedondeada(caja)
        val ahora = System.currentTimeMillis()
        if (redonda == ultimaCajaReportes && ahora - reportesPedidosEn < REPORTES_CADA_MS) return
        ultimaCajaReportes = redonda
        reportesPedidosEn = ahora
        cargandoCapa(Capa.REPORTES, true)
        try {
            val r = withContext(Dispatchers.IO) { repo.reportesVigentes(redonda) }
            _estado.update { it.copy(reportes = r.dato.filter { x -> x.lat != null && x.lon != null }, obtenidoReportesEn = r.obtenidoEn) }
            conError(Capa.REPORTES, null)
        } catch (ex: CancellationException) {
            ultimaCajaReportes = null   // el mapa se movio: se vuelve a pedir, sin tomarlo como un fallo
            throw ex
        } catch (ex: Exception) {
            ultimaCajaReportes = null
            conError(Capa.REPORTES, fallo("reportes", "No se pudieron leer los reportes de la comunidad.", ex))
        } finally {
            cargandoCapa(Capa.REPORTES, false)
        }
    }

    /**
     * Pide (una vez por rio) y pinta las zonas estimadas de los rios del pais cuyo trazo toca la vista, con o sin lectura de
     * ANA (zonasRio.js pedirZonas). Las ya leidas se pintan sin red; si la consulta falla, la nota de la capa lo dice y se
     * vuelven a pedir al mover el mapa.
     */
    private suspend fun pedirZonas(caja: Caja, zoom: Double) {
        val ids = Cauces.riosParaZonas(riosZonas.mapValues { it.value.caja }, caja, zoom).filter { it !in zonasPedidas }
        if (ids.isEmpty()) return
        val memoria = memoriaZonas.deMemoria(ids, System.currentTimeMillis(), Repositorio.TTL_RIOS_MS)
        val enMemoria = memoria.pintar
        if (enMemoria.isNotEmpty()) {
            sinZonasRios += memoria.sinZonas
            // marcados con su pedido mientras se pintan: si un movimiento del mapa corta el pintado, se desmarcan (solo los
            // de este pedido) y se vuelven a pintar de lo ya leido; antes quedaban marcados sin pintar hasta la carga siguiente
            PedidoMarcado.correr(zonasPedidas, enMemoria.keys) { p -> pintarZonas(enMemoria, p) }
        }
        val pedir = ids.filter { it !in enMemoria }
        if (pedir.isEmpty()) { contarZonas(); return }
        cargandoCapa(Capa.ZONAS, true)
        // cada marca con su pedido: uno viejo que termina tarde no quita las de este (MarcasPedido)
        val espera = esperandoZonas.marcar(pedir)
        fallidasZonas -= pedir.toSet()
        contarZonas()
        try {
            // consulta, lectura y pintado dentro del pedido marcado: si un movimiento nuevo del mapa lo cancela, los rios
            // se desmarcan (solo los de este pedido) y se vuelven a pedir, o a pintar de lo ya leido (android12)
            PedidoMarcado.correr(zonasPedidas, pedir, alFallar = { ex ->
                fallo("zonas", "No se pudieron leer las zonas de los ríos de esta parte del mapa.", ex)
                fallidasZonas += pedir
            }) { pedido ->
                val filas = withContext(Dispatchers.IO) { repo.zonasCauces(pedir) }.dato
                val leidas = withContext(Dispatchers.Default) { filas.mapNotNull { zonaLeida(it) }.groupBy { it.rioAna } }
                val leidasEn = System.currentTimeMillis()
                // al guardar no salen de la memoria los rios pintados ni los de este pedido (se pintan enseguida)
                val noSoltar = riosPintados() + pedir
                for (id in pedir) {
                    val deRio = leidas[id].orEmpty()
                    memoriaZonas.guardar(id, leidasEn, deRio, noSoltar)
                    if (deRio.isEmpty()) sinZonasRios += id
                }
                pintarZonas(pedir.mapNotNull { id -> leidas[id]?.takeIf { it.isNotEmpty() }?.let { id to it } }.toMap(), pedido)
            }
        } finally {
            esperandoZonas.quitar(pedir, espera)
            cargandoCapa(Capa.ZONAS, false)
            contarZonas()
        }
    }

    /**
     * Arma fuera del hilo principal las zonas de esos rios con su estado de hoy y las pone en el estado en lugar de las que
     * tenian. Si mientras tanto una carga puso su estado no se pintan: se quitan las marcas de este pedido (`pedido`) y se
     * vuelven a pedir de lo ya leido.
     */
    private suspend fun pintarZonas(filasPorRio: Map<String, List<ZonaLeida>>, pedido: Long) {
        if (filasPorRio.isEmpty()) return
        val generacion = generacionZonas
        val rios = riosZonas
        val red = redSenamhi
        val ctx = ctxZonas
        val nuevas = withContext(Dispatchers.Default) {
            filasPorRio.mapNotNull { (id, filas) -> rios[id]?.let { id to zonasDelRio(it, filas, red, ctx) } }.toMap()
        }
        if (generacion != generacionZonas) {
            zonasPedidas.quitar(filasPorRio.keys, pedido)
            return
        }
        _estado.update { e -> e.copy(zonas = e.zonas.filter { it.esMashcon || it.rioAna !in nuevas } + nuevas.values.flatten()) }
    }

    /**
     * Quita del mapa las zonas de los rios cuyo trazo quedo fuera de la vista ampliada 3 veces, o todas con el mapa en zoom
     * 11 o mas lejos (zonasRio.js soltarLejanos): se olvidan como pedidas y, si el rio vuelve a la vista, se pintan de lo ya
     * leido. Solo cambian las de esos rios: las demas siguen dibujadas.
     */
    private fun soltarZonasLejanas(vista: Caja, zoom: Double) {
        val cerca = if (zoom <= Cauces.SOLTAR_ZONAS_HASTA) null else GeoJson.cajaConMargen(vista, Cauces.MARGEN_SOLTAR)
        val lejanos = _estado.value.zonas.asSequence().filter { !it.esMashcon }.map { it.rioAna }.toSet()
            .filter { id -> cerca == null || !GeoJson.cajasSeCruzan(riosZonas[id]?.caja, cerca) }.toSet()
        if (lejanos.isEmpty()) return
        zonasPedidas.soltar(lejanos)
        _estado.update { e -> e.copy(zonas = e.zonas.filter { it.esMashcon || it.rioAna !in lejanos }) }
    }

    /** Vuelve a contar lo que hay en la vista de ahora para la nota de la capa Zonas (fuera del hilo principal). */
    private fun contarZonas() {
        val (vista, zoom) = ultimaVista ?: return
        if (riosZonas.isEmpty()) {
            if (_estado.value.vistaZonas != null) _estado.update { it.copy(vistaZonas = null) }
            return
        }
        val rios = riosZonas.values.toList()
        val zonas = _estado.value.zonas
        val esperando = esperandoZonas.ids
        val fallidas = fallidasZonas.toSet()
        val sinZonas = sinZonasRios.toSet()
        trabajoNotaZonas?.cancel()
        trabajoNotaZonas = viewModelScope.launch {
            val v = withContext(Dispatchers.Default) { vistaDeZonas(vista, zoom, rios, zonas, esperando, fallidas, sinZonas) }
            if (v != _estado.value.vistaZonas) _estado.update { it.copy(vistaZonas = v) }
        }
    }

    private suspend fun pedirFinos(caja: Caja) {
        val visibles = _estado.value.rios.filter { GeoJson.cajasSeCruzan(it.caja, caja) && it.rioAna !in finosPedidos }.take(6)
        if (visibles.isEmpty()) return
        cargandoCapa(Capa.RIOS, true)
        try {
            for (r in visibles) {
                // sin nota si falla: el trazo de siempre sigue a la vista con su estado; se vuelve a pedir al mover el mapa
                val partes = PedidoMarcado.correr(finosPedidos, listOf(r.rioAna)) {
                    val detalle = withContext(Dispatchers.IO) { repo.cauceFino(r.rioAna) }.dato
                    withContext(Dispatchers.Default) { (GeoJson.parsear(detalle?.cauce) as? Geometria.Lineas)?.partes }
                }
                if (partes != null) _estado.update { e -> e.copy(cauceFino = e.cauceFino + (r.rioAna to partes)) }
            }
        } finally {
            cargandoCapa(Capa.RIOS, false)
        }
    }

    private suspend fun pedirEstaciones(caja: Caja) {
        val redonda = GeoJson.cajaRedondeada(caja)
        if (redonda == ultimaCajaEstaciones) return
        ultimaCajaEstaciones = redonda
        cargandoCapa(Capa.ESTACIONES, true)
        try {
            val r = withContext(Dispatchers.IO) { repo.estaciones(redonda) }
            _estado.update { it.copy(estaciones = r.dato.filter { e -> e.lat != null && e.lon != null }, obtenidoEstacionesEn = r.obtenidoEn) }
            anotar(Origen.ESTACIONES, null)
        } catch (ex: CancellationException) {
            ultimaCajaEstaciones = null   // el mapa se movio: se vuelve a pedir
            throw ex
        } catch (ex: Exception) {
            ultimaCajaEstaciones = null
            anotar(Origen.ESTACIONES, fallo("estaciones", "No se pudieron leer las estaciones de SENAMHI de esta parte del mapa.", ex))
        } finally {
            cargandoCapa(Capa.ESTACIONES, false)
        }
    }

    private suspend fun pedirAcudir(caja: Caja) {
        val redonda = GeoJson.cajaRedondeada(caja)
        if (redonda == ultimaCajaAcudir) return
        ultimaCajaAcudir = redonda
        cargandoCapa(Capa.ACUDIR, true)
        try {
            val r = withContext(Dispatchers.IO) { repo.puntosAcudirMapa(redonda) }
            _estado.update { it.copy(acudir = r.dato.filter { p -> p.lat != null && p.lon != null }, obtenidoAcudirEn = r.obtenidoEn) }
            anotar(Origen.ACUDIR, null)
        } catch (ex: CancellationException) {
            ultimaCajaAcudir = null   // el mapa se movio: se vuelve a pedir
            throw ex
        } catch (ex: Exception) {
            ultimaCajaAcudir = null
            anotar(Origen.ACUDIR, fallo("acudir", "No se pudieron leer los puntos de salud, comisarías y bomberos de esta parte del mapa.", ex))
        } finally {
            cargandoCapa(Capa.ACUDIR, false)
        }
    }

    /**
     * Baja todo lo que no depende de la vista (leer) y lo arma con la hora de ahora (armarMapa, en Default). No toca nada
     * del ViewModel: lo que el hilo principal debe aplicar (fallos, tablas de los rios del pais y lo leido, para volver a
     * armarlo sin red) va en el Armado; junto, la lectura de ANA desde el telefono si sigue en camino (en `externo`; null si
     * no se pidio). `previa`: la lectura de ANA de lo que esta en pantalla, para mientras llega la nueva.
     */
    private suspend fun armar(departamento: String, centro: Coord, externo: CoroutineScope, previa: CaudalesAna?): Pair<Armado, Deferred<CaudalesAna?>?> {
        val (l, tAna) = leer(departamento, centro, externo, previa)
        val fallosArmar = fallosDeCarga(l, ::fallo)
        if (l.avisos.isFailure && l.caudales.isFailure && l.cauces.isFailure) {
            // sin el motivo tecnico en pantalla (traia el host de Supabase): la frase y el consejo de ErrorConsulta
            val causa = l.caudales.exceptionOrNull() ?: l.avisos.exceptionOrNull() ?: l.cauces.exceptionOrNull()
            return Armado(EstadoMapa(cargando = false, error = fallo("mapa", "No se pudieron leer los datos del mapa.", causa)), fallosArmar) to tAna
        }
        // la ultima lectura de la estacion del Mashcon en un corte largo se pide aqui y se guarda con lo leido
        var ultimaMashcon: Long? = null
        val (liviana, a) = withContext(Dispatchers.Default) {
            // los GeoJSON pesados (los trazos del pais, las zonas del Mashcon) se convierten una vez: se arma con lo
            // convertido y se guarda sin los crudos (cientos de KB de JSON que en memoria pesan varios MB)
            val liviana = l.livianas()
            liviana to armarMapa(liviana, System.currentTimeMillis()) { r ->
                withContext(Dispatchers.IO) { runCatching { repo.ultimaLecturaEstacion(r.estacion_ana!!, r.rio_ana) }.getOrNull()?.dato }
                    ?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) }
                    .also { ultimaMashcon = it }
            }
        }
        return Armado(a, fallosArmar, liviana.copy(ultimaMashconMs = ultimaMashcon)) to tAna
    }

    /**
     * Las consultas de una carga, en paralelo: alerta_actual, la lluvia de SENAMHI y los latidos del worker para el chip de
     * tu zona (Semaforo.zona, la misma funcion que el disco de Inicio: titular_zona ya no pone el nivel), los avisos, los
     * rios y lo de sus zonas. caudal_actual guarda solo ayer y hoy: sin ninguna lectura con nivel de alerta (del pais o del
     * departamento), la ultima del historial dice desde cuando no llegan los caudales de ANA (como Inicio). Si esa consulta
     * falla, sin la fecha no se decide nada (Semaforo.zona: respaldoPaisLeido y respaldoDeptoLeido), como en Inicio. Si hace
     * falta leer ANA desde el telefono, va en `externo` y no se espera: lo leido sale con la lectura de la pantalla (`previa`)
     * unida a lo nuevo del servidor, o sin ella, y la lectura nueva se devuelve aparte (conAnaAlLlegar).
     */
    private suspend fun leer(
        departamento: String, centro: Coord, externo: CoroutineScope, previa: CaudalesAna?,
    ): Pair<LecturasMapa, Deferred<CaudalesAna?>?> = coroutineScope {
        val tAlertas = async { runCatching { repo.alertas() } }
        val tLluvia = async { runCatching { repo.lluviaAhora() } }
        // la consulta de todos los latidos de la app (la misma de Inicio y Alertas, con una sola clave de copia): los de la
        // zona (como Inicio) y los de la nota de la capa de SENAMHI los reparte lecturasDeCarga
        val tLatidos = async { runCatching { repo.latidos() } }
        val tHidro = async { runCatching { repo.hidroSenamhi() } }
        val tAvisos = async { runCatching { repo.avisosVigentes() } }
        val tCaudales = async { runCatching { repo.caudales() } }
        val tVigilados = async { runCatching { repo.riosVigilados() } }
        val tZonasVig = async { runCatching { repo.zonasRioVigilado() } }
        val tSenalesVig = async { runCatching { repo.senalesRioVigilado() } }
        // los rios del pais (riosPais): la misma lectura que Inicio, de una sola descarga de 12 h y convertida una sola vez,
        // con las estaciones de SENAMHI que nombra cada trazo (por que una zona va en gris y que estaciones miden el rio)
        val tRios = async { runCatching { repo.riosPais() } }
        val tSenalesCauces = async { runCatching { repo.senalesCauces() } }

        val rCaudales = tCaudales.await()
        val caudalesLeidos = rCaudales.getOrNull()?.dato
        // si el servidor no tiene ANA al dia (con los latidos ya leidos), el telefono la lee directo y la junta con
        // caudal_actual (Repositorio.caudalesConAna, la misma union que Inicio y Alertas); con el servidor al dia no pide nada
        val rTodos = tLatidos.await()
        val rLatidos = latidosDe(rTodos, Salud.SERVICIOS)
        val servidor = rCaudales.getOrNull()
        val latidosLeidos = rLatidos.getOrNull()
        val pideAna = servidor != null &&
            withContext(Dispatchers.Default) { AnaDirecta.necesita(servidor.dato, latidosLeidos?.dato, latidosLeidos?.obtenidoEn, System.currentTimeMillis()) }
        val tAna = if (pideAna && servidor != null) externo.async(Dispatchers.Default) { conAna(servidor, latidosLeidos) } else null
        val mientras = if (tAna != null && servidor != null) AnaDirecta.mientrasLlega(servidor.dato, previa) else null
        // la tabla de estaciones de SENAMHI ubica los avisos hidrologicos para el chip de la zona, con la regla de Inicio
        // (Semaforo.pideEstaciones, con los trazos ya convertidos de riosPais: un rio que pasa lejos no la pide)
        val rRios = tRios.await()
        val rCauces = rRios.map { it.cauces }
        val rSenalesCauces = tSenalesCauces.await()
        val pedirTabla = Semaforo.pideEstaciones(
            departamento, centro, rCauces.getOrNull()?.dato?.map { RioCauceResumen(it.rio_ana, departamento = it.departamento, km = it.km) },
            rSenalesCauces.getOrNull()?.dato, rRios.getOrNull()?.trazos, System.currentTimeMillis(),
        )
        val tEstaciones = if (pedirTabla) async { runCatching { repo.estacionesSenamhi() } } else null
        val respaldoPais = respaldoDe(caudalesLeidos?.takeIf { Salud.sinLecturaConUmbral(it) }?.let { runCatching { repo.ultimaLecturaCaudal() } })
        val pedirDepto = caudalesLeidos != null && Salud.sinLecturaConUmbral(caudalesLeidos, departamento)
        val respaldoDepto = respaldoDe(if (pedirDepto) runCatching { repo.ultimaLecturaCaudal(departamento) } else null)
        lecturasDeCarga(
            departamento = departamento, centro = centro, alertas = tAlertas.await(), lluvia = tLluvia.await(), latidosTodos = rTodos,
            hidro = tHidro.await(), avisos = tAvisos.await(), caudales = rCaudales, vigilados = tVigilados.await(),
            zonasVigilado = tZonasVig.await(), senalesVigilado = tSenalesVig.await(), rios = rRios, senalesCauces = rSenalesCauces,
            respaldoPais = respaldoPais, respaldoDepto = respaldoDepto, estaciones = tEstaciones?.await(), mientras = mientras,
        ) to tAna
    }

    /**
     * caudal_actual con lo que el telefono lee de ANA si el servidor no la tiene al dia (Repositorio.caudalesConAna). Lo que
     * falle al leer ANA no tapa los caudales del servidor: null, y se ve lo de siempre. La cancelacion sigue.
     */
    private suspend fun conAna(caudales: Resultado<List<CaudalActual>>, latidos: Resultado<List<Latido>>?): CaudalesAna? = try {
        repo.caudalesConAna(caudales, latidos)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Caja que encuadra el cauce de un rio (lejos) y, si hay, tu punto; null si el rio no esta cargado. */
    fun cajaParaEncuadre(rioAna: String?, lat: Double?, lon: Double?): Caja? {
        val e = _estado.value
        val cajaRio = e.rios.firstOrNull { it.rioAna == rioAna }?.caja
            ?: e.mashcon?.takeIf { it.rio.id == rioAna || it.rio.rio_ana?.lowercase() == rioAna?.lowercase() }?.caja
        if (cajaRio == null && (lat == null || lon == null)) return null
        var o = cajaRio?.oeste ?: lon!!; var s = cajaRio?.sur ?: lat!!; var es = cajaRio?.este ?: lon!!; var n = cajaRio?.norte ?: lat!!
        if (lat != null && lon != null) { o = minOf(o, lon); es = maxOf(es, lon); s = minOf(s, lat); n = maxOf(n, lat) }
        return Caja(o, s, es, n)
    }

    /** Resultado sin red para pruebas manuales (no se usa en produccion). */
    @Suppress("unused")
    private fun <T> vacio(dato: T) = Resultado(dato, System.currentTimeMillis(), false)

    @Suppress("unused")
    private fun senalDe(senales: List<RioCauceSenal>, rioAna: String) = senales.firstOrNull { it.rio_ana == rioAna }
}
