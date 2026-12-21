import test from "node:test";
import assert from "node:assert/strict";
import { SEP, cifra, km, num } from "./formato.js";

test("num: decimales fijos con coma, sin depender del idioma del sistema", () => {
  assert.equal(SEP, ",");
  assert.equal(num(2.34, 1), "2,3");
  assert.equal(num(229), "229");
  assert.equal(num(2, 1), "2,0");
  assert.equal(num(1234.5, 1), "1234,5"); // miles con punto recién desde 10 000 (norma "es")
  assert.equal(num(12345.6, 1), "12.345,6");
  assert.equal(num(null), "—");
  assert.equal(num(NaN, 1), "—");
  assert.equal(num("3.5", 1), "3,5");
});

test("cifra: hasta n decimales, sin ceros de más (mediciones y umbrales)", () => {
  assert.equal(cifra(14), "14");
  assert.equal(cifra(2.83), "2,83");
  assert.equal(cifra(1.456), "1,46");
  assert.equal(cifra(146.15), "146,15");
  assert.equal(cifra(6424.17), "6424,17");
  assert.equal(cifra(0.5, 1), "0,5");
  assert.equal(cifra(undefined), "—");
});

test("km: metros de 10 en 10, km con un decimal hasta 9,9 y enteros desde 10", () => {
  assert.equal(km(850), "850 m");
  assert.equal(km(168), "170 m");
  assert.equal(km(3), "10 m"); // nunca "0 m"
  assert.equal(km(0), "10 m");
  assert.equal(km(994), "990 m");
  assert.equal(km(995), "1,0 km");
  assert.equal(km(999), "1,0 km");
  assert.equal(km(1000), "1,0 km");
  assert.equal(km(1234), "1,2 km");
  assert.equal(km(2300), "2,3 km");
  assert.equal(km(9949), "9,9 km");
  assert.equal(km(9950), "10 km");
  assert.equal(km(15_600), "16 km");
  assert.equal(km(527_900), "528 km");
  assert.equal(km(null), null);
  assert.equal(km(NaN), null);
});
