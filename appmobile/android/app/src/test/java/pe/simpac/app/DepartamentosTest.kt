package pe.simpac.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Departamentos

/** Nombres de departamentos, rios y estaciones escritos de formas distintas por cada fuente. */
class DepartamentosTest {
    @Test
    fun la_lista_de_departamentos_de_un_rio_se_compara_nombre_por_nombre() {
        val huallaga = "Huánuco, Loreto, San Martín"
        assertTrue(Departamentos.enLista(huallaga, "Huánuco"))   // con ilike de Postgres no aparecia (tildes)
        assertTrue(Departamentos.enLista(huallaga, "huanuco"))
        assertTrue(Departamentos.enLista(huallaga, "SAN MARTIN"))
        assertFalse(Departamentos.enLista(huallaga, "Pasco"))
        assertFalse(Departamentos.enLista("Huancavelica, Ayacucho", "Ica"))   // por pedazos traia los de Huancavelica
        assertTrue(Departamentos.enLista("Ica; Huancavelica", "Ica"))
        assertFalse(Departamentos.enLista(null, "Ica"))
        assertFalse(Departamentos.enLista("", "Ica"))
    }

    @Test
    fun mismo_departamento_sin_tildes_mayusculas_puntuacion_ni_alias() {
        assertTrue(Departamentos.mismo("Áncash", "ANCASH"))
        assertTrue(Departamentos.mismo("Lima Metropolitana", "Lima"))
        assertTrue(Departamentos.mismo("Lima Provincias", "Lima"))
        assertTrue(Departamentos.mismo("Prov. Const. del Callao", "Callao"))
        assertFalse(Departamentos.mismo("Ica", "Huancavelica"))
        assertFalse(Departamentos.mismo(null, "Lima"))
        assertFalse(Departamentos.mismo("", ""))
        assertEquals("Lima", Departamentos.canonico("LIMA METROPOLITANA"))
        assertEquals("San Martín", Departamentos.canonico("san martin"))
        assertNull(Departamentos.canonico("Narnia"))
        assertEquals("huanuco", Departamentos.clave("  Huánuco. "))
    }

    @Test
    fun sin_tildes_quita_la_puntuacion_para_emparejar_estaciones() {
        assertEquals("Bigote", Departamentos.sinTildes("Bigote."))   // ANA escribe 'Bigote.' con punto final
        assertEquals("Tingo Maria", Departamentos.sinTildes("Tingo  María"))
        assertEquals("Sta Rosa", Departamentos.sinTildes("Sta.Rosa"))
        assertEquals("Cajamarca", Departamentos.sinTildes(" Cajamarca "))
        assertEquals(Cauces.sinTildes("Bigote"), Cauces.sinTildes("Bigote."))
        assertEquals("puente perez", Cauces.sinTildes("Puente Pérez"))
        // los temas de FCM no cambian para los nombres de siempre
        assertEquals("zona_san_martin", Departamentos.slugTema("San Martín"))
        assertEquals("zona_madre_de_dios", Departamentos.slugTema("Madre de Dios"))
    }

    @Test
    fun la_clave_de_departamento_agrupa_igual_que_mismo() {
        // HidroSenamhi.porRio agrupa las estaciones por esta clave en vez de comparar con mismo por cada estacion y cada
        // rio (el mapa tardaba minutos en un telefono lento): tiene que dar lo mismo para cualquier par de nombres
        val nombres = listOf(
            "Huánuco", "HUANUCO", "huanuco.", "Lima", "Lima Metropolitana", "LIMA PROVINCIAS", "Callao",
            "Prov. Const. del Callao", "Provincia Constitucional del Callao", "Ica", "Huancavelica", "San Martín",
            "SAN MARTIN", "Áncash", "Ancash", "Madre de Dios", "Atlántida", "atlantida", "", "  ", null,
        )
        for (a in nombres) for (b in nombres) {
            val porClave = Departamentos.claveDepto(a)?.let { it == Departamentos.claveDepto(b) } == true
            assertEquals("$a / $b", Departamentos.mismo(a, b), porClave)
        }
        // lo ya pedido se recuerda sin cambiar la respuesta
        repeat(3) { assertEquals("Huánuco", Departamentos.canonico("HUANUCO")) }
        repeat(2) { assertNull(Departamentos.canonico("Atlántida")) }
        assertEquals("Callao", Departamentos.canonico("Prov. Const. del Callao"))
    }
}
