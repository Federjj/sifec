package pe.simpac.app.ui.inicio

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo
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

    // Inicio a la vista (ON_START a ON_STOP): solo entonces se vuelve a pedir el aviso de huaicos
    private val aLaVista = MutableStateFlow(false)

    // la ultima carga publicada: cuando y si no pudo leer el resumen o las alertas de la red (recargaViva)
    @Volatile private var ultimaCargaMs = 0L
    @Volatile private var ultimaSinRed = false
    // con Inicio a la vista, la vuelta de la red (registerDefaultNetworkCallback) y cuando se registro
    private var escuchaRed: ConnectivityManager.NetworkCallback? = null
    @Volatile private var escuchaDesdeMs = 0L

    init {
        cargar()
        // La zona elegida vive en Ajustes: cada cambio recarga Inicio, venga de aqui ("cambiar", la explicacion del GPS)
        // o de Cuenta > Ajustes. El departamento que guarda el GPS no esta en zonaYDecision: guardarlo no recarga.
        viewModelScope.launch {
            ajustes.flujo.map { it.zonaYDecision }.distinctUntilChanged().drop(1).collect { cargar() }
        }
        // El aviso de huaicos cambia aparte del resto (SENAMHI lo publica a las 13:00 y el servidor lo revisa cada 30
        // min): con Inicio a la vista se vuelve a pedir solo esa consulta. Oculto, no se pide.
        viewModelScope.launch {
            combine(aLaVista, _estado.map { it.quebrada }.distinctUntilChanged()) { si, q -> if (si) q else null }
                .collectLatest { q -> if (q != null) esperarYRecargar(q) }
        }
    }

    override fun onCleared() {
        escucharRed(false)
        super.onCleared()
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
            val (leidos, tQuebrada) = leerTodo(app, conf, respaldo, this)
            // el aviso de huaicos no frena lo demas: si ya llego, va con todo; si no, Inicio se publica con su esqueleto
            // (o con la fila que se veia del mismo origen) y se aplica cuando llegue
            val yaLlego = tQuebrada?.takeIf { it.isCompleted }?.await()
            val datos = if (yaLlego != null) leidos.copy(quebrada = yaLlego) else leidos.copy(quebradaPendiente = tQuebrada != null)
            // solo hace falta saberlo si el resumen o las alertas no llegaron de la red (copia en disco o error)
            val sinRed = listOf(datos.titular, datos.alertas).any { it.deCache || it is Consulta.Fallo }
            val hayInternet = if (sinRed) RedTelefono.hayInternet(app) else null
            // armar recorre los rios y las estaciones del pais: fuera del hilo principal
            val nuevo = withContext(Dispatchers.Default) { ArmadoInicio.armar(datos, System.currentTimeMillis(), hayInternet) }
            // Reemplazada por otra carga mientras esperaba el GPS o la red: no escribe (antes una recarga por GPS terminaba
            // despues del departamento elegido a mano y volvia a pintar la zona del GPS).
            currentCoroutineContext().ensureActive()
            _estado.value = publicar(_estado.value, nuevo, hayInternet)
            ultimaCargaMs = System.currentTimeMillis()
            ultimaSinRed = sinRed
            if (tQuebrada != null && yaLlego == null) aplicarQuebrada(datos, tQuebrada.await())
        }
    }

    /**
     * El aviso de huaicos de una carga ya publicada, cuando llega: solo si la pantalla sigue esperando el de ese punto y
     * origen (otra carga, otro punto o un "Reintentar" ya lo reemplazaron).
     */
    private fun aplicarQuebrada(d: DatosInicio, c: Consulta<FilaQuebrada?>) {
        val ahora = System.currentTimeMillis()
        _estado.update { e ->
            val q = e.quebrada
            if (q == null || !q.esperando || q.punto != d.puntoQuebrada || q.porGps != d.porGps) e
            else e.copy(quebrada = q.trasConsulta(c, ahora))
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

    /**
     * Todas las consultas de Inicio, en paralelo con la posicion; el resumen se vuelve a pedir solo si el GPS cambia el
     * departamento. El aviso de huaicos sale en `externo` (la carga) y se devuelve aparte, sin esperarlo: Inicio no se
     * frena por el.
     */
    private suspend fun leerTodo(
        app: Application, conf: AjustesApp, respaldo: String, externo: CoroutineScope,
    ): Pair<DatosInicio, Deferred<Consulta<FilaQuebrada?>>?> = coroutineScope {
        val tGps: Deferred<ZonaGps>? = if (conf.usarGps) async { zonaGps(app) } else null
        val tAlertas = async { consulta { repo.alertas() } }
        val tCaudales = async { consulta { repo.caudales() } }
        val tVigilados = async { consulta { repo.riosVigilados() } }
        val tSenalesVig = async { consulta { repo.senalesRioVigilado() } }
        val tResumenes = async { consulta { repo.rioResumenes() } }
        val tSnapshot = async { consulta { repo.snapshot(conf.apiUrl) } }
        val tLluvia = async { consulta { repo.lluviaAhora() } }
        val tLatidos = async { consulta { repo.latidos() } }
        val tHidro = async { consulta { repo.hidroSenamhi() } }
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
        // el aviso de huaicos de SENAMHI en el mismo punto (la posicion va en el cuerpo de la consulta y no se guarda)
        val puntoQuebrada = Quebrada.punto(centro.lat, centro.lon)
        val tQuebrada = puntoQuebrada?.let { p -> externo.async { consulta { repo.quebradaEn(p.lat, p.lon) } } }

        val resumenes = tResumenes.await().let { c ->
            if (c is Consulta.Bien) Consulta.Bien(c.resultado.copy(dato = Rios.delDepartamento(c.resultado.dato, departamento))) else c
        }
        val tSenalesRios = async { senalesDe(resumenes) }
        // caudal_actual guarda solo ayer y hoy: sin ninguna lectura con nivel de alerta (del pais o del departamento), la
        // ultima del historial dice desde cuando no llegan los caudales de ANA y que el departamento tiene rios
        val caudales = tCaudales.await()
        val tUltimaPais = caudales.dato?.takeIf { Salud.sinLecturaConUmbral(it) }?.let { async { consulta { repo.ultimaLecturaCaudal() } } }
        val tUltimaDepto = caudales.dato?.takeIf { Salud.sinLecturaConUmbral(it, departamento) }
            ?.let { async { consulta { repo.ultimaLecturaCaudal(departamento) } } }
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
            caudales = caudales,
            vigilados = vigilados,
            senalesVigilados = tSenalesVig.await(),
            rios = resumenes,
            senalesRios = tSenalesRios.await(),
            zonasVigilado = tZonas?.await() ?: Consulta.NoPedida,
            pronostico = tPronostico.await(),
            snapshot = tSnapshot.await(),
            lluvia = tLluvia.await(),
            latidos = tLatidos.await(),
            hidroSenamhi = tHidro.await(),
            ultimaPais = tUltimaPais?.await() ?: Consulta.NoPedida,
            ultimaDepto = tUltimaDepto?.await() ?: Consulta.NoPedida,
            puntoQuebrada = puntoQuebrada,
            // el margen de la posicion: con mas de Quebrada.PRECISION_M el aviso habla de tu ubicacion aproximada
            margenQuebradaM = if (porGps) gps.posicion?.precisionM?.toDouble() else null,
        ) to tQuebrada
    }

    /**
     * InicioScreen avisa si Inicio se ve (ON_START) o no (ON_STOP): el aviso de huaicos se vuelve a pedir solo a la vista.
     * Al volver a Inicio con la ultima carga de hace 15 min o mas, todo se vuelve a pedir; a la vista, tambien cuando
     * vuelve la red si la ultima carga no pudo leer de la red o es de hace 15 min o mas (la web: hooks/useRecargaViva.js).
     */
    fun visible(si: Boolean) {
        aLaVista.value = si
        if (si) recargaViva(porRed = false)
        escucharRed(si)
    }

    /** Vuelve a cargar si la ultima carga es de hace RECARGA_VIVA_MS o mas o, al volver la red, si no pudo leer de la red. */
    private fun recargaViva(porRed: Boolean) {
        val e = _estado.value
        if (e.leyendoAjustes || e.explicarGps || e.cargando) return
        if (debeRecargar(ultimaCargaMs, ultimaSinRed, porRed, System.currentTimeMillis())) cargar()
    }

    /**
     * Con Inicio a la vista escucha la red por defecto: cuando vuelve (onAvailable), recargaViva. Al registrarse, Android
     * avisa enseguida la red que ya habia: ese primer aviso no es una vuelta de la red y no cuenta.
     */
    private fun escucharRed(si: Boolean) {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java) ?: return
        if (si && escuchaRed == null) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (System.currentTimeMillis() - escuchaDesdeMs < AVISO_INICIAL_MS) return
                    viewModelScope.launch { recargaViva(porRed = true) }
                }
            }
            escuchaDesdeMs = System.currentTimeMillis()
            try {
                cm.registerDefaultNetworkCallback(cb)
                escuchaRed = cb
            } catch (_: RuntimeException) {
                // demasiados callbacks o sin permiso: sin esto solo queda la recarga al volver a Inicio
            }
        } else if (!si) {
            escuchaRed?.let { cb ->
                try {
                    cm.unregisterNetworkCallback(cb)
                } catch (_: RuntimeException) {
                }
            }
            escuchaRed = null
        }
    }

    /** "Reintentar" en el bloque del aviso de huaicos: solo esa consulta, con su esqueleto mientras tanto. */
    fun reintentarQuebrada() {
        val q = _estado.value.quebrada ?: return
        if (q.punto == null || q.consultando) return
        _estado.update { e -> e.copy(quebrada = e.quebrada?.takeIf { it.mismoPunto(q) }?.copy(consultando = true) ?: e.quebrada) }
        viewModelScope.launch { recargarQuebrada(q) }
    }

    /**
     * Con Inicio a la vista: 30 min despues de la ultima consulta, o 5 s despues de que vence el aviso que rige, se
     * vuelve a pedir (Quebrada.esperaRecargaMs). Cada cambio del bloque (otra carga, otra respuesta) vuelve a planear.
     */
    private suspend fun esperarYRecargar(q: QuebradaInicio) {
        // mientras llega la consulta de la carga (esperando) no se planea otra: al llegar cambia el bloque y se replanea
        if (q.punto == null || q.oculto || q.consultando || q.esperando) return
        delay(Quebrada.esperaRecargaMs(Tiempo.parsearMs(q.fila?.fin), q.consultadaEn, System.currentTimeMillis()))
        recargarQuebrada(q)
    }

    /** Vuelve a pedir el aviso del punto de `q`; la respuesta se usa solo si la pantalla sigue en ese punto. */
    private suspend fun recargarQuebrada(q: QuebradaInicio) {
        val punto = q.punto ?: return
        val c = consulta { repo.quebradaEn(punto.lat, punto.lon) }
        val ahora = System.currentTimeMillis()
        _estado.update { e ->
            val actual = e.quebrada
            if (actual == null || !actual.mismoPunto(q)) e else e.copy(quebrada = actual.trasConsulta(c, ahora))
        }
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
        /** Con la ultima carga de hace esto o mas, volver a Inicio (o a la red) la vuelve a pedir (useRecargaViva minMs). */
        const val RECARGA_VIVA_MS = 15 * 60_000L

        /** El aviso de la red que llega al registrarse (la que ya habia) no es una vuelta de la red. */
        private const val AVISO_INICIAL_MS = 1_500L

        /**
         * Si volver a Inicio (`porRed` false) o la vuelta de la red (`porRed` true) vuelve a cargar: la ultima carga es de
         * hace RECARGA_VIVA_MS o mas o, con la red de vuelta, no pudo leer el resumen o las alertas de la red
         * (`ultimaSinRed`). Sin una carga terminada (0), no: la primera sigue en curso.
         */
        internal fun debeRecargar(ultimaCargaMs: Long, ultimaSinRed: Boolean, porRed: Boolean, ahoraMs: Long): Boolean {
            if (ultimaCargaMs == 0L) return false
            return ahoraMs - ultimaCargaMs >= RECARGA_VIVA_MS || (porRed && ultimaSinRed)
        }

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
            // el aviso de huaicos va aparte: una recarga del mismo punto que no pudo leerlo deja el que se veia
            val quebrada = QuebradaInicio.conservar(actual.quebrada, nuevo.quebrada)
            if (nuevo.error == null || !actual.tieneDatos || actual.departamento != nuevo.departamento) {
                return if (quebrada === nuevo.quebrada) nuevo else nuevo.copy(quebrada = quebrada)
            }
            if (!actual.copiaGuardada) return actual.copy(cargando = false, error = nuevo.error, quebrada = quebrada ?: actual.quebrada)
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
                quebrada = quebrada ?: actual.quebrada,
            )
        }
    }
}
