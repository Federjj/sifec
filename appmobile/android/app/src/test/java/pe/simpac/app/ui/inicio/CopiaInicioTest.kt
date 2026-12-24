package pe.simpac.app.ui.inicio

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pe.simpac.app.CopiasAna
import pe.simpac.app.ProximasReales
import pe.simpac.app.RiosCercanosReales
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteAna
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.Repositorio
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo

/**
 * La copia del arranque (CopiaInicio) lee las mismas claves y convierte igual que el Repositorio. Se escribe la
 * cache con CopiaInicio.Claves y se lee con un Repositorio sin configurar: ClienteSupabase("", "") y la API sin
 * direccion fallan antes de tocar la red, asi que el Repositorio devuelve su copia en disco (deCache = true).
 */
class CopiaInicioTest {
    @get:Rule
    val carpeta = TemporaryFolder()

    private val CENTRO = Coord(-7.1617, -78.5127)
    private val API = ""   // sin direccion: ClienteApi falla sin ir a la red

    private val TITULAR = """[{"departamento":"Cajamarca","nivel":"alerta","titular_corto":"Alerta en Cajamarca.","generado_en":"2026-12-18T19:30:00Z","revisado_en":"2026-12-18T19:30:00Z","origen":"reglas"}]"""
    private val ALERTAS = """[{"tipo":"aviso","referencia":"meteorologico-2026-412","zona":"Cajamarca","nivel":"alerta","ts":"2026-12-18T11:00:00Z"}]"""
    private val PRONOSTICO = """[{"codigo":"06-0011","nombre":"Cajamarca","lat":-7.16,"lon":-78.51,"fecha":"2026-12-18","emision":"2026-12-18","tipo":"lluvia","posible":true,"url":"https://www.senamhi.gob.pe/main.php?p=pronostico-detalle&localidad=0611"}]"""
    private val RIOS = """[{"rio_ana":"crisnejas","rio":"Crisnejas","nombre":"Río Crisnejas","departamento":"Cajamarca, La Libertad","estaciones":["San Marcos"]},{"rio_ana":"rimac","rio":"Rimac","nombre":"Río Rímac","departamento":"Lima","estaciones":["Chosica"]}]"""
    private val SENALES = """[{"rio_ana":"crisnejas","lecturas":[{"estacion":"San Marcos","valor":50.0,"unidad":"m3/s","umbral_alerta":100.0,"estado":"normal","fecha":"2026-12-18","hora":"14:00"}],"avisos_hidro":[{"numero":900,"titulo":"AVISO HIDROLÓGICO - ESTACIÓN SAN MARCOS","nivel":3,"sentido":"crecida","inicio":"2026-12-18T05:00:00Z","url":"https://www.senamhi.gob.pe/aviso-900"}]}]"""
    private val SNAPSHOT = """{"generado":"2026-12-18T15:00:00Z","enfen":{"anio":2026,"numero":18,"fecha":"2026-12-16","estado":"Alerta de El Niño Costero"}}"""
    private val CAUDALES = """[{"estacion":"San Marcos","rio":"Crisnejas","departamento":"Cajamarca","fecha":"2026-12-18","hora":"14:00","valor":50.0,"unidad":"m3/s","umbral_alerta":100.0,"umbral_emergencia":150.0,"estado":"normal","lat":-7.2,"lon":-78.3}]"""
    private val VIGILADOS = """[{"id":"mashcon","nombre":"Río Mashcón","departamento":"Cajamarca","estacion_ana":"Mashcón","rio_ana":"Mashcon"}]"""
    private val SENALES_VIGILADO = """[{"rio":"mashcon","avisos_hidro":[{"numero":1854,"nivel":3,"sentido":"crecida","inicio":"2026-12-18T05:00:00Z","url":"https://www.senamhi.gob.pe/aviso-1854"}]}]"""
    private val LLUVIA = """[{"clave":"x1","nombre":"AUGUSTO WEBERBAUER","departamento":"Cajamarca","pp_1h":2.1,"umbral_1h":10.0,"pp_6h":5.0,"umbral_6h":20.0,"medido_en":"2026-12-18T19:00:00Z","lat":-7.17,"lon":-78.49}]"""
    /** Los latidos como los guarda Repositorio.latidos (todos los de la app: tambien el de la red de SENAMHI del mapa). */
    private val LATIDOS = """[{"servicio":"avisos","ts":"2026-12-18T19:50:00Z","resumen":{"fallas":[]}},{"servicio":"ingesta","ts":"2026-12-18T19:55:00Z","resumen":{"fallas":["ana:timeout"],"fallando_desde":{"ana":"2026-12-02T14:00:00Z"}}},{"servicio":"hidrometria","ts":"2026-12-18T19:00:00Z","resumen":{"fallas":[]}}]"""
    private val HIDRO = """[{"codigo":"230801","estacion":"HUALLAPE","rio":"Chinchipe","cuenca":"Chinchipe","departamento":"Cajamarca","lat":-5.3,"lon":-78.9,"fecha_hora":"2026-12-18T13:00:00Z","valor":2.4,"unidad":"m","nivel_alerta":"naranja","variable":"nivel"}]"""
    private val ULTIMA_PAIS = """[{"estacion":"Alamor","rio":"Alamor","departamento":"Piura","fecha":"2026-12-19","hora":"00:00"}]"""
    private val ULTIMA_CAJAMARCA = """[{"estacion":"Mashcón","rio":"Mashcon","departamento":"Cajamarca","fecha":"2026-12-18","hora":"23:00"}]"""
    private val ZONAS = """[{"clave":"z1","rio":"mashcon","tipo":"inundable","geojson":{"type":"Polygon","coordinates":[[[-78.52,-7.17],[-78.50,-7.17],[-78.50,-7.15],[-78.52,-7.15],[-78.52,-7.17]]]}}]"""
    /** rio_cauce_mapa como lo pide Repositorio.caucesPais (la copia que comparten Inicio y el mapa), con su trazo. */
    private val CAUCES = """[{"rio_ana":"crisnejas","rio":"Crisnejas","nombre":"Río Crisnejas","departamento":"Cajamarca, La Libertad","estaciones":["San Marcos"],"km":47.82,"vigilado":false,"cauce_lejos":{"type":"MultiLineString","coordinates":[[[-78.30,-7.20],[-78.00,-7.40],[-77.80,-7.60]]]}}]"""
    /** Las estaciones de SENAMHI de cada trazo (Repositorio.estacionesSenamhiCauces): un null de la base llega como lista vacia. */
    private val CAUCES_SENAMHI = """[{"rio_ana":"crisnejas","estaciones_senamhi":null}]"""
    /** La tabla estacion de SENAMHI (Repositorio.estacionesSenamhi): filas reales de CACAO y JESUS TUNEL. */
    private val ESTACIONES = """[{"cod":"220205","nombre":"JESUS TUNEL","lat":-7.22064,"lon":-78.40376},{"cod":"220405","nombre":"CACAO","lat":-5.8837,"lon":-78.9625}]"""

    @Test
    fun lee_las_mismas_claves_y_conversiones_que_el_repositorio() = runBlocking {
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        // hace 1 h: mas viejo que los plazos de 5 y 10 min, asi el Repositorio intenta la red, falla y da la copia
        val guardado = System.currentTimeMillis() - 60 * 60_000L
        cache.guardar(CopiaInicio.Claves.titular("Cajamarca"), TITULAR, guardado)
        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        cache.guardar(CopiaInicio.Claves.pronostico(CENTRO), PRONOSTICO, guardado)
        cache.guardar(CopiaInicio.Claves.RIOS_RESUMEN, RIOS, guardado)
        cache.guardar(CopiaInicio.Claves.SENALES_CAUCES, SENALES, guardado)
        cache.guardar(CopiaInicio.Claves.CAUCES_PAIS, CAUCES, guardado)
        cache.guardar(CopiaInicio.Claves.CAUCES_SENAMHI, CAUCES_SENAMHI, guardado)
        cache.guardar(CopiaInicio.Claves.ESTACIONES_SENAMHI, ESTACIONES, guardado)
        cache.guardar(CopiaInicio.Claves.snapshot(API), SNAPSHOT, guardado)
        cache.guardar(CopiaInicio.Claves.CAUDALES, CAUDALES, guardado)
        cache.guardar(CopiaInicio.Claves.RIOS_VIGILADOS, VIGILADOS, guardado)
        cache.guardar(CopiaInicio.Claves.SENALES_RIO_VIGILADO, SENALES_VIGILADO, guardado)
        cache.guardar(CopiaInicio.Claves.LLUVIA_AHORA, LLUVIA, guardado)
        cache.guardar(CopiaInicio.Claves.ZONAS_RIO_VIGILADO, ZONAS, guardado)
        cache.guardar(CopiaInicio.Claves.latidos(), LATIDOS, guardado)
        cache.guardar(CopiaInicio.Claves.HIDRO_SENAMHI, HIDRO, guardado)
        cache.guardar(CopiaInicio.Claves.ultimaCaudal(), ULTIMA_PAIS, guardado)
        cache.guardar(CopiaInicio.Claves.ultimaCaudal("Cajamarca"), ULTIMA_CAJAMARCA, guardado)

        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache)
        val copia = CopiaInicio(cache).leer("Cajamarca", CENTRO, API, porGps = true, gps = EstadoGps.SIN_USAR)!!

        val titular = repo.titular("Cajamarca")
        assertTrue(titular.deCache)
        assertEquals(titular.dato, copia.titular.dato)
        assertEquals("Alerta en Cajamarca.", copia.titular.dato?.titular_corto)
        assertEquals(repo.alertas().dato, copia.alertas.dato)
        assertEquals(repo.pronostico(Geo.cajaAlrededor(CENTRO.lat, CENTRO.lon, CopiaInicio.RADIO_PRONOSTICO_KM)).dato, copia.pronostico.dato)
        // los rios con trazo del pais (Semaforo.zona elige los del departamento y busca tu rio entre todos, como el ViewModel)
        // y las senales de todos
        assertEquals(repo.rioResumenes().dato, copia.rios.dato)
        assertEquals(listOf("crisnejas", "rimac"), copia.rios.dato?.map { it.rio_ana })
        assertEquals(repo.senalesCauces().dato, copia.senalesRios.dato)
        // sus trazos, ya convertidos (sin estaciones_senamhi: lista vacia)
        assertEquals(repo.trazosPais().dato, copia.trazos.dato)
        val crisnejas = copia.trazos.dato?.get("crisnejas")
        assertEquals(listOf(3), crisnejas?.lineas?.partes?.map { it.size })
        assertEquals(emptyList<String>(), crisnejas?.senamhi)
        // la tabla de estaciones de SENAMHI que ubica los avisos hidrologicos, con sus busquedas ya armadas
        val tabla = repo.estacionesSenamhi().dato
        assertEquals(tabla.total, copia.estaciones.dato?.total)
        assertEquals(2, copia.estaciones.dato?.total)
        assertEquals(tabla.porCodigo("220405"), copia.estaciones.dato?.porCodigo("220405"))
        assertEquals("CACAO", copia.estaciones.dato?.porCodigo("220405")?.nombre)
        assertEquals(repo.snapshot(API).dato, copia.snapshot.dato)
        assertEquals(repo.caudales().dato, copia.caudales.dato)
        assertEquals(repo.riosVigilados().dato, copia.vigilados.dato)
        assertEquals(repo.senalesRioVigilado().dato, copia.senalesVigilados.dato)
        assertEquals(repo.lluviaAhora().dato, copia.lluvia.dato)
        assertEquals(repo.zonasRioVigilado().dato, copia.zonasVigilado.dato)
        // los latidos de los lectores (lo que se puede afirmar): la misma clave y la misma consulta que Repositorio.latidos,
        // la unica de la app (Inicio, Alertas y el mapa); Inicio se queda con los de la zona (Salud.SERVICIOS), sin el de la
        // red de SENAMHI que lee la capa del mapa
        assertEquals(listOf("avisos", "ingesta", "hidrometria"), repo.latidos().dato.map { it.servicio })
        assertEquals(Salud.latidosDe(repo.latidos(), Salud.SERVICIOS).dato, copia.latidos.dato)
        assertEquals(listOf("avisos", "ingesta"), copia.latidos.dato?.map { it.servicio })
        // la red hidrometrica de SENAMHI y la ultima lectura de ANA del historial (pais y departamento)
        assertEquals(repo.hidroSenamhi().dato, copia.hidroSenamhi.dato)
        assertEquals(listOf("HUALLAPE"), copia.hidroSenamhi.dato?.map { it.estacion })
        assertEquals(repo.ultimaLecturaCaudal().dato, copia.ultimaPais.dato)
        assertEquals("Alamor", copia.ultimaPais.dato?.estacion)
        assertEquals(repo.ultimaLecturaCaudal("Cajamarca").dato, copia.ultimaDepto.dato)
        assertEquals("2026-12-18", copia.ultimaDepto.dato?.fecha)

        // todo va como copia, con la hora en que se guardo
        listOf(copia.titular, copia.alertas, copia.pronostico, copia.rios, copia.senalesRios, copia.trazos, copia.estaciones, copia.snapshot, copia.caudales,
            copia.vigilados, copia.senalesVigilados, copia.lluvia, copia.zonasVigilado, copia.latidos, copia.hidroSenamhi, copia.ultimaPais,
            copia.ultimaDepto).forEach {
            assertTrue(it.deCache)
            assertEquals(guardado, it.obtenidoEn)
        }
        assertTrue(copia.porGps)
        assertEquals("Cajamarca", copia.departamento)
    }

    @Test
    fun con_los_caudales_de_ana_que_leyo_el_telefono_la_copia_junta_lo_mismo_que_el_repositorio() = runBlocking {
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        val ahora = System.currentTimeMillis()
        val guardado = ahora - 60 * 60_000L
        val hoy = Tiempo.hoyPeru(ahora)
        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        // caudal_actual vacia (asi esta desde el 19 dic) y los latidos
        cache.guardar(CopiaInicio.Claves.CAUDALES, "[]", guardado)
        cache.guardar(CopiaInicio.Claves.latidos(), LATIDOS, guardado)
        // lo que el telefono leyo de ANA: las copias reales del reporte, guardadas como las de hoy y ayer
        cache.guardar(CopiaInicio.Claves.anaDirecto(hoy), CopiasAna.texto(CopiasAna.HOY), guardado)
        cache.guardar(CopiaInicio.Claves.anaDirecto(hoy.minusDays(1)), CopiasAna.texto(CopiasAna.AYER), guardado)
        assertEquals(AnaDirecta.clave(hoy), CopiaInicio.Claves.anaDirecto(hoy))
        // sin direccion de ANA: el Repositorio no va a la red y usa sus copias
        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache, ana = ClienteAna(""))
        val union = repo.caudalesConAna(repo.caudales(), repo.latidos(), ahora)
        assertTrue(union.enUso)
        assertEquals(143, union.caudales.size)
        val copia = CopiaInicio(cache).leer("Cajamarca", CENTRO, API, ahoraMs = ahora)!!
        // la misma union, como copia, con la hora en que se guardo caudal_actual
        assertEquals(union.caudales, copia.caudales.dato)
        val ana = copia.anaDirecta!!
        assertTrue(ana.enUso)
        assertEquals(union.telefono, ana.telefono)
        assertTrue(copia.caudales.deCache)
        assertEquals(guardado, copia.caudales.obtenidoEn)
        // sin las copias de ANA, caudal_actual tal cual
        val sinAna = CacheDisco(carpeta.newFolder("sin_ana"))
        sinAna.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        sinAna.guardar(CopiaInicio.Claves.CAUDALES, "[]", guardado)
        val soloServidor = CopiaInicio(sinAna).leer("Cajamarca", CENTRO, API, ahoraMs = ahora)!!
        assertEquals(emptyList<Any>(), soloServidor.caudales.dato)
        assertTrue(soloServidor.anaDirecta?.enUso != true)
    }

    /** Un despachador que cuenta los bloques que le llegan y los corre en Dispatchers.Default. */
    private class Contado : CoroutineDispatcher() {
        val veces = AtomicInteger()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            veces.incrementAndGet()
            Dispatchers.Default.dispatch(context, block)
        }
    }

    @Test
    fun los_trazos_del_pais_se_convierten_fuera_del_hilo_que_los_pide() = runBlocking {
        // Inicio los pide desde viewModelScope (el hilo principal): leer y convertir ~0,9 MB de trazos va en `calculo`. La
        // copia tiene 13 h, mas que su plazo de 12 h (Repositorio.TTL_FIJOS_MS): el Repositorio intenta la red, falla y da
        // la copia
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        val guardado = System.currentTimeMillis() - 13 * 60 * 60_000L
        cache.guardar(CopiaInicio.Claves.CAUCES_PAIS, CAUCES, guardado)
        cache.guardar(CopiaInicio.Claves.CAUCES_SENAMHI, CAUCES_SENAMHI, guardado)
        val calculo = Contado()
        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache, calculo)
        val r = repo.trazosPais()
        assertTrue(calculo.veces.get() > 0)
        assertTrue(r.deCache)
        assertEquals(guardado, r.obtenidoEn)
        assertEquals(listOf(3), r.dato["crisnejas"]?.lineas?.partes?.map { it.size })
    }

    @Test
    fun sin_resumen_ni_alertas_no_hay_copia_y_lo_que_falta_queda_sin_pedir() = runBlocking {
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        assertNull(CopiaInicio(cache).leer("Cajamarca", CENTRO, API))

        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, System.currentTimeMillis())
        cache.guardar(CopiaInicio.Claves.RIOS_RESUMEN, RIOS, System.currentTimeMillis())
        cache.guardar(CopiaInicio.Claves.CAUDALES, "esto no es JSON", System.currentTimeMillis())
        val copia = CopiaInicio(cache).leer("Tacna", Coord(-18.0, -70.25), API)
        assertNotNull(copia)
        assertEquals(Consulta.NoPedida, copia!!.titular)
        assertEquals(Consulta.NoPedida, copia.pronostico)
        assertEquals(Consulta.NoPedida, copia.caudales)   // una copia que ya no se entiende no se usa
        // los rios con trazo son los del pais, tambien en Tacna (tu rio puede ser de otro departamento); sin copia de sus
        // senales ni de sus trazos quedan sin pedir: no se dicen vacios
        assertEquals(listOf("crisnejas", "rimac"), copia.rios.dato?.map { it.rio_ana })
        assertEquals(Consulta.NoPedida, copia.senalesRios)
        assertEquals(Consulta.NoPedida, copia.trazos)
        assertEquals(Consulta.NoPedida, CopiaInicio(cache).leer("Cajamarca", CENTRO, API)!!.trazos)
        // con la copia de los trazos (aunque ninguno sea de Tacna), los del pais
        cache.guardar(CopiaInicio.Claves.CAUCES_PAIS, CAUCES, System.currentTimeMillis())
        assertEquals(setOf("crisnejas"), CopiaInicio(cache).leer("Tacna", Coord(-18.0, -70.25), API)!!.trazos.dato?.keys)
    }

    @Test
    fun las_zonas_del_rio_del_pais_mas_cercano_se_leen_con_la_clave_del_repositorio() = runBlocking {
        // Lima con las filas reales: el Rimac es el rio mas cercano y sus zonas estimadas estan guardadas
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        val ahora = System.currentTimeMillis()
        val guardado = ahora - 60 * 60_000L
        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        cache.guardar(CopiaInicio.Claves.RIOS_RESUMEN, RiosCercanosReales.caucesJson, guardado)
        cache.guardar(CopiaInicio.Claves.CAUCES_PAIS, RiosCercanosReales.caucesJson, guardado)
        cache.guardar(CopiaInicio.Claves.CAUCES_SENAMHI, RiosCercanosReales.senamhiJson, guardado)
        cache.guardar(CopiaInicio.Claves.zonasCauces(listOf("rimac")), RiosCercanosReales.zonasCauceJson("rimac"), guardado)
        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache)
        val copia = CopiaInicio(cache).leer("Lima", RiosCercanosReales.LIMA, API, ahoraMs = ahora)!!
        // la misma clave y conversion que Repositorio.zonasCauces (sin red, da su copia)
        val r = repo.zonasCauces(listOf("rimac"))
        assertTrue(r.deCache)
        assertEquals(r.dato, copia.zonasCercano.dato)
        assertEquals(listOf("rimac:relieve:2", "rimac:relieve:3"), copia.zonasCercano.dato?.map { it.clave })
        assertEquals("rimac", copia.idZonasCercano)
        assertTrue(copia.zonasCercano.deCache)
        assertEquals(guardado, copia.zonasCercano.obtenidoEn)
        assertTrue(!copia.zonasCercanoPendiente)
        // la copia del arranque ya pinta su zona
        assertEquals(
            listOf("A 820 m del río Rímac (trazo de ANA)", "A 680 m de la zona que podría inundarse (estimación SIFEC con el relieve)"),
            ArmadoInicio.armar(copia, ahora, copia = true).distancias.map { it.texto },
        )
        // la clave como la arma el Repositorio: sin vacios ni repetidos y en orden
        assertEquals("zonas_cauces:piura|rimac", CopiaInicio.Claves.zonasCauces(listOf("rimac", "", "piura", "rimac")))
        cache.guardar(CopiaInicio.Claves.zonasCauces(listOf("rimac", "piura")), "[]", guardado)
        assertEquals(emptyList<Any>(), repo.zonasCauces(listOf("piura", "rimac", "piura")).dato)
        // sin la copia de sus zonas, quedan sin pedir (se piden en el segundo paso)
        val sinZonas = CacheDisco(carpeta.newFolder("sin_zonas"))
        sinZonas.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        sinZonas.guardar(CopiaInicio.Claves.RIOS_RESUMEN, RiosCercanosReales.caucesJson, guardado)
        sinZonas.guardar(CopiaInicio.Claves.CAUCES_PAIS, RiosCercanosReales.caucesJson, guardado)
        val sin = CopiaInicio(sinZonas).leer("Lima", RiosCercanosReales.LIMA, API, ahoraMs = ahora)!!
        assertEquals(Consulta.NoPedida, sin.zonasCercano)
        assertNull(sin.idZonasCercano)
        // lejos de todo trazo (Ayacucho, a 37 km del Mantaro), tampoco se buscan
        cache.guardar(CopiaInicio.Claves.zonasCauces(listOf("mantaro")), "[]", guardado)
        val lejos = CopiaInicio(cache).leer("Ayacucho", RiosCercanosReales.AYACUCHO, API, ahoraMs = ahora)!!
        assertEquals(Consulta.NoPedida, lejos.zonasCercano)
    }

    @Test
    fun los_avisos_de_los_proximos_dias_se_leen_con_la_clave_y_la_conversion_del_repositorio() = runBlocking {
        // las filas reales del 23 dic (ProximasReales), guardadas como las guarda Repositorio.alertasProximas
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        val guardado = System.currentTimeMillis() - 60 * 60_000L
        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        cache.guardar(CopiaInicio.Claves.ALERTAS_PROXIMAS, ProximasReales.json, guardado)
        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache)
        val copia = CopiaInicio(cache).leer("Cajamarca", CENTRO, API)!!
        // la misma clave y conversion que el Repositorio (sin red, da su copia)
        assertEquals(Repositorio.CLAVE_PROXIMAS, CopiaInicio.Claves.ALERTAS_PROXIMAS)
        val r = repo.alertasProximas(ProximasReales.LEIDO)
        assertTrue(r.deCache)
        assertEquals(r.dato, copia.proximas.dato)
        assertEquals(ProximasReales.filas, copia.proximas.dato)
        assertTrue(copia.proximas.deCache)
        assertEquals(guardado, copia.proximas.obtenidoEn)
        assertTrue(!copia.proximasPendiente)
        // la copia del arranque ya dice lo que viene (sin alertas que rijan)
        val sinAlertas = copia.copy(alertas = Consulta.Bien(Resultado(emptyList(), guardado, true)))
        assertEquals(
            "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca).",
            ArmadoInicio.armar(sinAlertas, ProximasReales.LEIDO, copia = true).proxima,
        )
        // la base sin esas columnas: la copia guarda null y se lee null (leida, sin filas), como el Repositorio
        cache.guardar(CopiaInicio.Claves.ALERTAS_PROXIMAS, "null", guardado)
        val sinColumna = CopiaInicio(cache).leer("Cajamarca", CENTRO, API)!!
        assertTrue(sinColumna.proximas is Consulta.Bien)
        assertNull(sinColumna.proximas.dato)
        assertNull(repo.alertasProximas(ProximasReales.LEIDO).dato)
        // sin copia, sin pedir
        val sin = CacheDisco(carpeta.newFolder("sin_proximas"))
        sin.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        assertEquals(Consulta.NoPedida, CopiaInicio(sin).leer("Cajamarca", CENTRO, API)!!.proximas)
    }
}
