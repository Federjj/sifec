import test from "node:test";
import assert from "node:assert/strict";
import { COLGADA_MS, cache, cached, filas, olvidar, olvidarCache, siExiste, todas, vigente } from "./consultaCache.js";
import { TOPE_TOTAL_MS } from "./redTope.js";

test("cached: la misma clave dentro del TTL es una sola llamada (deduplica aunque se pida en paralelo)", async () => {
  olvidarCache();
  let llamadas = 0;
  const fn = () => {
    llamadas++;
    return Promise.resolve([{ a: 1 }]);
  };
  const [x, y] = await Promise.all([cached("k", fn, 1000), cached("k", fn, 1000)]);
  assert.equal(llamadas, 1);
  assert.equal(x, y); // la misma promesa resuelta: el mismo arreglo
  await cached("k", fn, 1000);
  assert.equal(llamadas, 1);
});

test("cached: vencido el TTL vuelve a pedir, y un error no se queda cacheado", async () => {
  olvidarCache();
  let llamadas = 0;
  const fn = () => Promise.resolve(++llamadas);
  assert.equal(await cached("t", fn, 0), 1);
  assert.equal(await cached("t", fn, 0), 2); // TTL 0: siempre vencido

  let falla = true;
  const inestable = () => (falla ? Promise.reject(new Error("red")) : Promise.resolve("ok"));
  await assert.rejects(cached("e", inestable, 60_000));
  falla = false;
  assert.equal(await cached("e", inestable, 60_000), "ok"); // el error anterior no bloqueó la clave
  // un error lanzado sin promesa tampoco se queda (ni rompe a quien llama)
  await assert.rejects(cached("s", () => {
    throw new Error("sync");
  }, 60_000));
  assert.equal(cache.has("s"), false);
});

test("cached: una consulta colgada no se sirve más allá de COLGADA_MS, ni con TTL infinito", async () => {
  olvidarCache();
  let rechazar;
  const colgada = () => new Promise((_, r) => (rechazar = r));
  const p1 = cached("c", colgada, Infinity);
  assert.equal(cached("c", colgada, Infinity), p1); // recién pedida: se comparte
  assert.equal(vigente("c", Infinity), true);
  cache.get("c").t -= TOPE_TOTAL_MS + 1; // una descarga lenta pero viva (dentro del tope) se sigue compartiendo
  assert.equal(vigente("c", Infinity), true);
  assert.equal(cached("c", colgada, Infinity), p1);
  cache.get("c").t -= COLGADA_MS - TOPE_TOTAL_MS; // pasaron más de COLGADA_MS sin respuesta
  assert.equal(vigente("c", Infinity), false);
  const p2 = cached("c", () => Promise.resolve("nueva"), Infinity);
  assert.notEqual(p2, p1);
  assert.equal(await p2, "nueva");
  // cuando la colgada por fin falla, no borra la entrada nueva
  rechazar(new Error("tarde"));
  await assert.rejects(p1);
  assert.equal(cache.has("c"), true);
  assert.equal(await cached("c", () => Promise.resolve("otra"), Infinity), "nueva");
  // una ya resuelta se sirve todo su TTL aunque sea vieja
  cache.get("c").t -= 10 * COLGADA_MS;
  assert.equal(await cached("c", () => Promise.resolve("otra"), Infinity), "nueva");
});

test("olvidar: la próxima consulta de esa clave va a la red", async () => {
  olvidarCache();
  let n = 0;
  const fn = () => Promise.resolve(++n);
  assert.equal(await cached("o", fn, 60_000), 1);
  olvidar("o");
  assert.equal(await cached("o", fn, 60_000), 2);
  olvidar("no-existe"); // no falla
});

test("filas y siExiste: desenvuelven PostgREST y una vista ausente da null (otros errores suben)", async () => {
  assert.deepEqual(await filas(Promise.resolve({ data: [1, 2], error: null })), [1, 2]);
  assert.deepEqual(await filas(Promise.resolve({ data: null, error: null })), []);
  await assert.rejects(filas(Promise.resolve({ data: null, error: { code: "42501" } })));
  assert.equal(await siExiste(() => Promise.reject({ code: "PGRST205" })), null);
  assert.equal(await siExiste(() => Promise.reject({ code: "42P01" })), null);
  await assert.rejects(siExiste(() => Promise.reject({ code: "42501" })));
  assert.deepEqual(await siExiste(() => Promise.resolve([7])), [7]);
});

test("todas: pide por páginas de 1000 con range y junta las filas", async () => {
  const rangos = [];
  const armar = () => ({
    range: (a, b) => {
      rangos.push([a, b]);
      const n = a === 0 ? 1000 : 3;
      return Promise.resolve({ data: Array.from({ length: n }, (_, i) => a + i), error: null });
    },
  });
  const out = await todas(armar);
  assert.equal(out.length, 1003);
  assert.deepEqual(rangos, [
    [0, 999],
    [1000, 1999],
  ]);
});

import { conColumnaOpcional } from "./consultaCache.js";

test("conColumnaOpcional: pide la columna nueva y, si la base todavía no la tiene, sigue sin ella en toda la sesión", async () => {
  const pedidos = [];
  const sinOrigen = async (cols) => {
    pedidos.push(cols);
    if (cols.includes("origen")) throw Object.assign(new Error("column caudal_actual.origen does not exist"), { code: "42703" });
    return [{ estacion: "Mashcón" }];
  };
  assert.deepEqual(await conColumnaOpcional("prueba_sin_origen", sinOrigen, "estacion,valor", "origen"), [{ estacion: "Mashcón" }]);
  assert.deepEqual(pedidos, ["estacion,valor,origen", "estacion,valor"]);
  // la siguiente ya no la pide
  await conColumnaOpcional("prueba_sin_origen", sinOrigen, "estacion,valor", "origen");
  assert.deepEqual(pedidos.slice(2), ["estacion,valor"]);
  // con la columna, una sola consulta; otro error no se tapa
  const conOrigen = async (cols) => [{ cols }];
  assert.deepEqual(await conColumnaOpcional("prueba_con_origen", conOrigen, "estacion,valor", "origen"), [{ cols: "estacion,valor,origen" }]);
  const caida = async () => {
    throw Object.assign(new Error("sin red"), { code: "PGRST000" });
  };
  await assert.rejects(conColumnaOpcional("prueba_caida", caida, "estacion", "origen"), /sin red/);
});
