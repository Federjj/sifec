package pe.simpac.app.ui.mapa

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

/**
 * Las decisiones del cableado del mapa (MapaViewModel), sacadas a funciones puras: si al volver se rearma lo ya leido con
 * la hora de ahora (debeRearmarAlVolver), en que orden se avisa que el mapa se ve (avisarVisible, con el sondeo de las capas
 * base corriendo como en viewModelScope, sin esperar al despachador), que lo rearmado no pise una carga que empezo a
 * aplicarse mientras se armaba (armarEnSuTurno, con turnoAplicar) y el indicador de carga de cada capa (conCarga).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CableadoMapaTest {
    /** MapaViewModel.RECARGA_CADA_MS: las capas base se vuelven a armar cada 5 min con el mapa a la vista. */
    private val CADA = 5 * 60_000L
    private val MIN = 60_000L

    @Test
    fun al_volver_se_rearma_solo_con_una_carga_vieja_del_departamento_que_se_ve() {
        val t0 = 1_766_100_000_000L
        assertTrue(debeRearmarAlVolver(t0 + CADA, t0, false, "Lima", "Lima", CADA))
        assertTrue(debeRearmarAlVolver(t0 + 3 * CADA, t0, false, "Lima", "Lima", CADA))
        // de hace menos de 5 min: lo que se ve sigue valiendo
        assertFalse(debeRearmarAlVolver(t0 + CADA - 1, t0, false, "Lima", "Lima", CADA))
        // sin ninguna carga, con una carga completa en curso (trae la hora nueva) o con otra zona elegida: no
        assertFalse(debeRearmarAlVolver(t0 + 3 * CADA, null, false, "Lima", "Lima", CADA))
        assertFalse(debeRearmarAlVolver(t0 + 3 * CADA, t0, true, "Lima", "Lima", CADA))
        assertFalse(debeRearmarAlVolver(t0 + 3 * CADA, t0, false, "Cusco", "Lima", CADA))
    }

    @Test
    fun al_volver_se_decide_con_la_carga_de_antes_del_refresco_que_lanza_el_sondeo() = runTest {
        val visible = MutableStateFlow(true)
        var cargadoEn: Long? = currentTime   // la carga completa al abrir el mapa
        val refrescos = mutableListOf<Long>()
        // el sondeo de las capas base, como en viewModelScope (Main.immediate): reanuda dentro de quien cambia `visible`
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            Sondeo.repetir(visible, CADA, { currentTime }, ultimaFuera = { cargadoEn }) {
                cargadoEn = currentTime
                refrescos += currentTime
            }
        }
        runCurrent()
        assertEquals(emptyList<Long>(), refrescos)
        // se oculta al minuto (otra pestana): ni rearma ni refresca
        advanceTimeBy(MIN)
        val rearmes = mutableListOf<Boolean>()
        avisarVisible(visible, false) { rearmes += true }
        assertEquals(emptyList<Boolean>(), rearmes)
        // vuelve a los 20 min: la decision se toma con la carga de hace 20 min (rearma con la hora de ahora) y despues el
        // sondeo refresca enseguida, dentro de la misma llamada
        advanceTimeBy(19 * MIN)
        val alVolver = currentTime
        avisarVisible(visible, true) {
            // todavia oculto para el sondeo: su refresco no corrio
            assertFalse(visible.value)
            assertEquals(emptyList<Long>(), refrescos)
            rearmes += debeRearmarAlVolver(currentTime, cargadoEn, false, "Lima", "Lima", CADA)
        }
        runCurrent()
        assertEquals(listOf(true), rearmes)
        assertEquals(listOf(alVolver), refrescos)
        assertEquals(alVolver, cargadoEn)
        // ya visible: avisar otra vez no vuelve a rearmar
        avisarVisible(visible, true) { rearmes += true }
        assertEquals(listOf(true), rearmes)
        // al reves (avisar al sondeo antes de decidir), el refresco ya cambio la hora de la carga y no se rearmaba: el
        // estado de hace horas quedaba a la vista hasta que llegara el refresco
        avisarVisible(visible, false) {}
        runCurrent()
        advanceTimeBy(20 * MIN)
        visible.value = true
        runCurrent()
        assertEquals(currentTime, refrescos.last())
        assertFalse(debeRearmarAlVolver(currentTime, cargadoEn, false, "Lima", "Lima", CADA))
    }

    /** Un despachador que cuenta lo que se le manda a hacer: lo que se arma fuera del hilo que lo pide. */
    private class Contado(private val base: CoroutineDispatcher) : CoroutineDispatcher() {
        var veces = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            veces++
            base.dispatch(context, block)
        }
    }

    @Test
    fun lo_rearmado_al_volver_no_pisa_una_carga_que_empezo_a_aplicarse_mientras_tanto() = runTest {
        // MapaViewModel.turnoAplicar: sube al empezar cada aplicar
        var turnoAplicar = 3
        val calculo = Contado(StandardTestDispatcher(testScheduler))
        val aplicados = mutableListOf<String>()
        // nadie aplico otra carga mientras se armaba: se aplica, armado fuera del hilo que lo pide
        armarEnSuTurno(turnoAplicar, { turnoAplicar }, calculo, { "rearmado" }) { aplicados += it }
        assertEquals(listOf("rearmado"), aplicados)
        assertEquals(1, calculo.veces)
        // una carga (el refresco del sondeo, otra zona) empezo a aplicarse mientras se armaba: manda esa
        armarEnSuTurno(turnoAplicar, { turnoAplicar }, calculo, { turnoAplicar++; "viejo" }) { aplicados += it }
        assertEquals(listOf("rearmado"), aplicados)
        // pedido con el turno de ahora, si
        armarEnSuTurno(turnoAplicar, { turnoAplicar }, calculo, { "nuevo" }) { aplicados += it }
        assertEquals(listOf("rearmado", "nuevo"), aplicados)
    }

    @Test
    fun el_indicador_de_una_capa_sigue_mientras_le_quede_un_pedido() {
        // un pedido de zonas se reemplaza por otro (el mapa se movio): el viejo llega a su finally despues de empezar el nuevo
        var c = conCarga(emptyMap(), Capa.ZONAS, true)
        c = conCarga(c, Capa.ZONAS, true)
        c = conCarga(c, Capa.ZONAS, false)
        // antes el indicador se apagaba aqui, con el nuevo todavia en camino
        assertEquals(setOf(Capa.ZONAS), c.keys)
        c = conCarga(c, Capa.RIOS, true)
        c = conCarga(c, Capa.ZONAS, false)
        assertEquals(setOf(Capa.RIOS), c.keys)
        c = conCarga(c, Capa.RIOS, false)
        assertEquals(emptyMap<Capa, Int>(), c)
        // un final de mas no deja la capa en negativo: el proximo pedido vuelve a prenderla
        c = conCarga(c, Capa.ZONAS, false)
        assertEquals(emptyMap<Capa, Int>(), c)
        assertEquals(setOf(Capa.ZONAS), conCarga(c, Capa.ZONAS, true).keys)
    }
}
