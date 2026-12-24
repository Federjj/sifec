package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.RiosCercanosReales
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.io.IOException
import java.time.Instant

/**
 * El rio mas cercano de Inicio con filas reales de la base (RiosCercanosReales): el mas cercano entre el vigilado y todos
 * los trazos del pais, con los textos de la web (zonaAhora.js chipsDistancia, chipSinZonas y el de un trazo sin
 * estacion), sus zonas pedidas en un segundo paso (InicioViewModel.completarCon) y el chip de lo que marca la red
 * hidrometrica de SENAMHI (zonaAhora.js senamhiDelRio y marcaSenamhi), que nunca sube el nivel.
 */
class RiosCercanosTest {
    private val R = RiosCercanosReales
    private val AHORA = Tiempo.parsearMs("2026-12-23T10:00:00-05:00")!!
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))

    private fun <T> bien(x: T, en: Long = AHORA): Consulta<T> = Consulta.Bien(Resultado(x, en, false))

    /** Un dia sin alertas ni caudales, con los rios del pais y sus trazos reales (y el Mashcon con sus zonas). */
    private fun datos(depto: String, centro: Coord) = DatosInicio(
        departamento = depto, centro = centro, titular = bien(null), alertas = bien(emptyList()), caudales = bien(emptyList()),
        vigilados = bien(listOf(R.vigilado)), senalesVigilados = bien(listOf(RioSenal("mashcon"))), rios = bien(R.resumenes),
        senalesRios = bien(emptyList()), trazos = bien(R.trazos), zonasVigilado = bien(R.zonasVigilado), latidos = bien(emptyList()),
        hidroSenamhi = bien(emptyList()),
    )

    /** `d` con las zonas estimadas de `rio` ya llegadas (el segundo paso de InicioViewModel). */
    private fun conZonas(d: DatosInicio, rio: String) = d.copy(zonasCercano = bien(R.zonasCauce(rio)), idZonasCercano = rio)

    private fun textos(e: EstadoInicio) = e.distancias.map { it.texto }

    @Test
    fun en_lima_el_rimac_con_su_trazo_y_despues_su_zona_estimada() {
        val d = datos("Lima", R.LIMA)
        val primero = ArmadoInicio.armar(d, AHORA)
        // Lima no tiene rio vigilado: el mas cercano es el Rimac, a 817 m del centro de Lima, con su trazo de ANA. Sus
        // zonas aun no llegan: nada de la zona (ni "no tiene mapa")
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(primero))
        assertEquals("rimac", primero.rioCercano?.id)
        assertTrue(primero.rioCercano!!.trazado)
        assertEquals("Distancias desde el centro de Lima.", primero.origenDistancias)
        // los trazos a 30 km o menos, del mas cercano al mas lejano, con sus metros (el Chancay de Huaral queda a 53 km)
        assertEquals(listOf("rimac", "chillon", "lurin"), primero.riosCerca.map { it.id })
        assertEquals(817.0, primero.riosCerca[0].metros, 2.0)
        assertEquals(12_075.0, primero.riosCerca[1].metros, 10.0)
        assertEquals(25_212.0, primero.riosCerca[2].metros, 10.0)
        // el segundo paso pide las del Rimac
        assertEquals("rimac", ArmadoInicio.zonasPorPedir(d, primero, AHORA))
        // con sus zonas (bajo_2m a 712 m y bajo_3m a 684 m): a cuanto queda la mas cercana, sin color
        val conZona = ArmadoInicio.armar(conZonas(d, "rimac"), AHORA)
        assertEquals(
            listOf("A 820 m del río Rímac (trazo de ANA)", "A 680 m de la zona que podría inundarse (estimación SIFEC con el relieve)"),
            textos(conZona),
        )
        assertTrue(conZona.distancias.none { it.punteado || it.nivel != null || it.dentro })
        assertTrue(conZona.notasDistancias.isEmpty())
        // ya llegaron: no se vuelven a pedir hasta que tengan una hora
        assertNull(ArmadoInicio.zonasPorPedir(conZonas(d, "rimac"), conZona, AHORA + 59 * 60_000L))
        assertEquals("rimac", ArmadoInicio.zonasPorPedir(conZonas(d, "rimac"), conZona, AHORA + ArmadoInicio.ZONAS_VIGENTES_MS))
    }

    @Test
    fun sin_rio_resumen_el_rio_se_nombra_con_la_fila_de_su_trazo_y_nunca_con_su_clave() {
        // la consulta liviana de los rios (rio_resumen) agoto su tiempo sin copia y la descarga de los trazos llego: el
        // nombre viene con el trazo (la misma fila de rio_cauce_mapa, como fila.nombre en la web), no "del rimac"
        val sinResumen = datos("Lima", R.LIMA).copy(rios = Consulta.Fallo(SIN_RED))
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(ArmadoInicio.armar(sinResumen, AHORA)))
        assertEquals("Río Rímac", ArmadoInicio.armar(sinResumen, AHORA).rioCercano?.nombre)
        val ayacucho = datos("Ayacucho", R.AYACUCHO).copy(rios = Consulta.Fallo(SIN_RED))
        assertEquals(listOf("El río con trazo más cercano está a 37 km (Mantaro)"), textos(ArmadoInicio.armar(ayacucho, AHORA)))
        // una fila sin nombre ni rio: "del río", nunca la clave
        val sinNombre = sinResumen.copy(trazos = bien(R.trazos.mapValues { it.value.copy(nombre = null) }))
        assertEquals(listOf("A 820 m del río (trazo de ANA)"), textos(ArmadoInicio.armar(sinNombre, AHORA)))
    }

    @Test
    fun en_piura_el_rio_piura_y_su_zona_estimada() {
        val e = ArmadoInicio.armar(conZonas(datos("Piura", R.PIURA), "piura"), AHORA)
        assertEquals(
            listOf("A 990 m del río Piura (trazo de ANA)", "A 940 m de la zona que podría inundarse (estimación SIFEC con el relieve)"),
            textos(e),
        )
        // el Chira queda a 34 km: no entra en la lista
        assertEquals(listOf("piura"), e.riosCerca.map { it.id })
        assertEquals("Distancias desde el centro de Piura.", e.origenDistancias)
    }

    @Test
    fun en_huancavelica_el_ichu_no_tiene_estacion_y_se_dice_en_vez_del_mapa_de_zonas() {
        val d = datos("Huancavelica", R.HUANCAVELICA)
        val sinZonas = ArmadoInicio.armar(d, AHORA)
        // el Ichu no tiene estaciones de ANA ni de SENAMHI ni lecturas: se nombra con su distancia, sin "trazo de ANA", y
        // un chip punteado dice que no tiene estacion
        val noTiene = "El río Ichu no tiene estación de medición de ANA ni de SENAMHI"
        assertEquals(listOf("A 150 m del río Ichu", noTiene), textos(sinZonas))
        assertEquals(listOf(false, true), sinZonas.distancias.map { it.punteado })
        assertTrue(sinZonas.rioCercano!!.soloTrazo)
        assertEquals(listOf("ichu", "mantaro"), sinZonas.riosCerca.map { it.id })
        assertEquals(listOf(true, false), sinZonas.riosCerca.map { it.soloTrazo })
        // sus zonas estimadas si cubren el lugar (la bajo_2m queda a 82 m)
        val conZona = ArmadoInicio.armar(conZonas(d, "ichu"), AHORA)
        assertEquals(
            listOf("A 150 m del río Ichu", "A 80 m de la zona que podría inundarse (estimación SIFEC con el relieve)", noTiene),
            textos(conZona),
        )
        // un rio sin zonas en la base (la respuesta vacia): tampoco se dice que no tiene mapa
        val vacias = ArmadoInicio.armar(d.copy(zonasCercano = bien(emptyList()), idZonasCercano = "ichu"), AHORA)
        assertEquals(listOf("A 150 m del río Ichu", noTiene), textos(vacias))
        // con una estacion de SENAMHI en su trazo (un codigo de prueba) ya no es solo un trazo: la distancia dice "(trazo de
        // ANA)" y sin mapa de zonas se dice que la franja es referencial
        val conEstacion = d.copy(trazos = bien(R.trazos + ("ichu" to R.trazos.getValue("ichu").copy(senamhi = listOf("000000")))))
        assertEquals(
            listOf("A 150 m del río Ichu (trazo de ANA)", DistanciasRio.SIN_ZONAS_TRAZO),
            textos(ArmadoInicio.armar(conEstacion.copy(zonasCercano = bien(emptyList()), idZonasCercano = "ichu"), AHORA)),
        )
        // las estaciones de SENAMHI de los trazos sin leer: no se sabe si tiene, no se afirma que no tiene
        val sinLeer = d.copy(trazos = bien(R.trazos.mapValues { it.value.copy(senamhi = null) }))
        assertEquals(listOf("A 150 m del río Ichu (trazo de ANA)"), textos(ArmadoInicio.armar(sinLeer, AHORA)))
    }

    @Test
    fun en_ayacucho_sin_rio_a_30_km_solo_se_dice_cual_es_el_mas_cercano() {
        val d = datos("Ayacucho", R.AYACUCHO)
        val e = ArmadoInicio.armar(d, AHORA)
        assertEquals(listOf("El río con trazo más cercano está a 37 km (Mantaro)"), textos(e))
        assertTrue(e.riosCerca.isEmpty())
        // lejos no se piden sus zonas
        assertNull(ArmadoInicio.zonasPorPedir(d, e, AHORA))
    }

    @Test
    fun en_cajamarca_el_mashcon_vigilado_y_los_trazos_de_alrededor() {
        val e = ArmadoInicio.armar(datos("Cajamarca", R.CAJAMARCA), AHORA)
        // el Mashcon (vigilado) queda a 2,0 km y la zona mas cercana de su mapa (la del estudio INDECI-PNUD de 2005) a 1,1 km
        assertEquals(listOf("A 2,0 km del río Mashcón", "A 1,1 km de la zona que podría inundarse"), textos(e))
        assertEquals("mashcon", e.rioCercano?.id)
        assertFalse(e.rioCercano!!.trazado)
        assertEquals(2_026.0, e.rioCercano!!.metros, 5.0)
        // los trazos del pais a 30 km o menos (el Ochape, de La Libertad, queda a 33 km), para el medidor
        assertEquals(listOf("chonta", "cajamarca", "chilete", "namora"), e.riosCerca.map { it.id })
        assertEquals(listOf(5_052.0, 12_555.0, 13_368.0, 21_093.0), e.riosCerca.map { Math.round(it.metros).toDouble() })
        assertEquals(listOf(true, false, false, false), e.riosCerca.map { it.soloTrazo })
        assertTrue(e.riosCerca.all { it.trazado })
        // el Mashcon trae sus zonas con la carga: no hay segundo paso
        assertNull(ArmadoInicio.zonasPorPedir(datos("Cajamarca", R.CAJAMARCA), e, AHORA))
    }

    @Test
    fun las_zonas_que_no_se_pudieron_consultar_se_dicen_con_la_nota_de_la_web() {
        val fallo = datos("Lima", R.LIMA).copy(zonasCercano = Consulta.Fallo(SIN_RED), idZonasCercano = "rimac")
        val e = ArmadoInicio.armar(fallo, AHORA)
        // solo la distancia (no es "este río no tiene mapa") y la nota bajo los chips
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(e))
        assertEquals(listOf("No se pudo consultar la zona que podría inundarse del río Rímac."), e.notasDistancias)
        // las del vigilado no: la web no tiene nota para ellas (useZonaAhora.js deja zonasVigilado en null y zonasFallaron
        // es solo de los trazos, zonaAhora.js zonasCauce): solo la distancia, sin decir que no tiene mapa
        val vigilado = ArmadoInicio.armar(datos("Cajamarca", R.CAJAMARCA).copy(zonasVigilado = Consulta.Fallo(SIN_RED)), AHORA)
        assertEquals(listOf("A 2,0 km del río Mashcón"), textos(vigilado))
        assertTrue(vigilado.notasDistancias.isEmpty())
        assertTrue(vigilado.avisos.none { it.contains("mapa de la zona") })
        // lejos del rio no hay nota: no se iba a decir nada de su zona
        val lejos = ArmadoInicio.armar(datos("Ayacucho", R.AYACUCHO).copy(zonasCercano = Consulta.Fallo(SIN_RED), idZonasCercano = "mantaro"), AHORA)
        assertTrue(lejos.notasDistancias.isEmpty())
        // sin los trazos de los rios ni medidor, falta la distancia: se dice (zonaAhora.js, "cauces" en error), con la fecha
        // de ANA del pais leida (sin ella los rios de ANA quedan sin leer y la frase ya dice la falla)
        val sinTrazos = ArmadoInicio.armar(datos("Lima", R.LIMA).copy(trazos = Consulta.Fallo(SIN_RED), ultimaPais = bien(null)), AHORA)
        assertTrue(sinTrazos.distancias.isEmpty())
        assertEquals(listOf("No se pudo consultar los ríos cercanos: falta la distancia al río y su medidor. Revisa tu conexión."), sinTrazos.notasDistancias)
        // mientras llegan, no
        assertTrue(ArmadoInicio.armar(datos("Lima", R.LIMA).copy(trazos = Consulta.NoPedida, trazosPendientes = true), AHORA).notasDistancias.isEmpty())
    }

    @Test
    fun con_la_frase_de_la_zona_ya_en_falla_las_notas_no_la_repiten() {
        // primera apertura con la red lenta y sin copias: caudal_actual y los trazos agotan su tiempo, el resumen y las
        // alertas llegan. La frase ya dice que no se pudieron leer los rios de ANA (zonaAhora.js: titular con origen
        // "error"): ni la nota de los rios cercanos ni la de la medicion, como la web
        val fallan = datos("Lima", R.LIMA).copy(caudales = Consulta.Fallo(SIN_RED), trazos = Consulta.Fallo(SIN_RED), ultimaPais = bien(null))
        val e = ArmadoInicio.armar(fallan, AHORA)
        assertTrue(e.frase.orEmpty().contains("No se pudieron leer los ríos de ANA de Lima"))
        assertTrue(e.notasDistancias.isEmpty())
        // con una alerta oficial en la zona la frase habla de ella: la falla de los rios cercanos si va en su nota
        val alerta = AlertaActual(tipo = "aviso", referencia = "529", zona = "Lima", nivel = "alerta", ts = "2026-12-23T14:00:00Z", hasta = "2026-12-24T14:00:00Z")
        val conAlerta = ArmadoInicio.armar(fallan.copy(alertas = bien(listOf(alerta))), AHORA)
        assertEquals(listOf("No se pudo consultar los ríos cercanos: falta la distancia al río y su medidor. Revisa tu conexión."), conAlerta.notasDistancias)
    }

    @Test
    fun las_zonas_en_camino_o_de_otro_rio_no_dicen_nada() {
        val d = datos("Lima", R.LIMA)
        // en camino: solo la distancia
        val enCamino = d.copy(idZonasCercano = "rimac", zonasCercanoPendiente = true)
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(ArmadoInicio.armar(enCamino, AHORA)))
        assertNull(ArmadoInicio.zonasPorPedir(enCamino, ArmadoInicio.armar(enCamino, AHORA), AHORA))
        // las de otro rio (las de la zona anterior): no se usan y se piden las del Rimac
        val deOtro = conZonas(d, "piura")
        val e = ArmadoInicio.armar(deOtro, AHORA)
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(e))
        assertTrue(e.notasDistancias.isEmpty())
        assertEquals("rimac", ArmadoInicio.zonasPorPedir(deOtro, e, AHORA))
        // las que fallaron se vuelven a pedir en la carga siguiente
        val fallo = d.copy(zonasCercano = Consulta.Fallo(SIN_RED), idZonasCercano = "rimac")
        assertEquals("rimac", ArmadoInicio.zonasPorPedir(fallo, ArmadoInicio.armar(fallo, AHORA), AHORA))
    }

    @Test
    fun las_zonas_se_piden_cuando_los_trazos_dicen_cual_es_el_rio_y_se_aplican_al_llegar() = runBlocking {
        // lo publicado aun sin los trazos: no se sabe cual es el rio cercano
        val publicado = datos("Lima", R.LIMA).copy(trazos = Consulta.NoPedida, trazosPendientes = true)
        val trazos = CompletableDeferred<Consulta<Map<String, TrazoRio>>>()
        val zonas = CompletableDeferred<Consulta<List<RioCauceZonaMapa>>>()
        val pedidas = mutableListOf<String>()
        val aplicados = Channel<DatosInicio>(Channel.UNLIMITED)
        val trabajo = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(
                publicado, trazos, null, null, null,
                pedirZonas = { d ->
                    ArmadoInicio.zonasPorPedir(d, ArmadoInicio.armar(d, AHORA), AHORA)?.let { pedidas += it; InicioViewModel.ZonasEnCamino(it, zonas) }
                },
            ) { aplicados.send(it); true }
        }
        assertTrue(aplicados.isEmpty)
        // llegan los trazos: se aplican (la distancia, nada de la zona) y se piden las zonas del Rimac
        trazos.complete(bien(R.trazos))
        val conTrazos = withTimeout(5_000) { aplicados.receive() }
        assertFalse(conTrazos.trazosPendientes)
        assertEquals(listOf("A 820 m del río Rímac (trazo de ANA)"), textos(ArmadoInicio.armar(conTrazos, AHORA)))
        assertEquals(listOf("rimac"), pedidas)
        assertTrue(aplicados.isEmpty)
        // llegan las zonas: se aplican una vez, y no se vuelven a pedir
        zonas.complete(bien(R.zonasCauce("rimac")))
        val conZona = withTimeout(5_000) { aplicados.receive() }
        assertFalse(conZona.zonasCercanoPendiente)
        assertEquals("rimac", conZona.idZonasCercano)
        assertEquals(
            listOf("A 820 m del río Rímac (trazo de ANA)", "A 680 m de la zona que podría inundarse (estimación SIFEC con el relieve)"),
            textos(ArmadoInicio.armar(conZona, AHORA)),
        )
        withTimeout(5_000) { trabajo.join() }
        assertTrue(aplicados.isEmpty)
        assertEquals(listOf("rimac"), pedidas)
    }

    @Test
    fun las_zonas_que_llegan_cuando_la_pantalla_ya_es_otra_se_descartan() = runBlocking {
        val d = datos("Lima", R.LIMA)
        val trazos = CompletableDeferred(d.trazos)
        // otra carga (u otra zona) reemplazo lo publicado mientras las zonas venian: aplicar no sigue y completar termina
        // ahi, aunque la lectura de ANA siga en camino (sin ese corte la seguiria esperando y no terminaria)
        val vieja = CompletableDeferred<Consulta<List<RioCauceZonaMapa>>>()
        val anaQueNoLlega = CompletableDeferred<CaudalesAna?>()
        val intentos = mutableListOf<DatosInicio>()
        val corta = launch(start = CoroutineStart.UNDISPATCHED) {
            InicioViewModel.completarCon(d.copy(anaPendiente = true), trazos, null, anaQueNoLlega, null, InicioViewModel.ZonasEnCamino("rimac", vieja)) {
                intentos += it; false
            }
        }
        assertTrue(intentos.isEmpty())
        vieja.complete(bien(R.zonasCauce("rimac")))
        withTimeout(5_000) { corta.join() }
        assertEquals(1, intentos.size)
        assertFalse(intentos.single().zonasCercanoPendiente)
        assertTrue(intentos.single().anaPendiente)
        // las de otro rio que llegan tarde no entran en lo que espera las del rio de ahora
        val esperaPiura = InicioViewModel.conZonasPedidas(datos("Piura", R.PIURA), InicioViewModel.ZonasEnCamino("piura", CompletableDeferred()))
        assertTrue(esperaPiura.zonasCercanoPendiente)
        val tarde = InicioViewModel.conZonasLlegadas(esperaPiura, InicioViewModel.ZonasEnCamino("rimac", vieja))
        assertSame(esperaPiura, tarde)
        // al pedir las de otro rio, las anteriores dejan de valer; las del mismo rio se siguen viendo mientras llegan
        val conRimac = conZonas(d, "rimac")
        assertEquals(Consulta.NoPedida, InicioViewModel.conZonasPedidas(conRimac, InicioViewModel.ZonasEnCamino("piura", vieja)).zonasCercano)
        assertEquals(conRimac.zonasCercano, InicioViewModel.conZonasPedidas(conRimac, InicioViewModel.ZonasEnCamino("rimac", vieja)).zonasCercano)
        // si al volver a pedirlas fallan, se quedan las que se veian (sin la nota de que no se pudieron consultar)
        val otraVez = InicioViewModel.conZonasPedidas(conRimac, InicioViewModel.ZonasEnCamino("rimac", CompletableDeferred(Consulta.Fallo(SIN_RED))))
        val fallaron = InicioViewModel.conZonasLlegadas(otraVez, InicioViewModel.ZonasEnCamino("rimac", CompletableDeferred(Consulta.Fallo(SIN_RED))))
        assertFalse(fallaron.zonasCercanoPendiente)
        assertEquals(conRimac.zonasCercano, fallaron.zonasCercano)
        // sin nada que esperar, no queda pendiente
        assertFalse(InicioViewModel.conZonasLlegadas(d.copy(zonasCercanoPendiente = true), null).zonasCercanoPendiente)
    }

    @Test
    fun una_recarga_sigue_mostrando_las_zonas_que_se_veian_mientras_las_vuelve_a_pedir() {
        val publicado = conZonas(datos("Lima", R.LIMA), "rimac")
        val recarga = datos("Lima", R.LIMA)
        val mientras = InicioViewModel.conZonasPublicadas(recarga, publicado)
        assertEquals("rimac", mientras.idZonasCercano)
        assertEquals(ArmadoInicio.armar(publicado, AHORA).distancias, ArmadoInicio.armar(mientras, AHORA).distancias)
        // una que fallo no se arrastra; sin pantalla, tal cual
        assertSame(recarga, InicioViewModel.conZonasPublicadas(recarga, publicado.copy(zonasCercano = Consulta.Fallo(SIN_RED))))
        assertSame(recarga, InicioViewModel.conZonasPublicadas(recarga, null))
        // la copia del arranque de otra zona trae las de su rio: en Piura no se usan y se piden las del Piura
        val enPiura = InicioViewModel.conZonasPublicadas(datos("Piura", R.PIURA), publicado)
        val e = ArmadoInicio.armar(enPiura, AHORA)
        assertEquals(listOf("A 990 m del río Piura (trazo de ANA)"), textos(e))
        assertEquals("piura", ArmadoInicio.zonasPorPedir(enPiura, e, AHORA))
    }

    // ---- lo que marca la red hidrometrica de SENAMHI (zonaAhora.js senamhiDelRio y marcaSenamhi) ----

    /** Una lectura de hidro_senamhi_actual con las coordenadas reales de la estacion, una hora antes de AHORA. */
    private fun hidro(estacion: String, rio: String, lat: Double, lon: Double, nivel: String, hace: Long = 60 * 60_000L) = HidroSenamhiActual(
        codigo = estacion.take(6), estacion = estacion, rio = rio, departamento = "Cajamarca", lat = lat, lon = lon,
        fecha_hora = Instant.ofEpochMilli(AHORA - hace).toString(), valor = 1.2, unidad = "m", nivel_alerta = nivel, variable = "nivel",
    )

    private val HUALLAPE = hidro("HUALLAPE", "Chinchipe", -5.45077, -78.69579, "amarillo")
    private val MASHCON = hidro("MASHCÓN", "Mashcón", -7.165, -78.4783, "normal")

    private fun cajamarca(vararg red: HidroSenamhiActual) = datos("Cajamarca", R.CAJAMARCA).copy(hidroSenamhi = bien(red.toList()))

    @Test
    fun la_marca_de_senamhi_en_el_departamento_va_en_su_chip_sin_subir_el_nivel() {
        // el 22 dic SENAMHI marco en amarillo su estacion Huallape, del Chinchipe (a 190 km del centro de Cajamarca); la
        // del Mashcon, en normal
        val calma = ArmadoInicio.armar(cajamarca(HUALLAPE.copy(nivel_alerta = "normal"), MASHCON), AHORA)
        assertNull(calma.marcaSenamhi)
        val e = ArmadoInicio.armar(cajamarca(HUALLAPE, MASHCON), AHORA)
        assertEquals("SENAMHI marca en amarillo su estación Huallape, del río Chinchipe", e.marcaSenamhi)
        assertEquals(calma.nivel, e.nivel)
        // una lectura de hace mas de 3 h ya no cuenta (asi estaba a las 20:20 la de las 16:00 que se vio en el emulador)
        val vieja = HUALLAPE.copy(fecha_hora = Instant.ofEpochMilli(AHORA - 4 * 60 * 60_000L - 20 * 60_000L).toString())
        assertNull(ArmadoInicio.armar(cajamarca(vieja, MASHCON), AHORA).marcaSenamhi)
    }

    @Test
    fun lo_que_marca_senamhi_en_tu_rio_va_primero_aunque_el_resumen_diga_lo_del_departamento() {
        // si la estacion Mashcon de SENAMHI (a 4 km; ese dia estaba en normal) marcara amarillo: se dice la de tu rio, no la
        // del Chinchipe
        val tuRio = "SENAMHI marca en amarillo su estación Mashcón, del río Mashcón"
        val ambas = cajamarca(HUALLAPE, MASHCON.copy(nivel_alerta = "amarillo"))
        val e = ArmadoInicio.armar(ambas, AHORA)
        assertEquals(tuRio, e.marcaSenamhi)
        // aunque el resumen ya lo diga: la de tu rio se dice siempre (zonaAhora.js: solo la del departamento se calla). El
        // resumen es lo que se ve (fresco y con el nivel de la zona) y la estacion que mas marca en el departamento es la del
        // Mashcon (Huallape en normal): el resumen dice justo lo que se callaria si fuera la marca del departamento
        val soloTuRio = cajamarca(HUALLAPE.copy(nivel_alerta = "normal"), MASHCON.copy(nivel_alerta = "amarillo"))
        val nivel = ArmadoInicio.armar(soloTuRio, AHORA).nivel
        val titular = TitularZona(
            departamento = "Cajamarca", nivel = nivel.clave, revisado_en = "2026-12-23T14:30:00Z",
            titular_corto = "En Cajamarca: SENAMHI marca en amarillo su estación Mashcón, del río Mashcón",
        )
        val conResumen = ArmadoInicio.armar(soloTuRio.copy(titular = bien(titular)), AHORA)
        assertTrue(conResumen.titularUsable)
        assertEquals(tuRio, conResumen.marcaSenamhi)
        // (las formas con que se callaria la del departamento son las del Mashcon, y el resumen trae la larga)
        assertEquals(listOf(tuRio, "SENAMHI marca en amarillo el río Mashcón"), ArmadoInicio.formasMarca(soloTuRio.hidroSenamhi.dato, "Cajamarca", AHORA))
        // con otra estacion del rio que marca (derivada de la del Mashcon, a 1 km de ella), cuantas mas
        val otra = MASHCON.copy(codigo = "MASHC2", estacion = "MASHCÓN BAJO", lat = -7.17, lon = -78.47, nivel_alerta = "amarillo")
        val dos = cajamarca(MASHCON.copy(nivel_alerta = "amarillo"), otra)
        assertEquals("$tuRio (y 1 estación más del río)", ArmadoInicio.armar(dos, AHORA).marcaSenamhi)
        // nunca sube el nivel de la zona
        val calma = ArmadoInicio.armar(cajamarca(MASHCON), AHORA)
        assertEquals(calma.nivel, e.nivel)
        assertEquals(calma.nivel, ArmadoInicio.armar(cajamarca(MASHCON.copy(nivel_alerta = "rojo")), AHORA).nivel)
        assertTrue(calma.nivel != Nivel.ALERTA && calma.nivel != Nivel.EMERGENCIA)
    }
}
