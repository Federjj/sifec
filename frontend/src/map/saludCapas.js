// Lo que la nota de una capa del mapa tiene que decir cuando SIFEC no pudo leer su fuente (módulo
// puro: lo prueba saludCapas.test.js).
//
// El worker escribe en la tabla latido, en cada vuelta de cada tarea, si pudo leer la fuente
// (lib/salud.js). Sin mirarlo, una capa vacía decía "No hay avisos de SENAMHI para hoy." aunque lo
// que fallaba era el lector de SIFEC: en un sistema de alerta es un falso negativo. Aquí se eligen,
// de las fallas de lib/salud.js (los mismos textos que la hoja "Tu zona ahora" y Alertas), las que
// tocan a cada capa:
//   avisos       el lector de avisos de SENAMHI (también el del aviso de lluvia de 24 h)
//   avisosClima  el lector de avisos de SENAMHI, sin el de 24 h (es de lluvia: no toca a los de
//                calor, frío y viento)
//   rio          el lector de avisos hidrológicos de SENAMHI y la lectura de ANA (atrasada o caída: ANA
//                sin responder o sin nada nuevo, el relevo de ANA o la ingesta detenidos). La hora de la
//                lectura decide aunque falte el latido (lib/salud.js anaAtrasada); sin él, el texto es neutro
//   zona         lo mismo que rio más el de avisos (las señales de la zona salen de los tres)
// Con varias tareas caídas a la vez (el worker entero) va un solo texto, el de lib/salud.js.
// El pronóstico usa lib/pronostico.js notaPronostico con lectorFalla (ver layers/pronostico.js).
// La red hidrométrica de SENAMHI (capa hidroSenamhi, latido 'hidrometria') tiene su propia función,
// fallasHidroSenamhi: lib/salud.js no la cuenta entre las fuentes de "Tu zona ahora".
import {
  anaAtrasada, anaEnCorteLargo, fallasDeSalud, lecturaMasNueva, lectorFalla, lectorSinConfirmar, momentoLectura, relevoAlDia, saludDeLatidos,
  textoCorteLargo, ultimaLecturaPais,
} from "../lib/salud.js";
import { desdeCuando, fechaPeru, momentoPeru } from "../lib/tiempo.js";

const FUENTES = {
  avisos: { servicios: ["avisos"], codigos: ["avisos", "aviso24h"] },
  avisosClima: { servicios: ["avisos"], codigos: ["avisos"] },
  rio: { servicios: ["rios", "ingesta"], codigos: ["rios", "ana", "relevo"] },
  zona: { servicios: ["rios", "avisos", "ingesta"], codigos: ["rios", "avisos", "ana", "relevo"] },
};

// Fallas que no impiden leer lo principal de la fuente: con solo estas, "no hay avisos" sigue
// siendo cierto para el resto (el aviso de 24 h se dice aparte). En la red hidrométrica, sin los
// valores de la hora o con un nivel desconocido los niveles de las demás estaciones siguen valiendo.
const MENORES = new Set(["aviso24h", "hidro_valores", "hidro_nivel"]);

// [{ codigo, texto }] de lo que no se pudo leer para la capa `capa` (una clave de FUENTES),
// sin repetir; [] si todo anda bien. Sin latido no se afirma que un lector falló, pero la hora de ANA sí
// cuenta en las capas que la usan (rio y zona): con su lectura más nueva de más de 3 h, "No llegan datos
// nuevos de ANA desde..." (o el corte largo), sin culpar a nadie, como titular.py ana_caida.
//   latidos    filas de la tabla latido (lib/queries.js getLatido) o null si no se pudo pedir
//   anaUltima  la lectura de ANA más nueva que tiene la capa, de una estación con nivel de alerta
//              (anaUltimaCapa), para decir de cuándo es el dato si ANA no respondió o no publica nada nuevo
//   anaCaptura cuándo llegó esa lectura (lib/salud.js capturaMasNueva; null si no se sabe): la hora del
//              relevo de ANA detenido, como titular.py ana_desde
export function fallasCapa(latidos, capa, { anaUltima = null, anaCaptura = null, ahora = Date.now() } = {}) {
  const f = FUENTES[capa];
  if (!f) return [];
  const conLatido = Array.isArray(latidos) && latidos.length > 0;
  const deAna = f.servicios.includes("ingesta");
  if (!conLatido && !deAna) return [];
  const salud = saludDeLatidos(conLatido ? latidos : [], ahora);
  const atrasada = deAna && anaAtrasada(salud, anaUltima, ahora);
  // con `ahora`, un corte largo de ANA va con el texto de lib/salud.js textoCorteLargo, como en la web
  const todas = fallasDeSalud(salud, { anaUltima, anaCaptura, atrasada, hoy: fechaPeru(ahora), conDia: true, ahora });
  const caida = f.servicios.some((s) => salud[s]?.viejo);
  const out = [];
  for (const x of todas) {
    const toca =
      f.codigos.includes(x.codigo) ||
      (x.codigo === "viejo" && f.servicios.includes(x.servicio)) ||
      (x.codigo === "sifec" && caida);
    if (toca && !out.some((o) => o.texto === x.texto)) out.push({ codigo: x.codigo, texto: x.texto });
  }
  // ANA no publica nada nuevo y quien la lee no anotó fallas (el relevo al día, o la ingesta que sí la leyó):
  // ninguna falla lo dice y la capa no puede quedar "sin señales" (titular.py: "no llegan datos nuevos de
  // ANA"). Si ANA no respondió o la falla es de SIFEC (el relevo detenido, o la ingesta sin relevo al día),
  // ya lo dice su texto. En un corte largo, "Los caudales de ANA no llegan a SIFEC desde el 19 dic."
  const sifecAna = Boolean(salud.ingesta?.viejo) && !relevoAlDia(salud);
  if (atrasada && !sifecAna && !todas.some((x) => x.codigo === "ana" || x.codigo === "relevo")) {
    const desde = anaUltima ? ` ${desdeCuando(anaUltima, fechaPeru(ahora))}` : "";
    const larga = anaEnCorteLargo(salud, { ultimaPais: anaUltima, captura: anaCaptura, atrasada, ahora });
    out.push({ codigo: "ana", texto: larga ? textoCorteLargo(anaUltima, fechaPeru(ahora)) : `No llegan datos nuevos de ANA${desde}.` });
  }
  return out;
}

// La lectura de ANA más nueva que una capa le pasa a fallasCapa (`anaUltima`), la misma del país que usa
// usePanorama (lib/salud.js ultimaLecturaPais, como titular.py SQL_ANA): solo de estaciones con nivel de
// alerta (una sin él, medida hace 1 h, no dice que lleguen las que deciden el color) de caudal_actual o, sin
// ninguna (esa vista solo trae ayer y hoy: en un corte largo de ANA queda vacía), la última del historial que
// trae `pedirRespaldo` (lib/queries.js getUltimaLecturaCaudal, en su caché de 10 min). Sin ella la nota no
// sabía desde cuándo y decía "ANA no respondió en la última actualización..." en vez de "Los caudales de ANA
// no llegan a SIFEC desde el 19 dic.". Si el respaldo falla, null, como antes. Promesa de un ISO o null.
export async function anaUltimaCapa(caudales, pedirRespaldo = null) {
  const ultima = lecturaMasNueva(caudales, { conUmbral: true });
  if (ultima || !pedirRespaldo) return ultima;
  try {
    const f = await pedirRespaldo();
    return ultimaLecturaPais(caudales, f ? momentoLectura(f) : null);
  } catch {
    return null;
  }
}

// Si una capa está en un corte largo de ANA (lib/salud.js anaEnCorteLargo), con su latido y su `anaUltima`
// (anaUltimaCapa): sus popups nombran la estación sin datos con la fecha de su última lectura
// (lib/zonaRio.js estadoZona `corteLargo`). Sin latido decide la hora, como usePanorama p.anaLarga.
export function corteLargoCapa(latidos, { anaUltima = null, anaCaptura = null, ahora = Date.now() } = {}) {
  const salud = saludDeLatidos(Array.isArray(latidos) ? latidos : [], ahora);
  const atrasada = anaAtrasada(salud, anaUltima, ahora);
  return anaEnCorteLargo(salud, { ultimaPais: anaUltima, captura: anaCaptura, atrasada, ahora });
}

// Si alguna de las fallas impide leer lo principal de la fuente (no solo el aviso de 24 h).
export const fallaPrincipal = (fallas = []) => fallas.some((f) => !MENORES.has(f.codigo));

// El lector del pronóstico falló o dejó de correr (lib/salud.js lectorFalla); false sin latido.
export function pronosticoSinLeer(latidos, ahora = Date.now()) {
  if (!Array.isArray(latidos) || !latidos.length) return false;
  return lectorFalla(saludDeLatidos(latidos, ahora), "pronostico");
}

// La nota de la capa seguida de lo que no se pudo leer.
export function notaConFallas(nota, fallas = []) {
  return [nota, ...fallas.map((f) => f.texto)].filter(Boolean).join(" ");
}

// Si no se puede confirmar que el lector de avisos leyó bien en su última vuelta: sin latido (no se
// pudo pedir: null) o sin el de la tarea de avisos (lib/salud.js lectorSinConfirmar).
export function avisosSinConfirmar(latidos, ahora = Date.now()) {
  if (!Array.isArray(latidos)) return true;
  return lectorSinConfirmar(saludDeLatidos(latidos, ahora), "avisos");
}

// Nota de una capa de avisos cuando no hay ninguno para el día elegido: con el lector caído no se
// dice "No hay avisos" (sería un falso negativo), se dice qué falló; sin poder confirmar su última
// revisión (`sinConfirmar`), se dice lo que SIFEC tiene y que no se pudo comprobar. `de` acota de qué
// avisos habla ("de lluvia"): cada capa muestra solo los suyos y no puede decir que no hay ninguno.
export function notaSinAvisos(para, fallas = [], { sinConfirmar = false, de = "" } = {}) {
  if (fallaPrincipal(fallas)) return notaConFallas("", fallas);
  const avisos = de ? `avisos de SENAMHI ${de}` : "avisos de SENAMHI";
  if (sinConfirmar) {
    return notaConFallas(`SIFEC no tiene ${avisos} para ${para}. No se pudo comprobar cuándo los revisó por última vez.`, fallas);
  }
  return notaConFallas(`No hay ${avisos} para ${para}.`, fallas);
}

// Nota de la capa de zonas: si ningún río vigilado tiene señales pero alguna fuente de esas
// señales no se pudo leer, la zona queda "sin revisar", no "sin señales".
export function notaZonasConFallas(nota, { sinSenales = false, fallas = [] } = {}) {
  if (!fallas.length) return nota;
  if (sinSenales && fallaPrincipal(fallas)) {
    return notaConFallas("Ningún río vigilado tiene señales registradas, pero no todo se pudo revisar.", fallas);
  }
  return notaConFallas(nota, fallas);
}

// La nota que devuelve render(): con alguna falla, un objeto { texto, estado: "falla" } para que el
// panel de capas la muestre sin abrir la descripción (LayersPanel.jsx); sin fallas, el texto.
export function notaCapa(texto, fallas = []) {
  return fallas.length ? { texto, estado: "falla" } : texto;
}

// [{ codigo, texto }] de lo que SIFEC no pudo leer de la red hidrométrica de SENAMHI (latido
// 'hidrometria' de backend/ingesta/hidrometria.py); [] si anda bien o si no hay latido (sin latido no
// se afirma nada):
//   sifec          el worker entero no corre (el mismo texto de lib/salud.js)
//   hidro_viejo    la tarea no corre hace más de 3 vueltas: las lecturas pueden estar atrasadas
//   hidro_tablas   faltan las tablas (falla 'migracion'): la capa queda vacía
//   hidro_lista    no se pudo leer la lista de estaciones (falla 'estaciones'): no se guardó nada
//   hidro_valores  sin los valores de la hora (falla 'reporte'): las lecturas nuevas traen solo el
//                  nivel de alerta (menor: los niveles valen)
//   hidro_nivel    un nivel de alerta que SIFEC no conoce (falla 'nivel'): esas estaciones quedan sin
//                  nivel (menor)
export function fallasHidroSenamhi(latidos, { ahora = Date.now() } = {}) {
  if (!Array.isArray(latidos) || !latidos.length) return [];
  const salud = saludDeLatidos(latidos, ahora);
  const s = salud.hidrometria;
  if (!s) return [];
  const hoy = fechaPeru(ahora);
  if (s.viejo) {
    const worker = fallasDeSalud(salud, { hoy, conDia: true }).find((x) => x.codigo === "sifec");
    if (worker) return [{ codigo: "sifec", texto: worker.texto }];
    return [
      {
        codigo: "hidro_viejo",
        texto: s.ts
          ? `SIFEC no actualiza la red hidrométrica de SENAMHI ${desdeCuando(s.ts, hoy)}: las lecturas pueden estar atrasadas.`
          : "SIFEC no está actualizando la red hidrométrica de SENAMHI: las lecturas pueden estar atrasadas.",
      },
    ];
  }
  // "desde las 14:05" si se sabe desde cuándo falla; si no, "en su última revisión (hoy 19:48)", con el día
  // (lib/salud.js textoFalla con conDia, como los demás lectores)
  const cuando = s.desde ? desdeCuando(s.desde, hoy) : s.ts ? `en su última revisión (${momentoPeru(s.ts, hoy)})` : "en su última revisión";
  const out = [];
  if (s.fallas.includes("migracion")) out.push({ codigo: "hidro_tablas", texto: "SIFEC todavía no guarda la red hidrométrica de SENAMHI." });
  if (s.fallas.includes("estaciones"))
    out.push({ codigo: "hidro_lista", texto: `SIFEC no pudo leer la red hidrométrica de SENAMHI ${cuando}: las lecturas pueden estar atrasadas.` });
  if (s.fallas.includes("reporte"))
    out.push({
      codigo: "hidro_valores",
      texto: `SIFEC no pudo leer los valores de la red hidrométrica de SENAMHI ${cuando}: las lecturas nuevas traen solo el nivel de alerta.`,
    });
  if (s.fallas.includes("nivel"))
    out.push({ codigo: "hidro_nivel", texto: `SIFEC no reconoce el nivel de alerta de algunas estaciones de SENAMHI ${cuando}: quedan sin nivel.` });
  return out;
}
