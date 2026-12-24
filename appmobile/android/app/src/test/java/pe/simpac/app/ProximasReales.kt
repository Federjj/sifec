package pe.simpac.app

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.dominio.Tiempo

/**
 * Las filas reales de test/resources/fixtures/alertas_proximas_reales.json: los avisos de SENAMHI por lluvias que
 * empezaban en los 3 dias siguientes, leidos de la tabla alerta el 23 dic de 2026 a las 13:46 (hora del Peru) con el lector
 * de PostgREST (sin escribir nada; la consulta va en el mismo archivo), en el orden de la consulta y recortados a Cajamarca
 * y a algunos departamentos de los avisos 532 y 533. En Cajamarca, el 533: el jueves 24 amarillo (82 % de sus estaciones de
 * lluvia, con la ciudad), naranja (51 %, con la ciudad) y rojo (12 %, sin la ciudad); el viernes 25 amarillo y naranja (30
 * %, sin la ciudad); el sabado 26 amarillo.
 */
object ProximasReales {
    private val raiz: JsonObject by lazy {
        val texto = ProximasReales::class.java.getResource("/fixtures/alertas_proximas_reales.json")!!.readText(Charsets.UTF_8)
        JsonSifec.parseToJsonElement(texto).jsonObject
    }

    /** Cuando se leyeron: las 13:46 del miercoles 23 dic de 2026 en el Peru. */
    val LEIDO: Long by lazy { Tiempo.parsearMs(raiz.getValue("leido_en").jsonPrimitive.content)!! }

    /** Las filas como las convierte Repositorio.alertasProximas, en el orden de la consulta (desde e id). */
    val filas: List<AlertaActual> by lazy { JsonSifec.decodeFromJsonElement<List<AlertaActual>>(raiz.getValue("filas")) }

    /** Las mismas filas como las devuelve PostgREST (un arreglo JSON). */
    val json: String by lazy { raiz.getValue("filas").toString() }

    /** Las filas de un departamento. */
    fun de(departamento: String): List<AlertaActual> = filas.filter { it.zona == departamento }
}
