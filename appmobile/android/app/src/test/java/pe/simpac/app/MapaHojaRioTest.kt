package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.mapa.Capa
import pe.simpac.app.ui.mapa.ChipNivel
import pe.simpac.app.ui.mapa.EstadoMapa
import pe.simpac.app.ui.mapa.HojaRioDatos
import pe.simpac.app.ui.mapa.OrigenHoja
import pe.simpac.app.ui.mapa.RioDibujo
import pe.simpac.app.ui.mapa.TextosMapa

/**
 * La hoja de un rio del mapa (rios1: la estacion del lugar tocado, no la peor del rio), los textos de la capa Rios
 * cuando ANA no envia mediciones (android1 y la medicion vieja) y el chip de las capas que fallaron (android18).
 * Filas del Huallaga; son las 15:00 del 18-12-2026 en Lima.
 */
class MapaHojaRioTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!

    private fun c(estacion: String, lat: Double, lon: Double, valor: Double?, ua: Double?, ue: Double?, unidad: String = "m³/s", fecha: String? = "2026-12-18", hora: String? = "14:00", departamento: String = "San Martín") =
        CaudalActual(estacion = estacion, rio = "Huallaga", departamento = departamento, fecha = fecha, hora = hora, valor = valor, unidad = unidad, umbral_alerta = ua, umbral_emergencia = ue, lat = lat, lon = lon)

    private val LAGUNAS = c("Lagunas", -5.23, -75.67, 111.84, 111.95, 111.21, "m.s.n.m", departamento = "Loreto")   // vigila nivel bajo
    private val PICOTA = c("Picota", -6.92, -76.33, 938.54, 8130.38, 9883.48)
    private val TINGO = c("Tingo Maria", -9.3, -76.0, 159.9, 1010.0, 1178.0, departamento = "Huánuco")
    private val AUCAYACU = c("Aucayacu", -8.93, -76.11, 300.0, null, null, departamento = "Huánuco")   // sin nivel de alerta publicado
    private val CHAZUTA = c("Chazuta", -7.3, -76.6, 9000.0, 8130.38, 9883.48)                         // en alerta
    private val HUANUCO = Coord(-9.93, -76.24)
    private val TARAPOTO = Coord(-6.49, -76.37)
    private val LIMA = Coord(-12.05, -77.04)

    private fun rio(vararg lecturas: CaudalActual) = RioDibujo(
        rioAna = "huallaga", nombre = "Río Huallaga", departamento = "San Martín",
        estado = Cauces.estadoRio(lecturas.toList(), ahoraMs = AHORA), lecturas = lecturas.toList(),
        lejos = emptyList(), medio = emptyList(), grueso = emptyList(), caja = Caja(-77.0, -10.0, -75.0, -5.0),
        fuente = null, fuenteUrl = null, licencia = null, km = null,
    )

    private val HUALLAGA = rio(LAGUNAS, PICOTA, TINGO, AUCAYACU, CHAZUTA)

    private fun km(a: Coord, b: CaudalActual) = Geo.distanciaKm(a.lat, a.lon, b.lat!!, b.lon!!)

    @Test
    fun al_tocar_el_rio_se_muestra_la_estacion_de_ese_lugar_y_aparte_la_peor_en_alerta() {
        // antes: tocar el Huallaga en Huanuco mostraba la peor (y en empate Lagunas, en Loreto)
        assertEquals(CHAZUTA, HUALLAGA.estado.peor)
        val e = HojaRioDatos.estaciones(HUALLAGA, HUANUCO, null, AHORA)
        assertEquals(TINGO, e.mostrada!!.lectura)   // Aucayacu queda cerca pero sin nivel de alerta
        assertEquals(OrigenHoja.TOQUE, e.mostrada.origen)
        assertEquals(km(HUANUCO, TINGO), e.mostrada.km!!, 1e-9)
        assertEquals("a ${Geo.distanciaTexto(km(HUANUCO, TINGO))} de donde tocaste", e.mostrada.distancia)
        assertTrue(e.alDia)
        // la que da el color al trazo esta en alerta: se dice aparte, con su distancia desde el mismo lugar
        assertEquals(CHAZUTA, e.peorEnAlerta!!.lectura)
        assertEquals(km(HUANUCO, CHAZUTA), e.peorEnAlerta.km!!, 1e-9)
        assertEquals(
            "En Chazuta (a ${Geo.distanciaTexto(km(HUANUCO, CHAZUTA))} de donde tocaste) el río Huallaga está en alerta (ANA). El color del trazo es el de esa estación.",
            HojaRioDatos.textoPeor(e.peorEnAlerta, HUALLAGA, AHORA),
        )
    }

    @Test
    fun sin_toque_cuenta_tu_ubicacion_si_estas_cerca_y_si_no_la_peor() {
        val cerca = HojaRioDatos.estaciones(HUALLAGA, null, TARAPOTO, AHORA)
        assertEquals(PICOTA, cerca.mostrada!!.lectura)
        assertEquals("a ${Geo.distanciaTexto(km(TARAPOTO, PICOTA))} de ti", cerca.mostrada.distancia)
        assertEquals(CHAZUTA, cerca.peorEnAlerta!!.lectura)
        assertTrue(HojaRioDatos.textoPeor(cerca.peorEnAlerta, HUALLAGA, AHORA).contains(" de ti) el río Huallaga está en alerta"))
        // el toque manda sobre la ubicacion
        assertEquals(TINGO, HojaRioDatos.estaciones(HUALLAGA, HUANUCO, TARAPOTO, AHORA).mostrada!!.lectura)

        // desde Lima la mas cercana queda a mas de 150 km: la peor, sin distancia, y no se repite aparte
        val lejos = HojaRioDatos.estaciones(HUALLAGA, null, LIMA, AHORA)
        assertEquals(CHAZUTA, lejos.mostrada!!.lectura)
        assertNull(lejos.mostrada.km)
        assertNull(lejos.mostrada.distancia)
        assertNull(lejos.peorEnAlerta)
        val nada = HojaRioDatos.estaciones(HUALLAGA, null, null, AHORA)
        assertEquals(lejos, nada)
    }

    @Test
    fun la_peor_solo_se_dice_aparte_si_esta_en_alerta_de_crecida() {
        // un rio muy bajo (Lagunas) no es crecida; con todo tranquilo no hay nada que decir aparte
        val tranquilo = rio(LAGUNAS, PICOTA, TINGO)
        assertNull(HojaRioDatos.estaciones(tranquilo, HUANUCO, null, AHORA).peorEnAlerta)
        // emergencia y texto sin la frase del trazo si el color lo pone un aviso hidrologico de SENAMHI
        val shapaja = c("Shapaja", -7.5, -76.5, 10_000.0, 8130.38, 9883.48)
        val conEmergencia = rio(PICOTA, TINGO, shapaja)
        val e = HojaRioDatos.estaciones(conEmergencia, HUANUCO, null, AHORA)
        assertTrue(HojaRioDatos.textoPeor(e.peorEnAlerta!!, conEmergencia, AHORA).contains("el río Huallaga está en emergencia (ANA). El color del trazo es el de esa estación."))
        val porAviso = conEmergencia.copy(estado = conEmergencia.estado.copy(cauce = EstadoCauceRio(EstadoCauce.EMERGENCIA, true, "rojo")))
        assertTrue(HojaRioDatos.textoPeor(e.peorEnAlerta, porAviso, AHORA).endsWith("está en emergencia (ANA)."))
        // una alerta de hace dos dias no se dice en presente
        val vieja = CHAZUTA.copy(fecha = "2026-12-16", hora = "10:00")
        val conVieja = rio(PICOTA, TINGO, vieja)
        val v = HojaRioDatos.estaciones(conVieja, HUANUCO, null, AHORA)
        assertEquals(vieja, v.peorEnAlerta!!.lectura)
        assertTrue(HojaRioDatos.textoPeor(v.peorEnAlerta, conVieja, AHORA).contains("el río Huallaga estaba en alerta en su última medición de ANA (16 dic, 10:00)."))
    }

    @Test
    fun una_medicion_de_mas_de_30_horas_no_se_presenta_como_calma() {
        val vieja = TINGO.copy(fecha = "2026-12-01", hora = "18:00")
        val e = HojaRioDatos.estaciones(rio(PICOTA, vieja), HUANUCO, null, AHORA)
        assertEquals(vieja, e.mostrada!!.lectura)
        assertFalse(e.alDia)
        // tranquila y vieja: el estado que se muestra es "sin dato", no tranquilo
        assertEquals(EstadoCauce.SD, Cauces.estadoCauce(Cauces.textoRio(vieja), null, e.alDia).estado)
        // sin culpar a nadie: de cuando es la ultima (lib/zonaRio.js estadoZona)
        assertEquals("ANA no tiene una medición reciente de la estación Tingo Maria: la última es del 1 dic, 18:00.", HojaRioDatos.medicionVieja(vieja, AHORA))
        assertEquals("ANA no tiene una medición reciente de la estación Tingo Maria.", HojaRioDatos.medicionVieja(TINGO.copy(valor = null), AHORA))
        // en un corte largo de ANA, la estacion con la fecha de su propia ultima lectura (lib/lenguaje.js sinDatosEstacion)
        assertEquals("Estación Tingo Maria (ANA): sin datos desde el 1 dic 18:00.", HojaRioDatos.medicionVieja(vieja, AHORA, corteLargo = true))
        assertEquals("Estación Tingo Maria (ANA): sin medición reciente.", HojaRioDatos.medicionVieja(TINGO.copy(valor = null), AHORA, corteLargo = true))
        assertEquals("ANA no dice cuándo midió la estación Tingo Maria: su medición no se toma como de hoy.", HojaRioDatos.medicionVieja(TINGO.copy(fecha = null), AHORA))
        assertNull(HojaRioDatos.medicionVieja(TINGO, AHORA))
        // un rio dibujado solo por un aviso de SENAMHI no tiene estacion que mostrar
        val soloAviso = HojaRioDatos.estaciones(rio(), HUANUCO, TARAPOTO, AHORA)
        assertNull(soloAviso.mostrada)
        assertNull(soloAviso.peorEnAlerta)
        assertFalse(soloAviso.alDia)
    }

    @Test
    fun la_hoja_abierta_dice_si_la_medicion_vale_con_la_hora_de_cada_vez() {
        // la hoja recuerda la estacion elegida (el toque no cambia), pero si vale para hoy se mide cada vez: abierta desde
        // las 15:00, a las 22:00 del dia siguiente la medicion de las 14:00 ya tiene mas de 30 h (antes seguia "al dia")
        val e = HojaRioDatos.estaciones(HUALLAGA, HUANUCO, null, AHORA)
        assertTrue(e.alDia)
        val despues = HojaRioDatos.conHora(e, AHORA + 31 * 60 * 60_000L)
        assertFalse(despues.alDia)
        assertEquals(e.mostrada, despues.mostrada)
        assertEquals(e.peorEnAlerta, despues.peorEnAlerta)
        assertEquals(EstadoCauce.SD, Cauces.estadoCauce(Cauces.textoRio(despues.mostrada!!.lectura), null, despues.alDia).estado)
        // a la misma hora, lo mismo
        assertTrue(HojaRioDatos.conHora(e, AHORA) === e)
        // sin estacion que mostrar, nunca al dia
        assertFalse(HojaRioDatos.conHora(HojaRioDatos.estaciones(rio(), HUANUCO, null, AHORA), AHORA).alDia)
    }

    @Test
    fun la_hoja_recuerda_la_estacion_del_toque_y_con_la_hora_de_cada_vez_decide_lo_que_dice() {
        // HojasMapa.HojaRio recuerda `estaciones` por toque (remember) y pide `vista` cada vez que se pinta: abierta a las
        // 15:00 con la medicion de las 14:00 de Tingo Maria, a las 22:00 del dia siguiente el titulo, la pastilla y el
        // parrafo ya no la presentan al dia (antes la hoja abierta seguia diciendo "tranquilo")
        val elegidas = HojaRioDatos.estaciones(HUALLAGA, HUANUCO, null, AHORA)
        val antes = HojaRioDatos.vista(HUALLAGA, elegidas, AHORA)
        assertTrue(antes.datos.alDia)
        assertEquals("Río Huallaga - tranquilo 159,9 m³/s (ANA, hoy 14:00)", antes.titulo)
        assertEquals("Tranquilo", antes.pastilla)
        assertEquals(EstadoCauce.NORMAL, antes.estadoPastilla)
        assertFalse(antes.sinMedicion)
        assertNull(antes.vieja)
        assertEquals("San Martín", antes.meta)
        assertNull(antes.sinLectura)
        val luego = AHORA + 31 * 60 * 60_000L
        val despues = HojaRioDatos.vista(HUALLAGA, elegidas, luego)
        assertFalse(despues.datos.alDia)
        assertEquals(elegidas.mostrada, despues.datos.mostrada)   // la misma estacion: el toque no cambio
        assertTrue(despues.sinMedicion)
        assertEquals("Río Huallaga - sin medición reciente de ANA", despues.titulo)
        assertEquals("Sin medición reciente", despues.pastilla)
        assertEquals(EstadoCauce.SD, despues.estadoPastilla)
        assertEquals("ANA no tiene una medición reciente de la estación Tingo Maria: la última es del 18 dic, 14:00.", despues.vieja)
        // en un corte largo de ANA, la estacion con el dia de su ultima lectura (Cauces.sinDatosEstacion)
        assertEquals("Estación Tingo Maria (ANA): sin datos desde ayer a las 14:00.", HojaRioDatos.vista(HUALLAGA, elegidas, luego, corteLargo = true).vieja)
        // de vuelta a la hora del toque, lo de antes
        assertEquals(antes, HojaRioDatos.vista(HUALLAGA, elegidas, AHORA))
    }

    /** El Chunchuca el 22-12: caudal_actual vacia (ANA cortada) y el trazo dibujado por su aviso amarillo 1949, de la estacion Cacao. */
    private val AVISO_CACAO = AvisoHidro(
        numero = 1949, titulo = "INCREMENTO DEL NIVEL DEL RÍO CHUNCHUCA - ESTACIÓN CACAO", nivel = 2, sentido = "crecida",
        inicio = "2026-12-18T11:00:00Z", ce = "220405",
    )

    private fun chunchuca(aviso: AvisoHidro, estaciones: List<String> = listOf("Cacao")) = RioDibujo(
        rioAna = "chunchuca", nombre = "Río Huayllabamba", departamento = "Cajamarca",
        estado = Cauces.estadoRio(emptyList(), listOf(aviso), ahoraMs = AHORA), lecturas = emptyList(),
        lejos = emptyList(), medio = emptyList(), grueso = emptyList(), caja = Caja(-79.2, -6.2, -78.7, -5.7),
        fuente = "ANA - GeoSNIRH", fuenteUrl = null, licencia = null, km = 40.0, estaciones = estaciones,
    )

    private fun vistaSinToque(r: RioDibujo) = HojaRioDatos.vista(r, HojaRioDatos.estaciones(r, null, null, AHORA), AHORA)

    @Test
    fun un_rio_con_estacion_de_ana_sin_lectura_no_dice_sin_estacion_de_ana() {
        // map/layers/rios.js popupCauce con lib/cauces.js textosSinLectura: su estacion no tiene una medicion reciente
        val r = chunchuca(AVISO_CACAO)
        val v = vistaSinToque(r)
        assertNull(v.datos.mostrada)
        assertEquals("Río Huayllabamba - aviso hidrológico amarillo de SENAMHI en la estación Cacao", v.titulo)
        assertEquals("Aviso hidrológico amarillo (SENAMHI, estación Cacao)", v.pastilla)
        assertEquals(EstadoCauce.ATENTO, v.estadoPastilla)
        assertEquals("Sin medición reciente de ANA (estación Cacao) · Cajamarca", v.meta)
        assertEquals("Su estación de ANA (Cacao) no tiene una medición reciente: el color es el del aviso hidrológico de SENAMHI.", v.sinLectura)
        listOf(v.titulo, v.pastilla, v.meta, v.sinLectura).forEach { assertFalse(it, it!!.contains("Sin estación de ANA")) }
        // sin ninguna lectura, la nota del aviso no dice "aunque la última medición de ANA diga otra cosa"
        assertEquals("Hay un aviso hidrológico amarillo de SENAMHI para este río (N.º 1949).", Cauces.notaAviso(r.estado.cauce, sinAna = true, ahoraMs = AHORA))
        // uno naranja que no dice si es crecida o descenso lo dice en el titulo y en la pastilla, y pinta como mucho en atento
        val vi = vistaSinToque(chunchuca(AVISO_CACAO.copy(nivel = 3, sentido = "indeterminado")))
        assertEquals("Río Huayllabamba - aviso hidrológico naranja de SENAMHI en la estación Cacao; no indica si es crecida o descenso", vi.titulo)
        assertEquals("Aviso hidrológico naranja (SENAMHI, estación Cacao; no indica si es crecida o descenso)", vi.pastilla)
        assertEquals(EstadoCauce.ATENTO, vi.estadoPastilla)
        // el trazo no lleva el color del aviso (Cauces.trazoDelAviso lo dice): el parrafo sin lectura no dice lo contrario
        val naranja = chunchuca(AVISO_CACAO.copy(nivel = 3, sentido = "indeterminado"))
        assertEquals("SIFEC resalta todo el trazo como atento y no con el color del aviso; el aviso tampoco dice qué tramo abarca.", Cauces.trazoDelAviso(naranja.estado.cauce))
        assertEquals("Su estación de ANA (Cacao) no tiene una medición reciente.", vi.sinLectura)
        assertEquals(
            "ANA no tiene una estación de caudal en este río.",
            vistaSinToque(chunchuca(AVISO_CACAO.copy(nivel = 4, sentido = "indeterminado"), emptyList())).sinLectura,
        )
        // uno amarillo sin sentido pinta en atento, que es su color: lo dice
        assertEquals(
            "Su estación de ANA (Cacao) no tiene una medición reciente: el color es el del aviso hidrológico de SENAMHI.",
            vistaSinToque(chunchuca(AVISO_CACAO.copy(sentido = "indeterminado"))).sinLectura,
        )
        // varias estaciones
        assertEquals("Sin medición reciente de ANA (estaciones Cacao y Chunchuca) · Cajamarca", vistaSinToque(chunchuca(AVISO_CACAO, listOf("Cacao", "Chunchuca"))).meta)
        // solo un trazo sin estaciones de ANA dice que no tiene
        val ninguna = vistaSinToque(chunchuca(AVISO_CACAO, emptyList()))
        assertEquals("Sin estación de ANA · Cajamarca", ninguna.meta)
        assertEquals("ANA no tiene una estación de caudal en este río: el color es el del aviso hidrológico de SENAMHI.", ninguna.sinLectura)
    }

    @Test
    fun la_nota_de_rios_dice_si_ana_envia_mediciones() {
        // sin latidos no se sabe de quien es la falla: no se culpa a nadie
        assertEquals(
            "No hay mediciones recientes de ANA de los ríos: sin ellas no se sabe cómo están. Solo se dibujan los ríos con aviso hidrológico de SENAMHI.",
            TextosMapa.notaRios(emptyList(), AHORA),
        )
        // filas sin valor tampoco son mediciones
        assertEquals(TextosMapa.notaRios(emptyList(), AHORA), TextosMapa.notaRios(listOf(PICOTA.copy(valor = null)), AHORA))
        assertEquals("2 estaciones de ANA con medición de las últimas 30 horas. Medición más reciente: hoy 14:00.", TextosMapa.notaRios(listOf(PICOTA, TINGO), AHORA))
        assertEquals("1 estación de ANA con medición de las últimas 30 horas. Medición más reciente: hoy 14:00.", TextosMapa.notaRios(listOf(PICOTA), AHORA))
        val tingoVieja = TINGO.copy(fecha = "2026-12-01", hora = "18:00")
        assertEquals(
            "1 de 2 estaciones de ANA no tienen medición de las últimas 30 horas; si su última medición era tranquila, su río se ve en gris. Medición más reciente: hoy 14:00.",
            TextosMapa.notaRios(listOf(PICOTA, tingoVieja), AHORA),
        )
        assertEquals(
            "Ninguna estación de ANA tiene medición de las últimas 30 horas. Medición más reciente: 16 dic, 06:00. Un río cuya última medición era tranquila se ve en gris: no se sabe cómo está hoy.",
            TextosMapa.notaRios(listOf(tingoVieja, PICOTA.copy(fecha = "2026-12-16", hora = "06:00")), AHORA),
        )
        assertEquals("Niveles de ríos: ANA, medición más reciente hoy 14:00", TextosMapa.fuenteRios(listOf(tingoVieja, PICOTA), AHORA))
        assertEquals("Niveles de ríos: ANA, medición más reciente ayer 18:00", TextosMapa.fuenteRios(listOf(PICOTA.copy(fecha = "2026-12-17", hora = "18:00")), AHORA))
        assertEquals("Niveles de ríos: ANA (no está enviando mediciones)", TextosMapa.fuenteRios(emptyList(), AHORA))
        assertEquals("Niveles de ríos: ANA (sin caudales)", TextosMapa.fuenteRios(emptyList(), AHORA, corteLargo = true))
    }

    @Test
    fun la_nota_de_rios_dice_de_quien_es_la_falla_de_ana() {
        // las notas de Salud.notasRiosAna (la web: map/saludCapas.js fallasCapa) van primero y reemplazan a lo de siempre
        val corte = listOf("Los caudales de ANA no llegan a SIFEC desde el 19 dic.")
        assertEquals(
            "Los caudales de ANA no llegan a SIFEC desde el 19 dic. Solo se dibujan los ríos con aviso hidrológico de SENAMHI.",
            TextosMapa.notaRios(emptyList(), AHORA, corte),
        )
        val vieja = PICOTA.copy(fecha = "2026-12-16", hora = "06:00")
        assertEquals(
            "Los caudales de ANA no llegan a SIFEC desde el 19 dic. Medición más reciente: 16 dic, 06:00. Un río cuya última medición era tranquila se ve en gris: no se sabe cómo está hoy.",
            TextosMapa.notaRios(listOf(vieja), AHORA, corte),
        )
        assertEquals(
            "No llegan datos nuevos de ANA desde las 09:00. 1 estación de ANA con medición de las últimas 30 horas. Medición más reciente: hoy 09:00.",
            TextosMapa.notaRios(listOf(PICOTA.copy(hora = "09:00")), AHORA, listOf("No llegan datos nuevos de ANA desde las 09:00.")),
        )
    }

    @Test
    fun el_chip_de_tu_zona_nunca_dice_normal_sin_datos() {
        assertEquals(ChipNivel(Nivel.AVISO, "Aviso en Cajamarca"), TextosMapa.chipZona(Nivel.AVISO, "Cajamarca"))
        assertEquals(ChipNivel(Nivel.EMERGENCIA, "Emergencia en Piura"), TextosMapa.chipZona(Nivel.EMERGENCIA, "Piura"))
        assertEquals(ChipNivel(Nivel.SIN_DATO, "Sin datos de Cajamarca"), TextosMapa.chipZona(Nivel.SIN_DATO, "Cajamarca"))
    }

    @Test
    fun una_capa_prendida_que_falla_se_avisa_sobre_el_mapa() {
        assertNull(TextosMapa.chipFallo(emptyList()))
        assertEquals("No se pudo cargar la capa Ríos: abre Capas para ver qué pasó.", TextosMapa.chipFallo(listOf(Capa.RIOS)))
        assertEquals(
            "No se pudieron cargar las capas Ríos, Zonas, Avisos y 1 más: abre Capas para ver qué pasó.",
            TextosMapa.chipFallo(listOf(Capa.RIOS, Capa.ZONAS, Capa.AVISOS, Capa.ACUDIR)),
        )
        // solo cuentan las capas prendidas; el fallo es tambien la nota de la capa (va antes que la nota de siempre)
        val estado = EstadoMapa(
            capas = setOf(Capa.RIOS, Capa.ZONAS), notaRios = "nota de ANA",
            errores = mapOf(Capa.RIOS to "No se pudieron leer los niveles de los ríos.", Capa.ACUDIR to "No se pudieron leer los puntos."),
        )
        assertEquals(listOf(Capa.RIOS), estado.capasConFallo)
        assertEquals("No se pudo cargar la capa Ríos: abre Capas para ver qué pasó.", estado.chipFallo)
        assertEquals("No se pudieron leer los niveles de los ríos.", estado.nota(Capa.RIOS))
        assertEquals("nota de ANA", estado.copy(errores = emptyMap()).nota(Capa.RIOS))
        assertNull(estado.copy(errores = emptyMap()).chipFallo)
    }
}
