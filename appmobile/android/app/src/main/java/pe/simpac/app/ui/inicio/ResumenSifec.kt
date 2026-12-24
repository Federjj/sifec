package pe.simpac.app.ui.inicio

/**
 * El detalle del resumen de SIFEC (titular_zona.detalle) sin lo que la tarjeta "Tu zona ahora" ya dice (la web:
 * zonaAhora.js resumenServidor y lenguaje.js resumenSinRepetir). El detalle del servidor repite su titular y puede
 * repetir el chip de lo que marca SENAMHI ("SENAMHI marca en naranja su estación Huallape, del río Chinchipe") o la
 * nota del corte de ANA: cada oracion se lee una sola vez.
 */
object ResumenSifec {
    /**
     * Las oraciones que dicen el corte largo de ANA, con estas u otras palabras (zonaAhora.js CORTE_ANA): en un corte
     * largo la tarjeta lo dice una sola vez.
     */
    val CORTE_ANA = Regex(
        "caudales de ANA no llegan a SIFEC|\\bANA no respond|\\bANA no publica datos|\\bANA no envía|" +
            "no llegan (?:datos nuevos|mediciones(?: recientes)?) de ANA|sin datos de ANA",
        RegexOption.IGNORE_CASE,
    )

    // Sin la bandera (?U): las expresiones de Android (ICU) no la aceptan y la clase no se podria cargar (la app se cerraba
    // al armar Inicio). El espacio se nombra a mano (\s, el duro U+00A0 y los finos U+2007 y U+202F) para que en el
    // telefono y en las pruebas de la JVM se corte igual que el \s de la web.
    private const val ESPACIO = "\\s\\u00A0\\u2007\\u202F"
    private val FIN_DE_ORACION = Regex("([.!?])[$ESPACIO]+(?=[^a-záéíóúñü$ESPACIO])")
    private val ESPACIOS = Regex("\\s+")
    private val PUNTO_FINAL = Regex("[.!?]+$")
    // la lectura de ANA que confirmaron telefonos con la app, tambien ("según lo que teléfonos leyeron de ANA", el corto)
    private val FUENTE_AL_FINAL = Regex(
        ",?\\s+(?:según (?:ana|senamhi)(?: y (?:ana|senamhi))?|\\((?:ana|senamhi)\\)|" +
            "según lo que teléfonos(?: con la app sifec)? leyeron de ana|\\(ana, desde teléfonos con la app sifec\\))$",
    )

    /** Las oraciones de un texto: corta tras ". " (o "! ", "? ") cuando sigue algo que no es minuscula (lenguaje.js). */
    fun oraciones(texto: String?): List<String> =
        (texto ?: "").trim().replace(FIN_DE_ORACION, "$1\n").split("\n").filter { it.isNotEmpty() }

    /**
     * La misma oracion aunque cambien los espacios, las mayusculas, el "En " del principio ("En Cajamarca: 3 avisos..."
     * y "Cajamarca: 3 avisos...") o la fuente nombrada al final ("... según ANA"). Solo para comparar.
     */
    fun clave(oracion: String): String =
        oracion.lowercase().replace(ESPACIOS, " ").removePrefix("en ").trim()
            .replace(PUNTO_FINAL, "").replace(FUENTE_AL_FINAL, "").trim()

    /**
     * El detalle sin las oraciones que ya estan a la vista (`yaDicho`: el titular de la tarjeta, sus chips, sus lineas y
     * sus notas), sin las repetidas y, con `omitirCorte` (corte largo de ANA), sin las que lo dicen con otras palabras.
     * Tampoco la oracion con la que empieza, antes de su ";", una frase a la vista: el titular corto del servidor es su
     * titular y lo que falta ("Cajamarca: 2 avisos de SENAMHI por lluvias (el más alto, amarillo); ríos sin datos de
     * ANA desde el 19 dic."). null si no queda nada nuevo.
     */
    fun sinRepetir(detalle: String?, yaDicho: List<String?>, omitirCorte: Boolean = false): String? {
        val visibles = yaDicho.filterNotNull().flatMap { oraciones(it) }.map { clave(it) }
        val vistas = visibles.toMutableSet()
        val salida = mutableListOf<String>()
        for (o in oraciones(detalle)) {
            val k = clave(o)
            if (k in vistas || visibles.any { it.startsWith("$k;") } || (omitirCorte && CORTE_ANA.containsMatchIn(o))) continue
            vistas += k
            salida += o
        }
        return salida.joinToString(" ").ifBlank { null }
    }
}
