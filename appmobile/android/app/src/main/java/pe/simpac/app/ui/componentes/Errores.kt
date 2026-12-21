package pe.simpac.app.ui.componentes

import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.dominio.Tiempo

/**
 * La frase de error que ve la persona, armada en el ViewModel. Nunca el mensaje crudo de la excepcion entre
 * parentesis ("No se pudo votar (${e.message})."): podia traer un host, un codigo o el nombre de una clase, o
 * repetir lo que la base ya dice.
 */
object Errores {
    const val LO_ULTIMO = "Se muestra lo último leído."

    /**
     * `base` es lo que no se pudo hacer, sin punto ("No se pudieron leer los reportes"). Un ErrorConsulta OTRO
     * ya es la frase completa de Comunidad o Auth ("No puedes votar tu propio reporte.", "No se pudo votar.
     * Inténtalo de nuevo en un momento."): se dice tal cual, sin la base delante (con ella salia "No se pudo
     * votar. No se pudo votar. ..."). Lo demas pasa por ErrorConsulta.paraPersona: la base y el consejo segun
     * lo que fallo (revisar la conexion, intentar en un momento, actualizar la app). Sin excepcion, o con un
     * OTRO sin frase, la base y "Inténtalo de nuevo en un momento."
     */
    fun frase(e: Throwable?, base: String): String =
        if (e is ErrorConsulta && e.motivo == ErrorConsulta.Motivo.OTRO && !e.message.isNullOrBlank()) ErrorConsulta.paraPersona(e)
        else ErrorConsulta.paraPersona(e, base)

    /** La frase cuando en pantalla siguen los datos de antes: agrega "Se muestra lo último leído." */
    fun conLoUltimo(frase: String): String = "${frase.trim()} $LO_ULTIMO"

    /**
     * Aviso de una copia guardada (Resultado.deCache): la consulta fallo y se muestra lo que se guardo en el
     * telefono, con su fecha. No dice "Sin conexión": el Repositorio devuelve la copia por cualquier fallo
     * (sin red, el servicio caido, una respuesta que no se entiende).
     */
    fun copiaGuardada(obtenidoEn: Long?): String =
        if (obtenidoEn == null) "No se pudo actualizar: se muestra lo último guardado."
        else "No se pudo actualizar: se muestra lo guardado el ${Tiempo.horaCorta(obtenidoEn)}."
}
