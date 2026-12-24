package pe.simpac.app.ui

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import pe.simpac.app.dominio.Caja

/**
 * Lo que Inicio le pide al Mapa: encuadrar tu punto y el cauce de un rio (rio_ana de rio_cauce_mapa). Con `caja`, esa caja
 * tal cual (la de "Ver el río en el mapa": tu y el tramo mas cercano de un rio del pais, o el cauce entero de un vigilado).
 * `zoomMax`: hasta donde se acerca; lo trae siempre "Ver el río en el mapa" (tambien sin caja, si falta el trazo del rio) y
 * con el se encienden las capas de los rios y de sus zonas (App.jsx verRio).
 */
data class EncuadreMapa(
    val rioAna: String?,
    val lat: Double?,
    val lon: Double?,
    val caja: Caja? = null,
    val zoomMax: Double? = null,
)

/** Lo que una pestana le pide a otra: hoy, el encuadre del mapa que pide "Ver el rio en el mapa". */
class EstadoCompartido : ViewModel() {
    private val _encuadre = MutableStateFlow<EncuadreMapa?>(null)
    val encuadre: StateFlow<EncuadreMapa?> = _encuadre

    fun pedirEncuadre(e: EncuadreMapa) { _encuadre.value = e }
    fun encuadreAtendido() { _encuadre.value = null }

    /**
     * Abrir el detalle de un reporte ciudadano (id uuid). Lo pone AppSifec (navega a comunidad/{id});
     * el mapa lo usa al tocar un pin de reporte y, si es nulo, muestra el detalle en su propia hoja.
     */
    var abrirReporte: ((String) -> Unit)? = null
}
