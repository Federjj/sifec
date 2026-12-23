package pe.simpac.app.dominio

import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Los 24 departamentos y el Callao con el nombre canonico (igual que backend/ingesta/departamentos.py
 * y titular_zona.departamento) y el centro de su capital (frontend/src/data/cities.js).
 */
data class Departamento(val nombre: String, val capital: String, val lat: Double, val lon: Double)

object Departamentos {
    // Las expresiones se compilan una sola vez: sinTildes y porNombre corren miles de veces en cada carga del mapa.
    private val MARCAS = Regex("\\p{M}+")
    private val NI_LETRA_NI_NUMERO = Regex("[^\\p{L}\\p{N}\\s]+")
    private val ESPACIOS = Regex("\\s+")
    private val NO_AZ = Regex("[^a-z]")
    private val NO_AZ_GUION = Regex("[^a-z_]")

    val TODOS: List<Departamento> = listOf(
        Departamento("Cajamarca", "Cajamarca", -7.1617, -78.5127),
        Departamento("Amazonas", "Chachapoyas", -6.2299, -77.8688),
        Departamento("Áncash", "Huaraz", -9.5278, -77.5278),
        Departamento("Apurímac", "Abancay", -13.6339, -72.8814),
        Departamento("Arequipa", "Arequipa", -16.409, -71.5375),
        Departamento("Ayacucho", "Ayacucho", -13.1587, -74.2239),
        Departamento("Callao", "Callao", -12.0566, -77.1181),
        Departamento("Cusco", "Cusco", -13.532, -71.9675),
        Departamento("Huancavelica", "Huancavelica", -12.7861, -74.9736),
        Departamento("Huánuco", "Huánuco", -9.9306, -76.2422),
        Departamento("Ica", "Ica", -14.0678, -75.7286),
        Departamento("Junín", "Huancayo", -12.0686, -75.2103),
        Departamento("La Libertad", "Trujillo", -8.1091, -79.0215),
        Departamento("Lambayeque", "Chiclayo", -6.7714, -79.8409),
        Departamento("Lima", "Lima", -12.0464, -77.0428),
        Departamento("Loreto", "Iquitos", -3.7491, -73.2538),
        Departamento("Madre de Dios", "Puerto Maldonado", -12.5933, -69.1891),
        Departamento("Moquegua", "Moquegua", -17.1934, -70.9355),
        Departamento("Pasco", "Cerro de Pasco", -10.6828, -76.2565),
        Departamento("Piura", "Piura", -5.1945, -80.6328),
        Departamento("Puno", "Puno", -15.8402, -70.0219),
        Departamento("San Martín", "Moyobamba", -6.0341, -76.9711),
        Departamento("Tacna", "Tacna", -18.0066, -70.2463),
        Departamento("Tumbes", "Tumbes", -3.5669, -80.4515),
        Departamento("Ucayali", "Pucallpa", -8.3791, -74.5539),
    )

    /** Cajamarca: foco del proyecto y zona por defecto. */
    val POR_DEFECTO: Departamento = TODOS.first()

    /**
     * Otros nombres con que algunas fuentes escriben un departamento (los mismos alias que
     * backend/ingesta/departamentos.py): Lima Metropolitana y Lima Provincias son Lima; la Provincia
     * Constitucional del Callao es el Callao. Van como letras sin tildes ni espacios (soloLetras).
     */
    private val ALIAS: Map<String, String> = mapOf(
        "limametropolitana" to "Lima", "limaprovincias" to "Lima", "limaregion" to "Lima", "regionlima" to "Lima",
        "provconstdelcallao" to "Callao", "provinciaconstitucionaldelcallao" to "Callao", "regioncallao" to "Callao",
    )

    private fun soloLetras(texto: String): String = sinTildes(texto).lowercase().replace(NO_AZ, "")

    /** Los departamentos por sus letras (soloLetras), armado una vez. */
    private val POR_LETRAS: Map<String, Departamento> by lazy { TODOS.associateBy { soloLetras(it.nombre) } }

    /**
     * Lo que ya respondio porNombre. Se pide miles de veces por carga con unos pocos nombres (el departamento de cada
     * estacion por cada rio del mapa): antes cada pedido normalizaba los 25 departamentos y el mapa tardaba minutos en
     * un telefono lento. Son nombres de departamentos y listas de ellos; si pasan de 1000, se vacia.
     */
    private class Hallado(val departamento: Departamento?)
    private val hallados = ConcurrentHashMap<String, Hallado>()

    /** El departamento por su nombre, sin importar tildes, mayusculas, espacios ni puntuacion, ni los alias conocidos. */
    fun porNombre(nombre: String?): Departamento? {
        if (nombre.isNullOrBlank()) return null
        hallados[nombre]?.let { return it.departamento }
        val letras = soloLetras(nombre)
        val buscado = ALIAS[letras]?.let { soloLetras(it) } ?: letras
        val departamento = POR_LETRAS[buscado]
        if (hallados.size > 1000) hallados.clear()
        hallados[nombre] = Hallado(departamento)
        return departamento
    }

    /** El nombre canonico ("Huánuco") de un nombre escrito de cualquier forma; null si no es un departamento. */
    fun canonico(nombre: String?): String? = porNombre(nombre)?.nombre

    /**
     * Clave para comparar nombres de lugares escritos por fuentes distintas: sin tildes, en minusculas, sin
     * puntuacion y con un solo espacio ("  Huánuco." -> "huanuco", "San  Martín" -> "san martin").
     */
    fun clave(nombre: String?): String = sinTildes(nombre ?: "").lowercase().trim()

    /**
     * Si dos nombres son el mismo departamento: por su nombre canonico (con alias) o, si alguno no es un
     * departamento conocido, por su clave. "Huánuco" = "HUANUCO"; "Ica" no es "Huancavelica".
     */
    fun mismo(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val ca = canonico(a)
        val cb = canonico(b)
        return if (ca != null && cb != null) ca == cb else clave(a) == clave(b)
    }

    /**
     * Clave para agrupar por departamento: el nombre canonico si es un departamento conocido y, si no, su clave con "~"
     * delante. Dos nombres son el mismo departamento (mismo) si y solo si sus claves son iguales: con la misma clave
     * tienen las mismas letras y, por eso, el mismo nombre canonico. null si esta vacio.
     */
    fun claveDepto(nombre: String?): String? {
        if (nombre.isNullOrBlank()) return null
        return canonico(nombre) ?: ("~" + clave(nombre))
    }

    /**
     * Si `departamento` esta en una lista de departamentos separada por comas, como la de rio_cauce_mapa
     * ("Huánuco, Loreto, San Martín"). Compara nombre por nombre, nunca por pedazos: "Ica" no esta en
     * "Huancavelica".
     */
    fun enLista(lista: String?, departamento: String): Boolean =
        (lista ?: "").split(',', ';').any { mismo(it.trim(), departamento) }

    /** El departamento cuya capital queda mas cerca (respaldo cuando no se puede consultar las estaciones). */
    fun masCercano(lat: Double, lon: Double): Departamento =
        TODOS.minByOrNull { Geo.distanciaKm(lat, lon, it.lat, it.lon) } ?: POR_DEFECTO

    /**
     * Tema de FCM del departamento (contrato con el backend): "zona_" + nombre en minusculas, sin tildes,
     * con los espacios como guion bajo. "La Libertad" -> "zona_la_libertad", "Áncash" -> "zona_ancash".
     */
    fun slugTema(nombre: String): String {
        val base = sinTildes(nombre).lowercase().trim().replace(ESPACIOS, "_").replace(NO_AZ_GUION, "")
        return "zona_$base"
    }

    /** Tema nacional (todas las zonas). */
    const val TEMA_PAIS = "pais"

    /**
     * El texto sin tildes ni puntuacion, con un solo espacio entre palabras: "Bigote." -> "Bigote",
     * "Tingo  María" -> "Tingo Maria", "Sta.Rosa" -> "Sta Rosa". La puntuacion pasa a espacio (y no se borra)
     * para no pegar palabras. Conserva mayusculas y minusculas. Asi se emparejan nombres de rios y
     * estaciones que las fuentes escriben distinto (ANA trae 'Bigote.' con punto final).
     */
    fun sinTildes(texto: String): String =
        Normalizer.normalize(texto, Normalizer.Form.NFD)
            .replace(MARCAS, "")
            .replace(NI_LETRA_NI_NUMERO, " ")
            .replace(ESPACIOS, " ")
            .trim()
}
