// Lógica pura de la página Alertas: prioridad, filtros y textos de cada alerta de la vista
// alerta_actual (y de la tabla alerta para las pasadas y las que empiezan en los próximos días). Sin
// React ni Supabase (node --test).
//
// Una fila de alerta_actual: { tipo, referencia, zona, nivel, detalle, valor, umbral, ventana_h, ts,
// lat, lon, desde, hasta, cobertura, en_capital } (las seis últimas, del modelo por zona: pueden faltar)
//   tipo 'caudal' | 'nivel_bajo' (ANA) · 'aviso' (SENAMHI por lluvias: una fila por aviso, día,
//        departamento y nivel de sus áreas) · 'aviso_hidro' (aviso hidrológico de SENAMHI: una por
//        aviso y departamento de su estación) · 'lluvia' (una estación pasó la referencia de SENAMHI;
//        NO es aviso oficial)
// El nivel de cada tarjeta es el del contrato de niveles (lib/nivel.js nivelEfectivo): un aviso que
// llega solo a una parte del departamento cuenta como aviso, y la tarjeta lo dice ("Aviso rojo en parte").
import { COLOR_AVISO, NIVEL, colorHidro, distanciaCiudad, etiquetaAviso, frasePrevision, nivelEfectivo, ordenNivel, rioDeHidro, sinSentido } from "./nivel.js";
import { claveDepto } from "./departamento.js";
import { COLOR_NIVEL, claveAviso, fechaMapa } from "./avisoTexto.js";
import { fechaPeru } from "./tiempo.js";
import { DESDE_TELEFONOS, SEGUN_TELEFONOS, deTelefonos } from "./lenguaje.js";
import { ENLACES_SENAMHI } from "../map/enlacesSenamhi.js";

export const ORDEN_NIVEL = ["emergencia", "alerta", "aviso"];
export const OFICIAL = (a) => a.tipo !== "lluvia";
// La regla del semáforo (lib/nivel.js nivelEfectivo): la lluvia medida y un río muy bajo (vaciante)
// valen como máximo "aviso", aunque ANA publique la vaciante como alerta o emergencia, y un aviso o un
// río que no llega entero al departamento también. Una tarjeta agrupada trae ya su nivelEfectivo (el
// más alto de sus filas).
export const nivelDe = (a) => {
  const n = a.nivelEfectivo ?? nivelEfectivo(a);
  return ORDEN_NIVEL.includes(n) ? n : "aviso";
};

// Grupo para el filtro por tipo: ríos (ANA), avisos (SENAMHI) o lluvia medida. Un aviso hidrológico es
// las dos cosas: un aviso oficial de SENAMHI sobre un río (sale con "Ríos" y con "Avisos de SENAMHI").
export const GRUPOS_TIPO = [
  { id: "todos", label: "Todo" },
  { id: "rios", label: "Ríos" },
  { id: "avisos", label: "Avisos de SENAMHI" },
  { id: "lluvia", label: "Lluvia medida" },
];
export const gruposDe = (a) =>
  a.tipo === "aviso" ? ["avisos"] : a.tipo === "aviso_hidro" ? ["avisos", "rios"] : a.tipo === "lluvia" ? ["lluvia"] : ["rios"];
export const grupoDe = (a) => gruposDe(a)[0];

export const NIVELES_FILTRO = [
  { id: "todos", label: "Todos los niveles" },
  { id: "emergencia", label: NIVEL.emergencia.label },
  { id: "alerta", label: NIVEL.alerta.label },
  { id: "aviso", label: NIVEL.aviso.label },
];

const esAviso = (a) => a.tipo === "aviso" || a.tipo === "aviso_hidro";
// el día de Perú en que empieza la fila ("" sin `desde`: filas de antes del modelo por zona)
const diaDe = (a) => (a.desde && Number.isFinite(Date.parse(a.desde)) ? fechaPeru(a.desde) : "");
const aNumero = (v) => (v == null || v === "" || !Number.isFinite(Number(v)) ? null : Number(v));
const masNueva = (a, b) => (Date.parse(b ?? "") > Date.parse(a ?? "") || a == null ? b ?? a : a);
const masVieja = (a, b) => (Date.parse(b ?? "") < Date.parse(a ?? "") || a == null ? b ?? a : a);
const elMayor = (a, b) => (ordenNivel(b) > ordenNivel(a) ? b : a);

// Las tarjetas de la lista. Un aviso de SENAMHI (por lluvias o hidrológico) llega en varias filas: una
// por departamento y, desde el modelo por zona, una por nivel de sus áreas (con su cobertura acumulada).
//   1. las filas de un aviso en un departamento y un día (el de `desde`) van en UNA tarjeta: el nivel
//      oficial más alto (con su detalle, su cobertura y su en_capital), el efectivo más alto
//      (nivelEfectivo) y parcial si el oficial es mayor (llega solo a una parte del departamento);
//   2. un mismo aviso y día con el mismo nivel oficial y efectivo en varios departamentos va en una sola
//      tarjeta con todas sus zonas (porZona: { zona, cobertura, enCapital, km, ciudad } de cada una).
// Las demás (una por estación) quedan como están, con su nivelEfectivo y, la de un río de ANA lejos de
// la ciudad de referencia, parcial y porZona. Cada tarjeta lleva `clave` (única) y `zonas`.
export function agruparAlertas(alertas = []) {
  const porZona = new Map();
  const tarjetas = new Map();
  for (const a of alertas) {
    if (!esAviso(a)) {
      const clave = `${a.tipo}:${a.referencia}:${a.zona}`;
      const previa = tarjetas.get(clave);
      if (!previa) {
        const efectivo = nivelEfectivo(a);
        const t = { ...a, clave, zonas: a.zona ? [a.zona] : [], nivelEfectivo: efectivo, parcial: a.tipo === "caudal" && efectivo !== a.nivel };
        if (t.parcial) t.porZona = [{ zona: a.zona ?? null, enCapital: a.en_capital ?? null, ...distanciaCiudad(a.zona, a) }];
        tarjetas.set(clave, t);
      } else {
        if (a.zona && !previa.zonas.includes(a.zona)) previa.zonas.push(a.zona);
        if (Date.parse(a.ts) > Date.parse(previa.ts)) previa.ts = a.ts;
      }
      continue;
    }
    const dia = diaDe(a);
    const clave = `${a.tipo}|${a.referencia}|${claveDepto(a.zona)}|${dia}`;
    const efectivo = nivelEfectivo(a);
    const g = porZona.get(clave);
    if (!g) {
      porZona.set(clave, { ...a, dia, nivelEfectivo: efectivo });
      continue;
    }
    if (ordenNivel(a.nivel) > ordenNivel(g.nivel)) {
      const { nivel, detalle, cobertura, en_capital, lat, lon, valor, umbral } = a;
      Object.assign(g, { nivel, detalle, cobertura, en_capital, lat, lon, valor, umbral });
    }
    g.nivelEfectivo = elMayor(g.nivelEfectivo, efectivo);
    g.ts = masNueva(g.ts, a.ts);
    g.desde = masVieja(g.desde, a.desde);
    g.hasta = masNueva(g.hasta, a.hasta);
  }
  for (const g of porZona.values()) {
    const parcial = ordenNivel(g.nivel) > ordenNivel(g.nivelEfectivo);
    const hidro = g.tipo === "aviso_hidro";
    const zona = {
      zona: g.zona ?? null,
      cobertura: aNumero(g.cobertura),
      enCapital: g.en_capital ?? null,
      ...(hidro && parcial ? distanciaCiudad(g.zona, g) : {}),
    };
    const clave = `${g.tipo}|${g.referencia}|${g.dia}|${g.nivel}|${g.nivelEfectivo}`;
    const t = tarjetas.get(clave);
    if (!t) {
      tarjetas.set(clave, {
        ...g,
        clave,
        zonas: g.zona ? [g.zona] : [],
        porZona: [zona],
        parcial,
        color: hidro ? colorHidro(g) : COLOR_AVISO[g.nivel] ?? null,
        ...(hidro ? { rio: rioDeHidro(g), sinSentido: sinSentido(g) } : {}),
      });
      continue;
    }
    if (g.zona && !t.zonas.includes(g.zona)) {
      t.zonas.push(g.zona);
      t.porZona.push(zona);
    }
    t.ts = masNueva(t.ts, g.ts);
    t.desde = masVieja(t.desde, g.desde);
    t.hasta = masNueva(t.hasta, g.hasta);
  }
  return [...tarjetas.values()];
}

// Prioridad: emergencia -> alerta -> aviso (el nivel que cuenta); dentro del nivel, las oficiales antes
// que la lluvia medida, después la de color oficial más alto (un "Aviso rojo en parte" antes que un
// "Aviso amarillo") y después la más reciente.
export function ordenarAlertas(alertas = []) {
  return [...alertas].sort(
    (a, b) =>
      ORDEN_NIVEL.indexOf(nivelDe(a)) - ORDEN_NIVEL.indexOf(nivelDe(b)) ||
      Number(OFICIAL(b)) - Number(OFICIAL(a)) ||
      (OFICIAL(a) && OFICIAL(b) ? ordenNivel(b.nivel) - ordenNivel(a.nivel) : 0) ||
      Date.parse(b.ts ?? 0) - Date.parse(a.ts ?? 0)
  );
}

// Filtros de la página: nivel ("todos" | emergencia | alerta | aviso: el que cuenta, nivelDe), tipo
// (GRUPOS_TIPO) y zona ("mia" = solo el departamento `depto`, "pais" = todo). Para las agrupadas mira
// `zonas`; los departamentos se comparan sin tildes ni mayúsculas (lib/departamento.js).
// `ocultarAvisos`: deja fuera las filas de avisos de SENAMHI por lluvias (tipo 'aviso') cuando la
// página ya los muestra con su sección propia (vista aviso_vigente), para no contar el mismo aviso dos
// veces. Los hidrológicos se quedan: esa sección no los tiene.
export function filtrarAlertas(alertas = [], { nivel = "todos", tipo = "todos", zona = "pais", depto = null, ocultarAvisos = false } = {}) {
  const k = claveDepto(depto);
  return alertas.filter((a) => {
    if (ocultarAvisos && a.tipo === "aviso") return false;
    if (nivel !== "todos" && nivelDe(a) !== nivel) return false;
    if (tipo !== "todos" && !gruposDe(a).includes(tipo)) return false;
    if (zona === "mia" && k) {
      const zonas = a.zonas ?? (a.zona ? [a.zona] : []);
      if (!zonas.some((z) => claveDepto(z) === k)) return false;
    }
    return true;
  });
}

// Lista priorizada y agrupada, lista para pintar.
export const prepararAlertas = (alertas, filtros) => ordenarAlertas(filtrarAlertas(agruparAlertas(alertas), filtros));

// Los avisos por lluvias que empiezan en los próximos días (lib/queries.js getAlertasProximas), en
// tarjetas como las de la lista (agruparAlertas: una por aviso y día, con su color oficial y el nivel
// con el que contará), del día más cercano al más lejano y, el mismo día, del nivel más alto al más
// bajo. Lo que ya empezó queda fuera (pasa a las vigentes). `nivel`: el filtro de la página.
//   -> { aqui: las tarjetas de `depto`, resto: las del resto del país }
export function prepararProximas(filas = [], { depto = null, nivel = "todos", ahora = Date.now() } = {}) {
  const k = claveDepto(depto);
  const futuras = (filas ?? []).filter((a) => Date.parse(a?.desde ?? "") > ahora);
  const listas = (xs) =>
    agruparAlertas(xs)
      .filter((t) => nivel === "todos" || nivelDe(t) === nivel)
      .sort(
        (a, b) =>
          Date.parse(a.desde) - Date.parse(b.desde) ||
          ORDEN_NIVEL.indexOf(nivelDe(a)) - ORDEN_NIVEL.indexOf(nivelDe(b)) ||
          ordenNivel(b.nivel) - ordenNivel(a.nivel) ||
          String(a.referencia).localeCompare(String(b.referencia), "es")
      );
  return {
    aqui: k ? listas(futuras.filter((a) => claveDepto(a.zona) === k)) : [],
    resto: listas(k ? futuras.filter((a) => claveDepto(a.zona) !== k) : futuras),
  };
}

// La frase de una tarjeta de los próximos días, la del titular y del push (lib/nivel.js frasePrevision):
// "SENAMHI prevé lluvias de nivel rojo el domingo 20 en parte de Cajamarca". `depto`: con "Mi zona", el
// departamento; si no, sus zonas ("Piura y Tumbes", "4 departamentos").
export function frasePrevista(t, depto = null) {
  const zonas = t.zonas ?? [];
  const donde = depto || (zonas.length <= 2 ? listaY(zonas) : `${zonas.length} departamentos`);
  return frasePrevision({ efectivo: nivelDe(t), oficial: t.nivel, dia: t.dia || diaDe(t) }, donde);
}

// "1 %", "menos del 1 %" o "24 %" de una cobertura de 0 a 1; null sin cobertura o con 0 (un área sin
// estaciones de lluvia: no se dice "0 %"). Hacia abajo: una parte (menos de COBERTURA_ENTERA) nunca
// sale como "25 %".
export function textoPorcentaje(c) {
  const v = aNumero(c);
  if (v == null || v <= 0) return null;
  return v < 0.01 ? "menos del 1 %" : `${Math.floor(Math.round(v * 1000) / 10)} %`;
}

// La línea que explica por qué una tarjeta cuenta menos que su color oficial; null si no hace falta.
//   aviso por lluvias en parte  "En parte de Cajamarca: 1 % de sus estaciones de lluvia." ("Rojo en
//                               parte de Cajamarca: ..." si lo que cuenta en el departamento es el naranja)
//   aviso hidrológico           "A 152 km de Huánuco: en Huánuco cuenta como aviso." o "SENAMHI no dice
//                               si el río crece o baja: en Loreto cuenta como aviso."
//   río de ANA lejos            "En alerta según ANA, a 412 km de Pucallpa: en Ucayali cuenta como aviso."
//                               (si su alerta llegó desde teléfonos con la app SIFEC, "En alerta según lo
//                               que teléfonos con la app SIFEC leyeron de ANA, a 412 km...")
// `depto`: con "Mi zona", solo lo de ese departamento (una tarjeta puede juntar varios).
export function notaAlcance(t, { depto = null } = {}) {
  const k = claveDepto(depto);
  const todas = t.porZona ?? (t.zona ? [{ zona: t.zona, cobertura: aNumero(t.cobertura), enCapital: t.en_capital ?? null }] : []);
  const aqui = k ? todas.filter((z) => claveDepto(z.zona) === k) : [];
  const zonas = aqui.length ? aqui : todas;
  const nombres = zonas.map((z) => z.zona).filter(Boolean);
  const donde = nombres.length ? listaY(nombres) : "su departamento";
  if (t.tipo === "aviso") {
    if (!t.parcial) return null;
    const efectivo = nivelDe(t);
    const pre = efectivo === "aviso" ? "En parte de" : `${mayuscula(COLOR_AVISO[t.nivel] ?? t.nivel)} en parte de`;
    const cuotas = zonas.map((z) => textoPorcentaje(z.cobertura));
    if (!cuotas.length || cuotas.some((c) => c == null)) return `${pre} ${donde}.`;
    return zonas.length === 1
      ? `${pre} ${donde}: ${cuotas[0]} de sus estaciones de lluvia.`
      : `${pre} ${donde} (${listaY(cuotas)} de sus estaciones de lluvia).`;
  }
  if (t.tipo === "aviso_hidro") {
    if (t.parcial) {
      const z = zonas[0] ?? {};
      const lejos = z.km != null && z.ciudad ? `A ${z.km} km de ${z.ciudad}` : "Lejos de la ciudad de referencia";
      return `${lejos}: en ${donde} cuenta como aviso.`;
    }
    const color = t.color ?? colorHidro(t);
    if ((t.sinSentido ?? sinSentido(t)) && (color === "naranja" || color === "rojo"))
      return `SENAMHI no dice si el río crece o baja: en ${donde} cuenta como aviso.`;
    return null;
  }
  if (t.tipo === "caudal" && t.parcial) {
    const z = zonas[0] ?? {};
    const lejos = z.km != null && z.ciudad ? `a ${z.km} km de ${z.ciudad}` : "lejos de la ciudad de referencia";
    return `En ${t.nivel} ${deTelefonos(t) ? SEGUN_TELEFONOS : "según ANA"}, ${lejos}: en ${donde} cuenta como aviso.`;
  }
  return null;
}
const mayuscula = (s) => (s ? `${s.charAt(0).toUpperCase()}${s.slice(1)}` : s);

// "Rojo: 1 % de sus estaciones de lluvia": la parte de `depto` a la que llega el color oficial más alto
// de una tarjeta de aviso por lluvias que llega solo a una parte (la frase de los próximos días ya dice
// "en parte de"). null si no aplica o no se sabe.
export function cuotaColor(t, depto) {
  if (t?.tipo !== "aviso" || !t.parcial) return null;
  const k = claveDepto(depto);
  const zonas = t.porZona ?? [];
  const z = zonas.find((x) => k && claveDepto(x.zona) === k) ?? (zonas.length === 1 ? zonas[0] : null);
  const pct = textoPorcentaje(z?.cobertura);
  return pct ? `${mayuscula(COLOR_AVISO[t.nivel] ?? t.nivel)}: ${pct} de sus estaciones de lluvia` : null;
}

// Avisos de SENAMHI vigentes (vista aviso_vigente): llega una fila por área (nivel) de cada mapa
// (día) del aviso, en cualquier orden. Se junta una tarjeta por aviso (claveAviso) con:
//   nivel        el más alto de todas sus áreas y días (el nivel oficial del aviso)
//   dias         los días que cubre (ISO, en orden)
//   nivelPorDia  { dia: nivel más alto de ese día }, para decir "hoy naranja, mañana rojo"
//   departamentos  la unión de los de todas sus áreas, en orden alfabético
//   inicio/fin   desde el primer día hasta el último; en_curso si alguno ya empezó
//   texto_dia, descripcion, lectura, icono  los del área de nivel más alto (el primer día que lo alcanza)
//   porNivel     { 4: [deptos], 3: [...], 2: [...] }: los departamentos que toca el área de cada nivel
//                (un departamento puede estar en dos: parte en naranja y parte en amarillo)
//   textoPorNivel  { nivel: texto_dia (o descripción) del área de ese nivel, el primer día que aparece }
// Así "Mi zona" dice el nivel del aviso en el departamento (nivelAvisoEn) y no el más alto del aviso:
// el aviso de 24 h llega a rojo en Tumbes mientras en Cajamarca es amarillo.
// Nunca se toma el nivel de la primera fila: la vista llega ordenada por nivel ascendente y así
// un aviso naranja o rojo salía como amarillo.
export function agruparAvisosVigentes(avisos = []) {
  const porClave = new Map();
  for (const a of avisos) {
    const k = claveAviso(a);
    const dia = fechaMapa(a);
    let g = porClave.get(k);
    if (!g) {
      g = { ...a, dias: [], nivelPorDia: {}, departamentos: [], porNivel: {}, textoPorNivel: {}, en_curso: false };
      porClave.set(k, g);
    }
    const lista = (g.porNivel[a.nivel] ??= []);
    for (const d of a.departamentos ?? []) if (!lista.includes(d)) lista.push(d);
    const texto = a.texto_dia ?? a.descripcion ?? null;
    if (texto && !(a.nivel in g.textoPorNivel && dia >= g.textoPorNivel[a.nivel].dia)) g.textoPorNivel[a.nivel] = { dia, texto };
    if (!g.dias.includes(dia)) g.dias.push(dia);
    if (a.nivel > (g.nivelPorDia[dia] ?? 0)) g.nivelPorDia[dia] = a.nivel;
    if (a.nivel > g.nivel) {
      // sube al nivel oficial y se queda con los textos de esa área
      Object.assign(g, {
        nivel: a.nivel,
        texto_dia: a.texto_dia ?? g.texto_dia ?? null,
        descripcion: a.descripcion ?? g.descripcion ?? null,
        lectura: a.lectura ?? g.lectura ?? null,
        icono: a.icono ?? g.icono ?? null,
        url: a.url ?? g.url ?? null,
      });
    }
    for (const d of a.departamentos ?? []) if (!g.departamentos.includes(d)) g.departamentos.push(d);
    if (a.inicio < g.inicio) g.inicio = a.inicio;
    if (a.fin > g.fin) g.fin = a.fin;
    if (a.en_curso) g.en_curso = true;
  }
  for (const g of porClave.values()) {
    g.dias.sort();
    g.departamentos.sort((x, y) => x.localeCompare(y, "es"));
    for (const lista of Object.values(g.porNivel)) lista.sort((x, y) => x.localeCompare(y, "es"));
    g.textoPorNivel = Object.fromEntries(Object.entries(g.textoPorNivel).map(([n, t]) => [n, t.texto]));
  }
  return [...porClave.values()];
}

// El nivel del aviso agrupado `g` en el departamento `depto`: el más alto de las áreas que lo tocan.
// null si el aviso no lo cubre. Sin porNivel (un aviso sin agrupar) usa departamentos y nivel.
export function nivelAvisoEn(g, depto) {
  const k = claveDepto(depto);
  if (!g || !k) return null;
  const toca = (lista) => (lista ?? []).some((d) => claveDepto(d) === k);
  if (!g.porNivel || !Object.keys(g.porNivel).length) return toca(g.departamentos) ? g.nivel : null;
  const niveles = Object.keys(g.porNivel).map(Number).sort((x, y) => y - x);
  return niveles.find((n) => toca(g.porNivel[n])) ?? null;
}

// Lo que dice el aviso para `depto`: { nivel, color, texto, otrasZonas } (otrasZonas: el color al
// que llega el aviso en otros departamentos, si es más alto que aquí). null si no cubre `depto`.
export function avisoEnZona(g, depto) {
  const nivel = nivelAvisoEn(g, depto);
  if (nivel == null) return null;
  return {
    nivel,
    color: COLOR_NIVEL[nivel] ?? null,
    texto: g.textoPorNivel?.[nivel] ?? g.texto_dia ?? g.descripcion ?? null,
    otrasZonas: g.nivel > nivel ? COLOR_NIVEL[g.nivel] ?? null : null,
  };
}

// "Rojo: Lambayeque, Piura y Tumbes · Naranja: La Libertad · Amarillo: Cajamarca y Amazonas": cada
// departamento una sola vez, en el nivel más alto que le toca. "" sin departamentos.
export function cubreTexto(g) {
  const porNivel = g?.porNivel && Object.keys(g.porNivel).length ? g.porNivel : { [g?.nivel]: g?.departamentos ?? [] };
  const vistos = new Set();
  const partes = [];
  for (const n of Object.keys(porNivel).map(Number).sort((x, y) => y - x)) {
    const nuevos = (porNivel[n] ?? []).filter((d) => {
      const k = claveDepto(d);
      if (!k || vistos.has(k)) return false;
      vistos.add(k);
      return true;
    });
    if (!nuevos.length) continue;
    const color = COLOR_NIVEL[n] ?? `nivel ${n}`;
    partes.push(`${color[0].toUpperCase()}${color.slice(1)}: ${listaY(nuevos)}`);
  }
  return partes.join(" · ");
}

// "A", "A y B", "A, B y C"
const listaY = (xs) => (xs.length > 1 ? `${xs.slice(0, -1).join(", ")} y ${xs[xs.length - 1]}` : xs[0] ?? "");

// La referencia de las filas de alerta de un aviso de aviso_vigente (backend/ingesta/avisos.py
// referencia): "SENAMHI lluvia 24h" para el de 24 h y "SENAMHI aviso 522" para los demás. Solo los
// avisos por lluvias tienen filas de alerta: para los de otro tema no habrá ninguna.
export const referenciaAlerta = (g) => (g?.tipo === "lluvia24h" ? "SENAMHI lluvia 24h" : g?.numero != null ? `SENAMHI aviso ${g.numero}` : null);

// Lo que el aviso agrupado `g` (agruparAvisosVigentes) cuenta en `depto` según sus filas de alerta
// (`filas`: las vigentes y las de los días que vienen): la tarjeta (agruparAlertas) de su día con el
// color oficial más alto (a igual color, la que más cuenta), con su porZona (la parte del departamento a
// la que llega ese color), y con nivelEfectivo el más alto de TODOS sus días (un sábado naranja en todo
// el departamento cuenta más que un domingo rojo en una parte: el aviso es "naranja en Cajamarca, rojo
// en parte") y parcial si su color más alto cuenta menos que eso. null sin filas de ese aviso en el
// departamento (un aviso de otro tema, o filas que aún no llegan): entonces vale lo que dice su polígono.
export function alcanceAvisoEn(g, depto, filas = []) {
  const ref = referenciaAlerta(g);
  const k = claveDepto(depto);
  if (!ref || !k) return null;
  const suyas = (filas ?? []).filter((a) => a?.tipo === "aviso" && a.referencia === ref && claveDepto(a.zona) === k);
  if (!suyas.length) return null;
  const tarjetas = agruparAlertas(suyas);
  const pico = tarjetas.reduce((m, t) =>
    ordenNivel(t.nivel) > ordenNivel(m.nivel) || (t.nivel === m.nivel && ordenNivel(t.nivelEfectivo) > ordenNivel(m.nivelEfectivo)) ? t : m
  );
  const efectivo = tarjetas.reduce((m, t) => elMayor(m, t.nivelEfectivo), pico.nivelEfectivo);
  return { ...pico, nivelEfectivo: efectivo, parcial: ordenNivel(pico.nivel) > ordenNivel(efectivo) };
}

// "hoy (naranja), mañana (rojo)" cuando el nivel cambia entre días; si es el mismo todos los días,
// solo los días: "hoy, mañana". `cuando` convierte el ISO al texto ("hoy", "el viernes 25").
export function textoDiasAviso(g, cuando) {
  const niveles = new Set(g.dias.map((d) => g.nivelPorDia?.[d]));
  const varia = niveles.size > 1;
  return g.dias.map((d) => (varia ? `${cuando(d)} (${COLOR_NIVEL[g.nivelPorDia[d]] ?? "nivel " + g.nivelPorDia[d]})` : cuando(d))).join(", ");
}

// Una fila suelta como tarjeta de aviso (etiquetaAviso necesita nivelEfectivo, parcial y color); una
// tarjeta de agruparAlertas ya los trae.
function comoAviso(a) {
  if (a.nivelEfectivo != null && a.parcial != null && a.color != null) return a;
  const nivel = a.nivel in COLOR_AVISO ? a.nivel : nivelDe(a);
  const efectivo = a.nivelEfectivo ?? nivelEfectivo({ ...a, nivel });
  return {
    ...a,
    nivel,
    nivelEfectivo: efectivo,
    parcial: ordenNivel(nivel) > ordenNivel(efectivo),
    color: a.tipo === "aviso_hidro" ? colorHidro(a) : COLOR_AVISO[nivel],
  };
}

// Rótulo de la tarjeta: el de un aviso de SENAMHI con su color oficial ("Aviso rojo", "Aviso rojo en
// parte", "Aviso naranja" si el rojo llega a una parte y el naranja a todo el departamento: lib/nivel.js
// etiquetaAviso), "Aviso hidrológico rojo" (con " en parte" si su estación queda lejos), "Atentos a la
// lluvia" para la lluvia medida, "Río muy bajo" para la vaciante y el del semáforo (el nivel que cuenta)
// para los ríos de ANA.
export function etiquetaAlerta(a) {
  if (a.tipo === "aviso" || a.tipo === "aviso_hidro") return etiquetaAviso(comoAviso(a));
  if (a.tipo === "lluvia") return "Atentos a la lluvia";
  if (a.tipo === "nivel_bajo") return "Río muy bajo";
  return NIVEL[nivelDe(a)].label;
}

// El número de un aviso de su referencia: el que sigue a "N.º" ("SENAMHI hidro N.º 12 de 2026" -> 12)
// o, sin "N.º", el primero ("SENAMHI aviso 280" -> 280). null si no tiene (titular.py _numero).
const numeroAviso = (referencia) => {
  const s = String(referencia ?? "");
  return (/\bN\s*\.?\s*[º°]\s*(\d+)/i.exec(s) ?? /(\d+)/.exec(s))?.[1] ?? null;
};

// Título de la tarjeta (la referencia en palabras).
export function tituloAlerta(a) {
  if (a.tipo === "aviso") {
    if (a.referencia === "SENAMHI lluvia 24h") return "Aviso de SENAMHI por lluvia en las próximas 24 horas";
    const n = /(\d+)/.exec(a.referencia ?? "")?.[1];
    return n ? `Aviso N.º ${n} de SENAMHI` : "Aviso de SENAMHI";
  }
  if (a.tipo === "aviso_hidro") {
    // el rótulo ya dice "Aviso hidrológico rojo": aquí, cuál y de qué río
    const n = numeroAviso(a.referencia);
    const rio = a.rio ?? rioDeHidro(a);
    return `${n ? `Aviso N.º ${n}` : "Aviso hidrológico"} de SENAMHI${rio ? ` por el río ${rio}` : ""}`;
  }
  if (a.tipo === "lluvia") return `Estación ${a.referencia ?? ""}`.trim();
  // "Estación (río)" -> "Río X · estación Y"
  const m = /^(.*?)\s*\((.*)\)\s*$/.exec(a.referencia ?? "");
  if (m) return `Río ${m[2]} · estación ${m[1]}`;
  return a.referencia ?? "Alerta";
}

// Fuente oficial y su enlace (la lluvia medida no es oficial: enlaza a la red de estaciones de
// SENAMHI solo como referencia). Las páginas del observatorio de SENAMHI (map/enlacesSenamhi.js):
// desde el 17-12-2026 las de www.senamhi.gob.pe/?p=... ya no llevan a los avisos. La alerta de un río
// que escribió el relevo comunitario (lib/lenguaje.js deTelefonos) dice que la lectura la mandaron
// teléfonos con la app SIFEC.
export function fuenteAlerta(a) {
  if (a.tipo === "aviso") {
    return {
      nombre: "SENAMHI (aviso oficial)",
      oficial: true,
      url: a.referencia === "SENAMHI lluvia 24h" ? ENLACES_SENAMHI.aviso24h : ENLACES_SENAMHI.avisos,
    };
  }
  if (a.tipo === "aviso_hidro") {
    return { nombre: "SENAMHI (aviso hidrológico oficial)", oficial: true, url: ENLACES_SENAMHI.hidrologicos };
  }
  if (a.tipo === "lluvia") {
    return { nombre: "Lluvia medida por una estación de SENAMHI; no es un aviso oficial", oficial: false, url: ENLACES_SENAMHI.estaciones };
  }
  const nombre = `ANA (niveles de alerta de la estación)${deTelefonos(a) ? `, ${DESDE_TELEFONOS}` : ""}`;
  return { nombre, oficial: true, url: "https://snirh.ana.gob.pe/observatorioSNIRH/" };
}

// "Cajamarca", "Cajamarca y La Libertad", "Cajamarca, Piura y 3 más". `primero`: con "Mi zona", el
// departamento, que va adelante (un aviso de 24 h junta diez departamentos: el tuyo no se pierde en
// "y 8 más"); los demás quedan en su orden.
export function textoZonas(lista = [], primero = null) {
  const k = claveDepto(primero);
  const zonas = k ? [...lista].sort((a, b) => Number(claveDepto(b) === k) - Number(claveDepto(a) === k)) : lista;
  if (!zonas.length) return "";
  if (zonas.length === 1) return zonas[0];
  if (zonas.length === 2) return `${zonas[0]} y ${zonas[1]}`;
  if (zonas.length === 3) return `${zonas[0]}, ${zonas[1]} y ${zonas[2]}`;
  return `${zonas[0]}, ${zonas[1]} y ${zonas.length - 2} más`;
}

// Rango por defecto de las alertas pasadas: los últimos 7 días, nunca más de 30 (un límite de la
// página, no de lo que guarda la BD: el aviso no dice "solo se guardan 30 días").
export const MAX_DIAS_PASADAS = 30;
export function rangoPasadas({ desde, hasta } = {}, hoy) {
  const fin = hasta && /^\d{4}-\d{2}-\d{2}$/.test(hasta) ? hasta : hoy;
  const porDefecto = sumarDias(fin, -7);
  let ini = desde && /^\d{4}-\d{2}-\d{2}$/.test(desde) ? desde : porDefecto;
  let aviso = null;
  if (ini > fin) {
    ini = porDefecto;
    aviso = "La fecha de inicio era posterior a la de fin: se tomaron los últimos 7 días.";
  } else if (diasEntre(ini, fin) > MAX_DIAS_PASADAS) {
    ini = sumarDias(fin, -MAX_DIAS_PASADAS);
    aviso = `El rango se limita a ${MAX_DIAS_PASADAS} días: se recortó.`;
  }
  return { desde: ini, hasta: fin, aviso };
}
const DIA_MS = 86_400_000;
const sumarDias = (iso, n) => new Date(Date.parse(`${iso}T12:00:00-05:00`) + n * DIA_MS).toLocaleDateString("en-CA", { timeZone: "America/Lima" });
const diasEntre = (a, b) => Math.round((Date.parse(`${b}T12:00:00-05:00`) - Date.parse(`${a}T12:00:00-05:00`)) / DIA_MS);
