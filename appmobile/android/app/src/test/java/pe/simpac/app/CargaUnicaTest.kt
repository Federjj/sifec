package pe.simpac.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.ui.CargaUnica

/**
 * El mecanismo de "una sola carga viva" (ui/CargaUnica.kt y la revision `ensureActive()` antes de escribir)
 * con el caso real de Inicio: una recarga por GPS que espera la posicion y, mientras tanto, la persona elige
 * Lima a mano. Las cargas son dobles locales con tiempos del mismo orden (13 s: la espera de Ubicacion.actual;
 * paraZona puede llegar a ~22 s) y la misma forma de fallar, no los ViewModel (piden Application, DataStore y
 * el GPS del telefono). El cableado de los ViewModel no tiene prueba JVM: los pasos a mano en el emulador estan
 * en appmobile/README.md "Zona elegida y cargas". Con tiempo virtual (kotlinx-coroutines-test): los segundos no
 * se esperan de verdad. Los dos casos principales (la recarga por GPS lenta y la cancelacion atrapada) van con
 * su control, que muestra lo que pasaba antes. Al final, cuando Inicio debe pedir la recarga a mano.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CargaUnicaTest {

    /** Recarga por GPS: espera 13 s una posicion nueva que no llega (cancelable, como Ubicacion) y escribe su zona. */
    private suspend fun recargaPorGps(pantalla: MutableList<String>) {
        delay(13_000)
        currentCoroutineContext().ensureActive()
        pantalla += "Cajamarca (por GPS)"
    }

    /** Lima elegida a mano: sin GPS, solo la consulta (1 s). */
    private suspend fun cargaDeLima(pantalla: MutableList<String>) {
        delay(1_000)
        currentCoroutineContext().ensureActive()
        pantalla += "Lima"
    }

    @Test
    fun la_eleccion_a_mano_queda_aunque_la_recarga_por_gps_termine_despues() = runTest {
        val carga = CargaUnica(this)
        val pantalla = mutableListOf<String>()
        val porGps = carga.lanzar { recargaPorGps(pantalla) }
        advanceTimeBy(3_000)                       // a los 3 s elige Lima
        carga.lanzar { cargaDeLima(pantalla) }
        advanceUntilIdle()
        assertEquals(listOf("Lima"), pantalla)
        assertTrue(porGps.isCancelled)
    }

    @Test
    fun control_sin_carga_unica_la_recarga_por_gps_pisaba_a_lima() = runTest {
        // lo que hacian InicioViewModel.cargar() y AcudirViewModel.cargar(): un launch nuevo por carga, sin cancelar
        val pantalla = mutableListOf<String>()
        launch { recargaPorGps(pantalla) }
        advanceTimeBy(3_000)
        launch { cargaDeLima(pantalla) }
        advanceUntilIdle()
        assertEquals(listOf("Lima", "Cajamarca (por GPS)"), pantalla)   // lo ultimo en pantalla: la zona del GPS
    }

    /**
     * Como `Repositorio.departamentoDe` antes del arreglo: la llamada HTTP corre bloqueante dentro de
     * withContext(IO) (cancelar no la corta, 10 s) y al volver la cancelacion salta; el catch (Exception) la
     * convertia en "la capital mas cercana" y la carga seguia como si nada.
     */
    private suspend fun departamentoQueAtrapaLaCancelacion(): String = try {
        withContext(NonCancellable) { delay(10_000) }
        currentCoroutineContext().ensureActive()            // lo que hace withContext(IO) al volver si la carga fue cancelada
        "Cajamarca"
    } catch (_: Exception) {
        "capital mas cercana"
    }

    @Test
    fun una_carga_reemplazada_que_atrapa_la_cancelacion_no_escribe_si_revisa_antes() = runTest {
        val carga = CargaUnica(this)
        val pantalla = mutableListOf<String>()
        carga.lanzar {
            val departamento = departamentoQueAtrapaLaCancelacion()
            ensureActive()                         // lo que hacen ahora Inicio, Acudir, Comunidad y el Mapa antes de escribir
            pantalla += departamento
        }
        advanceTimeBy(2_000)
        carga.lanzar { cargaDeLima(pantalla) }
        advanceUntilIdle()
        assertEquals(listOf("Lima"), pantalla)
    }

    @Test
    fun control_sin_revisar_la_carga_reemplazada_escribia_despues_de_lima() = runTest {
        // cancelar solo no alcanza: la cancelacion atrapada deja seguir a la carga vieja hasta su escritura,
        // que llega cuando termina la llamada HTTP (a los 10 s), despues de la de Lima (era el centro viejo del Mapa)
        val carga = CargaUnica(this)
        val pantalla = mutableListOf<String>()
        carga.lanzar { pantalla += departamentoQueAtrapaLaCancelacion() }
        advanceTimeBy(2_000)
        carga.lanzar { cargaDeLima(pantalla) }
        advanceUntilIdle()
        assertEquals(listOf("Lima", "capital mas cercana"), pantalla)
    }

    @Test
    fun la_carga_reemplazada_sale_de_su_espera_al_empezar_la_nueva() = runTest {
        // Lo que se prueba: la espera de la carga vieja se corta (corre su finally) en cuanto empieza la nueva,
        // sin esperar a que termine sola. Que eso apague el pedido al telefono depende de Ubicacion (await con
        // su CancellationTokenSource, removeUpdates al cerrar el flujo), que no se prueba aqui.
        val carga = CargaUnica(this)
        var soltada = false
        carga.lanzar {
            try { awaitCancellation() } finally { soltada = true }
        }
        runCurrent()
        carga.lanzar { }
        runCurrent()
        assertTrue(soltada)
    }

    @Test
    fun lanzar_varias_veces_seguidas_deja_solo_la_ultima() = runTest {
        // dos elecciones rapidas (Piura y enseguida Lima) mientras la primera recarga sigue esperando
        val carga = CargaUnica(this)
        val pantalla = mutableListOf<String>()
        val trabajos = listOf("Cajamarca", "Piura", "Lima").map { zona ->
            carga.lanzar { delay(1_000); ensureActive(); pantalla += zona }.also { runCurrent() }
        }
        advanceUntilIdle()
        assertEquals(listOf("Lima"), pantalla)
        assertTrue(trabajos[0].isCancelled && trabajos[1].isCancelled)
    }

    // ---- cuando Inicio debe pedir la recarga a mano (AjustesApp.yaEsLaZona / yaDecidioGps) ----

    @Test
    fun yaEsLaZona_es_falso_con_otro_departamento_o_con_gps() {
        val porGps = AjustesApp(departamento = "Cajamarca", usarGps = true, gpsExplicado = true)
        assertFalse(porGps.yaEsLaZona("Lima"))
        assertFalse(porGps.yaEsLaZona("Cajamarca"))   // el mismo departamento pero con GPS: elegirlo apaga el GPS
        val aMano = AjustesApp(departamento = "Cajamarca", usarGps = false, gpsExplicado = true)
        assertFalse(aMano.yaEsLaZona("Lima"))
        assertTrue(aMano.yaEsLaZona("Cajamarca"))
    }

    @Test
    fun yaDecidioGps_es_falso_en_la_primera_apertura_y_al_cambiar_de_decision() {
        val primeraVez = AjustesApp(gpsExplicado = false)
        assertFalse(primeraVez.yaDecidioGps(true))
        assertFalse(primeraVez.yaDecidioGps(false))
        val conGps = AjustesApp(usarGps = true, gpsExplicado = true)
        assertTrue(conGps.yaDecidioGps(true))
        assertFalse(conGps.yaDecidioGps(false))
    }

    // Cada caso posible: el predicado dice "recarga a mano" justo cuando lo que escribe Ajustes deja igual lo que
    // sigue Inicio (zonaYDecision, el mismo valor que InicioViewModel pasa por distinctUntilChanged)

    private val departamentos = listOf("Cajamarca", "Lima")
    private val bools = listOf(false, true)
    private val todos = departamentos.flatMap { d -> bools.flatMap { gps -> bools.map { exp -> AjustesApp(departamento = d, usarGps = gps, gpsExplicado = exp) } } }

    @Test
    fun yaEsLaZona_coincide_con_que_guardarZona_no_cambie_lo_que_sigue_inicio() {
        for (antes in todos) for (nuevo in departamentos) {
            val despues = antes.copy(departamento = nuevo, usarGps = false)   // lo que escribe Ajustes.guardarZona
            assertEquals("$antes -> $nuevo", antes.zonaYDecision == despues.zonaYDecision, antes.yaEsLaZona(nuevo))
        }
    }

    @Test
    fun yaDecidioGps_coincide_con_que_guardarDecisionGps_no_cambie_lo_que_sigue_inicio() {
        for (antes in todos) for (usar in bools) {
            val despues = antes.copy(gpsExplicado = true, usarGps = usar)     // lo que escribe Ajustes.guardarDecisionGps
            assertEquals("$antes -> usar=$usar", antes.zonaYDecision == despues.zonaYDecision, antes.yaDecidioGps(usar))
        }
    }
}
