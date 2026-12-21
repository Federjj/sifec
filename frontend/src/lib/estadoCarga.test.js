import test from "node:test";
import assert from "node:assert/strict";
import { esErrorDeModulo, momentoDatos, sinPuntoFinal, textoConexion } from "./estadoCarga.js";

// "ahora" fijo: 18 dic 2026, 19:30 en Lima
const AHORA = Date.parse("2026-12-18T19:30:00-05:00");

test("momentoDatos dice la hora de Perú, con ayer o el día si no es de hoy", () => {
  assert.equal(momentoDatos("2026-12-18T19:11:00-05:00", AHORA), "de las 19:11");
  assert.equal(momentoDatos("2026-12-17T08:05:00-05:00", AHORA), "de ayer a las 08:05");
  assert.equal(momentoDatos("2026-12-16T23:40:00-05:00", AHORA), "del 16 dic a las 23:40");
  // en UTC ya es 19 dic, pero en Lima sigue siendo el 18
  assert.equal(momentoDatos("2026-12-19T03:30:00Z", AHORA), "de las 22:30");
  // Date y milisegundos valen igual que el ISO
  assert.equal(momentoDatos(new Date("2026-12-18T07:00:00-05:00"), AHORA), "de las 07:00");
  assert.equal(momentoDatos(Date.parse("2026-12-18T12:45:00-05:00"), AHORA), "de las 12:45");
});

test("momentoDatos usa 'la' para la una", () => {
  assert.equal(momentoDatos("2026-12-18T01:05:00-05:00", AHORA), "de la 01:05");
  assert.equal(momentoDatos("2026-12-17T01:59:00-05:00", AHORA), "de ayer a la 01:59");
  assert.equal(momentoDatos("2026-12-18T13:05:00-05:00", AHORA), "de las 13:05");
});

test("momentoDatos sin fecha o con una fecha inválida no inventa una hora", () => {
  assert.equal(momentoDatos(null, AHORA), null);
  assert.equal(momentoDatos(undefined, AHORA), null);
  assert.equal(momentoDatos("", AHORA), null);
  assert.equal(momentoDatos("no es fecha", AHORA), null);
});

test("textoConexion: sin red dice desde cuándo es lo que se ve", () => {
  const ultimoOk = "2026-12-18T19:11:00-05:00";
  assert.deepEqual(textoConexion({ enLinea: false, ultimoOk, ahora: AHORA }), {
    tipo: "sin_red",
    texto: "Sin conexión. Se muestra lo último que se recibió, de las 19:11.",
  });
  // sin red gana aunque el ciclo también haya fallado
  assert.equal(textoConexion({ enLinea: false, ultimoOk, fallando: true, ahora: AHORA }).tipo, "sin_red");
  // sin red y sin nada recibido: no promete una hora
  assert.deepEqual(textoConexion({ enLinea: false, ultimoOk: null, ahora: AHORA }), {
    tipo: "sin_red",
    texto: "Sin conexión. Los datos se cargarán cuando vuelva la red.",
  });
});

test("textoConexion: con red y el último ciclo con fallas", () => {
  assert.deepEqual(textoConexion({ enLinea: true, ultimoOk: "2026-12-18T19:11:00-05:00", fallando: true, ahora: AHORA }), {
    tipo: "fallo",
    texto: "No se pudo actualizar. Datos de las 19:11.",
  });
  assert.deepEqual(textoConexion({ enLinea: true, ultimoOk: "2026-12-17T22:00:00-05:00", fallando: true, ahora: AHORA }), {
    tipo: "fallo",
    texto: "No se pudo actualizar. Datos de ayer a las 22:00.",
  });
  assert.deepEqual(textoConexion({ enLinea: true, fallando: true, ahora: AHORA }), {
    tipo: "fallo",
    texto: "No se pudieron cargar los datos.",
  });
});

test("textoConexion: con todo bien (o sin datos del hook todavía) no muestra nada", () => {
  assert.equal(textoConexion({ enLinea: true, ultimoOk: "2026-12-18T19:11:00-05:00", fallando: false, ahora: AHORA }), null);
  // forma vieja de usePanorama: sin ultimoOk ni fallando
  assert.equal(textoConexion({ enLinea: true, ahora: AHORA }), null);
  assert.equal(textoConexion({ ahora: AHORA }), null);
  assert.equal(textoConexion(), null);
});

test("esErrorDeModulo reconoce los chunks que no se pudieron bajar", () => {
  assert.equal(esErrorDeModulo(new TypeError("Failed to fetch dynamically imported module: https://simpac-v7nf.vercel.app/assets/Alertas-abc.js")), true);
  assert.equal(esErrorDeModulo(new TypeError("Importing a module script failed.")), true);
  assert.equal(esErrorDeModulo(new TypeError("error loading dynamically imported module: https://x/assets/Chat.js")), true);
  assert.equal(esErrorDeModulo(new Error("Unable to preload CSS for /assets/Historico-1.css")), true);
  assert.equal(esErrorDeModulo(Object.assign(new Error("Loading chunk 42 failed."), { name: "ChunkLoadError" })), true);
  assert.equal(esErrorDeModulo("Failed to fetch dynamically imported module"), true);
});

test("esErrorDeModulo no confunde un error de dibujo con uno de red", () => {
  assert.equal(esErrorDeModulo(new TypeError("Cannot read properties of undefined (reading 'replace')")), false);
  assert.equal(esErrorDeModulo(new Error("Failed to fetch")), false);
  assert.equal(esErrorDeModulo(null), false);
  assert.equal(esErrorDeModulo(undefined), false);
});

test("sinPuntoFinal quita un punto final y deja los puntos suspensivos", () => {
  assert.equal(sinPuntoFinal("No hay reportes vigentes ahora."), "No hay reportes vigentes ahora");
  assert.equal(sinPuntoFinal("Entra para votar. "), "Entra para votar");
  assert.equal(sinPuntoFinal("Cargando…"), "Cargando…");
  assert.equal(sinPuntoFinal("Espera..."), "Espera...");
  assert.equal(sinPuntoFinal("Sin reportes"), "Sin reportes");
  assert.equal(sinPuntoFinal(null), null);
  assert.equal(sinPuntoFinal(3), 3);
});
