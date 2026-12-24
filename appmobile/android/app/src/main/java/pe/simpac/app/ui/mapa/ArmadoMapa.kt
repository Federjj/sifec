package pe.simpac.app.ui.mapa

import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AvisoVigente
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.data.RiosPais
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.EstacionesTrazo
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.EstadoTabla
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio

/**
 * Lo que una carga del mapa leyo (de la red o de la copia en disco), tal cual, antes de armarlo con la hora: con esto el
 * mapa se vuelve a armar con otra hora sin pedir nada (al volver al mapa despues de mas de 5 min, MapaViewModel). Cada
 * consulta va en su Result (fallida: lo que falta nunca da "Normal"); `respaldoPais` y `respaldoDepto`: la ultima lectura
 * de ANA del historial (respaldoDe); `ultimaMashconMs`: en un corte largo, la ultima lectura de la estacion del Mashcon si
 * se pidio (null si no hizo falta o no se pudo leer). `trazos` y `formasZonas`: los trazos de los rios del pais y las
 * formas de las zonas del Mashcon ya convertidos (livianas); null mientras las filas traen sus GeoJSON crudos.
 * `estaciones`: la tabla estacion de SENAMHI que ubica los avisos hidrologicos (null: no se pidio, ningun rio tiene).
 */
internal data class LecturasMapa(
    val departamento: String,
    val centro: Coord,
    val alertas: Result<Resultado<List<AlertaActual>>>,
    val lluvia: Result<Resultado<List<LluviaSenamhiActual>>>,
    val latidos: Result<Resultado<List<Latido>>>,
    val hidro: Result<Resultado<List<HidroSenamhiActual>>>,
    val avisos: Result<Resultado<List<AvisoVigente>>>,
    val caudales: Result<Resultado<List<CaudalActual>>>,
    val vigilados: Result<Resultado<List<RioVigiladoMapa>>>,
    val zonasVigilado: Result<Resultado<List<RioZonaMapa>>>,
    val senalesVigilado: Result<Resultado<List<RioSenal>>>,
    val cauces: Result<Resultado<List<RioCauceMapa>>>,
    val senalesCauces: Result<Resultado<List<RioCauceSenal>>>,
    val senamhiCauces: Result<Resultado<List<RioCauceSenamhi>>>,
    val respaldoPais: Respaldo = Respaldo(null, true),
    val respaldoDepto: Respaldo = Respaldo(null, true),
    val ultimaMashconMs: Long? = null,
    val trazos: Map<String, TrazoRio>? = null,
    val formasZonas: Map<String, Geometria.Poligonos>? = null,
    val estaciones: Result<Resultado<TablaEstaciones>>? = null,
    /**
     * Lo que el telefono leyo de ANA cuando el servidor no la tenia al dia (Repositorio.caudalesConAna, la misma union que
     * Inicio): `caudales` ya es su union con caudal_actual; de aqui salen el latido del telefono, sus alertas de rio y la
     * linea de Fuentes. null: no se leyo.
     */
    val anaDirecta: CaudalesAna? = null,
    /**
     * Los latidos de la nota de la capa «Estaciones de SENAMHI (ríos)» (HidroSenamhi.LATIDOS: 'hidrometria' y los del
     * worker), de la consulta de latidos de la carga, la unica de la app (Repositorio.latidos: Salud.LATIDOS, la misma de
     * Inicio y Alertas); `latidos` trae solo los de la zona, como Inicio (lecturasDeCarga reparte los dos). Sin valor por
     * defecto: quien arma lo leido tiene que decir que trae. null: no se pidieron (sin ellos la nota no afirma nada de la
     * red).
     */
    val latidosHidro: Result<Resultado<List<Latido>>>?,
)

/**
 * De la consulta de latidos de la carga (todos los de la app: Repositorio.latidos, la misma de Inicio y Alertas), solo los
 * de `servicios` (Salud.latidosDe), con su hora y su origen (un fallo sigue siendo un fallo): la zona, los de Inicio
 * (Salud.SERVICIOS: su chip y el disco de Inicio salen de lo mismo, y no ve latidos que Inicio no lee); la nota de la capa
 * de SENAMHI, los suyos (HidroSenamhi.LATIDOS).
 */
internal fun latidosDe(r: Result<Resultado<List<Latido>>>, servicios: List<String>): Result<Resultado<List<Latido>>> =
    r.map { Salud.latidosDe(it, servicios) }

/**
 * Lo que leyo una carga del mapa (MapaViewModel.leer), ya esperado, como LecturasMapa. De la consulta de todos los latidos
 * de la app (`latidosTodos`: Repositorio.latidos) salen los de la zona (Salud.SERVICIOS, los mismos de Inicio) en
 * `latidos` y los de la nota de la capa «Estaciones de SENAMHI (ríos)» (HidroSenamhi.LATIDOS) en `latidosHidro`; si esa
 * consulta fallo, los dos lo saben. Los rios del pais van con sus filas, las estaciones de SENAMHI de cada trazo y los
 * trazos ya convertidos (conRios) y, mientras llega lo que el telefono lee de ANA, la lectura de la pantalla unida a lo
 * nuevo del servidor (`mientras`, conAnaDirecta; null: sin ella). Puro: la prueba lo arma sin red.
 */
internal fun lecturasDeCarga(
    departamento: String,
    centro: Coord,
    alertas: Result<Resultado<List<AlertaActual>>>,
    lluvia: Result<Resultado<List<LluviaSenamhiActual>>>,
    latidosTodos: Result<Resultado<List<Latido>>>,
    hidro: Result<Resultado<List<HidroSenamhiActual>>>,
    avisos: Result<Resultado<List<AvisoVigente>>>,
    caudales: Result<Resultado<List<CaudalActual>>>,
    vigilados: Result<Resultado<List<RioVigiladoMapa>>>,
    zonasVigilado: Result<Resultado<List<RioZonaMapa>>>,
    senalesVigilado: Result<Resultado<List<RioSenal>>>,
    rios: Result<RiosPais>,
    senalesCauces: Result<Resultado<List<RioCauceSenal>>>,
    respaldoPais: Respaldo,
    respaldoDepto: Respaldo,
    estaciones: Result<Resultado<TablaEstaciones>>?,
    mientras: CaudalesAna?,
): LecturasMapa = LecturasMapa(
    departamento = departamento, centro = centro, alertas = alertas, lluvia = lluvia, latidos = latidosDe(latidosTodos, Salud.SERVICIOS),
    hidro = hidro, avisos = avisos, caudales = caudales, vigilados = vigilados, zonasVigilado = zonasVigilado,
    senalesVigilado = senalesVigilado, cauces = rios.map { it.cauces }, senalesCauces = senalesCauces,
    senamhiCauces = rios.fold({ it.senamhi }, { Result.failure(it) }), respaldoPais = respaldoPais, respaldoDepto = respaldoDepto,
    estaciones = estaciones, latidosHidro = latidosDe(latidosTodos, HidroSenamhi.LATIDOS),
)
    .conAnaDirecta(mientras)   // mientras llega la lectura nueva, la de la pantalla unida a lo nuevo del servidor
    .conRios(rios)             // las filas sin geometria con sus trazos ya convertidos (riosPais): livianas no los vuelve a convertir

/**
 * Lo leido con lo que el telefono leyo de ANA (Repositorio.caudalesConAna; null: no llego o no se pidio): los caudales pasan
 * a ser su union con caudal_actual, con la hora y el origen de caudal_actual, y queda anaDirecta (su latido, sus alertas de
 * rio y su linea de Fuentes). Siempre desde los del servidor (anaDirecta.servidor si lo leido ya traia otra lectura: la
 * anterior mientras llega la nueva, AnaDirecta.mientrasLlega), nunca sobre otra union. MapaViewModel arma primero sin
 * esperar a ANA y vuelve a armar con esto cuando llega.
 */
internal fun LecturasMapa.conAnaDirecta(ana: CaudalesAna?): LecturasMapa {
    val servidor = anaDirecta?.servidor
    val base = if (servidor != null) caudales.map { it.copy(dato = servidor) } else caudales
    return copy(caudales = if (ana != null) base.map { it.copy(dato = ana.caudales) } else base, anaDirecta = ana)
}

/**
 * Lo leido con los rios del pais de Repositorio.riosPais (MapaViewModel.leer): las filas, las estaciones de SENAMHI de cada
 * trazo y los trazos ya convertidos, siempre juntos. Las filas llegan sin su geometria cruda (cauce_lejos va convertida en
 * los trazos): sin los trazos, livianas no tendria nada que convertir y el mapa no dibujaria ningun rio del pais.
 */
internal fun LecturasMapa.conRios(rios: Result<RiosPais>): LecturasMapa = copy(
    cauces = rios.map { it.cauces },
    senamhiCauces = rios.fold({ it.senamhi }, { Result.failure(it) }),
    trazos = rios.getOrNull()?.trazos,
)

/** Los trazos de los rios del pais de las filas de rio_cauce_mapa, con las estaciones de SENAMHI de cada uno (null: no se leyeron). */
private fun trazosDeFilas(filas: List<RioCauceMapa>, codigos: Map<String, List<String>>?): Map<String, TrazoRio> = TrazoRio.deCauces(filas, codigos)

/**
 * Lo leido sin los GeoJSON crudos que pesan (los trazos de los rios del pais, ~750 KB, y las zonas del Mashcon): se
 * convierten una sola vez (`trazos`, `formasZonas`) y las filas quedan sin cauce_lejos ni geojson. armarMapa arma lo mismo
 * con estas que con las originales; MapaViewModel guarda estas para volver a armar al volver al mapa. Ya livianas, igual.
 */
internal fun LecturasMapa.livianas(): LecturasMapa {
    val filas = cauces.getOrNull()?.dato
    val zonas = zonasVigilado.getOrNull()?.dato
    val conTrazos = if (filas == null || trazos != null) this else {
        val codigos = senamhiCauces.getOrNull()?.dato?.associate { it.rio_ana to it.estaciones_senamhi }
        val r = cauces.getOrThrow()
        copy(
            trazos = trazosDeFilas(filas, codigos),
            cauces = Result.success(r.copy(dato = filas.map { if (it.cauce_lejos == null) it else it.copy(cauce_lejos = null) })),
        )
    }
    if (zonas == null || formasZonas != null) return conTrazos
    val formas = HashMap<String, Geometria.Poligonos>()
    for (z in zonas) (GeoJson.parsear(z.geojson) as? Geometria.Poligonos)?.let { formas[z.clave] = it }
    val r = zonasVigilado.getOrThrow()
    return conTrazos.copy(
        formasZonas = formas,
        zonasVigilado = Result.success(r.copy(dato = zonas.map { if (it.geojson == null) it else it.copy(geojson = null) })),
    )
}

/** Lo que arma una carga con una hora: el estado y lo que usan las zonas de los rios del pais (sus rios, la red de SENAMHI y el corte de ANA). */
internal class ArmadoMapa(
    val estado: EstadoMapa,
    val riosZonas: Map<String, RioZonas>,
    val senamhi: HidroSenamhi.PorRio,
    val ctxZonas: CtxZonas,
)

/**
 * Arma el mapa con lo leido y la hora `ahora` (fuera del hilo principal; MapaViewModel.armar y el rearmado al volver al
 * mapa): el chip de tu zona, los avisos de hoy, los rios con su estado, el Mashcon y sus zonas, las estaciones de ANA y lo
 * que necesitan las zonas de los rios del pais. Todo lo que depende de la hora (una lectura de ANA o de SENAMHI que dejo de
 * ser fresca, un aviso que termino) sale de `ahora`. `ultimaMashcon`: la ultima lectura de la estacion del Mashcon cuando
 * hace falta (un corte largo sin su fila en caudal_actual); la carga la pide a la red y el rearmado usa la que ya tenia.
 */
internal suspend fun armarMapa(l: LecturasMapa, ahora: Long, ultimaMashcon: suspend (RioVigiladoMapa) -> Long? = { l.ultimaMashconMs }): ArmadoMapa {
    val departamento = l.departamento
    val centro = l.centro
    val caudalesLeidos = l.caudales.getOrNull()?.dato
    // los codigos de SENAMHI de cada trazo (null: no se pudieron leer) y los trazos de los rios del pais, convertidos una
    // sola vez: los usan el chip de tu zona (cuanto queda de cada rio), el emparejado con las estaciones de ANA y el dibujo
    val codigosSenamhi: Map<String, List<String>>? = l.senamhiCauces.getOrNull()?.dato?.associate { it.rio_ana to it.estaciones_senamhi }
    // (ya convertidos si lo leido es liviano: LecturasMapa.livianas)
    val trazosPais: Map<String, TrazoRio>? = l.cauces.getOrNull()?.dato?.let { filas -> l.trazos ?: trazosDeFilas(filas, codigosSenamhi) }
    // el nivel de tu zona con la misma funcion y los mismos datos que el disco de Inicio (Semaforo.zona): alertas oficiales,
    // rios vigilados, rios con trazo cercanos al centro (GPS o capital), cobertura de ANA y de la lluvia y los latidos de
    // los lectores; cada lista en null = esa consulta fallo, y lo que falta nunca da "Normal"
    // con los caudales de ANA que leyo el telefono (l.caudales ya es la union: AnaDirecta.unir), sus alertas de rio y el
    // latido del telefono como en Inicio: las dos pantallas dicen lo mismo
    val resumenes = l.cauces.getOrNull()?.dato?.map { RioCauceResumen(it.rio_ana, it.nombre, it.departamento, it.rio, it.estaciones, it.km) }
    val zona = Semaforo.zona(
        EntradaZona(
            departamento = departamento, centro = centro,
            alertas = AnaDirecta.alertasCon(l.alertas.getOrNull()?.dato, l.anaDirecta, resumenes, trazosPais), caudales = caudalesLeidos,
            vigilados = l.vigilados.getOrNull()?.dato, senalesVigilados = l.senalesVigilado.getOrNull()?.dato,
            rios = resumenes,
            senalesRios = l.senalesCauces.getOrNull()?.dato, lluvia = l.lluvia.getOrNull()?.dato,
            latidos = AnaDirecta.latidosCon(l.latidos.getOrNull()?.dato, l.latidos.getOrNull()?.obtenidoEn, l.anaDirecta),
            latidosEnMs = l.latidos.getOrNull()?.obtenidoEn,
            hidro = l.hidro.getOrNull()?.dato, respaldoPaisMs = l.respaldoPais.ms, respaldoPaisLeido = l.respaldoPais.leido,
            respaldoDeptoMs = l.respaldoDepto.ms, respaldoDeptoLeido = l.respaldoDepto.leido, ahoraMs = ahora,
            trazos = trazosPais,
            // la tabla que ubica la estacion de cada aviso hidrologico; sin ella (no se pudo leer o no se pidio) un aviso
            // sin ubicar puede ser de tu tramo, nunca de otro
            estaciones = l.estaciones?.getOrNull()?.dato,
            estadoEstaciones = if (l.estaciones?.isSuccess == true) EstadoTabla.LISTA else EstadoTabla.ERROR,
        ),
    )
    // lo que se dice de los rios de ANA en la nota de la capa Rios (map/saludCapas.js fallasCapa): de quien es la falla y,
    // en un corte largo, "Los caudales de ANA no llegan a SIFEC desde el 19 dic."
    val notasAna = Salud.notasRiosAna(zona.salud, zona.anaUltimaPaisMs, Salud.capturaMasNueva(caudalesLeidos), ahora)
    val chip = TextosMapa.chipZona(zona.nivel, departamento, Semaforo.motivoChip(zona))

    // todos los avisos vigentes (de hoy a pasado manana); el dia elegido filtra al dibujar
    val filasAvisos = l.avisos.getOrNull()?.dato ?: emptyList()
    val avisosTodos = filasAvisos.filter { it.geojson != null && AvisosMapa.COLOR_NIVEL.containsKey(it.nivel) }.mapNotNull { a ->
        val geo = GeoJson.parsear(a.geojson) as? Geometria.Poligonos ?: return@mapNotNull null
        val caja = GeoJson.caja(geo) ?: return@mapNotNull null
        val ancla = a.anclas.firstOrNull { it.mayor && it.lat != null && it.lon != null } ?: a.anclas.firstOrNull { it.lat != null && it.lon != null }
        val punto = ancla?.let { Coord(it.lat!!, it.lon!!) } ?: GeoJson.centroideMayor(geo)
        AvisoDibujo(a, geo, caja, punto, AvisosMapa.glifo(a))
    }
    val deHoy = AvisosMapa.deHoy(filasAvisos, ahora).toSet()
    val avisos = avisosTodos.filter { it.aviso in deHoy }

    val caudales = caudalesLeidos ?: emptyList()
    val vigilados = l.vigilados.getOrNull()?.dato ?: emptyList()
    val senalesVig = l.senalesVigilado.getOrNull()?.dato ?: emptyList()
    val zonasVig = l.zonasVigilado.getOrNull()?.dato ?: emptyList()
    val cauces = l.cauces.getOrNull()?.dato ?: emptyList()
    val senalesCauces = l.senalesCauces.getOrNull()?.dato ?: emptyList()

    // cuanto vale una medicion de ANA para el color de las zonas: con ANA atrasada solo las de 3 h, como la tarjeta y el
    // titular (zonasRio.js ventanaH); el trazo resaltado y sus hojas siguen con las 30 h de la capa Rios
    val ventanaZonas = (if (zona.anaAtrasada) Salud.VENTANA_MEDIDOS_H else Salud.VENTANA_CON_DATO_H) * 60 * 60_000L
    // lo que dice la hidrometria de SENAMHI de cada rio, con la hora de la carga (zonasRio.js senamhiPorRio)
    val hidro = l.hidro.getOrNull()?.dato

    // el Mashcon (rio vigilado) con su zona. En un corte largo, sin fila en caudal_actual, su zona dice desde cuando no
    // hay datos de su estacion ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.")
    val mashconFila = vigilados.firstOrNull()
    val ultimaMashconMs = mashconFila?.takeIf { zona.corteLargo && !it.estacion_ana.isNullOrBlank() && Cauces.caudalDelRio(it, caudales) == null }
        ?.let { ultimaMashcon(it) }
    val mashcon0 = mashconFila?.let { armarMashcon(it, caudales, senalesVig.firstOrNull { s -> s.rio == it.id }, ahora, zona.corteLargo, ventanaZonas, ultimaMashconMs) }

    // rios del pais: todos los que tienen trazo piden sus zonas desde zoom 12, con o sin lectura de ANA (las que no tienen
    // medicion que las respalde van en gris); el trazo se resalta solo con lectura o aviso hidrologico con la regla de la
    // web (cauces.js): la lista de cada trazo y las estaciones de su rio junto a el
    val emparejados = Cauces.emparejarCauces(cauces, caudales, vigilados, trazosPais.orEmpty())
    val senalesPorRio = senalesCauces.associateBy { it.rio_ana }
    val rios = mutableListOf<RioDibujo>()
    val riosZonas = HashMap<String, RioZonas>()
    val trazos = ArrayList<HidroSenamhi.TrazoSenamhi>()
    for (r in emparejados.rios) {
        // las senales de la cuenca (avisos de lluvia, lluvia medida) van tambien al mapa, como en Inicio (Rios.resumir)
        val senal = senalesPorRio[r.fila.rio_ana]
        val avisosHidro = senal?.avisos_hidro ?: emptyList()
        val avisosLluvia = senal?.avisos_lluvia ?: emptyList()
        val lluvia = senal?.lluvia_cuenca ?: emptyList()
        val est = Cauces.estadoRio(r.lecturas, avisosHidro, avisosLluvia, lluvia, ahora, zona.corteLargo)
        // el trazo ya convertido arriba (no se vuelve a leer el GeoJSON)
        val trazo = trazosPais?.get(r.fila.rio_ana)
        val geo = trazo?.lineas
        val caja = trazo?.caja
        val nombre = r.fila.nombre ?: r.fila.rio ?: r.fila.rio_ana
        if (caja != null) {
            val estZonas = if (ventanaZonas == Cauces.MEDICION_VIEJA_MS) est
            else Cauces.estadoRio(r.lecturas, avisosHidro, avisosLluvia, lluvia, ahora, zona.corteLargo, ventanaZonas)
            // null: no se pudo leer que estaciones de SENAMHI tiene el trazo (no se dice que no tiene)
            val codigos = codigosSenamhi?.let { it[r.fila.rio_ana] ?: emptyList() }
            riosZonas[r.fila.rio_ana] = RioZonas(r.fila.rio_ana, nombre, r.fila.departamento, caja, estZonas, EstacionesTrazo(r.fila.estaciones, codigos))
            trazos += HidroSenamhi.TrazoSenamhi(r.fila.rio_ana, r.fila.rio, r.fila.departamento, codigos, caja)
        }
        // sin estaciones de ANA, el rio se dibuja solo si tiene un aviso hidrologico vigente (de crecida o de sentido
        // indeterminado: Cauces.hidroVigente); la web tampoco resalta los demas
        if (r.lecturas.isEmpty() && est.zona.hidro == null) continue
        if (geo == null || caja == null) continue
        rios += RioDibujo(
            rioAna = r.fila.rio_ana, nombre = nombre, departamento = r.fila.departamento, estado = est, lecturas = r.lecturas,
            lejos = geo.partes,
            medio = geo.partes.map { GeoJson.simplificar(it, 0.003) }.filter { it.size >= 2 },
            grueso = geo.partes.map { GeoJson.simplificar(it, 0.01) }.filter { it.size >= 2 },
            caja = caja, fuente = r.fila.fuente, fuenteUrl = r.fila.fuente_url, licencia = r.fila.licencia, km = r.fila.km,
            estaciones = r.fila.estaciones,
        )
    }
    val red = HidroSenamhi.porRio(trazos, vigilados, hidro, ahora)
    val mashcon = mashcon0?.let { m -> red.vigilados[m.rio.id]?.let { m.copy(senamhi = it) } ?: m }
    // la oracion del Mashcon en la nota de la capa Zonas, con el estado de sus zonas. Nunca "no tiene senales" si algo de
    // donde salen no se pudo leer: el rio o sus avisos de SENAMHI (la consulta fallo), caudal_actual (no se culpa a ANA)
    // o un lector de SIFEC (los latidos: avisos hidrologicos, avisos por lluvias y ANA; map/saludCapas.js fallasCapa "zona")
    val fallasZonas = Salud.fallasZonas(zona.salud, zona.anaUltimaPaisMs, Salud.capturaMasNueva(caudalesLeidos), ahora, anaLeida = caudalesLeidos != null)
    val notaVigilados = when {
        l.vigilados.isFailure -> (listOf(Cauces.notaSinLeer()) + fallasZonas).joinToString(" ")
        else -> mashcon?.let { m ->
            Cauces.notaVigilados(
                listOf(m.nombre to m.estadoZonas), ahora, senalesLeidas = l.senalesVigilado.isSuccess, fallas = fallasZonas,
                caudalesLeidos = l.caudales.isSuccess,
            )
        }
    }
    val zonasMashcon = mashcon?.let { m ->
        zonasVig.filter { it.rio == m.rio.id && it.tipo != "faja" }.mapNotNull { zonaMashcon(it, m, ahora, l.formasZonas) }
    } ?: emptyList()

    // discos de las estaciones de ANA: el estado de su lectura o, si es de la estacion del aviso, el del aviso
    val porEstacionAviso = HashMap<CaudalActual, RioDibujo>()
    // (el aviso que pinta el rio: de crecida o uno que no dice si es crecida o descenso, como mucho en "atento")
    for (r in rios) if (r.estado.cauce.porAviso) for (c in r.lecturas) if (Cauces.avisoEsDeEstacion(r.estado.cauce.aviso, c.estacion)) porEstacionAviso[c] = r
    val nombreRioDe = HashMap<CaudalActual, String>()
    for (r in rios) for (c in r.lecturas) nombreRioDe[c] = r.nombre
    val fuenteDe = HashMap<CaudalActual, String?>()
    for (r in rios) for (c in r.lecturas) fuenteDe[c] = r.fuente
    val estacionesRio = caudales.filter { it.lat != null && it.lon != null }.map { c ->
        val t = Cauces.textoRio(c)
        val esMashcon = mashcon != null && mashcon.caudal == c
        val ref: EstadoCauceRio? = when {
            esMashcon -> mashcon.cauceEstado
            porEstacionAviso[c] != null -> porEstacionAviso[c]!!.estado.cauce
            else -> null
        }
        val porAviso = ref?.porAviso == true
        // una medicion de mas de 30 h no prueba calma: el disco tranquilo pasa a gris; su alerta se sigue viendo
        val alDia = Cauces.medicionAlDia(c, ahora)
        val estado = when {
            porAviso -> ref.estado
            !alDia && t.estado == EstadoCauce.NORMAL -> EstadoCauce.SD
            else -> t.estado
        }
        val fuerte = if (porAviso) estado == EstadoCauce.ALERTA || estado == EstadoCauce.EMERGENCIA
        else !t.bajo && (t.estado == EstadoCauce.ALERTA || t.estado == EstadoCauce.EMERGENCIA)
        val aviso = if (porAviso) ref.aviso else null
        val nombreRio = if (esMashcon) mashcon.nombre else nombreRioDe[c] ?: (if (c.rio == "Titicaca") "Lago Titicaca" else "Río ${c.rio ?: c.estacion}")
        EstacionRioDibujo(
            c, t, estado, fuerte, nombreRio, porAviso, aviso, ref?.color, if (esMashcon) mashcon.fuenteCauce else fuenteDe[c], alDia,
            indeterminado = porAviso && ref.indeterminado,
        )
    }

    val fuentes = mutableListOf<String>()
    l.avisos.getOrNull()?.let { fuentes += "Avisos: SENAMHI (áreas simplificadas), leídos ${Tiempo.horaCorta(it.obtenidoEn)}" }
    // cuando midio ANA (no cuando SIFEC leyo la tabla): una lectura de hace dias no pasa por reciente
    l.caudales.getOrNull()?.let { fuentes += TextosMapa.fuenteRios(it.dato, ahora, zona.corteLargo) }
    // los caudales de ANA que leyo el telefono (el servidor no los recibe), con la fecha del servidor (o de su historial)
    l.anaDirecta?.let { a -> AnaDirecta.lineaFuente(a, Salud.ultimaLecturaPais(a.servidor, l.respaldoPais.ms), ahora)?.let { fuentes += it } }
    // los que SIFEC recibe desde telefonos con la app: de donde llegan (la web: LayersPanel.jsx notaRios)
    Salud.notaCaudalesComunidad(zona.salud, Salud.capturaMasNueva(caudalesLeidos) ?: zona.anaUltimaPaisMs, zona.anaAtrasada)?.let { fuentes += it }
    l.cauces.getOrNull()?.let { fuentes += "Trazo de los ríos del país: ANA - GeoSNIRH; zonas: estimación de SIFEC con el relieve (Copernicus GLO-30), no es un mapa oficial" }
    if (mashcon != null) fuentes += "Trazo del Mashcón: colaboradores de OpenStreetMap (ODbL)"
    val copias = listOfNotNull(l.avisos.getOrNull(), l.caudales.getOrNull(), l.cauces.getOrNull()).filter { it.deCache }
    val deCache = copias.isNotEmpty()
    // la red de SENAMHI de la copia en disco (su refresco fallo): la nota de la capa lo dice, como la web (estadoCapas.js)
    val hidroDeCopia = l.hidro.getOrNull()?.deCache == true

    val estadoMapa = EstadoMapa(
        cargando = false, chip = chip, avisosTodos = avisosTodos, avisos = avisos, rios = rios, mashcon = mashcon, estacionesRio = estacionesRio,
        zonas = zonasMashcon, fuentes = fuentes, notaRios = l.caudales.getOrNull()?.let { TextosMapa.notaRios(it.dato, ahora, notasAna) },
        corteAna = zona.corteLargo, deCache = deCache,
        copiaEn = copias.minOfOrNull { it.obtenidoEn },
        obtenidoEn = listOfNotNull(l.caudales.getOrNull()?.obtenidoEn, l.avisos.getOrNull()?.obtenidoEn).minOrNull(),
        obtenidoAvisosEn = l.avisos.getOrNull()?.obtenidoEn,
        riosVigiladosNombres = vigilados.associate { it.id to (it.nombre ?: it.id) },
        franjas = emptyList(), notaVigilados = notaVigilados,
        // la capa «Estaciones de SENAMHI (ríos)» con la misma lectura de la red que las zonas: solo dibuja lo que marca
        // SENAMHI, no entra en el chip, los rios ni sus zonas
        hidroSenamhi = HidroSenamhi.paraDibujar(hidro.orEmpty(), ahora),
        notaHidro = hidro?.let { n -> listOfNotNull(HidroSenamhi.ATRASADA.takeIf { hidroDeCopia }, HidroSenamhi.nota(n, ahora)).joinToString(" ") },
        obtenidoHidroEn = l.hidro.getOrNull()?.obtenidoEn,
        // lo que dice el latido de la red, de la consulta de latidos de esta carga (medido a la hora en que se leyo)
        fallasHidro = l.latidosHidro?.getOrNull().let { r -> HidroSenamhi.fallasDeLatidos(r?.dato, r?.obtenidoEn, ahora) },
    )
    return ArmadoMapa(estadoMapa, riosZonas, red, CtxZonas(zona.corteLargo, zona.anaUltimaPaisMs.takeIf { zona.corteLargo }, ahora))
}

/**
 * El Mashcon con su estado. `ventanaZonas`: cuanto vale una medicion para el color de sus zonas (3 h con ANA atrasada,
 * zonasRio.js ventanaH); `ultimaMs`: en un corte largo, la ultima lectura de su estacion si no tiene fila en caudal_actual.
 * El trazo y su hoja siguen con las 30 h de la capa Rios.
 */
private fun armarMashcon(
    r: RioVigiladoMapa, caudales: List<CaudalActual>, senal: RioSenal?, ahora: Long, corteLargo: Boolean = false,
    ventanaZonas: Long = Cauces.MEDICION_VIEJA_MS, ultimaMs: Long? = null,
): MashconDibujo? {
    val cauce = GeoJson.parsear(r.cauce) as? Geometria.Lineas ?: return null
    val afluentes = (GeoJson.parsear(r.afluentes) as? Geometria.Lineas)?.partes ?: emptyList()
    val caudal = Cauces.caudalDelRio(r, caudales)
    val avisosHidro = senal?.avisos_hidro ?: emptyList()
    val avisosLluvia = senal?.avisos_lluvia ?: emptyList()
    val lluvia = senal?.lluvia_cuenca ?: emptyList()
    val estado = Cauces.estadoZona(caudal, avisosHidro, avisosLluvia, lluvia, ahora, corteLargo, estacion = r.estacion_ana, ultimaMs = ultimaMs)
    val estadoZonas = if (ventanaZonas == Cauces.MEDICION_VIEJA_MS) estado
    else Cauces.estadoZona(caudal, avisosHidro, avisosLluvia, lluvia, ahora, corteLargo, estacion = r.estacion_ana, ventanaMs = ventanaZonas, ultimaMs = ultimaMs)
    // una medicion de mas de 30 h no prueba calma: el cauce tranquilo pasa a gris (como los rios del pais)
    // el aviso que cuenta para la zona: de crecida o uno que no dice si es crecida o descenso (este, como mucho "atento")
    val cauceEstado = Cauces.estadoCauce(estado.t, estado.hidro?.aviso, estado.medicionAlDia)
    return MashconDibujo(
        rio = r, nombre = r.nombre ?: "Río Mashcón", cauce = cauce.partes, afluentes = afluentes, caja = GeoJson.caja(cauce),
        estado = estado, cauceEstado = cauceEstado, caudal = caudal, fuenteCauce = "colaboradores de OpenStreetMap (ODbL)",
        estadoZonas = estadoZonas,
    )
}

/**
 * Una zona del Mashcon (estimada o del estudio de 2005) con el tono de su estado y la hidrometria de SENAMHI de su rio:
 * sin una medicion que lo respalde, en gris (nunca "Sin señales ahora"), como la web (map/layers/zonasRio.js).
 */
private fun zonaMashcon(z: RioZonaMapa, m: MashconDibujo, ahora: Long, formas: Map<String, Geometria.Poligonos>? = null): ZonaDibujo? {
    val geo = (if (formas != null) formas[z.clave] else GeoJson.parsear(z.geojson) as? Geometria.Poligonos) ?: return null
    val caja = GeoJson.caja(geo) ?: return null
    val tipo = z.tipo ?: return null
    val subtipo = z.subtipo ?: return null
    if (tipo != "estimada" && tipo != "estudio") return null
    val est = m.estadoZonas
    val hoja = Cauces.hojaZonaRio(
        z.nombre, z.texto, tipo, m.nombre, m.rio.departamento, z.atribucion, z.fuente_url, est, m.caudal, m.senamhi, ahora,
    )
    return ZonaDibujo(
        clave = z.clave, rioAna = m.rio.id, nombreRio = m.nombre, tipo = tipo, subtipo = subtipo, nivel = est.nivel,
        poligonos = geo, caja = caja, areaKm2 = z.area_km2, nombre = z.nombre, texto = z.texto, metodo = z.metodo, fuente = z.fuente,
        licencia = z.licencia, nota = null, atribucion = z.atribucion, estadoZona = est, estacion = m.caudal?.estacion, esMashcon = true,
        tono = Cauces.tonoZona(est, m.senamhi), porSenamhi = Cauces.azulPorSenamhi(est, m.senamhi), hoja = hoja,
    )
}
