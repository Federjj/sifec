package pe.simpac.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.ComunicadoEnfen
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.ui.inicio.ChipRioZona
import pe.simpac.app.ui.inicio.EstadoInicio
import pe.simpac.app.ui.inicio.Fuente
import pe.simpac.app.ui.inicio.InicioContenido
import pe.simpac.app.ui.inicio.VerRio
import pe.simpac.app.ui.theme.SifecTheme

/** Prueba de Compose UI de la pantalla Inicio con datos falsos (sin red ni Supabase). */
@RunWith(AndroidJUnit4::class)
class InicioScreenTest {
    @get:Rule
    val regla = createComposeRule()

    private val estadoFalso = EstadoInicio(
        cargando = false,
        departamento = "Cajamarca",
        nivel = Nivel.ALERTA,
        titular = TitularZona(
            departamento = "Cajamarca", nivel = "alerta",
            titular_corto = "ALERTA en Cajamarca: aviso naranja de SENAMHI por lluvias.",
            detalle = "Aviso 421 vigente hasta el jueves.", generado_en = "2026-10-20T13:05:00+00:00", origen = "reglas",
        ),
        titularGeneradoMs = 1_792_501_500_000L,
        alertasZona = listOf(AlertaActual(tipo = "aviso", referencia = "SENAMHI aviso 421", zona = "Cajamarca", nivel = "alerta", ts = "2026-10-20T11:00:00+00:00")),
        alertasLeidas = true,
        enfen = ComunicadoEnfen(anio = 2026, numero = 18, fecha = "2026-10-16", estado = "Alerta de El Niño Costero"),
        pronostico = listOf(PronosticoVigente(codigo = "06-0011", nombre = "Cajamarca", fecha = "2026-10-20", tipo = "lluvia", posible = true, momento = "en la tarde", tmax = 21, tmin = 7)),
        localidad = "Cajamarca",
        fuentes = listOf(Fuente("Resumen del servidor de SIFEC", "20 oct, 08:05 (hace 1 h)")),
    )

    private fun montar(estado: EstadoInicio) {
        regla.setContent {
            SifecTheme {
                InicioContenido(estado = estado, onReintentar = {}, onUsarGps = {}, onSinGps = {}, onElegirDepartamento = {}, irAlertas = {})
            }
        }
    }

    @Test
    fun muestra_semaforo_titular_y_chips() {
        montar(estadoFalso)
        regla.onNodeWithTag("semaforo").assertIsDisplayed()
        // el disco dice el nivel en tipo oracion (Nivel.etiqueta); TalkBack lo lee una sola vez, con su descripcion
        regla.onNodeWithContentDescription("Nivel de la zona: Alerta").assertIsDisplayed()
        regla.onNodeWithText("Cajamarca").assertIsDisplayed()
        regla.onNodeWithTag("titular").assertIsDisplayed()
        regla.onNodeWithText("ALERTA en Cajamarca: aviso naranja de SENAMHI por lluvias.").assertIsDisplayed()
        regla.onNodeWithText("1 alerta oficial").assertIsDisplayed()
        regla.onNodeWithText("Alerta de El Niño Costero").assertIsDisplayed()
        regla.onNodeWithText("Llamar 105").assertIsDisplayed()
        regla.onNodeWithText("Llamar 116").assertIsDisplayed()
    }

    @Test
    fun los_chips_de_los_rios_y_el_enlace_al_rio_mas_cercano() {
        // lo que el texto no dice de los rios va en sus chips y "Ver el río X en el mapa" lleva al rio mas cercano
        var alMapa = 0
        regla.setContent {
            SifecTheme {
                InicioContenido(
                    estado = estadoFalso.copy(
                        hidroTuRio = ChipRioZona("Aviso hidrológico amarillo de SENAMHI para el río Mashcón", Nivel.AVISO),
                        rioLejos = ChipRioZona("El río Crisnejas está en alerta en San Marcos (a 72 km), según ANA", Nivel.AVISO),
                        verRio = VerRio("Ver el río Mashcón en el mapa", "mashcon", Caja(-78.53, -7.17, -78.47, -7.10), 14.0),
                    ),
                    onReintentar = {}, onUsarGps = {}, onSinGps = {}, onElegirDepartamento = {}, irAlertas = {},
                    verRioEnMapa = { alMapa++ },
                )
            }
        }
        regla.onNodeWithTag("chip_hidro").performScrollTo().assertIsDisplayed()
        regla.onNodeWithText("El río Crisnejas está en alerta en San Marcos (a 72 km), según ANA").performScrollTo().assertIsDisplayed()
        regla.onNodeWithText("Ver el río Mashcón en el mapa").assertExists()
        regla.onNodeWithTag("ver_rio_mapa").performScrollTo().performClick()
        regla.runOnIdle { assertEquals(1, alMapa) }
    }

    @Test
    fun sin_titular_no_dice_normal() {
        montar(estadoFalso.copy(titular = null, nivel = Nivel.SIN_DATO, alertasZona = emptyList()))
        regla.onNodeWithContentDescription("Nivel de la zona: Sin datos").assertIsDisplayed()
        regla.onNodeWithText("Sin alertas oficiales vigentes").assertIsDisplayed()
    }

    @Test
    fun en_la_primera_carga_no_dice_que_no_hay_lo_que_aun_no_llega() {
        // la zona sin copia guardada (InicioViewModel.pintarMientras): esqueletos, no "sin contexto" ni "no tiene pronóstico"
        montar(EstadoInicio(cargando = true, departamento = "Cajamarca"))
        regla.onNodeWithTag("zona_cargando").assertExists()
        regla.onNodeWithText("Sin contexto El Niño por ahora.").assertDoesNotExist()
        regla.onNodeWithText("SENAMHI no tiene pronóstico para una localidad cercana.").assertDoesNotExist()
    }

    @Test
    fun error_muestra_reintentar() {
        montar(EstadoInicio(cargando = false, error = "No se pudieron leer las alertas ni el resumen de Cajamarca. Revisa tu conexión e inténtalo de nuevo."))
        regla.onNodeWithText("Reintentar").assertIsDisplayed()
    }

    @Test
    fun explicacion_del_gps_antes_de_pedir_el_permiso() {
        montar(EstadoInicio(cargando = false, explicarGps = true))
        regla.onNodeWithText("Usar mi ubicación").assertIsDisplayed()
        regla.onNodeWithText("Elegir mi departamento").assertIsDisplayed()
    }
}
