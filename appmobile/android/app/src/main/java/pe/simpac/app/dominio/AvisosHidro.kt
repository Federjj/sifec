package pe.simpac.app.dominio

import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi

/**
 * La tabla estacion de SENAMHI (cod, nombre, lat, lon; unas 1011 filas) con sus dos busquedas armadas una sola vez, al
 * convertirla (Repositorio.estacionesSenamhi, fuera del hilo principal): por codigo (el `ce` de un aviso hidrologico) y
 * por nombre comparable (AvisosHidro.claveNombre, la claveNombre de la web). Como zonaAhora.js ubicarAvisoHidro: por
 * codigo vale la primera fila con ese codigo, si tiene posicion; por nombre, la primera con posicion. Ubicar un aviso no
 * recorre la tabla: son dos busquedas en un mapa.
 */
class TablaEstaciones(filas: List<EstacionSenamhi>) {
    /** Cuantas filas trae. */
    val total: Int = filas.size
    private val porCod: Map<String, EstacionSenamhi>
    private val porClave: Map<String, EstacionSenamhi>

    init {
        val cod = HashMap<String, EstacionSenamhi>(filas.size * 2)
        val clave = HashMap<String, EstacionSenamhi>(filas.size * 2)
        for (f in filas) {
            cod.putIfAbsent(f.cod.trim(), f)
            if (f.lat != null && f.lon != null) {
                val k = AvisosHidro.claveNombre(f.nombre)
                if (k.isNotEmpty()) clave.putIfAbsent(k, f)
            }
        }
        porCod = cod
        porClave = clave
    }

    /** La estacion con ese codigo ("220405"), si tiene posicion; null si no esta o no se sabe donde queda. */
    fun porCodigo(cod: String?): EstacionSenamhi? {
        val c = cod?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return porCod[c]?.takeIf { it.lat != null && it.lon != null }
    }

    /** La primera estacion con posicion cuyo nombre comparable es `clave` (AvisosHidro.claveNombre). */
    fun porNombre(clave: String?): EstacionSenamhi? = clave?.let { porClave[it] }
}

/** Como esta la tabla de estaciones de SENAMHI con la que se ubican los avisos hidrologicos (zonaAhora.js estacionesEstado). */
enum class EstadoTabla {
    /** Se leyo: un aviso cuya estacion no esta en ella es de otro tramo. */
    LISTA,

    /** Aun no llega: un aviso que no se puede ubicar de otra forma espera y la zona no afirma calma. */
    CARGANDO,

    /** No se pudo leer (o no se pidio): un aviso sin ubicar cuenta como de tu tramo, a lo mas "aviso", y se dice. */
    ERROR,
}

/**
 * Por donde pasa el trazo de un rio respecto de tu punto, para los avisos hidrologicos que no se pueden ubicar
 * (AvisosHidro.separar). La estacion de un aviso queda sobre su rio: si todo el trazo pasa a mas de Semaforo.RADIO_LOCAL_KM,
 * no puede ser de tu tramo.
 */
enum class PasoTrazo {
    /** A Semaforo.LEJOS_KM o menos: pasa por tu zona (zonaAhora.js traCerca). */
    CERCA,

    /** Entre LEJOS_KM y RADIO_LOCAL_KM: no pasa por tu zona, pero una estacion suya puede quedar a RADIO_LOCAL_KM o menos. */
    MEDIO,

    /** A mas de RADIO_LOCAL_KM: ninguna estacion suya puede ser de tu tramo. */
    LEJOS,

    /** Los trazos todavia no llegan: se espera, como con la tabla de estaciones en camino. */
    EN_CAMINO,

    /** Los trazos no se pudieron leer o el rio no tiene: no se sabe por donde pasa. */
    SIN_TRAZO,
}

/**
 * Lo que AvisosHidro.separar necesita saber de un rio para un aviso que no puede ubicar: si es corto (`corto`: mide
 * AvisosHidro.RIO_CORTO_KM o menos) y por donde pasa su trazo (`trazo`).
 */
data class PasoRio(val corto: Boolean, val trazo: PasoTrazo)

/** Donde queda la estacion de un aviso hidrologico: su nombre para las frases ("Cacao") y su posicion. */
data class LugarAviso(val nombre: String, val lat: Double, val lon: Double)

/**
 * Un aviso hidrologico con su estacion: `nombre`, como se dice ("Cacao"; null si ni la tabla ni el titulo la nombran), y
 * `km`, cuanto queda de tu punto (null: no se pudo ubicar).
 */
data class AvisoUbicado(val aviso: AvisoHidro, val nombre: String?, val km: Double?)

/**
 * Los avisos hidrologicos de un rio separados por donde quedan respecto de tu punto (AvisosHidro.separar; zonaAhora.js
 * avisosHidroCerca):
 *  - `locales`: su estacion a Semaforo.RADIO_LOCAL_KM o menos, o sin estacion ubicable en un rio corto que pasa por tu
 *    zona: suben tu zona con su color;
 *  - `sinUbicar`: no se pudo ubicar su estacion y puede ser de tu tramo (la tabla de estaciones no se pudo leer, o el rio
 *    es corto y no se sabe por donde pasa), en un rio cuyo trazo pasa a RADIO_LOCAL_KM o menos o no se conoce: cuentan,
 *    pero a lo mas "aviso", y se dice que no se pudo ubicar su estacion;
 *  - `otros`: de otro tramo (su estacion a mas de RADIO_LOCAL_KM, la tabla se leyo y no la tiene, o todo el trazo del rio
 *    pasa a mas de RADIO_LOCAL_KM): no suben nada;
 *  - `pendientes`: sin ubicar mientras llega la tabla o el trazo del rio: la zona espera, no afirma calma;
 *  - `proximos`: los de tu tramo que todavia no rigen (los de otra estacion lejana no se anuncian): no suben nada.
 * Los de descenso y los vencidos no van en ninguna.
 */
data class AvisosTramo(
    val locales: List<AvisoUbicado> = emptyList(),
    val sinUbicar: List<AvisoUbicado> = emptyList(),
    val otros: List<AvisoUbicado> = emptyList(),
    val pendientes: List<AvisoHidro> = emptyList(),
    val proximos: List<AvisoHidro> = emptyList(),
)

/**
 * Donde queda la estacion de un aviso hidrologico y si es de tu tramo (zonaAhora.js ubicarAvisoHidro y avisosHidroCerca).
 * Un aviso que no se puede ubicar nunca pasa a "otro tramo" por falta de datos: con la tabla de estaciones (o el trazo
 * del rio) en camino espera (pendientes) y, si no se pudo leer, cuenta como de tu tramo marcado sin ubicar. Solo pasa a
 * otro tramo sin ubicarlo si se sabe que no puede ser del tuyo: la tabla se leyo y no lo tiene, o todo el trazo de su rio
 * pasa a mas de Semaforo.RADIO_LOCAL_KM (la web solo mira los trazos cercanos: traCerca).
 */
object AvisosHidro {
    /** Un rio de esto o menos de largo (rio_cauce_mapa.km) que pasa por tu zona cuenta entero como tu tramo (zonaAhora.js RIO_CORTO_KM). */
    const val RIO_CORTO_KM = 150.0

    private val VACIO = AvisosTramo()
    /**
     * El nombre comparable de una estacion (zonaRio.js claveNombre): sin tildes ni mayusculas, la puntuacion como espacio y
     * los espacios juntos ("Pte. Coata-Unocolla" es "pte coata unocolla"; "CACAO" y "Cacao", "cacao"). Es Cauces.sinTildes.
     */
    fun claveNombre(nombre: String?): String = Cauces.sinTildes(nombre)

    /**
     * La estacion del aviso: por su codigo (`ce`) en la tabla estacion; si no, por el nombre que trae su titulo ("... -
     * ESTACIÓN CACAO") entre las lecturas de ANA del rio que tienen posicion y, si no, en la tabla. null si no se puede.
     */
    fun ubicar(h: AvisoHidro, tabla: TablaEstaciones?, lecturas: List<CaudalActual>): LugarAviso? {
        tabla?.porCodigo(h.ce)?.let { e -> return LugarAviso(Cauces.nombrePropio(e.nombre) ?: e.cod, e.lat!!, e.lon!!) }
        val clave = claveNombre(Cauces.estacionDeAviso(h)).takeIf { it.isNotEmpty() } ?: return null
        lecturas.firstOrNull { it.lat != null && it.lon != null && claveNombre(it.estacion) == clave }?.let { c ->
            return LugarAviso(c.estacion.takeIf { it.isNotBlank() } ?: Cauces.nombrePropio(clave) ?: clave, c.lat!!, c.lon!!)
        }
        return tabla?.porNombre(clave)?.let { e -> LugarAviso(Cauces.nombrePropio(e.nombre) ?: e.cod, e.lat!!, e.lon!!) }
    }

    /**
     * Los avisos de un rio por donde quedan desde `centro` (AvisosTramo). `lecturas`: las de ANA del rio
     * (Cauces.lecturasDeRios), con su posicion. `paso`: si el rio es corto y por donde pasa su trazo (PasoRio); se pregunta
     * una sola vez y solo si algun aviso no se puede ubicar (medir el trazo cuesta). Un aviso sin ubicar:
     *  - de un rio cuyo trazo pasa a mas de RADIO_LOCAL_KM: otro tramo (su estacion esta sobre el rio);
     *  - de un rio corto que pasa por tu zona (a LEJOS_KM o menos): de tu tramo;
     *  - mientras llega el trazo de un rio corto (o, en uno largo, la tabla no lo descarto): espera;
     *  - mientras llega la tabla: espera;
     *  - con la tabla caida, o de un rio corto sin trazo conocido: sin ubicar, puede ser de tu tramo;
     *  - si no: otro tramo (la tabla se leyo y no lo tiene).
     */
    fun separar(
        avisos: List<AvisoHidro>,
        centro: Coord,
        tabla: TablaEstaciones?,
        estado: EstadoTabla,
        lecturas: List<CaudalActual>,
        ahoraMs: Long,
        paso: () -> PasoRio = { PasoRio(corto = false, trazo = PasoTrazo.MEDIO) },
    ): AvisosTramo {
        val vivos = avisos.filter { it.sentido != "descenso" && !Cauces.vencido(it.fin, ahoraMs) }
        if (vivos.isEmpty()) return VACIO
        // "lista" sin la tabla no es lista: sin ella nada pasa a "otro tramo"
        val leida = if (tabla == null && estado == EstadoTabla.LISTA) EstadoTabla.ERROR else estado
        val (porVenir, vigentes) = vivos.partition { Cauces.porEmpezar(it.inicio, ahoraMs) }
        val rio by lazy(LazyThreadSafetyMode.NONE) { paso() }
        fun km(l: LugarAviso) = Geo.distanciaKm(centro.lat, centro.lon, l.lat, l.lon)
        // los que vienen, solo los de tu tramo (los de otra estacion lejana no se anuncian)
        val proximos = porVenir.filter { h ->
            ubicar(h, tabla, lecturas)?.let { km(it) <= Semaforo.RADIO_LOCAL_KM } ?: (rio.corto && rio.trazo == PasoTrazo.CERCA)
        }
        val locales = mutableListOf<AvisoUbicado>()
        val sinUbicar = mutableListOf<AvisoUbicado>()
        val otros = mutableListOf<AvisoUbicado>()
        val pendientes = mutableListOf<AvisoHidro>()
        for (h in vigentes) {
            val donde = ubicar(h, tabla, lecturas)
            if (donde != null) {
                val k = km(donde)
                if (k <= Semaforo.RADIO_LOCAL_KM) locales += AvisoUbicado(h, donde.nombre, k) else otros += AvisoUbicado(h, donde.nombre, k)
                continue
            }
            val nombre = Cauces.nombreEstacionDelTitulo(h)
            when {
                // todo el trazo pasa a mas de RADIO_LOCAL_KM: su estacion, sobre el rio, tambien
                rio.trazo == PasoTrazo.LEJOS -> otros += AvisoUbicado(h, nombre, null)
                rio.corto && rio.trazo == PasoTrazo.CERCA -> locales += AvisoUbicado(h, nombre, null)
                // el trazo en camino: un rio corto puede pasar por tu zona, y en uno largo la tabla no lo descarto
                rio.trazo == PasoTrazo.EN_CAMINO && (rio.corto || leida != EstadoTabla.LISTA) -> pendientes += h
                leida == EstadoTabla.CARGANDO -> pendientes += h
                // la tabla no se pudo leer, o el rio es corto y no se sabe por donde pasa: puede ser de tu tramo
                leida == EstadoTabla.ERROR || (rio.corto && rio.trazo == PasoTrazo.SIN_TRAZO) -> sinUbicar += AvisoUbicado(h, nombre, null)
                else -> otros += AvisoUbicado(h, nombre, null)
            }
        }
        return AvisosTramo(locales, sinUbicar, otros, pendientes, proximos)
    }

    /** Hay algun aviso que todavia cuenta (ni de descenso ni vencido): sin ninguno no hace falta la tabla de estaciones. */
    fun hayVivos(avisos: List<AvisoHidro>?, ahoraMs: Long): Boolean =
        avisos.orEmpty().any { it.sentido != "descenso" && !Cauces.vencido(it.fin, ahoraMs) }
}
