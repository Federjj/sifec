import test from "node:test";
import assert from "node:assert/strict";
import { REINTENTOS_MS, cargar, huellaDe } from "./cargaCapa.js";

// Carga y dibujo de una capa (lo que hace MapView por cada capa): grupo, mapa y acomodo de mentira.
function nuevoCtx(ids = ["zona"]) {
  const notas = [];
  const estados = [];
  const ctx = {
    map: { hasLayer: () => true },
    groups: Object.fromEntries(
      ids.map((id) => {
        const g = { capas: [], clearLayers: () => void (g.capas = []), getLayers: () => g.capas };
        return [id, g];
      })
    ),
    acomodo: { capa: () => ({ limpiar: () => {} }) },
    cargadas: new Set(),
    ultimaCarga: {},
    opcionCargada: {},
    huella: {},
    turno: {},
    dibujo: {},
    timers: {},
    opciones: {},
    estado: {},
    vivo: true,
    nota: (id, texto) => void notas.push([id, texto]),
    marcar: (id, estado) => void estados.push([id, estado]),
  };
  return { ctx, notas, estados };
}

// una capa que dibuja una cosa por carga y guarda el `avisar` de cada dibujo (avisar devuelve false si su
// dibujo ya no está a la vista; si llega, lo que devuelva onNota)
function nuevaCapa(datos) {
  const capa = {
    id: "zona",
    dibujos: 0,
    avisos: [],
    datos,
    load: async () => {
      if (capa.datos instanceof Error) throw capa.datos;
      return capa.datos;
    },
    render(group, d, { avisar }) {
      capa.dibujos += 1;
      capa.avisos.push(avisar);
      group.capas.push({ d });
      return `nota del dibujo ${capa.dibujos}`;
    },
  };
  return capa;
}
const esperar = () => new Promise((r) => setTimeout(r, 0));
const ultimaNota = (notas) => notas.at(-1)?.[1];

test("una recarga con los mismos datos no vuelve a dibujar, y la nota del dibujo a la vista sigue llegando", async () => {
  const { ctx, notas } = nuevoCtx();
  const capa = nuevaCapa({ rios: ["Piura"] });
  cargar(ctx, capa);
  await esperar();
  assert.equal(capa.dibujos, 1);
  assert.equal(ultimaNota(notas), "nota del dibujo 1");
  // la recarga de cada 5 min trae lo mismo: no se redibuja (no se cierra el popup abierto)
  cargar(ctx, capa);
  await esperar();
  cargar(ctx, capa);
  await esperar();
  assert.equal(capa.dibujos, 1);
  // la persona mueve el mapa: la capa avisa su nota nueva con el `avisar` de su dibujo, que sigue a la vista
  assert.notEqual(capa.avisos[0]("Zonas estimadas con el relieve de 4 ríos a la vista"), false);
  assert.equal(ultimaNota(notas), "Zonas estimadas con el relieve de 4 ríos a la vista");
});

test("con otros datos se vuelve a dibujar: el avisar del dibujo anterior ya no llega", async () => {
  const { ctx, notas } = nuevoCtx();
  const capa = nuevaCapa({ v: 1 });
  cargar(ctx, capa);
  await esperar();
  capa.datos = { v: 2 };
  cargar(ctx, capa);
  await esperar();
  assert.equal(capa.dibujos, 2);
  assert.equal(capa.avisos[0]("nota vieja"), false);
  assert.notEqual(ultimaNota(notas), "nota vieja");
  assert.notEqual(capa.avisos[1]("nota nueva"), false);
  assert.equal(ultimaNota(notas), "nota nueva");
});

test("con la carga de otra opción en vuelo, el dibujo de la opción anterior ya no avisa", async () => {
  const { ctx, notas } = nuevoCtx();
  const capa = nuevaCapa({ v: 1 });
  ctx.opciones.zona = "a";
  cargar(ctx, capa);
  await esperar();
  ctx.opciones.zona = "b";
  capa.load = () => new Promise(() => {}); // no responde todavía
  cargar(ctx, capa);
  assert.equal(ultimaNota(notas), "Cargando…");
  assert.equal(capa.avisos[0]("nota de la opción a"), false);
  assert.equal(ultimaNota(notas), "Cargando…");
});

test("si la recarga falla, el dibujo que queda no tapa la nota de la falla y la próxima carga buena vuelve a dibujar", async (t) => {
  t.mock.method(console, "error", () => {});
  const { ctx, notas, estados } = nuevoCtx();
  const capa = nuevaCapa({ v: 1 });
  cargar(ctx, capa);
  await esperar();
  capa.datos = new Error("sin conexión");
  cargar(ctx, capa, REINTENTOS_MS.length); // ya sin reintentos
  await esperar();
  assert.equal(ultimaNota(notas), "No se pudo actualizar esta capa: lo que ves es de la carga anterior.");
  assert.deepEqual(estados.at(-1), ["zona", "atrasada"]);
  assert.equal(capa.avisos[0]("Zonas a la vista"), false, "la falla sigue a la vista con su Reintentar");
  assert.equal(ultimaNota(notas), "No se pudo actualizar esta capa: lo que ves es de la carga anterior.");
  // vuelve la conexión con los mismos datos de antes: se dibuja otra vez y su nota reemplaza a la de la falla
  capa.datos = { v: 1 };
  cargar(ctx, capa);
  await esperar();
  assert.equal(capa.dibujos, 2);
  assert.equal(ultimaNota(notas), "nota del dibujo 2");
  assert.deepEqual(estados.at(-1), ["zona", "listo"]);
  assert.notEqual(capa.avisos[1]("Zonas a la vista"), false);
  assert.equal(ultimaNota(notas), "Zonas a la vista");
});

test("huellaDe: la opción y el JSON de los datos; null si no se puede o es muy grande", () => {
  assert.equal(huellaDe({ a: 1 }, "x"), 'x|{"a":1}');
  assert.equal(huellaDe({ a: 1 }), '|{"a":1}');
  const ciclo = {};
  ciclo.yo = ciclo;
  assert.equal(huellaDe(ciclo), null);
  assert.equal(huellaDe({ s: "x".repeat(500_000) }), null);
});
