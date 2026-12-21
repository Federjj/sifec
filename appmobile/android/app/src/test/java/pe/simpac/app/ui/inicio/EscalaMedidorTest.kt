package pe.simpac.app.ui.inicio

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
    fun los_textos_del_medidor() {
        val m = MedidorInicio(
            rio = "Río Mashcón", estacion = "Mashcón", lectura = MASHCON, texto = Cauces.textoRio(MASHCON),
            escala = EscalaMedidor.de(MASHCON), alDia = true, km = 2.34, cuando = "hoy 14:00",
        )
        assertEquals("Alerta si pasa 14 m³/s · emergencia si pasa 18 m³/s", textoUmbrales(m))
        assertEquals("Estación Mashcón (ANA) · medido hoy 14:00 · a 2.3 km", textoEstacion(m))
        val bajo = MASHCON.copy(valor = 1.5, umbral_alerta = 2.0, umbral_emergencia = 1.0)
        val mBajo = m.copy(lectura = bajo, texto = Cauces.textoRio(bajo), escala = EscalaMedidor.de(bajo), km = null, cuando = null)
        assertEquals("Alerta si baja de 2 m³/s · emergencia si baja de 1 m³/s", textoUmbrales(mBajo))
        assertEquals("Estación Mashcón (ANA)", textoEstacion(mBajo))
        // un rio muy bajo no pasa de "aviso" en el semaforo
        assertEquals(Nivel.AVISO, nivelDeEstacion(EstadoCauce.EMERGENCIA, bajo = true))
        assertEquals(Nivel.EMERGENCIA, nivelDeEstacion(EstadoCauce.EMERGENCIA, bajo = false))
        assertEquals(Nivel.SIN_DATO, nivelDeEstacion(EstadoCauce.SD, bajo = false))
    }
}
