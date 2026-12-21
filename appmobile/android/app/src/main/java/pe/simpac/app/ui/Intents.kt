package pe.simpac.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

/** Acciones que salen de la app: marcar un numero, abrir una direccion en el navegador o en un mapa, abrir Ajustes. */
object Intents {
    /** Abre el marcador con el numero puesto (ACTION_DIAL: la persona confirma la llamada; no hace falta permiso). */
    fun marcar(contexto: Context, numero: String) {
        // la fuente puede traer varios numeros ("076 602330 / 948 542 364"): se marca el primero
        val primero = numero.split('/', ',', ';', '|').firstOrNull { it.any(Char::isDigit) } ?: numero
        val limpio = primero.filter { it.isDigit() || it == '+' }
        if (limpio.isBlank()) { avisar(contexto, "Este lugar no tiene teléfono en la fuente"); return }
        lanzar(contexto, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$limpio")), "No hay una app de teléfono")
    }

    fun abrirNavegador(contexto: Context, url: String) {
        lanzar(contexto, Intent(Intent.ACTION_VIEW, Uri.parse(url)), "No hay un navegador para abrir $url")
    }

    /** "Como llegar": geo:lat,lon?q=lat,lon(nombre) abre la app de mapas que tenga el telefono. */
    fun comoLlegar(contexto: Context, lat: Double, lon: Double, nombre: String) {
        val etiqueta = Uri.encode(nombre)
        val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon($etiqueta)")
        lanzar(contexto, Intent(Intent.ACTION_VIEW, uri), "No hay una app de mapas para abrir la ruta")
    }

    /**
     * Ajustes de notificaciones de SIFEC (Android 8 o mas: ahi se prenden el permiso y el canal "Alertas y
     * emergencias"). Si el telefono no tiene esa pantalla, la ficha de la app en Ajustes.
     */
    fun abrirAjustesNotificaciones(contexto: Context) {
        val paquete = contexto.packageName
        val opciones = listOf(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, paquete),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", paquete, null)),
        )
        for (intent in opciones) {
            try {
                contexto.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
                // se prueba la siguiente
            }
        }
        avisar(contexto, "No se pudieron abrir los ajustes del teléfono")
    }

    private fun lanzar(contexto: Context, intent: Intent, siFalla: String) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            contexto.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            avisar(contexto, siFalla)
        }
    }

    private fun avisar(contexto: Context, texto: String) {
        Toast.makeText(contexto, texto, Toast.LENGTH_LONG).show()
    }
}
