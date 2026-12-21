// Medidor de caudal frente a sus umbrales (components/MedidorCaudal.jsx): la escala del arco, sus
// tramos de color y las marcas, a partir de la fila de caudal_actual (ANA) y de textoRio de
// lib/lenguaje.js. Módulo puro: lo prueba node --test.
//
// Escala de crecida: 0 .. max(umbral_emergencia x 1,25, valor x 1,1); verde hasta el 80 % del
// umbral de alerta ("cerca" es criterio de SIFEC), ámbar hasta la alerta, naranja hasta la
// emergencia, rojo después. Umbrales de nivel bajo (vaciante, ue < ua): el arco se invierte, rojo a
// la izquierda. Sin umbral de alerta no hay tramos (solo el número); sin medición, arco gris.
// Un nivel (m, m s. n. m.) no arranca en 0: ver escalaNivel.
import { NIVEL_HEX } from "../map/palette.js";
import { cifra } from "./formato.js";

const VERDE = NIVEL_HEX.normal;
const AMBAR = NIVEL_HEX.aviso;
const NARANJA = NIVEL_HEX.alerta;
const ROJO = NIVEL_HEX.emergencia;
export const GRIS = NIVEL_HEX.sin_dato;

const num = (v) => cifra(v, 2); // coma decimal, como el resto de la web (lib/formato.js)

// ¿La unidad es de nivel (m, m s. n. m.) y no de caudal (m³/s)? Sin unidad se trata como caudal.
export const esNivel = (unidad) => Boolean(unidad) && !/\/\s*s\b/i.test(String(unidad));

// "Cerca del nivel de alerta" en un nivel: a 50 cm o menos (textoRio de lib/lenguaje.js); en el lago
// Titicaca no se usa (varía ~1 m en toda la temporada).
const CERCA_NIVEL = 0.5;
// La ventana de un nivel no pasa de 6 pasos por cada lado: más lejos, la aguja se queda en el borde
// (el número dice cuánto marca) y las marcas no se juntan.
const PASOS_MAX = 6;

// -> { modo: "crecida"|"bajo"|"sin_umbral"|"sin_medicion", min, max, fraccion (0..1), tramos:
//      [{ desde, hasta, color, f0, f1 }], marcas: [{ valor, texto, fraccion }] }; nivel: true si la
//      escala es una ventana de nivel. f0 y f1 son las fracciones del arco de cada tramo.
export function escalaMedidor(c) {
  const e = escalaBase(c);
  const min = e.min ?? 0;
  const ancho = e.max != null && e.max > min ? e.max - min : 1;
  const f = (v) => Math.min(1, Math.max(0, (v - min) / ancho));
  return { ...e, min, tramos: e.tramos.map((t) => ({ ...t, f0: f(t.desde), f1: f(t.hasta) })) };
}

function escalaBase(c) {
  const valor = c?.valor;
  const ua = c?.umbral_alerta;
  const ue = c?.umbral_emergencia;
  if (valor == null) return { modo: "sin_medicion", max: null, fraccion: 0, tramos: [], marcas: [] };
  if (ua == null) {
    const max = Math.max(valor * 1.25, 1e-9);
    return { modo: "sin_umbral", max, fraccion: Math.min(1, valor / max), tramos: [], marcas: [] };
  }
  if (esNivel(c.unidad)) return escalaNivel(valor, ua, ue, /titicaca/i.test(c.rio ?? ""));
  if (ue != null && ue < ua) {
    // vaciante: el peligro es que baje
    const max = Math.max(ua * 1.5, valor * 1.1);
    const tramos = [
      { desde: 0, hasta: ue, color: ROJO },
      { desde: ue, hasta: ua, color: NARANJA },
      { desde: ua, hasta: Math.min(max, ua + 0.5), color: AMBAR },
      { desde: Math.min(max, ua + 0.5), hasta: max, color: VERDE },
    ];
    const marcas = [
      { valor: ua, texto: `alerta ${num(ua)}`, fraccion: ua / max },
      { valor: ue, texto: `emergencia ${num(ue)}`, fraccion: ue / max },
    ];
    return { modo: "bajo", max, fraccion: Math.min(1, valor / max), tramos, marcas };
  }
  const max = Math.max((ue ?? ua) * 1.25, valor * 1.1);
  const cerca = Math.round(ua * 0.8 * 1000) / 1000; // sin colas de coma flotante (14 x 0,8 = 11,2)
  const tramos = [
    { desde: 0, hasta: cerca, color: VERDE },
    { desde: cerca, hasta: ua, color: AMBAR },
    ue != null ? { desde: ua, hasta: ue, color: NARANJA } : { desde: ua, hasta: max, color: NARANJA },
    ...(ue != null ? [{ desde: ue, hasta: max, color: ROJO }] : []),
  ];
  const marcas = [{ valor: ua, texto: `alerta ${num(ua)}`, fraccion: ua / max }];
  if (ue != null) marcas.push({ valor: ue, texto: `emergencia ${num(ue)}`, fraccion: ue / max });
  return { modo: "crecida", max, fraccion: Math.min(1, valor / max), tramos, marcas };
}

// Nivel (m, m s. n. m.): una ventana alrededor de los umbrales, no desde 0. Desde 0, el lago
// Titicaca (3808,28 con la alerta en 3809 y la emergencia en 3810,25) o el Ucayali en Pucallpa (146
// y 147) dejaban las dos marcas juntas al 80 % del arco, con los rótulos encimados, y la aguja quieta.
// El paso es la distancia entre los umbrales (1 m sin el de emergencia; 25 cm como mínimo). Crecida:
// la alerta a 2 pasos del borde izquierdo, la emergencia a 3/4 de paso del derecho. Vaciante: al
// revés, rojo a la izquierda. La ventana se estira hasta el valor (con 1/4 de paso de aire) hasta
// PASOS_MAX pasos de los umbrales.
function escalaNivel(valor, ua, ue, sinCerca) {
  const paso = Math.max(ue != null ? Math.abs(ua - ue) : 1, 0.25);
  const bajo = ue != null && ue < ua;
  const [min, max] = bajo
    ? [Math.max(Math.min(ue - 0.75 * paso, valor - paso / 4), ue - PASOS_MAX * paso), Math.min(Math.max(ua + 2 * paso, valor + paso / 4), ua + PASOS_MAX * paso)]
    : [Math.max(Math.min(ua - 2 * paso, valor - paso / 4), ua - PASOS_MAX * paso), Math.min(Math.max((ue ?? ua + paso) + 0.75 * paso, valor + paso / 4), (ue ?? ua) + PASOS_MAX * paso)];
  const fr = (v) => Math.min(1, Math.max(0, (v - min) / (max - min)));
  const cerca = sinCerca ? 0 : CERCA_NIVEL;
  const tramos = (
    bajo
      ? [
          { desde: min, hasta: ue, color: ROJO },
          { desde: ue, hasta: ua, color: NARANJA },
          { desde: ua, hasta: Math.min(max, ua + cerca), color: AMBAR },
          { desde: Math.min(max, ua + cerca), hasta: max, color: VERDE },
        ]
      : [
          { desde: min, hasta: Math.max(min, ua - cerca), color: VERDE },
          { desde: Math.max(min, ua - cerca), hasta: ua, color: AMBAR },
          { desde: ua, hasta: ue ?? max, color: NARANJA },
          ...(ue != null ? [{ desde: ue, hasta: max, color: ROJO }] : []),
        ]
  ).filter((t) => t.hasta > t.desde);
  const marcas = [{ valor: ua, texto: `alerta ${num(ua)}`, fraccion: fr(ua) }];
  if (ue != null) marcas.push({ valor: ue, texto: `emergencia ${num(ue)}`, fraccion: fr(ue) });
  return { modo: bajo ? "bajo" : "crecida", nivel: true, min, max, fraccion: fr(valor), tramos, marcas };
}

// Punto del semicírculo (de izquierda a derecha por arriba) para una fracción 0..1.
export function puntoArco(cx, cy, r, f) {
  const a = Math.PI * (1 - Math.min(1, Math.max(0, f)));
  return [cx + r * Math.cos(a), cy - r * Math.sin(a)];
}

// Trazo SVG del arco entre dos fracciones del semicírculo.
export function trazoArco(cx, cy, r, f0, f1) {
  const [x0, y0] = puntoArco(cx, cy, r, f0);
  const [x1, y1] = puntoArco(cx, cy, r, f1);
  return `M ${x0.toFixed(2)} ${y0.toFixed(2)} A ${r} ${r} 0 0 1 ${x1.toFixed(2)} ${y1.toFixed(2)}`;
}

// Giro de la aguja en grados (0 = izquierda, 180 = derecha; se aplica con rotate desde -90).
export const anguloAguja = (f) => -90 + 180 * Math.min(1, Math.max(0, f));

// Color del estado del río (textoRio.estado) para el arco de progreso y el número.
export const COLOR_ESTADO = { normal: VERDE, atento: AMBAR, alerta: NARANJA, emergencia: ROJO, sd: GRIS };
