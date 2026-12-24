package pe.simpac.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import pe.simpac.app.data.Ajustes
import pe.simpac.app.data.AlmacenSeguro
import pe.simpac.app.data.AuthSupabase
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.ComunidadSupabase
import pe.simpac.app.data.EnvioRelevoAna
import pe.simpac.app.data.Repositorio
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Sesion
import pe.simpac.app.push.AlmacenPushAjustes
import pe.simpac.app.push.DeseoPush
import pe.simpac.app.push.PushSifec
import pe.simpac.app.push.ResultadoPush
import pe.simpac.app.push.SuscripcionPush

/** Lo que comparten las pantallas: ajustes, repositorio, almacen seguro y sesion (inyeccion a mano, sin framework). */
class Contenedor(app: Application) {
    val ajustes = Ajustes(app)
    val almacenSeguro = AlmacenSeguro(app)
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Sesion de Supabase Auth (correo y contrasena), guardada solo en el almacen cifrado. */
    val sesion = Sesion(almacenSeguro, AuthSupabase(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY), alcance)
    // El directorio "simpac_cache" conserva su nombre: cambiarlo perderia lo guardado por quien ya tiene la app.
    private val cache = CacheDisco(File(app.filesDir, "simpac_cache"))
    val repositorio = Repositorio(
        supabase = ClienteSupabase(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY),
        api = ClienteApi(),
        cache = cache,
    ).apply {
        comunidad = ComunidadSupabase(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY, token = { sesion.token() })
    }

    /**
     * Los caudales de ANA que lee este telefono, para SIFEC (dominio/RelevoAna.kt): MainActivity lo sigue mientras esta en
     * pantalla y se apaga en Cuenta. En el alcance de la app: un envio que ya empezo no se corta al salir de una pantalla.
     */
    val relevoAna = EnvioRelevoAna.de(repositorio, cache, ajustes.flujo.map { it.compartirAna }, BuildConfig.VERSION_NAME, alcance)

    /** La unica puerta a las suscripciones de FCM (temas de zona y "pais"). */
    val push = SuscripcionPush(AlmacenPushAjustes(ajustes), PushSifec, disponible = { PushSifec.disponible(app) })

    init {
        sesion.iniciar()
        // FCM queda como dice Ajustes al arrancar (tras restaurar un respaldo o reinstalar, el interruptor guardado dice
        // "si" pero el token nuevo no tiene temas) y cada vez que cambian las notificaciones, la zona efectiva (con GPS,
        // el departamento donde esta el telefono) o "avisos del pais"
        alcance.launch {
            ajustes.flujo.map { DeseoPush.de(it) }.distinctUntilChanged().collect { sincronizarPushSinFallar() }
        }
    }

    /** El reintento de FCM tras un Fallo (uno a la vez); cualquier resultado que no sea Fallo lo cancela. */
    @Volatile private var reintentoPush: Job? = null

    /** Token nuevo de FCM (ServicioMensajes.onNewToken): vuelve a suscribir lo que diga Ajustes. */
    fun resincronizarPush() {
        push.olvidar()
        alcance.launch { sincronizarPushSinFallar(forzar = true) }
    }

    /** La app vuelve al frente (MainActivity.onStart): FCM queda como dice Ajustes; si lo ultimo fue un Fallo, se reintenta ya. */
    fun alVolverAlFrente() {
        alcance.launch { sincronizarPushSinFallar() }
    }

    /**
     * Prender o apagar las notificaciones desde Cuenta, en el alcance de la app y no en el del ViewModel: salir de la
     * pantalla no corta el cambio entre la respuesta de FCM y lo que se guarda (el interruptor y el token). La pantalla
     * solo espera el resultado para su mensaje.
     */
    fun cambiarNotificaciones(activar: Boolean): Deferred<ResultadoPush> = alcance.async {
        val r = push.cambiarNotificaciones(activar)
        if (activar && r !is ResultadoPush.Fallo) {
            try {
                PushSifec.token()?.let { almacenSeguro.tokenFcm = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorConsulta.registrar("push", e)   // el token se vuelve a leer en la proxima revision; la suscripcion ya quedo
            }
        }
        seguirResultado(r)
        r
    }

    /**
     * Revisar FCM en el alcance de la app y esperar el resultado (Cuenta, al elegir la zona a mano): salir de la pantalla no
     * corta la revision; un Fallo arranca el reintento.
     */
    fun sincronizarPush(): Deferred<ResultadoPush> = alcance.async {
        val r = push.sincronizar()
        seguirResultado(r)
        r
    }

    /**
     * "Avisos de todo el país", tambien en el alcance de la app: se guarda y se espera a que SuscripcionPush deje FCM como
     * dice Ajustes; prender queda guardado solo si FCM lo acepto o lo dejo en su cola (si lo rechazo, vuelve a apagado).
     */
    fun cambiarAvisosPais(activar: Boolean): Deferred<ResultadoPush> = alcance.async {
        ajustes.guardarAvisosPais(activar)
        val r = push.sincronizar()
        if (activar && r is ResultadoPush.Fallo) ajustes.guardarAvisosPais(false)
        seguirResultado(r)
        r
    }

    private suspend fun sincronizarPushSinFallar(forzar: Boolean = false) {
        try {
            seguirResultado(push.sincronizar(forzar))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // un fallo aqui no puede cerrar la app (el alcance no tiene manejador): queda en el registro
            ErrorConsulta.registrar("push", e)
        }
    }

    /** Tras un Fallo, reintenta con espera mientras viva el proceso (SuscripcionPush.reintentar); si no, deja de reintentar. */
    private fun seguirResultado(r: ResultadoPush) {
        if (r !is ResultadoPush.Fallo) {
            reintentoPush?.cancel()
            reintentoPush = null
            return
        }
        if (reintentoPush?.isActive == true) return
        reintentoPush = alcance.launch {
            try {
                push.reintentar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorConsulta.registrar("push", e)
            }
        }
    }
}

class SifecApp : Application() {
    companion object {
        const val CANAL_ALERTAS = "alertas"
    }

    lateinit var contenedor: Contenedor
        private set

    override fun onCreate() {
        super.onCreate()
        contenedor = Contenedor(this)
        crearCanalNotificaciones()
    }

    /** Canal "alertas" de importancia alta: suena y aparece arriba aunque la app este cerrada. */
    private fun crearCanalNotificaciones() {
        val gestor = getSystemService(NotificationManager::class.java) ?: return
        val canal = NotificationChannel(
            CANAL_ALERTAS,
            getString(R.string.canal_alertas_nombre),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.canal_alertas_descripcion)
            enableVibration(true)
        }
        gestor.createNotificationChannel(canal)
    }
}
