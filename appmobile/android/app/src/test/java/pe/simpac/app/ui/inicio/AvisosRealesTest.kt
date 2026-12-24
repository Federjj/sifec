package pe.simpac.app.ui.inicio

import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.AvisosReales
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.ChipOtraEstacion
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.mapa.LecturasMapa
import pe.simpac.app.ui.mapa.Respaldo
import pe.simpac.app.ui.mapa.armarMapa

/**
 * La falsa alarma de Cajamarca, con los datos reales del 22 dic de 2026 (AvisosReales): el aviso hidrologico 1949 del rio
 * Chunchuca (el trazo se llama Huayllabamba) es de la estacion Cacao, a 151 km de la ciudad de Cajamarca. No sube su zona
 * ni se dice como de su tramo, ni con la tabla de estaciones caida: el trazo del Huayllabamba pasa a 140 km y su estacion,
 * sobre el rio, no puede ser de su tramo (zonaAhora.js solo mira los trazos cercanos). A 38 km del trazo, con la tabla
 * caida, se dice que no se pudo ubicar y cuenta a lo mas como aviso. El 1924 de Requena, cuya estacion queda a 3 km del
 * pueblo, si sube su zona. El disco de Inicio y el chip del mapa (armarMapa) dicen lo mismo.
 */
class AvisosRealesTest {
    private val AHORA = Tiempo.parsearMs("2026-12-22T22:30:00-05:00")!!
    private val CAJAMARCA = Coord(-7.1617, -78.5128)
    private val REQUENA = Coord(-5.0630, -73.8560)

    /** Junto al Huayllabamba (su trazo a 22 km), a 57 km de la estacion Cacao. */
    private val JUNTO_AL_HUAYLLABAMBA = Coord(-5.445, -79.236)

    /** A 2 km de la estacion Cacao. */
    private val EN_CACAO = Coord(-5.90, -78.95)

    /**
     * A 38 km del trazo del Huayllabamba y a 72 km de Cacao: no es tu rio (mas de 30 km), pero una estacion suya podria
     * quedar a 50 km o menos; sin la tabla no se sabe si la de su aviso es una de ellas.
     */
    private val A_38_KM_DEL_HUAYLLABAMBA = Coord(-5.445, -79.436)

    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))
    private val A1949 = AvisosReales.aviso(1949)

    /** "2026-12-22T22:20:00-05:00": la hora del Peru como la escriben los latidos. */
    private fun isoPeru(ms: Long): String = Instant.ofEpochMilli(ms).atZone(Tiempo.ZONA_PERU).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))

    private fun latido(servicio: String, ts: String) = Latido(servicio, ts, JsonSifec.parseToJsonElement("""{"fallas":[]}"""))

    private fun latidos(ahora: Long) = isoPeru(ahora - 10 * 60_000L).let { ts -> listOf(latido("avisos", ts), latido("ingesta", ts), latido("rios", ts)) }

    /**
     * caudal_actual en calma: ANA esta en corte desde el 19 dic, asi que para ver que un aviso no sube una zona tranquila
     * las ultimas lecturas reales (del 18 dic: Cacao, Mashcon, Jesus Tunel y Requena, todas en normal) van con la hora de
     * hace media hora, con sus mismos valores y umbrales.
     */
    private fun enCalma(ahora: Long = AHORA): List<CaudalActual> {
        val hace = isoPeru(ahora - 30 * 60_000L)
        return AvisosReales.lecturas.map { it.copy(fecha = hace.substring(0, 10), hora = hace.substring(11, 16)) }
    }

    /**
     * Las lecturas en calma con Requena mas abajo: el 18 dic le faltaban 29 cm para su nivel de alerta ("cerca del nivel de
     * alerta", que ya es aviso); a 1,5 m de el, en Requena solo el aviso puede subir la zona.
     */
    private fun requenaTranquila(): List<CaudalActual> = enCalma().map { if (it.estacion == "Requena") it.copy(valor = 127.2) else it }

    /** Las ultimas lecturas del historial (lectura_caudal) en el corte de ANA, cuando caudal_actual llega vacia. */
    private fun ultima(depto: String): LecturaCaudalBreve =
        AvisosReales.lecturas.first { it.departamento == depto }.let { LecturaCaudalBreve(it.estacion, it.rio, it.departamento, it.fecha, it.hora) }

    /** rio_cauce_senal de los seis rios: los que no tienen avisos (en el corte de ANA, sin lecturas tampoco) con su fila vacia. */
    private fun senales(cambios: Map<String, List<AvisoHidro>> = emptyMap()): List<RioCauceSenal> = AvisosReales.cauces.map { c ->
        val fila = AvisosReales.senales.firstOrNull { it.rio_ana == c.rio_ana } ?: RioCauceSenal(c.rio_ana)
        cambios[c.rio_ana]?.let { fila.copy(avisos_hidro = it) } ?: fila
    }

    private val SIN_AVISOS = senales(AvisosReales.senales.associate { it.rio_ana to emptyList() })

    private enum class Tabla { LEIDA, CAIDA, EN_CAMINO }

    private data class Caso(
        val departamento: String,
        val centro: Coord,
        val caudales: List<CaudalActual>,
        val senales: List<RioCauceSenal>,
        val tabla: Tabla = Tabla.LEIDA,
        val ahora: Long,
    )

    private fun caso(depto: String, centro: Coord, caudales: List<CaudalActual>, senales: List<RioCauceSenal> = senales(), tabla: Tabla = Tabla.LEIDA, ahora: Long = AHORA) =
        Caso(depto, centro, caudales, senales, tabla, ahora)

    private fun <T> bien(x: T, ahora: Long): Consulta<T> = Consulta.Bien(Resultado(x, ahora, false))

    /** Inicio con lo que pide InicioViewModel: los rios del pais, sus senales, sus trazos y la tabla de estaciones. */
    private fun inicio(c: Caso): EstadoInicio = ArmadoInicio.armar(datosDe(c), c.ahora)

    private fun datosDe(c: Caso): DatosInicio =
        DatosInicio(
            departamento = c.departamento, centro = c.centro, titular = bien(null, c.ahora), alertas = bien(emptyList(), c.ahora),
            caudales = bien(c.caudales, c.ahora), vigilados = bien(emptyList(), c.ahora), senalesVigilados = bien(emptyList(), c.ahora),
            rios = bien(AvisosReales.resumenes, c.ahora), senalesRios = bien(c.senales, c.ahora), trazos = bien(AvisosReales.trazos, c.ahora),
            estaciones = when (c.tabla) {
                Tabla.LEIDA -> bien(AvisosReales.tabla(), c.ahora)
                Tabla.CAIDA -> Consulta.Fallo(SIN_RED)
                Tabla.EN_CAMINO -> Consulta.NoPedida
            },
            estacionesPendientes = c.tabla == Tabla.EN_CAMINO,
            lluvia = bien(emptyList(), c.ahora), latidos = bien(latidos(c.ahora), c.ahora), hidroSenamhi = bien(emptyList(), c.ahora),
            ultimaPais = bien(ultima("Cajamarca"), c.ahora), ultimaDepto = bien(ultima(c.departamento), c.ahora),
        )

    /** El nivel del chip de tu zona en el mapa, con lo que lee MapaViewModel (la tabla, leida o caida: el mapa la espera). */
    private fun mapa(c: Caso): Nivel = runBlocking {
        fun <T> ok(x: T): Result<Resultado<T>> = Result.success(Resultado(x, c.ahora, false))
        val sinUmbral = c.caudales.none { it.umbral_alerta != null }
        fun respaldo(depto: String) = Respaldo(if (sinUmbral) ultima(depto).let { Tiempo.fechaHoraMs(it.fecha, it.hora) } else null, true)
        val l = LecturasMapa(
            departamento = c.departamento, centro = c.centro, alertas = ok(emptyList()), lluvia = ok(emptyList()),
            latidos = ok(latidos(c.ahora)), hidro = ok(emptyList()), avisos = ok(emptyList()), caudales = ok(c.caudales),
            vigilados = ok(emptyList()), zonasVigilado = ok(emptyList()), senalesVigilado = ok(emptyList()),
            cauces = ok(AvisosReales.cauces), senalesCauces = ok(c.senales), senamhiCauces = ok(AvisosReales.senamhiCauces),
            respaldoPais = respaldo("Cajamarca"), respaldoDepto = respaldo(c.departamento),
            estaciones = when (c.tabla) {
                Tabla.LEIDA -> ok(AvisosReales.tabla())
                else -> Result.failure(IOException("sin red"))
            },
            latidosHidro = null,
        )
        armarMapa(l, c.ahora).estado.chip!!.nivel
    }

    /** Inicio y el chip del mapa con el mismo nivel. */
    private fun mismoNivel(esperado: Nivel, c: Caso): EstadoInicio {
        val e = inicio(c)
        assertEquals("disco de Inicio", esperado, e.nivel)
        assertEquals("chip del mapa", esperado, mapa(c))
        return e
    }

    /** Nada en Inicio dice que un aviso no se pudo ubicar. */
    private fun sinNoPudoUbicar(e: EstadoInicio) {
        val textos = listOfNotNull(e.frase, e.fraseDetalle, e.hidroTuRio?.texto, e.otraEstacion?.texto) + e.rios.map { it.texto }
        assertFalse(textos.toString(), textos.any { it.contains("no pudo ubicar") })
    }

    @Test
    fun en_cajamarca_el_1949_de_cacao_no_sube_la_zona_ni_se_dice_como_de_su_tramo() {
        val sinAviso = mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, enCalma(), SIN_AVISOS))
        val e = mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, enCalma()))
        assertEquals(sinAviso.frase, e.frase)
        assertNull(e.accion)
        // el Huayllabamba pasa a 140 km: no es tu rio, ni chip de otra estacion ni el que viene
        assertNull(e.otraEstacion)
        assertNull(e.proximoHidro)
        sinNoPudoUbicar(e)
        // su fila en la lista de rios sigue con su estacion de ANA, en normal
        val fila = e.rios.single { it.rioAna == "chunchuca" }
        assertEquals(Nivel.NORMAL, fila.nivel)
        assertFalse(fila.texto, fila.texto.contains("aviso hidrológico"))
        // con la tabla caida, la lectura de ANA de Cacao (con su posicion) lo ubica igual: otro tramo
        val caida = mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, enCalma(), tabla = Tabla.CAIDA))
        sinNoPudoUbicar(caida)
    }

    @Test
    fun hoy_con_ana_en_corte_el_1949_tampoco_cambia_nada_si_la_tabla_se_leyo() {
        // el 22 dic caudal_actual llega vacia: la zona queda sin datos por el corte de ANA, con o sin el aviso
        val sinAviso = mismoNivel(Nivel.SIN_DATO, caso("Cajamarca", CAJAMARCA, emptyList(), SIN_AVISOS))
        val e = mismoNivel(Nivel.SIN_DATO, caso("Cajamarca", CAJAMARCA, emptyList()))
        assertEquals(sinAviso.frase, e.frase)
        assertNull(e.otraEstacion)
        sinNoPudoUbicar(e)
    }

    @Test
    fun con_la_tabla_de_estaciones_caida_se_dice_que_no_se_pudo_ubicar_y_cuenta_a_lo_mas_como_aviso() {
        // hoy, con ANA en corte, a 38 km del trazo: ni la tabla ni ANA ubican la estacion Cacao, que puede ser de tu tramo
        val donde = A_38_KM_DEL_HUAYLLABAMBA
        val e = mismoNivel(Nivel.AVISO, caso("Cajamarca", donde, emptyList(), tabla = Tabla.CAIDA))
        assertEquals("Río Huayllabamba: aviso hidrológico amarillo de SENAMHI N.º 1949 en Cacao; SIFEC no pudo ubicar su estación.", e.frase)
        // a 38 km no es tu rio (el medidor no es suyo): ni el chip del aviso de tu rio ni el de otra estacion
        assertNull(e.hidroTuRio)
        assertNull(e.otraEstacion)
        // un rojo sin ubicar tampoco da emergencia (ni alerta)
        val rojo = senales(mapOf("chunchuca" to listOf(A1949.copy(nivel = 4))))
        val r = mismoNivel(Nivel.AVISO, caso("Cajamarca", donde, emptyList(), rojo, Tabla.CAIDA))
        assertEquals("Río Huayllabamba: aviso hidrológico rojo de SENAMHI N.º 1949 en Cacao; SIFEC no pudo ubicar su estación.", r.frase)
        assertNull(r.accion)
        // en calma, con la lectura de Cacao sin posicion: tampoco se puede ubicar y la calma no se afirma
        val sinPosicion = enCalma().map { if (it.estacion == "Cacao") it.copy(lat = null, lon = null) else it }
        mismoNivel(Nivel.NORMAL, caso("Cajamarca", donde, sinPosicion, SIN_AVISOS, Tabla.CAIDA))
        val calma = mismoNivel(Nivel.AVISO, caso("Cajamarca", donde, sinPosicion, tabla = Tabla.CAIDA))
        assertTrue(calma.frase.orEmpty(), calma.frase.orEmpty().contains("SIFEC no pudo ubicar su estación"))
        // con la tabla leida, otro tramo (Cacao a 72 km): la calma vuelve
        sinNoPudoUbicar(mismoNivel(Nivel.NORMAL, caso("Cajamarca", donde, sinPosicion)))
    }

    @Test
    fun en_cajamarca_con_la_tabla_caida_el_1949_no_se_dice_sin_ubicar_porque_su_rio_pasa_a_140_km() {
        // la queja de la ciudad de Cajamarca: el trazo del Huayllabamba pasa a 140 km, y la estacion de su aviso (sobre el
        // rio) no puede ser de su tramo aunque no se pueda ubicar
        val sinAviso = mismoNivel(Nivel.SIN_DATO, caso("Cajamarca", CAJAMARCA, emptyList(), SIN_AVISOS, Tabla.CAIDA))
        val e = mismoNivel(Nivel.SIN_DATO, caso("Cajamarca", CAJAMARCA, emptyList(), tabla = Tabla.CAIDA))
        assertEquals(sinAviso.frase, e.frase)
        assertNull(e.otraEstacion)
        sinNoPudoUbicar(e)
        // en calma, con la lectura de Cacao sin posicion (ni la tabla ni ANA ubican su estacion): la calma de siempre
        val sinPosicion = enCalma().map { if (it.estacion == "Cacao") it.copy(lat = null, lon = null) else it }
        sinNoPudoUbicar(mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, sinPosicion, tabla = Tabla.CAIDA)))
        // un rojo tampoco
        val rojo = senales(mapOf("chunchuca" to listOf(A1949.copy(nivel = 4))))
        sinNoPudoUbicar(mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, sinPosicion, rojo, Tabla.CAIDA)))
    }

    @Test
    fun mientras_llega_la_tabla_la_zona_espera_sin_afirmar_calma() {
        val sinPosicion = enCalma().map { if (it.estacion == "Cacao") it.copy(lat = null, lon = null) else it }
        val e = inicio(caso("Cajamarca", A_38_KM_DEL_HUAYLLABAMBA, sinPosicion, tabla = Tabla.EN_CAMINO))
        assertEquals(Nivel.SIN_DATO, e.nivel)
        assertEquals(Semaforo.CONSULTANDO_HIDRO, e.frase)
        // sin avisos no hay nada que esperar
        assertEquals(Nivel.NORMAL, inicio(caso("Cajamarca", A_38_KM_DEL_HUAYLLABAMBA, sinPosicion, SIN_AVISOS, Tabla.EN_CAMINO)).nivel)
        // un aviso que ANA ya ubica (Cacao con su posicion) tampoco espera
        assertEquals(Nivel.NORMAL, inicio(caso("Cajamarca", A_38_KM_DEL_HUAYLLABAMBA, enCalma(), tabla = Tabla.EN_CAMINO)).nivel)
    }

    @Test
    fun en_cajamarca_el_1949_no_hace_esperar_la_tabla() {
        // el Huayllabamba pasa a 140 km: su aviso no puede ser del tramo de la ciudad, y la zona no queda en "Consultando
        // los avisos hidrológicos de SENAMHI…" mientras llega la tabla (la web ni la pide)
        val sinPosicion = enCalma().map { if (it.estacion == "Cacao") it.copy(lat = null, lon = null) else it }
        val e = inicio(caso("Cajamarca", CAJAMARCA, sinPosicion, tabla = Tabla.EN_CAMINO))
        assertEquals(Nivel.NORMAL, e.nivel)
        assertFalse(e.frase.orEmpty().contains("Consultando"))
        sinNoPudoUbicar(e)
        // y, con los trazos, ni se pide
        assertFalse(
            Semaforo.pideEstaciones("Cajamarca", CAJAMARCA, AvisosReales.resumenes, senales(), AvisosReales.trazos, AHORA),
        )
    }

    @Test
    fun pide_la_tabla_solo_si_un_rio_que_cuenta_tiene_avisos_vivos() {
        val conAviso = senales()
        // sin los trazos no se sabe que rios pasan cerca: basta que alguno tenga
        assertTrue(Semaforo.pideEstaciones("Cajamarca", CAJAMARCA, AvisosReales.resumenes, conAviso, null, AHORA))
        // con los trazos, solo los que pasan a 50 km o menos: junto al Huayllabamba y a 38 km de el, si
        assertTrue(Semaforo.pideEstaciones("Cajamarca", JUNTO_AL_HUAYLLABAMBA, AvisosReales.resumenes, conAviso, AvisosReales.trazos, AHORA))
        assertTrue(Semaforo.pideEstaciones("Cajamarca", A_38_KM_DEL_HUAYLLABAMBA, AvisosReales.resumenes, conAviso, AvisosReales.trazos, AHORA))
        // un rio de otro departamento cuenta si su trazo pasa a 30 km o menos: el Ucayali (de Loreto y Ucayali) junto a
        // Requena, para un punto que se toma como de Huanuco
        assertTrue(Semaforo.pideEstaciones("Huánuco", REQUENA, AvisosReales.resumenes, conAviso, AvisosReales.trazos, AHORA))
        // pero no en Cajamarca, a 529 km: ningun rio que cuenta tiene avisos (sin los trazos no se sabe, y se pide)
        val soloUcayali = senales(mapOf("chunchuca" to emptyList()))
        assertFalse(Semaforo.pideEstaciones("Cajamarca", CAJAMARCA, AvisosReales.resumenes, soloUcayali, AvisosReales.trazos, AHORA))
        assertTrue(Semaforo.pideEstaciones("Cajamarca", CAJAMARCA, AvisosReales.resumenes, soloUcayali, null, AHORA))
        // sin avisos vivos (de descenso o vencidos) no hace falta, ni sin trazos
        val muertos = senales(mapOf("chunchuca" to listOf(A1949.copy(sentido = "descenso")), "ucayali" to listOf(AvisosReales.aviso(1924).copy(fin = "2026-12-20T12:00:00-05:00"))))
        assertFalse(Semaforo.pideEstaciones("Cajamarca", JUNTO_AL_HUAYLLABAMBA, AvisosReales.resumenes, muertos, null, AHORA))
        // sin la lista de rios o sus senales no hay avisos que ubicar
        assertFalse(Semaforo.pideEstaciones("Cajamarca", JUNTO_AL_HUAYLLABAMBA, null, conAviso, null, AHORA))
        assertFalse(Semaforo.pideEstaciones("Cajamarca", JUNTO_AL_HUAYLLABAMBA, AvisosReales.resumenes, null, null, AHORA))
    }

    @Test
    fun en_requena_el_1924_si_sube_la_zona_porque_su_estacion_queda_a_3_km() {
        val e = mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, requenaTranquila()))
        assertEquals("Río Ucayali: aviso hidrológico amarillo de SENAMHI N.º 1924, en Requena, a 3,0 km.", e.frase)
        // la frase ya dice el aviso de tu rio y su estacion: no va otra vez en un chip
        assertNull(e.hidroTuRio)
        sinNoPudoUbicar(e)
        // hoy, con ANA en corte, igual
        mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, emptyList()))
        // con la tabla caida, el nombre del titulo esta en la lectura de ANA de Requena (con su posicion): igual de tu tramo
        val caida = mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, requenaTranquila(), tabla = Tabla.CAIDA))
        assertEquals(e.frase, caida.frase)
        sinNoPudoUbicar(caida)
        // sin el aviso, la calma de Loreto
        mismoNivel(Nivel.NORMAL, caso("Loreto", REQUENA, requenaTranquila(), SIN_AVISOS))
        // con la lectura real del 18 dic (a 29 cm de su nivel de alerta) la estacion ya dice aviso, con o sin el 1924
        mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, enCalma(), SIN_AVISOS))
    }

    @Test
    fun junto_al_huayllabamba_el_aviso_de_cacao_es_el_chip_de_otra_estacion_de_tu_rio() {
        val e = mismoNivel(Nivel.NORMAL, caso("Cajamarca", JUNTO_AL_HUAYLLABAMBA, enCalma()))
        assertEquals(ChipOtraEstacion("En Cacao (a 57 km) rige un aviso hidrológico amarillo de SENAMHI para el río Huayllabamba", Nivel.AVISO, "Cacao"), e.otraEstacion)
        // el chip es del mismo rio del medidor (PrincipalZona: el principal de la zona)
        assertEquals("Río Huayllabamba", e.medidor?.rio)
        sinNoPudoUbicar(e)
        // a 2 km de Cacao es de tu tramo: sube la zona y no hay chip de otra estacion
        val enCacao = mismoNivel(Nivel.AVISO, caso("Cajamarca", EN_CACAO, enCalma()))
        assertNull(enCacao.otraEstacion)
        assertEquals("Río Huayllabamba: aviso hidrológico amarillo de SENAMHI N.º 1949, en Cacao, a 2,3 km.", enCacao.frase)
    }

    @Test
    fun un_aviso_de_otro_tramo_no_hace_tu_rio_a_un_trazo_sin_estaciones() {
        // el Chonta pasa a 5 km de Cajamarca sin estaciones de ANA ni de SENAMHI; con un aviso cuya estacion (Cacao) queda a
        // 151 km no es tu rio: el chip de otra estacion no lo nombra (zonaAhora.js traCerca)
        val e = mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, enCalma(), senales(mapOf("chonta" to listOf(A1949)))))
        assertNull(e.otraEstacion)
        sinNoPudoUbicar(e)
    }

    @Test
    fun antes_de_su_inicio_el_1949_se_anuncia_solo_en_su_tramo() {
        // el 1949 rige desde el 22 dic a las 06:00
        val antes = Tiempo.parsearMs("2026-12-22T05:00:00-05:00")!!
        val e = mismoNivel(Nivel.NORMAL, caso("Cajamarca", EN_CACAO, enCalma(antes), ahora = antes))
        assertEquals("Aviso hidrológico amarillo de SENAMHI para el río Huayllabamba desde las 06:00", e.proximoHidro)
        assertEquals(A1949.url, e.urlProximoHidro)
        // en Cajamarca, a 151 km de su estacion, no se anuncia
        assertNull(mismoNivel(Nivel.NORMAL, caso("Cajamarca", CAJAMARCA, enCalma(antes), ahora = antes)).proximoHidro)
    }

    @Test
    fun la_tabla_real_ubica_por_codigo_sin_depender_del_titulo() {
        // un titulo sin estacion: solo el ce lo ubica (Requena, por su codigo 250101)
        val sinTitulo = AvisosReales.aviso(1924).copy(titulo = "AVISO HIDROLÓGICO")
        val senal = senales(mapOf("ucayali" to listOf(sinTitulo)))
        val e = mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, requenaTranquila(), senal))
        assertEquals("Río Ucayali: aviso hidrológico amarillo de SENAMHI N.º 1924, en Requena, a 3,0 km.", e.frase)
        // sin la tabla (caida) y sin nombre que buscar en ANA: no se puede ubicar
        val caida = mismoNivel(Nivel.AVISO, caso("Loreto", REQUENA, requenaTranquila(), senal, Tabla.CAIDA))
        assertEquals("Río Ucayali: aviso hidrológico amarillo de SENAMHI N.º 1924; SIFEC no pudo ubicar su estación.", caida.frase)
        // la frase ya lo dice (sin estacion que nombrar): sin chip
        assertNull(caida.hidroTuRio)
    }

    /** El resumen del servidor al dia, del mismo nivel que la zona, que habla de los avisos por lluvias (no del rio). */
    private fun titularDeLluvias(nivel: String, ahora: Long = AHORA) = TitularZona(
        departamento = "Loreto", nivel = nivel, titular_corto = "Atentos en Loreto: aviso amarillo de SENAMHI por lluvias en parte del departamento.",
        generado_en = isoPeru(ahora - 20 * 60_000L), revisado_en = isoPeru(ahora - 10 * 60_000L), origen = "reglas",
    )

    @Test
    fun con_el_resumen_hablando_de_las_lluvias_el_aviso_hidrologico_de_tu_rio_va_en_su_chip() {
        // zonaAhora.js, chip "hidro": un aviso oficial para tu rio nunca queda escondido detras de lo que dice el texto
        val c = caso("Loreto", REQUENA, requenaTranquila())
        val d0 = inicio(c)
        assertEquals(Nivel.AVISO, d0.nivel)
        val e = ArmadoInicio.armar(datosDe(c).copy(titular = bien(titularDeLluvias("aviso"), c.ahora)), c.ahora)
        assertTrue(e.titularUsable)
        // Requena queda a 3 km: sin su distancia (la web la dice a mas de 15 km)
        assertEquals(ChipRioZona("Aviso hidrológico amarillo de SENAMHI para el río Ucayali en Requena", Nivel.AVISO), e.hidroTuRio)
        // con la tabla caida y un titulo sin estacion, se dice que no se pudo ubicar
        val sinTitulo = AvisosReales.aviso(1924).copy(titulo = "AVISO HIDROLÓGICO")
        val caida = caso("Loreto", REQUENA, requenaTranquila(), senales(mapOf("ucayali" to listOf(sinTitulo))), Tabla.CAIDA)
        val ec = ArmadoInicio.armar(datosDe(caida).copy(titular = bien(titularDeLluvias("aviso"), caida.ahora)), caida.ahora)
        assertEquals(ChipRioZona("Aviso hidrológico amarillo de SENAMHI para el río Ucayali; SIFEC no pudo ubicar su estación", Nivel.AVISO), ec.hidroTuRio)
        // nunca sube nada: el nivel es el mismo con o sin el chip
        assertEquals(d0.nivel, e.nivel)
    }
}
