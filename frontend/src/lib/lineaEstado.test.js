import test from "node:test";
import assert from "node:assert/strict";
import { lineaEstado } from "./lineaEstado.js";

const HOY = "2026-12-18";
const A_LAS = (hhmm, dia = HOY) => `${dia}T${hhmm}:00-05:00`;

test("todo bien: 'Actualizado HH:MM', sin 'en vivo'", () => {
  const l = lineaEstado({ actualizado: A_LAS("18:48") }, HOY);
  assert.deepEqual(l, { tipo: "ok", texto: "Actualizado 18:48" });
  assert.equal(lineaEstado({ actualizado: A_LAS("18:48", "2026-12-17") }, HOY).texto, "Actualizado 17 dic 18:48");
});

test("mientras llega el latido: consultando, y si no llegó, que falló", () => {
  assert.deepEqual(lineaEstado({}, HOY), { tipo: "consultando", texto: "Consultando datos…" });
  assert.equal(lineaEstado({ errores: { latido: true } }, HOY).tipo, "fallo");
});

test("sin conexión: dice de cuándo es lo que se ve", () => {
  assert.equal(
    lineaEstado({ sinConexion: true, actualizado: A_LAS("18:48"), ultimoOk: A_LAS("19:11") }, HOY).texto,
    "Sin conexión con los datos: lo que ves es de las 19:11"
  );
  assert.equal(lineaEstado({ sinConexion: true }, HOY).texto, "Sin conexión con los datos");
});

test("atrasado: por desactualizado o porque SIFEC no late", () => {
  assert.deepEqual(lineaEstado({ actualizado: A_LAS("15:10"), desactualizado: true }, HOY), {
    tipo: "atrasado",
    texto: "Sin actualizar desde las 15:10",
  });
  assert.equal(
    lineaEstado({ actualizado: A_LAS("15:10"), fallasFuentes: [{ codigo: "sifec", texto: "…" }] }, HOY).texto,
    "Sin actualizar desde las 15:10"
  );
});

test("las alertas no se pudieron actualizar: lo dice con la hora de lo que se ve", () => {
  assert.deepEqual(lineaEstado({ actualizado: A_LAS("18:48"), errores: { alertas: true }, ultimoOk: A_LAS("18:40") }, HOY), {
    tipo: "fallo",
    texto: "No se pudo actualizar: lo que ves es de las 18:40",
  });
  // otra consulta menor que falló no cambia la línea
  assert.equal(lineaEstado({ actualizado: A_LAS("18:48"), errores: { lluviaAhora: true } }, HOY).tipo, "ok");
});

test("ANA no respondió: actualizado, con la falla al lado", () => {
  assert.deepEqual(lineaEstado({ actualizado: A_LAS("18:48"), fallasFuentes: [{ codigo: "ana" }, { codigo: "avisos" }] }, HOY), {
    tipo: "ana",
    texto: "Actualizado 18:48 · ANA no respondió",
  });
});

test("el relevo de ANA detenido: la falla es de SIFEC, no 'ANA no respondió'", () => {
  assert.deepEqual(lineaEstado({ actualizado: A_LAS("18:48"), fallasFuentes: [{ codigo: "relevo" }] }, HOY), {
    tipo: "ana",
    texto: "Actualizado 18:48 · SIFEC no actualiza los ríos de ANA",
  });
  // con el worker detenido manda "Sin actualizar"
  assert.equal(lineaEstado({ actualizado: A_LAS("15:10"), desactualizado: true, fallasFuentes: [{ codigo: "relevo" }] }, HOY).tipo, "atrasado");
});

test("corte largo de ANA: 'sin caudales de ANA', sin decir de quién es la falla", () => {
  // la falla de ANA de lib/salud.js con `larga` (más de 30 h sin lecturas en el país)
  assert.deepEqual(lineaEstado({ actualizado: A_LAS("23:23"), fallasFuentes: [{ codigo: "ana", larga: true }] }, HOY), {
    tipo: "ana",
    texto: "Actualizado 23:23 · sin caudales de ANA",
  });
  // p.anaLarga de usePanorama, aunque la falla no esté anotada
  assert.equal(lineaEstado({ actualizado: A_LAS("23:23"), anaLarga: true }, HOY).texto, "Actualizado 23:23 · sin caudales de ANA");
  // un corte corto sigue diciendo que ANA no respondió
  assert.equal(lineaEstado({ actualizado: A_LAS("23:23"), fallasFuentes: [{ codigo: "ana" }] }, HOY).texto, "Actualizado 23:23 · ANA no respondió");
  // el relevo detenido (falla de SIFEC) y el worker atrasado mandan
  assert.equal(
    lineaEstado({ actualizado: A_LAS("23:23"), anaLarga: true, fallasFuentes: [{ codigo: "relevo" }] }, HOY).texto,
    "Actualizado 23:23 · SIFEC no actualiza los ríos de ANA"
  );
  assert.equal(lineaEstado({ actualizado: A_LAS("15:10"), desactualizado: true, anaLarga: true }, HOY).tipo, "atrasado");
});
