package pe.simpac.app.ui.inicio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.ClienteApi
import pe.simpac.app.data.ClienteSupabase
import pe.simpac.app.data.Repositorio
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Rios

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
    private val LATIDOS = """[{"servicio":"avisos","ts":"2026-12-18T19:50:00Z","resumen":{"fallas":[]}},{"servicio":"ingesta","ts":"2026-12-18T19:55:00Z","resumen":{"fallas":["ana:timeout"],"fallando_desde":{"ana":"2026-12-02T14:00:00Z"}}}]"""
    private val ZONAS = """[{"clave":"z1","rio":"mashcon","tipo":"inundable","geojson":{"type":"Polygon","coordinates":[[[-78.52,-7.17],[-78.50,-7.17],[-78.50,-7.15],[-78.52,-7.15],[-78.52,-7.17]]]}}]"""

    @Test
    fun lee_las_mismas_claves_y_conversiones_que_el_repositorio() = runBlocking {
        val cache = CacheDisco(carpeta.newFolder("simpac_cache"))
        // hace 1 h: mas viejo que los plazos de 5 y 10 min, asi el Repositorio intenta la red, falla y da la copia
        val guardado = System.currentTimeMillis() - 60 * 60_000L
        cache.guardar(CopiaInicio.Claves.titular("Cajamarca"), TITULAR, guardado)
        cache.guardar(CopiaInicio.Claves.ALERTAS, ALERTAS, guardado)
        cache.guardar(CopiaInicio.Claves.pronostico(CENTRO), PRONOSTICO, guardado)
        cache.guardar(CopiaInicio.Claves.RIOS_RESUMEN, RIOS, guardado)
        cache.guardar(CopiaInicio.Claves.senales(listOf("crisnejas")), SENALES, guardado)
        cache.guardar(CopiaInicio.Claves.snapshot(API), SNAPSHOT, guardado)
        cache.guardar(CopiaInicio.Claves.CAUDALES, CAUDALES, guardado)
        cache.guardar(CopiaInicio.Claves.RIOS_VIGILADOS, VIGILADOS, guardado)
        cache.guardar(CopiaInicio.Claves.SENALES_RIO_VIGILADO, SENALES_VIGILADO, guardado)
        cache.guardar(CopiaInicio.Claves.LLUVIA_AHORA, LLUVIA, guardado)
        cache.guardar(CopiaInicio.Claves.ZONAS_RIO_VIGILADO, ZONAS, guardado)
        cache.guardar(CopiaInicio.Claves.latidos(), LATIDOS, guardado)

        val repo = Repositorio(ClienteSupabase("", ""), ClienteApi(), cache)
        val copia = CopiaInicio(cache).leer("Cajamarca", CENTRO, API, porGps = true, gps = EstadoGps.SIN_USAR)!!

        val titular = repo.titular("Cajamarca")
        assertTrue(titular.deCache)
        assertEquals(titular.dato, copia.titular.dato)
        assertEquals("Alerta en Cajamarca.", copia.titular.dato?.titular_corto)
        assertEquals(repo.alertas().dato, copia.alertas.dato)
        assertEquals(repo.pronostico(Geo.cajaAlrededor(CENTRO.lat, CENTRO.lon, CopiaInicio.RADIO_PRONOSTICO_KM)).dato, copia.pronostico.dato)
        // los rios del departamento (el ViewModel los filtra igual) y las senales de esos rios
        val rios = Rios.delDepartamento(repo.rioResumenes().dato, "Cajamarca")
        assertEquals(rios, copia.rios.dato)
        assertEquals(listOf("crisnejas"), copia.rios.dato?.map { it.rio_ana })
        assertEquals(repo.senalesRios(rios.map { it.rio_ana }).dato, copia.senalesRios.dato)
        assertEquals(repo.snapshot(API).dato, copia.snapshot.dato)
        assertEquals(repo.caudales().dato, copia.caudales.dato)
        assertEquals(repo.riosVigilados().dato, copia.vigilados.dato)
        assertEquals(repo.senalesRioVigilado().dato, copia.senalesVigilados.dato)
        assertEquals(repo.lluviaAhora().dato, copia.lluvia.dato)
        assertEquals(repo.zonasRioVigilado().dato, copia.zonasVigilado.dato)
        // los latidos de los lectores (lo que se puede afirmar): la misma clave que Repositorio.latidos
        assertEquals(repo.latidos().dato, copia.latidos.dato)
        assertEquals(listOf("avisos", "ingesta"), copia.latidos.dato?.map { it.servicio })

        // todo va como copia, con la hora en que se guardo
        listOf(copia.titular, copia.alertas, copia.pronostico, copia.rios, copia.senalesRios, copia.snapshot, copia.caudales,
            copia.vigilados, copia.senalesVigilados, copia.lluvia, copia.zonasVigilado, copia.latidos).forEach {
            assertTrue(it.deCache)
            assertEquals(guardado, it.obtenidoEn)
        }
        assertTrue(copia.porGps)
        assertEquals("Cajamarca", copia.departamento)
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
        // Tacna no tiene rios con trazo en la copia: sus senales son una lista vacia, no "cargando"
        assertEquals(emptyList<Any>(), copia.rios.dato)
        assertEquals(emptyList<Any>(), copia.senalesRios.dato)
    }
}
