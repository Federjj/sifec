// "Tu zona ahora": lo que la tarjeta de inicio dice en 5 segundos. Módulo puro (sin React ni
// Leaflet; lo prueba node --test): el nivel de la zona contando los ríos cercanos, el titular corto
// en lenguaje claro, la instrucción única en alerta o emergencia, la distancia de la persona al
// cauce y a la zona que podría inundarse, el medidor y los textos de los chips y del botón.
//
// Entradas: `p` es lo que devuelve hooks/usePanorama.js (frasesEstado de lib/nivel.js más avisos,
// horas, banderas y, si vienen, salud, frescura, riosConocidos, riosMedidos, errores, motivoSinDato
// y anaDesde: todo opcional) y `rios` lo que devuelve hooks/useRiosVigilados.js: [{ rio, estado }]
// con estado = estadoZona de lib/zonaRio.js (nivel sin_senales|atentos|alerta|emergencia).
// calcularZona junta todo (lo usa hooks/useZonaAhora.js). Regla de voz: nunca verde ni "tranquilo"
// por algo que no se midió; si falta la medición o falló la fuente, se dice desde cuándo.
// Las frases de SENAMHI por nivel de aviso viven en lib/lenguaje.js (ACCION_AVISO).
import {
  ACCION_AVISO,
  FRASES_RIO_PAIS,
  FUENTE_TELEFONOS,
  SEGUN_TELEFONOS,
  deTelefonos,
  fuenteLectura,
  nombreRioAna,
  resumenSinRepetir,
  textoRio,
} from "./lenguaje.js";
import {
  caudalDelRio, claveNombre, claveRio, distanciaAZona, estacionDeAvisoTexto, estadoZona, fraseCorta, metrosEntre, nivelDeAvisoHidro,
} from "./zonaRio.js";
import { GEOMETRIAS, avisosDe, emparejarCauces, estadoRio, partesDe } from "./cauces.js";
import { dentroDe, haversineKm, metrosALineas } from "./geo.js";
import { deCuando, desdeCuando, diaLegible, fechaPeru, horaPeru, isoPeru, textoHace } from "./tiempo.js";
import { km as textoKm } from "./formato.js";
import { mismoDepto } from "./departamento.js";
import { colorHidro, nivelEfectivo, previsionDe, rioDeHidro, sinSentido, textoDia } from "./nivel.js";
import {
  SIN_TELEFONOS, VENTANA_CON_DATO_H, VENTANA_MEDIDOS_H, anaAtrasada as anaAtrasadaDe, anaEnCorteLargo, caudalesNoLlegan, corteLargoZona, deNivelBajo,
  fallasDeSalud, faltanTelefonos, lectorFalla, lectorSinAna, relevoAlDia, relevoDetenido, textoCorteLargo, textoFalla, tsRelevo,
} from "./salud.js";
import { CITIES } from "../data/cities.js";
import { NIVEL_HEX, SOBRE_HEX, TINTA_HEX } from "../map/palette.js";
import { NIVELES_SENAMHI, NO_TIENE_ESTACION, estacionesDelRio, estadoHidroSenamhi, nombreEstacionSenamhi, sinEstacionDeMedicion } from "./hidroSenamhi.js";

// qué hacer cuando un río de ANA (sin mapa de zonas) está en alerta o emergencia: las mismas
// frases que lib/zonaRio.js ACCION y lib/lenguaje.js textoRio
const ACCION_RIO = {
  alerta: "Aléjate de la orilla y no cruces el río.",
  emergencia: "Aléjate de la orilla, no cruces el río y sigue las indicaciones de Defensa Civil.",
};

// Semáforo de la tarjeta: los mismos niveles que lib/nivel.js, ordenados.
export const ORDEN_NIVEL = ["sin_dato", "normal", "aviso", "alerta", "emergencia"];
// nivel de la zona de un río (lib/zonaRio.js) -> nivel del semáforo
const DE_ZONA = { sin_senales: "normal", atentos: "aviso", alerta: "alerta", emergencia: "emergencia" };
// Rótulo del nivel en tipo oración (la tarjeta y el chip del mapa no van en mayúsculas).
export const ETIQUETA_NIVEL = { sin_dato: "Sin datos", normal: "Normal", aviso: "Aviso", alerta: "Alerta", emergencia: "Emergencia" };
// Mientras llegan las consultas: en tono neutro, sin afirmar "sin datos".
export const ETIQUETA_CARGANDO = "Consultando";
// Una consulta que falló no es "sin datos" (eso es "se consultó y no hay"): se dice que no se pudo
// y, sin red, que no hay conexión. "Sin datos" queda para sin medición y sin cobertura.
export const ETIQUETA_FALLO = "No se pudo";
export const ETIQUETA_SIN_RED = "Sin conexión";

// Colores por nivel, los de map/palette.js: relleno (franja, insignia, botón), tinta (texto sobre fondo
// claro, contraste >= 4,8:1) y lo que va escrito sobre el relleno (>= 5,2:1).
export const TONOS = Object.fromEntries(
  ORDEN_NIVEL.map((n) => [n, { relleno: NIVEL_HEX[n], tinta: TINTA_HEX[n], sobre: SOBRE_HEX[n] }])
);

export const TELEFONOS = [
  { numero: "105", quien: "Policía" },
  { numero: "116", quien: "Bomberos" },
];
export const PIE_OFICIAL =
  "Información referencial; no reemplaza los canales oficiales (105 / 116). El aviso oficial llega por SISMATE, INDECI y Defensa Civil.";

// Distancias y ventanas de la tarjeta
export const LEJOS_M = 30_000; // un río a más de 30 km ya no es "tu" río
export const RADIO_LOCAL_KM = 50; // un aviso hidrológico cuya estación queda a 50 km o menos sube tu zona
export const RADIO_RIO_KM = 150; // otra estación del mismo río en alerta: se nombra en un chip (no sube la zona)
export const RIO_CORTO_KM = 150; // un aviso sin estación ubicable cuenta entero si el río es así de corto
export const MEDIDOR_SUELTO_KM = 15; // sin río cercano, el medidor usa una estación suelta (Titicaca) a 15 km o menos
export const ESTACION_LEJOS_KM = 15; // más lejos que esto, el titular nombra la estación y su distancia
export const MARGEN_TRAMO_M = 2000; // la zona estimada "cubre" el lugar si no está más de 2 km más lejos que el río
export const LECTURA_VIGENTE_H = VENTANA_CON_DATO_H; // 30 h, la ventana de lib/salud.js y del backend (titular.py DIARIA_H)
// con ANA sin enviar datos (lib/salud.js anaAtrasada) solo una lectura de las últimas 3 h dice cómo
// está el río hoy (VENTANA_MEDIDOS_H; titular.py FRESCO_H): con las de 30 h la tarjeta seguía en verde con datos de ayer
export const LECTURA_ATRASADA_H = VENTANA_MEDIDOS_H;
export const CAUCE_LOCAL_KM = RADIO_LOCAL_KM; // un río de ANA en alerta del departamento sube tu zona si su estación queda a esto o menos
// a esto o menos del centro de la ciudad de referencia del departamento (data/cities.js, la misma del
// backend) se está "en esa ciudad": un aviso que llega a ella (alerta.en_capital) cuenta entero
export const EN_CIUDAD_KM = 10;
export const DIAS_PREVISION = 3; // backend/ingesta/titular.py SQL_PROXIMAS: los días que vienen, hasta 3
const HORA_MS = 3_600_000;

const rango = (n) => ORDEN_NIVEL.indexOf(n);
const mayor = (a, b) => (rango(a) >= rango(b) ? a : b);
export const esFuerte = (nivel) => nivel === "alerta" || nivel === "emergencia";

// "Río Mashcón" -> "río Mashcón"; "Quebrada Ingenio" -> "quebrada Ingenio"; "Lago Titicaca" ->
// "lago Titicaca" (para meterlo en una frase)
export const nombreRio = (rio) => String(rio?.nombre ?? "el río").replace(/^(R[ií]o|Quebrada|Lago|Laguna)\b/, (m) => m.toLowerCase());
const femenino = (n) => /^(quebrada|laguna)\b/.test(n);
// "el río Mashcón" / "la quebrada Ingenio"
export const elRio = (rio) => {
  const n = nombreRio(rio);
  return n.startsWith("el ") ? n : `${femenino(n) ? "la" : "el"} ${n}`;
};
// "del río Mashcón" / "de la quebrada Ingenio"
export const delRio = (rio) => elRio(rio).replace(/^el /, "del ").replace(/^la /, "de la ");

// Nivel más alto entre el de alerta_actual (p.nivelLocal) y el de las zonas de los ríos vigilados
// (que no suman al contador: un aviso hidrológico naranja o rojo solo se ve aquí). calcularZona
// usa solo los ríos cercanos; esta queda para quien aún no la usa (App.jsx).
export function nivelMaximo(nivelLocal = "sin_dato", rios = []) {
  return (rios ?? []).reduce((n, r) => mayor(n, DE_ZONA[r?.estado?.nivel] ?? "normal"), nivelLocal ?? "sin_dato");
}

// El río que manda en la tarjeta: el de nivel más alto; a igual nivel, el más cercano a `origen`
// ([lat, lon]) o el primero (el Mashcón va primero en rio_vigilado_mapa).
export function rioPrincipal(rios = [], origen = null) {
  let mejor = null;
  for (const r of rios ?? []) {
    if (!r?.rio) continue;
    const metros = origen && r.rio.cauce ? metrosAlCauce(origen[0], origen[1], r.rio.cauce) : null;
    const cand = { ...r, metros };
    if (!mejor) {
      mejor = cand;
      continue;
    }
    const a = rango(DE_ZONA[cand.estado?.nivel] ?? "normal");
    const b = rango(DE_ZONA[mejor.estado?.nivel] ?? "normal");
    if (a > b || (a === b && metros != null && (mejor.metros == null || metros < mejor.metros))) mejor = cand;
  }
  return mejor;
}

// ---------------------------------------------------------------------------
// Distancias
// ---------------------------------------------------------------------------

// Metros de un punto al tramo más cercano de una línea GeoJSON (LineString, MultiLineString o un
// Feature/FeatureCollection con ellas): proyección plana local, alcanza para unos pocos km; con
// el punto a más de ~50 km se mide a los vértices (la proyección se deforma, pero ya es "lejos").
export function metrosAlCauce(lat, lon, geojson) {
  const lineas = [];
  const juntar = (g) => {
    if (!g) return;
    if (g.type === "FeatureCollection") g.features?.forEach((f) => juntar(f.geometry));
    else if (g.type === "Feature") juntar(g.geometry);
    else if (g.type === "GeometryCollection") g.geometries?.forEach(juntar);
    else if (g.type === "LineString") lineas.push(g.coordinates);
    else if (g.type === "MultiLineString") g.coordinates.forEach((l) => lineas.push(l));
    else if (g.type === "Polygon") g.coordinates.forEach((l) => lineas.push(l));
    else if (g.type === "MultiPolygon") g.coordinates.forEach((p) => p.forEach((l) => lineas.push(l)));
  };
  juntar(geojson);
  // la cuenta (proyección local cerca, haversine a los vértices lejos) vive en lib/geo.js
  return metrosALineas(lat, lon, lineas);
}

// El punto del cauce más cercano a (lat, lon) como [lat, lon] (para encuadrar "tú y el río").
export function puntoCercanoDelCauce(lat, lon, geojson) {
  const pts = [];
  const juntar = (c) => (typeof c?.[0] === "number" ? pts.push(c) : c?.forEach?.(juntar));
  const g = geojson?.type === "Feature" ? geojson.geometry : geojson;
  juntar(g?.coordinates);
  let mejor = null;
  let min = Infinity;
  for (const [x, y] of pts) {
    const d = metrosEntre(lat, lon, y, x);
    if (d < min) {
      min = d;
      mejor = [y, x];
    }
  }
  return mejor;
}

// Dónde queda la persona respecto del río vigilado y de sus zonas (rio_zona_mapa filtradas por
// z.rio === rio.id). Devuelve null sin origen o sin río.
//   { metrosRio, zona: { dentro, metros, cual } | null (sin zonas cargadas para el río) }
export function distancias(origen, rio, zonas = []) {
  if (!origen || !rio) return null;
  const [lat, lon] = origen;
  const metrosRio = rio.cauce ? metrosAlCauce(lat, lon, rio.cauce) : null;
  const propias = (zonas ?? []).filter((z) => z.rio === rio.id && z.geojson);
  if (!propias.length) return { metrosRio, zona: null };
  let dentro = null;
  let min = Infinity;
  let cual = null;
  for (const z of propias) {
    if (dentroDe(lon, lat, z.geojson)) {
      dentro = z;
      break;
    }
    const d = distanciaAZona(lat, lon, z.geojson);
    if (d != null && d < min) {
      min = d;
      cual = z;
    }
  }
  return { metrosRio, zona: dentro ? { dentro: true, metros: 0, cual: dentro } : { dentro: false, metros: Number.isFinite(min) ? min : null, cual } };
}

// "380 m" / "1,2 km" / "42 km": lib/formato.js km (la misma regla en toda la web).
export function textoMetros(m) {
  return textoKm(m);
}

// Si el mapa de zonas del río cubre el lugar: estás dentro, o la zona no queda más de 2 km más lejos
// que el propio río. Si no, las zonas son de otro tramo (Huánuco a 0,6 km del Huallaga y a 56 km de
// su zona estimada, que es la de Tingo María) y decir a cuánto queda la zona confundiría.
export function zonaCubre(d) {
  if (!d?.zona) return false;
  if (d.zona.dentro) return true;
  return d.zona.metros != null && d.metrosRio != null && d.zona.metros <= d.metrosRio + MARGEN_TRAMO_M;
}

// Chips de distancia de la tarjeta: [{ clave, texto, nivel?, dentro? }] (nivel pinta el chip de la zona).
//   d = distancias(...)  rio = el río más cercano  nivelZona = r.estado.nivel (zonaRio)
// Un río del país con trazo de ANA (rio.trazado, ver riosTrazados) dice "(trazo de ANA)" al lado de
// la distancia y, si tiene zonas en rio_cauce_zona_mapa, "(estimación SIFEC con el relieve)" en el
// chip de la zona; el Mashcón dice lo mismo sin los paréntesis. Sin zona que cubra el lugar no hay
// chip de zona (chipSinZonas dice por qué).
// Fuera de la zona el chip solo dice a cuánto queda ("A 940 m de la zona que podría inundarse"), sin
// color: nunca afirma que ahí no llega el agua (la zona es una estimación; en 2017 el río Piura se
// desbordó dentro de la ciudad). Dentro va en el color del nivel del río solo si es un peligro (aviso o
// más); sin señales, sin nivel (TuZona le da un relleno neutro): nunca en verde.
export function chipsDistancia(d, rio, nivelZona = "sin_senales") {
  if (!d || !rio) return [];
  const chips = [];
  const corto = String(rio.nombre ?? "").replace(/^R[ií]o /, "") || "sin nombre";
  const despues = rio.trazado ? ` ${delRio(rio)} (${FRASES_RIO_PAIS.trazo})` : ` ${delRio(rio)}`;
  if (d.metrosRio != null) {
    // `metros` va aparte para que la tarjeta pueda contar el número de 0 al valor
    chips.push(
      d.metrosRio > LEJOS_M
        ? {
            clave: "rio",
            texto: `${rio.trazado ? FRASES_RIO_PAIS.lejosTrazo : "El río vigilado más cercano está a"} ${textoMetros(d.metrosRio)} (${corto})`,
            lejos: true,
            metros: d.metrosRio,
          }
        : { clave: "rio", texto: `A ${textoMetros(d.metrosRio)}${despues}`, metros: d.metrosRio, antes: "A ", despues }
    );
  }
  if (d.zona && d.metrosRio != null && d.metrosRio <= LEJOS_M && zonaCubre(d)) {
    if (d.zona.dentro) {
      const nivel = DE_ZONA[nivelZona];
      const texto = rio.trazado ? FRASES_RIO_PAIS.dentroZona : "Dentro de la zona que podría inundarse";
      chips.push(nivel && nivel !== "normal" ? { clave: "zona", texto, nivel, dentro: true } : { clave: "zona", texto, dentro: true });
    } else {
      // zonaCubre: fuera de la zona, sus metros siempre se conocen
      const trasZona = ` ${rio.trazado ? FRASES_RIO_PAIS.aZona : "de la zona que podría inundarse"}`;
      chips.push({ clave: "zona", texto: `A ${textoMetros(d.zona.metros)}${trasZona}`, metros: d.zona.metros, antes: "A ", despues: trasZona });
    }
  }
  return chips;
}

// Chip punteado cuando el río más cercano (a menos de LEJOS_M) no tiene zonas que cubran el lugar:
// sin zonas, que la franja junto al cauce es solo referencial (o, para un vigilado, que aún no hay
// mapa); con zonas de otro tramo, eso mismo (`otroTramo`). null si no corresponde (sin río, lejos,
// zonas sin cargar todavía o ya hay chip de zona).
export function chipSinZonas(d, rio, zonasCargadas = false) {
  if (!d || !rio || !zonasCargadas || d.metrosRio == null || d.metrosRio > LEJOS_M) return null;
  if (d.zona && zonaCubre(d)) return null;
  if (d.zona)
    return {
      clave: "sin_zonas",
      punteado: true,
      otroTramo: true,
      texto: rio.trazado ? FRASES_RIO_PAIS.otroTramo : "El mapa de la zona que podría inundarse es de otro tramo de este río",
    };
  return {
    clave: "sin_zonas",
    punteado: true,
    texto: rio.trazado ? FRASES_RIO_PAIS.sinZonas : "Este río aún no tiene mapa de la zona que podría inundarse",
  };
}

// ---------------------------------------------------------------------------
// Lecturas de ANA: la estación de tu tramo y si la medición sirve
// ---------------------------------------------------------------------------

// La estación de un río que corresponde a quien mira: la más cercana a `origen` entre las que tienen
// nivel de alerta (las que se pueden evaluar) o, si ninguna lo tiene, la más cercana. Antes mandaba
// la de peor estado y, empatadas (casi siempre), la primera por orden alfabético: Huánuco veía
// Lagunas, en Loreto, a 528 km. -> { ...fila, km } o null (sin origen o sin estaciones con punto).
export function lecturaParaOrigen(lecturas = [], origen = null) {
  if (!origen) return null;
  const con = (lecturas ?? []).filter((c) => c?.lat != null && c?.lon != null);
  const umbral = con.filter((c) => c.umbral_alerta != null || c.umbral_emergencia != null);
  let mejor = null;
  let km = Infinity;
  for (const c of umbral.length ? umbral : con) {
    const k = haversineKm(origen[0], origen[1], c.lat, c.lon);
    if (k < km) {
      mejor = c;
      km = k;
    }
  }
  return mejor ? { ...mejor, km } : null;
}

// ISO de una lectura de ANA (fecha y hora de Perú) o null.
export const momentoLectura = (c) => (c?.fecha ? isoPeru(c.fecha, c.hora ?? "00:00") : null);

// Si una lectura sirve para afirmar algo hoy: con valor y de las últimas `ventanaH` horas (30; 3 con
// ANA sin enviar datos: LECTURA_ATRASADA_H). Sin fecha, como en las filas de prueba, se toma por
// vigente. `evaluable`: además tiene nivel de alerta para comparar.
export function estadoLectura(c, ahora = new Date(), ventanaH = LECTURA_VIGENTE_H) {
  if (!c || c.valor == null) return { fresca: false, evaluable: false, iso: momentoLectura(c) };
  const iso = momentoLectura(c);
  const edad = iso ? new Date(ahora).getTime() - Date.parse(iso) : 0;
  const fresca = edad <= ventanaH * HORA_MS;
  return { fresca, evaluable: fresca && (c.umbral_alerta != null || c.umbral_emergencia != null), iso };
}

// Lo que se sabe de la medición del río principal: con `lectura` (calcularZona) o, en la forma vieja
// ({ rio, estado } de useRiosVigilados), por el estado de su zona.
function medicionDe(principal, ahora, ventanaH = LECTURA_VIGENTE_H) {
  if (!principal) return { fresca: false, evaluable: false, iso: null };
  if (principal.lectura !== undefined) return estadoLectura(principal.lectura, ahora, ventanaH);
  const t = principal.estado?.t;
  return { fresca: Boolean(t) && t.estado !== "sd", evaluable: Boolean(t) && t.estado !== "sd", iso: null };
}

// "Última lectura: 1 dic 19:00 (hace 17 días)" de una fila de lectura_caudal; null sin fecha.
export function textoUltimaLectura(u, ahora = new Date()) {
  const iso = momentoLectura(u);
  if (!iso) return null;
  const hoy = fechaPeru(ahora);
  return `Última lectura: ${diaLegible(u.fecha, hoy)} ${String(u.hora ?? "").slice(0, 5)} (${textoHace(new Date(ahora).getTime() - Date.parse(iso))})`.replace(/\s+\(/, " (");
}

// ---------------------------------------------------------------------------
// Avisos hidrológicos de SENAMHI: dónde está su estación
// ---------------------------------------------------------------------------

// "PUENTE SANCHEZ CERRO" -> "Puente Sanchez Cerro" (nombres de SENAMHI para un chip)
const MENORES = new Set(["de", "del", "la", "las", "los", "el", "y"]);
const nombrePropio = (s) =>
  String(s ?? "")
    .toLowerCase()
    .split(/\s+/)
    .map((w, i) => (i && MENORES.has(w) ? w : w.charAt(0).toUpperCase() + w.slice(1)))
    .join(" ");

// Dónde queda la estación de un aviso hidrológico: por su código de SENAMHI (ce) en la tabla
// estacion o por el nombre que trae el título ("... - ESTACIÓN EL TIGRE") en las lecturas de ANA
// del río o en la tabla estacion. -> { lat, lon, nombre } o null.
export function ubicarAvisoHidro(h, { estaciones = null, lecturas = [] } = {}) {
  if (!h) return null;
  if (h.ce != null && estaciones?.length) {
    const e = estaciones.find((x) => String(x.cod) === String(h.ce));
    if (e?.lat != null && e?.lon != null) return { lat: e.lat, lon: e.lon, nombre: nombrePropio(e.nombre) };
  }
  const n = estacionDeAvisoTexto(h);
  if (!n) return null;
  const clave = claveNombre(n);
  const c = (lecturas ?? []).find((x) => x?.lat != null && claveNombre(x.estacion) === clave);
  if (c) return { lat: c.lat, lon: c.lon, nombre: c.estacion };
  const e = (estaciones ?? []).find((x) => x?.lat != null && claveNombre(x.nombre) === clave);
  return e ? { lat: e.lat, lon: e.lon, nombre: nombrePropio(e.nombre) } : null;
}

// Separa los avisos hidrológicos vigentes de un río por dónde quedan respecto de la persona:
// `locales` (su estación a RADIO_LOCAL_KM o menos, o sin estación ubicable en un río corto: suben tu
// zona) y `otros` ([{ aviso, km, nombre }]: se nombran en un chip, no suben la zona). Sin origen, todo
// es local (como antes). Los de descenso y los vencidos no cuentan.
// Un aviso que no se puede ubicar nunca pasa a "otro tramo" por falta de datos: con la tabla de
// estaciones de SENAMHI todavía en camino (`estacionesEstado` "cargando") queda en `pendientes` (la
// tarjeta espera en vez de decir "tranquilo"); si esa tabla no se pudo leer ("error"), cuenta como
// local pero marcado `sinUbicar` (estadoLocalTrazado lo deja en "atentos" y nombra la estación).
// Los que todavía no empiezan (inicio después de `ahora`) no van en ninguna de esas listas: van en
// `proximos` (los de tu tramo, o todos sin origen), que no suben nada y se dicen con desde cuándo.
export function avisosHidroCerca(
  avisos = [],
  origen = null,
  { estaciones = null, lecturas = [], kmRio = null, ahora = new Date(), estacionesEstado = "listo" } = {}
) {
  const t = new Date(ahora).getTime();
  const vivos = (avisos ?? []).filter((h) => h && h.sentido !== "descenso" && !(h.fin && Date.parse(h.fin) <= t));
  const empezo = (h) => !(h.inicio && Date.parse(h.inicio) > t);
  const vigentes = vivos.filter(empezo);
  const porVenir = vivos.filter((h) => !empezo(h));
  if (!origen) return { locales: vigentes, otros: [], pendientes: [], proximos: porVenir };
  const locales = [];
  const otros = [];
  const pendientes = [];
  // los que vienen, solo los de tu tramo (los de otra estación lejana no se anuncian aquí)
  const proximos = porVenir.filter((h) => {
    const donde = ubicarAvisoHidro(h, { estaciones, lecturas });
    return donde ? haversineKm(origen[0], origen[1], donde.lat, donde.lon) <= RADIO_LOCAL_KM : kmRio != null && kmRio <= RIO_CORTO_KM;
  });
  for (const h of vigentes) {
    const donde = ubicarAvisoHidro(h, { estaciones, lecturas });
    const km = donde ? haversineKm(origen[0], origen[1], donde.lat, donde.lon) : null;
    if (donde) {
      const conDonde = { ...h, donde: { nombre: donde.nombre, km } };
      if (km <= RADIO_LOCAL_KM) locales.push(conDonde);
      else otros.push({ aviso: conDonde, km, nombre: donde.nombre });
      continue;
    }
    const texto = estacionDeAvisoTexto(h);
    const nombre = texto ? nombrePropio(texto) : null;
    if (kmRio != null && kmRio <= RIO_CORTO_KM) locales.push(h);
    else if (estacionesEstado === "cargando") pendientes.push(h);
    else if (estacionesEstado === "error") locales.push({ ...h, sinUbicar: true, donde: { nombre, km: null } });
    else otros.push({ aviso: h, km: null, nombre });
  }
  return { locales, otros, pendientes, proximos };
}

// Un aviso hidrológico que no se pudo ubicar (la tabla de estaciones de SENAMHI no respondió) puede
// ser de tu tramo o de otro a cientos de km: cuenta, pero a lo más como "atentos", y dice de qué
// estación es. Se suma a las señales del estado de lib/zonaRio.js estadoZona.
const COLOR_HIDRO = { 2: "amarillo", 3: "naranja", 4: "rojo" };
function conAvisosSinUbicar(estado, sinUbicar = []) {
  const orden = ["sin_senales", "atentos", "alerta", "emergencia"];
  const h = [...sinUbicar]
    .filter((x) => nivelDeAvisoHidro(x) !== "sin_senales")
    .sort((a, b) => orden.indexOf(nivelDeAvisoHidro(b)) - orden.indexOf(nivelDeAvisoHidro(a)) || b.nivel - a.nivel)[0];
  if (!estado || !h) return estado;
  const color = COLOR_HIDRO[h.nivel];
  const estacion = h.donde?.nombre ?? null;
  const senal = {
    clave: "hidro",
    nivel: "atentos",
    nivelReal: nivelDeAvisoHidro(h),
    sinUbicar: true,
    estacion,
    color,
    indeterminado: h.sentido !== "crecida",
    titulo: `Aviso hidrológico ${color} de SENAMHI para el río`,
    texto: `SIFEC no pudo ubicar la estación${estacion ? ` ${estacion}` : ""} de este aviso: puede ser de tu tramo.`,
    url: h.url,
  };
  const senales = [...(estado.senales ?? []), senal].sort((a, b) => orden.indexOf(b.nivel) - orden.indexOf(a.nivel));
  const nivel = senales.reduce((n, s) => (orden.indexOf(s.nivel) > orden.indexOf(n) ? s.nivel : n), "sin_senales");
  return { ...estado, nivel, senales };
}

// La estación de ANA que da el estado de tu río puede quedar lejos (Sicuani: Pisac, a 116 km). Su
// alerta no es la tuya: a más de RADIO_LOCAL_KM pinta como mucho "atentos" (con `lejos`, la estación
// y su distancia, para que el titular lo diga) y su "cerca del nivel de alerta" no cuenta. Su calma
// sí se dice, con la estación y la distancia. -> el mismo estado de lib/zonaRio.js estadoZona
export function acotarLejana(estado, lectura) {
  if (!estado || !lectura || lectura.km == null || lectura.km <= RADIO_LOCAL_KM) return estado;
  const senales = [];
  for (const s of estado.senales ?? []) {
    if (s.clave !== "ana") senales.push(s);
    else if (s.nivel === "alerta" || s.nivel === "emergencia")
      senales.push({ ...s, nivel: "atentos", lejos: true, nivelReal: s.nivel, estacion: lectura.estacion, km: lectura.km });
  }
  const orden = ["sin_senales", "atentos", "alerta", "emergencia"];
  const nivel = senales.reduce((n, s) => (orden.indexOf(s.nivel) > orden.indexOf(n) ? s.nivel : n), "sin_senales");
  senales.sort((a, b) => orden.indexOf(b.nivel) - orden.indexOf(a.nivel));
  return { ...estado, nivel, senales };
}

// Estado de un río con trazo en el tramo de la persona: la estación más cercana (lecturaParaOrigen)
// y los avisos hidrológicos de su tramo (avisosHidroCerca), con estadoZona y acotarLejana. `r` es un
// candidato de riosTrazados. Con la simulación de desarrollo manda la estación simulada.
//   -> { lectura (o null), estado (estadoZona), otros (avisos de otros tramos), rio (con
//        estacion_ana = la estación elegida),
//        pendientes (avisos sin ubicar mientras llega la tabla de estaciones) }
export function estadoLocalTrazado(r, origen = null, { estaciones = null, ahora = new Date(), estacionesEstado = "listo", ventanaH = LECTURA_VIGENTE_H } = {}) {
  const lecturas = r?.lecturas ?? [];
  const lectura = r?.simulado ? r.est?.peor ?? null : origen ? lecturaParaOrigen(lecturas, origen) : r?.est?.peor ?? null;
  const { locales, otros, pendientes, proximos } = avisosHidroCerca(r?.avisos_hidro ?? [], origen, {
    estaciones,
    lecturas,
    kmRio: r?.rio?.km ?? null,
    ahora,
    estacionesEstado,
  });
  const ubicados = locales.filter((h) => !h.sinUbicar);
  // los que vienen van también: estadoZona no los enciende, los menciona con desde cuándo (hidro_proximo)
  const estado0 = estadoZona({
    caudal: lectura,
    senal: { avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro: [...ubicados, ...proximos] },
    ahora: new Date(ahora),
    ventanaH,
  });
  const estado = conAvisosSinUbicar(r?.simulado ? estado0 : acotarLejana(estado0, lectura), locales.filter((h) => h.sinUbicar));
  return { lectura, estado, otros, pendientes, rio: { ...r.rio, estacion_ana: lectura?.estacion ?? r.rio.estacion_ana } };
}

// ---------------------------------------------------------------------------
// Avisos de lluvia de SENAMHI en el punto (no en todo el departamento)
// ---------------------------------------------------------------------------

const NIVEL_DE_AVISO = { 2: "aviso", 3: "alerta", 4: "emergencia" };
const COLOR_AVISO = { aviso: "amarillo", alerta: "naranja", emergencia: "rojo" };

// Las áreas de aviso_vigente que cuentan AHORA (contrato 5, como alerta_actual con alerta.desde): de
// lluvia, ya empezadas y sin terminar. Las de los días que vienen del mismo aviso (el 522 traía su mapa
// rojo solo para el domingo) no suben el punto antes de su inicio: las dice la previsión (proximaZona).
export function avisosQueCuentan(avisos = [], ahora = new Date()) {
  const t = new Date(ahora).getTime();
  return (avisos ?? []).filter(
    (a) => a?.tema === "lluvia" && a.geojson && NIVEL_DE_AVISO[a.nivel] && a.fin && Date.parse(a.fin) > t && !(a.inicio && Date.parse(a.inicio) > t)
  );
}

// Nivel del aviso de lluvia de SENAMHI en el punto: el más alto de las áreas que lo contienen
// (lib/geo.js dentroDe). Antes valía el del departamento entero: un aviso naranja para una
// provincia de Arequipa ponía en ALERTA a la ciudad, que quedaba fuera del polígono.
//   -> { nivel: "aviso"|"alerta"|"emergencia"|null (ningún área lo cubre), areas } o null si no se
//      puede saber (sin origen o sin los polígonos)
export function nivelAvisoPunto(avisos, origen, ahora = new Date()) {
  if (!origen || !Array.isArray(avisos)) return null;
  const areas = avisosQueCuentan(avisos, ahora);
  return { nivel: nivelEnAreas(areas, origen), areas };
}

// El nivel más alto de las áreas que contienen el punto, o null.
function nivelEnAreas(areas, origen) {
  let nivel = null;
  for (const a of areas ?? []) if (dentroDe(origen[1], origen[0], a.geojson)) nivel = nivel ? mayor(nivel, NIVEL_DE_AVISO[a.nivel]) : NIVEL_DE_AVISO[a.nivel];
  return nivel;
}

// Las áreas de aviso_vigente de lluvia que todavía no empiezan, hasta DIAS_PREVISION días (las de los
// días que vienen de un aviso).
export function areasPorVenir(avisos = [], ahora = new Date()) {
  const t = new Date(ahora).getTime();
  return (avisos ?? []).filter((a) => {
    const ini = a?.inicio ? Date.parse(a.inicio) : NaN;
    return a?.tema === "lluvia" && a.geojson && NIVEL_DE_AVISO[a.nivel] && ini > t && ini <= t + DIAS_PREVISION * 86_400_000;
  });
}

// Los departamentos de un área de aviso_vigente (lista o texto "Cajamarca, Piura").
const deptosDeArea = (a) => (Array.isArray(a?.departamentos) ? a.departamentos : String(a?.departamentos ?? "").split(","));

// La línea de los días que vienen (una sola y tranquila): lo que SENAMHI prevé para el departamento y
// que subiría el nivel de la tarjeta (`nivel`), con la frase del titular y del push (lib/nivel.js
// previsionDe: "SENAMHI prevé lluvias de nivel rojo el domingo 20 en parte de Cajamarca"). De dónde
// sale, en orden: las filas de alerta que todavía no empiezan (`proximas` o p.proximas: lib/queries.js
// getAlertasProximas), comparadas con el nivel de la TARJETA (p.prevision, que usePanorama compara con
// el del departamento, queda de respaldo), la previsión del titular del servidor (titular_zona
// insumos.prevision) y, si nada de eso llega (un worker de antes de alerta.desde), las áreas de
// aviso_vigente de los días que vienen: dentro de una, el nivel en el punto ("en tu ubicación" o "en
// la ciudad"); fuera, el del departamento "en parte de".
//   -> { texto, nivel, dia, fuente: "alertas"|"panorama"|"titular"|"avisos" } o null
export function proximaZona({
  p = null,
  proximas = null,
  titularBd = null,
  avisos = null,
  origen = null,
  depto = null,
  nivel = "normal",
  porGps = false,
  ciudad = null,
  ahora = new Date(),
} = {}) {
  const t = new Date(ahora).getTime();
  const hoy = fechaPeru(new Date(t));
  const sube = (n) => rango(n) > rango(nivel === "sin_dato" ? "normal" : nivel);
  const filas = Array.isArray(proximas) ? proximas : Array.isArray(p?.proximas) ? p.proximas : null;
  if (filas?.length) {
    const g = depto ? previsionDe(filas, depto, nivel === "sin_dato" ? "normal" : nivel, t) : null;
    return g ? { texto: g.texto, nivel: g.nivel, dia: g.dia, fuente: "alertas" } : null;
  }
  const desdeP = p?.prevision ?? null;
  if (desdeP?.texto && sube(desdeP.nivel)) return { texto: desdeP.texto, nivel: desdeP.nivel, dia: desdeP.dia ?? null, fuente: "panorama" };
  const ins = titularBd?.insumos?.prevision;
  if (ins?.texto && sube(ins.nivel) && mismoDepto(titularBd.departamento ?? depto, depto) && !(ins.dia && ins.dia < hoy))
    return { texto: ins.texto, nivel: ins.nivel, dia: ins.dia ?? null, fuente: "titular" };
  if (!depto) return null;
  const grupos = new Map();
  for (const a of areasPorVenir(avisos, t)) {
    if (!deptosDeArea(a).some((d) => mismoDepto(d, depto))) continue;
    const dia = fechaPeru(new Date(Date.parse(a.inicio)));
    const k = `${a.tipo}|${a.anio}|${a.numero}|${dia}`;
    const g = grupos.get(k) ?? { dia, desde: Date.parse(a.inicio), oficial: NIVEL_DE_AVISO[a.nivel], areas: [] };
    g.oficial = mayor(g.oficial, NIVEL_DE_AVISO[a.nivel]);
    g.desde = Math.min(g.desde, Date.parse(a.inicio));
    g.areas.push(a);
    grupos.set(k, g);
  }
  let mejor = null;
  for (const g of grupos.values()) {
    const dentro = origen ? nivelEnAreas(g.areas, origen) : null;
    const n = dentro ?? g.oficial;
    if (!sube(n)) continue;
    if (!mejor || rango(n) > rango(mejor.nivel) || (n === mejor.nivel && g.desde < mejor.desde)) mejor = { ...g, nivel: n, dentro };
  }
  if (!mejor) return null;
  const lugar = porGps ? "tu ubicación" : ciudad || depto;
  const resto = mejor.dentro && rango(mejor.oficial) > rango(mejor.dentro) ? ` (${COLOR_AVISO[mejor.oficial]} en otra parte de ${depto})` : "";
  const texto = mejor.dentro
    ? `SENAMHI prevé lluvias de nivel ${COLOR_AVISO[mejor.nivel]} el ${textoDia(mejor.dia)} en ${lugar}${resto}`
    : `SENAMHI prevé lluvias de nivel ${COLOR_AVISO[mejor.nivel]} el ${textoDia(mejor.dia)} en parte de ${depto}`;
  return { texto, nivel: mejor.nivel, dia: mejor.dia, fuente: "avisos" };
}

// Metros desde el punto al área más cercana de ese nivel o más (para "a 3,2 km hay aviso naranja");
// null si no hay.
function metrosAlAviso(areas, origen, nivel) {
  let min = Infinity;
  for (const a of areas ?? []) {
    if (rango(NIVEL_DE_AVISO[a.nivel]) < rango(nivel)) continue;
    const d = distanciaAZona(origen[0], origen[1], a.geojson);
    if (d != null && d < min) min = d;
  }
  return Number.isFinite(min) ? min : null;
}

// ---------------------------------------------------------------------------
// Filas de alerta_actual en el punto (contrato 5)
// ---------------------------------------------------------------------------

// Las áreas (aviso_vigente) de una fila 'aviso' de alerta_actual: 'SENAMHI lluvia 24h' son las del
// aviso de 24 h (tipo lluvia24h); 'SENAMHI aviso 522', las del aviso 522. Una fila sin esa referencia
// (las de prueba o de un worker viejo) se compara con todas, como antes.
export function areasDeFila(fila, areas = []) {
  const ref = String(fila?.referencia ?? "");
  if (/lluvia\s*24\s*h/i.test(ref)) return (areas ?? []).filter((a) => a.tipo === "lluvia24h");
  const m = /aviso\s+(?:n\.?\s*º?\s*)?(\d+)/i.exec(ref);
  if (m) return (areas ?? []).filter((a) => a.tipo !== "lluvia24h" && Number(a.numero) === Number(m[1]));
  return areas ?? [];
}

// El número de un aviso hidrológico por su referencia ('SENAMHI hidro N.º 1935', 'SENAMHI hidro N.º 5
// de 2025'), para no contarlo dos veces con el mismo aviso de rio_cauce_senal; null si no lo trae.
export function numeroHidro(referencia) {
  const m = /hidro\s+n\.?\s*º?\s*(\d+)/i.exec(String(referencia ?? ""));
  return m ? Number(m[1]) : null;
}

// Lo que dice el detalle de una fila 'aviso_hidro' (backend/ingesta/rios.py detalle_alerta): "SENAMHI
// emitió un aviso hidrológico naranja por crecida del río Pachitea (estación PUERTO INCA)...".
//   -> { color (el oficial: lib/nivel.js colorHidro), rio ("Río Pachitea" o null), estacion ("Puerto
//        Inca" o null), indeterminado (no dice si el río crece o baja) }
export function leerAvisoHidro(fila) {
  const est = /\(estaci[oó]n ([^)]+)\)/i.exec(String(fila?.detalle ?? ""))?.[1]?.trim() ?? null;
  const rio = rioDeHidro(fila);
  return { color: colorHidro(fila), rio: rio ? `Río ${rio}` : null, estacion: est ? nombrePropio(est) : null, indeterminado: sinSentido(fila) };
}

// Dónde queda la estación de una fila 'caudal' o 'aviso_hidro': su lat/lon (el worker la escribe) o,
// para una de ANA sin punto, la de caudal_actual (estacionDeAlerta). -> { lat, lon, estacion, rio } o null
function dondeFila(fila, caudales = []) {
  const ref = /^(.*?)\s*\(([^()]+)\)\s*$/.exec(String(fila?.referencia ?? ""));
  if (fila?.lat != null && fila?.lon != null && Number.isFinite(Number(fila.lat)) && Number.isFinite(Number(fila.lon))) {
    if (fila.tipo === "aviso_hidro") {
      const h = leerAvisoHidro(fila);
      return { lat: Number(fila.lat), lon: Number(fila.lon), estacion: h.estacion, rio: h.rio };
    }
    const nombre = ref ? nombreRioAna(ref[2]) : "";
    return { lat: Number(fila.lat), lon: Number(fila.lon), estacion: ref ? ref[1] : fila.referencia ?? null, rio: nombre ? `Río ${nombre}` : null };
  }
  if (fila?.tipo !== "caudal") return null;
  const c = estacionDeAlerta(fila, caudales);
  if (!c) return null;
  const nombre = nombreRioAna(c.rio);
  return { lat: c.lat, lon: c.lon, estacion: c.estacion, rio: nombre ? `${textoRio(c).que} ${nombre}` : c.estacion };
}

// Si el punto está en la ciudad de referencia del departamento (data/cities.js: la misma de
// backend/ingesta/departamentos.py CIUDAD_REFERENCIA), a EN_CIUDAD_KM o menos de su centro.
export function puntoEnCiudad(origen, depto) {
  if (!origen || !depto) return false;
  const c = CITIES.find((x) => mismoDepto(x.depto, depto));
  return Boolean(c) && haversineKm(origen[0], origen[1], c.lat, c.lon) <= EN_CIUDAD_KM;
}

// Qué nivel pone cada fila de alerta_actual del departamento en el punto. La base es la regla efectiva
// del departamento (lib/nivel.js nivelEfectivo: la lluvia y el río muy bajo son "aviso"; con el
// contrato 5, una fila que llega solo a una parte del departamento también), corregida por el punto:
//   aviso       con sus áreas a la vista (areasDeFila, de su nivel o más): dentro de una, el nivel de
//               esa área; fuera de todas, la fila no sube el punto (ni como "aviso"), salvo la que llega
//               a la ciudad de referencia (en_capital) para quien está en esa ciudad: cuenta entera
//   caudal, aviso_hidro  con su estación ubicable: a CAUCE_LOCAL_KM o menos, su nivel; más lejos, a lo
//               más "aviso" (no es tu río). Un aviso hidrológico que ya cuenta por un río cercano (su
//               número está en `hidroDeRios`: el mismo de rio_cauce_senal o rio_senal) no se cuenta dos
//               veces
//   lo demás o sin dónde: la regla efectiva del departamento
//   Una fila de aviso cuyas áreas de su nivel todavía no empiezan (`futuras`: un worker de antes de
//   alerta.desde) no sube nada ahora: la dice la previsión (proximaZona).
//   -> [{ fila, oficial, efectivo, nivel (el del punto; null si no lo sube), como: "poligono" |
//        "ciudad" | "proximo" | "cerca" | "lejos" | "rio" | "depto", km?, estacion?, rio?, areas? }]
export function filasEnPunto(
  filas = [],
  { origen = null, areas = null, futuras = [], caudales = [], hidroDeRios = new Set(), enCiudad = false } = {}
) {
  const out = [];
  const deSuNivel = (lista, oficial) => lista.filter((a) => rango(NIVEL_DE_AVISO[a.nivel]) >= rango(oficial));
  for (const fila of filas ?? []) {
    if (!fila?.nivel) continue;
    const oficial = fila.nivel;
    const efectivo = nivelEfectivo(fila);
    const base = { fila, oficial, efectivo };
    if (fila.tipo === "aviso" && origen && Array.isArray(areas)) {
      const propias = areasDeFila(fila, areas);
      const suyas = deSuNivel(propias, oficial);
      if (suyas.length) {
        const dentro = nivelEnAreas(propias, origen);
        const ciudad = fila.en_capital === true && enCiudad && rango(oficial) > rango(dentro ?? "normal");
        out.push({ ...base, nivel: ciudad ? oficial : dentro, como: ciudad ? "ciudad" : "poligono", areas: suyas });
        continue;
      }
      // sus áreas de ese nivel empiezan más tarde (una fila de antes de alerta.desde): todavía no rige
      if (fila.referencia && deSuNivel(areasDeFila(fila, futuras), oficial).length) {
        out.push({ ...base, nivel: null, como: "proximo" });
        continue;
      }
    }
    if ((fila.tipo === "caudal" || fila.tipo === "aviso_hidro") && origen) {
      const n = fila.tipo === "aviso_hidro" ? numeroHidro(fila.referencia) : null;
      if (n != null && hidroDeRios.has(n)) {
        out.push({ ...base, nivel: null, como: "rio" });
        continue;
      }
      const donde = dondeFila(fila, caudales);
      if (donde) {
        const km = haversineKm(origen[0], origen[1], donde.lat, donde.lon);
        const lejos = km > CAUCE_LOCAL_KM;
        out.push({ ...base, nivel: lejos && esFuerte(oficial) ? "aviso" : oficial, como: lejos ? "lejos" : "cerca", km, estacion: donde.estacion, rio: donde.rio });
        continue;
      }
    }
    out.push({ ...base, nivel: efectivo, como: "depto" });
  }
  return out;
}

// Un aviso de lluvia (un grupo por aviso: { nivel (el que cuenta aquí), oficial (su color más alto),
// parcial (llega solo a una parte del departamento y no se sabe si a esta) }) en palabras para el
// titular, como backend/ingesta/titular.py _texto_avisos pero sin repetir el departamento que ya va
// delante: "aviso amarillo de SENAMHI por lluvias", "aviso rojo de SENAMHI por lluvias en parte del
// departamento" o "aviso naranja de SENAMHI por lluvias (rojo en parte del departamento)".
export function textoAvisoLluvia(a) {
  const color = COLOR_AVISO[a?.nivel] ?? "amarillo";
  if (!a?.parcial || !COLOR_AVISO[a.oficial] || rango(a.oficial) <= rango(a.nivel)) return `aviso ${color} de SENAMHI por lluvias`;
  if (a.nivel === "aviso") return `aviso ${COLOR_AVISO[a.oficial]} de SENAMHI por lluvias en parte del departamento`;
  return `aviso ${color} de SENAMHI por lluvias (${COLOR_AVISO[a.oficial]} en parte del departamento)`;
}

// Los avisos hidrológicos de usePanorama (p.hidroAqui, uno por aviso) para el titular cuando no se
// sabe dónde está la persona: { nivel (el que cuenta), color, rio ("Río Pachitea"), indeterminado }.
export const hidroDeP = (h) => ({
  referencia: h?.referencia ?? null,
  nivel: h?.nivelEfectivo ?? h?.nivel,
  color: h?.color ?? null,
  rio: h?.rio ? `Río ${h.rio}` : null,
  estacion: null,
  km: null,
  indeterminado: Boolean(h?.sinSentido),
});

// Los avisos por lluvias de usePanorama (p.avisosAqui: con el contrato 5, uno por aviso con nivel = su
// color oficial más alto y nivelEfectivo = el que cuenta; antes, { nivel }) en la forma de arriba.
export const avisoDeP = (a) => ({
  referencia: a?.referencia ?? null,
  nivel: a?.nivelEfectivo ?? a?.nivel,
  oficial: a?.nivel,
  parcial: Boolean(a?.parcial),
});

// ---------------------------------------------------------------------------
// Titular corto e instrucción
// ---------------------------------------------------------------------------

// En tipo oración, como el resto de la web: el nivel ya lo dicen el disco, el color y la etiqueta.
const PREFIJO = { alerta: "Alerta", emergencia: "Emergencia" };

// La ingesta de SIFEC no corre hace 3 h o más (p.desactualizado) y los ríos de ANA no se actualizan, salvo
// que los traiga el relevo de ANA al día (lib/salud.js relevoAlDia; también el comunitario): entonces la
// ingesta de Railway no los lee y lo que deja de llegar es la lluvia de 24 h (lo dicen sus barras y
// lib/salud.js 'lluvia24h').
export const riosDesactualizados = (p) => Boolean(p?.desactualizado) && !relevoAlDia(p?.salud);

// "desde las 18:09" / "desde ayer a las 18:09" / "desde el 1 dic" (o "" sin fecha)
const desdeTxt = (iso, ahora) => (iso ? ` ${desdeCuando(iso, fechaPeru(ahora))}` : "");
// Por qué no se actualizan los ríos de ANA con riosZona sifecDetenido (la falla no es de ANA), sin la hora: los
// teléfonos con la app SIFEC dejaron de confirmar los caudales si era el relevo comunitario (rz.sinTelefonos:
// lib/salud.js SIN_TELEFONOS, como titular.py); si no, se detuvo el relevo de ANA o la ingesta de SIFEC. Las
// mismas palabras de la nota de lib/salud.js fallasDeSalud.
const sinActualizar = (rz) => (rz?.sinTelefonos ? SIN_TELEFONOS : "SIFEC no actualiza los ríos de ANA");

// Si `texto` ya dice `frase` (una nota de lib/salud.js fallasDeSalud), tal cual o con su primera letra en
// minúscula, como va después de dos puntos ("En Cajamarca: ningún teléfono con la app SIFEC confirma..." y la nota
// "Ningún teléfono..."). `sinPunto`: sin el punto final de la nota, porque el texto puede seguir ("...desde las
// 02:00 (último dato del río: 01:00)."), como las notas de calcularZona.
export function incluyeFrase(texto, frase, { sinPunto = false } = {}) {
  const t = String(texto ?? "");
  const f = sinPunto ? String(frase ?? "").replace(/\.$/, "") : String(frase ?? "");
  return t.includes(f) || t.includes(`${f.charAt(0).toLowerCase()}${f.slice(1)}`);
}

// ANA atrasada sin que quien la lee haya anotado que no respondió (riosZona sinLector): lo que se dice en lugar
// de "ANA no envía", sin culpar a nadie (las palabras de lib/nivel.js frasesEstado y de titular.py ana_motivo)
const SIN_LECTOR = { rio: "no llegan datos nuevos de ANA", depto: "no llegan mediciones de ANA de sus ríos" };
// " en Chosica (a 41 km)" si la estación del río queda lejos de la persona
const enEstacion = (principal) => {
  const l = principal?.trazado ? principal.lectura : null;
  return l?.estacion && l.km > ESTACION_LEJOS_KM ? ` en ${l.estacion} (a ${textoKm(l.km * 1000)})` : "";
};

// Qué dice la tarjeta en una o dos líneas, por prioridad: (1) río cercano en alerta o emergencia,
// (2) alerta_actual (o el aviso del punto) en alerta o emergencia: un río de ANA sin mapa de zonas que
// pasó su nivel, riosAqui, o un aviso naranja o rojo, (3) aviso amarillo de la zona, (4) lluvia
// medida sobre la referencia, (4b) ríos muy bajos según ANA, (5) río con señales en la cuenca,
// (5b) un río del departamento en alerta lejos de aquí, (6) calma medida, (7) sin datos: sin
// medición del río, ANA caída, consulta fallida o sin cobertura; y mientras carga.
// `opciones` (todas opcionales; calcularZona las pasa):
//   origen        [lat, lon]; sin `principal`, el río principal sale de rioPrincipal(rios, origen)
//   principal     el río que manda ({ rio, estado, lectura?, trazado? }) o null
//   nivelLocal    el nivel base de la zona (nivelLocalDe(p) o el de las filas en el punto: filasEnPunto)
//   avisosAqui    los avisos que cubren la zona ([{ nivel, oficial?, parcial? }]; p.avisosAqui)
//   riosAqui      ríos de ANA de la zona en alerta (p.riosAqui sin los lejanos; telefonos si su alerta llegó
//                 desde teléfonos con la app SIFEC: lib/lenguaje.js deTelefonos)
//   hidroAqui     avisos hidrológicos de SENAMHI de la zona que cuentan enteros ([{ nivel, color, rio,
//                 estacion, km }]: filas aviso_hidro cerca del punto)
//   rioLejos      { rio, estacion, km, nivel, tipo, color, telefonos }: río de ANA (tipo caudal) o aviso
//                 hidrológico (aviso_hidro) del departamento en alerta lejos del punto
//   fuera         { nivel } aviso del departamento que no cubre el punto (no sube la zona)
//   porGps        para decir "tu ubicación" o "el centro de la ciudad"
//   ciudad        nombre de la ciudad elegida: la calma nombra el lugar del que habla (la regla del chip
//                 del mapa, Mapa.jsx lugarNivel): el departamento si su nivel es el de la tarjeta; si no,
//                 "tu ubicación" (GPS) o la ciudad
//   hayProximo    hay un aviso que todavía no rige (previsión o aviso hidrológico): la calma dice "no hay
//                 avisos de SENAMHI vigentes ahora"
//   senamhiNormal sin medición fresca de ANA, todas las estaciones de SENAMHI del departamento con lectura
//                 fresca y nivel están en normal (backend/ingesta/titular.py senamhi_sin_marca): { estacion,
//                 hora, rio } con la de tu río (senamhiDelRio) o, sin río cercano y sin ANA que cubra el
//                 departamento, { estaciones } (cuántas); la calma vale "según la hidrometría de SENAMHI"
//   sinEstacion   el río cercano sin estación de medición (trazo solo): sin otra cosa que revisar, se
//                 dice eso y no "SIFEC no vigila ríos"
//   cargando      faltan los ríos (primera carga) u otra cosa que puede cambiar el nivel (texto)
//   errorRios     no se pudo consultar los ríos de ANA; riosFallaron: ni los ríos vigilados
//   anaSinDatos   ANA no tiene mediciones recientes de los ríos de la zona; anaDesde: su última (ISO)
//   anaAtrasada   ANA no está enviando datos (lib/salud.js); anaUltima: su medición más nueva del país
//   anaLarga      corte largo de ANA (lib/salud.js anaEnCorteLargo): sin medición, "No sabemos cómo están los
//                 ríos de X: los caudales de ANA no llegan a SIFEC desde el 19 dic." con la fecha del país
//                 (titular.py _falta_larga), sin decir de quién es la falla
//   corteZona     el corte largo de la zona sola, ya decidido (calcularZona: lib/nivel.js anaLargaZona, con las
//                 estaciones del departamento), con su fecha desdeZona: el mismo titular con la fecha de la zona,
//                 también si un río con trazo medido en otro departamento hizo que la zona no quede "sin datos".
//                 Sin él (null), con anaSinDatos y anaDesde
//   ventanaH      horas que vale una lectura (LECTURA_VIGENTE_H, o LECTURA_ATRASADA_H con ANA atrasada)
//   riosZona      lo que se sabe de los ríos de ANA del departamento (riosZona, con su `frase` y
//                 `sifecDetenido`: se detuvo el relevo de ANA o la ingesta de SIFEC, la falla no es de ANA;
//                 con `sinTelefonos`, el relevo comunitario: ningún teléfono confirma los caudales de ANA)
//   sinCobertura  la calma no tiene con qué sostenerse (ni estaciones de ANA con nivel de alerta de
//                 crecida medidas ni, sin estaciones de ANA, lluvia revisada): la hidrometría de SENAMHI
//                 (senamhiNormal) sí la sostiene; un río cercano medido en otro departamento, no
//   avisosCaidos  SIFEC no pudo leer los avisos de SENAMHI (no se afirma "no hay avisos");
//                 avisosDudosos: además, una parte (el de 24 h) no se pudo leer
//   hidroCaido    no pudo leer los avisos hidrológicos
//   fuentesCaidas los avisos de SENAMHI o, con ríos en la zona, los hidrológicos no se pudieron leer: nunca
//                 hay calma (la app: Semaforo.nivelZona); textosCaidos dicen qué (lib/salud.js)
//   enLinea       false sin red: la etiqueta de una falla dice "Sin conexión"
//   ahora         Date (pruebas)
// Devuelve { nivel, etiqueta, texto, origen: "rio"|"rio_lejos"|"aviso"|"lluvia"|"bajo"|"calma"|
// "sin_medicion"|"sin_cobertura"|"fuente_caida"|"cargando"|"error", rio (el principal, si lo hay), senal
// (la señal del río que lo explica: "hidro", "ana"...), instruccion (solo alerta/emergencia) y diceDato si el
// texto de un río en alerta o emergencia ya dice de cuándo es su dato ("Último dato de ANA...; puede haber
// cambiado.": la medición vieja, ANA atrasada o su lector con una falla) }.
// "fuente_caida" es una falla del servidor de SIFEC (un lector de SENAMHI): sin "Reintentar".
export function titularCorto(p, rios = [], depto = "tu zona", opciones = {}) {
  const {
    origen = null,
    principal = rioPrincipal(rios, origen),
    nivelLocal = nivelLocalDe(p),
    avisosAqui: avisos0 = (p?.avisosAqui ?? []).map(avisoDeP),
    riosAqui = p?.riosAqui?.map((r) => ({ ...r, nivel: r.nivelEfectivo ?? r.nivel })),
    hidroAqui = (p?.hidroAqui ?? []).map(hidroDeP),
    rioLejos = null,
    fuera = null,
    porGps = false,
    ciudad = null,
    hayProximo = false,
    senamhiNormal = null,
    sinEstacion = null,
    cargando = false,
    errorRios = false,
    riosFallaron = false,
    anaSinDatos = false,
    anaDesde = null,
    anaAtrasada = false,
    anaUltima = null,
    anaLarga = false,
    corteZona = null,
    desdeZona = null,
    ventanaH = LECTURA_VIGENTE_H,
    riosZona: rz = null,
    sinCobertura = false,
    avisosCaidos = false,
    avisosDudosos = avisosCaidos,
    hidroCaido = false,
    fuentesCaidas = false,
    textosCaidos = [],
    enLinea = true,
    ahora = new Date(),
  } = opciones;
  const hoy = fechaPeru(ahora);
  const avisos = avisos0 ?? [];
  const nivelRio = principal ? DE_ZONA[principal.estado?.nivel] ?? "normal" : "normal";
  const base = { rio: principal, instruccion: null };
  // la ingesta de SIFEC detenida: con el relevo de ANA al día los ríos sí se actualizan (riosDesactualizados),
  // pero con el worker entero detenido (lib/salud.js 'sifec') tampoco se actualizan los avisos de SENAMHI
  const atrasado = riosDesactualizados(p) || (p?.fallasFuentes ?? []).some((f) => f?.codigo === "sifec");
  const sufijo = atrasado ? " Puede haber cambiado." : "";
  const medicion = medicionDe(principal, ahora, ventanaH);
  const etiquetaFallo = enLinea === false ? ETIQUETA_SIN_RED : ETIQUETA_FALLO;

  // sin datos de alerta_actual (o sin los ríos o los avisos todavía) y sin un río con el que afirmar
  // algo; `cargando` puede traer qué se consulta ("Consultando los avisos de SENAMHI…"). Lo que ya se
  // sabe por otra vía no se esconde: el aviso de SENAMHI que cubre el punto (sus polígonos llegaron)
  // se dice aunque alerta_actual falle o no haya llegado.
  const alertasError = p?.alertas == null && (Boolean(p?.errores?.alertas) || /^No se pudo/.test(p?.local ?? ""));
  const sinAlertas = p?.alertas == null && rango(nivelLocal) < rango("aviso");
  if ((sinAlertas || cargando) && !esFuerte(nivelRio)) {
    const error = sinAlertas && alertasError;
    return {
      ...base,
      nivel: "sin_dato",
      etiqueta: error ? etiquetaFallo : ETIQUETA_CARGANDO,
      texto: error
        ? "No se pudo consultar las alertas. Revisa tu conexión."
        : sinAlertas
          ? "Consultando las alertas…"
          : typeof cargando === "string"
            ? cargando
            : "Consultando los ríos de ANA…",
      origen: error ? "error" : "cargando",
    };
  }

  // 1. río cercano en alerta o emergencia (ANA o aviso hidrológico de SENAMHI)
  if (esFuerte(nivelRio)) {
    const s = principal.estado.senales[0];
    const n = elRio(principal.rio);
    const hidro = s?.clave === "hidro";
    const donde = hidro ? principal.estado.avisoHidro?.donde : null;
    const enDonde = donde?.nombre ? ` en ${donde.nombre}${donde.km > ESTACION_LEJOS_KM ? ` (a ${textoKm(donde.km * 1000)})` : ""}` : "";
    const que = hidro
      ? `aviso hidrológico ${s.color ?? COLOR_AVISO[nivelRio]} de SENAMHI para ${n}${enDonde}`
      : `${n} pasó su nivel de ${nivelRio === "emergencia" ? "emergencia" : "alerta"}${enEstacion(principal)}`;
    // la hora del dato de ANA: la de la lectura o, si no se sabe, la medición más nueva de la zona
    // (nunca la del latido del worker, que corre aunque ANA no responda)
    const horaDato = hidro ? null : medicion.iso ?? s?.desde ?? p?.frescura?.anaDepto?.ultima ?? p?.frescura?.ana?.ultima ?? null;
    // una medición vieja (estadoZona la marca `vieja`) sigue avisando, pero se dice de cuándo es: una sola vez,
    // en "Último dato de ANA..." (no también entre paréntesis ni en la nota del río sin medición reciente:
    // `diceDato`, calcularZona)
    const caido = Boolean(horaDato) && (Boolean(s?.vieja) || anaAtrasada || (p?.fallasFuentes ?? []).some((f) => f.codigo === "ana" || f.codigo === "relevo"));
    // "(ANA, 10:00)" o, si la lectura la mandaron teléfonos con la app SIFEC (la señal de estadoZona lo
    // marca), "(ANA, desde teléfonos con la app SIFEC, 10:00)": nunca "(ANA)" a secas
    const fuente = hidro ? "" : ` (${fuenteLectura(s)}${horaDato && !caido ? `, ${horaPeru(horaDato, hoy)}` : ""})`;
    return {
      ...base,
      nivel: nivelRio,
      etiqueta: ETIQUETA_NIVEL[nivelRio],
      texto: `${PREFIJO[nivelRio]}: ${que}${fuente}.${caido ? ` Último dato de ANA ${deCuando(horaDato, hoy)}; puede haber cambiado.` : sufijo}`,
      origen: "rio",
      senal: s?.clave ?? null,
      instruccion: fraseCorta(principal.rio, principal.estado).accion,
      ...(caido ? { diceDato: true } : {}),
    };
  }

  // el aviso que explica el nivel de la zona (no el primero de la lista: en Piura el primero
  // puede ser amarillo y el nivel venir de un naranja); si ninguno coincide, el más alto
  const aviso = avisos.find((a) => a.nivel === nivelLocal) ?? [...avisos].sort((a, b) => rango(b.nivel) - rango(a.nivel))[0] ?? null;

  // 2. alerta_actual en alerta o emergencia: la causa se lee de las filas por tipo (ríos de ANA
  // que pasaron su nivel, riosAqui; un aviso hidrológico de SENAMHI cerca, hidroAqui; o un aviso
  // naranja o rojo de SENAMHI); los ríos muy bajos (nivel_bajo) nunca llegan aquí: lib/nivel.js los
  // deja en "aviso"
  if (esFuerte(nivelLocal)) {
    const crecidos = (riosAqui ?? []).filter((r) => r.nivel === nivelLocal);
    const hidros = (hidroAqui ?? []).filter((h) => h.nivel === nivelLocal);
    const porAviso = Boolean(aviso && aviso.nivel === nivelLocal);
    // sin filas por tipo (p viejo) y sin aviso que lo explique se mantiene la lectura de antes: un río
    const causa = crecidos.length || (riosAqui == null && !porAviso && !hidros.length) ? "rio" : hidros.length ? "hidro" : porAviso ? "aviso" : "otra";
    // si alguno llegó desde teléfonos con la app SIFEC, se dice (en la duda, no "(ANA)" a secas)
    const deQuien = crecidos.some(deTelefonos) ? FUENTE_TELEFONOS : "ANA";
    const queRio =
      crecidos.length > 1
        ? `${crecidos.length} ríos pasaron su nivel de ${nivelLocal} (${deQuien})`
        : `un río pasó su nivel de ${nivelLocal} (${deQuien})`;
    const h = hidros[0];
    const queHidro =
      hidros.length > 1
        ? `${hidros.length} avisos hidrológicos de SENAMHI (el más alto, ${COLOR_AVISO[nivelLocal]})`
        : h
          ? `aviso hidrológico ${h.color ?? COLOR_AVISO[nivelLocal]} de SENAMHI${h.rio ? ` para ${elRio({ nombre: h.rio })}` : ""}${h.estacion ? ` en ${h.estacion}${h.km > ESTACION_LEJOS_KM ? ` (a ${textoKm(h.km * 1000)})` : ""}` : ""}`
          : "";
    const texto =
      causa === "rio"
        ? `${PREFIJO[nivelLocal]} en ${depto}: ${queRio}.${sufijo}`
        : causa === "hidro"
          ? `${PREFIJO[nivelLocal]} en ${depto}: ${queHidro}.${sufijo}`
          : causa === "aviso"
            ? `${PREFIJO[nivelLocal]} en ${depto}: ${textoAvisoLluvia(aviso)}.${sufijo}`
            : `${PREFIJO[nivelLocal]} en ${depto}: hay una alerta oficial de nivel ${nivelLocal} vigente.${sufijo}`;
    return {
      ...base,
      nivel: nivelLocal,
      etiqueta: ETIQUETA_NIVEL[nivelLocal],
      texto,
      origen: causa === "otra" ? "aviso" : causa === "hidro" ? "rio" : causa,
      // (no es la señal del río principal: su chip de aviso hidrológico sigue si lo tiene)
      ...(causa === "hidro" ? { senal: "hidro_fila" } : {}),
      instruccion: causa === "rio" || causa === "hidro" ? ACCION_RIO[nivelLocal] : ACCION_AVISO[nivelLocal],
    };
  }

  // 3. aviso amarillo de SENAMHI que cubre la zona (o uno más alto que llega solo a una parte del
  // departamento y no se sabe si a esta: "en parte del departamento")
  if (aviso) {
    return { ...base, nivel: "aviso", etiqueta: ETIQUETA_NIVEL.aviso, texto: `Hoy en ${depto}: ${textoAvisoLluvia(aviso)}.${sufijo}`, origen: "aviso" };
  }

  // 4. lluvia medida sobre la referencia de SENAMHI (no es aviso oficial)
  const lluvia = p?.lluviaAqui ?? [];
  if (lluvia.length) {
    const k = lluvia.length;
    return {
      ...base,
      nivel: "aviso",
      etiqueta: "Atentos",
      texto: `Hoy en ${depto}: llovió más que la referencia de SENAMHI en ${k} ${k === 1 ? "estación" : "estaciones"}.${sufijo}`,
      origen: "lluvia",
    };
  }

  // 4b. ríos muy bajos según ANA (vaciante): no es una crecida; sin instrucción de orilla ni
  // teléfonos, y el botón lleva a los avisos del mapa (botonPrincipal con nivel "aviso")
  const bajos = p?.bajosAqui ?? 0;
  if (bajos > 0 && !(principal && nivelRio === "aviso")) {
    return {
      ...base,
      nivel: "aviso",
      etiqueta: bajos === 1 ? "Río muy bajo" : "Ríos muy bajos",
      texto: `En ${depto}: ${bajos === 1 ? "un río está muy bajo" : `${bajos} ríos están muy bajos`} ${p?.bajosTelefonos ? SEGUN_TELEFONOS : "según ANA"} (vaciante).${sufijo}`,
      origen: "bajo",
    };
  }

  // 5. río cercano con señales (atentos): un aviso hidrológico va primero (es oficial) y se nombra
  // con su color (si no dice si es crecida o descenso, también; si SIFEC no pudo ubicar su estación,
  // se dice); después la estación de ANA en alerta lejos de ti; lo demás son "señales en la cuenca"
  if (principal && nivelRio === "aviso") {
    const senales = principal.estado.senales ?? [];
    const s = senales.find((x) => x.clave === "hidro" && x.nivel === "atentos") ?? senales[0];
    const n = elRio(principal.rio);
    let texto;
    if (s?.clave === "hidro" && s.sinUbicar)
      texto = `Atentos en ${depto}: aviso hidrológico ${s.color ?? "amarillo"} de SENAMHI para ${n}${s.estacion ? ` en ${s.estacion}` : ""}; SIFEC no pudo ubicar su estación.`;
    else if (s?.clave === "hidro")
      texto = s.indeterminado
        ? `Atentos en ${depto}: SENAMHI emitió un aviso hidrológico ${s.color} para ${n}; no indica si es crecida o descenso.`
        : `Atentos en ${depto}: aviso hidrológico ${s.color ?? "amarillo"} de SENAMHI para ${n}.`;
    else if (s?.clave === "ana" && s.lejos)
      texto = `Atentos en ${depto}: ${n} está en ${s.nivelReal} en ${s.estacion} (a ${textoKm(s.km * 1000)}), ${deTelefonos(s) ? SEGUN_TELEFONOS : "según ANA"}.`;
    else texto = `Atentos en ${depto}: hay señales en la cuenca ${delRio(principal.rio)}.`;
    return { ...base, nivel: "aviso", etiqueta: ETIQUETA_NIVEL.aviso, texto: `${texto}${sufijo}`, origen: "rio", senal: s?.clave ?? null };
  }
  // 5b. un río de ANA del departamento en alerta o emergencia, pero lejos de aquí (su estación a más
  // de RADIO_LOCAL_KM: alerta_actual no trae dónde queda y antes ponía en ALERTA a todo Ucayali)
  // Lo mismo con un aviso hidrológico de SENAMHI cuya estación queda lejos (fila aviso_hidro).
  if (rioLejos) {
    const aKm = `a ${textoKm(rioLejos.km * 1000)}`;
    const texto =
      rioLejos.tipo === "aviso_hidro"
        ? `Atentos en ${depto}: aviso hidrológico ${rioLejos.color ?? COLOR_AVISO[rioLejos.nivel] ?? "naranja"} de SENAMHI${rioLejos.rio ? ` para ${elRio({ nombre: rioLejos.rio })}` : ""}${rioLejos.estacion ? ` en ${rioLejos.estacion}` : ""} (${aKm}).`
        : `Atentos en ${depto}: ${elRio({ nombre: rioLejos.rio })} está en ${rioLejos.nivel} en ${rioLejos.estacion} (${aKm}), ${rioLejos.telefonos ? SEGUN_TELEFONOS : "según ANA"}.`;
    return { ...base, nivel: "aviso", etiqueta: ETIQUETA_NIVEL.aviso, texto: `${texto}${sufijo}`, origen: "rio_lejos" };
  }
  // 5c. un aviso hidrológico de SENAMHI de nivel aviso cerca (fila aviso_hidro: amarillo, o naranja o
  // rojo que no dice si el río crece o baja)
  const hidroAviso = nivelLocal === "aviso" ? (hidroAqui ?? []).find((h) => h.nivel === "aviso") : null;
  if (hidroAviso) {
    const n = hidroAviso.rio ? ` para ${elRio({ nombre: hidroAviso.rio })}` : "";
    const enEst = hidroAviso.estacion ? ` en ${hidroAviso.estacion}${hidroAviso.km > ESTACION_LEJOS_KM ? ` (a ${textoKm(hidroAviso.km * 1000)})` : ""}` : "";
    const texto = hidroAviso.indeterminado
      ? `Atentos en ${depto}: SENAMHI emitió un aviso hidrológico ${hidroAviso.color ?? "amarillo"}${n}${enEst}; no indica si es crecida o descenso.`
      : `Atentos en ${depto}: aviso hidrológico ${hidroAviso.color ?? "amarillo"} de SENAMHI${n}${enEst}.`;
    return { ...base, nivel: "aviso", etiqueta: ETIQUETA_NIVEL.aviso, texto: `${texto}${sufijo}`, origen: "rio", senal: "hidro_fila" };
  }
  if (nivelLocal === "aviso") {
    return { ...base, nivel: "aviso", etiqueta: ETIQUETA_NIVEL.aviso, texto: `Atentos en ${depto}: hay un aviso oficial vigente.${sufijo}`, origen: "aviso" };
  }

  // nivel de la calma: un río medido la sostiene; un río sin medición o ANA caída no la dan (con ANA
  // sin enviar datos, solo una lectura de las últimas 3 h: ventanaH)
  // sin medición fresca de ANA, la red hidrométrica de SENAMHI del departamento toda en normal hace sus
  // veces (senamhiNormal): con la estación de tu río o, sin río cercano, con las del departamento (tu
  // río sin medición no se da por normal). Una estación marcada nunca llega aquí (se dice en un chip) y
  // una consulta de los ríos que falló no tiene reemplazo.
  // Una estación de nivel bajo (vaciante) no dice nada de una crecida: no sostiene la calma
  const porSenamhi = Boolean(senamhiNormal) && !medicion.evaluable && !errorRios && (Boolean(senamhiNormal.estacion) || !principal);
  const medidoAqui = medicion.evaluable && !deNivelBajo(principal?.lectura);
  // el departamento sin cobertura (ANA sin mediciones en la ventana, sin estaciones de crecida medidas o
  // la consulta fallida): un río medido en otro departamento no sostiene la calma de este
  const sinBase = (anaSinDatos || errorRios || sinCobertura) && !porSenamhi;
  let nivel = nivelLocal;
  if (principal || porSenamhi) {
    if ((medidoAqui && !sinBase) || porSenamhi) nivel = mayor(nivel, "normal");
    else if (!medicion.fresca && nivel === "normal") nivel = "sin_dato";
  }
  if (nivel === "normal" && sinBase) nivel = "sin_dato";

  const sinDato = (texto, origenTxt) => ({
    ...base,
    nivel: "sin_dato",
    etiqueta: origenTxt === "error" ? etiquetaFallo : ETIQUETA_NIVEL.sin_dato,
    texto,
    origen: origenTxt,
  });

  // los ríos vigilados no se pudieron consultar: la calma de un trazo medido lejos (Chosica a 41 km)
  // no habla de tu río, que puede ser el vigilado
  if (nivel === "normal" && riosFallaron && principal?.trazado && !(principal.lectura?.km <= ESTACION_LEJOS_KM))
    return sinDato(`No se pudo consultar los ríos vigilados de ${depto}. Revisa tu conexión.`, "error");

  // un lector de SENAMHI caído (los avisos o, con ríos en la zona, los hidrológicos): un río tranquilo no
  // dice nada de los avisos que no se pudieron leer. Qué falló y lo que se sabe de los ríos, como la app
  // (Semaforo.fraseZona)
  if (nivel === "normal" && fuentesCaidas) {
    const caidos = textosCaidos.length ? textosCaidos : ["SIFEC no pudo leer los avisos de SENAMHI."];
    return sinDato([...caidos, rz?.frase].filter(Boolean).join(" "), "fuente_caida");
  }

  // 6. calma medida (del río solo se dice algo si su lectura se puede comparar con su nivel de alerta)
  if (nivel === "normal") {
    const t = principal?.estado?.t;
    const n = principal ? elRio(principal.rio) : "";
    const calma = /^el lago\b/.test(n)
      ? "en su nivel normal"
      : t && !t.bajo && t.estado === "normal"
        ? `tranquil${/^la /.test(n) ? "a" : "o"}`
        : "sin señales de crecida";
    // de tu río se dice cómo está solo con su estación de crecida medida (una de vaciante no dice nada
    // de una crecida); sin medición de ANA, lo que dice la hidrometría de SENAMHI
    const k = senamhiNormal?.estaciones ?? 0;
    const rioTxt =
      principal && (medidoAqui || principal.lectura === undefined)
        ? `${n} está ${calma}${enEstacion(principal)}`
        : porSenamhi
          ? senamhiNormal.estacion
            ? `${elRio(senamhiNormal.rio ?? principal?.rio)} está en nivel normal según la hidrometría de SENAMHI (estación ${senamhiNormal.estacion}, ${senamhiNormal.hora})`
            : `los ríos de ${depto} están en nivel normal según la hidrometría de SENAMHI (${k} ${k === 1 ? "estación" : "estaciones"})`
          : null;
    // el lugar del que habla la calma, con la regla del chip del mapa (Mapa.jsx lugarNivel): el
    // departamento si su nivel es el de la tarjeta; si no (un aviso en otra parte del departamento),
    // tu ubicación (GPS) o la ciudad elegida. Nunca "Tranquilo en Lima" con un aviso en Lima.
    const lugar = p?.nivelLocal == null || nivelLocalDe(p) === nivel ? depto : porGps ? "tu ubicación" : ciudad || depto;
    const noCubre = lugar === "tu ubicación" ? "no llega hasta aquí" : `no cubre ${porGps ? "tu ubicación" : "el centro de la ciudad"}`;
    // con un aviso que todavía no rige (la previsión de los días que vienen), "vigentes ahora"
    const ahoraTxt = hayProximo ? " vigentes ahora" : "";
    // "no hay avisos de SENAMHI" solo si se pudieron leer todos (con un aviso hidrológico en otro
    // tramo de tu río, o sin poder leer los hidrológicos, solo se habla de los de lluvia de aquí)
    const hidroOtroTramo = (principal?.otros ?? []).some((o) => nivelDeAvisoHidro(o.aviso) !== "sin_senales");
    const porLluvias = hidroCaido ? " por lluvias" : "";
    const avisosTxt = avisosDudosos
      ? ""
      : fuera
        ? ` y el aviso de SENAMHI por lluvias ${noCubre}`
        : hidroOtroTramo
          ? " y no hay avisos de SENAMHI por lluvias aquí"
          : ` y no hay avisos de SENAMHI${porLluvias}${ahoraTxt}`;
    let texto;
    if (rioTxt) texto = `Tranquilo en ${lugar}: ${rioTxt}${avisosTxt}.${sufijo}`;
    // con los avisos sin leer en la última revisión no se afirma nada de ellos (ni que no cubren)
    else if (fuera && !avisosDudosos) texto = `Tranquilo en ${lugar}: no hay alertas de ríos y el aviso de SENAMHI por lluvias ${noCubre}.${sufijo}`;
    else texto = `Tranquilo en ${lugar}: no hay alertas de ríos${avisosDudosos ? "" : ` ni avisos de SENAMHI${porLluvias}${ahoraTxt}`}.${sufijo}`;
    return { ...base, nivel: "normal", etiqueta: ETIQUETA_NIVEL.normal, texto, origen: "calma", lugar, ...(porSenamhi ? { senal: "senamhi" } : {}) };
  }

  // 7. sin datos: se dice por qué (nunca verde)
  if (errorRios) return sinDato("No se pudo consultar los ríos de ANA. Revisa tu conexión.", "error");
  // con el relevo de ANA o la ingesta de SIFEC detenidos (riosZona sifecDetenido) la falla es nuestra:
  // nunca "ANA no envía" (con el relevo comunitario, los teléfonos dejaron de confirmar: sinActualizar)
  const detenido = Boolean(rz?.sifecDetenido);
  const sifecTxt = detenido ? `${sinActualizar(rz)}${desdeTxt(rz.sifecDesde, ahora)}` : null;
  // sin que quien lee ANA haya anotado que no respondió (riosZona sinLector) no se culpa a ANA
  const sinLector = Boolean(rz?.sinLector);
  // el corte largo de ANA (más de 30 h sin lecturas en el país): una sola fecha, la del país; la de la
  // estación la dice el medidor ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.")
  const largo = anaLarga && anaAtrasada && !detenido;
  // el de la zona sola (ANA llega al resto del país y sus estaciones no publican hace más de 30 h): igual, con
  // la fecha de la zona (titular.py _falta_larga). Ya decidido por calcularZona (corteZona, desdeZona) o, sin
  // eso, con los ríos de la zona
  const decidido = typeof corteZona === "boolean";
  const largoZona = !largo && (decidido ? corteZona : anaSinDatos && deptoSinDatos(anaDesde, anaAtrasada, ahora));
  const fechaZona = decidido ? desdeZona : anaDesde;
  if (principal && !medicion.fresca) {
    const ultimoRio = principal.ultima?.iso ?? medicion.iso;
    if (largo || largoZona)
      return sinDato(`No sabemos cómo está ${elRio(principal.rio)}: ${caudalesNoLlegan(largo ? anaUltima : fechaZona, hoy)}.`, "sin_medicion");
    if (anaAtrasada) {
      // la última del río solo si no es la misma hora que ya se dice (las fechas llegan en formatos distintos)
      const desde = detenido ? rz.sifecDesde : anaUltima;
      const ultimoTxt = ultimoRio && Date.parse(ultimoRio) !== Date.parse(desde) ? ` (último dato del río: ${horaPeru(ultimoRio, hoy)})` : "";
      const anaTxt = sinLector ? SIN_LECTOR.rio : "ANA no envía datos";
      return sinDato(`Sin medición reciente de ANA ${delRio(principal.rio)}: ${sifecTxt ?? `${anaTxt}${desdeTxt(anaUltima, ahora)}`}${ultimoTxt}.`, "sin_medicion");
    }
    const desde = desdeTxt(ultimoRio, ahora);
    return sinDato(desde ? `Sin medición de ANA ${delRio(principal.rio)}${desde}.` : `Sin medición reciente de ANA ${delRio(principal.rio)}.`, "sin_medicion");
  }
  // (también si un río con trazo medido en otro departamento hizo que la zona no quede "sin datos": el Marañón
  // medido en San Regis, Loreto, no dice nada de las estaciones de Cajamarca)
  if (anaSinDatos || largoZona) {
    // con ANA al día en el resto del país, sus estaciones de aquí sin publicar hace más de 30 h: la frase de
    // titular.py _falta_larga, con la fecha de su última lectura
    if (largo || largoZona)
      return sinDato(`No sabemos cómo están los ríos de ${depto}: ${caudalesNoLlegan(largo ? anaUltima : fechaZona, hoy)}.`, "sin_medicion");
    const anaTxt = sinLector ? SIN_LECTOR.depto : "ANA no envía mediciones de sus ríos";
    return sinDato(`En ${depto}: ${sifecTxt ?? `${anaTxt}${desdeTxt(anaDesde, ahora)}`}.`, "sin_medicion");
  }
  const motivo = p?.motivoSinDato;
  if (motivo === "rios_cargando" || motivo === "cargando")
    return { ...sinDato(p?.local ?? "Consultando…", "cargando"), etiqueta: ETIQUETA_CARGANDO };
  if (rz?.estado === "pendientes") return { ...sinDato("Consultando los ríos de ANA…", "cargando"), etiqueta: ETIQUETA_CARGANDO };
  // el río tiene medición de hoy pero ANA no le fijó nivel de alerta: no es "sin ríos" ni calma
  if (principal && !medicion.evaluable) {
    const n = elRio(principal.rio);
    return sinDato(`${n.charAt(0).toUpperCase()}${n.slice(1)} no tiene un nivel de alerta de ANA con el que comparar su medición.`, "sin_cobertura");
  }
  // ANA midió en el departamento, pero nada con nivel de alerta de crecida (la app: SOLO_BAJAS y SIN_UMBRAL)
  if ((rz?.estado === "solo_bajas" || rz?.estado === "sin_umbral") && rz.frase) return sinDato(rz.frase, "sin_cobertura");
  if (motivo === "lluvia_sin_revisar")
    return sinDato(
      rz?.estado === "sin_estaciones" && rz.frase ? rz.frase : `En ${depto}: no se pudo revisar la lluvia de las estaciones de SENAMHI.`,
      "error"
    );
  if (fuera)
    return sinDato(
      `El aviso de SENAMHI por lluvias no cubre ${porGps ? "tu ubicación" : "el centro de la ciudad"}; aquí SIFEC no tiene ríos de ANA con medición que pueda revisar.`,
      "sin_cobertura"
    );
  // el río cercano es un trazo sin estación: se nombra, sin decir cómo está
  if (sinEstacion) {
    const n = elRio(sinEstacion);
    return sinDato(`${n.charAt(0).toUpperCase()}${n.slice(1)} ${NO_TIENE_ESTACION} de ANA ni de SENAMHI: SIFEC no puede decir cómo está.`, "sin_cobertura");
  }
  return sinDato(`En ${depto}, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar.`, "sin_cobertura");
}

// Texto del botón principal según el nivel y si hay ríos vigilados con mapa de zonas.
//   -> { texto, accion: "zona"|"pasar"|"acudir"|"avisos" }
export function botonPrincipal(nivel, { hayRios = true, hayAcudir = true } = {}) {
  if (esFuerte(nivel)) return hayAcudir ? { texto: "A dónde acudir", accion: "acudir" } : { texto: "Ver la zona en el mapa", accion: "pasar" };
  if (!hayRios) return { texto: "Ver avisos del mapa", accion: "avisos" };
  if (nivel === "aviso") return { texto: "Ver qué puede pasar", accion: "pasar" };
  return { texto: "Ver mi zona en el mapa", accion: "zona" };
}

// Desde dónde se mide todo lo "cercano" (ríos, a dónde acudir, estaciones de lluvia, reportes):
// [lat, lon] del GPS solo mientras la zona sale del GPS (porGps); si no, el centro de la ciudad
// elegida. La última lectura del GPS sigue en userPos después de elegir otra ciudad a mano (el
// punto azul del mapa no se borra), así que userPos solo no basta: con porGps en false manda la
// ciudad, igual que las etiquetas ("desde el centro de X") y el pronóstico (lib/pronostico.js).
export function origenZona({ porGps, userPos, ciudad }) {
  if (porGps && userPos) return [userPos[0], userPos[1]];
  return ciudad && ciudad.lat != null && ciudad.lon != null ? [ciudad.lat, ciudad.lon] : null;
}

// "Tu ubicación (GPS) · ríos ANA 02:03 · lluvia SENAMHI 02:03" en partes: [{texto, mal}]
// La hora de los ríos es la de la medición más nueva de ANA (`anaUltima`), nunca la del latido del
// worker: un latido al día con ANA caída decía "ríos ANA 19:11" sobre datos de hace dos semanas. Sin
// esa medición no se pone hora (lo que falla lo dicen las notas). `anaVieja`: esa medición ya no
// vale (más vieja que la ventana, o ANA no está enviando datos). `ahora` decide si la fecha lleva año.
// `anaLarga`: en un corte largo de ANA los ríos no van (la nota del corte lo dice una vez, con la fecha
// del país: aquí iba otra, la de la estación o del departamento).
export function lineaFuentes({
  porGps,
  ciudad,
  desactualizado,
  lluviaActualizada,
  lluviaDesactualizada,
  anaUltima = null,
  anaVieja = false,
  anaLarga = false,
  ahora = new Date(),
}) {
  const hoy = fechaPeru(ahora);
  const partes = [{ texto: porGps ? "Tu ubicación (GPS)" : `Desde el centro de ${ciudad ?? "tu ciudad"}` }];
  const anaMal = Boolean(desactualizado || anaVieja);
  if (anaUltima && !anaLarga) partes.push({ texto: `ríos ANA ${anaMal ? "sin actualizar desde " : ""}${horaPeru(anaUltima, hoy)}`, mal: anaMal });
  if (lluviaActualizada)
    partes.push({ texto: `lluvia SENAMHI ${lluviaDesactualizada ? "sin actualizar desde " : ""}${horaPeru(lluviaActualizada, hoy)}`, mal: Boolean(lluviaDesactualizada) });
  return partes;
}

// Caja [[sur, oeste], [norte, este]] que encuadra a la persona y el punto del cauce más cercano
// (botón "Ver mi zona en el mapa"), con un margen del 25 % y nunca más chica que ~600 m de lado
// (si estás sobre el río, igual se ve algo de él). null sin origen o sin cauce.
export function cajaTuYRio(origen, cauce) {
  if (!origen || !cauce) return null;
  const cerca = puntoCercanoDelCauce(origen[0], origen[1], cauce);
  if (!cerca) return null;
  const minLado = 0.0027; // grados, unos 300 m a cada lado
  let [s, n] = [Math.min(origen[0], cerca[0]), Math.max(origen[0], cerca[0])];
  let [o, e] = [Math.min(origen[1], cerca[1]), Math.max(origen[1], cerca[1])];
  const mLat = Math.max((n - s) * 0.25, (minLado - (n - s)) / 2, 0);
  const mLon = Math.max((e - o) * 0.25, (minLado - (e - o)) / 2, 0);
  return [
    [s - mLat, o - mLon],
    [n + mLat, e + mLon],
  ];
}

// La fila de caudal_actual que alimenta el medidor del río principal: por nombre de estación y
// río (caudalDelRio de lib/zonaRio.js); el que llama aplica la simulación de desarrollo.
export { caudalDelRio } from "./zonaRio.js";

// Pantalla de bienvenida del GPS: si ya se mostró (localStorage "simpac.gps"; la clave conserva el
// nombre anterior del producto a propósito, así no vuelve a salir a quien ya la vio). Nunca rompe.
export const CLAVE_GPS = "simpac.gps";
export function gpsVisto(almacen) {
  try {
    return (almacen === undefined ? globalThis.localStorage : almacen)?.getItem(CLAVE_GPS) === "visto";
  } catch {
    return false;
  }
}
export function marcarGpsVisto(almacen) {
  try {
    (almacen === undefined ? globalThis.localStorage : almacen)?.setItem(CLAVE_GPS, "visto");
  } catch {
    /* ventana privada: volverá a salir, aceptable */
  }
}

// ---------------------------------------------------------------------------
// Ríos del país con trazo de ANA (vista rio_cauce_mapa, lib/cauces.js) como candidatos de la
// tarjeta: el río más cercano se elige entre los vigilados (Mashcón) y estos.
// ---------------------------------------------------------------------------

// [{ rio, estado, est, lecturas, avisos_hidro, sinLectura, trazado: true }] con la forma de los
// vigilados de useRiosVigilados: `rio` tiene id (rio_ana), nombre, departamento ("Cajamarca, La
// Libertad" si cruza varios), rio_ana, estaciones (la lista de ANA del trazo) y estacion_ana (la de
// peor estado: calcularZona la cambia por la más cercana a la persona), el cauce de ~50 m en GeoJSON
// y km; `estado` es estadoZona del río entero (nivel sin_senales|atentos|alerta|emergencia), `est`
// el estadoRio completo (el del mapa) y `lecturas` sus filas de ANA. Por defecto entran solo los ríos
// que el mapa dibuja: con lectura de ANA o aviso hidrológico vigente. Con `conSinLectura` entran
// también los que hoy no tienen lectura (sinLectura: true): con ANA caída caudal_actual queda vacía y
// la tarjeta se quedaba sin río (Lurín veía el Rímac a 28 km). El Mashcón no entra (rio_vigilado
// manda). `simular` (lib/simulacion.js simularCauce, solo desarrollo) cambia las entradas de un río
// antes de calcular su estado.
export function riosTrazados(cauces, caudales = [], senalesCauces = [], vigilados = [], { simular = null, conSinLectura = false } = {}) {
  if (!cauces?.length) return [];
  const { rios } = emparejarCauces(cauces, caudales ?? [], vigilados);
  const out = [];
  for (const { fila, lecturas } of rios) {
    const id = fila.rio_ana;
    const partes = GEOMETRIAS.get(id)?.lejos ?? partesDe(fila.cauce_lejos);
    if (!partes?.length) continue;
    const entradas0 = { rioAna: id, lecturas, avisos_hidro: avisosDe(senalesCauces, id) };
    const entradas = simular ? simular(entradas0) : entradas0;
    const est = estadoRio(entradas);
    const sinLectura = !entradas.lecturas.length;
    if (sinLectura && !est.zona.avisoHidro && !conSinLectura) continue; // el mapa tampoco lo resalta
    // un trazo sin ninguna estación de medición (ni de ANA ni de SENAMHI) ni aviso hidrológico: se
    // nombra con su distancia, pero nunca da un nivel ni una calma (el Moche en Trujillo)
    const soloTrazo = sinEstacionDeMedicion(fila) && sinLectura && !(entradas.avisos_hidro ?? []).length;
    out.push({
      rio: {
        id,
        nombre: fila.nombre,
        departamento: fila.departamento,
        rio_ana: fila.rio,
        estaciones: fila.estaciones ?? [],
        estaciones_senamhi: fila.estaciones_senamhi ?? [],
        soloTrazo,
        estacion_ana: est.peor?.estacion ?? fila.estaciones?.[0] ?? null,
        cauce: { type: "MultiLineString", coordinates: partes },
        km: fila.km,
        fuente: fila.fuente,
        trazado: true,
      },
      estado: est.zona,
      est,
      lecturas: entradas.lecturas,
      avisos_hidro: entradas.avisos_hidro ?? [],
      sinLectura,
      soloTrazo,
      simulado: Boolean(entradas.activa),
      trazado: true,
    });
  }
  return out;
}

// ---------------------------------------------------------------------------
// La red hidrométrica de SENAMHI en tu río (lib/hidroSenamhi.js)
// ---------------------------------------------------------------------------

// Las estaciones de SENAMHI del mismo río (claveRio) a RADIO_LOCAL_KM o menos del punto, con lectura
// fresca (FRESCO_SENAMHI_H) y nivel. Hacen las veces de ANA cuando ANA no tiene una medición fresca de
// tu río (backend/ingesta/titular.py _marca_senamhi): todas en normal -> el río se dice normal "según
// la hidrometría de SENAMHI", con la estación más cercana y su hora; alguna en amarillo, naranja o rojo
// -> se dice literal lo que marca («SENAMHI marca en naranja su estación Puente Taruca, del río
// Huallaga»), sin subir ni bajar el nivel: no es una alerta. Con ANA fresca, solo lo segundo (un chip).
//   -> null sin estaciones frescas cerca, o { normal: { estacion, hora, km, rio } | null, marca: {
//      texto, nivel, estacion, km } | null, estaciones (cuántas) }
export function senamhiDelRio(filas, rio, origen, ahora = new Date()) {
  if (!Array.isArray(filas) || !filas.length || !rio || !origen) return null;
  const nombre = rio.rio_ana ?? String(rio.nombre ?? "").replace(/^R[ií]o\s+/i, "");
  const cerca = estacionesDelRio(filas, nombre, origen, RADIO_LOCAL_KM)
    .map((f) => ({ f, e: estadoHidroSenamhi(f, ahora) }))
    .filter((x) => x.e.fresca && x.e.nivel);
  if (!cerca.length) return null;
  const marcan = cerca
    .filter((x) => x.e.nivel !== "normal")
    .sort((a, b) => NIVELES_SENAMHI.indexOf(b.e.nivel) - NIVELES_SENAMHI.indexOf(a.e.nivel) || a.f.km - b.f.km);
  if (marcan.length) {
    const [m] = marcan;
    const otras = marcan.length - 1;
    return {
      normal: null,
      marca: {
        texto: `${m.e.texto}${otras ? ` (y ${otras} ${otras === 1 ? "estación" : "estaciones"} más del río)` : ""}`,
        nivel: m.e.nivel,
        estacion: nombreEstacionSenamhi(m.f.estacion),
        km: m.f.km,
      },
      estaciones: cerca.length,
    };
  }
  const [x] = cerca; // la más cercana
  return {
    normal: { estacion: nombreEstacionSenamhi(x.f.estacion), hora: horaPeru(x.f.fecha_hora, fechaPeru(new Date(ahora))), km: x.f.km, rio },
    marca: null,
    estaciones: cerca.length,
  };
}

// La hidrometría de SENAMHI de un río para el tono de sus zonas en el mapa (lib/cauces.js tonoZona; la capa
// map/layers/zonasRio.js), con la regla de la calma de la tarjeta (senamhiNormal de calcularZona) y del titular
// (backend/ingesta/titular.py senamhi_sin_marca): sin una medición de ANA que valga, el río está en nivel normal
// "según la hidrometría de SENAMHI" si sus estaciones con lectura fresca (FRESCO_SENAMHI_H) y nivel están todas en
// normal y ninguna estación de su departamento (de ninguno, si el río cruza varios) marca amarillo, naranja o
// rojo. Lo que marca SENAMHI nunca sube el nivel ni da color a la zona: se dice literal.
//   delRio   filas de hidro_senamhi_actual de las estaciones del río (map/luzRio.js estacionesSenamhiDelTrazo,
//            o hidroSenamhi.js estacionesDelRio para un río vigilado)
//   deptos   filas de hidro_senamhi_actual de su departamento o departamentos
//   -> null sin estaciones del río con lectura fresca y nivel; si no, { normal, enNormal, marca }:
//      normal    { estacion (la de lectura más nueva), hora, estaciones (cuántas del río) } si vale la calma
//      enNormal  lo mismo, con las del río en normal pero una del departamento marcando (no vale la calma)
//      marca     { texto, nivel, delRio, depto }: lo que marca la más alta de las del río (delRio) o, con las del
//                río en normal, la más alta del departamento (depto: el de esa estación); null si nada marca
export function senamhiDeZona(delRio = [], deptos = [], ahora = new Date()) {
  const frescas = (delRio ?? []).filter((f) => {
    const e = estadoHidroSenamhi(f, ahora);
    return e.fresca && e.nivel;
  });
  if (!frescas.length) return null;
  const propia = marcaSenamhi(frescas, ahora);
  if (propia) return { normal: null, enNormal: null, marca: { texto: propia.texto, nivel: propia.nivel, delRio: true, depto: propia.depto } };
  const t = (f) => Date.parse(f.fecha_hora ?? "") || 0;
  const nueva = frescas.reduce((a, b) => (t(b) > t(a) ? b : a));
  const normal = { estacion: nombreEstacionSenamhi(nueva.estacion), hora: horaPeru(nueva.fecha_hora, fechaPeru(new Date(ahora))), estaciones: frescas.length };
  const delDepto = marcaSenamhi(deptos, ahora);
  if (delDepto) return { normal: null, enNormal: normal, marca: { texto: delDepto.texto, nivel: delDepto.nivel, delRio: false, depto: delDepto.depto } };
  return { normal, enNormal: null, marca: null };
}

// Lo que marca la red hidrométrica de SENAMHI en `filas` (las del departamento) con lectura fresca, como
// titular.py _marca_senamhi lo agrega a la falta de ANA: la más alta y, a igual nivel, por nombre, con
// cuántas más y en qué colores («SENAMHI marca en naranja su estación Puerto Inca, del río Pachitea (y 1
// estación más en amarillo)»). null si ninguna marca amarillo, naranja o rojo.
export function marcaSenamhiDepto(filas, ahora = new Date()) {
  return marcaSenamhi(filas, ahora)?.texto ?? null;
}

// marcaSenamhiDepto con las dos formas en que el titular del servidor nombra la estación que más marca
// (titular.py _marca_senamhi): { texto, larga ("SENAMHI marca en rojo su estación Requena, del río Ucayali"),
// corta ("SENAMHI marca en rojo el río Ucayali"; sin río, "... su estación Requena") } o null.
function marcaSenamhi(filas, ahora) {
  const marcan = (filas ?? [])
    .map((f) => ({ f, e: estadoHidroSenamhi(f, ahora) }))
    .filter((x) => x.e.fresca && x.e.nivel && x.e.nivel !== "normal")
    .sort(
      (a, b) =>
        NIVELES_SENAMHI.indexOf(b.e.nivel) - NIVELES_SENAMHI.indexOf(a.e.nivel) ||
        nombreEstacionSenamhi(a.f.estacion).localeCompare(nombreEstacionSenamhi(b.f.estacion), "es")
    );
  if (!marcan.length) return null;
  const [{ f, e }, ...otras] = marcan;
  const colores = NIVELES_SENAMHI.filter((c) => otras.some((x) => x.e.nivel === c)).join(" o ");
  const rio = String(f.rio ?? "").trim();
  const nombre = nombreEstacionSenamhi(f.estacion);
  return {
    texto: `${e.texto}${otras.length ? ` (y ${otras.length} ${otras.length === 1 ? "estación" : "estaciones"} más en ${colores})` : ""}`,
    larga: e.texto,
    corta: `SENAMHI marca en ${e.nivel} ${rio ? `el río ${rio}` : nombre ? `su estación ${nombre}` : "una estación"}`,
    nivel: e.nivel,
    depto: String(f.departamento ?? "").trim() || null,
  };
}

// Si un río del país pasa por el departamento ("Huánuco, Loreto, San Martín").
export const rioEnDepto = (rio, depto) =>
  Boolean(depto) && String(rio?.departamento ?? "").split(",").some((x) => mismoDepto(x, depto));

// El río más cercano al origen ([lat, lon]) entre los vigilados y los trazados, con sus metros al
// cauce; a igual distancia, el vigilado (va primero). Sin origen, el vigilado principal; sin
// candidatos, null.
export function rioCercano(vigilados = [], trazados = [], origen = null) {
  if (!origen) return rioPrincipal(vigilados, null);
  let mejor = null;
  for (const r of [...(vigilados ?? []), ...(trazados ?? [])]) {
    if (!r?.rio?.cauce) continue;
    const metros = metrosAlCauce(origen[0], origen[1], r.rio.cauce);
    if (metros == null) continue;
    if (!mejor || metros < mejor.metros) mejor = { ...r, metros };
  }
  return mejor;
}

// Lo que recibe App.verRio para "Ver el río en el mapa" de un río del país: encuadra a la persona y
// el tramo más cercano del cauce (cajaTuYRio), no los 1700 km del Marañón. Para un río vigilado se
// devuelve tal cual (trae centro, zoom y cauce curado). null sin río.
export function rioParaVer(rio, origen) {
  if (!rio) return null;
  if (!rio.trazado) return rio;
  const caja = cajaTuYRio(origen, rio.cauce);
  const cerca = origen ? puntoCercanoDelCauce(origen[0], origen[1], rio.cauce) : null;
  return {
    ...rio,
    centro_lat: cerca?.[0] ?? origen?.[0] ?? null,
    centro_lon: cerca?.[1] ?? origen?.[1] ?? null,
    zoom: 16,
    // cajaGeo (App.jsx) toma la caja de esta línea: las dos esquinas de "tú y el río"
    cauce: caja ? { type: "LineString", coordinates: [[caja[0][1], caja[0][0]], [caja[1][1], caja[1][0]]] } : rio.cauce,
  };
}

// ---------------------------------------------------------------------------
// Todo junto: lo que muestra la tarjeta (hooks/useZonaAhora.js)
// ---------------------------------------------------------------------------

// Lo pesado (metros a ~100 cauces): los vigilados con sus metros, los ríos con trazo a LEJOS_M o
// menos (del más cercano al más lejano) y el río más cercano de todos (rioCercano, también más allá
// de LEJOS_M). El hook lo memoriza por origen y datos.
export function candidatosZona(rios = [], trazados = [], origen = null) {
  const vigilados = (rios ?? []).filter((r) => r?.rio).map((r) => ({ ...r, metros: origen && r.rio.cauce ? metrosAlCauce(origen[0], origen[1], r.rio.cauce) : null }));
  if (!origen) return { vigilados, trazados: [], cercano: rioPrincipal(rios, null) };
  let cercano = null;
  for (const r of vigilados) if (r.metros != null && (!cercano || r.metros < cercano.metros)) cercano = r;
  const cerca = [];
  for (const r of trazados ?? []) {
    if (!r?.rio?.cauce) continue;
    const metros = metrosAlCauce(origen[0], origen[1], r.rio.cauce);
    if (metros == null) continue;
    const cand = { ...r, metros };
    if (!cercano || metros < cercano.metros) cercano = cand;
    if (metros <= LEJOS_M) cerca.push(cand);
  }
  cerca.sort((a, b) => a.metros - b.metros);
  return { vigilados, trazados: cerca, cercano };
}

// Sin río cercano, la estación de ANA suelta (sin trazo: el lago Titicaca no tiene trazo a propósito)
// a MEDIDOR_SUELTO_KM o menos, para el medidor y el titular: la más cercana con nivel de alerta o, si
// ninguna lo tiene, la más cercana (Puno ve Muelle Enafer a 0,8 km). El "río" lleva centro y zoom
// para que "Ver mi zona en el mapa" encuadre la estación (no tiene cauce).
//   -> { c, km, rio: { nombre, estacion_ana, rio_ana, centro_lat, centro_lon, zoom } } o null
export function medidorSuelto(sueltas = [], origen = null) {
  if (!origen) return null;
  const cerca = (sueltas ?? [])
    .filter((c) => c?.lat != null && c?.lon != null)
    .map((c) => ({ c, km: haversineKm(origen[0], origen[1], c.lat, c.lon) }))
    .filter((x) => x.km <= MEDIDOR_SUELTO_KM)
    .sort((a, b) => a.km - b.km);
  const mejor = cerca.find((x) => x.c.umbral_alerta != null || x.c.umbral_emergencia != null) ?? cerca[0];
  if (!mejor) return null;
  const t = textoRio(mejor.c);
  const rio = String(mejor.c.rio ?? "").replace(/^R[ií]o\s+/i, "");
  return {
    c: mejor.c,
    km: mejor.km,
    rio: { nombre: rio ? `${t.que} ${rio}` : mejor.c.estacion, estacion_ana: mejor.c.estacion, rio_ana: mejor.c.rio, centro_lat: mejor.c.lat, centro_lon: mejor.c.lon, zoom: 14 },
  };
}

// La línea del medidor cuando su río no es el del chip de distancia (el río más cercano): en Huancavelica
// el chip dice "A 150 m del río Ichu" (sin estación) y el medidor es del Mantaro, con su estación a 29 km;
// sin la línea parecía el mismo río o un error. Dice por qué es ese río, como lo eligió calcularZona (el
// río principal): el de medición más cercano; si hay otro con medición más cerca, el de nivel más alto o,
// a igual nivel, el río vigilado. Sin río con medición a 30 km o menos, la estación suelta (el lago
// Titicaca): "La medición más cercana". No cambia qué río se mide. "Medición" solo con una lectura que vale
// hoy (`fresca`, la del medidor): sin ella (el corte de ANA), "El río con estación de ANA más cercano" o "La
// estación de ANA más cercana" (y, en un río sin estación elegido por su aviso hidrológico, eso), porque el
// medidor dice debajo "sin datos desde...".
//   cercano     el río del chip ({ rio, metros }: el más cercano, con o sin estación)
//   principal   el río del medidor ({ rio, estado, metros, trazado?, suelta? })
//   candidatos  los ríos con medición a 30 km o menos entre los que se eligió (vigilados y trazados)
//   estacion, km  la estación del medidor y a cuántos km queda
//   fresca      si la lectura del medidor vale hoy (zona.medidor.fresca)
//   -> "El río con medición más cercano: el Mantaro, estación La Mejorada de ANA, a 29 km." o null (el
//      mismo río, o el chip no nombra un río a 30 km o menos: ya dice que queda lejos)
export function lineaOtroRio({ cercano, principal, candidatos = [], estacion = null, km = null, fresca = false } = {}) {
  if (!cercano?.rio || !principal?.rio || cercano.metros == null || cercano.metros > LEJOS_M) return null;
  if (!principal.suelta && principal.rio.id != null && principal.rio.id === cercano.rio.id) return null;
  const nombre = String(principal.rio.nombre ?? "");
  const cual = /^R[ií]o\s+/i.test(nombre) ? `el ${nombre.replace(/^R[ií]o\s+/i, "")}` : elRio(principal.rio);
  const lugar = (deAna) => {
    const donde = [
      estacion ? `estación ${estacion}${deAna ? " de ANA" : ""}` : null,
      km != null && Number.isFinite(km) ? `a ${textoKm(km * 1000)}` : null,
    ].filter(Boolean);
    return `${cual}${donde.length ? `, ${donde.join(", ")}` : ""}.`;
  };
  const resto = lugar(true);
  if (principal.suelta) return fresca ? `La medición más cercana: ${resto}` : `La estación de ANA más cercana: ${lugar(false)}`;
  const nivelDe = (r) => rango(DE_ZONA[r?.estado?.nivel] ?? "normal");
  const masCerca = (candidatos ?? []).filter(
    (r) => r !== principal && r?.rio?.id !== principal.rio.id && r?.metros != null && principal.metros != null && r.metros < principal.metros
  );
  if (!masCerca.length) {
    if (fresca) return `El río con medición más cercano: ${resto}`;
    const conEstacion = Boolean(estacion || principal.rio.estacion_ana || principal.rio.estaciones?.length);
    const conAviso = Boolean(principal.estado?.avisoHidro || principal.estado?.proximoHidro);
    return !conEstacion && conAviso
      ? `El río más cercano con aviso hidrológico de SENAMHI: ${lugar(true)}`
      : `El río con estación de ANA más cercano: ${lugar(false)}`;
  }
  // a igual nivel manda el vigilado (calcularZona, paso 2); con otro vigilado más cerca, solo el nivel
  if (!principal.trazado && masCerca.some((r) => nivelDe(r) === nivelDe(principal)) && masCerca.every((r) => r.trazado))
    return `El río vigilado más cercano: ${resto}`;
  return `El río cercano con el nivel más alto: ${resto}`;
}

// Chip de otra estación del mismo río (no sube la zona): un aviso hidrológico de otro tramo o, a
// RADIO_RIO_KM o menos, una estación de ANA en alerta o emergencia que no es la tuya. Uno solo, el
// más grave. -> { clave: "otra_estacion", texto, nivel, estacion } o null
function chipOtraEstacion(principal, origen) {
  if (!principal?.trazado || !origen) return null;
  const opciones = [];
  for (const o of principal.otros ?? []) {
    const nivel = DE_ZONA[nivelDeAvisoHidro(o.aviso)];
    if (!nivel || nivel === "normal") continue;
    const donde = o.nombre ? `En ${o.nombre}${o.km != null ? ` (a ${textoKm(o.km * 1000)})` : ""}` : "En otro tramo";
    const indet = o.aviso.sentido !== "crecida" ? " (no indica si es crecida o descenso)" : "";
    opciones.push({
      nivel,
      estacion: o.nombre ?? null,
      texto: `${donde} rige un aviso hidrológico ${COLOR_AVISO[NIVEL_DE_AVISO[o.aviso.nivel]] ?? ""} de SENAMHI para ${elRio(principal.rio)}${indet}`.replace(/  +/g, " "),
    });
  }
  const peor = principal.est?.peor;
  const t = peor ? textoRio(peor) : null;
  if (t && !t.bajo && esFuerte(t.estado) && peor.estacion !== principal.lectura?.estacion && peor.lat != null && peor.lon != null) {
    const k = haversineKm(origen[0], origen[1], peor.lat, peor.lon);
    if (k <= RADIO_RIO_KM)
      opciones.push({ nivel: t.estado, estacion: peor.estacion, texto: `En ${peor.estacion} (a ${textoKm(k * 1000)}) ${elRio(principal.rio)} está en ${t.estado}` });
  }
  if (!opciones.length) return null;
  const elegida = opciones.sort((a, b) => rango(b.nivel) - rango(a.nivel))[0];
  return { clave: "otra_estacion", texto: elegida.texto, nivel: elegida.nivel, estacion: elegida.estacion };
}

// Qué fuentes caídas se dicen bajo el titular: el worker detenido, ANA sin responder (o los ríos de ANA
// sin actualizar: el relevo o la ingesta detenidos), los avisos de SENAMHI y, si hay un río cercano, los
// avisos hidrológicos. Textos de p.fallasFuentes (lib/salud.js); con la forma vieja de `p`, nada. -> [texto]
// `anaLarga`: en un corte largo de ANA su falla no va aquí: la tarjeta la dice una vez, después del nivel
// (calcularZona notaAna).
const NOTA_SERVICIOS = new Set(["worker", "ingesta", "avisos"]);
const NOTA_RIOS_ANA = new Set(["ana", "relevo", "viejo"]);
export function notasZona(p, { hayRio = false, anaLarga = false } = {}) {
  const out = [];
  for (const f of p?.fallasFuentes ?? []) {
    if (!f?.texto) continue;
    if (f.servicio === "ingesta" && !NOTA_RIOS_ANA.has(f.codigo)) continue; // la lluvia de 24 h la dicen sus barras
    if (anaLarga && f.codigo === "ana") continue;
    if (NOTA_SERVICIOS.has(f.servicio) || (f.servicio === "rios" && hayRio)) out.push(f.texto);
  }
  return out;
}

// Una oración que dice que no llegan datos de ANA, con las palabras de titular.py ("ANA no responde", "ANA no
// publica datos de sus estaciones", "los caudales de ANA no llegan a SIFEC", "ríos sin datos de ANA") o de la
// web: en un corte largo la tarjeta ya lo dijo una vez y el resumen del servidor no lo repite
// (components/PanelZona.jsx).
export const CORTE_ANA =
  /caudales de ANA no llegan a SIFEC|\bANA no respond|\bANA no publica datos|\bANA no envía|no llegan (?:datos nuevos|mediciones(?: recientes)?) de ANA|sin datos de ANA/i;

// El resumen del servidor (titular_zona: su titular largo y su detalle) que va en "Qué dicen las fuentes hoy"
// (components/PanelZona.jsx), sin lo que ya está a la vista: la frase de la zona (p.local), el titular de la
// tarjeta, sus chips ("SENAMHI marca en naranja su estación Huallape, del río Chinchipe" iba en el chip y en el
// resumen), sus notas y la del corte largo de ANA; en un corte largo, tampoco la oración que lo dice con otras
// palabras (CORTE_ANA). Mientras la tarjeta carga solo se dibuja su silueta: sus chips no cuentan. "" sin
// resumen, si es el mismo titular de la tarjeta o si no le queda nada nuevo (lib/lenguaje.js resumenSinRepetir).
export function resumenServidor(zona, p) {
  const bd = zona?.resumenBd;
  const titular = zona?.titular?.texto ?? "";
  if (!bd || bd.titular === titular) return "";
  const tarjeta = zona?.titular?.origen === "cargando" ? [] : [...(zona?.chips ?? []).map((c) => c?.texto), ...(zona?.notas ?? []), zona?.notaAna];
  const yaDicho = [p?.local, titular, ...tarjeta].filter(Boolean);
  return resumenSinRepetir(bd.titular, bd.detalle, yaDicho, zona?.anaLarga ? { omitir: (o) => CORTE_ANA.test(o) } : {});
}

// El nivel del departamento sin los avisos de SENAMHI (cuando el aviso no cubre el punto): el que
// calcula usePanorama (p.nivelSinAvisos) o, con la forma vieja, el que se puede deducir: ríos de ANA
// medidos -> "normal"; ríos sin medición -> "sin_dato"; sin ríos (la lluvia no se sabe aquí) ->
// "sin_dato", nunca un verde sin medir.
export function nivelSinAvisos(p) {
  if (p?.nivelSinAvisos) return p.nivelSinAvisos;
  if ((p?.riosConDato ?? p?.riosMedidos ?? 0) > 0) return "normal";
  return "sin_dato";
}

// El nivel del departamento (p.nivelLocal) del que parte la tarjeta. Con los avisos de SENAMHI sin leer,
// lib/nivel.js ya deja el departamento en "sin_dato" (motivo "avisos_sin_leer": lo medido decía "normal",
// como titular.py): la tarjeta parte de "normal" y dice ella qué no se pudo leer y lo que sí se sabe de
// los ríos (titularCorto, origen "fuente_caida"), no "SIFEC no tiene ríos..."
export function nivelLocalDe(p) {
  return p?.motivoSinDato === "avisos_sin_leer" ? "normal" : p?.nivelLocal ?? "sin_dato";
}

// Si la consulta de una fuente cargó (array/objeto), sigue cargando (undefined) o falló.
const estadoDe = (consultas, k) => consultas?.[k] ?? "listo";

// La estación de una fila 'caudal' de alerta_actual en caudal_actual: la fila no trae lat ni lon,
// solo la referencia "Pucallpa (Ucayali)" (estación y río). -> la fila de caudal_actual con punto, o
// null si no se encuentra (o hay dos homónimas y el río no desempata).
export function estacionDeAlerta(fila, caudales = []) {
  const ref = String(fila?.referencia ?? "");
  const m = /^(.*?)\s*\(([^()]+)\)\s*$/.exec(ref);
  const estacion = claveNombre(m ? m[1] : ref);
  if (!estacion) return null;
  const mismas = (caudales ?? []).filter((c) => c?.lat != null && c?.lon != null && claveNombre(c.estacion) === estacion);
  const rio = m ? claveRio(m[2]) : null;
  return (rio ? mismas.find((c) => claveRio(c.rio) === rio) : null) ?? (mismas.length === 1 ? mismas[0] : null);
}

// Los ríos de ANA en alerta o emergencia del departamento (filas 'caudal' de alerta_actual) cuya
// estación queda a más de CAUCE_LOCAL_KM del punto: no son tu río. Una sola estación ponía en ALERTA a
// todo Ucayali ("Aléjate de la orilla" a cientos de km de Pucallpa). La misma regla que acotarLejana
// para el río principal: lejos, a lo más "atentos", con la estación y la distancia. Una fila que no
// se puede ubicar sigue contando para todo el departamento (como antes).
//   -> [{ fila, estacion, rio ("Río Ucayali"), km, nivel }]
export function alertasRioLejanas(filas = [], caudales = [], origen = null) {
  if (!origen) return [];
  const out = [];
  for (const a of filas ?? []) {
    if (a?.tipo !== "caudal" || !esFuerte(a.nivel)) continue;
    const c = estacionDeAlerta(a, caudales);
    if (!c) continue;
    const km = haversineKm(origen[0], origen[1], c.lat, c.lon);
    if (km <= CAUCE_LOCAL_KM) continue;
    const nombre = nombreRioAna(c.rio);
    out.push({ fila: a, estacion: c.estacion, rio: nombre ? `${textoRio(c).que} ${nombre}` : c.estacion, km, nivel: a.nivel });
  }
  return out;
}

// Lo que se sabe de los ríos de ANA del departamento `depto`, en el orden de la app (dominio/Semaforo.kt
// RiosZona); decide si la calma se puede afirmar y cómo se explica:
//   sin_leer        no se pudo leer caudal_actual (o los cauces o los ríos vigilados, si sin ellos no se
//                   sabe qué ríos hay): una falla de SIFEC, no de ANA
//   pendientes      todavía se están leyendo
//   cubiertos       estaciones de ANA del departamento con nivel de alerta de crecida medidas en la ventana
//   ana_sin_datos   el departamento tiene ríos con estaciones de ANA, pero ninguna midió en la ventana
//   solo_bajas      ANA midió, pero solo estaciones con nivel de alerta por río bajo (vaciante)
//   sin_umbral      ANA midió ríos del departamento, pero ninguna estación medida tiene nivel de alerta
//   sin_estaciones  el departamento no tiene ríos ni estaciones de ANA que SIFEC conozca
// Lo conocido va por grupos, como en la app: cada estación del departamento con nivel de alerta (también
// las de nivel bajo), cada río con trazo del departamento que tiene estaciones y cada río vigilado; un
// grupo está medido si tiene una lectura de las últimas `ventanaH` horas.
//   caudales, trazados (riosTrazados), vigilados ([{ rio }] de useRiosVigilados)
//   estadoCaudales  "listo" | "cargando" | "error" de caudal_actual; estadoListas, lo mismo de los cauces y
//                   los vigilados
//   cobertura, conocidos, bajas  lo que usePanorama ya contó (riosConDato, riosConocidos con el
//                   historial, riosBajas: lib/salud.js coberturaRios); sin ellos se cuenta aquí
// -> { estado, cobertura (estaciones de crecida medidas; null sin leer), conocidos, medidos, ultima (ISO
//    de la lectura más nueva de esos grupos), ventanaH }
export function riosZona({
  depto = null,
  caudales = [],
  trazados = [],
  vigilados = [],
  estadoCaudales = "listo",
  estadoListas = "listo",
  cobertura: cobertura0 = null,
  conocidos: conocidos0 = 0,
  bajas: bajas0 = null,
  ventanaH = LECTURA_VIGENTE_H,
  ahora = new Date(),
} = {}) {
  const vacio = { cobertura: null, conocidos: 0, medidos: 0, ultima: null, ventanaH };
  if (estadoCaudales === "error") return { ...vacio, estado: "sin_leer" };
  if (estadoCaudales === "cargando") return { ...vacio, estado: "pendientes" };
  const medida = (c) => c?.valor != null && estadoLectura(c, ahora, ventanaH).fresca;
  const estaciones = (caudales ?? []).filter((c) => c?.umbral_alerta != null && mismoDepto(c.departamento, depto));
  const grupos = [
    ...estaciones.map((c) => [c]),
    ...(trazados ?? []).filter((t) => t?.rio?.estaciones?.length && rioEnDepto(t.rio, depto)).map((t) => t.lecturas ?? []),
    ...(vigilados ?? []).filter((r) => r?.rio && mismoDepto(r.rio.departamento, depto)).map((r) => [caudalDelRio(r.rio, caudales ?? [])]),
  ].map((g) => g.filter((c) => c?.valor != null));
  const cobertura = cobertura0 ?? estaciones.filter((c) => !deNivelBajo(c) && medida(c)).length;
  const bajas = bajas0 ?? estaciones.filter((c) => deNivelBajo(c) && medida(c)).length;
  const medidos = Math.max(grupos.filter((g) => g.some(medida)).length, cobertura + bajas);
  const conocidos = Math.max(grupos.length, conocidos0 ?? 0, medidos);
  let ultima = null;
  for (const c of grupos.flat()) {
    const iso = momentoLectura(c);
    if (iso && (!ultima || Date.parse(iso) > Date.parse(ultima))) ultima = iso;
  }
  const r = { cobertura, conocidos, medidos, ultima, ventanaH };
  if (cobertura > 0) return { ...r, estado: "cubiertos" };
  if (conocidos > 0 && medidos === 0) return { ...r, estado: "ana_sin_datos" };
  if (bajas > 0) return { ...r, estado: "solo_bajas" };
  if (medidos > 0) return { ...r, estado: "sin_umbral" };
  if (estadoListas !== "listo") return { ...r, estado: estadoListas === "cargando" ? "pendientes" : "sin_leer" };
  return { ...r, estado: "sin_estaciones" };
}

// Lo que se sabe de los ríos de ANA de la zona en una frase que se sostiene sola, sin decir nada de los
// avisos (la app: Semaforo.fraseRios). "medida(s) en las últimas 30 horas" (rz.ventanaH: 3 con ANA sin
// enviar datos).
//   rz        riosZona(...); con rz.sifecDetenido (SIFEC no actualiza los ríos desde rz.sifecDesde: se
//             detuvo el relevo de ANA o la ingesta), la falta de mediciones se dice de SIFEC, no de ANA; con
//             rz.sinTelefonos (era el relevo comunitario), "ningún teléfono con la app SIFEC confirma los
//             caudales de ANA desde..."
//   anaDesde  la lectura más nueva de los ríos de la zona (ISO), para "ANA no envía mediciones desde..."
//   lluvia    { cuenta (sin estaciones de ANA, la lluvia revisada sostiene la calma), estaciones (las de
//             SENAMHI que se revisan; null si no se sabe cuántas), leida, cargando } o null si no se sabe
//   corte     { larga, ultima, atrasada, zona, desdeZona }: en un corte largo de ANA (lib/salud.js
//             anaEnCorteLargo; ultima: la lectura más nueva del país) o en el de la zona sola (zona, ya decidido
//             por calcularZona con las estaciones del departamento, y su fecha desdeZona; sin `zona`, con ANA
//             al día en el resto del país, atrasada: false, y la lectura más nueva de los ríos de la zona), "No
//             sabemos cómo están los ríos de X: los caudales de ANA no llegan a SIFEC desde el 19 dic."
//             (titular.py _falta_larga); sin `corte`, como antes
//   senamhi   la red hidrométrica de SENAMHI que hace las veces de ANA (titularCorto senamhiNormal): en un
//             corte largo la frase empieza por ella ("Los ríos de Loreto se revisan con la red hidrométrica
//             de SENAMHI (3 estaciones): están en nivel normal.") y ANA va después, en la nota del corte
// null sin `rz`.
export function fraseRios(rz, { depto = "tu zona", anaDesde = null, lluvia = null, corte = null, senamhi = null, ahora = new Date() } = {}) {
  const d = depto;
  const horas = `en las últimas ${rz?.ventanaH ?? LECTURA_VIGENTE_H} horas`;
  switch (rz?.estado) {
    case "cubiertos": {
      const n = rz.cobertura ?? 0;
      return n === 1
        ? `Ningún río de ANA está en alerta en ${d}: su estación con nivel de alerta, medida ${horas}, no lo pasa.`
        : `Ningún río de ANA está en alerta en ${d}: ninguna de sus ${n} estaciones con nivel de alerta, medidas ${horas}, lo pasa.`;
    }
    case "sin_leer":
      return `No se pudieron leer los ríos de ANA de ${d}: no se puede decir que los ríos estén normales.`;
    case "pendientes":
      return `Aún se están leyendo los ríos de ANA de ${d}.`;
    case "ana_sin_datos": {
      if (rz.sifecDetenido) return `En ${d}: ${sinActualizar(rz)}${desdeTxt(rz.sifecDesde, ahora)}.`;
      const largo = Boolean(corte?.larga);
      const decidido = typeof corte?.zona === "boolean";
      const desde = decidido ? corte.desdeZona : anaDesde ?? rz.ultima;
      if (corte && (largo || (decidido ? corte.zona : deptoSinDatos(desde, corte.atrasada, ahora)))) {
        if (senamhi) return fraseSenamhi(senamhi, d);
        return `No sabemos cómo están los ríos de ${d}: ${caudalesNoLlegan(largo ? corte.ultima : desde, fechaPeru(ahora))}.`;
      }
      return `En ${d}: ${rz.sinLector ? SIN_LECTOR.depto : "ANA no envía mediciones de sus ríos"}${desdeTxt(anaDesde ?? rz.ultima, ahora)}.`;
    }
    case "solo_bajas":
      // "con ellas": la hidrometría de SENAMHI toda en normal sí puede decirlo (titular.py senamhi_sin_marca)
      return `En ${d}, las estaciones de ANA medidas ${horas} solo tienen nivel de alerta por río bajo: con ellas no se puede decir que los ríos estén normales.`;
    case "sin_umbral":
      // lo medido es un río con trazo que cruza el departamento, en una estación de otro, y las del departamento
      // están en el corte largo de la zona sola (corte.zona): el corte, con su fecha (titular.py _falta_larga)
      if (corte?.zona === true) {
        if (senamhi) return fraseSenamhi(senamhi, d);
        return `No sabemos cómo están los ríos de ${d}: ${caudalesNoLlegan(corte.desdeZona, fechaPeru(ahora))}.`;
      }
      return `En ${d}, ANA no tiene estaciones con nivel de alerta medidas ${horas}: no se puede decir que los ríos estén normales.`;
    case "sin_estaciones": {
      const n = lluvia?.estaciones;
      if (lluvia?.cuenta)
        return `En ${d}, ANA no tiene estaciones de ríos con nivel de alerta; SIFEC revisa la lluvia de ${n === 1 ? "su estación" : n > 1 ? `sus ${n} estaciones` : "sus estaciones"} de SENAMHI.`;
      // (aún sin la lluvia: no es "no se pudo revisar")
      if (lluvia?.cargando) return `En ${d}, ANA no tiene estaciones de ríos con nivel de alerta; aún se está consultando la lluvia de las estaciones de SENAMHI.`;
      if (lluvia && !lluvia.leida)
        return `En ${d} no se pudo revisar la lluvia de las estaciones de SENAMHI, y ANA no tiene estaciones de ríos con nivel de alerta.`;
      return `En ${d}, SIFEC no tiene ríos con nivel de alerta ni estaciones de lluvia que pueda revisar.`;
    }
    default:
      return null;
  }
}

// ANA llega al resto del país (no atrasada) pero las estaciones del departamento no publican hace más de 30 h
// (`desde`: su lectura más nueva): titular.py lo dice como un corte largo, con esa fecha (_falta_larga;
// lib/salud.js corteLargoZona, la misma regla de lib/nivel.js y lib/vacioAlertas.js)
const deptoSinDatos = (desde, atrasada, ahora) => corteLargoZona(desde, { atrasada, ahora: new Date(ahora).getTime() });

// La red hidrométrica de SENAMHI que hace las veces de ANA (senamhiNormal de titularCorto), primero: "Los ríos
// de Loreto se revisan con la red hidrométrica de SENAMHI (3 estaciones): están en nivel normal." o, con la
// estación de tu río, "El río Mashcón se revisa con la red hidrométrica de SENAMHI (estación Jesús Túnel,
// 09:00): está en nivel normal."
function fraseSenamhi(senamhi, depto) {
  if (senamhi.estacion) {
    const n = elRio(senamhi.rio);
    return `${n.charAt(0).toUpperCase()}${n.slice(1)} se revisa con la red hidrométrica de SENAMHI (estación ${senamhi.estacion}, ${senamhi.hora}): está en nivel normal.`;
  }
  const k = senamhi.estaciones ?? 0;
  return `Los ríos de ${depto} se revisan con la red hidrométrica de SENAMHI (${k} ${k === 1 ? "estación" : "estaciones"}): están en nivel normal.`;
}

// Los textos de los lectores de SENAMHI caídos que quitan la calma (lib/salud.js fallasDeSalud, los mismos
// de las notas): el worker detenido, los avisos y, con ríos en la zona, los avisos hidrológicos. Sin
// esas filas, los de lib/salud.js textoFalla (la app: Salud.textoFalla).
function textosFuentesCaidas(p, { conRios = false, hoy = fechaPeru() } = {}) {
  const fallas = p?.fallasFuentes ?? fallasDeSalud(p?.salud, { hoy, conDia: true });
  const textos = fallas
    .filter((f) => f?.texto && (f.servicio === "worker" || (f.servicio === "avisos" && f.codigo !== "aviso24h") || (conRios && f.servicio === "rios")))
    .map((f) => f.texto);
  if (textos.length) return textos;
  return [textoFalla(p?.salud, "avisos", { hoy, conDia: true }), conRios ? textoFalla(p?.salud, "rios", { hoy, conDia: true }) : null].filter(Boolean);
}

// La tarjeta completa a partir de los datos (todo opcional; lo que no llegó se dice):
//   p, rios        usePanorama y useRiosVigilados (rios: [{ rio, estado }]; rios.cargando y rios.error)
//   trazados       riosTrazados(..., { conSinLectura: true }) o null mientras carga
//   sueltas        estaciones de ANA sin trazo (lib/cauces.js emparejarCauces().sinTrazo)
//   origen, porGps, ciudad (nombre), depto
//   zonasVigilado  rio_zona_mapa (null mientras carga); zonasCauce { rio_ana: filas } del más cercano
//   avisos         aviso_vigente (polígonos; null o undefined si no llegó: se usa el del departamento)
//   estaciones     tabla estacion de SENAMHI (para ubicar los avisos hidrológicos)
//   caudales       caudal_actual; simularCaudal(rio, fila) la simulación del vigilado (desarrollo)
//   ultimas        { "estacion|rio": fila } y { "rio:<rio>": [filas] } de lib/consultasRio.js
//   titularBd      titular_zona del departamento; consultas { caudales, cauces, senales, zonas,
//                  avisos, estaciones: "cargando"|"listo"|"error" }; ahora; cerca (candidatosZona)
//   enLinea        false sin red (la etiqueta de una falla dice "Sin conexión")
export function calcularZona(entradas = {}) {
  const {
    p = null,
    rios = [],
    trazados = null,
    sueltas = [],
    origen = null,
    porGps = false,
    ciudad = null,
    depto = null,
    zonasVigilado = null,
    zonasCauce = {},
    avisos = null,
    estaciones = null,
    caudales = [],
    simularCaudal = null,
    ultimas = {},
    titularBd = null,
    proximas = null,
    hidroSenamhi = null,
    consultas = {},
    ahora: ahora0 = new Date(),
    cerca: cerca0 = null,
    enLinea = true,
  } = entradas;
  const ahora = new Date(ahora0);
  const listaRios = Array.isArray(rios) ? rios : [];
  const cerca = cerca0 ?? candidatosZona(listaRios, trazados ?? [], origen);
  // ANA sin enviar datos: una lectura vale 3 h, no 30 (lib/salud.js anaAtrasada, solo por la hora; usePanorama
  // ya cuenta así los ríos de la zona). Sin la lectura más nueva del país (frescura.ana: todavía no llega) no
  // se sabe: ni atraso ni calma por eso
  const anaAtrasada = p?.anaAtrasada ?? (p?.frescura?.ana ? anaAtrasadaDe(p?.salud, p.frescura.ana.ultima ?? null, ahora.getTime()) : false);
  const ventanaH = anaAtrasada ? LECTURA_ATRASADA_H : LECTURA_VIGENTE_H;
  // el corte largo de ANA (más de 30 h sin lecturas en el país, y no por una falla de SIFEC: lib/salud.js
  // anaEnCorteLargo; usePanorama lo da en p.anaLarga): la tarjeta lo dice una sola vez, con la fecha del país
  const anaUltimaPais = p?.frescura?.ana?.ultima ?? null;
  const anaLarga =
    anaAtrasada &&
    (typeof p?.anaLarga === "boolean"
      ? p.anaLarga
      : anaEnCorteLargo(p?.salud, { ultimaPais: anaUltimaPais, captura: p?.frescura?.ana?.captura ?? null, atrasada: anaAtrasada, ahora: ahora.getTime() }));
  const fresca = (c) => estadoLectura(c, ahora, ventanaH).fresca;
  // la tabla de estaciones de SENAMHI ubica los avisos hidrológicos: mientras llega o si falló, un
  // aviso sin ubicar no se da por "de otro tramo" (avisosHidroCerca)
  const estacionesEstado = estadoDe(consultas, "estaciones");

  // 1. ríos cercanos con su estado en tu tramo. Un vigilado a más de 30 km no es tu río (Jaén veía el
  // Mashcón a 166 km); un trazo sin ninguna estación de ANA ni aviso no puede decir nada del agua.
  const conKm = (c) => (c && origen && c.lat != null && c.lon != null ? { ...c, km: haversineKm(origen[0], origen[1], c.lat, c.lon) } : c);
  const vigCerca = cerca.vigilados
    .filter((r) => r.metros == null || r.metros <= LEJOS_M)
    .map((r) => {
      const c0 = caudalDelRio(r.rio, caudales ?? []);
      const sim = simularCaudal ? simularCaudal(r.rio, c0) : c0;
      const lectura = conKm(sim ?? null);
      if (sim && sim !== c0) return { ...r, lectura, estado: r.estado };
      // con ANA sin enviar datos, su estado con la ventana de 3 h (useRiosVigilados lo calcula con la de
      // 30 h: una lectura de ayer no es "sin señales" de hoy)
      const estado = anaAtrasada && r.senal !== undefined ? estadoZona({ caudal: c0, senal: r.senal, ahora, ventanaH }) : r.estado;
      return { ...r, lectura, estado: acotarLejana(estado, lectura) };
    });
  const traCerca = cerca.trazados
    .map((r) => ({ ...r, ...estadoLocalTrazado(r, origen, { estaciones, ahora, estacionesEstado, ventanaH }) }))
    .filter((r) => r.lecturas?.length || r.rio?.estaciones?.length || r.estado?.avisoHidro || r.pendientes?.length || r.estado?.nivel !== "sin_senales");

  // 2. el río principal: el de nivel más alto en tu tramo (las estaciones lejanas ya vienen acotadas:
  // en Jaén el "cerca del nivel" de Sauzal, a 66 km, no le quita el lugar al Marañón medido a 14 km);
  // empatados, el vigilado y después el más cercano (con todo tranquilo queda como antes)
  let principal = null;
  for (const r of [...vigCerca, ...traCerca]) {
    if (!principal) {
      principal = r;
      continue;
    }
    const a = rango(DE_ZONA[r.estado?.nivel] ?? "normal");
    const b = rango(DE_ZONA[principal.estado?.nivel] ?? "normal");
    if (a > b) principal = r;
    else if (a === b && Boolean(r.trazado) === Boolean(principal.trazado) && r.metros != null && (principal.metros == null || r.metros < principal.metros)) principal = r;
  }
  // sin río cercano, la estación suelta a 15 km o menos (el lago Titicaca en Puno) hace de río: el
  // medidor y el titular hablan de lo mismo (un medidor en rojo bajo "Tranquilo" sería una calma falsa)
  const suelta = principal ? null : medidorSuelto(sueltas, origen);
  if (suelta) {
    const lectura = { ...suelta.c, km: suelta.km };
    principal = { rio: { ...suelta.rio, id: null, suelta: true }, estado: estadoZona({ caudal: lectura, ahora }), lectura, metros: null, suelta: true };
  }

  // 3. la última lectura conocida del río (lectura_caudal) si hoy no tiene una que valga: estación y
  // desde cuándo
  if (principal) {
    let lectura = principal.lectura;
    let ultima = null;
    const delRioRows = principal.trazado ? ultimas?.[`rio:${principal.rio.rio_ana}`] : null;
    if (!lectura && delRioRows?.length) {
      // con ANA caída: la estación más cercana según el historial (sin valor de hoy)
      const u = lecturaParaOrigen(delRioRows, origen) ?? delRioRows[0];
      ultima = u;
      principal = { ...principal, rio: { ...principal.rio, estacion_ana: u.estacion } };
      lectura = null;
    } else if (!fresca(lectura)) {
      ultima = ultimas?.[`${principal.rio.estacion_ana}|${principal.rio.rio_ana ?? ""}`] ?? (lectura?.fecha ? lectura : null);
    }
    principal = { ...principal, lectura: lectura ?? null, ultima: ultima ? { ...ultima, iso: momentoLectura(ultima), texto: textoUltimaLectura(ultima, ahora) } : null };
  }

  // 4. nivel base: el de alerta_actual del departamento corregido por el punto, fila por fila
  // (filasEnPunto, contrato 5): el aviso por lluvias con sus áreas (dentro de una, el nivel del área;
  // fuera de todas, nada; en la ciudad, el que llega a ella cuenta entero), el río de ANA y el aviso
  // hidrológico por dónde queda su estación (lejos, a lo más "aviso"; el mismo aviso que ya cuenta por
  // un río cercano, una sola vez) y lo demás con la regla efectiva del departamento (lib/nivel.js
  // nivelEfectivo). Las áreas de un aviso que cubren el punto cuentan aunque alerta_actual no haya
  // llegado o haya fallado.
  const filasAqui = (p?.alertas ?? []).filter((a) => mismoDepto(a.zona, depto));
  const punto = nivelAvisoPunto(avisos, origen, ahora);
  const hidroDeRios = new Set();
  for (const r of [...vigCerca, ...traCerca])
    for (const h of [...(r.avisos_hidro ?? []), ...(r.senal?.avisos_hidro ?? []), r.estado?.avisoHidro])
      if (h?.numero != null) hidroDeRios.add(Number(h.numero));
  const enPunto =
    origen && filasAqui.length
      ? filasEnPunto(filasAqui, {
          origen,
          areas: punto?.areas ?? null,
          futuras: areasPorVenir(avisos, ahora),
          caudales: caudales ?? [],
          hidroDeRios,
          enCiudad: puntoEnCiudad(origen, depto),
        })
      : null;
  let nivelLocal = nivelLocalDe(p);
  let avisosAqui = (p?.avisosAqui ?? []).map(avisoDeP);
  let riosAqui = p?.riosAqui?.map((r) => ({ ...r, nivel: r.nivelEfectivo ?? r.nivel }));
  let hidroAqui = (p?.hidroAqui ?? []).map(hidroDeP);
  let lejanas = [];
  let fuera = null;
  if (enPunto) {
    nivelLocal = enPunto.reduce((n, x) => (x.nivel ? mayor(n, x.nivel) : n), nivelSinAvisos(p));
    // los avisos por lluvias que cuentan aquí, uno por aviso
    const porAviso = new Map();
    for (const x of enPunto) {
      if (x.fila.tipo !== "aviso" || !x.nivel) continue;
      const k = x.fila.referencia ?? "";
      const g = porAviso.get(k) ?? { referencia: x.fila.referencia ?? null, nivel: x.nivel, oficial: x.oficial, parcial: false };
      g.nivel = mayor(g.nivel, x.nivel);
      g.oficial = mayor(g.oficial, x.oficial);
      // "en parte del departamento" solo si no se sabe dónde rige (sin sus áreas a la vista)
      g.parcial = g.parcial || (x.como === "depto" && rango(x.oficial) > rango(x.nivel));
      porAviso.set(k, g);
    }
    avisosAqui = [...porAviso.values()];
    riosAqui = enPunto
      .filter((x) => x.fila.tipo === "caudal" && x.nivel && x.como !== "lejos")
      .map((x) => ({ referencia: x.fila.referencia, nivel: x.nivel, oficial: x.oficial, ...(deTelefonos(x.fila) ? { telefonos: true } : {}) }));
    hidroAqui = enPunto
      .filter((x) => x.fila.tipo === "aviso_hidro" && x.nivel && x.como !== "lejos")
      .map((x) => {
        const h = leerAvisoHidro(x.fila);
        return { referencia: x.fila.referencia, nivel: x.nivel, color: h.color, rio: x.rio ?? h.rio, estacion: x.estacion ?? h.estacion, km: x.km ?? null, indeterminado: h.indeterminado };
      });
    lejanas = enPunto
      .filter((x) => x.como === "lejos" && esFuerte(x.oficial))
      .map((x) => ({
        fila: x.fila,
        tipo: x.fila.tipo,
        estacion: x.estacion,
        rio: x.rio ?? x.estacion,
        km: x.km,
        nivel: x.oficial,
        color: x.fila.tipo === "aviso_hidro" ? leerAvisoHidro(x.fila).color : null,
        // la alerta del río la escribió el relevo comunitario (lib/lenguaje.js deTelefonos)
        ...(x.fila.tipo === "caudal" && deTelefonos(x.fila) ? { telefonos: true } : {}),
      }));
    // el aviso del departamento que no cubre el punto (sus áreas a la vista): el chip "A 3 km rige..."
    const sinCubrir = enPunto.filter((x) => x.fila.tipo === "aviso" && x.como === "poligono" && rango(x.nivel ?? "normal") < rango(x.oficial));
    if (sinCubrir.length) {
      const nivelFuera = sinCubrir.reduce((n, x) => mayor(n, x.oficial), "aviso");
      if (rango(nivelFuera) > rango(avisosAqui.reduce((n, a) => mayor(n, a.nivel), "normal"))) {
        const areasFuera = sinCubrir.filter((x) => x.oficial === nivelFuera).flatMap((x) => x.areas ?? []);
        fuera = { nivel: nivelFuera, color: COLOR_AVISO[nivelFuera], metros: metrosAlAviso(areasFuera, origen, nivelFuera) };
      }
    }
  }
  // un área de aviso que cubre el punto sube la zona aunque su departamento no tenga la fila
  if (punto?.nivel && rango(punto.nivel) > rango(nivelLocal)) {
    nivelLocal = punto.nivel;
    avisosAqui = [...avisosAqui, { referencia: null, nivel: punto.nivel, oficial: punto.nivel, parcial: false }];
  }
  const alertasFallaron = p?.alertas == null && (Boolean(p?.errores?.alertas) || /^No se pudo/.test(p?.local ?? ""));

  // 5. ANA en la zona, en el orden de la app (riosZona): estaciones de crecida medidas, ríos conocidos sin
  // medición (ANA no envía datos), solo estaciones de nivel bajo o sin nivel de alerta, o nada que revisar.
  // Lo que usePanorama ya contó de caudal_actual (riosConDato, riosConocidos con el respaldo de
  // lectura_caudal, riosBajas) manda; con la forma vieja de `p`, se cuenta aquí. Una consulta que falló es
  // una falla de SIFEC ("No se pudo consultar los ríos de ANA"), nunca "ANA no envía".
  const estadoCaudales =
    estadoDe(consultas, "caudales") === "error"
      ? "error"
      : estadoDe(consultas, "caudales") === "cargando" || p?.motivoSinDato === "rios_cargando"
        ? "cargando"
        : "listo";
  const estadoListas =
    estadoDe(consultas, "cauces") === "error" || rios?.error
      ? "error"
      : estadoDe(consultas, "cauces") === "cargando" || rios?.cargando
        ? "cargando"
        : "listo";
  const formaNueva = p?.riosConocidos != null;
  const rz = riosZona({
    depto,
    caudales: caudales ?? [],
    trazados: trazados ?? [],
    vigilados: listaRios,
    estadoCaudales,
    estadoListas,
    cobertura: formaNueva ? p.riosConDato ?? 0 : null,
    conocidos: formaNueva ? p.riosConocidos : 0,
    bajas: p?.riosBajas ?? null,
    ventanaH,
    ahora,
  });
  const { conocidos, medidos } = rz;
  const errorRios = rz.estado === "sin_leer" || p?.motivoSinDato === "rios_error";
  const anaSinDatos = rz.estado === "ana_sin_datos";
  const anaDesde = rz.ultima ?? p?.anaDesde ?? p?.frescura?.anaDepto?.ultima ?? p?.frescura?.ana?.ultima ?? null;
  // la lluvia de SENAMHI sostiene la calma solo sin estaciones de ANA en el departamento y con caudal_actual
  // leída (la app: ZonaAhora.lluviaCuenta). usePanorama dice cuántas estaciones de lluvia revisa
  // (lluviaZona); sin eso, si su nivel sin avisos quedó en "normal"
  const lz = p?.lluviaZona ?? null;
  const lluvia = lz
    ? {
        cuenta: rz.estado === "sin_estaciones" && Boolean(lz.revisada) && lz.estaciones > 0,
        estaciones: lz.estaciones ?? null,
        leida: Boolean(lz.revisada),
        cargando: Boolean(lz.cargando),
      }
    : {
        cuenta: rz.estado === "sin_estaciones" && nivelSinAvisos(p) === "normal",
        estaciones: null,
        leida: p?.motivoSinDato !== "lluvia_sin_revisar",
        cargando: p?.motivoSinDato === "cargando",
      };
  // sin estaciones de ANA de crecida medidas ni, sin estaciones de ANA, lluvia revisada, la calma no tiene
  // con qué sostenerse (con la forma vieja de `p` vale su nivel)
  const sinCobertura = formaNueva && rz.estado !== "cubiertos" && !lluvia.cuenta;
  // los ríos no se actualizan por una falla nuestra, no de ANA: se detuvo el relevo que leía ANA (lib/salud.js
  // relevoDetenido; desde que llegó lo último de ANA al país, su captura o su lectura, como titular.py
  // ana_desde) o, sin relevo al día, la ingesta (también con el worker entero caído; desde su última vuelta).
  // Solo con ANA atrasada y si el departamento tenía datos cuando se detuvo: si ya no los tenía, es ANA. La
  // hora es la de la nota de lib/salud.js fallasDeSalud ("SIFEC no actualiza los ríos de ANA desde..."). Si el
  // que se detuvo es el relevo comunitario, cuenta igual (titular.py RELEVO_PARADO), desde su alDia (lib/salud.js
  // tsRelevo) y, si su tarea dice que faltan teléfonos (sinTelefonos: lib/salud.js faltanTelefonos), con sus
  // palabras: ningún teléfono con la app SIFEC confirma los caudales de ANA
  const llegoAna = p?.frescura?.ana?.captura ?? p?.frescura?.ana?.ultima ?? null;
  const relevoParado = relevoDetenido(p?.salud, llegoAna);
  const ingesta = p?.salud?.ingesta;
  const parada = relevoParado ? tsRelevo(p.salud) : ingesta?.viejo && !relevoAlDia(p?.salud) ? ingesta.ts ?? null : null;
  const yaSinDato = Boolean(parada && anaDesde) && Date.parse(parada) - Date.parse(anaDesde) > LECTURA_VIGENTE_H * HORA_MS;
  rz.sifecDetenido = Boolean(parada) && anaAtrasada && !yaSinDato;
  rz.sifecDesde = !rz.sifecDetenido ? null : relevoParado ? llegoAna ?? parada : parada;
  rz.sinTelefonos = rz.sifecDetenido && relevoParado && faltanTelefonos(p?.salud);
  // "ANA no envía..." solo si quien la lee (el relevo o la ingesta) anotó que ANA no respondió (lib/salud.js
  // lectorSinAna, la falla 'ana' de fallasDeSalud; titular.py _motivo_ana "ANA no responde"). Sin esa
  // anotación (sin latido, que no llegó, falló o todavía carga, o con un lector que la leyó sin fallas) no se
  // puede probar que sea de ANA: con ANA atrasada los textos no culpan a nadie, "no llegan datos nuevos de ANA",
  // como titular.py sin motivo (`sinLector` quedó del tiempo en que solo contaba que hubiera latido)
  rz.sinLector = anaAtrasada && !lectorSinAna(p?.salud);
  // el corte largo de ANA en el país (lib/salud.js anaEnCorteLargo, con la fecha del país) o el de la zona sola:
  // ANA llega al resto del país y las estaciones del departamento no publican hace más de 30 h. El de la zona lo
  // decide usePanorama con las estaciones del departamento (lib/nivel.js anaLargaZona, con su fecha anaDesde):
  // la misma regla y la misma fecha de la página Alertas (lib/vacioAlertas.js) y de titular.py _falta_larga. Un
  // río con trazo que cruza el departamento medido en una estación de otro (el Marañón en San Regis, Loreto) no
  // lo tapa ni le cambia la fecha. Con la forma vieja de `p`, con los ríos de riosZona
  const corteLargo = anaLarga && !rz.sifecDetenido;
  const zonaDeP = typeof p?.anaLargaZona === "boolean";
  const desdeZona = zonaDeP ? p.anaDesde ?? null : anaDesde;
  const corteZona = !corteLargo && !errorRios && (zonaDeP ? p.anaLargaZona : anaSinDatos && deptoSinDatos(anaDesde, anaAtrasada, ahora));
  const corte = { larga: corteLargo, ultima: anaUltimaPais, atrasada: anaAtrasada, zona: corteZona, desdeZona };
  rz.frase = fraseRios(rz, { depto: depto ?? "tu zona", anaDesde, lluvia, corte, ahora });

  // 6. fuentes de SENAMHI que no se pudieron leer (lib/salud.js): no se afirma "no hay avisos". Dudoso
  // también si una parte no se leyó (ok: false) o si no se puede confirmar que se leyeron (usePanorama
  // avisosSinConfirmar: sin latido de los avisos)
  // (p.motivoSinDato "avisos_sin_leer": lib/nivel.js lo dijo con el mismo latido)
  const avisosCaidos = lectorFalla(p?.salud, "avisos") || p?.motivoSinDato === "avisos_sin_leer";
  const avisosDudosos = avisosCaidos || p?.salud?.avisos?.ok === false || Boolean(p?.avisosSinConfirmar);
  const hidroCaido = lectorFalla(p?.salud, "rios");
  // la app (Semaforo.zona): los avisos sin leer, o los hidrológicos en un departamento con ríos, nunca dejan
  // afirmar calma; una falla menor o un latido que falta solo quitan el "no hay avisos". Con ríos: los de
  // ANA o las estaciones de la red hidrométrica de SENAMHI del departamento (titular.py con_rios); mientras
  // esa red carga o si no se pudo consultar, no se sabe si no tiene: cuenta como con ríos
  const hidroDepto = (hidroSenamhi ?? []).filter((f) => mismoDepto(f?.departamento, depto));
  const conRios = conocidos > 0 || hidroDepto.length > 0 || estadoDe(consultas, "hidroSenamhi") !== "listo";
  const fuentesCaidas = avisosCaidos || (hidroCaido && conRios);
  const textosCaidos = fuentesCaidas ? textosFuentesCaidas(p, { conRios, hoy: fechaPeru(ahora) }) : [];

  // mientras falta algo que puede cambiar el nivel: los ríos, los polígonos de los avisos que deciden
  // si el aviso del departamento cubre el punto (si no, la tarjeta pasaría de ALERTA a Aviso apenas
  // llegan) o la tabla de estaciones que ubica un aviso hidrológico de tu río. Un nivel fuerte que ya
  // se sabe no espera, salvo a lo que podría bajarlo: el aviso del departamento a sus polígonos y el
  // río en alerta a caudal_actual (para saber si su estación queda cerca).
  const cargandoRios = estadoDe(consultas, "caudales") === "cargando" || estadoDe(consultas, "cauces") === "cargando" || Boolean(rios?.cargando);
  const cargandoAvisos = estadoDe(consultas, "avisos") === "cargando" && Boolean(origen) && filasAqui.some((a) => a.tipo === "aviso");
  const hidroPendiente = traCerca.some((r) => r.pendientes?.length);
  // de dónde sale un nivel fuerte: un área que cubre el punto o una fila ya ubicada no esperan; un río
  // de ANA sin ubicar espera a caudal_actual y un aviso sin sus áreas, a los polígonos
  const fuertes = esFuerte(nivelLocal)
    ? (enPunto ?? filasAqui.map((f) => ({ fila: f, nivel: nivelEfectivo(f), como: "depto" }))).filter((x) => x.nivel === nivelLocal)
    : [];
  const fuenteFuerte = !esFuerte(nivelLocal)
    ? null
    : punto?.nivel && rango(punto.nivel) >= rango(nivelLocal)
      ? "punto"
      : fuertes.some((x) => x.fila.tipo === "caudal" && x.como === "depto")
        ? "rios"
        : fuertes.some((x) => x.fila.tipo === "aviso" && x.como === "depto")
          ? "avisos"
          : "punto";
  const fuerteListo =
    fuenteFuerte === "punto" ||
    (fuenteFuerte === "rios" && estadoDe(consultas, "caudales") !== "cargando") ||
    (fuenteFuerte === "avisos" && !cargandoAvisos);
  const cargando = fuerteListo
    ? false
    : cargandoRios
      ? "Consultando los ríos de ANA…"
      : cargandoAvisos
        ? "Consultando los avisos de SENAMHI…"
        : hidroPendiente
          ? "Consultando los avisos hidrológicos de SENAMHI…"
          : false;
  const rioLejos = lejanas.length ? [...lejanas].sort((a, b) => rango(b.nivel) - rango(a.nivel) || a.km - b.km)[0] : null;
  // lo que viene: la previsión de SENAMHI para los días que vienen (proximaZona) y el aviso hidrológico
  // de tu río que todavía no rige (estadoZona proximoHidro); con alguno, la calma dice "vigentes ahora"
  const datosProxima = { p, proximas, titularBd, avisos, origen, depto, porGps, ciudad, ahora };
  const proxima = proximaZona({ ...datosProxima, nivel: "normal" });
  const proximoHidro = principal?.estado?.proximoHidro ?? null;
  // la red hidrométrica de SENAMHI en tu río (o en el río cercano que solo tiene estaciones de SENAMHI)
  const cercano0 = cerca.cercano;
  const cercanoAqui = cercano0?.metros != null && cercano0.metros <= LEJOS_M;
  const rioSenamhi = principal && !principal.suelta ? principal.rio : cercanoAqui && !cercano0.soloTrazo ? cercano0.rio : null;
  const senamhi = senamhiDelRio(hidroSenamhi, rioSenamhi, origen, ahora);
  const anaFresca = Boolean(principal?.lectura) && fresca(principal.lectura);
  // sin medición fresca de ANA, la red hidrométrica de SENAMHI hace sus veces solo si todas las estaciones
  // del departamento con lectura fresca y nivel están en normal (backend/ingesta/titular.py
  // senamhi_sin_marca): una en amarillo, naranja o rojo en cualquier parte del departamento, o en tu río,
  // no deja decir que los ríos están bien. Tu río sin medición fresca de ANA: con su estación de SENAMHI
  // (se nombra). Sin río cercano: las del departamento, si ANA no lo cubre
  const hidroConNivel = hidroDepto.map((f) => estadoHidroSenamhi(f, ahora)).filter((e) => e.fresca && e.nivel);
  const senamhiSinMarca = hidroConNivel.length > 0 && hidroConNivel.every((e) => e.nivel === "normal") && !senamhi?.marca;
  const senamhiNormal = !senamhiSinMarca
    ? null
    : senamhi?.normal && !anaFresca
      ? senamhi.normal
      : !principal && !rioSenamhi && (anaSinDatos || sinCobertura)
        ? { estaciones: hidroConNivel.length }
        : null;
  const sinEstacion = cercanoAqui && cercano0.soloTrazo ? { rio: cercano0.rio, metros: cercano0.metros } : null;
  // con la red hidrométrica de SENAMHI en lugar de ANA (la regla de la calma de titularCorto), la frase de los
  // ríos empieza por ella (fraseRios `senamhi`)
  const evaluableP = Boolean(principal?.lectura) && estadoLectura(principal.lectura, ahora, ventanaH).evaluable;
  if (senamhiNormal && !errorRios && !evaluableP) rz.frase = fraseRios(rz, { depto: depto ?? "tu zona", anaDesde, lluvia, corte, senamhi: senamhiNormal, ahora });
  const titular0 = titularCorto(p, listaRios, depto ?? "tu zona", {
    origen,
    principal,
    nivelLocal,
    avisosAqui,
    riosAqui,
    hidroAqui,
    rioLejos,
    fuera,
    porGps,
    ciudad,
    hayProximo: Boolean(proxima || proximoHidro),
    senamhiNormal,
    sinEstacion: sinEstacion?.rio ?? null,
    cargando,
    errorRios,
    riosFallaron: Boolean(rios?.error),
    anaSinDatos,
    anaDesde,
    anaAtrasada,
    anaUltima: anaUltimaPais,
    anaLarga,
    corteZona,
    desdeZona,
    ventanaH,
    riosZona: rz,
    sinCobertura,
    avisosCaidos,
    avisosDudosos,
    hidroCaido,
    fuentesCaidas,
    textosCaidos,
    enLinea,
    ahora,
  });

  // 7. el texto interpretado de la BD (titular_zona) solo si es de este departamento, fresco, del
  // mismo nivel y no contradice lo que se calculó aquí (río del país cercano, aviso fuera del punto,
  // río en alerta lejos, fuentes caídas o un vigilado lejano)
  const bdFresco =
    Boolean(titularBd?.titular) &&
    mismoDepto(titularBd.departamento ?? depto, depto) &&
    ahora.getTime() - Date.parse(titularBd.revisado_en ?? titularBd.generado_en ?? 0) < TITULAR_FRESCO_MS;
  const textoBd = titularBd?.titular_corto || (titularBd?.titular?.length <= TITULAR_MAX ? titularBd.titular : null);
  const lejanos = cerca.vigilados.filter((r) => r.metros != null && r.metros > LEJOS_M).map((r) => claveNombre(String(r.rio.nombre ?? "").replace(/^R[ií]o /, "")));
  let titular = titular0;
  if (
    bdFresco &&
    textoBd &&
    textoBd.length <= TITULAR_MAX &&
    titularBd.nivel === titular0.nivel &&
    !esFuerte(titular0.nivel) &&
    // lo que el texto de la BD puede reemplazar: no "Consultando", un error ni "sin medición"
    ["calma", "aviso", "lluvia", "bajo", "rio", "sin_cobertura"].includes(titular0.origen) &&
    !principal?.trazado &&
    !fuera &&
    !lejanas.length &&
    !avisosDudosos &&
    !anaSinDatos &&
    !anaAtrasada &&
    !lejanos.some((n) => n && claveNombre(textoBd).includes(n))
  ) {
    titular = { ...titular0, texto: textoBd, interpretado: titularBd.origen };
  }
  const nivel = titular.nivel;

  // 8. chips: el río más cercano y su zona, otra estación del mismo río, lo que el titular no dice
  // (el aviso hidrológico de tu río detrás de un aviso de lluvia, un río en alerta lejos) y el aviso
  // de otras partes
  const cercano = cerca.cercano;
  const zonasCercano = cercano?.trazado ? zonasCauce?.[cercano.rio.id] ?? null : zonasVigilado;
  // las zonas que no se pudieron consultar ({ error: true }) no son "este río no tiene mapa"
  const zonasFallaron = Boolean(zonasCercano && !Array.isArray(zonasCercano) && zonasCercano.error);
  const zonasLista = Array.isArray(zonasCercano) ? zonasCercano : null;
  const d = cercano ? distancias(origen, cercano.rio, zonasLista ?? []) : null;
  const nivelCercano = (cercano && [...vigCerca, ...traCerca].find((r) => r.rio?.id === cercano.rio?.id)?.estado?.nivel) ?? cercano?.estado?.nivel;
  const chips = cercano ? chipsDistancia(d, cercano.rio, nivelCercano) : [];
  // un trazo sin estación (el Moche en Trujillo): "A 2 km del río Moche" y que no tiene estación de
  // medición, en vez del chip del mapa de zonas (no se dice nada de su agua)
  const sinZonas = cercano && !sinEstacion ? chipSinZonas(d, cercano.rio, zonasLista != null) : null;
  if (sinZonas) chips.push(sinZonas);
  if (sinEstacion) {
    const despues = ` ${delRio(cercano.rio)}`;
    for (const c of chips) if (c.clave === "rio" && !c.lejos) Object.assign(c, { texto: `A ${textoMetros(c.metros)}${despues}`, despues });
    const n = elRio(cercano.rio);
    chips.push({ clave: "sin_estacion", texto: `${n.charAt(0).toUpperCase()}${n.slice(1)} ${NO_TIENE_ESTACION} de ANA ni de SENAMHI`, punteado: true });
  }
  const misma = (a, b) => Boolean(a && b) && claveNombre(a) === claveNombre(b);
  const otra = chipOtraEstacion(principal, origen);
  // (si el titular ya habla de esa estación en alerta lejos, no se repite)
  if (otra && !(titular.origen === "rio_lejos" && misma(otra.estacion, rioLejos?.estacion))) chips.push(otra);
  // el aviso hidrológico de tu río cuando el titular habla de otra cosa (un aviso de lluvia, la
  // estación de ANA): un aviso oficial para tu río nunca queda escondido
  const hidroP = (principal?.estado?.senales ?? []).find((s) => s.clave === "hidro");
  if (hidroP && titular.senal !== "hidro") {
    const donde = hidroP.sinUbicar ? { nombre: hidroP.estacion, km: null } : principal.estado?.avisoHidro?.donde ?? null;
    const enDonde = donde?.nombre ? ` en ${donde.nombre}${donde.km > ESTACION_LEJOS_KM ? ` (a ${textoKm(donde.km * 1000)})` : ""}` : "";
    const extra = hidroP.sinUbicar ? "; SIFEC no pudo ubicar su estación" : hidroP.indeterminado ? " (no indica si es crecida o descenso)" : "";
    chips.push({
      clave: "hidro",
      texto: `Aviso hidrológico ${hidroP.color ?? "amarillo"} de SENAMHI para ${elRio(principal.rio)}${enDonde}${extra}`,
      nivel: DE_ZONA[hidroP.nivel] ?? "aviso",
    });
  }
  // un río de ANA del departamento en alerta lejos de aquí, si el titular no lo dice ya (ni lo dice
  // la señal lejana del río principal o el chip de otra estación)
  const yaDicho = (l) =>
    principal?.estado?.senales?.some((s) => s.clave === "ana" && s.lejos && misma(s.estacion, l.estacion)) || misma(otra?.estacion, l.estacion);
  if (rioLejos && titular.origen !== "rio_lejos" && !yaDicho(rioLejos)) {
    const n = elRio({ nombre: rioLejos.rio });
    const aKm = `a ${textoKm(rioLejos.km * 1000)}`;
    chips.push({
      clave: "rio_lejos",
      texto:
        rioLejos.tipo === "aviso_hidro"
          ? `Aviso hidrológico ${rioLejos.color ?? COLOR_AVISO[rioLejos.nivel]} de SENAMHI${rioLejos.rio ? ` para ${n}` : ""}${rioLejos.estacion ? ` en ${rioLejos.estacion}` : ""} (${aKm})`
          : `${n.charAt(0).toUpperCase()}${n.slice(1)} está en ${rioLejos.nivel} en ${rioLejos.estacion} (${aKm}), ${rioLejos.telefonos ? SEGUN_TELEFONOS : "según ANA"}`,
      nivel: "aviso",
    });
  }
  // lo que marca la red hidrométrica de SENAMHI en tu río (amarillo, naranja o rojo): literal, sin
  // subir ni bajar el nivel. Si tu río no marca nada, lo que marca en el departamento (titular.py lo agrega a
  // la falta de ANA): ni "ANA no envía mediciones" ni una calma de ANA esconden un amarillo de SENAMHI. Si
  // el titular de la BD ya la dice con el mismo color y el mismo río o estación (titular.py _con_marca, en su
  // forma larga o corta), no se repite; con otro color, o en otro río (la hidrometría cambió después), sí
  const marca = !senamhi?.marca ? marcaSenamhi(hidroDepto, ahora) : null;
  const dichoEnTitular = titular.texto.toLocaleLowerCase("es");
  const marcaDicha = Boolean(marca) && [marca.larga, marca.corta].some((t) => dichoEnTitular.includes(t.toLocaleLowerCase("es")));
  if (senamhi?.marca) chips.push({ clave: "senamhi", texto: senamhi.marca.texto });
  else if (marca && !marcaDicha) chips.push({ clave: "senamhi", texto: marca.texto });
  // el aviso hidrológico de tu río que todavía no rige: desde cuándo (no sube nada)
  const mProximo = principal?.estado?.menciones?.find((m) => m.clave === "hidro_proximo");
  if (mProximo) {
    chips.push({
      clave: "hidro_proximo",
      texto: `Aviso hidrológico ${mProximo.color} de SENAMHI para ${elRio(principal.rio)} ${mProximo.cuando}${mProximo.indeterminado ? " (no indica si es crecida o descenso)" : ""}`,
      punteado: true,
    });
  }
  let contexto = null;
  if (fuera) {
    const cercaAviso = fuera.metros != null && fuera.metros <= 20_000;
    const desdeDonde = porGps ? "de tu ubicación" : `del centro de ${ciudad ?? "la ciudad"}`;
    contexto = cercaAviso
      ? `A ${textoKm(fuera.metros)} ${desdeDonde} rige un aviso ${fuera.color} de SENAMHI por lluvias`
      : `En otras partes de ${depto} rige un aviso ${fuera.color} de SENAMHI por lluvias`;
    chips.push({ clave: "contexto", texto: contexto });
  }

  // 9. notas bajo el titular: las fuentes que no se pudieron leer y que cambian lo que la tarjeta
  // puede afirmar (con el texto de lib/salud.js fallasDeSalud, el mismo de "Qué dicen las fuentes
  // hoy"), las consultas de la tarjeta que fallaron y el río principal sin medición reciente cuando el
  // titular habla de otra cosa
  // (lo que el titular ya dice no se repite: las fuentes caídas o la ingesta de SIFEC detenida, aunque
  // el titular siga después del texto: "...desde las 02:00 (último dato del río: 01:00)."; o el relevo
  // comunitario detenido, que el titular dice tras dos puntos, en minúscula: incluyeFrase)
  // En un corte largo de ANA (corteLargo) su falla no va arriba: va una sola vez después del nivel (notaAna). El
  // de la zona sola (corteZona, arriba), igual, con la fecha de la zona (desdeZona)
  const notas = notasZona(p, { hayRio: Boolean(principal || cercano?.metros <= LEJOS_M), anaLarga: corteLargo }).filter(
    (n) => !incluyeFrase(titular.texto, n, { sinPunto: true })
  );
  if (alertasFallaron && titular.origen !== "error")
    notas.push("No se pudo consultar las demás alertas (ríos de ANA y lluvia medida). Revisa tu conexión.");
  const tieneEstacion = principal && (!principal.trazado || principal.rio?.estaciones?.length || principal.lecturas?.length);
  // (también el de un río en alerta con su medición vieja, que ya dice "Último dato de ANA de ayer a las 08:20;
  // puede haber cambiado.": la nota lo repetía con la misma hora)
  const titularDiceRio = ["sin_medicion", "cargando", "error"].includes(titular.origen) || Boolean(titular.diceDato);
  if (tieneEstacion && !titularDiceRio && !fresca(principal.lectura)) {
    if (estadoDe(consultas, "caudales") === "error") notas.push("No se pudo consultar la medición de ANA. Revisa tu conexión.");
    // en un corte largo lo dicen el medidor (con la fecha de su estación) y la nota del corte (la del país o la
    // de la zona)
    else if (!corteLargo && !corteZona) notas.push(`Sin medición reciente de ANA ${delRio(principal.rio)}${desdeTxt(principal.ultima?.iso, ahora)}.`);
  }
  // el corte largo, una sola vez: después del nivel y de por qué (TuZona), con la fecha del país; nada si el
  // titular ya lo dice ("No sabemos cómo están los ríos de X: los caudales de ANA no llegan a SIFEC...", o el
  // del servidor con otras palabras)
  // En el de la zona sola, con su fecha y su nombre ("En Cajamarca, los caudales de ANA no llegan a SIFEC desde el
  // 18 dic."): ANA sí llega al resto del país
  const notaAna = CORTE_ANA.test(titular.texto)
    ? null
    : corteLargo
      ? textoCorteLargo(anaUltimaPais, fechaPeru(ahora))
      : corteZona
        ? textoCorteLargo(desdeZona, fechaPeru(ahora), depto)
        : null;
  if (zonasFallaron && cercano?.metros <= LEJOS_M) notas.push(`No se pudo consultar la zona que podría inundarse ${delRio(cercano.rio)}.`);

  // 10. el medidor: el del río principal (la estación de tu tramo) o una estación suelta cercana.
  // `fresca`: si su lectura vale hoy (con la misma ventana del titular); si no, el medidor se dibuja
  // vacío con la última lectura y su edad
  let medidor = null;
  if (principal) {
    const c = principal.lectura ?? null;
    const vale = Boolean(c) && fresca(c);
    const estacion = c?.estacion ?? principal.rio.estacion_ana ?? null;
    const km = c?.km ?? (principal.ultima?.lat != null && origen ? haversineKm(origen[0], origen[1], principal.ultima.lat, principal.ultima.lon) : null);
    medidor = {
      c,
      fresca: vale,
      rio: principal.rio,
      estado: principal.estado ?? null,
      estacion,
      km,
      ultima: vale ? null : principal.ultima,
      suelta: Boolean(principal.suelta),
      // su río no es el del chip ("A 150 m del río Ichu"): una línea dice cuál es y por qué (o null)
      otroRio: lineaOtroRio({ cercano, principal, candidatos: [...vigCerca, ...traCerca], estacion, km, fresca: vale }),
      // la ingesta de SIFEC detenida sin el relevo de ANA al día: la hora de la lectura se resalta
      // (MedidorCaudal `viejo`; riosDesactualizados)
      viejo: riosDesactualizados(p),
      // qué pedir a lib/consultasRio.js si hoy no hay lectura (el hook lo hace)
      pedir:
        c || principal.ultima
          ? null
          : principal.trazado
            ? { rio: principal.rio.rio_ana, estaciones: principal.rio.estaciones ?? [] }
            : principal.rio.estacion_ana
              ? { estacion: principal.rio.estacion_ana, rio: principal.rio.rio_ana ?? null }
              : null,
    };
  }
  if (medidor && estadoDe(consultas, "caudales") === "cargando") medidor = { ...medidor, cargando: true };
  // sin los cauces no se sabe cuál es tu río; la calma de las estaciones del departamento sigue valiendo
  // (riosZona), pero la falla se dice, con su "Reintentar" (el texto de PanelZona: no lo repite)
  if (estadoDe(consultas, "cauces") === "error" && !medidor && titular.origen !== "error")
    notas.push("No se pudo consultar los ríos cercanos: falta la distancia al río y su medidor. Revisa tu conexión.");

  // 11. botón, fuentes y lo demás
  const hayRios = vigCerca.length > 0 || traCerca.length > 0 || Boolean(cercano?.trazado && cercano.metros <= LEJOS_M);
  const hayTrazadosDepto = (trazados ?? []).some((t) => rioEnDepto(t.rio, depto));
  const boton = botonPrincipal(nivel, { hayRios, hayAcudir: Boolean(origen) });
  const lecturaP = principal?.lectura && estadoLectura(principal.lectura, ahora, ventanaH);
  const anaUltima = lecturaP?.iso ?? p?.frescura?.anaDepto?.ultima ?? p?.frescura?.ana?.ultima ?? null;
  const fuentes = lineaFuentes({
    porGps,
    ciudad,
    // los ríos de ANA, no el latido de la ingesta: con el relevo al día se actualizan igual
    desactualizado: riosDesactualizados(p),
    lluviaActualizada: p?.lluviaActualizada,
    lluviaDesactualizada: p?.lluviaDesactualizada,
    anaUltima,
    anaVieja: Boolean(anaUltima) && (anaAtrasada || ahora.getTime() - Date.parse(anaUltima) > ventanaH * HORA_MS),
    anaLarga: corteLargo || corteZona,
    ahora,
  });

  // la línea de los días que vienen, si sube el nivel de la tarjeta y el titular no la dice ya
  const proximaLinea = proxima ? proximaZona({ ...datosProxima, nivel }) : null;

  return {
    origen,
    porGps,
    nivel,
    etiqueta: titular.etiqueta,
    titular,
    instruccion: titular.instruccion,
    chips,
    contexto,
    notas,
    // el corte largo de ANA dicho una vez (o null): va después del nivel, no arriba con las notas
    notaAna,
    proxima: proximaLinea && !/prevé/i.test(titular.texto) ? proximaLinea : null,
    // el río cercano sin estación de medición ({ rio, metros }): el medidor no lo espera
    sinEstacion,
    senamhi,
    boton,
    fuentes,
    principal,
    cercano,
    verRio: cercano ? rioParaVer(cercano.rio, origen) : null,
    d,
    medidor,
    // la fila de ANA del medidor (la forma de antes: PanelZona la pasa a MedidorCaudal)
    caudal: medidor?.c ?? null,
    ultimaLectura: medidor?.ultima ?? null,
    zonas: zonasVigilado,
    zonasCargadas: zonasLista != null,
    resumenBd: bdFresco ? titularBd : null,
    hayRios,
    hayTrazadosDepto,
    fuerte: esFuerte(nivel),
    anaAtrasada,
    // corte largo de ANA (lib/salud.js anaEnCorteLargo) o el de la zona sola (corteLargoZona): la tarjeta lo dice
    // una vez (su titular o notaAna) y la vista no lo repite fuera de ella; el medidor dice la fecha de su estación
    anaLarga: corteLargo || corteZona,
    // para la depuración y las pruebas
    nivelPunto: punto ? punto.nivel : undefined,
    coberturaRios: { conocidos, medidos, anaSinDatos, cobertura: rz.cobertura, estado: rz.estado },
    // lo que se sabe de los ríos de ANA del departamento (riosZona): { estado, cobertura, conocidos,
    // medidos, ultima, ventanaH, frase }; `frase` se sostiene sola (la app: Semaforo.fraseRios)
    riosZona: rz,
  };
}

export const TITULAR_FRESCO_MS = 90 * 60_000; // la tarea 'titular' corre cada 30 min: tres vueltas sin correr es viejo
export const TITULAR_MAX = 110; // más largo no cabe en 2 líneas: va como resumen en la altura completa
