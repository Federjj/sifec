package pe.simpac.app

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.AvisoVigente
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Paleta
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio

/**
 * Los mismos casos que frontend/src/lib/cauces.test.js y zonaRio.test.js (filas reales del 14-10-2026,
 * recortadas): la app debe pintar cada rio del mismo color que la web.
 */
class CaucesTest {
    private val HUALLAGA = RioCauceMapa(rio_ana = "huallaga", rio = "Huallaga", nombre = "Río Huallaga", departamento = "Huánuco, Loreto, San Martín", estaciones = listOf("Lagunas", "Picota", "Puente Pérez", "Tingo María"))
    private val JEQUETEPEQUE = RioCauceMapa(rio_ana = "jequetepeque", rio = "Jequetepeque", nombre = "Río Jequetepeque", estaciones = listOf("Yonán"))
    private val MASHCON_CAUCE = RioCauceMapa(rio_ana = "mashcon", rio = "Mashcon", nombre = "Río Mashcón", estaciones = listOf("Mashcón"), vigilado = true)
    // lecturas de las 06:00 del 14-10-2026; AHORA son las 07:00 de Lima: al dia (Cauces.medicionAlDia)
    private val LAGUNAS = CaudalActual(estacion = "Lagunas", rio = "Huallaga", fecha = "2026-10-14", hora = "06:00", valor = 111.84, unidad = "m.s.n.m", umbral_alerta = 111.95, umbral_emergencia = 111.21, tendencia = "Ascendente", lat = -5.23, lon = -75.67)
    private val PICOTA = CaudalActual(estacion = "Picota", rio = "Huallaga", fecha = "2026-10-14", hora = "06:00", valor = 938.54, unidad = "m³/s", umbral_alerta = 8130.38, umbral_emergencia = 9883.48, tendencia = "Ascendente", lat = -6.92, lon = -76.33)
    private val TINGO = CaudalActual(estacion = "Tingo Maria", rio = "Huallaga", fecha = "2026-10-14", hora = "06:00", valor = 159.9, unidad = "m³/s", umbral_alerta = 1010.0, umbral_emergencia = 1178.0, lat = -9.3, lon = -76.0)
    private val YONAN = CaudalActual(estacion = "Yonán", rio = "Jequetepeque", fecha = "2026-10-14", hora = "06:00", valor = 12.0, unidad = "m³/s", umbral_alerta = 400.0, umbral_emergencia = 600.0, lat = -7.25, lon = -79.0)
    private val MASHCON = CaudalActual(estacion = "Mashcón", rio = "Mashcon", fecha = "2026-10-14", hora = "06:00", valor = 0.13, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, lat = -7.1, lon = -78.5)
    private val SUMBAY = CaudalActual(estacion = "Sumbay", rio = "Sumbay", fecha = "2026-10-14", hora = "06:00", valor = 3.0, unidad = "m³/s", umbral_alerta = 40.0, umbral_emergencia = 60.0, lat = -16.0, lon = -71.4)
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", estacion_ana = "Mashcón", rio_ana = "Mashcon")
    private val AHORA = Tiempo.parsearMs("2026-10-14T12:00:00Z")!!
    private val AVISO_NARANJA = AvisoHidro(numero = 1645, titulo = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO HUALLAGA - ESTACIÓN LAGUNAS", nivel = 3, sentido = "crecida", inicio = "2026-10-12T05:00:00+00:00", fin = null, url = "https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=70609&ce=230603", visto_en = "2026-10-14T10:58:09+00:00")

    @Test
    fun textoRio_tranquilo_atento_alerta_emergencia_y_bajo() {
        val t = Cauces.textoRio(PICOTA)
        assertEquals(EstadoCauce.NORMAL, t.estado)
        assertEquals("Tranquilo", t.etiqueta)
        assertEquals("Río Huallaga (Picota)", t.titulo)
        assertTrue(t.frase, t.frase.startsWith("Tranquilo. Lleva 938,54 m³/s, el 12 % del caudal que activa la alerta (8130,38 m³/s). Está subiendo."))
        assertEquals(EstadoCauce.ATENTO, Cauces.textoRio(PICOTA.copy(valor = 7000.0)).estado)
        assertEquals(EstadoCauce.ALERTA, Cauces.textoRio(PICOTA.copy(valor = 8500.0)).estado)
        assertEquals(EstadoCauce.EMERGENCIA, Cauces.textoRio(PICOTA.copy(valor = 9900.0)).estado)
        // Lagunas vigila nivel bajo (emergencia < alerta): "alerta" por nivel bajo, no es crecida
        val bajo = Cauces.textoRio(LAGUNAS)
        assertTrue(bajo.bajo)
        assertEquals(EstadoCauce.ALERTA, bajo.estado)
        assertEquals("Río muy bajo", bajo.etiqueta)
        // sin medicion o sin umbral: sin dato
        assertEquals(EstadoCauce.SD, Cauces.textoRio(PICOTA.copy(valor = null)).estado)
        assertEquals(EstadoCauce.SD, Cauces.textoRio(PICOTA.copy(umbral_alerta = null)).estado)
        // niveles en metros: a menos de 50 cm, atento; en el Titicaca no
        assertEquals(EstadoCauce.ATENTO, Cauces.textoRio(CaudalActual(estacion = "X", rio = "Napo", valor = 4.7, unidad = "m", umbral_alerta = 5.0, umbral_emergencia = 6.0)).estado)
        assertEquals(EstadoCauce.NORMAL, Cauces.textoRio(CaudalActual(estacion = "X", rio = "Titicaca", valor = 4.7, unidad = "m", umbral_alerta = 5.0, umbral_emergencia = 6.0)).estado)
    }

    @Test
    fun lecturasDelCauce_mismo_rio_y_estacion_sin_tildes() {
        assertEquals(listOf(LAGUNAS, PICOTA, TINGO), Cauces.lecturasDelCauce(HUALLAGA, listOf(LAGUNAS, PICOTA, TINGO, YONAN)))
        assertEquals(listOf(YONAN), Cauces.lecturasDelCauce(JEQUETEPEQUE, listOf(YONAN.copy(estacion = "Otra"), YONAN)))
    }

    /** Un trazo de prueba con sus puntos (lon, lat), como los escribe el GeoJSON. */
    private fun trazo(rioAna: String, vararg lonLat: Pair<Double, Double>): TrazoRio =
        TrazoRio.de(rioAna, Geometria.Lineas(listOf(lonLat.map { Coord(it.second, it.first) })))!!

    @Test
    fun lecturasDelCauce_una_estacion_del_mismo_rio_junto_al_trazo_entra_aunque_no_este_en_la_lista() {
        // cauces.test.js: rio_cauce piura (14-10) solo lista Puente Sanchez Cerro; ANA sumo despues Puente Ñacara, a ~75 m
        val piura = RioCauceMapa(rio_ana = "piura_t", rio = "Piura", nombre = "Río Piura", estaciones = listOf("Puente Sanchez Cerro"))
        val t = trazo("piura_t", -80.63 to -5.19, -80.35 to -5.15, -80.1 to -5.12)
        val sanchez = CaudalActual(estacion = "Puente Sanchez Cerro", rio = "Piura", valor = 60.0, unidad = "m³/s", umbral_alerta = 1600.0, lat = -5.19, lon = -80.63)
        val nacara = CaudalActual(estacion = "Puente Ñacara", rio = "Piura", valor = 40.0, unidad = "m³/s", umbral_alerta = 830.0, lat = -5.1207, lon = -80.1)
        val lejos = nacara.copy(estacion = "Otra del Piura", lat = -5.3, lon = -80.1)   // ~20 km al sur del trazo
        val otroRio = nacara.copy(estacion = "Ñacara del Chira", rio = "Chira")
        val todas = listOf(sanchez, nacara, lejos, otroRio)
        assertEquals(listOf("Puente Sanchez Cerro", "Puente Ñacara"), Cauces.lecturasDelCauce(piura, todas, t).map { it.estacion })
        // sin punto no se puede medir: solo por la lista
        assertEquals(emptyList<CaudalActual>(), Cauces.lecturasDelCauce(piura, listOf(nacara.copy(lat = null, lon = null)), t))
        // sin la geometria (no se leyo), solo la lista
        assertEquals(listOf(sanchez), Cauces.lecturasDelCauce(piura, todas))
        // la misma regla con el rio y la lista sueltos (Inicio: rio_cauce_mapa sin geometria mas el trazo aparte)
        assertEquals(listOf(sanchez, nacara), Cauces.lecturasDelCauce("Piura", listOf("Puente Sanchez Cerro"), todas, t))
        // y en el mapa: emparejarCauces con los trazos ya convertidos
        val e = Cauces.emparejarCauces(listOf(piura), todas, emptyList(), mapOf("piura_t" to t))
        assertEquals(listOf(sanchez, nacara), e.rios.single().lecturas)
        assertEquals(listOf(lejos, otroRio), e.sinTrazo)
        // el trazo tal como llega de rio_cauce_mapa (cauce_lejos)
        val json = Json.parseToJsonElement("""{"type":"MultiLineString","coordinates":[[[-80.63,-5.19],[-80.35,-5.15],[-80.1,-5.12]]]}""")
        assertEquals(listOf(sanchez, nacara), Cauces.lecturasDelCauce(piura, todas, TrazoRio.de("piura_t", json)))
        assertNull(TrazoRio.de("piura_t", Json.parseToJsonElement("""{"type":"Point","coordinates":[-80.63,-5.19]}""")))
    }

    @Test
    fun lecturasDelCauce_la_puntuacion_no_separa_nombres_y_biavo_es_el_biabo() {
        // caudal_actual 18-12-2026: "Bigote." con punto y el rio "Biavo" de la estacion Biavo (cauces.test.js)
        val bigote = RioCauceMapa(rio_ana = "bigote_t", rio = "Bigote", nombre = "Río Bigote", estaciones = listOf("Bigote"))
        assertEquals(1, Cauces.lecturasDelCauce(bigote, listOf(CaudalActual(estacion = "Bigote.", rio = "Bigote", valor = 3.0))).size)
        val biabo = RioCauceMapa(rio_ana = "biabo_t", rio = "Biabo", nombre = "Río Biabo", estaciones = listOf("Biavo"))
        val biavo = CaudalActual(estacion = "Biavo", rio = "Biavo", valor = 40.0, lat = -7.05, lon = -76.45)
        assertEquals(listOf(biavo), Cauces.lecturasDelCauce(biabo, listOf(biavo)))
        assertEquals(listOf(biavo), Cauces.lecturasDelCauce("Biabo", listOf("Biavo"), listOf(biavo)))   // Inicio y Semaforo, sin geometria
        // trazo sin lista de estaciones (rio_cauce_mapa de hoy): las de su rio que caen en su caja
        val hacienda = CaudalActual(estacion = "Hacienda Barrios", rio = "Bigote.", valor = 7.18, umbral_alerta = 300.0, lat = -5.2899, lon = -79.6992)
        val otra = hacienda.copy(estacion = "Lejos", lat = -9.5, lon = -76.0)
        val sinLista = RioCauceMapa(rio_ana = "bigote_x", rio = "Bigote", nombre = "Río Bigote", estaciones = emptyList())
        val t = trazo("bigote_x", -79.858 to -5.327, -79.561 to -5.112)
        assertEquals(listOf("Hacienda Barrios"), Cauces.lecturasDelCauce(sinLista, listOf(hacienda, otra, YONAN), t).map { it.estacion })
        assertEquals(emptyList<CaudalActual>(), Cauces.lecturasDelCauce(sinLista, listOf(hacienda, otra, YONAN)))   // sin su caja, ninguna
        val biaboSinLista = biabo.copy(estaciones = emptyList())
        assertEquals(listOf(biavo), Cauces.lecturasDelCauce(biaboSinLista, listOf(biavo), trazo("biabo_t", -76.6 to -7.2, -76.3 to -6.9)))
        val madre = RioCauceMapa(rio_ana = "madre de dios", rio = "Madre De Dios", nombre = "Río Madre de Dios", estaciones = listOf("Amaru Mayu"))
        assertEquals(1, Cauces.lecturasDelCauce(madre, listOf(CaudalActual(estacion = "Amaru Mayu", rio = "Madre\u00A0De\u00A0Dios", valor = 7.0))).size)
        val coata = RioCauceMapa(rio_ana = "coata", rio = "Coata", nombre = "Río Coata", estaciones = listOf("Pte. Coata-Unocolla"))
        assertEquals(1, Cauces.lecturasDelCauce(coata, listOf(CaudalActual(estacion = "Pte Coata Unocolla", rio = "Coata", valor = 1.0))).size)
    }

    @Test
    fun emparejarCauces_salta_el_vigilado_y_deja_aparte_las_estaciones_sin_trazo() {
        val e = Cauces.emparejarCauces(listOf(HUALLAGA, JEQUETEPEQUE, MASHCON_CAUCE), listOf(LAGUNAS, PICOTA, YONAN, MASHCON, SUMBAY), listOf(VIGILADO))
        assertEquals(listOf("huallaga", "jequetepeque"), e.rios.map { it.fila.rio_ana })
        assertEquals(listOf(SUMBAY), e.sinTrazo)   // el Mashcon es vigilado: ni "sin trazo" ni trazo nacional
        val otra = Cauces.emparejarCauces(listOf(MASHCON_CAUCE.copy(vigilado = false)), listOf(MASHCON), listOf(VIGILADO))
        assertEquals(0, otra.rios.size)
    }

    @Test
    fun peorLectura_manda_la_peor_de_crecida_y_el_nivel_bajo_cuenta_como_normal() {
        assertEquals(LAGUNAS, Cauces.peorLectura(listOf(LAGUNAS, PICOTA)))   // empate normal/normal: la primera
        val crecida = PICOTA.copy(valor = 8500.0)
        assertEquals(crecida, Cauces.peorLectura(listOf(LAGUNAS, crecida, TINGO)))
        assertNull(Cauces.peorLectura(emptyList()))
    }

    @Test
    fun estadoRio_ana_manda_sin_aviso_el_aviso_naranja_si_es_mas_alto_y_uno_vencido_no() {
        val tranquilo = Cauces.estadoRio(listOf(PICOTA, TINGO), ahoraMs = AHORA)
        assertEquals(EstadoCauce.NORMAL, tranquilo.cauce.estado)
        assertEquals(NivelZona.SIN_SENALES, tranquilo.zona.nivel)
        assertFalse(Cauces.esFuerte(tranquilo))
        val aviso = Cauces.estadoRio(listOf(LAGUNAS, PICOTA, TINGO), listOf(AVISO_NARANJA), ahoraMs = AHORA)
        assertEquals(EstadoCauce.ALERTA, aviso.cauce.estado)
        assertTrue(aviso.cauce.porAviso)
        assertEquals("naranja", aviso.cauce.color)
        assertEquals(NivelZona.ALERTA, aviso.zona.nivel)
        assertEquals(1645, aviso.zona.avisoHidro?.numero)
        assertTrue(Cauces.esFuerte(aviso))
        val vencido = Cauces.estadoRio(listOf(PICOTA), listOf(AVISO_NARANJA.copy(fin = "2026-10-13T00:00:00Z")), ahoraMs = AHORA)
        assertEquals(EstadoCauce.NORMAL, vencido.cauce.estado)
        // ANA en emergencia por encima de un aviso naranja: manda ANA
        val peorAna = Cauces.estadoRio(listOf(PICOTA.copy(valor = 9900.0)), listOf(AVISO_NARANJA), ahoraMs = AHORA)
        assertEquals(EstadoCauce.EMERGENCIA, peorAna.cauce.estado)
        assertFalse(peorAna.cauce.porAviso)
        // sin estacion (rio solo con aviso SENAMHI): sd sin aviso, el aviso si lo hay
        assertEquals(EstadoCauce.SD, Cauces.estadoRio(emptyList(), ahoraMs = AHORA).cauce.estado)
        assertEquals(EstadoCauce.ALERTA, Cauces.estadoRio(emptyList(), listOf(AVISO_NARANJA), ahoraMs = AHORA).cauce.estado)
        // un aviso en descenso (vaciante) no sube
        assertEquals(EstadoCauce.NORMAL, Cauces.estadoRio(listOf(PICOTA), listOf(AVISO_NARANJA.copy(sentido = "descenso")), ahoraMs = AHORA).cauce.estado)
    }

    @Test
    fun un_aviso_hidrologico_indeterminado_pinta_el_rio_atento_y_las_hojas_dicen_que_no_indica_si_es_crecida() {
        // zonaRio.js estadoCauce: como mucho "atento", con su color real y la marca; map/layers/rios.js lo dice
        val rojo = AVISO_NARANJA.copy(numero = 1700, nivel = 4, sentido = "indeterminado", fin = "2026-10-15T04:59:00Z")
        val est = Cauces.estadoRio(listOf(PICOTA, TINGO), listOf(rojo), ahoraMs = AHORA)   // ANA tranquila
        assertEquals(NivelZona.ATENTOS, est.zona.nivel)
        assertEquals(EstadoCauce.ATENTO, est.cauce.estado)                    // el trazo, el rotulo y el disco
        assertTrue(est.cauce.porAviso)
        assertEquals("rojo", est.cauce.color)
        assertTrue(est.cauce.indeterminado)
        assertEquals(rojo, est.cauce.aviso)
        assertFalse(Cauces.esFuerte(est))                                     // no se ve como alerta con el mapa lejos
        // la hoja del rio: la etiqueta con la estacion del aviso, la nota y el trazo
        assertEquals("Lagunas", Cauces.estacionDelAviso(rojo, listOf(PICOTA, LAGUNAS)))
        assertEquals("Aviso hidrológico rojo (SENAMHI, estación Lagunas; no indica si es crecida o descenso)", Cauces.etiquetaAviso(est.cauce, "Lagunas"))
        assertEquals(
            "Hay un aviso hidrológico rojo de SENAMHI para este río (N.º 1700, vigente hasta el 14 oct 23:59); el aviso no indica si es crecida o descenso. " +
                "Tenlo en cuenta aunque la última medición de ANA diga otra cosa: el aviso puede llegar antes que la lectura nueva.",
            Cauces.notaAviso(est.cauce, ahoraMs = AHORA),
        )
        assertEquals(
            "Hay un aviso hidrológico rojo de SENAMHI para este río (N.º 1700, vigente hasta el 14 oct 23:59); el aviso no indica si es crecida o descenso.",
            Cauces.notaAviso(est.cauce, sinAna = true, ahoraMs = AHORA),
        )
        assertEquals("SIFEC resalta todo el trazo como atento y no con el color del aviso; el aviso tampoco dice qué tramo abarca.", Cauces.trazoDelAviso(est.cauce))
        // el titulo de la hoja de la estacion
        val hoy = java.time.LocalDate.of(2026, 10, 14)
        assertEquals(
            "Río Huallaga - aviso hidrológico rojo de SENAMHI (ANA, hoy 06:00: tranquilo, 938,54 m³/s); no indica si es crecida o descenso",
            Cauces.resumenEstacion("Río Huallaga", PICOTA, Cauces.textoRio(PICOTA), est.cauce, hoy),
        )
        // el de crecida, como siempre: con su color y sin la marca; el trazo, con la frase de la web (rios.js popupCauce)
        val naranja = Cauces.estadoRio(listOf(PICOTA), listOf(AVISO_NARANJA), ahoraMs = AHORA).cauce
        assertEquals("Aviso hidrológico naranja (SENAMHI)", Cauces.etiquetaAviso(naranja))
        assertEquals("SIFEC resalta todo el trazo del río con el color del aviso; el aviso de SENAMHI no dice qué tramo abarca.", Cauces.trazoDelAviso(naranja))
        assertTrue(Cauces.notaAviso(naranja, ahoraMs = AHORA)!!.startsWith("Hay un aviso hidrológico naranja de SENAMHI para este río (N.º 1645)."))
        // sin ninguna lectura de ANA, sin "aunque la última medición de ANA diga otra cosa" (rios.js notaAviso con sinAna)
        assertEquals("Hay un aviso hidrológico naranja de SENAMHI para este río (N.º 1645).", Cauces.notaAviso(naranja, sinAna = true, ahoraMs = AHORA))
        // uno amarillo que no dice si es crecida o descenso pinta en atento, que es su mismo color: la frase de la web
        val amarillo = Cauces.estadoRio(listOf(PICOTA), listOf(rojo.copy(nivel = 2)), ahoraMs = AHORA).cauce
        assertEquals("SIFEC resalta todo el trazo del río con el color del aviso; el aviso de SENAMHI no dice qué tramo abarca.", Cauces.trazoDelAviso(amarillo))
        assertNull(Cauces.notaAviso(Cauces.estadoRio(listOf(PICOTA), ahoraMs = AHORA).cauce))   // sin aviso que pinte, nada
        // sin estacion de ANA con ese nombre, la del titulo con sus tildes ("PUENTE ÑACARA")
        val nacara = rojo.copy(titulo = "SITUACIÓN ACTUAL DEL NIVEL DEL RÍO PIURA - ESTACIÓN PUENTE ÑACARA")
        assertEquals("Puente Ñacara", Cauces.estacionDelAviso(nacara, listOf(PICOTA)))
        assertEquals("San Juan de la Virgen", Cauces.estacionDelAviso(rojo.copy(titulo = "AVISO - ESTACIÓN SAN JUAN DE LA VIRGEN"), emptyList()))
        assertNull(Cauces.estacionDelAviso(rojo.copy(titulo = "AVISO HIDROLÓGICO N° 1700"), emptyList()))
    }

    @Test
    fun un_rio_sin_lectura_de_ana_dice_que_sus_estaciones_no_tienen_una_medicion_reciente() {
        // lib/cauces.js textosSinLectura (los casos de cauces.test.js): el 22-12, con los caudales de ANA cortados, el
        // Chunchuca (dibujado por su aviso 1949) decia "Sin estación de ANA" teniendo la estacion Cacao en su trazo
        val cacao = Cauces.textosSinLectura(listOf("Cacao"), porAviso = true)
        assertEquals("Sin medición reciente de ANA (estación Cacao)", cacao.meta)
        assertEquals("su estación de ANA (Cacao) no tiene una medición reciente: el color es el del aviso hidrológico de SENAMHI.", cacao.trazo)
        // varias, sin repetir
        val ucayali = Cauces.textosSinLectura(listOf("Requena", "Pucallpa", "Requena"), porAviso = true)
        assertEquals("Sin medición reciente de ANA (estaciones Requena y Pucallpa)", ucayali.meta)
        assertEquals("sus estaciones de ANA (Requena y Pucallpa) no tienen una medición reciente: el color es el del aviso hidrológico de SENAMHI.", ucayali.trazo)
        // sin aviso que pinte el trazo no se habla del color del aviso
        assertEquals("su estación de ANA (Cacao) no tiene una medición reciente.", Cauces.textosSinLectura(listOf("Cacao")).trazo)
        // solo con la lista vacia (o sin leer) se dice que ANA no tiene estacion
        for (nada in listOf(emptyList(), null, listOf(""))) {
            val s = Cauces.textosSinLectura(nada, porAviso = true)
            assertEquals("Sin estación de ANA", s.meta)
            assertEquals("ANA no tiene una estación de caudal en este río: el color es el del aviso hidrológico de SENAMHI.", s.trazo)
        }
        // hasta tres en la etiqueta y cuatro en el texto (lista)
        val muchas = Cauces.textosSinLectura(listOf("A", "B", "C", "D", "E"))
        assertEquals("Sin medición reciente de ANA (estaciones A, B, C y 2 más)", muchas.meta)
        assertEquals("sus estaciones de ANA (A, B, C, D y 1 más) no tienen una medición reciente.", muchas.trazo)
    }

    @Test
    fun estadoRio_con_senal_de_lluvia_sobre_la_cuenca_deja_la_zona_atenta_y_el_cauce_tranquilo() {
        // la misma regla que el Mashcon (estadoZona): el aviso naranja de lluvias en curso deja "atentos", el color del
        // trazo sigue siendo el de ANA; asi el halo que late y la hoja dicen lo mismo que el chip de Inicio (Rios.resumir)
        val naranja = AvisoLluviaSenal(tipo = "meteorologico", numero = 412, nivel = 3, en_curso = true, inicio = "2026-10-14T05:00:00+00:00", fin = null, url = "https://www.senamhi.gob.pe/?p=aviso-meteorologico-detalle&a=2026&b=412")
        val est = Cauces.estadoRio(listOf(PICOTA), avisosLluvia = listOf(naranja), ahoraMs = AHORA)
        assertEquals(EstadoCauce.NORMAL, est.cauce.estado)
        assertFalse(est.cauce.porAviso)
        assertEquals(NivelZona.ATENTOS, est.zona.nivel)
        assertEquals("aviso_lluvia", est.zona.senales.first().clave)
        assertFalse(Cauces.esFuerte(est))
        // amarillo o de manana no cambia nada, igual que sin senales (lo que trae hoy rio_cauce_senal)
        assertEquals(NivelZona.SIN_SENALES, Cauces.estadoRio(listOf(PICOTA), avisosLluvia = listOf(naranja.copy(nivel = 2)), ahoraMs = AHORA).zona.nivel)
        assertEquals(NivelZona.SIN_SENALES, Cauces.estadoRio(listOf(PICOTA), avisosLluvia = listOf(naranja.copy(en_curso = false)), ahoraMs = AHORA).zona.nivel)
        assertEquals(NivelZona.SIN_SENALES, Cauces.estadoRio(listOf(PICOTA), ahoraMs = AHORA).zona.nivel)
        // el aviso hidrologico sigue mandando por encima de la senal de la cuenca
        val conHidro = Cauces.estadoRio(listOf(PICOTA), listOf(AVISO_NARANJA), listOf(naranja), ahoraMs = AHORA)
        assertEquals(NivelZona.ALERTA, conHidro.zona.nivel)
        assertEquals(EstadoCauce.ALERTA, conHidro.cauce.estado)
    }

    @Test
    fun el_aviso_hidrologico_es_de_una_estacion() {
        assertEquals("lagunas", Cauces.estacionDeAviso(AVISO_NARANJA))
        assertTrue(Cauces.avisoEsDeEstacion(AVISO_NARANJA, "Lagunas"))
        assertFalse(Cauces.avisoEsDeEstacion(AVISO_NARANJA, "Picota"))
        assertNull(Cauces.estacionDeAviso(AvisoHidro(titulo = "AVISO SIN ESTACION")))
    }

    @Test
    fun detalle_y_zonas_por_zoom() {
        assertEquals("lejos", Cauces.detallePorZoom(6.0))
        assertEquals("lejos", Cauces.detallePorZoom(12.0))
        assertEquals("cauce", Cauces.detallePorZoom(13.0))
        val cajas = mapOf("huallaga" to Caja(-76.2, -9.9, -75.3, -5.5), "jequetepeque" to Caja(-79.2, -7.3, -78.8, -7.2))
        assertEquals(12, Cauces.ZONAS_DESDE)
        assertEquals(listOf("jequetepeque"), Cauces.riosParaZonas(cajas, Caja(-79.1, -7.3, -78.9, -7.2), 12.0))
        assertEquals(emptyList<String>(), Cauces.riosParaZonas(cajas, Caja(-79.1, -7.3, -78.9, -7.2), 11.0))
        assertEquals(listOf("huallaga"), Cauces.riosParaZonas(cajas, Caja(-76.1, -9.6, -75.9, -9.4), 14.0))
        assertEquals(emptyList<String>(), Cauces.riosParaZonas(cajas, Caja(-70.0, -15.0, -69.0, -14.0), 14.0))
        assertEquals(emptyList<String>(), Cauces.riosParaZonas(cajas, null, 14.0))
    }

    @Test
    fun resumen_de_la_hoja_de_una_estacion() {
        val c = PICOTA.copy(fecha = "2026-10-14", hora = "20:00")
        val t = Cauces.textoRio(c)
        val hoy = java.time.LocalDate.of(2026, 10, 14)
        assertEquals("hoy 20:00 (ANA)", Cauces.lecturaRio(c, hoy))
        assertEquals("ayer 20:00 (ANA)", Cauces.lecturaRio(c, hoy.plusDays(1)))
        assertEquals("Río Huallaga - tranquilo 938,54 m³/s (ANA, hoy 20:00)", Cauces.resumenEstacion("Río Huallaga", c, t, Cauces.estadoCauce(t), hoy))
        assertEquals("Río Huallaga - tranquilo 938,54 m³/s (ANA, 14 oct 20:00)", Cauces.resumenEstacion("Río Huallaga", c, t, Cauces.estadoCauce(t), hoy.plusDays(5)))
        assertEquals("Río Huallaga - sin medición", Cauces.resumenEstacion("Río Huallaga", c.copy(valor = null), Cauces.textoRio(c.copy(valor = null)), null, hoy))
        assertEquals("A, B y C", Cauces.lista(listOf("A", "A", "B", "C")))
        assertEquals("A, B y 2 más", Cauces.lista(listOf("A", "B", "C", "D"), 2))
        assertEquals("Información pública del Estado peruano publicada por la ANA (GeoSNIRH) sin texto de licencia", Cauces.licenciaCorta("Información pública del Estado peruano publicada por la ANA (GeoSNIRH) sin texto de licencia; se cita la fuente"))
    }

    // ---- colores por nivel: los de la web (map/palette.js) ----
    @Test
    fun colores_por_nivel_iguales_a_la_web() {
        assertEquals("#1C7ED6", Paleta.hex(Paleta.cauce(EstadoCauce.NORMAL)))
        assertEquals("#EAB308", Paleta.hex(Paleta.cauce(EstadoCauce.ATENTO)))
        assertEquals("#F58E27", Paleta.hex(Paleta.cauce(EstadoCauce.ALERTA)))
        assertEquals("#DB0404", Paleta.hex(Paleta.cauce(EstadoCauce.EMERGENCIA)))
        assertEquals("#94A3B8", Paleta.hex(Paleta.cauce(EstadoCauce.SD)))
        assertEquals("#3BEB40", Paleta.hex(Paleta.rio(EstadoCauce.NORMAL)))
        assertEquals("#9CA3AF", Paleta.hex(Paleta.rio(EstadoCauce.SD)))
        assertEquals("#1D4ED8", Paleta.hex(Paleta.zona(NivelZona.SIN_SENALES)))
        assertEquals("#EAB308", Paleta.hex(Paleta.zona(NivelZona.ATENTOS)))
        assertEquals("#991B1B", Paleta.hex(Paleta.zonaOscuro(NivelZona.EMERGENCIA)))
        assertEquals("#EBEB3B", Paleta.hex(Paleta.aviso(2)))            // area (layers/avisos.js NIVELES)
        assertEquals("#EAB308", Paleta.hex(Paleta.AVISO_ARO.getValue(2))) // aro de la insignia (palette.js AVISO_ARO)
        assertEquals("#F58E27", Paleta.hex(Paleta.aviso(3)))
        assertEquals("#DB0404", Paleta.hex(Paleta.aviso(4)))
        assertEquals("#9CA3AF", Paleta.hex(Paleta.aviso(null)))
        assertEquals("#0F766E", Paleta.hex(Paleta.acudir("salud")))
        assertEquals("#475569", Paleta.hex(Paleta.acudir("lo que sea")))
    }

    // ---- avisos de SENAMHI del dia ----
    private fun aviso(id: Long, nivel: Int, inicio: String, fin: String, tema: String = "lluvia", tipo: String = "meteorologico", numero: Int = 1, icono: String? = null, titulo: String? = null) =
        AvisoVigente(id = id, tipo = tipo, anio = 2026, numero = numero, nivel = nivel, tema = tema, inicio = inicio, fin = fin, icono = icono, titulo = titulo,
            geojson = Json.parseToJsonElement("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}"""))

    @Test
    fun avisos_de_hoy_glifo_y_titulo() {
        val ahora = Tiempo.parsearMs("2026-11-04T15:00:00-05:00")!!
        val hoy = aviso(1, 3, "2026-11-04T05:00:00+00:00", "2026-11-05T04:59:59+00:00")
        val vencido = aviso(2, 4, "2026-11-03T05:00:00+00:00", "2026-11-04T12:00:00+00:00")       // termino a las 7 am de hoy
        val masTarde = aviso(3, 2, "2026-11-04T22:00:00+00:00", "2026-11-05T04:59:59+00:00")      // empieza a las 5 pm de hoy
        val manana = aviso(4, 2, "2026-11-05T05:00:00+00:00", "2026-11-06T04:59:59+00:00", numero = 2)
        val sinGeo = hoy.copy(id = 5, geojson = null)
        assertEquals(listOf(1L, 3L), AvisosMapa.deHoy(listOf(hoy, vencido, masTarde, manana, sinGeo), ahora).map { it.id })
        // uno por aviso (tipo-anio-numero): el de nivel mas alto; del mas alto al mas bajo
        val dias = listOf(aviso(10, 2, "2026-11-04T05:00:00+00:00", "2026-11-05T04:59:59+00:00", numero = 7), aviso(11, 3, "2026-11-05T05:00:00+00:00", "2026-11-06T04:59:59+00:00", numero = 7), hoy)
        assertEquals(listOf(11L, 1L), AvisosMapa.unoPorAviso(dias).map { it.id })
        // glifo: el del worker o el del tema
        assertEquals("gota", AvisosMapa.glifo(hoy))
        assertEquals("gota_rayo", AvisosMapa.glifo(hoy.copy(icono = "gota_rayo")))
        assertEquals("termometro", AvisosMapa.glifo(hoy.copy(tema = "temperatura", titulo = "INCREMENTO DE TEMPERATURA DIURNA")))
        assertEquals("termometro_frio", AvisosMapa.glifo(hoy.copy(tema = "temperatura", titulo = "DESCENSO DE TEMPERATURA NOCTURNA")))
        assertEquals("viento", AvisosMapa.glifo(hoy.copy(tema = "viento")))
        assertNull(AvisosMapa.glifo(hoy.copy(tema = "otro")))
        assertEquals("Aviso naranja de SENAMHI por lluvias", AvisosMapa.titulo(hoy))
        assertEquals("Aviso amarillo de SENAMHI por calor", AvisosMapa.titulo(masTarde.copy(tema = "temperatura", titulo = "INCREMENTO DE TEMPERATURA")))
        assertEquals("Naranja (nivel 3 de 4)", AvisosMapa.ETIQUETA_NIVEL[3])
    }

    // ---- las cifras como lib/formato.js (Intl.NumberFormat "es"; cada esperado sale de node con las mismas opciones) ----

    @Test
    fun la_cifra_redondea_la_mitad_hacia_arriba_sobre_el_numero_corto_como_intl() {
        // Intl redondea el numero que se escribe (1,005), no su valor binario exacto (1,00499999...)
        assertEquals("1,01", Cauces.cifra(1.005, 2))
        assertEquals("2,68", Cauces.cifra(2.675, 2))
        assertEquals("0,13", Cauces.cifra(0.125, 2))
        assertEquals("1,5", Cauces.cifra(1.45, 1))
        assertEquals("8130,38", Cauces.cifra(8130.375, 2))
        assertEquals("12.345,7", Cauces.cifra(12345.65, 1))
        assertEquals("10.000", Cauces.cifra(9999.995, 2))
        assertEquals("123.456.789,13", Cauces.cifra(123456789.125, 2))
        assertEquals("0", Cauces.cifra(1e-7, 2))
        // los negativos, lejos del cero como Intl; uno que redondea a cero conserva el signo, como la web
        assertEquals("-1,01", Cauces.cifra(-1.005, 2))
        assertEquals("-2,68", Cauces.cifra(-2.675, 2))
        assertEquals("-12.345,7", Cauces.cifra(-12345.65, 1))
        assertEquals("-0,01", Cauces.cifra(-0.005, 2))
        assertEquals("-0", Cauces.cifra(-0.001, 2))
        assertEquals("—", Cauces.cifra(Double.NaN))
        assertEquals("0,13", Cauces.num(0.125))
        assertEquals("", Cauces.num(null))
    }

    @Test
    fun el_numero_con_decimales_fijos_es_el_num_de_la_web() {
        // lib/formato.js num(v, d): siempre d decimales, con la misma regla de redondeo y de miles que cifra
        assertEquals("2,50", Cauces.numFijo(2.5, 2))
        assertEquals("45,7", Cauces.numFijo(45.67, 1))
        assertEquals("150", Cauces.numFijo(150.3, 0))
        assertEquals("3812,46", Cauces.numFijo(3812.455, 2))
        assertEquals("12.346", Cauces.numFijo(12345.6, 0))
        assertEquals("0,00", Cauces.numFijo(0.0, 2))
        assertEquals("10,00", Cauces.numFijo(9.999, 2))
        assertEquals("100,0", Cauces.numFijo(99.95, 1))
        assertEquals("-2,50", Cauces.numFijo(-2.5, 2))
        assertEquals("-0,00", Cauces.numFijo(-0.001, 2))
        assertEquals("—", Cauces.numFijo(Double.POSITIVE_INFINITY, 1))
    }
}
