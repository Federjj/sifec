package pe.simpac.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.EstadoReporte
import pe.simpac.app.dominio.LecturaAna
import pe.simpac.app.dominio.ReporteAna
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Proximas
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.RelevoAna
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Senamhi
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import pe.simpac.app.dominio.UltimasLecturas
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * Todas las consultas de la app en un solo lugar. Cada una pide a la red y guarda la respuesta en
 * disco; si la red falla y hay copia, devuelve la copia con deCache = true y la hora en que se guardo.
 * Si no hay ni red ni copia, lanza ErrorConsulta con un mensaje para la pantalla.
 * Las consultas del mapa llevan ademas un plazo (ttlMs): si la copia en disco es mas nueva que el
 * plazo se devuelve sin ir a la red (deCache = false: es un dato vigente), asi cambiar de pestana o
 * mover el mapa no vuelve a bajar 750 KB de trazos.
 *
 * `calculo`: donde se convierten las respuestas pesadas (los trazos del pais: cientos de KB de GeoJSON), fuera del hilo
 * de quien llama (Inicio consulta desde viewModelScope, el hilo principal). Las pruebas le pasan uno que cuenta.
 * `ana`: el reporte de caudales de ANA que el telefono lee directo cuando el servidor no lo tiene (caudalesConAna); las
 * pruebas le pasan uno con un servidor local o sin direccion.
 */
class Repositorio(
    private val supabase: ClienteSupabase,
    private val api: ClienteApi,
    private val cache: CacheDisco,
    private val calculo: CoroutineDispatcher = Dispatchers.Default,
    private val ana: ClienteAna = ClienteAna(),
) {
    companion object {
        const val TTL_RIOS_MS = 10 * 60_000L
        const val TTL_AVISOS_MS = 5 * 60_000L

        /**
         * Tras una falla al pedir el reporte de ANA (sin red, ANA caida, fuera del Peru), no se vuelve a pedir durante esto:
         * valen sus copias en disco. Inicio no espera otra vez los plazos de red en cada recarga.
         */
        const val PAUSA_ANA_MS = 10 * 60_000L

        /** Cuantos dias antes de ayer se borran las copias del reporte de ANA al guardar la de hoy (podarAna). */
        const val DIAS_COPIAS_ANA = 30L

        /**
         * Lo que casi no cambia no se vuelve a bajar en 12 h (con su copia en disco; la web guarda asi la tabla estacion):
         * la geometria de los rios del pais (rio_cauce_mapa.cauce_lejos, ~750 KB, una sola descarga para Inicio y el mapa:
         * riosPais) y las estaciones de SENAMHI de cada trazo, el trazo fino de un rio (cauceFino) y la tabla estacion de
         * SENAMHI (entera, estacionesSenamhi, y por caja, estaciones). Las senales (rio_cauce_senal, los avisos, las lecturas
         * de ANA, los latidos) siguen con sus plazos de 5 y 10 min (TTL_AVISOS_MS y TTL_RIOS_MS).
         */
        const val TTL_FIJOS_MS = 12 * 60 * 60_000L

        /** PostgREST devuelve a lo mas esto por consulta: las tablas mas largas se piden por paginas (offset). */
        const val PAGINA = 1000

        /**
         * La ultima lectura del historial que pide el medidor de Inicio (ultimaLecturaDeEstacion y ultimasLecturasRio) cambia
         * a lo mas cada hora: no se vuelve a pedir en 30 min (la web: lib/consultasRio.js TTL_MS).
         */
        const val TTL_ULTIMA_MS = 30 * 60_000L

        /** Cuantos dias atras mira la consulta de las ultimas lecturas de un rio (lib/consultasRio.js DIAS_RIO). */
        const val DIAS_RIO = 60L

        /** Lo que el medidor de Inicio lee de lectura_caudal (lib/consultasRio.js COLUMNAS). */
        private const val COLUMNAS_LECTURA = "estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,lat,lon"

        /** La copia de los avisos por lluvias que empiezan en los proximos dias (alertasProximas; tambien la lee CopiaInicio). */
        const val CLAVE_PROXIMAS = "alertas_proximas"

        /** El "code" de PostgREST de una columna que la base no tiene (lib/queries.js faltaColumna). */
        const val FALTA_COLUMNA = "42703"

        /** De donde llego una lectura de ANA (FuenteTelefonos.ORIGEN): se pide aparte, una base sin la columna no la tiene. */
        private const val COLUMNA_ORIGEN = "origen"

        /** Lo que alertasProximas guarda en vez de las filas si la base no tiene sus columnas. */
        private const val SIN_COLUMNA = "null"

        /**
         * Las filas de alertasProximas como las convierte el Repositorio desde la red o desde su copia en disco (CopiaInicio
         * las lee con esto): null si la base no tenia sus columnas (SIN_COLUMNA).
         */
        fun filasProximas(cuerpo: String): List<AlertaActual>? =
            if (cuerpo.trim() == SIN_COLUMNA) null else JsonSifec.decodeFromString(ListSerializer(AlertaActual.serializer()), cuerpo)
    }

    private suspend fun <T> consultar(clave: String, pedir: suspend () -> String, convertir: (String) -> T): Resultado<T> =
        consultarConPlazo(clave, 0L, pedir, convertir)

    private suspend fun <T> consultarConPlazo(clave: String, ttlMs: Long, pedir: suspend () -> String, convertir: (String) -> T): Resultado<T> {
        if (ttlMs > 0) {
            val copia = cache.leer(clave)
            if (copia != null && System.currentTimeMillis() - copia.second < ttlMs) {
                try {
                    return Resultado(convertir(copia.first), copia.second, false)
                } catch (_: Exception) { }
            }
        }
        try {
            val cuerpo = pedir()
            val dato = convertir(cuerpo)   // si no se entiende, no se guarda
            cache.guardar(clave, cuerpo)
            return Resultado(dato, System.currentTimeMillis(), false)
        } catch (e: CancellationException) {
            // la pantalla ya no quiere el dato (Http.get se cancela con la corrutina): ni copia ni error
            throw e
        } catch (e: Exception) {
            val consulta = clave.substringBefore(':')   // sin coordenadas ni ids: solo el nombre de la consulta
            ErrorConsulta.registrar(consulta, e)
            val copia = cache.leer(clave)
            if (copia != null) {
                // el motivo viaja con la copia: un 5xx es "SIFEC no responde", no "Sin conexión" (una respuesta que no
                // se entiende, sin ser ErrorConsulta, es RESPUESTA)
                val motivo = (e as? ErrorConsulta)?.motivo ?: ErrorConsulta.Motivo.RESPUESTA
                try {
                    return Resultado(convertir(copia.first), copia.second, true, motivo)
                } catch (_: Exception) { }
            }
            throw if (e is ErrorConsulta) e else ErrorConsulta.respuestaIlegible(e, "$consulta: ${e.javaClass.simpleName}")
        }
    }

    private inline fun <reified T> lista(cuerpo: String): List<T> =
        JsonSifec.decodeFromString(ListSerializer(kotlinx.serialization.serializer<T>()), cuerpo)

    /** titular_zona del departamento (null si la tarea titular aun no escribio ese departamento). */
    suspend fun titular(departamento: String): Resultado<TitularZona?> = consultar(
        "titular:$departamento",
        { supabase.get("titular_zona", mapOf(
            "select" to "departamento,nivel,titular_corto,titular,detalle,generado_en,revisado_en,origen",
            "departamento" to "eq.$departamento", "limit" to "1")) },
        { lista<TitularZona>(it).firstOrNull() },
    )

    /** Todas las alertas vigentes del pais (alerta_actual); la zona se filtra en la app. */
    suspend fun alertas(): Resultado<List<AlertaActual>> = consultar(
        "alertas",
        { supabase.get("alerta_actual", mapOf(
            "select" to "tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,ts,lat,lon,hasta,cobertura,en_capital,desde",
            "order" to "ts.desc", "limit" to "1000")) },
        { lista<AlertaActual>(it) },
    )

    /**
     * Los avisos de SENAMHI por lluvias que empiezan en los proximos Proximas.DIAS dias (lib/queries.js getAlertasProximas):
     * las filas vigentes de la tabla alerta con `desde` despues de `ahoraMs` y hasta Proximas.DIAS dias despues (alerta_actual
     * no muestra una fila antes de su `desde`), en el orden de la web (desde e id, por paginas), con el plazo de los avisos (5
     * min) y su copia en disco. null si la base no tiene esas columnas (FALTA_COLUMNA: un esquema de antes del modelo por
     * zona), como la web: no es una falla. Nunca suben el nivel de hoy (Proximas). Convertidas en `calculo` (Alertas la
     * pide desde el hilo principal; un aviso con muchos departamentos y dias trae cientos de filas).
     */
    suspend fun alertasProximas(ahoraMs: Long = System.currentTimeMillis()): Resultado<List<AlertaActual>?> = withContext(calculo) {
        consultarConPlazo(
            CLAVE_PROXIMAS, TTL_AVISOS_MS,
            {
                try {
                    porPaginas("alerta", mapOf(
                        "select" to "tipo,referencia,zona,nivel,detalle,desde,hasta,cobertura,en_capital",
                        "vigente" to "eq.true", "tipo" to "eq.aviso",
                        "desde" to "gt.${Instant.ofEpochMilli(ahoraMs)}",
                        "and" to "(desde.lte.${Instant.ofEpochMilli(ahoraMs + Proximas.DIAS * 24 * 60 * 60_000L)})",
                        "order" to "desde,id"))
                } catch (e: ErrorConsulta) {
                    if (e.codigoBd == FALTA_COLUMNA) SIN_COLUMNA else throw e
                }
            },
            { filasProximas(it) },
        )
    }

    /** Pronostico de las localidades dentro de la caja (hoy, manana y pasado). */
    suspend fun pronostico(caja: Caja): Resultado<List<PronosticoVigente>> = consultar(
        "pronostico:${caja.oeste},${caja.sur},${caja.este},${caja.norte}",
        { supabase.get("pronostico_vigente", mapOf(
            "select" to "codigo,nombre,departamento,lat,lon,fecha,emision,tmax,tmin,texto,tipo,posible,lluvia_segura,intensidad,momento,cielo,url",
            "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
            "order" to "codigo,fecha", "limit" to "1000")) },
        { lista<PronosticoVigente>(it).map(Senamhi::conUrlActual) },
    )

    /** Puntos de "A donde acudir" dentro de la caja (nunca la tabla entera: hay mas de 12 000). */
    suspend fun puntosAcudir(caja: Caja): Resultado<List<PuntoAcudir>> = consultar(
        "acudir:${caja.oeste},${caja.sur},${caja.este},${caja.norte}",
        { supabase.get("punto_acudir", mapOf(
            "select" to "clave,tipo,nombre,categoria,atiende_24h,direccion,distrito,provincia,departamento,telefono,lat,lon,fuente,fuente_url,atribucion,actualizado",
            "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
            "order" to "clave", "limit" to "3000")) },
        { lista<PuntoAcudir>(it) },
    )

    /**
     * Los ~100 rios con trazo del pais sin geometria (rio_cauce_mapa: nombre, rio de ANA, departamentos que cruza
     * y estaciones; ~15 KB; 10 min). El filtro por departamento se hace en la app (riosDelDepartamento).
     */
    suspend fun rioResumenes(): Resultado<List<RioCauceResumen>> = consultarConPlazo(
        "rios_resumen", TTL_RIOS_MS,
        { supabase.get("rio_cauce_mapa", mapOf(
            "select" to "rio_ana,rio,nombre,departamento,estaciones,km", "order" to "nombre", "limit" to "300")) },
        { lista<RioCauceResumen>(it) },
    )

    /**
     * Rios con trazo del departamento. Antes se pedia con departamento=ilike.*Huanuco*: en Postgres ilike
     * distingue tildes (Huánuco, Junín, Áncash, Apurímac y San Martín no encontraban ningun rio) y busca por
     * pedazos (Ica traia los de Huancavelica). Ahora se compara nombre por nombre en la app (Rios.delDepartamento).
     */
    suspend fun riosDelDepartamento(departamento: String): Resultado<List<RioCauceResumen>> {
        val todos = rioResumenes()
        return todos.copy(dato = Rios.delDepartamento(todos.dato, departamento))
    }

    /**
     * Lo ultimo que devolvio riosPais, ya convertido: dentro del plazo se devuelve sin volver a leer ni a convertir la copia
     * en disco (cada trazo se convierte una sola vez por lectura, para Inicio y para el mapa). `riosCandado`: si Inicio y el
     * mapa los piden a la vez, el segundo espera al primero y usa lo suyo (una sola descarga), aunque sea una copia de
     * respaldo o le falten las estaciones de SENAMHI: `riosVueltas` cuenta las lecturas terminadas, y si cambio mientras
     * esperaba, otro acaba de ir a la red.
     */
    @Volatile private var riosMemo: RiosPais? = null
    @Volatile private var riosVueltas = 0
    private val riosCandado = Mutex()

    /**
     * Lo que no depende de las estaciones de SENAMHI (las filas sin la geometria cruda y los trazos convertidos, sin sus
     * codigos), aparte: si esa consulta falla, riosPais solo la vuelve a pedir, sin volver a leer del disco los ~750 KB de
     * cauces_pais ni a convertir los trazos; al llegar los codigos, solo se suman a cada trazo.
     */
    private class GeometriaPais(val cauces: Resultado<List<RioCauceMapa>>, val trazos: Map<String, TrazoRio>)

    @Volatile private var geometriaMemo: GeometriaPais? = null

    /** La geometria memorizada si vale: de la red o de una copia dentro del plazo (no una copia de respaldo). */
    private fun geometriaVigente(g: GeometriaPais?): GeometriaPais? =
        g?.takeIf { !it.cauces.deCache && System.currentTimeMillis() - it.cauces.obtenidoEn < TTL_FIJOS_MS }

    /** La geometria de una lectura de cauces_pais, convertida en `calculo`; la misma copia ya convertida no se convierte otra vez. */
    private suspend fun geometriaDe(cauces: Resultado<List<RioCauceMapa>>): GeometriaPais {
        geometriaMemo?.takeIf { it.cauces.obtenidoEn == cauces.obtenidoEn }?.let { g ->
            return GeometriaPais(cauces.copy(dato = g.cauces.dato), g.trazos)
        }
        val g = withContext(calculo) {
            GeometriaPais(
                cauces.copy(dato = cauces.dato.map { if (it.cauce_lejos == null) it else it.copy(cauce_lejos = null) }),
                TrazoRio.deCauces(cauces.dato, null),
            )
        }
        geometriaMemo = g
        return g
    }

    /** Las estaciones de SENAMHI de cada trazo; fallida si no se pudieron leer (la cancelacion sigue). */
    private suspend fun senamhiDeCauces(): Result<Resultado<List<RioCauceSenamhi>>> = try {
        Result.success(withContext(calculo) { estacionesSenamhiCauces() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** El memo si vale: de la red o de una copia dentro del plazo (no una copia de respaldo), con sus estaciones de SENAMHI. */
    private fun riosVigentes(r: RiosPais?): RiosPais? {
        if (r == null || r.cauces.deCache) return null
        val senamhi = r.senamhi.getOrNull()?.takeIf { !it.deCache } ?: return null
        return r.takeIf { System.currentTimeMillis() - minOf(it.cauces.obtenidoEn, senamhi.obtenidoEn) < TTL_FIJOS_MS }
    }

    /**
     * Los rios del pais con su trazo, de una sola lectura de rio_cauce_mapa para Inicio (trazosPais) y el mapa: las filas
     * (caucesPais, sin la geometria cruda), las estaciones de SENAMHI de cada trazo (estacionesSenamhiCauces; fallida: no se
     * pudieron leer y no se dice que no tiene) y los trazos ya convertidos (TrazoRio.deCauces, por rio_ana) en `calculo`.
     * Las dos consultas van a la vez y guardan su copia 12 h (TTL_FIJOS_MS); dentro del plazo, lo ya convertido se devuelve
     * tal cual. Sin las estaciones de SENAMHI (o con su copia de respaldo), la vez siguiente se piden solo ellas: la
     * geometria vigente no se vuelve a leer ni a convertir (GeometriaPais).
     */
    suspend fun riosPais(): RiosPais {
        riosVigentes(riosMemo)?.let { return it }
        val vista = riosVueltas
        return riosCandado.withLock {
            riosVigentes(riosMemo)?.let { return@withLock it }
            // mientras se esperaba el candado otro termino una lectura (de la red o de su respaldo): se usa esa, sin volver
            // a la red enseguida
            if (riosVueltas != vista) riosMemo?.let { return@withLock it }
            val r = coroutineScope {
                val tSenamhi = async { senamhiDeCauces() }
                val geometria = geometriaVigente(geometriaMemo) ?: geometriaDe(caucesPais())
                val senamhi = tSenamhi.await()
                val codigos = senamhi.getOrNull()?.dato?.associate { it.rio_ana to it.estaciones_senamhi }
                // los codigos de cada trazo (sin leer: null, no se sabe cuales tiene; leidos y sin el rio: ninguno)
                val trazos = if (codigos == null) geometria.trazos
                else withContext(calculo) { geometria.trazos.mapValues { (id, t) -> t.copy(senamhi = codigos[id] ?: emptyList()) } }
                RiosPais(geometria.cauces, senamhi, trazos)
            }
            riosMemo = r
            riosVueltas++
            r
        }
    }

    /**
     * Los trazos de los rios del pais: con ellos Inicio mide cuanto queda tu zona de cada rio, tambien de los de otros
     * departamentos (el Mantaro pasa a 9 km de Huanta), y que estaciones de ANA estan junto a cada uno (Semaforo.zona,
     * Cauces.lecturasDelCauce), como el mapa. Los mismos que lee el mapa (riosPais: una sola descarga, 12 h, convertida una
     * sola vez), con la hora y el origen de la lectura de las filas.
     */
    suspend fun trazosPais(): Resultado<Map<String, TrazoRio>> {
        val r = riosPais()
        return Resultado(r.trazos, r.cauces.obtenidoEn, r.cauces.deCache, r.cauces.motivoCopia)
    }

    /** Lo ultimo que devolvio estacionesSenamhi, ya convertido (la tabla con sus busquedas se arma una sola vez por lectura). */
    @Volatile private var estacionesMemo: Resultado<TablaEstaciones>? = null

    /**
     * La tabla estacion de SENAMHI entera (cod, nombre, lat, lon; unas 1011 filas, por paginas de PAGINA ordenadas por
     * codigo; 12 h, TTL_FIJOS_MS, y su copia en disco): con ella se ubica la estacion de cada aviso hidrologico por su
     * codigo o su nombre (AvisosHidro.ubicar; zonaAhora.js ubicarAvisoHidro). Inicio la pide solo si algun rio que cuenta
     * tiene avisos (Semaforo.pideEstaciones). Convertida en `calculo`, con sus busquedas armadas una vez (TablaEstaciones).
     */
    suspend fun estacionesSenamhi(): Resultado<TablaEstaciones> {
        estacionesMemo?.let { r -> if (!r.deCache && System.currentTimeMillis() - r.obtenidoEn < TTL_FIJOS_MS) return r }
        val r = withContext(calculo) {
            consultarConPlazo(
                "estaciones_senamhi", TTL_FIJOS_MS,
                { porPaginas("estacion", mapOf("select" to "cod,nombre,lat,lon", "order" to "cod")) },
                { TablaEstaciones(lista<EstacionSenamhi>(it)) },
            )
        }
        estacionesMemo = r
        return r
    }

    /**
     * Todas las filas de una consulta, de PAGINA en PAGINA (limit y offset; `params` debe ordenar por una columna unica para
     * que las paginas no se pisen), juntas en un solo arreglo JSON: lo que se guarda en disco es la tabla entera. Corta en
     * la primera pagina incompleta (y, por las dudas, a las 50 paginas).
     */
    private suspend fun porPaginas(tabla: String, params: Map<String, String>): String {
        val filas = ArrayList<JsonElement>()
        var pagina = 0
        while (pagina < 50) {
            val cuerpo = supabase.get(tabla, params + mapOf("limit" to "$PAGINA", "offset" to "${pagina * PAGINA}"))
            val parte = JsonSifec.parseToJsonElement(cuerpo).jsonArray
            filas.addAll(parte)
            if (parte.size < PAGINA) break
            pagina++
        }
        return JsonArray(filas).toString()
    }

    /** Estaciones de SENAMHI cerca de un punto: con ellas se sabe el departamento donde esta la persona. */
    suspend fun estacionesCerca(lat: Double, lon: Double): Resultado<List<EstacionBreve>> {
        val caja = Geo.cajaAlrededor(lat, lon, 60.0)
        return consultar(
            "estaciones:${caja.oeste},${caja.sur},${caja.este},${caja.norte}",
            { supabase.get("estacion", mapOf(
                "select" to "departamento,lat,lon",
                "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
                "limit" to "500")) },
            { lista<EstacionBreve>(it) },
        )
    }

    /** Snapshot de la API de SIFEC (contexto El Nino, resumen, alertas con 'oficial', caudales). */
    suspend fun snapshot(apiUrl: String): Resultado<Snapshot> = consultar(
        "snapshot:$apiUrl",
        { api.snapshot(apiUrl) },
        { JsonSifec.decodeFromString(Snapshot.serializer(), it) },
    )

    /** Departamento en el que esta la persona: la estacion de SENAMHI mas cercana; si falla, la capital mas cercana. */
    suspend fun departamentoDe(lat: Double, lon: Double): String {
        try {
            val estaciones = estacionesCerca(lat, lon).dato.filter { it.lat != null && it.lon != null && !it.departamento.isNullOrBlank() }
            val cercana = estaciones.minByOrNull { Geo.distanciaKm(lat, lon, it.lat!!, it.lon!!) }
            val nombre = cercana?.departamento?.let { Departamentos.porNombre(it)?.nombre }
            if (nombre != null) return nombre
        } catch (e: CancellationException) {
            // la carga que pregunto fue reemplazada: no sigue con la capital mas cercana (el Mapa seguia con ese
            // departamento y escribia su centro y su posicion viejos, los del GPS, antes de notar la cancelacion)
            throw e
        } catch (_: Exception) { }
        return Departamentos.masCercano(lat, lon).nombre
    }

    // ---- mapa nativo (pestana Mapa) ----

    /** Avisos de SENAMHI que no han terminado, con su area en GeoJSON (aviso_vigente; 5 min). */
    suspend fun avisosVigentes(): Resultado<List<AvisoVigente>> = consultarConPlazo(
        "avisos_vigentes", TTL_AVISOS_MS,
        { supabase.get("aviso_vigente", mapOf(
            "select" to "id,tipo,anio,numero,mapa,nivel,titulo,tema,descripcion,inicio,fin,en_curso,departamentos,url,icono,texto_dia,anclas,geojson",
            "order" to "nivel", "limit" to "300")) },
        { lista<AvisoVigente>(it).map(Senamhi::conUrlActual) },
    )

    /** Ultima lectura de cada estacion de rio de ANA (caudal_actual; 10 min), con de donde llego (origen). */
    suspend fun caudales(): Resultado<List<CaudalActual>> = consultarConPlazo(
        "caudales", TTL_RIOS_MS,
        { conOrigen(
            "caudal_actual", "estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,lat,lon,ts_captura",
            mapOf("order" to "estacion", "limit" to "1000")) },
        { lista<CaudalActual>(it) },
    )

    /**
     * Las lecturas de ANA de `tabla` con sus `columnas` y de donde llego cada una (origen). Si la base no tiene esa columna
     * (42703), las mismas sin ella: son de ANA directo (lib/queries.js getCaudales y lib/consultasRio.js).
     */
    private suspend fun conOrigen(tabla: String, columnas: String, filtros: Map<String, String>): String = try {
        supabase.get(tabla, mapOf("select" to "$columnas,$COLUMNA_ORIGEN") + filtros)
    } catch (e: ErrorConsulta) {
        if (e.codigoBd != FALTA_COLUMNA) throw e
        supabase.get(tabla, mapOf("select" to columnas) + filtros)
    }

    /** Hasta cuando no se vuelve a pedir el reporte de ANA tras una falla (PAUSA_ANA_MS); 0: se puede pedir. */
    @Volatile private var anaPausaHasta = 0L

    /** El turno para leer el reporte de una fecha. `falloEn`: cuando fallo el ultimo pedido (System.nanoTime; con el candado). */
    private class TurnoAna {
        val candado = Mutex()
        var falloEn: Long? = null
    }

    /**
     * Si Inicio, el mapa, Alertas y el relevo leen el mismo reporte de ANA a la vez, el segundo espera al primero y usa su
     * copia (un solo pedido por fecha).
     */
    private val turnosAna = ConcurrentHashMap<LocalDate, TurnoAna>()

    /**
     * Los caudales de ANA leidos directo desde el telefono (dominio/AnaDirecta.kt): el reporte nacional de ayer y el de hoy
     * (fecha del Peru, `ahoraMs`), en paralelo, cada uno con su copia en disco y su plazo (hoy 15 min, ayer 6 h), leidos y
     * convertidos en `calculo`. Un reporte que no se pudo pedir ni tiene copia queda en error (LecturaAna.respondio lo
     * toma en cuenta). Es para la pantalla del telefono: lo que se le manda a SIFEC sale de reporteRelevo.
     */
    suspend fun anaDirecto(ahoraMs: Long = System.currentTimeMillis()): LecturaAna = coroutineScope {
        val hoy = Tiempo.hoyPeru(ahoraMs)
        val ayer = async { reporteAna(hoy.minusDays(1), AnaDirecta.PLAZO_AYER_MS) }
        val deHoy = async { reporteAna(hoy, AnaDirecta.PLAZO_HOY_MS, podar = true) }
        AnaDirecta.lectura(ayer.await(), deHoy.await())
    }

    /**
     * El reporte de ANA de `fecha` para el relevo (data/RelevoAna.kt), con sus filas crudas: el que leyo la pantalla si tiene
     * PLAZO_HOY_MS o menos (el plazo con que la pantalla lo da por fresco) o uno recien leido, que queda en disco y le sirve
     * a la pantalla. null si no se pudo leer: una copia de respaldo no se manda, el servidor la tomaria por lo que ANA dice
     * ahora. Una falla del relevo no deja a las pantallas en pausa.
     */
    suspend fun reporteRelevo(fecha: LocalDate): ReporteAna? =
        reporteAna(fecha, AnaDirecta.PLAZO_HOY_MS, podar = fecha == Tiempo.hoyPeru(), pausar = false)
            .takeIf { it.estado != EstadoReporte.ERROR && !it.deCache }

    /** Le manda a SIFEC un reporte de ANA (RelevoAna.cuerpo), una sola vez, y devuelve lo que respondio. Lanza ErrorConsulta. */
    suspend fun enviarRelevo(cuerpo: String): String = supabase.rpcUnaVez(RelevoAna.FUNCION, cuerpo)

    /**
     * Cada dia con lectura deja su copia ("ana_directo:<fecha>", ~75 kB) y solo se usan la de hoy y la de ayer: al guardar
     * la de hoy se borran las de los DIAS_COPIAS_ANA dias anteriores a ayer (un mes: cubre las semanas sin abrir la app).
     */
    private suspend fun podarAna(hoy: LocalDate) {
        for (d in 2L..DIAS_COPIAS_ANA + 1) cache.borrar(AnaDirecta.clave(hoy.minusDays(d)))
    }

    /**
     * El reporte de ANA de `fecha`: su copia si es mas nueva que `plazoMs`; si no, de la red (y se guarda) o, si la red
     * falla, la copia de antes (deCache). Tras una falla no se vuelve a pedir durante PAUSA_ANA_MS: Inicio no espera otra vez
     * los plazos de red con ANA inalcanzable. `podar` (el de hoy): si se leyo de la red y se guardo, se borran las copias de
     * los dias de antes de ayer (podarAna). Un pedido a la vez por fecha (turnosAna): quien espero a otro que fallo no lo
     * repite, y con una copia dentro de su plazo no se espera a nadie (el relevo puede estar releyendo el de ayer, que a la
     * pantalla le sirve 6 h). `pausar`: si una falla de este pedido pone la pausa (la del relevo, no).
     */
    private suspend fun reporteAna(fecha: LocalDate, plazoMs: Long, podar: Boolean = false, pausar: Boolean = true): ReporteAna = withContext(calculo) {
        copiaAna(fecha, plazoMs)?.let { return@withContext it }
        val pidio = System.nanoTime()
        val turno = turnosAna.getOrPut(fecha) { TurnoAna() }
        turno.candado.withLock {
            // otro pudo leerlo mientras se esperaba el turno
            copiaAna(fecha, plazoMs)?.let { return@withLock it }
            val falloMientras = turno.falloEn?.let { it - pidio >= 0 } == true
            val enPausa = falloMientras || System.currentTimeMillis() < anaPausaHasta
            val fallo = {
                turno.falloEn = System.nanoTime()
                if (pausar) anaPausaHasta = System.currentTimeMillis() + PAUSA_ANA_MS
            }
            try {
                var deRed = false
                val r = consultar(
                    AnaDirecta.clave(fecha),
                    {
                        if (enPausa) throw ErrorConsulta.sinConexion(IOException("ANA no respondio hace poco"), "ana_directo")
                        ana.reporte(fecha).also { deRed = true }
                    },
                    { AnaDirecta.filas(it) },
                )
                if (r.deCache && !enPausa) fallo()
                // de la red y entendido (si no, se habria usado la copia): ya se guardo
                if (podar && deRed && !r.deCache) podarAna(fecha)
                AnaDirecta.reporte(fecha, r.dato, r.obtenidoEn, r.deCache)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!enPausa) fallo()
                AnaDirecta.sinReporte(fecha)
            }
        }
    }

    /**
     * La copia en disco del reporte de `fecha` si tiene menos de `plazoMs` (menos aun si se guardo antes de que terminara ese
     * dia: AnaDirecta.plazoCopia), su hora no es futura y se entiende.
     */
    private suspend fun copiaAna(fecha: LocalDate, plazoMs: Long): ReporteAna? {
        val (cuerpo, guardada) = cache.leer(AnaDirecta.clave(fecha)) ?: return null
        if (System.currentTimeMillis() - guardada !in 0 until AnaDirecta.plazoCopia(fecha, guardada, plazoMs)) return null
        return try {
            AnaDirecta.reporte(fecha, AnaDirecta.filas(cuerpo), guardada)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * caudal_actual (`servidor`) con lo que el telefono lee de ANA si el servidor no la tiene al dia (AnaDirecta.necesita,
     * con los latidos ya leidos): la union de AnaDirecta.unir, la misma para Inicio, el mapa y Alertas. Con el servidor al
     * dia no se pide nada a ANA. Nunca falla por ANA: si el telefono tampoco la pudo leer, caudal_actual tal cual.
     */
    suspend fun caudalesConAna(
        servidor: Resultado<List<CaudalActual>>,
        latidos: Resultado<List<Latido>>?,
        ahoraMs: Long = System.currentTimeMillis(),
    ): CaudalesAna {
        val falta = withContext(calculo) { AnaDirecta.necesita(servidor.dato, latidos?.dato, latidos?.obtenidoEn, ahoraMs) }
        if (!falta) return AnaDirecta.unir(servidor.dato, null)
        val lectura = anaDirecto(ahoraMs)
        return withContext(calculo) { AnaDirecta.unir(servidor.dato, lectura) }
    }

    /**
     * La ultima lectura de ANA del historial (lectura_caudal) con valor y nivel de alerta, del pais o de `departamento`
     * (null si no hay ninguna); 10 min. caudal_actual guarda solo ayer y hoy: en un corte de ANA llega vacia y esta
     * lectura dice desde cuando no llegan sus caudales (la web: lib/queries.js getUltimaLecturaCaudal; el servidor:
     * titular.py SQL_ANA, que tambien pide el nivel de alerta).
     */
    suspend fun ultimaLecturaCaudal(departamento: String? = null): Resultado<LecturaCaudalBreve?> {
        val filtros = buildMap {
            put("select", "estacion,rio,departamento,fecha,hora")
            put("valor", "not.is.null")
            put("umbral_alerta", "not.is.null")
            if (departamento != null) put("departamento", "eq.$departamento")
            put("order", "fecha.desc,hora.desc")
            put("limit", "1")
        }
        return consultarConPlazo(
            "ultima_caudal:${departamento ?: ""}", TTL_RIOS_MS,
            { supabase.get("lectura_caudal", filtros) },
            { lista<LecturaCaudalBreve>(it).firstOrNull() },
        )
    }

    /**
     * La ultima lectura de cada estacion de la red hidrometrica de SENAMHI (hidro_senamhi_actual; 5 min). Con ANA sin
     * medir, la red toda en normal hace sus veces; sus colores se muestran pero nunca suben el nivel (HidroSenamhi).
     */
    suspend fun hidroSenamhi(): Resultado<List<HidroSenamhiActual>> = consultarConPlazo(
        "hidro_senamhi", TTL_AVISOS_MS,
        { supabase.get("hidro_senamhi_actual", mapOf(
            "select" to "codigo,estacion,rio,cuenca,departamento,lat,lon,fecha_hora,valor,unidad,umbral_rojo,tendencia,anomalia_pct,nivel_alerta,variable",
            "order" to "codigo", "limit" to "1000")) },
        { lista<HidroSenamhiActual>(it) },
    )

    /**
     * El aviso de SENAMHI de posibles huaicos en un punto: POST /rest/v1/rpc/quebrada_en {lon, lat} (siempre una fila;
     * null si llega vacia). Va siempre a la red y no se guarda en disco: el punto puede ser la posicion de la persona,
     * que SIFEC no guarda, y una copia vieja no dice el aviso que rige. Lanza ErrorConsulta; con codigo 404 la funcion
     * no existe en la BD (migracion sin aplicar) y Inicio no muestra el bloque (QuebradaInicio).
     */
    suspend fun quebradaEn(lat: Double, lon: Double): Resultado<FilaQuebrada?> {
        try {
            val argumentos = buildJsonObject {
                put("lon", lon)
                put("lat", lat)
            }.toString()
            val fila = Quebrada.fila(supabase.rpc("quebrada_en", argumentos))
            return Resultado(fila, System.currentTimeMillis(), false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorConsulta.registrar("quebrada", e)
            throw if (e is ErrorConsulta) e else ErrorConsulta.respuestaIlegible(e, "quebrada: ${e.javaClass.simpleName}")
        }
    }

    /** Rios vigilados con cauce y afluentes (rio_vigilado_mapa; hoy solo el Mashcon; 10 min). */
    suspend fun riosVigilados(): Resultado<List<RioVigiladoMapa>> = consultarConPlazo(
        "rios_vigilados", TTL_RIOS_MS,
        { supabase.get("rio_vigilado_mapa", mapOf(
            "select" to "id,nombre,departamento,estacion_ana,rio_ana,centro_lat,centro_lon,zoom,cauce,afluentes,fuentes", "limit" to "20")) },
        { lista<RioVigiladoMapa>(it) },
    )

    /** Zonas que un rio vigilado podria afectar (rio_zona_mapa; 10 min). */
    suspend fun zonasRioVigilado(): Resultado<List<RioZonaMapa>> = consultarConPlazo(
        "zonas_rio_vigilado", TTL_RIOS_MS,
        { supabase.get("rio_zona_mapa", mapOf(
            "select" to "clave,rio,tipo,subtipo,orden,nombre,texto,fuente,fuente_url,licencia,atribucion,metodo,fecha_fuente,area_km2,geojson",
            "order" to "orden", "limit" to "200")) },
        { lista<RioZonaMapa>(it) },
    )

    /** Senales de hoy de los rios vigilados (rio_senal; 5 min). */
    suspend fun senalesRioVigilado(): Resultado<List<RioSenal>> = consultarConPlazo(
        "senales_rio_vigilado", TTL_AVISOS_MS,
        { supabase.get("rio_senal", mapOf("select" to "rio,avisos_lluvia,lluvia_cuenca,avisos_hidro", "limit" to "20")) },
        { lista<RioSenal>(it).map(Senamhi::conUrlActual) },
    )

    /**
     * Los ~100 rios del pais con el trazo de ~50 m (rio_cauce_mapa.cauce_lejos, ~750 KB; 12 h: casi no cambian). Inicio y
     * el mapa la leen por riosPais (una sola descarga, convertida una sola vez). Convertidos en `calculo`.
     */
    suspend fun caucesPais(): Resultado<List<RioCauceMapa>> = withContext(calculo) {
        consultarConPlazo(
            "cauces_pais", TTL_FIJOS_MS,
            { supabase.get("rio_cauce_mapa", mapOf(
                "select" to "rio_ana,rio,nombre,departamento,estaciones,km,fuente,fuente_url,licencia,vigilado,cauce_lejos",
                "order" to "rio_ana", "limit" to "300")) },
            { lista<RioCauceMapa>(it) },
        )
    }

    /**
     * Las estaciones de SENAMHI que nombra el trazo de cada rio del pais (rio_cauce_mapa.estaciones_senamhi; 12 h, como los
     * trazos). Va aparte del trazo (si esa columna falla, los trazos igual se dibujan): el mapa la usa para decir por que una
     * zona va en gris (lib/cauces.js motivoGris) y para saber que estaciones de la red miden el rio (map/luzRio.js
     * estacionesSenamhiDelTrazo); Inicio, con los trazos. Las dos las leen por riosPais.
     */
    suspend fun estacionesSenamhiCauces(): Resultado<List<RioCauceSenamhi>> = consultarConPlazo(
        "cauces_senamhi", TTL_FIJOS_MS,
        { supabase.get("rio_cauce_mapa", mapOf("select" to "rio_ana,estaciones_senamhi", "order" to "rio_ana", "limit" to "300")) },
        { lista<RioCauceSenamhi>(it) },
    )

    /**
     * La ultima lectura de una estacion de ANA en el historial (lectura_caudal), tenga o no nivel de alerta (10 min): en un
     * corte largo, la zona del rio vigilado sin fila en caudal_actual dice desde cuando no hay datos de su estacion (la web:
     * lib/consultasRio.js ultimaLecturaCaudal). null si no hay ninguna.
     */
    suspend fun ultimaLecturaEstacion(estacion: String, rio: String? = null): Resultado<LecturaCaudalBreve?> {
        val filtros = buildMap {
            put("select", "estacion,rio,departamento,fecha,hora")
            put("estacion", "eq.$estacion")
            if (!rio.isNullOrBlank()) put("rio", "eq.$rio")
            put("order", "fecha.desc,hora.desc")
            put("limit", "1")
        }
        return consultarConPlazo(
            "ultima_estacion:$estacion:${rio ?: ""}", TTL_RIOS_MS,
            { supabase.get("lectura_caudal", filtros) },
            { lista<LecturaCaudalBreve>(it).firstOrNull() },
        )
    }

    /**
     * La lectura mas nueva de una estacion de ANA en el historial (lectura_caudal), de hoy o de hace semanas, con su valor,
     * su unidad, sus umbrales y su posicion (30 min; la web: lib/consultasRio.js ultimaLecturaCaudal): el medidor de Inicio
     * sin una lectura que valga dice cual fue, cuanto marco y a cuanto queda. `rio` desempata estaciones del mismo nombre en
     * rios distintos. null si nunca midio.
     */
    suspend fun ultimaLecturaDeEstacion(estacion: String, rio: String? = null): Resultado<CaudalActual?> {
        val filtros = buildMap {
            put("estacion", "eq.$estacion")
            if (!rio.isNullOrBlank()) put("rio", "eq.$rio")
            put("order", "fecha.desc,hora.desc")
            put("limit", "1")
        }
        return consultarConPlazo(
            "ultima_lectura:$estacion:${rio ?: ""}", TTL_ULTIMA_MS,
            { conOrigen("lectura_caudal", COLUMNAS_LECTURA, filtros) },
            { lista<CaudalActual>(it).firstOrNull() },
        )
    }

    /**
     * La lectura mas nueva de cada estacion de ANA de un rio (`rio` como lo escribe ANA: "Mantaro") en los ultimos 60 dias,
     * de la mas nueva a la mas vieja (30 min; la web: lib/consultasRio.js ultimasLecturasRio): el medidor de un rio con trazo
     * sin fila en caudal_actual elige la mas cercana. La consulta trae a lo mas 500 filas y puede dejar fuera una estacion
     * que callo hace dias: las de `estaciones` (las del trazo) que falten se piden una por una (ultimaLecturaDeEstacion); si
     * alguna falla, se sigue con las demas. Vacia si no hay ninguna. Convertidas en `calculo` (hasta 500 filas).
     */
    suspend fun ultimasLecturasRio(
        rio: String, estaciones: List<String> = emptyList(), ahoraMs: Long = System.currentTimeMillis(),
    ): Resultado<List<CaudalActual>> = withContext(calculo) {
        val lista = estaciones.filter { it.isNotBlank() }.distinct().sorted()
        val desde = Tiempo.hoyPeru(ahoraMs).minusDays(DIAS_RIO).toString()
        val delRio = consultarConPlazo(
            "ultimas_lecturas_rio:$rio${if (lista.isNotEmpty()) ":" + lista.joinToString("|") else ""}", TTL_ULTIMA_MS,
            { conOrigen("lectura_caudal", COLUMNAS_LECTURA, mapOf(
                "rio" to "eq.$rio", "fecha" to "gte.$desde", "order" to "fecha.desc,hora.desc", "limit" to "500")) },
            { UltimasLecturas.deCadaEstacion(lista<CaudalActual>(it)) },
        )
        val faltan = UltimasLecturas.queFaltan(delRio.dato, lista)
        if (faltan.isEmpty()) return@withContext delRio
        val extra = coroutineScope {
            faltan.map { e ->
                async {
                    try {
                        ultimaLecturaDeEstacion(e, rio).dato
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (_: Exception) {
                        null
                    }
                }
            }.map { it.await() }
        }
        delRio.copy(dato = UltimasLecturas.juntar(delRio.dato, extra.filterNotNull(), desde))
    }

    /** Trazo fino (~6 m) de un rio, solo cuando esta a la vista de cerca (12 h: casi no cambia). */
    suspend fun cauceFino(rioAna: String): Resultado<RioCauceDetalle?> = consultarConPlazo(
        "cauce_fino:$rioAna", TTL_FIJOS_MS,
        { supabase.get("rio_cauce_mapa", mapOf("select" to "rio_ana,cauce", "rio_ana" to "eq.$rioAna", "limit" to "1")) },
        { lista<RioCauceDetalle>(it).firstOrNull() },
    )

    /**
     * Las senales de hoy de cada rio con trazo del pais (rio_cauce_senal: lecturas y avisos hidrologicos; 5 min): el mapa
     * y Inicio (tu rio puede ser de otro departamento) leen la misma. Convertidas en `calculo` (cientos de lecturas).
     */
    suspend fun senalesCauces(): Resultado<List<RioCauceSenal>> = withContext(calculo) {
        consultarConPlazo(
            "senales_cauces", TTL_AVISOS_MS,
            { supabase.get("rio_cauce_senal", mapOf("select" to "rio_ana,lecturas,avisos_hidro", "limit" to "300")) },
            { lista<RioCauceSenal>(it).map(Senamhi::conUrlActual) },
        )
    }

    /** Zonas estimadas con el relieve de los rios pedidos (rio_cauce_zona_mapa), nunca el pais entero (10 min). */
    suspend fun zonasCauces(riosAna: List<String>): Resultado<List<RioCauceZonaMapa>> {
        val ids = riosAna.filter { it.isNotBlank() }.distinct().sorted()
        if (ids.isEmpty()) return Resultado(emptyList(), System.currentTimeMillis(), false)
        val enLista = ids.joinToString(",") { "\"" + it.replace("\"", "") + "\"" }
        return consultarConPlazo(
            "zonas_cauces:${ids.joinToString("|")}", TTL_RIOS_MS,
            { supabase.get("rio_cauce_zona_mapa", mapOf(
                "select" to "clave,rio_ana,subtipo,area_km2,metodo,fuente,licencia,nota,atribucion,geojson",
                "rio_ana" to "in.($enLista)", "order" to "clave", "limit" to "200")) },
            { lista<RioCauceZonaMapa>(it) },
        )
    }

    /** Estaciones de SENAMHI dentro de la caja (tabla estacion; 12 h, como la tabla entera). */
    suspend fun estaciones(caja: Caja): Resultado<List<EstacionSenamhi>> = consultarConPlazo(
        "estaciones_mapa:${caja.oeste},${caja.sur},${caja.este},${caja.norte}", TTL_FIJOS_MS,
        { supabase.get("estacion", mapOf(
            "select" to "cod,nombre,tipo,estado,departamento,lat,lon",
            "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
            "order" to "cod", "limit" to "1000")) },
        { lista<EstacionSenamhi>(it) },
    )

    /** Puntos de "A donde acudir" para el mapa: la misma consulta por caja, con plazo de 10 min. */
    suspend fun puntosAcudirMapa(caja: Caja): Resultado<List<PuntoAcudir>> = consultarConPlazo(
        "acudir:${caja.oeste},${caja.sur},${caja.este},${caja.norte}", TTL_RIOS_MS,
        { supabase.get("punto_acudir", mapOf(
            "select" to "clave,tipo,nombre,categoria,atiende_24h,direccion,distrito,provincia,departamento,telefono,lat,lon,fuente,fuente_url,atribucion,actualizado",
            "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
            "order" to "clave", "limit" to "3000")) },
        { lista<PuntoAcudir>(it) },
    )

    suspend fun limpiarCache() = cache.limpiar()

    // ---- comunidad (reportes ciudadanos) y cuenta ----

    /**
     * Escrituras con sesion (crear reporte, votar, comentar, foto, mis reportes, perfil). Lo pone el
     * Contenedor (SifecApp) al arrancar; null si la app no tiene Supabase configurado.
     */
    var comunidad: ComunidadSupabase? = null
    private fun comunidadOFalla(): ComunidadSupabase = comunidad ?: throw ErrorConsulta.sinConfigurar("falta la dirección o la llave pública de Supabase")

    /**
     * Reportes vigentes dentro de la caja (la RLS solo entrega los que no vencieron; sin la columna
     * autor). Los mas nuevos primero; el orden por confianza y cercania lo hace dominio/Comunidad.kt.
     * La pestana Comunidad pide Comunidad.CAJA_PERU; el mapa, su vista. Siempre va a la red; la copia
     * en disco solo sirve sin conexion (deCache = true).
     */
    suspend fun reportesVigentes(caja: Caja): Resultado<List<ReporteVigente>> = consultar(
        "reportes:${caja.oeste},${caja.sur},${caja.este},${caja.norte}",
        { supabase.get("report", mapOf(
            "select" to ComunidadSupabase.COLS_REPORTE,
            "lat" to "gte.${caja.sur}", "and" to "(lat.lte.${caja.norte},lon.gte.${caja.oeste},lon.lte.${caja.este})",
            "order" to "creado_en.desc", "limit" to "500")) },
        { lista<ReporteVigente>(it) },
    )

    /** Un reporte por id; null si no existe o ya vencio (la RLS no lo entrega). */
    suspend fun reporte(id: String): Resultado<ReporteVigente?> = consultar(
        "reporte:$id",
        { supabase.get("report", mapOf("select" to ComunidadSupabase.COLS_REPORTE, "id" to "eq.$id", "limit" to "1")) },
        { lista<ReporteVigente>(it).firstOrNull() },
    )

    /** Comentarios de un reporte (lectura publica, sin autor), del mas viejo al mas nuevo. */
    suspend fun comentarios(reportId: String): Resultado<List<ComentarioReporte>> = consultar(
        "comentarios:$reportId",
        { supabase.get("comentario", mapOf(
            "select" to ComunidadSupabase.COLS_COMENTARIO, "report_id" to "eq.$reportId", "order" to "creado_en", "limit" to "200")) },
        { lista<ComentarioReporte>(it) },
    )

    suspend fun misReportes(): List<ReporteVigente> = comunidadOFalla().misReportes()

    suspend fun crearReporte(tipo: String, subtipo: String?, descripcion: String?, fotoUrl: String?, lat: Double, lon: Double): ReporteVigente =
        comunidadOFalla().crearReporte(tipo, subtipo, descripcion, fotoUrl, lat, lon)

    /** valor 1 o -1; null quita el voto. */
    suspend fun votar(reportId: String, valor: Int?) = comunidadOFalla().votar(reportId, valor)

    suspend fun comentar(reportId: String, texto: String): ComentarioReporte = comunidadOFalla().comentar(reportId, texto)

    /** Sube un JPEG (ya reducido a 1280 px) al bucket "reportes" en la carpeta del uid; devuelve la URL publica. */
    suspend fun subirFoto(jpeg: ByteArray, uid: String): String = comunidadOFalla().subirFoto(jpeg, uid)

    suspend fun perfilPropio(): PerfilPropio? = comunidadOFalla().perfil()

    suspend fun misVotos(ids: List<String>): Map<String, Int> = comunidadOFalla().misVotos(ids)

    // ---- capas del mapa nativo que faltaban frente a la web (ui/mapa) ----

    /** Pronostico de todas las localidades (hoy, manana y pasado; ~700 filas) para la capa del mapa; 30 min. */
    suspend fun pronosticoMapa(): Resultado<List<PronosticoLocalidad>> = consultarConPlazo(
        "pronostico_mapa", 30 * 60_000L,
        { supabase.get("pronostico_vigente", mapOf(
            "select" to "codigo,nombre,departamento,lat,lon,fecha,emision,tmax,tmin,texto,tipo,posible,por,lluvia_segura,granizo,intensidad,momento,cielo,url",
            "order" to "codigo,fecha", "limit" to "3000")) },
        { lista<PronosticoLocalidad>(it).map(Senamhi::conUrlActual) },
    )

    /** Estado del nowcasting por horizonte (nowcast_estado). Siempre a la red: si falla, el error se muestra. */
    suspend fun nowcastEstado(): Resultado<List<NowcastEstado>> = consultar(
        "nowcast_estado",
        { supabase.get("nowcast_estado", mapOf(
            "select" to "horizonte_min,fichero,emision,valido_desde,valido_hasta,manchas,ts_captura,vence_en,vigente", "limit" to "10")) },
        { lista<NowcastEstado>(it) },
    )

    /** Manchas vigentes de un horizonte (nowcast_vigente, 0 | 60 | 120 min); vacio si SENAMHI no publica hace mas de 30 min. */
    suspend fun nowcastVigente(horizonteMin: Int): Resultado<List<NowcastMancha>> = consultar(
        "nowcast_vigente:$horizonteMin",
        { supabase.get("nowcast_vigente", mapOf(
            "select" to "horizonte_min,nivel,emision,valido_desde,valido_hasta,geojson", "horizonte_min" to "eq.$horizonteMin", "limit" to "10")) },
        { lista<NowcastMancha>(it) },
    )

    /** Lluvia de la ultima hora en las estaciones automaticas de SENAMHI (lluvia_senamhi_actual; 5 min). */
    suspend fun lluviaAhora(): Resultado<List<LluviaSenamhiActual>> = consultarConPlazo(
        "lluvia_ahora", TTL_AVISOS_MS,
        { supabase.get("lluvia_senamhi_actual", mapOf(
            "select" to "clave,nombre,departamento,provincia,distrito,pp_1h,umbral_1h,pp_6h,umbral_6h,medido_en,lat,lon", "limit" to "2000")) },
        { lista<LluviaSenamhiActual>(it) },
    )

    /** Desbordes y danos pasados de los rios vigilados (rio_incidente), del mas nuevo al mas viejo; 60 min. */
    suspend fun incidentesRio(): Resultado<List<RioIncidente>> = consultarConPlazo(
        "incidentes_rio", 60 * 60_000L,
        { supabase.get("rio_incidente", mapOf(
            "select" to "id,rio,fecha,fecha_texto,tipo,titulo,lugar,detalle,precision,precision_texto,caudal_m3s,fuente_tipo,fuente,fuente_url,otras_fuentes,lat,lon",
            "order" to "fecha.desc.nullslast", "limit" to "500")) },
        { lista<RioIncidente>(it) },
    )

    /** Mapa de un evento El Nino y un trimestre (tabla mapa, variable FEN; ~750 KB); un dia en disco (no cambia). */
    suspend fun mapaFen(periodo: String, trimestre: String): Resultado<MapaFen?> = consultarConPlazo(
        "fen:$periodo|$trimestre", 24 * 60 * 60_000L,
        { supabase.get("mapa", mapOf(
            "select" to "titulo,periodo,trimestre,meses,fuente,geojson", "variable" to "eq.FEN",
            "periodo" to "eq.$periodo", "trimestre" to "eq.$trimestre", "limit" to "1")) },
        { lista<MapaFen>(it).firstOrNull() },
    )

    /** Franja de atencion referencial de un rio del pais (rio_cauce_mapa.franja); 10 min. */
    suspend fun franjaRio(rioAna: String): Resultado<RioCauceFranja?> = consultarConPlazo(
        "franja:$rioAna", TTL_RIOS_MS,
        { supabase.get("rio_cauce_mapa", mapOf("select" to "rio_ana,ancho_m,franja", "rio_ana" to "eq.$rioAna", "limit" to "1")) },
        { lista<RioCauceFranja>(it).firstOrNull() },
    )

    /** Latido de una ingesta (p. ej. lluvia_nacional: trae las fechas de las capas WMS de SENAMHI); 10 min. */
    suspend fun latido(servicio: String): Resultado<Latido?> = consultarConPlazo(
        "latido:$servicio", TTL_RIOS_MS,
        { supabase.get("latido", mapOf("select" to "servicio,ts,resumen", "servicio" to "eq.$servicio", "limit" to "1")) },
        { lista<Latido>(it).firstOrNull() },
    )

    /**
     * Los latidos de todas las tareas que lee la app (Salud.LATIDOS) en una sola consulta y con una sola clave de copia, la
     * de CopiaInicio.Claves.latidos; 5 min. Inicio, Alertas y el mapa piden lo mismo: Inicio y Alertas se quedan con los de
     * la zona (Salud.latidosDe con Salud.SERVICIOS: avisos de SENAMHI, ingesta, relevo de ANA, pronostico y avisos
     * hidrologicos) y el mapa, ademas, con los de la nota de la capa de SENAMHI (HidroSenamhi.LATIDOS). Los de la zona los
     * lee Semaforo.zona: con el lector de avisos caido no se dice "no hay avisos" y la zona no queda en "Normal".
     */
    suspend fun latidos(): Resultado<List<Latido>> {
        val nombres = Salud.LATIDOS.sorted()
        return consultarConPlazo(
            "latidos:${nombres.joinToString("|")}", TTL_AVISOS_MS,
            { supabase.get("latido", mapOf("select" to "servicio,ts,resumen", "servicio" to "in.(${nombres.joinToString(",")})", "limit" to "20")) },
            { lista<Latido>(it) },
        )
    }

    /**
     * Hora del dato mas reciente de la lluvia por satelite (NASA GIBS, IMERG 30 min), como la web: un
     * HEAD a "default" trae Layer-Time-Actual, pero a veces anuncia un paso que aun no publico (404):
     * se confirma con otro HEAD y, si falta, se retrocede de a 30 min hasta 6 veces. null si no hay
     * hora confirmada (la capa usa "default"). Lanza ErrorConsulta si GIBS no responde. Cada HEAD se
     * puede cancelar (Http.pedir): una carga reemplazada no deja hilos esperando.
     */
    suspend fun horaSatelite(): String? {
        val base = pe.simpac.app.dominio.Lluvia.GIBS
        val matriz = pe.simpac.app.dominio.Lluvia.GIBS_MATRIZ
        val celda = "5/16/9"   // una celda (z/y/x) sobre el Peru
        fun head(url: String): okhttp3.Request =
            okhttp3.Request.Builder().url(url).head().header("User-Agent", "SIFEC-Android").build()
        val anunciada: Long = try {
            val (codigo, actual) = Http.pedir(head("$base/default/$matriz/$celda.png")) { it.code to it.header("Layer-Time-Actual") }
            if (codigo !in 200..299) throw ErrorConsulta.porCodigo(codigo, "GIBS HEAD default -> $codigo")
            pe.simpac.app.dominio.Tiempo.parsearMs(actual) ?: return null
        } catch (e: java.io.IOException) {
            val error = if (e is ErrorConsulta) e else ErrorConsulta.sinConexion(e, "GIBS HEAD default")
            ErrorConsulta.registrar("satelite", error)
            throw error
        }
        for (i in 0 until 6) {
            val ms = anunciada - i * 30 * 60_000L
            val hora = java.time.Instant.ofEpochMilli(ms).toString().replace(".000Z", "Z")
            val existe = try { Http.pedir(head("$base/$hora/$matriz/$celda.png")) { it.isSuccessful } } catch (_: java.io.IOException) { false }
            if (existe) return hora
        }
        return null
    }

    /** GET de prueba de una imagen WMS de SENAMHI (una celda del pais): false si el servidor no responde. Cancelable. */
    suspend fun pruebaWms(url: String): Boolean = try {
        Http.pedir(okhttp3.Request.Builder().url(url).get().header("User-Agent", "SIFEC-Android").build()) { r ->
            r.isSuccessful && (r.header("Content-Type") ?: "").startsWith("image/")
        }
    } catch (_: java.io.IOException) { false }
}

/**
 * rio_cauce_mapa (solo rio_ana y estaciones_senamhi): los codigos de las estaciones de SENAMHI que nombra el trazo de un
 * rio del pais. Una lista vacia es un rio sin estacion de SENAMHI; un null de la base llega como lista vacia.
 */
@Serializable
data class RioCauceSenamhi(val rio_ana: String, val estaciones_senamhi: List<String> = emptyList())

/**
 * Los rios del pais de una lectura de rio_cauce_mapa (Repositorio.riosPais), para Inicio y el mapa: `cauces`, las filas sin
 * la geometria cruda (cauce_lejos va convertida en `trazos`); `senamhi`, las estaciones de SENAMHI de cada trazo (fallida:
 * no se pudieron leer); `trazos`, los trazos por rio_ana (TrazoRio.senamhi null si esas estaciones no se leyeron).
 */
class RiosPais(
    val cauces: Resultado<List<RioCauceMapa>>,
    val senamhi: Result<Resultado<List<RioCauceSenamhi>>>,
    val trazos: Map<String, TrazoRio>,
)

