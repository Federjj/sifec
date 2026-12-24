package pe.simpac.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Modelos de lo que lee la app. Los nombres de los campos son los de la BD (API REST de Supabase) y
 * del snapshot de la API, para no traducir nada. Todo campo que la BD pueda dejar nulo es nullable.
 */

/** Parser compartido: tolera campos nuevos y nulos en vez de romper la app con un cambio de la BD. */
val JsonSifec: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

/** titular_zona: el titular en lenguaje claro de un departamento (lo escribe la tarea 'titular'). */
@Serializable
data class TitularZona(
    val departamento: String,
    val nivel: String,
    val titular_corto: String? = null,
    val titular: String? = null,
    val detalle: String? = null,
    val generado_en: String? = null,
    val revisado_en: String? = null,   // ultima corrida que confirmo que sigue vigente (frescura)
    val origen: String? = null,
)

/** alerta_actual: una alerta vigente (o la lluvia medida, que no es oficial). */
@Serializable
data class AlertaActual(
    val tipo: String? = null,
    val referencia: String? = null,
    val zona: String? = null,
    val nivel: String? = null,
    val detalle: String? = null,
    val valor: Double? = null,
    val umbral: Double? = null,
    val ventana_h: Int? = null,
    val ts: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val oficial: Boolean? = null,   // solo en el snapshot de la API
    // migraciones 20261219000000_alertas_verdad y 20261219010000_alerta_desde (filas de un worker viejo: null)
    val hasta: String? = null,      // hasta cuando vale (avisos: el fin oficial)
    val cobertura: Double? = null,  // avisos: fraccion de las estaciones del departamento que cubre el area (0 a 1)
    val en_capital: Boolean? = null,// el area o la estacion llega a la ciudad de referencia del departamento
    val desde: String? = null,      // desde cuando vale (alerta_actual no muestra una fila antes)
)

/** pronostico_vigente: un dia del pronostico oficial de SENAMHI para una localidad. */
@Serializable
data class PronosticoVigente(
    val codigo: String,
    val nombre: String? = null,
    val departamento: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val fecha: String? = null,
    val emision: String? = null,
    val tmax: Int? = null,
    val tmin: Int? = null,
    val texto: String? = null,
    val tipo: String? = null,
    val posible: Boolean = false,
    val lluvia_segura: Boolean = false,
    val intensidad: String? = null,
    val momento: String? = null,
    val cielo: String? = null,
    val url: String? = null,
)

/** punto_acudir: un establecimiento de salud, comisaria, compania de bomberos u oficina de Defensa Civil. */
@Serializable
data class PuntoAcudir(
    val clave: String,
    val tipo: String,
    val nombre: String,
    val categoria: String? = null,
    val atiende_24h: Boolean? = null,
    val direccion: String? = null,
    val distrito: String? = null,
    val provincia: String? = null,
    val departamento: String? = null,
    val telefono: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val fuente: String? = null,
    val fuente_url: String? = null,
    val atribucion: String? = null,
    val actualizado: String? = null,
)

/**
 * Una fila de rio_cauce_mapa sin geometria: para saber que rios tiene un departamento (`departamento` trae la
 * lista de los que cruza: "Huánuco, Loreto, San Martín"), el nombre del rio en ANA (`rio`) y sus estaciones.
 * `km`: el largo del rio; uno corto (AvisosHidro.RIO_CORTO_KM o menos) que pasa por tu zona cuenta entero como tu tramo
 * para un aviso hidrologico cuya estacion no se puede ubicar (zonaAhora.js avisosHidroCerca). Las copias guardadas
 * antes no lo traen (null: no se sabe si es corto).
 */
@Serializable
data class RioCauceResumen(
    val rio_ana: String,
    val nombre: String? = null,
    val departamento: String? = null,
    val rio: String? = null,
    val estaciones: List<String> = emptyList(),
    val km: Double? = null,
)

/** Una lectura de caudal_actual dentro de rio_cauce_senal.lecturas. */
@Serializable
data class LecturaRio(
    val estacion: String? = null,
    val departamento: String? = null,
    val valor: Double? = null,
    val unidad: String? = null,
    val umbral_alerta: Double? = null,
    val umbral_emergencia: Double? = null,
    val estado: String? = null,
    val tendencia: String? = null,
    val fecha: String? = null,
    val hora: String? = null,
    val ts_captura: String? = null,
    /** De donde llego (CaudalActual.origen); la vista no la trae: la ponen las lecturas de caudal_actual (Rios.lecturaDe). */
    val origen: String? = null,
)

/**
 * Un aviso hidrologico vigente dentro de rio_cauce_senal.avisos_hidro. `ce`: el codigo de SENAMHI de su estacion (el cod
 * de la tabla estacion, "220405"); llega como texto, pero JsonSifec (isLenient) tambien acepta un numero. Con el se ubica
 * la estacion del aviso (AvisosHidro.ubicar); las copias guardadas antes no lo traen.
 */
@Serializable
data class AvisoHidro(
    val numero: Int? = null,
    val titulo: String? = null,
    val nivel: Int? = null,
    val sentido: String? = null,
    val inicio: String? = null,
    val fin: String? = null,
    val valor: Double? = null,
    val unidad: String? = null,
    val url: String? = null,
    val visto_en: String? = null,
    val ce: String? = null,
)

/**
 * rio_cauce_senal: las senales de hoy de un rio con trazo. La vista trae lecturas y avisos_hidro; las
 * senales de la cuenca (avisos_lluvia y lluvia_cuenca, opcionales) solo existen en rio_senal, la del rio
 * vigilado: quien arma el estado puede copiarlas aqui para que Rios.resumir diga que el rio puede subir.
 */
@Serializable
data class RioCauceSenal(
    val rio_ana: String,
    val lecturas: List<LecturaRio> = emptyList(),
    val avisos_hidro: List<AvisoHidro> = emptyList(),
    val avisos_lluvia: List<AvisoLluviaSenal> = emptyList(),
    val lluvia_cuenca: List<LluviaCuenca> = emptyList(),
)

/** Una estacion de SENAMHI (tabla estacion): para saber en que departamento esta la persona. */
@Serializable
data class EstacionBreve(
    val departamento: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

/** GET /api/snapshot de la API de SIFEC (backend/snapshot.py). */
@Serializable
data class ComunicadoEnfen(
    val anio: Int? = null,
    val numero: Int? = null,
    val extraordinario: Boolean = false,
    val fecha: String? = null,
    val estado: String? = null,
    val proximo: String? = null,
    val url: String? = null,
)

@Serializable
data class ResumenSnapshot(
    val caudales: Int = 0,
    val en_alerta: List<String> = emptyList(),
    val nivel_bajo: List<String> = emptyList(),
    val alertas: Int = 0,
    val alertas_oficiales: Int = 0,
    val lluvia_sobre_referencia: Int = 0,
)

@Serializable
data class CaudalSnapshot(
    val estacion: String? = null,
    val rio: String? = null,
    val departamento: String? = null,
    val fecha: String? = null,
    val hora: String? = null,
    val valor: Double? = null,
    val unidad: String? = null,
    val umbral_alerta: Double? = null,
    val umbral_emergencia: Double? = null,
    val tendencia: String? = null,
    val estado: String? = null,
)

@Serializable
data class Snapshot(
    val generado: String? = null,
    val enfen: ComunicadoEnfen? = null,
    val resumen: ResumenSnapshot? = null,
    val alertas: List<AlertaActual> = emptyList(),
    val caudales: List<CaudalSnapshot> = emptyList(),
    val indices: List<JsonElement> = emptyList(),
)

// ---------------------------------------------------------------------------
// Vistas del mapa nativo (pestana Mapa). La geometria llega como GeoJSON y queda en JsonElement:
// la convierte dominio/GeoJson.kt fuera del hilo principal.
// ---------------------------------------------------------------------------

/** Una insignia de un aviso (aviso_vigente.anclas): centro de cada parte grande del poligono. */
@Serializable
data class AnclaAviso(
    val lat: Double? = null,
    val lon: Double? = null,
    val parte: Int? = null,
    val km2: Double? = null,
    val mayor: Boolean = false,
    val radio_km: Double? = null,
)

/** aviso_vigente: un dia (mapa) de un aviso de SENAMHI que no ha terminado, con su area en GeoJSON. */
@Serializable
data class AvisoVigente(
    val id: Long,
    val tipo: String? = null,            // "meteorologico" o "lluvia24h"
    val anio: Int? = null,
    val numero: Int? = null,
    val mapa: Int? = null,
    val nivel: Int? = null,              // 2 amarillo, 3 naranja, 4 rojo
    val titulo: String? = null,
    val tema: String? = null,            // lluvia, temperatura, viento, otro
    val descripcion: String? = null,
    val inicio: String? = null,
    val fin: String? = null,
    val en_curso: Boolean = false,
    val departamentos: List<String> = emptyList(),
    val url: String? = null,
    val icono: String? = null,           // gota, gota_rayo, copo (lo calcula el worker)
    val texto_dia: String? = null,
    val anclas: List<AnclaAviso> = emptyList(),
    val geojson: JsonElement? = null,
)

/** caudal_actual: la ultima lectura de una estacion de rio de ANA con sus umbrales. */
@Serializable
data class CaudalActual(
    val estacion: String = "",
    val rio: String? = null,
    val departamento: String? = null,
    val fecha: String? = null,
    val hora: String? = null,
    val valor: Double? = null,
    val unidad: String? = null,
    val umbral_alerta: Double? = null,
    val umbral_emergencia: Double? = null,
    val tendencia: String? = null,
    val estado: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Cuando llego la lectura a SIFEC (no cuando midio ANA): con ella se sabe hasta cuando leyo el relevo de ANA. */
    val ts_captura: String? = null,
    /** 'comunidad': la confirmaron telefonos con la app (FuenteTelefonos.ORIGEN); null, ANA directo o una base sin la columna. */
    val origen: String? = null,
)

/**
 * lectura_caudal (solo lo que hace falta): la ultima lectura de ANA del historial. caudal_actual guarda solo ayer y
 * hoy; en un corte de ANA llega vacia y esta fila dice desde cuando no llegan sus caudales (Salud.ultimaLecturaPais).
 */
@Serializable
data class LecturaCaudalBreve(
    val estacion: String? = null,
    val rio: String? = null,
    val departamento: String? = null,
    val fecha: String? = null,
    val hora: String? = null,
)

/**
 * hidro_senamhi_actual: la ultima lectura de una estacion de la red hidrometrica de SENAMHI, con el color que le pone
 * SENAMHI (nivel_alerta: normal, amarillo, naranja o rojo). Ese color nunca es una alerta de SIFEC (HidroSenamhi).
 */
@Serializable
data class HidroSenamhiActual(
    val codigo: String? = null,
    val estacion: String? = null,
    val rio: String? = null,
    val cuenca: String? = null,
    val departamento: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val fecha_hora: String? = null,
    val valor: Double? = null,
    val unidad: String? = null,
    val umbral_rojo: Double? = null,
    val tendencia: String? = null,
    val anomalia_pct: Double? = null,
    val nivel_alerta: String? = null,
    val variable: String? = null,
)

/** rio_vigilado_mapa: un rio vigilado (hoy solo el Mashcon) con su cauce y afluentes en GeoJSON. */
@Serializable
data class RioVigiladoMapa(
    val id: String,
    val nombre: String? = null,
    val departamento: String? = null,
    val estacion_ana: String? = null,
    val rio_ana: String? = null,
    val centro_lat: Double? = null,
    val centro_lon: Double? = null,
    val zoom: Int? = null,
    val cauce: JsonElement? = null,
    val afluentes: JsonElement? = null,
    val fuentes: JsonElement? = null,
)

/** rio_zona_mapa: una zona que el rio vigilado podria afectar (estimada con el relieve o del estudio INDECI-PNUD). */
@Serializable
data class RioZonaMapa(
    val clave: String,
    val rio: String? = null,
    val tipo: String? = null,            // estimada, estudio, faja
    val subtipo: String? = null,         // bajo_2m, bajo_3m, menor, mayor
    val orden: Int? = null,
    val nombre: String? = null,
    val texto: String? = null,
    val fuente: String? = null,
    val fuente_url: String? = null,
    val licencia: String? = null,
    val atribucion: String? = null,
    val metodo: String? = null,
    val fecha_fuente: String? = null,
    val area_km2: Double? = null,
    val geojson: JsonElement? = null,
)

/** Un aviso de SENAMHI por lluvias que toca la cuenca de un rio vigilado (rio_senal.avisos_lluvia). */
@Serializable
data class AvisoLluviaSenal(
    val tipo: String? = null,
    val numero: Int? = null,
    val nivel: Int? = null,
    val en_curso: Boolean = false,
    val inicio: String? = null,
    val fin: String? = null,
    val url: String? = null,
)

/** Lluvia medida por una estacion de SENAMHI de la cuenca frente a su referencia (rio_senal.lluvia_cuenca). */
@Serializable
data class LluviaCuenca(
    val nombre: String? = null,
    val pp_1h: Double? = null,
    val pp_6h: Double? = null,
    val umbral_1h: Double? = null,
    val umbral_6h: Double? = null,
)

/** rio_senal: las senales de hoy de un rio vigilado. */
@Serializable
data class RioSenal(
    val rio: String,
    val avisos_lluvia: List<AvisoLluviaSenal> = emptyList(),
    val lluvia_cuenca: List<LluviaCuenca> = emptyList(),
    val avisos_hidro: List<AvisoHidro> = emptyList(),
)

/** rio_cauce_mapa: un rio del pais con el trazo de ANA simplificado a ~50 m (cauce_lejos). */
@Serializable
data class RioCauceMapa(
    val rio_ana: String,
    val rio: String? = null,
    val nombre: String? = null,
    val departamento: String? = null,
    val estaciones: List<String> = emptyList(),
    val km: Double? = null,
    val fuente: String? = null,
    val fuente_url: String? = null,
    val licencia: String? = null,
    val vigilado: Boolean = false,
    val cauce_lejos: JsonElement? = null,
)

/** rio_cauce_mapa (solo rio_ana y cauce): el trazo fino (~6 m) de un rio, pedido al acercarse. */
@Serializable
data class RioCauceDetalle(
    val rio_ana: String,
    val cauce: JsonElement? = null,
)

/** rio_cauce_zona_mapa: una zona estimada con el relieve de un rio del pais (bajo_2m o bajo_3m). */
@Serializable
data class RioCauceZonaMapa(
    val clave: String,
    val rio_ana: String,
    val subtipo: String? = null,
    val area_km2: Double? = null,
    val metodo: String? = null,
    val fuente: String? = null,
    val licencia: String? = null,
    val nota: String? = null,
    val atribucion: String? = null,
    val geojson: JsonElement? = null,
)

/** estacion: una estacion de SENAMHI (M meteorologica, H hidrologica) con su posicion. */
@Serializable
data class EstacionSenamhi(
    val cod: String,
    val nombre: String? = null,
    val tipo: String? = null,
    val estado: String? = null,
    val departamento: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

// ---------------------------------------------------------------------------
// Comunidad (reportes ciudadanos, comentarios, perfil). Lectura publica sin la columna autor
// (frontend/README.md "Comunidad"); las escrituras van con la sesion (data/ComunidadSupabase.kt).
// ---------------------------------------------------------------------------

/** report: un reporte vigente (la RLS solo entrega los que no vencieron) con lo que calcula la BD. */
@Serializable
data class ReporteVigente(
    val id: String,
    val tipo: String = "otro",
    val subtipo: String? = null,
    val descripcion: String? = null,
    val foto_url: String? = null,
    val likes: Int = 0,
    val dislikes: Int = 0,
    val confianza: Double? = null,       // (likes+1)/(likes+dislikes+2), 0 a 1
    val estado: String? = null,          // sin_confirmar, confirmado, descartado
    val expira_en: String? = null,
    val creado_en: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

/** comentario: un comentario de un reporte (sin autor, por privacidad). */
@Serializable
data class ComentarioReporte(
    val id: String,
    val report_id: String? = null,
    val texto: String = "",
    val creado_en: String? = null,
)

/** perfil: lo propio (la RLS solo entrega la fila del dueno): nombre para mostrar y reputacion. */
@Serializable
data class PerfilPropio(
    val id: String,
    val nombre: String? = null,
    val reputacion: Int = 0,
)

/** voto: un voto propio sobre un reporte (la RLS solo entrega los propios). */
@Serializable
data class VotoPropio(
    val report_id: String,
    val valor: Int = 0,
)

// ---------------------------------------------------------------------------
// Capas del mapa nativo que faltaban frente a la web (ui/mapa): pronostico por localidad, nowcasting,
// lluvia de la ultima hora, El Nino pasados, desbordes del Mashcon, franja de atencion y latido.
// ---------------------------------------------------------------------------

/** pronostico_vigente completa (con por y granizo) para la capa del mapa: un dia de una localidad. */
@Serializable
data class PronosticoLocalidad(
    val codigo: String,
    val nombre: String? = null,
    val departamento: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val fecha: String? = null,
    val emision: String? = null,
    val tmax: Int? = null,
    val tmin: Int? = null,
    val texto: String? = null,
    val tipo: String? = null,            // lluvia, tormenta, nieve, sin_lluvia
    val posible: Boolean = false,
    val por: String? = null,             // texto, icono, texto+icono (de donde salio la clasificacion)
    val lluvia_segura: Boolean = false,
    val granizo: Boolean = false,
    val intensidad: String? = null,
    val momento: String? = null,
    val cielo: String? = null,
    val url: String? = null,
)

/** nowcast_estado: el ultimo producto de nowcasting por horizonte (0 ahora, 60, 120 min). */
@Serializable
data class NowcastEstado(
    val horizonte_min: Int,
    val fichero: String? = null,
    val emision: String? = null,
    val valido_desde: String? = null,
    val valido_hasta: String? = null,
    val manchas: Int = 0,
    val ts_captura: String? = null,
    val vence_en: String? = null,        // emision + 30 min
    val vigente: Boolean = false,
)

/** nowcast_vigente: la union de las manchas de un nivel (1 moderada, 2 fuerte, 3 extrema) de un horizonte. */
@Serializable
data class NowcastMancha(
    val horizonte_min: Int,
    val nivel: Int,
    val emision: String? = null,
    val valido_desde: String? = null,
    val valido_hasta: String? = null,
    val geojson: JsonElement? = null,
)

/** lluvia_senamhi_actual: lluvia de la ultima hora (y 6 h) de una estacion automatica de SENAMHI, de las ultimas 3 h. */
@Serializable
data class LluviaSenamhiActual(
    val clave: String,
    val nombre: String? = null,
    val departamento: String? = null,
    val provincia: String? = null,
    val distrito: String? = null,
    val pp_1h: Double? = null,
    val umbral_1h: Double? = null,
    val pp_6h: Double? = null,
    val umbral_6h: Double? = null,
    val medido_en: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

/** rio_incidente: un desborde, erosion, puente caido o crecida documentados de un rio vigilado, con su fuente. */
@Serializable
data class RioIncidente(
    val id: String,
    val rio: String = "",
    val fecha: String? = null,
    val fecha_texto: String? = null,
    val tipo: String? = null,            // desborde, erosion, puente, infraestructura, crecida
    val titulo: String = "",
    val lugar: String? = null,
    val detalle: String? = null,
    val precision: String? = null,
    val precision_texto: String? = null,
    val caudal_m3s: Double? = null,
    val fuente_tipo: String? = null,
    val fuente: String? = null,
    val fuente_url: String? = null,
    val otras_fuentes: JsonElement? = null,   // [{fuente, url}]
    val lat: Double? = null,
    val lon: Double? = null,
)

/** mapa (variable FEN): el mapa de un evento El Nino y un trimestre, con su FeatureCollection. */
@Serializable
data class MapaFen(
    val titulo: String? = null,
    val periodo: String? = null,
    val trimestre: String? = null,
    val meses: String? = null,           // "diciembre de 1997 a febrero de 1998"
    val fuente: String? = null,
    val geojson: JsonElement? = null,
)

/** rio_cauce_mapa (solo franja): la franja de atencion referencial de un rio del pais. */
@Serializable
data class RioCauceFranja(
    val rio_ana: String,
    val ancho_m: Int? = null,
    val franja: JsonElement? = null,
)

/** latido: cuando corrio cada ingesta y su resumen (el de lluvia_nacional trae las fechas de las capas WMS). */
@Serializable
data class Latido(
    val servicio: String,
    val ts: String? = null,
    val resumen: JsonElement? = null,
)

/**
 * quebrada_en(lon, lat): el aviso de SENAMHI de posibles huaicos (activacion de quebradas) en un punto (migracion
 * 20261222000000_aviso_quebrada). Siempre llega una fila; la lee dominio/Quebrada.kt. No sube el nivel de la zona.
 */
@Serializable
data class FilaQuebrada(
    val estado: String? = null,          // con_zonas | sin_zonas | pendiente | sin_lectura
    val nivel: Int? = null,              // 2 amarillo, 3 naranja, 4 rojo: la zona de nivel mas alto a 1 km o menos
    val color: String? = null,
    val distancia_m: Double? = null,     // 0 dentro o a 225 m o menos del borde; si no, 226 a 1000
    val departamento: String? = null,
    val provincia: String? = null,       // provincia y distrito como los da SENAMHI: sin tildes y a veces cortados
    val distrito: String? = null,
    val fecha: String? = null,           // el dia del aviso que rige (AAAA-MM-DD)
    val numero: Int? = null,             // el dia del anio
    val inicio: String? = null,          // 13:00 de Lima de su fecha
    val fin: String? = null,             // 13:00 de Lima del dia siguiente
    val leido_en: String? = null,        // la ultima corrida que lo confirmo (null si no se leyo)
)
