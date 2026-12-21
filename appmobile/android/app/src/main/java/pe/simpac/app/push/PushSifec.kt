package pe.simpac.app.push

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await
import pe.simpac.app.SifecApp

/**
 * Firebase Cloud Messaging en esta instalacion. Que temas tocan lo decide push/SuscripcionPush (TemasPush.plan):
 *   "zona_<slug>"   -> las alertas y emergencias del departamento (Departamentos.slugTema)
 *   "pais"          -> las de todo el pais, solo si la persona lo pidio (AjustesApp.avisosPais)
 * El backend solo envia niveles alerta y emergencia (nunca aviso ni lluvia medida) y un mensaje
 * "SIFEC: vuelve la calma en <Departamento>" cuando baja de alerta a normal/aviso.
 */
object PushSifec : OperacionesTemas {
    /** true si Firebase quedo configurado en esta instalacion (hubo google-services.json al compilar). */
    fun disponible(contexto: Context): Boolean = try {
        FirebaseApp.getApps(contexto).isNotEmpty()
    } catch (_: Exception) {
        false
    }

    /**
     * true si Android dejara mostrar la notificacion: permiso POST_NOTIFICATIONS en Android 13+, notificaciones de la
     * app prendidas y el canal de alertas (SifecApp.CANAL_ALERTAS, el que tambien usa FCM en segundo plano) no apagado.
     * Quien apaga solo ese canal en los ajustes del telefono no recibe nada, y Cuenta tiene que decirselo.
     */
    fun notificacionesPermitidas(contexto: Context): Boolean {
        val conPermiso = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(contexto, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val gestor = NotificationManagerCompat.from(contexto)
        val importancia = try {
            gestor.getNotificationChannelCompat(SifecApp.CANAL_ALERTAS)?.importance
        } catch (_: RuntimeException) {
            null
        }
        return permitidas(conPermiso, gestor.areNotificationsEnabled(), importancia)
    }

    /**
     * La regla de notificacionesPermitidas sin Android (se prueba en la JVM). `importanciaCanal` null = el canal aun
     * no existe (SifecApp lo crea al arrancar con importancia alta) o no se pudo leer: no se da por apagado.
     */
    internal fun permitidas(conPermiso: Boolean, appActivada: Boolean, importanciaCanal: Int?): Boolean =
        conPermiso && appActivada && importanciaCanal != NotificationManagerCompat.IMPORTANCE_NONE

    /**
     * Encola todas las operaciones en orden (bajas y despues altas) antes de esperar: FCM las guarda en su cola en
     * disco y las manda en ese orden, aunque la espera se corte por falta de red. Esperar cada una antes de encolar
     * la siguiente dejaba las altas sin encolar cuando no habia conexion.
     */
    override suspend fun aplicar(desuscribir: List<String>, suscribir: List<String>) {
        val fcm = FirebaseMessaging.getInstance()
        val tareas = desuscribir.map { fcm.unsubscribeFromTopic(it) } + suscribir.map { fcm.subscribeToTopic(it) }
        tareas.forEach { it.await() }
    }

    /** Token de registro del dispositivo (solo para diagnostico; se guarda cifrado). */
    suspend fun token(): String? = try {
        FirebaseMessaging.getInstance().token.await()
    } catch (_: Exception) {
        null
    }
}
