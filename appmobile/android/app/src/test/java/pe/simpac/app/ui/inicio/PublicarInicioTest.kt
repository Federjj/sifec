package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo

/** Lo que queda en pantalla al terminar una carga (InicioViewModel.publicar) y cada consulta como dato (consulta). */
class PublicarInicioTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val GUARDADO = Tiempo.parsearMs("2026-12-18T14:05:00-05:00")!!
    private val CON_DATOS = EstadoInicio(cargando = true, departamento = "Cajamarca", nivel = Nivel.AVISO, alertasLeidas = true)
    private val FALLO = EstadoInicio(cargando = false, departamento = "Cajamarca", error = "No se pudieron leer las alertas ni el resumen de Cajamarca. Revisa tu conexión e inténtalo de nuevo.")

    @Test
    fun volver_a_inicio_o_a_la_red_recarga_con_la_carga_vieja_o_sin_red() {
        // como la web (useZonaAhora.js CADA_MS): 5 min, no 15
        val cinco = InicioViewModel.RECARGA_VIVA_MS
        assertEquals(5 * 60_000L, cinco)
        // la primera carga sigue en curso: nada
        assertFalse(InicioViewModel.debeRecargar(0L, ultimaSinRed = true, porRed = true, ahoraMs = AHORA))
        // al volver a Inicio: solo con la ultima carga de hace 5 min o mas
        assertFalse(InicioViewModel.debeRecargar(AHORA - cinco + 1, ultimaSinRed = false, porRed = false, ahoraMs = AHORA))
        assertTrue(InicioViewModel.debeRecargar(AHORA - cinco, ultimaSinRed = false, porRed = false, ahoraMs = AHORA))
        // aunque la ultima no pudo leer de la red, volver a la pantalla no basta
        assertFalse(InicioViewModel.debeRecargar(AHORA - 60_000, ultimaSinRed = true, porRed = false, ahoraMs = AHORA))
        // la red vuelve: si la ultima no pudo leer de la red, enseguida; si leyo, a los 5 min
        assertTrue(InicioViewModel.debeRecargar(AHORA - 60_000, ultimaSinRed = true, porRed = true, ahoraMs = AHORA))
        assertFalse(InicioViewModel.debeRecargar(AHORA - 60_000, ultimaSinRed = false, porRed = true, ahoraMs = AHORA))
        assertTrue(InicioViewModel.debeRecargar(AHORA - cinco, ultimaSinRed = false, porRed = true, ahoraMs = AHORA))
    }

    @Test
    fun una_recarga_fallida_conserva_lo_que_habia_y_avisa_aparte() {
        val r = InicioViewModel.publicar(CON_DATOS, FALLO, hayInternet = false, ahoraMs = AHORA)
        assertEquals(Nivel.AVISO, r.nivel)
        assertTrue(r.tieneDatos)
        assertFalse(r.cargando)
        assertEquals(FALLO.error, r.error)
    }

    @Test
    fun si_lo_que_habia_era_la_copia_del_arranque_el_aviso_deja_de_decir_actualizando() {
        val copia = CON_DATOS.copy(copiaGuardada = true, obtenidoEn = GUARDADO, banner = "Datos guardados hoy a las 14:05. Actualizando…")
        val sinRed = InicioViewModel.publicar(copia, FALLO.copy(gps = EstadoGps.SIN_SENAL, avisoGps = "No se pudo leer tu ubicación a tiempo: se muestra Cajamarca, tu departamento guardado."), hayInternet = false, ahoraMs = AHORA)
        assertEquals("Sin conexión: datos guardados hoy a las 14:05.", sinRed.banner)
        assertFalse(sinRed.copiaGuardada)
        assertFalse(sinRed.cargando)
        assertEquals(EstadoGps.SIN_SENAL, sinRed.gps)
        assertTrue(sinRed.avisoGps!!.startsWith("No se pudo leer tu ubicación"))
        // con la red del telefono validada pero sin un 5xx no se culpa a SIFEC (un portal cautivo, un tiempo agotado)
        val conRed = InicioViewModel.publicar(copia, FALLO, hayInternet = true, ahoraMs = AHORA)
        assertEquals("No se pudo actualizar: datos guardados hoy a las 14:05.", conRed.banner)
        assertFalse(conRed.servidorCaido)
        // un tiempo agotado: la conexion esta lenta
        val lenta = InicioViewModel.publicar(copia, FALLO.copy(conexionLenta = true), hayInternet = true, ahoraMs = AHORA)
        assertEquals("La conexión está lenta: datos guardados hoy a las 14:05.", lenta.banner)
        assertTrue(lenta.conexionLenta)
        val caido = InicioViewModel.publicar(copia, FALLO.copy(servidorCaido = true), hayInternet = true, ahoraMs = AHORA)
        assertEquals("SIFEC no responde: datos guardados hoy a las 14:05.", caido.banner)
        assertTrue(caido.servidorCaido)
        // un 5xx en la carga nueva tambien es SIFEC, aunque el sistema no diga nada de la red
        val cincoCientos = InicioViewModel.publicar(copia, FALLO.copy(servidorCaido = true), hayInternet = null, ahoraMs = AHORA)
        assertEquals("SIFEC no responde: datos guardados hoy a las 14:05.", cincoCientos.banner)
        val sinSaber = InicioViewModel.publicar(copia, FALLO, hayInternet = null, ahoraMs = AHORA)
        assertEquals("No se pudo actualizar: datos guardados hoy a las 14:05.", sinSaber.banner)
    }

    @Test
    fun otra_zona_o_una_carga_buena_reemplazan_la_pantalla() {
        val otra = FALLO.copy(departamento = "Lima")
        assertSame(otra, InicioViewModel.publicar(CON_DATOS, otra, hayInternet = null, ahoraMs = AHORA))
        val buena = EstadoInicio(cargando = false, departamento = "Cajamarca", nivel = Nivel.NORMAL, alertasLeidas = true)
        assertSame(buena, InicioViewModel.publicar(CON_DATOS, buena, hayInternet = null, ahoraMs = AHORA))
        // sin datos en pantalla, el error se muestra en la tarjeta de la zona
        val vacio = EstadoInicio(cargando = true, departamento = "Cajamarca")
        assertSame(FALLO, InicioViewModel.publicar(vacio, FALLO, hayInternet = null, ahoraMs = AHORA))
    }

    @Test
    fun cada_consulta_queda_como_dato_y_la_cancelacion_sigue() = runBlocking {
        val bien = InicioViewModel.consulta { Resultado(listOf(1), AHORA, false) }
        assertEquals(listOf(1), bien.dato)
        assertTrue(bien.leida)
        val error = ErrorConsulta.porCodigo(503)
        val fallo = InicioViewModel.consulta<List<Int>> { throw error }
        assertSame(error, fallo.fallo)
        assertFalse(fallo.leida)
        try {
            InicioViewModel.consulta<Int> { throw CancellationException("otra carga") }
            fail("la cancelacion no debe quedar como un fallo")
        } catch (_: CancellationException) {
        }
    }
}
