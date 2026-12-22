import test from "node:test";
import assert from "node:assert/strict";
import { register } from "node:module";

// La capa `zona` (layers/zonasRio.js) sin navegador: qué zonas dibuja y con qué estilo. Leaflet, lib/queries.js
// (Supabase), la simulación de desarrollo (import.meta.env), los íconos y el rótulo sobre el río (DOM) se cambian
// por dobles con un hook de resolución, como en capas.test.js; lo demás es lo real (la paleta, el estado de los
// ríos, los popups y sus textos). "@/" es src/ y los imports sin extensión llevan .js, como los resuelve Vite.
const SRC = new URL("../", import.meta.url).href;
const CONSULTAS = [
  "getCaucesRios",
  "getCaucesZonas",
  "getCaudales",
  "getFranjaRio",
  "getIncidentesRio",
  "getLatido",
  "getRiosVigilados",
  "getSenalesCauces",
  "getSenalesRio",
  "getUltimaLecturaCaudal",
  "getZonasRio",
];
const DOBLES = {
  leaflet: "export default globalThis.__L;",
  "lib/queries.js": CONSULTAS.map((n) => `export const ${n} = (...a) => globalThis.__consultas.${n}(...a);`).join("\n"),
  "lib/consultasRio.js": "export const ultimaLecturaCaudal = (...a) => globalThis.__consultas.ultimaLecturaCaudal(...a);",
  "lib/simulacion.js":
    'export const NOTA_SIMULACION = "SIMULACIÓN (solo desarrollo).";' +
    " export const conSimulacion = (d) => ({ ...d, activa: false });" +
    " export const simularCauce = ({ lecturas = [], avisos_hidro = [] }) => ({ lecturas, avisos_hidro, activa: false });",
  "map/marcadores.js": "export const iconoLugar = (nombre) => ({ lugar: nombre });",
  "map/rotuloLinea.js": "export const rotuloLinea = (map, guia, texto, o) => globalThis.__L.rotulo(texto, o);",
  // la red hidrométrica de SENAMHI (lib/hidroSenamhi.js getHidroSenamhiActual) sin Supabase
  "lib/supabaseClient.js":
    "export const supabase = { from: () => ({ select: () => ({ order: async () => ({ data: await globalThis.__consultas.hidroSenamhi(), error: null }) }) }) };",
};
const HOOKS = `
let src, dobles;
export function initialize(d) { src = d.src; dobles = d.dobles; }
const modulo = (codigo) => ({ url: "data:text/javascript," + encodeURIComponent(codigo), shortCircuit: true });
const conJs = (u) => (/\\.[cm]?js$/.test(u) ? u : u + ".js");
export async function resolve(esp, ctx, next) {
  if (esp === "leaflet") return modulo(dobles.leaflet);
  let url = null;
  if (esp.startsWith("@/")) url = conJs(src + esp.slice(2));
  else if (/^\\.\\.?\\//.test(esp) && ctx.parentURL?.startsWith("file:")) url = conJs(new URL(esp, ctx.parentURL).href);
  if (!url) return next(esp, ctx);
  const rel = url.startsWith(src) ? url.slice(src.length) : null;
  return rel && dobles[rel] ? modulo(dobles[rel]) : { url, shortCircuit: true };
}`;
register("data:text/javascript," + encodeURIComponent(HOOKS), import.meta.url, { data: { src: SRC, dobles: DOBLES } });

// Leaflet de mentira: cada capa recuerda cómo se creó, su popup y sus eventos. Un L.layerGroup agregado a un
// grupo que está en el mapa recibe "add" en el acto, como en Leaflet.
function capa(tipo, args) {
  const c = {
    tipo,
    args,
    eventos: {},
    on: (ev, fn) => ((c.eventos[ev] = fn), c),
    addTo: (g) => (g.capas.push(c), c),
    bindTooltip: (t) => ((c.tooltip = t), c),
    bindPopup: (p, o) => ((c.popup = p), (c.opcionesPopup = o), c),
    getElement: () => null,
  };
  return c;
}
globalThis.__L = {
  geoJSON: (g, o) => capa("geoJSON", [g, o]),
  polyline: (ll, o) => capa("polyline", [ll, o]),
  marker: (ll, o) => capa("marker", [ll, o]),
  circle: (ll, o) => capa("circle", [ll, o]),
  rotulo: (texto, o) => capa("rotulo", [texto, o]),
  layerGroup: () => {
    const c = capa("layerGroup", []);
    c.addTo = (g) => {
      g.capas.push(c);
      if (g.enMapa) c.eventos.add?.();
      return c;
    };
    return c;
  },
};
globalThis.innerWidth = 1280; // escritorio: opcionesPopup no mira el DOM

const { aligerar } = await import("../lib/cauces.js");
const { olvidarCache } = await import("../lib/consultaCache.js");
const { ZONA_HEX, ZONA_OSCURO } = await import("./palette.js");
const { default: zonasRio, senamhiPorRio, senamhiCerca } = await import("./layers/zonasRio.js");

// ---------- datos: un día del corte largo de ANA (caudal_actual vacío) ----------

const HORA = 3_600_000;
const ahora = Date.now();
const iso = (ms) => new Date(ms).toISOString();
const cuadro = (o, s, e, n) => ({ type: "Polygon", coordinates: [[[o, s], [e, s], [e, n], [o, n], [o, s]]] });
const linea = (...pts) => ({ type: "MultiLineString", coordinates: [pts] });

// ríos del país con trazo: sin estación (Ichu), con estación de ANA sin lectura (Yauli) y con aviso
// hidrológico naranja de SENAMHI (Piura)
const ICHU = {
  rio_ana: "ichu", rio: "Ichu", nombre: "Río Ichu", departamento: "Huancavelica", estaciones: [], estaciones_senamhi: [], vigilado: false,
  fuente: "ANA - GeoSNIRH", licencia: "Libre", cauce_lejos: linea([-75.0, -12.9], [-74.97, -12.79], [-74.95, -12.7]),
};
const YAULI = {
  rio_ana: "yauli", rio: "Yauli", nombre: "Río Yauli", departamento: "Junín", estaciones: ["La Mejorada"], estaciones_senamhi: [], vigilado: false,
  fuente: "ANA - GeoSNIRH", licencia: "Libre", cauce_lejos: linea([-76.1, -11.6], [-75.95, -11.53], [-75.9, -11.52]),
};
const PIURA = {
  rio_ana: "piura", rio: "Piura", nombre: "Río Piura", departamento: "Piura", estaciones: ["Puente Sánchez Cerro"], estaciones_senamhi: [],
  vigilado: false, fuente: "ANA - GeoSNIRH", licencia: "Libre", cauce_lejos: linea([-80.7, -5.3], [-80.63, -5.19], [-80.6, -5.0]),
};
// con estación de ANA (sin medición por el corte) y dos de la red hidrométrica de SENAMHI, como el Chili en Arequipa
const CHILI = {
  rio_ana: "chili", rio: "Chili", nombre: "Río Chili", departamento: "Arequipa", estaciones: ["Charcani"], estaciones_senamhi: ["SEN-1", "SEN-2"],
  vigilado: false, fuente: "ANA - GeoSNIRH", licencia: "Libre", cauce_lejos: linea([-71.6, -16.3], [-71.54, -16.4], [-71.5, -16.5]),
};
const ZONA_FILA = { metodo: "HAND", fuente: "Copernicus GLO-30", licencia: "Copernicus", atribucion: null, nota: null };
const ZONAS_PAIS = {
  ichu: [
    { ...ZONA_FILA, clave: "ichu:2", rio_ana: "ichu", subtipo: "bajo_2m", area_km2: 1.2, geojson: cuadro(-74.98, -12.79, -74.97, -12.78) },
    { ...ZONA_FILA, clave: "ichu:3", rio_ana: "ichu", subtipo: "bajo_3m", area_km2: 2.5, geojson: cuadro(-74.985, -12.795, -74.965, -12.775) },
  ],
  yauli: [{ ...ZONA_FILA, clave: "yauli:2", rio_ana: "yauli", subtipo: "bajo_2m", area_km2: 0.8, geojson: cuadro(-75.93, -11.535, -75.91, -11.52) }],
  piura: [{ ...ZONA_FILA, clave: "piura:2", rio_ana: "piura", subtipo: "bajo_2m", area_km2: 4.1, geojson: cuadro(-80.64, -5.2, -80.62, -5.18) }],
  chili: [{ ...ZONA_FILA, clave: "chili:2", rio_ana: "chili", subtipo: "bajo_2m", area_km2: 3, geojson: cuadro(-71.55, -16.41, -71.53, -16.39) }],
};
// filas de hidro_senamhi_actual (lecturas de hace 1 h), con dónde queda la estación ([lat, lon])
const hidroFila = (codigo, estacion, rio, departamento, nivel_alerta, horas = 1, [lat, lon] = [null, null]) => ({
  codigo, estacion, rio, departamento, nivel_alerta, fecha_hora: iso(ahora - horas * HORA), lat, lon, valor: 1, unidad: "m",
});
// Charcani y Puente del Diablo, a unos 6 km de la zona del Chili; Chivay (Colca), a 85 km
const CHARCANI = hidroFila("SEN-1", "CHARCANI", "Chili", "Arequipa", "normal", 1, [-16.35, -71.52]);
const DIABLO = hidroFila("SEN-2", "PUENTE DEL DIABLO", "Chili", "Arequipa", "normal", 2, [-16.42, -71.56]);
const CHIVAY = hidroFila("SEN-9", "CHIVAY", "Colca", "Arequipa", "amarillo", 1, [-15.64, -71.6]);
const AVISO_PIURA = {
  ca: 1, ce: "x", numero: 7, titulo: "AVISO DE CRECIDA", nivel: 3, sentido: "crecida", inicio: iso(ahora - HORA), fin: iso(ahora + 6 * HORA),
  url: "https://www.senamhi.gob.pe/?p=avisos-detalle-hidrologicos&ca=1", visto_en: iso(ahora - HORA),
};

// el Mashcón (río vigilado): sin fila de ANA hoy, aviso amarillo de lluvia sobre su cuenca
const MASHCON = {
  id: "mashcon", nombre: "Río Mashcón", departamento: "Cajamarca", estacion_ana: "Mashcón", rio_ana: "Mashcon", lugares_aviso: [],
  cauce: { type: "LineString", coordinates: [[-78.5, -7.1], [-78.51, -7.15]] },
  guia_rotulo: { type: "LineString", coordinates: [[-78.5, -7.1], [-78.51, -7.15]] },
};
const ZONAS_MASHCON = [
  { rio: "mashcon", tipo: "estimada", subtipo: "bajo_2m", nombre: "Zona baja", geojson: cuadro(-78.52, -7.16, -78.49, -7.09) },
  { rio: "mashcon", tipo: "estudio", subtipo: "mayor", nombre: "Zona inundable", geojson: cuadro(-78.53, -7.17, -78.48, -7.08) },
];
const AMARILLO = { id: 529, tipo: "meteorologico", numero: 529, nivel: 2, inicio: iso(ahora - 2 * HORA), fin: iso(ahora + 10 * HORA), en_curso: true, url: null };
const SENAL_MASHCON = { rio: "mashcon", avisos_lluvia: [AMARILLO], lluvia_cuenca: [], avisos_hidro: [] };
const ANA_ULTIMA = iso(ahora - 3.5 * 24 * HORA);

function datos(extra = {}) {
  return {
    caudales: [],
    rios: [MASHCON],
    zonas: ZONAS_MASHCON,
    senales: [SENAL_MASHCON],
    incidentes: [],
    cauces: aligerar([ICHU, YAULI, PIURA]),
    senalesCauces: [{ rio_ana: "piura", avisos_hidro: [AVISO_PIURA] }],
    fallas: [],
    corteLargo: true,
    anaUltima: ANA_ULTIMA,
    ultimas: { mashcon: iso(ahora - 3.6 * 24 * HORA) },
    ...extra,
  };
}

const pedidos = [];
globalThis.__consultas = {
  getCaucesZonas: async (ids) => (pedidos.push(ids), ids.flatMap((id) => ZONAS_PAIS[id] ?? [])),
  getFranjaRio: async () => null,
};

function nuevoMapa(zoom, caja) {
  const eventos = {};
  const m = {
    zoom,
    caja,
    getZoom: () => m.zoom,
    getBounds: () => ({ getWest: () => m.caja[0], getSouth: () => m.caja[1], getEast: () => m.caja[2], getNorth: () => m.caja[3] }),
    on: (ev, fn) => ((eventos[ev] = fn), m),
    off: (ev) => (delete eventos[ev], m),
    hasLayer: () => true,
    getContainer: () => ({ getBoundingClientRect: () => ({ height: 800, top: 0, bottom: 800, width: 1200 }) }),
    mover: (c, z = m.zoom) => ((m.caja = c), (m.zoom = z), eventos.moveend?.()),
  };
  return m;
}
const esperar = (ms = 0) => new Promise((r) => setTimeout(r, ms));
const MOVER_MS = 200; // la capa espera 150 ms tras moveend antes de pedir

function dibujar(map, extra) {
  const grupo = { capas: [], enMapa: true, removeLayer: (c) => grupo.capas.splice(grupo.capas.indexOf(c) >>> 0, 1) };
  const notas = [];
  const nota = zonasRio.render(grupo, datos(extra), { map, avisar: (t) => void notas.push(t) });
  return { grupo, notas, nota };
}
const poligonos = (grupo, re = /zona-pol/) => grupo.capas.filter((c) => c.tipo === "geoJSON" && re.test(c.args[1]?.style?.className ?? ""));
const estilo = (c) => c.args[1].style;

// vistas en zoom 13 (unos 6 x 4 km)
const VISTA_ICHU = [-75.0, -12.81, -74.95, -12.77];
const VISTA_OROYA = [-75.95, -11.55, -75.89, -11.51];
const VISTA_PIURA = [-80.66, -5.21, -80.6, -5.17];
const VISTA_CAJAMARCA = [-78.54, -7.18, -78.47, -7.07];
const VISTA_AREQUIPA = [-71.57, -16.43, -71.51, -16.37];

// una lectura de ANA de hace `h` horas, con fecha y hora de Lima como caudal_actual
function lecturaDe(h, extra) {
  const [fecha, hora] = new Date(ahora - h * HORA).toLocaleString("sv-SE", { timeZone: "America/Lima" }).split(" ");
  return { valor: 20, unidad: "m³/s", umbral_alerta: 200, umbral_emergencia: 300, fecha, hora: hora.slice(0, 5), ...extra };
}

test("un río sin estación de medición (Ichu): sus zonas se dibujan en gris, punteadas, y el popup dice por qué", async () => {
  const map = nuevoMapa(13, VISTA_ICHU);
  const { grupo, notas, nota } = dibujar(map);
  assert.ok(pedidos.some((ids) => ids.includes("ichu")), "se piden aunque el río no tenga lecturas");
  // mientras se buscan no se dice que no hay zonas
  assert.doesNotMatch(nota, /no hay zonas|no tienen zonas/);
  await esperar();
  const ichu = poligonos(grupo, /zona-pol nac/);
  assert.equal(ichu.length, 2);
  for (const c of ichu) {
    assert.match(estilo(c).className, /sin-dato/);
    assert.equal(estilo(c).fillColor, ZONA_HEX.sin_dato);
    assert.equal(estilo(c).color, ZONA_OSCURO.sin_dato);
    assert.equal(estilo(c).dashArray, "4 3");
    assert.notEqual(estilo(c).fillColor, ZONA_HEX.sin_senales, "nunca el azul de 'sin señales'");
  }
  // bajo_3m (más tenue) primero, bajo_2m encima con el relleno más fuerte: como las de color
  assert.deepEqual(ichu.map((c) => estilo(c).fillOpacity), [0.14, 0.18]);
  assert.equal(ichu[0].opcionesPopup.className, "pop-ancho", "sin franja de color en el popup");
  const popup = ichu[1].popup();
  assert.match(popup, /Zona baja junto al río · río Ichu/);
  assert.match(popup, /Sin estación de medición/);
  assert.match(popup, /Este río no tiene estación de medición de ANA ni de SENAMHI\. Por eso la zona va en gris: no sabemos si está crecido\./);
  assert.match(popup, /Estimación de SIFEC con el relieve/);
  assert.doesNotMatch(popup, /sin señales|normal/i);
  assert.doesNotMatch(popup, /no llegan a SIFEC/, "un río sin estación no depende de ANA");
  // la nota dice qué zonas se ven, de qué río y que van en gris
  assert.match(notas.at(-1), /Zonas estimadas con el relieve de 1 río a la vista \(Río Ichu\), en gris: no sabemos si está crecido\./);
});

test("el área de una zona o de un pedazo chico nunca dice 0 km²", async () => {
  const antes = ZONAS_PAIS.ichu;
  ZONAS_PAIS.ichu = [{ ...antes[0], area_km2: 0.03 }];
  try {
    const map = nuevoMapa(13, VISTA_ICHU);
    const { grupo } = dibujar(map);
    await esperar();
    const [zona] = poligonos(grupo, /zona-pol nac/);
    assert.match(zona.popup(), /Sin estación de medición · menos de 0,1 km² · Huancavelica/);
    assert.doesNotMatch(zona.popup(), /\b0 km²/);
  } finally {
    ZONAS_PAIS.ichu = antes;
  }
});

test("un río con estación de ANA y sin medición por el corte (Yauli): gris, con la fecha del corte", async () => {
  const map = nuevoMapa(13, VISTA_OROYA);
  const { grupo, notas } = dibujar(map);
  await esperar();
  const [yauli] = poligonos(grupo, /zona-pol nac/);
  assert.equal(estilo(yauli).fillColor, ZONA_HEX.sin_dato);
  const popup = yauli.popup();
  assert.match(popup, /Sin medición reciente de ANA/);
  assert.match(popup, /Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido\. Por eso la zona va en gris\./);
  assert.match(popup, /Los caudales de ANA no llegan a SIFEC desde el \d+ \w+\./);
  assert.match(notas.at(-1), /a la vista \(Río Yauli\), en gris/);
});

test("con aviso hidrológico (Piura): la zona del color del aviso, el aura y la franja como hoy", async () => {
  const map = nuevoMapa(13, VISTA_PIURA);
  const { grupo, nota } = dibujar(map);
  assert.match(nota, /Aura en el cauce de 1 río del país en alerta o emergencia: Río Piura\./);
  assert.equal(grupo.capas.filter((c) => c.tipo === "polyline" && /zona-aura nac/.test(c.args[1].className)).length, 1);
  await esperar();
  const [piura] = poligonos(grupo, /zona-pol nac/);
  assert.equal(estilo(piura).fillColor, ZONA_HEX.alerta);
  assert.equal(estilo(piura).color, ZONA_OSCURO.alerta);
  assert.doesNotMatch(estilo(piura).className, /sin-dato/);
  assert.match(piura.popup(), /aviso hidrológico naranja \(SENAMHI\)/);
});

test("sin aviso ni medición no hay aura ni franja (solo en alerta o emergencia); en gris, ni aura ni acento", async () => {
  const map = nuevoMapa(13, VISTA_ICHU);
  const { grupo } = dibujar(map);
  await esperar();
  const auras = grupo.capas.filter((c) => c.tipo === "polyline");
  assert.equal(auras.length, 1, "solo la de Piura");
  // el Mashcón sin señales tampoco lleva aura
  assert.equal(poligonos(grupo, /zona-aura/).length, 0);
});

test("el Mashcón sin medición reciente de ANA ni aviso hidrológico: gris, con su rótulo gris y el popup que lo dice", async () => {
  const map = nuevoMapa(13, VISTA_CAJAMARCA);
  const { grupo, notas } = dibujar(map);
  const mashcon = poligonos(grupo).filter((c) => !/nac/.test(estilo(c).className));
  assert.equal(mashcon.length, 2);
  for (const c of mashcon) {
    assert.equal(estilo(c).fillColor, ZONA_HEX.sin_dato);
    assert.equal(estilo(c).color, ZONA_OSCURO.sin_dato);
  }
  assert.equal(estilo(mashcon[0]).dashArray, "4 3"); // la estimación con el relieve, punteada
  assert.equal(estilo(mashcon[1]).dashArray, undefined); // el estudio INDECI-PNUD, continua
  const rotulo = grupo.capas.find((c) => c.tipo === "rotulo");
  assert.equal(rotulo.args[1].clase, "zona-nombre n-sin_dato");
  const popup = mashcon[0].popup();
  assert.match(popup, /Sin medición reciente de ANA/);
  assert.match(popup, /--c:#[0-9A-Fa-f]{6}/);
  assert.ok(popup.includes(`--c:${ZONA_HEX.sin_dato}`), "el cuadrito, del gris de la zona");
  assert.match(popup, /Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido\. Por eso la zona va en gris\./);
  assert.match(popup, /Estación Mashcón \(ANA\): sin datos desde el /);
  assert.match(popup, /aviso amarillo de SENAMHI por lluvias/);
  assert.doesNotMatch(popup, /sin señales|normal/i);
  await esperar();
  // con las zonas del Mashcón a la vista y sin zonas de otros ríos ahí, la nota no dice "no hay zonas"
  assert.doesNotMatch(notas.at(-1) ?? "", /no hay zonas|no tienen zonas/);
});

test("el Mashcón con medición de ANA o con aviso hidrológico: los colores de siempre", () => {
  const map = nuevoMapa(13, VISTA_CAJAMARCA);
  const hoy = new Date(ahora - 2 * HORA).toLocaleString("sv-SE", { timeZone: "America/Lima" });
  const [fecha, hora] = hoy.split(" ");
  const caudal = {
    estacion: "Mashcón", rio: "Mashcon", valor: 0.13, unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, fecha, hora: hora.slice(0, 5),
    lat: -7.1, lon: -78.5,
  };
  const medido = dibujar(map, { caudales: [caudal] });
  const [z] = poligonos(medido.grupo).filter((c) => !/nac/.test(estilo(c).className));
  assert.equal(estilo(z).fillColor, ZONA_HEX.sin_senales);
  assert.match(z.popup(), /El río estaba tranquilo en la última medición de ANA/);
  const conAviso = dibujar(map, { senales: [{ ...SENAL_MASHCON, avisos_hidro: [{ ...AVISO_PIURA, ce: "mashcon" }] }] });
  const [za] = poligonos(conAviso.grupo).filter((c) => !/nac/.test(estilo(c).className));
  assert.equal(estilo(za).fillColor, ZONA_HEX.alerta);
  assert.equal(conAviso.grupo.capas.filter((c) => c.tipo === "geoJSON" && /zona-aura/.test(estilo(c).className)).length, 1);
});

test("la nota sigue la vista: al acercar, al alejar y donde no hay zonas", async () => {
  const map = nuevoMapa(12, VISTA_ICHU);
  const { notas } = dibujar(map);
  await esperar();
  // zoom 12: dibujadas pero todavía no se ven
  assert.match(notas.at(-1), /En esta parte del mapa hay zonas estimadas con el relieve de 1 río \(Río Ichu\): se ven al acercar el mapa\./);
  map.mover(VISTA_ICHU, 14);
  await esperar(MOVER_MS);
  assert.match(notas.at(-1), /a la vista \(Río Ichu\), en gris/);
  map.mover(VISTA_ICHU, 9);
  await esperar(MOVER_MS);
  assert.match(notas.at(-1), /Las zonas estimadas de los ríos se ven al acercar el mapa\./);
  // el trazo del Ichu sigue a la vista, pero sus zonas no: no se dice que no tiene
  map.mover([-75.0, -12.9, -74.98, -12.88], 14);
  await esperar(MOVER_MS);
  assert.match(notas.at(-1), /En esta parte del mapa no hay zonas estimadas de los ríos\./);
  assert.doesNotMatch(notas.at(-1), /Ríos a la vista no tienen/i);
});

test("con ANA atrasada, una lectura normal de 10 h ya no pinta de azul (la ventana de 3 h de la tarjeta y del titular)", async () => {
  const yauli = lecturaDe(10, { estacion: "La Mejorada", rio: "Yauli", lat: -11.53, lon: -75.92 });
  const mashcon = lecturaDe(10, { estacion: "Mashcón", rio: "Mashcon", valor: 0.13, umbral_alerta: 14, umbral_emergencia: 18, lat: -7.1, lon: -78.5 });
  const sinMashcon = (grupo) => poligonos(grupo).filter((c) => !/nac/.test(estilo(c).className));
  // ANA al día (30 h): la lectura de 10 h vale
  const alDia = dibujar(nuevoMapa(13, VISTA_OROYA), { caudales: [yauli, mashcon], corteLargo: false, ventanaH: 30 });
  await esperar();
  assert.equal(estilo(poligonos(alDia.grupo, /zona-pol nac/)[0]).fillColor, ZONA_HEX.sin_senales);
  assert.equal(estilo(sinMashcon(alDia.grupo)[0]).fillColor, ZONA_HEX.sin_senales);
  // ANA atrasada (3 h): gris, como la tarjeta ("Sin medición reciente")
  const atrasada = dibujar(nuevoMapa(13, VISTA_OROYA), { caudales: [yauli, mashcon], corteLargo: false, ventanaH: 3 });
  await esperar();
  const [z] = poligonos(atrasada.grupo, /zona-pol nac/);
  assert.equal(estilo(z).fillColor, ZONA_HEX.sin_dato);
  assert.match(z.popup(), /Sin medición reciente de ANA/);
  assert.equal(estilo(sinMashcon(atrasada.grupo)[0]).fillColor, ZONA_HEX.sin_dato);
});

test("sin medición de ANA, la hidrometría de SENAMHI del río en nivel normal pinta de azul (Chili) y lo dice; si marca, gris", async () => {
  const cauces = aligerar([ICHU, YAULI, PIURA, CHILI]);
  const normal = senamhiPorRio({ cauces, rios: [MASHCON], hidro: [CHARCANI, DIABLO] });
  assert.deepEqual(Object.keys(normal.pais), ["chili"]);
  assert.deepEqual(normal.vigilados, {}, "el Mashcón no tiene estación de SENAMHI");
  const azul = dibujar(nuevoMapa(13, VISTA_AREQUIPA), { cauces, senamhi: normal });
  await esperar();
  const [z] = poligonos(azul.grupo, /zona-pol nac/);
  assert.equal(estilo(z).fillColor, ZONA_HEX.sin_senales);
  assert.doesNotMatch(estilo(z).className, /sin-dato/);
  const popup = z.popup();
  assert.match(popup, /Sin señales ahora/);
  assert.match(popup, /Nivel normal \(SENAMHI, Charcani\)/);
  assert.match(
    popup,
    /Hoy ANA no tiene una medición reciente de este río; según la hidrometría de SENAMHI está en nivel normal \(estación Charcani, \d\d:\d\d, y 1 estación más del río\)\. La zona sigue siendo una zona que podría inundarse\./
  );
  assert.match(azul.notas.at(-1), /a la vista \(Río Chili\), en azul por la hidrometría de SENAMHI \(nivel normal\)\./);
  // una estación del departamento en amarillo (o la del río): gris, y el popup dice lo que marca
  const conMarca = senamhiPorRio({ cauces, rios: [], hidro: [CHARCANI, DIABLO, CHIVAY] });
  const gris = dibujar(nuevoMapa(13, VISTA_AREQUIPA), { cauces, senamhi: conMarca });
  await esperar();
  const [g] = poligonos(gris.grupo, /zona-pol nac/);
  assert.equal(estilo(g).fillColor, ZONA_HEX.sin_dato);
  assert.match(g.popup(), /Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido\. Por eso la zona va en gris\./);
  assert.match(
    g.popup(),
    /Sus 2 estaciones de SENAMHI marcan nivel normal \(la más reciente, Charcani, \d\d:\d\d\), pero SENAMHI marca en amarillo su estación Chivay, del río Colca: sin una medición de ANA, SIFEC no da por tranquilos los ríos de Arequipa\./
  );
  assert.match(gris.notas.at(-1), /a la vista \(Río Chili\), en gris/);
  // lecturas de más de 3 h no sostienen nada
  const viejas = senamhiPorRio({ cauces, rios: [], hidro: [{ ...CHARCANI, fecha_hora: iso(ahora - 4 * HORA) }] });
  assert.equal(senamhiCerca(viejas, "chili", [-16.4, -71.54]), null);
  const sinFrescas = dibujar(nuevoMapa(13, VISTA_AREQUIPA), { cauces, senamhi: viejas });
  await esperar();
  const [v] = poligonos(sinFrescas.grupo, /zona-pol nac/);
  assert.equal(estilo(v).fillColor, ZONA_HEX.sin_dato);
  assert.doesNotMatch(v.popup(), /SENAMHI marca|marcan? nivel normal/);
  assert.deepEqual(senamhiPorRio({ cauces, rios: [], hidro: null }), {});
});

test("la hidrometría de SENAMHI vale cerca (40 km: lo que la tarjeta de la ciudad junto a la zona también cuenta): la zona lejos de la estación en normal va en gris y lo dice", async () => {
  // el Chili con un pedazo de zona a unos 60 km de sus estaciones (el trazo llega hasta allí)
  const largo = { ...CHILI, cauce_lejos: linea([-71.6, -16.3], [-71.54, -16.4], [-71.5, -17.0]) };
  const cauces = aligerar([ICHU, YAULI, PIURA, largo]);
  const antes = ZONAS_PAIS.chili;
  ZONAS_PAIS.chili = [
    {
      ...ZONA_FILA, clave: "chili:3", rio_ana: "chili", subtipo: "bajo_3m", area_km2: 5,
      geojson: { type: "MultiPolygon", coordinates: [cuadro(-71.55, -16.41, -71.53, -16.39).coordinates, cuadro(-71.51, -16.96, -71.49, -16.94).coordinates] },
    },
  ];
  try {
    const senamhi = senamhiPorRio({ cauces, rios: [], hidro: [CHARCANI, DIABLO] });
    assert.equal(senamhiCerca(senamhi, "chili", [-16.4, -71.54]).normal.estacion, "Charcani");
    assert.equal(senamhiCerca(senamhi, "chili", [-16.95, -71.5]).normal, null);
    assert.equal(senamhiCerca(senamhi, "chili", [-16.95, -71.5]).lejos.estacion, "Charcani");
    // a 44 km de Puente del Diablo (y 52 de Charcani), como la zona del Pachachaca junto a Abancay: con 50 km iba en
    // azul mientras la tarjeta de Abancay, a 51 km de la estación, decía que no sabemos cómo está el río
    assert.equal(senamhiCerca(senamhi, "chili", [-16.82, -71.5]).normal, null);
    assert.equal(senamhiCerca(senamhi, "chili", [-16.73, -71.5]).normal.estacion, "Puente del Diablo");
    // los dos pedazos a la vista: el de cerca en azul por SENAMHI, el de lejos en gris
    const map = nuevoMapa(12, [-71.6, -17.0, -71.45, -16.35]);
    const { grupo, notas } = dibujar(map, { cauces, senamhi });
    await esperar();
    const zonas = poligonos(grupo, /zona-pol nac/);
    assert.equal(zonas.length, 2, "la zona se parte en dos: un pedazo por tono");
    const azul = zonas.find((c) => estilo(c).fillColor === ZONA_HEX.sin_senales);
    const gris = zonas.find((c) => estilo(c).fillColor === ZONA_HEX.sin_dato);
    assert.ok(azul && gris);
    assert.equal(azul.args[0].coordinates.length, 1);
    assert.deepEqual(azul.args[0].coordinates[0], cuadro(-71.55, -16.41, -71.53, -16.39).coordinates);
    assert.match(azul.popup(), /según la hidrometría de SENAMHI está en nivel normal \(estación Charcani/);
    // cada pedazo con su área (no la de toda la zona, 5 km²): 0,02° x 0,02° a 16,4° S, unos 4,7 km²
    assert.match(azul.popup(), /4,7 km²/);
    assert.match(gris.popup(), /4,7 km²/);
    assert.doesNotMatch(azul.popup(), /\b5 km²/);
    assert.match(gris.popup(), /Hoy SIFEC no tiene medición de ANA de este río: no sabemos si está crecido\. Por eso la zona va en gris\./);
    assert.match(
      gris.popup(),
      /Sus 2 estaciones de SENAMHI marcan nivel normal \(la más reciente, Charcani, \d\d:\d\d\), pero quedan a más de 40 km de esta parte de la zona: no dicen cómo está el río aquí\./
    );
    assert.doesNotMatch(gris.popup(), /Nivel normal \(SENAMHI/);
    map.zoom = 13;
    map.mover([-71.6, -17.0, -71.45, -16.35], 13);
    await esperar(MOVER_MS);
    assert.match(
      notas.at(-1),
      /a la vista \(Río Chili\), en azul cerca de una estación de SENAMHI en nivel normal y en gris más lejos de ella: no sabemos si está crecido\./
    );
    // solo el pedazo de lejos a la vista: en gris
    map.mover([-71.52, -16.97, -71.48, -16.93], 13);
    await esperar(MOVER_MS);
    assert.match(notas.at(-1), /a la vista \(Río Chili\), en gris: no sabemos si está crecido\./);
    // solo el de cerca: en azul por SENAMHI
    map.mover(VISTA_AREQUIPA, 13);
    await esperar(MOVER_MS);
    assert.match(notas.at(-1), /a la vista \(Río Chili\), en azul por la hidrometría de SENAMHI \(nivel normal\)\./);
  } finally {
    ZONAS_PAIS.chili = antes;
  }
});

test("la franja de atención entra en la oración del aura: sin repetir la lista ni empezar en minúscula", async () => {
  globalThis.__consultas.getFranjaRio = async (id) => (id === "piura" ? { franja: cuadro(-80.65, -5.21, -80.61, -5.17), ancho_m: 120 } : null);
  try {
    const { nota, notas } = dibujar(nuevoMapa(13, VISTA_PIURA));
    assert.match(nota, /Aura en el cauce de 1 río del país en alerta o emergencia: Río Piura\./);
    await esperar();
    const final = notas.at(-1);
    assert.match(final, /Aura y franja de atención referencial en 1 río del país en alerta o emergencia: Río Piura\. Zonas estimadas/);
    assert.doesNotMatch(final, /[;.] franja|Aura en el cauce/);
  } finally {
    globalThis.__consultas.getFranjaRio = async () => null;
  }
});

test("las zonas de los ríos que quedan lejos se quitan del mapa, y vuelven (de la caché) si el río vuelve a la vista", async () => {
  const map = nuevoMapa(13, VISTA_ICHU);
  const { grupo, notas } = dibujar(map);
  await esperar();
  const delIchu = () => poligonos(grupo, /zona-pol nac/).filter((c) => /río Ichu/.test(c.popup()));
  assert.equal(delIchu().length, 2);
  // un paso al este: el Ichu ya no se pide, pero su trazo sigue dentro de la vista ampliada 3 veces: se queda
  map.mover([-74.93, -12.81, -74.88, -12.77], 13);
  await esperar(MOVER_MS);
  assert.equal(delIchu().length, 2);
  // a Piura: las del Ichu se quitan
  map.mover(VISTA_PIURA, 13);
  await esperar(MOVER_MS);
  assert.equal(delIchu().length, 0);
  assert.equal(poligonos(grupo, /zona-pol nac/).length, 1, "solo la de Piura");
  // de vuelta al Ichu: se piden otra vez y la de Piura se quita
  const antes = pedidos.length;
  map.mover(VISTA_ICHU, 13);
  await esperar(MOVER_MS);
  assert.ok(pedidos.length > antes);
  assert.equal(delIchu().length, 2);
  assert.equal(poligonos(grupo, /zona-pol nac/).length, 2);
  assert.match(notas.at(-1), /a la vista \(Río Ichu\), en gris/);
  // con el mapa alejado (zoom 11 o menos) se quitan todas
  map.mover(VISTA_ICHU, 11);
  await esperar(MOVER_MS);
  assert.equal(poligonos(grupo, /zona-pol nac/).length, 0);
});

test("load: con ANA atrasada la ventana es de 3 h; lleva lo que dice la hidrometría de SENAMHI de cada río", async () => {
  Object.assign(globalThis.__consultas, {
    getCaudales: async () => [],
    getRiosVigilados: async () => [MASHCON],
    getZonasRio: async () => ZONAS_MASHCON,
    getSenalesRio: async () => [SENAL_MASHCON],
    getIncidentesRio: async () => [],
    getCaucesRios: async () => [ICHU, YAULI, PIURA, CHILI].map((f) => ({ ...f })),
    getSenalesCauces: async () => [],
    getLatido: async () => null,
    getUltimaLecturaCaudal: async () => null,
    ultimaLecturaCaudal: async () => null,
    hidroSenamhi: async () => [CHARCANI, DIABLO],
  });
  olvidarCache();
  const d = await zonasRio.load();
  assert.equal(d.ventanaH, 3);
  assert.deepEqual(Object.keys(d.senamhi.pais), ["chili"]);
  assert.deepEqual(d.senamhi.pais.chili.delRio, ["SEN-1", "SEN-2"]);
  assert.deepEqual(Object.keys(d.senamhi.filas).sort(), ["SEN-1", "SEN-2"]);
  assert.equal(senamhiCerca(d.senamhi, "chili", [-16.4, -71.54]).normal.estacion, "Charcani");
  // ANA al día: 30 h, como siempre
  globalThis.__consultas.getCaudales = async () => [lecturaDe(1, { estacion: "Charcani", rio: "Chili", lat: -16.4, lon: -71.54 })];
  olvidarCache();
  assert.equal((await zonasRio.load()).ventanaH, 30);
  // sin la red hidrométrica (falla), la capa carga igual y nada va en azul por SENAMHI
  globalThis.__consultas.hidroSenamhi = async () => {
    throw new Error("sin red");
  };
  olvidarCache();
  const error = console.error;
  console.error = () => {};
  try {
    assert.deepEqual((await zonasRio.load()).senamhi, {});
  } finally {
    console.error = error;
  }
});

test("la leyenda: las muestras son de solo borde (el relleno se describe en el mapa) y el azul y el gris dicen lo de SENAMHI", () => {
  const labels = zonasRio.legend.map((x) => x.label);
  assert.ok(labels.some((l) => l.includes("en el mapa, el relleno más tenue es terreno algo más alto")));
  assert.ok(labels.some((l) => l.includes("en el mapa, el relleno más intenso es la de mayor inundación")));
  assert.ok(!labels.some((l) => /; más tenue|; más intensa/.test(l)));
  const azul = zonasRio.legend.find((x) => x.color === ZONA_HEX.sin_senales).label;
  assert.match(azul, /según una medición reciente de ANA o, sin ella, la hidrometría de SENAMHI en nivel normal en una estación del río a 40 km o menos/);
  const gris = zonasRio.legend.find((x) => x.color === ZONA_HEX.sin_dato).label;
  assert.match(gris, /ni una estación de SENAMHI del río a 40 km o menos en nivel normal/);
});
