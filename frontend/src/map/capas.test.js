import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { register } from "node:module";

// Las capas importan Leaflet, lib/queries.js (Supabase) y los marcadores (DOM): en node se cambian por
// dobles con un hook de resolución, para probar qué dibujan sin navegador. Lo demás es lo real (la
// paleta, los textos, la salud de las fuentes). "@/" es src/ y los imports sin extensión llevan .js,
// como los resuelve Vite.
const SRC = new URL("../", import.meta.url).href;
const CONSULTAS = [
  "getAvisosVigentes",
  "getLatido",
  "getLluviaAhora",
  "getMapaAnomalias",
  "getMapaFEN",
  "getNowcast",
  "getNowcastEstado",
  "getPronosticoVigente",
];
const DOBLES = {
  leaflet: "export default globalThis.__L;",
  "lib/queries.js": CONSULTAS.map((n) => `export const ${n} = (...a) => globalThis.__consultas.${n}(...a);`).join("\n"),
  "map/marcadores.js": "export const iconoInsignia = (o) => ({ insignia: o }); export const iconoLocalidad = (o) => ({ localidad: o });",
  "map/popups.js":
    "export const opcionesPopup = () => ({}); export const popupAvisos = (filas, ctx) => ({ filas, ctx });" +
    " export const popupNowcast = (o) => o; export const popupLocalidad = (f) => f;",
  "map/markers.js": "export const popupHtml = (o) => o; export const escapeHtml = (s) => String(s);",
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

// Leaflet de mentira: cada capa recuerda cómo se creó, sus eventos y en qué grupo quedó.
function capa(tipo, args) {
  const c = {
    tipo,
    args,
    eventos: {},
    on: (ev, fn) => ((c.eventos[ev] = fn), c),
    addTo: (g) => (g.capas.push(c), c),
    bindTooltip: (t) => ((c.tooltip = t), c),
    bindPopup: (p) => ((c.popup = p), c),
    setLatLng: (ll) => ((c.latlng = ll), c),
    setContent: (x) => ((c.contenido = x), c),
    openOn: (map) => (map.abiertos.push(c), c),
    getElement: () => null,
    getTooltip: () => null,
    getLatLng: () => args[0],
  };
  return c;
}
globalThis.__L = {
  geoJSON: (g, o) => capa("geoJSON", [g, o]),
  marker: (ll, o) => capa("marker", [ll, o]),
  circleMarker: (ll, o) => capa("circleMarker", [ll, o]),
  popup: (o) => capa("popup", [o]),
  canvas: (o) => ({ canvas: o }),
  tileLayer: Object.assign((u, o) => capa("tileLayer", [u, o]), { wms: (u, o) => capa("wms", [u, o]) }),
};
const grupo = () => ({ capas: [] });
const nuevoMapa = () => {
  const encendidos = new Set();
  return { abiertos: [], encendidos, hasLayer: (g) => encendidos.has(g) };
};

const { AVISO_ARO, LLUVIA_HEX, NIVEL_HEX, NOWCAST_HEX } = await import("./palette.js");
const { GEOSERVER, CLASES_LLUVIA_MM, sldLluvia, sldNiveles } = await import("./senamhi.js");
const { default: avisos, avisosClima, OPCIONES_DIA } = await import("./layers/avisos.js");
const { default: huaycos, SLD_HUAYCOS, notaHuaycos, turnoHuaycos } = await import("./layers/huaycos.js");
const { default: lluviaAhora } = await import("./layers/lluviaAhora.js");
const { default: lluviaObservada } = await import("./layers/lluviaObservada.js");
const { default: anomalias } = await import("./layers/anomalias.js");
const { default: fenHistorico } = await import("./layers/fenHistorico.js");
const { default: nowcast } = await import("./layers/nowcast.js");
const { default: pronostico } = await import("./layers/pronostico.js");
const { fechaDeOpcion } = await import("../lib/pronostico.js");
const { CLASES_ANOMALIA } = await import("../lib/lenguaje.js");

// Los colores de nivel (amarillo, naranja, rojo), los de la paleta y los que se usaban antes: una
// capa de lluvia o de anomalías no los puede usar (el color de nivel es solo peligro).
const PELIGRO = new Set(
  [NIVEL_HEX.aviso, NIVEL_HEX.alerta, NIVEL_HEX.emergencia, ...Object.values(AVISO_ARO), "#EBEB3B", "#F58E27", "#DB0404"].map((c) =>
    c.toUpperCase()
  )
);
const sinPeligro = (colores, que) => {
  for (const c of colores) assert.ok(!PELIGRO.has(String(c).toUpperCase()), `${que}: ${c} es un color de nivel`);
};

// XML bien formado (lo justo para un SLD: etiquetas que abren y cierran en orden).
function etiquetasBalanceadas(xml) {
  const pila = [];
  for (const [, cierre, nombre, sola] of xml.matchAll(/<(\/?)([\w:]+)[^>]*?(\/?)>/g)) {
    if (sola) continue;
    if (!cierre) pila.push(nombre);
    else if (pila.pop() !== nombre) return false;
  }
  return pila.length === 0;
}

// ---------- avisos de SENAMHI: lluvia y, aparte, temperatura y viento ----------

const AHORA = Date.now();
const iso = (ms) => new Date(ms).toISOString();
const cuadro = (lon, lat, d = 0.5) => ({
  type: "Polygon",
  coordinates: [[[lon - d, lat - d], [lon + d, lat - d], [lon + d, lat + d], [lon - d, lat + d], [lon - d, lat - d]]],
});
let numero = 0;
const aviso = (tema, nivel, extra = {}) => ({
  tipo: "meteorologico",
  anio: 2026,
  numero: ++numero,
  mapa: 1,
  nivel,
  tema,
  titulo: "",
  icono: null,
  inicio: iso(AHORA - 3_600_000),
  fin: iso(AHORA + 5 * 3_600_000),
  geojson: cuadro(-77, -12),
  anclas: [{ parte: 1, lat: -12, lon: -77, km2: 5000, radio_km: 30, mayor: true }],
  ...extra,
});
const LLUVIA3 = aviso("lluvia", 3, { icono: "gota" });
const LLUVIA24 = aviso("lluvia", 2, { tipo: "lluvia24h", icono: "gota" });
const CALOR3 = aviso("temperatura", 3, { titulo: "INCREMENTO DE TEMPERATURA DIURNA" });
const FRIO2 = aviso("temperatura", 2, { titulo: "DESCENSO DE TEMPERATURA NOCTURNA" });
const VIENTO4 = aviso("viento", 4, {
  geojson: cuadro(-75, -14),
  anclas: [{ parte: 1, lat: -14, lon: -75, km2: 5000, radio_km: 30, mayor: true }],
});
const OTRO2 = aviso("otro", 2);
const AVISOS = [LLUVIA3, CALOR3, LLUVIA24, FRIO2, VIENTO4, OTRO2];
const LATIDOS = ["ingesta", "avisos", "rios", "pronostico", "lluvia_nacional"].map((servicio) => ({
  servicio,
  ts: iso(AHORA),
  resumen: { fallas: [] },
}));
globalThis.__consultas = { getAvisosVigentes: async () => AVISOS, getLatido: async () => LATIDOS };

const dibujar = (layer, datos, map, opcion = "ahora") => {
  const g = grupo();
  map.encendidos.add(g);
  const metas = [];
  const nota = layer.render(g, datos, { opcion, map, acomodo: { registrar: (m, meta) => metas.push({ m, meta }) } });
  return { g, nota, metas };
};
const rellenos = (g) => g.capas.filter((c) => c.tipo === "geoJSON" && c.args[1].pane !== "avisoBorde");
const bordes = (g) => g.capas.filter((c) => c.tipo === "geoJSON" && c.args[1].pane === "avisoBorde");

test("avisos: la capa de siempre muestra los de lluvia (y los de otro tipo); la nueva, calor, frío y viento", async () => {
  const lluvia = await avisos.load("ahora");
  const clima = await avisosClima.load("ahora");
  assert.deepEqual(lluvia.avisos, [LLUVIA3, LLUVIA24, OTRO2]);
  assert.deepEqual(clima.avisos, [CALOR3, FRIO2, VIENTO4]);
  for (const d of [lluvia, clima]) {
    assert.deepEqual(d.fallas, []);
    assert.equal(d.sinConfirmar, false);
  }
  assert.equal(avisos.defaultVisible, true);
  assert.equal(avisosClima.defaultVisible, false);
  assert.equal(avisosClima.label, "Avisos de temperatura y viento");
  assert.equal(avisosClima.insignia, "Oficial");
  // el mismo selector de día que el pronóstico y la capa de lluvia
  assert.equal(avisosClima.opciones, OPCIONES_DIA);
  assert.equal(avisos.opciones, OPCIONES_DIA);
  assert.equal(OPCIONES_DIA.vinculo, "dia");
  assert.ok(/no cambian el nivel de tu zona/i.test(avisosClima.fuente));
});

test("avisos: relleno del color de la paleta en el pane de su nivel y borde de 1,5 px", async () => {
  const map = nuevoMapa();
  for (const [layer, filas] of [
    [avisos, [LLUVIA3, LLUVIA24, OTRO2]],
    [avisosClima, [CALOR3, FRIO2, VIENTO4]],
  ]) {
    const { g } = dibujar(layer, await layer.load("ahora"), map);
    assert.equal(rellenos(g).length, filas.length);
    assert.equal(bordes(g).length, filas.length);
    rellenos(g).forEach((c, i) => {
      const { nivel } = filas[i];
      assert.equal(c.args[1].pane, `aviso${nivel}`);
      assert.deepEqual(c.args[1].style, { stroke: false, fillColor: AVISO_ARO[nivel], fillOpacity: 1 });
    });
    bordes(g).forEach((c, i) => {
      const { nivel } = filas[i];
      assert.deepEqual(c.args[1].style, { color: AVISO_ARO[nivel], weight: 1.5, opacity: 1, fill: false });
      assert.equal(c.args[1].interactive, false);
    });
  }
});

test("avisos: cada capa cuenta solo los suyos en su nota", async () => {
  const map = nuevoMapa();
  assert.equal(
    dibujar(avisos, await avisos.load("ahora"), map).nota,
    "Avisos para hoy: 2 de lluvia (el más alto, naranja) y 1 de otro tipo (el más alto, amarillo). Toca un área o un ícono para ver de qué trata."
  );
  assert.equal(
    dibujar(avisosClima, await avisosClima.load("ahora"), map).nota,
    "Avisos para hoy: 1 de calor (el más alto, naranja), 1 de frío (el más alto, amarillo) y 1 de viento (el más alto, rojo). " +
      "Toca un área o un ícono para ver de qué trata."
  );
  const vacio = { avisos: [], fallas: [], sinConfirmar: false };
  assert.equal(dibujar(avisos, vacio, map, "manana").nota, "No hay avisos de SENAMHI de lluvia para mañana.");
  assert.equal(dibujar(avisosClima, vacio, map, "pasado").nota, "No hay avisos de SENAMHI de calor, frío ni viento para pasado mañana.");
});

test("avisos: al tocar un área salen los avisos de las dos capas encendidas que cubren el punto", async () => {
  const map = nuevoMapa();
  const lluvia = dibujar(avisos, await avisos.load("ahora"), map);
  const clima = dibujar(avisosClima, await avisosClima.load("ahora"), map);
  const tocar = () => {
    rellenos(lluvia.g)[0].eventos.click({ latlng: { lat: -12, lng: -77 } });
    return map.abiertos.at(-1).contenido.filas;
  };
  // el viento está lejos; el más alto primero y, en el mismo nivel, la lluvia antes que el calor
  assert.deepEqual(tocar(), [LLUVIA3, CALOR3, LLUVIA24, OTRO2, FRIO2]);
  map.encendidos.delete(clima.g); // apagada: sus avisos no se listan
  assert.deepEqual(tocar(), [LLUVIA3, LLUVIA24, OTRO2]);
});

test("avisos: en el mismo nivel la insignia de lluvia gana el lugar a la de temperatura", async () => {
  const map = nuevoMapa();
  const metas = [
    ...dibujar(avisos, await avisos.load("ahora"), map).metas,
    ...dibujar(avisosClima, await avisosClima.load("ahora"), map).metas,
  ];
  const p = (fila) => metas.find((x) => x.meta.fila === fila).meta.prioridad;
  assert.ok(p(VIENTO4) > p(LLUVIA3), "el nivel más alto primero");
  assert.ok(p(LLUVIA3) > p(CALOR3), "lluvia antes que calor en el mismo nivel");
  assert.ok(p(CALOR3) > p(LLUVIA24), "el nivel manda sobre el tema");
  // sin glifo (otro tipo) no hay insignia; cada una con el glifo de su tema
  assert.equal(metas.length, 5);
  const glifos = metas.map((x) => x.m.args[1].icon.insignia.glifo);
  assert.deepEqual(glifos, ["gota", "gota", "termometro", "termometro_frio", "viento"]);
});

test("avisos: leyendas con los colores de la paleta y el glifo de cada fenómeno", () => {
  const areas = (layer) => layer.legend.filter((l) => l.zona).map((l) => l.color);
  const glifos = (layer) => layer.legend.filter((l) => l.forma === "insignia").map((l) => l.glifo);
  for (const layer of [avisos, avisosClima]) assert.deepEqual(areas(layer), [AVISO_ARO[2], AVISO_ARO[3], AVISO_ARO[4]]);
  assert.deepEqual(glifos(avisos), ["gota", "gota_rayo", "copo"]);
  assert.deepEqual(glifos(avisosClima), ["termometro", "termometro_frio", "viento"]);
});

test("la capa nueva está en el panel, junto a los demás avisos", async () => {
  const texto = await readFile(new URL("./layers/index.js", import.meta.url), "utf8");
  assert.match(texto, /import avisos, \{ avisosClima \} from "\.\/avisos";/);
  assert.match(texto, /\r?\n {2}huaycos,\r?\n {2}avisosClima,\r?\n/);
});

// ---------- huaicos: el aviso de corto plazo de activación de quebradas ----------

const lima = (hhmm, fecha = "2026-12-21") => Date.parse(`${fecha}T${hhmm}:00-05:00`);

test("huaycos: el turno del aviso según la hora de Lima", () => {
  assert.deepEqual(turnoHuaycos(lima("00:30")), { fase: "manana", clave: "2026-12-21|manana" });
  assert.deepEqual(turnoHuaycos(lima("11:14")), { fase: "manana", clave: "2026-12-21|manana" });
  assert.deepEqual(turnoHuaycos(lima("11:15")), { fase: "renueva", clave: "2026-12-21|45" });
  // mientras SENAMHI lo renueva, la clave cambia cada 15 min (se vuelven a pedir las imágenes)
  assert.equal(turnoHuaycos(lima("12:00")).clave, "2026-12-21|48");
  assert.equal(turnoHuaycos(lima("12:14")).clave, "2026-12-21|48");
  assert.equal(turnoHuaycos(lima("12:15")).clave, "2026-12-21|49");
  assert.equal(turnoHuaycos(lima("13:49")).fase, "renueva");
  assert.deepEqual(turnoHuaycos(lima("13:50")), { fase: "tarde", clave: "2026-12-21|tarde" });
  assert.deepEqual(turnoHuaycos(lima("23:59")), { fase: "tarde", clave: "2026-12-21|tarde" });
  // a medianoche de Lima (05:00 UTC) empieza otro día
  assert.equal(turnoHuaycos(Date.parse("2026-12-22T05:01:00Z")).clave, "2026-12-22|manana");
});

test("huaycos: la nota dice hasta cuándo rige y que el huaico puede bajar también fuera", () => {
  assert.equal(
    notaHuaycos("tarde"),
    "Aviso de SENAMHI de posibles huaicos (activación de quebradas), hasta mañana a la 1 p. m.: " +
      "puede bajar un huaico en estas zonas o alrededor de ellas, y también fuera."
  );
  assert.equal(
    notaHuaycos("manana"),
    "Aviso de SENAMHI de posibles huaicos (activación de quebradas), hasta hoy a la 1 p. m.: " +
      "puede bajar un huaico en estas zonas o alrededor de ellas, y también fuera."
  );
  assert.equal(
    notaHuaycos("renueva"),
    "Aviso de SENAMHI de posibles huaicos (activación de quebradas). SENAMHI lo renueva cerca del mediodía: " +
      "puede que todavía veas el de ayer. Puede bajar un huaico en estas zonas o alrededor de ellas, y también fuera."
  );
  assert.match(huaycos.fuente, /Si no ves zonas, no quiere decir que no pueda bajar un huaico/);
});

test("huaycos: la capa WMS oficial de SENAMHI con el estilo de la paleta", () => {
  assert.equal(huaycos.id, "huaycos");
  assert.equal(huaycos.insignia, "Oficial");
  assert.equal(huaycos.defaultVisible, false);
  assert.deepEqual(
    huaycos.legend.map((l) => [l.color, l.zona]),
    [2, 3, 4].map((n) => [AVISO_ARO[n], true])
  );
  const g = grupo();
  const notas = [];
  const nota = huaycos.render(g, { fase: "tarde", clave: "2026-12-21|tarde" }, { avisar: (t) => notas.push(t) });
  assert.equal(nota, notaHuaycos("tarde"));
  assert.equal(g.capas.length, 1);
  const [wms] = g.capas;
  assert.equal(wms.tipo, "wms");
  assert.equal(wms.args[0], `${GEOSERVER}/g_acti_quebrada/wms`);
  assert.equal(wms.args[0], "https://idesep.senamhi.gob.pe/geoserver/g_acti_quebrada/wms");
  assert.equal(wms.args[1].layers, "g_acti_quebrada:view_av_activ_qdra");
  assert.equal(wms.args[1].sld_body, SLD_HUAYCOS);
  assert.equal(wms.args[1].v, "2026-12-21|tarde");
  assert.equal(wms.args[1].attribution, "Datos: SENAMHI");
  // tras cada tanda de imágenes: la nota, o el aviso si alguna no llegó
  wms.eventos.loading();
  wms.eventos.load();
  wms.eventos.loading();
  wms.eventos.tileerror();
  wms.eventos.load();
  assert.deepEqual(notas, [nota, "El servidor de mapas de SENAMHI no responde ahora; la capa puede verse incompleta."]);
});

test("sldNiveles: relleno suave y borde por nivel, el más alto encima; el huaico, como las áreas de los avisos", () => {
  // relleno de 14 a 18 % y borde de 1,5 px: los de las áreas de los avisos (MapView PANES, layers/avisos.js)
  for (const [valor, color, relleno] of [
    ["Nivel 2", AVISO_ARO[2], 0.14],
    ["Nivel 3", AVISO_ARO[3], 0.16],
    ["Nivel 4", AVISO_ARO[4], 0.18],
  ]) {
    assert.ok(SLD_HUAYCOS.includes(`<ogc:PropertyName>nivel</ogc:PropertyName><ogc:Literal>${valor}</ogc:Literal>`));
    assert.ok(
      SLD_HUAYCOS.includes(
        `<Fill><CssParameter name="fill">${color}</CssParameter><CssParameter name="fill-opacity">${relleno}</CssParameter></Fill>` +
          `<Stroke><CssParameter name="stroke">${color}</CssParameter><CssParameter name="stroke-width">1.5</CssParameter></Stroke>`
      ),
      valor
    );
  }
  assert.ok(huaycos.legend.every((l) => l.ancho === 1.5), "la leyenda, con el mismo borde");
  // sin `trazo`, 1 px
  assert.ok(sldNiveles("x:y", "campo", [{ valor: "1", color: "#000000", relleno: 0.5 }]).includes('<CssParameter name="stroke-width">1</CssParameter>'));
  assert.equal(SLD_HUAYCOS.match(/<FeatureTypeStyle>/g).length, 3);
  assert.ok(SLD_HUAYCOS.indexOf("Nivel 2") < SLD_HUAYCOS.indexOf("Nivel 3"));
  assert.ok(SLD_HUAYCOS.indexOf("Nivel 3") < SLD_HUAYCOS.indexOf("Nivel 4"));
  assert.ok(SLD_HUAYCOS.includes("<NamedLayer><Name>g_acti_quebrada:view_av_activ_qdra</Name>"));
  assert.ok(etiquetasBalanceadas(SLD_HUAYCOS));
  assert.ok(etiquetasBalanceadas(sldNiveles("x:y", "campo", [{ valor: "1", color: "#000000", relleno: 0.5 }])));
});

// ---------- lluvia, anomalías y El Niño: azules del agua, nunca un color de nivel ----------

test("sldLluvia y la leyenda de la lluvia observada: las mismas cuatro clases de la paleta", () => {
  assert.deepEqual(CLASES_LLUVIA_MM, [LLUVIA_HEX.ligera, LLUVIA_HEX.moderada, LLUVIA_HEX.fuerte, LLUVIA_HEX["muy fuerte"]]);
  const sld = sldLluvia("monitoreo_meteorologico:prec_1", [1, 5, 15, 30]);
  const colores = [...sld.matchAll(/color="(#[0-9A-Fa-f]{6})"/g)].map((m) => m[1]);
  assert.deepEqual(colores, ["#000000", ...CLASES_LLUVIA_MM]); // el primero va transparente (casi seco)
  assert.match(sld, /<ColorMapEntry color="#000000" quantity="1" opacity="0"\/>/);
  assert.ok(etiquetasBalanceadas(sld));
  for (const { valor } of lluviaObservada.opciones.valores) {
    assert.deepEqual(lluviaObservada.legend(valor).map((l) => l.color), CLASES_LLUVIA_MM);
  }
  sinPeligro(CLASES_LLUVIA_MM, "lluvia observada");
});

test("lluvia de la última hora: clases de la paleta y aro amarillo de 2 px solo si pasó la referencia", () => {
  sinPeligro(
    lluviaAhora.legend.filter((l) => !l.anillo).map((l) => l.color),
    "lluvia de la última hora"
  );
  assert.equal(lluviaAhora.legend.at(-2).color, LLUVIA_HEX.torrencial);
  const g = grupo();
  const estacion = (pp_1h, extra = {}) => ({ lat: -12, lon: -77, pp_1h, medido_en: iso(AHORA), nombre: "X", ...extra });
  lluviaAhora.render(g, [estacion(0), estacion(1), estacion(80, { umbral_1h: 20 })], { map: nuevoMapa() });
  const estilos = g.capas.map((c) => c.args[1]);
  assert.deepEqual(
    estilos.map((s) => [s.fillColor, s.color, s.weight]),
    [
      [LLUVIA_HEX["sin lluvia"], "#fff", 1],
      [LLUVIA_HEX.ligera, "#fff", 1],
      [LLUVIA_HEX.torrencial, NIVEL_HEX.aviso, 2],
    ]
  );
});

test("anomalías y El Niño: tierra si llovió menos, azules si llovió más, borde de 1 px", () => {
  sinPeligro(
    CLASES_ANOMALIA.map((c) => c.color),
    "anomalías"
  );
  sinPeligro(
    fenHistorico.legend.map((l) => l.color),
    "El Niño"
  );
  // los tramos de lluvia de más usan los azules de la paleta
  const azules = new Set([...Object.values(LLUVIA_HEX)].map((c) => c.toUpperCase()));
  for (const c of CLASES_ANOMALIA.filter((x) => x.desde >= 15)) assert.ok(azules.has(c.color.toUpperCase()), c.texto);
  // la leyenda de El Niño sigue diciendo lo mismo con los colores nuevos
  assert.equal(fenHistorico.legend.length, 8);
  assert.deepEqual(anomalias.legend.map((l) => l.color), CLASES_ANOMALIA.map((c) => c.color));
  const g = grupo();
  anomalias.render(
    g,
    {
      periodo: "2026-11",
      geojson: {
        features: [{ geometry: { type: "Point", coordinates: [-77, -12] }, properties: { PORCENTAJE: "-60 - -30", PREC: 10, NORMAL: 50 } }],
      },
    },
    { map: nuevoMapa() }
  );
  const [punto] = g.capas;
  assert.equal(punto.args[1].weight, 1);
  assert.equal(punto.args[1].fillColor, CLASES_ANOMALIA.find((c) => c.desde === -60).color);
});

test("nowcasting: manchas de los azules de la paleta con borde punteado de 1 px", () => {
  const e = {
    horizonte_min: 60,
    vigente: true,
    emision: iso(AHORA - 5 * 60_000),
    vence_en: iso(AHORA + 25 * 60_000),
    valido_desde: iso(AHORA),
    valido_hasta: iso(AHORA + 3_600_000),
  };
  const manchas = [1, 2, 3].map((nivel) => ({ ...e, nivel, geojson: cuadro(-77, -12) }));
  const g = grupo();
  const ctx = { opcion: "60", map: nuevoMapa(), avisar: () => {} };
  assert.equal(nowcast.render(g, [[e], manchas, []], ctx).estado, "fresco");
  assert.deepEqual(
    g.capas.map((c) => [c.args[1].pane, c.args[1].style.color, c.args[1].style.weight, c.args[1].style.dashArray]),
    [1, 2, 3].map((n) => ["nowcast", NOWCAST_HEX[n], 1, "4 3"])
  );
  sinPeligro(Object.values(NOWCAST_HEX), "nowcasting");
  // sin estado (consulta caída) la capa lo dice y suelta el temporizador del vencimiento
  assert.equal(nowcast.render(grupo(), [null, null, []], ctx).estado, "error");
});

// ---------- pronóstico por localidad: la nota con la salud de su tarea ----------

test("pronóstico: con la tarea detenida la nota dice desde cuándo SIFEC no revisa, y el panel la muestra", async () => {
  const fecha = fechaDeOpcion("ahora");
  const filas = [{
    codigo: "06-0011", nombre: "Cajamarca", departamento: "Cajamarca", lat: -7.1675, lon: -78.4931, fecha, emision: fecha, tmax: 21, tmin: 10,
    texto: "Cielo nublado con lluvia.", tipo: "lluvia", posible: false, por: "texto", lluvia_segura: false, granizo: false, intensidad: null,
    momento: null, cielo: null,
  }];
  const antes = globalThis.__consultas;
  const conLatido = (pron) => {
    globalThis.__consultas = { ...antes, getPronosticoVigente: async () => filas, getLatido: async () => [...LATIDOS.filter((l) => l.servicio !== "pronostico"), pron] };
  };
  try {
    // la tarea no late hace 4 h (3 vueltas de 60 min): "no revisa", con la hora (antes, "no pudo leer" sin hora)
    conLatido({ servicio: "pronostico", ts: iso(AHORA - 4 * 3_600_000), resumen: { fallas: [] } });
    const parada = await pronostico.load();
    assert.equal(parada.lectorFalla, true);
    assert.equal(parada.salud.pronostico.viejo, true);
    const { g, nota } = dibujar(pronostico, parada, nuevoMapa());
    assert.equal(g.capas.length, 1);
    assert.equal(nota.estado, "falla");
    assert.match(nota.texto, /: lluvia en 1 localidad\. SIFEC no revisa el pronóstico de SENAMHI desde .+\.$/);
    // el lector al día: la nota de siempre, sin estado
    conLatido({ servicio: "pronostico", ts: iso(AHORA), resumen: { fallas: [] } });
    const bien = await pronostico.load();
    assert.equal(bien.lectorFalla, false);
    assert.match(dibujar(pronostico, bien, nuevoMapa()).nota, /: lluvia en 1 localidad\.$/);
    // sin latido: no se sabe, la nota de siempre
    globalThis.__consultas = { ...antes, getPronosticoVigente: async () => filas, getLatido: async () => { throw new Error("red"); } };
    const sinLatido = await pronostico.load();
    assert.deepEqual([sinLatido.lectorFalla, sinLatido.salud], [false, null]);
  } finally {
    globalThis.__consultas = antes;
  }
});
