package pe.simpac.app.ui.mapa

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.EstadoRio
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ubicacion.Posicion

/**
 * Lo que el mapa vuelve a usar en cada carga completa y en cada refresco (MapaViewModel): las zonas ya leidas de cada
 * rio, con los rios que respondieron sin zonas (zonasRio.js pedirZonas), la ultima lectura de ANA del historial, con si
 * se pudo leer (como Inicio), y el estado que queda: lo nuevo de la carga con lo que ya tenian las demas capas, las
 * franjas que llegan despues de un refresco y la barra fina mientras llega uno.
 */
class RecargaMapaTest {
    private val TTL = 10 * 60_000L
    private val AHORA = 1_766_100_000_000L
    private val CUADRO = Geometria.Poligonos(
        listOf(listOf(listOf(Coord(-12.1, -77.1), Coord(-12.1, -77.0), Coord(-12.0, -77.0), Coord(-12.0, -77.1), Coord(-12.1, -77.1)))),
    )

    private fun zona(rio: String) = ZonaLeida("$rio-1", rio, "bajo_2m", 1.2, null, null, null, null, null, CUADRO)

    @Test
    fun los_rios_ya_leidos_sin_zonas_se_vuelven_a_anotar_sin_zonas() {
        // cada carga vuelve a contar la nota desde cero: un rio que respondio sin zonas sigue sin zonas al tomarlo de lo ya
        // leido; si no, la nota pasa de "Los ríos a la vista no tienen zonas estimadas." a "En esta parte del mapa no hay..."
        val leidas = MemoriaZonas(8)
        leidas.guardar("rimac", AHORA - 60_000L, listOf(zona("rimac")), emptySet())
        leidas.guardar("nanay", AHORA - 60_000L, emptyList(), emptySet())
        leidas.guardar("itaya", AHORA - TTL, emptyList(), emptySet())   // de hace 10 min: se vuelve a pedir
        val m = leidas.deMemoria(listOf("rimac", "nanay", "itaya", "amazonas"), AHORA, TTL)
        assertEquals(setOf("rimac", "nanay"), m.pintar.keys)
        assertEquals(listOf(zona("rimac")), m.pintar["rimac"])
        assertEquals(setOf("nanay"), m.sinZonas)
        // sin nada leido, nada
        assertEquals(ZonasDeMemoria(emptyMap(), emptySet()), MemoriaZonas(8).deMemoria(listOf("rimac"), AHORA, TTL))
    }

    @Test
    fun la_ultima_lectura_del_historial_dice_si_se_pudo_leer() {
        val fila = LecturaCaudalBreve(estacion = "Alamor", rio = "Alamor", departamento = "Piura", fecha = "2026-12-16", hora = "18:00")
        assertEquals(Respaldo(Tiempo.fechaHoraMs("2026-12-16", "18:00"), true), respaldoDe(Result.success(Resultado(fila, AHORA, false))))
        assertEquals(Respaldo(null, true), respaldoDe(Result.success(Resultado(null, AHORA, false))))   // leida, sin fila
        assertEquals(Respaldo(null, false), respaldoDe(Result.failure(IOException("sin red"))))       // fallo: sin leer
        assertEquals(Respaldo(null, true), respaldoDe(null))                                          // no hizo falta pedirla
    }

    private val CAJA = Caja(-77.1, -12.1, -77.0, -12.0)

    private fun rio(id: String, cauce: EstadoCauce): RioDibujo {
        val nivel = when (cauce) {
            EstadoCauce.EMERGENCIA -> NivelZona.EMERGENCIA
            EstadoCauce.ALERTA -> NivelZona.ALERTA
            else -> NivelZona.ATENTOS
        }
        return RioDibujo(
            rioAna = id, nombre = id, departamento = "Lima",
            estado = EstadoRio(null, null, EstadoZona(nivel, null, emptyList(), emptyList(), null), EstadoCauceRio(cauce, false, null)),
            lecturas = emptyList(), lejos = emptyList(), medio = emptyList(), grueso = emptyList(), caja = CAJA,
            fuente = null, fuenteUrl = null, licencia = null, km = null,
        )
    }

    @Test
    fun un_refresco_cambia_lo_que_arma_la_carga_y_deja_las_demas_capas() {
        val trazo = mapOf("rimac" to listOf(listOf(Coord(-12.05, -77.05), Coord(-12.04, -77.04))))
        val actual = EstadoMapa(
            cargando = false, capas = setOf(Capa.ZONAS, Capa.LLUVIA_OBSERVADA), centro = Posicion(-12.05, -77.05), zoomInicial = 11.0,
            lluviaObsNota = "Lluvia observada de ayer.", lluviaObsDia = "2026-12-21", notaRios = "Niveles de ANA del 21 dic.",
            rios = listOf(rio("rimac", EstadoCauce.ALERTA), rio("chillon", EstadoCauce.EMERGENCIA)), cauceFino = trazo,
            franjas = listOf(
                FranjaDibujo(rio("rimac", EstadoCauce.ALERTA), 250, CUADRO, CAJA),
                FranjaDibujo(rio("chillon", EstadoCauce.EMERGENCIA), 250, CUADRO, CAJA),
            ),
        )
        // lo que arma la carga de ahora: el Rimac paso a emergencia y el Chillon ya no esta en alerta ni en emergencia
        val base = EstadoMapa(
            cargando = false, notaRios = "Niveles de ANA del 22 dic.",
            rios = listOf(rio("rimac", EstadoCauce.EMERGENCIA), rio("chillon", EstadoCauce.ATENTO)),
        )
        val r = estadoTrasCarga(base, actual, emptyList(), Coord(-12.05, -77.05), refresco = true)
        assertEquals("Niveles de ANA del 22 dic.", r.notaRios)
        assertEquals(base.rios, r.rios)
        assertEquals(actual.capas, r.capas)
        assertEquals(actual.centro, r.centro)
        assertEquals(11.0, r.zoomInicial, 0.0)
        // la lluvia observada sigue con su dia (la clave de sus imagenes): sin el, el mapa la volvia a armar sin dia
        assertEquals("2026-12-21", r.lluviaObsDia)
        assertEquals("Lluvia observada de ayer.", r.lluviaObsNota)
        // los trazos finos quedan; las franjas, solo la del rio que sigue fuerte, con su estado de ahora
        assertEquals(trazo, r.cauceFino)
        assertEquals(listOf("rimac"), r.franjas.map { it.rio.rioAna })
        assertEquals(EstadoCauce.EMERGENCIA, r.franjas.single().rio.estado.cauce.estado)
        // una carga completa toma los trazos finos y las franjas de la carga (los vuelve a pedir); la lluvia observada sigue
        val c = estadoTrasCarga(base, actual, emptyList(), Coord(-12.05, -77.05), refresco = false)
        assertEquals(emptyMap<String, List<List<Coord>>>(), c.cauceFino)
        assertEquals(emptyList<FranjaDibujo>(), c.franjas)
        assertEquals("2026-12-21", c.lluviaObsDia)
    }

    @Test
    fun una_franja_que_llega_toma_el_rio_de_ahora() {
        // la franja del Chillon se pidio con el Chillon en emergencia; mientras llegaba, un refresco lo dejo en atento
        val pedida = FranjaDibujo(rio("chillon", EstadoCauce.EMERGENCIA), 250, CUADRO, CAJA)
        val e = EstadoMapa(
            cargando = false, rios = listOf(rio("rimac", EstadoCauce.ALERTA), rio("chillon", EstadoCauce.ATENTO)),
            franjas = listOf(FranjaDibujo(rio("rimac", EstadoCauce.ALERTA), 250, CUADRO, CAJA), pedida),
        )
        // ya no esta en alerta ni en emergencia: no se agrega y sale la que tenia
        assertEquals(listOf("rimac"), franjasConLlegada(e, pedida).map { it.rio.rioAna })
        // sigue fuerte (paso de emergencia a alerta): con su estado de ahora, no con el del pedido
        val fuerte = e.copy(rios = listOf(rio("rimac", EstadoCauce.ALERTA), rio("chillon", EstadoCauce.ALERTA)))
        val r = franjasConLlegada(fuerte, pedida)
        assertEquals(listOf("rimac", "chillon"), r.map { it.rio.rioAna })
        assertEquals(EstadoCauce.ALERTA, r.last().rio.estado.cauce.estado)
        // un rio que ya no esta en el mapa tampoco
        assertEquals(listOf("rimac"), franjasConLlegada(e.copy(rios = listOf(rio("rimac", EstadoCauce.ALERTA))), pedida).map { it.rio.rioAna })
    }

    @Test
    fun la_barra_fina_sigue_mientras_llega_un_refresco() {
        val e = EstadoMapa(cargando = false)
        assertFalse(e.cargandoAlgo)
        // el refresco (cada 5 min y al volver al mapa) muestra la barra fina, sin "cargando" ni esqueleto
        assertTrue(e.copy(refrescando = true).cargandoAlgo)
        // el rearmado al volver se aplica mientras el refresco sigue en camino: la barra sigue
        val r = estadoTrasCarga(EstadoMapa(cargando = false), e.copy(refrescando = true), emptyList(), Coord(-12.05, -77.05), refresco = true)
        assertTrue(r.refrescando)
        assertTrue(r.cargandoAlgo)
        assertFalse(r.cargando)
    }
}
