package pe.simpac.app.ui.inicio

import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.LecturaCaudalBreve
import pe.simpac.app.data.Latido
import pe.simpac.app.data.ComunicadoEnfen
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
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.TextoQuebrada
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.RioResumen
import pe.simpac.app.dominio.TextoRio

/** Una fuente con su hora, para el pie de la pantalla. */
data class Fuente(val nombre: String, val hora: String)

/**
 * Que paso con la ubicacion en esta carga. Sin posicion, Inicio muestra la zona de respaldo
 * (AjustesApp.zonaEfectiva: donde el GPS ubico el telefono la ultima vez o el departamento guardado) y lo dice.
 */
enum class EstadoGps {
    /** La persona eligio su departamento a mano. */
    SIN_USAR,
    /** El GPS dio una posicion en el Peru: la zona es la de esa posicion. */
    UBICADO,
    /** "Usar mi ubicacion" esta elegido pero la app ya no tiene el permiso (se quito en los ajustes, o era "solo esta vez"). */
    SIN_PERMISO,
    /** Con permiso, pero el interruptor de ubicacion del telefono esta apagado. */
    UBICACION_APAGADA,
    /** Permiso y ubicacion prendidos, pero no llego ninguna posicion a tiempo. */
    SIN_SENAL,
    /** Llego una posicion, pero fuera del Peru (de viaje, o el GPS de fabrica de un emulador). */
    FUERA_DEL_PERU,
}

/**
 * Lo que devolvio una consulta de Inicio: el dato (de la red, o de la copia en disco con deCache) o el error.
 * NoPedida: no se pidio (no aplica en esta zona, o la copia guardada no la tiene).
 */
sealed interface Consulta<out T> {
    data class Bien<T>(val resultado: Resultado<T>) : Consulta<T>
    data class Fallo(val error: Throwable) : Consulta<Nothing>
    data object NoPedida : Consulta<Nothing>
}

/** El dato si la consulta respondio (puede ser null aunque respondiera: titular_zona sin fila). */
val <T> Consulta<T>.dato: T? get() = (this as? Consulta.Bien<T>)?.resultado?.dato

/** La consulta respondio, de la red o de la copia en disco. */
val Consulta<*>.leida: Boolean get() = this is Consulta.Bien<*>

/** El error si la consulta fallo sin copia en disco. */
val Consulta<*>.fallo: Throwable? get() = (this as? Consulta.Fallo)?.error

/** Salio de la copia en disco porque la red fallo (Repositorio: deCache = true). */
val Consulta<*>.deCache: Boolean get() = (this as? Consulta.Bien<*>)?.resultado?.deCache == true

/** Cuando se obtuvo (o se guardo, si es copia). */
val Consulta<*>.obtenidoEn: Long? get() = (this as? Consulta.Bien<*>)?.resultado?.obtenidoEn

/** Lo que llego para armar Inicio, tal cual, antes de interpretarlo (ArmadoInicio.armar). */
data class DatosInicio(
    val departamento: String,
    /** Desde donde se mide lo cercano: la posicion del GPS o el centro de la capital del departamento. */
    val centro: Coord,
    val porGps: Boolean = false,
    val gps: EstadoGps = EstadoGps.SIN_USAR,
    /** Sin posicion, la zona de respaldo es la que el GPS dio la ultima vez (no la elegida a mano). */
    val gpsDeUltimaVez: Boolean = false,
    val titular: Consulta<TitularZona?> = Consulta.NoPedida,
    val alertas: Consulta<List<AlertaActual>> = Consulta.NoPedida,
    val caudales: Consulta<List<CaudalActual>> = Consulta.NoPedida,
    val vigilados: Consulta<List<RioVigiladoMapa>> = Consulta.NoPedida,
    val senalesVigilados: Consulta<List<RioSenal>> = Consulta.NoPedida,
    /** Los rios con trazo del departamento (rio_cauce_mapa sin geometria, ya filtrados). */
    val rios: Consulta<List<RioCauceResumen>> = Consulta.NoPedida,
    val senalesRios: Consulta<List<RioCauceSenal>> = Consulta.NoPedida,
    val zonasVigilado: Consulta<List<RioZonaMapa>> = Consulta.NoPedida,
    val pronostico: Consulta<List<PronosticoVigente>> = Consulta.NoPedida,
    val snapshot: Consulta<Snapshot> = Consulta.NoPedida,
    val lluvia: Consulta<List<LluviaSenamhiActual>> = Consulta.NoPedida,
    /** Latidos del worker (avisos de SENAMHI, ingesta y relevo de ANA, avisos hidrologicos): lo que se puede afirmar (Semaforo.zona). */
    val latidos: Consulta<List<Latido>> = Consulta.NoPedida,
    /** La red hidrometrica de SENAMHI del pais (hidro_senamhi_actual): hace las veces de ANA si toda esta en normal. */
    val hidroSenamhi: Consulta<List<HidroSenamhiActual>> = Consulta.NoPedida,
    /**
     * La ultima lectura de ANA del historial (lectura_caudal) del pais y del departamento: se pide solo si caudal_actual
     * (ayer y hoy) no tiene ninguna con nivel de alerta (NoPedida si no hizo falta).
     */
    val ultimaPais: Consulta<LecturaCaudalBreve?> = Consulta.NoPedida,
    val ultimaDepto: Consulta<LecturaCaudalBreve?> = Consulta.NoPedida,
    /**
     * El aviso de huaicos de SENAMHI en `puntoQuebrada` (quebrada_en): aparte del nivel, nunca lo cambia. La copia del
     * arranque no lo trae (NoPedida): no se guarda en disco.
     */
    val quebrada: Consulta<FilaQuebrada?> = Consulta.NoPedida,
    /** El punto que se consulto: `centro` redondeado a 4 decimales (Quebrada.punto). */
    val puntoQuebrada: Coord? = null,
    /** El margen de la posicion del GPS en metros (Posicion.precisionM; null si no se sabe): solo con porGps. */
    val margenQuebradaM: Double? = null,
    /**
     * La consulta del aviso de huaicos todavia no llega: Inicio se publica sin esperarla (su esqueleto, o la fila que se
     * veia del mismo origen) y el aviso se aplica cuando llega (InicioViewModel).
     */
    val quebradaPendiente: Boolean = false,
)

/**
 * El aviso de huaicos de SENAMHI en Inicio (quebrada_en), aparte del nivel de la zona. Guarda la fila tal cual llego y
 * desde donde se midio; lo que dice (Quebrada.texto) se arma al dibujar, con la hora de ese momento: un aviso que vencio
 * mientras la pantalla estaba abierta no se muestra como el que rige.
 */
data class QuebradaInicio(
    /** El punto consultado: la posicion del GPS o el centro de la capital del departamento, a 4 decimales. */
    val punto: Coord? = null,
    val porGps: Boolean = false,
    /** La capital del departamento elegido: "El centro de Cajamarca está..." (sin GPS). */
    val ciudad: String? = null,
    /** La fila de quebrada_en; null si no llego ninguna (la consulta fallo o vino vacia: "No pudimos leer..."). */
    val fila: FilaQuebrada? = null,
    /** La consulta fallo en este telefono (red, servidor, respuesta ilegible) sin una fila anterior del mismo punto. */
    val fallo: Boolean = false,
    /** quebrada_en no existe en la BD (404: migracion sin aplicar): no se muestra nada, sin error. */
    val oculto: Boolean = false,
    /** Cuando se consulto por ultima vez, haya salido bien o no: de ahi se cuenta la proxima consulta. */
    val consultadaEn: Long = 0L,
    /** "Reintentar" tras un fallo: se vuelve a consultar y se ve el esqueleto en vez del error. */
    val consultando: Boolean = false,
    /** El margen de la posicion del GPS (metros; null si no se sabe): con mas de Quebrada.PRECISION_M el texto es aproximado. */
    val margenM: Double? = null,
    /**
     * La consulta de esta carga todavia no llega (Inicio ya se publico): sin fila, el esqueleto; con la fila que se veia
     * del mismo origen, esa fila hasta que llegue la nueva.
     */
    val esperando: Boolean = false,
) {
    /** El mismo punto medido desde el mismo origen: una respuesta de otro punto no se mezcla con este. */
    fun mismoPunto(otro: QuebradaInicio): Boolean = punto == otro.punto && porGps == otro.porGps && ciudad == otro.ciudad

    /**
     * El mismo origen (lib/quebrada.js grupo): el GPS (aunque el punto cambie al afinar) o el centro de la misma ciudad.
     * Una consulta que falla no borra lo que se veia del mismo origen; de otro origen no queda nada (trasFalloQuebrada).
     */
    fun mismoOrigen(otro: QuebradaInicio): Boolean = porGps == otro.porGps && (porGps || ciudad == otro.ciudad)

    /** Lo que dice el bloque con la hora `ahoraMs` (Quebrada.texto, con el margen del GPS); null sin fila. */
    fun texto(ahoraMs: Long): TextoQuebrada? = fila?.let { Quebrada.texto(it, porGps, ciudad, ahoraMs, if (porGps) margenM else 0.0) }

    /** Se dibuja el esqueleto: se consulta sin una fila que mostrar mientras tanto. */
    val sinFilaTodavia: Boolean get() = consultando || (esperando && fila == null && !fallo)

    /**
     * Cuanto falta para que cambie lo que dice el bloque sin otra consulta (null: nada cambia solo): vence el aviso que
     * rige, la lectura pasa a vieja (mas de 90 min) o, ya vieja, su edad ("hace 1 h 31 min"), cada minuto.
     */
    fun esperaCambioMs(ahoraMs: Long): Long? {
        val f = fila ?: return null
        val fin = Tiempo.parsearMs(f.fin)
        // ya vencio: dice "No pudimos leer..." hasta la proxima consulta
        if (fin != null && ahoraMs >= fin) return null
        val vieja = Tiempo.parsearMs(f.leido_en)?.let { it + Quebrada.LECTURA_VIEJA_MS + 1 }
        val proximo = listOfNotNull(fin, vieja?.let { if (it > ahoraMs) it else ahoraMs + 60_000L }).minOrNull() ?: return null
        return (proximo - ahoraMs).coerceAtLeast(1_000L)
    }

    /**
     * Lo que queda tras una consulta de este punto: la fila nueva; con un 404, oculto; con otro fallo, la fila anterior
     * si la habia (una recarga que falla no borra lo que se veia) o `fallo`. NoPedida no cambia nada.
     */
    fun trasConsulta(c: Consulta<FilaQuebrada?>, ahoraMs: Long): QuebradaInicio = when (c) {
        is Consulta.Bien -> copy(fila = c.resultado.dato, fallo = false, oculto = false, consultadaEn = c.resultado.obtenidoEn, consultando = false, esperando = false)
        is Consulta.Fallo ->
            if (faltaFuncion(c.error)) copy(fila = null, fallo = false, oculto = true, consultadaEn = ahoraMs, consultando = false, esperando = false)
            else copy(fallo = fila == null, consultadaEn = ahoraMs, consultando = false, esperando = false)
        Consulta.NoPedida -> this
    }

    companion object {
        /** Lo que PostgREST y Postgres dicen cuando la funcion no existe (lib/quebrada.js faltaQuebrada). */
        private val SIN_FUNCION = setOf("PGRST202", "42883")

        /**
         * quebrada_en no existe en la BD (la migracion sin aplicar): el bloque se oculta sin mostrar error. Solo con el
         * "code" de PostgREST que lo dice (PGRST202) o el de Postgres (42883); otro 404 (una ruta mal escrita, un proxy)
         * es un fallo que se dice, como la web.
         */
        fun faltaFuncion(e: Throwable?): Boolean = (e as? ErrorConsulta)?.codigoBd in SIN_FUNCION

        /**
         * El bloque de una carga de Inicio; null si no se pidio (sin punto valido, o la copia del arranque). `pendiente`:
         * la consulta salio pero aun no llega (Inicio se publica sin esperarla): el bloque queda esperando.
         */
        fun desde(
            c: Consulta<FilaQuebrada?>, punto: Coord?, porGps: Boolean, ciudad: String?, ahoraMs: Long,
            margenM: Double? = null, pendiente: Boolean = false,
        ): QuebradaInicio? {
            val base = QuebradaInicio(punto = punto, porGps = porGps, ciudad = if (porGps) null else ciudad, margenM = if (porGps) margenM else null)
            return when {
                c !is Consulta.NoPedida -> base.trasConsulta(c, ahoraMs)
                pendiente && punto != null -> base.copy(esperando = true)
                else -> null
            }
        }

        /**
         * Al publicar una carga (lib/quebrada.js trasFalloQuebrada): si la consulta nueva fallo (sin la funcion que falta)
         * o todavia no llega, y lo que se veia es una fila del mismo origen (el GPS, aunque el punto haya cambiado al
         * afinar, o el centro de la misma ciudad), se sigue viendo esa fila, ya con el punto nuevo; de otro origen no
         * queda nada de otro lugar.
         */
        fun conservar(antes: QuebradaInicio?, nuevo: QuebradaInicio?): QuebradaInicio? {
            if (nuevo == null || antes?.fila == null || !antes.mismoOrigen(nuevo)) return nuevo
            return when {
                nuevo.fallo -> antes.copy(
                    punto = nuevo.punto, margenM = nuevo.margenM, fallo = false, oculto = false, consultadaEn = nuevo.consultadaEn,
                    consultando = false, esperando = false,
                )
                nuevo.esperando -> antes.copy(punto = nuevo.punto, margenM = nuevo.margenM, fallo = false, oculto = false, consultando = false, esperando = true)
                else -> nuevo
            }
        }
    }
}

/**
 * El medidor de la estacion de ANA que corresponde a la zona (la del rio del chip, la mas cercana con nivel
 * de alerta: Cauces.lecturaParaOrigen). `alDia` = midio en las ultimas 30 h; si no, el medidor va en gris y
 * dice que es la ultima medicion conocida.
 */
data class MedidorInicio(
    val rio: String,
    val estacion: String,
    val lectura: CaudalActual,
    val texto: TextoRio,
    val escala: EscalaMedidor,
    val alDia: Boolean,
    val km: Double?,
    val cuando: String?,
    /**
     * Medida hoy, pero hace mas de 3 h y los rios de ANA no se actualizan por SIFEC (la ingesta detenida sin el relevo
     * al dia, o el worker entero): la hora va marcada.
     */
    val atrasada: Boolean = false,
    /** Sin medicion al dia, lo que dice el medidor (en un corte largo de ANA, la estacion con la fecha de su ultima lectura). */
    val sinMedicion: String? = null,
)

/** La estacion de lluvia de SENAMHI mas cercana (lluvia_senamhi_actual) en palabras. */
data class LluviaCerca(val texto: String, val referencia: String?, val cuando: String?)

/** Un chip de distancia al rio vigilado o a su zona; `nivel` solo cuando el chip dice un peligro (dentro de la zona). */
data class ChipDistancia(val texto: String, val nivel: Nivel? = null)

/** Todo lo que pinta la pantalla Inicio. Es un dato puro: la prueba de Compose lo arma a mano. */
data class EstadoInicio(
    val cargando: Boolean = true,
    val error: String? = null,                  // no se pudo leer ni el resumen ni las alertas de la zona (con reintentar)
    val explicarGps: Boolean = false,           // mostrar la pantalla que explica el permiso
    val leyendoAjustes: Boolean = false,        // aun no se leyeron los ajustes: no se sabe si toca explicar el GPS, asi que no se dibuja nada
    val departamento: String = Departamentos.POR_DEFECTO.nombre,
    val porGps: Boolean = false,
    val ubicacionApagada: Boolean = false,      // gps == UBICACION_APAGADA (se conserva por compatibilidad)
    val nivel: Nivel = Nivel.SIN_DATO,
    val titular: TitularZona? = null,
    val titularGeneradoMs: Long? = null,
    val titularRevisadoMs: Long? = null,
    /** El titular de la BD sirve como texto (fresco y del mismo nivel: Semaforo.titularUsable). */
    val titularUsable: Boolean = true,
    /** Frase de reglas cuando el titular no sirve (o no hay): que lo explica, con el rio si un rio sube el nivel. */
    val frase: String? = null,
    val fraseDetalle: String? = null,
    /** Que hacer en alerta o emergencia: la frase del rio si la causa es un rio, la del aviso si no. */
    val accion: String? = null,
    val causaRio: Boolean = false,
    val alertasZona: List<AlertaActual> = emptyList(),
    val alertasLeidas: Boolean = false,         // alerta_actual respondio (si no, no se dice "sin alertas")
    val rios: List<RioResumen> = emptyList(),
    val rioDestacado: RioResumen? = null,
    /** Donde queda la estacion del aviso hidrologico del rio destacado (y si cambia o no el nivel de tu zona). */
    val detalleDestacado: String? = null,
    /** "Medido hoy 18:00 · estación a 2.3 km": cuando y donde se midio lo que dice el chip del rio. */
    val metaDestacado: String? = null,
    /** La medicion del chip es de hoy pero de hace mas de 3 h. */
    val atrasoDestacado: Boolean = false,
    /** Sin rio destacado: lo que se sabe de los rios (Rios.lineaSinDestacado), nunca "sin senales". */
    val lineaRios: String? = null,
    /** No se pudieron leer los rios (la linea no dice "ANA no envia" por un fallo de la consulta). */
    val avisoRios: String? = null,
    /** rio_cauce_mapa y caudal_actual respondieron (en la copia del arranque pueden faltar: la seccion dice "cargando"). */
    val riosLeidos: Boolean = true,
    val medidor: MedidorInicio? = null,
    val distancias: List<ChipDistancia> = emptyList(),
    val origenDistancias: String? = null,
    val lluvia: LluviaCerca? = null,
    val enfen: ComunicadoEnfen? = null,
    val errorApi: String? = null,
    val ninoLeido: Boolean = true,
    val pronostico: List<PronosticoVigente> = emptyList(),
    val localidad: String? = null,
    val pronosticoLeido: Boolean = true,
    val pronosticoEmitido: String? = null,      // "Emitido el 16 dic 2026"
    val pronosticoAtraso: String? = null,       // SENAMHI no publica uno nuevo hace mas de 3 dias, o el lector de SIFEC fallo
    val pronosticoFalta: String? = null,        // "SENAMHI no publicó pronóstico para el domingo 20."
    val errorPronostico: String? = null,
    val fuentes: List<Fuente> = emptyList(),
    val obtenidoEn: Long? = null,
    val deCache: Boolean = false,               // el resumen o las alertas salieron de la copia en disco
    /** "Sin conexión: datos guardados el 18 dic a las 14:05." / "SIFEC no responde: ..." / la copia mientras se actualiza. */
    val banner: String? = null,
    /** Lo que se ve es la copia guardada del arranque, mientras llega lo nuevo. */
    val copiaGuardada: Boolean = false,
    /** Quien fallo es SIFEC (un 5xx, como error o como motivo de la copia): el aviso dice "SIFEC no responde". */
    val servidorCaido: Boolean = false,
    /** Lo que no llego fue por tiempo agotado (sin 5xx): el aviso dice "La conexión está lenta". */
    val conexionLenta: Boolean = false,
    /** La copia guardada del arranque tiene mas de 90 min: el aviso va fuerte y la zona no se dice "Normal". */
    val copiaVieja: Boolean = false,
    /**
     * El lector de avisos de SENAMHI de SIFEC fallo (latido 'avisos'): "Avisos de SENAMHI sin leer desde las 08:00". El
     * chip de alertas lo dice en vez de "Sin alertas oficiales vigentes".
     */
    val avisosSinLeer: String? = null,
    /**
     * Lo que marca la red hidrometrica de SENAMHI en el departamento ("SENAMHI marca en naranja su estación Huallape, del
     * río Chinchipe"), si el texto de la zona no lo dice ya; nunca sube el nivel (chip aparte).
     */
    val marcaSenamhi: String? = null,
    /** La nota del corte largo de ANA ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), si el texto no lo dice ya. */
    val notaAna: String? = null,
    /**
     * El aviso de huaicos de SENAMHI en el punto de la zona (aparte del nivel: no lo cambia). null mientras no se pidio
     * (la copia del arranque): con `cargando`, su esqueleto.
     */
    val quebrada: QuebradaInicio? = null,
    val notaRios: String? = null,
    val notaNino: String? = null,
    val notaPronostico: String? = null,
    val notaLluvia: String? = null,
    val desactualizado: Boolean = false,        // el resumen de SIFEC tiene mas de 3 h sin revisar: el worker puede estar caido
    val gps: EstadoGps = EstadoGps.SIN_USAR,
    val avisoGps: String? = null,
    val avisos: List<String> = emptyList(),     // consultas parciales que fallaron
    val centroLat: Double? = null,              // tu punto (GPS) o el centro del departamento: lo usa "Ver el rio en el mapa"
    val centroLon: Double? = null,
) {
    /**
     * Ya hay algo que mostrar (titular o alertas leidas): con datos, una recarga no vuelve al esqueleto
     * (va con "tirar para actualizar") y un error de recarga se avisa abajo sin tapar la pantalla.
     */
    val tieneDatos: Boolean get() = titular != null || alertasLeidas

    /** Alerta o emergencia: Inicio dice que hacer y ofrece "A dónde acudir" como accion principal. */
    val fuerte: Boolean get() = nivel == Nivel.ALERTA || nivel == Nivel.EMERGENCIA
}
