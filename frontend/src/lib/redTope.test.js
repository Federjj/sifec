import { test } from "node:test";
import assert from "node:assert/strict";
import {
  TOPE_AUTH_MS,
  TOPE_BOTON_MS,
  TOPE_INACTIVO_MS,
  TOPE_TOTAL_MS,
  aLoSumo,
  errorDeTope,
  fetchConTopes,
  topeSupabase,
} from "./redTope.js";
import { TOPE_LECTURA_MS, TOPE_SUBIDA_MS, esErrorDeRed } from "./red.js";

const URL_REST = "https://x.supabase.co/rest/v1/caudal_actual?select=*";
const cod = new TextEncoder();
const texto = (s) => cod.encode(s);

// un cuerpo que entrega `trozos` y después se queda quieto (cerrar = false) o termina
function cuerpo(trozos, { cerrar = true } = {}) {
  return new ReadableStream({
    start(c) {
      for (const t of trozos) c.enqueue(texto(t));
      if (cerrar) c.close();
    },
  });
}

// un cuerpo que gotea: un byte cada `cadaMs`, sin terminar nunca
function goteo(cadaMs) {
  let id = null;
  return new ReadableStream({
    start(c) {
      id = setInterval(() => c.enqueue(texto(".")), cadaMs);
    },
    cancel() {
      clearInterval(id);
    },
  });
}

const tope = (t) => () => t;

test("topeSupabase: PostgREST con tope de cabeceras, de cuerpo quieto y total; Storage y Auth sin tope de cabeceras", () => {
  assert.deepEqual(topeSupabase(URL_REST), { primeraMs: TOPE_LECTURA_MS, inactivoMs: TOPE_INACTIVO_MS, totalMs: TOPE_TOTAL_MS });
  assert.deepEqual(topeSupabase("https://x.supabase.co/rest/v1/rpc/mis_reportes"), topeSupabase(URL_REST));
  assert.deepEqual(topeSupabase("https://x.supabase.co/storage/v1/object/reportes/a.jpg"), {
    primeraMs: 0,
    inactivoMs: TOPE_INACTIVO_MS,
    totalMs: TOPE_SUBIDA_MS,
  });
  assert.deepEqual(topeSupabase("https://x.supabase.co/auth/v1/token?grant_type=refresh_token"), {
    primeraMs: 0,
    inactivoMs: TOPE_INACTIVO_MS,
    totalMs: TOPE_AUTH_MS,
  });
  assert.equal(topeSupabase("https://tiles.stadiamaps.com/x.png"), null);
  // el total cubre lo que tardan los ~750 KB de los cauces por datos lentos, y es más que las cabeceras
  assert.ok(TOPE_TOTAL_MS > TOPE_LECTURA_MS + TOPE_INACTIVO_MS);
  assert.ok(TOPE_BOTON_MS < TOPE_TOTAL_MS);
});

test("fetchConTopes: sin tope la petición pasa tal cual", async () => {
  let recibido = null;
  const base = async (input, init) => {
    recibido = init;
    return new Response("ok");
  };
  const init = { method: "GET", headers: { a: "1" } };
  const r = await fetchConTopes(base, () => null)("https://otro.example/x", init);
  assert.equal(await r.text(), "ok");
  assert.equal(recibido, init);
});

test("fetchConTopes: entrega el cuerpo completo en una Response nueva con su estado y cabeceras", async () => {
  const base = async () =>
    new Response(cuerpo(['[{"a":', "1}", "]"]), { status: 206, statusText: "Partial Content", headers: { "content-range": "0-0/1" } });
  const r = await fetchConTopes(base, tope({ primeraMs: 200, inactivoMs: 200, totalMs: 500 }))(URL_REST);
  assert.equal(r.status, 206);
  assert.equal(r.statusText, "Partial Content");
  assert.equal(r.ok, true);
  assert.equal(r.headers.get("content-range"), "0-0/1");
  assert.deepEqual(JSON.parse(await r.text()), [{ a: 1 }]);
});

test("fetchConTopes: una respuesta sin cuerpo (204) vuelve como llegó", async () => {
  const original = new Response(null, { status: 204 });
  const r = await fetchConTopes(async () => original, tope({ primeraMs: 200, totalMs: 500 }))(URL_REST);
  assert.equal(r, original);
});

test("fetchConTopes: sin cabeceras a tiempo se corta con un AbortError (postgrest-js no lo reintenta)", async () => {
  // un fetch que respeta la señal
  const respeta = (input, init) =>
    new Promise((_, no) => init.signal.addEventListener("abort", () => no(init.signal.reason), { once: true }));
  const t0 = Date.now();
  await assert.rejects(fetchConTopes(respeta, tope({ primeraMs: 30, totalMs: 1000 }))(URL_REST), (e) => {
    assert.equal(e.name, "AbortError");
    assert.match(e.message, /Sin respuesta en/);
    return true;
  });
  assert.ok(Date.now() - t0 < 500);
  // y uno que la ignora tampoco deja esperando
  const sordo = () => new Promise(() => {});
  await assert.rejects(fetchConTopes(sordo, tope({ primeraMs: 30 }))(URL_REST), { name: "AbortError" });
});

test("fetchConTopes: un cuerpo que se queda quieto a mitad se corta (antes quedaba bajando para siempre)", async () => {
  const base = async () => new Response(cuerpo(['[{"a":1}'], { cerrar: false }), { status: 200 });
  const t0 = Date.now();
  await assert.rejects(fetchConTopes(base, tope({ primeraMs: 200, inactivoMs: 40, totalMs: 2000 }))(URL_REST), (e) => {
    assert.equal(e.name, "AbortError");
    assert.match(e.message, /dejó de llegar/);
    return true;
  });
  assert.ok(Date.now() - t0 < 1000);
});

test("fetchConTopes: un cuerpo que gotea se corta al cumplirse el total", async () => {
  const base = async () => new Response(goteo(10), { status: 200 });
  await assert.rejects(fetchConTopes(base, tope({ primeraMs: 200, inactivoMs: 100, totalMs: 120 }))(URL_REST), (e) => {
    assert.equal(e.name, "AbortError");
    assert.match(e.message, /completa/);
    return true;
  });
});

test("fetchConTopes: cancelar la señal propia corta con su motivo, no con el del tope", async () => {
  const respeta = (input, init) =>
    new Promise((_, no) => init.signal.addEventListener("abort", () => no(init.signal.reason), { once: true }));
  const ctrl = new AbortController();
  const motivo = new DOMException("la cancelé yo", "AbortError");
  const p = fetchConTopes(respeta, tope({ primeraMs: 1000 }))(URL_REST, { signal: ctrl.signal });
  ctrl.abort(motivo);
  await assert.rejects(p, (e) => e === motivo);
});

test("el corte de un tope es un error de red para lib/red.js (las escrituras revisan si llegaron)", () => {
  // como lo devuelve postgrest-js tras un AbortError, y como lo devuelve storage-js
  const dePostgrest = {
    message: "AbortError: Sin respuesta en 10 s.",
    details: "AbortError: Sin respuesta en 10 s.\n    at …",
    hint: "Request was aborted (timeout or manual cancellation)",
    code: "",
  };
  assert.equal(errorDeTope("x").name, "AbortError");
  assert.equal(esErrorDeRed(dePostgrest), true);
  assert.equal(esErrorDeRed(errorDeTope("x")), true);
  assert.equal(esErrorDeRed({ name: "StorageUnknownError", originalError: errorDeTope("x") }), true);
  assert.equal(esErrorDeRed({ message: "duplicate key value", code: "23505" }), false);
});

test("aLoSumo: lo que llega a tiempo pasa; lo que tarda deja libre el botón sin error", async () => {
  assert.equal(await aLoSumo(Promise.resolve(7), 50), 7);
  const lenta = new Promise((ok) => setTimeout(() => ok("tarde"), 200));
  const t0 = Date.now();
  assert.equal(await aLoSumo(lenta, 30, "libre"), "libre");
  assert.ok(Date.now() - t0 < 150);
  await lenta;
});

// Con el cliente de PostgREST de verdad (el que usa supabase-js): el corte llega como { error } con
// el hint de cancelación, sin reintentos, y esErrorDeRed lo reconoce.
test("fetchConTopes con postgrest-js: un cuerpo quieto vuelve como { error } de red, sin reintentar", async () => {
  const { PostgrestClient } = await import("@supabase/postgrest-js");
  let llamadas = 0;
  const base = async () => {
    llamadas += 1;
    return new Response(cuerpo(['[{"a":1}'], { cerrar: false }), { status: 200, headers: { "content-type": "application/json" } });
  };
  const cliente = new PostgrestClient("https://x.supabase.co/rest/v1", {
    fetch: fetchConTopes(base, tope({ primeraMs: 200, inactivoMs: 40, totalMs: 2000 })),
  });
  const { data, error } = await cliente.from("caudal_actual").select("*");
  assert.equal(data, null);
  assert.equal(llamadas, 1);
  assert.match(error.message, /^AbortError/);
  assert.match(error.hint, /aborted/);
  assert.equal(esErrorDeRed(error), true);
});

test("fetchConTopes con postgrest-js: una respuesta completa se lee igual que sin topes", async () => {
  const { PostgrestClient } = await import("@supabase/postgrest-js");
  const base = async () =>
    new Response(cuerpo(['[{"a":', "1},{", '"a":2}]']), { status: 200, headers: { "content-type": "application/json" } });
  const cliente = new PostgrestClient("https://x.supabase.co/rest/v1", { fetch: fetchConTopes(base, topeSupabase) });
  const { data, error } = await cliente.from("caudal_actual").select("*");
  assert.equal(error, null);
  assert.deepEqual(data, [{ a: 1 }, { a: 2 }]);
});
