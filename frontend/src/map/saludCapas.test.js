import test from "node:test";
import assert from "node:assert/strict";
import { avisosSinConfirmar, fallaPrincipal, fallasCapa, notaConFallas, notaSinAvisos, notaZonasConFallas, pronosticoSinLeer } from "./saludCapas.js";

// 18 dic 2026, 19:19 en Lima (00:19 UTC del 19): el latido que vio la auditoría
const AHORA = Date.parse("2026-12-19T00:19:00Z");
const TS = "2026-12-19T00:19:00Z";
const hace = (min) => new Date(AHORA - min * 60_000).toISOString();
const latido = (servicio, fallas = [], ts = TS, extra = {}) => ({ servicio, ts, resumen: { fallas, ...extra } });
const BIEN = [latido("ingesta"), latido("avisos"), latido("rios"), latido("pronostico"), latido("lluvia_nacional")];
const con = (...cambios) => BIEN.map((l) => cambios.find((c) => c.servicio === l.servicio) ?? l);

test("sin latido o con todo bien no hay nada que decir", () => {
  assert.deepEqual(fallasCapa(null, "avisos", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa([], "rio", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa(BIEN, "avisos", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa(BIEN, "rio", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa(BIEN, "zona", { ahora: AHORA }), []);
  assert.deepEqual(fallasCapa(BIEN, "otra", { ahora: AHORA }), []);
  assert.equal(pronosticoSinLeer(null, AHORA), false);
  assert.equal(pronosticoSinLeer(BIEN, AHORA), false);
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
  assert.deepEqual(fallasCapa(l, "rio", { ahora: AHORA }), []);
  assert.equal(fallasCapa(l, "zona", { ahora: AHORA }).length, 1);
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
  const rio = fallasCapa(l, "rio", { ahora: AHORA });
  assert.equal(rio.length, 1);
  assert.equal(rio[0].texto, "SIFEC no pudo leer los avisos hidrológicos de SENAMHI en su última revisión (hoy 19:19): puede haber avisos de crecida que no se muestran.");
  assert.deepEqual(fallasCapa(l, "avisos", { ahora: AHORA }), []);
  const zona = fallasCapa(l, "zona", { ahora: AHORA });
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
  // con el relevo al día (y sin fallas) ANA sí respondió: la falla de la ingesta de Railway no cuenta
  const alDia = [...con(latido("ingesta", ["ana:2026-12-18"])), latido("ana", [], hace(30), { caudal: 120 })];
  assert.deepEqual(fallasCapa(alDia, "rio", { anaUltima: hace(26 * 60), ahora: AHORA }), []);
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
