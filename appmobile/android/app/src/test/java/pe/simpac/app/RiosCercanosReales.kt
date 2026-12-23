package pe.simpac.app

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.TrazoRio

/**
 * Filas reales de los rios con trazo y sus zonas (test/resources/fixtures/rios_cercanos_reales.json), leidas de la base el
 * 23 dic de 2026 sin escribir nada: rio_cauce_mapa (con estaciones_senamhi) de los rios que pasan cerca de Lima, Piura,
 * Huancavelica, Ayacucho y Cajamarca, rio_cauce_zona_mapa del Rimac, el Piura y el Ichu, y el Mashcon (rio_vigilado_mapa
 * y rio_zona_mapa). Los trazos y las zonas van recortados cerca de esas capitales: la distancia y el dentro o fuera desde
 * sus centros son los mismos que con las filas enteras.
 */
object RiosCercanosReales {
    /** Los centros de las capitales (Departamentos: desde ahi mide Inicio sin GPS). */
    val LIMA = Coord(-12.0464, -77.0428)
    val PIURA = Coord(-5.1945, -80.6328)
    val HUANCAVELICA = Coord(-12.7861, -74.9736)
    val AYACUCHO = Coord(-13.1587, -74.2239)
    val CAJAMARCA = Coord(-7.1617, -78.5127)

    private val raiz: JsonObject by lazy {
        JsonSifec.parseToJsonElement(
            RiosCercanosReales::class.java.getResource("/fixtures/rios_cercanos_reales.json")!!.readText(Charsets.UTF_8),
        ).jsonObject
    }

    private inline fun <reified T> lista(json: String): List<T> =
        JsonSifec.decodeFromString(ListSerializer(kotlinx.serialization.serializer<T>()), json)

    /** rio_cauce_mapa como lo guarda Repositorio.caucesPais (la copia "cauces_pais"), en JSON. */
    val caucesJson: String by lazy { raiz["cauces"]!!.jsonArray.toString() }

    /** Las filas de rio_cauce_mapa (Repositorio.caucesPais). */
    val cauces: List<RioCauceMapa> by lazy { lista(caucesJson) }

    /** Las mismas filas como las pide Repositorio.rioResumenes. */
    val resumenes: List<RioCauceResumen> by lazy { lista(caucesJson) }

    /** Las estaciones de SENAMHI de cada trazo (Repositorio.estacionesSenamhiCauces, la copia "cauces_senamhi"), en JSON. */
    val senamhiJson: String by lazy {
        JsonArray(raiz["cauces"]!!.jsonArray.map { f ->
            JsonObject(mapOf("rio_ana" to f.jsonObject["rio_ana"]!!, "estaciones_senamhi" to f.jsonObject["estaciones_senamhi"]!!))
        }).toString()
    }

    val senamhi: List<RioCauceSenamhi> by lazy { lista(senamhiJson) }

    /** Los trazos del pais como los da Repositorio.trazosPais. */
    val trazos: Map<String, TrazoRio> by lazy { TrazoRio.deCauces(cauces, senamhi.associate { it.rio_ana to it.estaciones_senamhi }) }

    /** Las zonas estimadas de `rioAna` (rio_cauce_zona_mapa, como las guarda Repositorio.zonasCauces), en JSON. */
    fun zonasCauceJson(rioAna: String): String =
        JsonArray(raiz["zonas_cauces"]!!.jsonArray.filter { it.jsonObject["rio_ana"]!!.jsonPrimitive.content == rioAna }).toString()

    fun zonasCauce(rioAna: String): List<RioCauceZonaMapa> = lista(zonasCauceJson(rioAna))

    /** El Mashcon (rio_vigilado_mapa), con su cauce. */
    val vigilado: RioVigiladoMapa by lazy { JsonSifec.decodeFromJsonElement(RioVigiladoMapa.serializer(), raiz["vigilado"]!!) }

    /** Las zonas del Mashcon (rio_zona_mapa: las estimadas con el relieve y las del estudio INDECI-PNUD de 2005). */
    val zonasVigilado: List<RioZonaMapa> by lazy { lista(raiz["zonas_vigilado"]!!.jsonArray.toString()) }
}
