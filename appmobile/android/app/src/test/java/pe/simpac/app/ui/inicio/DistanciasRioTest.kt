package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.TrazoRio

/**
 * A cuanto queda el rio mas cercano (un vigilado o uno del pais con trazo) y su zona (frontend/src/lib/zonaAhora.js
 * metrosAlCauce, candidatosZona, chipsDistancia y chipSinZonas).
 */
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
        val sinMapa = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, emptyList(), Nivel.NORMAL)
        assertEquals(listOf("A ${texto(m)} del río Mashcón", "Este río aún no tiene mapa de la zona que podría inundarse"), sinMapa.map { it.texto })
        // el que dice por que no hay zona va punteado, sin color: no afirma nada del nivel (zonaAhora.js chipSinZonas)
        assertEquals(listOf(false, true), sinMapa.map { it.punteado })
        assertNull(sinMapa[1].nivel)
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
            DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, listOf(zona), Nivel.NORMAL, trazado = true)[1].texto,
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
        val estimada = DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, listOf(cercana), Nivel.NORMAL, trazado = true)[1]
        assertTrue(estimada.texto, Regex("^A \\d+ m de la zona que podría inundarse \\(estimación SIFEC con el relieve\\)$").matches(estimada.texto))
        assertTrue(listOf(chip, masLejos, estimada).none { it.texto.contains("Fuera") })
        // una zona a 20 km es de otro tramo del rio
        val otroTramo = cuadrado(-7.35, -78.50, 0.01)
        val deOtroTramo = DistanciasRio.chips("Río Mashcón", -7.15, -78.49, CAUCE, listOf(otroTramo), Nivel.NORMAL)[1]
        assertEquals("El mapa de la zona que podría inundarse es de otro tramo de este río", deOtroTramo.texto)
        assertTrue(deOtroTramo.punteado)
        assertTrue(listOf(chip, masLejos, estimada).none { it.punteado })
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
        // como la web (zonaAhora.js delRio): no le agrega "río" a un nombre que no lo trae
        assertEquals("del Chonta", DistanciasRio.delRio("Chonta"))
    }

    @Test
    fun un_rio_del_pais_dice_que_es_el_trazo_de_ana_con_los_textos_de_la_web() {
        val m = DistanciasRio.metrosAlCauce(-7.15, -78.49, CAUCE)!!
        // lenguaje.js FRASES_RIO_PAIS: la distancia con "(trazo de ANA)"; sin zonas, la franja junto al cauce es referencial
        val sinZonas = DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, emptyList(), Nivel.NORMAL, trazado = true)
        assertEquals(
            listOf("A ${texto(m)} del río Rímac (trazo de ANA)", "Este río no tiene mapa de zonas; la franja junto al cauce es solo referencial"),
            sinZonas.map { it.texto },
        )
        assertEquals(listOf(false, true), sinZonas.map { it.punteado })
        // sus zonas de otro tramo
        val otroTramo = DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, listOf(cuadrado(-7.35, -78.50, 0.01)), Nivel.NORMAL, trazado = true)[1]
        assertEquals("El mapa de zonas de este río es de otro tramo; aquí la franja junto al cauce es solo referencial", otroTramo.texto)
        assertTrue(otroTramo.punteado)
        // sus zonas aun no llegan (o no se pudieron consultar): solo la distancia
        assertEquals(
            listOf("A ${texto(m)} del río Rímac (trazo de ANA)"),
            DistanciasRio.chips("Río Rímac", -7.15, -78.49, CAUCE, null, Nivel.NORMAL, trazado = true).map { it.texto },
        )
        // a mas de 30 km, el rio con trazo mas cercano (sin "río" delante, como zonaAhora.js `corto`)
        val lejos = DistanciasRio.chips("Río Mantaro", -7.15, -78.10, CAUCE, emptyList(), Nivel.NORMAL, trazado = true)
        assertEquals(1, lejos.size)
        assertTrue(lejos[0].texto, Regex("^El río con trazo más cercano está a \\d+ km \\(Mantaro\\)$").matches(lejos[0].texto))
        assertTrue(DistanciasRio.chips(null, -7.15, -78.10, CAUCE, emptyList(), Nivel.NORMAL, trazado = true)[0].texto.endsWith(" (sin nombre)"))
    }

    @Test
    fun un_trazo_sin_estacion_lo_dice_en_lugar_del_mapa_de_zonas() {
        // zonaAhora.js: "A 150 m del río Ichu" (sin "trazo de ANA") y que no tiene estacion, punteado; nada del mapa de zonas
        val m = DistanciasRio.metrosAlCauce(-7.15, -78.49, CAUCE)!!
        val sinEstacion = "El río Ichu no tiene estación de medición de ANA ni de SENAMHI"
        fun chips(zonas: List<Geometria.Poligonos>?) =
            DistanciasRio.chips("Río Ichu", -7.15, -78.49, CAUCE, zonas, Nivel.SIN_DATO, trazado = true, sinEstacion = true)
        assertEquals(listOf("A ${texto(m)} del río Ichu", sinEstacion), chips(emptyList()).map { it.texto })
        assertEquals(listOf(false, true), chips(emptyList()).map { it.punteado })
        assertEquals(listOf("A ${texto(m)} del río Ichu", sinEstacion), chips(null).map { it.texto })
        assertEquals(listOf("A ${texto(m)} del río Ichu", sinEstacion), chips(listOf(cuadrado(-7.35, -78.50, 0.01))).map { it.texto })
        // con una zona que cubre el lugar, a cuanto queda (sin color: el rio no tiene con que medirse)
        val conZona = chips(listOf(cuadrado(-7.16, -78.485, 0.02)))
        assertEquals(3, conZona.size)
        assertTrue(conZona[1].texto, conZona[1].texto.endsWith("de la zona que podría inundarse (estimación SIFEC con el relieve)"))
        assertNull(conZona[1].nivel)
        assertEquals(sinEstacion, conZona[2].texto)
        // la quebrada, con su articulo
        assertEquals(
            "La quebrada Ingenio no tiene estación de medición de ANA ni de SENAMHI",
            DistanciasRio.chips("Quebrada Ingenio", -7.15, -78.49, CAUCE, null, Nivel.SIN_DATO, trazado = true, sinEstacion = true)[1].texto,
        )
    }

    @Test
    fun el_rio_y_del_rio_como_la_web() {
        // zonaAhora.js nombreRio, elRio y delRio: el nombre tal como viene, en minuscula su primera palabra si es un cuerpo de agua
        assertEquals("el río Mashcón", DistanciasRio.elRio("Río Mashcón"))
        assertEquals("la quebrada Ingenio", DistanciasRio.elRio("Quebrada Ingenio"))
        assertEquals("la laguna Parón", DistanciasRio.elRio("Laguna Parón"))
        assertEquals("el lago Titicaca", DistanciasRio.elRio("Lago Titicaca"))
        assertEquals("el Mantaro", DistanciasRio.elRio("Mantaro"))
        assertEquals("el río", DistanciasRio.elRio(null))
        assertEquals("del río Chancay (Huaral)", DistanciasRio.delRio("Río Chancay (Huaral)"))
        assertEquals("de la laguna Parón", DistanciasRio.delRio("Laguna Parón"))
        assertEquals("del lago Titicaca", DistanciasRio.delRio("Lago Titicaca"))
        assertEquals("del Mantaro", DistanciasRio.delRio("Mantaro"))
        assertEquals("del río", DistanciasRio.delRio(null))
    }

    /** Un trazo de prueba con sus puntos (lat, lon). */
    private fun trazo(id: String, vararg puntos: Pair<Double, Double>): TrazoRio =
        TrazoRio.de(id, Geometria.Lineas(listOf(puntos.map { Coord(it.first, it.second) })))!!

    @Test
    fun cerca_elige_el_mas_cercano_de_todos_y_lista_los_trazos_a_30_km() {
        val (lat, lon) = -7.15 to -78.49
        // tres trazos de norte a sur: a unos 1,1 km, 11 km y 44 km al este
        val uno = trazo("uno", -7.30 to -78.48, -7.00 to -78.48)
        val diez = trazo("diez", -7.30 to -78.39, -7.00 to -78.39)
        val lejano = trazo("lejano", -7.30 to -78.09, -7.00 to -78.09)
        val nombres = mapOf("uno" to "Río Uno", "diez" to "Río Diez")
        val r = DistanciasRio.cerca(lat, lon, emptyList(), listOf(lejano, diez, uno), nombre = { nombres[it] ?: it }, soloTrazo = { it == "diez" })
        assertEquals("uno", r.cercano?.id)
        assertEquals("Río Uno", r.cercano?.nombre)
        assertTrue(r.cercano!!.trazado)
        assertEquals(listOf("uno", "diez"), r.trazados.map { it.id })
        assertEquals(listOf(false, true), r.trazados.map { it.soloTrazo })
        assertEquals(DistanciasRio.metrosAlCauce(lat, lon, diez.lineas)!!, r.trazados[1].metros, 0.0)
        // un vigilado mas cerca gana (a igual distancia, tambien); los trazos a 30 km o menos se listan igual
        val vigilado = RioCerca("mashcon", "Río Mashcón", 500.0)
        val conVigilado = DistanciasRio.cerca(lat, lon, listOf(vigilado), listOf(lejano, diez, uno))
        assertSame(vigilado, conVigilado.cercano)
        assertEquals(listOf("uno", "diez"), conVigilado.trazados.map { it.id })
        val empate = vigilado.copy(metros = DistanciasRio.metrosAlCauce(lat, lon, uno.lineas)!!)
        assertSame(empate, DistanciasRio.cerca(lat, lon, listOf(empate), listOf(uno)).cercano)
        // sin nada a 30 km, el mas cercano aunque quede lejos, y ninguno en la lista
        val solo = DistanciasRio.cerca(lat, lon, emptyList(), listOf(lejano))
        assertEquals("lejano", solo.cercano?.id)
        assertTrue(solo.cercano!!.metros > DistanciasRio.LEJOS_M)
        assertTrue(solo.trazados.isEmpty())
        // un vigilado lejos no tapa a un trazo cerca
        assertEquals("uno", DistanciasRio.cerca(lat, lon, listOf(vigilado.copy(metros = 80_000.0)), listOf(uno)).cercano?.id)
        assertNull(DistanciasRio.cerca(lat, lon, emptyList(), emptyList()).cercano)
    }

    @Test
    fun cerca_mide_solo_los_trazos_que_pueden_entrar_o_ganar() {
        // 120 trazos cortos en una grilla de 12 x 10, cada medio grado (unos 55 km). La poda por caja (Inicio arma esto con
        // los 124 trazos del pais en cada armado y al leer la copia): de 120 se miden unos pocos
        val trazos = (0 until 12).flatMap { i ->
            (0 until 10).map { j ->
                val la = -5.0 - i * 0.5
                val lo = -80.0 + j * 0.5
                trazo("t${i}_$j", la to lo, la - 0.05 to lo + 0.05)
            }
        }
        fun cercaContando(lat: Double, lon: Double, vigilados: List<RioCerca> = emptyList()): Pair<RiosCerca, List<String>> {
            val medidos = mutableListOf<String>()
            val r = DistanciasRio.cerca(lat, lon, vigilados, trazos, medir = { t -> medidos += t.rioAna; DistanciasRio.metrosAlCauce(lat, lon, t.lineas) })
            return r to medidos
        }
        // junto a uno: las cajas de los demas quedan a mas de 30 km y mas lejos que el: se mide ese solo
        val (junto, medidosJunto) = cercaContando(-7.51, -78.0)
        assertEquals("t5_4", junto.cercano?.id)
        assertEquals(listOf("t5_4"), junto.trazados.map { it.id })
        assertEquals(listOf("t5_4"), medidosJunto)
        // lejos de todos (unos 330 km al norte de la grilla): solo los que pueden ganar, menos de 10 de 120
        val (lejos, medidosLejos) = cercaContando(-2.0, -78.0)
        assertEquals("t0_4", lejos.cercano?.id)
        assertTrue(lejos.trazados.isEmpty())
        assertTrue("se midieron ${medidosLejos.size}: $medidosLejos", medidosLejos.size < 10)
        assertEquals("t0_4", medidosLejos.first())
        // con un vigilado a 500 m, igual: el trazo de al lado entra en la lista y ninguno mas se mide
        val (conVigilado, medidosVig) = cercaContando(-7.51, -78.0, listOf(RioCerca("vig", "Río Vigilado", 500.0)))
        assertEquals("vig", conVigilado.cercano?.id)
        assertEquals(listOf("t5_4"), medidosVig)
    }

    @Test
    fun cerca_mide_solo_lo_necesario_y_da_lo_mismo_que_medirlos_todos() {
        // 120 trazos al azar (semilla fija) en unos 300 km alrededor de varios puntos: lo mismo que medirlos todos
        val azar = java.util.Random(23122026)
        fun cerca(c: Double, ancho: Double) = c + (azar.nextDouble() - 0.5) * ancho
        val trazos = (1..120).map { i ->
            val la = cerca(-9.0, 3.0)
            val lo = cerca(-77.0, 3.0)
            trazo("t$i", *(0 until 2 + azar.nextInt(4)).map { cerca(la, 0.6) to cerca(lo, 0.6) }.toTypedArray())
        }
        repeat(40) { k ->
            val lat = cerca(-9.0, 3.4)
            val lon = cerca(-77.0, 3.4)
            val vigilados = if (k % 3 == 0) listOf(RioCerca("vig", "Río Vigilado", 2_000.0 + azar.nextDouble() * 60_000)) else emptyList()
            val r = DistanciasRio.cerca(lat, lon, vigilados, trazos)
            val medidos = trazos.map { it.rioAna to DistanciasRio.metrosAlCauce(lat, lon, it.lineas)!! }
            val mejorTrazo = medidos.minBy { it.second }
            val esperado = vigilados.firstOrNull()?.takeIf { it.metros <= mejorTrazo.second }?.id ?: mejorTrazo.first
            assertEquals("punto $k", esperado, r.cercano?.id)
            val dentro = medidos.filter { it.second <= DistanciasRio.LEJOS_M }.sortedBy { it.second }
            assertEquals("punto $k", dentro.map { it.first }, r.trazados.map { it.id })
            assertEquals("punto $k", dentro.map { it.second }, r.trazados.map { it.metros })
        }
    }
}
