package pe.simpac.app.ui.acudir

import pe.simpac.app.dominio.Departamentos

/** Un numero de emergencia nacional de la lista "Llama a"; `nota` es la salvedad que va debajo, si la hay. */
data class NumeroEmergencia(val numero: String, val servicio: String, val nota: String? = null)

/**
 * Numeros de emergencia nacionales (copia de frontend/src/data/emergencias.js, verificados el 14-10-2026 en
 * gob.pe). El 106 (SAMU) lleva su salvedad segun el departamento de la seccion, no fija en Cajamarca:
 * - gob.pe (https://www.gob.pe/547) lista las regiones donde se llama al 106: Amazonas, Áncash, Ayacucho,
 *   Huancavelica, Huánuco, Junín, La Libertad, Loreto, Madre de Dios, Piura, Lima Región, Tacna, Tumbes,
 *   Ucayali, Lambayeque y Pasco; la misma pagina tiene al SAMU de Lima con el 106.
 * - Andina cuenta bases del SAMU en Lima y Callao
 *   (https://andina.pe/agencia/noticia-en-caso-emergencia-como-opera-servicio-gratuito-del-samu-el-peru-1040231.aspx).
 * En los demas departamentos la nota dice solo lo que se sabe, que gob.pe no los lista; no dice que el 106 no
 * conteste, porque no hay fuente para eso.
 */
object NumerosEmergencia {
    /** Departamentos (nombre canonico de Departamentos) con SAMU segun esas fuentes; "Lima" cubre Lima Metropolitana y Lima Región. */
    val CON_SAMU: Set<String> = setOf(
        "Amazonas", "Áncash", "Ayacucho", "Huancavelica", "Huánuco", "Junín", "La Libertad", "Loreto",
        "Madre de Dios", "Piura", "Lima", "Tacna", "Tumbes", "Ucayali", "Lambayeque", "Pasco", "Callao",
    )

    /**
     * La salvedad del 106 para un departamento escrito de cualquier forma ("san martin", "LIMA METROPOLITANA");
     * null si las fuentes lo listan o si no es un departamento conocido (sin saber donde, no se afirma nada).
     */
    fun notaSamu(departamento: String?): String? {
        val nombre = Departamentos.canonico(departamento) ?: return null
        return if (nombre in CON_SAMU) null else "gob.pe no lista a $nombre entre las regiones con SAMU."
    }

    /** La lista "Llama a" para el departamento de la seccion (el de la posicion o el elegido). */
    fun lista(departamento: String?): List<NumeroEmergencia> = listOf(
        NumeroEmergencia("105", "Policía Nacional"),
        NumeroEmergencia("116", "Bomberos"),
        NumeroEmergencia("115", "Defensa Civil (INDECI)"),
        NumeroEmergencia("106", "SAMU, ambulancia", notaSamu(departamento)),
    )
}
