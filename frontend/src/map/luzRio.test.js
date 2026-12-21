import test from "node:test";
import assert from "node:assert/strict";
import { claseLuz, conAvisoVigente } from "./luzRio.js";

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
