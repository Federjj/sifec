import test from "node:test";
import assert from "node:assert/strict";
import { NIVEL_HEX } from "../map/palette.js";
import { COLOR_ESTADO, GRIS, anguloAguja, esNivel, escalaMedidor, puntoArco, trazoArco } from "./medidor.js";

const MASHCON = { valor: 0.13, unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18 };

test("escala de crecida: 0 a 1,25 veces la emergencia, con 4 tramos y 2 marcas", () => {
  const e = escalaMedidor(MASHCON);
  assert.equal(e.modo, "crecida");
  assert.equal(e.max, 22.5);
  assert.ok(Math.abs(e.fraccion - 0.13 / 22.5) < 1e-9);
  assert.deepEqual(
    e.tramos.map((t) => [t.desde, t.hasta, t.color]),
    [
      [0, 11.2, NIVEL_HEX.normal],
      [11.2, 14, NIVEL_HEX.aviso],
      [14, 18, NIVEL_HEX.alerta],
      [18, 22.5, NIVEL_HEX.emergencia],
    ]
  );
  assert.deepEqual(
    e.marcas.map((m) => [m.texto, m.fraccion]),
    [
      ["alerta 14", 14 / 22.5],
      ["emergencia 18", 18 / 22.5],
    ]
  );
  // los tramos cubren la escala sin huecos
  for (let i = 1; i < e.tramos.length; i++) assert.equal(e.tramos[i].desde, e.tramos[i - 1].hasta);
});

test("escala: un valor por encima de la escala la estira (nunca se sale del arco)", () => {
  const e = escalaMedidor({ ...MASHCON, valor: 30 });
  assert.equal(e.max, 33);
  assert.ok(e.fraccion <= 1);
  assert.equal(e.tramos.at(-1).hasta, 33);
  // sin umbral de emergencia: naranja hasta el final y una sola marca
  const sinUe = escalaMedidor({ ...MASHCON, umbral_emergencia: null });
  assert.equal(sinUe.max, 17.5);
  assert.equal(sinUe.tramos.length, 3);
  assert.equal(sinUe.tramos.at(-1).color, NIVEL_HEX.alerta);
  assert.equal(sinUe.marcas.length, 1);
});

test("escala de nivel bajo (vaciante): el rojo queda a la izquierda", () => {
  const e = escalaMedidor({ valor: 2.4, unidad: "m", umbral_alerta: 2, umbral_emergencia: 1.5 });
  assert.equal(e.modo, "bajo");
  assert.equal(e.tramos[0].color, NIVEL_HEX.emergencia);
  assert.equal(e.tramos[0].hasta, 1.5);
  assert.equal(e.tramos[1].color, NIVEL_HEX.alerta);
  assert.equal(e.tramos.at(-1).color, NIVEL_HEX.normal);
  assert.equal(e.marcas[1].texto, "emergencia 1,5"); // lib/formato.js: coma decimal fija
});

test("escala: sin medición y sin umbral de alerta", () => {
  const sin = escalaMedidor({ ...MASHCON, valor: null });
  assert.equal(sin.modo, "sin_medicion");
  assert.equal(sin.fraccion, 0);
  assert.equal(sin.tramos.length, 0);
  const sinUa = escalaMedidor({ valor: 3.2, unidad: "m", umbral_alerta: null, umbral_emergencia: null });
  assert.equal(sinUa.modo, "sin_umbral");
  assert.equal(sinUa.tramos.length, 0);
  assert.equal(sinUa.marcas.length, 0);
  assert.ok(sinUa.fraccion > 0.79 && sinUa.fraccion < 0.81);
  assert.equal(escalaMedidor(null).modo, "sin_medicion");
});

test("geometría del semicírculo: extremos, centro, aguja y trazo", () => {
  const [x0, y0] = puntoArco(160, 160, 100, 0);
  assert.ok(Math.abs(x0 - 60) < 1e-9 && Math.abs(y0 - 160) < 1e-9);
  const [x1, y1] = puntoArco(160, 160, 100, 1);
  assert.ok(Math.abs(x1 - 260) < 1e-9 && Math.abs(y1 - 160) < 1e-9);
  const [xm, ym] = puntoArco(160, 160, 100, 0.5);
  assert.ok(Math.abs(xm - 160) < 1e-9 && Math.abs(ym - 60) < 1e-9);
  assert.equal(anguloAguja(0), -90);
  assert.equal(anguloAguja(0.5), 0);
  assert.equal(anguloAguja(1), 90);
  assert.equal(anguloAguja(7), 90); // se corta en el tope
  assert.equal(trazoArco(160, 160, 100, 0, 0.5), "M 60.00 160.00 A 100 100 0 0 1 160.00 60.00");
  assert.equal(COLOR_ESTADO.sd, GRIS);
  assert.equal(COLOR_ESTADO.emergencia, NIVEL_HEX.emergencia);
});

// Los tramos cubren la escala de borde a borde, sin huecos, y sus fracciones van de 0 a 1.
function tramosContiguos(e) {
  assert.equal(e.tramos[0].desde, e.min);
  assert.equal(e.tramos.at(-1).hasta, e.max);
  assert.equal(e.tramos[0].f0, 0);
  assert.equal(e.tramos.at(-1).f1, 1);
  for (let i = 1; i < e.tramos.length; i++) {
    assert.equal(e.tramos[i].desde, e.tramos[i - 1].hasta);
    assert.ok(e.tramos[i].hasta > e.tramos[i].desde);
  }
}

test("caudal: la escala sigue desde 0 y cada tramo trae sus fracciones del arco", () => {
  const e = escalaMedidor(MASHCON);
  assert.equal(e.min, 0);
  assert.ok(!e.nivel);
  assert.deepEqual(
    e.tramos.map((t) => [t.f0, t.f1]),
    [
      [0, 11.2 / 22.5],
      [11.2 / 22.5, 14 / 22.5],
      [14 / 22.5, 18 / 22.5],
      [18 / 22.5, 1],
    ]
  );
  tramosContiguos(e);
});

test("nivel del lago Titicaca: ventana alrededor de los umbrales, marcas separadas y sin tramo 'cerca'", () => {
  const e = escalaMedidor({ valor: 3808.28, unidad: "m s. n. m.", rio: "Titicaca", umbral_alerta: 3809, umbral_emergencia: 3810.25 });
  assert.equal(e.modo, "crecida");
  assert.equal(e.nivel, true);
  assert.ok(e.min > 3800 && e.min < 3808.28, `min ${e.min}`);
  assert.ok(e.max > 3810.25, `max ${e.max}`);
  const [alerta, emergencia] = e.marcas;
  assert.equal(alerta.texto, "alerta 3809");
  assert.equal(emergencia.texto, "emergencia 3810,25");
  // antes las dos caían al ~80 % y los rótulos se encimaban
  assert.ok(emergencia.fraccion - alerta.fraccion > 0.2, `${alerta.fraccion} ${emergencia.fraccion}`);
  assert.ok(e.fraccion > 0.2 && e.fraccion < alerta.fraccion, `aguja ${e.fraccion}`);
  // en el lago no se usa "cerca del nivel de alerta": verde hasta la alerta
  assert.deepEqual(
    e.tramos.map((t) => t.color),
    [NIVEL_HEX.normal, NIVEL_HEX.alerta, NIVEL_HEX.emergencia]
  );
  assert.equal(e.tramos[0].hasta, 3809);
  tramosContiguos(e);
});

test("nivel de un río (Ucayali en Pucallpa): pasado de la alerta, la aguja queda en el tramo naranja", () => {
  const e = escalaMedidor({ valor: 146.15, unidad: "m", rio: "Ucayali", umbral_alerta: 146, umbral_emergencia: 147 });
  assert.equal(e.nivel, true);
  assert.deepEqual(
    e.tramos.map((t) => [t.color, t.hasta]),
    [
      [NIVEL_HEX.normal, 145.5],
      [NIVEL_HEX.aviso, 146],
      [NIVEL_HEX.alerta, 147],
      [NIVEL_HEX.emergencia, e.max],
    ]
  );
  const naranja = e.tramos[2];
  assert.ok(e.fraccion > naranja.f0 && e.fraccion < naranja.f1, `aguja ${e.fraccion}`);
  assert.ok(e.marcas[1].fraccion - e.marcas[0].fraccion > 0.2);
  tramosContiguos(e);
});

test("nivel: un valor lejos de los umbrales estira la ventana hasta un tope y la aguja se queda en el borde", () => {
  // Itaya en Iquitos: casi 2 m por debajo de la alerta, la ventana llega hasta el valor
  const cerca = escalaMedidor({ valor: 114.57, unidad: "m", rio: "Itaya", umbral_alerta: 116.5, umbral_emergencia: 117 });
  assert.ok(cerca.min < 114.57 && cerca.fraccion > 0 && cerca.fraccion < 0.1, `aguja ${cerca.fraccion}`);
  assert.ok(cerca.marcas[1].fraccion - cerca.marcas[0].fraccion > 0.15);
  tramosContiguos(cerca);
  // 10 m por debajo: la ventana no pasa de 6 pasos (3 m) y la aguja queda en 0
  const lejos = escalaMedidor({ valor: 106.5, unidad: "m", rio: "Itaya", umbral_alerta: 116.5, umbral_emergencia: 117 });
  assert.equal(lejos.min, 113.5);
  assert.equal(lejos.fraccion, 0);
  assert.ok(lejos.marcas[1].fraccion - lejos.marcas[0].fraccion > 0.1);
  // muy por encima de la emergencia: la aguja queda en 1 y el rojo llega al borde
  const arriba = escalaMedidor({ valor: 125, unidad: "m", rio: "Itaya", umbral_alerta: 116.5, umbral_emergencia: 117 });
  assert.equal(arriba.fraccion, 1);
  assert.equal(arriba.tramos.at(-1).color, NIVEL_HEX.emergencia);
  tramosContiguos(arriba);
  // sin umbral de emergencia: naranja hasta el final y una sola marca
  const sinUe = escalaMedidor({ valor: 145.2, unidad: "m", umbral_alerta: 146, umbral_emergencia: null });
  assert.equal(sinUe.marcas.length, 1);
  assert.equal(sinUe.tramos.at(-1).color, NIVEL_HEX.alerta);
  tramosContiguos(sinUe);
});

test("nivel bajo (vaciante) en metros: ventana con el rojo a la izquierda", () => {
  const e = escalaMedidor({ valor: 2.4, unidad: "m", umbral_alerta: 2, umbral_emergencia: 1.5 });
  assert.equal(e.nivel, true);
  assert.ok(e.min > 0 && e.min < 1.5);
  assert.ok(e.marcas[0].fraccion > e.marcas[1].fraccion); // la alerta a la derecha de la emergencia
  assert.ok(e.fraccion > e.marcas[0].fraccion);
  tramosContiguos(e);
});

test("esNivel: m y m s. n. m. son niveles; m³/s (o m3/s) y sin unidad, caudal", () => {
  assert.equal(esNivel("m"), true);
  assert.equal(esNivel("m s. n. m."), true);
  assert.equal(esNivel("msnm"), true);
  assert.equal(esNivel("m³/s"), false);
  assert.equal(esNivel("m3/s"), false);
  assert.equal(esNivel(null), false);
});
