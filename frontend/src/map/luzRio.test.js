import test from "node:test";
import assert from "node:assert/strict";
import {
  claseLuz, conAvisoVigente, estacionSenamhiDelTrazo, estadoTrazo, rotuloSoloSenamhi, tooltipSoloSenamhi,
} from "./luzRio.js";

test("sin señales no hay luz", () => {
  assert.equal(claseLuz("sin_senales", []), null);
  assert.equal(claseLuz(null, []), null);
  assert.equal(claseLuz(undefined), null);
});

test("late solo con un aviso vigente (hidrológico o de lluvia sobre la cuenca)", () => {
  assert.equal(claseLuz("alerta", [{ clave: "hidro" }]), "rio-luz n-alerta");
  assert.equal(claseLuz("atentos", [{ clave: "lluvia_medida" }, { clave: "aviso_lluvia" }]), "rio-luz n-atentos");
  assert.equal(conAvisoVigente([{ clave: "hidro" }]), true);
});

test("con lluvia medida o ANA cerca de su nivel de alerta, quieta (sin-aviso)", () => {
  assert.equal(claseLuz("atentos", [{ clave: "lluvia_medida" }]), "rio-luz n-atentos sin-aviso");
  assert.equal(claseLuz("emergencia", [{ clave: "ana" }]), "rio-luz n-emergencia sin-aviso");
  assert.equal(claseLuz("alerta", undefined), "rio-luz n-alerta sin-aviso");
  assert.equal(conAvisoVigente(null), false);
});

test("la clase extra de los ríos del país va al final", () => {
  assert.equal(claseLuz("alerta", [{ clave: "hidro" }], "rio-nac fuerte"), "rio-luz n-alerta rio-nac fuerte");
  assert.equal(claseLuz("alerta", [], "rio-nac"), "rio-luz n-alerta sin-aviso rio-nac");
});

test("estadoTrazo: con la lectura de ANA vieja el cauce va en gris, salvo alerta, emergencia o aviso", () => {
  const cauce = (estado, porAviso = false) => ({ estado, porAviso });
  // lectura al día: el estado de siempre
  assert.equal(estadoTrazo(cauce("normal")), "normal");
  assert.equal(estadoTrazo(cauce("atento"), false), "atento");
  // vieja: tranquilo o cerca de la alerta ya no dicen cómo está el río
  assert.equal(estadoTrazo(cauce("normal"), true), "sd");
  assert.equal(estadoTrazo(cauce("atento"), true), "sd");
  assert.equal(estadoTrazo(cauce("sd"), true), "sd");
  // un naranja o un rojo no se apaga sin decir nada
  assert.equal(estadoTrazo(cauce("alerta"), true), "alerta");
  assert.equal(estadoTrazo(cauce("emergencia"), true), "emergencia");
  assert.equal(estadoTrazo(cauce("atento", true), true), "atento");
  assert.equal(estadoTrazo(null), "sd");
});

// filas como las de hidro_senamhi_actual (las del 18-12: Conta, Puente Pampas)
const AHORA = "2026-12-21T15:30:00Z"; // 10:30 en Lima
const CONTA = { codigo: "203501", estacion: "CONTA", rio: "San Juan", lat: -13.4394, lon: -75.9751, fecha_hora: "2026-12-21T15:00:00Z", valor: 12.345, unidad: "m3/s", nivel_alerta: "normal" };
const PAMPAS = { codigo: "250900", estacion: "PUENTE PAMPAS", rio: "Pampas", lat: -13.43493, lon: -73.82737, fecha_hora: "2026-12-21T14:00:00Z", valor: 45.2, unidad: "m3/s", nivel_alerta: "amarillo" };
const PAMPAS_LEJOS = { ...PAMPAS, codigo: "999999", estacion: "OTRO PAMPAS", lat: -6.1, lon: -77.2 };
const CAJA_PAMPAS = [-75.078, -13.938, -73.21, -13.121];

test("estacionSenamhiDelTrazo: por código; si no está en la red, del mismo río dentro de la caja del trazo", () => {
  const sanJuan = { rio: "San Juan", estaciones_senamhi: ["203501"] };
  assert.equal(estacionSenamhiDelTrazo(sanJuan, [PAMPAS, CONTA]).codigo, "203501");
  // el código del catálogo (251001) no está en la red: la del río Pampas que cae en la caja
  const pampas = { rio: "Pampas", estaciones_senamhi: ["251001"] };
  assert.equal(estacionSenamhiDelTrazo(pampas, [CONTA, PAMPAS_LEJOS, PAMPAS], CAJA_PAMPAS).codigo, "250900");
  // un río del mismo nombre en otra parte del país no cuenta
  assert.equal(estacionSenamhiDelTrazo(pampas, [PAMPAS_LEJOS], CAJA_PAMPAS), null);
  // sin caja no se busca por nombre
  assert.equal(estacionSenamhiDelTrazo(pampas, [PAMPAS]), null);
  assert.equal(estacionSenamhiDelTrazo({ rio: "Vichaycocha", estaciones_senamhi: ["47E257D8"] }, [CONTA, PAMPAS], CAJA_PAMPAS), null);
  assert.equal(estacionSenamhiDelTrazo(null, null), null);
});

test("estacionSenamhiDelTrazo: de varias, la de lectura más nueva", () => {
  const vieja = { ...CONTA, codigo: "203502", fecha_hora: "2026-12-20T15:00:00Z" };
  const fila = { rio: "San Juan", estaciones_senamhi: ["203502", "203501"] };
  assert.equal(estacionSenamhiDelTrazo(fila, [vieja, CONTA]).codigo, "203501");
  assert.equal(estacionSenamhiDelTrazo(fila, [CONTA, vieja]).codigo, "203501");
});

test("tooltipSoloSenamhi: la lectura de SENAMHI con su hora y lo que marca", () => {
  const sanJuan = { nombre: "Río San Juan" };
  const t = tooltipSoloSenamhi(sanJuan, CONTA, AHORA);
  assert.match(t, /^Río San Juan · SENAMHI, Conta: 12,35 m³\/s, hoy 10:00 · nivel normal según SENAMHI$/);
  // más de 3 horas: lo dice, con la hora de la última
  const vieja = tooltipSoloSenamhi(sanJuan, { ...CONTA, fecha_hora: "2026-12-21T05:00:00Z" }, AHORA);
  assert.match(vieja, /hoy 00:00 · sin datos recientes$/);
  assert.match(tooltipSoloSenamhi({ nombre: "Río Pampas" }, PAMPAS, AHORA), / · SENAMHI la marca en amarillo$/);
  assert.equal(
    tooltipSoloSenamhi({ nombre: "Río Vichaycocha" }, null, AHORA),
    "Río Vichaycocha · SIFEC no tiene una lectura reciente de su estación de SENAMHI"
  );
});

test("rotuloSoloSenamhi: la cifra va en el nombre solo si la lectura es fresca", () => {
  const fila = { nombre: "Río San Juan" };
  assert.equal(rotuloSoloSenamhi(fila, CONTA, AHORA), "Río San Juan · 12,35 m³/s (SENAMHI)");
  assert.equal(rotuloSoloSenamhi(fila, { ...CONTA, fecha_hora: "2026-12-21T05:00:00Z" }, AHORA), "Río San Juan");
  assert.equal(rotuloSoloSenamhi(fila, { ...CONTA, valor: null }, AHORA), "Río San Juan");
  assert.equal(rotuloSoloSenamhi(fila, null, AHORA), "Río San Juan");
});
