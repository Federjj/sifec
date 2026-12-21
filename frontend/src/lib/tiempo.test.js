import test from "node:test";
import assert from "node:assert/strict";
import {
  deCuando,
  desdeCuando,
  diaLegible,
  diaMesCorto,
  fechaLarga,
  fechaPeru,
  horaPeru,
  isoPeru,
  momentoPeru,
  sufijoAnio,
} from "./tiempo.js";

const HOY = "2026-12-18";

test("un solo estilo de fecha: '14 set', con el año solo si no es el año en curso", () => {
  assert.equal(diaLegible("2026-12-18", HOY), "hoy");
  assert.equal(diaLegible("2026-12-17", HOY), "ayer");
  assert.equal(diaLegible("2026-09-14", HOY), "14 set");
  assert.equal(diaLegible("2025-12-30", HOY), "30 dic 2025");
  assert.equal(diaLegible("2027-01-02", HOY), "2 ene 2027");
  assert.equal(diaLegible("", HOY), "");
  // el 1 de enero, el 31 de diciembre es "ayer" aunque sea de otro año
  assert.equal(diaLegible("2026-12-31", "2027-01-01"), "ayer");
  assert.equal(sufijoAnio("2026-03-01", HOY), "");
  assert.equal(sufijoAnio("2024-03-01", HOY), " 2024");
  assert.equal(sufijoAnio(null, HOY), "");
});

test("horaPeru: la hora sola si es de hoy; el día (y el año si cambia) si no", () => {
  assert.equal(horaPeru("2026-12-18T23:09:00Z", HOY), "18:09");
  assert.equal(horaPeru("2026-12-02T01:21:00Z", HOY), "1 dic 20:21"); // 20:21 del 1 en Lima
  assert.equal(horaPeru("2025-12-02T01:21:00Z", HOY), "1 dic 2025 20:21");
  // por defecto compara con hoy de verdad
  assert.match(horaPeru(new Date()), /^\d{2}:\d{2}$/);
});

test("momentoPeru, diaMesCorto y fechaLarga con el año cuando hace falta", () => {
  assert.equal(momentoPeru("2026-12-19T18:00:00Z", HOY), "mañana 13:00");
  assert.equal(momentoPeru("2026-12-18T18:00:00Z", HOY), "hoy 13:00");
  assert.equal(momentoPeru("2027-01-02T04:59:00Z", HOY), "1 ene 2027 23:59");
  assert.equal(diaMesCorto("2026-09-23", HOY), "mié 23 set");
  assert.equal(diaMesCorto("2027-01-01", HOY), "vie 1 ene 2027");
  assert.equal(fechaLarga("2026-09-23", HOY), "miércoles 23 de setiembre");
  assert.equal(fechaLarga("2027-01-01", HOY), "viernes 1 de enero de 2027");
});

test("isoPeru: fecha y hora de ANA (hora de Perú) a ISO", () => {
  assert.equal(isoPeru("2026-12-18", "19:00"), "2026-12-19T00:00:00.000Z");
  assert.equal(isoPeru("2026-12-01", "7:05"), "2026-12-01T12:05:00.000Z");
  assert.equal(isoPeru("2026-12-01"), "2026-12-01T05:00:00.000Z");
  assert.equal(isoPeru(null, "10:00"), null);
  assert.equal(isoPeru("ayer", "10:00"), null);
});

test("desdeCuando y deCuando: frases con la preposición correcta", () => {
  const hoy1809 = isoPeru(HOY, "18:09");
  const ayer0600 = isoPeru("2026-12-17", "06:00");
  const unoDic = isoPeru("2026-12-01", "20:21");
  assert.equal(desdeCuando(hoy1809, HOY), "desde las 18:09");
  assert.equal(desdeCuando(ayer0600, HOY), "desde ayer a las 06:00");
  assert.equal(desdeCuando(unoDic, HOY), "desde el 1 dic");
  assert.equal(deCuando(hoy1809, HOY), "de las 18:09");
  assert.equal(deCuando(ayer0600, HOY), "de ayer a las 06:00");
  assert.equal(deCuando(unoDic, HOY), "del 1 dic");
  assert.equal(deCuando(isoPeru("2025-11-30", "10:00"), HOY), "del 30 nov 2025");
  // la una lleva artículo singular
  assert.equal(desdeCuando(isoPeru(HOY, "01:05"), HOY), "desde la 01:05");
  assert.equal(deCuando(isoPeru("2026-12-17", "01:30"), HOY), "de ayer a la 01:30");
  assert.equal(typeof fechaPeru(), "string");
});
