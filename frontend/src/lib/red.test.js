import test from "node:test";
import assert from "node:assert/strict";
import { buscarEnviado, esErrorDeRed, fetchConTope, puntoDeEwkt } from "./red.js";

// fetch falso que nunca responde: solo termina si le cancelan la señal (como una conexión colgada)
function colgado(registro = []) {
  return (url, init = {}) =>
    new Promise((_, falla) => {
      registro.push({ url, signal: init.signal });
      init.signal?.addEventListener("abort", () => falla(Object.assign(new Error("The operation was aborted."), { name: "AbortError" })));
    });
}

test("fetchConTope: corta a los `ms` las URL que aplica y deja pasar las demás sin señal nueva", async () => {
  const registro = [];
  const f = fetchConTope(colgado(registro), { ms: 30, aplica: (u) => u.includes("/storage/v1/") });
  const t0 = Date.now();
  await assert.rejects(f("https://x.supabase.co/storage/v1/object/reportes/a.jpg", { method: "POST" }), { name: "AbortError" });
  assert.ok(Date.now() - t0 >= 25);
  // otra URL: pasa tal cual (sin señal propia); no se espera su respuesta
  f("https://x.supabase.co/rest/v1/alerta_actual", {});
  assert.equal(registro[1].signal, undefined);
  // una que responde a tiempo no se corta
  const rapido = fetchConTope(async () => ({ ok: true }), { ms: 30 });
  assert.deepEqual(await rapido("https://x.supabase.co/storage/v1/object/b.jpg"), { ok: true });
});

test("fetchConTope: si la petición traía su propia señal, cancelarla también la corta", async () => {
  const registro = [];
  const f = fetchConTope(colgado(registro), { ms: 10_000 });
  const ctrl = new AbortController();
  const p = f("https://x.supabase.co/storage/v1/object/c.jpg", { signal: ctrl.signal });
  setTimeout(() => ctrl.abort(), 5);
  await assert.rejects(p, { name: "AbortError" });
  assert.notEqual(registro[0].signal, ctrl.signal); // la señal propia del tope, enlazada a la externa
});

test("esErrorDeRed: tope y sin conexión sí; errores de la BD no", () => {
  // como los devuelve postgrest-js cuando se cumple db.timeout
  assert.equal(
    esErrorDeRed({ message: "AbortError: signal is aborted without reason", details: "", hint: "Request was aborted (timeout or manual cancellation)", code: "" }),
    true
  );
  assert.equal(esErrorDeRed({ message: "TypeError: Failed to fetch", code: "" }), true);
  assert.equal(esErrorDeRed({ name: "StorageUnknownError", message: "signal is aborted without reason", originalError: { name: "AbortError" } }), true);
  assert.equal(esErrorDeRed({ message: "NetworkError when attempting to fetch resource." }), true);
  assert.equal(esErrorDeRed({ message: "Load failed" }), true);
  assert.equal(esErrorDeRed({ message: "new row violates row-level security policy", code: "42501" }), false);
  assert.equal(esErrorDeRed({ message: "Llegaste al límite de 5 por hora", code: "P0001" }), false);
  assert.equal(esErrorDeRed(null), false);
});

test("buscarEnviado: encuentra lo que llegó a la BD aunque la respuesta no volvió", () => {
  const desde = Date.parse("2026-12-18T20:00:00-05:00");
  const punto = puntoDeEwkt("SRID=4326;POINT(-78.5127 -7.1617)");
  assert.deepEqual(punto, { lon: -78.5127, lat: -7.1617 });
  assert.equal(puntoDeEwkt("POINT EMPTY"), null);
  const mios = [
    { id: "viejo", tipo: "inundacion", subtipo: null, descripcion: null, foto_url: null, lat: -7.1617, lon: -78.5127, creado_en: "2026-12-18T15:00:00-05:00" },
    { id: "otro-lugar", tipo: "inundacion", subtipo: null, descripcion: null, foto_url: null, lat: -7.2, lon: -78.5127, creado_en: "2026-12-18T20:00:05-05:00" },
    { id: "nuevo", tipo: "inundacion", subtipo: null, descripcion: "", foto_url: null, lat: -7.1617, lon: -78.5127, creado_en: "2026-12-18T20:00:04-05:00" },
  ];
  const campos = { tipo: "inundacion", subtipo: null, descripcion: null, foto_url: null };
  assert.equal(buscarEnviado(mios, campos, { desdeMs: desde, punto }).id, "nuevo");
  // con otra descripción no es el mismo
  assert.equal(buscarEnviado(mios, { ...campos, descripcion: "Se metió el agua" }, { desdeMs: desde, punto }), null);
  // un reloj del celular adelantado 5 min igual lo encuentra (margen de 10 min)
  assert.equal(buscarEnviado(mios, campos, { desdeMs: desde + 5 * 60_000, punto }).id, "nuevo");
  // comentarios: sin punto
  assert.equal(buscarEnviado([{ id: 1, texto: "Sigue subiendo", creado_en: "2026-12-18T20:00:02-05:00" }], { texto: "Sigue subiendo" }, { desdeMs: desde }).id, 1);
  assert.equal(buscarEnviado(null, campos, { desdeMs: desde }), null);
});
