import test from "node:test";
import assert from "node:assert/strict";
import {
  anaUltimaCapa, avisosSinConfirmar, corteLargoCapa, fallaPrincipal, fallasCapa, notaConFallas, notaSinAvisos, notaZonasConFallas, pronosticoSinLeer,
} from "./saludCapas.js";

// 18 dic 2026, 19:19 en Lima (00:19 UTC del 19): el latido que vio la auditoría
const AHORA = Date.parse("2026-12-19T00:19:00Z");
const TS = "2026-12-19T00:19:00Z";
const hace = (min) => new Date(AHORA - min * 60_000).toISOString();
const latido = (servicio, fallas = [], ts = TS, extra = {}) => ({ servicio, ts, resumen: { fallas, ...extra } });
const BIEN = [latido("ingesta"), latido("avisos"), latido("rios"), latido("pronostico"), latido("lluvia_nacional")];
const con = (...cambios) => BIEN.map((l) => cambios.find((c) => c.servicio === l.servicio) ?? l);

// la lectura de ANA más nueva de la capa: de hace 1 h (al día)
const AL_DIA = { anaUltima: hace(60), ahora: AHORA };

test("sin latido o con todo bien no hay nada que decir", () => {
  assert.deepEqual(fallasCapa(null, "avisos", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa([], "rio", AL_DIA), []);
  assert.deepEqual(fallasCapa(null, "zona", AL_DIA), []);
  assert.deepEqual(fallasCapa(BIEN, "avisos", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa(BIEN, "rio", AL_DIA), []);
  assert.deepEqual(fallasCapa(BIEN, "zona", AL_DIA), []);
  assert.deepEqual(fallasCapa(BIEN, "otra", { ahora: AHORA }), []);
  // sin ninguna lectura de ANA en la capa no está "todo bien", con latido o sin él
  assert.deepEqual(fallasCapa(BIEN, "rio", { ahora: AHORA }), [{ codigo: "ana", texto: "No llegan datos nuevos de ANA." }]);
  assert.deepEqual(fallasCapa([], "rio", { ahora: AHORA }), [{ codigo: "ana", texto: "No llegan datos nuevos de ANA." }]);
  assert.equal(pronosticoSinLeer(null, AHORA), false);
  assert.equal(pronosticoSinLeer(BIEN, AHORA), false);
});

test("sin latido (no llegó o su consulta falló) decide la hora de ANA: ni calma ni culpas (titular.py ana_caida)", () => {
  // antes: [] y la capa de zonas quedaba en "Ningún río vigilado tiene señales ahora." con ANA de hace 7 h
  for (const latidos of [null, []]) {
    for (const capa of ["rio", "zona"]) {
      assert.deepEqual(fallasCapa(latidos, capa, { anaUltima: hace(2 * 60), ahora: AHORA }), [], `${capa} 2 h`);
      assert.deepEqual(fallasCapa(latidos, capa, { anaUltima: hace(7 * 60), ahora: AHORA }), [
        { codigo: "ana", texto: "No llegan datos nuevos de ANA desde las 12:19." },
      ]);
      assert.deepEqual(fallasCapa(latidos, capa, { anaUltima: hace(40 * 60), ahora: AHORA }), [
        { codigo: "ana", texto: "Los caudales de ANA no llegan a SIFEC desde el 17 dic." },
      ]);
    }
    // los avisos no dependen de ANA: sin latido no se dice nada (avisosSinConfirmar lo cubre)
    assert.deepEqual(fallasCapa(latidos, "avisos", { anaUltima: hace(7 * 60), ahora: AHORA }), []);
    // el corte largo de los popups, también por la hora
    assert.equal(corteLargoCapa(latidos, { anaUltima: hace(40 * 60), ahora: AHORA }), true);
    assert.equal(corteLargoCapa(latidos, { anaUltima: hace(7 * 60), ahora: AHORA }), false);
  }
  const f = fallasCapa(null, "zona", { anaUltima: hace(7 * 60), ahora: AHORA });
  assert.equal(
    notaZonasConFallas("Ningún río vigilado tiene señales ahora.", { sinSenales: true, fallas: f }),
    "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. No llegan datos nuevos de ANA desde las 12:19."
  );
});

test("el lector de avisos falló (latido del 18 dic): la capa lo dice y no afirma que no hay avisos", () => {
  const l = con(latido("avisos", ["tabla"]));
  const f = fallasCapa(l, "avisos", { ahora: AHORA });
  assert.equal(f.length, 1);
  assert.equal(f[0].codigo, "avisos");
  // con el día, como "Tu zona ahora" y Alertas (lib/salud.js conDia)
  assert.equal(f[0].texto, "SIFEC no pudo leer los avisos de SENAMHI en su última revisión (hoy 19:19): puede haber avisos nuevos que no se muestran.");
  assert.equal(fallaPrincipal(f), true);
  assert.equal(notaSinAvisos("hoy", f), f[0].texto);
  assert.doesNotMatch(notaSinAvisos("hoy", f), /No hay avisos/);
  // la capa de ríos no lo repite; la de zonas sí (los avisos de lluvia son señales de la zona)
  assert.deepEqual(fallasCapa(l, "rio", AL_DIA), []);
  assert.equal(fallasCapa(l, "zona", AL_DIA).length, 1);
});

test("sin latido de los avisos la capa no afirma 'No hay avisos': dice lo que SIFEC tiene", () => {
  assert.equal(avisosSinConfirmar(null, AHORA), true); // no se pudo pedir el latido
  assert.equal(avisosSinConfirmar(BIEN.filter((l) => l.servicio !== "avisos"), AHORA), true); // la tarea no corrió
  assert.equal(avisosSinConfirmar(BIEN, AHORA), false);
  assert.equal(
    notaSinAvisos("hoy", [], { sinConfirmar: true }),
    "SIFEC no tiene avisos de SENAMHI para hoy. No se pudo comprobar cuándo los revisó por última vez."
  );
  assert.equal(notaSinAvisos("hoy", []), "No hay avisos de SENAMHI para hoy.");
  // con el lector caído manda la falla
  const f = fallasCapa(con(latido("avisos", ["tabla"])), "avisos", { ahora: AHORA });
  assert.equal(notaSinAvisos("hoy", f, { sinConfirmar: true }), f[0].texto);
});

test("cada capa de avisos dice de qué avisos no hay; sin `de`, el texto de siempre", () => {
  assert.equal(notaSinAvisos("hoy", [], { de: "de lluvia" }), "No hay avisos de SENAMHI de lluvia para hoy.");
  assert.equal(
    notaSinAvisos("mañana", [], { de: "de calor, frío ni viento" }),
    "No hay avisos de SENAMHI de calor, frío ni viento para mañana."
  );
  assert.equal(
    notaSinAvisos("hoy", [], { sinConfirmar: true, de: "de lluvia" }),
    "SIFEC no tiene avisos de SENAMHI de lluvia para hoy. No se pudo comprobar cuándo los revisó por última vez."
  );
  // con el lector caído manda la falla, también con `de`
  const f = fallasCapa(con(latido("avisos", ["tabla"])), "avisos", { ahora: AHORA });
  assert.equal(notaSinAvisos("hoy", f, { de: "de lluvia" }), f[0].texto);
});

test("la capa de temperatura y viento: el lector de avisos sí, el aviso de lluvia de 24 h no", () => {
  assert.deepEqual(fallasCapa(BIEN, "avisosClima", { ahora: AHORA }), []);
  const caido = fallasCapa(con(latido("avisos", ["tabla"])), "avisosClima", { ahora: AHORA });
  assert.deepEqual(caido.map((x) => x.codigo), ["avisos"]);
  assert.equal(fallaPrincipal(caido), true);
  assert.deepEqual(fallasCapa(con(latido("avisos", ["lluvia24h"])), "avisosClima", { ahora: AHORA }), []);
});

test("con fallando_desde se dice desde cuándo", () => {
  const l = con(latido("avisos", ["tabla"], TS, { fallando_desde: hace(5 * 60) }));
  assert.match(fallasCapa(l, "avisos", { ahora: AHORA })[0].texto, /desde las 14:19:/);
});

test("solo el aviso de 24 h no se pudo leer: 'no hay avisos' sigue valiendo para el resto", () => {
  const l = con(latido("avisos", ["lluvia24h"]));
  const f = fallasCapa(l, "avisos", { ahora: AHORA });
  assert.deepEqual(f.map((x) => x.codigo), ["aviso24h"]);
  assert.equal(fallaPrincipal(f), false);
  const nota = notaSinAvisos("mañana", f);
  assert.match(nota, /^No hay avisos de SENAMHI para mañana\. SIFEC no pudo leer el aviso de SENAMHI de lluvia para las próximas 24 h/);
});

test("avisos hidrológicos ilegibles (lista_rara): ríos y zonas lo dicen; la zona queda sin revisar", () => {
  const l = con(latido("rios", ["lista_rara"]));
  const rio = fallasCapa(l, "rio", AL_DIA);
  assert.equal(rio.length, 1);
  assert.equal(rio[0].texto, "SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión (hoy 19:19): puede haber avisos de crecida que no se muestran.");
  assert.deepEqual(fallasCapa(l, "avisos", { ahora: AHORA }), []);
  const zona = fallasCapa(l, "zona", AL_DIA);
  const sin = notaZonasConFallas("Ningún río vigilado tiene señales ahora. Toca una zona para ver qué pasó antes.", { sinSenales: true, fallas: zona });
  assert.match(sin, /^Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar\. SIFEC no pudo leer los avisos hidrológicos/);
  assert.doesNotMatch(sin, /señales ahora/);
  // con señales la nota de siempre sigue, con la falla al final
  const conSenales = notaZonasConFallas("Río Mashcón: aviso hidrológico naranja de SENAMHI.", { sinSenales: false, fallas: zona });
  assert.match(conSenales, /^Río Mashcón: aviso hidrológico naranja de SENAMHI\. SIFEC no pudo leer/);
  // sin fallas, la nota queda igual
  assert.equal(notaZonasConFallas("Igual.", { sinSenales: true, fallas: [] }), "Igual.");
});

test("ANA no respondió y su última lectura es vieja: la capa de ríos dice de cuándo es el dato", () => {
  const l = con(latido("ingesta", ["ana:2026-12-18"]));
  const vieja = fallasCapa(l, "rio", { anaUltima: hace(26 * 60), ahora: AHORA });
  assert.equal(vieja.length, 1);
  assert.equal(vieja[0].codigo, "ana");
  assert.match(vieja[0].texto, /^ANA no respondió en la última actualización: la medición más nueva de sus ríos es de ayer a las 17:19\.$/);
  // sin ninguna lectura (el apagón del 2 al 17 de diciembre)
  assert.match(fallasCapa(l, "rio", { ahora: AHORA })[0].texto, /los ríos pueden estar atrasados/);
  // con una lectura de hace 1 h, otra vuelta sí trajo datos: no se dice nada
  assert.deepEqual(fallasCapa(l, "rio", { anaUltima: hace(60), ahora: AHORA }), []);
});

test("el relevo de ANA detenido: la capa de ríos culpa a SIFEC, no a ANA", () => {
  // la PC del Perú no escribe hace 7 h y la ingesta de Railway, que consulta a ANA, no llega
  const l = [...con(latido("ingesta", ["ana:2026-12-18"])), latido("ana", [], hace(7 * 60), { caudal: 120 })];
  const rio = fallasCapa(l, "rio", { anaUltima: hace(7 * 60), ahora: AHORA });
  assert.deepEqual(rio, [{ codigo: "relevo", texto: "SIFEC no actualiza los ríos de ANA desde las 12:19." }]);
  assert.deepEqual(fallasCapa(l, "zona", { anaUltima: hace(7 * 60), ahora: AHORA }).map((x) => x.codigo), ["relevo"]);
  assert.deepEqual(fallasCapa(l, "avisos", { anaUltima: hace(7 * 60), ahora: AHORA }), []);
  // con la hora en que llegó lo último de ANA (ts_captura), esa, como titular.py ana_desde
  assert.deepEqual(fallasCapa(l, "rio", { anaUltima: hace(7 * 60), anaCaptura: hace(7 * 60 - 40), ahora: AHORA }), [
    { codigo: "relevo", texto: "SIFEC no actualiza los ríos de ANA desde las 12:59." },
  ]);
  // con el relevo al día (y sin fallas) ANA sí respondió: la falla de la ingesta de Railway no cuenta
  const alDia = [...con(latido("ingesta", ["ana:2026-12-18"])), latido("ana", [], hace(30), { caudal: 120 })];
  assert.deepEqual(fallasCapa(alDia, "rio", { anaUltima: hace(60), ahora: AHORA }), []);
  // pero si no trajo nada nuevo en más de 3 h, ninguna falla lo dice y la capa sí (titular.py: "no llegan
  // datos nuevos de ANA"), sin culpar a SIFEC
  assert.deepEqual(fallasCapa(alDia, "rio", { anaUltima: hace(26 * 60), ahora: AHORA }), [
    { codigo: "ana", texto: "No llegan datos nuevos de ANA desde ayer a las 17:19." },
  ]);
});

test("ANA sin nada nuevo y ninguna falla: las capas de ríos y zonas no quedan en 'sin señales'", () => {
  // el relevo al día leyó ANA sin fallas; la ingesta de Railway no la consulta (lleva la marca del relevo)
  const relevo = latido("ana", [], hace(30), { caudal: 120 });
  const l = [...con(latido("ingesta", [], TS, { caudal: null, ana: { relevo: "pc" } })), relevo];
  const f = fallasCapa(l, "zona", { anaUltima: hace(4 * 60), ahora: AHORA });
  assert.deepEqual(f, [{ codigo: "ana", texto: "No llegan datos nuevos de ANA desde las 15:19." }]);
  assert.equal(fallaPrincipal(f), true);
  assert.equal(
    notaZonasConFallas("Ningún río vigilado tiene señales ahora.", { sinSenales: true, fallas: f }),
    "Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar. No llegan datos nuevos de ANA desde las 15:19."
  );
  assert.deepEqual(fallasCapa(l, "rio", { anaUltima: hace(4 * 60), ahora: AHORA }), f);
  // los avisos no tienen que ver
  assert.deepEqual(fallasCapa(l, "avisos", { anaUltima: hace(4 * 60), ahora: AHORA }), []);
  // sin relevo, la ingesta leyó ANA (caudal) sin fallas y no hay nada nuevo: lo mismo
  const sinRelevo = con(latido("ingesta", [], TS, { caudal: 100 }));
  assert.deepEqual(fallasCapa(sinRelevo, "rio", { anaUltima: hace(4 * 60), ahora: AHORA }).map((x) => x.codigo), ["ana"]);
  // la ingesta de Railway detenida con el relevo al día: la lluvia de 24 h no toca a la capa; ANA sí
  const ingestaParada = [...con(latido("ingesta", [], hace(8 * 60), { caudal: null, ana: { relevo: "pc" } })), relevo];
  assert.deepEqual(fallasCapa(ingestaParada, "rio", { anaUltima: hace(4 * 60), ahora: AHORA }), f);
  // si la falla es de SIFEC (la ingesta detenida sin relevo) lo dice su texto, nunca "no llegan datos de ANA"
  const parada = con(latido("ingesta", [], hace(5 * 60)));
  const g = fallasCapa(parada, "rio", { anaUltima: hace(5 * 60), ahora: AHORA });
  assert.deepEqual(g.map((x) => x.codigo), ["viejo"]);
  assert.ok(!g.some((x) => /^No llegan datos nuevos de ANA/.test(x.texto)));
  // con el worker entero caído y sin relevo, el texto de siempre
  const caido = BIEN.map((x) => ({ ...x, ts: hace(5 * 60) }));
  assert.deepEqual(fallasCapa(caido, "zona", { anaUltima: hace(5 * 60), ahora: AHORA }).map((x) => x.codigo), ["sifec"]);
  // ANA no respondió: ya lo dice su texto, sin repetir
  assert.deepEqual(fallasCapa(con(latido("ingesta", ["ana:2026-12-18"])), "rio", { anaUltima: hace(4 * 60), ahora: AHORA }).map((x) => x.codigo), ["ana"]);
  // con la edad exacta, como titular.py ana_caida: a las 3 h 2 min ya lo dice (la redondeada daba 3,0); a las 3 h justas, no
  assert.deepEqual(fallasCapa(l, "rio", { anaUltima: hace(182), ahora: AHORA }), [{ codigo: "ana", texto: "No llegan datos nuevos de ANA desde las 16:17." }]);
  assert.deepEqual(fallasCapa(l, "rio", { anaUltima: hace(180), ahora: AHORA }), []);
});

test("el worker entero sin latir: un solo texto para cada capa", () => {
  const viejo = hace(5 * 60);
  const l = BIEN.map((x) => ({ ...x, ts: viejo }));
  for (const capa of ["avisos", "rio", "zona"]) {
    const f = fallasCapa(l, capa, { ahora: AHORA });
    assert.equal(f.length, 1, capa);
    assert.equal(f[0].codigo, "sifec");
    assert.equal(f[0].texto, "SIFEC no actualiza sus datos desde las 14:19: lo que ves puede estar atrasado.");
  }
  assert.equal(pronosticoSinLeer(l, AHORA), true);
});

test("una sola tarea sin latir: el texto de esa tarea", () => {
  const l = con({ ...latido("avisos"), ts: hace(4 * 60) });
  const f = fallasCapa(l, "avisos", { ahora: AHORA });
  assert.deepEqual(f.map((x) => x.codigo), ["viejo"]);
  assert.match(f[0].texto, /^SIFEC no revisa los avisos de SENAMHI desde las 15:19: puede haber avisos nuevos que no se muestran\.$/);
  assert.equal(notaSinAvisos("hoy", f), f[0].texto);
});

test("el lector del pronóstico falló (pagina)", () => {
  assert.equal(pronosticoSinLeer(con(latido("pronostico", ["pagina"])), AHORA), true);
  assert.equal(pronosticoSinLeer(con(latido("pronostico", ["algo_menor"])), AHORA), false);
});

test("notaConFallas junta la nota y las fallas sin espacios de más", () => {
  assert.equal(notaConFallas("Uno.", [{ texto: "Dos." }, { texto: "Tres." }]), "Uno. Dos. Tres.");
  assert.equal(notaConFallas("", [{ texto: "Dos." }]), "Dos.");
  assert.equal(notaConFallas("Uno.", []), "Uno.");
});

test("notaCapa: con fallas, objeto para que el panel la muestre sin abrir la descripción", async () => {
  const { notaCapa } = await import("./saludCapas.js");
  assert.equal(notaCapa("Todo bien.", []), "Todo bien.");
  assert.deepEqual(notaCapa("Falló algo.", [{ codigo: "avisos", texto: "x" }]), { texto: "Falló algo.", estado: "falla" });
});

test("corte largo de ANA (más de 30 h sin lecturas): la capa lo dice con la fecha del país, sin 'ANA no respondió'", () => {
  // la ingesta consulta a ANA y no llega
  const l = con(latido("ingesta", ["ana:2026-12-18"]));
  const larga = fallasCapa(l, "rio", { anaUltima: "2026-12-17T05:00:00Z", ahora: AHORA });
  assert.deepEqual(larga, [{ codigo: "ana", texto: "Los caudales de ANA no llegan a SIFEC desde el 17 dic." }]);
  assert.equal(fallaPrincipal(larga), true);
  // el límite: 30 h justas, corto; 30 h y 1 min, largo
  assert.match(fallasCapa(l, "rio", { anaUltima: hace(30 * 60), ahora: AHORA })[0].texto, /^ANA no respondió en la última actualización/);
  assert.match(fallasCapa(l, "rio", { anaUltima: hace(30 * 60 + 1), ahora: AHORA })[0].texto, /^Los caudales de ANA no llegan a SIFEC desde el 17 dic\.$/);
  // ANA sin nada nuevo y sin falla anotada (el relevo al día): también el corte, no "No llegan datos nuevos de ANA"
  const relevo = latido("ana", [], hace(30), { caudal: 120 });
  const sinFalla = [...con(latido("ingesta", [], TS, { caudal: null, ana: { relevo: "pc" } })), relevo];
  assert.deepEqual(fallasCapa(sinFalla, "zona", { anaUltima: "2026-12-17T05:00:00Z", ahora: AHORA }), [
    { codigo: "ana", texto: "Los caudales de ANA no llegan a SIFEC desde el 17 dic." },
  ]);
  // el relevo detenido sigue culpando a SIFEC
  const parado = [...con(latido("ingesta", ["ana:2026-12-18"])), latido("ana", [], hace(31 * 60), { caudal: 120 })];
  assert.deepEqual(fallasCapa(parado, "rio", { anaUltima: hace(31 * 60), ahora: AHORA }).map((x) => x.codigo), ["relevo"]);
});

// producción desde el 19 dic de 2026: ANA no le responde al worker y caudal_actual (solo ayer y hoy) queda vacía
const AHORA_CORTE = Date.parse("2026-12-22T04:23:00Z"); // 21 dic, 23:23 en Lima
const CORTE = [
  latido("ingesta", ["ana:2026-12-21"], "2026-12-22T04:20:00Z"),
  latido("avisos", [], "2026-12-22T04:20:00Z"),
  latido("rios", [], "2026-12-22T04:20:00Z"),
];
// la última lectura del historial (lib/queries.js getUltimaLecturaCaudal): 19 dic 00:00 en Lima
const RESPALDO = { estacion: "Puente Ñaña", rio: "Rímac", departamento: "Lima", fecha: "2026-12-19", hora: "00:00" };

test("anaUltimaCapa: sin lecturas en caudal_actual, la última del historial; la nota dice el corte con esa fecha", async () => {
  let pedidas = 0;
  const respaldo = async () => (pedidas++, RESPALDO);
  const ultima = await anaUltimaCapa([], respaldo);
  assert.equal(ultima, "2026-12-19T05:00:00.000Z");
  assert.equal(pedidas, 1);
  // la nota de las capas de ríos y de zonas en producción: el corte con la fecha del país, sin "ANA no respondió"
  for (const capa of ["rio", "zona"]) {
    const f = fallasCapa(CORTE, capa, { anaUltima: ultima, ahora: AHORA_CORTE });
    assert.deepEqual(f, [{ codigo: "ana", texto: "Los caudales de ANA no llegan a SIFEC desde el 19 dic." }]);
  }
  // antes, sin la fecha: "ANA no respondió en la última actualización: los ríos pueden estar atrasados."
  assert.match(fallasCapa(CORTE, "rio", { ahora: AHORA_CORTE })[0].texto, /^ANA no respondió/);
  // con lecturas en caudal_actual no se pide nada: la más nueva de la capa con nivel de alerta, como siempre
  const filas = [{ fecha: "2026-12-21", hora: "20:00", valor: 3, umbral_alerta: 30 }, { fecha: "2026-12-21", hora: "22:00", valor: null, umbral_alerta: 30 }];
  assert.equal(await anaUltimaCapa(filas, respaldo), "2026-12-22T01:00:00.000Z");
  assert.equal(pedidas, 1);
  // una estación sin nivel de alerta medida hace 1 h no cuenta (titular.py SQL_ANA; lib/salud.js ultimaLecturaPais):
  // antes daba la capa al día con las que deciden el color sin medir desde hacía 7 h
  const sinUmbral = { fecha: "2026-12-21", hora: "22:30", valor: 20, umbral_alerta: null };
  assert.equal(await anaUltimaCapa([...filas, sinUmbral], respaldo), "2026-12-22T01:00:00.000Z");
  // solo esa en caudal_actual: el respaldo del historial si es anterior a ella; si no, ninguna (como usePanorama)
  assert.equal(await anaUltimaCapa([sinUmbral], respaldo), "2026-12-19T05:00:00.000Z");
  assert.equal(pedidas, 2);
  assert.equal(await anaUltimaCapa([{ ...sinUmbral, fecha: "2026-12-18" }], respaldo), null);
  // si el respaldo falla o no hay nada en el historial, null (como antes)
  assert.equal(await anaUltimaCapa([], async () => { throw new Error("sin red"); }), null);
  assert.equal(await anaUltimaCapa([], async () => null), null);
  assert.equal(await anaUltimaCapa(null), null);
});

test("corteLargoCapa: el límite de 30 h, el relevo detenido y sin latido", () => {
  const a = (horas) => new Date(AHORA_CORTE - horas * 3_600_000).toISOString();
  assert.equal(corteLargoCapa(CORTE, { anaUltima: "2026-12-19T05:00:00.000Z", ahora: AHORA_CORTE }), true);
  // 30 h justas es un corte corto (los textos de siempre); 30 h y 1 min, largo
  assert.equal(corteLargoCapa(CORTE, { anaUltima: a(30), ahora: AHORA_CORTE }), false);
  assert.equal(corteLargoCapa(CORTE, { anaUltima: new Date(AHORA_CORTE - 30 * 3_600_000 - 60_000).toISOString(), ahora: AHORA_CORTE }), true);
  // sin fecha no se sabe desde cuándo: no es largo
  assert.equal(corteLargoCapa(CORTE, { anaUltima: null, ahora: AHORA_CORTE }), false);
  // sin latido decide la hora (como usePanorama p.anaLarga); sin fecha, tampoco es largo
  assert.equal(corteLargoCapa(null, { anaUltima: a(80), ahora: AHORA_CORTE }), true);
  assert.equal(corteLargoCapa([], { anaUltima: a(80), ahora: AHORA_CORTE }), true);
  assert.equal(corteLargoCapa(null, { anaUltima: a(30), ahora: AHORA_CORTE }), false);
  assert.equal(corteLargoCapa(null, { anaUltima: null, ahora: AHORA_CORTE }), false);
  // el relevo de ANA detenido: la falla es de SIFEC ("SIFEC no actualiza los ríos de ANA..."), no un corte de ANA
  const parado = [...CORTE, latido("ana", [], a(70), { caudal: 120 })];
  assert.equal(corteLargoCapa(parado, { anaUltima: a(71), ahora: AHORA_CORTE }), false);
  // coincide con la nota de la capa
  assert.match(fallasCapa(CORTE, "rio", { anaUltima: a(31), ahora: AHORA_CORTE })[0].texto, /^Los caudales de ANA no llegan a SIFEC/);
  assert.match(fallasCapa(CORTE, "rio", { anaUltima: a(30), ahora: AHORA_CORTE })[0].texto, /^ANA no respondió/);
});
