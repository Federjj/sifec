package pe.simpac.app

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.ErrorConsulta

/** La pantalla dice que paso y que hacer, nunca el host, el codigo HTTP ni el nombre de una clase. */
class ErrorConsultaTest {
    @Test
    fun cada_motivo_tiene_su_frase_y_su_consejo() {
        val sinRed = ErrorConsulta.sinConexion(UnknownHostException("xyz.supabase.co"), "GET xyz.supabase.co/rest/v1/alerta_actual")
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, sinRed.motivo)
        assertTrue(sinRed.esDeRed)
        assertTrue(sinRed.reintentable)
        assertEquals("No se pudo conectar. Revisa tu conexión e inténtalo de nuevo.", ErrorConsulta.paraPersona(sinRed))
        assertEquals("No se pudieron leer las alertas. Revisa tu conexión e inténtalo de nuevo.", ErrorConsulta.paraPersona(sinRed, "No se pudieron leer las alertas"))

        val tiempo = ErrorConsulta.sinConexion(SocketTimeoutException("timeout"))
        assertEquals(ErrorConsulta.Motivo.TIEMPO, tiempo.motivo)
        assertTrue(tiempo.esDeRed)
        assertFalse(tiempo.reintentable)   // otra espera igual de larga antes de mostrar la copia
        assertEquals("La conexión tardó demasiado. Revisa tu conexión e inténtalo de nuevo.", ErrorConsulta.paraPersona(tiempo))

        val caido = ErrorConsulta.porCodigo(503, "GET host/rest/v1/x -> 503")
        assertEquals(ErrorConsulta.Motivo.SERVIDOR, caido.motivo)
        assertFalse(caido.esDeRed)
        assertTrue(caido.reintentable)
        assertEquals("El servicio no está disponible ahora. Inténtalo de nuevo en un momento.", ErrorConsulta.paraPersona(caido))

        val rechazada = ErrorConsulta.porCodigo(404, "GET host/rest/v1/x -> 404")
        assertEquals(ErrorConsulta.Motivo.RECHAZADA, rechazada.motivo)
        assertFalse(rechazada.reintentable)
        assertEquals("No se pudo leer el pronóstico. Si sigue pasando, actualiza la app.", ErrorConsulta.paraPersona(rechazada, "No se pudo leer el pronóstico."))

        val ilegible = ErrorConsulta.respuestaIlegible(IllegalArgumentException("Unexpected JSON token at offset 0"), "alertas: SerializationException")
        assertEquals("No se pudo leer la respuesta. Si sigue pasando, actualiza la app.", ErrorConsulta.paraPersona(ilegible))
        assertEquals(ErrorConsulta.SIN_CONFIGURAR, ErrorConsulta.paraPersona(ErrorConsulta.sinConfigurar("falta la llave")))

        for (e in listOf(sinRed, tiempo, caido, rechazada, ilegible)) {
            val texto = ErrorConsulta.paraPersona(e, "No se pudo leer SIFEC.")
            val mensaje = e.message ?: ""
            for (prohibido in listOf("supabase", "503", "404", "Exception", "GET", "rest/v1")) {
                assertFalse("$texto | $prohibido", texto.contains(prohibido))
                assertFalse("$mensaje | $prohibido", mensaje.contains(prohibido))
            }
        }
    }

    @Test
    fun una_frase_de_comunidad_se_dice_tal_cual_y_otra_excepcion_no_muestra_su_mensaje() {
        assertEquals("La foto pesa demasiado (máximo 3 MB).", ErrorConsulta.paraPersona(ErrorConsulta("La foto pesa demasiado (máximo 3 MB).")))
        assertEquals("No se pudo enviar el reporte. Ya votaste este reporte.", ErrorConsulta.paraPersona(ErrorConsulta("ya votaste este reporte"), "No se pudo enviar el reporte"))
        assertEquals("No se pudieron leer los datos. Inténtalo de nuevo en un momento.", ErrorConsulta.paraPersona(IllegalStateException("NullPointerException at x.y.z")))
        assertEquals("No se pudo conectar. Revisa tu conexión e inténtalo de nuevo.", ErrorConsulta.paraPersona(IOException("unexpected end of stream on https://x")))
        // el constructor de siempre: con un IOException de causa es un fallo de red (TransporteOkHttp)
        assertEquals(ErrorConsulta.Motivo.SIN_CONEXION, ErrorConsulta("Sin conexión", IOException("x")).motivo)
        assertEquals(ErrorConsulta.Motivo.OTRO, ErrorConsulta("Sin conexión").motivo)
        assertTrue(ErrorConsulta.esDeRed(IOException("x")))
        assertFalse(ErrorConsulta.esDeRed(ErrorConsulta.porCodigo(500)))
        assertFalse(ErrorConsulta.esDeRed(null))
        assertFalse(ErrorConsulta.esDeRed(IllegalStateException()))
    }

    @Test
    fun registrar_no_falla_sin_android() {
        // en las pruebas JVM android.util.Log no existe: el registro se ignora y no rompe la consulta
        ErrorConsulta.registrar("alertas", ErrorConsulta.porCodigo(500, "GET x -> 500"))
        ErrorConsulta.registrar("alertas", IllegalStateException("x"))
    }
}
