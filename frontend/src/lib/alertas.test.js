import test from "node:test";
import assert from "node:assert/strict";
import {
  agruparAlertas,
  agruparAvisosVigentes,
  alcanceAvisoEn,
  avisoEnZona,
  cubreTexto,
  cuotaColor,
  frasePrevista,
  gruposDe,
  nivelAvisoEn,
  nivelDe,
  notaAlcance,
  prepararProximas,
  referenciaAlerta,
  textoDiasAviso,
  textoPorcentaje,
  etiquetaAlerta,
  filtrarAlertas,
  fuenteAlerta,
  ordenarAlertas,
  prepararAlertas,
  rangoPasadas,
  textoZonas,
  tituloAlerta,
} from "./alertas.js";
import { haversineKm } from "./geo.js";

const t = (h) => `2026-10-14T${String(h).padStart(2, "0")}:00:00-05:00`;
const ALERTAS = [
  { tipo: "lluvia", referencia: "47E35522", zona: "Cajamarca", nivel: "aviso", detalle: "Llovió 12 mm en 1 h", ts: t(14) },
  { tipo: "aviso", referencia: "SENAMHI aviso 280", zona: "Cajamarca", nivel: "alerta", detalle: "Lluvia fuerte", ts: t(9) },
  { tipo: "aviso", referencia: "SENAMHI aviso 280", zona: "Piura", nivel: "alerta", detalle: "Lluvia fuerte", ts: t(10) },
  { tipo: "caudal", referencia: "Mashcón (Mashcón)", zona: "Cajamarca", nivel: "emergencia", detalle: "Pasó 18", ts: t(13) },
  { tipo: "nivel_bajo", referencia: "Nauta (Marañón)", zona: "Loreto", nivel: "alerta", detalle: "Muy bajo", ts: t(8) },
  { tipo: "lluvia", referencia: "AAA", zona: "Lima", nivel: "emergencia", detalle: "x", ts: t(12) }, // la lluvia nunca pasa de aviso
];

test("agrupar: un aviso de SENAMHI por referencia con todas sus zonas", () => {
  const g = agruparAlertas(ALERTAS);
  assert.equal(g.length, 5);
  const aviso = g.find((a) => a.tipo === "aviso");
  assert.deepEqual(aviso.zonas, ["Cajamarca", "Piura"]);
  assert.equal(aviso.ts, t(10)); // la hora más nueva
  assert.deepEqual(g.find((a) => a.tipo === "caudal").zonas, ["Cajamarca"]);
});

test("ordenar: emergencia, alerta, aviso; oficiales antes que la lluvia; luego la más reciente", () => {
  const o = ordenarAlertas(agruparAlertas(ALERTAS)).map((a) => `${a.tipo}:${a.referencia}`);
  assert.deepEqual(o, [
    "caudal:Mashcón (Mashcón)",
    "aviso:SENAMHI aviso 280",
    "nivel_bajo:Nauta (Marañón)",
    "lluvia:47E35522",
    "lluvia:AAA",
  ]);
});

test("filtros por nivel, tipo y zona", () => {
  const g = agruparAlertas(ALERTAS);
  assert.equal(filtrarAlertas(g, { nivel: "emergencia" }).length, 1);
  // las dos de lluvia y el río muy bajo: la vaciante vale como máximo "aviso" (como en el semáforo)
  assert.equal(filtrarAlertas(g, { nivel: "aviso" }).length, 3);
  assert.equal(filtrarAlertas(g, { nivel: "alerta" }).length, 1); // solo el aviso naranja 280
  assert.equal(filtrarAlertas(g, { tipo: "rios" }).length, 2);
  assert.equal(filtrarAlertas(g, { tipo: "avisos" }).length, 1);
  assert.equal(filtrarAlertas(g, { zona: "mia", depto: "Cajamarca" }).length, 3);
  assert.equal(filtrarAlertas(g, { zona: "mia", depto: "Piura" }).length, 1); // el aviso agrupado cubre Piura
  assert.equal(filtrarAlertas(g, { zona: "mia", depto: null }).length, 5); // sin zona conocida no se filtra
  assert.equal(prepararAlertas(ALERTAS, { tipo: "lluvia", zona: "mia", depto: "Lima" })[0].referencia, "AAA");
  // "Mi zona" compara sin tildes ni mayúsculas
  assert.equal(filtrarAlertas(g, { zona: "mia", depto: "CAJAMARCA" }).length, 3);
  assert.equal(filtrarAlertas([{ tipo: "caudal", referencia: "Huaraz (Santa)", zona: "Ancash", nivel: "alerta" }], { zona: "mia", depto: "Áncash" }).length, 1);
  // con la sección de avisos vigentes ya cargada, la lista no repite los avisos
  assert.equal(filtrarAlertas(g, { ocultarAvisos: true }).some((a) => a.tipo === "aviso"), false);
  assert.equal(filtrarAlertas(g, { ocultarAvisos: true }).length, 4);
});

test("nivelDe: la vaciante nunca es emergencia (misma regla que el semáforo)", () => {
  assert.equal(nivelDe({ tipo: "nivel_bajo", nivel: "emergencia" }), "aviso");
  assert.equal(nivelDe({ tipo: "lluvia", nivel: "alerta" }), "aviso");
  assert.equal(nivelDe({ tipo: "caudal", nivel: "emergencia" }), "emergencia");
  assert.equal(nivelDe({ tipo: "aviso", nivel: "raro" }), "aviso");
  assert.equal(etiquetaAlerta({ tipo: "nivel_bajo", nivel: "emergencia" }), "Río muy bajo");
});

test("textos de la tarjeta", () => {
  assert.equal(etiquetaAlerta(ALERTAS[0]), "Atentos a la lluvia");
  assert.equal(etiquetaAlerta(ALERTAS[1]), "Aviso naranja");
  assert.equal(etiquetaAlerta(ALERTAS[3]), "Emergencia");
  assert.equal(etiquetaAlerta(ALERTAS[4]), "Río muy bajo");
  assert.equal(tituloAlerta(ALERTAS[1]), "Aviso N.º 280 de SENAMHI");
  assert.equal(tituloAlerta(ALERTAS[3]), "Río Mashcón · estación Mashcón");
  assert.equal(tituloAlerta({ tipo: "aviso", referencia: "SENAMHI lluvia 24h" }), "Aviso de SENAMHI por lluvia en las próximas 24 horas");
  assert.equal(fuenteAlerta(ALERTAS[0]).oficial, false);
  assert.equal(fuenteAlerta(ALERTAS[3]).nombre.startsWith("ANA"), true);
  // los enlaces de SENAMHI van al observatorio (los de www.senamhi.gob.pe/?p=... ya no llevan a la página)
  assert.equal(fuenteAlerta({ tipo: "aviso", referencia: "SENAMHI lluvia 24h" }).url, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/aviso-lluvias-intensas-24h");
  assert.equal(fuenteAlerta({ tipo: "aviso", referencia: "SENAMHI N.º 412" }).url, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos");
  assert.equal(fuenteAlerta({ tipo: "lluvia", referencia: "Augusto Weberbauer" }).url, "https://observatorio.senamhi.gob.pe/investigadores/red-estaciones");
  assert.equal(textoZonas(["Cajamarca"]), "Cajamarca");
  assert.equal(textoZonas(["Cajamarca", "Piura"]), "Cajamarca y Piura");
  assert.equal(textoZonas(["A", "B", "C", "D", "E"]), "A, B y 3 más");
  // con "Mi zona", el departamento adelante (sin tildes ni mayúsculas); los demás en su orden
  assert.equal(textoZonas(["Puno", "San Martín", "Áncash", "Cajamarca"], "CAJAMARCA"), "Cajamarca, Puno y 2 más");
  assert.equal(textoZonas(["Puno", "San Martín", "Ancash"], "Áncash"), "Ancash, Puno y San Martín");
  assert.equal(textoZonas(["Puno", "Piura"], "Lima"), "Puno y Piura");
});

test("rango de las alertas pasadas", () => {
  assert.deepEqual(rangoPasadas({}, "2026-10-14"), { desde: "2026-10-07", hasta: "2026-10-14", aviso: null });
  assert.equal(rangoPasadas({ desde: "2026-10-20", hasta: "2026-10-14" }, "2026-10-14").desde, "2026-10-07");
  const r = rangoPasadas({ desde: "2026-08-01", hasta: "2026-10-14" }, "2026-10-14");
  assert.equal(r.desde, "2026-09-14");
  assert.equal(r.aviso, "El rango se limita a 30 días: se recortó.");
  assert.equal(rangoPasadas({ desde: "ayer" }, "2026-10-14").desde, "2026-10-07");
});

// Filas de aviso_vigente: una por área (nivel) de cada mapa (día), ordenadas por nivel ascendente
// como las entrega la vista. El 419 de 2026 es rojo (nivel 4) en SENAMHI aunque su primera fila sea amarilla.
const AV = (numero, mapa, nivel, dia, extra = {}) => ({
  tipo: "meteorologico",
  anio: 2026,
  numero,
  mapa,
  nivel,
  titulo: "INCREMENTO DE TEMPERATURA DIURNA",
  inicio: `${dia}T05:00:00+00:00`,
  fin: `${dia.slice(0, 8)}${String(Number(dia.slice(8)) + 1).padStart(2, "0")}T04:59:59+00:00`,
  en_curso: dia === "2026-10-19",
  departamentos: ["Cajamarca"],
  texto_dia: `texto nivel ${nivel} dia ${mapa}`,
  ...extra,
});
const VIGENTES = [
  AV(419, 3, 2, "2026-10-19", { departamentos: ["Cajamarca", "Piura"] }),
  AV(419, 3, 3, "2026-10-19"),
  AV(419, 3, 4, "2026-10-19", { departamentos: ["Lambayeque"] }),
  AV(426, 1, 2, "2026-10-20"),
  AV(426, 1, 3, "2026-10-20"),
  AV(426, 2, 2, "2026-10-21"),
  AV(426, 3, 2, "2026-10-22"),
  AV(426, 3, 3, "2026-10-22"),
  AV(426, 3, 4, "2026-10-22"),
];

test("avisos vigentes: una tarjeta por aviso con el nivel más alto de sus áreas, nunca el de la primera fila", () => {
  const g = agruparAvisosVigentes(VIGENTES);
  assert.equal(g.length, 2);
  const a419 = g.find((a) => a.numero === 419);
  assert.equal(a419.nivel, 4);
  assert.equal(a419.texto_dia, "texto nivel 4 dia 3"); // el texto del área de nivel más alto
  assert.deepEqual(a419.departamentos, ["Cajamarca", "Lambayeque", "Piura"]); // la unión, en orden
  assert.deepEqual(a419.dias, ["2026-10-19"]);
  assert.equal(a419.en_curso, true);
  const a426 = g.find((a) => a.numero === 426);
  assert.equal(a426.nivel, 4);
  assert.deepEqual(a426.dias, ["2026-10-20", "2026-10-21", "2026-10-22"]);
  assert.deepEqual(a426.nivelPorDia, { "2026-10-20": 3, "2026-10-21": 2, "2026-10-22": 4 });
  assert.equal(a426.inicio, "2026-10-20T05:00:00+00:00");
  assert.equal(a426.fin, "2026-10-23T04:59:59+00:00");
  assert.equal(a426.en_curso, false);
});

test("avisos vigentes: el orden de llegada no cambia el nivel ni los días", () => {
  const g = agruparAvisosVigentes([...VIGENTES].reverse());
  assert.equal(g.find((a) => a.numero === 419).nivel, 4);
  assert.equal(g.find((a) => a.numero === 426).nivel, 4);
  assert.deepEqual(g.find((a) => a.numero === 426).dias, ["2026-10-20", "2026-10-21", "2026-10-22"]);
});

test("avisos vigentes: una sola fila queda igual", () => {
  const [g] = agruparAvisosVigentes([AV(422, 2, 2, "2026-10-19")]);
  assert.equal(g.nivel, 2);
  assert.deepEqual(g.dias, ["2026-10-19"]);
  assert.deepEqual(g.nivelPorDia, { "2026-10-19": 2 });
});

test("textoDiasAviso: el color por día solo cuando cambia entre días", () => {
  const g = agruparAvisosVigentes(VIGENTES);
  const cuando = (d) => ({ "2026-10-19": "hoy", "2026-10-20": "mañana", "2026-10-21": "el miércoles 21", "2026-10-22": "el jueves 22" })[d];
  assert.equal(textoDiasAviso(g.find((a) => a.numero === 419), cuando), "hoy");
  assert.equal(textoDiasAviso(g.find((a) => a.numero === 426), cuando), "mañana (naranja), el miércoles 21 (amarillo), el jueves 22 (rojo)");
});

// El aviso de lluvia para las próximas 24 h del 18-12: tres áreas (rojo, naranja y amarillo) de un
// mismo producto. Cajamarca solo está en el área amarilla.
const A24 = (nivel, departamentos) => ({
  tipo: "lluvia24h",
  anio: 2026,
  numero: 0,
  mapa: 1,
  nivel,
  titulo: "LLUVIA 24 H",
  inicio: "2026-12-18T12:00:00+00:00",
  fin: "2026-12-19T12:00:00+00:00",
  en_curso: true,
  departamentos,
  texto_dia: `texto nivel ${nivel}`,
});
const V24 = [A24(2, ["Amazonas", "Cajamarca", "Piura"]), A24(3, ["Piura", "La Libertad"]), A24(4, ["Tumbes", "Piura", "Lambayeque"])];

test("avisos por nivel: en 'Mi zona' el nivel del departamento, no el más alto del aviso", () => {
  const [g] = agruparAvisosVigentes(V24);
  assert.equal(g.nivel, 4);
  assert.deepEqual(g.porNivel, { 2: ["Amazonas", "Cajamarca", "Piura"], 3: ["La Libertad", "Piura"], 4: ["Lambayeque", "Piura", "Tumbes"] });
  assert.deepEqual(g.textoPorNivel, { 2: "texto nivel 2", 3: "texto nivel 3", 4: "texto nivel 4" });
  assert.equal(nivelAvisoEn(g, "Cajamarca"), 2);
  assert.equal(nivelAvisoEn(g, "PIURA"), 4); // el área más alta que lo toca
  assert.equal(nivelAvisoEn(g, "Cusco"), null);
  assert.deepEqual(avisoEnZona(g, "Cajamarca"), { nivel: 2, color: "amarillo", texto: "texto nivel 2", otrasZonas: "rojo" });
  assert.deepEqual(avisoEnZona(g, "Tumbes"), { nivel: 4, color: "rojo", texto: "texto nivel 4", otrasZonas: null });
  assert.equal(avisoEnZona(g, "Cusco"), null);
  // cada departamento una vez, en su nivel más alto
  assert.equal(cubreTexto(g), "Rojo: Lambayeque, Piura y Tumbes · Naranja: La Libertad · Amarillo: Amazonas y Cajamarca");
  // un aviso sin agrupar (sin porNivel) usa sus departamentos
  assert.equal(nivelAvisoEn({ nivel: 3, departamentos: ["Cusco"] }, "cusco"), 3);
  assert.equal(cubreTexto({ nivel: 3, departamentos: ["Cusco", "Puno"] }), "Naranja: Cusco y Puno");
  // el orden de llegada no cambia nada
  const [h] = agruparAvisosVigentes([...V24].reverse());
  assert.deepEqual(h.porNivel, g.porNivel);
  assert.deepEqual(h.textoPorNivel, g.textoPorNivel);
});

// --- Modelo por zona: una fila por aviso, día, departamento y nivel de sus áreas (backend/ingesta/avisos.py) ---

const DIA19 = { desde: "2026-12-19T05:00:00+00:00", hasta: "2026-12-20T04:59:59+00:00" };
const DIA20 = { desde: "2026-12-20T05:00:00+00:00", hasta: "2026-12-21T04:59:59+00:00" };
const FILA = (nivel, cobertura, en_capital, { zona = "Cajamarca", referencia = "SENAMHI aviso 522", dia = DIA19, ts = t(9) } = {}) => ({
  tipo: "aviso",
  referencia,
  zona,
  nivel,
  detalle: `Lluvias de nivel ${{ aviso: "amarillo", alerta: "naranja", emergencia: "rojo" }[nivel]} el sábado 19 dic`,
  cobertura,
  en_capital,
  ts,
  ...dia,
});

test("tarjetas: las filas de un aviso en un departamento y un día van en una sola, con su color y lo que cuenta", () => {
  // Cajamarca el 19-12: rojo en el 1 % de sus estaciones (lejos de la ciudad) y naranja en buena parte
  const filas = [FILA("emergencia", 0.01, false), FILA("alerta", 0.4, false, { ts: t(11) }), FILA("aviso", 1, true)];
  const [c] = agruparAlertas(filas);
  assert.equal(agruparAlertas(filas).length, 1);
  assert.deepEqual([c.nivel, c.nivelEfectivo, c.parcial, c.color, nivelDe(c), c.ts], ["emergencia", "alerta", true, "rojo", "alerta", t(11)]);
  assert.equal(c.detalle, "Lluvias de nivel rojo el sábado 19 dic"); // el del nivel más alto
  assert.equal(etiquetaAlerta(c), "Aviso naranja");
  assert.equal(notaAlcance(c), "Rojo en parte de Cajamarca: 1 % de sus estaciones de lluvia.");
  // sin el naranja entero: cuenta como aviso
  const [d] = agruparAlertas([FILA("emergencia", 0.01, false), FILA("alerta", 0.05, false), FILA("aviso", 1, true)]);
  assert.deepEqual([nivelDe(d), etiquetaAlerta(d)], ["aviso", "Aviso rojo en parte"]);
  assert.equal(notaAlcance(d), "En parte de Cajamarca: 1 % de sus estaciones de lluvia.");
  // a igual nivel que cuenta, el color oficial más alto va primero (aunque sea más viejo)
  const amarillo = { ...FILA("aviso", 1, true, { referencia: "SENAMHI aviso 528", ts: t(12) }) };
  assert.deepEqual(prepararAlertas([amarillo, FILA("emergencia", 0.01, false), FILA("aviso", 1, true)]).map(etiquetaAlerta), ["Aviso rojo en parte", "Aviso amarillo"]);
  // el filtro de nivel mira lo que cuenta
  assert.equal(filtrarAlertas([d], { nivel: "aviso" }).length, 1);
  assert.equal(filtrarAlertas([d], { nivel: "emergencia" }).length, 0);
  // rojo que llega a la ciudad: entero, sin nota
  const [e] = agruparAlertas([FILA("emergencia", 0.01, true), FILA("aviso", 1, true)]);
  assert.deepEqual([nivelDe(e), etiquetaAlerta(e), notaAlcance(e)], ["emergencia", "Aviso rojo", null]);
  // otro día del mismo aviso: otra tarjeta
  assert.equal(agruparAlertas([...filas, FILA("aviso", 1, true, { dia: DIA20 })]).length, 2);
});

test("tarjetas: un aviso igual en varios departamentos va junto; con niveles distintos, aparte", () => {
  const filas = [
    FILA("emergencia", 0.01, false),
    FILA("aviso", 1, true),
    FILA("emergencia", 0.12, false, { zona: "Amazonas" }),
    FILA("aviso", 1, true, { zona: "Amazonas" }),
    FILA("emergencia", 0.6, true, { zona: "Piura" }),
  ];
  const g = agruparAlertas(filas);
  assert.equal(g.length, 2);
  const parte = g.find((x) => x.parcial);
  assert.deepEqual(parte.zonas, ["Cajamarca", "Amazonas"]);
  assert.equal(etiquetaAlerta(parte), "Aviso rojo en parte");
  assert.equal(notaAlcance(parte), "En parte de Cajamarca y Amazonas (1 % y 12 % de sus estaciones de lluvia).");
  // con "Mi zona", solo lo de ese departamento
  assert.equal(notaAlcance(parte, { depto: "AMAZONAS" }), "En parte de Amazonas: 12 % de sus estaciones de lluvia.");
  const entero = g.find((x) => !x.parcial);
  assert.deepEqual([entero.zonas, etiquetaAlerta(entero), nivelDe(entero)], [["Piura"], "Aviso rojo", "emergencia"]);
  // sin cobertura conocida: sin porcentaje
  const [sin] = agruparAlertas([FILA("emergencia", null, false)]);
  assert.equal(notaAlcance(sin), "En parte de Cajamarca.");
  // claves únicas
  assert.equal(new Set(agruparAlertas([...filas, ...ALERTAS]).map((x) => x.clave)).size, agruparAlertas([...filas, ...ALERTAS]).length);
});

test("porcentaje de estaciones: hacia abajo, sin '0 %'", () => {
  assert.equal(textoPorcentaje(0.01), "1 %");
  assert.equal(textoPorcentaje(0.004), "menos del 1 %");
  assert.equal(textoPorcentaje(0.249), "24 %");
  assert.equal(textoPorcentaje(0.29), "29 %");
  assert.equal(textoPorcentaje(0), null);
  assert.equal(textoPorcentaje(null), null);
  assert.equal(textoPorcentaje("x"), null);
});

// aviso hidrológico rojo del río Pachitea, con la estación lejos de Huánuco
const HIDRO = {
  tipo: "aviso_hidro",
  referencia: "SENAMHI hidro N.º 1935",
  zona: "Huánuco",
  nivel: "emergencia",
  detalle: "SENAMHI emitió un aviso hidrológico rojo por crecida del río PACHITEA (estación Puerto Inca). Registró 4.5 m (umbral rojo: 5 m).",
  lat: -9.379,
  lon: -74.967,
  cobertura: null,
  en_capital: false,
  ts: t(12),
};

test("aviso hidrológico: oficial, con su rótulo, su río, su enlace y en los dos filtros", () => {
  const [h] = agruparAlertas([HIDRO]);
  assert.deepEqual([nivelDe(h), h.parcial, h.color, h.rio], ["aviso", true, "rojo", "Pachitea"]);
  assert.equal(etiquetaAlerta(h), "Aviso hidrológico rojo en parte");
  assert.equal(tituloAlerta(h), "Aviso N.º 1935 de SENAMHI por el río Pachitea");
  const km = Math.round(haversineKm(HIDRO.lat, HIDRO.lon, -9.9306, -76.2422));
  assert.equal(notaAlcance(h), `A ${km} km de Huánuco: en Huánuco cuenta como aviso.`);
  assert.deepEqual(fuenteAlerta(h), {
    nombre: "SENAMHI (aviso hidrológico oficial)",
    oficial: true,
    url: "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos",
  });
  // el que llega a la ciudad: entero, sin nota; la fila suelta también tiene su rótulo
  const entero = { ...HIDRO, en_capital: true };
  assert.deepEqual([nivelDe(entero), etiquetaAlerta(entero), notaAlcance(agruparAlertas([entero])[0])], ["emergencia", "Aviso hidrológico rojo", null]);
  // el que no dice si crece o baja: nivel aviso, color rojo del detalle
  const indet = { ...HIDRO, nivel: "aviso", en_capital: true, detalle: "SENAMHI emitió un aviso hidrológico rojo para el río UCAYALI (estación Requena); no indica si es crecida o descenso." };
  const [i] = agruparAlertas([indet]);
  assert.deepEqual([nivelDe(i), etiquetaAlerta(i), tituloAlerta(i)], ["aviso", "Aviso hidrológico rojo", "Aviso N.º 1935 de SENAMHI por el río Ucayali"]);
  assert.equal(notaAlcance(i), "SENAMHI no dice si el río crece o baja: en Huánuco cuenta como aviso.");
  // sin número ni río
  assert.equal(tituloAlerta({ tipo: "aviso_hidro", referencia: "SENAMHI hidro", detalle: "Aviso vigente" }), "Aviso hidrológico de SENAMHI");
  // con "Ríos" y con "Avisos de SENAMHI"; la sección de avisos vigentes no lo tiene: no se oculta
  assert.deepEqual(gruposDe(HIDRO), ["avisos", "rios"]);
  const g = agruparAlertas([...ALERTAS, HIDRO]);
  assert.equal(filtrarAlertas(g, { tipo: "rios" }).some((a) => a.tipo === "aviso_hidro"), true);
  assert.equal(filtrarAlertas(g, { tipo: "avisos" }).some((a) => a.tipo === "aviso_hidro"), true);
  assert.equal(filtrarAlertas(g, { ocultarAvisos: true }).some((a) => a.tipo === "aviso_hidro"), true);
  assert.equal(filtrarAlertas(g, { ocultarAvisos: true, tipo: "avisos" }).length, 1);
});

test("río de ANA lejos de la ciudad: cuenta como aviso y la tarjeta dice dónde", () => {
  const atalaya = { tipo: "caudal", referencia: "Atalaya (Ucayali)", zona: "Ucayali", nivel: "alerta", detalle: "Nivel 8.2 m", lat: -10.73, lon: -73.755, en_capital: false, ts: t(10) };
  const [r] = agruparAlertas([atalaya]);
  const km = Math.round(haversineKm(atalaya.lat, atalaya.lon, -8.3791, -74.5539));
  assert.deepEqual([nivelDe(r), r.parcial, etiquetaAlerta(r)], ["aviso", true, "Aviso"]);
  assert.equal(notaAlcance(r), `En alerta según ANA, a ${km} km de Pucallpa: en Ucayali cuenta como aviso.`);
  const [cerca] = agruparAlertas([{ ...atalaya, en_capital: true }]);
  assert.deepEqual([nivelDe(cerca), etiquetaAlerta(cerca), notaAlcance(cerca)], ["alerta", "Alerta", null]);
});

test("próximos días: lo que todavía no empieza, por día, primero el departamento", () => {
  const ahora = Date.parse("2026-12-19T12:00:00Z");
  const filas = [
    FILA("emergencia", 0.01, false, { dia: DIA20 }),
    FILA("aviso", 1, true, { dia: DIA20 }),
    FILA("alerta", 0.5, true, { zona: "Piura", dia: DIA20 }),
    FILA("alerta", 0.5, true, { zona: "Tumbes", dia: DIA20 }),
    FILA("aviso", 1, true, { referencia: "SENAMHI aviso 530", dia: { desde: "2026-12-21T05:00:00+00:00", hasta: "2026-12-22T04:59:59+00:00" } }),
    FILA("emergencia", 1, true, { zona: "Lima", dia: DIA19 }), // ya empezó: va en las vigentes
  ];
  const { aqui, resto } = prepararProximas(filas, { depto: "Cajamarca", ahora });
  assert.deepEqual(aqui.map((x) => [x.referencia, x.dia, etiquetaAlerta(x)]), [
    ["SENAMHI aviso 522", "2026-12-20", "Aviso rojo en parte"],
    ["SENAMHI aviso 530", "2026-12-21", "Aviso amarillo"],
  ]);
  assert.equal(frasePrevista(aqui[0], "Cajamarca"), "SENAMHI prevé lluvias de nivel rojo el domingo 20 en parte de Cajamarca");
  assert.equal(cuotaColor(aqui[0], "Cajamarca"), "Rojo: 1 % de sus estaciones de lluvia");
  assert.equal(cuotaColor(aqui[1], "Cajamarca"), null);
  assert.equal(frasePrevista(aqui[1], "Cajamarca"), "SENAMHI prevé lluvias de nivel amarillo el lunes 21");
  assert.equal(resto.length, 1);
  assert.deepEqual(resto[0].zonas, ["Piura", "Tumbes"]);
  assert.equal(frasePrevista(resto[0]), "SENAMHI prevé lluvias de nivel naranja el domingo 20");
  // el filtro de nivel, y sin nada
  assert.equal(prepararProximas(filas, { depto: "Cajamarca", nivel: "alerta", ahora }).aqui.length, 0);
  assert.deepEqual(prepararProximas(null, { depto: "Cajamarca", ahora }), { aqui: [], resto: [] });
  // sin departamento, todo va al resto
  assert.equal(prepararProximas(filas, { ahora }).resto.length, 3);
});

test("avisos vigentes: el nivel que cuenta en el departamento sale de sus filas de alerta", () => {
  assert.equal(referenciaAlerta({ tipo: "lluvia24h", numero: 0 }), "SENAMHI lluvia 24h");
  assert.equal(referenciaAlerta({ tipo: "meteorologico", numero: 522 }), "SENAMHI aviso 522");
  assert.equal(referenciaAlerta(null), null);
  const g = { tipo: "meteorologico", numero: 522 };
  const filas = [FILA("emergencia", 0.01, false), FILA("alerta", 0.05, false), FILA("aviso", 1, true), FILA("emergencia", 0.6, true, { zona: "Piura" })];
  const c = alcanceAvisoEn(g, "Cajamarca", filas);
  assert.deepEqual([c.nivel, nivelDe(c), c.parcial], ["emergencia", "aviso", true]);
  assert.equal(alcanceAvisoEn(g, "Piura", filas).parcial, false);
  // sin filas de ese aviso en el departamento (u otro aviso): null, vale el polígono
  assert.equal(alcanceAvisoEn(g, "Lima", filas), null);
  assert.equal(alcanceAvisoEn({ tipo: "meteorologico", numero: 600 }, "Cajamarca", filas), null);
  // varios días: el color más alto es el del domingo (rojo en una parte), pero el sábado naranja llega a
  // todo el departamento: el aviso cuenta como naranja ("naranja en Cajamarca, rojo en parte")
  const dias = [FILA("alerta", 0.6, true), FILA("emergencia", 0.02, false, { dia: DIA20 }), FILA("aviso", 1, true, { dia: DIA20 })];
  const d = alcanceAvisoEn(g, "Cajamarca", dias);
  assert.deepEqual([d.nivel, d.dia, nivelDe(d), d.parcial], ["emergencia", "2026-12-20", "alerta", true]);
  assert.equal(notaAlcance(d, { depto: "Cajamarca" }), "Rojo en parte de Cajamarca: 2 % de sus estaciones de lluvia.");
  // sin el sábado naranja entero: cuenta como aviso
  const solo = alcanceAvisoEn(g, "Cajamarca", dias.slice(1));
  assert.deepEqual([nivelDe(solo), solo.parcial], ["aviso", true]);
  assert.equal(notaAlcance(solo, { depto: "Cajamarca" }), "En parte de Cajamarca: 2 % de sus estaciones de lluvia.");
  // filas de antes del modelo por zona: todo su nivel, sin parte
  const viejas = alcanceAvisoEn(g, "Cajamarca", [{ tipo: "aviso", referencia: "SENAMHI aviso 522", zona: "Cajamarca", nivel: "emergencia", detalle: "x", ts: t(9) }]);
  assert.deepEqual([nivelDe(viejas), viejas.parcial], ["emergencia", false]);
});

import { DETALLE_TELEFONOS, SEGUN_TELEFONOS } from "./lenguaje.js";

test("río de ANA lejos de la ciudad que mandaron teléfonos con la app SIFEC: la tarjeta lo dice", () => {
  const atalaya = { tipo: "caudal", referencia: "Atalaya (Ucayali)", zona: "Ucayali", nivel: "alerta", detalle: `Nivel 8.2 m${DETALLE_TELEFONOS}`, lat: -10.73, lon: -73.755, en_capital: false, ts: t(10) };
  const [r] = agruparAlertas([atalaya]);
  const km = Math.round(haversineKm(atalaya.lat, atalaya.lon, -8.3791, -74.5539));
  assert.equal(notaAlcance(r), `En alerta ${SEGUN_TELEFONOS}, a ${km} km de Pucallpa: en Ucayali cuenta como aviso.`);
  // la fuente de la tarjeta también (un río muy bajo igual); la de ANA directo, como siempre
  assert.equal(fuenteAlerta(r).nombre, "ANA (niveles de alerta de la estación), desde teléfonos con la app SIFEC");
  assert.equal(fuenteAlerta({ tipo: "nivel_bajo", detalle: `Río bajo (vaciante)${DETALLE_TELEFONOS}` }).nombre, "ANA (niveles de alerta de la estación), desde teléfonos con la app SIFEC");
  assert.equal(fuenteAlerta({ ...atalaya, detalle: "Nivel 8.2 m" }).nombre, "ANA (niveles de alerta de la estación)");
});
