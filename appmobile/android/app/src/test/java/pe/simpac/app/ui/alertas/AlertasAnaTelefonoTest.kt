package pe.simpac.app.ui.alertas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.CopiasAna
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo

/**
 * Alertas con los caudales de ANA que leyo el telefono (AlertasViewModel.fuentesRios y conCarga, lo que cargar publica): una
 * estacion de tu departamento sobre su umbral segun esa lectura aparece en su propia seccion, "Según la medición de ANA que
 * leyó tu teléfono", sin notificacion; la alerta del servidor de una estacion que el telefono volvio a medir ya no rige; la
 * lista del servidor sale sin esperar a ANA y lo del telefono caduca como alerta_actual.
 */
class AlertasAnaTelefonoTest {
    /** La noche del 21 dic: el reporte de ese dia trae a Sauzal (Cajamarca), Pucallpa y Puerto Inca en alerta. */
    private val AHORA = Tiempo.parsearMs("2026-12-21T23:30:00-05:00")!!
    private val NOCHE = AnaDirecta.unir(
        emptyList(),
        AnaDirecta.lectura(AnaDirecta.sinReporte(CopiasAna.AYER.minusDays(1)), CopiasAna.reporte(CopiasAna.AYER, AHORA - 5 * 60_000L)),
    )

    /** caudal_actual vacia (asi esta desde el 19 dic), leida a la hora de la carga. */
    private fun vacia(ahora: Long) = Resultado(emptyList<CaudalActual>(), ahora, false)

    /**
     * Lo que publica AlertasViewModel.cargar con `ana` (null: no se pidio o fallo; con `enCamino`, aun no llega y no hay una
     * lectura anterior).
     */
    private fun estado(
        departamento: String, servidor: List<AlertaActual> = emptyList(), ana: CaudalesAna? = NOCHE, ahora: Long = AHORA, enCamino: Boolean = false,
        antes: EstadoAlertas = EstadoAlertas(departamento = departamento, zonaLeida = true),
    ): EstadoAlertas {
        val f = AlertasViewModel.fuentesRios(vacia(ahora), null, ana, null, respaldoPaisLeido = false)
        return AlertasViewModel.conCarga(antes, Resultado(servidor, ahora, false), f, null, ana, null, null, ahora, enCamino)
    }

    @Test
    fun una_estacion_de_tu_departamento_en_alerta_va_en_su_seccion() {
        val e = estado("Cajamarca")
        // en "Mi zona", Sauzal; en todo el pais, las tres
        val mias = e.tarjetasTelefono(soloMiZona = true)
        assertEquals(1, mias.size)
        val sauzal = mias.single()
        assertEquals("Río Huancabamba · estación Sauzal", sauzal.titulo)
        assertEquals(Nivel.ALERTA, sauzal.nivel)
        assertEquals("Nivel 3,76 m, subiendo", sauzal.detalle)
        assertEquals("Ver el observatorio de ANA", sauzal.enlace?.texto)
        assertEquals(3, e.tarjetasTelefono(soloMiZona = false).size)
        // en la lista del servidor no aparece (va aparte) y en otro departamento no se ve
        assertTrue(e.tarjetasCon(soloMiZona = true).isEmpty())
        assertTrue(estado("Lima").tarjetasTelefono(soloMiZona = true).isEmpty())
        // el titulo de la seccion y que no llega como notificacion
        assertEquals("Según la medición de ANA que leyó tu teléfono", TITULO_ANA_TELEFONO)
        assertEquals("Estas alertas no llegan como notificación.", SIN_NOTIFICACION)
        assertEquals(
            "El servidor de SIFEC no recibe los caudales de ANA: la app los lee directo de ANA desde tu teléfono (última lectura hoy 23:01).",
            e.lineaAnaTelefono,
        )
    }

    @Test
    fun la_alerta_del_servidor_de_una_estacion_que_el_telefono_volvio_a_medir_ya_no_rige() {
        // una alerta vieja de Sauzal guardada por el servidor y un aviso de SENAMHI
        val vieja = AlertaActual(tipo = "caudal", referencia = "Sauzal (Huancabamba)", zona = "Cajamarca", nivel = "emergencia", ts = "2026-12-19T00:00:00-05:00")
        val aviso = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-522", zona = "Cajamarca", nivel = "alerta", ts = "2026-12-21T18:00:00-05:00")
        val e = estado("Cajamarca", listOf(vieja, aviso))
        // queda el aviso; Sauzal, una vez, con lo que midio hoy
        assertEquals(listOf("aviso:meteorologico-2026-522"), e.tarjetasCon(soloMiZona = true).map { it.clave })
        assertEquals(Nivel.ALERTA, e.tarjetasTelefono(soloMiZona = true).single().nivel)
        assertFalse(e.cargando)
        assertTrue(e.cargadas)
    }

    @Test
    fun la_lista_del_servidor_sale_sin_esperar_a_ana_y_lo_del_telefono_se_suma_al_llegar() {
        val vieja = AlertaActual(tipo = "caudal", referencia = "Sauzal (Huancabamba)", zona = "Cajamarca", nivel = "emergencia", ts = "2026-12-19T00:00:00-05:00")
        val aviso = AlertaActual(tipo = "aviso", referencia = "meteorologico-2026-522", zona = "Cajamarca", nivel = "alerta", ts = "2026-12-21T18:00:00-05:00")
        // primero, sin la lectura (aun en camino y sin una anterior): la lista del servidor tal cual, ya sin "cargando"
        val primero = estado("Cajamarca", listOf(vieja, aviso), ana = null, enCamino = true)
        assertFalse(primero.cargando)
        assertEquals(listOf(vieja, aviso), primero.todas)
        assertTrue(primero.anaTelefono.isEmpty())
        assertNull(primero.lineaAnaTelefono)
        // al llegar: la seccion del telefono y la alerta vieja de Sauzal fuera
        val despues = estado("Cajamarca", listOf(vieja, aviso))
        assertEquals(listOf(aviso), despues.todas)
        assertEquals(listOf("Sauzal (Huancabamba)", "Pucallpa (Ucayali)", "Puerto Inca (Pachitea)").sorted(), despues.anaTelefono.mapNotNull { it.referencia }.sorted())
        // con una lectura anterior del telefono, la primera publicacion ya la usa (unida a lo nuevo del servidor): lo mismo
        assertEquals(despues, estado("Cajamarca", listOf(vieja, aviso), ana = AnaDirecta.mientrasLlega(emptyList(), NOCHE)))
        // la revision de los rios cuenta lo que leyo el telefono: mientras llega (sin una anterior) quedan por revisar, en
        // todo el pais y en "Mi zona" ("Revisando los ríos…", sin la nota del corte de caudal_actual); con ella, si
        assertNull(primero.rios)
        assertNull(primero.revision(soloMiZona = true))
        assertEquals(VacioAlertas.REVISANDO_RIOS, VacioAlertas.textos(true, "Cajamarca", primero.revision(soloMiZona = true), null).first)
        assertTrue(despues.rios!!.revisados)
        // la de "Mi zona" que habia (de una carga anterior sin lectura del telefono) tampoco se sigue viendo mientras llega
        val conZona = EstadoAlertas(departamento = "Cajamarca", zonaLeida = true, riosZona = "Cajamarca" to RevisionRios(revisados = false))
        assertNull(estado("Cajamarca", listOf(vieja, aviso), ana = null, enCamino = true, antes = conZona).riosZona)
        // si la lectura del telefono fallo, entonces si: sin ella no se pudieron revisar
        assertFalse(estado("Cajamarca", listOf(vieja, aviso), ana = null).rios!!.revisados)
    }

    @Test
    fun una_lista_que_llega_borra_el_aviso_de_la_carga_que_fallo() {
        // la recarga que Alertas hace sola no toca el aviso al empezar (no parpadea); si llega, ya no hay nada que avisar
        val conError = EstadoAlertas(departamento = "Cajamarca", zonaLeida = true, error = "No se pudo actualizar.")
        assertNull(estado("Cajamarca", antes = conError).error)
    }

    @Test
    fun los_rios_quedan_por_revisar_solo_con_ana_en_camino_y_sin_una_lectura_anterior() {
        // lo que AlertasViewModel.cargar decide al publicar la lista del servidor (anaEnCamino): el telefono esta leyendo ANA
        // (el servidor no la tiene al dia) y no hay una lectura anterior con la que publicarla
        assertTrue(AlertasViewModel.anaEnCamino(pedida = true, previa = null))
        // con una lectura anterior (unida a lo nuevo del servidor), la lista ya la usa: los rios se revisan con ella
        assertFalse(AlertasViewModel.anaEnCamino(pedida = true, previa = AnaDirecta.mientrasLlega(emptyList(), NOCHE)))
        // el telefono no lee ANA (el servidor la tiene al dia): nada en camino
        assertFalse(AlertasViewModel.anaEnCamino(pedida = false, previa = null))
        // y lo que se publica con esa decision: por revisar, o revisados con lo del servidor
        assertNull(estado("Cajamarca", ana = null, enCamino = AlertasViewModel.anaEnCamino(pedida = true, previa = null)).rios)
        assertFalse(estado("Cajamarca", ana = null, enCamino = AlertasViewModel.anaEnCamino(pedida = false, previa = null)).rios!!.revisados)
    }

    @Test
    fun lo_que_leyo_el_telefono_deja_de_verse_7_h_despues_de_leido() {
        // leido a las 23:25 del 21 dic; el telefono ya no llego a ANA despues: a las 06:25 del 22 su seccion queda vacia
        val leida = AHORA - 5 * 60_000L
        val hasta = leida + AnaDirecta.VIGENCIA_ALERTA_H * 60 * 60_000L
        assertEquals(1, estado("Cajamarca", ahora = hasta - 60_000L).tarjetasTelefono(soloMiZona = true).size)
        assertTrue(estado("Cajamarca", ahora = hasta + 1_000L).anaTelefono.isEmpty())
    }
}
