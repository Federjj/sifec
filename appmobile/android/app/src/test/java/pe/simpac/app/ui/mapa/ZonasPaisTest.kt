package pe.simpac.app.ui.mapa

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstacionesTrazo
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.EstadoRio
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.TonoZona

/**
 * Las zonas de los rios del pais entre una carga y otra (MapaViewModel): la memoria de lo ya leido no la ocupan los rios
 * sin zonas ni suelta un rio pintado; cada carga vuelve a armar con su estado todo lo pintado, tambien lo que se pinto
 * mientras armaba; y un rio pintado sin su memoria va en gris con el estado nuevo hasta que llegue, nunca con el tono
 * viejo ni quitado del mapa. Antes, en la selva baja (muchos rios sin zonas) cada refresco apagaba las zonas que se veian
 * y las volvia a pedir.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ZonasPaisTest {
    private val TTL = 10 * 60_000L
    private val AHORA = 1_766_100_000_000L
    private val CUADRO = Geometria.Poligonos(
        listOf(listOf(listOf(Coord(-12.1, -77.1), Coord(-12.1, -77.0), Coord(-12.0, -77.0), Coord(-12.0, -77.1), Coord(-12.1, -77.1)))),
    )
    private val CAJA = Caja(-77.1, -12.1, -77.0, -12.0)

    private fun zona(rio: String) = ZonaLeida("$rio-1", rio, "bajo_2m", 1.2, null, null, null, null, null, CUADRO)

    private fun estado(nivel: NivelZona) =
        EstadoRio(null, null, EstadoZona(nivel, null, emptyList(), emptyList(), null), EstadoCauceRio(EstadoCauce.SD, false, null))

    private fun rioZonas(nivel: NivelZona) =
        RioZonas("rimac", "Río Rímac", "Lima", CAJA, estado(nivel), EstacionesTrazo(listOf("Chosica"), listOf("CHOSICA H")))

    /** Una zona pintada de `rio` (un pedazo: su clave con "#i"). */
    private fun dibujo(rio: String, clave: String = "$rio-1", tono: TonoZona = TonoZona.SIN_DATO, porSenamhi: Boolean = false) = ZonaDibujo(
        clave = clave, rioAna = rio, nombreRio = rio, tipo = "estimada", subtipo = "bajo_2m", nivel = NivelZona.SIN_SENALES,
        poligonos = CUADRO, caja = CAJA, areaKm2 = 1.2, nombre = null, texto = null, metodo = null, fuente = null, licencia = null,
        nota = null, atribucion = null, estadoZona = estado(NivelZona.SIN_SENALES).zona, estacion = null, esMashcon = false,
        tono = tono, porSenamhi = porSenamhi,
    )

    @Test
    fun los_rios_sin_zonas_no_ocupan_lugar_en_la_memoria() {
        val m = MemoriaZonas(2)
        m.guardar("rimac", AHORA, listOf(zona("rimac")), emptySet())
        // diez rios que respondieron sin zonas (la selva baja) no sacan al Rimac
        for (i in 1..10) m.guardar("sin$i", AHORA, emptyList(), emptySet())
        m.guardar("chillon", AHORA, listOf(zona("chillon")), emptySet())
        assertEquals(setOf("rimac", "chillon"), m.conZonas.toSet())
        assertEquals((1..10).map { "sin$it" }.toSet(), m.sinZonas)
        assertEquals(listOf(zona("rimac")), m.filas("rimac"))
        // los sin zonas se vuelven a anotar sin zonas al tomarlos de la memoria
        val d = m.deMemoria(listOf("rimac", "sin3"), AHORA + 60_000L, TTL)
        assertEquals(setOf("rimac", "sin3"), d.pintar.keys)
        assertEquals(setOf("sin3"), d.sinZonas)
        // uno que ahora tiene zonas deja de estar entre los sin zonas, y el que se guarda no sale por guardarse
        m.guardar("sin1", AHORA, listOf(zona("sin1")), setOf("rimac", "chillon"))
        assertFalse("sin1" in m.sinZonas)
        assertEquals(listOf(zona("sin1")), m.filas("sin1"))
        assertEquals(setOf("rimac", "chillon", "sin1"), m.conZonas.toSet())
        // cuando ya no se ven, la memoria vuelve a su tope: salen los usados hace mas tiempo
        m.guardar("lurin", AHORA, listOf(zona("lurin")), emptySet())
        assertEquals(setOf("sin1", "lurin"), m.conZonas.toSet())
    }

    @Test
    fun un_rio_pintado_no_sale_de_la_memoria() {
        val m = MemoriaZonas(2)
        m.guardar("rimac", AHORA, listOf(zona("rimac")), emptySet())
        m.guardar("chillon", AHORA, listOf(zona("chillon")), emptySet())
        // el Rimac esta pintado: al guardar el Lurin sale el Chillon, el usado hace mas tiempo que no se ve
        m.guardar("lurin", AHORA, listOf(zona("lurin")), setOf("rimac"))
        assertEquals(listOf(zona("rimac")), m.filas("rimac"))
        assertNull(m.filas("chillon"))
        assertEquals(setOf("rimac", "lurin"), m.conZonas.toSet())
        // con todos pintados se guardan todos: la memoria no suelta lo que se ve
        m.guardar("mala", AHORA, listOf(zona("mala")), setOf("rimac", "lurin"))
        assertEquals(setOf("rimac", "lurin", "mala"), m.conZonas.toSet())
        // lo pintado se vuelve a armar aunque se haya leido hace mas de 10 min (filas no mira la hora); pedirlo, si
        assertEquals(listOf(zona("rimac")), m.filas("rimac"))
        assertEquals(emptyMap<String, List<ZonaLeida>>(), m.deMemoria(listOf("rimac"), AHORA + TTL, TTL).pintar)
    }

    @Test
    fun cada_carga_arma_tambien_lo_que_se_pinto_mientras_armaba() = runTest {
        // pintado, el Rimac; mientras la carga lo arma (fuera del hilo principal) termina el pedido del Chillon y se pinta
        // con el estado viejo: tambien sale con el estado nuevo
        val pintados = mutableSetOf("rimac")
        val pedidos = mutableListOf<Set<String>>()
        var resultado: Map<String, List<ZonaDibujo>>? = null
        backgroundScope.launch {
            resultado = rearmarPintados({ pintados.toSet() }) { faltan ->
                pedidos += faltan
                delay(1_000L)
                faltan.associateWith { listOf(dibujo(it, tono = TonoZona.ALERTA)) }
            }
        }
        runCurrent()
        assertEquals(listOf(setOf("rimac")), pedidos)
        pintados += "chillon"
        advanceTimeBy(1_000L); runCurrent()
        assertEquals(listOf(setOf("rimac"), setOf("chillon")), pedidos)
        advanceTimeBy(1_000L); runCurrent()
        assertEquals(setOf("rimac", "chillon"), resultado?.keys)
        assertTrue(resultado!!.values.flatten().all { it.tono == TonoZona.ALERTA })
    }

    @Test
    fun lo_que_dejo_de_verse_mientras_armaba_no_vuelve() = runTest {
        val pintados = mutableSetOf("rimac", "chillon")
        var resultado: Map<String, List<ZonaDibujo>>? = null
        backgroundScope.launch {
            resultado = rearmarPintados({ pintados.toSet() }) { faltan -> delay(1_000L); faltan.associateWith { listOf(dibujo(it)) } }
        }
        runCurrent()
        pintados -= "chillon"   // quedo lejos de la vista (soltarZonasLejanas)
        advanceTimeBy(1_000L); runCurrent()
        assertEquals(setOf("rimac"), resultado?.keys)
        // una carga que ya no vale (empezo a aplicarse otra): nada
        var otra: Map<String, List<ZonaDibujo>>? = emptyMap()
        backgroundScope.launch { otra = rearmarPintados({ pintados.toSet() }) { null } }
        runCurrent()
        assertNull(otra)
        // sin nada pintado no se arma nada
        var vacio: Map<String, List<ZonaDibujo>>? = null
        backgroundScope.launch { vacio = rearmarPintados({ emptySet() }) { error("no se arma nada") } }
        runCurrent()
        assertEquals(emptyMap<String, List<ZonaDibujo>>(), vacio)
    }

    @Test
    fun un_rio_pintado_sin_su_memoria_va_en_gris_con_el_estado_nuevo() {
        // pintado con la hidrometria de SENAMHI: un pedazo en azul y otro en gris
        val pintadas = listOf(dibujo("rimac", "rimac-1#0", TonoZona.SIN_SENALES, porSenamhi = true), dibujo("rimac", "rimac-1#1"))
        val ctx = CtxZonas(ahoraMs = AHORA)
        val gris = zonasSinMemoria(rioZonas(NivelZona.SIN_SENALES), pintadas, ctx)
        // los mismos pedazos, ninguno en azul: sin sus filas no se sabe que dice SENAMHI cerca de cada uno
        assertEquals(listOf("rimac-1#0", "rimac-1#1"), gris.map { it.clave })
        assertTrue(gris.all { it.tono == TonoZona.SIN_DATO && !it.porSenamhi && it.hoja != null })
        // con senales, el color de su nivel de ahora
        val alerta = zonasSinMemoria(rioZonas(NivelZona.ALERTA), pintadas, ctx)
        assertEquals(2, alerta.size)
        assertTrue(alerta.all { it.tono == TonoZona.ALERTA && it.nivel == NivelZona.ALERTA })
    }
}
