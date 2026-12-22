package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Nivel

/** La lista de alertas como la web (lib/alertas.js agruparAlertas, lib/nivel.js contar y nivelDeAlertas). */
class AlertasTest {
    private fun a(tipo: String, referencia: String, zona: String?, nivel: String, ts: String) =
        AlertaActual(tipo = tipo, referencia = referencia, zona = zona, nivel = nivel, ts = ts)

    // un aviso naranja de SENAMHI que cubre tres departamentos llega en tres filas de alerta_actual
    private val NARANJA_CAJ = a("aviso", "meteorologico-2026-412", "Cajamarca", "alerta", "2026-12-01T10:00:00Z")
    private val NARANJA_LL = a("aviso", "meteorologico-2026-412", "La Libertad", "alerta", "2026-12-01T10:05:00Z")
    private val NARANJA_PIU = a("aviso", "meteorologico-2026-412", "Piura", "alerta", "2026-12-01T09:55:00Z")
    private val AMARILLO_CAJ = a("aviso", "meteorologico-2026-413", "Cajamarca", "aviso", "2026-12-01T08:00:00Z")
    private val PICOTA = a("caudal", "Picota", "San Martín", "alerta", "2026-12-01T07:00:00Z")
    private val BORJA = a("nivel_bajo", "Borja", "Loreto", "emergencia", "2026-12-01T06:00:00Z")
    private val LLUVIA = a("lluvia", "Weberbauer", "Cajamarca", "emergencia", "2026-12-01T11:00:00Z")

    @Test
    fun un_aviso_de_varios_departamentos_es_una_tarjeta_con_todas_sus_zonas() {
        val grupos = Alertas.agrupar(listOf(NARANJA_CAJ, NARANJA_LL, NARANJA_PIU, AMARILLO_CAJ, PICOTA))
        assertEquals(3, grupos.size)
        val naranja = grupos.first()
        assertEquals(listOf("Cajamarca", "La Libertad", "Piura"), naranja.zonas)
        assertEquals("Cajamarca, La Libertad y Piura", naranja.zonasTexto)
        assertEquals("2026-12-01T10:05:00Z", naranja.alerta.ts)   // la hora mas reciente del grupo
        assertEquals(Nivel.ALERTA, naranja.nivel)
        assertTrue(naranja.oficial)
        // el mismo aviso con otro nivel es otra tarjeta (aviso:referencia:nivel)
        val subio = a("aviso", "meteorologico-2026-412", "Cajamarca", "emergencia", "2026-12-01T12:00:00Z")
        assertEquals(2, Alertas.agrupar(listOf(NARANJA_CAJ, subio)).size)
        // una estacion repetida en la misma zona se junta (aunque la zona venga escrita de otra forma); en otra zona no
        assertEquals(1, Alertas.agrupar(listOf(PICOTA, PICOTA.copy(zona = "SAN MARTIN", ts = "2026-12-01T08:00:00Z"))).size)
        assertEquals(2, Alertas.agrupar(listOf(PICOTA, PICOTA.copy(zona = "Huánuco"))).size)
    }

    @Test
    fun contar_cuenta_cada_aviso_una_vez_y_nunca_la_lluvia_medida() {
        val todas = listOf(NARANJA_CAJ, NARANJA_LL, NARANJA_PIU, AMARILLO_CAJ, PICOTA, BORJA, LLUVIA)
        assertEquals(4, Alertas.contar(todas))             // 2 avisos + Picota + Borja
        assertEquals(6, Alertas.cuantasOficiales(todas))   // filas: lo que mostraba la cabecera antes
        assertEquals(0, Alertas.contar(listOf(LLUVIA)))
        assertEquals(0, Alertas.contar(emptyList()))
    }

    @Test
    fun nivel_de_la_zona_por_sus_alertas() {
        assertEquals(Nivel.NORMAL, Alertas.nivelDeAlertas(emptyList()))
        assertEquals(Nivel.ALERTA, Alertas.nivelDeAlertas(listOf(AMARILLO_CAJ, NARANJA_CAJ)))
        // la lluvia medida y el rio muy bajo valen como mucho "aviso" aunque lleguen en emergencia (nivel.js nivelEfectivo)
        assertEquals(Nivel.AVISO, Alertas.nivelDeAlertas(listOf(LLUVIA)))
        assertEquals(Nivel.AVISO, Alertas.nivelDeAlertas(listOf(BORJA)))
        assertEquals(Nivel.AVISO, Alertas.nivelDe(BORJA))
        assertEquals(Nivel.EMERGENCIA, Alertas.nivelDeAlertas(listOf(BORJA, PICOTA.copy(nivel = "emergencia"))))
    }

    @Test
    fun mi_zona_compara_el_departamento_normalizado() {
        val lista = listOf(
            PICOTA,
            a("caudal", "Puerto Pizana", "SAN MARTIN", "alerta", "2026-12-01T07:00:00Z"),
            a("aviso", "x", "Lima Metropolitana", "aviso", "2026-12-01T07:00:00Z"),
            a("caudal", "Y", "Huancavelica", "alerta", "2026-12-01T07:00:00Z"),
        )
        assertEquals(listOf("Picota", "Puerto Pizana"), Alertas.deZona(lista, "San Martín").map { it.referencia })
        assertEquals(listOf("x"), Alertas.deZona(lista, "Lima").map { it.referencia })
        assertTrue(Alertas.deZona(lista, "Ica").isEmpty())   // "Ica" no es un pedazo de "Huancavelica"
        // la lista agrupada: una tarjeta entra si cualquiera de sus zonas es la mia
        assertEquals(listOf("meteorologico-2026-412"), Alertas.preparar(listOf(NARANJA_CAJ, NARANJA_LL, PICOTA, LLUVIA), "la libertad").map { it.alerta.referencia })
        // sin departamento: todas, en orden (emergencia > alerta > aviso; oficiales primero; la mas reciente primero)
        assertEquals(
            listOf("meteorologico-2026-412", "Picota", "Weberbauer"),
            Alertas.preparar(listOf(LLUVIA, PICOTA, NARANJA_CAJ, NARANJA_LL)).map { it.alerta.referencia },
        )
    }

    @Test
    fun contar_usa_la_clave_de_las_tarjetas() {
        // la misma estacion dos veces en su departamento (escrito de otra forma) es una tarjeta y cuenta una
        val repetida = PICOTA.copy(zona = "SAN MARTIN", ts = "2026-12-01T08:00:00Z")
        assertEquals(1, Alertas.contar(listOf(PICOTA, repetida)))
        assertEquals(Alertas.agrupar(listOf(PICOTA, repetida)).size, Alertas.contar(listOf(PICOTA, repetida)))
        // en otro departamento es otra tarjeta
        assertEquals(2, Alertas.contar(listOf(PICOTA, PICOTA.copy(zona = "Huánuco"))))
        // referencias que solo difieren en espacios: un aviso, una tarjeta
        val conEspacio = NARANJA_LL.copy(referencia = " meteorologico-2026-412 ")
        assertEquals(1, Alertas.contar(listOf(NARANJA_CAJ, conEspacio)))
        assertEquals(1, Alertas.agrupar(listOf(NARANJA_CAJ, conEspacio)).size)
        assertEquals(2, Alertas.contar(listOf(PICOTA, PICOTA.copy(referencia = "Picota "), NARANJA_CAJ)))
    }

    // aviso hidrologico de SENAMHI como lo guarda backend/ingesta/rios.py en alerta_actual (zona = depto de la estacion)
    private fun hidro(nivel: String, detalle: String?, enCapital: Boolean?, numero: Int = 1935) = AlertaActual(
        tipo = "aviso_hidro", referencia = "SENAMHI hidro N.º $numero", zona = "Huánuco", nivel = nivel, detalle = detalle,
        ts = "2026-12-18T20:00:00Z", en_capital = enCapital,
    )
    private val ROJO_PACHITEA = "SENAMHI emitió un aviso hidrológico rojo por crecida del río Pachitea (estación Puerto Inca). Vigente hasta el 19 dic."
    private val ROJO_SIN_SENTIDO = "SENAMHI emitió un aviso hidrológico rojo para el río Huallaga (estación Tingo María); no indica si es crecida o descenso."

    @Test
    fun un_aviso_hidrologico_lejos_de_la_ciudad_cuenta_como_aviso_para_el_departamento() {
        val lejos = hidro("emergencia", ROJO_PACHITEA, enCapital = false)
        // la tarjeta dice lo que publico SENAMHI; el semaforo del departamento, como el titular del backend (_llega_entero)
        assertEquals(Nivel.EMERGENCIA, Alertas.nivelDe(lejos))
        assertEquals(Nivel.AVISO, Alertas.nivelEnZona(lejos))
        assertEquals(Nivel.AVISO, Alertas.nivelDeAlertas(listOf(lejos)))
        // en la ciudad de referencia, o sin saberlo (filas de antes de en_capital), cuenta entero
        assertEquals(Nivel.EMERGENCIA, Alertas.nivelDeAlertas(listOf(hidro("emergencia", ROJO_PACHITEA, enCapital = true))))
        assertEquals(Nivel.EMERGENCIA, Alertas.nivelDeAlertas(listOf(hidro("emergencia", ROJO_PACHITEA, enCapital = null))))
        assertEquals(Nivel.ALERTA, Alertas.nivelDeAlertas(listOf(hidro("alerta", null, enCapital = false).copy(en_capital = null))))
        // un amarillo lejos sigue siendo aviso; y otra alerta del departamento no se toca
        assertEquals(Nivel.AVISO, Alertas.nivelEnZona(hidro("aviso", null, enCapital = false)))
        assertEquals(Nivel.ALERTA, Alertas.nivelDeAlertas(listOf(lejos, PICOTA.copy(zona = "Huánuco"))))
        // la regla de titular.py: un aviso por lluvias que cubre 1/4 del departamento llega entero aunque no toque la capital
        assertTrue(Alertas.llegaEntero(NARANJA_CAJ.copy(en_capital = false, cobertura = 0.25)))
        assertFalse(Alertas.llegaEntero(NARANJA_CAJ.copy(en_capital = false, cobertura = 0.1)))
        assertFalse(Alertas.llegaEntero(NARANJA_CAJ.copy(en_capital = null, cobertura = 0.1)))
        assertTrue(Alertas.llegaEntero(NARANJA_CAJ))
    }

    @Test
    fun describir_nombra_los_avisos_hidrologicos_con_su_color_oficial() {
        // sin detalle: el color de su nivel, sin nombrar un rio que no se sabe (nivel.js textoHidro)
        assertEquals("aviso hidrológico naranja de SENAMHI", Alertas.describir(listOf(hidro("alerta", null, enCapital = null))))
        assertEquals("aviso hidrológico rojo de SENAMHI por el río Pachitea", Alertas.describir(listOf(hidro("emergencia", ROJO_PACHITEA, enCapital = true))))
        // rios.py guarda como "aviso" el rojo que no dice el sentido: el color sale del detalle, y se dice que no lo dice
        val sinSentido = hidro("aviso", ROJO_SIN_SENTIDO, enCapital = true)
        assertEquals(Nivel.AVISO, Alertas.nivelDe(sinSentido))
        assertEquals("rojo", Alertas.colorHidro(sinSentido))
        assertEquals(
            "aviso hidrológico rojo de SENAMHI por el río Huallaga, que no dice si el río crece o baja",
            Alertas.describir(listOf(sinSentido)),
        )
        // lejos de la ciudad de referencia: por eso cuenta como aviso
        assertEquals(
            "aviso hidrológico rojo de SENAMHI por el río Pachitea, en otra parte de Huánuco",
            Alertas.describir(listOf(hidro("emergencia", ROJO_PACHITEA, enCapital = false))),
        )
        assertEquals(
            "aviso hidrológico rojo de SENAMHI por el río Pachitea, en otra parte de Huánuco",
            Alertas.describir(listOf(hidro("emergencia", ROJO_PACHITEA, enCapital = false)), "Huánuco"),
        )
        // varios: el mas alto por su color oficial
        assertEquals(
            "2 avisos hidrológicos de SENAMHI (el más alto, rojo, sin decir si el río crece o baja)",
            Alertas.describir(listOf(hidro("alerta", null, enCapital = true, numero = 1930), sinSentido)),
        )
        // ya no es "alerta de otro tipo"; va despues de los avisos por lluvias
        assertEquals(
            "aviso amarillo de SENAMHI por lluvias, aviso hidrológico naranja de SENAMHI y 1 río en alerta según ANA",
            Alertas.describir(listOf(AMARILLO_CAJ, hidro("alerta", null, enCapital = null), PICOTA)),
        )
        assertEquals("Aviso hidrológico de SENAMHI", Alertas.tipoTexto(sinSentido))
        assertEquals("SENAMHI", Alertas.fuenteTexto(sinSentido))
        // un tipo que la app aun no conoce no se muestra con su nombre interno
        assertEquals("Alerta oficial", Alertas.tipoTexto(PICOTA.copy(tipo = "huayco")))
        assertEquals("1 alerta de otro tipo", Alertas.describir(listOf(PICOTA.copy(tipo = "huayco"))))
    }

    @Test
    fun el_rio_del_aviso_hidrologico_sale_del_detalle() {
        assertEquals("Pachitea", Alertas.rioDeHidro(hidro("emergencia", ROJO_PACHITEA, enCapital = true)))
        assertEquals("Huallaga", Alertas.rioDeHidro(hidro("aviso", ROJO_SIN_SENTIDO, enCapital = true)))
        // en mayusculas como los titulos de SENAMHI, con articulos en minuscula
        assertEquals(
            "Santa Eulalia de la Sierra",
            Alertas.rioDeHidro(hidro("alerta", "Crecida del RÍO SANTA EULALIA DE LA SIERRA - ESTACIÓN X", enCapital = null)),
        )
        assertEquals("Chancay-Huaral", Alertas.rioDeHidro(hidro("alerta", "Crecida del río CHANCAY-HUARAL (estación Santo Domingo)", enCapital = null)))
        assertEquals(null, Alertas.rioDeHidro(hidro("alerta", null, enCapital = null)))
        assertEquals(null, Alertas.rioDeHidro(hidro("alerta", "Aviso por caudal en la estación Chazuta", enCapital = null)))
    }
}
