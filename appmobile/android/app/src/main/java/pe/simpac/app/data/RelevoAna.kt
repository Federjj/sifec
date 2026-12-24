package pe.simpac.app.data

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pe.simpac.app.dominio.EnvioAna
import pe.simpac.app.dominio.RelevoAna
import pe.simpac.app.dominio.ReporteAna
import pe.simpac.app.dominio.Tiempo

/**
 * El relevo comunitario de ANA en marcha (las reglas: dominio/RelevoAna.kt). Con la app abierta y en pantalla, lee el reporte
 * de ANA de hoy (y el de ayer, si toca) y se lo manda a SIFEC al abrir y despues cada hora. Con la app cerrada o en segundo
 * plano no hace nada.
 *
 * Nada de esto toca las pantallas: no las frena, no les cambia nada ni avisa. Cada pasada corre en `alcance`, el de la app: un
 * envio que ya empezo termina aunque la pantalla que lo pidio se cierre (o rote), y ningun error sale de aca, solo queda en el
 * registro de Android. Una sola pasada a la vez: dos pantallas no mandan dos veces.
 *
 *  - `compartir`: la opcion de Cuenta (AjustesApp.compartirAna); apagada, ni lee ni manda para el relevo.
 *  - `leer`: el reporte de una fecha recien leido de ANA o el que la pantalla leyo hace poco (Repositorio.reporteRelevo); null
 *    si no se pudo.
 *  - `mandar`: el envio, un solo intento (Repositorio.enviarRelevo).
 *  - `latidos`: los del servidor, para saber si ya tiene ANA directo al dia; null si no se pudieron leer.
 *  - `leerRegistro` y `guardarRegistro`: cuando se mando cada fecha, en disco.
 *
 * Nada de la persona pasa por aca: ni su zona, ni su ubicacion, ni un identificador del telefono.
 */
class EnvioRelevoAna(
    private val alcance: CoroutineScope,
    private val compartir: Flow<Boolean>,
    private val leer: suspend (LocalDate) -> ReporteAna?,
    private val mandar: suspend (String) -> String,
    private val latidos: suspend () -> List<Latido>?,
    private val leerRegistro: suspend () -> String?,
    private val guardarRegistro: suspend (String) -> Unit,
    private val version: String,
    private val reloj: () -> Long = System::currentTimeMillis,
) {
    companion object {
        private const val REGISTRO = "relevo_ana"

        /** Nunca se vuelve a mirar antes de esto: ni un error en las cuentas de la hora puede volver esto un bucle. */
        private const val ESPERA_MINIMA_MS = 60_000L

        fun de(repositorio: Repositorio, cache: CacheDisco, compartir: Flow<Boolean>, version: String, alcance: CoroutineScope) = EnvioRelevoAna(
            alcance = alcance,
            compartir = compartir,
            leer = repositorio::reporteRelevo,
            mandar = repositorio::enviarRelevo,
            latidos = { repositorio.latidos().dato },
            leerRegistro = { cache.leer(RelevoAna.CLAVE)?.first },
            guardarRegistro = { cache.guardar(RelevoAna.CLAVE, it) },
            version = version,
        )
    }

    /** Una pasada a la vez; con el se leen y se escriben los dos que siguen. */
    private val candado = Mutex()

    /** Los intentos de las ultimas horas; null: todavia no se leyeron del disco. */
    private var intentos: List<EnvioAna>? = null

    /** Cuando fallo la ultima lectura de ANA para el relevo: no se repite antes de RelevoAna.RELEE_MS. null si salio bien. */
    private var sinLeerEn: Long? = null

    /** Cuantas pantallas de la app estan a la vista (al rotar puede haber dos por un momento). */
    private val pantallas = AtomicInteger(0)
    @Volatile private var encendida = false

    /** Mientras `ciclo` este en pantalla (STARTED), corre mientrasEnPantalla; en segundo plano se detiene (MainActivity). */
    suspend fun seguir(ciclo: Lifecycle) = ciclo.repeatOnLifecycle(Lifecycle.State.STARTED) { mientrasEnPantalla() }

    /**
     * Una pasada al empezar y despues cuando toque, hasta que se cancele (la app deja de verse). Con la opcion apagada espera a
     * que se prenda. Nunca lanza, salvo la cancelacion.
     */
    suspend fun mientrasEnPantalla() {
        pantallas.incrementAndGet()
        try {
            compartir.distinctUntilChanged().collectLatest { si ->
                encendida = si
                while (si) delay(alcance.async { correr() }.await())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ErrorConsulta.registrar(REGISTRO, e)
        } finally {
            pantallas.decrementAndGet()
        }
    }

    /** Se puede leer y mandar: la app esta en pantalla y la opcion, encendida. Se mira antes de cada paso. */
    private fun puede(): Boolean = pantallas.get() > 0 && encendida

    /** Una pasada; devuelve cuanto esperar para la siguiente. Ningun error sale de aca. */
    private suspend fun correr(): Long = candado.withLock {
        val espera = try {
            pasada()
        } catch (e: Throwable) {
            if (e is CancellationException && !currentCoroutineContext().isActive) throw e
            ErrorConsulta.registrar(REGISTRO, e)
            RelevoAna.CADA_MS
        }
        espera.coerceIn(ESPERA_MINIMA_MS, RelevoAna.CADA_MS)
    }

    private suspend fun pasada(): Long {
        if (!puede()) return RelevoAna.CADA_MS
        val hoy = Tiempo.hoyPeru(reloj())
        val falta = maxOf(faltaParaHoy(hoy), faltaParaLeer())
        if (falta > 0) return falta
        if (RelevoAna.anaDirectaAlDia(latidosSinFallar(), reloj())) return RelevoAna.REVISA_MS
        if (!puede()) return RelevoAna.CADA_MS
        // sin poder leer el de hoy no se manda nada: no se sabe si viene vacio (y el de ayer iria sin el de hoy detras)
        val deHoy = leerReporte(hoy) ?: return RelevoAna.RELEE_MS
        val ayer = hoy.minusDays(1)
        if (puede() && RelevoAna.tocaAyer(registro(), ayer, hoyVacio = deHoy.crudas.isEmpty(), ahoraMs = reloj())) {
            leerReporte(ayer)?.let { enviar(it) }
        }
        enviar(deHoy)
        return faltaParaHoy(hoy)
    }

    private suspend fun faltaParaHoy(hoy: LocalDate): Long = RelevoAna.faltaParaHoy(registro(), hoy, reloj())

    private fun faltaParaLeer(): Long = sinLeerEn?.let { RelevoAna.RELEE_MS - (reloj() - it) }?.takeIf { it in 1..RelevoAna.RELEE_MS } ?: 0L

    private suspend fun latidosSinFallar(): List<Latido>? = try {
        latidos()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ErrorConsulta.registrar(REGISTRO, e)
        null
    }

    private suspend fun leerReporte(fecha: LocalDate): ReporteAna? {
        val r = try {
            leer(fecha)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorConsulta.registrar(REGISTRO, e)
            null
        }
        sinLeerEn = if (r == null) reloj() else null
        return r
    }

    /**
     * Manda un reporte si todavia se puede y cabe en la hora (RelevoAna.TOPE). El intento queda en disco antes de mandar: si
     * la app se cierra a la mitad, cuenta como uno que no llego y no se repite en esa hora.
     */
    private suspend fun enviar(reporte: ReporteAna) {
        val ahora = reloj()
        if (!puede() || RelevoAna.faltaPorTope(registro(), ahora) > 0) return
        val intento = EnvioAna(reporte.fecha.toString(), ahora, ok = false)
        val antes = registro()
        guardar(antes + intento)
        val aceptado = try {
            RelevoAna.aceptado(mandar(RelevoAna.cuerpo(reporte.fecha, reporte.crudas, version)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorConsulta.registrar(REGISTRO, e)
            false
        }
        if (aceptado) guardar(antes + intento.copy(ok = true))
    }

    private suspend fun registro(): List<EnvioAna> = intentos ?: RelevoAna.leerRegistro(leerRegistro(), reloj()).also { intentos = it }

    private suspend fun guardar(lista: List<EnvioAna>) {
        val vigentes = RelevoAna.vigentes(lista, reloj())
        intentos = vigentes
        guardarRegistro(RelevoAna.escribirRegistro(vigentes))
    }
}
