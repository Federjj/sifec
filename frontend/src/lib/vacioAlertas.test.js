import test from "node:test";
import assert from "node:assert/strict";
import { anaAtrasada, fallasDeSalud, saludDeLatidos } from "./salud.js";
import { estadoZona } from "./zonaRio.js";
import {
  TEXTO_CONSULTA_RIOS,
  TEXTO_SIN_LATIDO,
  fallasDe,
  FUENTES_ALERTAS,
  notasAlertas,
  revisionAlertas,
  faltaMedicionRio,
  vacioAlertas,
} from "./vacioAlertas.js";

const AHORA = Date.parse("2026-12-10T12:00:00-05:00");
const HOY = "2026-12-10";
const hace = (min) => new Date(AHORA - min * 60_000).toISOString();
const ANA_1DIC = "2026-12-01T19:00:00.000Z"; // 1 dic, 14:00 en Perú

// Latido de las tareas del núcleo: todas al día salvo lo que se cambie.
function latidos(cambios = {}) {
  const base = {
    ingesta: { ts: hace(20), resumen: { fallas: [] } },
    lluvia_nacional: { ts: hace(10), resumen: { fallas: [], alertas: 0 } },
    avisos: { ts: hace(25), resumen: { fallas: [] } },
    rios: { ts: hace(25), resumen: { fallas: [] } },
    pronostico: { ts: hace(30), resumen: { fallas: [] } },
  };
  return Object.entries({ ...base, ...cambios }).map(([servicio, l]) => ({ servicio, ...l }));
}

// Un `p` como el de usePanorama, armado con las mismas funciones de lib/salud.js.
function panorama({ filas = latidos(), anaUltima = hace(40), ...resto } = {}) {
  const salud = saludDeLatidos(filas, AHORA);
  const atrasada = anaAtrasada(salud, anaUltima, AHORA);
  return {
    alertas: [],
    motivoSinDato: null,
    anaDesde: null,
    riosConocidos: 3,
    riosConDato: 3,
    salud,
    fallasFuentes: fallasDeSalud(salud, { anaUltima, atrasada, hoy: HOY }),
    frescura: { ana: { ultima: anaUltima } },
    lluviaActualizada: filas.find((l) => l.servicio === "lluvia_nacional")?.ts ?? null,
    lluviaDesactualizada: false,
    errores: {},
    ...resto,
  };
}

const enZona = (p, depto = "Cajamarca") => revisionAlertas(p, { zona: "mia", depto, ahora: AHORA });
const enPais = (p) => revisionAlertas(p, { zona: "pais", ahora: AHORA });

test("todo revisado: dice que no hay, de lo que se revisó y donde", () => {
  const r = enZona(panorama());
  assert.equal(r.rios.estado, "ok");
  assert.equal(r.lluvia.estado, "ok");
  assert.deepEqual(vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" }), {
    mostrar: true,
    titulo: "No hay alertas de ríos ni de lluvia medida en Cajamarca",
    texto: null,
  });
  assert.equal(vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca", conFiltros: true }).titulo, "No hay alertas de ríos ni de lluvia medida en Cajamarca con esos filtros");
  assert.equal(vacioAlertas({ tipo: "rios", revision: r, zona: "mia", depto: "Cajamarca" }).titulo, "No hay alertas de ríos en Cajamarca");
  assert.equal(vacioAlertas({ tipo: "lluvia", revision: enPais(panorama()), zona: "pais" }).titulo, "No hay alertas de lluvia medida");
  assert.deepEqual(notasAlertas(r), []);
});

test("ANA sin mediciones de la zona (2 al 17 dic): nunca 'no hay alertas de ríos'", () => {
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const p = panorama({ filas, anaUltima: ANA_1DIC, motivoSinDato: "rios_sin_medicion", anaDesde: ANA_1DIC, riosConDato: 0 });
  const r = enZona(p);
  assert.equal(r.rios.estado, "sin_revisar");
  assert.equal(r.lluvia.estado, "ok");
  // la nota es la de lib/salud.js (la misma de "Tu zona ahora"); la razón de la zona la dice p.local
  assert.deepEqual(r.rios.notas, ["ANA no respondió en la última actualización: la medición más nueva de sus ríos es del 1 dic."]);

  const todo = vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(todo.titulo, "No hay alertas de lluvia medida en Cajamarca");
  assert.equal(todo.texto, "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.");

  const rios = vacioAlertas({ tipo: "rios", revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(rios.titulo, "Sin alertas registradas en Cajamarca");
  assert.equal(rios.texto, "SIFEC no pudo revisar los ríos: puede haber alertas que no se muestran.");

  // con alertas de otro tipo en la zona (motivo null) también se ve: ríos conocidos sin dato
  const conOtras = enZona({ ...p, motivoSinDato: null });
  assert.equal(conOtras.rios.estado, "sin_revisar");
  assert.equal(enZona({ ...p, motivoSinDato: null, anaDesde: null }).rios.estado, "sin_revisar");
});

test("la consulta de los ríos falló: sin revisar; en la zona lo dice p.local, en el país una nota", () => {
  const p = panorama({ motivoSinDato: "rios_error", riosConocidos: 0, riosConDato: 0, frescura: { ana: { ultima: null } }, errores: { caudales: true } });
  const zona = enZona(p);
  assert.equal(zona.rios.estado, "sin_revisar");
  assert.deepEqual(zona.rios.notas, []);
  const pais = enPais(p);
  assert.equal(pais.rios.estado, "sin_revisar");
  assert.deepEqual(pais.rios.notas, [TEXTO_CONSULTA_RIOS]);
  // con alertas de otro tipo en la zona (sin motivo) y sin caudales: la nota de la consulta
  assert.deepEqual(enZona({ ...p, motivoSinDato: null }).rios.notas, [TEXTO_CONSULTA_RIOS]);
});

test("mientras se consulta: 'Revisando…' en vez de afirmar", () => {
  const rios = enZona(panorama({ motivoSinDato: "rios_cargando", riosConocidos: 0, riosConDato: 0, frescura: { ana: { ultima: null } } }));
  assert.equal(rios.rios.estado, "cargando");
  assert.deepEqual(vacioAlertas({ revision: rios, zona: "mia", depto: "Cajamarca" }), {
    mostrar: true,
    cargando: true,
    titulo: "Revisando los ríos…",
    texto: null,
  });
  // sin latido todavía la lluvia tampoco se sabe
  const nada = enPais({ ...panorama(), salud: {}, fallasFuentes: [], frescura: { ana: { ultima: null } } });
  assert.equal(nada.lluvia.estado, "cargando");
  assert.equal(vacioAlertas({ revision: nada, zona: "pais" }).titulo, "Revisando los ríos y la lluvia medida…");
  // la lluvia de la zona aún en consulta (frasesEstado: motivo "cargando")
  assert.equal(enZona(panorama({ motivoSinDato: "cargando", riosConocidos: 0, riosConDato: 0 })).lluvia.estado, "cargando");
});

test("zona sin ríos de ANA o sin nada que revisar: lo dice en vez de 'no hay'", () => {
  const sinRios = enZona(panorama({ riosConocidos: 0, riosConDato: 0 }), "Tumbes");
  assert.equal(sinRios.rios.estado, "sin_vigilancia");
  assert.equal(vacioAlertas({ tipo: "rios", revision: sinRios, zona: "mia", depto: "Tumbes" }).titulo, "SIFEC no tiene ríos con nivel de alerta de ANA en Tumbes");
  assert.equal(vacioAlertas({ revision: sinRios, zona: "mia", depto: "Tumbes" }).titulo, "No hay alertas de lluvia medida en Tumbes");

  const nada = enZona(panorama({ motivoSinDato: "sin_cobertura", riosConocidos: 0, riosConDato: 0 }), "Tumbes");
  assert.equal(nada.lluvia.estado, "sin_vigilancia");
  assert.equal(vacioAlertas({ revision: nada, zona: "mia", depto: "Tumbes" }).titulo, "SIFEC no tiene ríos ni estaciones de lluvia que revisar en Tumbes");

  // la lluvia sin revisar y sin ríos: "sin alertas registradas", nunca "no hay"
  const lluviaSin = enZona(panorama({ motivoSinDato: "lluvia_sin_revisar", riosConocidos: 0, riosConDato: 0 }), "Tumbes");
  assert.equal(lluviaSin.rios.estado, "sin_vigilancia");
  assert.equal(lluviaSin.lluvia.estado, "sin_revisar");
  const v = vacioAlertas({ revision: lluviaSin, zona: "mia", depto: "Tumbes" });
  assert.equal(v.titulo, "Sin alertas registradas en Tumbes");
  assert.equal(v.texto, "SIFEC no pudo revisar la lluvia medida: puede haber alertas que no se muestran.");
});

test("todo el país con ANA atrasada o con la ingesta parada: los ríos quedan sin revisar", () => {
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const r = enPais(panorama({ filas, anaUltima: ANA_1DIC }));
  assert.equal(r.rios.estado, "sin_revisar");
  const v = vacioAlertas({ revision: r, zona: "pais" });
  assert.equal(v.titulo, "No hay alertas de lluvia medida");
  assert.equal(v.texto, "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.");

  // solo la ingesta sin latido (4 h): su texto "viejo"
  const parada = enPais(panorama({ filas: latidos({ ingesta: { ts: hace(240), resumen: { fallas: [] } } }), anaUltima: hace(250) }));
  assert.equal(parada.rios.estado, "sin_revisar");
  assert.equal(parada.rios.notas.length, 1);
  assert.match(parada.rios.notas[0], /^SIFEC no actualiza los ríos de ANA desde las /);
});

test("worker entero caído: las dos fuentes sin revisar y una sola nota", () => {
  const viejo = { ts: hace(8 * 60), resumen: { fallas: [] } };
  const filas = latidos({ ingesta: viejo, lluvia_nacional: viejo, avisos: viejo, rios: viejo, pronostico: viejo });
  const r = enPais(panorama({ filas, anaUltima: hace(8 * 60 + 30) }));
  assert.equal(r.rios.estado, "sin_revisar");
  assert.equal(r.lluvia.estado, "sin_revisar");
  const notas = notasAlertas(r);
  assert.equal(notas.length, 1);
  assert.match(notas[0], /^SIFEC no actualiza sus datos desde las /);
  assert.deepEqual(vacioAlertas({ revision: r, zona: "pais" }), {
    mostrar: true,
    titulo: "Sin alertas registradas",
    texto: "SIFEC no pudo revisar los ríos ni la lluvia medida: puede haber alertas que no se muestran.",
  });
});

test("la lluvia: lector de SENAMHI con falla, sin latido o sin fila de la tarea", () => {
  const umbrales = enZona(panorama({ filas: latidos({ lluvia_nacional: { ts: hace(10), resumen: { fallas: ["umbrales"], alertas: 0 } } }) }));
  assert.equal(umbrales.lluvia.estado, "sin_revisar");
  assert.deepEqual(umbrales.lluvia.notas, [
    "SENAMHI no respondió en la última consulta de lluvia por estación: la lluvia de la última hora puede estar atrasada.",
  ]);

  const sinLatido = enZona({ ...panorama(), salud: {}, fallasFuentes: [], errores: { latido: true } });
  assert.equal(sinLatido.lluvia.estado, "sin_revisar");
  assert.deepEqual(sinLatido.lluvia.notas, [TEXTO_SIN_LATIDO]);

  const filas = latidos().filter((l) => l.servicio !== "lluvia_nacional");
  const sinFila = enZona(panorama({ filas }));
  assert.equal(sinFila.lluvia.estado, "sin_revisar");
  assert.deepEqual(sinFila.lluvia.notas, []);

  // desactualizada sin texto del latido: la nota se arma con la hora de la última revisión
  const p = panorama();
  const tarde = enZona({ ...p, lluviaDesactualizada: true, lluviaActualizada: "2026-12-10T14:05:00.000Z" });
  assert.equal(tarde.lluvia.estado, "sin_revisar");
  assert.deepEqual(tarde.lluvia.notas, ["SIFEC no actualiza la lluvia de la última hora desde las 09:05."]);
});

test("fallasDe: por código, por latido viejo de su tarea y el worker caído solo si su tarea cayó", () => {
  const viejo = { ts: hace(8 * 60), resumen: { fallas: [] } };
  // avisos y pronóstico caídos (worker parcial): la ingesta sigue
  const p = panorama({ filas: latidos({ avisos: viejo, pronostico: viejo }) });
  assert.ok(p.fallasFuentes.some((f) => f.codigo === "sifec"));
  assert.deepEqual(fallasDe(p, FUENTES_ALERTAS.rios), []);
  assert.deepEqual(fallasDe(p, { servicios: ["avisos"], codigos: [] }).length, 1);
  // los avisos hidrológicos de SENAMHI
  const hidro = panorama({ filas: latidos({ rios: { ts: hace(20), resumen: { fallas: ["lista"] } } }) });
  assert.equal(fallasDe(hidro, FUENTES_ALERTAS.hidro).length, 1);
  assert.match(fallasDe(hidro, FUENTES_ALERTAS.hidro)[0], /^SIFEC no pudo leer los avisos hidrológicos de SENAMHI/);
  assert.deepEqual(fallasDe(null, FUENTES_ALERTAS.rios), []);
});

test("solo avisos: la lista principal no dice nada (los avisos tienen su sección)", () => {
  assert.deepEqual(vacioAlertas({ tipo: "avisos", revision: enZona(panorama()), zona: "mia", depto: "Cajamarca" }), { mostrar: false });
});

test("faltaMedicionRio: sin lectura de ANA o sin nivel de alerta, con los estados reales de zonaRio", () => {
  const caudal = { estacion: "Mashcón", rio: "Mashcón", unidad: "m3/s", umbral_alerta: 40, umbral_emergencia: 60 };
  // sin fila de ANA para la estación
  assert.equal(faltaMedicionRio(estadoZona({ caudal: null })).etiqueta, "Sin medición de ANA");
  // fila sin valor (ANA no envió la lectura)
  assert.equal(faltaMedicionRio(estadoZona({ caudal: { ...caudal, valor: null } })).etiqueta, "Sin medición de ANA");
  // con lectura pero sin nivel de alerta publicado
  assert.deepEqual(faltaMedicionRio(estadoZona({ caudal: { ...caudal, valor: 12, umbral_alerta: null, umbral_emergencia: null } })), {
    etiqueta: "Sin nivel de alerta de ANA",
    falta: "ANA no publica un nivel de alerta para su estación",
  });
  // con lectura y nivel de alerta: la medición sirve
  assert.equal(faltaMedicionRio(estadoZona({ caudal: { ...caudal, valor: 12 } })), null);
  assert.equal(faltaMedicionRio(null).etiqueta, "Sin medición de ANA");
});

test("con p.listos (usePanorama): 'en camino' es lo que todavía no terminó", () => {
  const base = panorama();
  // los caudales en camino: el país espera, aunque el latido ya esté
  const camino = enPais({ ...base, listos: { latido: true, caudales: false }, frescura: { ana: { ultima: null } } });
  assert.equal(camino.rios.estado, "cargando");
  assert.equal(camino.lluvia.estado, "ok");
  // la zona sin motivo (con alertas de otro tipo) y sin ríos conocidos: espera los caudales
  assert.equal(enZona({ ...base, riosConocidos: 0, riosConDato: 0, listos: { latido: true } }).rios.estado, "cargando");
  // el latido en camino: la lluvia espera
  assert.equal(enPais({ ...base, listos: { caudales: true } }).lluvia.estado, "cargando");
  // el latido terminó sin filas ni error: no se sabe si se revisó, sin nota
  const sinFilas = enPais({ ...base, salud: {}, fallasFuentes: [], listos: { caudales: true, latido: true } });
  assert.deepEqual(sinFilas.lluvia, { estado: "sin_revisar", notas: [] });
  // los caudales terminaron con error y sin ninguna lectura de antes
  const fallo = enPais({ ...base, listos: { caudales: true, latido: true }, errores: { caudales: true }, frescura: { ana: { ultima: null } } });
  assert.deepEqual(fallo.rios, { estado: "sin_revisar", notas: [TEXTO_CONSULTA_RIOS] });
  // con lecturas de antes, un error al actualizar no tapa lo que ya se revisó
  assert.equal(enPais({ ...base, listos: { caudales: true, latido: true }, errores: { caudales: true } }).rios.estado, "ok");
});

test("todo el país: p.anaAtrasada de usePanorama manda", () => {
  const base = panorama();
  assert.equal(enPais({ ...base, anaAtrasada: true }).rios.estado, "sin_revisar");
  assert.equal(enPais({ ...base, anaAtrasada: false }).rios.estado, "ok");
});

test("Loreto con solo la estación de vaciante medida: la lluvia se revisa por lluviaZona, no 'sin nada que revisar'", () => {
  // frasesEstado (lib/nivel.js): motivo "solo_bajas"; usePanorama: Enapu medida y 1 estación de lluvia revisada
  const base = { motivoSinDato: "solo_bajas", riosConocidos: 0, riosConDato: 0, riosBajas: 1 };
  const r = enZona(panorama({ ...base, lluviaZona: { estaciones: 1, revisada: true, cargando: false } }), "Loreto");
  assert.equal(r.rios.estado, "sin_vigilancia");
  assert.equal(r.lluvia.estado, "ok");
  // antes (motivo "sin_cobertura"): "SIFEC no tiene ríos ni estaciones de lluvia que revisar en Loreto"
  assert.equal(vacioAlertas({ revision: r, zona: "mia", depto: "Loreto" }).titulo, "No hay alertas de lluvia medida en Loreto");
  // la lluvia todavía en consulta, sin revisar o sin estaciones
  assert.equal(enZona(panorama({ ...base, lluviaZona: { estaciones: 0, revisada: false, cargando: true } }), "Loreto").lluvia.estado, "cargando");
  assert.equal(enZona(panorama({ ...base, lluviaZona: { estaciones: 0, revisada: false, cargando: false } }), "Loreto").lluvia.estado, "sin_revisar");
  assert.equal(enZona(panorama({ ...base, lluviaZona: { estaciones: 0, revisada: true, cargando: false } }), "Loreto").lluvia.estado, "sin_vigilancia");
  // sin lluviaZona no se sabe: sin revisar, nunca "no hay"
  assert.equal(enZona(panorama(base), "Loreto").lluvia.estado, "sin_revisar");
  // Tamshiyacu (de crecida) sin valor: los ríos quedan sin revisar
  assert.equal(enZona(panorama({ ...base, riosConocidos: 1, lluviaZona: { estaciones: 1, revisada: true } }), "Loreto").rios.estado, "sin_revisar");
});

test("el relevo de ANA detenido: los ríos sin revisar, con la nota que culpa a SIFEC", () => {
  // la PC del Perú no escribe desde las 05:00 y la ingesta de Railway no llega a ANA
  const filas = [...latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:2026-12-10"], caudal: null } } }), { servicio: "ana", ts: hace(7 * 60), resumen: { fallas: [], caudal: 120 } }];
  const p = panorama({ filas, anaUltima: hace(7 * 60), motivoSinDato: "rios_sin_medicion", anaDesde: hace(7 * 60), riosConDato: 0 });
  const nota = "SIFEC no actualiza los ríos de ANA desde las 05:00.";
  assert.deepEqual(enZona(p).rios, { estado: "sin_revisar", notas: [nota] });
  const pais = enPais({ ...p, anaAtrasada: undefined });
  assert.deepEqual(pais.rios, { estado: "sin_revisar", notas: [nota] });
  assert.ok(!notasAlertas(pais).some((t) => t.startsWith("ANA no respondió")));
});
