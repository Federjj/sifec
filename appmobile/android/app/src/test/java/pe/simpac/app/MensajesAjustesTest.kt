package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.push.PlanTemas
import pe.simpac.app.push.ResultadoPush
import pe.simpac.app.ui.cuenta.MensajesAjustes

/**
 * Los textos de Cuenta > Notificaciones (ui/cuenta/MensajesAjustes.kt): la etiqueta sigue a la zona efectiva
 * y ningun mensaje dice que algo quedo si FCM no lo confirmo.
 */
class MensajesAjustesTest {
    private val plan = PlanTemas(listOf("zona_cajamarca"), emptyList(), "zona_cajamarca")
    private val listo = ResultadoPush.Listo(plan)
    private val pendiente = ResultadoPush.Pendiente(plan)
    private val fallo = ResultadoPush.Fallo(IllegalStateException("FCM 503"))
    private val todos = listOf(listo, pendiente, ResultadoPush.SinFirebase, fallo)

    private val elegido = AjustesApp(departamento = "Cajamarca", notificaciones = true)
    private val porGps = AjustesApp(departamento = "Cajamarca", usarGps = true, departamentoGps = "Piura", notificaciones = true)

    @Test
    fun la_etiqueta_sigue_a_la_zona_efectiva() {
        assertEquals("Avisarme si Cajamarca entra en alerta o emergencia", MensajesAjustes.etiquetaZona(elegido))
        assertEquals("Avisarme si Piura (tu ubicación) entra en alerta o emergencia", MensajesAjustes.etiquetaZona(porGps))
        // con "Usar mi ubicación" pero sin saber aun donde esta, la zona es la elegida y no se dice "tu ubicación"
        val sinDetectar = AjustesApp(departamento = "Cajamarca", usarGps = true, departamentoGps = null)
        assertEquals("Avisarme si Cajamarca entra en alerta o emergencia", MensajesAjustes.etiquetaZona(sinDetectar))
    }

    @Test
    fun el_detalle_explica_que_avisa_y_con_gps_de_donde() {
        val base = MensajesAjustes.detalleZona(elegido)
        assertTrue(base.contains("alerta y emergencia"))
        assertTrue(base.contains("Nunca por lluvia medida ni avisos amarillos"))
        assertFalse(base.contains("ubicación"))
        assertTrue(MensajesAjustes.detalleZona(porGps).contains("donde abriste la app por última vez"))
    }

    @Test
    fun zona_guardada_segun_lo_que_contesto_fcm() {
        assertEquals("Zona guardada: Lima.", MensajesAjustes.zonaGuardada("Lima", null))
        assertEquals("Zona guardada: Lima.", MensajesAjustes.zonaGuardada("Lima", ResultadoPush.SinFirebase))
        assertEquals("Zona guardada: Lima. Los avisos ahora son de este departamento.", MensajesAjustes.zonaGuardada("Lima", listo))
        assertTrue(MensajesAjustes.zonaGuardada("Lima", pendiente).contains("cuando haya conexión"))
        val conFallo = MensajesAjustes.zonaGuardada("Lima", fallo)
        assertTrue(conFallo.contains("no se pudo cambiar la suscripción"))
        assertFalse(conFallo.contains("ahora son"))
    }

    @Test
    fun prender_las_notificaciones_solo_promete_con_fcm_de_acuerdo() {
        assertEquals("Te avisaremos si Cajamarca entra en alerta o emergencia.", MensajesAjustes.notificaciones(true, listo, elegido))
        assertEquals("Te avisaremos si Piura (tu ubicación) entra en alerta o emergencia.", MensajesAjustes.notificaciones(true, listo, porGps))
        assertEquals(
            "Guardado. Cuando haya conexión te avisaremos si Cajamarca entra en alerta o emergencia.",
            MensajesAjustes.notificaciones(true, pendiente, elegido),
        )
        val conFallo = MensajesAjustes.notificaciones(true, fallo, elegido)
        assertEquals("No se pudieron activar las notificaciones. Inténtalo de nuevo en un momento.", conFallo)
        assertFalse(conFallo.contains("Te avisaremos"))
        assertEquals(MensajesAjustes.SIN_FIREBASE, MensajesAjustes.notificaciones(true, ResultadoPush.SinFirebase, elegido))
    }

    @Test
    fun con_los_avisos_del_pais_el_mensaje_los_menciona() {
        val conPais = elegido.copy(avisosPais = true)
        assertEquals(
            "Te avisaremos si Cajamarca entra en alerta o emergencia, y de las alertas y emergencias del resto del país.",
            MensajesAjustes.notificaciones(true, listo, conPais),
        )
    }

    @Test
    fun apagar_las_notificaciones_dice_si_fcm_aun_no_confirmo() {
        assertEquals("Notificaciones apagadas.", MensajesAjustes.notificaciones(false, listo, elegido))
        assertEquals("Notificaciones apagadas.", MensajesAjustes.notificaciones(false, pendiente, elegido))
        assertTrue(MensajesAjustes.notificaciones(false, fallo, elegido).contains("puede llegar alguna más"))
    }

    @Test
    fun avisos_del_pais_segun_lo_que_contesto_fcm() {
        assertEquals("También te avisaremos cuando otro departamento entre en alerta o emergencia.", MensajesAjustes.avisosPais(true, listo))
        assertEquals("Los avisos de todo el país empezarán cuando haya conexión.", MensajesAjustes.avisosPais(true, pendiente))
        assertEquals("No se pudieron activar los avisos de todo el país. Inténtalo de nuevo en un momento.", MensajesAjustes.avisosPais(true, fallo))
        assertEquals(MensajesAjustes.SIN_FIREBASE, MensajesAjustes.avisosPais(true, ResultadoPush.SinFirebase))
        assertEquals("Avisos de todo el país apagados. Sigues recibiendo los de tu zona.", MensajesAjustes.avisosPais(false, listo))
        assertEquals("Avisos de todo el país apagados.", MensajesAjustes.avisosPais(false, pendiente))
        assertTrue(MensajesAjustes.avisosPais(false, fallo).contains("puede llegar alguno más"))
    }

    @Test
    fun ningun_fallo_promete_avisos() {
        for (activar in listOf(true, false)) {
            for (texto in listOf(MensajesAjustes.notificaciones(activar, fallo, elegido), MensajesAjustes.avisosPais(activar, fallo))) {
                assertFalse("no promete: $texto", texto.contains("Te avisaremos") || texto.contains("También te avisaremos"))
            }
        }
        // y todos los mensajes son frases completas
        for (r in todos) {
            for (activar in listOf(true, false)) {
                assertTrue(MensajesAjustes.notificaciones(activar, r, elegido).endsWith("."))
                assertTrue(MensajesAjustes.avisosPais(activar, r).endsWith("."))
            }
        }
    }

    @Test
    fun la_linea_del_pais_describe_lo_que_manda_el_backend() {
        // backend/ingesta/push.py manda al tema "pais" las alertas, emergencias y la vuelta a la calma de cada zona
        assertTrue(MensajesAjustes.DETALLE_PAIS.contains("alerta o emergencia"))
        assertTrue(MensajesAjustes.DETALLE_PAIS.contains("calma"))
        assertTrue(MensajesAjustes.PERMISO_NEGADO.contains("Actívalas en Ajustes"))
    }

    @Test
    fun cuenta_dice_cuando_fcm_no_confirmo_y_que_se_reintenta() {
        // solo un Fallo se dice; Listo, Pendiente y sin Firebase no ponen nada bajo los interruptores
        listOf(listo, pendiente, ResultadoPush.SinFirebase, null).forEach { assertEquals(null, MensajesAjustes.estadoPush(it, elegido)) }
        assertEquals(
            "El servicio de notificaciones no confirmó el último cambio: los avisos podrían no llegar. SIFEC lo vuelve a intentar.",
            MensajesAjustes.estadoPush(fallo, elegido),
        )
        // apagadas (un apagar sin confirmar, o un prender rechazado a medias): puede llegar algun aviso
        assertEquals(
            "El servicio de notificaciones no confirmó el último cambio: puede llegar algún aviso aunque estén apagadas. SIFEC lo vuelve a intentar.",
            MensajesAjustes.estadoPush(fallo, elegido.copy(notificaciones = false)),
        )
        assertEquals("Activando…", MensajesAjustes.ACTIVANDO)
    }
}
