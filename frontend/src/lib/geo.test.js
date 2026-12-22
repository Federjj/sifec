import test from "node:test";
import assert from "node:assert/strict";
import { areaKm2, cajaDeAnillo, dentroDe, dentroDeAnillo, haversineKm, metrosALineas } from "./geo.js";

// Cuadrado de 0 a 10 con un hueco de 4 a 6, más un segundo polígono lejos (MultiPolygon).
const exterior = [[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]];
const hueco = [[4, 4], [6, 4], [6, 6], [4, 6], [4, 4]];
const multi = { type: "MultiPolygon", coordinates: [[exterior, hueco], [[[20, 20], [22, 20], [22, 22], [20, 22], [20, 20]]]] };

test("punto dentro, fuera y en un hueco", () => {
  assert.equal(dentroDe(2, 2, multi), true);
  assert.equal(dentroDe(21, 21, multi), true); // segundo polígono
  assert.equal(dentroDe(15, 15, multi), false);
  assert.equal(dentroDe(5, 5, multi), false); // en el hueco
  assert.equal(dentroDe(2, 2, { type: "Polygon", coordinates: [exterior, hueco] }), true);
  assert.equal(dentroDe(5, 5, { type: "Feature", geometry: { type: "Polygon", coordinates: [exterior, hueco] } }), false);
  assert.equal(dentroDe(2, 2, null), false);
  assert.equal(dentroDeAnillo(5, 5, exterior), true);
  assert.deepEqual(cajaDeAnillo(exterior), [0, 0, 10, 10]);
});

test("haversine de Cajamarca a Jaén (puntos de SENAMHI)", () => {
  // Cajamarca (estación Augusto Weberbauer) y Jaén: unos 169 km en línea recta
  const km = haversineKm(-7.1675, -78.4931, -5.67664, -78.77416);
  assert.ok(Math.abs(km - 169) <= 5, `${km}`);
  assert.equal(haversineKm(-7, -78, -7, -78), 0);
});

test("metrosALineas: al tramo, no solo a los vértices; lejos, a los vértices; sin líneas, null", () => {
  // tramo norte-sur en lon -78.5, de -7.1 a -7.2: un punto 0,00344° al este queda a ~380 m
  const lineas = [[[-78.5, -7.1], [-78.5, -7.2]]];
  const m = metrosALineas(-7.15, -78.5 + 0.00344, lineas);
  assert.ok(Math.abs(m - 380) < 10, `${m}`);
  assert.ok(metrosALineas(-7.15, -78.5, lineas) < 1);
  // más allá del extremo sur: la distancia al vértice
  assert.ok(Math.abs(metrosALineas(-7.21, -78.5, lineas) - 1106) < 15);
  // a ~100 km: haversine a los vértices
  assert.ok(Math.abs(metrosALineas(-7.15, -79.4, lineas) / 1000 - 99.5) < 2);
  assert.equal(metrosALineas(-7.15, -78.5, []), null);
  assert.equal(metrosALineas(-7.15, -78.5, null), null);
  assert.equal(metrosALineas(-7.15, -78.5, [[]]), null);
});

test("areaKm2: el área de los pedazos de una zona (borde menos huecos), cerca de la de la esfera", () => {
  // 0,01° x 0,01° en el ecuador: 1,113 x 1,106 km; en Arequipa (16,4° S) el lado este-oeste es más corto
  const cuadro = (o, s, l) => [[o, s], [o + l, s], [o + l, s + l], [o, s + l], [o, s]];
  assert.ok(Math.abs(areaKm2([[cuadro(0, 0, 0.01)]]) - 1.2309) < 0.001);
  assert.ok(Math.abs(areaKm2([[cuadro(-71.55, -16.41, 0.01)]]) - 1.2309 * Math.cos((16.405 * Math.PI) / 180)) < 0.002);
  // dos pedazos, uno con un hueco de un cuarto
  const conHueco = [cuadro(0, 0, 0.02), cuadro(0.005, 0.005, 0.01)];
  assert.ok(Math.abs(areaKm2([[cuadro(0, 0, 0.01)], conHueco]) - 1.2309 * 4) < 0.005);
  assert.equal(areaKm2([]), 0);
  assert.equal(areaKm2(null), 0);
});
