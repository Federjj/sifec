package pe.simpac.app.ui.alertas

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.CargaUnica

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
) {
    /** Lo que se pudo revisar de los rios para un filtro: los del departamento en "Mi zona", los del pais si no. */
    fun revision(soloMiZona: Boolean): RevisionRios? =
        if (soloMiZona) riosZona?.takeIf { it.first == departamento }?.second else rios

    /** Las tarjetas de un filtro (el de la pantalla o el que se va durante el cruce), agrupadas y ordenadas. */
    fun tarjetasCon(soloMiZona: Boolean): List<TarjetaAlertaVista> =
        TarjetasAlertas.tarjetas(todas, if (soloMiZona) departamento else null)

    /** Las tarjetas del filtro de la pantalla. */
    val tarjetas: List<TarjetaAlertaVista> get() = tarjetasCon(soloMiZona)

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

    init {
        cargar()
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
     * vuelve a lanzar). Con la lista ya en pantalla un fallo la conserva y la pantalla lo avisa abajo.
     */
    fun cargar() {
        carga.lanzar {
            _estado.value = _estado.value.copy(cargando = true, error = null)
            try {
                val repo = contenedor.repositorio
                // los caudales de ANA y los latidos dicen si se pudo revisar lo que la lista vacia niega (la web:
                // lib/vacioAlertas.js); su fallo no tumba la lista
                val (r, fuentes) = coroutineScope {
                    val tCaudales = async { opcional { repo.caudales() } }
                    val tLatidos = async { opcional { repo.latidos() } }
                    val r = repo.alertas()
                    r to (tCaudales.await() to tLatidos.await())
                }
                val (caudales, latidos) = fuentes
                val respaldo = caudales?.dato?.takeIf { Salud.sinLecturaConUmbral(it) }
                    ?.let { opcional { repo.ultimaLecturaCaudal() }?.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) } }
                val ahora = System.currentTimeMillis()
                val f = FuentesRios(caudales?.dato, latidos?.dato, latidos?.obtenidoEn, respaldo)
                val rios = VacioAlertas.revisionRios(f, ahora)
                // "Mi zona": los rios del departamento (la zona de Ajustes; si aun no se leyo, la revisa el cambio de zona)
                val depto = _estado.value.departamento
                val riosZona = revisionZona(f, depto, ahora)?.let { depto to it }
                val fallaAvisos = VacioAlertas.fallaAvisos(latidos?.dato, latidos?.obtenidoEn, ahora)
                val confirmados = VacioAlertas.avisosConfirmados(latidos?.dato, latidos?.obtenidoEn, ahora)
                ensureActive()
                this@AlertasViewModel.fuentes = f
                _estado.value = _estado.value.copy(
                    cargando = false, todas = r.dato, obtenidoEn = r.obtenidoEn, deCache = r.deCache, cargadas = true,
                    rios = rios, riosZona = riosZona ?: _estado.value.riosZona, fallaAvisos = fallaAvisos, avisosConfirmados = confirmados,
                )
            } catch (e: CancellationException) {
                throw e   // reemplazada por una carga nueva: no es un error que avisar
            } catch (e: Exception) {
                ensureActive()
                ErrorConsulta.registrar("alertas", e)
                val base = if (_estado.value.cargadas) "No se pudieron actualizar las alertas." else "No se pudieron leer las alertas."
                _estado.value = _estado.value.copy(cargando = false, error = ErrorConsulta.paraPersona(e, base))
            }
        }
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
}
