package pe.simpac.app

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ClienteAna
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Repositorio
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.EstadoReporte
import pe.simpac.app.dominio.Tiempo

/**
 * El reporte de ANA pedido desde el telefono (Repositorio.anaDirecto y caudalesConAna, data/ClienteAna) contra un servidor
 * local que responde las copias reales (nunca ANA): el pedido literal del servidor de SIFEC, la copia en disco de cada fecha
 * con su plazo (hoy 15 min, ayer 6 h), lo que pasa si ANA falla o responde algo raro, y que con el servidor al dia no se
 * pide nada.
 */
class RepositorioAnaTest {
    /** Un pedido: metodo, ruta, cabeceras (en minusculas) y cuerpo. */
    private class Pedido(val metodo: String, val ruta: String, val cabeceras: Map<String, String>, val cuerpo: String)

    /** Una respuesta: el codigo y el cuerpo. */
    private class Respuesta(val codigo: Int, val cuerpo: String)

    /** Lee cada POST entero (con su cuerpo de Content-Length), lo guarda y responde lo que diga `responder`. */
    private class Servidor(private val responder: (Pedido) -> Respuesta) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val url = "http://127.0.0.1:${socket.localPort}/onrh/ServicioReportes.asmx/ReporteNacionalCaudal"
        val pedidos = CopyOnWriteArrayList<Pedido>()

        init {
            thread(isDaemon = true, name = "servidor-ana") {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { atender(s) }
                }
            }
        }

        /** Una linea terminada en CRLF, en ISO-8859-1 (sin leer de mas: despues viene el cuerpo). */
        private fun linea(entrada: InputStream): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = entrada.read()
                if (c == -1) return if (b.size() == 0) null else b.toString("ISO-8859-1")
                if (c == '\n'.code) return b.toString("ISO-8859-1").removeSuffix("\r")
                b.write(c)
            }
        }

        private fun atender(s: Socket) {
            try {
                s.use {
                    val entrada = s.getInputStream()
                    val primera = linea(entrada)
                    if (primera.isNullOrEmpty()) return
                    val cabeceras = LinkedHashMap<String, String>()
                    while (true) {
                        val l = linea(entrada) ?: return
                        if (l.isEmpty()) break
                        cabeceras[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim()
                    }
                    val largo = cabeceras["content-length"]?.toIntOrNull() ?: 0
                    val cuerpo = ByteArray(largo)
                    var leidos = 0
                    while (leidos < largo) {
                        val n = entrada.read(cuerpo, leidos, largo - leidos)
                        if (n == -1) break
                        leidos += n
                    }
                    val partes = primera.split(" ")
                    val pedido = Pedido(partes[0], partes[1], cabeceras, String(cuerpo, 0, leidos, Charsets.UTF_8))
                    pedidos.add(pedido)
                    val r = responder(pedido)
                    val bytes = r.cuerpo.toByteArray(Charsets.UTF_8)
                    val cabecera = "HTTP/1.1 ${r.codigo} Prueba\r\nContent-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().apply {
                        write(cabecera.toByteArray(Charsets.ISO_8859_1))
                        write(bytes)
                        flush()
                    }
                }
            } catch (_: Exception) {
                // el cliente corto la conexion
            }
        }

        override fun close() = socket.close()
    }

    private lateinit var carpeta: File
    private lateinit var cache: CacheDisco

    // las fechas de hoy y ayer en el Peru, con la hora de la prueba: el plazo de las copias se mide con la hora real
    private val ahora = System.currentTimeMillis()
    private val hoy: LocalDate = Tiempo.hoyPeru(ahora)
    private val ayer: LocalDate = hoy.minusDays(1)

    @Before
    fun preparar() {
        carpeta = Files.createTempDirectory("sifec-ana-prueba").toFile()
        cache = CacheDisco(carpeta)
    }

    @After
    fun limpiar() {
        carpeta.deleteRecursively()
    }

    /** Un repositorio sin Supabase (nada de esto lo usa) con el reporte de ANA en `url`. */
    private fun repositorio(url: String) = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache, ana = ClienteAna(url))

    /** dd/mm/aaaa, como va en el cuerpo. */
    private fun ddmm(f: LocalDate) = "%02d/%02d/%04d".format(f.dayOfMonth, f.monthValue, f.year)

    /** Responde para hoy la copia real del 22 dic y para ayer la del 21 dic. */
    private fun copias(p: Pedido): Respuesta = when {
        p.cuerpo.contains(ddmm(hoy)) -> Respuesta(200, CopiasAna.texto(CopiasAna.HOY))
        p.cuerpo.contains(ddmm(ayer)) -> Respuesta(200, CopiasAna.texto(CopiasAna.AYER))
        else -> Respuesta(404, "")
    }

    private fun pedidosDe(s: Servidor, f: LocalDate) = s.pedidos.count { it.cuerpo.contains(ddmm(f)) }

    @Test
    fun pide_el_reporte_de_hoy_y_de_ayer_como_el_servidor_de_sifec() {
        Servidor(::copias).use { s ->
            val l = runBlocking { repositorio(s.url).anaDirecto(ahora) }
            assertTrue(l.respondio)
            assertEquals(EstadoReporte.COMPLETO, l.hoy.estado)
            assertEquals(EstadoReporte.COMPLETO, l.ayer.estado)
            assertFalse(l.hoy.deCache)
            assertEquals(143, l.caudales.size)
            // dos POST, uno por fecha, con el cuerpo literal y el Content-Type del servidor (connectors/ana.py)
            assertEquals(2, s.pedidos.size)
            for (p in s.pedidos) {
                assertEquals("POST", p.metodo)
                assertEquals("/onrh/ServicioReportes.asmx/ReporteNacionalCaudal", p.ruta)
                assertEquals("application/json; charset=UTF-8", p.cabeceras["content-type"])
                // nada de la persona: ni claves, ni sesion, ni posicion
                assertNull(p.cabeceras["authorization"])
                assertNull(p.cabeceras["apikey"])
                assertNull(p.cabeceras["cookie"])
            }
            assertEquals(
                setOf(
                    "{pTipoRPT:1, pFecha:\"${ddmm(hoy)}\",pCodAAA:\"00\",pCodALA:\"00\",pCodUbigeo:\"00\"}",
                    "{pTipoRPT:1, pFecha:\"${ddmm(ayer)}\",pCodAAA:\"00\",pCodALA:\"00\",pCodUbigeo:\"00\"}",
                ),
                s.pedidos.map { it.cuerpo }.toSet(),
            )
            // cada reporte queda en disco con su fecha
            assertTrue(runBlocking { cache.leer(AnaDirecta.clave(hoy)) } != null)
            assertTrue(runBlocking { cache.leer(AnaDirecta.clave(ayer)) } != null)
        }
    }

    @Test
    fun la_copia_de_hoy_dura_15_minutos_y_la_de_ayer_6_horas() {
        Servidor(::copias).use { s ->
            runBlocking {
                // las dos copias dentro de su plazo: no se pide nada (la de ayer, guardada con ese dia ya terminado)
                val hoyEmpezo = hoy.atStartOfDay(Tiempo.ZONA_PERU).toInstant().toEpochMilli()
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 10 * 60_000L)
                cache.guardar(AnaDirecta.clave(ayer), CopiasAna.texto(CopiasAna.AYER), maxOf(ahora - 5 * 60 * 60_000L, hoyEmpezo))
                val l = repositorio(s.url).anaDirecto(ahora)
                assertEquals(0, s.pedidos.size)
                assertTrue(l.respondio)
                assertFalse(l.hoy.deCache)
                assertEquals(ahora - 10 * 60_000L, l.hoy.obtenidoEn)
                // la lectura lleva la hora de la copia (ts_captura)
                assertEquals(ahora - 10 * 60_000L, Tiempo.parsearMs(l.hoy.caudales.first().ts_captura))
                // la de hoy con 20 min: se vuelve a pedir solo la de hoy
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 20 * 60_000L)
                repositorio(s.url).anaDirecto(ahora)
                assertEquals(1, pedidosDe(s, hoy))
                assertEquals(0, pedidosDe(s, ayer))
                // la de ayer con 7 h: tambien
                cache.guardar(AnaDirecta.clave(ayer), CopiasAna.texto(CopiasAna.AYER), ahora - 7 * 60 * 60_000L)
                repositorio(s.url).anaDirecto(ahora)
                assertEquals(1, pedidosDe(s, ayer))
            }
        }
    }

    @Test
    fun la_copia_de_ayer_guardada_antes_de_medianoche_vale_lo_que_la_de_hoy() {
        val dia = LocalDate.of(2026, 12, 22)
        fun ms(t: String) = Tiempo.parsearMs(t)!!
        val seisHoras = AnaDirecta.PLAZO_AYER_MS
        // guardada a las 20:00, cuando el 22 era hoy: le faltan las ultimas horas del dia
        assertEquals(AnaDirecta.PLAZO_HOY_MS, AnaDirecta.plazoCopia(dia, ms("2026-12-22T20:00:00-05:00"), seisHoras))
        assertEquals(AnaDirecta.PLAZO_HOY_MS, AnaDirecta.plazoCopia(dia, ms("2026-12-22T23:59:59-05:00"), seisHoras))
        // con el dia ya terminado, su plazo entero
        assertEquals(seisHoras, AnaDirecta.plazoCopia(dia, ms("2026-12-23T00:00:00-05:00"), seisHoras))
        assertEquals(seisHoras, AnaDirecta.plazoCopia(dia, ms("2026-12-23T04:00:00-05:00"), seisHoras))
        // y la de hoy no cambia
        assertEquals(AnaDirecta.PLAZO_HOY_MS, AnaDirecta.plazoCopia(dia, ms("2026-12-22T10:00:00-05:00"), AnaDirecta.PLAZO_HOY_MS))
    }

    @Test
    fun si_ana_falla_vale_la_copia_y_sin_copia_el_reporte_no_cuenta() {
        var hoyFalla = true
        Servidor { p -> if (hoyFalla && p.cuerpo.contains(ddmm(hoy))) Respuesta(503, "") else copias(p) }.use { s ->
            runBlocking {
                // sin copia de hoy: el de hoy queda en error y no alcanza el de ayer
                val repo = repositorio(s.url)
                val l = repo.anaDirecto(ahora)
                assertEquals(EstadoReporte.ERROR, l.hoy.estado)
                assertEquals(EstadoReporte.COMPLETO, l.ayer.estado)
                assertFalse(l.respondio)
                assertTrue(l.caudales.isEmpty())
                // tras la falla no se vuelve a pedir enseguida (la de ayer tiene copia al dia)
                val antes = s.pedidos.size
                repo.anaDirecto(ahora)
                assertEquals(antes, s.pedidos.size)
                // con una copia de hoy de hace 1 h: vale la copia (deCache), con su hora
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 60 * 60_000L)
                val conCopia = repositorio(s.url).anaDirecto(ahora)
                assertTrue(conCopia.respondio)
                assertTrue(conCopia.hoy.deCache)
                assertEquals(ahora - 60 * 60_000L, conCopia.hoy.obtenidoEn)
                // ANA vuelve: un repositorio nuevo (la app abierta mas tarde) la vuelve a pedir
                hoyFalla = false
                val vuelta = repositorio(s.url).anaDirecto(ahora)
                assertFalse(vuelta.hoy.deCache)
                assertTrue(vuelta.respondio)
            }
        }
    }

    @Test
    fun una_respuesta_rara_no_es_un_reporte_vacio_ni_se_guarda() {
        val raras = listOf(
            "<!DOCTYPE html><html><body>Mantenimiento</body></html>",
            """{"d": null}""",
            """{"d": [{"ESTACION": "Mashcón"}]}""",
            (1..5001).joinToString(",", """{"d":[""", "]}") { """{"ESTACION":"E$it","VALOR":"1"}""" },
        )
        for (rara in raras) {
            Servidor { p -> if (p.cuerpo.contains(ddmm(hoy))) Respuesta(200, rara) else copias(p) }.use { s ->
                val l = runBlocking { repositorio(s.url).anaDirecto(ahora) }
                assertEquals(rara.take(40), EstadoReporte.ERROR, l.hoy.estado)
                assertFalse(l.respondio)
                assertNull(runBlocking { cache.leer(AnaDirecta.clave(hoy)) })
            }
        }
        // la lista vacia si vale (de madrugada): con el de ayer completo, quedan las lecturas de ayer
        Servidor { p -> if (p.cuerpo.contains(ddmm(hoy))) Respuesta(200, """{"d":[]}""") else copias(p) }.use { s ->
            carpeta.listFiles()?.forEach { it.delete() }
            val l = runBlocking { repositorio(s.url).anaDirecto(ahora) }
            assertEquals(EstadoReporte.VACIO, l.hoy.estado)
            assertTrue(l.respondio)
            assertEquals(142, l.caudales.size)
        }
    }

    @Test
    fun con_el_servidor_al_dia_no_se_pide_nada_a_ana() {
        Servidor(::copias).use { s ->
            runBlocking {
                // medido hace 30 min, con nivel de alerta, y la ingesta sin fallas
                val medido = java.time.Instant.ofEpochMilli(ahora - 30 * 60_000L).atZone(Tiempo.ZONA_PERU)
                val fila = CaudalActual(
                    estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = medido.toLocalDate().toString(),
                    hora = "%02d:%02d".format(medido.hour, medido.minute), valor = 2.83, unidad = "m³/s", umbral_alerta = 14.0,
                    umbral_emergencia = 18.0, estado = "normal",
                )
                val latidos = Resultado(listOf(Latido("ingesta", java.time.Instant.ofEpochMilli(ahora).toString(), JsonSifec.parseToJsonElement("""{"fallas":[]}"""))), ahora, false)
                val alDia = repositorio(s.url).caudalesConAna(Resultado(listOf(fila), ahora, false), latidos, ahora)
                assertEquals(0, s.pedidos.size)
                assertEquals(listOf(fila), alDia.caudales)
                assertNull(alDia.lectura)
                assertFalse(alDia.enUso)
                // caudal_actual vacia (como desde el 19 dic): se lee ANA y se junta
                val vacia = repositorio(s.url).caudalesConAna(Resultado(emptyList(), ahora, false), latidos, ahora)
                assertEquals(2, s.pedidos.size)
                assertTrue(vacia.enUso)
                assertEquals(143, vacia.caudales.size)
            }
        }
    }

    @Test
    fun al_leer_el_reporte_de_hoy_se_borran_las_copias_de_los_dias_de_antes_de_ayer() {
        Servidor(::copias).use { s ->
            runBlocking {
                // las copias de los dias en que la app se uso (solo se leen la de hoy y la de ayer; cada una pesa ~75 kB)
                val viejas = (2L..31L).map { hoy.minusDays(it) }
                for (f in viejas) cache.guardar(AnaDirecta.clave(f), CopiasAna.texto(CopiasAna.AYER), ahora - 86_400_000L)
                val repo = repositorio(s.url)
                repo.anaDirecto(ahora)
                // quedan la de hoy y la de ayer; las de antes se borran
                assertNotNull(cache.leer(AnaDirecta.clave(hoy)))
                assertNotNull(cache.leer(AnaDirecta.clave(ayer)))
                for (f in viejas) assertNull(f.toString(), cache.leer(AnaDirecta.clave(f)))
                assertEquals(2, carpeta.listFiles()!!.count { it.name.endsWith(".json") })
                // con ANA caida y la copia de hoy de respaldo, no se borra nada (lo de hoy no se volvio a leer)
                cache.guardar(AnaDirecta.clave(hoy.minusDays(2)), CopiasAna.texto(CopiasAna.AYER), ahora - 86_400_000L)
                cache.guardar(AnaDirecta.clave(hoy), CopiasAna.texto(CopiasAna.HOY), ahora - 60 * 60_000L)
                Servidor { Respuesta(503, "") }.use { caido ->
                    val l = repositorio(caido.url).anaDirecto(ahora)
                    assertTrue(l.hoy.deCache)
                }
                assertNotNull(cache.leer(AnaDirecta.clave(hoy.minusDays(2))))
            }
        }
    }

    @Test
    fun ana_se_pide_con_los_plazos_del_cliente_de_la_app() {
        // nadie espera a ANA para publicar (Inicio, Alertas y el mapa la aplican al llegar): con senal debil se le da el tiempo
        // del cliente de la app (conectar 10 s, leer 20 s, 30 s en total), no 6 y 12 s
        assertEquals(10_000, ClienteAna.CLIENTE.connectTimeoutMillis)
        assertEquals(20_000, ClienteAna.CLIENTE.readTimeoutMillis)
        assertEquals(30_000, ClienteAna.CLIENTE.callTimeoutMillis)
    }

    @Test
    fun sin_direccion_no_se_va_a_la_red() {
        try {
            runBlocking { ClienteAna("").reporte(hoy) }
            fail("debio fallar sin ir a la red")
        } catch (_: ErrorConsulta) {
            // sin configurar
        }
        val l = runBlocking { repositorio("").anaDirecto(ahora) }
        assertFalse(l.respondio)
        assertEquals(EstadoReporte.ERROR, l.hoy.estado)
        assertEquals(EstadoReporte.ERROR, l.ayer.estado)
    }
}
