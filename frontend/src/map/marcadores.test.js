import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { register } from "node:module";

// map/marcadores.js y map/markers.js le pasan su HTML a L.divIcon, y Leaflet necesita un navegador:
// aquí lo reemplaza un sustituto que devuelve las opciones del ícono, para leer el HTML y las medidas.
const LEAFLET = "data:text/javascript," + encodeURIComponent("export default { divIcon: (o) => ({ options: o }) };");
const GANCHO = `export async function resolve(e, c, sig) { return e === "leaflet" ? { url: ${JSON.stringify(LEAFLET)}, shortCircuit: true } : sig(e, c); }`;
register("data:text/javascript," + encodeURIComponent(GANCHO));

const { OLA_SOBRE_URI, OLA_URI, iconoIncidente, iconoInsignia, iconoLocalidad, iconoLugar, iconoRio, textoRotulo } = await import("./marcadores.js");
const { SVG, markerIcon } = await import("./markers.js");
const { AVISO_ARO, NIVEL_HEX, PRONOSTICO_HEX, RIO_HEX, SOBRE_HEX, TINTA_HEX } = await import("./palette.js");

const CSS = readFileSync(new URL("../estilos/mapa.css", import.meta.url), "utf8");
const html = (icono) => icono.options.html;
const decodificar = (uri) => decodeURIComponent(uri.slice("data:image/svg+xml;utf8,".length));
const rotulo = { nombre: "Mashcón", estado: "Cerca de alerta", valor: "0,13 m³/s" };

test("insignia de un aviso: cuadrado del color del nivel con el glifo en la tinta que se lee encima", () => {
  for (const [nivel, nombre] of [[2, "aviso"], [3, "alerta"], [4, "emergencia"]]) {
    const h = html(iconoInsignia({ glifo: "gota_rayo", nivel, chip: "24 h" }));
    assert.ok(h.startsWith(`<div class="mkr mk-ins" style="--c:${AVISO_ARO[nivel]};--sobre:${SOBRE_HEX[nombre]}">`), h);
    assert.ok(h.includes('<div class="ins-cuerpo"><i class="glifo-img glifo-mono" data-g="gota_rayo"></i></div>'));
    assert.ok(h.includes('<span class="ins-chip">24 h</span>'));
  }
  assert.ok(html(iconoInsignia({ glifo: "gota", nivel: 4 })).includes(`--sobre:${SOBRE_HEX.emergencia}`)); // blanco sobre el rojo
  // sin chip, vacío (el CSS no lo muestra: .ins-chip:empty); un glifo que no existe, la nube
  const sin = html(iconoInsignia({ glifo: "no-existe", nivel: 2 }));
  assert.ok(sin.includes('<span class="ins-chip"></span>'));
  assert.ok(sin.includes('data-g="nube"'));
  // un nivel que no es de aviso no deja una variable vacía
  assert.ok(html(iconoInsignia({ glifo: "gota", nivel: 1 })).includes(`--c:${NIVEL_HEX.sin_dato};--sobre:${SOBRE_HEX.sin_dato}`));
  assert.ok(html(iconoInsignia({ glifo: "gota", nivel: 3, chip: "<b>" })).includes("&lt;b&gt;"));
  const o = iconoInsignia({ glifo: "gota", nivel: 3 }).options;
  assert.deepEqual([o.iconSize, o.iconAnchor], [[0, 0], [0, 0]]); // el CSS dibuja alrededor del punto
});

test("disco de una localidad: glifo a dos tintas en un disco blanco, punto del color de su clase", () => {
  const h = html(iconoLocalidad({ glifo: "tendencia", clase: "lluvia", tono: "posible", posible: true, nombre: "Cajamarca", temps: "21°/10°" }));
  assert.ok(h.startsWith(`<div class="mkr mk-loc loc-lluvia posible" style="--c:${PRONOSTICO_HEX.posible}">`), h);
  assert.ok(h.includes('<div class="loc-cuerpo"><i class="glifo-img" data-g="tendencia"></i></div>'));
  assert.ok(h.includes('<span class="loc-rot">Cajamarca<span class="t">21°/10°</span></span>'));
  const seco = html(iconoLocalidad({ glifo: "sol", clase: "seco", nombre: "Ica <x>", temps: "30°/18°" }));
  assert.ok(seco.includes(`class="mkr mk-loc loc-seco" style="--c:${PRONOSTICO_HEX.seco}"`));
  assert.ok(seco.includes("Ica &lt;x&gt;"));
});

test("río: disco con la ola en la tinta de su estado y un rótulo de dos líneas", () => {
  const h = html(iconoRio({ estado: "atento", fuerte: false, rotulo }));
  assert.ok(h.startsWith(`<div class="mkr mk-rio" style="--c:${RIO_HEX.atento};--g:${TINTA_HEX.aviso};--sobre:${SOBRE_HEX.aviso}">`), h);
  assert.equal(RIO_HEX.atento, NIVEL_HEX.aviso);
  assert.ok(h.includes(`<div class="rio-cuerpo"><i class="glifo-img" style="background-image:url('${OLA_URI.atento}')"></i></div>`));
  assert.ok(h.includes('<span class="rio-rot"><b>Mashcón</b><span class="e">Cerca de alerta <span class="v">0,13 m³/s</span></span></span>'));
  assert.ok(!h.includes('class="pt"'), "sin el punto de color del rótulo viejo");
  // la ola de cada estado, en la tinta de su nivel (se lee sobre el disco blanco)
  const niveles = { normal: "normal", atento: "aviso", alerta: "alerta", emergencia: "emergencia", sd: "sin_dato" };
  for (const [estado, nivel] of Object.entries(niveles)) {
    assert.ok(decodificar(OLA_URI[estado]).includes(`stroke="${TINTA_HEX[nivel]}"`), estado);
    assert.ok(!OLA_URI[estado].includes("'"), "va entre comillas simples en el style");
  }
  // en alerta o emergencia: la placa del rótulo con el texto en --sobre (blanco sobre el rojo)
  const roja = html(iconoRio({ estado: "emergencia", fuerte: true, rotulo: { ...rotulo, estado: "En emergencia" } }));
  assert.ok(roja.startsWith(`<div class="mkr mk-rio fuerte" style="--c:${RIO_HEX.emergencia};--g:${TINTA_HEX.emergencia};--sobre:#FFFFFF">`));
  // y el disco lleno: la ola en la tinta que se lee sobre el relleno, no en la del disco blanco
  assert.ok(roja.includes(`background-image:url('${OLA_SOBRE_URI.emergencia}')`));
  assert.ok(decodificar(OLA_SOBRE_URI.emergencia).includes(`stroke="${SOBRE_HEX.emergencia}"`));
  assert.ok(decodificar(OLA_SOBRE_URI.alerta).includes(`stroke="${SOBRE_HEX.alerta}"`));
  assert.ok(html(iconoRio({ estado: "alerta", fuerte: false, rotulo })).includes(`url('${OLA_URI.alerta}')`), "un río muy bajo: disco blanco");
  for (const uri of Object.values(OLA_SOBRE_URI)) assert.ok(!uri.includes("'"), "va entre comillas simples en el style");
  assert.match(CSS, /\.mk-rio\.fuerte \.rio-cuerpo \{[^}]*background: var\(--c\);/);
  // sin medida, sin .v; un estado desconocido, sin dato
  const sd = html(iconoRio({ estado: "toString", fuerte: false, rotulo: { nombre: "Río <x>", estado: "Sin medición", valor: "" } }));
  assert.ok(sd.includes(`--c:${RIO_HEX.sd};--g:${TINTA_HEX.sin_dato}`));
  assert.ok(sd.includes('<b>Río &lt;x&gt;</b><span class="e">Sin medición</span></span>'));
  assert.ok(!sd.includes('class="v"'));
});

test("partes del rótulo de una estación: el río, su estado corto y la medida con coma decimal", () => {
  const c = { rio: "Mashcón", estacion: "Mashcón", valor: 0.134, unidad: "m³/s" };
  assert.deepEqual(textoRotulo(c, { estado: "normal" }), { nombre: "Mashcón", estado: "Tranquilo", valor: "0,13 m³/s" });
  assert.equal(textoRotulo({ ...c, estacion: "Balsas", rio: "Marañón" }, { estado: "alerta" }).nombre, "Marañón en Balsas");
  assert.equal(textoRotulo(c, { estado: "alerta", bajo: true }).estado, "Río muy bajo");
  assert.deepEqual(textoRotulo({ ...c, valor: null }, { estado: "sd" }), { nombre: "Mashcón", estado: "Sin medición", valor: "" });
});

test("desborde pasado: rombo hueco con cuántos junta o, si es uno, su año", () => {
  const uno = iconoIncidente({ anio: "’14" });
  assert.equal(uno.options.className, "mk-inc");
  assert.deepEqual([uno.options.iconSize, uno.options.iconAnchor], [[24, 24], [12, 12]]);
  assert.equal(html(uno), '<div class="inc"><span class="inc-linea"></span><span class="inc-rombo"></span><span class="inc-anio">’14</span></div>');
  const tres = html(iconoIncidente({ anio: "’14", n: 3 }));
  assert.ok(tres.includes('<span class="inc-n">×3</span>'));
  assert.ok(!tres.includes("inc-anio"));
});

test("lugar de un aviso del río: punto y nombre escapado", () => {
  const l = iconoLugar("Puente <Chamán>");
  assert.equal(l.options.className, "mk-lugar");
  assert.deepEqual([l.options.iconSize, l.options.iconAnchor], [[12, 12], [6, 6]]);
  assert.equal(html(l), '<span class="lug-punto"></span><span class="lug-rot">Puente &lt;Chamán&gt;</span>');
});

test("estaciones (24 px) y reportes (gota de 28 px con la punta sobre el punto): el tamaño lo pone el CSS", () => {
  const e = markerIcon(NIVEL_HEX.emergencia, SVG.wave);
  assert.equal(html(e), `<div class="mk" style="background:${NIVEL_HEX.emergencia};color:#FFFFFF">${SVG.wave}</div>`);
  assert.deepEqual([e.options.iconSize, e.options.iconAnchor], [[24, 24], [12, 12]]);
  assert.ok(html(markerIcon(NIVEL_HEX.aviso, SVG.wave)).includes("color:#1F2937"), "gris oscuro sobre el amarillo");
  const g = markerIcon("#2563A8", SVG.inundacion, { forma: "gota" });
  assert.ok(html(g).startsWith('<div class="mkpin" style="background:#2563A8;color:#FFFFFF">'));
  assert.deepEqual([g.options.iconSize, g.options.iconAnchor, g.options.popupAnchor], [[28, 28], [14, 34], [0, -30]]);
  for (const [k, svg] of Object.entries(SVG)) assert.ok(svg.includes('aria-hidden="true"'), k);
});

test("las clases y variables de cada marcador son las que dibuja estilos/mapa.css", () => {
  const clasesCss = new Set([...CSS.matchAll(/\.([a-z][\w-]*)/gi)].map((m) => m[1]));
  // loc-<clase>: solo "sin lluvia" (loc-seco) cambia el dibujo; las demás dicen la clase
  const sinEstilo = (c) => /^loc-(lluvia|tormenta|nieve)$/.test(c);
  const muestras = [
    iconoInsignia({ glifo: "gota", nivel: 3, chip: "24 h" }),
    iconoLocalidad({ glifo: "lluvia", clase: "lluvia", posible: true, nombre: "Chota", temps: "18°/6°" }),
    iconoLocalidad({ glifo: "sol", clase: "seco", nombre: "Ica", temps: "30°/18°" }),
    iconoRio({ estado: "alerta", fuerte: true, rotulo }),
    iconoIncidente({ anio: "’14", n: 2 }),
    iconoIncidente({ anio: "’14" }),
    iconoLugar("Puente Chamán"),
    markerIcon(NIVEL_HEX.normal, SVG.wave),
    markerIcon("#2563A8", SVG.inundacion, { forma: "gota" }),
  ];
  for (const icono of muestras) {
    const h = html(icono);
    const clases = [icono.options.className, ...[...h.matchAll(/class="([^"]*)"/g)].map((m) => m[1])]
      .join(" ")
      .split(/\s+/)
      .filter(Boolean);
    for (const c of clases) assert.ok(clasesCss.has(c) || sinEstilo(c), `.${c} no está en estilos/mapa.css`);
    for (const [, v] of h.matchAll(/(--[\w-]+):/g)) assert.ok(CSS.includes(`var(${v}`), `${v} no se usa en estilos/mapa.css`);
  }
});
