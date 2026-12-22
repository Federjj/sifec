import test from "node:test";
import assert from "node:assert/strict";
import { QUE_CAPA, conError, etiquetaBotonCapas, resumenCapas, textoFalloCapa } from "./estadoCapas.js";

const capa = (id, defaultVisible = false, label = id) => ({ id, defaultVisible, label });
const CAPAS = [capa("avisos", true), capa("pronostico", true), capa("rio", true), capa("nowcast"), capa("satelite")];

test("textoFalloCapa: en palabras, con el verbo en su número, y atrasada si queda lo de antes", () => {
  assert.equal(textoFalloCapa(capa("avisos"), "error"), "No se pudieron cargar los avisos de lluvia de SENAMHI.");
  assert.equal(textoFalloCapa(capa("pronostico"), "error"), "No se pudo cargar el pronóstico por localidad.");
  assert.equal(
    textoFalloCapa(capa("pronostico"), "atrasada"),
    "No se pudo actualizar el pronóstico por localidad: lo que ves puede estar atrasado."
  );
  assert.equal(textoFalloCapa(capa("otra", false, "Capa nueva"), "error"), "No se pudo cargar la capa «Capa nueva».");
  assert.equal(textoFalloCapa(capa("rio")), "No se pudieron cargar los ríos.");
});

test("cada capa del mapa tiene su frase", async () => {
  // las ids reales de map/layers (sin importar Leaflet: se leen del texto de cada archivo; un
  // archivo puede traer más de una capa, como avisos.js con la de temperatura y viento)
  const { readdir, readFile } = await import("node:fs/promises");
  const dir = new URL("./layers/", import.meta.url);
  const ids = [];
  for (const f of await readdir(dir)) {
    if (!f.endsWith(".js") || f === "index.js") continue;
    for (const m of (await readFile(new URL(f, dir), "utf8")).matchAll(/\n {2}id: "([^"]+)"/g)) ids.push(m[1]);
  }
  assert.ok(ids.length >= 16, `solo ${ids.length} capas`);
  assert.ok(ids.includes("avisosClima"), "falta la capa de avisos de temperatura y viento");
  for (const id of ids) assert.ok(QUE_CAPA[id], `falta QUE_CAPA.${id}`);
});

test("las capas nuevas o cambiadas dicen qué no se pudo cargar", () => {
  assert.equal(textoFalloCapa(capa("avisosClima"), "error"), "No se pudieron cargar los avisos de temperatura y viento.");
  assert.equal(textoFalloCapa(capa("huaycos"), "error"), "No se pudo cargar el aviso de posibles huaicos.");
  assert.equal(
    textoFalloCapa(capa("huaycos"), "atrasada"),
    "No se pudo actualizar el aviso de posibles huaicos: lo que ves puede estar atrasado."
  );
});

test("etiquetaBotonCapas", () => {
  assert.equal(etiquetaBotonCapas(0), "Capas del mapa");
  assert.equal(etiquetaBotonCapas(), "Capas del mapa");
  assert.equal(etiquetaBotonCapas(2), "Capas del mapa (2 con error)");
});

test("resumenCapas: cuenta solo las encendidas; avisa por las que arrancan encendidas", () => {
  const visible = { avisos: true, pronostico: true, rio: true, nowcast: true, satelite: false };
  const estados = { avisos: "error", pronostico: "cargando", rio: "listo", nowcast: "atrasada", satelite: "error" };
  const r = resumenCapas(CAPAS, visible, estados);
  assert.deepEqual(r.conError, ["avisos", "nowcast"]);
  assert.equal(r.cargando, 1);
  assert.equal(r.progreso, 3 / 4);
  // nowcast no arranca encendida: su fallo se ve en el botón y en el panel, no sobre el mapa
  assert.deepEqual(r.avisos, [{ id: "avisos", estado: "error", texto: "No se pudieron cargar los avisos de lluvia de SENAMHI." }]);
  assert.equal(conError("atrasada"), true);
  assert.equal(conError("cargando"), false);
});

test("resumenCapas: el aviso cerrado no vuelve mientras el estado sea el mismo", () => {
  const visible = { avisos: true };
  assert.deepEqual(resumenCapas(CAPAS, visible, { avisos: "error" }, { avisos: "error" }).avisos, []);
  // si después de cerrarlo la capa cargó algo y volvió a fallar el refresco, es otro aviso
  assert.equal(resumenCapas(CAPAS, visible, { avisos: "atrasada" }, { avisos: "error" }).avisos.length, 1);
});

test("resumenCapas: sin capas encendidas o sin estados todavía", () => {
  assert.deepEqual(resumenCapas(CAPAS, {}, {}), { conError: [], cargando: 0, progreso: 1, avisos: [] });
  const r = resumenCapas(CAPAS, { avisos: true, rio: true }, {});
  assert.equal(r.cargando, 0);
  assert.equal(r.progreso, 1);
});
