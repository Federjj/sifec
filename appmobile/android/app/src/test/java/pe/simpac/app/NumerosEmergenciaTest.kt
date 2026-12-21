package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.ui.acudir.NumerosEmergencia

/** La nota del 106 (SAMU) en "Llama a" va segun el departamento de la seccion, no fija en Cajamarca. */
class NumerosEmergenciaTest {
    @Test
    fun los_departamentos_que_gob_pe_no_lista_llevan_la_nota() {
        assertEquals("gob.pe no lista a Cajamarca entre las regiones con SAMU.", NumerosEmergencia.notaSamu("Cajamarca"))
        for (d in listOf("Apurímac", "Arequipa", "Cusco", "Ica", "Moquegua", "Puno", "San Martín")) {
            assertEquals("gob.pe no lista a $d entre las regiones con SAMU.", NumerosEmergencia.notaSamu(d))
        }
    }

    @Test
    fun los_listados_por_gob_pe_y_lima_y_callao_no_llevan_nota() {
        for (d in listOf("Piura", "Lima", "Callao", "La Libertad", "Áncash", "Huánuco", "Junín", "Madre de Dios", "Ucayali")) {
            assertNull("$d no lleva nota", NumerosEmergencia.notaSamu(d))
        }
    }

    @Test
    fun el_nombre_se_reconoce_escrito_de_cualquier_forma() {
        assertNull(NumerosEmergencia.notaSamu("LIMA METROPOLITANA"))
        assertNull(NumerosEmergencia.notaSamu("Prov. Const. del Callao"))
        assertNull(NumerosEmergencia.notaSamu("huanuco"))
        // la nota usa el nombre canonico, con tildes
        assertEquals("gob.pe no lista a San Martín entre las regiones con SAMU.", NumerosEmergencia.notaSamu("san martin"))
        assertEquals("gob.pe no lista a Apurímac entre las regiones con SAMU.", NumerosEmergencia.notaSamu("APURIMAC"))
    }

    @Test
    fun sin_saber_el_departamento_no_se_afirma_nada() {
        assertNull(NumerosEmergencia.notaSamu(null))
        assertNull(NumerosEmergencia.notaSamu(""))
        assertNull(NumerosEmergencia.notaSamu("   "))
        assertNull(NumerosEmergencia.notaSamu("Atlantis"))
    }

    @Test
    fun la_lista_de_con_samu_usa_nombres_canonicos_y_cubre_los_25_con_los_que_no() {
        for (d in NumerosEmergencia.CON_SAMU) assertEquals("nombre canonico: $d", d, Departamentos.canonico(d))
        assertEquals(17, NumerosEmergencia.CON_SAMU.size)   // las 16 regiones de gob.pe y el Callao
        val conNota = Departamentos.TODOS.count { NumerosEmergencia.notaSamu(it.nombre) != null }
        assertEquals(8, conNota)
        assertEquals(Departamentos.TODOS.size, NumerosEmergencia.CON_SAMU.size + conNota)
    }

    @Test
    fun la_lista_tiene_los_cuatro_numeros_y_solo_el_106_lleva_nota() {
        val cajamarca = NumerosEmergencia.lista("Cajamarca")
        assertEquals(listOf("105", "116", "115", "106"), cajamarca.map { it.numero })
        assertEquals(listOf("Policía Nacional", "Bomberos", "Defensa Civil (INDECI)", "SAMU, ambulancia"), cajamarca.map { it.servicio })
        assertTrue(cajamarca.take(3).all { it.nota == null })
        assertNotNull(cajamarca.last().nota)

        val piura = NumerosEmergencia.lista("Piura")
        assertTrue(piura.all { it.nota == null })
        assertEquals(4, NumerosEmergencia.lista("").size)
    }
}
