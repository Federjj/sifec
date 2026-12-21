package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.dominio.Nowcast
import pe.simpac.app.dominio.PronosticoMapa
import pe.simpac.app.dominio.Senamhi

/** Los enlaces que la base todavia guarda con el sitio viejo de SENAMHI llevan a su pagina del observatorio. */
class SenamhiTest {
    @Test
    fun las_paginas_viejas_pasan_al_observatorio() {
        assertEquals(Senamhi.AVISO_LLUVIAS_24H, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=aviso-24H"))
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=aviso-meteorologico"))
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=aviso-meteorologico-detalle&a=2026&b=412"))
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, Senamhi.urlActual("http://senamhi.gob.pe/?p=aviso-meteorologico"))
        assertEquals(Senamhi.AVISOS_HIDROLOGICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=70609&ce=230603"))
        assertEquals(Senamhi.AVISOS_HIDROLOGICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=avisos-hidrologicos"))
        assertEquals(Senamhi.AVISOS_HIDROLOGICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=aviso-hidrologico-detalle&a=2026&b=1645&c=230603&d=SENA"))
        assertEquals(Senamhi.PRONOSTICOS, Senamhi.urlActual("https://www.senamhi.gob.pe/?p=pronostico-meteorologico"))
        assertEquals(Senamhi.NOWCASTING, Senamhi.urlActual("https://www.senamhi.gob.pe/mapas/mapa-nowcasting/"))
        assertEquals("https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos", Senamhi.AVISOS_HIDROLOGICOS)
    }

    @Test
    fun lo_demas_vuelve_tal_cual_y_aplicarla_dos_veces_no_cambia_nada() {
        val localidad = "https://www.senamhi.gob.pe/?p=pronostico-detalle&dp=06&localidad=0001"
        assertEquals(localidad, Senamhi.urlActual(localidad))   // sin equivalente en el observatorio; sigue respondiendo
        assertEquals("https://www.senamhi.gob.pe/?p=fenomeno-el-nino", Senamhi.urlActual("https://www.senamhi.gob.pe/?p=fenomeno-el-nino"))
        assertEquals("${Senamhi.AVISOS_HIDROLOGICOS}/123", Senamhi.urlActual("${Senamhi.AVISOS_HIDROLOGICOS}/123"))
        assertEquals("https://example.org/?p=aviso-24h", Senamhi.urlActual("https://example.org/?p=aviso-24h"))
        assertEquals("no es una dirección", Senamhi.urlActual("no es una dirección"))
        assertNull(Senamhi.urlActual(null))
        val una = Senamhi.urlActual("https://www.senamhi.gob.pe/?p=aviso-24h")
        assertEquals(una, Senamhi.urlActual(una))
    }

    @Test
    fun enlace_por_defecto_y_filas_convertidas_al_leerlas() {
        assertEquals(Senamhi.AVISO_LLUVIAS_24H, Senamhi.urlAvisoLluvia("lluvia24h", null))
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, Senamhi.urlAvisoLluvia("meteorologico", ""))
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, Senamhi.urlAvisoLluvia("meteorologico", "https://www.senamhi.gob.pe/?p=aviso-meteorologico-detalle&a=2026&b=412"))

        val senal = RioCauceSenal(
            "huallaga",
            avisos_hidro = listOf(AvisoHidro(numero = 1645, url = "https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=70609&ce=230603")),
            avisos_lluvia = listOf(AvisoLluviaSenal(tipo = "meteorologico", numero = 412, url = "https://www.senamhi.gob.pe/?p=aviso-meteorologico-detalle&a=2026&b=412")),
        )
        val c = Senamhi.conUrlActual(senal)
        assertEquals(Senamhi.AVISOS_HIDROLOGICOS, c.avisos_hidro.single().url)
        assertEquals(1645, c.avisos_hidro.single().numero)
        assertEquals(Senamhi.AVISOS_METEOROLOGICOS, c.avisos_lluvia.single().url)

        // los enlaces escritos a mano ya apuntan al observatorio
        assertEquals(Senamhi.NOWCASTING, Nowcast.URL_VISOR)
        assertEquals(Senamhi.PRONOSTICOS, PronosticoMapa.urlLocalidad("0001"))
    }
}
