package pe.simpac.app.dominio

import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.Latido
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.TitularZona
import pe.simpac.app.ui.inicio.DistanciasRio

/**
 * Lo que un rio dice para la zona: el nivel que suma al semaforo (null = se nombra pero no sube la zona), la frase
 * que lo explica y, para un aviso hidrologico, donde queda su estacion.
 */
data class AporteRio(val nivel: Nivel?, val frase: String, val detalle: String? = null)

/**
 * Lo que entra al semaforo de una zona: cada consulta tal como llego, null si no se pudo leer (o, con `leyendo`, si
 * aun no se leyo). Inicio (ArmadoInicio) y el chip del mapa (MapaViewModel) arman esto con sus consultas y llaman a
 * Semaforo.zona: con los mismos datos dicen el mismo nivel.
 */
data class EntradaZona(
    val departamento: String,
    /** Desde donde se mide lo cercano (Semaforo.RADIO_LOCAL_KM): la posicion del GPS o el centro de la capital. */
    val centro: Coord,
    /** alerta_actual del pais (el departamento se filtra aqui). */
    val alertas: List<AlertaActual>?,
    val caudales: List<CaudalActual>?,
    val vigilados: List<RioVigiladoMapa>?,
    val senalesVigilados: List<RioSenal>?,
    /** rio_cauce_mapa sin geometria, del pais o ya del departamento (se filtra con Rios.delDepartamento). */
    val rios: List<RioCauceResumen>?,
    /** rio_cauce_senal, del pais o de los rios del departamento (se usan solo las de sus rios). */
    val senalesRios: List<RioCauceSenal>?,
    val lluvia: List<LluviaSenamhiActual>?,
    /** Latidos de las tareas del worker (Salud.SERVICIOS). */
    val latidos: List<Latido>?,
    /** Cuando se leyeron los latidos: una copia guardada mide su antiguedad contra su propia hora, no contra ahora. */
    val latidosEnMs: Long? = null,
    /**
     * hidro_senamhi_actual del pais (la red hidrometrica de SENAMHI); null si no se pudo leer o aun no se leyo: entonces
     * no se sabe si el departamento tiene rios y la falla del lector hidrologico cuenta (como la web).
     */
    val hidro: List<HidroSenamhiActual>? = emptyList(),
    /**
     * La ultima lectura de ANA del historial (lectura_caudal, con nivel de alerta) del pais y del departamento, cuando
     * caudal_actual (solo ayer y hoy) no tiene ninguna: dice desde cuando no llegan sus caudales y que el departamento
     * tiene rios de ANA (sin ella, la lluvia de SENAMHI lo daba por "Normal").
     */
    val respaldoPaisMs: Long? = null,
    val respaldoDeptoMs: Long? = null,
    /**
     * La ultima lectura del historial del departamento se leyo, o no hacia falta (caudal_actual tiene alguna de sus
     * estaciones). false si hacia falta y fallo (o aun no se leyo): sin ella no se sabe si el departamento tiene rios de
     * ANA y la lluvia no lo puede dar por "Normal" (usePanorama errorRios).
     */
    val respaldoDeptoLeido: Boolean = true,
    /** Lo que falta aun se esta leyendo (la copia guardada del arranque, mientras llega la red): no "no se pudo leer". */
    val leyendo: Boolean = false,
    val ahoraMs: Long = System.currentTimeMillis(),
)

/** Lo que se sabe de los rios de ANA de la zona: decide si la calma se puede afirmar y como se explica. */
enum class RiosZona {
    /** Hay estaciones de ANA del departamento con nivel de alerta de crecida medidas en la ventana (30 h, o 3 h con ANA atrasada). */
    CUBIERTOS,
    /** caudal_actual (o la lista de rios, si sin ella no se sabe que hay) no se pudo leer. */
    SIN_LEER,
    /** Aun no se leyo (la copia del arranque no la tiene). */
    PENDIENTES,
    /** El departamento tiene rios con estaciones de ANA, pero ninguna midio en la ventana (ANA no envia). */
    ANA_SIN_DATOS,
    /** ANA midio, pero las estaciones medidas solo tienen nivel de alerta por rio bajo (vaciante). */
    SOLO_BAJAS,
    /** ANA midio rios del departamento, pero ninguna estacion medida tiene nivel de alerta aqui. */
    SIN_UMBRAL,
    /** El departamento no tiene rios ni estaciones de ANA con nivel de alerta que SIFEC conozca. */
    SIN_ESTACIONES,
}

/**
 * La zona de ahora (Semaforo.zona): el nivel del semaforo y lo que lo explica. `cobertura` es null si no se pudieron
 * leer los rios; `ventanaH`, cuantas horas vale una lectura de ANA (30, o 3 con ANA atrasada).
 */
data class ZonaAhora(
    val departamento: String,
    val nivel: Nivel,
    /** Las alertas oficiales del departamento ordenadas, sin las vencidas; null si no se pudieron leer. */
    val alertasZona: List<AlertaActual>?,
    /** Los rios de la zona (vigilados y con trazo) con su estado, como los muestra Inicio. */
    val rios: List<RioResumen>,
    /** Lo que suma cada rio vigilado del departamento (por id). */
    val aporteVigilado: Map<String, Nivel>,
    /** La frase de cada rio vigilado que sube la zona (aviso o mas). */
    val causasVigilados: List<AporteRio>,
    /** Lo que dice cada rio con trazo del departamento (por rio_ana), suba o no la zona. */
    val trazados: Map<String, AporteRio>,
    val riosZona: RiosZona,
    val cobertura: Int?,
    val ventanaH: Int,
    val anaAtrasada: Boolean,
    /** La lectura de ANA mas nueva de los rios del departamento (o del pais, si de ellos no hay ninguna). */
    val anaUltimaMs: Long?,
    val coberturaLluvia: Int,
    val lluviaLeida: Boolean,
    /** Salud de los lectores (Salud.deLatidos); null si no se leyeron los latidos. */
    val salud: Map<String, SaludServicio>?,
    val avisos: EstadoLector,
    val hidro: EstadoLector,
    /**
     * El departamento tiene rios (estaciones de ANA que SIFEC conoce o de la red hidrometrica de SENAMHI, o esa red no se
     * pudo leer): la falla del lector hidrologico lo afecta.
     */
    val conRios: Boolean,
    val ahoraMs: Long,
    /** La lectura de ANA con nivel de alerta mas nueva del pais (o la del historial si caudal_actual no tiene ninguna). */
    val anaUltimaPaisMs: Long? = null,
    /** Un corte largo de ANA que se dice como tal (Salud.anaEnCorteLargo, sin el relevo ni la ingesta detenidos). */
    val corteLargo: Boolean = false,
    /** Los rios no se actualizan por una falla de SIFEC (el relevo de ANA o la ingesta detenidos), desde sifecDesdeMs. */
    val sifecDetenido: Boolean = false,
    val sifecDesdeMs: Long? = null,
    /** La red hidrometrica de SENAMHI hace las veces de ANA: cuantas estaciones del departamento estan en normal (si no, null). */
    val senamhiEstaciones: Int? = null,
    /**
     * Tu rio (el de la zona a LEJOS_KM o menos del centro) sin medicion fresca de ANA y con sus estaciones de SENAMHI
     * cercanas en normal: la mas cercana hace las veces de ANA (zonaAhora.js senamhiNormal con estacion).
     */
    val senamhiRio: HidroSenamhi.EnRio? = null,
    /**
     * ANA atrasada sin que quien la lee haya anotado que no respondio (Salud.lectorSinAna; la web: rz.sinLector): los
     * textos no culpan a ANA ("no llegan mediciones de ANA de sus ríos desde las 08:00").
     */
    val sinLector: Boolean = false,
    /** Lo que marca la red hidrometrica de SENAMHI en el departamento (HidroSenamhi.marcaDepto); nunca sube el nivel. */
    val marcaSenamhi: String? = null,
) {
    /** Sin estaciones de ANA, la lluvia revisada de SENAMHI sostiene la calma. */
    val lluviaCuenta: Boolean get() = riosZona == RiosZona.SIN_ESTACIONES && coberturaLluvia > 0

    /** El lector de avisos de SENAMHI leyo todo en su ultima vuelta: se puede decir "no hay avisos". */
    val avisosConfirmados: Boolean get() = avisos == EstadoLector.OK && salud?.get("avisos")?.ok == true

    /** Cuando reviso SIFEC los avisos de SENAMHI por ultima vez (el latido 'avisos'). */
    val avisosRevisadosMs: Long? get() = salud?.get("avisos")?.tsMs

    /**
     * ANA llega al resto del pais, pero las estaciones del departamento no publican hace mas de 30 h: se dice como un
     * corte largo, con su fecha (zonaAhora.js deptoSinDatos; titular.py _falta_larga).
     */
    val deptoSinDatos: Boolean get() =
        !anaAtrasada && anaUltimaMs != null && ahoraMs - anaUltimaMs > Salud.VENTANA_CON_DATO_H * 60 * 60_000L

    /**
     * Por que faltan las mediciones de ANA, para los textos de los rios (Rios.resumir, Rios.lineaSinDestacado): el corte
     * de un solo departamento (deptoSinDatos) se dice como el corte largo, con la fecha de cada estacion.
     */
    val faltaAna: FaltaAna get() = when {
        sifecDetenido -> FaltaAna.SIFEC
        corteLargo || deptoSinDatos -> FaltaAna.CORTE_LARGO
        sinLector -> FaltaAna.SIN_LECTOR
        else -> FaltaAna.ANA
    }

    /** Lo que hace las veces de ANA: la red hidrometrica de SENAMHI en tu rio o en el departamento. */
    val senamhiCubre: Boolean get() = senamhiEstaciones != null || senamhiRio != null
}

/**
 * El nivel del semaforo de una zona, calculado en el telefono como en la web (lib/zonaAhora.js): el disco de Inicio y
 * el chip del mapa salen de la misma funcion (zona) y no dependen de titular_zona.nivel. El titular de la BD solo pone
 * el TEXTO, si es fresco y dice el mismo nivel.
 *
 * La calma ("Normal") solo se afirma con algo medido: estaciones de ANA del departamento con nivel de alerta medidas
 * en las ultimas 30 h (3 h con ANA atrasada), en un departamento sin estaciones de ANA la lluvia revisada de SENAMHI
 * o, sin medicion de ANA, la red hidrometrica de SENAMHI toda en normal (sus colores nunca suben el nivel: se
 * muestran aparte, marcaSenamhi). Nunca es "Normal" si no se pudieron leer las alertas, los rios o los avisos de SENAMHI
 * (latido 'avisos'), si ANA no envia mediciones de los rios que el departamento tiene, o si no se pudieron leer los
 * avisos hidrologicos (latido 'rios') de un departamento con rios: lo que falta nunca se dice como calma.
 */
object Semaforo {
    /** La tarea 'titular' corre cada 30 min: tres vueltas sin correr es un titular viejo (useZonaAhora TITULAR_FRESCO_MS). */
    const val TITULAR_FRESCO_MS = 90 * 60_000L

    /** Lo que pasa en un rio con trazo sube tu zona si su estacion queda a esto o menos (zonaAhora.js RADIO_LOCAL_KM). */
    const val RADIO_LOCAL_KM = 50.0

    /** lluvia_senamhi_actual guarda las ultimas 3 h: una estacion revisada en ese plazo cuenta como cobertura. */
    const val LLUVIA_VIGENTE_MS = 3 * 60 * 60_000L

    /**
     * El Callao no tiene estaciones de lluvia propias: cuentan las de Lima a esto o menos de su ciudad de referencia
     * (titular.py CALLAO_LLUVIA_KM; las lluvias del Callao y de Lima Metropolitana son las mismas).
     */
    const val CALLAO_LLUVIA_KM = 15.0

    /** Un rio a mas de esto del centro ya no es "tu" rio (zonaAhora.js LEJOS_M, DistanciasRio.LEJOS_M). */
    const val LEJOS_KM = DistanciasRio.LEJOS_M / 1000

    private const val HORA_MS = 60 * 60_000L
    private val PREFIJO_RIO = Regex("^(R[ií]o|Quebrada|Lago|Laguna)\\b", RegexOption.IGNORE_CASE)
    private val ESPACIOS = Regex("\\s+")

    /**
     * La zona de ahora con todo lo que llego (Inicio y el chip del mapa):
     *  - local: las alertas oficiales del departamento (Alertas.nivelDeAlertas), sin las vencidas (`hasta` pasado);
     *  - aportes: la zona de cada rio vigilado del departamento (aportesVigilados) y, de sus rios con trazo, lo que
     *    pasa a RADIO_LOCAL_KM o menos del centro (aporteTrazado);
     *  - la calma, solo con cobertura (nivelZona).
     */
    fun zona(e: EntradaZona): ZonaAhora {
        val depto = e.departamento
        val ahora = e.ahoraMs
        // el Callao no tiene estaciones de lluvia propias: las de Lima a CALLAO_LLUVIA_KM o menos de su ciudad son las suyas,
        // con la lluvia medida que pasa su referencia (titular.py: alertas y lluvia "cercana") y para la cobertura
        val callao = Departamentos.porNombre(depto)?.takeIf { Departamentos.mismo(it.nombre, "Callao") }
        fun cercaDelCallao(departamento: String?, lat: Double?, lon: Double?): Boolean =
            callao != null && Departamentos.mismo(departamento, "Lima") && lat != null && lon != null &&
                Geo.distanciaKm(callao.lat, callao.lon, lat, lon) <= CALLAO_LLUVIA_KM
        val alertasZona = e.alertas?.let { todas ->
            val cercanas = todas.filter { it.tipo == "lluvia" && cercaDelCallao(it.zona, it.lat, it.lon) }
            Alertas.ordenar((Alertas.deZona(todas, depto) + cercanas).filterNot { vencida(it, ahora) })
        }
        val caudales = e.caudales
        val vigDepto = e.vigilados?.let { Rios.vigiladosDe(it, depto) } ?: emptyList()
        val resumenes = e.rios?.let { Rios.delDepartamento(it, depto) }
        val ids = resumenes?.map { it.rio_ana }?.toSet() ?: emptySet()
        val senalesRios = e.senalesRios?.filter { it.rio_ana in ids }

        // los lectores de SENAMHI y ANA (latidos) y cuanto vale una lectura de ANA: la lectura mas nueva del pais, de
        // estaciones con nivel de alerta (o la del historial); sin los caudales leidos no se sabe de cuando es el dato y
        // no se afirma que ANA este atrasada (usePanorama)
        val salud = e.latidos?.let { Salud.deLatidos(it, e.latidosEnMs ?: ahora) }
        val avisos = Salud.estadoLector(salud, "avisos")
        val hidro = Salud.estadoLector(salud, "rios")
        val anaUltimaPais = Salud.ultimaLecturaPais(caudales, e.respaldoPaisMs)
        // solo por la hora, como la web y titular.py ana_caida: sin latidos una lectura de 7 h tampoco es de hoy
        val anaAtrasada = caudales != null && Salud.anaAtrasada(anaUltimaPais, ahora)
        // "ANA no envía..." solo si quien la lee anoto que no respondio (zonaAhora.js rz.sinLector)
        val sinLector = anaAtrasada && Salud.lectorSinAna(salud) == null
        val ventanaH = if (anaAtrasada) Salud.VENTANA_MEDIDOS_H else Salud.VENTANA_CON_DATO_H
        val ventanaMs = ventanaH * HORA_MS

        // ANA en la zona: estaciones con nivel de alerta, rios con trazo con estaciones y vigilados (lo que se conoce, aunque
        // caudal_actual llegue vacia) y cuales midieron en la ventana
        val senalPorRio = senalesRios?.associateBy { it.rio_ana } ?: emptyMap()
        val estacionesDepto = caudales.orEmpty().filter { Departamentos.mismo(it.departamento, depto) && it.umbral_alerta != null }
        val medidas: List<List<Long>> =
            estacionesDepto.map { c -> listOfNotNull(c.takeIf { it.valor != null }?.let { Cauces.lecturaMs(it) }) } +
                resumenes.orEmpty().filter { it.estaciones.isNotEmpty() }.map { r ->
                    Cauces.lecturasDelCauce(r.rio, r.estaciones, caudales.orEmpty()).filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) } +
                        senalPorRio[r.rio_ana]?.lecturas.orEmpty().filter { it.valor != null }.mapNotNull { Rios.lecturaMs(it) }
                } +
                vigDepto.map { v -> listOfNotNull(caudales?.let { Cauces.caudalDelRio(v, it) }?.takeIf { it.valor != null }?.let { Cauces.lecturaMs(it) }) }
        // sin ninguna lectura de sus estaciones en caudal_actual, la ultima del historial dice que el departamento tiene
        // rios de ANA (usePanorama riosConocidos): no es un departamento sin estaciones que la lluvia pueda dar por normal
        val conocidos = if (medidas.isEmpty() && e.respaldoDeptoMs != null) 1 else medidas.size
        val medidos = medidas.count { g -> g.any { ahora - it <= ventanaMs } }
        val anaDesde = medidas.flatten().maxOrNull() ?: e.respaldoDeptoMs ?: anaUltimaPais

        // de quien es la falla (zonaAhora.js calcularZona): de SIFEC si se detuvo el relevo de ANA cuando la leia (desde
        // lo ultimo que llego) o, sin el relevo al dia, la ingesta (desde su ultima vuelta), con ANA atrasada y si el
        // departamento tenia datos cuando se detuvo; si no, un corte largo de ANA se dice como tal (Salud.anaEnCorteLargo)
        val captura = Salud.capturaMasNueva(caudales)
        val llegoAna = captura ?: anaUltimaPais
        val relevoParado = Salud.relevoDetenido(salud, llegoAna)
        val ingesta = salud?.get("ingesta")
        val parada = when {
            relevoParado -> salud?.get("ana")?.tsMs
            ingesta?.viejo == true && !Salud.relevoAlDia(salud) -> ingesta.tsMs
            else -> null
        }
        val yaSinDato = parada != null && anaDesde != null && parada - anaDesde > Salud.VENTANA_CON_DATO_H * HORA_MS
        val sifecDetenido = parada != null && anaAtrasada && !yaSinDato
        val sifecDesde = if (!sifecDetenido) null else if (relevoParado) llegoAna ?: parada else parada
        val corteLargo = !sifecDetenido && Salud.anaEnCorteLargo(salud, anaUltimaPais, captura, anaAtrasada, ahora)
        // el corte de un solo departamento (sus estaciones sin datos hace mas de 30 h, ANA al dia en el resto) se dice
        // como el corte largo, con su fecha (titular.py _falta_larga)
        val deptoSinDatos = Salud.corteLargoZona(anaDesde, anaAtrasada, ahora)
        val falta = when {
            sifecDetenido -> FaltaAna.SIFEC
            corteLargo || deptoSinDatos -> FaltaAna.CORTE_LARGO
            sinLector -> FaltaAna.SIN_LECTOR
            else -> FaltaAna.ANA
        }

        // los rios de la zona, con la ventana de la zona (con ANA atrasada, 3 h: la lista no dice "tranquilo" con una
        // lectura que la zona no cuenta); el vigilado solo con caudal_actual leido: sin el diria "ANA no envía mediciones"
        // por un fallo de la consulta
        val nombres = resumenes?.associate { it.rio_ana to (it.nombre ?: it.rio_ana) } ?: emptyMap()
        val rios = Rios.resumirZona(
            depto, if (caudales != null) e.vigilados.orEmpty() else emptyList(), e.senalesVigilados.orEmpty(), caudales.orEmpty(),
            senalesRios.orEmpty(), nombres, ahora, e.centro, resumenes.orEmpty(), falta, ventanaMs,
        )

        // los rios vigilados: su zona, lo que suman y la frase de los que suben la zona
        val zonasVig = vigDepto.associate { v -> v.id to zonaVigilado(v, e.senalesVigilados, caudales, ahora, ventanaMs) }
        val aporteVigilado = vigDepto.associate { v -> v.id to aporteDeVigilado(zonasVig.getValue(v.id), e.senalesVigilados) }
        val causasVig = vigDepto.mapNotNull { v ->
            val aporte = aporteVigilado[v.id] ?: return@mapNotNull null
            if (aporte.orden > Nivel.AVISO.orden) return@mapNotNull null
            fraseVigilado(v.nombre ?: v.id, zonasVig.getValue(v.id))?.let { AporteRio(aporte, it) }
        }

        // los rios con trazo: lo que pasa a RADIO_LOCAL_KM o menos del centro
        val trazados: Map<String, AporteRio> = rios.filter { !it.vigilado }
            .mapNotNull { r ->
                val lecturasRio = resumenes?.firstOrNull { it.rio_ana == r.rioAna }
                    ?.let { Cauces.lecturasDelCauce(it.rio, it.estaciones, caudales.orEmpty()) } ?: emptyList()
                aporteTrazado(r, senalPorRio[r.rioAna], lecturasRio, caudales, e.centro, ahora, ventanaMs)?.let { r.rioAna to it }
            }
            .toMap()

        val cobertura = caudales?.let { Rios.coberturaAna(it, depto, ahora, ventanaMs) }
        val soloBajas = cobertura == 0 && estacionesDepto.any { Rios.deNivelBajo(it) && Rios.medidaEn(it, ahora, ventanaMs) }
        val faltan = if (e.leyendo) RiosZona.PENDIENTES else RiosZona.SIN_LEER
        val riosZona = when {
            cobertura == null -> faltan
            cobertura > 0 -> RiosZona.CUBIERTOS
            conocidos > 0 && medidos == 0 -> RiosZona.ANA_SIN_DATOS
            soloBajas -> RiosZona.SOLO_BAJAS
            medidos > 0 -> RiosZona.SIN_UMBRAL
            resumenes == null || e.vigilados == null -> faltan
            medidas.isEmpty() && !e.respaldoDeptoLeido -> faltan
            else -> RiosZona.SIN_ESTACIONES
        }
        // la lluvia revisada del departamento; la del Callao, con las estaciones de Lima a CALLAO_LLUVIA_KM o menos
        val coberturaLluvia = e.lluvia?.count { l ->
            val delDepto = Departamentos.mismo(l.departamento, depto) || cercaDelCallao(l.departamento, l.lat, l.lon)
            delDepto && Lluvia.referencia(l).evaluable && Tiempo.parsearMs(l.medido_en)?.let { ahora - it <= LLUVIA_VIGENTE_MS } == true
        } ?: 0

        val lluviaCuenta = riosZona == RiosZona.SIN_ESTACIONES && coberturaLluvia > 0

        // la red hidrometrica de SENAMHI del departamento: sin medicion de ANA que cubra la zona (ni la lluvia, sin
        // estaciones de ANA), todas sus estaciones frescas en normal hacen las veces de ANA (zonaAhora.js senamhiNormal,
        // titular.py senamhi_sin_marca); una en amarillo, naranja o rojo no lo deja y se muestra aparte (marcaSenamhi).
        // Una consulta de los rios que fallo no tiene reemplazo
        val redDepto = e.hidro?.filter { Departamentos.mismo(it.departamento, depto) }
        val marcaSenamhi = e.hidro?.let { HidroSenamhi.marcaDepto(it, depto, ahora) }
        // tu rio (a LEJOS_KM o menos del centro): sin medicion fresca de ANA, solo sus propias estaciones de SENAMHI lo
        // pueden dar en normal (la red del departamento, de otros rios, no dice nada de el: zonaAhora.js senamhiDelRio);
        // sin rio cercano, la red del departamento. Lo que se esta leyendo o no se pudo leer no tiene reemplazo
        val enNormal = e.hidro?.let { HidroSenamhi.estacionesEnNormal(it, depto, ahora) }
            ?.takeIf { riosZona != RiosZona.CUBIERTOS && riosZona != RiosZona.SIN_LEER && riosZona != RiosZona.PENDIENTES && !lluviaCuenta }
        val principal = rioPrincipal(rios, vigDepto, resumenes, caudales.orEmpty(), e.centro)
        val delRio = if (enNormal != null && principal != null && principal.sinMedicion) {
            HidroSenamhi.delRio(e.hidro.orEmpty(), principal.nombre, e.centro, ahora, RADIO_LOCAL_KM)
        } else null
        val senamhiRio = delRio?.normal?.takeIf { delRio.marca == null }
        val senamhiEstaciones = enNormal?.takeIf { principal == null }

        // con rios: los de ANA o las estaciones de la red hidrometrica del departamento; si esa red no se pudo leer, no se
        // sabe si no tiene: cuenta como con rios (zonaAhora.js conRios, titular.py con_rios)
        val conRios = conocidos > 0 || !redDepto.isNullOrEmpty() || e.hidro == null
        val fuentesCaidas = avisos == EstadoLector.FALLA || (hidro == EstadoLector.FALLA && conRios)
        val nivel = nivelZona(
            alertasZona, cobertura, aporteVigilado.values + trazados.values.mapNotNull { it.nivel }, coberturaLluvia,
            sinEstacionesAna = riosZona == RiosZona.SIN_ESTACIONES,
            anaSinDatos = riosZona == RiosZona.ANA_SIN_DATOS && senamhiEstaciones == null && senamhiRio == null,
            fuentesCaidas = fuentesCaidas,
            senamhiCubre = senamhiEstaciones != null || senamhiRio != null,
        )
        return ZonaAhora(
            departamento = depto,
            nivel = nivel,
            alertasZona = alertasZona,
            rios = rios,
            aporteVigilado = aporteVigilado,
            causasVigilados = causasVig,
            trazados = trazados,
            riosZona = riosZona,
            cobertura = cobertura,
            ventanaH = ventanaH,
            anaAtrasada = anaAtrasada,
            anaUltimaMs = anaDesde,
            coberturaLluvia = coberturaLluvia,
            lluviaLeida = e.lluvia != null,
            salud = salud,
            avisos = avisos,
            hidro = hidro,
            conRios = conRios,
            ahoraMs = ahora,
            anaUltimaPaisMs = anaUltimaPais,
            corteLargo = corteLargo,
            sifecDetenido = sifecDetenido,
            sifecDesdeMs = sifecDesde,
            senamhiEstaciones = senamhiEstaciones,
            senamhiRio = senamhiRio,
            sinLector = sinLector,
            marcaSenamhi = marcaSenamhi,
        )
    }

    /**
     * Tu rio: el de la zona mas cercano al centro, a LEJOS_KM o menos (zonaAhora.js principal). Del vigilado se mide
     * hasta su trazo (o su centro); de un rio con trazo, sin su geometria en esta consulta, hasta su estacion de ANA mas
     * cercana: un rio cuyo trazo pasa cerca pero sus estaciones quedan lejos no cuenta (entonces manda la regla del
     * departamento, como antes). null si ninguno queda a LEJOS_KM o menos.
     */
    private fun rioPrincipal(
        rios: List<RioResumen>,
        vigDepto: List<RioVigiladoMapa>,
        resumenes: List<RioCauceResumen>?,
        caudales: List<CaudalActual>,
        centro: Coord,
    ): RioResumen? = rios.mapNotNull { r ->
        val km = if (r.vigilado) {
            vigDepto.firstOrNull { it.id == r.rioAna }?.let { v ->
                DistanciasRio.metrosAlCauce(centro.lat, centro.lon, GeoJson.parsear(v.cauce))?.let { it / 1000 }
                    ?: v.centro_lat?.let { la -> v.centro_lon?.let { lo -> Geo.distanciaKm(centro.lat, centro.lon, la, lo) } }
                    ?: Cauces.caudalDelRio(v, caudales)?.let { c -> distancia(c, centro) }
            }
        } else {
            resumenes?.firstOrNull { it.rio_ana == r.rioAna }
                ?.let { Cauces.lecturasDelCauce(it.rio, it.estaciones, caudales) }
                ?.mapNotNull { distancia(it, centro) }?.minOrNull()
        }
        km?.takeIf { it <= LEJOS_KM }?.let { r to it }
    }.minByOrNull { it.second }?.first

    private fun distancia(c: CaudalActual, centro: Coord): Double? =
        if (c.lat != null && c.lon != null) Geo.distanciaKm(centro.lat, centro.lon, c.lat, c.lon) else null

    /**
     * Nivel de la zona:
     *  - local: el de las alertas oficiales del departamento (Alertas.nivelDeAlertas). Sin alertas, NORMAL solo con
     *    cobertura: estaciones de ANA con nivel de alerta medidas en la ventana (`coberturaRios`; null = no se pudieron
     *    leer), en un departamento sin estaciones de ANA (`sinEstacionesAna`) estaciones de lluvia revisadas
     *    (`coberturaLluvia`) o la red hidrometrica de SENAMHI toda en normal (`senamhiCubre`). Si las alertas no se
     *    pudieron leer (`alertasZona` = null), SIN_DATO.
     *  - aportes: la zona de cada rio que cuenta (vigilados y con trazo cercanos).
     * El mas alto de todos (Nivel.maximo). El resultado nunca es NORMAL sin alertas leidas, sin cobertura, con ANA sin
     * enviar mediciones de rios que el departamento tiene (`anaSinDatos`) o con un lector de SENAMHI caido
     * (`fuentesCaidas`): un rio tranquilo no dice nada de los avisos que no se pudieron leer.
     */
    fun nivelZona(
        alertasZona: List<AlertaActual>?,
        coberturaRios: Int?,
        aportes: List<Nivel> = emptyList(),
        coberturaLluvia: Int = 0,
        sinEstacionesAna: Boolean = false,
        anaSinDatos: Boolean = false,
        fuentesCaidas: Boolean = false,
        senamhiCubre: Boolean = false,
    ): Nivel {
        val lluviaCuenta = coberturaRios != null && sinEstacionesAna && coberturaLluvia > 0
        val cubierta = (coberturaRios ?: 0) > 0 || lluviaCuenta || senamhiCubre
        val local = when {
            alertasZona == null -> Nivel.SIN_DATO
            alertasZona.isNotEmpty() -> Alertas.nivelDeAlertas(alertasZona)
            cubierta -> Nivel.NORMAL
            else -> Nivel.SIN_DATO
        }
        val nivel = Nivel.maximo(aportes + local)
        val calma = alertasZona != null && cubierta && !anaSinDatos && !fuentesCaidas
        return if (nivel == Nivel.NORMAL && !calma) Nivel.SIN_DATO else nivel
    }

    /** Lo que la zona de un rio suma al semaforo (lib/zonaAhora.js DE_ZONA): "sin senales" es NORMAL solo con medicion al dia. */
    fun aporteRio(zona: EstadoZona): Nivel = Nivel.deZona(zona.nivel, zona.medicionAlDia)

    /**
     * Lo que suman los rios vigilados del departamento (el Mashcon en Cajamarca): su zona con la lectura de su
     * estacion de ANA (caudal_actual) y las senales de rio_senal (aviso hidrologico, avisos de lluvia sobre la
     * cuenca, lluvia medida). `senales` o `caudales` en null = no se pudieron leer: lo que falta no cuenta como
     * calma (una zona "sin senales" queda SIN_DATO), pero lo que si se sabe (una alerta de ANA) suma igual.
     */
    fun aportesVigilados(
        departamento: String,
        vigilados: List<RioVigiladoMapa>,
        senales: List<RioSenal>?,
        caudales: List<CaudalActual>?,
        ahoraMs: Long = System.currentTimeMillis(),
    ): List<Nivel> = Rios.vigiladosDe(vigilados, departamento).map { v -> aporteDeVigilado(zonaVigilado(v, senales, caudales, ahoraMs), senales) }

    private fun zonaVigilado(
        v: RioVigiladoMapa, senales: List<RioSenal>?, caudales: List<CaudalActual>?, ahoraMs: Long, ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
    ): EstadoZona {
        val s = senales?.firstOrNull { it.rio == v.id }
        return Cauces.estadoZona(
            caudales?.let { Cauces.caudalDelRio(v, it) },
            s?.avisos_hidro ?: emptyList(), s?.avisos_lluvia ?: emptyList(), s?.lluvia_cuenca ?: emptyList(), ahoraMs,
            ventanaMs = ventanaMs,
        )
    }

    private fun aporteDeVigilado(zona: EstadoZona, senales: List<RioSenal>?): Nivel {
        val aporte = aporteRio(zona)
        return if (senales == null && aporte == Nivel.NORMAL) Nivel.SIN_DATO else aporte
    }

    /** "Río Mashcón: aviso hidrológico naranja de SENAMHI para el río." con la senal mas alta de su zona. */
    private fun fraseVigilado(nombre: String, zona: EstadoZona): String? {
        val s = zona.senales.firstOrNull() ?: return null
        return "${nombreRio(nombre)}: ${s.titulo.replaceFirstChar { it.lowercase() }}."
    }

    /** Una alerta cuyo fin oficial (`hasta`) ya paso no cuenta (una copia guardada o un lector caido la pueden dejar). */
    private fun vencida(a: AlertaActual, ahoraMs: Long): Boolean = Tiempo.parsearMs(a.hasta)?.let { it < ahoraMs } == true

    // ---- rios con trazo ----

    /**
     * Lo que un rio con trazo dice para la zona (zonaAhora.js estadoLocalTrazado, sin la geometria del rio):
     *  - su estacion de ANA mas cercana al centro con nivel de alerta (Cauces.lecturaParaOrigen), a RADIO_LOCAL_KM o
     *    menos, con su zona (Cauces.estadoZona: en alerta, en emergencia o cerca del nivel de alerta); una estacion mas
     *    lejana no suma: alerta_actual ya la trae en el departamento de su estacion;
     *  - su aviso hidrologico de SENAMHI vigente (rio_cauce_senal, Cauces.hidroVigente) si su estacion queda a
     *    RADIO_LOCAL_KM o menos; mas lejos se nombra sin subir la zona (es de otro tramo); si SIFEC no la puede ubicar
     *    (por el nombre que trae el titulo, en caudal_actual), cuenta como mucho "aviso";
     *  - una senal de lluvia sobre su cuenca (solo si alguien la copio en rio_cauce_senal) es "aviso".
     * Manda el que mas sube; `detalle` dice donde queda la estacion del aviso hidrologico. null si no dice nada.
     */
    fun aporteTrazado(
        r: RioResumen,
        senal: RioCauceSenal?,
        lecturasRio: List<CaudalActual>,
        caudales: List<CaudalActual>?,
        centro: Coord,
        ahoraMs: Long,
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
    ): AporteRio? {
        if (r.vigilado) return null
        val nombre = nombreRio(r.nombre)
        val ana = anaCercana(nombre, lecturasRio, centro, ahoraMs, ventanaMs)
        val hidro = senal?.let { hidroDelRio(nombre, it, caudales, centro, ahoraMs) }
        val cuenca = r.cuenca?.let { AporteRio(Nivel.AVISO, "$nombre, en su cuenca: ${it.linea.removePrefix("Cuenca: ").replaceFirstChar { c -> c.lowercase() }}") }
        val mas = listOfNotNull(hidro, ana, cuenca).filter { it.nivel != null }.minByOrNull { it.nivel?.orden ?: Int.MAX_VALUE }
        return when {
            mas == null -> hidro
            hidro != null && mas !== hidro -> mas.copy(detalle = hidro.detalle)
            else -> mas
        }
    }

    /**
     * La estacion de ANA del rio mas cercana al centro con nivel de alerta (entre las que midieron en la ventana, 30 h o
     * 3 h con ANA atrasada; si ninguna, entre las ultimas conocidas: una alerta vieja se dice con su hora), si queda a
     * RADIO_LOCAL_KM o menos y su zona dice algo (aviso o mas).
     */
    private fun anaCercana(nombre: String, lecturas: List<CaudalActual>, centro: Coord, ahoraMs: Long, ventanaMs: Long): AporteRio? {
        val conValor = lecturas.filter { it.valor != null }
        val base = conValor.filter { Cauces.medicionAlDia(it, ahoraMs, ventanaMs) }.ifEmpty { conValor }
        val cercana = Cauces.lecturaParaOrigen(base, centro.lat, centro.lon) ?: return null
        if (cercana.km > RADIO_LOCAL_KM) return null
        val zona = Cauces.estadoZona(cercana.lectura, ahoraMs = ahoraMs, ventanaMs = ventanaMs)
        val nivel = aporteRio(zona)
        if (nivel.orden > Nivel.AVISO.orden) return null
        val s = zona.senales.firstOrNull() ?: return null
        return AporteRio(nivel, "$nombre: ${s.titulo.replaceFirstChar { it.lowercase() }}, en ${cercana.lectura.estacion}, a ${Geo.distanciaTexto(cercana.km)}.")
    }

    /** El aviso hidrologico vigente del rio, con donde queda su estacion y si sube la zona (null: se nombra sin subirla). */
    private fun hidroDelRio(nombre: String, senal: RioCauceSenal, caudales: List<CaudalActual>?, centro: Coord, ahoraMs: Long): AporteRio? {
        val h = Cauces.hidroVigente(senal.avisos_hidro, ahoraMs) ?: return null
        val nivel = Nivel.deZona(h.nivel)
        val texto = "aviso hidrológico ${Cauces.colorAviso(h.aviso.nivel) ?: ""} de SENAMHI".replace("  ", " ") +
            (h.aviso.numero?.let { " N.º $it" } ?: "") + (if (h.indeterminado) "; no indica si es crecida o descenso" else "")
        val clave = Cauces.estacionDeAviso(h.aviso)
        val estacion = clave?.let { k ->
            caudales?.firstOrNull { it.lat != null && it.lon != null && Cauces.sinTildes(it.estacion).replace(ESPACIOS, " ") == k }
        }
        val km = estacion?.let { Geo.distanciaKm(centro.lat, centro.lon, it.lat!!, it.lon!!) }
        return when {
            estacion != null && km != null && km <= RADIO_LOCAL_KM -> AporteRio(
                nivel, "$nombre: $texto, en ${estacion.estacion}, a ${Geo.distanciaTexto(km)}.",
                "La estación del aviso, ${estacion.estacion}, queda a ${Geo.distanciaTexto(km)}.",
            )
            estacion != null && km != null -> AporteRio(
                null, "$nombre: $texto, en ${estacion.estacion}, a ${Geo.distanciaTexto(km)}.",
                "La estación del aviso, ${estacion.estacion}, queda a ${Geo.distanciaTexto(km)}: no cambia el nivel de tu zona.",
            )
            else -> AporteRio(
                if (nivel.orden < Nivel.AVISO.orden) Nivel.AVISO else nivel,
                "$nombre: $texto, en un tramo que SIFEC no pudo ubicar.",
                "SIFEC no pudo ubicar la estación de este aviso: para tu zona cuenta como aviso.",
            )
        }
    }

    /** "Río Mashcón" (sin duplicar "Río"; "Quebrada Ingenio" queda igual). */
    fun nombreRio(nombre: String): String {
        val n = nombre.trim()
        return if (PREFIJO_RIO.containsMatchIn(n)) n.replaceFirstChar { it.uppercase() } else "Río $n"
    }

    /** "el río Mashcón", "la quebrada Ingenio", "el lago Titicaca" (dentro de una frase; la web: elRio). */
    fun elRio(nombre: String): String {
        val n = nombreRio(nombre)
        val tipo = n.substringBefore(' ').lowercase()
        val articulo = if (tipo == "quebrada" || tipo == "laguna") "la" else "el"
        return "$articulo ${n.replaceFirstChar { it.lowercase() }}"
    }

    // ---- titular y frases ----

    /**
     * El titular interpretado de la BD (titular_zona) sirve como texto solo si es fresco (revisado hace menos de
     * 90 min) y dice el mismo nivel que se calculo aqui; si no, la pantalla usa fraseZona. El semaforo nunca
     * depende de el.
     */
    fun titularUsable(titular: TitularZona?, nivel: Nivel, ahoraMs: Long = System.currentTimeMillis()): Boolean {
        if (titular == null) return false
        val ms = Tiempo.parsearMs(titular.revisado_en) ?: Tiempo.parsearMs(titular.generado_en) ?: return false
        return ahoraMs - ms < TITULAR_FRESCO_MS && Nivel.desde(titular.nivel) == nivel
    }

    /**
     * Frase de reglas para la zona cuando no sirve el titular (lib/zonaAhora.js, la parte local): que dicen las alertas
     * del departamento o, sin alertas, que revisa SIFEC alli. "No hay avisos de SENAMHI" solo si el lector de avisos
     * leyo todo en su ultima vuelta (latido 'avisos'); si fallo, se dice desde cuando; si no se sabe, no se afirma.
     * Nunca afirma calma sin cobertura, y dice por que no la hay (rios sin leer, ANA sin enviar, solo nivel bajo...).
     */
    fun fraseZona(z: ZonaAhora): String {
        val d = z.departamento
        val alertas = z.alertasZona ?: return "No se pudieron leer las alertas oficiales de $d."
        val fallaAvisos = Salud.textoFalla(z.salud, "avisos", z.ahoraMs)
        val fallaHidro = if (z.conRios) Salud.textoFalla(z.salud, "rios", z.ahoraMs) else null
        Alertas.describir(alertas, d)?.let { return listOfNotNull("En $d: $it.", fallaAvisos, fallaHidro).joinToString(" ") }
        // sin poder confirmar los avisos de SENAMHI no se dice "no hay avisos": lo que fallo y lo que se sabe de los rios
        if (!z.avisosConfirmados) return listOfNotNull(fallaAvisos, fallaHidro, fraseRios(z)).joinToString(" ")
        val sinAvisos = "En $d no hay avisos de SENAMHI por lluvias"
        // la red hidrometrica de SENAMHI hace las veces de ANA: la calma de la web (zonaAhora.js titularCorto), con la
        // estacion de tu rio o con las del departamento
        z.senamhiRio?.let { r ->
            val frase = if (z.nivel == Nivel.NORMAL) {
                "Tranquilo en $d: ${elRio(r.rio)} está en nivel normal según la hidrometría de SENAMHI (estación ${r.estacion}, ${r.hora}) y no hay avisos de SENAMHI."
            } else "$sinAvisos. ${HidroSenamhi.fraseRio(r)}"
            return listOfNotNull(frase, fallaHidro).joinToString(" ")
        }
        z.senamhiEstaciones?.let { k ->
            val frase = if (z.nivel == Nivel.NORMAL) {
                "Tranquilo en $d: los ríos de $d están en nivel normal según la hidrometría de SENAMHI (${HidroSenamhi.estaciones(k)}) y no hay avisos de SENAMHI."
            } else "$sinAvisos. ${HidroSenamhi.fraseNormal(d, k)}"
            return listOfNotNull(frase, fallaHidro).joinToString(" ")
        }
        // los caudales de ANA no llegan (un corte largo, o las estaciones del departamento hace mas de 30 h) o SIFEC no
        // actualiza los rios: la frase de la web y del servidor, sin "pero"
        if (z.riosZona == RiosZona.ANA_SIN_DATOS && (z.sifecDetenido || z.corteLargo || z.deptoSinDatos)) {
            return listOfNotNull(fraseRios(z), fallaHidro).joinToString(" ")
        }
        val frase = when (z.riosZona) {
            RiosZona.CUBIERTOS -> {
                val n = z.cobertura ?: 0
                val horas = "en las últimas ${z.ventanaH} horas"
                "$sinAvisos ni ríos de ANA en alerta; " +
                    if (n == 1) "su estación de ANA con nivel de alerta, medida $horas, no lo pasa." else "ninguna de sus $n estaciones de ANA con nivel de alerta, medidas $horas, lo pasa."
            }
            RiosZona.SIN_ESTACIONES ->
                if (z.lluviaCuenta) "$sinAvisos; ANA no tiene aquí estaciones de ríos con nivel de alerta, y SIFEC revisa la lluvia de ${estacionesLluvia(z.coberturaLluvia)} de SENAMHI."
                else "$sinAvisos, pero ${problemaRios(z)}: no se puede decir que esté todo normal."
            else -> "$sinAvisos, pero ${problemaRios(z)}: no se puede decir que los ríos estén normales."
        }
        return listOfNotNull(frase, fallaHidro).joinToString(" ")
    }

    /**
     * Lo que se sabe de los rios de ANA de la zona, en una frase que se sostiene sola (sin decir nada de los avisos), como
     * la web (zonaAhora.js fraseRios): con la red hidrometrica de SENAMHI en lugar de ANA, ella primero ("Los ríos de
     * Lima se revisan con la red hidrométrica de SENAMHI (12 estaciones): están en nivel normal."); con el relevo de ANA
     * o la ingesta detenidos, "SIFEC no actualiza los ríos de ANA desde ..." (nunca "ANA no envía"); en un corte largo,
     * o con las estaciones del departamento sin datos hace mas de 30 h, "No sabemos cómo están los ríos de Junín: los
     * caudales de ANA no llegan a SIFEC desde el 19 dic." con una sola fecha.
     */
    fun fraseRios(z: ZonaAhora): String {
        val d = z.departamento
        val horas = "en las últimas ${z.ventanaH} horas"
        z.senamhiRio?.let { if (z.riosZona != RiosZona.CUBIERTOS) return HidroSenamhi.fraseRio(it) }
        z.senamhiEstaciones?.let { if (z.riosZona != RiosZona.CUBIERTOS) return HidroSenamhi.fraseNormal(d, it) }
        return when (z.riosZona) {
            RiosZona.CUBIERTOS -> {
                val n = z.cobertura ?: 0
                "Ningún río de ANA está en alerta en $d: " +
                    if (n == 1) "su estación con nivel de alerta, medida $horas, no lo pasa." else "ninguna de sus $n estaciones con nivel de alerta, medidas $horas, lo pasa."
            }
            RiosZona.SIN_LEER -> "No se pudieron leer los ríos de ANA de $d: no se puede decir que los ríos estén normales."
            RiosZona.PENDIENTES -> "Aún se están leyendo los ríos de ANA de $d."
            RiosZona.ANA_SIN_DATOS -> when {
                z.sifecDetenido -> "En $d: SIFEC no actualiza los ríos de ANA${desdeSifec(z)}."
                z.corteLargo || z.deptoSinDatos -> "No sabemos cómo están los ríos de $d: ${Salud.caudalesNoLlegan(fechaCorte(z), z.ahoraMs)}."
                else -> "En $d: ${sinMediciones(z)}${desde(z)}."
            }
            // "con ellas": la red hidrometrica de SENAMHI toda en normal si puede decirlo (titular.py senamhi_sin_marca)
            RiosZona.SOLO_BAJAS -> "En $d, las estaciones de ANA medidas $horas solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales."
            RiosZona.SIN_UMBRAL -> "En $d, ANA no tiene estaciones con nivel de alerta medidas $horas: no se puede decir que los ríos estén normales."
            RiosZona.SIN_ESTACIONES -> when {
                z.lluviaCuenta -> "En $d, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de ${estacionesLluvia(z.coberturaLluvia)} de SENAMHI."
                !z.lluviaLeida -> "En $d no se pudo revisar la lluvia de las estaciones de SENAMHI, y ANA no tiene estaciones de ríos con nivel de alerta."
                else -> "En $d, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar."
            }
        }
    }

    /** Lo que falta de los rios, para "pero ...": "ANA no envía mediciones de sus ríos desde ayer a las 08:00". */
    private fun problemaRios(z: ZonaAhora): String {
        val horas = "en las últimas ${z.ventanaH} horas"
        return when (z.riosZona) {
            RiosZona.SIN_LEER -> "no se pudieron leer los ríos de ANA"
            RiosZona.PENDIENTES -> "aún se están leyendo los ríos de ANA"
            RiosZona.ANA_SIN_DATOS -> when {
                z.sifecDetenido -> "SIFEC no actualiza los ríos de ANA${desdeSifec(z)}"
                z.corteLargo || z.deptoSinDatos -> Salud.caudalesNoLlegan(fechaCorte(z), z.ahoraMs)
                else -> "${sinMediciones(z)}${desde(z)}"
            }
            RiosZona.SOLO_BAJAS -> "sus estaciones de ANA medidas $horas solo tienen nivel de alerta por río bajo"
            RiosZona.SIN_UMBRAL -> "ANA no tiene aquí estaciones con nivel de alerta medidas $horas"
            RiosZona.SIN_ESTACIONES ->
                if (!z.lluviaLeida) "ANA no tiene aquí estaciones de ríos con nivel de alerta y no se pudo revisar la lluvia de las estaciones de SENAMHI"
                else "SIFEC no tiene aquí ríos con nivel de alerta ni estaciones de lluvia que pueda revisar"
            RiosZona.CUBIERTOS -> "sus estaciones de ANA no lo pasan"
        }
    }

    private fun desde(z: ZonaAhora): String = z.anaUltimaMs?.let { " ${Tiempo.desdeCuando(it, z.ahoraMs)}" } ?: ""

    /**
     * Lo que falta de los rios de ANA del departamento: "ANA no envía mediciones de sus ríos" solo si quien la lee anoto
     * que no respondio; si no, sin culpar a nadie (zonaAhora.js SIN_LECTOR.depto).
     */
    private fun sinMediciones(z: ZonaAhora): String =
        if (z.sinLector) "no llegan mediciones de ANA de sus ríos" else "ANA no envía mediciones de sus ríos"

    /** Desde cuando SIFEC no actualiza los rios de ANA (lo ultimo que llego, o la ultima vuelta de la ingesta). */
    private fun desdeSifec(z: ZonaAhora): String = z.sifecDesdeMs?.let { " ${Tiempo.desdeCuando(it, z.ahoraMs)}" } ?: ""

    /** La fecha del corte: la del pais en un corte largo (una sola en todas partes); la del departamento si solo es el. */
    private fun fechaCorte(z: ZonaAhora): Long? = if (z.corteLargo) z.anaUltimaPaisMs else z.anaUltimaMs

    /**
     * La nota del corte largo de ANA ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), una sola vez en la
     * pantalla; en el corte de un solo departamento, con su fecha ("En Tacna, los caudales de ANA no llegan a SIFEC desde
     * el 15 dic."). null si no hay corte o si alguno de los `textos` ya lo dice (Salud.CORTE_ANA; la web: zonaAhora.js
     * notaAna).
     */
    fun notaCorte(z: ZonaAhora, vararg textos: String?): String? = when {
        textos.any { Salud.diceCorteAna(it) } -> null
        z.corteLargo -> Salud.textoCorteLargo(z.anaUltimaPaisMs, z.ahoraMs)
        z.deptoSinDatos && z.riosZona == RiosZona.ANA_SIN_DATOS && !z.sifecDetenido -> Salud.textoCorteLargo(z.anaUltimaMs, z.ahoraMs, z.departamento)
        else -> null
    }

    private fun estacionesLluvia(n: Int): String = if (n == 1) "su estación" else "sus $n estaciones"

    /**
     * Por que la zona esta "sin datos", corto, para el chip del mapa ("Sin datos de Cajamarca: ANA no envía mediciones
     * desde ayer a las 08:00"); null si el nivel no es SIN_DATO o no hay un motivo que decir.
     */
    fun motivoSinDato(z: ZonaAhora): String? {
        if (z.nivel != Nivel.SIN_DATO) return null
        if (z.alertasZona == null) return "alertas oficiales sin leer"
        Salud.textoFallaCorto(z.salud, "avisos", z.ahoraMs)?.let { return it }
        if (z.conRios) Salud.textoFallaCorto(z.salud, "rios", z.ahoraMs)?.let { return it }
        return when (z.riosZona) {
            RiosZona.SIN_LEER -> "ríos de ANA sin leer"
            RiosZona.PENDIENTES -> "leyendo los ríos de ANA"
            RiosZona.ANA_SIN_DATOS -> when {
                z.sifecDetenido -> "ríos de ANA sin actualizar${desdeSifec(z)}"
                // el corto del servidor (titular.py _falta_larga): "ríos sin datos de ANA desde el 19 dic"
                z.corteLargo || z.deptoSinDatos -> "ríos sin datos de ANA${Salud.desdeElDia(fechaCorte(z), z.ahoraMs)}"
                // sin que quien lee ANA lo haya anotado, sin culpar a nadie (zonaAhora.js SIN_LECTOR.rio)
                z.sinLector -> "no llegan datos nuevos de ANA${desde(z)}"
                else -> "ANA no envía mediciones${desde(z)}"
            }
            RiosZona.SOLO_BAJAS, RiosZona.SIN_UMBRAL -> "sin estaciones de ANA con nivel de alerta medidas"
            RiosZona.SIN_ESTACIONES -> if (!z.lluviaLeida) "lluvia de SENAMHI sin revisar" else "sin ríos ni lluvia que SIFEC pueda revisar"
            RiosZona.CUBIERTOS -> null
        }
    }

    /**
     * Lo que el chip del mapa agrega al nivel: con "sin datos", por que (motivoSinDato); con un nivel conocido, el lector
     * de SENAMHI caido que puede ocultar avisos ("avisos de SENAMHI sin leer desde las 08:00"). null si no hay nada.
     */
    fun motivoChip(z: ZonaAhora): String? =
        if (z.nivel == Nivel.SIN_DATO) motivoSinDato(z)
        else Salud.textoFallaCorto(z.salud, "avisos", z.ahoraMs)
            ?: (if (z.conRios) Salud.textoFallaCorto(z.salud, "rios", z.ahoraMs) else null)

    /** El lector de avisos de SENAMHI fallo: "Avisos de SENAMHI sin leer desde las 08:00" (chip de Inicio y Fuentes). */
    fun avisosSinLeer(z: ZonaAhora): String? =
        Salud.textoFallaCorto(z.salud, "avisos", z.ahoraMs)?.replaceFirstChar { it.uppercase() }
}
