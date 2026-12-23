package pe.simpac.app.ui.inicio

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Nivel

/** La escala del medidor de una estacion de ANA (frontend/src/lib/medidor.js) y sus textos. */
class EscalaMedidorTest {
    private val MASHCON = CaudalActual(
        estacion = "Mashcón", rio = "Mashcon", departamento = "Cajamarca", fecha = "2026-12-18", hora = "14:00",
        valor = 7.0, unidad = "m3/s", umbral_alerta = 14.0, umbral_emergencia = 18.0, estado = "normal",
    )

    @Test
    fun crecida_con_sus_tramos_de_peligro() {
        val e = EscalaMedidor.de(MASHCON)
        assertEquals(ModoMedidor.CRECIDA, e.modo)
        assertEquals(22.5, e.max!!, 1e-9)   // emergencia x 1,25
        assertEquals(7.0 / 22.5, e.fraccion, 1e-9)
        assertEquals(
            listOf(
                TramoMedidor(0.0, 11.2, Nivel.NORMAL),
                TramoMedidor(11.2, 14.0, Nivel.AVISO),
                TramoMedidor(14.0, 18.0, Nivel.ALERTA),
                TramoMedidor(18.0, 22.5, Nivel.EMERGENCIA),
            ),
            e.tramos,
        )
        assertEquals(listOf("alerta 14", "emergencia 18"), e.marcas.map { it.texto })
        // un valor por encima del tope agranda la escala y el punto queda al final
        val alto = EscalaMedidor.de(MASHCON.copy(valor = 30.0))
        assertEquals(33.0, alto.max!!, 1e-9)
        assertTrue(alto.fraccion < 1.0)
    }

    @Test
    fun nivel_bajo_pone_el_peligro_a_la_izquierda() {
        val e = EscalaMedidor.de(MASHCON.copy(valor = 1.5, umbral_alerta = 2.0, umbral_emergencia = 1.0))
        assertEquals(ModoMedidor.BAJO, e.modo)
        assertEquals(3.0, e.max!!, 1e-9)
        assertEquals(
            listOf(
                TramoMedidor(0.0, 1.0, Nivel.EMERGENCIA),
                TramoMedidor(1.0, 2.0, Nivel.ALERTA),
                TramoMedidor(2.0, 2.5, Nivel.AVISO),
                TramoMedidor(2.5, 3.0, Nivel.NORMAL),
            ),
            e.tramos,
        )
    }

    @Test
    fun sin_umbral_o_sin_valor_no_hay_tramos() {
        val sinUmbral = EscalaMedidor.de(MASHCON.copy(umbral_alerta = null, umbral_emergencia = null))
        assertEquals(ModoMedidor.SIN_UMBRAL, sinUmbral.modo)
        assertTrue(sinUmbral.tramos.isEmpty())
        assertEquals(0.8, sinUmbral.fraccion, 1e-9)
        val sinValor = EscalaMedidor.de(MASHCON.copy(valor = null))
        assertEquals(ModoMedidor.SIN_MEDICION, sinValor.modo)
        assertNull(sinValor.max)
        assertTrue(sinValor.tramos.isEmpty())
    }

    @Test
    fun sin_medicion_al_dia_el_numero_grande_es_una_raya_sin_unidad() {
        // como MedidorCaudal.jsx (numero ?? "—"): la ultima lectura la dice solo la frase, con su cifra; antes salia
        // "0,30 m³/s" en gris arriba y "0,3 m³/s" en la frase
        val lectura = MASHCON.copy(valor = 0.3, fecha = "2026-12-16", hora = "23:00")
        val m = MedidorInicio(
            rio = "Río Mashcón", estacion = "Mashcón", lectura = lectura, texto = Cauces.textoRio(lectura),
            escala = EscalaMedidor.de(lectura), alDia = false, km = null, cuando = null,
        )
        assertEquals("—", numeroMedidor(m))
        val nivel = lectura.copy(valor = 146.1, unidad = "m")
        assertEquals("—", numeroMedidor(m.copy(lectura = nivel)))
        // al dia, el valor con sus decimales fijos y su unidad
        assertEquals("0,30 m³/s", numeroMedidor(m.copy(alDia = true)))
        assertEquals("146,10 m", numeroMedidor(m.copy(lectura = nivel, alDia = true)))
        assertEquals("Sin valor", numeroMedidor(m.copy(lectura = lectura.copy(valor = null), alDia = true)))
    }

    @Test
    fun los_textos_del_medidor() {
        val m = MedidorInicio(
            rio = "Río Mashcón", estacion = "Mashcón", lectura = MASHCON, texto = Cauces.textoRio(MASHCON),
            escala = EscalaMedidor.de(MASHCON), alDia = true, km = 2.34, cuando = "hoy 14:00",
        )
        assertEquals("Alerta si pasa 14 m³/s · emergencia si pasa 18 m³/s", textoUmbrales(m))
        assertEquals("Estación Mashcón (ANA) · medido hoy 14:00 · a 2,3 km", textoEstacion(m))
        val bajo = MASHCON.copy(valor = 1.5, umbral_alerta = 2.0, umbral_emergencia = 1.0)
        val mBajo = m.copy(lectura = bajo, texto = Cauces.textoRio(bajo), escala = EscalaMedidor.de(bajo), km = null, cuando = null)
        assertEquals("Alerta si baja de 2 m³/s · emergencia si baja de 1 m³/s", textoUmbrales(mBajo))
        assertEquals("Estación Mashcón (ANA)", textoEstacion(mBajo))
        // el valor con la unidad de la web (lenguaje.js unidadRio): ANA escribe "m3/s"
        assertEquals("Pasó su nivel de alerta (14 m³/s). Lleva 15 m³/s.", Cauces.textoRio(MASHCON.copy(valor = 15.0)).frase)
        // las lineas de fuente: la de su estacion o, de otro rio que el del chip, cual es y, al dia, cuando se midio (la web:
        // MedidorCaudal.jsx "Medido: hoy 18:00 (ANA)")
        val hoy = LocalDate.of(2026, 12, 18)
        assertEquals(listOf("Estación Mashcón (ANA) · medido hoy 14:00 · a 2,3 km"), lineasFuente(m, hoy))
        val otro = m.copy(otroRio = "El río con medición más cercano: el Mashcón, estación Mashcón de ANA, a 2,3 km.")
        assertEquals(listOf(otro.otroRio, "Medido: hoy 14:00 (ANA)"), lineasFuente(otro, hoy))
        // sin medicion al dia no hace falta: el texto de sin medicion ya trae la fecha
        assertEquals(listOf(otro.otroRio), lineasFuente(otro.copy(alDia = false), hoy))
        // un rio muy bajo no pasa de "aviso" en el semaforo
        assertEquals(Nivel.AVISO, nivelDeEstacion(EstadoCauce.EMERGENCIA, bajo = true))
        assertEquals(Nivel.EMERGENCIA, nivelDeEstacion(EstadoCauce.EMERGENCIA, bajo = false))
        assertEquals(Nivel.SIN_DATO, nivelDeEstacion(EstadoCauce.SD, bajo = false))
    }

    @Test
    fun el_numero_grande_usa_decimales_fijos_como_el_medidor_de_la_web() {
        // MedidorCaudal.jsx: 2 decimales en un nivel (la unidad no tiene "/s") o bajo 10; 1 bajo 100; si no, ninguno
        assertEquals("2,50", numeroGrande(2.5, "m3/s"))
        assertEquals("45,7", numeroGrande(45.67, "m³/s"))
        assertEquals("150", numeroGrande(150.3, "m³/s"))
        assertEquals("3812,46", numeroGrande(3812.456, "m.s.n.m"))
        assertEquals("12.346", numeroGrande(12345.6, "m³/s"))
        assertEquals("146,15", numeroGrande(146.15, "m"))        // un nivel con sus centimetros, aunque pase de 100
        assertEquals("0,13", numeroGrande(0.13, "m3/s"))
        assertEquals("10,00", numeroGrande(9.999, "m3/s"))      // los decimales los decide el valor medido
        assertEquals("100,0", numeroGrande(99.95, "m3/s"))
        assertEquals("150", numeroGrande(150.3, null))           // sin unidad se trata como caudal (medidor.js esNivel)
        assertEquals("150", numeroGrande(150.3, "m3 / s"))
        // con su unidad como la escriben los textos (Cauces.unidadRio)
        assertEquals("2,50 m³/s", valorGrande(MASHCON.copy(valor = 2.5)))
        assertEquals("3812,46 m s. n. m.", valorGrande(MASHCON.copy(valor = 3812.456, unidad = "m.s.n.m")))
        assertEquals("12.346 m³/s", valorGrande(MASHCON.copy(valor = 12345.6)))
        assertEquals("7,00", valorGrande(MASHCON.copy(unidad = null)))
        assertNull(valorGrande(MASHCON.copy(valor = null)))
    }
}
