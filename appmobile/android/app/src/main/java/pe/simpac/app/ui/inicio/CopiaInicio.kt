package pe.simpac.app.ui.inicio

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CacheDisco
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.Repositorio
import pe.simpac.app.data.Resultado
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioCauceSenamhi
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.data.Snapshot
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.ReporteAna
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Senamhi
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.time.LocalDate

/**
 * Lo ultimo que el Repositorio guardo en disco para Inicio, leido sin red y sin escribir nada, para pintar la
 * pantalla al abrir la app mientras llegan la posicion y la red (arranque en frio): todo va con deCache = true y la
 * hora en que se guardo, y la pantalla dice "Datos guardados el ... Actualizando…".
 *
 * Las claves y las conversiones son las de data/Repositorio.kt (titular, alertas, pronostico, rios_resumen,
 * senales_cauces, cauces_pais y cauces_senamhi (los trazos), estaciones_senamhi, snapshot, caudales, rios_vigilados,
 * senales_rio_vigilado, lluvia_ahora, zonas_rio_vigilado, latidos, hidro_senamhi, ultima_caudal, ana_directo, el reporte
 * de ANA que leyo el telefono, zonas_cauces, las zonas del rio del pais mas cercano, y alertas_proximas, los avisos por
 * lluvias de los proximos dias, con la conversion del Repositorio: Repositorio.filasProximas): si una cambia alla, cambia aqui
 * (la prueba CopiaInicioTest las compara leyendo con el Repositorio). El Repositorio no expone su copia (un
 * `copiaGuardada(clave)` publico evitaria repetirlas).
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
        /** Las senales de los rios con trazo del pais (Repositorio.senalesCauces, la misma copia que el mapa). */
        const val SENALES_CAUCES = "senales_cauces"
        /** Los rios del pais con su trazo (Repositorio.caucesPais, la misma copia que el mapa): de ahi salen los trazos de Inicio. */
        const val CAUCES_PAIS = "cauces_pais"
        /** Las estaciones de SENAMHI de cada trazo (Repositorio.estacionesSenamhiCauces). */
        const val CAUCES_SENAMHI = "cauces_senamhi"
        /** La tabla estacion de SENAMHI, que ubica los avisos hidrologicos (Repositorio.estacionesSenamhi). */
        const val ESTACIONES_SENAMHI = "estaciones_senamhi"
        fun snapshot(apiUrl: String) = "snapshot:$apiUrl"
        const val CAUDALES = "caudales"
        const val RIOS_VIGILADOS = "rios_vigilados"
        const val SENALES_RIO_VIGILADO = "senales_rio_vigilado"
        const val LLUVIA_AHORA = "lluvia_ahora"
        const val ZONAS_RIO_VIGILADO = "zonas_rio_vigilado"
        /** Todos los latidos de la app (Salud.LATIDOS), la unica consulta de latidos de Inicio, Alertas y el mapa. */
        fun latidos() = "latidos:${Salud.LATIDOS.sorted().joinToString("|")}"
        const val HIDRO_SENAMHI = "hidro_senamhi"
        fun ultimaCaudal(departamento: String? = null) = "ultima_caudal:${departamento ?: ""}"
        /** El reporte de ANA de `fecha` que leyo el telefono (Repositorio.anaDirecto: AnaDirecta.clave). */
        fun anaDirecto(fecha: LocalDate) = AnaDirecta.clave(fecha)
        /** Las zonas estimadas de los rios del pais pedidos (Repositorio.zonasCauces): sin repetir, en orden, separados por "|". */
        fun zonasCauces(riosAna: List<String>) = "zonas_cauces:${riosAna.filter { it.isNotBlank() }.distinct().sorted().joinToString("|")}"
        /** Los avisos por lluvias que empiezan en los proximos dias (Repositorio.alertasProximas). */
        const val ALERTAS_PROXIMAS = Repositorio.CLAVE_PROXIMAS
    }

    companion object {
        /** El radio de la caja del pronostico (el ViewModel pide repo.pronostico(Geo.cajaAlrededor(centro, 80 km))). */
        const val RADIO_PRONOSTICO_KM = 80.0
    }

    /**
     * Lo guardado para `departamento` con centro `centro`, o null si no hay ni el resumen ni las alertas (sin eso no
     * hay nada que mostrar). Lo que no esta guardado queda NoPedida (la pantalla lo muestra como "cargando", nunca
     * como vacio). Con caudal_actual sin ANA al dia, sus caudales son la union con lo que el telefono leyo de ANA (las
     * copias de su reporte de ayer y de hoy), como Repositorio.caudalesConAna.
     */
    suspend fun leer(
        departamento: String, centro: Coord, apiUrl: String, porGps: Boolean = false, gps: EstadoGps = EstadoGps.SIN_USAR,
        ahoraMs: Long = System.currentTimeMillis(),
    ): DatosInicio? {
        val titular = uno(Claves.titular(departamento)) { lista<TitularZona>(it).firstOrNull() }
        val alertas = uno(Claves.ALERTAS) { lista<AlertaActual>(it) }
        if (titular == null && alertas == null) return null
        // los rios con trazo del pais, sus senales y sus trazos (Semaforo.zona elige los del departamento y busca tu rio
        // entre todos); sin la lista de rios no se usan. Sin copia de los trazos la red de SENAMHI no da la calma
        val resumenes = uno(Claves.RIOS_RESUMEN) { lista<RioCauceResumen>(it) }
        val senalesRios: Consulta<List<RioCauceSenal>> =
            if (resumenes == null) Consulta.NoPedida else bien(uno(Claves.SENALES_CAUCES) { lista<RioCauceSenal>(it).map(Senamhi::conUrlActual) })
        // los trazos, como Repositorio.trazosPais: de la copia de los rios del pais y de las estaciones de SENAMHI de cada uno
        val trazos: Consulta<Map<String, TrazoRio>> = if (resumenes == null) Consulta.NoPedida else {
            val senamhi = uno(Claves.CAUCES_SENAMHI) { lista<RioCauceSenamhi>(it) }?.dato?.associate { it.rio_ana to it.estaciones_senamhi }
            bien(uno(Claves.CAUCES_PAIS) { TrazoRio.deCauces(lista<RioCauceMapa>(it), senamhi) })
        }
        val caudales = uno(Claves.CAUDALES) { lista<CaudalActual>(it) }
        // los de la zona (Salud.SERVICIOS), como InicioViewModel: la copia guarda todos los de la app
        val latidos = uno(Claves.latidos()) { lista<Latido>(it).filter { l -> l.servicio in Salud.SERVICIOS } }
        val ana = caudales?.let { conAna(it, latidos, ahoraMs) }
        val d = DatosInicio(
            departamento = departamento,
            centro = centro,
            porGps = porGps,
            gps = gps,
            titular = bien(titular),
            alertas = bien(alertas),
            caudales = bien(caudales?.let { c -> ana?.let { c.copy(dato = it.caudales) } ?: c }),
            anaDirecta = ana,
            vigilados = bien(uno(Claves.RIOS_VIGILADOS) { lista<RioVigiladoMapa>(it) }),
            senalesVigilados = bien(uno(Claves.SENALES_RIO_VIGILADO) { lista<RioSenal>(it).map(Senamhi::conUrlActual) }),
            rios = bien(resumenes),
            senalesRios = senalesRios,
            trazos = trazos,
            // sin copia de la tabla de estaciones, ArmadoInicio la da por "aun no llega" (la zona no afirma calma)
            estaciones = bien(uno(Claves.ESTACIONES_SENAMHI) { TablaEstaciones(lista<EstacionSenamhi>(it)) }),
            zonasVigilado = bien(uno(Claves.ZONAS_RIO_VIGILADO) { lista<RioZonaMapa>(it) }),
            pronostico = bien(uno(Claves.pronostico(centro)) { lista<PronosticoVigente>(it).map(Senamhi::conUrlActual) }),
            snapshot = bien(uno(Claves.snapshot(apiUrl)) { JsonSifec.decodeFromString(Snapshot.serializer(), it) }),
            lluvia = bien(uno(Claves.LLUVIA_AHORA) { lista<LluviaSenamhiActual>(it) }),
            latidos = bien(latidos),
            hidroSenamhi = bien(uno(Claves.HIDRO_SENAMHI) { lista<HidroSenamhiActual>(it) }),
            ultimaPais = bien(uno(Claves.ultimaCaudal()) { lista<LecturaCaudalBreve>(it).firstOrNull() }),
            ultimaDepto = bien(uno(Claves.ultimaCaudal(departamento)) { lista<LecturaCaudalBreve>(it).firstOrNull() }),
            // la linea de lo que viene: las filas que todavia no empiezan (ArmadoInicio las mira con la hora de ahora)
            proximas = bien(uno(Claves.ALERTAS_PROXIMAS) { Repositorio.filasProximas(it) }),
        )
        // las zonas estimadas del rio del pais mas cercano, si estan guardadas (Inicio las pide en un segundo paso: la copia
        // del arranque ya las pinta). El mas cercano sale de los trazos guardados, como en ArmadoInicio
        val cercano = ArmadoInicio.cercaDe(d, d.vigilados.dato?.let { Rios.vigiladosDe(it, departamento) }.orEmpty()).cercano
            ?.takeIf { it.trazado && it.metros <= DistanciasRio.LEJOS_M } ?: return d
        val zonas = uno(Claves.zonasCauces(listOf(cercano.id))) { lista<RioCauceZonaMapa>(it) } ?: return d
        return d.copy(zonasCercano = Consulta.Bien(zonas), idZonasCercano = cercano.id)
    }

    private fun <T> bien(r: Resultado<T>?): Consulta<T> = if (r == null) Consulta.NoPedida else Consulta.Bien(r)

    /**
     * caudal_actual guardado con lo que el telefono leyo de ANA (las copias de su reporte de ayer y de hoy), si el servidor
     * no la tenia al dia (AnaDirecta.necesita): la union de AnaDirecta.unir, como Repositorio.caudalesConAna. null si no
     * hacia falta.
     */
    private suspend fun conAna(servidor: Resultado<List<CaudalActual>>, latidos: Resultado<List<Latido>>?, ahoraMs: Long): CaudalesAna? {
        if (!AnaDirecta.necesita(servidor.dato, latidos?.dato, latidos?.obtenidoEn, ahoraMs)) return null
        val hoy = Tiempo.hoyPeru(ahoraMs)
        return AnaDirecta.unir(servidor.dato, AnaDirecta.lectura(reporteAna(hoy.minusDays(1)), reporteAna(hoy)))
    }

    /** La copia del reporte de ANA de `fecha` (sin copia o ilegible, en error: no cuenta). */
    private suspend fun reporteAna(fecha: LocalDate): ReporteAna =
        uno(Claves.anaDirecto(fecha)) { AnaDirecta.filas(it) }?.let { AnaDirecta.reporte(fecha, it.dato, it.obtenidoEn, deCache = true) }
            ?: AnaDirecta.sinReporte(fecha)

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
