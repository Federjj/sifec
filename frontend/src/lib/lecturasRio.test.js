import test from "node:test";
import assert from "node:assert/strict";
import { estacionesQueFaltan, juntarUltimas, ultimaDeCadaEstacion } from "./lecturasRio.js";

const fila = (estacion, fecha, hora) => ({ estacion, rio: "Huallaga", fecha, hora, valor: 1 });

test("la última lectura de cada estación: la primera de cada una (vienen de la más nueva a la más vieja)", () => {
  const filas = [fila("Taruca", "2026-12-18", "07:00"), fila("Tingo María", "2026-12-18", "06:00"), fila("TARUCA", "2026-12-17", "23:00"), fila("Tingo Maria", "2026-12-17", "22:00")];
  assert.deepEqual(
    ultimaDeCadaEstacion(filas).map((c) => `${c.estacion} ${c.hora}`),
    ["Taruca 07:00", "Tingo María 06:00"]
  );
  assert.deepEqual(ultimaDeCadaEstacion(null), []);
  assert.deepEqual(ultimaDeCadaEstacion([{ estacion: null }]), []);
});

test("estaciones del trazo que el tope de la consulta del río dejó fuera", () => {
  const unicas = [fila("Taruca", "2026-12-18", "07:00"), fila("Tingo María", "2026-12-18", "06:00")];
  assert.deepEqual(estacionesQueFaltan(unicas, ["Lagunas", "Taruca", "Tingo Maria", "Lagunas", "", null]), ["Lagunas"]);
  assert.deepEqual(estacionesQueFaltan(unicas, []), []);
  assert.deepEqual(estacionesQueFaltan([], ["Lagunas"]), ["Lagunas"]);
});

test("juntar: sin repetir, de la más nueva a la más vieja y dentro de la ventana", () => {
  const unicas = [fila("Taruca", "2026-12-18", "07:00"), fila("Tingo María", "2026-12-10", "06:00")];
  const extra = [fila("Lagunas", "2026-12-12", "9:00"), null, fila("Vieja", "2026-09-01", "10:00"), fila("Taruca", "2026-12-01", "01:00")];
  assert.deepEqual(
    juntarUltimas(unicas, extra, "2026-10-19").map((c) => c.estacion),
    ["Taruca", "Lagunas", "Tingo María"]
  );
  // sin ventana entra también la vieja
  assert.equal(juntarUltimas(unicas, extra).length, 4);
  assert.deepEqual(juntarUltimas([], []), []);
});
