package pe.simpac.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Comunidad
import pe.simpac.app.ui.comunidad.tintaSobre

/** La marca de cada tipo de reporte (glifo, check) se distingue de su disco: al menos 3:1 (WCAG 1.4.11). */
class TintaGlifoTest {
    private fun contraste(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test
    fun cada_tipo_pasa_tres_a_uno() {
        for (t in Comunidad.TIPOS) {
            val fondo = Color(t.color)
            val c = contraste(tintaSobre(fondo), fondo)
            assertTrue("${t.id}: contraste ${"%.2f".format(c)}", c >= 3.0)
        }
    }

    @Test
    fun los_discos_oscuros_siguen_con_blanco_como_en_la_web() {
        for (id in listOf("inundacion", "huayco", "via_bloqueada", "accidente", "otro")) {
            assertEquals(id, Color.White, tintaSobre(Color(Comunidad.tipo(id).color)))
        }
        for (id in listOf("atasco", "lluvia_intensa", "bache")) {
            assertTrue(id, tintaSobre(Color(Comunidad.tipo(id).color)) != Color.White)
        }
    }
}
