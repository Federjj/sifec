// Qué pudo revisar SIFEC antes de que la página Alertas diga "no hay alertas" (módulo puro, node --test).
//
// La lista vacía decía "No hay alertas de ríos ni de lluvia en Cajamarca" aunque ANA no enviara
// mediciones desde hacía días: en un sistema de alerta es un falso "todo tranquilo". Aquí se decide,
// con lo que ya trae usePanorama (p), si cada fuente de la lista se pudo revisar:
//   rios    las alertas de ríos de ANA (tipo caudal y nivel_bajo): hacen falta mediciones recientes
//   lluvia  la lluvia medida sobre la referencia de SENAMHI (tarea lluvia_nacional del worker)
// y, con eso, el título del estado vacío: "no hay" solo de lo revisado, "sin alertas registradas"
// si no se pudo revisar nada, y "revisando…" mientras todavía no se sabe.
//
// Estados de una fuente:
//   ok              se revisó: si no hay alertas, no las hay
//   sin_revisar     no se pudo (fuente caída, sin mediciones, consulta fallida): puede haber alertas
//   cargando        todavía no se sabe
//   sin_vigilancia  en esa zona SIFEC no tiene qué revisar (sin ríos con nivel de alerta de ANA, o
//                   sin ríos ni estaciones de lluvia): no hay alertas posibles, y p.local lo dice
// `notas`: lo que no se pudo leer en la fuente (textos de lib/salud.js, los mismos de la hoja "Tu zona
// ahora" y del mapa; en todo el país, con ANA sin nada nuevo y sin falla, el de la capa de ríos). Las
// razones propias de la zona (sin mediciones de sus ríos, consulta fallida, la lluvia sin revisar) no van
// como nota: ya las dice p.local, la frase de la zona sobre la lista.
// En un corte largo de ANA (lib/salud.js anaEnCorteLargo) la falla de ANA se dice una sola vez, con la fecha
// de la lectura más nueva del país: "Los caudales de ANA no llegan a SIFEC desde el 19 dic." como nota o,
// con la lista vacía, "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 19 dic."
// En el de la zona sola (ANA llega al resto del país y sus estaciones no publican hace más de 30 h: lib/salud.js
// corteLargoZona), lo mismo con la fecha de la zona: "En Cajamarca, los caudales de ANA no llegan a SIFEC
// desde el 18 dic." (no "SIFEC no pudo revisar los ríos": la falla no es de SIFEC).
import { anaAtrasada, anaEnCorteLargo, corteLargoZona, desdeElDia, lectorFalla, relevoAlDia, textoCorteLargo } from "./salud.js";
import { desdeCuando, fechaPeru } from "./tiempo.js";

// Qué fallas del latido tocan a cada fuente (como map/saludCapas.js para las capas del mapa).
export const FUENTES_ALERTAS = {
  // ANA no respondió o se detuvo el relevo que la lee ('relevo')
  rios: { servicios: ["ingesta"], codigos: ["ana", "relevo"] },
  lluvia: { servicios: ["lluvia_nacional"], codigos: ["lluvia_hora"] },
  // los avisos hidrológicos de SENAMHI (sección "Ríos vigilados"): lo de ANA ya va con rios
  hidro: { servicios: ["rios"], codigos: ["rios"] },
};

// Fuentes que la lista principal muestra con cada filtro de tipo (lib/alertas.js GRUPOS_TIPO). Los
// avisos de SENAMHI tienen su propia sección, con su propio "no hay": la lista principal no los nombra.
export const CATEGORIAS_TIPO = { todos: ["rios", "lluvia"], rios: ["rios"], lluvia: ["lluvia"], avisos: [] };

export const TEXTO_SIN_LATIDO = "No se pudo consultar cuándo revisó SIFEC sus fuentes por última vez: puede haber alertas que no se muestran.";
export const TEXTO_CONSULTA_RIOS = "No se pudieron consultar las mediciones de ANA: no se sabe si están al día.";

// Textos (sin repetir) de las fallas de `fallasFuentes` que tocan a la fuente: por su código, el
// latido viejo de su tarea o, con el worker entero caído ("sifec"), si su tarea es una de las caídas.
export function fallasDe(p, { servicios = [], codigos = [] } = {}) {
  const salud = p?.salud ?? {};
  const caida = servicios.some((s) => salud[s]?.viejo);
  const out = [];
  for (const f of p?.fallasFuentes ?? []) {
    const toca =
      codigos.includes(f?.codigo) ||
      (f?.codigo === "viejo" && servicios.includes(f.servicio)) ||
      (f?.codigo === "sifec" && caida);
    if (toca && f.texto && !out.includes(f.texto)) out.push(f.texto);
  }
  return out;
}

const conLatido = (p) => Object.keys(p?.salud ?? {}).length > 0;
const sinLecturaPais = (p) => p?.frescura?.ana?.ultima == null;
// Si la consulta `k` de usePanorama ya terminó al menos una vez, bien o mal (p.listos). Sin p.listos,
// por lo que dejó: los datos o el error.
const listo = (p, k, sinListos) => (p?.listos ? Boolean(p.listos[k]) : sinListos);
const latidoListo = (p) => listo(p, "latido", conLatido(p) || Boolean(p?.errores?.latido));
// los caudales (o su respaldo del historial): una lectura de ANA del país, o la consulta fallida
const riosListos = (p) => listo(p, "caudales", !sinLecturaPais(p) || Boolean(p?.errores?.caudales));

// ANA atrasada: p.anaAtrasada (usePanorama) o, con la forma vieja de `p`, lib/salud.js anaAtrasada.
const atrasadaDe = (p, ahora) => (typeof p?.anaAtrasada === "boolean" ? p.anaAtrasada : anaAtrasada(p?.salud, p?.frescura?.ana?.ultima ?? null, ahora));

// El corte largo de ANA: p.anaLarga (usePanorama) o, con la forma vieja de `p`, lib/salud.js anaEnCorteLargo.
function corteLargo(p, ahora) {
  if (typeof p?.anaLarga === "boolean") return p.anaLarga;
  const ultimaPais = p?.frescura?.ana?.ultima ?? null;
  return anaEnCorteLargo(p?.salud, { ultimaPais, captura: p?.frescura?.ana?.captura ?? null, atrasada: atrasadaDe(p, ahora), ahora });
}

// El corte largo de la zona sola (lib/nivel.js frasesEstado anaLargaZona): sus ríos sin medición (p.anaDesde,
// su lectura más nueva) hace más de 30 h, con ANA al día en el resto del país.
function corteLargoDeZona(p, ahora) {
  if (typeof p?.anaLargaZona === "boolean") return p.anaLargaZona;
  return corteLargoZona(p?.anaDesde ?? null, { atrasada: atrasadaDe(p, ahora), ahora });
}

function revisionRios(p, { zona, depto, ahora }) {
  const hoy = fechaPeru(ahora);
  const u = p?.frescura?.ana?.ultima ?? null;
  const lista = (iso) => `No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC${desdeElDia(iso, hoy)}.`;
  // en un corte largo, la falla de ANA con una sola fecha, la del país: la de su latido ya lo dice así
  const corte = corteLargo(p, ahora) ? { nota: textoCorteLargo(u, hoy), lista: lista(u) } : null;
  // en el de la zona sola, con la fecha de la zona (en todo el país no cuenta: ANA llega al resto)
  const corteZona =
    !corte && zona === "mia" && depto && corteLargoDeZona(p, ahora) ? { nota: textoCorteLargo(p.anaDesde, hoy, depto), lista: lista(p.anaDesde) } : null;
  const deAna = new Set((p?.fallasFuentes ?? []).filter((f) => f?.codigo === "ana").map((f) => f.texto));
  const notas = [...new Set(fallasDe(p, FUENTES_ALERTAS.rios).map((t) => (corte && deAna.has(t) ? corte.nota : t)))];
  const conError = (extra) => ({ estado: "sin_revisar", notas: extra && !notas.includes(extra) ? [...notas, extra] : notas });
  // sin revisar porque los caudales de ANA no llegan: la lista vacía lo dice con su fecha (vacioAlertas)
  const porCorte = (c = corte) => ({ ...conError(c.nota), corte: c });
  // la consulta de los caudales falló y no hay ninguna lectura de antes
  const consultaFallida = () => Boolean(p?.errores?.caudales) && sinLecturaPais(p);
  if (zona === "mia" && depto) {
    // con la zona sin alertas, frasesEstado (lib/nivel.js) ya dijo por qué no hay nivel
    const m = p?.motivoSinDato;
    if (m === "rios_cargando") return { estado: "cargando", notas };
    if (m === "rios_error") return conError();
    const cortado = corte ?? corteZona;
    if (m === "rios_sin_medicion") return cortado ? porCorte(cortado) : conError();
    // ríos conocidos sin ninguna lectura que el semáforo use (también con alertas de otro tipo)
    if (p?.anaDesde || (p?.riosConocidos > 0 && !p?.riosConDato)) return cortado ? porCorte(cortado) : conError();
    if (p?.riosConDato > 0) return { estado: "ok", notas };
    // sin ríos con nivel de alerta de crecida en la zona: frasesEstado lo sabe si su motivo es el de la
    // lluvia o si ANA solo midió estaciones de nivel bajo
    if (m === "cargando" || m === "lluvia_sin_revisar" || m === "sin_cobertura" || m === "solo_bajas") return { estado: "sin_vigilancia", notas };
    if (!riosListos(p)) return { estado: "cargando", notas };
    return consultaFallida() ? conError(TEXTO_CONSULTA_RIOS) : { estado: "sin_vigilancia", notas };
  }
  // todo el país: con ANA atrasada no se afirma "no hay alertas de ríos" (como p.pais)
  if (!riosListos(p)) return { estado: "cargando", notas };
  if (consultaFallida()) return conError(TEXTO_CONSULTA_RIOS);
  const porFalla = (p?.fallasFuentes ?? []).some((f) => FUENTES_ALERTAS.rios.codigos.includes(f?.codigo));
  const porHora = atrasadaDe(p, ahora);
  if (!porFalla && !porHora) return { estado: "ok", notas };
  // ANA no publica nada nuevo y quien la lee no anotó una falla (el relevo al día, o la ingesta que sí la
  // leyó): lo dice, como la nota de la capa de ríos (map/saludCapas.js fallasCapa); si no, se leería como
  // una falla de SIFEC. Con la ingesta detenida sin el relevo al día, ya lo dice su nota
  const sifecAna = Boolean(p?.salud?.ingesta?.viejo) && !relevoAlDia(p?.salud);
  if (corte) return porCorte();
  if (porFalla || sifecAna) return conError();
  return conError(`No llegan datos nuevos de ANA${u ? ` ${desdeCuando(u, hoy)}` : ""}.`);
}

function revisionLluvia(p, { zona, depto, hoy }) {
  const notas = fallasDe(p, FUENTES_ALERTAS.lluvia);
  if (!latidoListo(p)) return { estado: "cargando", notas };
  // sin latido (la consulta falló o no trajo filas) no se sabe si la lluvia se revisó
  if (!conLatido(p)) return { estado: "sin_revisar", notas: p?.errores?.latido ? [...notas, TEXTO_SIN_LATIDO] : notas };
  if (lectorFalla(p.salud, "lluvia_nacional") || p?.lluviaDesactualizada) {
    const propia = p?.lluviaActualizada ? `SIFEC no actualiza la lluvia de la última hora ${desdeCuando(p.lluviaActualizada, hoy)}.` : null;
    return { estado: "sin_revisar", notas: notas.length || !propia ? notas : [propia] };
  }
  // sin fila de la tarea en el latido: no se sabe si revisó la lluvia (el pie dice "sin dato")
  if (!p.salud.lluvia_nacional) return { estado: "sin_revisar", notas };
  if (zona === "mia" && depto) {
    const m = p?.motivoSinDato;
    if (m === "cargando") return { estado: "cargando", notas };
    if (m === "lluvia_sin_revisar") return { estado: "sin_revisar", notas };
    if (m === "sin_cobertura") return { estado: "sin_vigilancia", notas };
    // ANA solo midió estaciones de nivel bajo: el motivo no dice nada de la lluvia; lo dice usePanorama
    // lluviaZona (las estaciones de la zona que la regla revisa)
    if (m === "solo_bajas") {
      const lz = p?.lluviaZona;
      if (lz?.cargando) return { estado: "cargando", notas };
      if (!lz?.revisada) return { estado: "sin_revisar", notas };
      if (!(lz.estaciones > 0)) return { estado: "sin_vigilancia", notas };
    }
  }
  return { estado: "ok", notas };
}

// { rios: { estado, notas, corte? }, lluvia: { estado, notas } } para la zona elegida en la página
// ("mia": el departamento `depto`; "pais": todo el país). `corte` ({ nota, lista }): los ríos no se
// revisaron por un corte largo de ANA (del país o, en "mia", de la zona sola); la nota y lo que dice la
// lista vacía.
export function revisionAlertas(p, { zona = "mia", depto = null, ahora = Date.now(), hoy = fechaPeru(ahora) } = {}) {
  return {
    rios: revisionRios(p, { zona, depto, ahora }),
    lluvia: revisionLluvia(p, { zona, depto, hoy }),
  };
}

// Notas de las fuentes que muestra la lista con el filtro `tipo`, sin repetir (el worker caído sale
// una vez aunque toque a las dos).
export function notasAlertas(revision, tipo = "todos") {
  const out = [];
  for (const c of CATEGORIAS_TIPO[tipo] ?? []) for (const t of revision?.[c]?.notas ?? []) if (!out.includes(t)) out.push(t);
  return out;
}

// "lluvia medida", como el filtro (lib/alertas.js GRUPOS_TIPO) y el título de la lista (pages/Alertas.jsx):
// "no hay alertas de lluvia" se leía como "no hay avisos por lluvias", que van en su propia sección
const NOMBRE = { rios: "ríos", lluvia: "lluvia medida" };
const ARTICULO = { rios: "los ríos", lluvia: "la lluvia medida" };
const de = (cs) => cs.map((c) => NOMBRE[c]).join(" ni de "); // "ríos ni de lluvia medida"
const ninguna = (cs) => cs.map((c) => ARTICULO[c]).join(" ni "); // "los ríos ni la lluvia medida"
const ambas = (cs) => cs.map((c) => ARTICULO[c]).join(" y "); // "los ríos y la lluvia medida"

// Qué dice la lista vacía con el filtro `tipo`:
//   { mostrar: false }                   el filtro no tiene fuentes propias (solo avisos: los dice su sección)
//   { mostrar: true, cargando: true, titulo }  alguna fuente todavía no se sabe ("Revisando los ríos…")
//   { mostrar: true, titulo, texto }     texto: qué no se pudo revisar (null si se revisó todo); con el
//                                        corte largo de ANA, `dice`: las notas que el texto ya dice, para
//                                        no repetirlas arriba de la lista
export function vacioAlertas({ tipo = "todos", revision, zona = "mia", depto = null, conFiltros = false } = {}) {
  const categorias = CATEGORIAS_TIPO[tipo] ?? CATEGORIAS_TIPO.todos;
  if (!categorias.length) return { mostrar: false };
  const estado = (c) => revision?.[c]?.estado ?? "cargando";
  const cargando = categorias.filter((c) => estado(c) === "cargando");
  if (cargando.length) return { mostrar: true, cargando: true, titulo: `Revisando ${ambas(cargando)}…`, texto: null };

  const enZona = zona === "mia" && depto;
  const donde = enZona ? ` en ${depto}` : "";
  const filtros = conFiltros ? " con esos filtros" : "";
  const ok = categorias.filter((c) => estado(c) === "ok");
  const sinRevisar = categorias.filter((c) => estado(c) === "sin_revisar");
  // los ríos sin revisar por un corte largo de ANA: "No se muestran alertas de ríos de ANA: sus caudales no
  // llegan a SIFEC desde el 19 dic." (sin "SIFEC no pudo revisar": la falla no es de SIFEC); lo demás, como siempre
  const corte = sinRevisar.includes("rios") ? revision?.rios?.corte ?? null : null;
  const otras = corte ? sinRevisar.filter((c) => c !== "rios") : sinRevisar;
  const conCorte = (texto) => ({ texto: [corte?.lista, texto].filter(Boolean).join(" "), ...(corte ? { dice: [corte.nota] } : {}) });

  if (ok.length && !sinRevisar.length) return { mostrar: true, titulo: `No hay alertas de ${de(ok)}${donde}${filtros}`, texto: null };
  if (ok.length) {
    return {
      mostrar: true,
      titulo: `No hay alertas de ${de(ok)}${donde}${filtros}`,
      ...conCorte(otras.length ? `SIFEC no pudo revisar ${ninguna(otras)}: puede haber alertas de ${de(otras)} que no se muestran.` : null),
    };
  }
  if (sinRevisar.length) {
    const resto = otras.length ? `SIFEC no pudo revisar ${ninguna(otras)}: puede haber alertas${corte ? ` de ${de(otras)}` : ""} que no se muestran.` : null;
    return { mostrar: true, titulo: `Sin alertas registradas${donde}${filtros}`, ...conCorte(resto) };
  }
  // todo sin vigilancia: no hay qué revisar en la zona
  const titulo =
    categorias.length > 1
      ? `SIFEC no tiene ríos ni estaciones de lluvia que revisar${donde}`
      : categorias[0] === "rios"
        ? `SIFEC no tiene ríos con nivel de alerta de ANA${donde}`
        : `SIFEC no tiene estaciones de lluvia de SENAMHI que revisar${donde}`;
  return { mostrar: true, titulo, texto: null };
}

// Un río vigilado cuya medición de ANA no sirve para decir "sin señales" como si estuviera tranquilo
// (lib/zonaRio.js estadoZona, con el texto de lib/lenguaje.js textoRio en estado.t): sin lectura, o con
// lectura pero sin nivel de alerta publicado. null si la medición sirve.
// -> { etiqueta, falta, estacion? } ("Sin medición de ANA", "ANA no tiene una medición reciente de su
// estación"); en un corte largo de ANA (lib/zonaRio.js estadoZona `corteLargo`), `estacion` es la estación
// con la fecha de su última lectura ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00", sin punto)
export function faltaMedicionRio(estado) {
  const t = estado?.t;
  if (!t || (t.estado === "sd" && t.etiqueta === "Sin medición")) {
    const falta = { etiqueta: "Sin medición de ANA", falta: "ANA no tiene una medición reciente de su estación" };
    const m = (estado?.menciones ?? []).find((x) => x?.clave === "sin_ana" && x.deEstacion);
    return m ? { ...falta, estacion: m.texto.replace(/\.$/, "") } : falta;
  }
  if (t.estado === "sd") return { etiqueta: "Sin nivel de alerta de ANA", falta: "ANA no publica un nivel de alerta para su estación" };
  return null;
}
