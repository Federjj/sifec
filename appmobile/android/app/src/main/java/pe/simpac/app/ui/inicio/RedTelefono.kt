package pe.simpac.app.ui.inicio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * La red del telefono, para decir bien por que Inicio muestra la copia guardada: sin una red que el sistema comprobo
 * que llega a internet (VALIDATED), "Sin conexión". Con red validada no se culpa a SIFEC: un tiempo agotado tambien
 * pasa con una red lenta o un portal cautivo; "SIFEC no responde" solo con un 5xx (como error o como motivo de la copia),
 * "La conexión está lenta" con un tiempo agotado y si no "No se pudo actualizar" (ArmadoInicio.quienFallo).
 * ACCESS_NETWORK_STATE esta declarado en el manifiesto de la app; si el sistema falla, null: no se sabe.
 */
object RedTelefono {
    fun hayInternet(contexto: Context): Boolean? = try {
        val cm = contexto.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            null
        } else {
            val red = cm.activeNetwork
            val capacidades = red?.let { cm.getNetworkCapabilities(it) }
            capacidades != null &&
                capacidades.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capacidades.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    } catch (_: SecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
