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
import pe.simpac.app.data.RioCauceZonaMapa
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.data.RioZonaMapa
import pe.simpac.app.data.Snapshot
import pe.simpac.app.data.TitularZona
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Caja
import pe.simpac.app.dominio.CaudalesAna
import pe.simpac.app.dominio.ChipOtraEstacion
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.TextoQuebrada
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.RioResumen
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.TextoRio
import pe.simpac.app.dominio.TrazoRio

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
    /**
     * Los rios con trazo del pais (rio_cauce_mapa sin geometria): Semaforo.zona toma los del departamento para la lista,
     * la cobertura y los aportes, y busca tu rio entre todos (puede ser de otro departamento), como el mapa.
     */
    val rios: Consulta<List<RioCauceResumen>> = Consulta.NoPedida,
    /** Las senales de hoy de esos rios (rio_cauce_senal del pais: Repositorio.senalesCauces, la misma del mapa). */
    val senalesRios: Consulta<List<RioCauceSenal>> = Consulta.NoPedida,
    /**
     * Los trazos de esos rios (rio_cauce_mapa.cauce_lejos ya convertido, Repositorio.trazosPais): con ellos Semaforo.zona
     * mide cuanto queda tu zona de cada rio. Sin ellos (fallo o aun no llegan) la red de SENAMHI no da la calma.
     */
    val trazos: Consulta<Map<String, TrazoRio>> = Consulta.NoPedida,
    /**
     * Los trazos aun no llegan (Inicio se publica sin esperarlos y se vuelve a armar cuando llegan: InicioViewModel): la
     * zona no afirma calma ni dice que no se pudieron leer.
     */
    val trazosPendientes: Boolean = false,
    /**
     * La tabla estacion de SENAMHI (Repositorio.estacionesSenamhi): con ella se ubica la estacion de cada aviso
     * hidrologico. Se pide solo si algun rio que cuenta tiene avisos (Semaforo.pideEstaciones); NoPedida si no hizo falta.
     */
    val estaciones: Consulta<TablaEstaciones> = Consulta.NoPedida,
    /** Esa tabla aun no llega: un aviso que no se puede ubicar de otra forma espera y la zona no afirma calma. */
    val estacionesPendientes: Boolean = false,
    val zonasVigilado: Consulta<List<RioZonaMapa>> = Consulta.NoPedida,
    /**
     * Las zonas estimadas con el relieve del rio del pais mas cercano (rio_cauce_zona_mapa de `idZonasCercano`:
     * Repositorio.zonasCauces), pedidas en un segundo paso, cuando ya se sabe cual es (InicioViewModel): mientras no
     * llegan no se dice nada de su zona; si fallan, la nota de la web. Solo valen si `idZonasCercano` es el rio del chip.
     */
    val zonasCercano: Consulta<List<RioCauceZonaMapa>> = Consulta.NoPedida,
    /** El rio (rio_ana) de esas zonas. */
    val idZonasCercano: String? = null,
    /** Esas zonas siguen en camino: Inicio ya se publico y se vuelve a armar cuando llegan. */
    val zonasCercanoPendiente: Boolean = false,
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
    /**
     * Lo que el telefono leyo de ANA cuando el servidor no la tenia al dia (Repositorio.caudalesConAna): `caudales` ya es
     * su union con caudal_actual; de aqui salen el latido del telefono, sus alertas de rio, la linea de Fuentes y el
     * resumen del servidor que no se muestra (ArmadoInicio). null: no se leyo (el servidor la tenia, o caudal_actual no
     * respondio).
     */
    val anaDirecta: CaudalesAna? = null,
    /**
     * La lectura de ANA desde el telefono sigue en camino (InicioViewModel.conAnaLlegada): Inicio se publica con lo del
     * servidor y se vuelve a armar cuando llega.
     */
    val anaPendiente: Boolean = false,
    /**
     * La ultima lectura del historial (lectura_caudal) del rio del medidor sin lectura en caudal_actual
     * (EstadoInicio.pedirUltima), pedida en un segundo paso que no frena la primera pintura (InicioViewModel.completar):
     * una fila (vigilado o estacion) o la ultima de cada estacion del rio (con trazo). Vale solo para `claveUltima`.
     */
    val ultimaMedidor: Consulta<List<CaudalActual>> = Consulta.NoPedida,
    /** De que pedido es `ultimaMedidor` (PedidoUltima.clave): una respuesta de otro rio no se usa. */
    val claveUltima: String? = null,
    /** La consulta de `ultimaMedidor` sigue en camino. */
    val ultimaPendiente: Boolean = false,
    /**
     * Los avisos de SENAMHI por lluvias que empiezan en los proximos dias, del pais (Repositorio.alertasProximas): la linea
     * de lo que viene en la tarjeta de la zona (EstadoInicio.proxima). Nunca entran en el nivel ni en el chip de alertas.
     * El dato es null si la base no tiene esas columnas.
     */
    val proximas: Consulta<List<AlertaActual>?> = Consulta.NoPedida,
    /** Esa consulta sigue en camino: Inicio se publica sin esperarla y la aplica al llegar (InicioViewModel). */
    val proximasPendiente: Boolean = false,
)

/**
 * Lo que pide el medidor de Inicio al historial de ANA cuando su rio no tiene lectura en caudal_actual (zonaAhora.js
 * calcularZona `medidor.pedir`): de un rio con trazo, la ultima de cada una de sus estaciones (`rio` como lo escribe ANA y
 * las `estaciones` de su trazo: Repositorio.ultimasLecturasRio); de un vigilado o una estacion, la ultima de su
 * `estacion` (Repositorio.ultimaLecturaDeEstacion; `rio` desempata estaciones del mismo nombre).
 */
data class PedidoUltima(val estacion: String?, val rio: String?, val estaciones: List<String> = emptyList()) {
    /** Como la web (useZonaAhora clavePedido): "rio:Mantaro" o "Mashcón|Mashcon". */
    val clave: String get() = if (rio != null && estacion == null) "rio:$rio" else "${estacion.orEmpty()}|${rio.orEmpty()}"
}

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
 * El medidor de la estacion de ANA del rio principal de la zona (PrincipalZona: el de nivel mas alto a LEJOS_M o menos o,
 * sin ninguno, la estacion suelta; su estacion, la mas cercana con nivel de alerta: Cauces.lecturaParaOrigen). `alDia` =
 * midio dentro de la ventana de la zona (30 h; 3 h con ANA atrasada); si no, el medidor va vacio, en gris, y dice desde
 * cuando no mide (la web: MedidorCaudal). `estacion`: null si no se sabe cual (un rio sin estaciones en su lista);
 * `lectura` y `texto`: null si su rio no tiene una fila en caudal_actual (con la ultima del historial en `ultimaLinea`).
 */
data class MedidorInicio(
    val rio: String,
    val estacion: String?,
    val lectura: CaudalActual?,
    val texto: TextoRio?,
    val escala: EscalaMedidor,
    val alDia: Boolean,
    val km: Double?,
    val cuando: String?,
    /**
     * Medida hoy, pero hace mas de 3 h y los rios de ANA no se actualizan por SIFEC (la ingesta detenida sin el relevo
     * al dia, o el worker entero): la hora va marcada.
     */
    val atrasada: Boolean = false,
    /**
     * Sin medicion al dia, lo que dice el medidor (lenguaje.js textosSinMedicion): "Estación Mashcón (ANA): sin medición
     * reciente." o, en un corte largo de ANA, "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.".
     */
    val sinMedicion: String? = null,
    /**
     * Sin medicion al dia, la linea de su ultima lectura, aparte ("Última lectura: hoy 08:00 (hace 7 h) · 0,34 m³/s"; en un
     * corte largo, "Última lectura: 2,83 m³/s": la fecha ya va en `sinMedicion`). null si no se sabe (todavia no llega o
     * fallo la consulta del historial: no se inventa).
     */
    val ultimaLinea: String? = null,
    /**
     * El medidor es de otro rio que el del chip de distancia: la linea que dice cual es y por que, en lugar de la de la
     * estacion ("El río cercano con el nivel más alto: el Crisnejas, estación San Marcos de ANA, a 24 km."; OtroRio.linea).
     */
    val otroRio: String? = null,
    /**
     * La linea "Cuenca:" de la zona de su rio (zonaRio.js notaCuenca con conHidro): su aviso hidrologico vigente, los avisos
     * por lluvias sobre su cuenca y la lluvia medida, y lo que todavia no rige ("Cuenca: aviso hidrológico rojo de SENAMHI
     * para el río; el río puede subir. Desde las 18:00, aviso hidrológico naranja de SENAMHI para el río.";
     * ArmadoInicio.cuencaMedidor). No cambia el color del medidor.
     */
    val cuenca: String? = null,
    /** El enlace de esa linea ("Ver el aviso de SENAMHI"): el del primero que lo tiene en ese orden; solo https. */
    val urlCuenca: String? = null,
)

/** La estacion de lluvia de SENAMHI mas cercana (lluvia_senamhi_actual) en palabras. */
data class LluviaCerca(val texto: String, val referencia: String?, val cuando: String?)

/**
 * Un chip de distancia al rio mas cercano o a su zona; `nivel` solo cuando el chip dice un peligro (dentro de la zona, con
 * aviso o mas). `dentro`: el chip dice que estas dentro de la zona; sin peligro va con un relleno neutro, nunca en verde
 * (zonaAhora.js chipsDistancia `dentro`, TuZona). `punteado`: dice lo que falta (sin mapa de zonas, de otro tramo, sin
 * estacion de medicion): borde punteado y sin color (zonaAhora.js chipSinZonas `punteado`).
 */
data class ChipDistancia(val texto: String, val nivel: Nivel? = null, val dentro: Boolean = false, val punteado: Boolean = false)

/**
 * Un rio cerca de la zona (zonaAhora.js candidatosZona): `id`, el del vigilado o el rio_ana del trazo; `nombre`, como se
 * lo nombra ("Río Rímac"); `metros`, de la zona a su cauce; `trazado`, un rio del pais con trazo de ANA; `soloTrazo`, ese
 * trazo no tiene estaciones de ANA ni de SENAMHI, lecturas ni avisos (no sabe nada del agua).
 */
data class RioCerca(val id: String, val nombre: String, val metros: Double, val trazado: Boolean = false, val soloTrazo: Boolean = false)

/** El rio mas cercano de todos (vigilados y del pais) y los del pais a LEJOS_M o menos, del mas cercano al mas lejano. */
data class RiosCerca(val cercano: RioCerca?, val trazados: List<RioCerca>)

/**
 * Un chip de "Tu zona ahora" con lo que el texto de la zona no dice de los rios (zonaAhora.js, chips "hidro" y
 * "rio_lejos"): el aviso hidrologico de tu rio ("Aviso hidrológico amarillo de SENAMHI para el río Ucayali en Requena") o
 * un rio de ANA del departamento en alerta lejos de ti ("El río Ucayali está en alerta en Pucallpa (a 412 km), según
 * ANA"). `nivel` pinta el chip, nunca la zona.
 */
data class ChipRioZona(val texto: String, val nivel: Nivel)

/**
 * "Ver el río Rímac en el mapa" (TuZona.jsx; zonaAhora.js rioParaVer): el rio mas cercano y como encuadrarlo. De un rio
 * del pais, tu punto y el tramo mas cercano de su trazo (DistanciasRio.cajaTuYRio), sin acercarse mas que el zoom 16; de
 * un vigilado, su cauce entero, sin acercarse mas que su zoom (al menos 14). `caja` null si no se sabe (su cauce sin leer):
 * el mapa encuadra entonces tu punto y el cauce que tenga cargado.
 */
data class VerRio(val texto: String, val rioAna: String, val caja: Caja?, val zoomMax: Double?)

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
    /**
     * El titular de la BD no se muestra porque se armo sin los caudales de ANA que leyo el telefono (lo que se ve de ANA
     * sale de esa lectura: AnaDirecta): la tarjeta dice la frase de reglas y por que (ArmadoInicio.fuenteFrase).
     */
    val resumenSinAna: Boolean = false,
    /**
     * El detalle del titular sin lo que la tarjeta ya dice (ResumenSifec.sinRepetir: el titular de arriba, los chips, las
     * lineas de los rios y la nota del corte de ANA); null si no le queda nada nuevo o el titular no sirve.
     */
    val detalleResumen: String? = null,
    /** Frase de reglas cuando el titular no sirve (o no hay): que lo explica, con el rio si un rio sube el nivel. */
    val frase: String? = null,
    val fraseDetalle: String? = null,
    /** Que hacer en alerta o emergencia: la frase del rio si la causa es un rio, la del aviso si no. */
    val accion: String? = null,
    val causaRio: Boolean = false,
    val alertasZona: List<AlertaActual> = emptyList(),
    /**
     * El color del chip de alertas: lo mas alto que las alertas oficiales ponen en tu zona, lo mismo que el disco
     * (ZonaAhora.nivelEnZona: un rio de ANA con su estacion lejos, a lo mas "aviso"); lo da ArmadoInicio. null sin alertas
     * oficiales o si no se dio (la prueba de Compose): entonces la pantalla usa lo que cuentan en el departamento
     * (colorAlertas).
     */
    val nivelAlertas: Nivel? = null,
    val alertasLeidas: Boolean = false,         // alerta_actual respondio (si no, no se dice "sin alertas")
    val rios: List<RioResumen> = emptyList(),
    /**
     * Otra estacion de tu rio (Semaforo.chipOtraEstacion): "En Cacao (a 151 km) rige un aviso hidrológico amarillo de
     * SENAMHI para el río Huayllabamba" o "En Chosica (a 41 km) el río Rímac está en alerta". El chip va con el color del
     * aviso o de la estacion; la zona no sube.
     */
    val otraEstacion: ChipOtraEstacion? = null,
    /** El aviso hidrologico de tu rio cuando el texto de la zona habla de otra cosa (zonaAhora.js, chip "hidro"). */
    val hidroTuRio: ChipRioZona? = null,
    /**
     * Un rio del departamento en alerta de ANA, o con un aviso hidrologico naranja o rojo, lejos de ti, si el texto de la zona
     * no lo dice (zonaAhora.js, chip "rio_lejos").
     */
    val rioLejos: ChipRioZona? = null,
    /**
     * El aviso hidrologico de tu rio que todavia no rige, para un chip punteado y sin color ("Aviso hidrológico naranja
     * de SENAMHI para el río Mashcón desde las 18:00"); no sube ningun nivel. `urlProximoHidro`: su enlace (solo https).
     */
    val proximoHidro: String? = null,
    val urlProximoHidro: String? = null,
    /**
     * El rio del medidor tiene estacion de ANA y no una medicion que valga, y el texto de la zona no lo dice (zonaAhora.js
     * notas): "Sin medición reciente de ANA del río Crisnejas desde el 17 dic."; en un corte largo lo dicen el medidor y la
     * nota del corte.
     */
    val notaMedicion: String? = null,
    /** No se pudieron leer todos los rios, si la frase de la zona o la nota del medidor no lo dicen ya; va antes de `notaMedicion`. */
    val avisoRios: String? = null,
    /** rio_cauce_mapa y caudal_actual respondieron (en la copia del arranque pueden faltar: la seccion dice "cargando"). */
    val riosLeidos: Boolean = true,
    val medidor: MedidorInicio? = null,
    /**
     * La copia del arranque no tiene caudal_actual guardado y hay rio para el medidor: mientras se consulta va el esqueleto
     * del medidor, nunca "sin medición reciente" (PanelZona.jsx EsqMedidor). Con `medidor`, no.
     */
    val medidorCargando: Boolean = false,
    /**
     * El rio del medidor no tiene una lectura en caudal_actual ni se sabe su ultima: lo que hay que pedir al historial
     * (InicioViewModel lo pide sin frenar la primera pintura y vuelve a armar). null si no hace falta.
     */
    val pedirUltima: PedidoUltima? = null,
    val distancias: List<ChipDistancia> = emptyList(),
    val origenDistancias: String? = null,
    /**
     * Lo que fallo y deja los chips de distancia a medias, con el texto de la web: "No se pudo consultar la zona que
     * podría inundarse del río Rímac."; sin los trazos y sin medidor, "No se pudo consultar los ríos cercanos: falta la
     * distancia al río y su medidor. Revisa tu conexión.".
     */
    val notasDistancias: List<String> = emptyList(),
    /** El rio mas cercano de todos, el de los chips de distancia (null sin ninguno medido). */
    val rioCercano: RioCerca? = null,
    /** El enlace "Ver el río ... en el mapa" de ese rio y su encuadre; null sin rio cercano (no hay enlace). */
    val verRio: VerRio? = null,
    /** Los rios del pais con trazo a LEJOS_M o menos, del mas cercano al mas lejano, con sus metros. */
    val riosCerca: List<RioCerca> = emptyList(),
    val lluvia: LluviaCerca? = null,
    val enfen: ComunicadoEnfen? = null,
    val errorApi: String? = null,
    /** Ya se consulto el contexto de El Nino; mientras no, en la primera carga la tarjeta va en esqueleto (nunca "sin contexto"). */
    val ninoLeido: Boolean = false,
    val pronostico: List<PronosticoVigente> = emptyList(),
    val localidad: String? = null,
    /** Ya se consulto el pronostico: igual que ninoLeido. */
    val pronosticoLeido: Boolean = false,
    val pronosticoEmitido: String? = null,      // "Emitido el 16 dic 2026"
    val pronosticoAtraso: String? = null,       // SENAMHI no publica uno nuevo hace mas de 3 dias, o el lector de SIFEC fallo
    val pronosticoFalta: String? = null,        // "SENAMHI no publicó pronóstico para el domingo 20." (o "SIFEC todavía no tiene ...")
    val errorPronostico: String? = null,
    val fuentes: List<Fuente> = emptyList(),
    /**
     * Con los caudales de ANA leidos desde el telefono, la linea de Fuentes que lo dice (AnaDirecta.lineaFuente: "El
     * servidor de SIFEC no recibe los caudales de ANA desde el 19 dic: la app los lee directo de ANA desde tu teléfono
     * (última lectura hoy 20:05)."); null si no.
     */
    val anaTelefono: String? = null,
    /** Si los caudales de ANA que tiene SIFEC llegan desde telefonos con la app, la linea de Fuentes que lo dice (Salud.NOTA_COMUNIDAD). */
    val notaComunidad: String? = null,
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
     * Lo que marca la red hidrometrica de SENAMHI (zonaAhora.js, chip "senamhi"): en tu rio, siempre ("SENAMHI marca en
     * amarillo su estación Mashcón, del río Mashcón"); si tu rio no marca nada, en el departamento ("SENAMHI marca en
     * naranja su estación Huallape, del río Chinchipe"), si el texto de la zona no lo dice ya. Nunca sube el nivel (chip
     * aparte).
     */
    val marcaSenamhi: String? = null,
    /** La nota del corte largo de ANA ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."), si el texto no lo dice ya. */
    val notaAna: String? = null,
    /**
     * Lo que SENAMHI preve para los proximos dias (TuZona.jsx, zona.proxima): "SENAMHI prevé lluvias de nivel naranja el
     * jueves 24 (rojo en parte de Cajamarca).", una linea sin color de nivel, solo si sube el nivel de la tarjeta y el texto
     * de la zona no lo dice ya. Nunca cambia el nivel ni cuenta en el chip de alertas.
     */
    val proxima: String? = null,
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
    val centroLat: Double? = null,              // tu punto (GPS) o el centro del departamento: desde ahi se mide y se encuadra
    val centroLon: Double? = null,
) {
    /**
     * Ya hay algo que mostrar (titular o alertas leidas): con datos, una recarga no vuelve al esqueleto
     * (va con "tirar para actualizar") y un error de recarga se avisa abajo sin tapar la pantalla.
     */
    val tieneDatos: Boolean get() = titular != null || alertasLeidas

    /** Alerta o emergencia: Inicio dice que hacer y ofrece "A dónde acudir" como accion principal. */
    val fuerte: Boolean get() = nivel == Nivel.ALERTA || nivel == Nivel.EMERGENCIA

    /**
     * El color del chip de alertas: nivelAlertas (lo que ponen en tu zona, como el disco) o, si no se dio, lo que las
     * alertas oficiales cuentan en el departamento (Alertas.nivelEnZona). null sin alertas oficiales.
     */
    val colorAlertas: Nivel? get() = nivelAlertas
        ?: alertasZona.filter { Alertas.esOficial(it) }.map { Alertas.nivelEnZona(it) }.minByOrNull { it.orden }
}
