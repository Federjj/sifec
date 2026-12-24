package pe.simpac.app

import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pe.simpac.app.ServidorLocal.Peticion
import pe.simpac.app.ServidorLocal.Respuesta
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteAna
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.EnvioRelevoAna
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.Repositorio
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.EnvioAna
import pe.simpac.app.dominio.RelevoAna
import pe.simpac.app.dominio.Tiempo

/**
 * El relevo de ANA contra servidores locales (nunca ANA ni Supabase): el envio a la funcion de la base, la lectura que
 * comparten la pantalla y el relevo sin pedir dos veces el mismo reporte, que una copia vieja no se manda y que el relevo no
 * frena ni pausa a las pantallas; y la columna `origen` de las lecturas, con respaldo si la base no la tiene.
 */
class RelevoAnaEnvioTest {
    private lateinit var carpeta: File
    private lateinit var cache: CacheDisco

    // las fechas de hoy y de ayer en el Peru: el plazo de las copias se mide con la hora real
    private val ahora = System.currentTimeMillis()
    private val hoy: LocalDate = Tiempo.hoyPeru(ahora)
    private val ayer: LocalDate = hoy.minusDays(1)

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-relevo-prueba").toFile()
        cache = CacheDisco(carpeta)
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    private fun repositorio(base: String = "", ana: String = "") =
        Repositorio(ClienteSupabase(base, if (base.isEmpty()) "" else "clave-publicable"), ClienteApi(), cache, ana = ClienteAna(ana))

    private fun ddmm(f: LocalDate) = "%02d/%02d/%04d".format(f.dayOfMonth, f.monthValue, f.year)
    private fun de(p: Peticion): LocalDate = if (p.cuerpo.contains(ddmm(hoy))) hoy else ayer
    private fun ServidorLocal.pedidos(f: LocalDate) = peticiones.count { de(it) == f }

    /** Para hoy, la copia real del 22 dic; para ayer, la del 21. */
    private fun copias(p: Peticion) = Respuesta(200, CopiasAna.texto(if (de(p) == hoy) CopiasAna.HOY else CopiasAna.AYER))

    // ---- el envio ----

    @Test
    fun el_envio_va_a_la_funcion_de_la_base_con_la_clave_publicable_y_nada_mas() {
        ServidorLocal { Respuesta(200, """{"ok": true, "nuevos": 129}""") }.use { s ->
            val cuerpo = RelevoAna.cuerpo(hoy, CopiasAna.filas(CopiasAna.HOY), "2.3")
            val r = runBlocking { repositorio(s.base).enviarRelevo(cuerpo) }
            assertTrue(RelevoAna.aceptado(r))
            val p = s.peticiones.single()
            assertEquals("POST", p.metodo)
            assertEquals("/rest/v1/rpc/relevo_ana", p.ruta)
            assertTrue(p.params.isEmpty())
            assertEquals("clave-publicable", p.cabeceras["apikey"])
            assertEquals("Bearer clave-publicable", p.cabeceras["authorization"])
            assertEquals("application/json; charset=utf-8", p.cabeceras["content-type"])
            assertEquals("SIFEC-Android", p.cabeceras["user-agent"])
            assertEquals(cuerpo, p.cuerpo)
            // ninguna otra cabecera propia: ni sesion, ni un identificador del telefono
            assertEquals(
                setOf("apikey", "authorization", "accept", "user-agent", "content-type", "content-length", "host", "connection", "accept-encoding"),
                p.cabeceras.keys,
            )
        }
    }

    @Test
    fun el_envio_es_un_solo_intento() {
        val respuestas = listOf<(Peticion) -> Respuesta?>({ Respuesta(503, "") }, { null }, { Respuesta(404, """{"code":"PGRST202"}""") })
        for (responder in respuestas) {
            ServidorLocal(responder).use { s ->
                val fallo = runCatching { runBlocking { repositorio(s.base).enviarRelevo("{}") } }.exceptionOrNull()
                assertTrue("$fallo", fallo is ErrorConsulta)
                Thread.sleep(200)
                assertEquals(1, s.peticiones.size)
            }
        }
        // sin configurar no va a la red
        assertTrue(runCatching { runBlocking { repositorio().enviarRelevo("{}") } }.exceptionOrNull() is ErrorConsulta)
    }

    // ---- la lectura que comparten la pantalla y el relevo ----

    @Test
    fun la_pantalla_y_el_relevo_leen_una_sola_vez_cada_reporte() {
        // a la vez: el segundo espera al primero y usa su copia
        ServidorLocal { p -> Thread.sleep(300); copias(p) }.use { ana ->
            val repo = repositorio(ana = ana.base)
            runBlocking {
                val pantallas = List(3) { async(Dispatchers.Default) { repo.anaDirecto() } }
                val relevo = async(Dispatchers.Default) { repo.reporteRelevo(hoy) to repo.reporteRelevo(ayer) }
                pantallas.forEach { assertTrue(it.await().respondio) }
                val (deHoy, deAyer) = relevo.await()
                // las filas tal como las mando ANA, para mandarlas igual
                assertEquals(CopiasAna.filas(CopiasAna.HOY), deHoy!!.crudas)
                assertEquals(CopiasAna.filas(CopiasAna.AYER), deAyer!!.crudas)
            }
            assertEquals(1, ana.pedidos(hoy))
            assertEquals(1, ana.pedidos(ayer))
            // y despues, mientras la lectura esta fresca, tampoco se repite
            runBlocking { repo.reporteRelevo(hoy); repo.anaDirecto() }
            assertEquals(2, ana.peticiones.size)
        }
    }

    @Test
    fun una_copia_vieja_o_de_respaldo_no_se_manda() {
        ServidorLocal { Respuesta(503, "") }.use { ana ->
            runBlocking {
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 20 * 60_000L)
                // a la pantalla le sirve de respaldo; para el relevo seria mandar como de ahora lo que ANA decia antes
                assertNull(repositorio(ana = ana.base).reporteRelevo(hoy))
                assertTrue(repositorio(ana = ana.base).anaDirecto().hoy.deCache)
                assertNull(repositorio(ana = ana.base).reporteRelevo(ayer)) // sin copia
                // la de hace 10 min, si (la misma con que se pinta la pantalla)
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 10 * 60_000L)
                assertEquals(129, repositorio(ana = ana.base).reporteRelevo(hoy)!!.crudas.size)
            }
        }
        ServidorLocal(::copias).use { ana ->
            runBlocking {
                // la de ayer le dura 6 h a la pantalla, pero el relevo la vuelve a leer
                cache.guardar(AnaDirecta.clave(ayer), CopiasAna.texto(CopiasAna.AYER), ahora - 60 * 60_000L)
                assertNotNull(repositorio(ana = ana.base).reporteRelevo(ayer))
                assertEquals(1, ana.pedidos(ayer))
                // una guardada con la hora adelantada (se corrigio la del telefono) no pasa por fresca
                cache.guardar(AnaDirecta.clave(ayer), CopiasAna.texto(CopiasAna.AYER), ahora + 3 * 60 * 60_000L)
                assertNotNull(repositorio(ana = ana.base).reporteRelevo(ayer))
                assertEquals(2, ana.pedidos(ayer))
            }
        }
    }

    @Test
    fun una_falla_del_relevo_no_deja_en_pausa_a_la_pantalla() {
        var cae = true
        ServidorLocal { p -> if (cae) Respuesta(503, "") else copias(p) }.use { ana ->
            val repo = repositorio(ana = ana.base)
            runBlocking {
                assertNull(repo.reporteRelevo(hoy))
                cae = false
                assertTrue(repo.anaDirecto().respondio)
                // al reves, el relevo si respeta la pausa de la pantalla: ANA no respondio hace poco
                carpeta.listFiles()?.forEach { it.delete() }
                cae = true
                assertFalse(repo.anaDirecto().respondio)
                val antes = ana.peticiones.size
                cae = false
                assertNull(repo.reporteRelevo(hoy))
                assertEquals(antes, ana.peticiones.size)
            }
        }
    }

    @Test
    fun quien_esperaba_a_un_pedido_que_fallo_no_lo_repite() {
        ServidorLocal { Thread.sleep(400); Respuesta(503, "") }.use { ana ->
            val repo = repositorio(ana = ana.base)
            runBlocking {
                val relevo = async(Dispatchers.Default) { repo.reporteRelevo(hoy) }
                while (ana.peticiones.isEmpty()) delay(10)
                val pantalla = async(Dispatchers.Default) { repo.anaDirecto() }
                assertNull(relevo.await())
                assertFalse(pantalla.await().respondio)
            }
            assertEquals(1, ana.pedidos(hoy))
        }
    }

    @Test
    fun la_pantalla_con_su_copia_no_espera_a_que_el_relevo_termine_de_leer() {
        val soltar = CountDownLatch(1)
        ServidorLocal { p -> soltar.await(20, TimeUnit.SECONDS); copias(p) }.use { ana ->
            val repo = repositorio(ana = ana.base)
            runBlocking {
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 5 * 60_000L)
                // la de ayer, guardada con ese dia ya terminado (AnaDirecta.plazoCopia)
                val hoyEmpezo = hoy.atStartOfDay(Tiempo.ZONA_PERU).toInstant().toEpochMilli()
                cache.guardar(AnaDirecta.clave(ayer), CopiasAna.texto(CopiasAna.AYER), maxOf(ahora - 3 * 60 * 60_000L, hoyEmpezo))
                val relevo = async(Dispatchers.Default) { repo.reporteRelevo(ayer) }
                while (ana.peticiones.isEmpty()) delay(10)
                // ANA todavia no responde al relevo: la pantalla sigue con sus copias
                assertTrue(withTimeout(5_000) { repo.anaDirecto() }.respondio)
                soltar.countDown()
                assertNotNull(relevo.await())
            }
        }
    }

    // ---- de punta a punta ----

    @Test
    fun de_punta_a_punta_manda_ayer_y_hoy_tal_cual_y_lo_anota_en_disco() {
        val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        ServidorLocal(::copias).use { ana ->
            ServidorLocal { p -> Respuesta(200, if (p.metodo == "GET") "[]" else """{"ok": true, "nuevos": 1}""") }.use { s ->
                val repo = repositorio(s.base, ana.base)
                fun relevo() = EnvioRelevoAna.de(repo, cache, flowOf(true), "2.3", alcance)
                fun envios() = s.peticiones.filter { it.metodo == "POST" }
                runBlocking {
                    val pantalla = launch(Dispatchers.Default) { relevo().mientrasEnPantalla() }
                    withTimeout(20_000) { while (intentos().count { it.ok } < 2) delay(20) }
                    pantalla.cancel()
                    assertEquals(listOf("/rest/v1/rpc/relevo_ana", "/rest/v1/rpc/relevo_ana"), envios().map { it.ruta })
                    assertEquals(RelevoAna.cuerpo(ayer, CopiasAna.filas(CopiasAna.AYER), "2.3"), envios()[0].cuerpo)
                    assertEquals(RelevoAna.cuerpo(hoy, CopiasAna.filas(CopiasAna.HOY), "2.3"), envios()[1].cuerpo)
                    // los latidos del servidor se miraron antes
                    assertEquals("/rest/v1/latido", s.peticiones.first().ruta)
                    // otra vez la app desde cero: lo anotado en disco dice que todavia no toca
                    val otra = launch(Dispatchers.Default) { relevo().mientrasEnPantalla() }
                    delay(500)
                    otra.cancel()
                    assertEquals(2, envios().size)
                    assertEquals(2, ana.peticiones.size)
                }
            }
        }
        alcance.cancel()
    }

    private suspend fun intentos(): List<EnvioAna> = RelevoAna.leerRegistro(cache.leer(RelevoAna.CLAVE)?.first, System.currentTimeMillis())

    // ---- de donde llego cada lectura (la columna origen) ----

    private val FILA = """{"estacion":"Mashcón","rio":"Mashcon","departamento":"Cajamarca","fecha":"2026-12-22","hora":"18:00","valor":2.83,"unidad":"m³/s"}"""

    @Test
    fun las_lecturas_del_servidor_dicen_de_donde_llegaron() {
        ServidorLocal { Respuesta(200, "[${FILA.dropLast(1)},\"origen\":\"comunidad\"},${FILA.dropLast(1)},\"origen\":null}]") }.use { s ->
            runBlocking {
                val repo = repositorio(s.base)
                assertEquals(listOf("comunidad", null), repo.caudales().dato.map { it.origen })
                assertEquals("comunidad", repo.ultimaLecturaDeEstacion("Mashcón", "Mashcon").dato!!.origen)
                assertEquals("comunidad", repo.ultimasLecturasRio("Mashcon", listOf("Mashcón"), Instant.parse("2026-12-23T15:00:00Z").toEpochMilli()).dato.first().origen)
            }
            assertEquals(3, s.peticiones.size)
            assertTrue(s.peticiones.all { it.params["select"]!!.endsWith(",origen") })
        }
    }

    @Test
    fun en_una_base_sin_esa_columna_se_leen_igual_como_de_ana_directo() {
        ServidorLocal { p ->
            if (p.params["select"].orEmpty().contains("origen")) Respuesta(400, """{"code":"42703","message":"column caudal_actual.origen does not exist"}""")
            else Respuesta(200, "[$FILA]")
        }.use { s ->
            runBlocking {
                val repo = repositorio(s.base)
                val c = repo.caudales().dato.single()
                assertEquals("Mashcón", c.estacion)
                assertNull(c.origen)
                assertEquals("Mashcón", repo.ultimaLecturaDeEstacion("Mashcón").dato!!.estacion)
            }
            // cada consulta, con la columna y despues sin ella; con los mismos filtros
            assertEquals(4, s.peticiones.size)
            assertEquals(s.peticiones[0].params - "select", s.peticiones[1].params - "select")
        }
        // otra falla no se confunde con la columna que falta
        ServidorLocal { Respuesta(400, """{"code":"42P01"}""") }.use { s ->
            carpeta.listFiles()?.forEach { it.delete() }
            assertTrue(runCatching { runBlocking { repositorio(s.base).caudales() } }.isFailure)
            assertEquals(1, s.peticiones.size)
        }
    }
}
