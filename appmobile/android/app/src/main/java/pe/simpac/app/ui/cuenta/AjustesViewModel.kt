package pe.simpac.app.ui.cuenta

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pe.simpac.app.SifecApp
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.push.PushSifec
import pe.simpac.app.push.ResultadoPush

class AjustesViewModel(app: Application) : AndroidViewModel(app) {
    private val contenedor = (app as SifecApp).contenedor
    private val ajustes = contenedor.ajustes

    val conf: StateFlow<AjustesApp?> = ajustes.flujo.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Mensaje corto de la ultima accion (guardado, error de FCM...); la pantalla lo muestra en el snackbar global y lo consume. */
    private val _mensaje = MutableStateFlow<String?>(null)
    val mensaje: StateFlow<String?> = _mensaje

    val pushDisponible: Boolean get() = PushSifec.disponible(getApplication())

    /** Hay un "prender las notificaciones" esperando a FCM: el interruptor va deshabilitado y dice "Activando…". */
    val pushActivando: StateFlow<Boolean> = contenedor.push.activando

    /** El ultimo resultado de FCM: si fue un Fallo, Cuenta lo dice (SIFEC lo reintenta solo). */
    val pushEstado: StateFlow<ResultadoPush?> = contenedor.push.estado

    fun guardarDepartamento(nombre: String) {
        viewModelScope.launch {
            // departamento y "Usar mi ubicacion" apagado en una sola escritura: Inicio, "A donde acudir", Comunidad y
            // el Mapa siguen Ajustes y recargan una vez con la zona nueva; Alertas re-filtra "Mi zona"
            ajustes.guardarZona(nombre)
            val c = ajustes.actual()
            // la suscripcion la cambia SuscripcionPush en el alcance de la app (SifecApp la revisa al cambiar la zona; aqui
            // se espera su resultado, y salir de Cuenta no la corta)
            val r = if (c.notificaciones && pushDisponible) contenedor.sincronizarPush().await() else null
            _mensaje.value = MensajesAjustes.zonaGuardada(nombre, r)
        }
    }

    /**
     * El cambio corre en el alcance de la app (Contenedor.cambiarNotificaciones): si la pantalla se va (o Android
     * destruye el ViewModel) mientras FCM contesta, lo que se guarda despues (el interruptor, el token) se guarda igual.
     * Aqui solo se espera el resultado para el mensaje.
     */
    fun cambiarNotificaciones(activar: Boolean) {
        viewModelScope.launch {
            if (!pushDisponible) { _mensaje.value = MensajesAjustes.SIN_FIREBASE; return@launch }
            val r = contenedor.cambiarNotificaciones(activar).await()
            _mensaje.value = MensajesAjustes.notificaciones(activar, r, ajustes.actual())
        }
    }

    /**
     * "Avisos de todo el país" (tema "pais", opcional y apagado por defecto), en el alcance de la app
     * (Contenedor.cambiarAvisosPais): se guarda y se espera a que SuscripcionPush deje FCM como dice Ajustes (SifecApp
     * tambien la revisa al cambiar el ajuste; el Mutex las pone en fila y la segunda devuelve el resultado de la
     * primera). Prender queda guardado solo si FCM lo acepto o lo dejo en su cola: si lo rechazo, el interruptor vuelve
     * a apagado (no dice "si" sin el tema). Apagar se guarda siempre: FCM deja el tema cuando pueda.
     */
    fun cambiarAvisosPais(activar: Boolean) {
        viewModelScope.launch {
            if (!pushDisponible) { _mensaje.value = MensajesAjustes.SIN_FIREBASE; return@launch }
            val r = contenedor.cambiarAvisosPais(activar).await()
            _mensaje.value = MensajesAjustes.avisosPais(activar, r)
        }
    }

    /** Mandar o no a SIFEC los caudales de ANA que lee este telefono: el relevo sigue el ajuste (Contenedor.relevoAna). */
    fun cambiarCompartirAna(activar: Boolean) {
        viewModelScope.launch { ajustes.guardarCompartirAna(activar) }
    }

    fun limpiarMensaje() { _mensaje.value = null }
}
