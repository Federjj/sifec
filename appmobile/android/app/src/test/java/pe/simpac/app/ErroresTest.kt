package pe.simpac.app

import java.io.IOException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.TransporteOkHttp
import pe.simpac.app.dominio.Comunidad
import pe.simpac.app.ui.componentes.Errores

/**
 * Las frases de error de las pantallas (ui/componentes/Errores.kt): dicen que no se pudo y que hacer, sin
 * repetir la base ni dejar pasar el mensaje crudo de la excepcion entre parentesis.
 */
class ErroresTest {
    @Test
    fun una_frase_de_comunidad_o_auth_se_dice_tal_cual_sin_la_base_delante() {
        val propio = ErrorConsulta("No puedes votar tu propio reporte.")
        assertEquals("No puedes votar tu propio reporte.", Errores.frase(propio, "No se pudo votar"))

        val generica = ErrorConsulta("No se pudo votar. Inténtalo de nuevo en un momento.")
        val frase = Errores.frase(generica, "No se pudo votar")
        assertEquals("No se pudo votar. Inténtalo de nuevo en un momento.", frase)
        assertFalse("la base no se repite: $frase", frase.contains("No se pudo votar. No se pudo votar"))

        assertEquals(Comunidad.SESION_VENCIDA, Errores.frase(ErrorConsulta(Comunidad.SESION_VENCIDA), "No se pudo enviar el reporte"))
    }

    @Test
    fun un_otro_sin_frase_usa_la_base_y_el_consejo() {
        assertEquals("No se pudo votar. Inténtalo de nuevo en un momento.", Errores.frase(ErrorConsulta(""), "No se pudo votar"))
        assertEquals("No se pudo votar. Inténtalo de nuevo en un momento.", Errores.frase(ErrorConsulta("   "), "No se pudo votar"))
    }

    @Test
    fun sin_red_dice_la_base_y_revisar_la_conexion() {
        // asi falla el transporte de Comunidad y Auth sin red: ErrorConsulta(SIN_RED, IOException) es SIN_CONEXION
        val transporte = ErrorConsulta(TransporteOkHttp.SIN_RED, IOException("Unable to resolve host"))
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, transporte.motivo)
        assertEquals("No se pudo votar. Revisa tu conexión e inténtalo de nuevo.", Errores.frase(transporte, "No se pudo votar"))

        val lectura = ErrorConsulta.sinConexion(UnknownHostException("xyz.supabase.co"), "GET xyz.supabase.co/rest/v1/reporte")
        assertEquals(
            "No se pudieron cargar los reportes. Revisa tu conexión e inténtalo de nuevo.",
            Errores.frase(lectura, "No se pudieron cargar los reportes"),
        )
    }

    @Test
    fun cada_motivo_trae_su_consejo() {
        assertEquals(
            "No se pudieron leer los puntos. Inténtalo de nuevo en un momento.",
            Errores.frase(ErrorConsulta.porCodigo(503), "No se pudieron leer los puntos"),
        )
        assertEquals(
            "No se pudieron leer los puntos. Si sigue pasando, actualiza la app.",
            Errores.frase(ErrorConsulta.porCodigo(404), "No se pudieron leer los puntos"),
        )
        assertEquals(
            "No se pudieron leer los puntos. Si sigue pasando, actualiza la app.",
            Errores.frase(ErrorConsulta.respuestaIlegible(IllegalStateException("Unexpected JSON")), "No se pudieron leer los puntos"),
        )
        assertEquals(
            "No se pudieron cargar los reportes. Esta instalación no tiene configurada la conexión con SIFEC.",
            Errores.frase(ErrorConsulta.sinConfigurar("sin SUPABASE_URL"), "No se pudieron cargar los reportes"),
        )
    }

    @Test
    fun el_mensaje_crudo_de_otra_excepcion_nunca_llega_a_la_pantalla() {
        val cruda = RuntimeException("HTTP 500 https://xyz.supabase.co/rest/v1/perfil?id=eq.1234 java.lang.IllegalStateException")
        val frase = Errores.frase(cruda, "No se pudo leer tu perfil")
        assertEquals("No se pudo leer tu perfil. Inténtalo de nuevo en un momento.", frase)
        for (pedazo in listOf("supabase", "500", "Exception", "(", ")")) assertFalse("no debe decir '$pedazo': $frase", frase.contains(pedazo))
    }

    @Test
    fun sin_excepcion_la_base_y_un_momento() {
        assertEquals("No se pudo entrar. Inténtalo de nuevo en un momento.", Errores.frase(null, "No se pudo entrar"))
    }

    @Test
    fun con_datos_de_antes_en_pantalla_se_dice_que_es_lo_ultimo_leido() {
        val frase = Errores.conLoUltimo(Errores.frase(ErrorConsulta.porCodigo(502), "No se pudo actualizar la lista"))
        assertEquals("No se pudo actualizar la lista. Inténtalo de nuevo en un momento. Se muestra lo último leído.", frase)
        assertEquals("Algo. Se muestra lo último leído.", Errores.conLoUltimo("  Algo.  "))
    }

    @Test
    fun la_copia_guardada_no_dice_sin_conexion_y_da_la_fecha() {
        // 20-10-2026 14:05 en Lima (19:05 UTC)
        val texto = Errores.copiaGuardada(1_792_523_100_000L)
        assertEquals("No se pudo actualizar: se muestra lo guardado el 20 oct, 14:05.", texto)
        assertFalse(texto.contains("Sin conexión"))
        assertEquals("No se pudo actualizar: se muestra lo último guardado.", Errores.copiaGuardada(null))
    }

    @Test
    fun ninguna_frase_lleva_parentesis_ni_doble_punto() {
        val casos = listOf(
            ErrorConsulta("No puedes votar tu propio reporte."),
            ErrorConsulta(TransporteOkHttp.SIN_RED, IOException("x")),
            ErrorConsulta.porCodigo(500),
            ErrorConsulta.porCodigo(400),
            ErrorConsulta.sinConfigurar(),
            IllegalArgumentException("boom"),
            null,
        )
        for (e in casos) {
            val frase = Errores.frase(e, "No se pudo publicar el comentario")
            assertFalse("sin parentesis: $frase", frase.contains("("))
            assertFalse("sin doble punto: $frase", frase.contains(".."))
            assertTrue("termina en punto: $frase", frase.endsWith("."))
        }
    }
}
