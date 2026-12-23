package pe.simpac.app.ui.mapa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoVigente
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.NowcastMancha
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.EstadoCauceRio
import pe.simpac.app.dominio.EstadoRio
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.HidroVigente
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Nowcast
import pe.simpac.app.dominio.TonoZona

/**
 * La hoja abierta del mapa tras cada carga, refresco o rearmado (seleccionVigente): muestra la version de ahora de lo que
 * se toco, con su texto y la hora del estado nuevo, o se cierra si ya no esta. Antes quedaba con el texto del toque y la
 * hora nueva: una calma vieja con una hora reciente.
 */
class HojaVigenteTest {
    private fun cuadro(oeste: Double, sur: Double, este: Double, norte: Double) = Geometria.Poligonos(
        listOf(listOf(listOf(Coord(sur, oeste), Coord(sur, este), Coord(norte, este), Coord(norte, oeste), Coord(sur, oeste)))),
    )
    private val OESTE = cuadro(-77.1, -12.1, -77.05, -12.0)
    private val ESTE = cuadro(-77.05, -12.1, -77.0, -12.0)
    private val ENTERA = cuadro(-77.1, -12.1, -77.0, -12.0)
    private val CAJA = Caja(-77.1, -12.1, -77.0, -12.0)

    private fun estado(nivel: NivelZona, cauce: EstadoCauce = EstadoCauce.SD) =
        EstadoRio(null, null, EstadoZona(nivel, null, emptyList(), emptyList(), null), EstadoCauceRio(cauce, false, null))

    private fun zona(clave: String, geo: Geometria.Poligonos, tono: TonoZona, rio: String = "rimac") = ZonaDibujo(
        clave = clave, rioAna = rio, nombreRio = "Río Rímac", tipo = "estimada", subtipo = "bajo_2m", nivel = NivelZona.SIN_SENALES,
        poligonos = geo, caja = GeoJson.caja(geo)!!, areaKm2 = 1.0, nombre = null, texto = null, metodo = null, fuente = null,
        licencia = null, nota = null, atribucion = null, estadoZona = estado(NivelZona.SIN_SENALES).zona, estacion = null,
        esMashcon = false, tono = tono,
    )

    private fun rio(id: String, cauce: EstadoCauce) = RioDibujo(
        rioAna = id, nombre = id, departamento = "Lima", estado = estado(NivelZona.SIN_SENALES, cauce), lecturas = emptyList(),
        lejos = emptyList(), medio = emptyList(), grueso = emptyList(), caja = CAJA, fuente = null, fuenteUrl = null, licencia = null, km = null,
    )

    @Test
    fun la_zona_abierta_muestra_su_pedazo_de_ahora_o_se_cierra() {
        // se toco el pedazo este de la zona, en azul por la hidrometria de SENAMHI (la zona partida en dos)
        val tocada = Seleccion.Zona(zona("rimac-1#1", ESTE, TonoZona.SIN_SENALES), lat = -12.05, lon = -77.02)
        val antes = EstadoMapa(cargando = false, zonas = listOf(zona("rimac-1#0", OESTE, TonoZona.SIN_DATO), tocada.zona))
        assertEquals(tocada, seleccionVigente(tocada, antes))
        // la carga nueva la parte distinto: el pedazo que tiene el punto tocado, con su tono de ahora
        val partida = EstadoMapa(cargando = false, zonas = listOf(zona("rimac-1#0", ESTE, TonoZona.SIN_DATO), zona("rimac-1#1", OESTE, TonoZona.SIN_SENALES)))
        val v = seleccionVigente(tocada, partida) as Seleccion.Zona
        assertEquals("rimac-1#0", v.zona.clave)
        assertEquals(TonoZona.SIN_DATO, v.zona.tono)
        assertEquals(-12.05, v.lat!!, 0.0)
        // ya no se parte (la lectura de SENAMHI dejo de ser fresca): la zona entera, en gris
        val entera = EstadoMapa(cargando = false, zonas = listOf(zona("rimac-1", ENTERA, TonoZona.SIN_DATO)))
        assertEquals("rimac-1", (seleccionVigente(tocada, entera) as Seleccion.Zona).zona.clave)
        // el rio quedo lejos y sus zonas ya no estan: la hoja se cierra
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false, zonas = listOf(zona("chillon-1", ENTERA, TonoZona.SIN_DATO, rio = "chillon")))))
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false)))
        // sin el punto tocado, la misma clave
        val sinPunto = Seleccion.Zona(zona("rimac-1#1", ESTE, TonoZona.SIN_SENALES))
        assertEquals("rimac-1#1", (seleccionVigente(sinPunto, partida) as Seleccion.Zona).zona.clave)
    }

    @Test
    fun el_rio_la_estacion_el_mashcon_la_franja_y_los_avisos_se_ven_como_ahora() {
        val r = Seleccion.Rio(rio("rimac", EstadoCauce.NORMAL), -12.05, -77.02)
        val vr = seleccionVigente(r, EstadoMapa(cargando = false, rios = listOf(rio("rimac", EstadoCauce.SD)))) as Seleccion.Rio
        assertEquals(EstadoCauce.SD, vr.rio.estado.cauce.estado)
        assertEquals(-77.02, vr.lon!!, 0.0)   // con el punto tocado: la estacion mas cercana a el
        assertNull(seleccionVigente(r, EstadoMapa(cargando = false)))

        // la estacion de ANA: su disco de ahora (una medicion de mas de 30 h ya no es "Tranquilo")
        val c = CaudalActual(
            estacion = "Chosica", rio = "Rimac", departamento = "Lima", fecha = "2026-12-18", hora = "08:00", valor = 30.0,
            unidad = "m3/s", umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal", lat = -11.93, lon = -76.69,
        )
        fun estacion(estado: EstadoCauce, alDia: Boolean) = EstacionRioDibujo(c, Cauces.textoRio(c), estado, false, "Río Rímac", false, null, null, null, alDia)
        val e = Seleccion.EstacionRio(estacion(EstadoCauce.NORMAL, true))
        val ve = seleccionVigente(e, EstadoMapa(cargando = false, estacionesRio = listOf(estacion(EstadoCauce.SD, false)))) as Seleccion.EstacionRio
        assertEquals(EstadoCauce.SD, ve.estacion.estado)
        assertNull(seleccionVigente(e, EstadoMapa(cargando = false)))

        // el Mashcon
        fun mashcon(cauce: EstadoCauce) = MashconDibujo(
            RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón"), "Río Mashcón", emptyList(), emptyList(), null,
            estado(NivelZona.SIN_SENALES).zona, EstadoCauceRio(cauce, false, null), null, "colaboradores de OpenStreetMap (ODbL)",
        )
        val m = Seleccion.Mashcon(mashcon(EstadoCauce.NORMAL))
        val vm = seleccionVigente(m, EstadoMapa(cargando = false, mashcon = mashcon(EstadoCauce.SD))) as Seleccion.Mashcon
        assertEquals(EstadoCauce.SD, vm.mashcon.cauceEstado.estado)
        assertNull(seleccionVigente(m, EstadoMapa(cargando = false)))

        // la franja: la de ahora, o se cierra si el rio salio de alerta y emergencia
        val f = Seleccion.Franja(FranjaDibujo(rio("rimac", EstadoCauce.EMERGENCIA), 250, ENTERA, CAJA))
        val vf = seleccionVigente(f, EstadoMapa(cargando = false, franjas = listOf(FranjaDibujo(rio("rimac", EstadoCauce.ALERTA), 250, ENTERA, CAJA)))) as Seleccion.Franja
        assertEquals(EstadoCauce.ALERTA, vf.franja.rio.estado.cauce.estado)
        assertNull(seleccionVigente(f, EstadoMapa(cargando = false)))

        // los avisos de SENAMHI: los que siguen vigentes, como estan ahora; si terminaron todos, se cierra
        fun aviso(id: Long, enCurso: Boolean) = AvisoDibujo(AvisoVigente(id = id, numero = id.toInt(), nivel = 3, en_curso = enCurso), ENTERA, CAJA, null, null)
        val a = Seleccion.Avisos(listOf(aviso(1, false), aviso(2, false)))
        val va = seleccionVigente(a, EstadoMapa(cargando = false, avisos = listOf(aviso(2, true), aviso(3, false)))) as Seleccion.Avisos
        assertEquals(listOf(aviso(2, true)), va.avisos)
        assertNull(seleccionVigente(a, EstadoMapa(cargando = false, avisos = listOf(aviso(3, false)))))

        // lo que la carga del mapa no arma queda como se toco
        val s = Seleccion.Estacion(EstacionSenamhi(cod = "472AE494", nombre = "SANTA ROSA CHAPIMARCA"))
        assertSame(s, seleccionVigente(s, EstadoMapa(cargando = false)))
    }

    private fun mancha(nivel: Int, geo: Geometria.Poligonos, emision: String) =
        ManchaDibujo(nivel, NowcastMancha(horizonte_min = 30, nivel = nivel, emision = emision), geo, GeoJson.caja(geo)!!)

    private fun nowcast(horizonte: Int, estado: Nowcast.EstadoNota, vararg manchas: ManchaDibujo) =
        NowcastDibujo(horizonte, null, manchas.toList(), Nowcast.Nota(estado, "", ""), 0L)

    @Test
    fun la_mancha_del_nowcasting_abierta_es_la_de_la_emision_nueva_o_se_cierra() {
        // se toco una mancha de nivel 1 de la emision de las 14:00, a 30 min
        val tocada = Seleccion.ManchaNowcast(mancha(1, ENTERA, "2026-12-18T14:00:00-05:00"), 30, -12.05, -77.02)
        // la emision de las 14:10: en el punto tocado hay una de nivel 1 y otra de nivel 2; la hoja dice la de nivel 2
        // (antes quedaba la del toque, con su nivel y su hora, junto a la hora de lectura nueva)
        val n1 = mancha(1, ENTERA, "2026-12-18T14:10:00-05:00")
        val n2 = mancha(2, ESTE, "2026-12-18T14:10:00-05:00")
        val v = seleccionVigente(tocada, EstadoMapa(cargando = false, nowcast = nowcast(30, Nowcast.EstadoNota.FRESCO, n1, n2))) as Seleccion.ManchaNowcast
        assertEquals(n2, v.mancha)
        assertEquals(30, v.horizonte)
        assertEquals(-12.05, v.lat, 0.0)
        assertEquals(-77.02, v.lon, 0.0)
        // la mancha se movio y el punto quedo fuera: se cierra
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false, nowcast = nowcast(30, Nowcast.EstadoNota.FRESCO, mancha(2, OESTE, "2026-12-18T14:10:00-05:00")))))
        // otro horizonte, la emision vieja (ya no se dibuja) o sin nowcasting: se cierra
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false, nowcast = nowcast(60, Nowcast.EstadoNota.FRESCO, n2))))
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false, nowcast = nowcast(30, Nowcast.EstadoNota.VIEJO, n2))))
        assertNull(seleccionVigente(tocada, EstadoMapa(cargando = false)))
        // la misma mancha: la misma seleccion
        assertSame(tocada, seleccionVigente(tocada, EstadoMapa(cargando = false, nowcast = nowcast(30, Nowcast.EstadoNota.FRESCO, tocada.mancha))))
    }

    @Test
    fun el_boton_del_mashcon_abre_el_aviso_que_pinta_su_cauce() {
        val crecida = AvisoHidro(numero = 950, nivel = 2, sentido = "crecida", url = "https://www.senamhi.gob.pe/?p=aviso-hidrologico&a=950")
        val rojo = AvisoHidro(numero = 951, nivel = 4, url = "https://www.senamhi.gob.pe/?p=aviso-hidrologico&a=951")
        fun m(cauce: EstadoCauceRio, avisoHidro: AvisoHidro?, hidro: HidroVigente?) = MashconDibujo(
            RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón"), "Río Mashcón", emptyList(), emptyList(), null,
            EstadoZona(NivelZona.ATENTOS, null, emptyList(), emptyList(), avisoHidro, hidro), cauce, null, "colaboradores de OpenStreetMap (ODbL)",
        )
        // el rojo que no dice si es crecida o descenso pinta el cauce (como mucho en atento): el boton abre ese, no el amarillo
        // de crecida (antes abria el de crecida mientras la hoja hablaba del rojo)
        val pinta = m(EstadoCauceRio(EstadoCauce.ATENTO, true, "rojo", indeterminado = true, aviso = rojo), crecida, HidroVigente(rojo, NivelZona.ATENTOS, true))
        assertEquals(rojo.url, urlAvisoMashcon(pinta))
        // ANA esta igual o mas alta: el aviso no pinta el cauce; el que rige la zona y, sin el, el de crecida
        assertEquals(rojo.url, urlAvisoMashcon(m(EstadoCauceRio(EstadoCauce.ALERTA, false, null), crecida, HidroVigente(rojo, NivelZona.ATENTOS, true))))
        assertEquals(crecida.url, urlAvisoMashcon(m(EstadoCauceRio(EstadoCauce.ALERTA, false, null), crecida, null)))
        // sin aviso o sin un enlace https, no hay boton
        assertNull(urlAvisoMashcon(m(EstadoCauceRio(EstadoCauce.NORMAL, false, null), null, null)))
        assertNull(urlAvisoMashcon(m(EstadoCauceRio(EstadoCauce.ATENTO, true, "rojo", true, rojo.copy(url = "http://www.senamhi.gob.pe")), null, null)))
    }
}
