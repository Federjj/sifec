import test from "node:test";
import assert from "node:assert/strict";
import { esperandoPagina, esperarPagina, recargarPorChunk } from "./recargaChunk.js";

test("recarga por chunk: una vez, con red y solo si alguien espera la página", () => {
  assert.equal(recargarPorChunk({ esperando: true, enLinea: true, yaRecargo: false }), true);
  assert.equal(recargarPorChunk({ esperando: true, enLinea: undefined, yaRecargo: false }), true); // sin dato de red
  assert.equal(recargarPorChunk({ esperando: false, enLinea: true }), false); // una precarga en segundo plano
  assert.equal(recargarPorChunk({ esperando: true, enLinea: false }), false); // sin red, recargar no sirve
  assert.equal(recargarPorChunk({ esperando: true, enLinea: true, yaRecargo: true }), false); // nunca en bucle
  assert.equal(recargarPorChunk(), false);
});

test("esperar una página: cuenta cada marco de carga una sola vez", () => {
  assert.equal(esperandoPagina(), false);
  const fin1 = esperarPagina();
  const fin2 = esperarPagina();
  assert.equal(esperandoPagina(), true);
  fin1();
  fin1(); // repetir no descuenta de más
  assert.equal(esperandoPagina(), true);
  fin2();
  assert.equal(esperandoPagina(), false);
});
