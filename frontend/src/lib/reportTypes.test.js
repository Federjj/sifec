import test from "node:test";
import assert from "node:assert/strict";
import { REPORT_TYPE, REPORT_TYPES, tintaSobre } from "./reportTypes.js";

test("tipos de reporte: ids únicos y etiquetas sin cortes a mano", () => {
  assert.equal(new Set(REPORT_TYPES.map((t) => t.id)).size, REPORT_TYPES.length);
  for (const t of REPORT_TYPES) {
    assert.equal(REPORT_TYPE[t.id], t);
    assert.ok(!/-\s/.test(t.label), `${t.id}: la etiqueta no lleva guiones de corte`);
    assert.equal("labelpers" in t, false);
  }
});

test("tinta del ícono: blanco en los colores oscuros, gris oscuro en los claros", () => {
  assert.equal(tintaSobre("#3B3BEB"), "#FFFFFF"); // inundación (azul)
  assert.equal(tintaSobre("#111111"), "#FFFFFF"); // vía bloqueada
  assert.equal(tintaSobre("#3BEBEB"), "#1F2937"); // lluvia intensa (cian): blanco daba 1,5:1
  assert.equal(tintaSobre("#EBEB3B"), "#1F2937"); // atasco (amarillo): blanco daba 1,3:1
  assert.equal(tintaSobre("#F58E27"), "#1F2937"); // bache (naranja): blanco daba 2,4:1
  assert.equal(tintaSobre("nada"), "#FFFFFF");
});
