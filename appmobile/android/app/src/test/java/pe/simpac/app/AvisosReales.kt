package pe.simpac.app

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.TrazoRio

/**
 * Las filas reales de test/resources/fixtures/avisos_hidro_reales.json, leidas el 22 dic de 2026 con el lector de
 * PostgREST (sin escribir nada en la base; las consultas van en el mismo archivo): los rios Cajamarca, Chilete, Chonta,
 * Namora, Chunchuca (el trazo se llama Huayllabamba) y Ucayali con sus trazos (el del Ucayali, recortado a sus tramos
 * junto a Requena), sus estaciones de SENAMHI, los avisos hidrologicos 1949 (estacion CACAO, ce 220405) y 1924 (estacion
 * REQUENA, ce 250101), filas de la tabla estacion y la ultima lectura de ANA de Cacao, Mashcon, Jesus Tunel y Requena
 * antes del corte del 19 dic.
 */
object AvisosReales {
    private val raiz: JsonObject by lazy {
        val texto = AvisosReales::class.java.getResource("/fixtures/avisos_hidro_reales.json")!!.readText(Charsets.UTF_8)
        JsonSifec.parseToJsonElement(texto).jsonObject
    }

    /** rio_cauce_mapa como lo lee Repositorio.caucesPais (con cauce_lejos y km). */
    val cauces: List<RioCauceMapa> by lazy { JsonSifec.decodeFromJsonElement<List<RioCauceMapa>>(raiz.getValue("rio_cauce_mapa")) }

    /** rio_cauce_mapa.estaciones_senamhi de esos rios (Repositorio.estacionesSenamhiCauces). */
    val senamhiCauces: List<RioCauceSenamhi> by lazy { JsonSifec.decodeFromJsonElement<List<RioCauceSenamhi>>(raiz.getValue("estaciones_senamhi")) }

    /** rio_cauce_senal del Chunchuca y del Ucayali, con sus avisos hidrologicos. */
    val senales: List<RioCauceSenal> by lazy { JsonSifec.decodeFromJsonElement<List<RioCauceSenal>>(raiz.getValue("rio_cauce_senal")) }

    /** Filas de la tabla estacion de SENAMHI (cod, nombre, lat, lon). */
    val estaciones: List<EstacionSenamhi> by lazy { JsonSifec.decodeFromJsonElement<List<EstacionSenamhi>>(raiz.getValue("estacion")) }

    /** La ultima lectura de ANA (lectura_caudal) de Cacao, Mashcon, Jesus Tunel y Requena, del 18 dic. */
    val lecturas: List<CaudalActual> by lazy { JsonSifec.decodeFromJsonElement<List<CaudalActual>>(raiz.getValue("lectura_caudal")) }

    /** Los trazos como los arma el Repositorio (TrazoRio.deCauces con las estaciones de SENAMHI de cada uno). */
    val trazos: Map<String, TrazoRio> by lazy { TrazoRio.deCauces(cauces, senamhiCauces.associate { it.rio_ana to it.estaciones_senamhi }) }

    /** Los rios con trazo como los recibe Semaforo.zona (con su largo, km). */
    val resumenes: List<RioCauceResumen> by lazy { cauces.map { RioCauceResumen(it.rio_ana, it.nombre, it.departamento, it.rio, it.estaciones, it.km) } }

    fun tabla(): TablaEstaciones = TablaEstaciones(estaciones)

    fun senal(rioAna: String): RioCauceSenal = senales.first { it.rio_ana == rioAna }

    fun aviso(numero: Int): AvisoHidro = senales.flatMap { it.avisos_hidro }.first { it.numero == numero }
}
