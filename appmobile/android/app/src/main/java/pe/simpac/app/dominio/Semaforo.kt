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
import pe.simpac.app.ui.inicio.PrincipalZona
import pe.simpac.app.ui.inicio.RioMedidor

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
    /**
     * rio_cauce_mapa sin geometria, del pais (Inicio y el mapa piden todos): la cobertura, los aportes y la lista de rios
     * son los del departamento (Rios.delDepartamento); tu rio se busca entre todos, como la web (zonaAhora.js
     * candidatosZona): un rio de otro departamento puede pasar junto a tu zona (el Mantaro, de Junin y Huancavelica, a 9 km
     * de Huanta). Una lista solo del departamento sigue sirviendo, sin los de afuera.
     */
    val rios: List<RioCauceResumen>?,
    /** rio_cauce_senal del pais (o solo de los rios del departamento): la zona usa las de sus rios; tu rio, las de todos. */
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
    /**
     * Lo mismo para el pais: la ultima lectura de su historial se leyo, o no hacia falta. false si caudal_actual no tiene
     * ninguna lectura con nivel de alerta y esa consulta fallo (o aun no llega) sin una fecha de antes: no se sabe desde
     * cuando no llegan los caudales y no se decide si ANA esta atrasada (salud.js anaDelPais `esperando` y `error`).
     */
    val respaldoPaisLeido: Boolean = true,
    /** Lo que falta aun se esta leyendo (la copia guardada del arranque, mientras llega la red): no "no se pudo leer". */
    val leyendo: Boolean = false,
    val ahoraMs: Long = System.currentTimeMillis(),
    /**
     * Los trazos de los rios del pais (rio_cauce_mapa.cauce_lejos ya convertido, por rio_ana; Inicio y el mapa tienen los
     * mismos): con ellos se mide cuanto queda tu zona de cada rio, como la web (zonaAhora.js candidatosZona). null si no se
     * pudieron leer o aun no llegan: entonces no se sabe que rios pasan cerca y la red hidrometrica de SENAMHI no puede
     * dar la calma (en la duda, sin dato).
     */
    val trazos: Map<String, TrazoRio>? = null,
    /**
     * Los trazos aun se estan leyendo (Inicio se publica sin esperarlos y se vuelve a armar cuando llegan): no se sabe que
     * rios pasan cerca, asi que la zona no afirma calma, pero tampoco dice que no se pudieron leer (zonaAhora.js cargando).
     */
    val trazosPendientes: Boolean = false,
    /**
     * La tabla estacion de SENAMHI (TablaEstaciones): con ella se ubica la estacion de un aviso hidrologico por su codigo o
     * por su nombre (AvisosHidro.ubicar). null si no se pidio, aun no llega o no se pudo leer: lo dice `estadoEstaciones`.
     */
    val estaciones: TablaEstaciones? = null,
    /**
     * Como esta esa tabla (zonaAhora.js estacionesEstado). Sin decirlo y sin la tabla, cuenta como que aun no llega: un
     * aviso que no se puede ubicar espera y la zona no afirma calma (nunca pasa a "otro tramo" por falta de datos).
     */
    val estadoEstaciones: EstadoTabla = if (estaciones != null) EstadoTabla.LISTA else EstadoTabla.CARGANDO,
)

/**
 * El chip de otra estacion de tu rio (zonaAhora.js chipOtraEstacion, la parte de los avisos): "En Cacao (a 151 km) rige un
 * aviso hidrológico amarillo de SENAMHI para el río Huayllabamba". `nivel` pinta el chip, nunca la zona.
 */
data class ChipOtraEstacion(val texto: String, val nivel: Nivel)

/** El aviso hidrologico que todavia no rige para tu rio (`rio`, como se lo nombra: "Río Mashcón"). */
data class ProximoDelRio(val rio: String, val proximo: ProximoHidro)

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
    /**
     * Lo que marca la red hidrometrica de SENAMHI en tu rio (el principal o, sin el, el mas cercano a LEJOS_KM o menos que
     * no sea solo un trazo), en sus estaciones a RADIO_LOCAL_KM o menos con lectura fresca: "SENAMHI marca en amarillo su
     * estación Huallape, del río Chinchipe (y 1 estación más del río)" (zonaAhora.js senamhiDelRio `marca`). Va en el chip
     * de SENAMHI antes que la del departamento; nunca sube el nivel.
     */
    val marcaSenamhiRio: String? = null,
    /**
     * ANA llega al resto del pais, pero las estaciones del propio departamento (con nivel de alerta; tambien las de nivel
     * bajo) no publican hace mas de 30 h y ninguna midio en la ventana: se dice como un corte largo, con su fecha
     * (`anaDeptoMs`). Lo decide Semaforo.zona con esas estaciones o, sin ninguna en caudal_actual, con su historial, como
     * la web (nivel.js anaLargaZona y anaDesde; zonaAhora.js corteZona y desdeZona; titular.py _falta_larga): un rio con
     * trazo que cruza el departamento medido en una estacion de otro (el Marañon en San Regis, Loreto) no lo tapa ni le
     * cambia la fecha.
     */
    val deptoSinDatos: Boolean = false,
    /** La lectura de ANA mas nueva de las estaciones del propio departamento (o la de su historial); null si no hay. */
    val anaDeptoMs: Long? = null,
    /**
     * La red hidrometrica de SENAMHI esta en normal, pero no se pudo leer por donde pasan los rios del departamento (sus
     * trazos): no se sabe cual es tu rio y la red no da la calma; los textos lo dicen.
     */
    val trazosSinLeer: Boolean = false,
    /**
     * Lo que la zona aun espera para poder afirmar algo ("Consultando los ríos de ANA…" mientras llegan los trazos;
     * "Consultando los avisos hidrológicos de SENAMHI…" mientras llega la tabla de estaciones que ubica un aviso
     * hidrologico de un rio que cuenta); null si nada. Mientras tanto la zona no se dice "Normal" (zonaAhora.js cargando).
     */
    val consultando: String? = null,
    /**
     * Un rio que cuenta tiene un aviso hidrologico vigente de otro tramo: la calma dice solo que no hay avisos de SENAMHI
     * por lluvias aqui (zonaAhora.js hidroOtroTramo), nunca que no hay avisos.
     */
    val hidroOtroTramo: Boolean = false,
    /** Un aviso hidrologico de otro tramo de tu rio (Semaforo.chipOtraEstacion): se nombra en un chip y no sube la zona. */
    val otraEstacion: ChipOtraEstacion? = null,
    /** El aviso hidrologico de tu rio que todavia no rige: Inicio lo dice en un chip punteado, sin subir ningun nivel. */
    val proximoTuRio: ProximoDelRio? = null,
    /**
     * Lo que dice cada rio con trazo de otro departamento que pasa a LEJOS_KM o menos (por rio_ana), suba o no la zona:
     * suma a la zona como los del departamento (el Mantaro con un aviso naranja de una estacion cercana, junto a Huanta;
     * zonaAhora.js nivelRio con el principal). Tambien uno del departamento sin su fila de senales (no esta en `trazados`).
     */
    val trazadosFuera: Map<String, AporteRio> = emptyMap(),
    /**
     * Sin tu rio, lo que dice la estacion de ANA sin rio trazado que da el medidor de Inicio (PrincipalZona.suelta), si
     * dice algo (aviso o mas): suma a la zona como un rio (zonaAhora.js calcularZona, paso 3). null si no.
     */
    val aporteSuelta: AporteRio? = null,
    /**
     * Las lecturas de ANA de cada rio con trazo del pais (por rio_ana), con la regla del mapa (Cauces.lecturasDeRios): las
     * mismas con que la zona mide sus rios. Con ellas Inicio elige el rio de su medidor (PrincipalZona) sin volver a medir.
     */
    val lecturasTrazo: Map<String, List<CaudalActual>> = emptyMap(),
    /**
     * Los avisos hidrologicos de cada rio con trazo que la zona miro (los del departamento y los que pasan a LEJOS_KM o
     * menos), por donde quedan (AvisosHidro.separar), por rio_ana: los mismos que suben la zona, para el medidor de Inicio.
     */
    val tramos: Map<String, AvisosTramo> = emptyMap(),
    /** La zona de cada rio vigilado del departamento (por su id), con la ventana de la zona: la misma de sus aportes. */
    val zonasVigilados: Map<String, EstadoZona> = emptyMap(),
) {
    /** Sin estaciones de ANA, la lluvia revisada de SENAMHI sostiene la calma. */
    val lluviaCuenta: Boolean get() = riosZona == RiosZona.SIN_ESTACIONES && coberturaLluvia > 0

    /** El lector de avisos de SENAMHI leyo todo en su ultima vuelta: se puede decir "no hay avisos". */
    val avisosConfirmados: Boolean get() = avisos == EstadoLector.OK && salud?.get("avisos")?.ok == true

    /** Cuando reviso SIFEC los avisos de SENAMHI por ultima vez (el latido 'avisos'). */
    val avisosRevisadosMs: Long? get() = salud?.get("avisos")?.tsMs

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
    private val SIN_AVISOS = AvisosTramo()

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
        // los rios con trazo que llegaron (del pais): los del departamento cuentan para la cobertura, los aportes y la lista;
        // tu rio se busca entre todos (tuRio)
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
        // con caudal_actual sin ninguna lectura con nivel de alerta, la fecha del pais sale de su historial: mientras llega
        // o si su consulta fallo sin una fecha de antes, no se decide si ANA esta atrasada ni se dicen sus textos (nunca
        // "ANA no envía... desde el 18 dic"): los rios quedan leyendose o sin leer (salud.js anaDelPais)
        val sinFechaPais = caudales != null && e.respaldoPaisMs == null && !e.respaldoPaisLeido && Salud.sinLecturaConUmbral(caudales)
        // solo por la hora, como la web y titular.py ana_caida: sin latidos una lectura de 7 h tampoco es de hoy
        val anaAtrasada = caudales != null && !sinFechaPais && Salud.anaAtrasada(anaUltimaPais, ahora)
        // "ANA no envía..." solo si quien la lee anoto que no respondio (zonaAhora.js rz.sinLector); sin la fecha del pais
        // tampoco se culpa a nadie
        val sinLector = (anaAtrasada && Salud.lectorSinAna(salud) == null) || sinFechaPais
        val ventanaH = if (anaAtrasada) Salud.VENTANA_MEDIDOS_H else Salud.VENTANA_CON_DATO_H
        val ventanaMs = ventanaH * HORA_MS

        // ANA en la zona: estaciones con nivel de alerta, rios con trazo con estaciones y vigilados (lo que se conoce, aunque
        // caudal_actual llegue vacia) y cuales midieron en la ventana
        // las senales de cada rio por rio_ana: las de todos los que llegaron (tu rio puede ser de otro departamento)
        val senalPorRio = e.senalesRios?.associateBy { it.rio_ana } ?: emptyMap()
        val estacionesDepto = caudales.orEmpty().filter { Departamentos.mismo(it.departamento, depto) && it.umbral_alerta != null }
        // las lecturas de ANA de cada rio con trazo (todos los que llegaron), con la regla del mapa (Cauces.lecturasDelCauce:
        // su lista, las de su rio junto al trazo y, sin lista, las de su caja), una sola vez
        val lecturasTrazo = Cauces.lecturasDeRios(e.rios.orEmpty(), caudales.orEmpty(), e.trazos.orEmpty())
        // los avisos hidrologicos de cada rio con trazo por donde quedan (AvisosHidro.separar; zonaAhora.js
        // avisosHidroCerca), una sola vez por rio y solo de los que cuentan (los del departamento y los que tuRio mide): su
        // estacion por su codigo o su nombre en la tabla de estaciones o en las lecturas de ANA del rio; un rio corto que pasa
        // por tu zona cuenta entero (sin sus trazos no se sabe si pasa: "puede ser de tu tramo"; mientras llegan, espera) y
        // uno cuyo trazo pasa a mas de RADIO_LOCAL_KM no tiene estaciones de tu tramo
        val largos = e.rios?.associate { it.rio_ana to it.km }.orEmpty()
        // por donde pasa cada rio, una sola vez (medir el trazo cuesta): lo usan sus avisos y lo que la zona espera
        val pasos = HashMap<String, PasoRio>()
        val paso = { rioAna: String ->
            pasos.getOrPut(rioAna) {
                val largo = largos[rioAna]
                PasoRio(largo != null && largo <= AvisosHidro.RIO_CORTO_KM, pasoTrazo(e.trazos, rioAna, e.trazosPendientes, e.centro))
            }
        }
        val tramos = HashMap<String, AvisosTramo>()
        val tramo = { rioAna: String ->
            tramos.getOrPut(rioAna) {
                val avisos = senalPorRio[rioAna]?.avisos_hidro.orEmpty()
                if (avisos.isEmpty()) SIN_AVISOS
                else AvisosHidro.separar(avisos, e.centro, e.estaciones, e.estadoEstaciones, lecturasTrazo[rioAna].orEmpty(), ahora) { paso(rioAna) }
            }
        }
        val tramosDepto = resumenes.orEmpty().associate { it.rio_ana to tramo(it.rio_ana) }
        val medidas: List<List<Long>> =
            estacionesDepto.map { c -> listOfNotNull(c.takeIf { it.valor != null }?.let { Cauces.lecturaMs(it) }) } +
                resumenes.orEmpty().filter { it.estaciones.isNotEmpty() }.map { r ->
                    lecturasTrazo[r.rio_ana].orEmpty().filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) } +
                        senalPorRio[r.rio_ana]?.lecturas.orEmpty().filter { it.valor != null }.mapNotNull { Rios.lecturaMs(it) }
                } +
                vigDepto.map { v -> listOfNotNull(caudales?.let { Cauces.caudalDelRio(v, it) }?.takeIf { it.valor != null }?.let { Cauces.lecturaMs(it) }) }
        // sin ninguna lectura de sus estaciones en caudal_actual, la ultima del historial dice que el departamento tiene
        // rios de ANA (usePanorama riosConocidos): no es un departamento sin estaciones que la lluvia pueda dar por normal
        val conocidos = if (medidas.isEmpty() && e.respaldoDeptoMs != null) 1 else medidas.size
        val medidos = medidas.count { g -> g.any { ahora - it <= ventanaMs } }
        val anaDesde = medidas.flatten().maxOrNull() ?: e.respaldoDeptoMs ?: anaUltimaPais
        // la lectura mas nueva de las estaciones del propio departamento con nivel de alerta (tambien las de nivel bajo)
        // o, sin ninguna en caudal_actual, la de su historial: la fecha del corte de la zona sola (nivel.js anaDesde, con
        // riosBajasUltima; ui/alertas/VacioAlertas.kt). Los rios con trazo medidos en otro departamento no cuentan
        val anaDepto = estacionesDepto.filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull() ?: e.respaldoDeptoMs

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
        // el corte de un solo departamento (ANA al dia en el resto y sus propias estaciones sin medir en la ventana y sin
        // datos hace mas de 30 h) se dice como el corte largo, con su fecha (nivel.js anaLargaZona; titular.py
        // _falta_larga). Sin ninguna medida de crecida y sin solo estaciones de nivel bajo medidas (nivel.js sinMedicion)
        val cobertura = caudales?.let { Rios.coberturaAna(it, depto, ahora, ventanaMs) }
        val soloBajas = cobertura == 0 && estacionesDepto.any { Rios.deNivelBajo(it) && Rios.medidaEn(it, ahora, ventanaMs) }
        val sinMedicionDepto = cobertura == 0 && !soloBajas && (estacionesDepto.isNotEmpty() || e.respaldoDeptoMs != null)
        val deptoSinDatos = !sinFechaPais && !corteLargo && !sifecDetenido && sinMedicionDepto && Salud.corteLargoZona(anaDepto, anaAtrasada, ahora)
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
        // cada rio con las lecturas de la regla del mapa (lecturasTrazo), las mismas del medidor y del aporte a la zona
        val rios = Rios.resumirZona(
            depto, if (caudales != null) e.vigilados.orEmpty() else emptyList(), e.senalesVigilados.orEmpty(), caudales.orEmpty(),
            senalesRios.orEmpty(), nombres, ahora, e.centro, resumenes.orEmpty(), falta, ventanaMs, lecturasTrazo.takeIf { caudales != null },
            tramos = tramosDepto,
        )

        // los rios vigilados: su zona, lo que suman y la frase de los que suben la zona
        val zonasVig = vigDepto.associate { v -> v.id to zonaVigilado(v, e.senalesVigilados, caudales, ahora, ventanaMs) }
        val aporteVigilado = vigDepto.associate { v -> v.id to aporteDeVigilado(zonasVig.getValue(v.id), e.senalesVigilados) }
        val causasVig = vigDepto.mapNotNull { v ->
            val aporte = aporteVigilado[v.id] ?: return@mapNotNull null
            if (aporte.orden > Nivel.AVISO.orden) return@mapNotNull null
            fraseVigilado(v.nombre ?: v.id, zonasVig.getValue(v.id))?.let { AporteRio(aporte, it) }
        }

        // los rios con trazo: lo que pasa a RADIO_LOCAL_KM o menos del centro (de sus avisos hidrologicos, los de tu tramo);
        // la alerta de una estacion mas lejana, como "aviso" si el rio pasa a LEJOS_KM o menos (por donde pasa se mide solo
        // entonces, una vez: `paso`)
        val trazados: Map<String, AporteRio> = rios.filter { !it.vigilado }
            .mapNotNull { r ->
                aporteTrazado(r, lecturasTrazo[r.rioAna].orEmpty(), e.centro, ahora, ventanaMs, tramo(r.rioAna)) {
                    paso(r.rioAna).trazo == PasoTrazo.CERCA
                }?.let { r.rioAna to it }
            }
            .toMap()

        val faltan = if (e.leyendo) RiosZona.PENDIENTES else RiosZona.SIN_LEER
        val riosZona = when {
            cobertura == null || sinFechaPais -> faltan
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
        // tu rio (a LEJOS_KM o menos del centro, medido hasta su trazo): sin medicion fresca de ANA, solo sus propias
        // estaciones de SENAMHI lo pueden dar en normal (la red del departamento, de otros rios, no dice nada de el:
        // zonaAhora.js senamhiDelRio); sin tu rio ni un rio cercano con estaciones, la red del departamento. Lo que se esta
        // leyendo o no se pudo leer no tiene reemplazo; sin saber por donde pasan los rios (sus trazos sin leer), tampoco
        val enNormal = e.hidro?.let { HidroSenamhi.estacionesEnNormal(it, depto, ahora) }
            ?.takeIf { riosZona != RiosZona.CUBIERTOS && riosZona != RiosZona.SIN_LEER && riosZona != RiosZona.PENDIENTES && !lluviaCuenta }
        // tu rio siempre (tambien con ANA cubriendo el departamento): un rio de otro departamento que pasa a LEJOS_KM o menos
        // suma a la zona como los del departamento (zonaAhora.js nivelRio con el principal: el Mantaro junto a Huanta)
        val tu = tuRio(
            rios, vigDepto, e.rios, ids, senalPorRio, lecturasTrazo, caudales.orEmpty(), e.trazos, aporteVigilado, trazados, e.centro, ahora, ventanaMs,
            tramo,
        )
        val principal = tu.principal
        // sin tu rio, la estacion de ANA sin rio trazado a PrincipalZona.MEDIDOR_SUELTO_KM o menos hace de rio
        // (zonaAhora.js calcularZona, paso 3): da el medidor de Inicio y su estado sube la zona como el de un rio (un
        // medidor en rojo bajo "Normal" seria una calma falsa; alerta_actual no trae la de otro departamento). Solo con
        // los caudales, los rios y sus trazos leidos: sin ellos no se sabe cuales son sueltas. Un vigilado sin cauce (no se
        // sabe a cuanto pasa) o a LEJOS_KM o menos da el medidor (PrincipalZona.vigilado): entonces no hay suelta
        fun conVigiladoCerca() = vigDepto.any { v ->
            DistanciasRio.metrosAlCauce(e.centro.lat, e.centro.lon, GeoJson.parsear(v.cauce)).let { it == null || it <= DistanciasRio.LEJOS_M }
        }
        val aporteSuelta = if (principal == null && caudales != null && e.rios != null && e.trazos != null && !conVigiladoCerca()) {
            PrincipalZona.suelta(PrincipalZona.sueltas(caudales, lecturasTrazo, e.vigilados.orEmpty()), e.centro, ahora)?.let { aporteDeSuelta(it) }
        } else null
        // tu rio con una senal (un aviso, una estacion en alerta) no se calma con la red de SENAMHI
        val conSenal = principal != null && principal.rango > 0
        val delRio = if (enNormal != null && !tu.incierto && !conSenal && tu.rioSenamhi != null && principal?.anaFresca != true) {
            HidroSenamhi.delRio(e.hidro.orEmpty(), tu.rioSenamhi, e.centro, ahora, RADIO_LOCAL_KM)
        } else null
        // la frase nombra al rio como la lista de rios ("el río Crisnejas"), no por su clave
        val senamhiRio = delRio?.takeIf { it.marca == null }?.normal?.let { it.copy(rio = tu.nombreSenamhi ?: it.rio) }
        // lo que marca la red en tu rio, aunque ANA lo cubra o no haya calma que dar (zonaAhora.js senamhiDelRio: el chip de
        // SENAMHI dice primero lo de tu rio); solo informa, no entra en el nivel
        val marcaSenamhiRio = if (delRio != null) delRio.marca else e.hidro?.let { h ->
            tu.rioSenamhi?.let { HidroSenamhi.delRio(h, it, e.centro, ahora, RADIO_LOCAL_KM)?.marca }
        }
        val senamhiEstaciones = enNormal?.takeIf { !tu.incierto && principal == null && tu.rioSenamhi == null }
        // mientras llegan los trazos no se dice que no se pudieron leer
        val trazosSinLeer = enNormal != null && tu.incierto && !e.leyendo && !e.trazosPendientes

        // lo que la zona aun espera: los trazos (Inicio se publica sin ellos) o la tabla de estaciones para ubicar un aviso
        // hidrologico de un rio que cuenta (zonaAhora.js hidroPendiente)
        val consultando = when {
            e.trazosPendientes -> CONSULTANDO_RIOS
            tramos.values.any { it.pendientes.isNotEmpty() } -> CONSULTANDO_HIDRO
            else -> null
        }
        // un aviso hidrologico vigente de otro tramo en un rio que cuenta y pasa a RADIO_LOCAL_KM o menos (o no se sabe por
        // donde): la calma no dice que no hay avisos de SENAMHI. El de un rio que pasa lejos no es de nada que este cerca
        val hidroOtroTramo = tramos.any { (rioAna, t) ->
            t.otros.any { Cauces.hidroVigente(listOf(it.aviso), ahora) != null } && paso(rioAna).trazo != PasoTrazo.LEJOS
        }
        val otraEstacion = principal?.takeIf { it.trazado }?.let { chipOtraEstacion(it.nombre, tramo(it.id), ahora) }
        // el que viene en tu rio: el de su fila (de un rio con trazo, solo el de tu tramo) o, de un rio de otro departamento,
        // el de su tramo
        val proximoTuRio = principal?.let { p ->
            val fila = rios.firstOrNull { it.vigilado == !p.trazado && it.rioAna == p.id }
            val prox = fila?.proximoHidro ?: if (fila == null && p.trazado) proximoDeTramo(tramo(p.id), ahora) else null
            prox?.let { ProximoDelRio(p.nombre, it) }
        }

        // con rios: los de ANA o las estaciones de la red hidrometrica del departamento; si esa red no se pudo leer, no se
        // sabe si no tiene: cuenta como con rios (zonaAhora.js conRios, titular.py con_rios)
        val conRios = conocidos > 0 || !redDepto.isNullOrEmpty() || e.hidro == null
        val fuentesCaidas = avisos == EstadoLector.FALLA || (hidro == EstadoLector.FALLA && conRios)
        val nivel = nivelZona(
            alertasZona, cobertura,
            aporteVigilado.values + trazados.values.mapNotNull { it.nivel } + tu.fuera.values.mapNotNull { it.nivel } + listOfNotNull(aporteSuelta?.nivel),
            coberturaLluvia,
            sinEstacionesAna = riosZona == RiosZona.SIN_ESTACIONES,
            anaSinDatos = riosZona == RiosZona.ANA_SIN_DATOS && senamhiEstaciones == null && senamhiRio == null,
            fuentesCaidas = fuentesCaidas,
            senamhiCubre = senamhiEstaciones != null || senamhiRio != null,
            esperando = consultando != null,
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
            marcaSenamhiRio = marcaSenamhiRio,
            deptoSinDatos = deptoSinDatos,
            anaDeptoMs = anaDepto,
            trazosSinLeer = trazosSinLeer,
            consultando = consultando,
            hidroOtroTramo = hidroOtroTramo,
            otraEstacion = otraEstacion,
            proximoTuRio = proximoTuRio,
            trazadosFuera = tu.fuera,
            aporteSuelta = aporteSuelta,
            lecturasTrazo = lecturasTrazo,
            tramos = tramos.toMap(),
            zonasVigilados = zonasVig,
        )
    }

    /** Mientras llegan los trazos de los rios (Inicio se publica sin esperarlos), con el texto de la web (zonaAhora.js cargandoRios). */
    const val CONSULTANDO_RIOS = "Consultando los ríos de ANA…"

    /** Mientras llega la tabla de estaciones que ubica un aviso hidrologico de un rio que cuenta. */
    const val CONSULTANDO_HIDRO = "Consultando los avisos hidrológicos de SENAMHI…"

    /**
     * Si la zona necesita la tabla de estaciones de SENAMHI para ubicar avisos hidrologicos (hooks/useZonaAhora.js
     * hayHidro): algun rio que cuenta tiene un aviso vivo (ni de descenso ni vencido). Cuentan los rios con trazo del
     * departamento que pasan a RADIO_LOCAL_KM o menos (solo ahi puede haber una estacion de tu tramo) y los de otros cuyo
     * trazo pasa a LEJOS_KM o menos, los mismos que mira Semaforo.zona; sin los trazos (o sin el de un rio con avisos) no se
     * sabe cuales pasan cerca y basta que alguno tenga. Sin la lista de rios o sus senales no hay avisos que ubicar.
     */
    fun pideEstaciones(
        departamento: String,
        centro: Coord,
        rios: List<RioCauceResumen>?,
        senales: List<RioCauceSenal>?,
        trazos: Map<String, TrazoRio>?,
        ahoraMs: Long,
    ): Boolean {
        if (rios == null || senales == null) return false
        val conAvisos = senales.asSequence().filter { AvisosHidro.hayVivos(it.avisos_hidro, ahoraMs) }.map { it.rio_ana }.toSet()
        if (conAvisos.isEmpty()) return false
        if (trazos == null) return true
        return rios.any { f ->
            if (f.rio_ana !in conAvisos) return@any false
            val p = pasoTrazo(trazos, f.rio_ana, enCamino = false, p = centro)
            if (Departamentos.enLista(f.departamento, departamento)) p != PasoTrazo.LEJOS
            else p == PasoTrazo.CERCA || p == PasoTrazo.SIN_TRAZO
        }
    }

    /**
     * Por donde pasa el trazo de un rio respecto de `p` (PasoTrazo): a LEJOS_KM o menos, hasta RADIO_LOCAL_KM o mas lejos;
     * primero su caja, que es barata, y despues el trazo. Sin los trazos, EN_CAMINO si todavia llegan (`enCamino`) y si no
     * SIN_TRAZO; un rio sin trazo entre ellos, SIN_TRAZO.
     */
    internal fun pasoTrazo(trazos: Map<String, TrazoRio>?, rioAna: String, enCamino: Boolean, p: Coord): PasoTrazo {
        if (trazos == null) return if (enCamino) PasoTrazo.EN_CAMINO else PasoTrazo.SIN_TRAZO
        val trazo = trazos[rioAna] ?: return PasoTrazo.SIN_TRAZO
        if (kmACaja(p, trazo.caja) > RADIO_LOCAL_KM) return PasoTrazo.LEJOS
        val km = DistanciasRio.metrosAlCauce(p.lat, p.lon, trazo.lineas)?.let { it / 1000 } ?: return PasoTrazo.SIN_TRAZO
        return when {
            km <= LEJOS_KM -> PasoTrazo.CERCA
            km <= RADIO_LOCAL_KM -> PasoTrazo.MEDIO
            else -> PasoTrazo.LEJOS
        }
    }

    /**
     * El chip de otra estacion de tu rio (zonaAhora.js chipOtraEstacion, la parte de los avisos): el aviso hidrologico de
     * otro tramo que mas sube, "En Cacao (a 151 km) rige un aviso hidrológico amarillo de SENAMHI para el río Huayllabamba";
     * sin estacion conocida, "En otro tramo rige ...". Su nivel pinta el chip, nunca la zona. null si no hay. `nombre`: el
     * del rio ("Río Huayllabamba"); Inicio lo pide tambien para el rio de su medidor (PrincipalZona), con sus avisos por
     * tramo (ZonaAhora.tramos).
     */
    fun chipOtraEstacion(nombre: String, t: AvisosTramo, ahoraMs: Long): ChipOtraEstacion? {
        val (o, h) = t.otros.mapNotNull { o -> Cauces.hidroVigente(listOf(o.aviso), ahoraMs)?.let { o to it } }
            .minByOrNull { Nivel.deZona(it.second.nivel).orden } ?: return null
        val donde = o.nombre?.let { n -> "En $n" + (o.km?.let { " (a ${Geo.distanciaTexto(it)})" } ?: "") } ?: "En otro tramo"
        val sinSentido = if (h.indeterminado) " (no indica si es crecida o descenso)" else ""
        val texto = "$donde rige un aviso hidrológico ${Cauces.colorAviso(o.aviso.nivel) ?: ""} de SENAMHI para ${elRio(nombre)}$sinSentido"
        return ChipOtraEstacion(texto.replace("  ", " "), Nivel.deZona(h.nivel))
    }

    /** El aviso que viene de un rio con trazo, solo de tu tramo, si sube sobre el que rige ahi (Cauces.proximoHidro). */
    private fun proximoDeTramo(t: AvisosTramo, ahoraMs: Long): ProximoHidro? =
        Cauces.proximoHidro(t.proximos, Cauces.hidroVigente(t.locales.map { it.aviso }, ahoraMs), ahoraMs)

    /**
     * Un rio que puede ser tu rio (zonaAhora.js candidatosZona, vigCerca y traCerca): `km` hasta su trazo (null si no se
     * sabe); `rango`, el de su zona en tu tramo (sin senales cuenta como normal, zonaAhora.js DE_ZONA); `anaFresca`, una
     * medicion de ANA que vale; `soloTrazo`, un trazo sin estaciones de ANA ni de SENAMHI, sin lecturas ni avisos (no sabe
     * nada del agua); `rio`, el nombre con el que se buscan sus estaciones de SENAMHI (zonaAhora.js senamhiDelRio: el rio
     * de su fila, `fila.rio`, o su rio_ana si no lo trae; HidroSenamhi.claveRio los compara sin tildes ni alias);
     * `nombre`, como se lo nombra en la frase ("Río Crisnejas"); `id`, su rio_ana (o el id del vigilado).
     */
    private class Candidato(
        val trazado: Boolean, val km: Double?, val rango: Int, val anaFresca: Boolean, val soloTrazo: Boolean, val rio: String, val nombre: String,
        val id: String,
    )

    /**
     * Tu rio para la red hidrometrica de SENAMHI (zonaAhora.js): `principal`, el de nivel mas alto en tu tramo entre los
     * vigilados y los rios con trazo a LEJOS_KM o menos que tienen estaciones de ANA (aunque hoy no midan), lecturas, un
     * aviso hidrologico o una senal (empatados, el vigilado y despues el mas cercano); `rioSenamhi`, el principal o, sin el,
     * el rio mas cercano a LEJOS_KM o menos que no sea solo un trazo. Los rios con trazo son los del pais, como la web
     * (zonaAhora.js candidatosZona recorre todos los trazos): el Mantaro, de Junin y Huancavelica, pasa a 9 km de Huanta
     * (Ayacucho). `incierto`: un rio con trazo del departamento que no se puede ubicar (su trazo sin leer y sin una
     * estacion de ANA a LEJOS_KM o menos), los trazos sin leer (no se sabe que rios del pais pasan cerca) o la lista de los
     * rios sin leer: podria ser tu rio, asi que ni la red del departamento ni la de un rio dan la calma. `fuera`: lo que
     * dice cada rio de otro departamento a LEJOS_KM o menos (por rio_ana), con la misma regla que los del departamento (y
     * el de uno del departamento que no esta entre sus aportes: sin su fila de senales).
     */
    private class TuRio(
        val principal: Candidato?, val rioSenamhi: String?, val nombreSenamhi: String?, val incierto: Boolean, val fuera: Map<String, AporteRio>,
    )

    private fun tuRio(
        rios: List<RioResumen>,
        vigDepto: List<RioVigiladoMapa>,
        resumenes: List<RioCauceResumen>?,
        delDepto: Set<String>,
        senalPorRio: Map<String, RioCauceSenal>,
        lecturasTrazo: Map<String, List<CaudalActual>>,
        caudales: List<CaudalActual>,
        trazos: Map<String, TrazoRio>?,
        aporteVigilado: Map<String, Nivel>,
        trazados: Map<String, AporteRio>,
        centro: Coord,
        ahoraMs: Long,
        ventanaMs: Long,
        tramo: (String) -> AvisosTramo,
    ): TuRio {
        // sin la lista de los rios con trazo no se sabe cuales pasan cerca
        var incierto = resumenes == null
        var cercano: Candidato? = null
        val fuera = LinkedHashMap<String, AporteRio>()
        val vigCerca = mutableListOf<Candidato>()
        for (v in vigDepto) {
            // del vigilado se mide hasta su cauce (o su centro, o su estacion)
            val km = DistanciasRio.metrosAlCauce(centro.lat, centro.lon, GeoJson.parsear(v.cauce))?.let { it / 1000 }
                ?: v.centro_lat?.let { la -> v.centro_lon?.let { lo -> Geo.distanciaKm(centro.lat, centro.lon, la, lo) } }
                ?: Cauces.caudalDelRio(v, caudales)?.let { c -> distancia(c, centro) }
            // (rio_vigilado_mapa siempre trae su cauce; sin el ni su centro ni su estacion ubicada, no se lo puede medir)
            if (km == null) continue
            val r = rios.firstOrNull { it.vigilado && it.rioAna == v.id }
            val c = Candidato(false, km, rango(aporteVigilado[v.id]), r?.sinMedicion == false, false, v.rio_ana ?: v.nombre ?: v.id, r?.nombre ?: v.nombre ?: v.id, v.id)
            if (cercano == null || km < cercano.km!!) cercano = c
            if (km <= LEJOS_KM) vigCerca += c
        }
        val traCerca = mutableListOf<Candidato>()
        val vigiladas = vigDepto.flatMap { listOf(Cauces.sinTildes(it.id), Cauces.sinTildes(it.rio_ana)) }.filter { it.isNotEmpty() }.toSet()
        for (f in resumenes.orEmpty()) {
            if (Cauces.sinTildes(f.rio_ana) in vigiladas) continue   // el vigilado ya va arriba, con su cauce
            val trazo = trazos?.get(f.rio_ana)
            // un trazo cuya caja queda a mas de LEJOS_KM no es tu rio ni el cercano que cuenta: no se mide (son 124)
            if (trazo != null && kmACaja(centro, trazo.caja) > LEJOS_KM) continue
            val lecturas = lecturasTrazo[f.rio_ana].orEmpty()
            val senal = senalPorRio[f.rio_ana]
            val soloTrazo = f.estaciones.isEmpty() && trazo?.senamhi?.isEmpty() == true && lecturas.isEmpty() && senal?.avisos_hidro.isNullOrEmpty()
            // hasta su trazo; sin el, hasta su estacion de ANA mas cercana (el trazo queda a 1 km o menos de ella)
            val km = if (trazo != null) DistanciasRio.metrosAlCauce(centro.lat, centro.lon, trazo.lineas)?.let { it / 1000 }
            else lecturas.mapNotNull { distancia(it, centro) }.minOrNull()?.takeIf { it <= LEJOS_KM }
            if (km == null) {
                // sin saber por donde pasa, un rio del departamento que algo dice del agua podria ser el tuyo; sin ningun
                // trazo leido, cualquiera del pais
                if (!soloTrazo && (trazos == null || f.rio_ana in delDepto)) incierto = true
                continue
            }
            if (km > LEJOS_KM) continue
            val r = rios.firstOrNull { !it.vigilado && it.rioAna == f.rio_ana }
            val nombre = r?.nombre ?: f.nombre ?: f.rio ?: f.rio_ana
            // su nivel en tu tramo: el de los aportes de la zona (rios del departamento) o, de un rio de otro departamento,
            // el mismo calculo hecho aqui, con la senal de su cuenca y sus avisos de tu tramo: suma a la zona (`fuera`)
            // (ya pasa a LEJOS_KM o menos: la alerta de una estacion lejana cuenta como "aviso"). Un rio del departamento
            // sin su fila de senales (o con esa consulta caida) no entra en los aportes de la zona: se calcula aqui, como
            // uno de afuera (su medidor no puede quedar en rojo bajo una zona en calma)
            val aporte = if (f.rio_ana in delDepto && senalPorRio.containsKey(f.rio_ana)) trazados[f.rio_ana]
            else aporteTrazado(
                RioResumen(f.rio_ana, nombre, Nivel.SIN_DATO, "", "", cuenca = senal?.let { Rios.cuenca(it, ahoraMs) }),
                lecturas, centro, ahoraMs, ventanaMs, tramo(f.rio_ana), cerca = { true },
            )?.also { fuera[f.rio_ana] = it }
            val rango = rango(aporte?.nivel)
            // de sus avisos hidrologicos solo cuentan los de tu tramo (ya en `rango`) y los que esperan la tabla de
            // estaciones: un aviso de otro tramo no hace tu rio a un trazo sin estaciones (zonaAhora.js traCerca)
            val medible = lecturas.isNotEmpty() || f.estaciones.isNotEmpty() || rango > 0 || tramo(f.rio_ana).pendientes.isNotEmpty()
            val anaFresca = r?.sinMedicion == false || lecturas.any { it.valor != null && Cauces.medicionAlDia(it, ahoraMs, ventanaMs) }
            val c = Candidato(true, km, rango, anaFresca, soloTrazo, f.rio?.takeIf { it.isNotBlank() } ?: f.rio_ana, nombre, f.rio_ana)
            if (cercano == null || km < cercano.km!!) cercano = c
            if (medible) traCerca += c
        }
        traCerca.sortBy { it.km }
        var principal: Candidato? = null
        for (c in vigCerca + traCerca) {
            val p = principal
            if (p == null) principal = c
            else if (c.rango > p.rango) principal = c
            else if (c.rango == p.rango && c.trazado == p.trazado && c.km!! < p.km!!) principal = c
        }
        val delRio = principal ?: cercano?.takeIf { it.km!! <= LEJOS_KM && !it.soloTrazo }
        return TuRio(principal, delRio?.rio, delRio?.nombre, incierto, fuera)
    }

    /** Km de `p` a la caja (0 dentro): ningun punto del trazo queda mas cerca. */
    private fun kmACaja(p: Coord, c: Caja): Double =
        Geo.distanciaKm(p.lat, p.lon, p.lat.coerceIn(c.sur, c.norte), p.lon.coerceIn(c.oeste, c.este))

    /** El nivel para elegir tu rio: sin peligro (sin senales, sin datos) cuenta como normal (zonaAhora.js DE_ZONA y rango). */
    private fun rango(n: Nivel?): Int = when (n) {
        Nivel.EMERGENCIA -> 3
        Nivel.ALERTA -> 2
        Nivel.AVISO -> 1
        else -> 0
    }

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
     * enviar mediciones de rios que el departamento tiene (`anaSinDatos`), con un lector de SENAMHI caido
     * (`fuentesCaidas`) o mientras falta algo que puede subirlo (`esperando`: los trazos, o la tabla de estaciones para
     * ubicar un aviso hidrologico): un rio tranquilo no dice nada de los avisos que no se pudieron leer.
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
        esperando: Boolean = false,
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
        val calma = alertasZona != null && cubierta && !anaSinDatos && !fuentesCaidas && !esperando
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
     *    lejana no es la de tu tramo, pero si el rio pasa a LEJOS_KM o menos (`cerca`, que se mide solo si hace falta) su
     *    alerta o emergencia cuenta como "aviso" y lo dice (zonaAhora.js acotarLejana: la misma regla con que ese rio
     *    puede dar el medidor de Inicio, PrincipalZona.acotarLejana);
     *  - sus avisos hidrologicos de SENAMHI de tu tramo (`tramo`, AvisosHidro.separar; zonaAhora.js estadoLocalTrazado):
     *    el de su estacion a RADIO_LOCAL_KM o menos (o de un rio corto que pasa por tu zona) con su color; uno que no se
     *    pudo ubicar y puede ser de tu tramo, a lo mas "aviso", diciendolo (conAvisosSinUbicar); los de otro tramo no
     *    suben nada ni se dicen aqui (los nombra el chip de otra estacion de tu rio);
     *  - una senal de lluvia sobre su cuenca (solo si alguien la copio en rio_cauce_senal) es "aviso".
     * Manda el que mas sube; `detalle` dice donde queda la estacion del aviso hidrologico. null si no dice nada.
     */
    fun aporteTrazado(
        r: RioResumen,
        lecturasRio: List<CaudalActual>,
        centro: Coord,
        ahoraMs: Long,
        ventanaMs: Long,
        tramo: AvisosTramo,
        cerca: () -> Boolean = { false },
    ): AporteRio? {
        if (r.vigilado) return null
        val nombre = nombreRio(r.nombre)
        val ana = anaCercana(nombre, lecturasRio, centro, ahoraMs, ventanaMs, cerca)
        val hidro = hidroDelTramo(nombre, tramo, ahoraMs)
        val cuenca = r.cuenca?.let { AporteRio(Nivel.AVISO, "$nombre, en su cuenca: ${it.linea.removePrefix("Cuenca: ").replaceFirstChar { c -> c.lowercase() }}") }
        val mas = listOfNotNull(hidro, ana, cuenca).minByOrNull { it.nivel?.orden ?: Int.MAX_VALUE } ?: return null
        return if (hidro != null && mas !== hidro) mas.copy(detalle = hidro.detalle) else mas
    }

    /**
     * La estacion de ANA del rio mas cercana al centro con nivel de alerta (entre las que midieron en la ventana, 30 h o
     * 3 h con ANA atrasada; si ninguna, entre las ultimas conocidas: una alerta vieja se dice con su hora), si queda a
     * RADIO_LOCAL_KM o menos y su zona dice algo (aviso o mas). Mas lejos, solo si el rio pasa a LEJOS_KM o menos
     * (`cerca`) y la estacion esta en alerta o emergencia: "aviso", con las palabras de la web (zonaAhora.js titularCorto,
     * paso 5): "Río Chicama: está en alerta en Sauzal (a 65 km), según ANA."
     */
    private fun anaCercana(
        nombre: String, lecturas: List<CaudalActual>, centro: Coord, ahoraMs: Long, ventanaMs: Long, cerca: () -> Boolean,
    ): AporteRio? {
        val conValor = lecturas.filter { it.valor != null }
        val base = conValor.filter { Cauces.medicionAlDia(it, ahoraMs, ventanaMs) }.ifEmpty { conValor }
        val cercana = Cauces.lecturaParaOrigen(base, centro.lat, centro.lon) ?: return null
        val zona = Cauces.estadoZona(cercana.lectura, ahoraMs = ahoraMs, ventanaMs = ventanaMs)
        if (cercana.km > RADIO_LOCAL_KM) {
            val real = when (zona.nivel) {
                NivelZona.EMERGENCIA -> "emergencia"
                NivelZona.ALERTA -> "alerta"
                else -> return null
            }
            if (!cerca()) return null
            return AporteRio(Nivel.AVISO, "$nombre: está en $real en ${cercana.lectura.estacion} (a ${Geo.distanciaTexto(cercana.km)}), según ANA.")
        }
        val nivel = aporteRio(zona)
        if (nivel.orden > Nivel.AVISO.orden) return null
        val s = zona.senales.firstOrNull() ?: return null
        return AporteRio(nivel, "$nombre: ${s.titulo.replaceFirstChar { it.lowercase() }}, en ${cercana.lectura.estacion}, a ${Geo.distanciaTexto(cercana.km)}.")
    }

    /**
     * Lo que la estacion suelta del medidor (PrincipalZona.suelta) suma a la zona: su zona si dice algo (aviso o mas), con
     * su estacion y a cuanto queda, como la de un rio con trazo: "Lago Titicaca: el río pasó su nivel de alerta (ANA), en
     * Puno, a 3,2 km.". null si no dice nada.
     */
    private fun aporteDeSuelta(s: RioMedidor): AporteRio? {
        val nivel = aporteRio(s.estado)
        if (nivel.orden > Nivel.AVISO.orden) return null
        val senal = s.estado.senales.firstOrNull() ?: return null
        val donde = s.estacion?.takeIf { it != s.nombre }?.let { ", en $it" } ?: ""
        val km = s.km?.let { ", a ${Geo.distanciaTexto(it)}" } ?: ""
        return AporteRio(nivel, "${s.nombre}: ${senal.titulo.replaceFirstChar { it.lowercase() }}$donde$km.")
    }

    /**
     * El aviso hidrologico de tu tramo que mas sube (null si ninguno): el de su estacion a RADIO_LOCAL_KM o menos, con
     * donde queda ("Río Crisnejas: aviso hidrológico naranja de SENAMHI N.º 900, en San Marcos, a 24 km."), o uno que no
     * se pudo ubicar, a lo mas "aviso" (un rojo tampoco da emergencia): "SIFEC no pudo ubicar la estación Cacao de este
     * aviso: puede ser de tu tramo." (zonaAhora.js conAvisosSinUbicar). A igual nivel, el ubicado.
     */
    private fun hidroDelTramo(nombre: String, t: AvisosTramo, ahoraMs: Long): AporteRio? {
        val local = Cauces.hidroVigente(t.locales.map { it.aviso }, ahoraMs)?.let { h ->
            val u = t.locales.first { it.aviso === h.aviso }
            val nivel = Nivel.deZona(h.nivel)
            if (u.km != null && u.nombre != null) {
                val km = Geo.distanciaTexto(u.km)
                AporteRio(nivel, "$nombre: ${textoAviso(h)}, en ${u.nombre}, a $km.", "La estación del aviso, ${u.nombre}, queda a $km.")
            } else {
                AporteRio(nivel, "$nombre: ${textoAviso(h)}.")
            }
        }
        val sinUbicar = Cauces.hidroVigente(t.sinUbicar.map { it.aviso }, ahoraMs)?.let { h ->
            val u = t.sinUbicar.first { it.aviso === h.aviso }
            AporteRio(
                Nivel.AVISO, "$nombre: ${textoAviso(h)}; SIFEC no pudo ubicar su estación.",
                "SIFEC no pudo ubicar la estación${u.nombre?.let { " $it" } ?: ""} de este aviso: puede ser de tu tramo.",
            )
        }
        return listOfNotNull(local, sinUbicar).minByOrNull { it.nivel?.orden ?: Int.MAX_VALUE }
    }

    /** "aviso hidrológico naranja de SENAMHI N.º 900" (y "; no indica si es crecida o descenso" si SENAMHI no lo dice). */
    private fun textoAviso(h: HidroVigente): String =
        "aviso hidrológico ${Cauces.colorAviso(h.aviso.nivel) ?: ""} de SENAMHI".replace("  ", " ") +
            (h.aviso.numero?.let { " N.º $it" } ?: "") + (if (h.indeterminado) "; no indica si es crecida o descenso" else "")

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
        // lo que aun se consulta (los trazos, la tabla de estaciones para ubicar un aviso hidrologico): mientras, nada de calma
        z.consultando?.let { if (z.nivel == Nivel.SIN_DATO) return listOfNotNull(fallaAvisos, fallaHidro, it).joinToString(" ") }
        // sin poder confirmar los avisos de SENAMHI no se dice "no hay avisos": lo que fallo y lo que se sabe de los rios
        if (!z.avisosConfirmados) return listOfNotNull(fallaAvisos, fallaHidro, fraseRios(z)).joinToString(" ")
        val sinAvisos = "En $d no hay avisos de SENAMHI por lluvias"
        // con un aviso hidrologico de otro tramo en un rio que cuenta, la calma habla solo de los avisos por lluvias de aqui
        // (zonaAhora.js hidroOtroTramo); con uno de tu rio que todavia no rige, de los que rigen ahora
        val ningunAviso = when {
            z.hidroOtroTramo -> "no hay avisos de SENAMHI por lluvias aquí"
            z.proximoTuRio != null -> "no hay avisos de SENAMHI vigentes ahora"
            else -> "no hay avisos de SENAMHI"
        }
        // la red hidrometrica de SENAMHI hace las veces de ANA: la calma de la web (zonaAhora.js titularCorto), con la
        // estacion de tu rio o con las del departamento
        z.senamhiRio?.let { r ->
            val frase = if (z.nivel == Nivel.NORMAL) {
                "Tranquilo en $d: ${elRio(r.rio)} está en nivel normal según la hidrometría de SENAMHI (estación ${r.estacion}, ${r.hora}) y $ningunAviso."
            } else "$sinAvisos. ${HidroSenamhi.fraseRio(r)}"
            return listOfNotNull(frase, fallaHidro).joinToString(" ")
        }
        z.senamhiEstaciones?.let { k ->
            val frase = if (z.nivel == Nivel.NORMAL) {
                "Tranquilo en $d: los ríos de $d están en nivel normal según la hidrometría de SENAMHI (${HidroSenamhi.estaciones(k)}) y $ningunAviso."
            } else "$sinAvisos. ${HidroSenamhi.fraseNormal(d, k)}"
            return listOfNotNull(frase, fallaHidro).joinToString(" ")
        }
        // los caudales de ANA no llegan (un corte largo, o las estaciones del departamento hace mas de 30 h) o SIFEC no
        // actualiza los rios: la frase de la web y del servidor, sin "pero"
        if ((z.riosZona == RiosZona.ANA_SIN_DATOS && (z.sifecDetenido || z.corteLargo)) || corteZona(z)) {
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
        z.senamhiRio?.let { if (z.riosZona != RiosZona.CUBIERTOS) return HidroSenamhi.fraseRio(it) }
        z.senamhiEstaciones?.let { if (z.riosZona != RiosZona.CUBIERTOS) return HidroSenamhi.fraseNormal(d, it) }
        val frase = fraseRiosAna(z)
        // la red de SENAMHI no da la calma sin saber por donde pasan los rios: se dice, sin repetir lo que la frase de ANA
        // ya dijo (que no se puede decir que esten normales)
        return if (z.trazosSinLeer) "$frase Tampoco se pudo leer por dónde pasan sus ríos." else frase
    }

    /** Lo que se sabe de los rios de ANA de la zona (fraseRios sin la red de SENAMHI). */
    private fun fraseRiosAna(z: ZonaAhora): String {
        val d = z.departamento
        val horas = "en las últimas ${z.ventanaH} horas"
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
            // lo medido es un rio con trazo que cruza el departamento, en una estacion de otro, y las del departamento estan
            // en el corte de la zona sola: el corte, con su fecha (zonaAhora.js fraseRios; titular.py _falta_larga)
            RiosZona.SIN_UMBRAL ->
                if (z.deptoSinDatos) "No sabemos cómo están los ríos de $d: ${Salud.caudalesNoLlegan(fechaCorte(z), z.ahoraMs)}."
                else "En $d, ANA no tiene estaciones con nivel de alerta medidas $horas: no se puede decir que los ríos estén normales."
            RiosZona.SIN_ESTACIONES -> when {
                z.lluviaCuenta -> "En $d, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de ${estacionesLluvia(z.coberturaLluvia)} de SENAMHI."
                !z.lluviaLeida -> "En $d no se pudo revisar la lluvia de las estaciones de SENAMHI, y ANA no tiene estaciones de ríos con nivel de alerta."
                else -> "En $d, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar."
            }
        }
    }

    /**
     * Lo que falta de los rios, para "pero ...": "ANA no envía mediciones de sus ríos desde ayer a las 08:00" (y, sin saber
     * por donde pasan, "y no se pudo leer por dónde pasan sus ríos").
     */
    private fun problemaRios(z: ZonaAhora): String {
        val problema = problemaRiosAna(z)
        return if (z.trazosSinLeer) "$problema y no se pudo leer por dónde pasan sus ríos" else problema
    }

    private fun problemaRiosAna(z: ZonaAhora): String {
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
            RiosZona.SIN_UMBRAL ->
                if (z.deptoSinDatos) Salud.caudalesNoLlegan(fechaCorte(z), z.ahoraMs) else "ANA no tiene aquí estaciones con nivel de alerta medidas $horas"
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

    /**
     * La fecha del corte: la del pais en un corte largo (una sola en todas partes); en el de la zona sola, la de las
     * estaciones del propio departamento (ZonaAhora.anaDeptoMs).
     */
    private fun fechaCorte(z: ZonaAhora): Long? = if (z.corteLargo) z.anaUltimaPaisMs else z.anaDeptoMs ?: z.anaUltimaMs

    /** El corte de la zona sola, con los rios sin medir (los del departamento o, medido solo un rio de otro, sin umbral). */
    private fun corteZona(z: ZonaAhora): Boolean =
        z.deptoSinDatos && (z.riosZona == RiosZona.ANA_SIN_DATOS || z.riosZona == RiosZona.SIN_UMBRAL)

    /**
     * La nota del corte largo de ANA ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), una sola vez en la
     * pantalla; en el corte de un solo departamento, con su fecha ("En Tacna, los caudales de ANA no llegan a SIFEC desde
     * el 15 dic."). null si no hay corte o si alguno de los `textos` ya lo dice (Salud.CORTE_ANA; la web: zonaAhora.js
     * notaAna).
     */
    fun notaCorte(z: ZonaAhora, vararg textos: String?): String? = when {
        textos.any { Salud.diceCorteAna(it) } -> null
        z.corteLargo -> Salud.textoCorteLargo(z.anaUltimaPaisMs, z.ahoraMs)
        corteZona(z) && !z.sifecDetenido -> Salud.textoCorteLargo(fechaCorte(z), z.ahoraMs, z.departamento)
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
        // "consultando los avisos hidrológicos de SENAMHI"
        z.consultando?.let { return it.removeSuffix("…").replaceFirstChar { c -> c.lowercase() } }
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
            RiosZona.SIN_UMBRAL ->
                if (z.deptoSinDatos) "ríos sin datos de ANA${Salud.desdeElDia(fechaCorte(z), z.ahoraMs)}" else "sin estaciones de ANA con nivel de alerta medidas"
            RiosZona.SOLO_BAJAS -> "sin estaciones de ANA con nivel de alerta medidas"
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
