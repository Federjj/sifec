package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.EstadoLector
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.RiosZona
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.ZonaAhora
import pe.simpac.app.ui.alertas.FuentesRios
import pe.simpac.app.ui.alertas.VacioAlertas
import pe.simpac.app.ui.inicio.ArmadoInicio
import pe.simpac.app.ui.mapa.TextosMapa

/**
 * El nivel de la zona calculado en el telefono (Semaforo.zona: la misma funcion para el disco de Inicio y el chip del
 * mapa), sin depender del titular, y la frase que lo explica. Nunca "Normal" con algo que falta.
 */
class SemaforoTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val CAJAMARCA = Coord(-7.1617, -78.5127)
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")
    private val MASHCON_HOY = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 0.34, unidad = "m³/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )
    private val CHONTA_HOY = MASHCON_HOY.copy(estacion = "Chonta", rio = "Chonta", valor = 2.1, umbral_alerta = 30.0, umbral_emergencia = 45.0)
    private val NARANJA_HIDRO = AvisoHidro(numero = 1854, nivel = 3, sentido = "crecida", inicio = "2026-12-18T05:00:00Z")
    private val LLUVIA_TACNA = LluviaSenamhiActual(
        clave = "t1", nombre = "JORGE BASADRE", departamento = "Tacna", pp_1h = 0.0, umbral_1h = 8.0, pp_6h = 0.0, umbral_6h = 20.0,
        medido_en = "2026-12-18T19:00:00Z", lat = -18.0, lon = -70.25,
    )
    private val LLUVIA_CAJAMARCA = LLUVIA_TACNA.copy(clave = "c1", nombre = "AUGUSTO WEBERBAUER", departamento = "Cajamarca", lat = -7.17, lon = -78.49)

    private fun latido(servicio: String, ts: String = "2026-12-18T14:50:00-05:00", resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    /** Los tres lectores al dia y sin fallas. */
    private val LATIDOS_OK = listOf(latido("avisos"), latido("ingesta"), latido("rios"))

    private fun con(vararg cambios: Latido): List<Latido> = LATIDOS_OK.map { l -> cambios.firstOrNull { it.servicio == l.servicio } ?: l }

    /** Cajamarca sin alertas, con el Mashcon medido hoy (tranquilo), sin rios con trazo ni lluvia y los lectores bien. */
    private fun zona(
        depto: String = "Cajamarca",
        alertas: List<AlertaActual>? = emptyList(),
        caudales: List<CaudalActual>? = listOf(MASHCON_HOY),
        vigilados: List<RioVigiladoMapa>? = listOf(VIGILADO),
        senales: List<RioSenal>? = listOf(RioSenal("mashcon")),
        rios: List<RioCauceResumen>? = emptyList(),
        senalesRios: List<RioCauceSenal>? = emptyList(),
        lluvia: List<LluviaSenamhiActual>? = emptyList(),
        latidos: List<Latido>? = LATIDOS_OK,
        centro: Coord = CAJAMARCA,
    ): ZonaAhora = Semaforo.zona(EntradaZona(depto, centro, alertas, caudales, vigilados, senales, rios, senalesRios, lluvia, latidos, ahoraMs = AHORA))

    @Test
    fun el_mas_alto_y_el_nivel_de_la_zona_de_un_rio() {
        assertEquals(Nivel.EMERGENCIA, Nivel.maximo(Nivel.NORMAL, Nivel.EMERGENCIA, Nivel.AVISO))
        assertEquals(Nivel.NORMAL, Nivel.maximo(Nivel.SIN_DATO, Nivel.NORMAL))   // lo que falta no baja lo que se sabe
        assertEquals(Nivel.SIN_DATO, Nivel.maximo(emptyList()))
        assertEquals(Nivel.AVISO, Nivel.deZona(NivelZona.ATENTOS))
        assertEquals(Nivel.ALERTA, Nivel.deZona(NivelZona.ALERTA))
        assertEquals(Nivel.EMERGENCIA, Nivel.deZona(NivelZona.EMERGENCIA))
        assertEquals(Nivel.NORMAL, Nivel.deZona(NivelZona.SIN_SENALES))
        assertEquals(Nivel.SIN_DATO, Nivel.deZona(NivelZona.SIN_SENALES, conMedicion = false))
    }

    @Test
    fun un_aviso_hidrologico_naranja_del_rio_sin_aviso_meteorologico_da_alerta() {
        val senales = listOf(RioSenal("mashcon", avisos_hidro = listOf(NARANJA_HIDRO)))
        assertEquals(Nivel.ALERTA, zona(senales = senales).nivel)
        // sin el aviso: normal (ANA midio hoy, sin alertas, los avisos de SENAMHI leidos)
        assertEquals(Nivel.NORMAL, zona().nivel)
        assertEquals(RiosZona.CUBIERTOS, zona().riosZona)
        // en otro departamento el rio vigilado no cuenta (y sin estaciones de ANA medidas alli no hay "normal")
        assertEquals(Nivel.SIN_DATO, zona(depto = "Lima", senales = senales).nivel)
    }

    @Test
    fun si_falla_el_titular_pero_hay_una_alerta_oficial_no_es_sin_datos() {
        // el disco ya no sale de titular_zona: con las alertas leidas manda su nivel aunque fallen las demas consultas
        val alertas = listOf(AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-412", zona = "Cajamarca", nivel = "alerta"))
        assertEquals(Nivel.ALERTA, zona(alertas = alertas, caudales = null, vigilados = null, senales = null, rios = null, latidos = null).nivel)
        assertEquals(Nivel.ALERTA, Semaforo.nivelZona(alertas, coberturaRios = 0))
        assertEquals(Nivel.AVISO, Semaforo.nivelZona(listOf(alertas[0].copy(tipo = "lluvia", nivel = "emergencia")), coberturaRios = 0))
    }

    @Test
    fun sin_alertas_leidas_o_sin_nada_que_revisar_no_es_normal() {
        // las alertas no se pudieron leer: un rio tranquilo no dice nada de los avisos de SENAMHI
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(null, coberturaRios = 3, aportes = listOf(Nivel.NORMAL)))
        // pero lo que si se sabe se dice
        assertEquals(Nivel.ALERTA, Semaforo.nivelZona(null, coberturaRios = 0, aportes = listOf(Nivel.ALERTA)))
        // sin alertas y sin estaciones de ANA medidas (ANA no respondio del 2 al 17 de diciembre): sin datos
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(emptyList(), coberturaRios = 0))
        assertEquals(Nivel.NORMAL, Semaforo.nivelZona(emptyList(), coberturaRios = 2))
        // la lluvia sola no es calma si el departamento tiene estaciones de ANA (o no se sabe)
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(emptyList(), coberturaRios = 0, coberturaLluvia = 4))
        // solo donde ANA no tiene estaciones con nivel de alerta, y con caudal_actual leido
        assertEquals(Nivel.NORMAL, Semaforo.nivelZona(emptyList(), coberturaRios = 0, coberturaLluvia = 4, sinEstacionesAna = true))
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(emptyList(), coberturaRios = null, coberturaLluvia = 4, sinEstacionesAna = true))
        // con ANA sin enviar o un lector de SENAMHI caido, la calma no se afirma
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(emptyList(), coberturaRios = 2, anaSinDatos = true))
        assertEquals(Nivel.SIN_DATO, Semaforo.nivelZona(emptyList(), coberturaRios = 2, fuentesCaidas = true))
        // el rio vigilado con su medicion de hace dos dias no es calma
        val viejo = MASHCON_HOY.copy(fecha = "2026-12-16")
        assertEquals(Nivel.SIN_DATO, zona(caudales = listOf(viejo)).nivel)
        // las senales del vigilado no se pudieron leer: su "sin senales" no cuenta como calma
        assertEquals(listOf(Nivel.SIN_DATO), Semaforo.aportesVigilados("Cajamarca", listOf(VIGILADO), null, listOf(MASHCON_HOY), AHORA))
    }

    // ---- blocker 1: ANA caida, vieja o sin leer nunca es "Normal" por una estacion de lluvia ----

    @Test
    fun caso1_apagon_de_ana_con_una_estacion_de_lluvia_no_es_normal() {
        // caudal_actual vacia (guarda solo ayer y hoy) y una estacion de lluvia de Cajamarca revisada
        val z = zona(caudales = emptyList(), lluvia = listOf(LLUVIA_CAJAMARCA))
        assertEquals(1, z.coberturaLluvia)
        assertEquals(RiosZona.ANA_SIN_DATOS, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        // la ingesta no anoto que ANA no respondiera: sin culpar a nadie (zonaAhora.js SIN_LECTOR)
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no llegan mediciones de ANA de sus ríos: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(z),
        )
        assertEquals("Sin datos de Cajamarca: no llegan datos nuevos de ANA", TextosMapa.chipZona(z.nivel, "Cajamarca", Semaforo.motivoChip(z)).texto)
        // con la falla anotada por la ingesta, "ANA no envía"
        val conFalla = zona(caudales = emptyList(), lluvia = listOf(LLUVIA_CAJAMARCA), latidos = con(latido("ingesta", resumen = """{"fallas":["ana:timeout"]}""")))
        assertEquals("Sin datos de Cajamarca: ANA no envía mediciones", TextosMapa.chipZona(conFalla.nivel, "Cajamarca", Semaforo.motivoChip(conFalla)).texto)
        // un rio con trazo y estaciones tambien cuenta como conocido, aunque no haya rio vigilado
        val crisnejas = RioCauceResumen("crisnejas", "Río Crisnejas", "Cajamarca, La Libertad", "Crisnejas", listOf("San Marcos"))
        assertEquals(Nivel.SIN_DATO, zona(caudales = emptyList(), vigilados = emptyList(), rios = listOf(crisnejas), lluvia = listOf(LLUVIA_CAJAMARCA)).nivel)
    }

    @Test
    fun la_lluvia_cuenta_solo_donde_ana_no_tiene_estaciones() {
        // Tacna: ningun rio vigilado, con trazo ni estacion de ANA con nivel de alerta; su estacion de lluvia revisada
        val z = zona(depto = "Tacna", caudales = emptyList(), lluvia = listOf(LLUVIA_TACNA), centro = Coord(-18.0, -70.25))
        assertEquals(RiosZona.SIN_ESTACIONES, z.riosZona)
        assertTrue(z.lluviaCuenta)
        assertEquals(Nivel.NORMAL, z.nivel)
        assertEquals(
            "En Tacna no hay avisos de SENAMHI por lluvias; ANA no tiene aquí estaciones de ríos con nivel de alerta, y SIFEC revisa la lluvia de su estación de SENAMHI.",
            Semaforo.fraseZona(z),
        )
        // con caudal_actual sin leer no se sabe si hay estaciones: sin datos
        val sinLeer = zona(depto = "Tacna", caudales = null, lluvia = listOf(LLUVIA_TACNA), centro = Coord(-18.0, -70.25))
        assertEquals(RiosZona.SIN_LEER, sinLeer.riosZona)
        assertEquals(Nivel.SIN_DATO, sinLeer.nivel)
        // sin la lluvia tampoco
        val sinLluvia = zona(depto = "Tacna", caudales = emptyList(), lluvia = null, centro = Coord(-18.0, -70.25))
        assertEquals(Nivel.SIN_DATO, sinLluvia.nivel)
        assertEquals("Sin datos de Tacna: lluvia de SENAMHI sin revisar", TextosMapa.chipZona(sinLluvia.nivel, "Tacna", Semaforo.motivoChip(sinLluvia)).texto)
    }

    @Test
    fun caso2_una_lectura_de_31_horas_es_un_corte_largo_y_se_dice_con_una_sola_fecha() {
        // la lectura mas nueva del pais tiene 31 h: un corte largo de ANA (salud.js anaEnCorteLargo), sin culpar a ANA
        val z = zona(caudales = listOf(MASHCON_HOY.copy(fecha = "2026-12-17", hora = "08:00")), lluvia = listOf(LLUVIA_CAJAMARCA))
        assertEquals(RiosZona.ANA_SIN_DATOS, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertTrue(z.corteLargo)
        assertEquals(
            "No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 17 dic.",
            Semaforo.fraseZona(z),
        )
        assertEquals("ríos sin datos de ANA desde el 17 dic", Semaforo.motivoSinDato(z))
        // la frase ya lo dice: la nota del corte no se repite; con otro texto, va una vez
        assertNull(Semaforo.notaCorte(z, Semaforo.fraseZona(z)))
        assertEquals("Los caudales de ANA no llegan a SIFEC desde el 17 dic.", Semaforo.notaCorte(z, "En Cajamarca: 1 río en alerta."))
    }

    @Test
    fun un_corte_corto_de_ana_se_dice_desde_cuando() {
        // la lectura mas nueva tiene 7 h (mas de 3 h, menos de 30 h): no llegan datos nuevos de ANA, con su hora (sin culpar
        // a ANA: la ingesta no anoto que no respondiera)
        val z = zona(caudales = listOf(MASHCON_HOY.copy(hora = "08:00")), lluvia = listOf(LLUVIA_CAJAMARCA))
        assertEquals(RiosZona.ANA_SIN_DATOS, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertFalse(z.corteLargo)
        assertFalse(z.sifecDetenido)
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no llegan mediciones de ANA de sus ríos desde las 08:00: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(z),
        )
        assertEquals("no llegan datos nuevos de ANA desde las 08:00", Semaforo.motivoSinDato(z))
        // la ingesta anoto que ANA no respondio: entonces si, "ANA no envía"
        val anotada = zona(
            caudales = listOf(MASHCON_HOY.copy(hora = "08:00")), lluvia = listOf(LLUVIA_CAJAMARCA),
            latidos = con(latido("ingesta", resumen = """{"fallas":["ana:timeout"]}""")),
        )
        assertEquals("ANA no envía mediciones desde las 08:00", Semaforo.motivoSinDato(anotada))
        assertNull(Semaforo.notaCorte(z, "otro texto"))
    }

    @Test
    fun con_la_ingesta_de_sifec_detenida_la_falla_es_de_sifec() {
        // la ingesta no corre desde las 09:00 (sin el relevo de ANA): los rios no se actualizan por SIFEC, no por ANA
        val z = zona(caudales = listOf(MASHCON_HOY.copy(hora = "08:30")), latidos = con(latido("ingesta", ts = "2026-12-18T09:00:00-05:00")))
        assertTrue(z.anaAtrasada)
        assertTrue(z.sifecDetenido)
        assertEquals(Tiempo.parsearMs("2026-12-18T09:00:00-05:00"), z.sifecDesdeMs)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 09:00.", Semaforo.fraseZona(z))
        assertEquals("ríos de ANA sin actualizar desde las 09:00", Semaforo.motivoSinDato(z))
        assertFalse(Semaforo.fraseZona(z).contains("ANA no envía"))
        // con el relevo de ANA al dia la ingesta detenida no toca a los rios: no hay culpa de SIFEC
        val conRelevo = zona(
            caudales = listOf(MASHCON_HOY.copy(hora = "08:30")),
            latidos = con(latido("ingesta", ts = "2026-12-18T09:00:00-05:00")) + latido("ana", ts = "2026-12-18T14:30:00-05:00"),
        )
        assertFalse(conRelevo.sifecDetenido)
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no llegan mediciones de ANA de sus ríos desde las 08:30: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(conRelevo),
        )
    }

    @Test
    fun el_relevo_de_ana_detenido_dice_desde_lo_ultimo_que_llego() {
        // el relevo (latido 'ana') dejo de escribir a las 11:00; lo ultimo que llego de ANA es de las 10:40 (ts_captura)
        val c = MASHCON_HOY.copy(hora = "10:00", ts_captura = "2026-12-18T15:40:00Z")
        val z = zona(caudales = listOf(c), latidos = LATIDOS_OK + latido("ana", ts = "2026-12-18T11:00:00-05:00"))
        assertTrue(z.sifecDetenido)
        assertEquals(Tiempo.parsearMs("2026-12-18T10:40:00-05:00"), z.sifecDesdeMs)
        assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 10:40.", Semaforo.fraseZona(z))
    }

    @Test
    fun caso3_si_no_se_pudieron_leer_los_rios_no_se_culpa_a_ana() {
        val z = zona(caudales = null, lluvia = listOf(LLUVIA_CAJAMARCA))
        assertNull(z.cobertura)
        assertEquals(RiosZona.SIN_LEER, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias, pero no se pudieron leer los ríos de ANA: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(z),
        )
        assertFalse(Semaforo.fraseZona(z).contains("ANA no envía"))
        assertEquals("ríos de ANA sin leer", Semaforo.motivoSinDato(z))
        // sin poder confirmar los avisos, la frase de los rios va sola
        assertEquals(
            "No se pudieron leer los ríos de ANA de Cajamarca: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(zona(caudales = null, latidos = null)),
        )
        // en la copia del arranque lo que falta aun se esta leyendo
        val leyendo = Semaforo.zona(EntradaZona("Cajamarca", CAJAMARCA, emptyList(), null, listOf(VIGILADO), emptyList(), emptyList(), emptyList(), emptyList(), LATIDOS_OK, leyendo = true, ahoraMs = AHORA))
        assertEquals(RiosZona.PENDIENTES, leyendo.riosZona)
        assertEquals(Nivel.SIN_DATO, leyendo.nivel)
    }

    // ---- el lector de avisos de SENAMHI parado: lo medido que diria "normal" queda sin datos (nivel.test.js y
    // vacioAlertas.test.js "avisos_sin_leer"; titular.py: una falta que afecta el nivel) ----

    @Test
    fun con_el_lector_de_avisos_parado_lo_medido_no_alcanza_para_normal() {
        val medido = zona(lluvia = listOf(LLUVIA_CAJAMARCA))
        assertEquals(Nivel.NORMAL, medido.nivel)
        // la tabla de avisos no se pudo leer ("tabla", "tabla incompleta" o "migracion") o la tarea dejo de correr
        val caidos = listOf(
            con(latido("avisos", resumen = """{"fallas":["tabla"],"fallando_desde":"2026-12-18T08:00:00-05:00"}""")),
            con(latido("avisos", resumen = """{"fallas":["tabla incompleta"]}""")),
            con(latido("avisos", resumen = """{"fallas":["migracion"]}""")),
            con(latido("avisos", ts = "2026-12-18T10:00:00-05:00")),
        )
        for (caido in caidos) {
            val z = zona(lluvia = listOf(LLUVIA_CAJAMARCA), latidos = caido)
            assertEquals(EstadoLector.FALLA, z.avisos)
            assertEquals(Nivel.SIN_DATO, z.nivel)
            // lo que se sabe de los rios y de la lluvia no cambia
            assertEquals(Semaforo.fraseRios(medido), Semaforo.fraseRios(z))
            assertEquals(medido.riosZona, z.riosZona)
            // el chip del mapa dice por que, nunca "Normal"
            val chip = TextosMapa.chipZona(z.nivel, "Cajamarca", Semaforo.motivoChip(z)).texto
            assertTrue(chip, chip.startsWith("Sin datos de Cajamarca: avisos de SENAMHI sin "))
            // el chip de alertas de Inicio (el boton de la web) no dice "Sin alertas oficiales vigentes"
            val sinLeer = Semaforo.avisosSinLeer(z)
            assertTrue(sinLeer != null && ArmadoInicio.textoChipAlertas(0, sinLeer, huaicos = false) == sinLeer)
            // la lista de Alertas: los rios se revisaron (dice lo mismo que con la calma de antes) y los avisos, que no se
            // pudieron leer; nunca "No hay alertas ni avisos oficiales vigentes"
            val f = FuentesRios(listOf(MASHCON_HOY), caido, AHORA, null)
            val rios = VacioAlertas.revisionRios(f, AHORA, "Cajamarca")
            assertEquals(VacioAlertas.revisionRios(f.copy(latidos = LATIDOS_OK), AHORA, "Cajamarca"), rios)
            val falla = VacioAlertas.fallaAvisos(caido, AHORA, AHORA)
            assertTrue(falla != null)
            val (titulo, texto) = VacioAlertas.textos(true, "Cajamarca", rios, falla, VacioAlertas.avisosConfirmados(caido, AHORA, AHORA))
            assertEquals("Sin alertas registradas en tu zona", titulo)
            assertTrue(texto, texto.startsWith(falla!!) && !texto.contains("No hay alertas ni avisos oficiales vigentes"))
        }
        // con solo la lluvia revisada (sin rios de ANA: Tacna), lo mismo
        val tacna = Coord(-18.0, -70.25)
        assertEquals(Nivel.NORMAL, zona("Tacna", caudales = listOf(MASHCON_HOY), vigilados = emptyList(), lluvia = listOf(LLUVIA_TACNA), centro = tacna).nivel)
        assertEquals(
            Nivel.SIN_DATO,
            zona("Tacna", caudales = listOf(MASHCON_HOY), vigilados = emptyList(), lluvia = listOf(LLUVIA_TACNA), latidos = caidos[0], centro = tacna).nivel,
        )
        // ningun otro nivel cambia: con una alerta oficial sigue el nivel de la alerta
        val alerta = listOf(AlertaActual(tipo = "caudal", referencia = "ana-mashcon", zona = "Cajamarca", nivel = "alerta"))
        assertEquals(Nivel.ALERTA, zona(alertas = alerta, latidos = caidos[0]).nivel)
        // sin saber si se leyeron (sin latido de la tarea de avisos) no es una falla: la calma medida sigue
        assertEquals(Nivel.NORMAL, zona(lluvia = listOf(LLUVIA_CAJAMARCA), latidos = LATIDOS_OK.filter { it.servicio != "avisos" }).nivel)
        // con el lector al dia, la calma de siempre y el chip de siempre
        assertEquals("Sin alertas oficiales vigentes", ArmadoInicio.textoChipAlertas(0, Semaforo.avisosSinLeer(medido), huaicos = false))
    }

    // ---- sin la fecha del historial del pais no se dice que ANA este atrasada ----

    @Test
    fun sin_la_fecha_del_historial_del_pais_los_rios_quedan_sin_leer() {
        // caudal_actual vacia y la consulta del historial del pais fallo sin una fecha de antes (salud.js anaDelPais)
        fun entrada(leyendo: Boolean = false, leido: Boolean = false) = EntradaZona(
            "Cajamarca", CAJAMARCA, emptyList(), emptyList(), listOf(VIGILADO), listOf(RioSenal("mashcon")), emptyList(), emptyList(),
            listOf(LLUVIA_CAJAMARCA), LATIDOS_OK, respaldoPaisLeido = leido, leyendo = leyendo, ahoraMs = AHORA,
        )
        val z = Semaforo.zona(entrada())
        assertFalse(z.anaAtrasada)
        assertEquals(RiosZona.SIN_LEER, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals("No se pudieron leer los ríos de ANA de Cajamarca: no se puede decir que los ríos estén normales.", Semaforo.fraseRios(z))
        assertFalse(Semaforo.fraseZona(z).contains("ANA no envía"))
        assertEquals("Sin datos de Cajamarca: ríos de ANA sin leer", TextosMapa.chipZona(z.nivel, "Cajamarca", Semaforo.motivoChip(z)).texto)
        // mientras llega (la copia del arranque): se esta leyendo
        assertEquals(RiosZona.PENDIENTES, Semaforo.zona(entrada(leyendo = true)).riosZona)
        // leida y sin ninguna lectura en el historial: ANA atrasada, como siempre
        assertTrue(Semaforo.zona(entrada(leido = true)).anaAtrasada)
    }

    // ---- blocker 3: el latido 'avisos' (y 'rios') decide si se puede decir "no hay avisos" ----

    @Test
    fun caso5_con_el_lector_de_avisos_caido_no_es_normal_y_se_dice_desde_cuando() {
        val caido = con(latido("avisos", resumen = """{"fallas":["tabla"],"fallando_desde":"2026-12-18T08:00:00-05:00"}"""))
        val z = zona(latidos = caido)
        assertEquals(EstadoLector.FALLA, z.avisos)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals(
            "SIFEC no pudo leer los avisos de SENAMHI desde las 08:00: puede haber avisos nuevos que no se muestran. " +
                "Ningún río de ANA está en alerta en Cajamarca: su estación con nivel de alerta, medida en las últimas 30 horas, no lo pasa.",
            Semaforo.fraseZona(z),
        )
        assertEquals("Avisos de SENAMHI sin leer desde las 08:00", Semaforo.avisosSinLeer(z))
        assertEquals("Sin datos de Cajamarca: avisos de SENAMHI sin leer desde las 08:00", TextosMapa.chipZona(z.nivel, "Cajamarca", Semaforo.motivoChip(z)).texto)
        // con una alerta oficial el nivel se dice, y tambien que pueden faltar avisos
        val alerta = listOf(AlertaActual(tipo = "caudal", referencia = "ana-mashcon", zona = "Cajamarca", nivel = "alerta"))
        val conAlerta = zona(alertas = alerta, latidos = caido)
        assertEquals(Nivel.ALERTA, conAlerta.nivel)
        assertEquals(
            "En Cajamarca: 1 río en alerta según ANA. SIFEC no pudo leer los avisos de SENAMHI desde las 08:00: puede haber avisos nuevos que no se muestran.",
            Semaforo.fraseZona(conAlerta),
        )
        assertEquals("Alerta en Cajamarca; avisos de SENAMHI sin leer desde las 08:00", TextosMapa.chipZona(conAlerta.nivel, "Cajamarca", Semaforo.motivoChip(conAlerta)).texto)
        // la tarea de avisos detenida (latido de las 10:00) tambien
        val detenida = zona(latidos = con(latido("avisos", ts = "2026-12-18T10:00:00-05:00")))
        assertEquals(Nivel.SIN_DATO, detenida.nivel)
        assertTrue(Semaforo.fraseZona(detenida).startsWith("SIFEC no revisa los avisos de SENAMHI desde las 10:00"))
    }

    @Test
    fun sin_confirmar_los_avisos_se_quita_la_afirmacion_pero_no_el_nivel() {
        // una falla menor (un PDF) o sin latidos: el nivel queda (como la web), pero no se dice "no hay avisos"
        for (latidos in listOf(con(latido("avisos", resumen = """{"fallas":["pdf"]}""")), null)) {
            val z = zona(latidos = latidos)
            assertEquals(Nivel.NORMAL, z.nivel)
            assertFalse(z.avisosConfirmados)
            assertEquals("Ningún río de ANA está en alerta en Cajamarca: su estación con nivel de alerta, medida en las últimas 30 horas, no lo pasa.", Semaforo.fraseZona(z))
        }
        // con los avisos confirmados, la frase completa
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; ninguna de sus 2 estaciones de ANA con nivel de alerta, medidas en las últimas 30 horas, lo pasa.",
            Semaforo.fraseZona(zona(caudales = listOf(MASHCON_HOY, CHONTA_HOY))),
        )
    }

    @Test
    fun el_lector_hidrologico_caido_importa_donde_hay_rios() {
        val caido = con(latido("rios", resumen = """{"fallas":["lista"],"fallando_desde":"2026-12-18T09:00:00-05:00"}"""))
        val z = zona(latidos = caido)
        assertEquals(EstadoLector.FALLA, z.hidro)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertTrue(Semaforo.fraseZona(z).endsWith("SIFEC no pudo leer los avisos hidrológicos de SENAMHI desde las 09:00: puede haber avisos de crecida que no se muestran."))
        assertEquals("avisos hidrológicos de SENAMHI sin leer desde las 09:00", Semaforo.motivoSinDato(z))
        // en un departamento sin rios conocidos no cambia nada
        val tacna = zona(depto = "Tacna", caudales = emptyList(), lluvia = listOf(LLUVIA_TACNA), latidos = caido, centro = Coord(-18.0, -70.25))
        assertEquals(Nivel.NORMAL, tacna.nivel)
    }

    // ---- minor 6: una estacion de nivel bajo no es cobertura de crecida ----

    @Test
    fun caso7_una_estacion_de_nivel_bajo_no_cuenta_como_cobertura() {
        val enapu = CaudalActual(
            estacion = "Enapu", rio = "Amazonas", departamento = "Loreto", fecha = "2026-12-18", hora = "13:00",
            valor = 110.2, unidad = "msnm", umbral_alerta = 106.0, umbral_emergencia = 105.0, estado = "normal",
        )
        assertEquals(0, Rios.coberturaAna(listOf(enapu), "Loreto", AHORA))
        assertTrue(Rios.deNivelBajo(enapu))
        val z = zona(depto = "Loreto", caudales = listOf(enapu), vigilados = emptyList(), centro = Coord(-3.7491, -73.2538))
        assertEquals(RiosZona.SOLO_BAJAS, z.riosZona)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals(
            "En Loreto no hay avisos de SENAMHI por lluvias, pero sus estaciones de ANA medidas en las últimas 30 horas solo tienen nivel de alerta por río bajo: no se puede decir que los ríos estén normales.",
            Semaforo.fraseZona(z),
        )
        // la frase de los rios sola (la de la web): "con ellas", porque la red hidrometrica de SENAMHI si podria decirlo
        assertEquals(
            "En Loreto, las estaciones de ANA medidas en las últimas 30 horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales.",
            Semaforo.fraseRios(z),
        )
    }

    // ---- backend3: con ANA atrasada (su lectura mas nueva del pais con mas de 3 h), una lectura vale 3 h ----

    @Test
    fun con_ana_atrasada_la_ventana_es_de_3_horas() {
        val mashcon7h = MASHCON_HOY.copy(hora = "07:00")   // 8 h antes de las 15:00
        val anaCaida = con(latido("ingesta", resumen = """{"fallas":["ana:timeout"]}"""))
        val z = zona(caudales = listOf(mashcon7h), latidos = anaCaida)
        assertTrue(z.anaAtrasada)
        assertEquals(3, z.ventanaH)
        assertEquals(0, z.cobertura)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        // sin falla anotada pasa lo mismo (solo la hora, como titular.py ana_caida): ANA responde sin nada nuevo y una
        // lectura de hace 8 h ya no da la calma
        val sinFalla = zona(caudales = listOf(mashcon7h))
        assertTrue(sinFalla.anaAtrasada)
        assertEquals(3, sinFalla.ventanaH)
        assertEquals(Nivel.SIN_DATO, sinFalla.nivel)
        // una lectura reciente de otra parte del pais (con nivel de alerta) dice que ANA llega: vale 30 h y la frase lo dice
        val lima = CaudalActual(estacion = "Chosica", rio = "Rimac", departamento = "Lima", fecha = "2026-12-18", hora = "14:00", valor = 30.0, umbral_alerta = 100.0)
        val bien = zona(caudales = listOf(mashcon7h, lima), latidos = anaCaida)
        assertFalse(bien.anaAtrasada)
        assertEquals(30, bien.ventanaH)
        assertEquals(Nivel.NORMAL, bien.nivel)
        assertTrue(Semaforo.fraseZona(bien).contains("medida en las últimas 30 horas"))
        // una sin nivel de alerta no lo desmiente (titular.py SQL_ANA)
        assertTrue(zona(caudales = listOf(mashcon7h, lima.copy(umbral_alerta = null)), latidos = anaCaida).anaAtrasada)
    }

    // ---- minor 10: una alerta vencida no se muestra ni sube la zona ----

    @Test
    fun una_alerta_cuyo_fin_ya_paso_no_cuenta() {
        val vencida = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-400", zona = "Cajamarca", nivel = "alerta", hasta = "2026-12-18T12:00:00-05:00")
        val vigente = vencida.copy(referencia = "meteorologico-2026-412", hasta = "2026-12-19T12:00:00-05:00")
        assertEquals(emptyList<AlertaActual>(), zona(alertas = listOf(vencida)).alertasZona)
        assertEquals(Nivel.NORMAL, zona(alertas = listOf(vencida)).nivel)
        assertEquals(Nivel.ALERTA, zona(alertas = listOf(vencida, vigente)).nivel)
    }

    @Test
    fun el_titular_sirve_de_texto_solo_si_es_fresco_y_dice_el_mismo_nivel() {
        val t = TitularZona(departamento = "Cajamarca", nivel = "alerta", revisado_en = "2026-12-18T19:30:00Z")   // 14:30 en Lima
        assertTrue(Semaforo.titularUsable(t, Nivel.ALERTA, AHORA))
        assertFalse(Semaforo.titularUsable(t, Nivel.NORMAL, AHORA))
        assertFalse(Semaforo.titularUsable(t.copy(revisado_en = "2026-12-18T17:00:00Z"), Nivel.ALERTA, AHORA))   // hace 3 h
        assertFalse(Semaforo.titularUsable(null, Nivel.ALERTA, AHORA))
        assertEquals("No se pudieron leer las alertas oficiales de Cajamarca.", Semaforo.fraseZona(zona(alertas = null)))
        assertTrue(Semaforo.fraseZona(zona(caudales = emptyList(), vigilados = emptyList())).endsWith("no se puede decir que esté todo normal."))
        assertEquals(
            "En Cajamarca no hay avisos de SENAMHI por lluvias ni ríos de ANA en alerta; su estación de ANA con nivel de alerta, medida en las últimas 30 horas, no lo pasa.",
            Semaforo.fraseZona(zona()),
        )
        assertEquals(
            "En Cajamarca: aviso naranja de SENAMHI por lluvias.",
            Semaforo.fraseZona(zona(alertas = listOf(AlertaActual(tipo = "aviso", referencia = "a", zona = "Cajamarca", nivel = "alerta")))),
        )
    }

    @Test
    fun el_chip_del_mapa_dice_el_nivel_y_por_que_no_lo_hay() {
        assertEquals("Normal en Cajamarca", TextosMapa.chipZona(Nivel.NORMAL, "Cajamarca").texto)
        assertEquals("Sin datos de Cajamarca", TextosMapa.chipZona(Nivel.SIN_DATO, "Cajamarca").texto)
        assertEquals("Sin datos de Cajamarca: alertas oficiales sin leer", zona(alertas = null).let { TextosMapa.chipZona(it.nivel, "Cajamarca", Semaforo.motivoChip(it)).texto })
        assertNull(Semaforo.motivoChip(zona()))
    }

    @Test
    fun texto_legible_sobre_cada_relleno_sin_cambiar_los_rellenos() {
        for (n in Nivel.entries) {
            val sobre = contraste(n.textoSobreFondo, n.fondo)
            assertTrue("${n.name} texto sobre relleno: $sobre", sobre >= 4.5)
            val tinta = contraste(n.tinta, 0xFFFFFFFF)
            assertTrue("${n.name} tinta sobre blanco: $tinta", tinta >= 4.5)
        }
        // los rellenos son los de siempre: solo cambia el texto encima de alerta y de "sin datos"
        assertEquals(0xFFDB0404, Nivel.EMERGENCIA.fondo)
        assertEquals(0xFFF58E27, Nivel.ALERTA.fondo)
        assertEquals(0xFFEAB308, Nivel.AVISO.fondo)
        assertEquals(0xFF15803D, Nivel.NORMAL.fondo)
        assertEquals(0xFF9CA3AF, Nivel.SIN_DATO.fondo)
    }

    private fun luminancia(argb: Long): Double {
        fun canal(c: Long): Double {
            val s = c / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * canal((argb shr 16) and 0xFF) + 0.7152 * canal((argb shr 8) and 0xFF) + 0.0722 * canal(argb and 0xFF)
    }

    private fun contraste(a: Long, b: Long): Double {
        val la = luminancia(a)
        val lb = luminancia(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
