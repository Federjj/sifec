package pe.simpac.app.dominio

import pe.simpac.app.data.CaudalActual

/**
 * Las ultimas lecturas de ANA del historial (lectura_caudal) para el medidor de Inicio cuando su rio no tiene una lectura
 * en caudal_actual (la web: lib/lecturasRio.js). Modulo puro: lo usa Repositorio.ultimasLecturasRio.
 */
object UltimasLecturas {
    /** "2026-12-18 08:00": para ordenar de la mas nueva a la mas vieja (lecturasRio.js momento). */
    private fun momento(c: CaudalActual): String = "${c.fecha.orEmpty()} ${c.hora.orEmpty().padStart(5, '0')}"

    /**
     * Las filas vienen de la mas nueva a la mas vieja: la primera de cada estacion es su ultima lectura (lecturasRio.js
     * ultimaDeCadaEstacion). Las estaciones se comparan sin tildes ni mayusculas; una fila sin estacion no entra.
     */
    fun deCadaEstacion(lecturas: List<CaudalActual>): List<CaudalActual> {
        val vistas = HashSet<String>()
        return lecturas.filter { c ->
            val k = AvisosHidro.claveNombre(c.estacion)
            k.isNotEmpty() && vistas.add(k)
        }
    }

    /**
     * Las estaciones del trazo del rio (`estaciones`) que no aparecen en `unicas`, sin repetir (lecturasRio.js
     * estacionesQueFaltan): la consulta del rio trae a lo mas 500 filas y una estacion que callo hace dias puede quedar fuera.
     */
    fun queFaltan(unicas: List<CaudalActual>, estaciones: List<String>): List<String> {
        val hay = unicas.mapTo(HashSet()) { AvisosHidro.claveNombre(it.estacion) }
        return estaciones.filter { e ->
            val k = AvisosHidro.claveNombre(e)
            k.isNotEmpty() && hay.add(k)
        }
    }

    /**
     * Las ultimas lecturas del rio con las pedidas estacion por estacion, sin repetir estaciones y de la mas nueva a la mas
     * vieja (lecturasRio.js juntarUltimas). Las pedidas sin fecha o de antes de `desde` ("AAAA-MM-DD", la ventana de la
     * consulta del rio) no entran.
     */
    fun juntar(unicas: List<CaudalActual>, extra: List<CaudalActual>, desde: String?): List<CaudalActual> {
        val nuevas = extra.filter { c -> val f = c.fecha; !f.isNullOrEmpty() && (desde == null || f >= desde) }
        return deCadaEstacion(unicas + nuevas).sortedByDescending { momento(it) }
    }
}
