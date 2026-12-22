import test from "node:test";
import assert from "node:assert/strict";
import { fallaPrincipal, fallasHidroSenamhi, notaCapa, notaConFallas } from "./saludCapas.js";

// 19 dic 2026, 12:07 en Lima (17:07 UTC): la última vuelta de 'hidrometria' fue a las 11:30
const AHORA = Date.parse("2026-12-19T17:07:00Z");
const TS = "2026-12-19T16:30:00Z";
const latido = (servicio, fallas = [], ts = TS, extra = {}) => ({ servicio, ts, resumen: { fallas, ...extra } });
const NUCLEO = ["ingesta", "avisos", "rios", "pronostico", "lluvia_nacional"].map((s) => latido(s));
const hace = (h) => new Date(AHORA - h * 3_600_000).toISOString();

test("fallasHidroSenamhi: sin latido, sin el de la tarea o con todo bien no dice nada", () => {
  assert.deepEqual(fallasHidroSenamhi(null, { ahora: AHORA }), []);
  assert.deepEqual(fallasHidroSenamhi([], { ahora: AHORA }), []);
  assert.deepEqual(fallasHidroSenamhi(NUCLEO, { ahora: AHORA }), []);
  assert.deepEqual(fallasHidroSenamhi([...NUCLEO, latido("hidrometria")], { ahora: AHORA }), []);
});

test("fallasHidroSenamhi: la lista de estaciones caída es falla principal; sin valores o con un nivel raro, menor", () => {
  const lista = fallasHidroSenamhi([...NUCLEO, latido("hidrometria", ["estaciones"])], { ahora: AHORA });
  assert.deepEqual(lista, [
    { codigo: "hidro_lista", texto: "SIFEC no pudo leer la red hidrométrica de SENAMHI en su última revisión (hoy 11:30): las lecturas pueden estar atrasadas." },
  ]);
  assert.equal(fallaPrincipal(lista), true);

  const conDesde = fallasHidroSenamhi([latido("hidrometria", ["estaciones"], TS, { fallando_desde: hace(3) })], { ahora: AHORA });
  assert.match(conDesde[0].texto, /SENAMHI desde las 09:07: las lecturas/);

  const menores = fallasHidroSenamhi([latido("hidrometria", ["reporte", "nivel"])], { ahora: AHORA });
  assert.deepEqual(menores.map((f) => f.codigo), ["hidro_valores", "hidro_nivel"]);
  assert.match(menores[0].texto, /las lecturas nuevas traen solo el nivel de alerta\.$/);
  assert.match(menores[1].texto, /^SIFEC no reconoce el nivel de alerta de algunas estaciones de SENAMHI en su última revisión \(hoy 11:30\): quedan sin nivel\.$/);
  assert.equal(fallaPrincipal(menores), false);
  // la nota los dice igual, sin marcar la capa como caída
  assert.equal(notaCapa(notaConFallas("Nota.", menores), fallaPrincipal(menores) ? menores : []), `Nota. ${menores[0].texto} ${menores[1].texto}`);

  // con el día, como los demás lectores (lib/salud.js textoFalla con conDia): una revisión de ayer dice "ayer"
  // (a las 00:10 del 19, la vuelta de las 23:30 del 18)
  const deAyer = fallasHidroSenamhi([latido("hidrometria", ["estaciones"], "2026-12-19T04:30:00Z")], { ahora: Date.parse("2026-12-19T05:10:00Z") });
  assert.match(deAyer[0].texto, /en su última revisión \(ayer 23:30\): las lecturas/);

  const tablas = fallasHidroSenamhi([latido("hidrometria", ["migracion"])], { ahora: AHORA });
  assert.deepEqual(tablas, [{ codigo: "hidro_tablas", texto: "SIFEC todavía no guarda la red hidrométrica de SENAMHI." }]);
  assert.equal(fallaPrincipal(tablas), true);
});

test("fallasHidroSenamhi: la tarea parada dice desde cuándo; con el worker entero caído, el texto de siempre", () => {
  // 3 vueltas de 60 min sin latido
  const parada = fallasHidroSenamhi([...NUCLEO, latido("hidrometria", [], hace(4))], { ahora: AHORA });
  assert.deepEqual(parada, [
    { codigo: "hidro_viejo", texto: "SIFEC no actualiza la red hidrométrica de SENAMHI desde las 08:07: las lecturas pueden estar atrasadas." },
  ]);
  assert.equal(fallaPrincipal(parada), true);
  // con el latido viejo no se repiten sus fallas de entonces
  assert.equal(fallasHidroSenamhi([latido("hidrometria", ["reporte"], hace(5))], { ahora: AHORA })[0].codigo, "hidro_viejo");

  const caido = ["ingesta", "avisos", "rios", "pronostico", "lluvia_nacional", "hidrometria"].map((s) => latido(s, [], hace(5)));
  const f = fallasHidroSenamhi(caido, { ahora: AHORA });
  assert.equal(f.length, 1);
  assert.equal(f[0].codigo, "sifec");
  assert.match(f[0].texto, /^SIFEC no actualiza sus datos desde las 07:07: lo que ves puede estar atrasado\.$/);
});
