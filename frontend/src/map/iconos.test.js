import test from "node:test";
import assert from "node:assert/strict";
import { ESTILO_GLIFOS, GLIFOS, glifoClave, glifoDataUri, glifoSvg, svgDataUri } from "./iconos.js";
import { AGUA_HEX, PRONOSTICO_HEX } from "./palette.js";

test("hay un glifo para cada fenómeno de los avisos y del pronóstico, y uno por defecto", () => {
  for (const k of ["gota", "gota_rayo", "copo", "termometro", "termometro_frio", "viento", "sol", "sol_nube", "nube", "tendencia", "lluvia", "tormenta", "nieve"])
    assert.ok(k in GLIFOS, `falta ${k}`);
  assert.equal(glifoClave("no-existe"), "nube");
  assert.equal(glifoClave("tormenta"), "tormenta");
  assert.equal(glifoSvg("no-existe"), GLIFOS.nube);
});

test("los glifos van en línea (sin rellenos, degradados ni sombras) y con el agua del color del mapa", () => {
  for (const [k, svg] of Object.entries(GLIFOS)) {
    assert.match(svg, /^<svg viewBox="0 0 24 24" fill="none" stroke-width="1.75"/, k);
    assert.ok(!/url\(#|filter=|<linearGradient|fill="(?!none)/.test(svg), `${k}: solo trazos`);
  }
  for (const k of ["gota", "lluvia", "tendencia"]) assert.ok(GLIFOS[k].includes(`stroke="${AGUA_HEX.base}"`), k);
  assert.ok(GLIFOS.nieve.includes(`stroke="${PRONOSTICO_HEX.nieve}"`));
});

test("cada glifo como imagen es un SVG suelto con el mismo dibujo que en línea", () => {
  for (const k of Object.keys(GLIFOS)) {
    const uri = glifoDataUri(k);
    assert.ok(uri.startsWith("data:image/svg+xml;utf8,"));
    const svg = decodeURIComponent(uri.slice("data:image/svg+xml;utf8,".length));
    assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="0 0 24 24"/);
    assert.ok(svg.endsWith(GLIFOS[k].replace(/^<svg /, "")));
    assert.ok(!uri.includes("'"), "sin comillas simples: va dentro de url('...') o de un style=\"\"");
  }
  assert.equal(glifoDataUri("lluvia"), glifoDataUri("lluvia")); // memoria: la misma cadena
});

test("ESTILO_GLIFOS tiene una línea por glifo: la imagen y su máscara de un solo color", () => {
  for (const k of Object.keys(GLIFOS)) {
    assert.ok(ESTILO_GLIFOS.includes(`.glifo-img[data-g="${k}"]{background-image:url("data:image/svg+xml;utf8,`));
    assert.ok(ESTILO_GLIFOS.includes(`.glifo-mono[data-g="${k}"]{-webkit-mask-image:url("data:image/svg+xml;utf8,`));
  }
  assert.equal(ESTILO_GLIFOS.split("\n").length, Object.keys(GLIFOS).length);
  assert.ok(!svgDataUri(`<svg xmlns="http://www.w3.org/2000/svg"><path d='M0 0'/></svg>`).includes("'"));
});
