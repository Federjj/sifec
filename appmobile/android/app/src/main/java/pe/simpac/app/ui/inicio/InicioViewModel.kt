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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import pe.simpac.app.ubicacion.Posicion
import pe.simpac.app.ubicacion.Ubicacion
import pe.simpac.app.ui.CargaUnica
import pe.simpac.app.ui.mapa.Sondeo
import java.io.File
import kotlin.coroutines.CoroutineContext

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
 *
 * Con Inicio a la vista se vuelve a cargar cada 5 min, en silencio (sin esqueleto ni la rueda de "tirar para actualizar":
 * la pantalla cambia solo al publicar, sin perder el scroll ni la zona), como la web (useZonaAhora.js CADA_MS); al volver
 * a Inicio, enseguida si la ultima carga empezo hace 5 min o mas. Sin red esa recarga no trae nada nuevo: lo publicado se
 * vuelve a armar con la hora de ahora cuando vence la lectura que lo sostiene (ArmadoInicio.proximoVencimiento), para que
 * un "Tranquilo" pase a sin datos a tiempo.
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

    /**
     * Lo que leerTodo deja corriendo en la carga sin esperarlo: el aviso de huaicos, los trazos de los rios, la tabla de
     * estaciones de SENAMHI, la lectura de ANA desde el telefono (null: no se pidio) y los avisos por lluvias de los
     * proximos dias. Inicio se publica sin ellos y los aplica cuando llegan.
     */
    private class EnCamino(
        val quebrada: Deferred<Consulta<FilaQuebrada?>>?,
        val trazos: Deferred<Consulta<Map<String, TrazoRio>>>,
        val estaciones: Deferred<Consulta<TablaEstaciones>>?,
        val ana: Deferred<CaudalesAna?>?,
        val proximas: Deferred<Consulta<List<AlertaActual>?>>,
    )

    /** Las zonas pedidas de un rio del pais (`id`, su rio_ana) y su consulta en camino (completarCon). */
    internal class ZonasEnCamino(val id: String, val consulta: Deferred<Consulta<List<RioCauceZonaMapa>>>)

    /**
     * La ultima lectura del historial pedida para el medidor (`clave`, la de su PedidoUltima) y su consulta en camino
     * (completarCon): una fila de su estacion o la ultima de cada estacion de su rio.
     */
    internal class UltimaEnCamino(val clave: String, val consulta: Deferred<Consulta<List<CaudalActual>>>)

    /** Lo que dio el GPS en esta carga: el estado, la posicion (solo en memoria) y su departamento. */
    private data class ZonaGps(val estado: EstadoGps, val posicion: Posicion? = null, val departamento: String? = null)

    // Inicio a la vista (ON_START a ON_STOP): solo entonces se recarga cada 5 min, se vuelve a pedir el aviso de huaicos y
    // se vuelve a armar al vencer una lectura
    private val aLaVista = MutableStateFlow(false)

    // la ultima carga publicada: cuando y si no pudo leer el resumen o las alertas de la red (recargaViva)
    @Volatile private var ultimaCargaMs = 0L
    @Volatile private var ultimaSinRed = false
    // cuando empezo la ultima carga: la recarga de 5 min cuenta desde ahi (Sondeo.repetir, ultimaFuera)
    @Volatile private var inicioUltimaCarga = 0L

    /**
     * Lo que esta en pantalla y con que se armo: sus datos, si habia internet, si es la copia del arranque, la hora con
     * que se armo por ultima vez (al volver a Inicio, lo que vencio mientras tanto se vuelve a armar enseguida) y cuando
     * vence lo que lo sostiene (`bordes`: ArmadoInicio.vencimientos, que recorre las lecturas del pais; se calcula con el
     * armado, fuera del hilo principal, una vez por cada cosa publicada).
     */
    private class Publicado(
        val datos: DatosInicio, val hayInternet: Boolean?, val copia: Boolean, @Volatile var armadoEn: Long, val bordes: LongArray,
    )

    // lo publicado, para volver a armarlo con la hora de ahora (sin red) cuando vence una lectura que lo sostiene; null
    // mientras no hay datos de la zona en pantalla (el esqueleto, la explicacion del GPS)
    private val publicado = MutableStateFlow<Publicado?>(null)
    // la ultima lectura de ANA del telefono que se publico, de cualquier zona (el reporte es del pais): al cambiar a una zona
    // sin copia, lo publicado queda en null y la recarga la toma de aqui mientras llega la nueva (conAnaPublicada)
    @Volatile private var ultimaAna: CaudalesAna? = null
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
        // con Inicio a la vista se vuelve a cargar todo cada 5 min, en silencio (la web: useZonaAhora.js CADA_MS); al volver
        // a Inicio, enseguida si la ultima carga empezo hace 5 min o mas. Oculto, no
        viewModelScope.launch {
            recargarMientrasSeVe(aLaVista, { inicioUltimaCarga }, System::currentTimeMillis) { recargaSilenciosa() }
        }
        // sin red la recarga no trae nada nuevo: lo publicado se vuelve a armar con la hora de ahora cuando vence la lectura
        // que lo sostiene (la de SENAMHI a las 3 h, la ventana de ANA), para que un "Tranquilo" pase a sin datos a tiempo
        viewModelScope.launch {
            rearmarMientrasSeVe(aLaVista, publicado, { it.bordes }, { it.armadoEn }, System::currentTimeMillis) { p, ahora -> rearmar(p, ahora) }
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

    fun cargar() = cargar(silenciosa = false)

    /**
     * Una carga (los pasos de arriba). `silenciosa`: la del sondeo de 5 min y la de la vuelta de la red; con datos de la
     * zona en pantalla no marca "cargando" (ni esqueleto ni la rueda de tirar para actualizar) y, sin datos, tampoco tapa
     * lo que se ve (el error con "Reintentar"): la pantalla cambia solo al publicar, sin parpadeo.
     */
    private fun cargar(silenciosa: Boolean) {
        inicioUltimaCarga = System.currentTimeMillis()
        carga.lanzar {
            val conf = ajustes.actual()
            if (!conf.gpsExplicado) {
                publicado.value = null
                _estado.value = EstadoInicio(cargando = false, explicarGps = true, departamento = conf.departamento)
                return@lanzar
            }
            val app = getApplication<Application>()
            val respaldo = Departamentos.canonico(conf.zonaEfectiva) ?: conf.zonaEfectiva
            if (!silenciosa) pintarMientras(respaldo, centroDe(respaldo), conf, porGps = conf.zonaPorGps)
            val (leidos, enCamino) = leerTodo(app, conf, respaldo, this, silenciosa)
            val tQuebrada = enCamino.quebrada
            // el aviso de huaicos no frena lo demas: si ya llego, va con todo; si no, Inicio se publica con su esqueleto
            // (o con la fila que se veia del mismo origen) y se aplica cuando llegue. Lo mismo los trazos y la tabla de
            // estaciones: mientras faltan, la zona dice que los consulta (sin afirmar calma) y se vuelve a armar al llegar
            val yaLlego = tQuebrada?.takeIf { it.isCompleted }?.await()
            val conQuebrada = if (yaLlego != null) leidos.copy(quebrada = yaLlego) else leidos.copy(quebradaPendiente = tQuebrada != null)
            // con la lectura de ANA aun en camino, la que ya estaba en pantalla (la de la carga anterior o la de la copia; en
            // una zona sin copia, la ultima que se publico) unida a lo nuevo del servidor: la union no desaparece unos
            // segundos en cada recarga (conAnaPublicada). Las zonas del rio cercano que ya se veian siguen mientras se
            // vuelven a pedir (conZonasPublicadas), y la ultima lectura del historial del medidor (conUltimaPublicada) y los
            // avisos de los proximos dias (conProximasPublicadas)
            val enPantalla = publicado.value?.datos
            val datos = conUltimaPublicada(
                conZonasPublicadas(
                    conProximasPublicadas(conAnaPublicada(conLlegados(conQuebrada, enCamino), enPantalla, ultimaAna), enPantalla), enPantalla,
                ),
                enPantalla,
            )
            // solo hace falta saberlo si el resumen o las alertas no llegaron de la red (copia en disco o error)
            val sinRed = listOf(datos.titular, datos.alertas).any { it.deCache || it is Consulta.Fallo }
            val hayInternet = if (sinRed) RedTelefono.hayInternet(app) else null
            // armar y sus vencimientos recorren los rios y las estaciones del pais: fuera del hilo principal
            val armadoEn = System.currentTimeMillis()
            val (nuevo, bordes) = withContext(Dispatchers.Default) { ArmadoInicio.armar(datos, armadoEn, hayInternet) to ArmadoInicio.vencimientos(datos) }
            // Reemplazada por otra carga mientras esperaba el GPS o la red: no escribe (antes una recarga por GPS terminaba
            // despues del departamento elegido a mano y volvia a pintar la zona del GPS).
            currentCoroutineContext().ensureActive()
            val antes = _estado.value
            _estado.value = publicar(antes, nuevo, hayInternet)
            // si quedo lo de antes (la recarga no pudo leer nada), lo publicado sigue siendo lo de antes
            val p = if (publicaNuevo(antes, nuevo)) Publicado(datos, hayInternet, copia = false, armadoEn = armadoEn, bordes = bordes) else null
            if (p != null) {
                publicado.value = p
                datos.anaDirecta?.let { ultimaAna = it }
            }
            ultimaCargaMs = System.currentTimeMillis()
            ultimaSinRed = sinRed
            coroutineScope {
                if (tQuebrada != null && yaLlego == null) launch { aplicarQuebrada(datos, tQuebrada.await()) }
                // lo que sigue en camino y, en un segundo paso, las zonas del rio del pais mas cercano y la ultima lectura del
                // historial del medidor (sin frenar lo de arriba)
                if (p != null && (quedaPendiente(datos) || ArmadoInicio.zonasPorPedir(datos, nuevo, armadoEn) != null ||
                        ArmadoInicio.ultimaPorPedir(datos, nuevo, armadoEn) != null)
                ) {
                    launch { completar(p, enCamino, nuevo) }
                }
            }
        }
    }

    /**
     * `d` con los trazos, la tabla de estaciones, la lectura de ANA y los avisos de los proximos dias que ya llegaron
     * (conLlegados, conAnaLlegada y conProximasLlegadas).
     */
    private suspend fun conLlegados(d: DatosInicio, e: EnCamino): DatosInicio =
        conProximasLlegadas(conAnaLlegada(conLlegados(d, e.trazos, e.estaciones), e.ana), e.proximas)

    /**
     * Los trazos, la tabla de estaciones, la lectura de ANA y los avisos de los proximos dias de una carga ya publicada, a
     * medida que llegan (completarCon: cada uno apenas llega, sin esperar a los otros): cada uno vuelve a armar lo
     * publicado (fuera del hilo principal) si
     * sigue siendo lo que esta en pantalla; si otra carga lo reemplazo, nada. Cuando lo armado ya sabe cual es el rio del
     * pais mas cercano (`armado0` o un armado de aqui, con los trazos), se piden sus zonas (ArmadoInicio.zonasPorPedir) y
     * se aplican igual al llegar; si otra carga u otra zona reemplazo la pantalla, la respuesta se descarta. Lo mismo la
     * ultima lectura del historial del rio del medidor sin lectura (ArmadoInicio.ultimaPorPedir).
     */
    private suspend fun completar(p0: Publicado, e: EnCamino, armado0: EstadoInicio): Unit = coroutineScope {
        var p = p0
        var armado = armado0
        var pedidas: Deferred<Consulta<List<RioCauceZonaMapa>>>? = null
        val yaPedidas = mutableSetOf<String>()
        var ultimaPedida: Deferred<Consulta<List<CaudalActual>>>? = null
        val yaPedidasUltima = mutableSetOf<String>()
        // las zonas del rio del pais mas cercano de lo armado, si hacen falta: una vez por rio en esta carga (si fallan, se
        // vuelven a pedir en la siguiente, no aqui en vuelta); las de otro rio que siguen en camino se cancelan
        fun pedir(d: DatosInicio): ZonasEnCamino? {
            val id = ArmadoInicio.zonasPorPedir(d, armado, System.currentTimeMillis()) ?: return null
            if (!yaPedidas.add(id)) return null
            pedidas?.cancel()
            val c = async(Dispatchers.Default) { consulta { repo.zonasCauces(listOf(id)) } }
            pedidas = c
            return ZonasEnCamino(id, c)
        }
        // la ultima lectura del historial del rio del medidor, si hace falta: una vez por pedido en esta carga (si falla, se
        // vuelve a pedir en la siguiente); la de otro rio que sigue en camino se cancela
        fun pedirUltima(d: DatosInicio): UltimaEnCamino? {
            val pedido = ArmadoInicio.ultimaPorPedir(d, armado, System.currentTimeMillis()) ?: return null
            if (!yaPedidasUltima.add(pedido.clave)) return null
            ultimaPedida?.cancel()
            val c = async(Dispatchers.Default) { consulta { ultimaDelHistorial(pedido) } }
            ultimaPedida = c
            return UltimaEnCamino(pedido.clave, c)
        }
        completarCon(
            p0.datos, e.trazos, e.estaciones, e.ana, e.proximas, pedir(p0.datos), { d -> pedir(d) }, pedirUltima(p0.datos), { d -> pedirUltima(d) },
        ) { datos ->
            val armadoEn = System.currentTimeMillis()
            var siguio = false
            aplicarSiSigue(p, publicado, Dispatchers.Default, { ArmadoInicio.armar(datos, armadoEn, p.hayInternet) to ArmadoInicio.vencimientos(datos) }) { (nuevo, bordes) ->
                _estado.update { actual -> aplicarRearmado(actual, nuevo, comoCopia = false) }
                val siguiente = Publicado(datos, p.hayInternet, copia = false, armadoEn = armadoEn, bordes = bordes)
                publicado.value = siguiente
                datos.anaDirecta?.let { ultimaAna = it }
                p = siguiente
                armado = nuevo
                siguio = true
            }
            siguio
        }
        // la pantalla ya es otra (o no quedo nada en camino): unas zonas o una ultima lectura que siguen en camino ya no se usan
        pedidas?.cancel()
        ultimaPedida?.cancel()
        Unit
    }

    /**
     * La ultima lectura del historial de `p` (solo lectura): de un rio con trazo, la ultima de cada una de sus estaciones
     * (Repositorio.ultimasLecturasRio); de una estacion, su fila (Repositorio.ultimaLecturaDeEstacion; ninguna si nunca midio).
     */
    private suspend fun ultimaDelHistorial(p: PedidoUltima): Resultado<List<CaudalActual>> {
        val rio = p.rio
        if (p.estacion == null && rio != null) return repo.ultimasLecturasRio(rio, p.estaciones)
        val r = repo.ultimaLecturaDeEstacion(p.estacion.orEmpty(), rio)
        return Resultado(listOfNotNull(r.dato), r.obtenidoEn, r.deCache, r.motivoCopia)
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
     * (o la zona cargando, sin copia); si ya los tiene, solo marca que se esta actualizando ("tirar para actualizar"), y
     * una carga `silenciosa` no toca nada.
     */
    private suspend fun pintarMientras(departamento: String, centro: Coord, conf: AjustesApp, porGps: Boolean, silenciosa: Boolean = false) {
        val actual = _estado.value
        if (!actual.leyendoAjustes && !actual.explicarGps && actual.tieneDatos && actual.departamento == departamento) {
            if (!silenciosa) _estado.value = actual.copy(cargando = true, error = null)
            return
        }
        // decodificar la copia (cientos de KB de JSON), armarla y ver cuando vence, fuera del hilo principal
        val armadoEn = System.currentTimeMillis()
        val leida = withContext(Dispatchers.Default) {
            copia.leer(departamento, centro, conf.apiUrl, porGps)?.let { d ->
                Triple(d, ArmadoInicio.armar(d, armadoEn, copia = true).copy(cargando = true), ArmadoInicio.vencimientos(d))
            }
        }
        currentCoroutineContext().ensureActive()
        publicado.value = leida?.let { Publicado(it.first, null, copia = true, armadoEn = armadoEn, bordes = it.third) }
        leida?.first?.anaDirecta?.let { ultimaAna = it }
        _estado.value = leida?.second
            ?: EstadoInicio(cargando = true, departamento = departamento, porGps = porGps, centroLat = centro.lat, centroLon = centro.lon)
    }

    /**
     * Vuelve a armar lo publicado con la hora `ahora` (fuera del hilo principal), si sigue siendo lo que esta en pantalla:
     * vencio una lectura que lo sostenia (rearmarAlVencer). La copia del arranque mientras se actualiza se arma como copia.
     */
    private suspend fun rearmar(p: Publicado, ahora: Long) {
        val comoCopia = p.copia && _estado.value.copiaGuardada
        aplicarSiSigue(p, publicado, Dispatchers.Default, { ArmadoInicio.armar(p.datos, ahora, p.hayInternet, copia = comoCopia) }) { nuevo ->
            _estado.update { e -> aplicarRearmado(e, nuevo, comoCopia) }
            p.armadoEn = ahora
        }
    }

    /**
     * Todas las consultas de Inicio, en paralelo con la posicion; el resumen se vuelve a pedir solo si el GPS cambia el
     * departamento. Las consultas convierten sus respuestas fuera del hilo principal (Dispatchers.Default). El aviso de
     * huaicos, los trazos de los rios, la tabla de estaciones de SENAMHI y los avisos por lluvias de los proximos dias salen
     * en `externo` (la carga) y se devuelven aparte, sin esperarlos: Inicio no se frena por ellos.
     */
    private suspend fun leerTodo(
        app: Application, conf: AjustesApp, respaldo: String, externo: CoroutineScope, silenciosa: Boolean,
    ): Pair<DatosInicio, EnCamino> = coroutineScope {
        val fuera = Dispatchers.Default
        val tGps: Deferred<ZonaGps>? = if (conf.usarGps) async { zonaGps(app) } else null
        val tAlertas = async(fuera) { consulta { repo.alertas() } }
        val tCaudales = async(fuera) { consulta { repo.caudales() } }
        val tVigilados = async(fuera) { consulta { repo.riosVigilados() } }
        val tSenalesVig = async(fuera) { consulta { repo.senalesRioVigilado() } }
        // los rios con trazo del pais, sus senales y sus trazos (tu rio puede ser de otro departamento: Semaforo.zona elige
        // los del departamento para la lista y busca tu rio entre todos, como el mapa); no esperan a la posicion
        val tResumenes = async(fuera) { consulta { repo.rioResumenes() } }
        val tSenalesRios = async(fuera) { consulta { repo.senalesCauces() } }
        val tTrazos = externo.async(fuera) { consulta { repo.trazosPais() } }
        // los avisos por lluvias que empiezan en los proximos dias (del pais): la linea de lo que viene no frena a Inicio
        val tProximas = externo.async(fuera) { consulta { repo.alertasProximas() } }
        val tSnapshot = async(fuera) { consulta { repo.snapshot(conf.apiUrl) } }
        val tLluvia = async(fuera) { consulta { repo.lluviaAhora() } }
        // la consulta de todos los latidos (la misma de Alertas y el mapa: una sola clave de copia); la zona, solo los suyos
        val tLatidos = async(fuera) { consulta { Salud.latidosDe(repo.latidos(), Salud.SERVICIOS) } }
        val tHidro = async(fuera) { consulta { repo.hidroSenamhi() } }
        var tTitular = async(fuera) { consulta { repo.titular(respaldo) } }
        // sin GPS el centro ya se sabe: el pronostico sale con el resto
        var tPronostico = if (tGps == null) centroDe(respaldo).let { c -> async(fuera) { consulta { repo.pronostico(cajaPronostico(c)) } } } else null

        val gps = tGps?.await() ?: ZonaGps(EstadoGps.SIN_USAR)
        val departamento = gps.departamento ?: respaldo
        val porGps = gps.estado == EstadoGps.UBICADO
        val centro = gps.posicion?.let { Coord(it.lat, it.lon) } ?: centroDe(departamento)
        if (gps.departamento != null) guardarDepartamentoGps(gps.departamento)
        if (departamento != respaldo) {
            // el GPS dio otro departamento: su resumen y su copia (la zona vieja no se queda en pantalla bajo un "cargando")
            tTitular.cancel()
            tTitular = async(fuera) { consulta { repo.titular(departamento) } }
            pintarMientras(departamento, centro, conf, porGps, silenciosa)
        }
        if (tPronostico == null) tPronostico = async(fuera) { consulta { repo.pronostico(cajaPronostico(centro)) } }
        // el aviso de huaicos de SENAMHI en el mismo punto (la posicion va en el cuerpo de la consulta y no se guarda)
        val puntoQuebrada = Quebrada.punto(centro.lat, centro.lon)
        val tQuebrada = puntoQuebrada?.let { p -> externo.async { consulta { repo.quebradaEn(p.lat, p.lon) } } }

        val resumenes = tResumenes.await()
        // caudal_actual guarda solo ayer y hoy: sin ninguna lectura con nivel de alerta (del pais o del departamento), la
        // ultima del historial dice desde cuando no llegan los caudales de ANA y que el departamento tiene rios
        val caudales = tCaudales.await()
        val tUltimaPais = caudales.dato?.takeIf { Salud.sinLecturaConUmbral(it) }?.let { async(fuera) { consulta { repo.ultimaLecturaCaudal() } } }
        val tUltimaDepto = caudales.dato?.takeIf { Salud.sinLecturaConUmbral(it, departamento) }
            ?.let { async(fuera) { consulta { repo.ultimaLecturaCaudal(departamento) } } }
        val vigilados = tVigilados.await()
        val conVigilado = vigilados.dato?.let { Rios.vigiladosDe(it, departamento).isNotEmpty() } == true
        val tZonas = if (conVigilado) async(fuera) { consulta { repo.zonasRioVigilado() } } else null
        // la tabla de estaciones de SENAMHI, solo si algun rio que cuenta tiene avisos hidrologicos (hooks/useZonaAhora.js);
        // sin los trazos aun, basta que algun rio tenga
        val senalesRios = tSenalesRios.await()
        val trazosYa = tTrazos.takeIf { it.isCompleted }?.await()?.dato
        val tEstaciones = if (Semaforo.pideEstaciones(departamento, centro, resumenes.dato, senalesRios.dato, trazosYa, System.currentTimeMillis())) {
            externo.async(fuera) { consulta { repo.estacionesSenamhi() } }
        } else null
        // si el servidor no tiene ANA al dia (con los latidos ya leidos), el telefono la lee directo y la junta con
        // caudal_actual (Repositorio.caudalesConAna, la misma union que el mapa y Alertas): sale en `externo` y no frena a
        // Inicio, que se vuelve a armar cuando llega (conAnaLlegada). Con el servidor al dia no se pide nada. Los latidos se
        // esperan despues de lanzar las zonas del vigilado y la tabla: si van a la red, no las atrasan
        val latidos = tLatidos.await()
        val servidor = (caudales as? Consulta.Bien)?.resultado
        val conLatidos = (latidos as? Consulta.Bien)?.resultado
        val pideAna = servidor != null &&
            withContext(fuera) { AnaDirecta.necesita(servidor.dato, conLatidos?.dato, conLatidos?.obtenidoEn, System.currentTimeMillis()) }
        val tAna = if (pideAna) externo.async(fuera) { conAna(servidor, conLatidos) } else null

        DatosInicio(
            departamento = departamento,
            centro = centro,
            porGps = porGps,
            gps = gps.estado,
            gpsDeUltimaVez = !porGps && conf.zonaPorGps,
            titular = tTitular.await(),
            alertas = tAlertas.await(),
            // los del servidor; la union con lo que leyo el telefono, al llegar (conAnaLlegada)
            caudales = caudales,
            anaPendiente = tAna != null,
            vigilados = vigilados,
            senalesVigilados = tSenalesVig.await(),
            rios = resumenes,
            senalesRios = senalesRios,
            zonasVigilado = tZonas?.await() ?: Consulta.NoPedida,
            pronostico = tPronostico.await(),
            snapshot = tSnapshot.await(),
            lluvia = tLluvia.await(),
            latidos = latidos,
            hidroSenamhi = tHidro.await(),
            ultimaPais = tUltimaPais?.await() ?: Consulta.NoPedida,
            ultimaDepto = tUltimaDepto?.await() ?: Consulta.NoPedida,
            puntoQuebrada = puntoQuebrada,
            // el margen de la posicion: con mas de Quebrada.PRECISION_M el aviso habla de tu ubicacion aproximada
            margenQuebradaM = if (porGps) gps.posicion?.precisionM?.toDouble() else null,
            // los avisos de los proximos dias se aplican al llegar (conProximasLlegadas)
            proximasPendiente = true,
        ) to EnCamino(tQuebrada, tTrazos, tEstaciones, tAna, tProximas)
    }

    /**
     * InicioScreen avisa si Inicio se ve (ON_START) o no (ON_STOP): solo a la vista se recarga cada 5 min (y al volver,
     * enseguida si la ultima carga empezo hace 5 min o mas: el sondeo de init), se vuelve a pedir el aviso de huaicos y se
     * vuelve a armar lo publicado al vencer una lectura. A la vista, tambien se recarga cuando vuelve la red si la ultima
     * carga no pudo leer de la red o es de hace 5 min o mas (la web: hooks/useRecargaViva.js).
     */
    fun visible(si: Boolean) {
        aLaVista.value = si
        escucharRed(si)
    }

    /** La recarga del sondeo de 5 min: en silencio y sin cortar una carga que ya va (la de una zona elegida, tirar para actualizar). */
    private fun recargaSilenciosa() {
        if (!puedeRecargarEnSilencio(_estado.value, carga.activa)) return
        cargar(silenciosa = true)
    }

    /** Al volver la red: vuelve a cargar, en silencio, si la ultima carga es de hace RECARGA_VIVA_MS o mas o no pudo leer de la red. */
    private fun recargaViva(porRed: Boolean) {
        if (!puedeRecargarEnSilencio(_estado.value, carga.activa)) return
        if (debeRecargar(ultimaCargaMs, ultimaSinRed, porRed, System.currentTimeMillis())) cargar(silenciosa = true)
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

    companion object {
        /**
         * Cada cuanto se vuelve a cargar Inicio a la vista, y con la ultima carga de hace esto o mas, volver a Inicio (o a la
         * red) la vuelve a pedir (la web: useZonaAhora.js CADA_MS, 5 min).
         */
        const val RECARGA_VIVA_MS = 5 * 60_000L

        /** El aviso de la red que llega al registrarse (la que ya habia) no es una vuelta de la red. */
        private const val AVISO_INICIAL_MS = 1_500L

        /**
         * Si la vuelta de la red (`porRed` true) vuelve a cargar: la ultima carga es de hace RECARGA_VIVA_MS o mas o no pudo
         * leer el resumen o las alertas de la red (`ultimaSinRed`). Con `porRed` false, solo por el tiempo (volver a Inicio
         * lo decide el sondeo de init con la misma cuenta). Sin una carga terminada (0), no: la primera sigue en curso.
         */
        internal fun debeRecargar(ultimaCargaMs: Long, ultimaSinRed: Boolean, porRed: Boolean, ahoraMs: Long): Boolean {
            if (ultimaCargaMs == 0L) return false
            return ahoraMs - ultimaCargaMs >= RECARGA_VIVA_MS || (porRed && ultimaSinRed)
        }

        /**
         * La consulta de caudal_actual con la union de lo que leyo el telefono de ANA (AnaDirecta.unir), con su hora y su
         * origen (red o copia); sin lectura del telefono, tal cual.
         */
        internal fun conUnion(caudales: Consulta<List<CaudalActual>>, ana: CaudalesAna?): Consulta<List<CaudalActual>> =
            if (ana != null && caudales is Consulta.Bien) Consulta.Bien(caudales.resultado.copy(dato = ana.caudales)) else caudales

        /**
         * `d` con lo que el telefono leyo de ANA si ya llego (Repositorio.caudalesConAna), una sola vez: sus caudales pasan a
         * ser la union (conUnion) y queda anaDirecta; si la lectura fallo (null), los del servidor. Siempre desde los del
         * servidor (anaDirecta.servidor si `d` ya traia la lectura de la pantalla: conAnaPublicada), nunca sobre otra union.
         * Si sigue en camino, `d` tal cual (se vuelve a armar al llegar); si no se pidio, sin pendiente.
         */
        internal suspend fun conAnaLlegada(d: DatosInicio, ana: Deferred<CaudalesAna?>?): DatosInicio {
            if (!d.anaPendiente) return d
            if (ana == null) return d.copy(anaPendiente = false)
            if (!ana.isCompleted) return d
            val leida = ana.await()
            val servidor = d.anaDirecta?.servidor
            val base = if (servidor != null && d.caudales is Consulta.Bien) Consulta.Bien(d.caudales.resultado.copy(dato = servidor)) else d.caudales
            return d.copy(caudales = conUnion(base, leida), anaDirecta = leida, anaPendiente = false)
        }

        /**
         * `d` (una carga con la lectura de ANA aun en camino) con la lectura del telefono que esta en pantalla (`publicado`:
         * la de la carga anterior o la de la copia del arranque) o, si la pantalla no tiene ninguna (se eligio una zona sin
         * copia y lo publicado quedo en null), la ultima que se publico en cualquier zona (`ultima`: el reporte es del pais,
         * vale para todas), unida a los caudales nuevos del servidor (AnaDirecta.mientrasLlega): lo que se ve no pasa por
         * unos segundos a solo lo del servidor (los caudales que no llegan, su resumen, sin las alertas que ve el telefono)
         * antes de volver a la union. Sigue pendiente: al llegar la nueva, conAnaLlegada la reemplaza. Sin ANA en camino o
         * sin ninguna lectura anterior, `d`.
         */
        internal fun conAnaPublicada(d: DatosInicio, publicado: DatosInicio?, ultima: CaudalesAna? = null): DatosInicio {
            if (!d.anaPendiente || d.anaDirecta != null) return d
            val servidor = (d.caudales as? Consulta.Bien)?.resultado?.dato ?: return d
            val previa = AnaDirecta.mientrasLlega(servidor, publicado?.anaDirecta ?: ultima) ?: return d
            return d.copy(caudales = conUnion(d.caudales, previa), anaDirecta = previa)
        }

        /**
         * Lo que una carga publicada aun espera: los trazos, la tabla de estaciones, la lectura de ANA, las zonas del rio
         * del pais mas cercano, la ultima lectura del historial del medidor o los avisos de los proximos dias. Con algo de
         * eso, la carga sigue (completar) y vuelve a armar al llegar cada uno.
         */
        internal fun quedaPendiente(d: DatosInicio): Boolean =
            d.trazosPendientes || d.estacionesPendientes || d.anaPendiente || d.zonasCercanoPendiente || d.ultimaPendiente ||
                d.proximasPendiente

        /**
         * `d` con los avisos por lluvias de los proximos dias si ya llegaron (`proximas`: su consulta en camino). Si fallaron
         * y `d` ya traia los que se veian (conProximasPublicadas), se quedan esos (no se borra una linea que se ve por una
         * recarga que fallo); si no, el fallo (sin linea). Si siguen en camino, `d` tal cual (se vuelve a armar al llegar);
         * sin consulta, sin pendiente.
         */
        internal suspend fun conProximasLlegadas(d: DatosInicio, proximas: Deferred<Consulta<List<AlertaActual>?>>?): DatosInicio {
            if (!d.proximasPendiente) return d
            if (proximas == null) return d.copy(proximasPendiente = false)
            if (!proximas.isCompleted) return d
            val c = proximas.await()
            val llegadas = if (c is Consulta.Fallo && d.proximas is Consulta.Bien) d.proximas else c
            return d.copy(proximas = llegadas, proximasPendiente = false)
        }

        /**
         * `d` (una carga nueva con los avisos de los proximos dias aun en camino) con los que estan en pantalla (`publicado`),
         * si `d` no trae otros: la linea de lo que viene no desaparece por unos segundos en cada recarga. Son del pais: valen
         * para cualquier zona. Al llegar los nuevos, conProximasLlegadas los reemplaza.
         */
        internal fun conProximasPublicadas(d: DatosInicio, publicado: DatosInicio?): DatosInicio {
            if (!d.proximasPendiente || d.proximas !is Consulta.NoPedida) return d
            val previas = publicado?.proximas as? Consulta.Bien ?: return d
            return d.copy(proximas = previas)
        }

        /**
         * `d` esperando la ultima lectura del historial de `u`: la que ya traia de ese mismo pedido se sigue viendo mientras
         * tanto (la de otro pedido no se usa: ArmadoInicio.armar la compara con el suyo). Sin `u`, tal cual.
         */
        internal fun conUltimaPedida(d: DatosInicio, u: UltimaEnCamino?): DatosInicio {
            if (u == null) return d
            val misma = d.claveUltima == u.clave
            return d.copy(ultimaMedidor = if (misma) d.ultimaMedidor else Consulta.NoPedida, claveUltima = u.clave, ultimaPendiente = true)
        }

        /**
         * `d` con la ultima lectura de `u` si ya llego y es la que `d` espera (la respuesta de un pedido anterior, de otro
         * rio, no entra). Si fallo y `d` ya traia la de ese pedido, se queda esa; si no, el fallo: el medidor no dice una
         * ultima lectura que no se sabe.
         */
        internal suspend fun conUltimaLlegada(d: DatosInicio, u: UltimaEnCamino?): DatosInicio {
            if (!d.ultimaPendiente) return d
            if (u == null) return d.copy(ultimaPendiente = false)
            if (d.claveUltima != u.clave || !u.consulta.isCompleted) return d
            val c = u.consulta.await()
            val ultima = if (c is Consulta.Fallo && d.ultimaMedidor is Consulta.Bien) d.ultimaMedidor else c
            return d.copy(ultimaMedidor = ultima, ultimaPendiente = false)
        }

        /**
         * `d` (una carga nueva) con la ultima lectura del historial que esta en pantalla (`publicado`), si `d` no trae otra:
         * no desaparece por unos segundos en cada recarga (se vuelve a pedir solo si ya es vieja: ArmadoInicio.ultimaPorPedir).
         * Solo la que se leyo; la de otro pedido no se usa.
         */
        internal fun conUltimaPublicada(d: DatosInicio, publicado: DatosInicio?): DatosInicio {
            val clave = publicado?.claveUltima ?: return d
            if (d.claveUltima != null || publicado.ultimaMedidor !is Consulta.Bien) return d
            return d.copy(ultimaMedidor = publicado.ultimaMedidor, claveUltima = clave)
        }

        /**
         * `d` esperando las zonas de `z`: las que ya traia de ese mismo rio se siguen viendo mientras tanto (las de otro rio
         * no se usan: ArmadoInicio.zonasDe). Sin `z`, tal cual.
         */
        internal fun conZonasPedidas(d: DatosInicio, z: ZonasEnCamino?): DatosInicio {
            if (z == null) return d
            val mismas = d.idZonasCercano == z.id
            return d.copy(zonasCercano = if (mismas) d.zonasCercano else Consulta.NoPedida, idZonasCercano = z.id, zonasCercanoPendiente = true)
        }

        /**
         * `d` con las zonas de `z` si ya llegaron y son las que `d` espera (las de un pedido anterior, de otro rio, no
         * entran). Si fallaron y `d` ya traia las de ese rio, se quedan esas (no se dice que no se pudieron consultar algo
         * que se ve); si no, el fallo (la nota de la web).
         */
        internal suspend fun conZonasLlegadas(d: DatosInicio, z: ZonasEnCamino?): DatosInicio {
            if (!d.zonasCercanoPendiente) return d
            // sin pedido no hay nada que esperar
            if (z == null) return d.copy(zonasCercanoPendiente = false)
            if (d.idZonasCercano != z.id || !z.consulta.isCompleted) return d
            val c = z.consulta.await()
            val zonas = if (c is Consulta.Fallo && d.zonasCercano is Consulta.Bien) d.zonasCercano else c
            return d.copy(zonasCercano = zonas, zonasCercanoPendiente = false)
        }

        /**
         * `d` (una carga nueva) con las zonas del rio del pais mas cercano que estan en pantalla (`publicado`), si `d` no
         * trae otras: no desaparecen por unos segundos en cada recarga (se vuelven a pedir solo si ya son viejas:
         * ArmadoInicio.zonasPorPedir). Solo las que se leyeron; las de otro rio no se usan.
         */
        internal fun conZonasPublicadas(d: DatosInicio, publicado: DatosInicio?): DatosInicio {
            val id = publicado?.idZonasCercano ?: return d
            if (d.idZonasCercano != null || publicado.zonasCercano !is Consulta.Bien) return d
            return d.copy(zonasCercano = publicado.zonasCercano, idZonasCercano = id)
        }

        /**
         * Espera lo primero que llegue de lo que `d` aun espera (los trazos, la tabla de estaciones, la lectura de ANA, las
         * zonas del rio cercano, la ultima lectura del historial, los avisos de los proximos dias); si algo ya llego, o lo
         * pendiente no se pidio, vuelve enseguida.
         */
        internal suspend fun esperarLoPrimero(
            d: DatosInicio, trazos: Deferred<Any?>, estaciones: Deferred<Any?>?, ana: Deferred<Any?>?, proximas: Deferred<Any?>?,
            zonas: Deferred<Any?>? = null, ultima: Deferred<Any?>? = null,
        ) {
            val pendientes = listOfNotNull(
                trazos.takeIf { d.trazosPendientes }, estaciones?.takeIf { d.estacionesPendientes }, ana?.takeIf { d.anaPendiente },
                proximas?.takeIf { d.proximasPendiente }, zonas?.takeIf { d.zonasCercanoPendiente }, ultima?.takeIf { d.ultimaPendiente },
            )
            if (pendientes.isEmpty() || pendientes.any { it.isCompleted }) return
            select<Unit> { for (t in pendientes) t.onAwait { } }
        }

        /**
         * Lo que completar hace con lo que sigue en camino de una carga publicada (`d0`): cada vez que llega algo (lo primero
         * que llegue: esperarLoPrimero), arma `d` con todo lo llegado (conLlegados, conAnaLlegada, conProximasLlegadas y
         * conZonasLlegadas) y lo aplica (`aplicar`; false: la pantalla ya es otra y termina, y lo que siga en camino se
         * descarta). Asi ANA se aplica apenas llega, sin esperar los trazos. `proximas`: la consulta de los avisos de los
         * proximos dias (sin valor por defecto: quien completa una carga la tiene que pasar). `zonas`: las del rio cercano ya
         * pedidas; despues de cada vuelta, `pedirZonas` pide las del rio cercano si con lo aplicado hacen falta (los trazos
         * que llegaron dicen cual es). Lo mismo `ultima` y `pedirUltima` con la ultima lectura del historial del rio del
         * medidor (el rio puede cambiar con lo que llega: la respuesta del pedido anterior ya no entra). Cada vuelta aplica
         * al menos uno.
         */
        internal suspend fun completarCon(
            d0: DatosInicio,
            trazos: Deferred<Consulta<Map<String, TrazoRio>>>,
            estaciones: Deferred<Consulta<TablaEstaciones>>?,
            ana: Deferred<CaudalesAna?>?,
            proximas: Deferred<Consulta<List<AlertaActual>?>>?,
            zonas: ZonasEnCamino? = null,
            pedirZonas: (DatosInicio) -> ZonasEnCamino? = { null },
            ultima: UltimaEnCamino? = null,
            pedirUltima: (DatosInicio) -> UltimaEnCamino? = { null },
            aplicar: suspend (DatosInicio) -> Boolean,
        ) {
            var z = zonas
            var u = ultima
            var d = conUltimaPedida(conZonasPedidas(d0, z), u)
            while (quedaPendiente(d)) {
                esperarLoPrimero(d, trazos, estaciones, ana, proximas, z?.consulta, u?.consulta)
                val siguiente = conUltimaLlegada(
                    conZonasLlegadas(conProximasLlegadas(conAnaLlegada(conLlegados(d, trazos, estaciones), ana), proximas), z), u,
                )
                if (!aplicar(siguiente)) return
                d = siguiente
                pedirZonas(d)?.let { nuevas ->
                    z = nuevas
                    d = conZonasPedidas(d, nuevas)
                }
                pedirUltima(d)?.let { nueva ->
                    u = nueva
                    d = conUltimaPedida(d, nueva)
                }
            }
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
         * `d` con los trazos y la tabla de estaciones que ya llegaron, sin esperar los que siguen en camino: esos quedan
         * marcados pendientes (la zona dice que los consulta, sin afirmar calma) y la carga vuelve a armar cuando llegan.
         * `estaciones` null: la tabla no se pidio (ningun rio que cuenta tiene avisos).
         */
        internal suspend fun conLlegados(
            d: DatosInicio,
            trazos: Deferred<Consulta<Map<String, TrazoRio>>>,
            estaciones: Deferred<Consulta<TablaEstaciones>>?,
        ): DatosInicio {
            val llegaron = trazos.takeIf { it.isCompleted }?.await()
            val tabla = estaciones?.takeIf { it.isCompleted }?.await()
            return d.copy(
                trazos = llegaron ?: Consulta.NoPedida,
                trazosPendientes = llegaron == null,
                estaciones = tabla ?: Consulta.NoPedida,
                estacionesPendientes = estaciones != null && tabla == null,
            )
        }

        /** Al terminar una carga queda lo nuevo (publicar): salio bien, no habia datos o es otra zona. Si no, queda lo de antes. */
        internal fun publicaNuevo(actual: EstadoInicio, nuevo: EstadoInicio): Boolean =
            nuevo.error == null || !actual.tieneDatos || actual.departamento != nuevo.departamento

        /**
         * Lo que queda en pantalla al terminar una carga. Si la recarga de la misma zona no pudo leer ni el resumen ni las
         * alertas y ya habia datos, se conservan y el error va aparte (la pantalla lo avisa abajo con "Reintentar"); si lo
         * que habia era la copia del arranque, se queda con el aviso de copia en vez de "Actualizando…".
         */
        internal fun publicar(actual: EstadoInicio, nuevo: EstadoInicio, hayInternet: Boolean?, ahoraMs: Long = System.currentTimeMillis()): EstadoInicio {
            // el aviso de huaicos va aparte: una recarga del mismo punto que no pudo leerlo deja el que se veia
            val quebrada = QuebradaInicio.conservar(actual.quebrada, nuevo.quebrada)
            if (publicaNuevo(actual, nuevo)) {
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

        /**
         * La recarga en silencio (el sondeo de 5 min, la vuelta de la red) no corta una carga que ya va (`cargaActiva`: la
         * del arranque, una zona elegida, tirar para actualizar) ni recarga sin zona: los ajustes por leer o la
         * explicacion del GPS en pantalla.
         */
        internal fun puedeRecargarEnSilencio(e: EstadoInicio, cargaActiva: Boolean): Boolean =
            !e.leyendoAjustes && !e.explicarGps && !cargaActiva

        /**
         * El sondeo que init lanza: con Inicio a la vista recarga (`recargar`) cada RECARGA_VIVA_MS y, al volver, enseguida
         * si la ultima carga empezo hace eso o mas. `inicioUltimaCarga`: cuando empezo la ultima carga, la del sondeo o
         * una de fuera (cargar la anota al empezar; 0 si aun no hubo ninguna): desde ahi se cuenta.
         */
        internal suspend fun recargarMientrasSeVe(aLaVista: StateFlow<Boolean>, inicioUltimaCarga: () -> Long, ahora: () -> Long, recargar: () -> Unit): Nothing =
            Sondeo.repetir(aLaVista, RECARGA_VIVA_MS, ahora, ultimaFuera = { inicioUltimaCarga().takeIf { it > 0L } }) { recargar() }

        /**
         * Arma lo nuevo de `p` fuera del hilo que lo pide (`calculo`) y lo aplica solo si al terminar `p` sigue siendo lo
         * publicado: si una carga publico otra cosa mientras se armaba, lo armado con lo de antes no la pisa.
         */
        internal suspend fun <P : Any, R> aplicarSiSigue(p: P, publicado: StateFlow<P?>, calculo: CoroutineContext, armar: () -> R, aplicar: (R) -> Unit) {
            val nuevo = withContext(calculo) { armar() }
            currentCoroutineContext().ensureActive()
            if (publicado.value !== p) return
            aplicar(nuevo)
        }

        /**
         * Lo que queda en pantalla al aplicar lo rearmado (`nuevo`, armado como la copia del arranque si `comoCopia`): lo que
         * se ve si mientras se armaba se eligio otra zona, faltan los ajustes, se explica el GPS o la copia ya no es (o
         * volvio a ser) lo que esta en pantalla; si no, rearmado.
         */
        internal fun aplicarRearmado(actual: EstadoInicio, nuevo: EstadoInicio, comoCopia: Boolean): EstadoInicio =
            if (actual.leyendoAjustes || actual.explicarGps || actual.departamento != nuevo.departamento || actual.copiaGuardada != comoCopia) actual
            else rearmado(actual, nuevo)

        /**
         * Lo que queda en pantalla al volver a armar lo publicado con la hora de ahora (vencio una lectura que lo sostenia):
         * lo de la zona sale del armado nuevo; lo de la carga sigue como estaba: si se esta actualizando, el aviso de huaicos
         * (tiene su propio reloj) y, si la ultima recarga fallo y quedo lo de antes, su error, su aviso y lo del GPS.
         */
        internal fun rearmado(actual: EstadoInicio, nuevo: EstadoInicio): EstadoInicio {
            val base = nuevo.copy(cargando = actual.cargando, quebrada = actual.quebrada)
            if (actual.error == null) return base
            return base.copy(
                error = actual.error, copiaGuardada = actual.copiaGuardada, servidorCaido = actual.servidorCaido,
                conexionLenta = actual.conexionLenta, banner = actual.banner, gps = actual.gps, avisoGps = actual.avisoGps,
                ubicacionApagada = actual.ubicacionApagada,
            )
        }

        /**
         * Lo que hace el ViewModel con lo publicado: mientras Inicio se ve (`aLaVista`) y hay algo publicado, lo vuelve a
         * armar al vencer cada lectura que lo sostiene (rearmarAlVencer con sus `bordes` y la hora con que se armo por
         * ultima vez); al ocultarse Inicio o publicarse otra cosa, lo que esperaba se corta (collectLatest) y, al volver,
         * lo que vencio mientras tanto se arma enseguida.
         */
        internal suspend fun <P : Any> rearmarMientrasSeVe(
            aLaVista: Flow<Boolean>,
            publicado: Flow<P?>,
            bordes: (P) -> LongArray,
            armadoEn: (P) -> Long,
            ahora: () -> Long,
            rearmar: suspend (P, Long) -> Unit,
        ) {
            combine(aLaVista, publicado) { si, p -> if (si) p else null }
                .collectLatest { p -> if (p != null) rearmarAlVencer(bordes(p), armadoEn(p), ahora) { t -> rearmar(p, t) } }
        }

        /**
         * Vuelve a armar lo publicado (`rearmar`, con la hora de ese momento) cada vez que vence una lectura que lo sostiene
         * (`bordes`: ArmadoInicio.vencimientos, ya calculados fuera del hilo principal), sin red. `armadoEn`: la hora con que
         * se armo lo que se ve; si algo vencio desde entonces (Inicio estuvo oculto), enseguida. Lo que vence casi junto
         * (cientos de estaciones) se arma de una vez: a lo sumo una vez cada ESPACIO_REARMADO_MS. Termina si ya no vence
         * nada; si no, lo corta collectLatest al publicarse otra carga o al ocultarse Inicio.
         */
        internal suspend fun rearmarAlVencer(bordes: LongArray, armadoEn: Long, ahora: () -> Long, rearmar: suspend (Long) -> Unit) {
            var i = 0
            var desde = armadoEn
            var ultimo: Long? = null
            while (true) {
                while (i < bordes.size && bordes[i] <= desde) i++
                if (i == bordes.size) return
                val vence = ultimo?.let { maxOf(bordes[i], it + ESPACIO_REARMADO_MS) } ?: bordes[i]
                val falta = vence - ahora()
                if (falta > 0) delay(falta)
                val t = ahora()
                rearmar(t)
                ultimo = t
                desde = maxOf(t, vence)
            }
        }

        /** Entre dos rearmados seguidos por vencimientos, al menos esto (lo que vence en medio entra en el segundo). */
        private const val ESPACIO_REARMADO_MS = 30_000L
    }
}
