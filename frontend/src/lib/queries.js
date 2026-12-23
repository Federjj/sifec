import { supabase } from "./supabaseClient";
import { partirFEN } from "@/lib/fen";
import { cache, cached, conColumnaOpcional, faltaColumna, filas, siExiste, todas, vigente } from "./consultaCache";
import { ESPERA_VERIFICAR_MS, MARGEN_RELOJ_MS, buscarEnviado, esErrorDeRed, espera, puntoDeEwkt } from "./red";
import { buscarNuevo } from "./envio";

// Todas las lecturas usan la publishable key (lectura pública por RLS).
// Las que piden varias partes de la app a la vez (el panel y dos capas del mapa
// leen los caudales) pasan por cached(): una sola request cada TTL. cached, filas, todas y
// siExiste viven en lib/consultaCache.js (módulo puro, con pruebas sin red). Cada consulta tiene
// topes de tiempo con el cuerpo incluido (lib/redTope.js, puestos en lib/supabaseClient.js): una
// conexión colgada termina en error, no en espera eterna.

export function getEstaciones() {
  return cached("estaciones", () =>
    todas(() =>
      supabase.from("estacion").select("cod,nombre,tipo,estado,departamento,lat,lon").order("cod")
    ),
    10 * 60_000
  );
}

// Última lectura de cada estación, de ayer u hoy (vista caudal_actual; lectura_caudal
// es el historial). ts_captura: cuándo llegó a SIFEC (lib/salud.js capturaMasNueva, la hora del
// relevo de ANA detenido, como titular.py ana_desde). origen: 'comunidad' si la mandaron teléfonos con
// la app SIFEC (lib/lenguaje.js deTelefonos: la web lo dice); si la base todavía no tiene esa columna
// (la migración del relevo comunitario), se pide sin ella y cada lectura cuenta como de ANA directo.
const CAUDAL_COLUMNAS = "estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,lat,lon,ts_captura";
export function getCaudales() {
  return cached("caudales", () =>
    conColumnaOpcional("caudal_actual", (cols) => filas(supabase.from("caudal_actual").select(cols)), CAUDAL_COLUMNAS, "origen")
  );
}

// ICEN (IGP o ENFEN, el mes más nuevo), su estimado ICEN_TMP y el RONI de NOAA.
export function getIndices() {
  return cached("indices", () =>
    filas(supabase.from("indice").select("fuente,periodo,valor,categoria,origen"))
  );
}

// Último comunicado oficial del ENFEN (estado del Sistema de Alerta).
export async function getComunicadoENFEN() {
  const [c] = await cached("enfen", () =>
    filas(
      supabase
        .from("comunicado_enfen")
        .select("anio,numero,extraordinario,fecha,estado,proximo,resumen,url")
        .order("fecha", { ascending: false })
        .limit(1)
    ),
    10 * 60_000
  );
  return c ?? null;
}

// ICEN mes a mes (IGP y tabla del Informe Técnico ENFEN), los últimos `meses`, del más viejo
// al más nuevo: para el gráfico de El Niño.
export function getIcenSerie(meses = 24) {
  return cached(`icen_serie:${meses}`, async () =>
    (
      await filas(
        supabase.from("icen_serie").select("mes,valor,categoria,origen").order("mes", { ascending: false }).limit(meses)
      )
    ).reverse(),
    10 * 60_000
  );
}

// Avisos de SENAMHI que no han terminado (vista aviso_vigente), con el polígono en GeoJSON;
// ya vienen ordenados por nivel (el rojo al final, para dibujarlo encima). texto_dia, icono,
// lectura y anclas (íconos y lectura del texto oficial) son de la migración de íconos: si aún no
// está, se piden las columnas de antes (una sola vez por sesión) y el mapa va sin insignias.
const AVISO_V1 = "id,tipo,anio,numero,mapa,nivel,titulo,tema,descripcion,inicio,fin,en_curso,departamentos,url,geojson";
let avisosSinIconos = false;
export function getAvisosVigentes() {
  return cached(
    "avisos",
    async () => {
      const pedir = (cols) => filas(supabase.from("aviso_vigente").select(cols));
      if (avisosSinIconos) return pedir(AVISO_V1);
      try {
        return await pedir(`${AVISO_V1},texto_dia,icono,lectura,anclas`);
      } catch (e) {
        if (!faltaColumna(e)) throw e;
        avisosSinIconos = true;
        return pedir(AVISO_V1);
      }
    },
    5 * 60_000
  );
}

// Pronóstico oficial de SENAMHI por localidad, de hoy a pasado mañana (vista pronostico_vigente:
// solo localidades con punto y emisiones de los últimos 5 días). Lo leen el mapa, la franja de
// 3 días y el "cerca de" del nowcasting. null si la vista aún no existe.
export function getPronosticoVigente() {
  return cached(
    "pronostico",
    () =>
      siExiste(() =>
        todas(() =>
          supabase
            .from("pronostico_vigente")
            .select(
              "codigo,nombre,departamento,lat,lon,fecha,emision,tmax,tmin,texto,tipo,posible,por,lluvia_segura,granizo,intensidad,momento,cielo,url"
            )
            .order("codigo")
            .order("fecha")
        )
      ),
    10 * 60_000
  );
}

// Estado del nowcasting de SENAMHI por horizonte (0 = ahora, 60 y 120 min): emisión, validez y si
// sigue vigente (el umbral de 30 min vive en la vista). null si la vista aún no existe.
export function getNowcastEstado() {
  return cached(
    "nowcast_estado",
    () =>
      siExiste(() =>
        filas(
          supabase
            .from("nowcast_estado")
            .select("horizonte_min,fichero,emision,valido_desde,valido_hasta,manchas,ts_captura,vence_en,vigente")
        )
      ),
    60_000
  );
}

// Manchas del nowcasting de un horizonte, una por nivel (1 a 3), solo de una emisión vigente.
export function getNowcast(h) {
  return cached(
    `nowcast:${h}`,
    async () =>
      (await siExiste(() =>
        filas(
          supabase
            .from("nowcast_vigente")
            .select("horizonte_min,nivel,emision,valido_desde,valido_hasta,geojson")
            .eq("horizonte_min", h)
        )
      )) ?? [],
    60_000
  );
}

// Ríos vigilados (primero el Mashcón; vista rio_vigilado_mapa): el trazo del río, sus afluentes y la
// guía del nombre sobre la línea en GeoJSON, los lugares que SENAMHI nombra en sus avisos y las
// fuentes. Se cargan una vez (backend/mapas/cargar_rios.py): caché de 60 min. null si la vista aún
// no existe (migración pendiente).
export function getRiosVigilados() {
  return cached(
    "rios_vigilados",
    async () => {
      const r = await siExiste(() =>
        filas(
          supabase
            .from("rio_vigilado_mapa")
            .select(
              "id,nombre,departamento,estacion_ana,rio_ana,estacion_senamhi,centro_lat,centro_lon,zoom,cauce,afluentes,guia_rotulo,lugares_aviso,fuentes"
            )
        )
      );
      sinRios = r == null;
      return r;
    },
    60 * 60_000
  );
}

// Las otras vistas de los ríos vigilados llegan con la misma migración que rio_vigilado_mapa. Se
// piden a la vez que ella (no después: esperar su respuesta atrasaba las zonas unos 250 ms en cada
// apertura). Si la vista principal no existe, queda la bandera `sinRios` y las demás no insisten
// hasta que vuelva a pedirse (un pedido fallido por hora, no cuatro).
let sinRios = false;
const conRios = (fn) => (sinRios ? Promise.resolve(null) : siExiste(fn));

// Zonas que un río vigilado podría afectar (estimación por relieve, estudio INDECI-PNUD 2005) y la
// faja marginal de ANA, del fondo hacia arriba (`orden`). null si la vista aún no existe.
export function getZonasRio() {
  return cached(
    "zonas_rio",
    () =>
      conRios(() =>
        filas(
          supabase
            .from("rio_zona_mapa")
            .select(
              "clave,rio,tipo,subtipo,orden,nombre,texto,fuente,fuente_url,licencia,atribucion,metodo,fecha_fuente,area_km2,geojson"
            )
            .order("orden")
        )
      ),
    60 * 60_000
  );
}

// Desbordes y daños pasados documentados de los ríos vigilados (y sus crecidas medidas en rojo),
// del más nuevo al más viejo. null si la tabla aún no existe.
export function getIncidentesRio() {
  return cached(
    "incidentes_rio",
    () =>
      conRios(() =>
        filas(
          supabase
            .from("rio_incidente")
            .select(
              "id,rio,fecha,fecha_texto,tipo,titulo,lugar,detalle,precision,precision_texto,caudal_m3s,fuente_tipo,fuente,fuente_url,otras_fuentes,lat,lon"
            )
            .order("fecha", { ascending: false, nullsFirst: false })
        )
      ),
    60 * 60_000
  );
}

// Señales de hoy por río vigilado (vista rio_senal, una fila por río): avisos de lluvia que tocan su
// cuenca, lluvia medida en la cuenca y avisos hidrológicos vigentes de SENAMHI. El nivel de la zona
// lo decide lib/zonaRio.js. null si la vista aún no existe.
export function getSenalesRio() {
  return cached(
    "senales_rio",
    () => conRios(() => filas(supabase.from("rio_senal").select("rio,avisos_lluvia,lluvia_cuenca,avisos_hidro"))),
    5 * 60_000
  );
}

// Lluvia de la última hora en ~200 estaciones automáticas de SENAMHI en todo el país
// (vista lluvia_senamhi_actual: solo lecturas de las últimas 3 h), con la referencia de
// SENAMHI de cada estación en 1 h y en 6 h. La comparten el mapa y el panel de estado.
export function getLluviaAhora() {
  return cached(
    "lluvia_ahora",
    () =>
      filas(
        supabase
          .from("lluvia_senamhi_actual")
          .select("clave,nombre,departamento,provincia,distrito,pp_1h,umbral_1h,pp_6h,umbral_6h,medido_en,lat,lon")
      ),
    5 * 60_000
  );
}

// Latido de cada tarea del worker (servicio, ts de su última vuelta y resumen con sus fallas): de
// aquí sale la salud de cada fuente (lib/salud.js). La comparten el panel, el pronóstico y la capa
// de lluvia.
export function getLatido() {
  return cached("latido", () => filas(supabase.from("latido").select("servicio,ts,resumen")));
}

// Lectura de ANA más nueva del historial (lectura_caudal), del país o de un departamento, solo de
// estaciones con valor y nivel de alerta (como titular.py SQL_ANA: una sin él no dice que lleguen las
// que deciden el semáforo): { estacion, rio, departamento, fecha, hora } o null. Para decir desde
// cuándo no hay datos cuando caudal_actual (solo ayer y hoy) ya no tiene ninguno, como en el apagón de
// ANA del 2 al 17 de diciembre. Solo se pide en ese caso; 10 min de caché.
export function getUltimaLecturaCaudal(depto = null) {
  return cached(
    `ultima_caudal:${depto ?? ""}`,
    async () => {
      let q = supabase.from("lectura_caudal").select("estacion,rio,departamento,fecha,hora").not("valor", "is", null).not("umbral_alerta", "is", null);
      if (depto) q = q.eq("departamento", depto);
      const [f] = await filas(q.order("fecha", { ascending: false }).order("hora", { ascending: false }).limit(1));
      return f ?? null;
    },
    10 * 60_000
  );
}

// Lluvia horaria de las últimas 24 h de las estaciones de un departamento.
export function getLluvia24h(depto) {
  const desde = new Date(Date.now() - 24 * 3_600_000).toISOString();
  return cached(`lluvia:${depto}`, () =>
    filas(
      supabase
        .from("lectura_lluvia")
        .select("cod,medido_en,precip_mm,estacion!inner(nombre,departamento)")
        .eq("estacion.departamento", depto)
        .gte("medido_en", desde)
        .order("medido_en")
    )
  );
}

// Alertas vigentes, con su departamento en `zona` (ríos: ingesta; avisos por lluvias: tarea avisos;
// avisos hidrológicos: tarea rios; lluvia: tarea lluvia_nacional). La vista alerta_actual ya deja fuera
// la lluvia medida hace más de 3 h y lo que todavía no empieza; en la de lluvia, `valor` y `umbral` son
// los de la ventana `ventana_h`. lat, lon, desde, hasta, cobertura y en_capital son del modelo por zona
// (lib/nivel.js llegaEntero: un aviso que llega a una parte del departamento cuenta como aviso): si la
// vista aún no los tiene, se piden las columnas de antes (una sola vez por sesión) y cada fila cuenta
// con su nivel entero, como antes.
const ALERTA_V1 = "tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,ts";
const ALERTA_ZONA = "lat,lon,desde,hasta,cobertura,en_capital";
let alertasSinZona = false;
export function getAlertasVigentes() {
  return cached("alertas", async () => {
    const pedir = (cols) => filas(supabase.from("alerta_actual").select(cols).order("ts", { ascending: false }));
    if (alertasSinZona) return pedir(ALERTA_V1);
    try {
      return await pedir(`${ALERTA_V1},${ALERTA_ZONA}`);
    } catch (e) {
      if (!faltaColumna(e)) throw e;
      alertasSinZona = true;
      return pedir(ALERTA_V1);
    }
  });
}

// Avisos de SENAMHI por lluvias que empiezan en los próximos 3 días (tabla alerta: vigentes, con `desde`
// en el futuro), una fila por aviso, día, departamento y nivel de sus áreas: lo mismo que lee el titular
// para su previsión (backend/ingesta/titular.py SQL_PROXIMAS), así la web dice lo que dicen el titular y
// el push (lib/nivel.js previsionDe). Un aviso hidrológico que viene no se anuncia, como en el titular.
// null si la tabla aún no tiene las columnas del modelo por zona (no se sabe qué empieza ni cuándo).
const DIAS_PROXIMAS = 3;
export function getAlertasProximas() {
  return cached(
    "alertas_proximas",
    async () => {
      const ahora = Date.now();
      try {
        return await todas(() =>
          supabase
            .from("alerta")
            .select("tipo,referencia,zona,nivel,detalle,desde,hasta,cobertura,en_capital")
            .eq("vigente", true)
            .eq("tipo", "aviso")
            .gt("desde", new Date(ahora).toISOString())
            .lte("desde", new Date(ahora + DIAS_PROXIMAS * 86_400_000).toISOString())
            .order("desde")
            .order("id")
        );
      } catch (e) {
        if (faltaColumna(e)) return null;
        throw e;
      }
    },
    5 * 60_000
  );
}

// Reportes ciudadanos vigentes (los más recientes primero). El filtro de vencidos lo
// hace la BD (RLS), no el reloj del celular. Columnas explícitas: `autor` no es legible.
export function getReportesVigentes() {
  return cached("reportes", () =>
    filas(
      supabase
        .from("report")
        .select("id,tipo,subtipo,descripcion,likes,dislikes,estado,creado_en,expira_en,lat,lon")
        .order("creado_en", { ascending: false })
        .limit(500)
    )
  );
}

// Capa de anomalías de precipitación (FeatureCollection GeoJSON en la tabla mapa).
export async function getMapaAnomalias() {
  const [m] = await filas(
    supabase
      .from("mapa")
      .select("titulo,variable,periodo,fuente,geojson")
      .eq("variable", "precipitacion")
      .order("periodo", { ascending: false }) // el mes más reciente
      .limit(1)
  );
  return m ?? null;
}

// Mapa de un trimestre de un evento El Niño pasado (variable 'FEN'). `valor` es "<periodo>|<trimestre>"
// ("1997-1998|DEF", lib/fen.js); con solo el periodo ("2017") trae el primer trimestre que haya.
// Devuelve también `trimestre` y `meses` ("diciembre de 1997 a febrero de 1998"), que la capa muestra.
// Son mapas fijos: se guardan en memoria toda la sesión.
export async function getMapaFEN(valor) {
  const { periodo, trimestre } = partirFEN(valor);
  if (!periodo) return null;
  const [m] = await cached(
    `fen:${periodo}|${trimestre ?? ""}`,
    () => {
      let q = supabase
        .from("mapa")
        .select("titulo,periodo,trimestre,meses,fuente,geojson")
        .eq("variable", "FEN")
        .eq("periodo", periodo);
      q = trimestre ? q.eq("trimestre", trimestre) : q.order("trimestre", { ascending: true, nullsFirst: false });
      return filas(q.limit(1));
    },
    Infinity
  );
  return m ?? null;
}

// ---------------------------------------------------------------------------
// Páginas Alertas, Comunidad, Chat, Cuenta e Histórico (lecturas y, al final, las escrituras que
// necesitan sesión). Columnas siempre explícitas: `autor` de report y comentario y `geom` de
// message no son legibles.
// ---------------------------------------------------------------------------

// Alertas pasadas (tabla alerta, lectura pública): entre dos fechas de Perú (incluidas) y, si se
// pide, de una zona. Hasta 500, las más nuevas primero. Con las columnas del modelo por zona (como
// getAlertasVigentes: la página junta las filas de un aviso en una tarjeta y dice si llega a una parte;
// lat y lon, para decir a cuántos km de la ciudad queda un río); sin ellas, las de antes.
const ALERTA_PASADA = "id,tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,vigente,ts";
export async function getAlertasPasadas({ desde, hasta, zona = null } = {}) {
  const pedir = (cols) => {
    let q = supabase
      .from("alerta")
      .select(cols)
      .gte("ts", `${desde}T00:00:00-05:00`)
      .lte("ts", `${hasta}T23:59:59-05:00`)
      .order("ts", { ascending: false })
      .limit(500);
    if (zona) q = q.eq("zona", zona);
    return filas(q);
  };
  if (alertasSinZona) return pedir(ALERTA_PASADA);
  try {
    return await pedir(`${ALERTA_PASADA},${ALERTA_ZONA}`);
  } catch (e) {
    if (!faltaColumna(e)) throw e;
    alertasSinZona = true;
    return pedir(ALERTA_PASADA);
  }
}

// Reportes vigentes para la página Comunidad: como getReportesVigentes más la foto y la
// confianza (la calcula la BD con los votos). `fresco` salta la caché (tras votar o crear).
const COLS_REPORTE = "id,tipo,subtipo,descripcion,foto_url,likes,dislikes,confianza,estado,creado_en,expira_en,lat,lon";
export function getReportesComunidad({ fresco = false } = {}) {
  if (fresco) cache.delete("reportes_comunidad");
  return cached(
    "reportes_comunidad",
    () => filas(supabase.from("report").select(COLS_REPORTE).order("creado_en", { ascending: false }).limit(500)),
    60_000
  );
}

// Un reporte por id; null si no existe o ya venció (la RLS no lo entrega).
export async function getReporte(id) {
  const { data, error } = await supabase.from("report").select(COLS_REPORTE).eq("id", id).maybeSingle();
  if (error) throw error;
  return data ?? null;
}

// Comentarios de un reporte (lectura pública; sin autor), del más viejo al más nuevo.
export function getComentarios(reportId) {
  return filas(
    supabase.from("comentario").select("id,report_id,texto,creado_en").eq("report_id", reportId).order("creado_en").limit(200)
  );
}

// Mis votos sobre una lista de reportes (la RLS solo entrega los propios): { [report_id]: 1 | -1 }.
export async function getMisVotos(ids = []) {
  if (!ids.length) return {};
  const v = await filas(supabase.from("voto").select("report_id,valor").in("report_id", ids));
  return Object.fromEntries(v.map((x) => [x.report_id, x.valor]));
}

// Mensajes vigentes del chat de una zona (solo con sesión), del más viejo al más nuevo.
export function getMensajes(zona) {
  return filas(
    supabase
      .from("message")
      .select("id,autor,zona,contenido,expira_en,creado_en")
      .eq("zona", zona)
      .gt("expira_en", new Date().toISOString())
      .order("creado_en")
      .limit(300)
  );
}

// Histórico de una estación de río (lectura_caudal; una fila por fecha y hora) desde una fecha de
// Perú "AAAA-MM-DD". Por páginas: 30 días pueden pasar de 1000 filas si ANA publica cada hora. Con
// origen ('comunidad': la mandaron teléfonos con la app SIFEC) si la base ya tiene esa columna.
export function getHistoricoCaudal({ estacion, rio = null, desde }) {
  const pedir = (cols) =>
    todas(() => {
      let q = supabase.from("lectura_caudal").select(cols).eq("estacion", estacion).gte("fecha", desde).order("fecha").order("hora");
      if (rio) q = q.eq("rio", rio);
      return q;
    });
  return conColumnaOpcional("lectura_caudal", pedir, "fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado", "origen");
}

// Primera lectura guardada de una estación de río ("hay datos desde..."); null si no hay ninguna.
export async function getPrimeraLecturaCaudal({ estacion, rio = null }) {
  let q = supabase.from("lectura_caudal").select("fecha,hora").eq("estacion", estacion).order("fecha").order("hora").limit(1);
  if (rio) q = q.eq("rio", rio);
  const [f] = await filas(q);
  return f ?? null;
}

// Histórico de lluvia horaria (y temperatura) de una estación de SENAMHI desde un instante ISO.
export function getHistoricoLluvia({ cod, desdeIso }) {
  return todas(() =>
    supabase.from("lectura_lluvia").select("ts,medido_en,precip_mm,temp_c").eq("cod", cod).gte("medido_en", desdeIso).order("medido_en")
  );
}

export async function getPrimeraLecturaLluvia(cod) {
  const [f] = await filas(supabase.from("lectura_lluvia").select("medido_en").eq("cod", cod).order("medido_en").limit(1));
  return f ?? null;
}

// --- Escrituras de la comunidad (necesitan sesión; la BD valida y pone autor, fechas y límites).
// Devuelven { ..., error } crudos: la página los traduce con lib/comunidad.js mensajeErrorBD.
//
// Con los topes de tiempo (lib/redTope.js), una escritura puede llegar a la BD aunque su respuesta no
// vuelva. Ante un error de red (lib/red.js esErrorDeRed) se revisa si llegó antes de devolver el
// error, para que "Reintentar" no la duplique: si está, se devuelve como enviada con
// `recuperado: true`; si no, `incierto: true` (la página pide revisar antes de enviar otra vez). No
// encontrarla no prueba que no llegó: tras un corte por tiempo el servidor pudo seguir con ella
// después de la revisión (y la próxima revisión de la página la encuentra), así que un error de red
// nunca vuelve como "no se envió".

// Busca lo recién enviado con `buscar` (lee de la BD y devuelve { fila }) un momento después del
// corte. null si no está o no se pudo leer.
async function verificarEnvio(buscar) {
  await espera(ESPERA_VERIFICAR_MS);
  try {
    return (await buscar())?.fila ?? null;
  } catch {
    return null;
  }
}

// Lo creado desde `desdeMs` (menos el margen de reloj), lo más nuevo primero: la revisión no depende
// de las listas de la página (los comentarios se leen de a 200, los más viejos primero).
const recientes = (consulta, desdeMs) =>
  consulta.gte("creado_en", new Date(desdeMs - MARGEN_RELOJ_MS).toISOString()).order("creado_en", { ascending: false }).limit(50);

// Crea un reporte y devuelve { id, error } (más recuperado o incierto tras un corte de red). geom es
// el EWKT del GPS (lib/comunidad.js ewkt). El id lo pone la BD (la columna no admite uno del cliente),
// así que tras un corte se busca entre mis reportes (rpc mis_reportes) uno igual creado recién.
export async function crearReporte({ tipo, subtipo = null, descripcion = null, foto_url = null, geom }) {
  const fila = { tipo, subtipo: subtipo || null, descripcion: descripcion || null, foto_url: foto_url || null, geom };
  const desdeMs = Date.now();
  const { data, error } = await supabase.from("report").insert(fila).select("id").single();
  cache.delete("reportes");
  cache.delete("reportes_comunidad");
  if (!error || !esErrorDeRed(error)) return { id: data?.id ?? null, error };
  const llego = await verificarEnvio(async () => {
    const { data: mios, error: e } = await supabase.rpc("mis_reportes");
    if (e) throw e;
    const { tipo: t, subtipo: st, descripcion: d, foto_url: f } = fila;
    return { fila: buscarEnviado(mios, { tipo: t, subtipo: st, descripcion: d, foto_url: f }, { desdeMs, punto: puntoDeEwkt(geom) }) };
  });
  if (llego) return { id: llego.id, error: null, recuperado: true };
  // ReporteNuevo anota el envío pendiente y lo busca en Mis reportes antes de mandar otro
  return { id: null, error, incierto: true };
}

// Sube la foto al bucket público "reportes" dentro de la carpeta del usuario y devuelve { url, error }.
// Con la red colgada se corta a los 45 s (lib/supabaseClient.js) y vuelve con error; reintentar
// sube otro archivo (otro nombre), así que no hay nada que verificar.
export async function subirFotoReporte(archivo, usuarioId) {
  const ruta = `${usuarioId}/${Date.now()}-${Math.random().toString(36).slice(2, 8)}.jpg`;
  try {
    const { error } = await supabase.storage.from("reportes").upload(ruta, archivo, { contentType: archivo.type || "image/jpeg", upsert: false });
    if (error) return { url: null, error };
  } catch (e) {
    return { url: null, error: e };
  }
  const { data } = supabase.storage.from("reportes").getPublicUrl(ruta);
  return { url: data?.publicUrl ?? null, error: null };
}

// Vota (1 a favor, -1 en contra) o cambia el voto; valor null lo quita.
export async function votar(reportId, valor) {
  const r =
    valor == null
      ? await supabase.from("voto").delete().eq("report_id", reportId)
      : await supabase.from("voto").upsert({ report_id: reportId, valor }, { onConflict: "report_id,autor" });
  cache.delete("reportes");
  cache.delete("reportes_comunidad");
  return { error: r.error };
}

// { comentario, error } (más recuperado o incierto tras un corte de red). `conocidos`: los ids de
// los comentarios que la página ya mostraba antes de enviar; solo con ellos un comentario igual
// encontrado tras el corte puede darse por el propio (lib/envio.js buscarNuevo). Los comentarios no
// exponen su autor: sin `conocidos`, uno igual puede ser de otra persona, y la respuesta es incierto.
export async function comentar(reportId, texto, { conocidos = null } = {}) {
  const desdeMs = Date.now();
  const { data, error } = await supabase.from("comentario").insert({ report_id: reportId, texto }).select("id,report_id,texto,creado_en").single();
  if (!error || !esErrorDeRed(error)) return { comentario: data ?? null, error };
  const llego = await verificarEnvio(async () => {
    const filasRecientes = await filas(
      recientes(supabase.from("comentario").select("id,report_id,texto,creado_en").eq("report_id", reportId), desdeMs)
    );
    return buscarNuevo(filasRecientes, { texto }, { conocidos, desdeMs });
  });
  if (llego) return { comentario: llego, error: null, recuperado: true };
  // ninguno nuevo, dos iguales o uno que no se puede asegurar: el texto se queda y la página recarga
  return { comentario: null, error, incierto: true };
}

// { mensaje, error } (más recuperado o incierto tras un corte de red). Se buscan solo los mensajes
// propios; `conocidos` (los ids que el chat ya mostraba) separa el recién enviado de uno igual
// anterior, como en comentar.
export async function enviarMensaje(zona, contenido, { conocidos = null } = {}) {
  const desdeMs = Date.now();
  const { data, error } = await supabase.from("message").insert({ zona, contenido }).select("id,autor,zona,contenido,expira_en,creado_en").single();
  if (!error || !esErrorDeRed(error)) return { mensaje: data ?? null, error };
  const llego = await verificarEnvio(async () => {
    const yo = (await supabase.auth.getSession()).data?.session?.user?.id;
    if (!yo) throw new Error("sin sesión");
    const mios = await filas(
      recientes(supabase.from("message").select("id,autor,zona,contenido,expira_en,creado_en").eq("zona", zona).eq("autor", yo), desdeMs)
    );
    return buscarNuevo(mios, { contenido }, { conocidos, desdeMs });
  });
  if (llego) return { mensaje: llego, error: null, recuperado: true };
  return { mensaje: null, error, incierto: true };
}

// Canal en tiempo real de los mensajes nuevos de una zona (la publicación supabase_realtime
// incluye message). Devuelve la función para cerrarlo. La página sondea además cada 10 s.
export function escucharMensajes(zona, alLlegar) {
  const canal = supabase
    .channel(`chat:${zona}`)
    .on("postgres_changes", { event: "INSERT", schema: "public", table: "message", filter: `zona=eq.${zona}` }, (p) => alLlegar(p.new))
    .subscribe();
  return () => supabase.removeChannel(canal);
}

// ---------------------------------------------------------------------------
// A dónde acudir (tabla punto_acudir: salud, comisarías, bomberos, Defensa Civil)
// ---------------------------------------------------------------------------

export const COLUMNAS_ACUDIR =
  "clave,tipo,nombre,categoria,atiende_24h,direccion,distrito,provincia,departamento,telefono,lat,lon,fuente,fuente_url,atribucion,actualizado,detalle";

// Puntos dentro de una caja de grados { oeste, sur, este, norte }, nunca la tabla entera (hay más
// de 11 000 establecimientos de salud en el país). La caja llega ya redondeada a 0,1 grados
// (lib/acudir.js cajaRedondeada), así la clave de la caché se repite al mover un poco el mapa; se
// guarda 60 min. Por páginas de 1000: alrededor de Lima una caja de 30 km pasa de 1500 filas.
export function getPuntosAcudirCaja({ oeste, sur, este, norte }) {
  const clave = `acudir:${oeste},${sur},${este},${norte}`;
  return cached(
    clave,
    () =>
      todas(() =>
        supabase
          .from("punto_acudir")
          .select(COLUMNAS_ACUDIR)
          .gte("lat", sur)
          .lte("lat", norte)
          .gte("lon", oeste)
          .lte("lon", este)
          .order("clave")
      ),
    60 * 60_000
  );
}

// ---------------------------------------------------------------------------
// Ríos del país con trazo (vista rio_cauce_mapa; backend/mapas/cargar_cauces.py desde ANA -
// GeoSNIRH). Los lee la capa `rio` (y `zona`, para el aura y el círculo): lib/cauces.js decide el
// color y el detalle; el Mashcón (rio_vigilado) no está aquí.
// ---------------------------------------------------------------------------

// Los ~100 ríos con su trazo simplificado a ~50 m (cauce_lejos, ~750 KB en total) para todo el
// país de una vez; el trazo fino (cauce) se pide por río con getCauceRio al acercarse. Carga única
// en la BD: caché de 60 min. null si la vista aún no existe.
export function getCaucesRios() {
  return cached(
    "cauces_rios",
    () =>
      siExiste(() =>
        filas(
          supabase
            .from("rio_cauce_mapa")
            .select(
              "rio_ana,rio,nombre,departamento,estaciones,estaciones_senamhi,capa,km,dist_estacion_m,nota,fuente,fuente_url,licencia,atribucion,fecha_fuente,vigilado,cauce_lejos"
            )
            .order("rio_ana")
        )
      ),
    60 * 60_000
  );
}

// Trazo fino (~6 m) de un río (GeoJSON MultiLineString o null): lo pide la capa `rio` solo para los
// ríos a la vista desde zoom 13. No cambia en la sesión.
export async function getCauceRio(rioAna) {
  const [f] = await cached(
    `cauce:${rioAna}`,
    () => filas(supabase.from("rio_cauce_mapa").select("rio_ana,cauce").eq("rio_ana", rioAna).limit(1)),
    Infinity
  );
  return f?.cauce ?? null;
}

// Avisos hidrológicos vigentes de SENAMHI por río con trazo (vista rio_cauce_senal; solo esa
// columna: las lecturas de ANA ya vienen en getCaudales). null si la vista aún no existe.
export function getSenalesCauces() {
  return cached(
    "senales_cauces",
    () => siExiste(() => filas(supabase.from("rio_cauce_senal").select("rio_ana,avisos_hidro"))),
    5 * 60_000
  );
}

// --- inicio-impacto: "Tu zona" (components/TuZona.jsx y PanelZona.jsx, hooks/useZonaAhora.js) ---

// Titular interpretado del departamento (tabla titular_zona: lo escribe la tarea 'titular' del
// worker cada 30 min, con reglas fijas o un modelo de lenguaje validado). Es OPCIONAL: null si la
// tabla aún no existe, no hay fila o la consulta falla; la tarjeta usa entonces el titular
// determinista de lib/zonaAhora.js (titularCorto). titular_corto (<= 110 caracteres, lo garantiza
// la BD) es el que va en las dos líneas de la tarjeta; titular (<= 240) y detalle van en la altura
// completa de la hoja. Caché de 5 min.
export function getTitular(depto) {
  if (!depto) return Promise.resolve(null);
  return cached(
    `titular:${depto}`,
    () =>
      siExiste(async () => {
        const [f] = await filas(
          supabase
            .from("titular_zona")
            .select("departamento,titular,titular_corto,detalle,nivel,generado_en,revisado_en,origen")
            .eq("departamento", depto)
            .limit(1)
        );
        return f ?? null;
      }).catch((e) => {
        console.warn("titular_zona", e);
        return null;
      }),
    5 * 60_000
  );
}

// --- rios-frontend-zonas: zonas estimadas y franja de los ríos del país ---

// Zonas que un río del país podría afectar (vista rio_cauce_zona_mapa, estimación de SIFEC con el
// relieve: subtipo bajo_2m y bajo_3m), SOLO de los ríos pedidos (`rioAnas`): nunca el país entero de
// golpe. La capa `zona` pide las de los ríos cuya caja toca la vista desde zoom 12 y "Tu zona ahora"
// las del río más cercano. Caché por río (60 min: la carga es única); un río sin zonas se recuerda
// como [] (no se vuelve a pedir). null si la vista aún no existe: el mapa no
// dibuja nada y no falla.
let sinZonasPais = false;
const ZONAS_TTL_MS = 60 * 60_000;
export async function getCaucesZonas(rioAnas = []) {
  const ids = [...new Set(rioAnas.filter(Boolean))];
  if (!ids.length || sinZonasPais) return sinZonasPais ? null : [];
  // vigente: dentro de los 60 min y no colgada (lib/consultaCache.js COLGADA_MS: una consulta sin
  // respuesta pasado el tope de tiempo de lib/redTope.js se vuelve a pedir)
  const faltan = ids.filter((id) => !vigente(`zonas_cauce:${id}`, ZONAS_TTL_MS));
  if (faltan.length) {
    const pedido = siExiste(() =>
      filas(
        supabase
          .from("rio_cauce_zona_mapa")
          .select("clave,rio_ana,subtipo,area_km2,metodo,fuente,licencia,atribucion,nota,geojson")
          .in("rio_ana", faltan)
          .order("clave")
      )
    );
    // una promesa por río, resuelta con solo sus filas (así la caché es por río)
    for (const id of faltan)
      cached(`zonas_cauce:${id}`, () => pedido.then((z) => (z == null ? null : z.filter((f) => f.rio_ana === id))), ZONAS_TTL_MS);
  }
  const partes = await Promise.all(ids.map((id) => cache.get(`zonas_cauce:${id}`).p));
  if (partes.some((p) => p === null)) {
    sinZonasPais = true; // la vista no existe: no se insiste en esta sesión
    return null;
  }
  return partes.flat();
}

// Franja de atención referencial de un río del país (vista rio_cauce_mapa: columnas franja y
// ancho_m de la migración rio_cauce_mapa_franja): la capa `zona` la pide por río y solo para los que
// están en alerta o emergencia. { ancho_m, franja (GeoJSON Polygon/MultiPolygon) } o null si el río
// no tiene fila o la vista aún no trae las columnas (se recuerda por sesión).
let sinFranja = false;
export async function getFranjaRio(rioAna) {
  if (!rioAna || sinFranja) return null;
  return cached(
    `franja:${rioAna}`,
    async () => {
      try {
        const [f] = await filas(supabase.from("rio_cauce_mapa").select("rio_ana,ancho_m,franja").eq("rio_ana", rioAna).limit(1));
        return f?.franja ? { ancho_m: f.ancho_m, franja: f.franja } : null;
      } catch (e) {
        if (!faltaColumna(e)) throw e;
        sinFranja = true;
        return null;
      }
    },
    60 * 60_000
  );
}
