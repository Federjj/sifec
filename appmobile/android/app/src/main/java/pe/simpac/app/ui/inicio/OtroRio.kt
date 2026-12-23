package pe.simpac.app.ui.inicio

import pe.simpac.app.dominio.Nivel

/**
 * Un rio para la linea del medidor (zonaAhora.js lineaOtroRio): el del chip de distancia (`cercano`), el del medidor
 * (`principal`) o uno de los cercanos (`candidatos`).
 *  - id: rio_ana del rio con trazo o id del vigilado; null en una estacion sin rio trazado (`suelta`)
 *  - nombre: como viene ("Río Mantaro", "Quebrada Ingenio", "Lago Titicaca")
 *  - metros: a cuanto queda de tu ubicacion (null si no se sabe)
 *  - trazado: es un rio del pais con trazo de ANA (no un vigilado)
 *  - nivel: el nivel de su zona; sin señales o sin saberlo cuenta como normal (zonaAhora.js DE_ZONA)
 *  - conEstacion: tiene estacion de ANA (estacion_ana o estaciones); conAviso: un aviso hidrologico de SENAMHI vigente o
 *    proximo
 */
data class RioLinea(
    val id: String?,
    val nombre: String?,
    val metros: Double?,
    val trazado: Boolean = false,
    val suelta: Boolean = false,
    val nivel: Nivel? = null,
    val conEstacion: Boolean = false,
    val conAviso: Boolean = false,
)

/**
 * Por que el medidor es de otro rio que el del chip de distancia (zonaAhora.js lineaOtroRio; la web la pone en lugar de
 * la linea de la estacion). Modulo puro.
 */
object OtroRio {
    private val PREFIJO = Regex("^R[ií]o\\s+", RegexOption.IGNORE_CASE)
    private val TIPO = Regex("^(R[ií]o|Quebrada|Lago|Laguna)\\b")
    private val FEMENINO = Regex("^(quebrada|laguna)\\b")

    /**
     * La linea, o null si el medidor es del mismo rio que el chip, o si el chip no nombra un rio a LEJOS_M o menos. El
     * comienzo dice por que se eligio ese rio, y si su lectura vale hoy (`fresca`):
     *  - una estacion sin rio trazado: "La medición más cercana: ..." o, sin lectura que valga, "La estación de ANA más
     *    cercana: ...";
     *  - ningun otro rio mas cerca: "El río con medición más cercano: ..." o, sin lectura que valga, "El río con estación
     *    de ANA más cercano: ..." (o "El río más cercano con aviso hidrológico de SENAMHI: ..." si no tiene estacion y lo
     *    eligio su aviso);
     *  - un vigilado al que los trazos mas cercanos empatan en nivel: "El río vigilado más cercano: ...";
     *  - si no: "El río cercano con el nivel más alto: ..." (el medidor es del rio de nivel mas alto de los candidatos,
     *    como lo elige PrincipalZona: los mas cercanos quedan por debajo).
     * Despues, el rio sin "Río " ("el Mantaro"), la estacion ("estación La Mejorada de ANA"; sin "de ANA" cuando el
     * comienzo ya lo dice) y la distancia ("a 29 km", DistanciasRio.textoMetros).
     */
    fun linea(
        cercano: RioLinea?,
        principal: RioLinea?,
        candidatos: List<RioLinea> = emptyList(),
        estacion: String? = null,
        km: Double? = null,
        fresca: Boolean = false,
    ): String? {
        if (cercano == null || principal == null) return null
        val metrosCercano = cercano.metros ?: return null
        if (metrosCercano > DistanciasRio.LEJOS_M) return null
        if (!principal.suelta && principal.id != null && principal.id == cercano.id) return null
        val cual = cual(principal.nombre)
        val est = estacion?.takeIf { it.isNotEmpty() }
        fun lugar(deAna: Boolean): String {
            val donde = listOfNotNull(
                est?.let { "estación $it${if (deAna) " de ANA" else ""}" },
                km?.takeIf { it.isFinite() }?.let { "a ${DistanciasRio.textoMetros(it * 1000)}" },
            )
            return "$cual${if (donde.isNotEmpty()) ", ${donde.joinToString(", ")}" else ""}."
        }
        val resto = lugar(true)
        if (principal.suelta) return if (fresca) "La medición más cercana: $resto" else "La estación de ANA más cercana: ${lugar(false)}"
        val masCerca = candidatos.filter { r ->
            r !== principal && r.id != principal.id && r.metros != null && principal.metros != null && r.metros < principal.metros
        }
        if (masCerca.isEmpty()) {
            if (fresca) return "El río con medición más cercano: $resto"
            val conEstacion = est != null || principal.conEstacion
            return if (!conEstacion && principal.conAviso) "El río más cercano con aviso hidrológico de SENAMHI: ${lugar(true)}"
            else "El río con estación de ANA más cercano: ${lugar(false)}"
        }
        // a igual nivel manda el vigilado (PrincipalZona.elegir); con otro vigilado mas cerca, solo el nivel
        if (!principal.trazado && masCerca.any { rango(it.nivel) == rango(principal.nivel) } && masCerca.all { it.trazado }) {
            return "El río vigilado más cercano: $resto"
        }
        return "El río cercano con el nivel más alto: $resto"
    }

    /** "Río Mantaro" -> "el Mantaro"; "Quebrada Ingenio" -> "la quebrada Ingenio"; "Lago Titicaca" -> "el lago Titicaca". */
    fun cual(nombre: String?): String {
        val n0 = nombre ?: "el río"
        if (PREFIJO.containsMatchIn(n0)) return "el ${n0.replaceFirst(PREFIJO, "")}"
        // TIPO va anclado al principio: a lo mas una coincidencia
        val n = TIPO.replace(n0) { it.value.lowercase() }
        return if (n.startsWith("el ")) n else "${if (FEMENINO.containsMatchIn(n)) "la" else "el"} $n"
    }

    /** El nivel para comparar: sin peligro (sin señales, sin datos) cuenta como normal (zonaAhora.js DE_ZONA y rango). */
    private fun rango(n: Nivel?): Int = when (n) {
        Nivel.EMERGENCIA -> 3
        Nivel.ALERTA -> 2
        Nivel.AVISO -> 1
        else -> 0
    }
}
