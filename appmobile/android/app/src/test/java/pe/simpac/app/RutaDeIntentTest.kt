package pe.simpac.app

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Cuando MainActivity sigue la ruta que trae el intent (la notificacion lleva a "/alertas"). */
class RutaDeIntentTest {
    @Test
    fun un_intent_nuevo_con_ruta_se_sigue() {
        assertEquals("/alertas", RutaDeIntent.aSeguir("/alertas", 0, restaurada = false))
        // otras banderas del intent de la notificacion no cambian nada
        assertEquals("/alertas", RutaDeIntent.aSeguir("/alertas", Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP, restaurada = false))
    }

    @Test
    fun al_recrearse_la_actividad_no_se_sigue() {
        assertNull(RutaDeIntent.aSeguir("/alertas", 0, restaurada = true))
    }

    @Test
    fun al_abrir_desde_recientes_no_se_repite_la_notificacion_vieja() {
        assertNull(RutaDeIntent.aSeguir("/alertas", Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY, restaurada = false))
        assertNull(RutaDeIntent.aSeguir("/alertas", Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK, restaurada = false))
    }

    @Test
    fun sin_ruta_no_hay_nada_que_seguir() {
        assertNull(RutaDeIntent.aSeguir(null, 0, restaurada = false))
        assertNull(RutaDeIntent.aSeguir("", 0, restaurada = false))
        assertNull(RutaDeIntent.aSeguir("   ", 0, restaurada = false))
    }
}
