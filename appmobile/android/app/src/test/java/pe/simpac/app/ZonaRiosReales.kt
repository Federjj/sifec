package pe.simpac.app

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.TrazoRio

/**
 * Filas reales de los rios de Arequipa, Huancavelica y Lima (test/resources/fixtures/zona_rios_reales.json), leidas de la
 * base el 23 dic de 2026 sin escribir nada: rio_cauce_mapa (con estaciones_senamhi) de los rios de esos departamentos y de
 * los que pasan a 60 km o menos de sus capitales, y su rio_cauce_senal (vacia: el servidor no recibe los caudales de ANA
 * desde el 19 dic). Los trazos van recortados cerca de las capitales y de las estaciones de ANA de cada rio: la distancia
 * desde las capitales y la estacion de cada rio son las mismas que con las filas enteras. Con los caudales que lee el
 * telefono (CopiasAna) son lo que veia Inicio el 22 y 23 dic.
 */
object ZonaRiosReales {
    /** Los centros de las capitales (Departamentos: desde ahi mide Inicio sin GPS). */
    val AREQUIPA = Coord(-16.409, -71.5375)
    val HUANCAVELICA = Coord(-12.7861, -74.9736)
    val LIMA = Coord(-12.0464, -77.0428)

    private val raiz: JsonObject by lazy {
        JsonSifec.parseToJsonElement(
            ZonaRiosReales::class.java.getResource("/fixtures/zona_rios_reales.json")!!.readText(Charsets.UTF_8),
        ).jsonObject
    }

    private inline fun <reified T> lista(json: String): List<T> =
        JsonSifec.decodeFromString(ListSerializer(kotlinx.serialization.serializer<T>()), json)

    private val caucesJson: String by lazy { raiz["cauces"]!!.jsonArray.toString() }

    /** Las filas de rio_cauce_mapa (Repositorio.caucesPais). */
    val cauces: List<RioCauceMapa> by lazy { lista(caucesJson) }

    /** Las mismas filas como las pide Repositorio.rioResumenes. */
    val resumenes: List<RioCauceResumen> by lazy { lista(caucesJson) }

    /** rio_cauce_senal de esos rios. */
    val senales: List<RioCauceSenal> by lazy { lista(raiz["senales"]!!.jsonArray.toString()) }

    private val senamhi: List<RioCauceSenamhi> by lazy {
        lista(
            JsonArray(raiz["cauces"]!!.jsonArray.map { f ->
                JsonObject(mapOf("rio_ana" to f.jsonObject["rio_ana"]!!, "estaciones_senamhi" to f.jsonObject["estaciones_senamhi"]!!))
            }).toString(),
        )
    }

    /** Los trazos del pais como los da Repositorio.trazosPais. */
    val trazos: Map<String, TrazoRio> by lazy { TrazoRio.deCauces(cauces, senamhi.associate { it.rio_ana to it.estaciones_senamhi }) }
}
