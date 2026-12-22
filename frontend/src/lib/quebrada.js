// Aviso oficial de SENAMHI de posibles huaicos (activación de quebradas) en "Tu zona": lo que dice la
// web con la fila de la función quebrada_en(lon, lat) de la BD (migración 20261222000000_aviso_quebrada).
// Módulo puro (sin React ni red; lo prueba node --test). La consulta: hooks/useQuebrada.js; el bloque:
// components/AvisoQuebrada.jsx.
//
// quebrada_en devuelve siempre una fila:
//   estado       'con_zonas' | 'sin_zonas' | 'pendiente' | 'sin_lectura'
//   nivel        2 | 3 | 4 (o null): la zona de nivel más alto a 1 km o menos del punto
//   color        'amarillo' | 'naranja' | 'rojo'
//   distancia_m  0 dentro de la zona o a 225 m o menos (la precisión del dato: no es "exactamente
//                dentro"); si no, 226 a 1000
//   departamento, provincia, distrito  los de esa zona; provincia y distrito como los da SENAMHI, sin
//                tildes y a veces cortados ("Santa Cruz de Toled"): van tal cual
//   fecha, numero, inicio, fin  el aviso que rige (de las 13:00 de Lima de su fecha a las 13:00 del día
//                siguiente); leido_en: la última vez que el servidor lo confirmó (null si no lo leyó)
//
// Este aviso va aparte del nivel de la zona: no cambia el semáforo ni manda avisos al celular (no entra
// en lib/zonaAhora.js). Lo que se dice (textoQuebrada):
//   dentro       con_zonas a 0 m: arriba (destacado), con el color del aviso solo en el ícono y el borde
//   cerca        con_zonas a 226-1000 m: igual, "a X m o menos" (X: los metros redondeados hacia arriba a la
//                centena, una cota que nunca agranda la distancia)
//   lejos        con_zonas sin zona a 1 km o menos (en el país, más lejos): más abajo, en gris
//   sin_zonas    el aviso no marcó zonas: en gris, nunca verde ni "sin peligro"
//   pendiente    de 13:00 a 15:30 el aviso del día todavía no llega (no se muestra el anterior, ya venció)
//   sin_lectura  el servidor no pudo leerlo, la consulta falló en este equipo o el aviso que se tenía ya
//                venció: nunca se da por calma
import { diaLegible, fechaPeru, hhmmPeru, horaPeru, textoHace } from "./tiempo.js";

const DIA_MS = 86_400_000;

export const TITULO_QUEBRADA = "Aviso de posibles huaicos";
// nivel del aviso -> el color que dice SENAMHI y el tono de la web (clases tz-* de estilos/zona.css)
export const COLOR_QUEBRADA = { 2: "amarillo", 3: "naranja", 4: "rojo" };
export const TONO_QUEBRADA = { 2: "aviso", 3: "alerta", 4: "emergencia" };
// Qué hacer, por nivel: textos de la web y la app, no de SENAMHI (no se guardan los suyos).
export const ACCION_QUEBRADA = {
  2: "Las lluvias podrían activar quebradas: ten cuidado cerca de cauces y quebradas secas.",
  3: "Es probable que se activen quebradas: evita cauces y quebradas secas.",
  4: "Es muy probable que se activen quebradas: aléjate de cauces y quebradas.",
};
export const APARTE_QUEBRADA = "Es un aviso aparte: no cambia el nivel de tu zona.";
export const SIN_LECTURA_QUEBRADA = "No pudimos leer el aviso de huaicos de SENAMHI.";
// Lo que se sabe es que la capa que lee el servidor todavía no lo trae, no que SENAMHI no lo haya publicado.
export const PENDIENTE_QUEBRADA = "Todavía no tenemos el aviso de huaicos de hoy de SENAMHI. Lo revisamos cada media hora.";
// El servidor lo confirma cada 30 min: tres vueltas sin confirmarlo es una lectura vieja (la hora se resalta y
// lleva su edad).
export const LECTURA_VIEJA_MS = 90 * 60_000;

// La función todavía no existe en la BD (migración pendiente): PostgREST responde 404 con PGRST202
// (42883 si existe con otra firma). Entonces no se muestra nada, sin error.
export const faltaQuebrada = (e) => e?.code === "PGRST202" || e?.code === "42883";

// La fila de la respuesta (PostgREST devuelve una lista de una fila), o null.
export function filaQuebrada(data) {
  const f = Array.isArray(data) ? data[0] : data;
  return f && typeof f === "object" ? f : null;
}

// El punto que se consulta, redondeado a 4 decimales (~11 m: el GPS que afina no pide de nuevo por
// unos metros), y su clave de caché. null sin punto válido.
export function puntoQuebrada(origen) {
  if (origen?.[0] == null || origen?.[1] == null) return null;
  const lat = Number(origen[0]);
  const lon = Number(origen[1]);
  if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
  const r = (v) => Math.round(v * 1e4) / 1e4;
  return { lat: r(lat), lon: r(lon), clave: `quebrada:${r(lon).toFixed(4)},${r(lat).toFixed(4)}` };
}

// Lo que queda de la última respuesta (`previo`: { clave, grupo, fila, error, oculto, t } de
// hooks/useQuebrada.js) cuando falla la consulta del punto `clave` del grupo `grupo` en este equipo (red, tope
// de tiempo). Una recarga que falla no borra lo que ya se veía: ni la del mismo punto ni la de un punto nuevo
// del mismo grupo (el GPS que afina), que mientras se consulta ya muestra lo del punto anterior. Pasa al punto
// nuevo con el error, como si lo anterior fuera suyo, hasta la próxima vuelta. De otro grupo (otra ciudad, o
// de la ciudad al GPS) no queda nada de otro lugar: sin fila, "No pudimos leer el aviso de huaicos de SENAMHI."
export function trasFalloQuebrada(previo, { clave, grupo = null, error = null, t = Date.now() } = {}) {
  if (previo?.clave === clave) return { ...previo, error, t };
  if (previo?.fila != null && previo.grupo === grupo) return { ...previo, clave, error, t };
  return { clave, grupo, fila: null, error, oculto: false, t };
}

// Metros redondeados hacia arriba a la centena: 226 -> 300, 461 -> 500, 954 -> 1000.
export const metrosHaciaArriba = (m) => Math.ceil(Number(m) / 100) * 100;

// "a 300 m o menos" (226 a 300 m); de 901 a 1000 m, "a 1 km o menos". Una cota: "a unos 400 m" por 301 m
// agrandaba la distancia a la zona. Sin metros (no debería pasar con una zona), lo único seguro: a 1 km o menos.
function aDistancia(m) {
  if (m == null || !Number.isFinite(Number(m))) return "a 1 km o menos";
  const x = metrosHaciaArriba(m);
  return x >= 1000 ? "a 1 km o menos" : `a ${x} m o menos`;
}

const diaVecino = (hoy, n) => fechaPeru(Date.parse(`${hoy}T12:00:00-05:00`) + n * DIA_MS);

// "hoy a las 13:00", "ayer a las 13:00", "mañana a las 13:00" o "el 20 dic a las 13:00" (hora de
// Perú; la una lleva artículo singular: "hoy a la 01:05"). null si la fecha no se entiende.
export function momentoAviso(fecha, hoy = fechaPeru()) {
  const ms = Date.parse(fecha ?? "");
  if (!Number.isFinite(ms)) return null;
  const dia = fechaPeru(ms);
  const hhmm = hhmmPeru(ms);
  const las = `${hhmm.startsWith("01:") ? "la" : "las"} ${hhmm}`;
  const cuando = dia === diaVecino(hoy, 1) ? "mañana" : diaLegible(dia, hoy); // "hoy" | "ayer" | "20 dic"
  return `${/^\d/.test(cuando) ? `el ${cuando}` : cuando} a ${las}`;
}

// "a las 04:34" (hoy), "ayer a las 23:34" o "el 20 dic a las 23:34"
function momentoLeido(fecha, hoy) {
  const m = momentoAviso(fecha, hoy);
  return m?.startsWith("hoy ") ? m.slice(4) : m;
}

// "Aviso N.º 355, vigente desde ayer a las 13:00 hasta hoy a las 13:00 (hora de Lima)."
function datosAviso(f, hoy) {
  const desde = momentoAviso(f.inicio, hoy);
  const hasta = momentoAviso(f.fin, hoy);
  const nombre = f.numero != null ? `Aviso N.º ${f.numero}` : "Aviso de SENAMHI";
  if (desde && hasta) return `${nombre}, vigente desde ${desde} hasta ${hasta} (hora de Lima).`;
  if (hasta) return `${nombre}, vigente hasta ${hasta} (hora de Lima).`;
  return f.numero != null ? `${nombre}.` : null;
}

// Desde dónde se mide: la ubicación de la persona o el centro de la ciudad elegida (y entonces se dice).
function lugarDe({ porGps, ciudad }) {
  if (porGps) return { esta: "Estás", de: "de tu ubicación" };
  const centro = ciudad ? `centro de ${ciudad}` : "centro de la ciudad elegida";
  return { esta: `El ${centro} está`, de: `del ${centro}` };
}

// El distrito y la provincia de la zona, tal como los da SENAMHI.
function lugarZona(f) {
  if (f.distrito) return `La zona está en el distrito de ${f.distrito}${f.provincia ? `, provincia de ${f.provincia}` : ""}.`;
  if (f.provincia) return `La zona está en la provincia de ${f.provincia}.`;
  return null;
}

const BASE = {
  destacado: false,
  nivel: null,
  color: null,
  tono: null,
  accion: null,
  lugar: null,
  aparte: null,
  nota: null,
  datos: null,
  lectura: null,
  lecturaVieja: false,
  conFuente: false,
};

// Lo que dice el bloque del aviso de huaicos para una fila de quebrada_en (null: la consulta falló en
// este equipo). `porGps`: el punto es la ubicación de la persona; si no, el centro de `ciudad`.
// Devuelve { estado, destacado, nivel, color, tono, frase, accion, lugar, aparte, nota, datos, lectura,
// lecturaVieja, conFuente }:
//   estado     dentro | cerca | lejos | sin_zonas | pendiente | sin_lectura
//   destacado  va arriba, justo debajo de la tarjeta del nivel (dentro o cerca)
//   tono       aviso | alerta | emergencia (tz-*), solo para el ícono y el borde; null en gris
//   frase      la oración principal; accion: qué hacer (destacado); lugar: el distrito de la zona
//   aparte     que no cambia el nivel de la zona (destacado); nota: que un huaico puede bajar igual
//   datos      número y vigencia del aviso; lectura: cuándo se leyó ("Leído a las 04:34."; con más de 90
//              min, con su edad: "Leído a las 03:14 (hace 1 h 31 min).") o, sin lectura, la última
//              ("Última lectura: 04:34."); lecturaVieja: más de 90 min
//   conFuente  se muestran datos del aviso: va la leyenda literal de SENAMHI
export function textoQuebrada(fila, { porGps = false, ciudad = null, ahora = Date.now() } = {}) {
  const hoy = fechaPeru(ahora);
  const sinLeer = (leido = null) => ({
    ...BASE,
    estado: "sin_lectura",
    frase: SIN_LECTURA_QUEBRADA,
    lectura: Number.isFinite(Date.parse(leido ?? "")) ? `Última lectura: ${horaPeru(leido, hoy)}.` : null,
  });
  const f = filaQuebrada(fila);
  if (!f) return sinLeer();
  // un aviso que ya venció no se muestra como el que rige: hasta la próxima consulta no se sabe el nuevo
  const finMs = Date.parse(f.fin ?? "");
  if (Number.isFinite(finMs) && ahora >= finMs) return sinLeer();

  const leidoMs = Date.parse(f.leido_en ?? "");
  // una lectura vieja dice su edad en el texto, no solo con el color y el reloj del bloque
  const vieja = Number.isFinite(leidoMs) && ahora - leidoMs > LECTURA_VIEJA_MS;
  const conAviso = {
    datos: datosAviso(f, hoy),
    lectura: Number.isFinite(leidoMs) ? `Leído ${momentoLeido(f.leido_en, hoy)}${vieja ? ` (${textoHace(ahora - leidoMs)})` : ""}.` : null,
    lecturaVieja: vieja,
    conFuente: true,
  };
  const { esta, de } = lugarDe({ porGps, ciudad });

  if (f.estado === "con_zonas") {
    const nivel = [2, 3, 4].includes(Number(f.nivel)) ? Number(f.nivel) : null;
    if (nivel == null) {
      return {
        ...BASE,
        ...conAviso,
        estado: "lejos",
        // en el país: no se sabe dónde (quebrada_en solo busca a 1 km o menos, con el borde incluido)
        frase: `SENAMHI marcó zonas de posibles huaicos en el país; ninguna a 1 km o menos ${de}.`,
        nota: "Un huaico también puede bajar fuera de esas zonas.",
      };
    }
    const color = COLOR_QUEBRADA[nivel];
    const dentro = f.distancia_m != null && Number(f.distancia_m) === 0;
    return {
      ...BASE,
      ...conAviso,
      estado: dentro ? "dentro" : "cerca",
      destacado: true,
      nivel,
      color,
      tono: TONO_QUEBRADA[nivel],
      frase: dentro
        ? `${esta} en una zona de aviso ${color} por posible activación de quebradas (huaicos) de SENAMHI.`
        : `Hay una zona de aviso ${color} de huaicos ${aDistancia(f.distancia_m)} ${de}.`,
      accion: ACCION_QUEBRADA[nivel],
      lugar: lugarZona(f),
      aparte: APARTE_QUEBRADA,
    };
  }
  if (f.estado === "sin_zonas") {
    // antes de las 13:00 rige el de ayer: "de hoy" solo si es de hoy
    const cual = f.fecha === hoy ? "de hoy" : "que rige ahora";
    return {
      ...BASE,
      ...conAviso,
      estado: "sin_zonas",
      frase: `El aviso de huaicos de SENAMHI ${cual} no marca zonas.`,
      nota: "Aun así, puede bajar un huaico si llueve fuerte.",
    };
  }
  if (f.estado === "pendiente") return { ...BASE, estado: "pendiente", frase: PENDIENTE_QUEBRADA };
  // 'sin_lectura' o un estado que esta versión no conoce: nunca calma
  return sinLeer(f.leido_en);
}
