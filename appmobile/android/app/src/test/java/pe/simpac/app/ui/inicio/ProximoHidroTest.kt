package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Tiempo

/**
 * El aviso hidrologico de tu rio que todavia no rige (zonaRio.js, mencion y chip "hidro_proximo"): el mas alto por
 * empezar, solo si sube sobre el que rige; un chip punteado y sin color con desde cuando, la linea "Cuenca:" del medidor y
 * OtroRio lo cuentan; no sube ningun nivel hasta su inicio.
 */
class ProximoHidroTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!   // viernes 18
    private val CENTRO = Coord(-7.1617, -78.5127)   // Cajamarca
    private val CAUCE = JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.50,-7.20],[-78.50,-7.10]]}""")
    private val VIGILADO = RioVigiladoMapa(
        id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon", cauce = CAUCE,
    )
    private val MASHCON_HOY = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 0.34, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )
    private val LATIDOS_OK = listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }

    private fun aviso(numero: Int, nivel: Int, inicio: String, sentido: String? = "crecida", fin: String? = null) = AvisoHidro(
        numero = numero, titulo = "AVISO HIDROLÓGICO N° $numero - ESTACIÓN MASHCÓN", nivel = nivel, sentido = sentido, inicio = inicio,
        fin = fin, url = "https://www.senamhi.gob.pe/aviso-$numero",
    )

    /** Naranja de crecida desde las 18:00 de hoy. */
    private val NARANJA = aviso(1860, 3, "2026-12-18T18:00:00-05:00")

    private fun <T> bien(x: T): Consulta<T> = Consulta.Bien(Resultado(x, AHORA, false))

    /** Cajamarca con el Mashcon (su cauce a 1,4 km) medido hoy en normal y estos avisos hidrologicos. */
    private fun datos(avisos: List<AvisoHidro>) = DatosInicio(
        departamento = "Cajamarca", centro = CENTRO, titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(MASHCON_HOY)),
        vigilados = bien(listOf(VIGILADO)), senalesVigilados = bien(listOf(RioSenal("mashcon", avisos_hidro = avisos))),
        zonasVigilado = bien(emptyList()), rios = bien(emptyList()), senalesRios = bien(emptyList()), latidos = bien(LATIDOS_OK),
    )

    @Test
    fun el_que_viene_es_el_mas_alto_por_empezar_y_solo_si_sube_sobre_el_que_rige() {
        // ya empezado no es "el que viene"
        assertNull(Cauces.proximoHidro(listOf(aviso(1, 3, "2026-12-18T05:00:00-05:00")), null, AHORA))
        // el mas alto; a igual nivel, el que empieza antes
        val amarillo = aviso(2, 2, "2026-12-18T16:00:00-05:00")
        val naranjaTarde = aviso(3, 3, "2026-12-18T20:00:00-05:00")
        val p = Cauces.proximoHidro(listOf(amarillo, naranjaTarde, NARANJA), null, AHORA)!!
        assertEquals("naranja", p.color)
        assertEquals("desde las 18:00", p.cuando)
        assertEquals("1860", p.numero)
        assertEquals(NARANJA.url, p.url)
        assertFalse(p.indeterminado)
        // los de descenso, los vencidos y los que no tienen nivel de aviso no cuentan
        assertNull(Cauces.proximoHidro(listOf(aviso(4, 4, "2026-12-18T18:00:00-05:00", sentido = "descenso")), null, AHORA))
        assertNull(Cauces.proximoHidro(listOf(aviso(5, 4, "2026-12-18T18:00:00-05:00", fin = "2026-12-18T14:00:00-05:00")), null, AHORA))
        assertNull(Cauces.proximoHidro(listOf(aviso(6, 1, "2026-12-18T18:00:00-05:00")), null, AHORA))
        // con el mismo color que el que rige ya se dice el vigente; uno mas alto, si
        val rige = Cauces.hidroVigente(listOf(aviso(7, 3, "2026-12-18T05:00:00-05:00")), AHORA)
        assertNull(Cauces.proximoHidro(listOf(NARANJA), rige, AHORA))
        val rojo = aviso(8, 4, "2026-12-20T07:00:00-05:00")
        assertEquals("rojo", Cauces.proximoHidro(listOf(NARANJA, rojo), rige, AHORA)?.color)
        // otro dia, con el dia de la semana (evita confundir el dia del mes)
        assertEquals("desde el dom 20 07:00", Cauces.proximoHidro(listOf(rojo), null, AHORA)?.cuando)
        // sin sentido (o indeterminado), se dice
        assertTrue(Cauces.proximoHidro(listOf(aviso(9, 3, "2026-12-18T18:00:00-05:00", sentido = null)), null, AHORA)!!.indeterminado)
    }

    @Test
    fun el_chip_del_que_viene_va_sin_color_y_no_sube_nada() {
        val e = ArmadoInicio.armar(datos(listOf(NARANJA)), AHORA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertNull(e.accion)
        assertEquals("Aviso hidrológico naranja de SENAMHI para el río Mashcón desde las 18:00", e.proximoHidro)
        assertEquals("https://www.senamhi.gob.pe/aviso-1860", e.urlProximoHidro)
        // la linea "Cuenca:" del medidor de su rio
        assertEquals("Mashcón", e.medidor?.estacion)
        assertEquals("Cuenca: desde las 18:00, aviso hidrológico naranja de SENAMHI para el río.", e.medidor?.cuenca)
        assertEquals("https://www.senamhi.gob.pe/aviso-1860", e.medidor?.urlCuenca)
        // con uno vigente de color mas bajo, primero el vigente y despues el que viene; el enlace, el del vigente
        // (zonaRio.js notaCuenca con conHidro)
        val conVigente = ArmadoInicio.armar(datos(listOf(aviso(1859, 2, "2026-12-18T05:00:00-05:00"), NARANJA)), AHORA)
        assertEquals(
            "Cuenca: aviso hidrológico amarillo de SENAMHI para el río; el caudal puede subir. Desde las 18:00, aviso hidrológico naranja de SENAMHI para el río.",
            conVigente.medidor?.cuenca,
        )
        assertEquals("https://www.senamhi.gob.pe/aviso-1859", conVigente.medidor?.urlCuenca)
        // sin sentido, lo dice
        val indet = ArmadoInicio.armar(datos(listOf(NARANJA.copy(sentido = "indeterminado"))), AHORA)
        assertEquals("Aviso hidrológico naranja de SENAMHI para el río Mashcón desde las 18:00 (no indica si es crecida o descenso)", indet.proximoHidro)
        assertEquals("Cuenca: desde las 18:00, aviso hidrológico naranja de SENAMHI para el río (no indica si es crecida o descenso).", indet.medidor?.cuenca)
        // el de otro dia
        val domingo = ArmadoInicio.armar(datos(listOf(aviso(1861, 4, "2026-12-20T07:00:00-05:00"))), AHORA)
        assertEquals("Aviso hidrológico rojo de SENAMHI para el río Mashcón desde el dom 20 07:00", domingo.proximoHidro)
        // sin nada por venir: ni chip ni linea
        val nada = ArmadoInicio.armar(datos(emptyList()), AHORA)
        assertNull(nada.proximoHidro)
        assertNull(nada.urlProximoHidro)
        assertNull(nada.medidor?.cuenca)
        // cuando empieza, rige: sube la zona y ya no es el que viene; la linea "Cuenca:" del medidor dice el vigente (el
        // caudal medido puede decir "normal" con el aviso encima), con su enlace
        val despues = ArmadoInicio.armar(datos(listOf(NARANJA)), Tiempo.parsearMs("2026-12-18T18:30:00-05:00")!!)
        assertEquals(Nivel.ALERTA, despues.nivel)
        assertNull(despues.proximoHidro)
        assertEquals("Cuenca: aviso hidrológico naranja de SENAMHI para el río; el caudal puede subir.", despues.medidor?.cuenca)
        assertEquals("https://www.senamhi.gob.pe/aviso-1860", despues.medidor?.urlCuenca)
        // sin sentido, sin "puede subir"
        val sinSentido = ArmadoInicio.armar(datos(listOf(NARANJA.copy(sentido = "indeterminado"))), Tiempo.parsearMs("2026-12-18T18:30:00-05:00")!!)
        assertEquals("Cuenca: aviso hidrológico naranja de SENAMHI para el río (no indica si es crecida o descenso).", sinSentido.medidor?.cuenca)
    }

    @Test
    fun con_aviso_de_lluvias_sobre_la_cuenca_el_que_viene_va_en_la_misma_linea_del_medidor() {
        // el Mashcon con aviso naranja de lluvias sobre su cuenca hoy y el hidrologico naranja desde las 18:00: la web dice
        // una sola linea "Cuenca:" con las dos oraciones, en el medidor (zonaRio.js notaCuenca, MedidorCaudal.jsx); antes
        // salia una bajo el chip del rio destacado y otra en el medidor
        val lluvia = AvisoLluviaSenal(tipo = "meteorologico", numero = 412, nivel = 3, en_curso = true, inicio = "2026-12-18T05:00:00-05:00", url = "https://www.senamhi.gob.pe/aviso-412")
        val d = datos(listOf(NARANJA)).copy(senalesVigilados = bien(listOf(RioSenal("mashcon", avisos_lluvia = listOf(lluvia), avisos_hidro = listOf(NARANJA)))))
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals("Mashcón", e.medidor?.estacion)
        assertEquals(
            "Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy; el caudal puede subir. Desde las 18:00, aviso hidrológico naranja de SENAMHI para el río.",
            e.medidor?.cuenca,
        )
        // el enlace, el del aviso de lluvias (el primero que lo tiene: zonaRio.js notaCuenca url)
        assertEquals("https://www.senamhi.gob.pe/aviso-412", e.medidor?.urlCuenca)
        // sin el aviso de lluvias, solo el que viene
        assertEquals("Cuenca: desde las 18:00, aviso hidrológico naranja de SENAMHI para el río.", ArmadoInicio.armar(datos(listOf(NARANJA)), AHORA).medidor?.cuenca)
    }

    @Test
    fun otro_rio_cuenta_el_que_viene_como_aviso() {
        // el medidor de un rio sin estacion de ANA, elegido por su aviso: con solo el que viene tambien lo dice (zonaAhora.js
        // lineaOtroRio, conAviso)
        val m = ArmadoInicio.armar(datos(emptyList()), AHORA).medidor!!.copy(estacion = null, km = 9.0, alDia = false)
        val p = Cauces.proximoHidro(listOf(NARANJA), null, AHORA)!!
        // un rio con trazo a 9 km, sin estacion de ANA ni lecturas (PrincipalZona.trazado)
        val sinSenales = Cauces.estadoZona(null, ahoraMs = AHORA)
        val namora = RioMedidor("namora", "Río Namora", 9_000.0, trazado = true, estado = sinSenales)
        val conProximo = namora.copy(estado = sinSenales.copy(proximoHidro = p))
        // el rio del chip de distancia: el vigilado, a 1,4 km
        val CHIP = RioCerca(VIGILADO.id, VIGILADO.nombre ?: VIGILADO.id, 1_400.0)
        assertEquals(
            "El río más cercano con aviso hidrológico de SENAMHI: el Namora, a 9,0 km.",
            ArmadoInicio.otroRioDe(conProximo, listOf(conProximo), m, CHIP),
        )
        assertEquals("El río con estación de ANA más cercano: el Namora, a 9,0 km.", ArmadoInicio.otroRioDe(namora, listOf(namora), m, CHIP))
    }
}
