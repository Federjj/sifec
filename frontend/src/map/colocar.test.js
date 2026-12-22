import test from "node:test";
import assert from "node:assert/strict";
import { anchoRotulo, anchoRotuloRio, colocar } from "./colocar.js";

// Cajas con los tamaños de estilos/mapa.css a escala local (map/acomodo.js): insignia de 28 px, disco
// del pronóstico de 28, disco de río de 26, rótulo de una localidad de 16 de alto y el de un río, de 28.
const insignia = (id, x, y, extra = {}) => ({ id, x, y, w: 28, h: 28, prioridad: 800, tipo: "insignia", ...extra });
const disco = (id, x, y, extra = {}) => ({ id, x, y, w: 28, h: 28, prioridad: 600, tipo: "disco", ...extra });
const rotulo = (texto) => ({ w: anchoRotulo(texto), h: 16 });

test("el usuario nunca se oculta, aunque todo lo tape", () => {
  const r = colocar([
    insignia("a", 100, 100, { prioridad: 900 }),
    disco("tuyo", 100, 100, { tipo: "usuario", prioridad: 0, rotulo: { w: 80, h: 16 } }),
    disco("otro", 102, 101, { prioridad: 700 }),
  ]);
  assert.equal(r.get("tuyo").estado, "visible");
  assert.equal(r.get("tuyo").rotulo, "der");
  assert.equal(r.get("otro").estado, "punto");
  // sin candidatos y chocando con el usuario: se pega a su izquierda, sin taparlo
  assert.equal(r.get("a").estado, "visible");
  assert.deepEqual([r.get("a").dx, r.get("a").dy], [-31, 0]);
});

test("escala país: la insignia de tu zona, sin candidatos, se pega a tu punto y no desaparece", () => {
  // punto del usuario de 10 px y la insignia de 22 px con su ancla casi encima (376 a zoom 5); la de
  // 24 h lleva su chip debajo (18 px más de alto y 36 de ancho)
  const tuyo = { id: "tuyo", x: 451, y: 393, w: 10, h: 10, prioridad: 0, tipo: "usuario", rotulo: rotulo("Cajamarca 24°/11°") };
  const r = colocar([
    tuyo,
    { id: "376", x: 451, y: 392, w: 22, h: 22, prioridad: 849, tipo: "insignia", candidatos: [] },
    { id: "24h", x: 452, y: 402, w: 36, h: 40, prioridad: 824, tipo: "insignia", candidatos: [] },
  ]);
  assert.equal(r.get("tuyo").rotulo, "der");
  assert.equal(r.get("376").estado, "visible");
  assert.deepEqual([r.get("376").dx, r.get("376").dy], [-19, 1]); // a la izquierda del punto
  assert.equal(r.get("24h").estado, "fusionado"); // "2 avisos"
  // si tampoco hay lugar a su lado (paneles alrededor), se oculta
  const tapado = colocar(
    [tuyo, { id: "376", x: 451, y: 392, w: 22, h: 22, prioridad: 849, tipo: "insignia", candidatos: [] }],
    { obstaculos: [{ x: 400, y: 393, w: 50, h: 200 }, { x: 451, y: 350, w: 60, h: 40 }, { x: 451, y: 436, w: 60, h: 40 }] }
  );
  assert.equal(tapado.get("376").estado, "oculto");
});

test("el rótulo del usuario se corre ante una insignia, pero siempre se ve", () => {
  const rot = { w: 120, h: 16 };
  const izq = colocar([
    disco("tuyo", 200, 100, { tipo: "usuario", rotulo: rot }),
    insignia("a", 290, 100), // sobre el lado derecho del rótulo
  ]);
  assert.equal(izq.get("a").estado, "visible");
  assert.equal(izq.get("tuyo").rotulo, "izq");
  const forzado = colocar([
    disco("tuyo", 200, 100, { tipo: "usuario", rotulo: rot }),
    insignia("a", 290, 100),
    insignia("b", 110, 100),
  ]);
  assert.equal(forzado.get("tuyo").rotulo, "der");
  // la insignia que solo tapa el rótulo no se pierde
  assert.equal(forzado.get("a").estado, "visible");
  assert.equal(forzado.get("b").estado, "visible");
});

test("los paneles: rótulos e insignias los evitan; un disco debajo no cambia", () => {
  const panel = { x: 300, y: 100, w: 100, h: 60 }; // de 250 a 350
  const r = colocar(
    [
      disco("a", 200, 100, { rotulo: { w: 80, h: 16 } }),
      insignia("b", 320, 100, { candidatos: [{ dx: 0, dy: 60 }] }),
      disco("c", 300, 110),
    ],
    { obstaculos: [panel] }
  );
  assert.equal(r.get("a").rotulo, "izq");
  assert.equal(r.get("b").estado, "visible");
  assert.deepEqual([r.get("b").dx, r.get("b").dy], [0, 60]);
  assert.equal(r.get("c").estado, "visible");
});

test("marcadores de otras capas (estaciones): el disco encima pasa a punto, los rótulos los evitan, la insignia no se mueve", () => {
  const estacion = (x, y) => ({ x, y, w: 24, h: 24 });
  const r = colocar(
    [
      disco("encima", 110, 105),
      disco("al_lado", 220, 100, { rotulo: { w: 80, h: 16 } }), // su rótulo a la derecha caería sobre la otra estación
      insignia("a", 100, 300),
    ],
    { fijos: [estacion(100, 100), estacion(280, 100), estacion(100, 300)] }
  );
  assert.equal(r.get("encima").estado, "punto");
  assert.equal(r.get("al_lado").estado, "visible");
  assert.equal(r.get("al_lado").rotulo, "izq");
  assert.equal(r.get("a").estado, "visible");
  assert.deepEqual([r.get("a").dx, r.get("a").dy], [0, 0]);
});

test("dos insignias que se tocan dan una sola, con la otra fusionada", () => {
  const r = colocar([insignia("376", 100, 100, { prioridad: 820 }), insignia("24h", 120, 110, { prioridad: 800 })]);
  assert.equal(r.get("376").estado, "visible");
  assert.equal(r.get("24h").estado, "fusionado");
  assert.equal(r.get("24h").en, "376");
  assert.equal(r.get("376").fusionados.length, 1);
  assert.deepEqual(r.get("376").fusionados, ["24h"]);
});

test("dos avisos juntos: la caja de la que queda crece con el chip «2 avisos» y no deja nada debajo", () => {
  // sin chip propio (un aviso sin "24 h"): al juntar otro aviso le aparece "2 avisos" (18 px más abajo)
  const chipJunto = { w: anchoRotulo("2 avisos", 11) + 4, h: 18 };
  const items = (claveB) => [
    insignia("a", 100, 100, { prioridad: 900, clave: "A", chipJunto }),
    insignia("b", 110, 105, { clave: claveB, chipJunto }),
    { id: "r", x: 100, y: 140, w: 26, h: 26, prioridad: 700, tipo: "rio" }, // un disco de río donde va el chip
  ];
  const r = colocar(items("B"));
  assert.equal(r.get("b").estado, "fusionado");
  assert.equal(r.get("r").estado, "punto");
  // el mismo aviso en otra ancla no cambia el chip: la caja queda como estaba y el río se ve
  const mismo = colocar(items("A"));
  assert.equal(mismo.get("b").estado, "fusionado");
  assert.equal(mismo.get("r").estado, "visible");
  // con chip propio ("24 h") solo crece a lo ancho: el río más abajo sigue a la vista
  const conChip = colocar([
    insignia("a", 100, 109, { h: 46, prioridad: 900, clave: "A", chipJunto: { ...chipJunto, h: 0 } }),
    insignia("b", 110, 105, { clave: "B", chipJunto }),
    { id: "r", x: 100, y: 150, w: 26, h: 26, prioridad: 700, tipo: "rio" },
  ]);
  assert.equal(conChip.get("r").estado, "visible");
});

test("una insignia que choca con el usuario usa su primer candidato libre", () => {
  const r = colocar([
    disco("tuyo", 100, 100, { tipo: "usuario" }),
    insignia("a", 105, 100, {
      candidatos: [
        { dx: 0, dy: 10 }, // sigue chocando
        { dx: 0, dy: -44 }, // libre
        { dx: 44, dy: 0 },
      ],
    }),
  ]);
  assert.equal(r.get("a").estado, "visible");
  assert.deepEqual([r.get("a").dx, r.get("a").dy], [0, -44]);
});

test("un disco que choca pasa a punto; el de más prioridad queda", () => {
  const r = colocar([disco("seco", 100, 100, { prioridad: 300 }), disco("tormenta", 110, 100, { prioridad: 700 })]);
  assert.equal(r.get("tormenta").estado, "visible");
  assert.equal(r.get("seco").estado, "punto");
  const lejos = colocar([disco("a", 0, 0), disco("b", 200, 0)]);
  assert.equal(lejos.get("b").estado, "visible");
});

test("un rótulo que no cabe a la derecha pasa a la izquierda", () => {
  const rot = rotulo("Bambamarca 22°/10°");
  const r = colocar([
    disco("a", 200, 100, { rotulo: rot, prioridad: 600 }),
    disco("b", 260, 100, { prioridad: 700 }), // a la derecha de "a", tapa su rótulo
  ]);
  assert.equal(r.get("a").estado, "visible");
  assert.equal(r.get("a").rotulo, "izq");
  // tampoco a la izquierda: sin rótulo
  const sin = colocar([
    disco("a", 200, 100, { rotulo: rot }),
    disco("b", 260, 100, { prioridad: 700 }),
    disco("c", 140, 100, { prioridad: 700 }),
  ]);
  assert.equal(sin.get("a").rotulo, null);
  // borde derecho de la vista
  const borde = colocar([disco("a", 300, 100, { rotulo: rot })], { ancho: 320 });
  assert.equal(borde.get("a").rotulo, "izq");
});

// ---------------------------------------------------------------------------
// Discos de río (tipo "rio") con rótulo en el acomodo
// ---------------------------------------------------------------------------
const rio = (id, x, y, extra = {}) => ({ id, x, y, w: 26, h: 26, prioridad: 700, tipo: "rio", rotulo: { w: anchoRotuloRio("Mashcón · Tranquilo"), h: 28 }, ...extra });
// en alerta o emergencia el rótulo va en una placa: 16 px más ancho y 6 más alto
const fuerte = (extra = {}) => ({ fuerte: true, prioridad: 950, rotulo: { w: anchoRotuloRio("Mashcón · En alerta") + 16, h: 34 }, ...extra });

test("río tranquilo: se ve con su rótulo y el disco del pronóstico que lo tapa pasa a punto", () => {
  const r = colocar([rio("mash", 300, 200), disco("caj", 300 + 60, 200, { prioridad: 650 })]);
  assert.equal(r.get("mash").estado, "visible");
  assert.equal(r.get("mash").rotulo, "der");
  assert.equal(r.get("caj").estado, "punto");
});

test("río tranquilo bajo una insignia: pasa a punto (el aviso no se mueve)", () => {
  const r = colocar([insignia("av", 300, 200), rio("mash", 305, 205)]);
  assert.equal(r.get("av").estado, "visible");
  assert.deepEqual([r.get("av").dx, r.get("av").dy], [0, 0]);
  assert.equal(r.get("mash").estado, "punto");
  assert.equal(r.get("mash").rotulo, null);
});

test("río en alerta: nunca se oculta, su rótulo se ve y la insignia encima tampoco se pierde", () => {
  const r = colocar([insignia("av", 300, 200, { candidatos: [] }), rio("mash", 305, 205, fuerte())]);
  assert.equal(r.get("mash").estado, "visible");
  assert.ok(r.get("mash").rotulo);
  assert.equal(r.get("av").estado, "visible");
});

test("río en alerta junto al borde derecho: el rótulo va a la izquierda", () => {
  const r = colocar([rio("mash", 780, 200, fuerte())], { ancho: 800 });
  assert.equal(r.get("mash").rotulo, "izq");
});

test("dos ríos tranquilos juntos: gana el de mayor prioridad, el otro es punto", () => {
  const r = colocar([rio("a", 300, 200, { prioridad: 710 }), rio("b", 320, 210, { prioridad: 700 })]);
  assert.equal(r.get("a").estado, "visible");
  assert.equal(r.get("b").estado, "punto");
});

test("rótulo del río que no cabe a ningún lado (paneles): el disco se ve sin rótulo", () => {
  const paneles = [
    { x: 420, y: 200, w: 120, h: 60 },
    { x: 180, y: 200, w: 120, h: 60 },
    { x: 300, y: 150, w: 200, h: 40 },
    { x: 300, y: 250, w: 200, h: 40 },
  ];
  const r = colocar([rio("mash", 300, 200)], { obstaculos: paneles });
  assert.equal(r.get("mash").estado, "visible");
  assert.equal(r.get("mash").rotulo, null);
});

test("el rótulo del usuario esquiva el disco de un río (va a la izquierda) y el río se ve", () => {
  const r = colocar([
    disco("tuyo", 455, 390, { tipo: "usuario", rotulo: rotulo("Cajamarca 24°/11°") }),
    rio("mash", 550, 374),
  ]);
  assert.equal(r.get("tuyo").rotulo, "izq");
  assert.equal(r.get("mash").estado, "visible");
});

test("un marcador fijo de otra capa (una estación) no vuelve punto a un río; su rótulo lo esquiva", () => {
  const estacion = { x: 300, y: 185, w: 24, h: 24 };
  const r = colocar([rio("mash", 300, 200)], { fijos: [estacion, { x: 340, y: 200, w: 24, h: 24 }] });
  assert.equal(r.get("mash").estado, "visible");
  assert.equal(r.get("mash").rotulo, "izq");
});

test("río vigilado tapado por el disco de tu localidad: se pega a un lado en vez de quedar como punto", () => {
  const tuyo = disco("tuyo", 300, 200, { tipo: "usuario", rotulo: rotulo("Cajamarca 24°/11°") });
  const r = colocar([tuyo, rio("mash", 306, 204, { vigilado: true, prioridad: 850 })]);
  assert.equal(r.get("mash").estado, "visible");
  assert.notDeepEqual([r.get("mash").dx, r.get("mash").dy], [0, 0]);
  // sin tocar el disco del usuario
  const m = r.get("mash");
  assert.ok(Math.abs(306 + m.dx - 300) >= (26 + 28) / 2 || Math.abs(204 + m.dy - 200) >= (26 + 28) / 2);
  // una estación cualquiera en el mismo lugar sigue pasando a punto
  assert.equal(colocar([tuyo, rio("otra", 306, 204)]).get("otra").estado, "punto");
});

test("río vigilado de más prioridad gana al disco de otra estación cercana", () => {
  const r = colocar([rio("jesus", 300, 200, { prioridad: 700 }), rio("mash", 320, 205, { prioridad: 850, vigilado: true })]);
  assert.equal(r.get("mash").estado, "visible");
  assert.deepEqual([r.get("mash").dx, r.get("mash").dy], [0, 0]);
});

test("el rótulo del río prueba arriba y abajo antes de rendirse", () => {
  // paneles a la izquierda y a la derecha, libre arriba
  const r = colocar([rio("mash", 300, 200)], { obstaculos: [{ x: 440, y: 205, w: 160, h: 40 }, { x: 160, y: 205, w: 160, h: 40 }] });
  assert.equal(r.get("mash").estado, "visible");
  assert.equal(r.get("mash").rotulo, "arr");
});

test("rombos: el que cae bajo el disco de un río o de otro rombo se corre alrededor; nunca se oculta", () => {
  const rombo = (id, x, y, extra = {}) => ({ id, x, y, w: 16, h: 16, prioridad: 101, tipo: "rombo", ...extra });
  const r = colocar([rio("mash", 300, 200, { rotulo: null }), rombo("9913", 304, 196), rombo("libre", 500, 200)]);
  assert.equal(r.get("mash").estado, "visible");
  assert.deepEqual([r.get("mash").dx, r.get("mash").dy], [0, 0]); // el río no se mueve
  const a = r.get("9913");
  assert.equal(a.estado, "visible");
  assert.ok(Math.abs(304 + a.dx - 300) >= (26 + 16) / 2 || Math.abs(196 + a.dy - 200) >= (26 + 16) / 2, "fuera del disco");
  assert.deepEqual([r.get("libre").dx, r.get("libre").dy], [0, 0]);
  // dos rombos encimados: el segundo se corre
  const dos = colocar([rombo("a", 100, 100, { prioridad: 102 }), rombo("b", 104, 102)]);
  assert.deepEqual([dos.get("a").dx, dos.get("a").dy], [0, 0]);
  assert.notDeepEqual([dos.get("b").dx, dos.get("b").dy], [0, 0]);
  // sin cadena: el rombo tapado por el río se corre sin empujar a los vecinos que estaban libres
  const cadena = colocar([
    rio("mash", 459, 429, { rotulo: null }),
    rombo("22", 458, 425, { prioridad: 102 }),
    rombo("16", 449, 370),
    rombo("14", 431, 328),
  ]);
  assert.deepEqual([cadena.get("16").dx, cadena.get("16").dy], [0, 0]);
  assert.deepEqual([cadena.get("14").dx, cadena.get("14").dy], [0, 0]);
  assert.notDeepEqual([cadena.get("22").dx, cadena.get("22").dy], [0, 0]);
  // un disco del pronóstico sobre un rombo pasa a punto (el rombo ocupa su lugar)
  assert.equal(colocar([rombo("a", 100, 100), disco("d", 105, 100)]).get("d").estado, "punto");
  // rodeado por todos lados: se queda en su lugar, visible
  const tapado = colocar([rombo("a", 100, 100)], { fijos: [{ x: 100, y: 100, w: 200, h: 200 }] });
  assert.equal(tapado.get("a").estado, "visible");
  assert.deepEqual([tapado.get("a").dx, tapado.get("a").dy], [0, 0]);
});

// ---------------------------------------------------------------------------
// Ancho de los rótulos (texto suelto con contorno blanco: estilos/mapa.css .loc-rot y .rio-rot)
// ---------------------------------------------------------------------------
test("el ancho estimado de un rótulo cubre lo que mide en Geist, sin pasarse mucho", () => {
  // anchos medidos con las métricas de Geist (@fontsource/geist), con 2 px del contorno blanco
  const medidos = [
    ["Cajamarca 21°/10°", 12, 107], // localidad: nombre en 500 y temperaturas en 400
    ["Bambamarca 22°/10°", 12, 124],
    ["Moyobamba 31°/20°", 12, 119],
    ["Marañón en Balsas", 12, 112], // río: 600
    ["Tranquilo 0,13 m³/s", 11, 101], // estado y medida de un río: 11 px
    ["Aviso rojo SENAMHI ANA: 938,54 m³/s", 11, 202],
  ];
  for (const [texto, px, medido] of medidos) {
    const w = anchoRotulo(texto, px);
    assert.ok(w >= medido * 0.97 && w <= medido * 1.25, `${texto}: ${w.toFixed(1)} px para ${medido}`);
  }
  // por omisión, 12 px: 0,55 em por letra y 8 px de aire
  assert.equal(anchoRotulo("Cajamarca"), 0.55 * 12 * 9 + 8);
  assert.ok(anchoRotulo("Cajamarca", 11) < anchoRotulo("Cajamarca"));
});

test("el rótulo de un río va en dos líneas: manda la más larga", () => {
  // «río · estado medida» (layers/rios.js): el río arriba en 12 px, lo demás abajo en 11
  const corto = "Mashcón · Tranquilo";
  const largo = "Mashcón · Tranquilo 0,13 m³/s";
  assert.equal(anchoRotuloRio(corto), Math.max(anchoRotulo("Mashcón"), anchoRotulo("Tranquilo", 11)));
  assert.equal(anchoRotuloRio(largo), anchoRotulo("Tranquilo 0,13 m³/s", 11));
  assert.ok(anchoRotuloRio(largo) < anchoRotulo(largo), "dos líneas: más angosto que en una");
  // un nombre largo manda sobre su estado
  assert.equal(anchoRotuloRio("Huallaga en Tingo María · Tranquilo"), anchoRotulo("Huallaga en Tingo María"));
  // el separador es el último « · » (un nombre de la fuente podría traer uno)
  assert.equal(anchoRotuloRio("Puente · Chamán · En alerta"), anchoRotulo("Puente · Chamán"));
  // sin separador, una línea
  assert.equal(anchoRotuloRio("Mashcón"), anchoRotulo("Mashcón"));
});
