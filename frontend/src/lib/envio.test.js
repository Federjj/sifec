import { test } from "node:test";
import assert from "node:assert/strict";
import { MARGEN_NUEVO_MS, buscarNuevo } from "./envio.js";
import { MARGEN_RELOJ_MS } from "./red.js";

const ENVIO = Date.parse("2026-12-18T15:00:00Z");
const hace = (ms) => new Date(ENVIO - ms).toISOString();
const despues = (ms) => new Date(ENVIO + ms).toISOString();
const fila = (id, texto, creado_en) => ({ id, report_id: "r1", texto, creado_en });

test("buscarNuevo: el comentario nuevo, único y creado desde el envío, se da por recuperado", () => {
  const filas = [fila("a", "gracias", hace(60 * 60_000)), fila("b", "gracias", despues(800))];
  const r = buscarNuevo(filas, { texto: "gracias" }, { conocidos: ["a"], desdeMs: ENVIO });
  assert.deepEqual(r, { fila: filas[1], incierto: false });
});

test("buscarNuevo: un 'gracias' igual que ya estaba en la lista no pasa por el recién enviado", () => {
  // antes: el mismo texto en los últimos 10 minutos bastaba, y uno de otra persona daba el propio por enviado
  const filas = [fila("a", "gracias", hace(5 * 60_000))];
  assert.deepEqual(buscarNuevo(filas, { texto: "gracias" }, { conocidos: ["a"], desdeMs: ENVIO }), { fila: null, incierto: false });
});

test("buscarNuevo: sin los ids conocidos nunca se da por recuperado (puede ser de otra persona)", () => {
  const filas = [fila("b", "gracias", despues(800))];
  assert.deepEqual(buscarNuevo(filas, { texto: "gracias" }, { desdeMs: ENVIO }), { fila: null, incierto: true });
  // y sin ninguno igual, no llegó
  assert.deepEqual(buscarNuevo([fila("c", "otra cosa", despues(800))], { texto: "gracias" }, { desdeMs: ENVIO }), {
    fila: null,
    incierto: false,
  });
});

test("buscarNuevo: dos nuevos iguales o uno que llegó antes de lo esperado quedan en duda", () => {
  const dos = [fila("b", "ok", despues(500)), fila("c", "ok", despues(900))];
  assert.deepEqual(buscarNuevo(dos, { texto: "ok" }, { conocidos: [], desdeMs: ENVIO }), { fila: null, incierto: true });
  // creado 5 min "antes" del envío: el reloj del celular adelantado, u otra persona que no estaba en la lista
  const antes = [fila("d", "ok", hace(5 * 60_000))];
  assert.ok(5 * 60_000 > MARGEN_NUEVO_MS && 5 * 60_000 < MARGEN_RELOJ_MS);
  assert.deepEqual(buscarNuevo(antes, { texto: "ok" }, { conocidos: [], desdeMs: ENVIO }), { fila: null, incierto: true });
  // uno nuevo y otro igual de hace 5 min que no estaba en la lista: tampoco se puede elegir
  assert.deepEqual(buscarNuevo([...antes, fila("e", "ok", despues(500))], { texto: "ok" }, { conocidos: [], desdeMs: ENVIO }), {
    fila: null,
    incierto: true,
  });
});

test("buscarNuevo: lo de hace más de 10 minutos, de otro texto o sin fecha no cuenta", () => {
  const filas = [
    fila("a", "ok", hace(MARGEN_RELOJ_MS + 1000)),
    fila("b", "Ok", despues(500)),
    { id: "c", texto: "ok", creado_en: null },
  ];
  assert.deepEqual(buscarNuevo(filas, { texto: "ok" }, { conocidos: [], desdeMs: ENVIO }), { fila: null, incierto: false });
  assert.deepEqual(buscarNuevo(null, { texto: "ok" }, { conocidos: [], desdeMs: ENVIO }), { fila: null, incierto: false });
});

test("buscarNuevo: null y \"\" cuentan igual en los campos", () => {
  const filas = [{ id: "m", contenido: "", creado_en: despues(100) }];
  assert.equal(buscarNuevo(filas, { contenido: null }, { conocidos: [], desdeMs: ENVIO }).fila, filas[0]);
});
