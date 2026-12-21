// Un solo formato para los números y las distancias de toda la web (antes había siete: "1.2 km" en
// "Tu zona ahora" y "a 1,2 km" en "A dónde acudir", en la misma hoja). Módulo puro: lo prueba
// node --test (formato.test.js).
//
// Separador decimal: coma, como se escribe en el español del Perú según la norma de unidades (y como
// ya decían acudir.js y geolocalizacion.js). Para pasar al punto basta cambiar SEP: el resto sale
// solo. Con coma se usa el formato "es" (miles con punto desde 10 000: 1234,5 y 12.345,6); con
// punto, "es-PE" (1,234.5). No depende del idioma del navegador.
export const SEP = ",";
const LOCALE = SEP === "," ? "es" : "es-PE";

const formatos = new Map();
function formato(min, max) {
  const clave = `${min}:${max}`;
  if (!formatos.has(clave)) formatos.set(clave, new Intl.NumberFormat(LOCALE, { minimumFractionDigits: min, maximumFractionDigits: max }));
  return formatos.get(clave);
}

const valido = (v) => v != null && v !== "" && Number.isFinite(Number(v));

// Número con `d` decimales fijos: num(2.3, 1) -> "2,3"; num(229) -> "229". "—" si no es un número.
export function num(v, d = 0) {
  return valido(v) ? formato(d, d).format(Number(v)) : "—";
}

// Número con hasta `max` decimales (sin ceros de más): cifra(14) -> "14"; cifra(1.456) -> "1,46".
// Es el de las mediciones y umbrales ("Lleva 2,83 m³/s"). "—" si no es un número.
export function cifra(v, max = 2) {
  return valido(v) ? formato(0, max).format(Number(v)) : "—";
}

// Distancia en metros, redondeada para leer: menos de 995 m, de 10 en 10 ("850 m"; nunca "0 m": lo
// más cerca que se dice es "10 m"); menos de 9950 m, en km con un decimal ("2,3 km", "1,0 km"); desde
// ahí, en km enteros ("10 km", "42 km"). null si no es un número.
export function km(m) {
  if (!valido(m)) return null;
  const metros = Math.max(0, Number(m));
  if (metros < 995) return `${Math.max(10, Math.round(metros / 10) * 10)} m`;
  if (metros < 9950) return `${num(metros / 1000, 1)} km`;
  return `${num(metros / 1000, 0)} km`;
}
