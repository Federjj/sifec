package pe.simpac.app.ui.inicio

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Rios
import pe.simpac.app.ubicacion.Posicion
import pe.simpac.app.ubicacion.Ubicacion
import pe.simpac.app.ui.CargaUnica
import java.io.File

/**
 * Inicio: la zona (GPS o elegida), lo que dicen las fuentes de ella y la copia guardada mientras tanto.
 *
 * Una carga (cargar):
 *  1. Pinta enseguida lo que se sabe: la copia guardada de la zona de respaldo (AjustesApp.zonaEfectiva: donde el GPS
 *     ubico el telefono la ultima vez o el departamento elegido) con "Datos guardados el ... Actualizando…"; sin copia,
 *     el esqueleto solo en la tarjeta de la zona (los botones de llamada y "A dónde acudir" estan siempre).
 *  2. A la vez lee la posicion (si se usa el GPS) y pide todo lo que no depende del departamento, mas el resumen del
 *     departamento de respaldo. Si el GPS da otro departamento, pide solo lo de ese (y pinta su copia); si da el mismo,
 *     no repite nada. El departamento del GPS se guarda (Ajustes.guardarDepartamentoGps: lo siguen las notificaciones y
 *     el proximo arranque); la posicion no se guarda.
 *  3. Arma la pantalla con ArmadoInicio y la publica si esta carga sigue viva (CargaUnica).
 */
class InicioViewModel(app: Application) : AndroidViewModel(app) {
    private val contenedor = (app as SifecApp).contenedor
    private val repo = contenedor.repositorio
    private val ajustes = contenedor.ajustes
    // la misma carpeta de la cache del Repositorio (Contenedor): aqui solo se lee
    private val copia = CopiaInicio(CacheDisco(File(app.filesDir, "simpac_cache")))

    // Arranca "leyendo ajustes": hasta saber si hay que explicar el GPS no se dibuja nada, asi la primera apertura no
    // muestra la pantalla de datos para despues cruzar a "Tu ubicacion".
    private val _estado = MutableStateFlow(EstadoInicio(leyendoAjustes = true))
    val estado: StateFlow<EstadoInicio> = _estado

    // una sola carga viva: la nueva (otra zona, tirar para actualizar, volver con la ubicacion prendida) cancela la anterior
    private val carga = CargaUnica(viewModelScope)

    /** Lo que dio el GPS en esta carga: el estado, la posicion (solo en memoria) y su departamento. */
    private data class ZonaGps(val estado: EstadoGps, val posicion: Posicion? = null, val departamento: String? = null)

    init {
        cargar()
        // La zona elegida vive en Ajustes: cada cambio recarga Inicio, venga de aqui ("cambiar", la explicacion del GPS)
        // o de Cuenta > Ajustes. El departamento que guarda el GPS no esta en zonaYDecision: guardarlo no recarga.
        viewModelScope.launch {
            ajustes.flujo.map { it.zonaYDecision }.distinctUntilChanged().drop(1).collect { cargar() }
        }
    }

    /** La persona ya vio la explicacion del GPS y decidio (usar = acepto el permiso). */
    fun gpsDecidido(usar: Boolean) {
        viewModelScope.launch {
            // la explicacion se va de inmediato: mientras se lee la zona se ve la pantalla cargando, no la del permiso
            _estado.value = _estado.value.copy(explicarGps = false, cargando = true)
            val antes = ajustes.actual()
            ajustes.guardarDecisionGps(usar)
            // el cambio llega por ajustes.flujo y recarga (init); si ya estaba guardada esa decision, no hay cambio y se recarga aqui
            if (antes.yaDecidioGps(usar)) cargar()
        }
    }

    fun elegirDepartamento(nombre: String) {
        viewModelScope.launch {
            val antes = ajustes.actual()
            ajustes.guardarZona(nombre)
            // el cambio llega por Ajustes: recargan Inicio, "A donde acudir", Comunidad y el Mapa, y Alertas re-filtra
            // "Mi zona"; elegir la zona que ya estaba no cambia la zona (nadie recarga solo), asi que se pide aqui
            if (antes.yaEsLaZona(nombre)) cargar()
        }
    }

    fun cargar() {
        carga.lanzar {
            val conf = ajustes.actual()
            if (!conf.gpsExplicado) {
                _estado.value = EstadoInicio(cargando = false, explicarGps = true, departamento = conf.departamento)
                return@lanzar
            }
            val app = getApplication<Application>()
            val respaldo = Departamentos.canonico(conf.zonaEfectiva) ?: conf.zonaEfectiva
            pintarMientras(respaldo, centroDe(respaldo), conf, porGps = conf.zonaPorGps)
            val datos = leerTodo(app, conf, respaldo)
            // solo hace falta saberlo si el resumen o las alertas no llegaron de la red (copia en disco o error)
            val sinRed = listOf(datos.titular, datos.alertas).any { it.deCache || it is Consulta.Fallo }
            val hayInternet = if (sinRed) RedTelefono.hayInternet(app) else null
            // armar recorre los rios y las estaciones del pais: fuera del hilo principal
            val nuevo = withContext(Dispatchers.Default) { ArmadoInicio.armar(datos, System.currentTimeMillis(), hayInternet) }
            // Reemplazada por otra carga mientras esperaba el GPS o la red: no escribe (antes una recarga por GPS terminaba
            // despues del departamento elegido a mano y volvia a pintar la zona del GPS).
            currentCoroutineContext().ensureActive()
            _estado.value = publicar(_estado.value, nuevo, hayInternet)
        }
    }

    /**
     * Si la pantalla no tiene datos de `departamento` (arranque, otra zona), pinta su copia guardada con "Actualizando…"
     * (o la zona cargando, sin copia); si ya los tiene, solo marca que se esta actualizando ("tirar para actualizar").
     */
    private suspend fun pintarMientras(departamento: String, centro: Coord, conf: AjustesApp, porGps: Boolean) {
        val actual = _estado.value
        if (!actual.leyendoAjustes && !actual.explicarGps && actual.tieneDatos && actual.departamento == departamento) {
            _estado.value = actual.copy(cargando = true, error = null)
            return
        }
        // decodificar la copia (cientos de KB de JSON) y armarla, fuera del hilo principal
        val pintado = withContext(Dispatchers.Default) {
            copia.leer(departamento, centro, conf.apiUrl, porGps)?.let { ArmadoInicio.armar(it, System.currentTimeMillis(), copia = true).copy(cargando = true) }
        }
        currentCoroutineContext().ensureActive()
        _estado.value = pintado
            ?: EstadoInicio(cargando = true, departamento = departamento, porGps = porGps, centroLat = centro.lat, centroLon = centro.lon)
    }

    /** Todas las consultas de Inicio, en paralelo con la posicion; el resumen se vuelve a pedir solo si el GPS cambia el departamento. */
    private suspend fun leerTodo(app: Application, conf: AjustesApp, respaldo: String): DatosInicio = coroutineScope {
        val tGps: Deferred<ZonaGps>? = if (conf.usarGps) async { zonaGps(app) } else null
        val tAlertas = async { consulta { repo.alertas() } }
        val tCaudales = async { consulta { repo.caudales() } }
        val tVigilados = async { consulta { repo.riosVigilados() } }
        val tSenalesVig = async { consulta { repo.senalesRioVigilado() } }
        val tResumenes = async { consulta { repo.rioResumenes() } }
        val tSnapshot = async { consulta { repo.snapshot(conf.apiUrl) } }
        val tLluvia = async { consulta { repo.lluviaAhora() } }
        val tLatidos = async { consulta { repo.latidos() } }
        var tTitular = async { consulta { repo.titular(respaldo) } }
        // sin GPS el centro ya se sabe: el pronostico sale con el resto
        var tPronostico = if (tGps == null) centroDe(respaldo).let { c -> async { consulta { repo.pronostico(cajaPronostico(c)) } } } else null

        val gps = tGps?.await() ?: ZonaGps(EstadoGps.SIN_USAR)
        val departamento = gps.departamento ?: respaldo
        val porGps = gps.estado == EstadoGps.UBICADO
        val centro = gps.posicion?.let { Coord(it.lat, it.lon) } ?: centroDe(departamento)
        if (gps.departamento != null) guardarDepartamentoGps(gps.departamento)
        if (departamento != respaldo) {
            // el GPS dio otro departamento: su resumen y su copia (la zona vieja no se queda en pantalla bajo un "cargando")
            tTitular.cancel()
            tTitular = async { consulta { repo.titular(departamento) } }
            pintarMientras(departamento, centro, conf, porGps)
        }
        if (tPronostico == null) tPronostico = async { consulta { repo.pronostico(cajaPronostico(centro)) } }

        val resumenes = tResumenes.await().let { c ->
            if (c is Consulta.Bien) Consulta.Bien(c.resultado.copy(dato = Rios.delDepartamento(c.resultado.dato, departamento))) else c
        }
        val tSenalesRios = async { senalesDe(resumenes) }
        val vigilados = tVigilados.await()
        val conVigilado = vigilados.dato?.let { Rios.vigiladosDe(it, departamento).isNotEmpty() } == true
        val tZonas = if (conVigilado) async { consulta { repo.zonasRioVigilado() } } else null

        DatosInicio(
            departamento = departamento,
            centro = centro,
            porGps = porGps,
            gps = gps.estado,
            gpsDeUltimaVez = !porGps && conf.zonaPorGps,
            titular = tTitular.await(),
            alertas = tAlertas.await(),
            caudales = tCaudales.await(),
            vigilados = vigilados,
            senalesVigilados = tSenalesVig.await(),
            rios = resumenes,
            senalesRios = tSenalesRios.await(),
            zonasVigilado = tZonas?.await() ?: Consulta.NoPedida,
            pronostico = tPronostico.await(),
            snapshot = tSnapshot.await(),
            lluvia = tLluvia.await(),
            latidos = tLatidos.await(),
        )
    }

    /** Las senales de hoy (rio_cauce_senal) de los rios con trazo del departamento; sin la lista de rios, no se piden. */
    private suspend fun senalesDe(resumenes: Consulta<List<RioCauceResumen>>) = when (resumenes) {
        is Consulta.Bien -> consulta { repo.senalesRios(resumenes.resultado.dato.map { it.rio_ana }) }
        else -> Consulta.NoPedida
    }

    /**
     * La posicion y su departamento, o por que no hay: sin permiso (se quito en los ajustes o era "solo esta vez"),
     * ubicacion del telefono apagada, sin senal a tiempo o fuera del Peru.
     */
    private suspend fun zonaGps(app: Application): ZonaGps {
        if (!Ubicacion.tienePermiso(app)) return ZonaGps(EstadoGps.SIN_PERMISO)
        if (!Ubicacion.ubicacionActiva(app)) return ZonaGps(EstadoGps.UBICACION_APAGADA)
        // paraZona: si la primera posicion es peor que 2 km (solo red celular) espera unos segundos por una mejor
        val p = try {
            Ubicacion.paraZona(app)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null   // el permiso se quito mientras leia, o el proveedor fallo
        } ?: return ZonaGps(EstadoGps.SIN_SENAL)
        if (!Ubicacion.enPeru(p)) return ZonaGps(EstadoGps.FUERA_DEL_PERU)
        val departamento = repo.departamentoDe(p.lat, p.lon)
        return ZonaGps(EstadoGps.UBICADO, p, Departamentos.canonico(departamento) ?: departamento)
    }

    /** Recuerda el departamento del GPS (no la posicion): lo usan las notificaciones y el proximo arranque. */
    private suspend fun guardarDepartamentoGps(departamento: String) {
        try {
            ajustes.guardarDepartamentoGps(departamento)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // sin espacio o DataStore roto: la pantalla sigue con la zona de esta carga
        }
    }

    private fun centroDe(departamento: String): Coord {
        val d = Departamentos.porNombre(departamento) ?: Departamentos.POR_DEFECTO
        return Coord(d.lat, d.lon)
    }

    private fun cajaPronostico(c: Coord) = Geo.cajaAlrededor(c.lat, c.lon, CopiaInicio.RADIO_PRONOSTICO_KM)

    companion object {
        /** Una consulta como dato: el resultado (de la red o de la copia en disco) o su error. La cancelacion sigue. */
        internal suspend fun <T> consulta(pedir: suspend () -> Resultado<T>): Consulta<T> = try {
            Consulta.Bien(pedir())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Consulta.Fallo(e)
        }

        /**
         * Lo que queda en pantalla al terminar una carga. Si la recarga de la misma zona no pudo leer ni el resumen ni las
         * alertas y ya habia datos, se conservan y el error va aparte (la pantalla lo avisa abajo con "Reintentar"); si lo
         * que habia era la copia del arranque, se queda con el aviso de copia en vez de "Actualizando…".
         */
        internal fun publicar(actual: EstadoInicio, nuevo: EstadoInicio, hayInternet: Boolean?, ahoraMs: Long = System.currentTimeMillis()): EstadoInicio {
            if (nuevo.error == null || !actual.tieneDatos || actual.departamento != nuevo.departamento) return nuevo
            if (!actual.copiaGuardada) return actual.copy(cargando = false, error = nuevo.error)
            val guardado = actual.obtenidoEn?.let { ArmadoInicio.cuandoGuardado(it, ahoraMs) }
            // solo un 5xx culpa a SIFEC: con la red del telefono validada, un tiempo agotado no es "SIFEC no responde"
            val quien = ArmadoInicio.quienFallo(nuevo.servidorCaido, hayInternet, nuevo.conexionLenta)
            return actual.copy(
                cargando = false,
                error = nuevo.error,
                copiaGuardada = false,
                servidorCaido = nuevo.servidorCaido,
                conexionLenta = nuevo.conexionLenta,
                banner = guardado?.let { "$quien: datos guardados $it." } ?: "$quien: se muestran datos guardados.",
                gps = nuevo.gps,
                avisoGps = nuevo.avisoGps,
                ubicacionApagada = nuevo.ubicacionApagada,
            )
        }
    }
}
