package pe.simpac.app

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.ui.mapa.PedidoMarcado
import pe.simpac.app.ui.mapa.Sondeo

/**
 * Los sondeos del mapa (nowcasting cada 2 min, satelite cada 30 min) solo corren con el mapa a la vista
 * (android14), y los pedidos por rio que fallan o se cancelan se vuelven a pedir (android12).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SondeoTest {
    private val CADA = 120_000L

    @Test
    fun cuanto_falta_para_la_proxima_consulta() {
        assertEquals(0L, Sondeo.espera(null, 5_000L, CADA))           // nunca se consulto: enseguida
        assertEquals(90_000L, Sondeo.espera(0L, 30_000L, CADA))
        assertEquals(0L, Sondeo.espera(0L, 500_000L, CADA))            // ya paso el plazo
        assertEquals(CADA, Sondeo.espera(10_000L, 0L, CADA))           // reloj hacia atras: como mucho un plazo
    }

    @Test
    fun con_el_mapa_oculto_no_consulta_y_al_volver_consulta_si_ya_toca() = runTest {
        val visible = MutableStateFlow(true)
        val consultas = mutableListOf<Long>()
        backgroundScope.launch { Sondeo.repetir(visible, CADA, { currentTime }) { consultas += currentTime } }
        runCurrent()
        assertEquals(listOf(0L), consultas)                          // enseguida
        advanceTimeBy(CADA); runCurrent()
        assertEquals(listOf(0L, CADA), consultas)                    // cada 2 min

        visible.value = false; runCurrent()                          // otra pestana o la app al fondo
        advanceTimeBy(10 * 60_000L); runCurrent()
        assertEquals(2, consultas.size)                              // 10 min sin una sola consulta

        visible.value = true; runCurrent()
        assertEquals(720_000L, consultas.last())                     // ya paso el plazo: consulta al volver
        assertEquals(3, consultas.size)

        // vuelve antes del plazo: no consulta enseguida, espera lo que falta
        advanceTimeBy(30_000L); runCurrent()
        visible.value = false; runCurrent()
        advanceTimeBy(10_000L); runCurrent()
        visible.value = true; runCurrent()
        assertEquals(3, consultas.size)
        advanceTimeBy(79_999L); runCurrent()
        assertEquals(3, consultas.size)
        advanceTimeBy(1L); runCurrent()
        assertEquals(listOf(0L, CADA, 720_000L, 840_000L), consultas)
    }

    @Test
    fun oculto_desde_el_principio_no_consulta_hasta_que_se_ve() = runTest {
        val visible = MutableStateFlow(false)
        var consultas = 0
        backgroundScope.launch { Sondeo.repetir(visible, CADA, { currentTime }) { consultas++ } }
        advanceTimeBy(5 * CADA); runCurrent()
        assertEquals(0, consultas)
        visible.value = true; runCurrent()
        assertEquals(1, consultas)
    }

    @Test
    fun un_pedido_que_falla_o_se_cancela_desmarca_sus_ids() = runTest {
        val marcas = mutableSetOf("ya")
        // bien: quedan marcados y no se vuelven a pedir
        assertEquals(3, PedidoMarcado.correr(marcas, listOf("a", "b")) { 3 })
        assertEquals(setOf("ya", "a", "b"), marcas)

        // falla: se desmarcan para volver a pedirlos y se avisa la causa
        var causa: Exception? = null
        val r = PedidoMarcado.correr(marcas, listOf("c"), alFallar = { causa = it }) {
            if (marcas.contains("c")) throw IllegalStateException("sin red")
            0
        }
        assertNull(r)
        assertEquals("sin red", causa?.message)
        assertEquals(setOf("ya", "a", "b"), marcas)

        // cancelado mientras se procesa (un movimiento nuevo del mapa): se desmarcan, sin aviso, y la cancelacion sigue
        var avisos = 0
        val trabajo = launch { PedidoMarcado.correr(marcas, listOf("d", "e"), alFallar = { avisos++ }) { awaitCancellation() } }
        runCurrent()
        assertTrue(marcas.containsAll(listOf("d", "e")))
        trabajo.cancel()
        runCurrent()
        assertTrue(trabajo.isCancelled)
        assertFalse(marcas.contains("d") || marcas.contains("e"))
        assertEquals(0, avisos)
        assertEquals(setOf("ya", "a", "b"), marcas)
    }
}
