package pe.simpac.app.ui.alertas

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Proximas
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.CargaUnica
import pe.simpac.app.ui.inicio.InicioViewModel

data class EstadoAlertas(
    val cargando: Boolean = true,
    val error: String? = null,                  // frase para la persona (ErrorConsulta.paraPersona), nunca el detalle tecnico
    val departamento: String = "",              // "Mi zona": la zona efectiva (el departamento del GPS o el elegido)
    val zonaPorGps: Boolean = false,            // la zona sale de tu ubicacion ("Usar mi ubicacion" y el GPS ya la ubico)
    val zonaLeida: Boolean = false,             // Ajustes ya dijo la zona: antes, "Mi zona" no sabria que filtrar (sigue el esqueleto)
    val soloMiZona: Boolean = true,
    val todas: List<AlertaActual> = emptyList(),
    val obtenidoEn: Long? = null,
    val deCache: Boolean = false,
    val cargadas: Boolean = false,              // alerta_actual ya respondio alguna vez: recargar no vuelve al esqueleto
    /** Si SIFEC pudo revisar los rios de ANA del pais (null: aun no se sabe); sin eso no se dice "no hay alertas de ríos". */
    val rios: RevisionRios? = null,
    /**
     * Lo mismo para "Mi zona", con las estaciones del departamento (VacioAlertas.revisionRios con departamento), junto con
     * el departamento para el que se calculo: si la zona cambio y aun no se recalcula, no se usa.
     */
    val riosZona: Pair<String, RevisionRios>? = null,
    /** El lector de avisos de SENAMHI fallo (latido 'avisos'): no se dice "no hay avisos". */
    val fallaAvisos: String? = null,
    /** El lector de avisos de SENAMHI leyo todo en su ultima vuelta (sin latidos no se sabe): solo asi "no hay avisos". */
    val avisosConfirmados: Boolean = false,
    /**
     * Las alertas de rio de las estaciones que el telefono leyo de ANA cuando el servidor no la tenia al dia
     * (AnaDirecta.alertas): van en su propia seccion, "Según la medición de ANA que leyó tu teléfono", y no llegan como
     * notificacion. Vacia si no se leyo o ninguna pasa su umbral.
     */
    val anaTelefono: List<AlertaActual> = emptyList(),
    /** La linea de esa seccion (AnaDirecta.lineaFuente); null sin lectura del telefono en uso. */
    val lineaAnaTelefono: String? = null,
    /**
     * Los avisos de SENAMHI por lluvias que empiezan en los proximos dias, del pais (Repositorio.alertasProximas): van en su
     * bloque "Próximos días" (proximos) y nunca en la lista, su resumen ni sus cuentas: todavia no rigen. null: aun no se
     * leyeron, no se pudieron leer o la base no tiene esas columnas.
     */
    val proximas: List<AlertaActual>? = null,
    /** Esa consulta fallo sin filas que mostrar: el bloque lo dice, con su "Reintentar" (conProximas). */
    val falloProximas: Boolean = false,
) {
    /** Lo que se pudo revisar de los rios para un filtro: los del departamento en "Mi zona", los del pais si no. */
    fun revision(soloMiZona: Boolean): RevisionRios? =
        if (soloMiZona) riosZona?.takeIf { it.first == departamento }?.second else rios

    /** Las tarjetas de un filtro (el de la pantalla o el que se va durante el cruce), agrupadas y ordenadas. */
    fun tarjetasCon(soloMiZona: Boolean): List<TarjetaAlertaVista> =
        TarjetasAlertas.tarjetas(todas, if (soloMiZona) departamento else null)

    /** Las tarjetas del filtro de la pantalla. */
    val tarjetas: List<TarjetaAlertaVista> get() = tarjetasCon(soloMiZona)

    /** Las tarjetas de lo que leyo el telefono de ANA para un filtro (su seccion aparte), con las mismas reglas. */
    fun tarjetasTelefono(soloMiZona: Boolean): List<TarjetaAlertaVista> =
        TarjetasAlertas.tarjetas(anaTelefono, if (soloMiZona) departamento else null)

    /**
     * El bloque "Próximos días" de un filtro (ProximosDias.bloque), con la hora en que se leyo la lista (Proximas.corte): un
     * aviso que empezo despues todavia no esta en ella y sigue aqui hasta que una recarga lo pase. null si no hay nada que decir.
     */
    fun proximos(soloMiZona: Boolean, ahoraMs: Long): BloqueProximos? =
        ProximosDias.bloque(proximas, falloProximas, departamento, soloMiZona, Proximas.corte(obtenidoEn, ahoraMs))

    /** De donde habla la lista: "Piura (tu ubicación)", "Cajamarca" o "todo el país". */
    fun ambito(soloMiZona: Boolean): String = when {
        !soloMiZona -> "todo el país"
        zonaPorGps -> "$departamento (tu ubicación)"
        else -> departamento
    }
}

class AlertasViewModel(app: Application) : AndroidViewModel(app) {
    private val contenedor = (app as SifecApp).contenedor
    private val carga = CargaUnica(viewModelScope)
    private val _estado = MutableStateFlow(EstadoAlertas())
    val estado: StateFlow<EstadoAlertas> = _estado
    /** Lo que trajo la ultima carga para revisar los rios: con un cambio de zona se revisan los del nuevo departamento. */
    @Volatile private var fuentes: FuentesRios? = null
    /** La ultima lectura de ANA desde el telefono: mientras llega la de una carga nueva, se publica con esta (mientrasLlega). */
    @Volatile private var ultimaAna: CaudalesAna? = null
    /** Alertas a la vista (ON_START a ON_STOP): solo entonces se recarga sola. */
    private val aLaVista = MutableStateFlow(false)
    /** Cuando empezo la ultima carga: la recarga de 5 min cuenta desde ahi. */
    @Volatile private var inicioUltimaCarga = 0L

    init {
        cargar()
        // con Alertas a la vista se vuelve a leer cada 5 min, en silencio, y al volver a la pestana enseguida si la ultima carga
        // empezo hace 5 min o mas (como Inicio; la web vuelve a pedir lo vencido al abrir la pagina): lo que empezo mientras
        // tanto pasa de "Próximos días" a la lista
        viewModelScope.launch {
            InicioViewModel.recargarMientrasSeVe(aLaVista, { inicioUltimaCarga }, System::currentTimeMillis) {
                if (!carga.activa) cargar(silenciosa = true)
            }
        }
        // "Mi zona" es la zona efectiva de Ajustes (android3): con "Usar mi ubicacion", el departamento donde el GPS ubico
        // el telefono (Inicio lo guarda); si no, el elegido. Es la misma zona del tema de FCM y de Inicio, y se sigue en
        // vivo: si cambia, el filtro cambia sin volver a pedir nada (las alertas son las del pais; el filtro es local).
        // La carga no la escribe: una carga lenta la dejaria en la vieja.
        viewModelScope.launch {
            contenedor.ajustes.flujo.map { it.zonaEfectiva to it.zonaPorGps }.distinctUntilChanged().collect { (d, gps) ->
                _estado.value = _estado.value.copy(departamento = d, zonaPorGps = gps, zonaLeida = true)
                // los rios de la nueva zona (sus estaciones, o la ultima lectura de su historial)
                val f = fuentes
                if (f != null && _estado.value.riosZona?.first != d) {
                    launch {
                        val r = revisionZona(f, d, System.currentTimeMillis()) ?: return@launch
                        _estado.update { e -> if (e.departamento == d && fuentes === f) e.copy(riosZona = d to r) else e }
                    }
                }
            }
        }
    }

    /**
     * Lee alerta_actual. Una sola carga viva (CargaUnica, android25): "Reintentar" y "tirar para actualizar" seguidos no
     * dejan dos cargas compitiendo; la reemplazada no escribe (ensureActive) ni se toma como error (la cancelacion se
     * vuelve a lanzar). Con la lista ya en pantalla un fallo la conserva y la pantalla lo avisa abajo. La lista del servidor
     * no espera a ANA: si hace falta leerla desde el telefono, se publica primero con la lectura anterior (o sin ella) y
     * despues, al llegar, con la nueva (como Inicio). Los avisos por lluvias de los proximos dias (Repositorio.alertasProximas)
     * se leen aparte, sin frenar la lista ni contar en ella, para el bloque "Próximos días" (conProximas).
     */
    fun cargar() = cargar(silenciosa = false)

    /** AlertasScreen avisa si Alertas se ve (ON_START) o no (ON_STOP): solo a la vista se recarga sola. */
    fun visible(si: Boolean) { aLaVista.value = si }

    /**
     * Una carga. `silenciosa`: la que se hace sola a la vista; no marca "cargando" (ni esqueleto ni la rueda de tirar para
     * actualizar) y, si falla, queda lo que se veia sin aviso: la persona no la pidio.
     */
    private fun cargar(silenciosa: Boolean) {
        inicioUltimaCarga = System.currentTimeMillis()
        carga.lanzar {
            if (!silenciosa) _estado.value = _estado.value.copy(cargando = true, error = null)
            // los avisos por lluvias que empiezan en los proximos dias van aparte: no frenan la lista ni la tumban si fallan
            // (si fallan, quedan los que se veian: conProximas); una carga reemplazada tampoco los escribe
            launch {
                val leidas = opcional { contenedor.repositorio.alertasProximas() }
                ensureActive()
                _estado.update { e -> conProximas(e, leidas) }
            }
            try {
                val repo = contenedor.repositorio
                // los caudales de ANA y los latidos dicen si se pudo revisar lo que la lista vacia niega (la web:
                // lib/vacioAlertas.js); su fallo no tumba la lista
                val (r, fuentes) = coroutineScope {
                    val tCaudales = async { opcional { repo.caudales() } }
                    // la consulta de todos los latidos (la misma de Inicio y el mapa: una sola clave de copia); los de la zona
                    val tLatidos = async { opcional { Salud.latidosDe(repo.latidos(), Salud.SERVICIOS) } }
                    val r = repo.alertas()
                    r to (tCaudales.await() to tLatidos.await())
                }
                val (caudales, latidos) = fuentes
                coroutineScope {
                    // si el servidor no tiene ANA al dia, el telefono la lee directo (Repositorio.caudalesConAna, la misma
                    // union que Inicio y el mapa); lo que falle al leerla no tapa lo del servidor, y la lista no la espera
                    val pideAna = caudales != null &&
                        withContext(Dispatchers.Default) { AnaDirecta.necesita(caudales.dato, latidos?.dato, latidos?.obtenidoEn, System.currentTimeMillis()) }
                    val tAna = if (pideAna && caudales != null) async { conAna(caudales, latidos) } else null
                    // con caudal_actual sin lecturas con nivel de alerta, la fecha del historial del pais; si su consulta falla
                    // no se sabe desde cuando no llegan los caudales (FuentesRios.respaldoPaisLeido)
                    val faltaPais = caudales?.dato?.let { Salud.sinLecturaConUmbral(it) } == true
                    val consultaPais = if (faltaPais) opcional { repo.ultimaLecturaCaudal() } else null
                    val respaldo = consultaPais?.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) }
                    val paisLeido = !faltaPais || consultaPais != null
                    // primero la lista del servidor, con la lectura anterior del telefono unida a lo nuevo del servidor; sin
                    // una anterior (la primera carga del proceso), los rios quedan por revisar hasta que llegue la del telefono
                    // ("Revisando los ríos…"): con solo caudal_actual se diria que no se pudieron revisar
                    val previa = if (tAna != null && caudales != null) AnaDirecta.mientrasLlega(caudales.dato, ultimaAna) else null
                    publicarCarga(r, caudales, latidos, previa, respaldo, paisLeido, anaEnCamino = anaEnCamino(tAna != null, previa))
                    // despues, al llegar la lectura nueva: ya no hay nada en camino
                    if (tAna != null) {
                        val ana = tAna.await()
                        ultimaAna = ana
                        publicarCarga(r, caudales, latidos, ana, respaldo, paisLeido, anaEnCamino = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e   // reemplazada por una carga nueva: no es un error que avisar
            } catch (e: Exception) {
                ensureActive()
                ErrorConsulta.registrar("alertas", e)
                if (silenciosa) return@lanzar
                val base = if (_estado.value.cargadas) "No se pudieron actualizar las alertas." else "No se pudieron leer las alertas."
                _estado.value = _estado.value.copy(cargando = false, error = ErrorConsulta.paraPersona(e, base))
            }
        }
    }

    /**
     * Publica lo que trajo la carga con `ana` (la lectura de ANA desde el telefono; null sin ella): fuentesRios y conCarga, con
     * los rios de "Mi zona" (la zona de Ajustes; si aun no se leyo, la revisa el cambio de zona). `anaEnCamino`: la lectura
     * del telefono sigue en camino y no hay una anterior: los rios quedan por revisar (tampoco los revisa un cambio de zona
     * con lo que falta). Si la carga fue reemplazada, no escribe.
     */
    private suspend fun publicarCarga(
        r: Resultado<List<AlertaActual>>, caudales: Resultado<List<CaudalActual>>?, latidos: Resultado<List<Latido>>?, ana: CaudalesAna?,
        respaldo: Long?, paisLeido: Boolean, anaEnCamino: Boolean,
    ) {
        val ahora = System.currentTimeMillis()
        val f = fuentesRios(caudales, latidos, ana, respaldo, paisLeido)
        val depto = _estado.value.departamento
        val riosZona = if (anaEnCamino) null else revisionZona(f, depto, ahora)?.let { depto to it }
        currentCoroutineContext().ensureActive()
        fuentes = if (anaEnCamino) null else f
        _estado.value = conCarga(_estado.value, r, f, latidos, ana, respaldo, riosZona, ahora, anaEnCamino)
    }

    /** caudal_actual con lo que el telefono lee de ANA (Repositorio.caudalesConAna); si falla, null (la cancelacion sigue). */
    private suspend fun conAna(caudales: Resultado<List<CaudalActual>>, latidos: Resultado<List<Latido>>?): CaudalesAna? = try {
        contenedor.repositorio.caudalesConAna(caudales, latidos)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun filtrar(soloMiZona: Boolean) { _estado.value = _estado.value.copy(soloMiZona = soloMiZona) }

    /**
     * Los rios de ANA de `departamento` (VacioAlertas.revisionRios): sin ninguna de sus estaciones en caudal_actual, la
     * ultima lectura de su historial dice si tiene rios de ANA y desde cuando no llegan sus caudales (como Inicio).
     * null sin departamento.
     */
    private suspend fun revisionZona(f: FuentesRios, departamento: String, ahoraMs: Long): RevisionRios? {
        if (departamento.isBlank()) return null
        val caudales = f.caudales
        val falta = caudales != null && Salud.sinLecturaConUmbral(caudales, departamento)
        val consulta = if (falta) opcional { contenedor.repositorio.ultimaLecturaCaudal(departamento) } else null
        val respaldo = consulta?.dato?.let { Tiempo.fechaHoraMs(it.fecha, it.hora) }
        return VacioAlertas.revisionRios(f, ahoraMs, departamento, respaldo, respaldoDeptoLeido = !falta || consulta != null)
    }

    /** Una consulta que no hace falta para la lista: su fallo es null (la cancelacion sigue). */
    private suspend fun <T> opcional(pedir: suspend () -> Resultado<T>): Resultado<T>? = try {
        pedir()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /**
         * Si la lista del servidor se publica con la lectura de ANA del telefono en camino y sin una anterior con que
         * publicarla (`previa`, AnaDirecta.mientrasLlega): entonces los rios quedan por revisar ("Revisando los ríos…") en
         * lugar de decir que no se pudieron revisar. `pedida`: el telefono esta leyendo ANA (el servidor no la tiene al dia).
         * Con una anterior, la lista sale con ella; al llegar la nueva, nada queda en camino.
         */
        internal fun anaEnCamino(pedida: Boolean, previa: CaudalesAna?): Boolean = pedida && previa == null

        /**
         * Lo que queda en pantalla con la consulta de los avisos de los proximos dias (`leidas`; null si fallo): las filas
         * nuevas (null si la base no tiene esas columnas: en silencio, como la web) o, si fallo, las que se veian; sin
         * ninguna que mostrar, el bloque dice que no se pudo consultar (pages/Alertas.jsx: p.proximas == null con su error).
         */
        internal fun conProximas(actual: EstadoAlertas, leidas: Resultado<List<AlertaActual>?>?): EstadoAlertas =
            if (leidas != null) actual.copy(proximas = leidas.dato, falloProximas = false)
            else actual.copy(falloProximas = actual.proximas == null)

        /**
         * Lo que revisa los rios de ANA (VacioAlertas.revisionRios) con lo que trajo una carga: con lo que leyo el telefono
         * (`ana`), la union de caudales y el latido del telefono, las mismas reglas que Inicio. `respaldo`: la ultima lectura
         * del historial del pais (si hacia falta); `respaldoPaisLeido` false si hacia falta y su consulta fallo.
         */
        internal fun fuentesRios(
            caudales: Resultado<List<CaudalActual>>?, latidos: Resultado<List<Latido>>?, ana: CaudalesAna?, respaldo: Long?, respaldoPaisLeido: Boolean,
        ): FuentesRios = FuentesRios(
            ana?.caudales ?: caudales?.dato, AnaDirecta.latidosCon(latidos?.dato, latidos?.obtenidoEn, ana), latidos?.obtenidoEn,
            respaldo, respaldoPaisLeido = respaldoPaisLeido,
        )

        /**
         * Lo que queda en pantalla con lo que trajo una carga (`actual`: lo que se ve): las alertas del servidor sin las de
         * las estaciones que el telefono volvio a medir (AnaDirecta.sinReleidas), la revision de los rios del pais (con `f`)
         * y la de "Mi zona" (`riosZona`, ya calculada; null deja la que habia), si el lector de avisos fallo o leyo todo, y
         * la seccion del telefono: sus alertas de rio (tambien las de estaciones sin coordenadas) que no caducaron
         * (AnaDirecta.hastaMs, como alerta_actual) y su linea de Fuentes. `anaEnCamino`: la lectura del telefono aun no llega
         * y no hay una anterior: las dos revisiones de los rios quedan en null ("Revisando los ríos…", la web con los rios
         * cargando), sin decir que no se pudieron revisar.
         */
        internal fun conCarga(
            actual: EstadoAlertas, alertas: Resultado<List<AlertaActual>>, f: FuentesRios, latidos: Resultado<List<Latido>>?, ana: CaudalesAna?,
            respaldo: Long?, riosZona: Pair<String, RevisionRios>?, ahora: Long, anaEnCamino: Boolean,
        ): EstadoAlertas {
            val telefono = if (ana != null && ana.enUso) {
                AnaDirecta.alertas(ana.conAlertas).filterNot { a -> Tiempo.parsearMs(a.hasta)?.let { it < ahora } == true }
            } else emptyList()
            return actual.copy(
                cargando = false, error = null, todas = AnaDirecta.sinReleidas(alertas.dato, ana), obtenidoEn = alertas.obtenidoEn,
                deCache = alertas.deCache,
                cargadas = true, rios = if (anaEnCamino) null else VacioAlertas.revisionRios(f, ahora),
                riosZona = if (anaEnCamino) null else riosZona ?: actual.riosZona,
                fallaAvisos = VacioAlertas.fallaAvisos(latidos?.dato, latidos?.obtenidoEn, ahora),
                avisosConfirmados = VacioAlertas.avisosConfirmados(latidos?.dato, latidos?.obtenidoEn, ahora),
                anaTelefono = telefono,
                lineaAnaTelefono = ana?.let { AnaDirecta.lineaFuente(it, Salud.ultimaLecturaPais(it.servidor, respaldo), ahora) },
            )
        }
    }
}
