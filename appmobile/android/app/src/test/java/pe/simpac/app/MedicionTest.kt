package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.mapa.TextosMapa

/**
 * Cuando una medicion de ANA vale para hoy, que estacion se muestra a quien esta en un lugar y que aviso
 * hidrologico de SENAMHI cuenta (Cauces), con filas del Huallaga. Son las 15:00 del 18-12-2026 en Lima.
 */
class MedicionTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!

    private fun c(estacion: String, lat: Double, lon: Double, valor: Double?, ua: Double?, ue: Double?, unidad: String = "m³/s", fecha: String? = "2026-12-18", hora: String? = "14:00", departamento: String = "San Martín") =
        CaudalActual(estacion = estacion, rio = "Huallaga", departamento = departamento, fecha = fecha, hora = hora, valor = valor, unidad = unidad, umbral_alerta = ua, umbral_emergencia = ue, lat = lat, lon = lon)

    private val LAGUNAS = c("Lagunas", -5.23, -75.67, 111.84, 111.95, 111.21, "m.s.n.m", departamento = "Loreto")   // vigila nivel bajo
    private val PICOTA = c("Picota", -6.92, -76.33, 938.54, 8130.38, 9883.48)
    private val TINGO = c("Tingo Maria", -9.3, -76.0, 159.9, 1010.0, 1178.0, departamento = "Huánuco")
    private val AUCAYACU = c("Aucayacu", -8.93, -76.11, 300.0, null, null, departamento = "Huánuco")   // sin nivel de alerta publicado
    private val CHAZUTA = c("Chazuta", -7.3, -76.6, 9000.0, 8130.38, 9883.48)                         // en alerta
    private val TARAPOTO = -6.49 to -76.37
    private val HUANUCO = -9.93 to -76.24

    @Test
    fun la_medicion_vale_para_hoy_si_tiene_30_h_o_menos() {
        // 30 h, como la web (lib/salud.js VENTANA_CON_DATO_H) y el servidor (titular.py DIARIA_H)
        assertTrue(Cauces.medicionAlDia(PICOTA, AHORA))
        assertTrue(Cauces.medicionAlDia(PICOTA.copy(fecha = "2026-12-17", hora = "14:59"), AHORA))
        assertTrue(Cauces.medicionAlDia(PICOTA.copy(fecha = "2026-12-17", hora = "09:00"), AHORA))
        assertFalse(Cauces.medicionAlDia(PICOTA.copy(fecha = "2026-12-17", hora = "08:59"), AHORA))
        assertFalse(Cauces.medicionAlDia(PICOTA.copy(valor = null), AHORA))
        assertFalse(Cauces.medicionAlDia(PICOTA.copy(fecha = null), AHORA))   // sin fecha no se puede afirmar
        assertEquals(Tiempo.parsearMs("2026-12-01T06:00:00-05:00"), Tiempo.fechaHoraMs("2026-12-01", "6:00"))
        assertEquals(Tiempo.parsearMs("2026-12-01T18:00:00-05:00"), Tiempo.fechaHoraMs("2026-12-01", "18:00:00"))
        assertNull(Tiempo.fechaHoraMs(null, "18:00"))
        assertNull(Tiempo.fechaHoraMs("2026-12-01", null))
        assertNull(Tiempo.fechaHoraMs("ayer", "18:00"))
        assertNull(Tiempo.fechaHoraMs("2026-12-01", "tarde"))
        assertEquals("hoy 14:00", Tiempo.diaHora(Cauces.lecturaMs(PICOTA), AHORA))
        assertEquals("ayer 18:00", Tiempo.diaHora(Tiempo.fechaHoraMs("2026-12-17", "18:00"), AHORA))
        assertEquals("1 dic, 18:00", Tiempo.diaHora(Tiempo.fechaHoraMs("2026-12-01", "18:00"), AHORA))
        assertEquals("", Tiempo.diaHora(null, AHORA))
    }

    @Test
    fun a_quien_esta_en_un_lugar_se_le_muestra_la_estacion_mas_cercana_con_nivel_de_alerta() {
        val todas = listOf(LAGUNAS, PICOTA, TINGO, AUCAYACU)
        // antes: la peor y, en empate, la primera por orden alfabetico (Lagunas, en Loreto, en m.s.n.m)
        assertEquals(LAGUNAS, Cauces.peorLectura(todas))
        val desdeHuanuco = Cauces.lecturaParaOrigen(todas, HUANUCO.first, HUANUCO.second)!!
        assertEquals(TINGO, desdeHuanuco.lectura)
        assertEquals(Geo.distanciaKm(HUANUCO.first, HUANUCO.second, TINGO.lat!!, TINGO.lon!!), desdeHuanuco.km, 1e-9)
        assertEquals(PICOTA, Cauces.lecturaParaOrigen(todas, TARAPOTO.first, TARAPOTO.second)!!.lectura)
        // Aucayacu queda mas cerca, pero sin nivel de alerta no puede decir si el rio esta bien
        assertEquals(TINGO, Cauces.lecturaParaOrigen(todas, -8.9, -76.1)!!.lectura)
        // si ninguna tiene nivel de alerta, la mas cercana; sin posiciones, ninguna
        assertEquals(AUCAYACU, Cauces.lecturaParaOrigen(listOf(AUCAYACU, AUCAYACU.copy(estacion = "Otra", lat = -5.0, lon = -75.0)), -8.9, -76.1)!!.lectura)
        assertNull(Cauces.lecturaParaOrigen(listOf(PICOTA.copy(lat = null)), -8.9, -76.1))
    }

    @Test
    fun otra_estacion_del_rio_en_alerta_cerca_se_avisa_y_lejos_no() {
        val otra = Cauces.otraEnAlerta(listOf(LAGUNAS, PICOTA, CHAZUTA, TINGO), PICOTA, TARAPOTO.first, TARAPOTO.second, AHORA)!!
        assertEquals(CHAZUTA, otra.lectura)
        val texto = Cauces.textoOtraEnAlerta(otra, "Río Huallaga")
        assertTrue(texto, texto.startsWith("En Chazuta (a ") && texto.endsWith(" km) el río Huallaga está en alerta (ANA)."))
        // emergencia antes que alerta aunque quede mas lejos (dentro de los 150 km)
        val emergencia = c("Shapaja", -7.5, -76.5, 10_000.0, 8130.38, 9883.48)
        assertEquals(emergencia, Cauces.otraEnAlerta(listOf(PICOTA, CHAZUTA, emergencia), PICOTA, TARAPOTO.first, TARAPOTO.second, AHORA)!!.lectura)
        assertTrue(Cauces.textoOtraEnAlerta(Cauces.otraEnAlerta(listOf(emergencia), PICOTA, TARAPOTO.first, TARAPOTO.second, AHORA)!!, null).contains("está en emergencia"))
        // la que se muestra no cuenta; una vieja tampoco; a mas de 150 km es otra zona; un rio muy bajo no es crecida
        assertNull(Cauces.otraEnAlerta(listOf(CHAZUTA), CHAZUTA, TARAPOTO.first, TARAPOTO.second, AHORA))
        assertNull(Cauces.otraEnAlerta(listOf(PICOTA, CHAZUTA.copy(fecha = "2026-12-16")), PICOTA, TARAPOTO.first, TARAPOTO.second, AHORA))
        assertNull(Cauces.otraEnAlerta(listOf(TINGO, CHAZUTA), TINGO, HUANUCO.first, HUANUCO.second, AHORA))
        assertNull(Cauces.otraEnAlerta(listOf(PICOTA, LAGUNAS.copy(valor = 110.0)), PICOTA, -5.3, -75.7, AHORA))
    }

    // ---- el aviso hidrologico que cuenta (alertas3): uno naranja o rojo nunca se calla ----
    private val ROJO_INDET = AvisoHidro(numero = 1854, nivel = 4, sentido = "indeterminado", inicio = "2026-12-17T05:00:00Z", url = "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos")
    private val NARANJA_CRECIDA = AvisoHidro(numero = 1850, nivel = 3, sentido = "crecida")
    private val AMARILLO_CRECIDA = AvisoHidro(numero = 1851, nivel = 2, sentido = "crecida")

    @Test
    fun el_aviso_hidrologico_que_cuenta() {
        val rojo = Cauces.hidroVigente(listOf(ROJO_INDET), AHORA)!!
        assertEquals(NivelZona.ATENTOS, rojo.nivel)
        assertTrue(rojo.indeterminado)
        assertEquals(NivelZona.ATENTOS, Cauces.hidroVigente(listOf(ROJO_INDET.copy(sentido = null)), AHORA)!!.nivel)
        // amarillo sin sentido: "atentos", como la web (zonaRio.js nivelDeAvisoHidro) y el servidor (titular.py)
        val amarillo = Cauces.hidroVigente(listOf(ROJO_INDET.copy(nivel = 2)), AHORA)!!
        assertEquals(NivelZona.ATENTOS, amarillo.nivel)
        assertTrue(amarillo.indeterminado)
        assertNull(Cauces.hidroVigente(listOf(ROJO_INDET.copy(sentido = "descenso")), AHORA))   // vaciante
        assertNull(Cauces.hidroVigente(listOf(NARANJA_CRECIDA.copy(fin = "2026-12-18T10:00:00Z")), AHORA))   // vencido
        assertEquals(NARANJA_CRECIDA, Cauces.hidroVigente(listOf(ROJO_INDET, NARANJA_CRECIDA), AHORA)!!.aviso)   // "alerta" > "atentos"
        assertEquals(ROJO_INDET, Cauces.hidroVigente(listOf(AMARILLO_CRECIDA, ROJO_INDET), AHORA)!!.aviso)      // los dos "atentos": el rojo
    }

    @Test
    fun un_rojo_indeterminado_deja_atentos_y_se_dice_que_no_se_sabe_si_es_crecida() {
        val z = Cauces.estadoZona(PICOTA, listOf(ROJO_INDET), ahoraMs = AHORA)
        assertEquals(NivelZona.ATENTOS, z.nivel)
        // una sola senal "hidro", la del aviso que manda, con la marca (zonaRio.js estadoZona)
        val s = z.senales.single()
        assertEquals("hidro", s.clave)
        assertTrue(s.indeterminado)
        assertEquals("Aviso hidrológico rojo de SENAMHI para el río", s.titulo)
        assertTrue(s.texto, s.texto.startsWith("SENAMHI emitió un aviso hidrológico rojo para el río; no indica si es crecida o descenso. Aviso N.º 1854."))
        assertEquals(ROJO_INDET.url, s.url)
        assertEquals(ROJO_INDET, z.avisoHidro)   // el que manda, aunque no diga si es crecida (la web: avisoHidro)
        assertTrue(z.hidro!!.indeterminado)
        // pero colorea el cauce, el rotulo y el disco como la web (zonaRio.js estadoCauce): como mucho "atento", con su
        // color real y la marca de que no dice si es crecida o descenso
        val cauce = Cauces.estadoRio(listOf(PICOTA), listOf(ROJO_INDET), ahoraMs = AHORA).cauce
        assertEquals(EstadoCauce.ATENTO, cauce.estado)
        assertTrue(cauce.porAviso)
        assertEquals("rojo", cauce.color)
        assertTrue(cauce.indeterminado)
        assertEquals(ROJO_INDET, cauce.aviso)
        // con uno de crecida de color mas bajo manda el rojo (los dos dejan "atentos") y el de crecida se dice aparte, como
        // mencion: el que dice que el rio crece no se calla. Con uno de crecida igual o mas alto, solo ese
        val dos = Cauces.estadoZona(PICOTA, listOf(AMARILLO_CRECIDA, ROJO_INDET), ahoraMs = AHORA)
        assertEquals(listOf("hidro"), dos.senales.map { it.clave })
        assertTrue(dos.senales.single().indeterminado)
        assertEquals(ROJO_INDET, dos.avisoHidro)
        val crece = "SENAMHI emitió además un aviso hidrológico amarillo por crecida del río (N.º 1851)."
        assertTrue(dos.menciones.toString(), crece in dos.menciones)
        assertEquals(crece, dos.otroHidro?.texto)
        assertEquals(AMARILLO_CRECIDA, dos.otroHidro?.aviso)
        // el cauce lo pinta el vigente mas alto (zonaRio.js: a igual nivel de zona, el de color mas alto): atento, rojo
        val dosCauce = Cauces.estadoRio(listOf(PICOTA), listOf(AMARILLO_CRECIDA, ROJO_INDET), ahoraMs = AHORA).cauce
        assertEquals(listOf<Any?>(EstadoCauce.ATENTO, true, "rojo", true), listOf(dosCauce.estado, dosCauce.porAviso, dosCauce.color, dosCauce.indeterminado))
        val naranja = Cauces.estadoZona(PICOTA, listOf(NARANJA_CRECIDA, ROJO_INDET.copy(nivel = 3)), ahoraMs = AHORA)
        assertEquals(listOf("hidro"), naranja.senales.map { it.clave })
        assertEquals(NivelZona.ALERTA, naranja.nivel)
        assertTrue(naranja.menciones.toString(), naranja.menciones.none { it.contains("además") })
        assertNull(naranja.otroHidro)
        // un amarillo indeterminado tambien deja atentos (la web: zonaRio.js nivelDeAvisoHidro) y se dice por que
        val amarillo = Cauces.estadoZona(PICOTA, listOf(ROJO_INDET.copy(nivel = 2)), ahoraMs = AHORA)
        assertEquals(NivelZona.ATENTOS, amarillo.nivel)
        val sa = amarillo.senales.single()
        assertEquals("hidro", sa.clave)
        assertTrue(sa.indeterminado)
        assertTrue(sa.texto, sa.texto.startsWith("SENAMHI emitió un aviso hidrológico amarillo para el río; no indica si es crecida o descenso. Aviso N.º 1854."))
        assertTrue(amarillo.menciones.none { it.contains("amarillo") })   // ya no va aparte, como mencion
    }

    @Test
    fun una_sola_senal_por_el_aviso_que_manda_y_el_otro_mas_alto_sin_sentido_como_mencion() {
        // zonaRio.js estadoZona: una sola senal "hidro" (FRASE_INDETERMINADO delante si no es de crecida) y la mencion
        // "hidro_indeterminado" para otro vigente sin sentido de color mas alto que el que manda
        val naranja = AvisoHidro(numero = 12, nivel = 3, sentido = "indeterminado", inicio = "2026-12-17T05:00:00Z", fin = "2026-12-24T04:59:00Z")
        val z = Cauces.estadoZona(PICOTA, listOf(naranja), ahoraMs = AHORA)
        val s = z.senales.single()
        assertEquals("hidro", s.clave)
        assertEquals(NivelZona.ATENTOS, s.nivel)
        assertEquals("SENAMHI emitió un aviso hidrológico naranja para el río; no indica si es crecida o descenso. Aviso N.º 12, vigente hasta el 23 dic 23:59.", s.texto)
        assertEquals(naranja, z.avisoHidro)
        assertNull(z.otroHidro)
        // un naranja de crecida y un rojo sin sentido: manda el naranja (alerta) y el rojo se dice, con su enlace
        val rojo = AvisoHidro(numero = 13, nivel = 4, sentido = "indeterminado", inicio = "2026-12-17T05:00:00Z", url = "https://www.senamhi.gob.pe/?p=aviso-13")
        val dos = Cauces.estadoZona(PICOTA, listOf(rojo, NARANJA_CRECIDA), ahoraMs = AHORA)
        val h = dos.senales.single()
        assertEquals(listOf<Any?>("hidro", NivelZona.ALERTA, "naranja", false), listOf(h.clave, h.nivel, h.color, h.indeterminado))
        assertEquals("Aviso N.º 1850.", h.texto)
        assertEquals(NARANJA_CRECIDA, dos.avisoHidro)
        val mencion = "SENAMHI emitió además un aviso hidrológico rojo para el río (N.º 13); no indica si es crecida o descenso."
        assertTrue(dos.menciones.toString(), mencion in dos.menciones)
        assertEquals(mencion, dos.otroHidro?.texto)
        // en la hoja del Mashcon el "además" va despues del aviso al que se suma (las senales), no antes de todo
        val (antes, despues) = TextosMapa.mencionesMashcon(dos)
        assertEquals(dos.menciones - mencion, antes)
        assertEquals(listOf(mencion), despues)
        // con una medicion vieja, lo que falta sigue arriba
        val vieja = Cauces.estadoZona(PICOTA.copy(fecha = "2026-12-10"), listOf(rojo, NARANJA_CRECIDA), ahoraMs = AHORA)
        val (arriba, abajo) = TextosMapa.mencionesMashcon(vieja)
        assertEquals(listOf("ANA no tiene una medición reciente de la estación de este río: la última es del 10 dic."), arriba.take(1))
        assertFalse(mencion in arriba)
        assertEquals(listOf(mencion), abajo)
        // sin otro aviso, todas arriba
        assertEquals(z.menciones to emptyList<String>(), TextosMapa.mencionesMashcon(z))
        assertEquals(rojo.url, dos.otroHidro?.url)
        assertEquals(rojo.url, dos.urlMencion)
        // un rojo de crecida: nada mas alto que decir
        assertNull(Cauces.estadoZona(PICOTA, listOf(rojo, NARANJA_CRECIDA.copy(nivel = 4)), ahoraMs = AHORA).otroHidro)
        // la frase corta de la nota de Zonas nombra el que manda, con la marca si no dice si es crecida o descenso
        assertEquals("Río Huallaga: aviso hidrológico naranja de SENAMHI.", Cauces.notaVigilados(listOf("Río Huallaga" to dos), AHORA))
        assertEquals(
            "Río Huallaga: aviso hidrológico naranja de SENAMHI (no indica si es crecida o descenso).",
            Cauces.notaVigilados(listOf("Río Huallaga" to z), AHORA),
        )
    }

    @Test
    fun un_aviso_indeterminado_pinta_el_cauce_como_mucho_atento_y_uno_de_crecida_con_su_color() {
        val t = Cauces.textoRio(PICOTA)   // tranquilo y al dia
        val indet = Cauces.estadoCauce(t, ROJO_INDET)
        assertEquals(EstadoCauceRio(EstadoCauce.ATENTO, true, "rojo", indeterminado = true, aviso = ROJO_INDET), indet)
        // sin sentido, lo mismo
        assertEquals(EstadoCauce.ATENTO, Cauces.estadoCauce(t, ROJO_INDET.copy(sentido = null)).estado)
        assertTrue(Cauces.estadoCauce(t, ROJO_INDET.copy(sentido = null)).indeterminado)
        // de crecida, con su color y sin la marca
        assertEquals(EstadoCauceRio(EstadoCauce.ALERTA, true, "naranja", indeterminado = false, aviso = NARANJA_CRECIDA), Cauces.estadoCauce(t, NARANJA_CRECIDA))
        // de descenso o sin nivel, nada: queda ANA
        assertEquals(EstadoCauceRio(EstadoCauce.NORMAL, false, null), Cauces.estadoCauce(t, ROJO_INDET.copy(sentido = "descenso")))
        assertEquals(EstadoCauceRio(EstadoCauce.NORMAL, false, null), Cauces.estadoCauce(t, ROJO_INDET.copy(nivel = null)))
        // con ANA en alerta, el indeterminado no la baja ni la tapa
        assertEquals(EstadoCauceRio(EstadoCauce.ALERTA, false, null), Cauces.estadoCauce(Cauces.textoRio(CHAZUTA), ROJO_INDET))
        // sin medicion de ANA, el indeterminado tambien pinta atento (no gris)
        assertEquals(EstadoCauce.ATENTO, Cauces.estadoRio(emptyList(), listOf(ROJO_INDET), ahoraMs = AHORA).cauce.estado)
    }

    @Test
    fun una_medicion_vieja_no_es_calma_pero_su_alerta_se_dice_con_su_hora() {
        val viejo = PICOTA.copy(fecha = "2026-12-16")
        val z = Cauces.estadoZona(viejo, ahoraMs = AHORA)
        assertEquals(NivelZona.SIN_SENALES, z.nivel)
        assertFalse(z.medicionAlDia)
        assertEquals(Tiempo.fechaHoraMs("2026-12-16", "14:00"), z.lecturaMs)
        // sin culpar a nadie, como la web (lib/zonaRio.js estadoZona): de cuando es la ultima
        assertTrue(z.menciones.toString(), z.menciones.contains("ANA no tiene una medición reciente de la estación de este río: la última es del 16 dic."))
        // en un corte largo de ANA, la estacion con la fecha de su propia ultima lectura
        val corte = Cauces.estadoZona(viejo, ahoraMs = AHORA, corteLargo = true)
        assertTrue(corte.menciones.toString(), corte.menciones.contains("Estación Picota (ANA): sin datos desde el 16 dic 14:00."))
        assertTrue(Cauces.estadoZona(null, ahoraMs = AHORA, corteLargo = true, estacion = "Mashcón").menciones.contains("Estación Mashcón (ANA): sin medición reciente."))
        assertEquals(EstadoCauce.SD, Cauces.estadoCauce(Cauces.textoRio(viejo), null, alDia = false).estado)
        assertEquals(EstadoCauce.SD, Cauces.estadoRio(listOf(viejo), ahoraMs = AHORA).cauce.estado)
        assertEquals(EstadoCauce.NORMAL, Cauces.estadoRio(listOf(PICOTA), ahoraMs = AHORA).cauce.estado)
        // en alerta hace dos dias: se sigue diciendo, en pasado y con su fecha (la web: zonaRio.js estadoZona `lleva`)
        val alertaVieja = viejo.copy(valor = 8500.0)
        val za = Cauces.estadoZona(alertaVieja, ahoraMs = AHORA)
        assertEquals(NivelZona.ALERTA, za.nivel)
        assertEquals("Su última medición de ANA (16 dic 14:00) marcaba 8500 m³/s; su nivel de alerta es 8130,38 m³/s.", za.senales.first().texto)
        assertEquals(EstadoCauce.ALERTA, Cauces.estadoRio(listOf(alertaVieja), ahoraMs = AHORA).cauce.estado)
        // sin lectura
        assertTrue(Cauces.estadoZona(null, ahoraMs = AHORA).menciones.contains("ANA no tiene una medición reciente de la estación de este río."))
        // en empate, una estacion al dia antes que una vieja (el trazo no se pinta "sin dato" por la que dejo de medir)
        assertEquals(TINGO, Cauces.peorLectura(listOf(viejo, TINGO), AHORA))
        assertEquals(viejo, Cauces.peorLectura(listOf(viejo, TINGO)))
    }
}
