package pe.simpac.app

import androidx.core.app.NotificationManagerCompat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.push.AlmacenPush
import pe.simpac.app.push.DeseoPush
import pe.simpac.app.push.OperacionesTemas
import pe.simpac.app.push.PlanTemas
import pe.simpac.app.push.PushSifec
import pe.simpac.app.push.ResultadoPush
import pe.simpac.app.push.SuscripcionPush
import pe.simpac.app.push.TemasPush

/**
 * Las suscripciones de FCM siguen a Ajustes: la zona efectiva (con GPS, donde esta el telefono), "pais" solo si se
 * pidio, y se rehacen al arrancar (un respaldo restaurado trae el interruptor prendido y un token sin temas).
 */
class PushTest {
    private class AlmacenFalso(var c: AjustesApp) : AlmacenPush {
        override suspend fun actual(): AjustesApp = c
        override suspend fun guardarTemaZona(tema: String?) { c = c.copy(temaZonaSuscrito = tema) }
        override suspend fun guardarNotificaciones(valor: Boolean) { c = c.copy(notificaciones = valor) }
        override suspend fun guardarPaisLimpiado() { c = c.copy(paisLimpiado = true) }
    }

    private class TemasFalsos : OperacionesTemas {
        val llamadas = mutableListOf<String>()
        var fallar: Exception? = null
        var colgar = false
        override suspend fun aplicar(desuscribir: List<String>, suscribir: List<String>) {
            llamadas += desuscribir.map { "-$it" } + suscribir.map { "+$it" }
            fallar?.let { throw it }
            if (colgar) awaitCancellation()   // sin conexion FCM no confirma
        }
    }

    @Test
    fun plan_de_temas() {
        // prender: la zona, y se quita "pais" (una version anterior lo suscribia siempre)
        assertEquals(PlanTemas(listOf("zona_cajamarca"), listOf("pais"), "zona_cajamarca"), TemasPush.plan(DeseoPush(true, "Cajamarca", false), null))
        // otra zona: se deja la anterior
        assertEquals(PlanTemas(listOf("zona_piura"), listOf("zona_cajamarca", "pais"), "zona_piura"), TemasPush.plan(DeseoPush(true, "Piura", false), "zona_cajamarca"))
        // con los avisos del pais
        assertEquals(PlanTemas(listOf("zona_piura", "pais"), emptyList(), "zona_piura"), TemasPush.plan(DeseoPush(true, "Piura", true), "zona_piura"))
        // apagar: la zona guardada y "pais"
        assertEquals(PlanTemas(emptyList(), listOf("zona_piura", "pais"), null), TemasPush.plan(DeseoPush(false, "Piura", true), "zona_piura"))
        // apagado y sin nada guardado: nada que hacer, salvo que se pida limpiar (no se sabe que quedo suscrito)
        assertTrue(TemasPush.plan(DeseoPush(false, "Piura", false), null).vacio)
        assertEquals(PlanTemas(emptyList(), listOf("zona_piura", "pais"), null), TemasPush.plan(DeseoPush(false, "Piura", false), null, limpiarSinTema = true))
        // con un tema guardado, limpiar no cambia nada
        assertEquals(PlanTemas(emptyList(), listOf("zona_piura", "pais"), null), TemasPush.plan(DeseoPush(false, "Piura", false), "zona_piura", limpiarSinTema = true))
    }

    @Test
    fun una_vez_por_instalacion_se_quita_pais_aunque_las_notificaciones_esten_apagadas() = runTest {
        // una version anterior suscribia "pais" siempre: con el interruptor apagado y sin tema guardado quedaba suscrita
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca"))
        val temas = TemasFalsos()
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.sincronizar() is ResultadoPush.Listo)
        assertEquals(listOf("-zona_cajamarca", "-pais"), temas.llamadas)
        assertTrue(almacen.c.paisLimpiado)
        assertNull(almacen.c.temaZonaSuscrito)
        // lo mismo otra vez no vuelve a FCM, ni en la proxima corrida del proceso (la limpieza ya se hizo)
        push.sincronizar()
        SuscripcionPush(almacen, temas, { true }).sincronizar()
        assertEquals(2, temas.llamadas.size)
        // si FCM la rechaza, la marca no se guarda y se intenta otra vez
        val otro = AlmacenFalso(AjustesApp(departamento = "Piura"))
        val fallan = TemasFalsos().apply { fallar = IOException("SERVICE_NOT_AVAILABLE") }
        assertTrue(SuscripcionPush(otro, fallan, { true }).sincronizar() is ResultadoPush.Fallo)
        assertFalse(otro.c.paisLimpiado)
        fallan.fallar = null
        assertTrue(SuscripcionPush(otro, fallan, { true }).sincronizar() is ResultadoPush.Listo)
        assertTrue(otro.c.paisLimpiado)
    }

    @Test
    fun un_prender_rechazado_a_medias_se_limpia_en_la_siguiente_revision() = runTest {
        // FCM hizo el alta de la zona y rechazo la baja de "pais": el interruptor queda apagado y sin tema guardado
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca", paisLimpiado = true))
        val temas = TemasFalsos().apply { fallar = IOException("TOO_MANY_SUBSCRIBERS") }
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.cambiarNotificaciones(true) is ResultadoPush.Fallo)
        assertFalse(almacen.c.notificaciones)
        assertEquals(listOf("-pais", "+zona_cajamarca"), temas.llamadas)
        // la revision siguiente (el reintento) quita la zona y "pais" aunque la limpieza de una vez ya se hizo
        temas.fallar = null
        assertTrue(push.sincronizar() is ResultadoPush.Listo)
        assertEquals(listOf("-zona_cajamarca", "-pais"), temas.llamadas.drop(2))
        // y despues no vuelve a FCM
        push.sincronizar()
        assertEquals(4, temas.llamadas.size)
    }

    @Test
    fun apagar_sin_tema_guardado_quita_la_zona_y_pais() = runTest {
        // respaldo restaurado: el interruptor prendido, sin tema guardado en este telefono
        val almacen = AlmacenFalso(AjustesApp(departamento = "Piura", notificaciones = true))
        val temas = TemasFalsos()
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.cambiarNotificaciones(false) is ResultadoPush.Listo)
        assertEquals(listOf("-zona_piura", "-pais"), temas.llamadas)
        assertFalse(almacen.c.notificaciones)
        assertTrue(almacen.c.paisLimpiado)
        assertFalse(push.activando.value)   // apagar no dice "Activando…"
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tras_un_fallo_se_reintenta_con_espera_hasta_que_fcm_confirme() = runTest {
        val almacen = AlmacenFalso(AjustesApp(departamento = "Lima", notificaciones = true))
        val temas = TemasFalsos().apply { fallar = IOException("SERVICE_NOT_AVAILABLE") }
        val push = SuscripcionPush(almacen, temas, { true })
        assertNull(push.estado.value)
        assertTrue(push.sincronizar() is ResultadoPush.Fallo)
        assertTrue(push.estado.value is ResultadoPush.Fallo)   // Cuenta lo dice
        assertEquals(2, temas.llamadas.size)
        val r = async { push.reintentar(listOf(1_000L, 5_000L)) }
        advanceTimeBy(1_001L)
        assertEquals(4, temas.llamadas.size)                    // primer reintento, a los 1 s: falla otra vez
        assertTrue(push.estado.value is ResultadoPush.Fallo)
        temas.fallar = null
        assertTrue(r.await() is ResultadoPush.Listo)            // a los 6 s FCM confirma
        assertEquals(listOf("-pais", "+zona_lima"), temas.llamadas.drop(4))
        assertTrue(push.estado.value is ResultadoPush.Listo)
        assertEquals("zona_lima", almacen.c.temaZonaSuscrito)
        // si todos los intentos fallan, devuelve el ultimo Fallo; sin esperas, nada
        temas.fallar = IOException("SERVICE_NOT_AVAILABLE")
        push.olvidar()
        assertTrue(push.reintentar(listOf(10L, 10L)) is ResultadoPush.Fallo)
        assertNull(push.reintentar(emptyList()))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun mientras_se_prende_el_interruptor_dice_activando() = runTest {
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca"))
        val puerta = CompletableDeferred<Unit>()
        val temas = object : OperacionesTemas {
            override suspend fun aplicar(desuscribir: List<String>, suscribir: List<String>) { puerta.await() }
        }
        val push = SuscripcionPush(almacen, temas, { true })
        assertFalse(push.activando.value)
        val r = async { push.cambiarNotificaciones(true) }
        runCurrent()
        assertTrue(push.activando.value)
        assertFalse(almacen.c.notificaciones)   // aun no se guarda: FCM no confirmo
        puerta.complete(Unit)
        assertTrue(r.await() is ResultadoPush.Listo)
        assertFalse(push.activando.value)
        assertTrue(almacen.c.notificaciones)
        assertTrue(push.estado.value is ResultadoPush.Listo)
    }

    @Test
    fun la_zona_efectiva_es_la_del_gps_si_la_persona_lo_eligio() {
        val c = AjustesApp(departamento = "Cajamarca", usarGps = true, departamentoGps = "Piura")
        assertEquals("Piura", c.zonaEfectiva)
        assertTrue(c.zonaPorGps)
        assertEquals("Cajamarca", c.copy(usarGps = false).zonaEfectiva)
        assertEquals("Cajamarca", c.copy(departamentoGps = null).zonaEfectiva)   // aun no se sabe donde esta
        assertFalse(c.avisosPais)                                                // el pais, solo si se pide
        assertEquals(DeseoPush(true, "Piura", false), DeseoPush.de(c.copy(notificaciones = true)))
    }

    @Test
    fun al_arrancar_con_notificaciones_suscribe_la_zona_efectiva_y_quita_pais() = runTest {
        // respaldo restaurado: el interruptor dice "si" (y el tema de otro telefono), el token nuevo no tiene temas
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca", usarGps = true, departamentoGps = "Piura", notificaciones = true, temaZonaSuscrito = "zona_cajamarca"))
        val temas = TemasFalsos()
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.sincronizar() is ResultadoPush.Listo)
        assertEquals(listOf("-zona_cajamarca", "-pais", "+zona_piura"), temas.llamadas)
        assertEquals("zona_piura", almacen.c.temaZonaSuscrito)
        // lo mismo otra vez no vuelve a FCM; un token nuevo (forzar) si
        push.sincronizar()
        assertEquals(3, temas.llamadas.size)
        push.olvidar()
        push.sincronizar(forzar = true)
        assertEquals(listOf("-pais", "+zona_piura"), temas.llamadas.drop(3))
        // pedir los avisos del pais
        almacen.c = almacen.c.copy(avisosPais = true)
        push.sincronizar()
        assertEquals(listOf("+zona_piura", "+pais"), temas.llamadas.drop(5))
    }

    @Test
    fun si_fcm_rechaza_queda_el_tema_anterior_y_sin_conexion_queda_en_su_cola() = runTest {
        val almacen = AlmacenFalso(AjustesApp(departamento = "Lima", notificaciones = true, temaZonaSuscrito = "zona_cajamarca"))
        val temas = TemasFalsos().apply { fallar = IOException("TOO_MANY_SUBSCRIBERS") }
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.sincronizar() is ResultadoPush.Fallo)
        assertEquals("zona_cajamarca", almacen.c.temaZonaSuscrito)
        // sin conexion FCM no confirma a tiempo: el plan queda en su cola y el tema nuevo se guarda
        temas.fallar = null
        temas.colgar = true
        assertTrue(push.sincronizar() is ResultadoPush.Pendiente)
        assertEquals("zona_lima", almacen.c.temaZonaSuscrito)
    }

    @Test
    fun prender_se_guarda_solo_si_fcm_lo_acepta_y_apagar_siempre() = runTest {
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca"))
        val temas = TemasFalsos().apply { fallar = IllegalStateException("x") }
        val push = SuscripcionPush(almacen, temas, { true })
        assertTrue(push.cambiarNotificaciones(true) is ResultadoPush.Fallo)
        assertFalse(almacen.c.notificaciones)   // el interruptor no miente
        temas.fallar = null
        assertTrue(push.cambiarNotificaciones(true) is ResultadoPush.Listo)
        assertTrue(almacen.c.notificaciones)
        assertEquals("zona_cajamarca", almacen.c.temaZonaSuscrito)
        temas.fallar = IllegalStateException("x")
        assertTrue(push.cambiarNotificaciones(false) is ResultadoPush.Fallo)
        assertFalse(almacen.c.notificaciones)                        // apagar se guarda aunque FCM falle
        assertEquals("zona_cajamarca", almacen.c.temaZonaSuscrito)   // y la proxima revision vuelve a quitar el tema
        // sin Firebase no se toca FCM
        val sinFirebase = SuscripcionPush(AlmacenFalso(AjustesApp(notificaciones = true)), TemasFalsos(), { false })
        assertEquals(ResultadoPush.SinFirebase, sinFirebase.sincronizar())
    }

    @Test
    fun dos_revisiones_a_la_vez_van_en_fila() = runTest {
        val almacen = AlmacenFalso(AjustesApp(departamento = "Cajamarca", notificaciones = true))
        val registro = mutableListOf<String>()
        val temas = object : OperacionesTemas {
            override suspend fun aplicar(desuscribir: List<String>, suscribir: List<String>) {
                registro += "inicio ${suscribir.first()}"
                delay(100)
                registro += "fin ${suscribir.first()}"
            }
        }
        val push = SuscripcionPush(almacen, temas, { true })
        val a = async { push.sincronizar() }
        val b = async {
            almacen.c = almacen.c.copy(departamento = "Piura")
            push.sincronizar()
        }
        a.await()
        b.await()
        assertEquals(listOf("inicio zona_cajamarca", "fin zona_cajamarca", "inicio zona_piura", "fin zona_piura"), registro)
        assertEquals("zona_piura", almacen.c.temaZonaSuscrito)
    }

    @Test
    fun el_canal_de_alertas_apagado_cuenta_como_notificaciones_apagadas() {
        val alta = NotificationManagerCompat.IMPORTANCE_HIGH
        assertTrue(PushSifec.permitidas(conPermiso = true, appActivada = true, importanciaCanal = alta))
        // la persona apago solo "Alertas y emergencias" en los ajustes del telefono: no llega nada (FCM usa ese canal)
        assertFalse(PushSifec.permitidas(conPermiso = true, appActivada = true, importanciaCanal = NotificationManagerCompat.IMPORTANCE_NONE))
        // un canal bajado de importancia sigue mostrando (sin sonido): no es "apagado"
        assertTrue(PushSifec.permitidas(conPermiso = true, appActivada = true, importanciaCanal = NotificationManagerCompat.IMPORTANCE_LOW))
        // el canal aun no existe (SifecApp lo crea al arrancar): no se da por apagado
        assertTrue(PushSifec.permitidas(conPermiso = true, appActivada = true, importanciaCanal = null))
        assertFalse(PushSifec.permitidas(conPermiso = false, appActivada = true, importanciaCanal = alta))
        assertFalse(PushSifec.permitidas(conPermiso = true, appActivada = false, importanciaCanal = alta))
    }
}
