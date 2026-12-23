package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.Nivel

/** A cuanto queda el rio vigilado y su zona (frontend/src/lib/zonaAhora.js metrosAlCauce y chipsDistancia). */
class DistanciasRioTest {
    // un cauce recto de norte a sur en la longitud -78.50, entre las latitudes -7.20 y -7.10
    private val CAUCE = Geometria.Lineas(listOf(listOf(Coord(-7.20, -78.50), Coord(-7.10, -78.50))))

    private fun cuadrado(lat: Double, lon: Double, lado: Double) = Geometria.Poligonos(
        listOf(listOf(listOf(Coord(lat, lon), Coord(lat, lon + lado), Coord(lat + lado, lon + lado), Coord(lat + lado, lon), Coord(lat, lon)))),
    )

    private fun texto(metros: Double) = DistanciasRio.textoMetros(metros)

    @Test
    fun la_distancia_se_escribe_como_en_la_web() {
        // lib/formato.js km: de 10 en 10 m bajo 995 m (nunca "0 m"), un decimal con coma hasta 9950 m, km enteros despues
        assertEquals("940 m", DistanciasRio.textoMetros(940.0))
        assertEquals("850 m", DistanciasRio.textoMetros(846.0))
        assertEquals("990 m", DistanciasRio.textoMetros(994.0))
        assertEquals("10 m", DistanciasRio.textoMetros(0.0))
        assertEquals("1,0 km", DistanciasRio.textoMetros(996.0))
        assertEquals("1,1 km", DistanciasRio.textoMetros(1104.0))
        assertEquals("1,3 km", DistanciasRio.textoMetros(1250.0))
        assertEquals("8,3 km", DistanciasRio.textoMetros(8300.0))
        assertEquals("9,9 km", DistanciasRio.textoMetros(9949.0))
        assertEquals("10 km", DistanciasRio.textoMetros(9950.0))
        assertEquals("29 km", DistanciasRio.textoMetros(28_700.0))
        assertEquals("166 km", DistanciasRio.textoMetros(166_000.0))
    }

    @Test
    fun metros_al_cauce_con_proyeccion_local() {
        // 0,01 grados de longitud al este del cauce, a la latitud -7,15: unos 1 104 m
        val m = DistanciasRio.metrosAlCauce(-7.15, -78.49, CAUCE)!!
        assertTrue("$m", m in 1_050.0..1_160.0)
        // mas alla del extremo del tramo se mide al vertice
        val alNorte = DistanciasRio.metrosAlCauce(-7.09, -78.50, CAUCE)!!
        assertTrue("$alNorte", alNorte in 1_050.0..1_160.0)
        assertNull(DistanciasRio.metrosAlCauce(-7.15, -78.49, null))
        assertNull(DistanciasRio.metrosAlCauce(-7.15, -78.49, Geometria.Lineas(listOf(emptyList()))))
    }

    @Test
    fun cerca_del_rio_sin_mapa_de_zonas_o_sin_leerlo() {
        val m = DistanciasRio.metrosAlCauce(-7.15, -78.49, CAUCE)!!
        assertEquals(
            listOf("A ${texto(m)} del río Mashcón", "Este río aún no tiene mapa de la zona que podría inundarse"),
            DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, emptyList(), Nivel.NORMAL).map { it.texto },
        )
        // las zonas no se pudieron leer: no se dice nada de ellas
        assertEquals(listOf("A ${texto(m)} del río Mashcón"), DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, null, Nivel.NORMAL).map { it.texto })
    }

    @Test
    fun dentro_de_la_zona_se_pinta_solo_si_es_un_peligro() {
        val zona = cuadrado(-7.16, -78.50, 0.02)   // cubre el punto (-7.15, -78.49)
        val enAlerta = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(zona), Nivel.ALERTA)
        assertEquals("Dentro de la zona que podría inundarse", enAlerta[1].texto)
        assertEquals(Nivel.ALERTA, enAlerta[1].nivel)
        assertTrue(enAlerta[1].dentro)
        // "atentos" (web) es aviso: tambien un peligro
        assertEquals(Nivel.AVISO, DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(zona), Nivel.AVISO)[1].nivel)
        val tranquilo = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(zona), Nivel.NORMAL)
        assertNull(tranquilo[1].nivel)   // "normal" no es un peligro: el chip no va en verde (relleno neutro)
        assertTrue(tranquilo[1].dentro)
        assertNull(tranquilo[0].nivel)
        assertTrue(!tranquilo[0].dentro)
        // sin saber como esta el rio, tampoco
        assertNull(DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(zona), Nivel.SIN_DATO)[1].nivel)
        // la zona estimada de un rio del pais lo dice entre parentesis (lenguaje.js FRASES_RIO_PAIS.dentroZona)
        assertEquals(
            "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)",
            DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, listOf(zona), Nivel.NORMAL, estimada = true)[1].texto,
        )
    }

    @Test
    fun fuera_de_la_zona_cerca_lejos_o_de_otro_tramo() {
        // la zona empieza unos 550 m al este del punto (y el rio queda a 1,1 km al oeste): solo a cuanto queda, sin color
        // aunque el rio este en alerta (nunca "fuera de la zona": no afirma que ahi no llega el agua)
        val cercana = cuadrado(-7.16, -78.485, 0.02)
        val chip = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(cercana), Nivel.ALERTA)[1]
        assertTrue(chip.texto, Regex("^A 5\\d0 m de la zona que podría inundarse$").matches(chip.texto))
        assertNull(chip.nivel)
        assertTrue(!chip.dentro)
        // a mas de 1 km, igual: "A 1,3 km de la zona que podría inundarse"
        val masLejos = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(cuadrado(-7.16, -78.478, 0.02)), Nivel.ALERTA)[1]
        assertEquals("A 1,3 km de la zona que podría inundarse", masLejos.texto)
        assertNull(masLejos.nivel)
        // la zona estimada de un rio del pais (FRASES_RIO_PAIS.aZona)
        val estimada = DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, listOf(cercana), Nivel.NORMAL, estimada = true)[1]
        assertTrue(estimada.texto, Regex("^A \\d+ m de la zona que podría inundarse \\(estimación SIFEC con el relieve\\)$").matches(estimada.texto))
        assertTrue(listOf(chip, masLejos, estimada).none { it.texto.contains("Fuera") })
        // una zona a 20 km es de otro tramo del rio
        val otroTramo = cuadrado(-7.35, -78.50, 0.01)
        assertEquals(
            "El mapa de la zona que podría inundarse es de otro tramo de este río",
            DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(otroTramo), Nivel.NORMAL)[1].texto,
        )
    }

    @Test
    fun lejos_del_rio_solo_se_dice_cual_es_el_mas_cercano() {
        val chips = DistanciasRio.chips("Río Mashcón", -7.15, -78.10, CAUCE, emptyList(), Nivel.NORMAL)
        assertEquals(1, chips.size)
        assertTrue(chips[0].texto, chips[0].texto.startsWith("El río vigilado más cercano está a ") && chips[0].texto.endsWith(" (Mashcón)"))
    }

    @Test
    fun una_zona_sin_poligono_legible_no_rompe_ni_inventa() {
        val vacia = Geometria.Poligonos(listOf(emptyList()))
        val chips = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(vacia), Nivel.ALERTA)
        assertEquals(1, chips.size)
        assertNull(DistanciasRio.metrosAZona(-7.15, -78.49, vacia))
        assertEquals("del río Mashcón", DistanciasRio.delRio("Río Mashcón"))
        assertEquals("de la quebrada Ingenio", DistanciasRio.delRio("Quebrada Ingenio"))
        assertEquals("del río Chonta", DistanciasRio.delRio("Chonta"))
    }
}
