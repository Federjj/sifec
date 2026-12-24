package pe.simpac.app

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.EnvioRelevoAna
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.EnvioAna
import pe.simpac.app.dominio.RelevoAna
import pe.simpac.app.dominio.ReporteAna
import pe.simpac.app.dominio.Tiempo

/**
 * El relevo de ANA en marcha (data/RelevoAna.kt) con un reloj falso: cuando lee y manda mientras la app esta en pantalla, que
 * con la opcion apagada, con ANA directo al dia o con la app en segundo plano no manda nada, que lo que falla no se repite en
 * esa hora, el tope por hora, que dos pantallas no mandan dos veces y que ningun error sale de el. Sin red.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelevoAnaCicloTest {
    private companion object {
        const val MIN = 60_000L
        const val ACEPTADO = """{"ok": true, "nuevos": 3}"""

        /** Las 08:00 del 22 dic en el Peru: el reporte de hoy ya trae lecturas. */
        val MANANA: Long = Tiempo.parsearMs("2026-12-22T08:00:00-05:00")!!
        val D21: LocalDate = LocalDate.of(2026, 12, 21)
        val D22: LocalDate = LocalDate.of(2026, 12, 22)
        val D23: LocalDate = LocalDate.of(2026, 12, 23)
    }

    /** Un envio que llego al servidor de mentira: en que minuto, de que fecha y con cuantas filas. */
    private data class Mandado(val min: Long, val fecha: LocalDate, val filas: Int)

    /** El relevo con un servidor y una ANA de mentira, y el reloj de la prueba desde `base`. */
    private class Banco(private val prueba: TestScope, private val base: Long = MANANA, var disco: String? = null) {
        val opcion = MutableStateFlow(true)
        var reporte: suspend (LocalDate) -> ReporteAna? = { f -> con(f, 3) }
        var responder: suspend (String) -> String = { ACEPTADO }
        var latidos: suspend () -> List<Latido>? = { emptyList() }
        val leidos = mutableListOf<Pair<Long, LocalDate>>()
        val mandados = mutableListOf<Mandado>()
        var consultas = 0

        fun ahora(): Long = base + prueba.testScheduler.currentTime
        fun minuto(): Long = prueba.testScheduler.currentTime / MIN

        fun nuevo(compartir: Flow<Boolean> = opcion) = EnvioRelevoAna(
            alcance = prueba.backgroundScope,
            compartir = compartir,
            leer = { f -> leidos += minuto() to f; reporte(f) },
            mandar = { cuerpo ->
                val c = Json.parseToJsonElement(cuerpo).jsonObject
                mandados += Mandado(minuto(), LocalDate.parse(c.getValue("p_fecha").jsonPrimitive.content), c.getValue("p_filas").jsonArray.size)
                responder(cuerpo)
            },
            latidos = { consultas++; latidos() },
            leerRegistro = { disco },
            guardarRegistro = { disco = it },
            version = "2.3",
            reloj = ::ahora,
        )
        val relevo = nuevo()

        /** Una pantalla de la app a la vista: se cierra cancelandola. */
        fun abrir(r: EnvioRelevoAna = relevo): Job = prueba.backgroundScope.launch { r.mientrasEnPantalla() }

        fun con(fecha: LocalDate, filas: Int) = AnaDirecta.reporte(
            fecha, AnaDirecta.filas((1..filas).joinToString(",", "[", "]") { """{"ESTACION":"E$it","VALOR":" $it.5","HORA":"07:00"}""" }), ahora(),
        )

        fun latido(servicio: String, haceMin: Long, resumen: String) =
            Latido(servicio, Instant.ofEpochMilli(ahora() - haceMin * MIN).toString(), Json.parseToJsonElement(resumen))
    }

    private fun TestScope.pasan(minutos: Long) {
        advanceTimeBy(minutos * MIN)
        runCurrent()
    }

    // ---- cada cuanto ----

    @Test
    fun al_abrir_manda_el_de_ayer_y_el_de_hoy_y_despues_el_de_hoy_cada_hora_aunque_no_cambie() = runTest {
        val b = Banco(this)
        b.abrir()
        runCurrent()
        assertEquals(listOf(Mandado(0, D21, 3), Mandado(0, D22, 3)), b.mandados)
        pasan(59)
        assertEquals(2, b.mandados.size)
        assertEquals(2, b.leidos.size) // tampoco vuelve a leer ANA antes de la hora
        pasan(1)
        // el mismo reporte de siempre: se manda igual, solo el de hoy
        assertEquals(Mandado(60, D22, 3), b.mandados.last())
        assertEquals(3, b.mandados.size)
        pasan(4 * 60)
        assertEquals(listOf(60L, 120L, 180L, 240L, 300L), b.mandados.drop(2).map { it.min })
        assertTrue(b.mandados.drop(2).all { it.fecha == D22 })
        // a las 6 h del ultimo de ayer, otra vez los dos, ayer primero
        pasan(60)
        assertEquals(listOf(Mandado(360, D21, 3), Mandado(360, D22, 3)), b.mandados.takeLast(2))
    }

    @Test
    fun al_volver_a_abrir_no_manda_antes_de_50_minutos_y_despues_si() = runTest {
        val b = Banco(this)
        var pantalla = b.abrir()
        runCurrent()
        assertEquals(2, b.mandados.size)
        // se cierra y se abre a los 10 y a los 49 min: nada
        for (minutos in listOf(10L, 39L)) {
            pantalla.cancel()
            pasan(minutos)
            pantalla = b.abrir()
            runCurrent()
            assertEquals(2, b.mandados.size)
        }
        pantalla.cancel()
        pasan(1)
        b.abrir()
        runCurrent()
        assertEquals(listOf(Mandado(50, D22, 3)), b.mandados.drop(2))
        // y la hora se cuenta desde ese envio
        pasan(59)
        assertEquals(3, b.mandados.size)
        pasan(1)
        assertEquals(Mandado(110, D22, 3), b.mandados.last())
    }

    @Test
    fun de_madrugada_manda_el_de_ayer_antes_de_cada_reporte_de_hoy_vacio() = runTest {
        val b = Banco(this, base = Tiempo.parsearMs("2026-12-23T00:30:00-05:00")!!)
        b.reporte = { f -> b.con(f, if (f == D23) 0 else 3) }
        b.abrir()
        pasan(2 * 60)
        assertEquals(
            listOf(
                Mandado(0, D22, 3), Mandado(0, D23, 0),
                Mandado(60, D22, 3), Mandado(60, D23, 0),
                Mandado(120, D22, 3), Mandado(120, D23, 0),
            ),
            b.mandados,
        )
        // ANA ya trae lecturas de hoy: solo el de hoy (el de ayer se mando hace una hora)
        b.reporte = { f -> b.con(f, 3) }
        pasan(60)
        assertEquals(listOf(Mandado(180, D23, 3)), b.mandados.drop(6))
    }

    @Test
    fun al_cambiar_el_dia_el_de_hoy_es_el_de_la_fecha_nueva_del_peru() = runTest {
        val b = Banco(this, base = Tiempo.parsearMs("2026-12-22T23:40:00-05:00")!!)
        b.reporte = { f -> b.con(f, if (f == D23) 0 else 3) }
        b.abrir()
        runCurrent()
        assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
        // a las 00:40 del 23: el del 22 ya es el de ayer (va antes del vacio) y el del 21 ya no se pide
        pasan(60)
        assertEquals(listOf(Mandado(60, D22, 3), Mandado(60, D23, 0)), b.mandados.drop(2))
    }

    // ---- cuando no ----

    @Test
    fun con_la_opcion_apagada_no_lee_ni_manda_nada_y_al_prenderla_si() = runTest {
        val b = Banco(this)
        b.opcion.value = false
        b.abrir()
        pasan(3 * 60)
        assertTrue(b.leidos.isEmpty() && b.mandados.isEmpty())
        assertEquals(0, b.consultas)
        b.opcion.value = true
        runCurrent()
        assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
        // apagada a mitad de una lectura: esa lectura ya no se manda
        val lectura = CompletableDeferred<Unit>()
        b.reporte = { f -> lectura.await(); b.con(f, 3) }
        pasan(60)
        b.opcion.value = false
        runCurrent()
        lectura.complete(Unit)
        pasan(5 * 60)
        assertEquals(2, b.mandados.size)
    }

    @Test
    fun con_ana_directo_al_dia_en_el_servidor_no_lee_ni_manda_y_cuando_deja_de_estarlo_si() = runTest {
        val b = Banco(this)
        val relevo = b.latido("ana", 10, """{"caudal": 142, "fallas": []}""")
        b.latidos = { listOf(relevo) }
        b.abrir()
        pasan(80) // el latido tiene 90 min: todavia vale
        assertTrue(b.leidos.isEmpty() && b.mandados.isEmpty())
        assertTrue(b.consultas in 2..8) // lo mira de vez en cuando, sin apuro
        pasan(15)
        assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
        // la ingesta que si llega a ANA tambien lo apaga
        val c = Banco(this)
        c.latidos = { listOf(c.latido("ingesta", 5, """{"caudal": 142, "fallas": ["senamhi:lluvia"]}""")) }
        c.abrir()
        pasan(3 * 60)
        assertTrue(c.leidos.isEmpty() && c.mandados.isEmpty())
    }

    @Test
    fun con_el_servidor_al_dia_gracias_a_los_telefonos_sigue_mandando_cada_hora() = runTest {
        val b = Banco(this)
        b.latidos = {
            listOf(
                b.latido("ana", 5, """{"caudal": 138, "fallas": [], "fuente": "comunidad", "al_dia_en": "2026-12-22T08:00:00-05:00"}"""),
                b.latido("ana_comunidad", 5, """{"fallas": [], "sin_telefonos": false, "hoy_vacio": false}"""),
                b.latido("ingesta", 5, """{"caudal": null, "fallas": ["ana:timeout"]}"""),
            )
        }
        b.abrir()
        pasan(2 * 60)
        assertEquals(listOf(0L, 0L, 60L, 120L), b.mandados.map { it.min })
    }

    @Test
    fun sin_poder_leer_los_latidos_manda_igual() = runTest {
        val b = Banco(this)
        b.latidos = { throw ErrorConsulta.sinConexion(IOException("sin red"), "latido") }
        b.abrir()
        runCurrent()
        assertEquals(2, b.mandados.size)
        val c = Banco(this)
        c.latidos = { null }
        c.abrir()
        runCurrent()
        assertEquals(2, c.mandados.size)
    }

    // ---- lo que falla no se repite en esa hora ----

    @Test
    fun un_rechazo_una_respuesta_rara_o_una_falla_de_red_no_se_reintentan_en_esa_hora() = runTest {
        val fallas = listOf<suspend (String) -> String>(
            { """{"ok": false, "motivo": "limite"}""" },
            { """{"ok": false, "motivo": "fuera_del_peru"}""" },
            { "<html>Mantenimiento</html>" },
            { "" },
            { throw ErrorConsulta.sinConexion(IOException("sin red"), "relevo_ana") },
            { throw ErrorConsulta.porCodigo(503) },
        )
        for (falla in fallas) {
            val b = Banco(this)
            b.responder = falla
            var pantalla = b.abrir()
            runCurrent()
            assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
            // ni con la app abierta ni al volver a abrirla
            pasan(30)
            pantalla.cancel()
            pantalla = b.abrir()
            pasan(29)
            assertEquals(2, b.mandados.size)
            // a la hora, otra vez los dos: el de ayer tampoco llego
            b.responder = { ACEPTADO }
            pasan(1)
            assertEquals(listOf(D21, D22, D21, D22), b.mandados.map { it.fecha })
            pantalla.cancel()
        }
    }

    @Test
    fun sin_poder_leer_ana_no_manda_nada_y_la_vuelve_a_pedir_a_los_12_minutos() = runTest {
        val fallas = listOf<suspend (LocalDate) -> ReporteAna?>({ null }, { throw IOException("ANA no responde") })
        for (falla in fallas) {
            val b = Banco(this)
            b.reporte = falla
            var pantalla = b.abrir()
            // ni con la app abierta ni al volver a abrirla se pide otra vez enseguida
            pasan(6)
            pantalla.cancel()
            pantalla = b.abrir()
            pasan(5)
            assertEquals(listOf(D22), b.leidos.map { it.second })
            pasan(1)
            assertEquals(listOf(D22, D22), b.leidos.map { it.second })
            assertTrue(b.mandados.isEmpty())
            // vuelve la senal: en el siguiente intento van los dos, sin esperar a la hora
            b.reporte = { f -> b.con(f, 3) }
            pasan(12)
            assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
            pantalla.cancel()
        }
    }

    @Test
    fun sin_poder_leer_el_de_ayer_manda_igual_el_de_hoy_y_el_de_ayer_va_en_la_siguiente() = runTest {
        val b = Banco(this)
        b.reporte = { f -> if (f == D21) null else b.con(f, 3) }
        b.abrir()
        runCurrent()
        assertEquals(listOf(Mandado(0, D22, 3)), b.mandados)
        pasan(59)
        assertEquals(1, b.leidos.count { it.second == D21 })
        b.reporte = { f -> b.con(f, 3) }
        pasan(1)
        assertEquals(listOf(Mandado(60, D21, 3), Mandado(60, D22, 3)), b.mandados.drop(1))
    }

    @Test
    fun nunca_pasa_de_6_envios_en_una_hora() = runTest {
        // cinco intentos de la ultima hora (el relevo solo no llega a tantos: es el freno por si algo anda mal)
        val previos = listOf(55L, 45L, 35L, 25L, 15L).map { EnvioAna(D21.toString(), MANANA - it * MIN, ok = false) }
        val b = Banco(this, disco = RelevoAna.escribirRegistro(previos))
        b.reporte = { f -> b.con(f, if (f == D22) 0 else 3) }
        b.abrir()
        pasan(3 * 60)
        val todos = previos.map { (it.ms - MANANA) / MIN } + b.mandados.map { it.min }
        assertTrue(b.mandados.isNotEmpty())
        for (m in todos) assertTrue("$todos", todos.count { it in m until m + 60 } <= RelevoAna.TOPE)
        // con seis en la hora no manda (ni lee ANA) hasta que quepa otro
        val c = Banco(this, disco = RelevoAna.escribirRegistro(previos.map { it.copy(ms = it.ms + testScheduler.currentTime) } + EnvioAna(D21.toString(), MANANA + testScheduler.currentTime - 5 * MIN, ok = false)))
        val inicio = c.minuto()
        c.abrir()
        pasan(4)
        assertTrue(c.mandados.isEmpty() && c.leidos.isEmpty())
        pasan(1)
        assertEquals(inicio + 5, c.mandados.first().min)
    }

    @Test
    fun lo_guardado_en_disco_vale_al_abrir_otra_vez_la_app_desde_cero() = runTest {
        val b = Banco(this)
        b.abrir().let { pantalla -> runCurrent(); pantalla.cancel() }
        assertEquals(2, b.mandados.size)
        assertEquals(
            listOf(EnvioAna("2026-12-21", MANANA, ok = true), EnvioAna("2026-12-22", MANANA, ok = true)),
            RelevoAna.leerRegistro(b.disco, b.ahora()),
        )
        // otro proceso con el mismo disco: a los 20 min, nada
        pasan(20)
        val pantalla = b.abrir(b.nuevo())
        runCurrent()
        assertEquals(2, b.mandados.size)
        pantalla.cancel()
        pasan(30)
        b.abrir(b.nuevo())
        runCurrent()
        assertEquals(listOf(Mandado(50, D22, 3)), b.mandados.drop(2))
    }

    // ---- una sola pasada a la vez y nada en segundo plano ----

    @Test
    fun varias_pantallas_a_la_vez_no_mandan_dos_veces() = runTest {
        val b = Banco(this)
        var enCurso = 0
        var maximo = 0
        b.reporte = { f -> enCurso++; maximo = maxOf(maximo, enCurso); delay(5_000); enCurso--; b.con(f, 3) }
        b.responder = { enCurso++; maximo = maxOf(maximo, enCurso); delay(5_000); enCurso--; ACEPTADO }
        repeat(3) { b.abrir() }
        pasan(5)
        assertEquals(listOf(D21, D22), b.mandados.map { it.fecha })
        assertEquals(2, b.leidos.size)
        assertEquals(1, maximo)
        pasan(60)
        assertEquals(listOf(D21, D22, D22), b.mandados.map { it.fecha })
        assertEquals(1, maximo)
    }

    @Test
    fun con_la_app_en_segundo_plano_no_lee_ni_manda() = runTest {
        val b = Banco(this)
        val pantalla = b.abrir()
        runCurrent()
        pantalla.cancel()
        pasan(10 * 60)
        assertEquals(2, b.mandados.size)
        assertEquals(2, b.leidos.size)
        // se fue mientras leia ANA: la lectura termina, pero ya no se manda
        val c = Banco(this)
        val lectura = CompletableDeferred<Unit>()
        c.reporte = { f -> lectura.await(); c.con(f, 3) }
        val otra = c.abrir()
        runCurrent()
        assertEquals(1, c.leidos.size)
        otra.cancel()
        runCurrent()
        lectura.complete(Unit)
        pasan(10 * 60)
        assertTrue(c.mandados.isEmpty())
        assertEquals(1, c.leidos.size)
    }

    @Test
    fun un_envio_a_medias_termina_aunque_la_pantalla_se_cierre_y_no_se_repite() = runTest {
        val b = Banco(this, disco = RelevoAna.escribirRegistro(listOf(EnvioAna(D21.toString(), MANANA - 60 * MIN, ok = true))))
        val respuesta = CompletableDeferred<String>()
        b.responder = { respuesta.await() }
        val pantalla = b.abrir()
        runCurrent()
        assertEquals(listOf(D22), b.mandados.map { it.fecha })
        // al mandar ya quedo anotado, por si la app se cierra del todo
        assertEquals(EnvioAna("2026-12-22", MANANA, ok = false), RelevoAna.leerRegistro(b.disco, b.ahora()).last())
        // rota el telefono: la pantalla nueva espera a que termine el envio y no lo repite
        pantalla.cancel()
        val nueva = b.abrir()
        runCurrent()
        assertEquals(1, b.mandados.size)
        respuesta.complete(ACEPTADO)
        pasan(1)
        assertEquals(1, b.mandados.size)
        assertEquals(EnvioAna("2026-12-22", MANANA, ok = true), RelevoAna.leerRegistro(b.disco, b.ahora()).last())
        nueva.cancel()
    }

    @Test
    fun sigue_el_ciclo_de_vida_de_la_actividad() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val b = Banco(this)
            val actividad = object : LifecycleOwner {
                val registro = LifecycleRegistry.createUnsafe(this)
                override val lifecycle: Lifecycle get() = registro
            }
            actividad.registro.currentState = Lifecycle.State.CREATED
            backgroundScope.launch { b.relevo.seguir(actividad.lifecycle) }
            // creada pero sin verse: nada
            pasan(60)
            assertTrue(b.leidos.isEmpty() && b.mandados.isEmpty())
            // en pantalla: al abrir y cada hora
            actividad.registro.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(listOf(60L, 60L), b.mandados.map { it.min })
            actividad.registro.currentState = Lifecycle.State.RESUMED
            pasan(60)
            assertEquals(listOf(60L, 60L, 120L), b.mandados.map { it.min })
            // en segundo plano (onStop): nada en 5 horas
            actividad.registro.currentState = Lifecycle.State.CREATED
            pasan(5 * 60)
            assertEquals(3, b.mandados.size)
            assertEquals(3, b.leidos.size)
            // de vuelta: enseguida
            actividad.registro.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(420L, b.mandados.last().min)
            // y cerrada del todo, nunca mas
            val antes = b.mandados.size
            actividad.registro.currentState = Lifecycle.State.DESTROYED
            pasan(3 * 60)
            assertEquals(antes, b.mandados.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ---- ningun error sale de aca ----

    @Test
    fun ningun_error_sale_del_relevo_y_sigue_en_la_siguiente_hora() = runTest {
        val roto: () -> Nothing = { throw NoClassDefFoundError("algo que nadie espera") }
        val b = Banco(this)
        b.reporte = { roto() }
        val pantalla = b.abrir()
        pasan(1)
        assertTrue(pantalla.isActive)
        assertTrue(b.mandados.isEmpty())
        b.reporte = { f -> b.con(f, 3) }
        b.latidos = { roto() }
        pasan(60)
        assertTrue(pantalla.isActive)
        b.latidos = { emptyList() }
        b.responder = { throw IllegalStateException("fallo raro") }
        pasan(60)
        assertTrue(pantalla.isActive)
        assertTrue(b.mandados.isNotEmpty())
        // si no se puede saber la opcion, no se manda nada y tampoco se cae
        val c = Banco(this)
        val sinOpcion = c.nuevo(flow { throw IOException("ajustes ilegibles") })
        val otra = c.abrir(sinOpcion)
        pasan(120)
        assertTrue(otra.isCompleted && !otra.isCancelled)
        assertFalse(c.mandados.isNotEmpty() || c.leidos.isNotEmpty())
    }
}
