package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.data.Snapshot
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Senamhi

/**
 * Lo ultimo que el Repositorio guardo en disco para Inicio, leido sin red y sin escribir nada, para pintar la
 * pantalla al abrir la app mientras llegan la posicion y la red (arranque en frio): todo va con deCache = true y la
 * hora en que se guardo, y la pantalla dice "Datos guardados el ... Actualizando…".
 *
 * Las claves y las conversiones son las de data/Repositorio.kt (titular, alertas, pronostico, rios_resumen, senales,
 * snapshot, caudales, rios_vigilados, senales_rio_vigilado, lluvia_ahora, zonas_rio_vigilado, latidos, hidro_senamhi y
 * ultima_caudal): si una cambia alla,
 * cambia aqui (la prueba CopiaInicioTest las compara leyendo con el Repositorio). El Repositorio no expone su copia
 * (un `copiaGuardada(clave)` publico evitaria repetirlas).
 *
 * El aviso de huaicos de SENAMHI (quebrada_en) no tiene copia: su punto puede ser la posicion de la persona, que no
 * se guarda. Mientras llega, Inicio muestra su esqueleto.
 */
class CopiaInicio(private val cache: CacheDisco) {

    /** Las claves de la cache del Repositorio que usa Inicio. */
    object Claves {
        fun titular(departamento: String) = "titular:$departamento"
        const val ALERTAS = "alertas"
        fun pronostico(centro: Coord): String {
            val caja = Geo.cajaAlrededor(centro.lat, centro.lon, RADIO_PRONOSTICO_KM)
            return "pronostico:${caja.oeste},${caja.sur},${caja.este},${caja.norte}"
        }
        const val RIOS_RESUMEN = "rios_resumen"
        fun senales(riosAna: List<String>) = "senales:${riosAna.sorted().joinToString("|")}"
        fun snapshot(apiUrl: String) = "snapshot:$apiUrl"
        const val CAUDALES = "caudales"
        const val RIOS_VIGILADOS = "rios_vigilados"
        const val SENALES_RIO_VIGILADO = "senales_rio_vigilado"
        const val LLUVIA_AHORA = "lluvia_ahora"
        const val ZONAS_RIO_VIGILADO = "zonas_rio_vigilado"
        fun latidos(servicios: List<String> = Salud.SERVICIOS) = "latidos:${servicios.sorted().joinToString("|")}"
        const val HIDRO_SENAMHI = "hidro_senamhi"
        fun ultimaCaudal(departamento: String? = null) = "ultima_caudal:${departamento ?: ""}"
    }

    companion object {
        /** El radio de la caja del pronostico (el ViewModel pide repo.pronostico(Geo.cajaAlrededor(centro, 80 km))). */
        const val RADIO_PRONOSTICO_KM = 80.0
    }

    /**
     * Lo guardado para `departamento` con centro `centro`, o null si no hay ni el resumen ni las alertas (sin eso no
     * hay nada que mostrar). Lo que no esta guardado queda NoPedida (la pantalla lo muestra como "cargando", nunca
     * como vacio).
     */
    suspend fun leer(departamento: String, centro: Coord, apiUrl: String, porGps: Boolean = false, gps: EstadoGps = EstadoGps.SIN_USAR): DatosInicio? {
        val titular = uno(Claves.titular(departamento)) { lista<TitularZona>(it).firstOrNull() }
        val alertas = uno(Claves.ALERTAS) { lista<AlertaActual>(it) }
        if (titular == null && alertas == null) return null
        val resumenes = uno(Claves.RIOS_RESUMEN) { Rios.delDepartamento(lista<RioCauceResumen>(it), departamento) }
        val senalesRios: Consulta<List<RioCauceSenal>> = when (val r = resumenes) {
            null -> Consulta.NoPedida
            else -> {
                val ids = r.dato.map { it.rio_ana }
                if (ids.isEmpty()) Consulta.Bien(Resultado(emptyList(), r.obtenidoEn, true))
                else bien(uno(Claves.senales(ids)) { lista<RioCauceSenal>(it).map(Senamhi::conUrlActual) })
            }
        }
        return DatosInicio(
            departamento = departamento,
            centro = centro,
            porGps = porGps,
            gps = gps,
            titular = bien(titular),
            alertas = bien(alertas),
            caudales = bien(uno(Claves.CAUDALES) { lista<CaudalActual>(it) }),
            vigilados = bien(uno(Claves.RIOS_VIGILADOS) { lista<RioVigiladoMapa>(it) }),
            senalesVigilados = bien(uno(Claves.SENALES_RIO_VIGILADO) { lista<RioSenal>(it).map(Senamhi::conUrlActual) }),
            rios = bien(resumenes),
            senalesRios = senalesRios,
            zonasVigilado = bien(uno(Claves.ZONAS_RIO_VIGILADO) { lista<RioZonaMapa>(it) }),
            pronostico = bien(uno(Claves.pronostico(centro)) { lista<PronosticoVigente>(it).map(Senamhi::conUrlActual) }),
            snapshot = bien(uno(Claves.snapshot(apiUrl)) { JsonSifec.decodeFromString(Snapshot.serializer(), it) }),
            lluvia = bien(uno(Claves.LLUVIA_AHORA) { lista<LluviaSenamhiActual>(it) }),
            latidos = bien(uno(Claves.latidos()) { lista<Latido>(it) }),
            hidroSenamhi = bien(uno(Claves.HIDRO_SENAMHI) { lista<HidroSenamhiActual>(it) }),
            ultimaPais = bien(uno(Claves.ultimaCaudal()) { lista<LecturaCaudalBreve>(it).firstOrNull() }),
            ultimaDepto = bien(uno(Claves.ultimaCaudal(departamento)) { lista<LecturaCaudalBreve>(it).firstOrNull() }),
        )
    }

    private fun <T> bien(r: Resultado<T>?): Consulta<T> = if (r == null) Consulta.NoPedida else Consulta.Bien(r)

    /** La copia de una clave convertida como la convierte el Repositorio; null si no hay o ya no se entiende. */
    private suspend fun <T> uno(clave: String, convertir: (String) -> T): Resultado<T>? {
        val (cuerpo, guardadoEn) = cache.leer(clave) ?: return null
        return try {
            Resultado(convertir(cuerpo), guardadoEn, true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private inline fun <reified T> lista(cuerpo: String): List<T> = JsonSifec.decodeFromString(ListSerializer(serializer<T>()), cuerpo)
}
