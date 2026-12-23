package pe.simpac.app.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Una sola carga viva por pantalla: [lanzar] cancela la carga anterior antes de empezar la nueva. Asi la
 * ultima eleccion de la persona (otra zona, "Usar mi ubicacion", tirar para actualizar) es la que queda en
 * pantalla aunque una carga anterior termine despues: la de Inicio por GPS espera la posicion hasta ~22 s
 * (Ubicacion.paraZona: 10 s de lectura y 6 s de mejora, mas hasta 3 s cada vez que pide la ultima posicion)
 * y antes pisaba al departamento elegido a mano mientras tanto. Es el mismo patron
 * que `MapaViewModel.trabajoCarga`.
 *
 * Cancelar no alcanza si algo en el camino atrapa la CancellationException y sigue (un `catch (e: Exception)`
 * o un `runCatching` que devuelve un valor por defecto): la carga cancelada llegaria a su escritura. Por eso
 * cada carga llama a `ensureActive()` justo antes de escribir el estado, y sus `catch (e: Exception)` dejan
 * pasar la cancelacion (si no, una carga reemplazada pintaria "No se pudo...").
 *
 * Se usa desde el hilo principal (las funciones del ViewModel y viewModelScope), como el resto del estado.
 */
class CargaUnica(private val alcance: CoroutineScope) {
    private var trabajo: Job? = null

    /** Hay una carga en curso (la recarga del sondeo de Inicio no corta una que ya va). */
    val activa: Boolean get() = trabajo?.isActive == true

    fun lanzar(bloque: suspend CoroutineScope.() -> Unit): Job {
        trabajo?.cancel()
        return alcance.launch(block = bloque).also { trabajo = it }
    }
}
