package pe.simpac.app

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.AjustesApp
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.FuenteTelefonos
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.cuenta.MensajesAjustes
import pe.simpac.app.ui.inicio.ResumenSifec
import pe.simpac.app.ui.mapa.EstacionEnHoja
import pe.simpac.app.ui.mapa.HojaRioDatos
import pe.simpac.app.ui.mapa.RioDibujo

/**
 * Las lecturas y alertas de ANA que llegaron por telefonos con la app lo dicen con las palabras de la web (lib/lenguaje.js,
 * lib/zonaRio.js, lib/nivel.js, lib/zonaAhora.js y map/layers/rios.js), nunca "(ANA)" a secas; las de ANA directo, como
 * siempre. Son las 15:00 del 22-12-2026 en Lima.
 */
class FuenteTelefonosTest {
    private val AHORA = Tiempo.parsearMs("2026-12-22T15:00:00-05:00")!!
    private val HOY = LocalDate.of(2026, 12, 22)
    private val TRES_H = 3 * 3_600_000L
    private val FUENTE = "ANA, desde teléfonos con la app SIFEC"
    private val SEGUN = "según lo que teléfonos con la app SIFEC leyeron de ANA"
    private val MARCA = " (dato de ANA confirmado por teléfonos con la app SIFEC)"

    private val DIRECTA = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-22", hora = "14:00",
        valor = 2.83, unidad = "m3/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal", lat = -7.165, lon = -78.4783,
    )
    private val TEL = DIRECTA.copy(origen = "comunidad")
    private val VIGILADO = RioVigiladoMapa(id = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estacion_ana = "Mashcón", rio_ana = "Mashcon")

    @Test
    fun solo_lo_que_confirmaron_telefonos_dice_que_llego_por_ellos() {
        assertEquals("comunidad", FuenteTelefonos.ORIGEN)
        assertEquals(FUENTE, FuenteTelefonos.FUENTE)
        assertEquals(SEGUN, FuenteTelefonos.segun(true))
        assertEquals("según ANA", FuenteTelefonos.segun(false))
        assertEquals(FUENTE, FuenteTelefonos.fuente(TEL))
        // sin la columna, con ella en null o con otro origen: ANA directo
        for (c in listOf(DIRECTA, DIRECTA.copy(origen = ""), DIRECTA.copy(origen = "ana"), null)) assertEquals("ANA", FuenteTelefonos.fuente(c))
        assertEquals(" (desde teléfonos con la app SIFEC)", FuenteTelefonos.entreParentesis(TEL))
        assertEquals("", FuenteTelefonos.entreParentesis(DIRECTA))
        // la fila del servidor: con la columna, sin ella (otra base) y en null
        val fila = """{"estacion":"Mashcón","rio":"Mashcon","valor":2.83"""
        assertEquals("comunidad", JsonSifec.decodeFromString(CaudalActual.serializer(), "$fila,\"origen\":\"comunidad\"}").origen)
        assertNull(JsonSifec.decodeFromString(CaudalActual.serializer(), "$fila,\"origen\":null}").origen)
        assertNull(JsonSifec.decodeFromString(CaudalActual.serializer(), "$fila}").origen)
        // la misma marca que pone el servidor en el detalle de la alerta (guardar.py DETALLE_COMUNIDAD)
        assertEquals(MARCA, Semaforo.DETALLE_TELEFONOS)
        // y la de una alerta que por ahora solo dice un telefono (guardar.py DETALLE_UN_TELEFONO)
        assertEquals(" (dato de ANA leído por un solo teléfono con la app SIFEC; falta que otro lo confirme)", Semaforo.DETALLE_UN_TELEFONO)
        for ((marca, llego) in listOf(Semaforo.DETALLE_TELEFONOS to true, Semaforo.DETALLE_UN_TELEFONO to true, "" to false))
            assertEquals(llego, FuenteTelefonos.es(alerta("caudal", "Mashcón (Mashcon)", "Caudal 15 m³/s, subiendo$marca")))
    }

    @Test
    fun la_medicion_de_una_estacion_dice_de_donde_llego() {
        assertEquals("hoy 14:00 ($FUENTE)", Cauces.lecturaRio(TEL, HOY))
        assertEquals("hoy 14:00 (ANA)", Cauces.lecturaRio(DIRECTA, HOY))
        assertEquals("hoy 14:00", Cauces.cuandoLectura(TEL, HOY))
        assertEquals("Río Mashcón - tranquilo 2,83 m³/s ($FUENTE, hoy 14:00)", Cauces.resumenEstacion("Río Mashcón", TEL, Cauces.textoRio(TEL), null, HOY))
        assertEquals("Río Mashcón - tranquilo 2,83 m³/s (ANA, hoy 14:00)", Cauces.resumenEstacion("Río Mashcón", DIRECTA, Cauces.textoRio(DIRECTA), null, HOY))
        assertEquals("Estación Mashcón ($FUENTE): en alerta", Rios.medicion("Mashcón", "En alerta", fuente = FuenteTelefonos.fuente(TEL)))
        // el rio de "Tu zona ahora", con la lectura de caudal_actual
        fun rio(c: CaudalActual) = Rios.resumir(Rios.deVigilado(VIGILADO, RioSenal("mashcon"), listOf(c)), "Río Mashcón", AHORA).medicion
        assertEquals("Estación Mashcón ($FUENTE): tranquila (2,83 m³/s)", rio(TEL))
        assertEquals("Estación Mashcón (ANA): tranquila (2,83 m³/s)", rio(DIRECTA))
    }

    @Test
    fun la_senal_del_rio_dice_quien_la_leyo_como_la_web() {
        // zonaRio.test.js "la lectura que mandaron teléfonos con la app SIFEC lo dice"
        fun corta(c: CaudalActual, ventana: Long = Cauces.MEDICION_VIEJA_MS): Pair<String, String> {
            val z = Cauces.estadoZona(c, ahoraMs = AHORA, ventanaMs = ventana)
            return z.senales.single().titulo to Cauces.notaVigilados(listOf("Río Mashcón" to z), AHORA).orEmpty()
        }
        val casos = listOf(
            Triple(19.0, "El río pasó su nivel de emergencia", "Río Mashcón: pasó su nivel de emergencia"),
            Triple(15.4, "El río pasó su nivel de alerta", "Río Mashcón: pasó su nivel de alerta"),
            Triple(12.0, "El río está cerca de su nivel de alerta", "Río Mashcón: cerca de su nivel de alerta"),
        )
        for ((valor, titulo, frase) in casos) {
            val (t, f) = corta(TEL.copy(valor = valor))
            assertEquals("$titulo ($FUENTE)", t)
            assertEquals("$frase ($FUENTE).", f)
            assertTrue(Cauces.estadoZona(TEL.copy(valor = valor), ahoraMs = AHORA).senales.single().telefonos)
            val (td, fd) = corta(DIRECTA.copy(valor = valor))
            assertEquals(if (valor == 12.0) titulo else "$titulo (ANA)", td)
            assertEquals("$frase (ANA).", fd)
            assertFalse(Cauces.estadoZona(DIRECTA.copy(valor = valor), ahoraMs = AHORA).senales.single().telefonos)
        }
        // una vieja: de cuando es y de donde llego
        val vieja = TEL.copy(valor = 15.4, hora = "08:00")
        val z = Cauces.estadoZona(vieja, ahoraMs = AHORA, ventanaMs = TRES_H)
        assertEquals(NivelZona.ALERTA, z.nivel)
        assertEquals("Su última medición de ANA (08:00, desde teléfonos con la app SIFEC) marcaba 15,4 m³/s; su nivel de alerta es 14 m³/s.", z.senales.single().texto)
        assertEquals(
            "Río Mashcón: pasó su nivel de alerta en su última medición de ANA (08:00), desde teléfonos con la app SIFEC.", corta(vieja, TRES_H).second,
        )
    }

    @Test
    fun la_hoja_del_rio_dice_de_donde_llego_la_peor_medicion() {
        fun hoja(c: CaudalActual): String {
            val r = RioDibujo(
                rioAna = "mashcon", nombre = "Río Mashcón", departamento = "Cajamarca", estado = Cauces.estadoRio(listOf(c), ahoraMs = AHORA),
                lecturas = listOf(c), lejos = emptyList(), medio = emptyList(), grueso = emptyList(), caja = Caja(-79.0, -8.0, -78.0, -7.0),
                fuente = null, fuenteUrl = null, licencia = null, km = null,
            )
            return HojaRioDatos.textoPeor(EstacionEnHoja(c, null, null), r, AHORA)
        }
        val alerta = TEL.copy(valor = 15.4)
        assertEquals("En Mashcón el río Mashcón está en alerta ($FUENTE). El color del trazo es el de esa estación.", hoja(alerta))
        assertEquals("En Mashcón el río Mashcón está en alerta (ANA). El color del trazo es el de esa estación.", hoja(alerta.copy(origen = null)))
        val vieja = hoja(alerta.copy(fecha = "2026-12-20"))
        assertTrue(vieja, vieja.contains("estaba en alerta en su última medición de ANA (20 dic, 14:00, desde teléfonos con la app SIFEC)."))
    }

    private fun alerta(tipo: String, referencia: String, detalle: String, enCapital: Boolean? = null) = AlertaActual(
        tipo = tipo, referencia = referencia, zona = "Ucayali", nivel = "alerta", detalle = detalle, ts = "2026-12-22T19:00:00Z",
        lat = -10.7327, lon = -73.7564, en_capital = enCapital,
    )

    @Test
    fun las_alertas_de_rios_dicen_quien_leyo_la_lectura_como_la_web() {
        // nivel.test.js "ríos de ANA que mandaron teléfonos con la app SIFEC: se dice quién leyó la lectura"
        val atalaya = alerta("caudal", "Atalaya (Ucayali)", "Caudal 9800 m³/s, sobre su nivel de alerta (9500 m³/s)", enCapital = false)
        val tel = atalaya.copy(detalle = atalaya.detalle + MARCA)
        val otro = tel.copy(referencia = "Puerto Breu (Yurúa)")
        val uno = Alertas.describir(listOf(tel), "Ucayali").orEmpty()
        assertTrue(uno, Regex("^río Ucayali en alerta en Atalaya, a \\d+ km de Pucallpa, $SEGUN$").matches(uno))
        assertEquals("2 ríos en alerta en otras partes de Ucayali, $SEGUN", Alertas.describir(listOf(tel, otro), "Ucayali"))
        // uno de los dos llego por telefonos: en la duda, no se dice que SIFEC los leyo de ANA
        assertEquals("2 ríos en alerta en otras partes de Ucayali, $SEGUN", Alertas.describir(listOf(atalaya, otro), "Ucayali"))
        assertEquals("1 río en alerta $SEGUN", Alertas.describir(listOf(tel.copy(en_capital = true)), "Ucayali"))
        // los muy bajos
        val bajo = alerta("nivel_bajo", "Borja (Marañón)", "Nivel 163,8, bajo su nivel de alerta")
        assertEquals("2 ríos muy bajos $SEGUN", Alertas.describir(listOf(bajo.copy(detalle = bajo.detalle + MARCA), bajo.copy(referencia = "Lagunas (Huallaga)")), "Ucayali"))
        // ANA directo, como siempre
        assertTrue(Alertas.describir(listOf(atalaya), "Ucayali").orEmpty().startsWith("río Ucayali en alerta según ANA en Atalaya, a "))
        assertEquals("1 río muy bajo según ANA", Alertas.describir(listOf(bajo), "Ucayali"))
        // la tarjeta de Alertas: su fuente, y el tipo sin "(ANA)" a secas
        assertEquals(FUENTE, Alertas.fuenteTexto(tel))
        assertEquals("Río sobre su nivel", Alertas.tipoTexto(tel))
        assertEquals("Río muy bajo", Alertas.tipoTexto(bajo.copy(detalle = bajo.detalle + MARCA)))
        assertEquals("ANA", Alertas.fuenteTexto(atalaya))
        assertEquals("Río sobre su nivel (ANA)", Alertas.tipoTexto(atalaya))
    }

    // ---- la zona con los telefonos detenidos o al dia ----

    private fun latido(servicio: String, ts: String = "2026-12-22T14:50:00-05:00", resumen: String = """{"fallas":[]}""") =
        Latido(servicio, ts, JsonSifec.parseToJsonElement(resumen))

    private fun zona(c: CaudalActual, vararg mas: Latido) = Semaforo.zona(
        EntradaZona(
            "Cajamarca", Coord(-7.1617, -78.5127), emptyList(), listOf(c), listOf(VIGILADO), listOf(RioSenal("mashcon")), emptyList(), emptyList(), emptyList(),
            listOf(latido("avisos"), latido("ingesta", resumen = """{"fallas":["ana:2026-12-22"]}"""), latido("rios")) + mas, ahoraMs = AHORA,
        ),
    )

    @Test
    fun sin_telefonos_que_confirmen_la_zona_lo_dice_sin_culpar_a_sifec() {
        // zonaAhora.test.js "el relevo comunitario detenido". Lo ultimo que llego de ANA, a las 10:40; desde entonces nadie
        val c = TEL.copy(hora = "10:00", ts_captura = "2026-12-22T15:40:00Z")
        val detenido = latido("ana", "2026-12-22T14:50:00-05:00", """{"fallas":[],"caudal":120,"fuente":"comunidad","al_dia_en":"2026-12-22T10:40:00-05:00"}""")
        fun tarea(sin: Boolean) = latido("ana_comunidad", resumen = """{"fallas":[],"sin_telefonos":$sin}""")
        val z = zona(c, detenido, tarea(true))
        assertTrue(z.sifecDetenido && z.sinTelefonos)
        assertEquals(Nivel.SIN_DATO, z.nivel)
        assertEquals("En Cajamarca: ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 10:40.", Semaforo.fraseZona(z))
        assertEquals("ningún teléfono confirma los caudales de ANA desde las 10:40", Semaforo.motivoSinDato(z))
        // detenido por otra causa: la falla es de SIFEC
        for (otra in listOf(arrayOf(detenido), arrayOf(detenido, tarea(false)))) {
            val zo = zona(c, *otra)
            assertTrue(zo.sifecDetenido)
            assertFalse(zo.sinTelefonos)
            assertEquals("En Cajamarca: SIFEC no actualiza los ríos de ANA desde las 10:40.", Semaforo.fraseZona(zo))
        }
    }

    @Test
    fun con_los_telefonos_al_dia_la_zona_es_la_de_siempre() {
        val alDia = latido("ana", resumen = """{"fallas":[],"caudal":138,"fuente":"comunidad","al_dia_en":"2026-12-22T14:40:00-05:00"}""")
        val z = zona(TEL, alDia, latido("ana_comunidad", resumen = """{"fallas":[],"sin_telefonos":false}"""))
        assertFalse(z.sifecDetenido || z.sinTelefonos || z.anaAtrasada)
        assertEquals(Nivel.NORMAL, z.nivel)
        // un rio en alerta: la frase dice quien lo leyo
        val fuerte = zona(TEL.copy(valor = 15.4, estado = "alerta"), alDia)
        assertEquals(Nivel.ALERTA, fuerte.nivel)
        val frase = fuerte.causasVigilados.single().frase.orEmpty()
        assertTrue(frase, frase.contains("pasó su nivel de alerta ($FUENTE)"))
    }

    @Test
    fun el_resumen_no_repite_una_oracion_porque_cambie_como_nombra_a_los_telefonos() {
        // lenguaje.js: la misma oracion con la fuente larga, la corta, entre parentesis o sin ella
        val visible = listOf("Cajamarca: 1 río en alerta.")
        for (fuente in listOf(" $SEGUN", ", $SEGUN", " según lo que teléfonos leyeron de ANA", " ($FUENTE)", " según ANA")) {
            assertNull(fuente, ResumenSifec.sinRepetir("En Cajamarca: 1 río en alerta$fuente.", visible))
        }
        assertEquals("En Cajamarca: 2 ríos en alerta $SEGUN.", ResumenSifec.sinRepetir("En Cajamarca: 2 ríos en alerta $SEGUN.", visible))
    }

    // ---- la opcion de Cuenta ----

    @Test
    fun la_opcion_de_cuenta_viene_encendida_y_dice_que_va_y_que_no() {
        assertTrue(AjustesApp().compartirAna)
        assertEquals("Compartir los caudales de ANA que lee tu teléfono", MensajesAjustes.ETIQUETA_COMPARTIR_ANA)
        assertEquals(
            "Cuando SIFEC no recibe los caudales de ANA, tu teléfono los lee de ANA y se los manda a SIFEC para que lleguen a todos. " +
                "Solo van los caudales del reporte nacional de ANA, nunca tu ubicación ni datos tuyos.",
            MensajesAjustes.DETALLE_COMPARTIR_ANA,
        )
        for (t in listOf(MensajesAjustes.ETIQUETA_COMPARTIR_ANA, MensajesAjustes.DETALLE_COMPARTIR_ANA)) {
            assertFalse(t, Regex("\\bIP\\b|servidor|relevo|base de datos|\\bRPC\\b|hash", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
    }
}
