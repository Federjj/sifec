import test from "node:test";
import assert from "node:assert/strict";
import { marcoRuta, tituloRuta } from "./rutas.js";

test("título de cada ruta, igual al h1 de su página", () => {
  assert.equal(tituloRuta("/alertas"), "Alertas y avisos");
  assert.equal(tituloRuta("/alertas/"), "Alertas y avisos");
  assert.equal(tituloRuta("/comunidad"), "Comunidad");
  assert.equal(tituloRuta("/comunidad/nuevo"), "Reportar incidente");
  assert.equal(tituloRuta("/comunidad/8f3c2a"), "Reporte");
  assert.equal(tituloRuta("/chat", { depto: "Cajamarca" }), "Chat de Cajamarca");
  assert.equal(tituloRuta("/chat"), "Chat");
  assert.equal(tituloRuta("/cuenta"), "Cuenta");
  assert.equal(tituloRuta("/cuenta/registro"), "Cuenta");
  assert.equal(tituloRuta("/app"), "SIFEC en tu celular");
  assert.equal(tituloRuta("/historico", { search: "?tipo=rio&id=Jes%C3%BAs%20T%C3%BAnel&rio=Mashc%C3%B3n" }), "Histórico: río Mashcón");
  assert.equal(tituloRuta("/historico", { search: "" }), "Histórico por estación");
  assert.equal(tituloRuta("/no-existe"), "SIFEC");
  assert.equal(tituloRuta(undefined), "SIFEC");
});

test("marco de la ruta: a dónde vuelve y si lleva el aviso legal", () => {
  assert.deepEqual(marcoRuta("/alertas"), { titulo: "Alertas y avisos", volver: "/", disclaimer: true });
  assert.deepEqual(marcoRuta("/comunidad/nuevo"), { titulo: "Reportar incidente", volver: "/comunidad", disclaimer: true });
  assert.deepEqual(marcoRuta("/comunidad/8f3c2a"), { titulo: "Reporte", volver: "/comunidad", disclaimer: true });
  assert.deepEqual(marcoRuta("/chat", { depto: "Piura" }), { titulo: "Chat de Piura", volver: "/", disclaimer: true });
  assert.deepEqual(marcoRuta("/cuenta/entrar"), { titulo: "Cuenta", volver: "/", disclaimer: false });
  assert.equal(marcoRuta("/comunidades").disclaimer, false);
});
