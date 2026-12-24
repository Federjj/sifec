package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.CopiasAna
import pe.simpac.app.RiosCercanosReales
import pe.simpac.app.ZonaRiosReales
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.ChipOtraEstacion
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Semaforo

/**
 * "Tu zona ahora" con los rios reales de Arequipa, Huancavelica y Lima (ZonaRiosReales) y ANA leida desde el telefono el
 * 22 dic (CopiasAna): de los rios dice lo mismo que la tarjeta de la web (zonaAhora.js, pasos 8 y 9, y TuZona.jsx). Un
 * rio lejano y tranquilo del departamento no sale en la tarjeta (antes salia el Acari "tranquilo en La Joya", a 347 km
 * de Arequipa); uno en alerta lejos va en su chip si el texto no lo dice; y "Ver el río X en el mapa" es el del rio mas
 * cercano, con su encuadre (zonaAhora.js rioParaVer y App.jsx verRio).
 */
class TuZonaRiosTest {
    private val AHORA = CopiasAna.AHORA
    private val ALAMOR = LecturaCaudalBreve("Alamor", "Alamor", "Piura", "2026-12-19", "00:00")
    private val CHOSICA = LecturaCaudalBreve("Chosica", "Rímac", "Lima", "2026-12-22", "21:00")

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""") =
        Latido(servicio, "2026-12-22T21:00:00-05:00", JsonSifec.parseToJsonElement(resumen))

    /** El servidor sin los caudales de ANA (la ingesta no la lee desde el 21 dic): los lee el telefono. */
    private val LATIDOS = listOf(latido("avisos"), latido("ingesta", """{"fallas":["ana:2026-12-21","ana:2026-12-22"]}"""), latido("rios"))

    /** El servidor al dia con ANA. */
    private val LATIDOS_AL_DIA = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    private fun <T> bien(dato: T): Consulta<T> = Consulta.Bien(Resultado(dato, AHORA, false))

    private val LEYO = AnaDirecta.unir(emptyList(), CopiasAna.lectura())

    private fun conTelefono(d: DatosInicio, ana: CaudalesAna) = d.copy(caudales = InicioViewModel.conUnion(d.caudales, ana), anaDirecta = ana)

    private fun datos(depto: String, centro: Coord) = DatosInicio(
        departamento = depto, centro = centro, titular = bien(null), alertas = bien(emptyList()), caudales = bien(emptyList()),
        vigilados = bien(listOf(RiosCercanosReales.vigilado)), senalesVigilados = bien(emptyList()), rios = bien(ZonaRiosReales.resumenes),
        senalesRios = bien(ZonaRiosReales.senales), trazos = bien(ZonaRiosReales.trazos), latidos = bien(LATIDOS),
        ultimaPais = bien(ALAMOR), ultimaDepto = bien(null), hidroSenamhi = bien(emptyList()), lluvia = bien(emptyList()),
    )

    /** Como en el emulador el 23 dic: los caudales de ANA que leyo el telefono. */
    private fun inicio(depto: String, centro: Coord) = ArmadoInicio.armar(conTelefono(datos(depto, centro), LEYO), AHORA)

    /** El servidor al dia con ANA: sus caudales (los del 22 dic con los cambios de cada caso), sus alertas y su resumen. */
    private fun servidor(caudales: List<CaudalActual>, alertas: List<AlertaActual>, titular: TitularZona? = null) =
        ArmadoInicio.armar(
            datos("Lima", ZonaRiosReales.LIMA).copy(
                titular = bien(titular), alertas = bien(alertas), caudales = bien(caudales), latidos = bien(LATIDOS_AL_DIA),
                ultimaPais = bien(CHOSICA),
            ),
            AHORA,
        )

    /** Las lecturas del 22 dic con `estacion` en alerta. */
    private fun enAlerta(estacion: String, valor: Double) =
        LEYO.caudales.map { if (it.estacion == estacion) it.copy(valor = valor, estado = "alerta") else it }

    private fun alertaCaudal(estacion: String, rio: String, lat: Double, lon: Double, detalle: String) = AlertaActual(
        tipo = "caudal", referencia = "$estacion ($rio)", zona = "Lima", nivel = "alerta", detalle = detalle,
        ts = "2026-12-22T20:05:00-05:00", lat = lat, lon = lon,
    )

    private val SANTO_DOMINGO = alertaCaudal("Santo Domingo", "Chancay Huaral", -11.3836, -77.0503, "Caudal 130 m³/s, sobre su nivel de alerta (112 m³/s)")

    /** Un aviso de SENAMHI por lluvias en parte de Lima. */
    private val LLUVIAS = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-530", zona = "Lima", nivel = "aviso")

    /** El resumen del servidor al dia, del mismo nivel que la zona, que habla de `que`. */
    private fun resumen(que: String) = TitularZona(
        departamento = "Lima", nivel = "aviso", titular_corto = "Atentos en Lima: $que.",
        generado_en = "2026-12-22T20:50:00-05:00", revisado_en = "2026-12-22T21:00:00-05:00", origen = "reglas",
    )

    /** Todo lo que la tarjeta dice de los rios: el texto, sus chips, sus notas, el medidor, las distancias y el enlace. */
    private fun dichos(e: EstadoInicio): List<String> = listOfNotNull(
        e.frase, e.fraseDetalle, e.otraEstacion?.texto, e.hidroTuRio?.texto, e.rioLejos?.texto, e.marcaSenamhi, e.proximoHidro,
        e.notaMedicion, e.avisoRios, e.notaRios, e.notaAna, e.detalleResumen, e.medidor?.rio, e.medidor?.estacion,
        e.medidor?.cuenca, e.medidor?.sinMedicion, e.medidor?.ultimaLinea, e.verRio?.texto,
    ) + e.distancias.map { it.texto } + e.notasDistancias + e.avisos

    /** Nada de lo que dice la tarjeta nombra a `nombres` (sin tildes ni mayusculas). */
    private fun sinNombrar(e: EstadoInicio, vararg nombres: String) {
        val dichos = dichos(e)
        for (n in nombres) assertFalse("$n: $dichos", dichos.any { Cauces.sinTildes(it).contains(Cauces.sinTildes(n)) })
    }

    /** Sin chips de rios: ni otra estacion de tu rio, ni el aviso hidrologico de tu rio, ni un rio lejano en alerta. */
    private fun sinChipsDeRios(e: EstadoInicio) {
        assertNull(e.otraEstacion)
        assertNull(e.hidroTuRio)
        assertNull(e.rioLejos)
        assertNull(e.notaMedicion)
    }

    // ---- un rio lejano y tranquilo del departamento no sale en la tarjeta ----

    @Test
    fun en_arequipa_la_tarjeta_no_destaca_el_acari_tranquilo_a_347_km() {
        val e = inicio("Arequipa", ZonaRiosReales.AREQUIPA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertEquals(
            "En Arequipa no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; ninguna de sus 7 estaciones de ANA con nivel de alerta, medidas en las últimas 30 horas, lo pasa.",
            e.frase,
        )
        // el rio de la ciudad es el del medidor y el del enlace; del Acari (tranquilo en La Joya) nada
        assertEquals("Río Chili", e.medidor?.rio)
        assertEquals("Puente el Diablo", e.medidor?.estacion)
        sinNombrar(e, "Acarí", "La Joya", "347 km")
        sinChipsDeRios(e)
    }

    @Test
    fun en_huancavelica_la_tarjeta_no_destaca_el_ica_tranquilo_a_135_km() {
        val e = inicio("Huancavelica", ZonaRiosReales.HUANCAVELICA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertEquals(
            "En Huancavelica no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; ninguna de sus 3 estaciones de ANA con nivel de alerta, medidas en las últimas 30 horas, lo pasa.",
            e.frase,
        )
        assertEquals("Río Mantaro", e.medidor?.rio)
        assertEquals("La Mejorada", e.medidor?.estacion)
        sinNombrar(e, "Río Ica", "El Tambo Huamani", "135 km")
        sinChipsDeRios(e)
    }

    @Test
    fun en_lima_la_tarjeta_no_destaca_el_chancay_tranquilo_a_74_km() {
        val e = inicio("Lima", ZonaRiosReales.LIMA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertEquals(
            "En Lima no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; ninguna de sus 9 estaciones de ANA con nivel de alerta, medidas en las últimas 30 horas, lo pasa.",
            e.frase,
        )
        assertEquals("Río Rímac", e.medidor?.rio)
        assertEquals("Chosica", e.medidor?.estacion)
        sinNombrar(e, "Chancay", "Santo Domingo", "74 km")
        sinChipsDeRios(e)
    }

    // ---- un rio de ANA del departamento en alerta lejos: en su chip si el texto no lo dice ----

    @Test
    fun el_chancay_en_alerta_a_74_km_va_en_su_chip_si_el_resumen_habla_de_las_lluvias() {
        val caudales = enAlerta("Santo Domingo", 130.0)
        // sin resumen, la frase de reglas ya lo dice despues del aviso por lluvias: sin chip
        val reglas = servidor(caudales, listOf(LLUVIAS, SANTO_DOMINGO))
        assertEquals(Nivel.AVISO, reglas.nivel)
        assertTrue(reglas.frase.orEmpty(), reglas.frase.orEmpty().contains("El río Chancay Huaral está en alerta en Santo Domingo (a 74 km), según ANA."))
        assertNull(reglas.rioLejos)
        // el resumen del servidor habla de las lluvias: el rio en alerta no queda escondido (zonaAhora.js, chip rio_lejos),
        // con el color de "atentos" (no es tu rio) y sin subir el nivel
        val lluvias = servidor(caudales, listOf(LLUVIAS, SANTO_DOMINGO), resumen("aviso amarillo de SENAMHI por lluvias en parte del departamento"))
        assertTrue(lluvias.titularUsable)
        assertEquals(ChipRioZona("El río Chancay Huaral está en alerta en Santo Domingo (a 74 km), según ANA", Nivel.AVISO), lluvias.rioLejos)
        assertEquals(Nivel.AVISO, lluvias.nivel)
        // el resumen que ya lo dice: sin chip
        val loDice = servidor(caudales, listOf(LLUVIAS, SANTO_DOMINGO), resumen("el río Chancay Huaral está en alerta en Santo Domingo, según ANA"))
        assertTrue(loDice.titularUsable)
        assertNull(loDice.rioLejos)
    }

    @Test
    fun la_alerta_lejana_confirmada_por_telefonos_lo_dice_como_la_web() {
        // el relevo comunitario la confirmo con lo que leyeron telefonos con la app (lib/lenguaje.js DETALLE_TELEFONOS)
        val porTelefonos = SANTO_DOMINGO.copy(detalle = "Caudal 130 m³/s, sobre su nivel de alerta (112 m³/s)${Semaforo.DETALLE_TELEFONOS}")
        val caudales = enAlerta("Santo Domingo", 130.0)
        val e = servidor(caudales, listOf(LLUVIAS, porTelefonos), resumen("aviso amarillo de SENAMHI por lluvias en parte del departamento"))
        assertEquals(
            ChipRioZona("El río Chancay Huaral está en alerta en Santo Domingo (a 74 km), según lo que teléfonos con la app SIFEC leyeron de ANA", Nivel.AVISO),
            e.rioLejos,
        )
        // y la frase de reglas igual
        val reglas = servidor(caudales, listOf(porTelefonos))
        assertEquals(
            "Atentos en Lima: el río Chancay Huaral está en alerta en Santo Domingo (a 74 km), según lo que teléfonos con la app SIFEC leyeron de ANA.",
            reglas.frase,
        )
    }

    @Test
    fun otra_estacion_de_tu_rio_en_alerta_lejos_va_en_su_chip_una_sola_vez() {
        // San Mateo, del Rimac (el rio del medidor), a 87 km en alerta; Chosica, la del medidor, en normal. La referencia
        // de la alerta nombra al rio como ANA ("San Mateo (Rímac)")
        val caudales = enAlerta("San Mateo", 36.0)
        val sanMateo = alertaCaudal("San Mateo", "Rímac", -11.7601, -76.3011, "Caudal 36 m³/s, sobre su nivel de alerta (34 m³/s)")
        val e = servidor(caudales, listOf(LLUVIAS, sanMateo), resumen("aviso amarillo de SENAMHI por lluvias en parte del departamento"))
        assertEquals("Chosica", e.medidor?.estacion)
        // el chip de otra estacion de tu rio (zonaAhora.js chipOtraEstacion), con el color de la estacion; el del rio
        // lejano no la repite
        assertEquals(ChipOtraEstacion("En San Mateo (a 87 km) el río Rímac está en alerta", Nivel.ALERTA, "San Mateo"), e.otraEstacion)
        assertNull(e.rioLejos)
        // la zona no sube por el chip
        assertEquals(Nivel.AVISO, e.nivel)
        // tambien con su ultima lectura de hace mas de 30 h, si caudal_actual la trae (la web no la descarta)
        val vieja = caudales.map { if (it.estacion == "San Mateo") it.copy(fecha = "2026-12-21", hora = "01:00") else it }
        val conVieja = servidor(vieja, listOf(LLUVIAS, sanMateo), resumen("aviso amarillo de SENAMHI por lluvias en parte del departamento"))
        assertEquals(e.otraEstacion, conVieja.otraEstacion)
        // la frase de reglas ya la dice: ningun chip la repite
        val reglas = servidor(caudales, listOf(sanMateo))
        assertEquals("Atentos en Lima: el río Rímac está en alerta en San Mateo (a 87 km), según ANA.", reglas.frase)
        assertNull(reglas.otraEstacion)
        assertNull(reglas.rioLejos)
    }

    // ---- "Ver el río X en el mapa": el rio mas cercano, con su encuadre ----

    private fun ancho(c: Caja) = c.este - c.oeste
    private fun alto(c: Caja) = c.norte - c.sur
    private fun dentro(c: Caja, p: Coord) = p.lat >= c.sur && p.lat <= c.norte && p.lon >= c.oeste && p.lon <= c.este

    /** El enlace de un rio con trazo: tu posicion y el punto mas cercano del cauce, hasta zoom 16 (zonaAhora.js rioParaVer). */
    private fun enlaceDeTrazo(depto: String, centro: Coord, id: String, texto: String): VerRio {
        val e = inicio(depto, centro)
        assertEquals(id, e.rioCercano?.id)
        val v = e.verRio
        assertNotNull(v)
        v!!
        assertEquals(texto, v.texto)
        assertEquals(id, v.rioAna)
        assertEquals(16.0, v.zoomMax!!, 0.0)
        val trazo = ZonaRiosReales.trazos.getValue(id)
        val caja = v.caja!!
        val cerca = DistanciasRio.puntoCercanoDelCauce(centro.lat, centro.lon, trazo.lineas)!!
        assertTrue("$caja $centro", dentro(caja, centro))
        assertTrue("$caja $cerca", dentro(caja, cerca))
        assertTrue(caja.toString(), ancho(caja) >= DistanciasRio.LADO_MINIMO - 1e-9 && alto(caja) >= DistanciasRio.LADO_MINIMO - 1e-9)
        // no todo el cauce: el tramo que te toca
        assertTrue("$caja ${trazo.caja}", ancho(caja) < ancho(trazo.caja) / 10 && alto(caja) < alto(trazo.caja) / 10)
        return v
    }

    @Test
    fun ver_el_rio_en_el_mapa_encuadra_tu_posicion_y_el_tramo_mas_cercano_del_rio() {
        // Lima: el Rimac a 820 m; la caja de la web con un margen del 25 % (zonaAhora.js cajaTuYRio)
        val lima = enlaceDeTrazo("Lima", ZonaRiosReales.LIMA, "rimac", "Ver el río Rímac en el mapa")
        val c = lima.caja!!
        assertEquals(-77.04545, c.oeste, 1e-6)
        assertEquals(-12.0482375, c.sur, 1e-6)
        assertEquals(-77.04227, c.este, 1e-6)
        assertEquals(-12.0372125, c.norte, 1e-6)
        // Arequipa: el Chili a 930 m (no el Acari a 347 km)
        enlaceDeTrazo("Arequipa", ZonaRiosReales.AREQUIPA, "chili", "Ver el río Chili en el mapa")
        // Huancavelica: el Ichu a 150 m, sin estaciones; tan cerca que la caja tiene el lado minimo (unos 300 m a cada lado)
        val ichu = enlaceDeTrazo("Huancavelica", ZonaRiosReales.HUANCAVELICA, "ichu", "Ver el río Ichu en el mapa")
        assertEquals(DistanciasRio.LADO_MINIMO, alto(ichu.caja!!), 1e-9)
    }

    @Test
    fun ver_el_rio_vigilado_en_el_mapa_encuadra_todo_su_cauce() {
        // el Mashcon (vigilado, con su cauce curado) es el mas cercano de Cajamarca: todo su cauce, hasta zoom 14 (App.jsx
        // verRio: Math.max(r.zoom ?? 13, 14))
        val r = RiosCercanosReales
        val d = DatosInicio(
            departamento = "Cajamarca", centro = r.CAJAMARCA, titular = bien(null), alertas = bien(emptyList()), caudales = bien(emptyList()),
            vigilados = bien(listOf(r.vigilado)), senalesVigilados = bien(listOf(RioSenal("mashcon"))), rios = bien(r.resumenes),
            senalesRios = bien(emptyList()), trazos = bien(r.trazos), zonasVigilado = bien(r.zonasVigilado), latidos = bien(emptyList()),
            hidroSenamhi = bien(emptyList()),
        )
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("mashcon", e.rioCercano?.id)
        assertFalse(e.rioCercano!!.trazado)
        val v = e.verRio!!
        assertEquals("Ver el río Mashcón en el mapa", v.texto)
        assertEquals("mashcon", v.rioAna)
        assertEquals(GeoJson.caja(GeoJson.parsear(r.vigilado.cauce)!!), v.caja)
        assertEquals(14.0, v.zoomMax!!, 0.0)
        // con un zoom propio mayor, el suyo
        val conZoom = ArmadoInicio.armar(d.copy(vigilados = bien(listOf(r.vigilado.copy(zoom = 15)))), AHORA)
        assertEquals(15.0, conZoom.verRio!!.zoomMax!!, 0.0)
    }

    @Test
    fun sin_rio_cercano_no_hay_enlace_al_mapa() {
        // sin vigilados ni trazos (TuZona.jsx: el enlace solo con `cercano`)
        val d = datos("Lima", ZonaRiosReales.LIMA).copy(vigilados = bien(emptyList()), trazos = bien(emptyMap()))
        val e = ArmadoInicio.armar(conTelefono(d, LEYO), AHORA)
        assertNull(e.rioCercano)
        assertNull(e.verRio)
    }
}
