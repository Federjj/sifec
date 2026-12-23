package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.AvisoUbicado
import pe.simpac.app.dominio.AvisosTramo
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Tiempo
import kotlin.math.cos

/**
 * El rio del medidor de Inicio (PrincipalZona), como lo elige la web (zonaAhora.js calcularZona, pasos 1 a 3): entre los
 * vigilados y los rios con trazo a 30 km o menos, el de nivel mas alto en tu tramo (una estacion a mas de 50 km en alerta
 * cuenta como atentos: acotarLejana); a igual nivel, el vigilado y despues el mas cercano; sin ninguno, la estacion de ANA
 * sin rio trazado a 15 km o menos.
 */
class PrincipalZonaTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val VENTANA = Cauces.MEDICION_VIEJA_MS
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")

    /** Un punto a `km` al este del centro (con el radio de Geo, un grado de longitud mide 111,195 km por el coseno de la latitud). */
    private fun alEste(km: Double) = Coord(CENTRO.lat, CENTRO.lon + km / (111.195 * cos(Math.toRadians(CENTRO.lat))))

    private fun estacion(nombre: String, rio: String, donde: Coord?, valor: Double = 50.0, ua: Double? = 100.0, ue: Double? = 150.0) = CaudalActual(
        estacion = nombre, rio = rio, departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00", valor = valor, unidad = "m3/s",
        umbral_alerta = ua, umbral_emergencia = ue, estado = "normal", lat = donde?.lat, lon = donde?.lon,
    )

    private fun fila(id: String, rio: String, estaciones: List<String>) = RioCauceResumen(id, "Río $rio", "Cajamarca", rio, estaciones)

    /** Un rio con trazo a `metros` de ti, con sus lecturas (y su lista de estaciones) y sus avisos de tu tramo. */
    private fun trazado(
        id: String, rio: String, metros: Double, lecturas: List<CaudalActual>, estaciones: List<String> = lecturas.map { it.estacion },
        tramo: AvisosTramo = AvisosTramo(),
    ): RioMedidor? = PrincipalZona.trazado(RioCerca(id, "Río $rio", metros, trazado = true), fila(id, rio, estaciones), lecturas, tramo, CENTRO, AHORA, VENTANA)

    /** El Mashcon a `metros` de ti (null: sin cauce), con su lectura si tiene. */
    private fun vigilado(metros: Double?, c: CaudalActual?): RioMedidor? =
        PrincipalZona.vigilado(VIGILADO, Cauces.estadoZona(c, ahoraMs = AHORA), listOfNotNull(c), CENTRO, metros)

    private fun mashcon(valor: Double) = estacion("Mashcón", "Mashcon", alEste(2.0), valor, ua = 14.0, ue = 18.0)

    @Test
    fun un_vigilado_sin_datos_le_gana_el_empate_a_un_trazado_normal_mas_cercano() {
        // el Mashcon a 2 km sin lectura (sin datos cuenta como normal) y el Chonta tranquilo a 1 km: empatan y queda el
        // vigilado (zonaAhora.js: solo uno del mismo tipo mas cercano lo reemplaza)
        val mashcon = vigilado(2_000.0, null)!!
        val chonta = trazado("chonta", "Chonta", 1_000.0, listOf(estacion("Baños", "Chonta", alEste(1.0))))!!
        assertEquals(NivelZona.SIN_SENALES, mashcon.estado.nivel)
        assertEquals(NivelZona.SIN_SENALES, chonta.estado.nivel)
        val p = PrincipalZona.elegir(listOf(mashcon), listOf(chonta))!!
        assertEquals("mashcon", p.id)
        assertFalse(p.trazado)
        assertNull(p.lectura)
        assertEquals("Mashcón", p.estacion)
        // un vigilado sin cauce (sin metros) tambien entra y tambien gana el empate
        assertEquals("mashcon", PrincipalZona.elegir(listOf(vigilado(null, null)!!), listOf(chonta))?.id)
    }

    @Test
    fun el_de_nivel_mas_alto_manda_y_entre_trazados_del_mismo_nivel_el_mas_cercano() {
        // el Mashcon tranquilo a 2 km y el Crisnejas en alerta a 20 km: manda el Crisnejas
        val tranquilo = vigilado(2_000.0, mashcon(0.34))!!
        val crisnejas = trazado("crisnejas", "Crisnejas", 20_000.0, listOf(estacion("San Marcos", "Crisnejas", alEste(21.0), 120.0)))!!
        assertEquals(NivelZona.ALERTA, crisnejas.estado.nivel)
        assertEquals("crisnejas", PrincipalZona.elegir(listOf(tranquilo), listOf(crisnejas))?.id)
        // dos trazados tranquilos a 5 y 3 km, en cualquier orden: el de 3 km
        val a = trazado("a", "A", 5_000.0, listOf(estacion("Uno", "A", alEste(5.0))))!!
        val b = trazado("b", "B", 3_000.0, listOf(estacion("Dos", "B", alEste(3.0))))!!
        assertEquals("b", PrincipalZona.elegir(emptyList(), listOf(a, b))?.id)
        assertEquals("b", PrincipalZona.elegir(emptyList(), listOf(b, a))?.id)
        // su estacion, la mas cercana a ti con nivel de alerta (Cauces.lecturaParaOrigen), y a cuanto queda
        assertEquals("Dos", b.estacion)
        assertEquals(3.0, b.km!!, 0.01)
    }

    @Test
    fun una_estacion_a_mas_de_50_km_en_alerta_cuenta_como_atentos_y_su_cerca_del_nivel_no_cuenta() {
        // el rio A pasa a 10 km, pero su unica estacion de ANA esta a 66 km, en alerta: no es la de tu tramo (Jaen y
        // Sauzal), cuenta como atentos, y aun asi le gana al B tranquilo a 5 km
        val lejana = estacion("Sauzal", "A", alEste(66.0), 120.0)
        val a = trazado("a", "A", 10_000.0, listOf(lejana))!!
        assertEquals(NivelZona.ATENTOS, a.estado.nivel)
        val ana = a.estado.senales.single { it.clave == "ana" }
        assertEquals(NivelZona.ATENTOS, ana.nivel)
        assertEquals(66.0, a.km!!, 0.05)
        val b = trazado("b", "B", 5_000.0, listOf(estacion("Dos", "B", alEste(5.0))))!!
        assertEquals("a", PrincipalZona.elegir(emptyList(), listOf(a, b))?.id)
        // su "cerca del nivel de alerta" a 66 km no cuenta: el A queda sin senales y el B, mas cercano, es el del medidor
        val cerca = trazado("a", "A", 10_000.0, listOf(lejana.copy(valor = 90.0)))!!
        assertEquals(NivelZona.SIN_SENALES, cerca.estado.nivel)
        assertTrue(cerca.estado.senales.none { it.clave == "ana" })
        assertEquals("b", PrincipalZona.elegir(emptyList(), listOf(cerca, b))?.id)
        // a 50 km o menos cuenta entero
        val aCincuenta = trazado("a", "A", 10_000.0, listOf(estacion("Cerca", "A", alEste(49.0), 120.0)))!!
        assertEquals(NivelZona.ALERTA, aCincuenta.estado.nivel)
        // el vigilado igual: su estacion a mas de 50 km en emergencia es atentos
        val vLejos = vigilado(2_000.0, estacion("Mashcón", "Mashcon", alEste(60.0), 20.0, ua = 14.0, ue = 18.0))!!
        assertEquals(NivelZona.ATENTOS, vLejos.estado.nivel)
    }

    @Test
    fun un_rio_a_mas_de_30_km_no_cuenta_y_sin_nada_que_decir_de_su_agua_tampoco() {
        assertNull(trazado("a", "A", 31_000.0, listOf(estacion("Uno", "A", alEste(31.0)))))
        assertNull(vigilado(31_000.0, mashcon(0.34)))
        // un trazo sin estaciones, lecturas ni avisos no puede dar el medidor (el Ichu en Huancavelica)
        assertNull(trazado("ichu", "Ichu", 150.0, emptyList()))
        // con su lista de estaciones (aunque hoy no midan), si
        val mantaro = trazado("mantaro", "Mantaro", 28_400.0, emptyList(), estaciones = listOf("La Mejorada", "Pongor"))!!
        assertEquals("La Mejorada", mantaro.estacion)
        assertNull(mantaro.lectura)
        assertEquals("Mantaro", mantaro.rioAna)
        assertEquals(listOf("La Mejorada", "Pongor"), mantaro.estaciones)
        // con un aviso que espera la tabla de estaciones para ubicarse, tambien
        val aviso = AvisoHidro(numero = 7, nivel = 3, sentido = "crecida", inicio = "2026-12-18T05:00:00Z")
        assertNotNull(trazado("q", "Q", 2_000.0, emptyList(), tramo = AvisosTramo(pendientes = listOf(aviso))))
    }

    @Test
    fun sin_nada_a_30_km_ni_estacion_suelta_no_hay_medidor() {
        val e = PrincipalZona.eleccion(emptyList(), emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyList(), CENTRO, AHORA, VENTANA)
        assertNull(e.principal)
        assertTrue(e.candidatos.isEmpty())
        // una estacion sin rio trazado a 20 km tampoco: la suelta va a 15 km o menos
        val lejos = estacion("Lejana", "Otro", alEste(20.0))
        assertNull(PrincipalZona.eleccion(emptyList(), emptyList(), emptyMap(), emptyMap(), emptyMap(), listOf(lejos), CENTRO, AHORA, VENTANA).principal)
        // sin saber cuales son las sueltas (sin los trazos o sin los caudales), nada
        assertNull(PrincipalZona.eleccion(emptyList(), emptyList(), emptyMap(), emptyMap(), emptyMap(), null, CENTRO, AHORA, VENTANA).principal)
    }

    @Test
    fun la_estacion_suelta_del_lago_titicaca_en_puno() {
        // la fila real de Muelle Enafer (caudal_actual, 18 dic 23:00) y el centro de Puno: a 760 m, sin rio trazado
        val puno = Coord(-15.8402, -70.0219)
        val enafer = CaudalActual(
            estacion = "Muelle Enafer", rio = "Titicaca", departamento = "Puno", fecha = "2026-12-18", hora = "23:00", valor = 3808.3,
            unidad = "m.s.n.m", umbral_alerta = 3809.0, umbral_emergencia = 3810.25, tendencia = "Estable", estado = "normal",
            lat = -15.83647, lon = -70.016,
        )
        val ahora = Tiempo.parsearMs("2026-12-19T10:00:00-05:00")!!
        // una estacion de un rio con trazo o del vigilado no es suelta
        val delTrazo = estacion("Coata", "Coata", Coord(-15.6, -70.0))
        val delVigilado = estacion("Mashcón", "Mashcon", CENTRO)
        val sueltas = PrincipalZona.sueltas(listOf(enafer, delTrazo, delVigilado), mapOf("coata" to listOf(delTrazo)), listOf(VIGILADO))
        assertEquals(listOf(enafer), sueltas)
        val e = PrincipalZona.eleccion(emptyList(), emptyList(), emptyMap(), emptyMap(), emptyMap(), sueltas, puno, ahora, VENTANA)
        val p = e.principal!!
        assertTrue(p.suelta)
        assertNull(p.id)
        assertEquals("Lago Titicaca", p.nombre)
        assertEquals("Muelle Enafer", p.estacion)
        assertEquals(Geo.distanciaKm(puno.lat, puno.lon, enafer.lat!!, enafer.lon!!), p.km!!, 1e-9)
        // su medidor y la linea que dice por que es el suyo, con el chip del Coata a 9 km
        val m = ArmadoInicio.medidorDe(p, null, puno, ahora, VENTANA, corteLargo = false)
        assertTrue(m.medidor.alDia)
        assertEquals("Lago Titicaca", m.medidor.rio)
        assertNull(m.pedido)
        assertEquals(
            "La medición más cercana: el lago Titicaca, estación Muelle Enafer de ANA, a 760 m.",
            ArmadoInicio.otroRioDe(p, e.candidatos, m.medidor, RioCerca("coata", "Río Coata", 9_000.0, trazado = true)),
        )
        // la mas cercana con nivel de alerta antes que una mas cercana sin el; sin rio, se nombra por su estacion
        val sinUmbral = estacion("Sin umbral", "", Coord(puno.lat, puno.lon + 0.001), ua = null, ue = null).copy(rio = null)
        assertEquals("Muelle Enafer", PrincipalZona.suelta(listOf(sinUmbral, enafer), puno, ahora)?.estacion)
        assertEquals("Sin umbral", PrincipalZona.suelta(listOf(sinUmbral), puno, ahora)?.nombre)
    }

    @Test
    fun acotar_lejana_y_los_avisos_sin_ubicar() {
        val alerta = Cauces.estadoZona(estacion("Sauzal", "A", alEste(66.0), 120.0), ahoraMs = AHORA)
        assertEquals(NivelZona.ALERTA, alerta.nivel)
        // a 50 km o menos (o sin saber a cuanto), igual
        assertEquals(alerta, PrincipalZona.acotarLejana(alerta, 50.0))
        assertEquals(alerta, PrincipalZona.acotarLejana(alerta, null))
        assertEquals(NivelZona.ATENTOS, PrincipalZona.acotarLejana(alerta, 66.0).nivel)
        // un aviso rojo que no se pudo ubicar cuenta como atentos (nunca emergencia) y lo dice
        val rojo = AvisoHidro(numero = 8, nivel = 4, sentido = "crecida", inicio = "2026-12-18T05:00:00Z", url = "https://www.senamhi.gob.pe/aviso-8")
        val tranquilo = Cauces.estadoZona(null, ahoraMs = AHORA)
        val con = PrincipalZona.conAvisosSinUbicar(tranquilo, listOf(AvisoUbicado(rojo, "Cacao", null)), AHORA)
        assertEquals(NivelZona.ATENTOS, con.nivel)
        val s = con.senales.single()
        assertEquals("Aviso hidrológico rojo de SENAMHI para el río", s.titulo)
        assertEquals("SIFEC no pudo ubicar la estación Cacao de este aviso: puede ser de tu tramo.", s.texto)
        assertFalse(s.indeterminado)
        // uno que todavia no rige no cuenta
        val manana = rojo.copy(inicio = "2026-12-19T05:00:00Z")
        assertEquals(tranquilo, PrincipalZona.conAvisosSinUbicar(tranquilo, listOf(AvisoUbicado(manana, null, null)), AHORA))
    }
}
