package pe.simpac.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Las expresiones regulares de la app corren en el telefono con ICU, no con el motor de la JVM de estas pruebas. Lo que
 * la JVM acepta y ICU no (la bandera (?U) o Pattern.UNICODE_CHARACTER_CLASS, Pattern.CANON_EQ, las clases \p{javaXxx})
 * pasa todas las pruebas y en el telefono cierra la app apenas se carga la clase: le paso a ResumenSifec antes de
 * publicar la 2.3. Esta prueba revisa el codigo fuente de la app.
 */
class ExpresionesAndroidTest {
    private val prohibidas = listOf(
        "(?U)" to "la bandera (?U)",
        "UNICODE_CHARACTER_CLASS" to "Pattern.UNICODE_CHARACTER_CLASS",
        "CANON_EQ" to "Pattern.CANON_EQ",
        "\\p{java" to "una clase \\p{javaXxx} de Java",
    )

    @Test
    fun ninguna_expresion_usa_algo_que_android_no_acepta() {
        val raiz = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
            ?: error("no se encontro src/main/java desde ${File(".").absolutePath}")
        val archivos = raiz.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no se leyo el codigo de la app", archivos.size > 50)
        val hallados = archivos.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, linea ->
                val codigo = linea.substringBefore("//")
                prohibidas.firstOrNull { (texto, _) -> texto in codigo }?.let { (_, que) -> "${f.relativeTo(raiz)}:${i + 1} usa $que" }
            }
        }
        assertTrue("Android (ICU) no acepta:\n" + hallados.joinToString("\n"), hallados.isEmpty())
    }
}
