import test from "node:test";
import assert from "node:assert/strict";
import { anaAtrasada, fallasDeSalud, saludDeLatidos } from "./salud.js";
import { estadoZona } from "./zonaRio.js";
import { fallasCapa } from "../map/saludCapas.js";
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
  // 9 días sin lecturas en el país: el corte largo, con la fecha del país y sin "ANA no respondió"; la
  // razón de la zona la dice p.local
  assert.deepEqual(r.rios.notas, ["Los caudales de ANA no llegan a SIFEC desde el 1 dic."]);

  const todo = vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(todo.titulo, "No hay alertas de lluvia medida en Cajamarca");
  assert.equal(todo.texto, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 1 dic.");
  // la nota ya va en el texto: la página no la repite arriba de la lista
  assert.deepEqual(todo.dice, ["Los caudales de ANA no llegan a SIFEC desde el 1 dic."]);

  const rios = vacioAlertas({ tipo: "rios", revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(rios.titulo, "Sin alertas registradas en Cajamarca");
  assert.equal(rios.texto, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 1 dic.");

  // con alertas de otro tipo en la zona (motivo null) también se ve: ríos conocidos sin dato
  const conOtras = enZona({ ...p, motivoSinDato: null });
  assert.equal(conOtras.rios.estado, "sin_revisar");
  assert.equal(enZona({ ...p, motivoSinDato: null, anaDesde: null }).rios.estado, "sin_revisar");
});

test("corte corto de ANA (menos de 30 h): los textos de siempre", () => {
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const u = hace(5 * 60); // 07:00
  const p = panorama({ filas, anaUltima: u, motivoSinDato: "rios_sin_medicion", anaDesde: u, riosConDato: 0 });
  const r = enZona(p);
  assert.equal(r.rios.estado, "sin_revisar");
  assert.equal(r.rios.corte, undefined);
  assert.deepEqual(r.rios.notas, ["ANA no respondió en la última actualización: la medición más nueva de sus ríos es de las 07:00."]);
  const todo = vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(todo.texto, "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.");
  assert.equal(todo.dice, undefined);
  assert.equal(
    vacioAlertas({ tipo: "rios", revision: r, zona: "mia", depto: "Cajamarca" }).texto,
    "SIFEC no pudo revisar los ríos: puede haber alertas que no se muestran."
  );
});

test("el límite de las 30 h: hasta 30 h el corte es corto; desde 30 h y 1 min, largo", () => {
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const con = (u) => enZona(panorama({ filas, anaUltima: u, motivoSinDato: "rios_sin_medicion", anaDesde: u, riosConDato: 0 })).rios;
  const justo = con(hace(30 * 60));
  assert.equal(justo.corte, undefined);
  assert.match(justo.notas[0], /^ANA no respondió en la última actualización/);
  const pasado = con(hace(30 * 60 + 1));
  assert.deepEqual(pasado.notas, ["Los caudales de ANA no llegan a SIFEC desde el 9 dic."]);
  assert.equal(pasado.corte.lista, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 9 dic.");
  // p.anaLarga (usePanorama) manda
  assert.equal(enZona({ ...panorama({ filas, anaUltima: hace(30 * 60 + 1), motivoSinDato: "rios_sin_medicion", riosConDato: 0 }), anaLarga: false }).rios.corte, undefined);
});

test("corte largo de ANA: una sola mención en la página, con una sola fecha", () => {
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const p = panorama({ filas, anaUltima: ANA_1DIC, motivoSinDato: "rios_sin_medicion", anaDesde: "2026-11-30T20:00:00.000Z", riosConDato: 0 });
  const r = enZona(p);
  const vacio = vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" });
  // lo que la página muestra con la lista vacía: las notas sin lo que ya dice el texto, y el texto
  const arriba = notasAlertas(r).filter((t) => !(vacio.dice ?? []).includes(t));
  const vista = [...arriba, vacio.titulo, vacio.texto].join(" ");
  assert.equal(vista.match(/ANA/g).length, 1);
  assert.doesNotMatch(vista, /ANA no respondió|SIFEC no pudo revisar los ríos/);
  assert.doesNotMatch(vista, /30 nov/);
  // la lluvia también sin revisar: lo suyo va aparte, sin volver a nombrar a ANA
  const ambas = vacioAlertas({ revision: { ...r, lluvia: { estado: "sin_revisar", notas: [] } }, zona: "mia", depto: "Cajamarca" });
  assert.equal(ambas.titulo, "Sin alertas registradas en Cajamarca");
  assert.equal(
    ambas.texto,
    "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 1 dic. SIFEC no pudo revisar la lluvia medida: puede haber alertas de lluvia medida que no se muestran."
  );
  // la lluvia revisada y los ríos no: "No hay alertas de lluvia medida" con el corte
  const conLluvia = vacioAlertas({ revision: { ...r, lluvia: { estado: "ok", notas: [] } }, zona: "mia", depto: "Cajamarca" });
  assert.equal(conLluvia.titulo, "No hay alertas de lluvia medida en Cajamarca");
  assert.equal(conLluvia.texto, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 1 dic.");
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
  // 9 días sin lecturas: el corte largo
  const r = enPais(panorama({ filas, anaUltima: ANA_1DIC }));
  assert.equal(r.rios.estado, "sin_revisar");
  assert.deepEqual(r.rios.notas, ["Los caudales de ANA no llegan a SIFEC desde el 1 dic."]);
  const v = vacioAlertas({ revision: r, zona: "pais" });
  assert.equal(v.titulo, "No hay alertas de lluvia medida");
  assert.equal(v.texto, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 1 dic.");
  // 5 h: un corte corto, como siempre
  const corto = enPais(panorama({ filas, anaUltima: hace(5 * 60) }));
  assert.equal(vacioAlertas({ revision: corto, zona: "pais" }).texto, "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.");
  // ANA sin nada nuevo y sin falla anotada: "No llegan datos nuevos de ANA..." en un corte corto; en uno largo, el corte
  assert.deepEqual(enPais(panorama({ anaUltima: hace(5 * 60) })).rios.notas, ["No llegan datos nuevos de ANA desde las 07:00."]);
  assert.deepEqual(enPais(panorama({ anaUltima: ANA_1DIC })).rios.notas, ["Los caudales de ANA no llegan a SIFEC desde el 1 dic."]);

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
  // en un corte largo de ANA, la estación con la fecha de su propia última lectura, sin "hace"
  const viejaFila = { ...caudal, valor: 12, fecha: "2026-12-08", hora: "18:00" };
  const vieja = estadoZona({ caudal: viejaFila, ahora: new Date(AHORA), corteLargo: true });
  assert.deepEqual(faltaMedicionRio(vieja), {
    etiqueta: "Sin medición de ANA",
    falta: "ANA no tiene una medición reciente de su estación",
    estacion: "Estación Mashcón (ANA): sin datos desde el 8 dic 18:00",
  });
  // sin fila de hoy (caudal_actual vacía): la última lectura de su estación en el historial, o sin fecha
  const sinFila = estadoZona({ caudal: null, ahora: new Date(AHORA), corteLargo: true, estacion: "Mashcón", ultima: "2026-12-08T23:00:00.000Z" });
  assert.equal(faltaMedicionRio(sinFila).estacion, "Estación Mashcón (ANA): sin datos desde el 8 dic 18:00");
  assert.equal(faltaMedicionRio(estadoZona({ caudal: null, ahora: new Date(AHORA), corteLargo: true, estacion: "Mashcón" })).estacion, "Estación Mashcón (ANA): sin medición reciente");
  // un corte corto (o el relevo detenido): como siempre, sin la estación
  assert.equal(faltaMedicionRio(estadoZona({ caudal: viejaFila, ahora: new Date(AHORA) })).estacion, undefined);
  assert.equal(faltaMedicionRio(estadoZona({ caudal: null, ahora: new Date(AHORA), estacion: "Mashcón" })).estacion, undefined);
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

test("todo el país con ANA sin nada nuevo y sin falla anotada: la nota nombra a ANA, como la capa de ríos", () => {
  const relevo = { servicio: "ana", ts: hace(30), resumen: { fallas: [], caudal: 120 } };
  const nota = "No llegan datos nuevos de ANA desde las 08:00.";
  // el relevo al día leyó ANA sin fallas, o la ingesta sí la leyó: ninguna falla lo dice
  for (const filas of [[...latidos(), relevo], latidos(), [...latidos({ ingesta: { ts: hace(8 * 60), resumen: { fallas: [] } } }), relevo]]) {
    const r = enPais(panorama({ filas, anaUltima: hace(240) }));
    assert.deepEqual(r.rios, { estado: "sin_revisar", notas: [nota] });
    // el mismo texto de la capa de ríos del mapa
    assert.ok(fallasCapa(filas, "rio", { anaUltima: hace(240), ahora: AHORA }).some((f) => f.texto === nota));
  }
  // sin ninguna lectura del país: sin hora
  const sinNada = enPais(panorama({ filas: [...latidos(), relevo], anaUltima: null, listos: { caudales: true, latido: true } }));
  assert.deepEqual(sinNada.rios, { estado: "sin_revisar", notas: ["No llegan datos nuevos de ANA."] });
  // la ingesta detenida sin el relevo: la falla es de SIFEC y ya la dice su nota (no se culpa a ANA)
  const parada = enPais(panorama({ filas: latidos({ ingesta: { ts: hace(240), resumen: { fallas: [] } } }), anaUltima: hace(250) }));
  assert.equal(parada.rios.notas.length, 1);
  assert.match(parada.rios.notas[0], /^SIFEC no actualiza los ríos de ANA desde las /);
  // ANA no respondió: su nota, sin repetir
  const sinRespuesta = enPais(panorama({ filas: latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } }), anaUltima: hace(240) }));
  assert.equal(sinRespuesta.rios.notas.length, 1);
  assert.match(sinRespuesta.rios.notas[0], /^ANA no respondió en la última actualización/);
  // con datos de hace 2 h 50 min, nada
  assert.deepEqual(enPais(panorama({ filas: [...latidos(), relevo], anaUltima: hace(170) })).rios, { estado: "ok", notas: [] });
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

test("el relevo comunitario detenido: los ríos sin revisar, con la nota de los teléfonos (ni SIFEC ni ANA)", () => {
  // los teléfonos con la app SIFEC no confirman los caudales de ANA desde las 05:00 y la ingesta de Railway no llega a ANA;
  // la tarea del relevo comunitario dice que hoy faltan teléfonos
  const comunidad = { servicio: "ana", ts: hace(7 * 60), resumen: { fallas: [], caudal: 120, fuente: "comunidad" } };
  const tarea = { servicio: "ana_comunidad", ts: hace(5), resumen: { fallas: [], sin_telefonos: true } };
  const filas = [...latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:2026-12-10"], caudal: null } } }), comunidad, tarea];
  const p = panorama({ filas, anaUltima: hace(7 * 60), motivoSinDato: "rios_sin_medicion", anaDesde: hace(7 * 60), riosConDato: 0 });
  const nota = "Ningún teléfono con la app SIFEC confirma los caudales de ANA desde las 05:00.";
  assert.deepEqual(enZona(p).rios, { estado: "sin_revisar", notas: [nota] });
  const pais = enPais({ ...p, anaAtrasada: undefined });
  assert.deepEqual(pais.rios, { estado: "sin_revisar", notas: [nota] });
  assert.ok(!notasAlertas(pais).some((t) => /^(ANA no respondió|SIFEC no)/.test(t)));
  // la capa de ríos del mapa dice lo mismo
  assert.deepEqual(fallasCapa(filas, "rio", { anaUltima: hace(7 * 60), ahora: AHORA }), [{ codigo: "relevo", texto: nota }]);
});

test("corte largo de la zona sola (ANA llega al resto del país): lo mismo que el del país, con la fecha de la zona", () => {
  // el país al día (su lectura más nueva, de hace 40 min); Cajamarca sin datos desde el 8 dic a las 14:00 (46 h)
  const desde = "2026-12-08T19:00:00.000Z";
  const p = panorama({ motivoSinDato: "rios_sin_medicion", anaDesde: desde, riosConDato: 0 });
  assert.deepEqual(p.fallasFuentes, []);
  const r = enZona(p);
  assert.equal(r.rios.estado, "sin_revisar");
  const nota = "En Cajamarca, los caudales de ANA no llegan a SIFEC desde el 8 dic.";
  assert.deepEqual(r.rios.notas, [nota]);
  assert.deepEqual(r.rios.corte, { nota, lista: "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 8 dic." });
  // la lista vacía: antes "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran."
  const todo = vacioAlertas({ revision: r, zona: "mia", depto: "Cajamarca" });
  assert.equal(todo.titulo, "No hay alertas de lluvia medida en Cajamarca");
  assert.equal(todo.texto, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 8 dic.");
  assert.deepEqual(todo.dice, [nota]);
  // una sola mención en la página
  const arriba = notasAlertas(r).filter((t) => !(todo.dice ?? []).includes(t));
  assert.equal([...arriba, todo.titulo, todo.texto].join(" ").match(/ANA/g).length, 1);
  // con alertas de otro tipo en la zona (motivo null), también; p.anaLargaZona (lib/nivel.js) manda
  assert.deepEqual(enZona({ ...p, motivoSinDato: null }).rios.corte, r.rios.corte);
  assert.equal(enZona({ ...p, anaLargaZona: true }).rios.corte.nota, nota);
  assert.equal(enZona({ ...p, anaLargaZona: false }).rios.corte, undefined);
  // en todo el país ANA llega: no cuenta
  assert.equal(enPais(p).rios.estado, "ok");
  // hasta 30 h, los textos de siempre
  const corto = enZona(panorama({ motivoSinDato: "rios_sin_medicion", anaDesde: hace(30 * 60), riosConDato: 0 }));
  assert.equal(corto.rios.corte, undefined);
  assert.equal(vacioAlertas({ revision: corto, zona: "mia", depto: "Cajamarca" }).texto, "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.");
  // con ANA atrasada en todo el país manda el corte del país (con su fecha), no el de la zona
  const filas = latidos({ ingesta: { ts: hace(20), resumen: { fallas: ["ana:timeout"] } } });
  const pais = enZona(panorama({ filas, anaUltima: ANA_1DIC, motivoSinDato: "rios_sin_medicion", anaDesde: "2026-11-30T20:00:00.000Z", riosConDato: 0 }));
  assert.deepEqual(pais.rios.notas, ["Los caudales de ANA no llegan a SIFEC desde el 1 dic."]);
});

test("sin latido (no llegó o su consulta falló): decide la hora de ANA, con una nota que no culpa a nadie", () => {
  for (const filas of [[], latidosSinAna()]) {
    // el país con su lectura más nueva de hace 7 h: antes, "no hay alertas de ríos" (sin latido no se afirmaba el atraso)
    const p7 = panorama({ filas, anaUltima: hace(7 * 60) });
    assert.equal(p7.fallasFuentes.some((f) => ["ana", "relevo", "viejo"].includes(f.codigo)), false);
    const pais = enPais({ ...p7, anaAtrasada: undefined });
    assert.equal(pais.rios.estado, "sin_revisar");
    assert.deepEqual(pais.rios.notas, ["No llegan datos nuevos de ANA desde las 05:00."]);
    // de hace 40 h: el corte largo
    const p40 = enPais({ ...panorama({ filas, anaUltima: hace(40 * 60) }), anaAtrasada: undefined });
    assert.deepEqual(p40.rios.notas, ["Los caudales de ANA no llegan a SIFEC desde el 8 dic."]);
    // de hace 2 h: al día
    assert.equal(enPais({ ...panorama({ filas, anaUltima: hace(2 * 60) }), anaAtrasada: undefined }).rios.estado, "ok");
  }
});

// el latido de las tareas de SENAMHI, sin la ingesta ni el relevo de ANA
function latidosSinAna() {
  return latidos().filter((l) => l.servicio !== "ingesta");
}

// Los avisos de SENAMHI sin leer (su lector parado): lib/nivel.js deja la zona en "sin_dato" (motivo
// "avisos_sin_leer", como titular.py y la tarjeta). La página Alertas y su botón siguen sin afirmar calma.
import { lectorFalla } from "./salud.js";
import { frasesEstado } from "./nivel.js";
import { TEXTO_SIN_REVISAR, botonAlertas } from "./botonAlertas.js";

test("avisos de SENAMHI sin leer: la zona queda sin_dato; la lista dice lo revisado y el botón no dice 'No hay alertas ahora'", () => {
  const filas = latidos({ avisos: { ts: hace(25), resumen: { fallas: ["tabla"] } } });
  const salud = saludDeLatidos(filas, AHORA);
  assert.equal(lectorFalla(salud, "avisos"), true);
  // como usePanorama: frasesEstado con avisosCaidos = lectorFalla(salud, "avisos")
  const cob = { riosConocidos: 3, riosConDato: 3, lluvia: 2, lluviaFuera: 40, lluviaRevisada: true, avisosCaidos: lectorFalla(salud, "avisos") };
  const f = frasesEstado([], "Cajamarca", cob, false, { hoy: HOY, ahora: AHORA });
  assert.equal(f.nivelLocal, "sin_dato");
  assert.equal(f.motivoSinDato, "avisos_sin_leer");
  const p = panorama({ filas, nivelLocal: f.nivelLocal, motivoSinDato: f.motivoSinDato, local: f.local, cuantasTotal: 0 });
  // la lista (ríos y lluvia medida, que sí se revisaron) dice lo mismo que con la calma de antes; los avisos
  // tienen su sección, que dice que no se pudieron leer
  const antes = panorama({ filas, nivelLocal: "normal", motivoSinDato: null, local: f.local, cuantasTotal: 0 });
  assert.deepEqual(enZona(p), enZona(antes));
  assert.deepEqual(vacioAlertas({ revision: enZona(p), zona: "mia", depto: "Cajamarca" }), vacioAlertas({ revision: enZona(antes), zona: "mia", depto: "Cajamarca" }));
  // el botón de la tarjeta: "Sin alertas registradas, pero no todo se pudo revisar"
  assert.deepEqual(botonAlertas(p, { ahora: AHORA }), { texto: TEXTO_SIN_REVISAR, estado: "duda", activo: false });
  // con el lector al día, la calma de siempre
  const bien = frasesEstado([], "Cajamarca", { ...cob, avisosCaidos: false }, false, { hoy: HOY, ahora: AHORA });
  assert.equal(bien.nivelLocal, "normal");
  assert.equal(botonAlertas(panorama({ nivelLocal: bien.nivelLocal, cuantasTotal: 0 }), { ahora: AHORA }).estado, "ninguna");
});
