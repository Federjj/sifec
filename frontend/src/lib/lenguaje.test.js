import test from "node:test";
import assert from "node:assert/strict";
import { estadoConFrase, resumenLluvia, resumenSinRepetir, textoRio } from "./lenguaje.js";

const MASHCON = { estacion: "Mashcón", rio: "Mashcon", unidad: "m³/s", umbral_alerta: 14, umbral_emergencia: 18, tendencia: "Ascendente" };

test("estadoConFrase: no repite la etiqueta cuando la frase ya empieza con ella", () => {
  const tranquilo = textoRio({ ...MASHCON, valor: 2.83 });
  assert.equal(tranquilo.etiqueta, "Tranquilo");
  assert.ok(tranquilo.frase.startsWith("Tranquilo."));
  assert.equal(estadoConFrase(tranquilo), tranquilo.frase); // antes: "Tranquilo. Tranquilo. Lleva..."
  // en alerta la frase no dice la etiqueta: va adelante
  const alerta = textoRio({ ...MASHCON, valor: 15 });
  assert.equal(estadoConFrase(alerta), `En alerta. ${alerta.frase}`);
  // río muy bajo (vaciante): "Río muy bajo por la temporada seca..." ya la dice
  const bajo = textoRio({ estacion: "X", rio: "Amazonas", unidad: "m", valor: 1.2, umbral_alerta: 2, umbral_emergencia: 1.5 });
  assert.equal(bajo.etiqueta, "Río muy bajo");
  assert.equal(estadoConFrase(bajo), bajo.frase);
  // "Cerca del nivel de alerta" no repite "Atento"
  const atento = textoRio({ ...MASHCON, valor: 12 });
  assert.equal(estadoConFrase(atento), `Atento. ${atento.frase}`);
  assert.equal(estadoConFrase(null), "");
});

// titular_zona de Cajamarca (tarea 'titular' del worker, reglas): el detalle repite el titular entero
const TITULAR =
  "Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo). 1 río está cerca de su nivel de alerta de ANA (criterio de SIFEC). El Niño costero: alerta según el ENFEN (comunicado).";
const DETALLE =
  "Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo). 1 río está cerca de su nivel de alerta de ANA (criterio de SIFEC). En la última hora llovió en 1 de sus 25 estaciones de SENAMHI (lo más: 0,2 mm en LA MUCHAL). El Niño costero: alerta según el ENFEN (comunicado). Fuentes (hora de Perú): avisos de SENAMHI leídos el 18 dic 23:18; caudales de ANA del 18 dic 22:00.";

test("resumenSinRepetir: el detalle que repite el titular va solo, una vez", () => {
  const r = resumenSinRepetir(TITULAR, DETALLE);
  assert.equal(r, DETALLE);
  assert.equal(r.split("El Niño costero").length, 2); // una sola vez
});

test("resumenSinRepetir: omite lo que la web ya dijo (con o sin el 'En' del principio)", () => {
  const local = "En Cajamarca: 3 avisos de SENAMHI por lluvias, vigentes o por empezar (el más alto, rojo).";
  const r = resumenSinRepetir(TITULAR, DETALLE, [local]);
  assert.ok(r.startsWith("1 río está cerca de su nivel de alerta de ANA"), r);
  assert.ok(!r.includes("3 avisos"));
  assert.ok(r.includes("En la última hora llovió en 1 de sus 25 estaciones"));
  assert.ok(r.endsWith("caudales de ANA del 18 dic 22:00."));
});

test("resumenSinRepetir: la misma oración con la fuente nombrada al final (Ucayali) sale una vez", () => {
  // la web (lib/nivel.js) y el servidor (titular_zona) dicen lo mismo; el servidor agrega "según ANA"
  const local = "En Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta.";
  const titular =
    "Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA. El Niño costero: alerta según el ENFEN (comunicado).";
  const detalle =
    "Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA. En la última hora no llovió en ninguna de sus 2 estaciones de SENAMHI con dato. El Niño costero: alerta según el ENFEN (comunicado).";
  const r = resumenSinRepetir(titular, detalle, [local]);
  assert.ok(!r.includes("1 río en alerta"), r);
  // lo demás va con su texto exacto (la fuente que no es la del final, también)
  assert.equal(r, "En la última hora no llovió en ninguna de sus 2 estaciones de SENAMHI con dato. El Niño costero: alerta según el ENFEN (comunicado).");
  // una fuente distinta en medio de la oración sí la hace otra oración
  assert.equal(resumenSinRepetir("Ucayali: 1 río en alerta según ANA en Pucallpa.", "", [local]), "Ucayali: 1 río en alerta según ANA en Pucallpa.");
  // y sin lo de la web, la oración del servidor queda tal cual, con su "según ANA"
  assert.ok(resumenSinRepetir(titular, detalle).startsWith("Ucayali: aviso amarillo de SENAMHI por lluvias, vigente o por empezar y 1 río en alerta según ANA."));
});

test("resumenSinRepetir: un detalle distinto (redactado aparte) va después del titular, sin repetir oraciones", () => {
  const r = resumenSinRepetir("Piura: aviso rojo de SENAMHI por lluvias. El Niño costero: alerta.", "El Niño costero: alerta. Lluvias intensas en la sierra de Piura hasta el domingo.");
  assert.equal(r, "Piura: aviso rojo de SENAMHI por lluvias. El Niño costero: alerta. Lluvias intensas en la sierra de Piura hasta el domingo.");
  assert.equal(resumenSinRepetir("Lima: sin avisos.", null), "Lima: sin avisos.");
  assert.equal(resumenSinRepetir(null, "Solo detalle."), "Solo detalle.");
  // nada nuevo: cadena vacía (la hoja no dibuja el párrafo)
  assert.equal(resumenSinRepetir("En Lima: 2 avisos.", "", ["En Lima: 2 avisos."]), "");
  // un decimal con coma o un "0,2 mm" no corta la oración
  assert.equal(resumenSinRepetir("Llovió 0,2 mm en La Muchal. Nada más.", "").split(". ").length, 2);
});

test("resumenLluvia: la cifra y 'mm' van con espacio duro (no se separan al cortar la línea)", () => {
  const ahora = new Date().toISOString();
  const filas = [
    { cod: "A", estacion: { nombre: "LA MUCHAL" }, precip_mm: 5.5, medido_en: ahora },
    { cod: "B", estacion: { nombre: "GRANJA PORCON" }, precip_mm: 0, medido_en: ahora },
  ];
  const r = resumenLluvia(filas, "Cajamarca");
  assert.ok(r.frase.includes("La Muchal 5,5\u00A0mm"), r.frase);
});
