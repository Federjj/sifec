package pe.simpac.app.push

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import pe.simpac.app.data.Ajustes
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.dominio.Departamentos

/** Lo que la persona quiere recibir, segun Ajustes: con notificaciones, su zona efectiva y, si lo pidio, el pais. */
data class DeseoPush(val notificaciones: Boolean, val zona: String, val avisosPais: Boolean) {
    companion object {
        fun de(c: AjustesApp): DeseoPush = DeseoPush(c.notificaciones, c.zonaEfectiva, c.avisosPais)
    }
}

/** Los cambios en FCM para pasar de lo que habia a lo que se quiere, y el tema de zona que queda guardado. */
data class PlanTemas(val suscribir: List<String>, val desuscribir: List<String>, val temaZona: String?) {
    val vacio: Boolean get() = suscribir.isEmpty() && desuscribir.isEmpty()
}

/**
 * Temas de FCM (contrato con backend/ingesta/push.py):
 *   "zona_<slug>" -> las alertas y emergencias del departamento (Departamentos.slugTema)
 *   "pais"        -> las de todo el pais: solo si la persona lo pide (AjustesApp.avisosPais)
 * Antes toda instalacion con notificaciones quedaba en "pais" y recibia el "ALERTA en X" y el "vuelve la calma en X"
 * de cada departamento: el plan quita "pais" a quien no lo pidio (asi se corrigen las instalaciones viejas).
 *
 * Con las notificaciones apagadas y sin tema guardado no se sabe que quedo suscrito: `limpiarSinTema` quita igual el
 * tema de la zona y "pais" (al apagar desde Cuenta, y una vez por instalacion al sincronizar: AjustesApp.paisLimpiado).
 */
object TemasPush {
    fun plan(deseo: DeseoPush, temaAnterior: String?, limpiarSinTema: Boolean = false): PlanTemas {
        if (!deseo.notificaciones) {
            // apagar: dejar el tema guardado y "pais" (una version anterior lo suscribia siempre); sin tema guardado, el
            // de la zona y "pais" si se pide limpiar (quitar un tema que no se tiene no hace nada)
            val quitar = when {
                temaAnterior != null -> listOf(temaAnterior, Departamentos.TEMA_PAIS).distinct()
                limpiarSinTema -> listOf(Departamentos.slugTema(deseo.zona), Departamentos.TEMA_PAIS).distinct()
                else -> emptyList()
            }
            return PlanTemas(emptyList(), quitar, null)
        }
        val tema = Departamentos.slugTema(deseo.zona)
        val quitar = buildList {
            if (temaAnterior != null && temaAnterior != tema) add(temaAnterior)
            if (!deseo.avisosPais) add(Departamentos.TEMA_PAIS)
        }
        val poner = buildList {
            add(tema)
            if (deseo.avisosPais) add(Departamentos.TEMA_PAIS)
        }
        return PlanTemas(poner, quitar.filter { it !in poner }.distinct(), tema)
    }
}

/** Las operaciones con FCM (PushSifec; en las pruebas, una falsa). */
interface OperacionesTemas {
    /**
     * Encola en orden las bajas y despues las altas, y espera a que FCM confirme todas. FCM guarda su cola en disco
     * y la manda al volver la conexion: sin red esto no termina (quien llama pone un plazo).
     */
    suspend fun aplicar(desuscribir: List<String>, suscribir: List<String>)
}

/** Donde se lee lo que la persona quiere y se guarda lo que quedo suscrito (Ajustes). */
interface AlmacenPush {
    suspend fun actual(): AjustesApp
    suspend fun guardarTemaZona(tema: String?)
    suspend fun guardarNotificaciones(valor: Boolean)
    /** FCM confirmo (o encolo) la baja de "pais": la limpieza de una sola vez ya se hizo (AjustesApp.paisLimpiado). */
    suspend fun guardarPaisLimpiado() {}
}

/** AlmacenPush sobre el DataStore de la app. */
class AlmacenPushAjustes(private val ajustes: Ajustes) : AlmacenPush {
    override suspend fun actual(): AjustesApp = ajustes.actual()
    override suspend fun guardarTemaZona(tema: String?) { ajustes.guardarTemaZona(tema) }
    override suspend fun guardarNotificaciones(valor: Boolean) { ajustes.guardarNotificaciones(valor) }
    override suspend fun guardarPaisLimpiado() { ajustes.guardarPaisLimpiado() }
}

sealed class ResultadoPush {
    /** FCM confirmo los cambios (o no habia nada que cambiar). */
    data class Listo(val plan: PlanTemas) : ResultadoPush()

    /** FCM no confirmo a tiempo (sin conexion): los cambios quedan en su cola y salen al volver la red. */
    data class Pendiente(val plan: PlanTemas) : ResultadoPush()

    /** Esta instalacion no tiene Firebase (se compilo sin google-services.json). */
    data object SinFirebase : ResultadoPush()

    /** FCM rechazo un cambio: la suscripcion guardada queda como estaba y se reintenta (Contenedor: con espera, y al volver al frente). */
    data class Fallo(val error: Throwable) : ResultadoPush()
}

/**
 * La unica puerta a las suscripciones de FCM: deja los temas como dice Ajustes (DeseoPush). La llaman SifecApp al
 * arrancar y cada vez que cambian las notificaciones, la zona efectiva o "avisos del pais" (las suscripciones son del
 * token: tras restaurar un respaldo o reinstalar, el interruptor guardado dice "si" pero el token nuevo no tiene
 * ningun tema), onNewToken (resincronizar), al volver la app al frente y Cuenta (cambiarNotificaciones). Un Mutex las
 * pone en fila: nunca dos planes a la vez sobre el mismo tema guardado. `estado` es el ultimo resultado (Cuenta avisa si
 * fue un Fallo) y `activando`, si hay un "prender" en curso (el interruptor dice "Activando…").
 */
class SuscripcionPush(
    private val almacen: AlmacenPush,
    private val temas: OperacionesTemas,
    private val disponible: () -> Boolean,
    private val esperaMaxMs: Long = ESPERA_MAX_MS,
) {
    companion object {
        const val ESPERA_MAX_MS = 20_000L

        /** Tras un Fallo, se reintenta a los 30 s, 2, 10, 30 y 60 min (mientras viva el proceso; luego, al volver al frente). */
        val REINTENTOS_MS: List<Long> = listOf(30_000L, 2 * 60_000L, 10 * 60_000L, 30 * 60_000L, 60 * 60_000L)
    }

    private val candado = Mutex()

    // lo ultimo aplicado en esta corrida del proceso (deseo + tema guardado) y su resultado: no se repite
    private var aplicado: Pair<DeseoPush, String?>? = null
    private var ultimo: ResultadoPush? = null

    // un plan que fallo pudo quedar a medias (un "prender" con el alta hecha y la baja de "pais" rechazada): sin tema
    // guardado, la proxima revision con las notificaciones apagadas quita igual la zona y "pais"
    private var limpiarTrasFallo = false

    private val _estado = MutableStateFlow<ResultadoPush?>(null)
    /** El ultimo resultado (null: aun ninguno en esta corrida). Un Fallo se queda hasta que un intento salga bien. */
    val estado: StateFlow<ResultadoPush?> = _estado

    private val activaciones = AtomicInteger(0)
    private val _activando = MutableStateFlow(false)
    /** Hay un "prender las notificaciones" en curso (esperando a FCM, hasta ESPERA_MAX_MS). */
    val activando: StateFlow<Boolean> = _activando

    /**
     * Deja FCM como dice Ajustes. Si ya se aplico lo mismo en esta corrida, no vuelve a FCM (devuelve el resultado
     * de entonces) salvo con `forzar` (token nuevo).
     */
    suspend fun sincronizar(forzar: Boolean = false): ResultadoPush = candado.withLock {
        if (!disponible()) return@withLock ResultadoPush.SinFirebase
        val r = try {
            val c = almacen.actual()
            val deseo = DeseoPush.de(c)
            val previo = ultimo
            if (!forzar && previo != null && aplicado == (deseo to c.temaZonaSuscrito)) return@withLock previo
            // sin tema guardado y con las notificaciones apagadas, una vez por instalacion (o tras un plan fallido) se quita
            // la zona y "pais" igual
            aplicar(deseo, c.temaZonaSuscrito, limpiarSinTema = !c.paisLimpiado || limpiarTrasFallo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorConsulta.registrar("push", e)
            ResultadoPush.Fallo(e)
        }
        _estado.value = r
        r
    }

    /**
     * Prender o apagar desde Cuenta. Apagar se guarda siempre (y FCM deja los temas cuando pueda; sin tema guardado,
     * el de la zona y "pais"); prender se guarda si FCM acepto o lo dejo en su cola, nunca si lo rechazo (el
     * interruptor no miente). Mientras se prende, `activando` es true.
     */
    suspend fun cambiarNotificaciones(activar: Boolean): ResultadoPush {
        if (activar) _activando.value = activaciones.incrementAndGet() > 0
        try {
            return candado.withLock {
                val r = try {
                    if (!activar) almacen.guardarNotificaciones(false)
                    if (!disponible()) return@withLock ResultadoPush.SinFirebase
                    val c = almacen.actual()
                    val r = aplicar(DeseoPush.de(c).copy(notificaciones = activar), c.temaZonaSuscrito, limpiarSinTema = true)
                    if (activar && r !is ResultadoPush.Fallo) almacen.guardarNotificaciones(true)
                    r
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ErrorConsulta.registrar("push", e)
                    ResultadoPush.Fallo(e)
                }
                _estado.value = r
                r
            }
        } finally {
            if (activar) _activando.value = activaciones.decrementAndGet() > 0
        }
    }

    /**
     * Tras un Fallo: vuelve a sincronizar despues de cada espera de `esperas` hasta que FCM confirme o deje el cambio en
     * su cola (un resultado que no sea Fallo). Devuelve el ultimo resultado (null sin esperas). Quien llama lo corre en
     * el alcance de la app (Contenedor) y lo cancela si otro intento sale bien.
     */
    suspend fun reintentar(esperas: List<Long> = REINTENTOS_MS): ResultadoPush? {
        var r: ResultadoPush? = null
        for (espera in esperas) {
            delay(espera)
            r = sincronizar()
            if (r !is ResultadoPush.Fallo) return r
        }
        return r
    }

    /** Token nuevo (onNewToken): lo aplicado en esta corrida ya no vale. */
    fun olvidar() {
        aplicado = null
        ultimo = null
    }

    private suspend fun aplicar(deseo: DeseoPush, temaAnterior: String?, limpiarSinTema: Boolean = false): ResultadoPush {
        val plan = TemasPush.plan(deseo, temaAnterior, limpiarSinTema)
        val r = try {
            val confirmado = plan.vacio || withTimeoutOrNull(esperaMaxMs) {
                temas.aplicar(plan.desuscribir, plan.suscribir)
                true
            } == true
            // confirmado o en la cola de FCM: el tema que queda es el del plan
            almacen.guardarTemaZona(plan.temaZona)
            if (Departamentos.TEMA_PAIS in plan.desuscribir) almacen.guardarPaisLimpiado()
            if (confirmado) ResultadoPush.Listo(plan) else ResultadoPush.Pendiente(plan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorConsulta.registrar("push", e)
            // FCM pudo quedar a medias (una baja hecha y un alta no): lo aplicado antes ya no vale, la proxima vez se aplica entero
            aplicado = null
            ultimo = null
            limpiarTrasFallo = true
            return ResultadoPush.Fallo(e)
        }
        limpiarTrasFallo = false
        aplicado = deseo to plan.temaZona
        ultimo = r
        return r
    }
}
