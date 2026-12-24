package pe.simpac.app.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.CopiasAna
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Salud
import pe.simpac.app.ui.alertas.FuentesRios
import pe.simpac.app.ui.alertas.VacioAlertas
import pe.simpac.app.ui.inicio.ArmadoInicio
import pe.simpac.app.ui.inicio.Consulta
import pe.simpac.app.ui.inicio.DatosInicio
import pe.simpac.app.ui.inicio.EstadoInicio
import pe.simpac.app.ui.inicio.InicioViewModel
import pe.simpac.app.ui.inicio.lineasFuente
import pe.simpac.app.ui.mapa.LecturasMapa
import pe.simpac.app.ui.mapa.armarMapa

/**
 * Inicio, el mapa y Alertas con los caudales de ANA que SIFEC recibe desde telefonos con la app: con ellos al dia, los datos
 * del servidor con su fuente y sin decir que no los recibe; sin telefonos que confirmen, desde cuando, sin culpar a nadie; y
 * con la lectura de este telefono en uso, solo la suya. Son las 21:10 del 22 dic de 2026 (CopiasAna.AHORA).
 */
class PantallasTelefonosTest {
    private val AHORA = CopiasAna.AHORA
    private val FUENTE = "ANA, desde teléfonos con la app SIFEC"
    private val CAJAMARCA = Coord(-7.1617, -78.5127)
    private val VIGILADO = RioVigiladoMapa(
        id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon",
        cauce = JsonSifec.parseToJsonElement("""{"type":"LineString","coordinates":[[-78.55,-7.10],[-78.52,-7.14],[-78.50,-7.18]]}"""),
    )
    private val MASHCON = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-22", hora = "20:00", valor = 2.83, unidad = "m³/s",
        umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal", lat = -7.165, lon = -78.4783,
        ts_captura = "2026-12-23T01:20:00Z", origen = "comunidad",
    )

    /** Lo ultimo que confirmaron antes de que faltaran telefonos: la lectura de las 18:00, que llego a las 18:20. */
    private val PARADO = MASHCON.copy(hora = "18:00", ts_captura = "2026-12-22T23:20:00Z")
    private val HISTORIAL = LecturaCaudalBreve("Mashcón", "Mashcon", "Cajamarca", "2026-12-22", "18:00")

    private fun latido(servicio: String, resumen: String = """{"fallas":[]}""", ts: String = "2026-12-22T21:05:00-05:00") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    /** La ingesta de siempre, que no llega a ANA, y los otros lectores bien. */
    private val LECTORES = listOf(latido("avisos"), latido("ingesta", """{"fallas":["ana:2026-12-21","ana:2026-12-22"]}"""), latido("rios"))

    private fun comunidad(alDia: String) = latido("ana", """{"fallas":[],"caudal":138,"fuente":"comunidad","al_dia_en":"$alDia"}""")
    private fun tarea(resumen: String) = latido("ana_comunidad", """{"fallas":[],$resumen}""")

    /** Los telefonos confirmaron las 20:45: al dia. */
    private val AL_DIA = LECTORES + comunidad("2026-12-22T20:45:00-05:00") + tarea("\"sin_telefonos\":false,\"hoy_vacio\":false")

    /** Lo ultimo que confirmaron es de las 18:20 y desde entonces faltan telefonos. */
    private val SIN_TELEFONOS = LECTORES + comunidad("2026-12-22T18:20:00-05:00") + tarea("\"sin_telefonos\":true")

    private fun <T> bien(dato: T): Consulta<T> = Consulta.Bien(Resultado(dato, AHORA, false))

    private fun datos(latidos: List<Latido>, caudal: CaudalActual = MASHCON) = DatosInicio(
        departamento = "Cajamarca", centro = CAJAMARCA, titular = bien(null), alertas = bien(emptyList()), caudales = bien(listOf(caudal)),
        vigilados = bien(listOf(VIGILADO)), senalesVigilados = bien(listOf(RioSenal("mashcon"))), rios = bien(emptyList()),
        senalesRios = bien(emptyList()), latidos = bien(latidos), ultimaPais = bien(HISTORIAL), ultimaDepto = bien(HISTORIAL),
        hidroSenamhi = bien(emptyList()), lluvia = bien(emptyList()),
    )

    private fun rios(e: EstadoInicio) = e.fuentes.first { it.nombre == "Ríos (ANA)" }.hora

    // ---- Inicio ----

    @Test
    fun inicio_con_el_servidor_al_dia_por_los_telefonos_usa_sus_datos_y_dice_de_donde_llegan() {
        val d = datos(AL_DIA)
        // no hace falta leer ANA para mostrar: el servidor la tiene
        assertFalse(AnaDirecta.necesita(listOf(MASHCON), AL_DIA, AHORA, AHORA))
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertEquals("ANA midió hoy 20:00", rios(e))
        assertEquals(Salud.NOTA_COMUNIDAD, e.notaComunidad)
        assertNull(e.anaTelefono)
        assertNull(e.notaAna)
        assertTrue(e.avisos.toString(), e.avisos.isEmpty())
        val m = e.medidor!!
        assertTrue(m.alDia)
        val linea = lineasFuente(m).single()
        assertTrue(linea, linea.startsWith("Estación Mashcón ($FUENTE) · medido hoy 20:00 · a "))
        // de ANA directo, como siempre y sin la nota
        val directo = ArmadoInicio.armar(datos(LECTORES + latido("ana", """{"fallas":[],"caudal":138}"""), MASHCON.copy(origen = null)), AHORA)
        assertNull(directo.notaComunidad)
        assertTrue(lineasFuente(directo.medidor!!).single().startsWith("Estación Mashcón (ANA) · medido hoy 20:00 · a "))
    }

    @Test
    fun inicio_sin_telefonos_que_confirmen_dice_desde_cuando() {
        val e = ArmadoInicio.armar(datos(SIN_TELEFONOS, PARADO), AHORA)
        assertEquals("En Cajamarca: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 18:20.", e.frase)
        assertEquals("ningún teléfono confirma los caudales de ANA desde las 18:20", rios(e))
        // dice de que telefonos se habla
        assertEquals(Salud.NOTA_COMUNIDAD, e.notaComunidad)
        // la tarea al dia sin decir que falten telefonos: la falla es de SIFEC
        val otra = ArmadoInicio.armar(datos(LECTORES + comunidad("2026-12-22T18:20:00-05:00") + tarea("\"sin_telefonos\":false"), PARADO), AHORA)
        assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 18:20.", otra.frase)
        assertEquals("SIFEC no actualiza los ríos de ANA desde las 18:20", rios(otra))
    }

    @Test
    fun inicio_nombra_las_estaciones_con_otros_niveles_de_alerta_entre_lo_que_falta() {
        val latidos = LECTORES + comunidad("2026-12-22T20:45:00-05:00") + tarea("\"umbrales\":[\"Biavo (Biavo)\"]")
        val falta = "No sabemos cómo está la estación Biavo (río Biavo): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos."
        assertEquals(listOf(falta), ArmadoInicio.armar(datos(latidos), AHORA).avisos)
        // con los caudales que leyo este telefono en uso no: esos si la traen
        val ana = AnaDirecta.unir(emptyList(), CopiasAna.lectura())
        val d = datos(latidos)
        val conTelefono = ArmadoInicio.armar(d.copy(caudales = InicioViewModel.conUnion(bien(emptyList()), ana), anaDirecta = ana), AHORA)
        assertTrue(conTelefono.avisos.toString(), conTelefono.avisos.isEmpty())
    }

    @Test
    fun inicio_con_la_lectura_de_este_telefono_en_uso_solo_dice_la_suya() {
        // sin telefonos que confirmen, este si leyo ANA: sus datos y su linea, no la nota de los telefonos
        val ana = AnaDirecta.unir(emptyList(), CopiasAna.lectura())
        val d = datos(SIN_TELEFONOS, PARADO)
        assertTrue(AnaDirecta.necesita(listOf(PARADO), SIN_TELEFONOS, AHORA, AHORA))
        val e = ArmadoInicio.armar(d.copy(caudales = InicioViewModel.conUnion(bien(emptyList()), ana), anaDirecta = ana), AHORA)
        assertEquals(Nivel.NORMAL, e.nivel)
        assertTrue(e.anaTelefono.orEmpty(), e.anaTelefono.orEmpty().contains("la app los lee directo de ANA desde tu teléfono"))
        assertNull(e.notaComunidad)
        assertEquals("ANA midió hoy", rios(e).substringBeforeLast(' '))
        assertTrue(lineasFuente(e.medidor!!).single().startsWith("Estación Mashcón (ANA) · "))
    }

    // ---- el mapa ----

    private fun <T> listo(x: T): Result<Resultado<T>> = Result.success(Resultado(x, AHORA, false))

    private fun lecturas(latidos: List<Latido>, caudal: CaudalActual = MASHCON) = LecturasMapa(
        departamento = "Cajamarca", centro = CAJAMARCA, alertas = listo(emptyList()), lluvia = listo(emptyList()), latidos = listo(latidos),
        hidro = listo(emptyList()), avisos = listo(emptyList()), caudales = listo(listOf(caudal)), vigilados = listo(listOf(VIGILADO)),
        zonasVigilado = listo(emptyList<RioZonaMapa>()), senalesVigilado = listo(listOf(RioSenal("mashcon"))), cauces = listo(emptyList()),
        senalesCauces = listo(emptyList()), senamhiCauces = listo(emptyList()), latidosHidro = null,
    )

    @Test
    fun el_mapa_dice_en_sus_fuentes_de_donde_llegan_y_en_la_nota_desde_cuando_faltan() = runTest {
        val bien = armarMapa(lecturas(AL_DIA), AHORA).estado
        assertTrue(bien.fuentes.toString(), Salud.NOTA_COMUNIDAD in bien.fuentes)
        assertEquals("Normal en Cajamarca", bien.chip?.texto)
        // sin telefonos: la nota de los rios y el chip
        val sin = armarMapa(lecturas(SIN_TELEFONOS, PARADO), AHORA).estado
        assertTrue(sin.notaRios.orEmpty(), sin.notaRios.orEmpty().contains("Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 18:20."))
        assertEquals("Sin datos de Cajamarca: ningún teléfono confirma los caudales de ANA desde las 18:20", sin.chip?.texto)
        assertTrue(Salud.NOTA_COMUNIDAD in sin.fuentes)
        // de ANA directo, sin la nota
        assertFalse(Salud.NOTA_COMUNIDAD in armarMapa(lecturas(LECTORES + latido("ana", """{"fallas":[],"caudal":138}"""), MASHCON.copy(origen = null)), AHORA).estado.fuentes)
    }

    // ---- Alertas ----

    @Test
    fun alertas_dice_desde_cuando_faltan_telefonos_y_con_ellos_al_dia_da_por_revisados_los_rios() {
        val fuentes = FuentesRios(caudales = listOf(PARADO), latidos = SIN_TELEFONOS, latidosEnMs = AHORA, respaldoPaisMs = null)
        val sin = VacioAlertas.revisionRios(fuentes, AHORA)
        assertFalse(sin.revisados)
        assertEquals(listOf("Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 18:20."), sin.notas)
        assertTrue(VacioAlertas.revisionRios(fuentes.copy(caudales = listOf(MASHCON), latidos = AL_DIA), AHORA).revisados)
    }
}
