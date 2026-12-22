import test from "node:test";
import assert from "node:assert/strict";
import { ENLACES_SENAMHI, OBSERVATORIO_SENAMHI } from "./enlacesSenamhi.js";

test("los enlaces van al observatorio de SENAMHI, ninguno al sitio viejo", () => {
  assert.equal(OBSERVATORIO_SENAMHI, "https://observatorio.senamhi.gob.pe");
  for (const [clave, url] of Object.entries(ENLACES_SENAMHI)) {
    assert.ok(url.startsWith(`${OBSERVATORIO_SENAMHI}/`), clave);
    assert.doesNotMatch(url, /www\.senamhi\.gob\.pe|\?p=/, clave);
    assert.doesNotThrow(() => new URL(url), clave);
  }
  assert.equal(ENLACES_SENAMHI.avisos, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos");
  assert.equal(ENLACES_SENAMHI.aviso24h, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/aviso-lluvias-intensas-24h");
  assert.equal(ENLACES_SENAMHI.hidrologicos, "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos");
  assert.equal(ENLACES_SENAMHI.pronostico, "https://observatorio.senamhi.gob.pe/investigadores/tiempo/pronosticos");
  assert.equal(ENLACES_SENAMHI.estaciones, "https://observatorio.senamhi.gob.pe/investigadores/red-estaciones");
  assert.equal(ENLACES_SENAMHI.monitoreoHidrologico, "https://observatorio.senamhi.gob.pe/investigadores/agua/monitoreo-hidrologico");
});

test("la red hidrométrica enlaza la página de aquí, sin armar la suya", async () => {
  const { ENLACE_MONITOREO_SENAMHI } = await import("../lib/hidroSenamhi.js");
  assert.equal(ENLACE_MONITOREO_SENAMHI, ENLACES_SENAMHI.monitoreoHidrologico);
  const { readFile } = await import("node:fs/promises");
  const src = await readFile(new URL("../lib/hidroSenamhi.js", import.meta.url), "utf8");
  assert.doesNotMatch(src, /monitoreo-hidrologico/);
});

test("la capa del nowcasting enlaza al observatorio", async () => {
  // sin importar Leaflet: se lee del texto del archivo
  const { readFile } = await import("node:fs/promises");
  const src = await readFile(new URL("./layers/nowcast.js", import.meta.url), "utf8");
  assert.match(src, /URL_VISOR = ENLACES_SENAMHI\.nowcasting/);
  assert.doesNotMatch(src, /www\.senamhi\.gob\.pe/);
});
