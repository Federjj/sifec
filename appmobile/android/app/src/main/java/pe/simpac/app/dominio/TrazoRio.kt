package pe.simpac.app.dominio

import kotlinx.serialization.json.JsonElement
import pe.simpac.app.data.RioCauceMapa

/**
 * El trazo de ~50 m de un rio del pais (rio_cauce_mapa.cauce_lejos) ya convertido: sus lineas, su caja y las estaciones de
 * SENAMHI que nombra (estaciones_senamhi; null si no se pudieron leer). Se convierte una sola vez por consulta (Inicio, en
 * Repositorio.trazosPais; el mapa, al armar) y se reusa: con el se mide cuanto queda tu zona de cada rio (Semaforo.zona,
 * como zonaAhora.js candidatosZona) y que estaciones de ANA estan junto al trazo (Cauces.lecturasDelCauce, como cauces.js).
 */
data class TrazoRio(
    val rioAna: String,
    val lineas: Geometria.Lineas,
    val caja: Caja,
    val senamhi: List<String>? = null,
    /** Como se lo nombra (rio_cauce_mapa.nombre o, sin el, su rio: "Río Rímac"); null si la fila no trae ninguno. */
    val nombre: String? = null,
) {
    companion object {
        /** El trazo de unas lineas ya leidas; null si no tienen ningun punto. */
        fun de(rioAna: String, lineas: Geometria.Lineas, senamhi: List<String>? = null): TrazoRio? {
            val partes = lineas.partes.filter { it.isNotEmpty() }
            if (partes.isEmpty()) return null
            val caja = GeoJson.caja(Geometria.Lineas(partes)) ?: return null
            return TrazoRio(rioAna, Geometria.Lineas(partes), caja, senamhi)
        }

        /** El trazo de cauce_lejos (GeoJSON); null si falta o no es una linea que se pueda leer. */
        fun de(rioAna: String, cauceLejos: JsonElement?, senamhi: List<String>? = null): TrazoRio? {
            val lineas = GeoJson.parsear(cauceLejos) as? Geometria.Lineas ?: return null
            return de(rioAna, lineas, senamhi)
        }

        /**
         * Los trazos de las filas de rio_cauce_mapa (Repositorio.caucesPais, la misma copia para Inicio y el mapa), por
         * rio_ana, con las estaciones de SENAMHI de cada uno (`codigos`, por rio_ana; null si no se pudieron leer: no se sabe
         * cuales tiene) y el nombre de su fila: el trazo y su nombre llegan juntos (Inicio no depende de rio_resumen para
         * nombrarlo, como la web con fila.nombre). Una fila sin trazo que se pueda leer no entra: para Semaforo.zona ese rio
         * queda sin medir (en la duda, sin dato).
         */
        fun deCauces(filas: List<RioCauceMapa>, codigos: Map<String, List<String>>?): Map<String, TrazoRio> =
            filas.mapNotNull { f ->
                de(f.rio_ana, f.cauce_lejos, codigos?.let { it[f.rio_ana] ?: emptyList() })
                    ?.copy(nombre = f.nombre?.takeIf { it.isNotBlank() } ?: f.rio?.takeIf { it.isNotBlank() })
            }.associateBy { it.rioAna }
    }
}
