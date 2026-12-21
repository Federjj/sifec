package pe.simpac.app.ui.alertas

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.ErrorConsulta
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
) {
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

    init {
        cargar()
        // "Mi zona" es la zona efectiva de Ajustes (android3): con "Usar mi ubicacion", el departamento donde el GPS ubico
        // el telefono (Inicio lo guarda); si no, el elegido. Es la misma zona del tema de FCM y de Inicio, y se sigue en
        // vivo: si cambia, el filtro cambia sin volver a pedir nada (las alertas son las del pais; el filtro es local).
        // La carga no la escribe: una carga lenta la dejaria en la vieja.
        viewModelScope.launch {
            contenedor.ajustes.flujo.map { it.zonaEfectiva to it.zonaPorGps }.distinctUntilChanged().collect { (d, gps) ->
                _estado.value = _estado.value.copy(departamento = d, zonaPorGps = gps, zonaLeida = true)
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
                val r = contenedor.repositorio.alertas()
                ensureActive()
                _estado.value = _estado.value.copy(cargando = false, todas = r.dato, obtenidoEn = r.obtenidoEn, deCache = r.deCache, cargadas = true)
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
}
