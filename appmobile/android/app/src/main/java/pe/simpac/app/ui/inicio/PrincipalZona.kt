package pe.simpac.app.ui.inicio

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.AvisoUbicado
import pe.simpac.app.dominio.AvisosTramo
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.SenalZona
import pe.simpac.app.dominio.Semaforo

/**
 * Un rio que puede dar el medidor de Inicio (zonaAhora.js calcularZona: vigCerca, traCerca y la estacion suelta):
 *  - id: el del vigilado o el rio_ana del rio con trazo; null en una estacion sin rio trazado (`suelta`);
 *  - nombre: como se lo nombra ("Río Mashcón", "Río Mantaro", "Lago Titicaca"; la suelta sin rio, su estacion);
 *  - metros: hasta su trazo (null si no se sabe: un vigilado sin cauce);
 *  - estado: su zona en tu tramo (Cauces.estadoZona con acotarLejana y los avisos que no se pudieron ubicar);
 *  - lectura y km: su estacion de ANA mas cercana a ti con nivel de alerta (Cauces.lecturaParaOrigen) y a cuanto queda;
 *  - estacion: la que nombra el medidor (la de la lectura, la que vigila el rio o la primera de su lista);
 *  - rioAna y estaciones: el rio como lo escribe ANA y las estaciones de su trazo, para pedir su ultima lectura.
 */
data class RioMedidor(
    val id: String?,
    val nombre: String,
    val metros: Double?,
    val trazado: Boolean = false,
    val suelta: Boolean = false,
    val estado: EstadoZona,
    val lectura: CaudalActual? = null,
    val km: Double? = null,
    val estacion: String? = null,
    val rioAna: String? = null,
    val estaciones: List<String> = emptyList(),
) {
    /** El nivel con que se elige: sin senales (o sin datos) cuenta como normal (zonaAhora.js DE_ZONA y rango). */
    val rango: Int get() = estado.nivel.orden
}

/** Los rios que pueden dar el medidor (vigilados y con trazo, a LEJOS_M o menos) y el elegido. */
data class EleccionMedidor(val principal: RioMedidor?, val candidatos: List<RioMedidor>)

/**
 * El rio del medidor de Inicio, como lo elige la web (zonaAhora.js calcularZona, pasos 1 a 3). Modulo puro.
 */
object PrincipalZona {
    /** Sin rio a LEJOS_M o menos, una estacion de ANA sin rio trazado a esto o menos da el medidor (zonaAhora.js MEDIDOR_SUELTO_KM). */
    const val MEDIDOR_SUELTO_KM = 15.0

    private val PREFIJO_RIO = Regex("^R[ií]o\\s+", RegexOption.IGNORE_CASE)

    /**
     * La estacion que da el estado de un rio puede quedar lejos (zonaAhora.js acotarLejana): a mas de RADIO_LOCAL_KM su
     * alerta o emergencia de ANA no es la de tu tramo y cuenta como "atentos"; su "cerca del nivel de alerta" no cuenta. Lo
     * demas (los avisos de SENAMHI) queda igual. `km`: a cuanto queda la estacion de la lectura (null: no se sabe).
     */
    fun acotarLejana(estado: EstadoZona, km: Double?): EstadoZona {
        if (km == null || km <= Semaforo.RADIO_LOCAL_KM) return estado
        val senales = estado.senales.mapNotNull { s ->
            when {
                s.clave != "ana" -> s
                s.nivel == NivelZona.ALERTA || s.nivel == NivelZona.EMERGENCIA -> s.copy(nivel = NivelZona.ATENTOS)
                else -> null
            }
        }.sortedByDescending { it.nivel.orden }
        return estado.copy(nivel = nivelDe(senales), senales = senales)
    }

    /**
     * Un aviso hidrologico que no se pudo ubicar y puede ser de tu tramo (zonaAhora.js conAvisosSinUbicar): el mas alto
     * cuenta, a lo mas como "atentos" (un rojo tampoco da emergencia), y lo dice. Sin ninguno vigente, `estado` tal cual.
     */
    fun conAvisosSinUbicar(estado: EstadoZona, sinUbicar: List<AvisoUbicado>, ahoraMs: Long): EstadoZona {
        val h = Cauces.hidroVigente(sinUbicar.map { it.aviso }, ahoraMs) ?: return estado
        val u = sinUbicar.first { it.aviso === h.aviso }
        val color = Cauces.colorAviso(h.aviso.nivel) ?: return estado
        val senal = SenalZona(
            "hidro", NivelZona.ATENTOS, "Aviso hidrológico $color de SENAMHI para el río",
            "SIFEC no pudo ubicar la estación${u.nombre?.let { " $it" } ?: ""} de este aviso: puede ser de tu tramo.",
            h.aviso.url, color, h.aviso.sentido != "crecida",
        )
        val senales = (estado.senales + senal).sortedByDescending { it.nivel.orden }
        return estado.copy(nivel = nivelDe(senales), senales = senales)
    }

    private fun nivelDe(senales: List<SenalZona>): NivelZona = senales.maxByOrNull { it.nivel.orden }?.nivel ?: NivelZona.SIN_SENALES

    private fun kmDe(c: CaudalActual, centro: Coord): Double? =
        if (c.lat != null && c.lon != null) Geo.distanciaKm(centro.lat, centro.lon, c.lat, c.lon) else null

    /**
     * Un rio vigilado del departamento como candidato (zonaAhora.js vigCerca): entra si su trazo queda a LEJOS_M o menos o
     * si no se sabe a cuanto (`metros` null, sin cauce). `estado`: su zona con la ventana de la zona (ZonaAhora.zonasVigilados),
     * acotada si su estacion queda lejos.
     */
    fun vigilado(v: RioVigiladoMapa, estado: EstadoZona, caudales: List<CaudalActual>, centro: Coord, metros: Double?): RioMedidor? {
        if (metros != null && metros > DistanciasRio.LEJOS_M) return null
        val c = Cauces.caudalDelRio(v, caudales)
        val km = c?.let { kmDe(it, centro) }
        return RioMedidor(
            id = v.id, nombre = v.nombre ?: v.id, metros = metros, estado = acotarLejana(estado, km), lectura = c, km = km,
            estacion = c?.estacion?.takeIf { it.isNotBlank() } ?: v.estacion_ana?.takeIf { it.isNotBlank() },
            rioAna = v.rio_ana?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Un rio del pais con trazo a LEJOS_M o menos como candidato (zonaAhora.js estadoLocalTrazado y traCerca): su estacion
     * de ANA mas cercana a ti con nivel de alerta, sus avisos hidrologicos de tu tramo (los ubicados, los que vienen y los
     * que no se pudieron ubicar: `tramo`) y acotarLejana. Entra solo si algo dice de su agua: lecturas, estaciones de ANA,
     * un aviso vigente o que espera la tabla de estaciones, o un nivel con senales. null si no.
     */
    fun trazado(
        cerca: RioCerca, fila: RioCauceResumen?, lecturas: List<CaudalActual>, tramo: AvisosTramo, centro: Coord, ahoraMs: Long, ventanaMs: Long,
    ): RioMedidor? {
        if (cerca.metros > DistanciasRio.LEJOS_M) return null
        val cercana = Cauces.lecturaParaOrigen(lecturas, centro.lat, centro.lon)
        val lectura = cercana?.lectura
        // los que vienen van tambien: estadoZona no los enciende, los menciona con desde cuando
        val estado0 = Cauces.estadoZona(lectura, tramo.locales.map { it.aviso } + tramo.proximos, ahoraMs = ahoraMs, ventanaMs = ventanaMs)
        val estado = conAvisosSinUbicar(acotarLejana(estado0, cercana?.km), tramo.sinUbicar, ahoraMs)
        val estaciones = fila?.estaciones.orEmpty()
        val medible = lecturas.isNotEmpty() || estaciones.isNotEmpty() || estado.avisoHidro != null || tramo.pendientes.isNotEmpty() ||
            estado.nivel != NivelZona.SIN_SENALES
        if (!medible) return null
        return RioMedidor(
            id = cerca.id, nombre = cerca.nombre, metros = cerca.metros, trazado = true, estado = estado, lectura = lectura, km = cercana?.km,
            estacion = lectura?.estacion?.takeIf { it.isNotBlank() } ?: Cauces.peorLectura(lecturas)?.estacion?.takeIf { it.isNotBlank() }
                ?: estaciones.firstOrNull { it.isNotBlank() },
            rioAna = fila?.rio?.takeIf { it.isNotBlank() }, estaciones = estaciones,
        )
    }

    /**
     * El principal (zonaAhora.js calcularZona, paso 2): recorre los vigilados y despues los rios con trazo (del mas cercano
     * al mas lejano); otro reemplaza al elegido si su nivel es mas alto o, a igual nivel, si es del mismo tipo (los dos
     * vigilados o los dos con trazo) y queda mas cerca. Asi un vigilado nunca pierde un empate contra un rio con trazo.
     */
    fun elegir(vigilados: List<RioMedidor>, trazados: List<RioMedidor>): RioMedidor? {
        var principal: RioMedidor? = null
        for (r in vigilados + trazados.sortedBy { it.metros ?: Double.MAX_VALUE }) {
            val p = principal
            if (p == null || r.rango > p.rango ||
                (r.rango == p.rango && r.trazado == p.trazado && r.metros != null && (p.metros == null || r.metros < p.metros))
            ) principal = r
        }
        return principal
    }

    /**
     * Las estaciones de ANA sin rio trazado (lib/cauces.js emparejarCauces `sinTrazo`): las de caudal_actual con posicion
     * que no estan en las lecturas de ningun rio con trazo (`lecturasTrazo`, sin los rios que miden una estacion de un
     * vigilado) ni son la estacion de un vigilado.
     */
    fun sueltas(caudales: List<CaudalActual>, lecturasTrazo: Map<String, List<CaudalActual>>, vigilados: List<RioVigiladoMapa>): List<CaudalActual> {
        fun deVigilado(c: CaudalActual) = vigilados.any { v -> Cauces.caudalDelRio(v, listOf(c)) != null }
        val conTrazo = HashSet<CaudalActual>()
        for (lecturas in lecturasTrazo.values) if (lecturas.none { deVigilado(it) }) conTrazo += lecturas
        return caudales.filter { it.lat != null && it.lon != null && it !in conTrazo && !deVigilado(it) }
    }

    /**
     * Sin principal, la estacion suelta (zonaAhora.js medidorSuelto): la mas cercana a MEDIDOR_SUELTO_KM o menos con nivel
     * de alerta o de emergencia; si ninguna lo tiene, la mas cercana. Se nombra por su rio ("Lago Titicaca") o, sin el, por
     * su estacion. null si no hay ninguna.
     */
    fun suelta(sueltas: List<CaudalActual>, centro: Coord, ahoraMs: Long): RioMedidor? {
        val cerca = sueltas.mapNotNull { c -> kmDe(c, centro)?.takeIf { it <= MEDIDOR_SUELTO_KM }?.let { c to it } }.sortedBy { it.second }
        val (c, km) = cerca.firstOrNull { it.first.umbral_alerta != null || it.first.umbral_emergencia != null } ?: cerca.firstOrNull() ?: return null
        val rio = c.rio.orEmpty().replace(PREFIJO_RIO, "")
        return RioMedidor(
            id = null, nombre = if (rio.isNotEmpty()) "${Cauces.queEs(c.rio)} $rio" else c.estacion, metros = null, suelta = true,
            estado = Cauces.estadoZona(c, ahoraMs = ahoraMs), lectura = c, km = km, estacion = c.estacion.takeIf { it.isNotBlank() },
            rioAna = c.rio?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Los candidatos y el principal de la zona: los vigilados del departamento (`vigilados`, cada uno con los metros hasta
     * su cauce y su zona) y los rios con trazo a LEJOS_M o menos (`cercanos`, del mas cercano al mas lejano: RiosCerca),
     * con sus filas, sus lecturas y sus avisos por tramo; sin ninguno, la estacion suelta de `sueltas` (null: no se sabe
     * cuales son, sin los trazos o sin los caudales).
     */
    fun eleccion(
        vigilados: List<RioMedidor>,
        cercanos: List<RioCerca>,
        filas: Map<String, RioCauceResumen>,
        lecturasTrazo: Map<String, List<CaudalActual>>,
        tramos: Map<String, AvisosTramo>,
        sueltas: List<CaudalActual>?,
        centro: Coord,
        ahoraMs: Long,
        ventanaMs: Long,
    ): EleccionMedidor {
        val trazados = cercanos.mapNotNull { c ->
            trazado(c, filas[c.id], lecturasTrazo[c.id].orEmpty(), tramos[c.id] ?: AvisosTramo(), centro, ahoraMs, ventanaMs)
        }
        val candidatos = vigilados + trazados
        val principal = elegir(vigilados, trazados) ?: sueltas?.let { suelta(it, centro, ahoraMs) }
        return EleccionMedidor(principal, candidatos)
    }

    /**
     * El rio como lo compara la linea del medidor (OtroRio.linea): su nivel (sin senales cuenta como normal), si tiene
     * estacion de ANA y si tiene un aviso hidrologico de SENAMHI vigente o el que viene (zonaAhora.js lineaOtroRio).
     */
    fun linea(r: RioMedidor): RioLinea = RioLinea(
        id = r.id, nombre = r.nombre, metros = r.metros, trazado = r.trazado, suelta = r.suelta, nivel = Nivel.deZona(r.estado.nivel),
        conEstacion = r.estacion != null || r.estaciones.isNotEmpty(),
        conAviso = r.estado.avisoHidro != null || r.estado.proximoHidro != null,
    )
}
