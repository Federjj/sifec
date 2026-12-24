// Lenguaje claro: un solo diccionario para el panel, la barra lateral, los popups y las
// leyendas, así lo mismo se dice igual en todas partes. Cada dato va en tres capas: qué
// pasa (frase), qué significa para mí, y el número con su fuente como respaldo.
//
// Reglas y fuentes (detalle en frontend/README.md):
//   ICEN        Nota Técnica ENFEN 01-2024 (neutra -0.7..+0.5, débil..+1.3, moderada..+2.1, fuerte..+3.5)
//   RONI        NOAA CPC, índice oficial desde feb-2026 (magnitud en pasos de 0.5)
//   ENFEN       estado del Sistema de Alerta según el comunicado oficial vigente
//   Ríos        umbrales de alerta y emergencia de ANA (crecida o nivel bajo)
//   Lluvia      escala horaria de AEMET como referencia (no hay escala oficial internacional)
//   Referencia  la que SENAMHI usa para cada estación (1 h y 6 h); no es un aviso oficial
//   "Atento" (80 % del umbral o menos de 0.5 m) y lo de meses secos son criterios de SIFEC.
import { MESES, desdeCuando, diaLegible, diasDesde, fechaPeru, hhmmPeru, isoPeru } from "./tiempo.js";
import { cifra } from "./formato.js";
import { CERCA_NORMAL_HEX, LLUVIA_HEX, SECO_HEX } from "../map/palette.js";

const TRIMESTRES = {
  DJF: "dic–feb", JFM: "ene–mar", FMA: "feb–abr", MAM: "mar–may", AMJ: "abr–jun", MJJ: "may–jul",
  JJA: "jun–ago", JAS: "jul–set", ASO: "ago–oct", SON: "set–nov", OND: "oct–dic", NDJ: "nov–ene",
};

export const TENDENCIA = { Ascendente: "subiendo", Descendente: "bajando", Estable: "estable" };

// hasta 2 decimales, con la coma de lib/formato.js (un solo formato de números en toda la web)
const num = (v) => cifra(v, 2);
const signo = (v) => (v >= 0 ? "+" : "") + num(v);

// "Tranquilo. Lleva..." -> "tranquilo. Lleva..." para seguir a "Estación Mashcón (ANA): ". Una sigla
// ("ANA no publica...") se queda como está.
export const minusculaInicial = (t) => (/^[A-ZÁÉÍÓÚÑ][a-záéíóúñü]/.test(t ?? "") ? t.charAt(0).toLowerCase() + t.slice(1) : t ?? "");

// "2026-07" -> "julio 2026"
export function mesLegible(periodo) {
  const m = /^(\d{4})-(\d{2})/.exec(periodo ?? "");
  return m ? `${MESES[Number(m[2]) - 1]} ${m[1]}` : periodo ?? "";
}

// "JJA 2026" -> "jun–ago 2026"
export function trimestreLegible(periodo) {
  const [t, anio] = (periodo ?? "").split(" ");
  return TRIMESTRES[t] ? `${TRIMESTRES[t]} ${anio}` : periodo ?? "";
}

function mesesDesde(periodo) {
  const m = /^(\d{4})-(\d{2})/.exec(periodo ?? "");
  if (!m) return 0;
  const [anio, mes] = fechaPeru().split("-").map(Number);
  return (anio - Number(m[1])) * 12 + (mes - Number(m[2]));
}

// ---------------------------------------------------------------------------
// El Niño
// ---------------------------------------------------------------------------

// Estado oficial del ENFEN (comunicado vigente).
export function textoEnfen(c) {
  if (!c) return null;
  const e = c.estado.toLowerCase();
  const nina = e.includes("niña");
  const quien = nina ? "La Niña costera" : "El Niño costero";
  let corto;
  let explica;
  if (e.includes("no activo")) {
    corto = "Sin alerta";
    explica = "El sistema de alerta del ENFEN no está activo.";
  } else if (e.includes("alerta")) {
    corto = "Alerta";
    explica = `${quien} está en curso o es inminente.`;
  } else if (e.includes("vigilancia")) {
    corto = "Vigilancia";
    explica = `${quien} podría desarrollarse en los próximos meses.`;
  } else {
    corto = c.estado;
    explica = c.estado;
  }
  const accion = e.includes("niño") && (e.includes("alerta") || e.includes("vigilancia"))
    ? "Mantén limpios techos, canaletas y acequias, ubica las quebradas cercanas y sigue los avisos de SENAMHI."
    : null;
  const fecha = diaLegible(c.fecha);
  const atrasado = diasDesde(c.fecha) > 16; // salen cada ~2 semanas
  return {
    corto,
    quien,
    titulo: `${quien}: ${corto.toLowerCase()}`,
    explica,
    accion,
    fuente: `Comunicado ${c.extraordinario ? "extraordinario " : ""}ENFEN ${c.numero}-${c.anio}, ${fecha}` +
      (c.proximo ? `. Próximo: ${diaLegible(c.proximo)}` : ""),
    atrasado,
  };
}

// ICEN: la temperatura del mar frente a la costa norte del Perú.
export function textoMar(icen, icenTmp) {
  if (!icen) return null;
  const v = icen.valor;
  const cat = (icen.categoria ?? "").toLowerCase();
  const fuerte = /fuerte|extraordinari/.test(cat);
  let corto;
  let frase;
  if (cat.startsWith("cálid") || cat.startsWith("calid")) {
    corto = fuerte ? "Muy caliente" : "Más caliente";
    frase = `El mar frente a la costa norte está ${fuerte ? "mucho " : ""}más caliente de lo normal.`;
  } else if (cat.startsWith("frí") || cat.startsWith("fri")) {
    corto = fuerte ? "Muy frío" : "Más frío";
    frase = `El mar frente a la costa norte está ${fuerte ? "mucho " : ""}más frío de lo normal.`;
  } else {
    corto = "Normal";
    frase = "El mar frente a la costa norte está en su temperatura normal.";
  }
  const tmp = icenTmp && icenTmp.periodo > icen.periodo
    ? ` Estimado de ${MESES[Number(icenTmp.periodo.slice(5, 7)) - 1]}: ${signo(icenTmp.valor)}, ${icenTmp.categoria.toLowerCase()}.`
    : "";
  return {
    corto,
    frase,
    detalle: `Índice costero ${signo(v)} · ${icen.categoria.toLowerCase()} · ${mesLegible(icen.periodo)}${icen.origen ? ` (${icen.origen})` : ""}.${tmp}`,
    atrasado: mesesDesde(icen.periodo) > 3 ? `Último dato disponible: ${mesLegible(icen.periodo)}.` : null,
  };
}

// RONI: El Niño en el Pacífico central (índice mundial).
export function textoPacifico(roni) {
  if (!roni) return null;
  const neutro = roni.categoria === "Neutro";
  return {
    corto: neutro ? "Normal" : roni.categoria,
    frase: neutro ? "Pacífico central: sin El Niño ni La Niña." : `Pacífico central: ${roni.categoria}.`,
    detalle: `Índice NOAA ${signo(roni.valor)} · promedio ${trimestreLegible(roni.periodo)}`,
  };
}

// ---------------------------------------------------------------------------
// Ríos (ANA)
// ---------------------------------------------------------------------------

const ETIQUETA = {
  normal: "Tranquilo",
  atento: "Atento",
  alerta: "En alerta",
  emergencia: "En emergencia",
  sd: "Sin nivel de alerta",
};

// "Cerca del nivel de alerta" no es de ANA: es un criterio de SIFEC y se dice.
const NOTA_ATENTO = "“Cerca” es un criterio de SIFEC (80 % del caudal de alerta, o menos de 50 cm del nivel), no un aviso de ANA.";

// Unidad de una lectura de ANA como se escribe: las cotas llegan como "m.s.n.m" o "m.s.n.m." y se
// escriben "m s. n. m."; "m³/s" (o "m3/s") y "m" quedan igual.
export function unidadRio(u) {
  if (u == null) return u;
  const t = String(u).trim();
  if (/^m\.?\s*s\.?\s*n\.?\s*m\.?$/i.test(t)) return "m s. n. m.";
  if (/^m3\/s$/i.test(t)) return "m³/s";
  return t;
}

// Nombre del río de una fila de ANA sin la palabra "Río" delante (caudal_actual.rio trae a veces
// "Río Santiago": sin esto el título decía "Río Río Santiago").
// El punto final que ANA escribe a veces ("Bigote.") tampoco va.
export const nombreRioAna = (rio) =>
  String(rio ?? "")
    .replace(/^R[ií]o\s+/i, "")
    .trim()
    .replace(/\s*\.+$/, "");

// Cierra una frase con un punto, sin duplicarlo: la unidad "m s. n. m." ya termina en punto.
const conPunto = (t) => (t.endsWith(".") ? t : `${t}.`);

// Lo mismo para un texto que llega de afuera (el detalle de un aviso): sin espacios a los lados, sin
// un segundo punto si ya cierra con ".", "!", "?" o "…" ("…(estación Cacao)." queda igual; "…del 22
// al 23 dic" pasa a "…del 22 al 23 dic.") y vacío si no hay texto.
export const cerrarFrase = (t) => {
  const s = String(t ?? "").trim();
  return !s || /[.!?…]$/.test(s) ? s : `${s}.`;
};

// Todo lo que el mapa dice de una estación de río. `estado` decide el color.
export function textoRio(c) {
  const unidad = unidadRio(c.unidad);
  c = { ...c, unidad }; // los textos de abajo dicen la unidad ya escrita como se lee
  const esCaudal = unidad === "m³/s";
  const rio = nombreRioAna(c.rio);
  const que = rio === "Titicaca" ? "Lago" : "Río";
  const titulo = rio ? `${que} ${rio} (${c.estacion})` : c.estacion;
  const medida = c.valor == null ? null : `${num(c.valor)} ${unidad}`;
  const tendencia = TENDENCIA[c.tendencia];
  const va = tendencia ? ` Está ${tendencia}.` : "";
  const ua = c.umbral_alerta;
  const ue = c.umbral_emergencia;
  const base = { titulo, que, esCaudal, bajo: false, accion: null, ua, ue };

  if (c.valor == null) {
    return { ...base, estado: "sd", etiqueta: "Sin medición", frase: "ANA no tiene una medición reciente de esta estación." };
  }
  if (ua == null) {
    return { ...base, estado: "sd", etiqueta: ETIQUETA.sd, frase: `ANA no publica un nivel de alerta para esta estación. ${conPunto(`Medida: ${medida}`)}${va}` };
  }

  // Umbrales de nivel bajo (vaciante): el peligro es que el río baje.
  if (ue != null && ue < ua) {
    const bajo = { ...base, bajo: true };
    if (c.valor <= ue) {
      return { ...bajo, estado: "emergencia", etiqueta: "Río muy bajo", frase: `Río muy bajo por la temporada seca: está por debajo de su nivel de emergencia por nivel bajo (${num(ue)} ${c.unidad}).${va}`, accion: "Puede dificultar la navegación y el transporte por río." };
    }
    if (c.valor <= ua) {
      return { ...bajo, estado: "alerta", etiqueta: "Río muy bajo", frase: `Río muy bajo por la temporada seca: está por debajo de su nivel de alerta por nivel bajo (${num(ua)} ${c.unidad}).${va}`, accion: "Puede dificultar la navegación y el transporte por río." };
    }
    // Por encima del umbral de nivel bajo: para ANA está normal. Solo se avisa si está
    // cerca y bajando (criterio SIFEC); no se atribuye una causa que no se mide.
    const sobra = c.valor - ua;
    const atento = sobra <= 0.5 && c.tendencia === "Descendente";
    return {
      ...bajo,
      estado: atento ? "atento" : "normal",
      etiqueta: atento ? ETIQUETA.atento : ETIQUETA.normal,
      frase: `${atento ? "Cerca de su nivel de alerta por nivel bajo" : "Tranquilo"}. Esta estación vigila que el río no baje demasiado: está ${distancia(sobra)} por encima de ese nivel (${num(ua)} ${c.unidad}).${va}`,
      accion: atento ? `Revisa los avisos de SENAMHI por ríos bajos. ${NOTA_ATENTO}` : null,
    };
  }

  // Umbrales de crecida
  if (ue != null && c.valor >= ue) {
    return { ...base, estado: "emergencia", etiqueta: ETIQUETA.emergencia, frase: `Pasó su nivel de emergencia (${num(ue)} ${c.unidad}). ${conPunto(`Lleva ${medida}`)}${va}`, accion: "Aléjate de la orilla, no cruces el río y sigue las indicaciones de Defensa Civil." };
  }
  if (c.valor >= ua) {
    return { ...base, estado: "alerta", etiqueta: ETIQUETA.alerta, frase: `Pasó su nivel de alerta (${num(ua)} ${c.unidad}). ${conPunto(`Lleva ${medida}`)}${va}`, accion: "Aléjate de la orilla y no cruces el río." };
  }
  if (esCaudal) {
    const pct = (c.valor / ua) * 100;
    const pctTxt = pct < 1 ? "menos del 1 %" : `el ${Math.round(pct)} %`;
    const atento = pct >= 80;
    return { ...base, estado: atento ? "atento" : "normal", etiqueta: atento ? ETIQUETA.atento : ETIQUETA.normal, frase: `${atento ? "Cerca del nivel de alerta" : "Tranquilo"}. Lleva ${medida}, ${pctTxt} del caudal que activa la alerta (${num(ua)} m³/s).${va}`, accion: atento ? NOTA_ATENTO : null };
  }
  // niveles (m, m s. n. m.): el porcentaje engaña, se dice cuánto falta. En un lago (el
  // Titicaca varía ~1 m en toda la temporada) medio metro no es "cerca": no se usa "atento".
  const faltan = ua - c.valor;
  const atento = faltan <= 0.5 && rio !== "Titicaca";
  return { ...base, estado: atento ? "atento" : "normal", etiqueta: atento ? ETIQUETA.atento : ETIQUETA.normal, frase: `${atento ? "Cerca del nivel de alerta" : "Tranquilo"}. El agua está a ${medida}; le faltan ${distancia(faltan)} para el nivel de alerta (${num(ua)} ${c.unidad}).${va}`, accion: atento ? NOTA_ATENTO : null };
}

function distancia(metros) {
  return metros < 1 ? `${Math.round(metros * 100)} cm` : `${num(metros)} m`;
}

// De dónde llegó una lectura de ANA. Con el relevo comunitario (backend/ingesta/relevo_comunidad.py) la
// mandaron teléfonos con la app SIFEC: SIFEC no la leyó de ANA y no se dice "(ANA)" ni "según ANA" a secas.
// Una fila de caudal_actual o de lectura_caudal lo dice con origen ORIGEN_TELEFONOS (lib/queries.js getCaudales;
// null, o sin esa columna en una base sin la migración, es de ANA directo); una alerta de río, con
// DETALLE_TELEFONOS o DETALLE_UN_TELEFONO al final de su detalle (backend/ingesta/guardar.py DETALLE_COMUNIDAD y
// DETALLE_UN_TELEFONO: con uno basta, pero la tarjeta dice que falta que otro lo confirme); un río de la web ya marcado, con telefonos (lib/nivel.js riosEnCrecida, la señal de lib/zonaRio.js estadoZona).
export const ORIGEN_TELEFONOS = "comunidad";
export const DETALLE_TELEFONOS = " (dato de ANA confirmado por teléfonos con la app SIFEC)";
export const DETALLE_UN_TELEFONO = " (dato de ANA leído por un solo teléfono con la app SIFEC; falta que otro lo confirme)";
export const deTelefonos = (x) =>
  x?.telefonos === true ||
  x?.origen === ORIGEN_TELEFONOS ||
  (typeof x?.detalle === "string" && [DETALLE_TELEFONOS, DETALLE_UN_TELEFONO].some((d) => x.detalle.includes(d)));
// Lo que se agrega a "ANA" cuando la lectura la mandaron los teléfonos: "(ANA, desde teléfonos con la app SIFEC)".
export const DESDE_TELEFONOS = "desde teléfonos con la app SIFEC";
export const FUENTE_TELEFONOS = `ANA, ${DESDE_TELEFONOS}`;
// La fuente de una lectura, para ponerla entre paréntesis: "ANA" o FUENTE_TELEFONOS.
export const fuenteLectura = (x) => (deTelefonos(x) ? FUENTE_TELEFONOS : "ANA");
// La de una serie de lecturas (el histórico de una estación, pages/Historico.jsx): "ANA", FUENTE_TELEFONOS si
// todas las mandaron teléfonos o "ANA (algunas lecturas, desde teléfonos con la app SIFEC)".
export function fuenteSerie(filas = []) {
  const lista = filas ?? [];
  const tel = lista.filter(deTelefonos).length;
  if (!tel) return "ANA";
  return tel === lista.length ? FUENTE_TELEFONOS : `ANA (algunas lecturas, ${DESDE_TELEFONOS})`;
}
// En las frases de las alertas (lib/nivel.js describir; backend/ingesta/titular.py SEGUN_TELEFONOS y
// SEGUN_TELEFONOS_CORTO, las mismas palabras): en lugar de "según ANA".
export const SEGUN_TELEFONOS = "según lo que teléfonos con la app SIFEC leyeron de ANA";
export const SEGUN_TELEFONOS_CORTO = "según lo que teléfonos leyeron de ANA";

// La medición etiquetada como lo que es, para que no se confunda con lo que pasa en la cuenca
// (lib/zonaRio.js notaCuenca): "Estación Mashcón (ANA): río tranquilo", "...: río cerca de su nivel
// de alerta", "...: río en alerta", "...: río muy bajo", "...: sin nivel de alerta publicado",
// "...: sin medición reciente". Es la lectura de ANA en esa estación, nada más; si la mandaron teléfonos
// con la app SIFEC, "Estación Mashcón (ANA, desde teléfonos con la app SIFEC): río en alerta".
export function etiquetaEstacion(c, t = textoRio(c)) {
  const que = t.que.toLowerCase();
  let estado;
  if (c.valor == null) estado = "sin medición reciente";
  else if (t.estado === "sd") estado = "sin nivel de alerta publicado";
  else if (t.bajo && (t.estado === "alerta" || t.estado === "emergencia")) estado = `${que} muy bajo`;
  else if (t.estado === "atento") estado = `${que} cerca de su nivel de alerta${t.bajo ? " por nivel bajo" : ""}`;
  else estado = `${que} ${t.etiqueta.toLowerCase()}`; // tranquilo | en alerta | en emergencia
  return `Estación ${c.estacion} (${fuenteLectura(c)}): ${estado}`;
}

// Cuándo se midió una lectura de ANA, sin la fuente: "18 dic 10:00" (hora de Perú). null sin fecha.
export function cuandoLectura(c) {
  return c?.fecha ? `${diaLegible(c.fecha)} ${c.hora ?? ""}`.replace("  ", " ").trim() : null;
}

// La misma con su fuente: "18 dic 10:00 (ANA)" o "18 dic 10:00 (ANA, desde teléfonos con la app SIFEC)".
export function lecturaRio(c) {
  const cuando = cuandoLectura(c);
  return cuando ? `${cuando} (${fuenteLectura(c)})` : null;
}

// "desde las 18:00" (hoy), "desde ayer a las 18:00" o "desde el 18 dic 18:00": desde la última lectura de
// una estación, siempre con su hora (desdeCuando la omite antes de ayer). En hora de Perú.
export function desdeLectura(iso, hoy = fechaPeru()) {
  const d = desdeCuando(iso, hoy);
  return d.startsWith("desde el ") ? `${d} ${hhmmPeru(iso)}` : d;
}

// Una estación sin medición reciente, con la fecha de su propia última lectura (`iso`): "Estación Mashcón
// (ANA): sin datos desde el 18 dic 18:00." La fecha ya dice cuánto hace: sin "(hace 3 días)". Sin esa
// fecha, "...: sin medición reciente."; sin el nombre de la estación, "ANA no tiene datos de esta estación...".
export function sinDatosEstacion(estacion, iso = null, hoy = fechaPeru()) {
  const desde = Number.isFinite(Date.parse(iso ?? "")) ? desdeLectura(iso, hoy) : null;
  if (!estacion) return desde ? `ANA no tiene datos de esta estación ${desde}.` : "ANA no tiene una medición reciente de esta estación.";
  return `Estación ${estacion} (ANA): ${desde ? `sin datos ${desde}` : "sin medición reciente"}.`;
}

// Lo que dice la regla vacía del medidor (components/MedidorCaudal.jsx) cuando no hay una medición que valga
// hoy. En un corte largo de ANA (`corteLargo`, zona.anaLarga): la estación con la fecha de su propia última
// lectura, sin "hace 3 días" ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00."; la del país la dice
// la nota del corte) y, en la línea del reloj, solo cuánto marcó. Si no, como siempre: "Estación Mashcón (ANA):
// sin medición reciente." y "Última lectura: 1 dic 19:00 (hace 17 días) · 0,13 m³/s".
//   estacion  su nombre (o null); ultima: la última lectura del historial ({ valor, unidad, iso, texto }) o
//   null; c: la fila de hoy, si la hay (una lectura vieja da la fecha cuando no hay `ultima`)
// -> { sinMedicion, linea (la del reloj, o null), leer (lo que se suma para el lector de pantalla) }
export function textosSinMedicion({ estacion = null, ultima = null, c = null, corteLargo = false, hoy = fechaPeru() } = {}) {
  const valor = ultima?.valor != null ? `${cifra(ultima.valor)} ${unidadRio(ultima.unidad) ?? ""}`.trim() : null;
  if (corteLargo) {
    const desde = ultima?.iso ?? (c?.valor != null && c.fecha ? isoPeru(c.fecha, c.hora ?? "00:00") : null);
    return {
      sinMedicion: sinDatosEstacion(estacion, desde, hoy),
      linea: valor ? `Última lectura: ${valor}` : null,
      leer: valor ? ` ${conPunto(`Última lectura: ${valor}`)}` : "",
    };
  }
  return {
    sinMedicion: estacion ? `Estación ${estacion} (ANA): sin medición reciente.` : "ANA no tiene una medición reciente de esta estación.",
    linea: ultima?.texto ? `${ultima.texto}${valor ? ` · ${valor}` : ""}` : null,
    leer: ultima?.texto ? ` ${conPunto(ultima.texto)}` : "",
  };
}

// Etiqueta y frase de textoRio en una línea ("En alerta. Pasó su nivel de alerta..."), sin repetir
// la etiqueta cuando la frase ya empieza con ella: la de un río tranquilo o muy bajo lo hace, y el
// histórico decía "Tranquilo. Tranquilo. Lleva 2,83 m³/s...".
export function estadoConFrase(t) {
  if (!t) return "";
  const llano = (s) => (s ?? "").normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
  return llano(t.frase).startsWith(llano(t.etiqueta)) ? t.frase : `${t.etiqueta}. ${t.frase}`;
}

// Oraciones de un texto: corta tras ". " (o "! ", "? ") cuando sigue algo que no es minúscula (sin
// lookbehind en la expresión: Safari lo entiende recién desde 16.4).
const oraciones = (t) =>
  (t ?? "")
    .trim()
    .replace(/([.!?])\s+(?=[^a-záéíóúñü\s])/gu, "$1\n")
    .split("\n")
    .filter(Boolean);
// misma oración aunque cambien los espacios, las mayúsculas, el "En " del principio ("En Cajamarca:
// 3 avisos..." de la web y "Cajamarca: 3 avisos..." del servidor) o la fuente nombrada al final ("... y
// 1 río en alerta." de la web y "... y 1 río en alerta según ANA." del servidor; también la de los
// teléfonos: SEGUN_TELEFONOS, SEGUN_TELEFONOS_CORTO o "(ANA, desde teléfonos con la app SIFEC)"). Solo para
// comparar: la oración que queda se muestra tal cual.
const FUENTE_AL_FINAL =
  /,?\s+(?:según (?:ana|senamhi)(?: y (?:ana|senamhi))?|\((?:ana|senamhi)\)|según lo que teléfonos(?: con la app sifec)? leyeron de ana|\(ana, desde teléfonos con la app sifec\))$/;
const claveOracion = (o) =>
  o
    .toLowerCase()
    .replace(/\s+/g, " ")
    .replace(/^en /, "")
    .trim()
    .replace(/[.!?]+$/, "")
    .replace(FUENTE_AL_FINAL, "")
    .trim();

// El resumen del servidor (titular_zona: titular y detalle) sin repetir lo ya dicho. El detalle del
// worker repite el titular entero y le suma la lluvia de la última hora y las fuentes: juntos se leía
// todo dos veces. Si el detalle trae todas las oraciones del titular, va solo él; si no, el titular y
// lo que el detalle agrega. `yaDicho`: textos que ya están a la vista (la frase de la zona de la
// web), cuyas oraciones también se omiten. `omitir` (oración -> true): otras que ya se dijeron con
// otras palabras (el corte largo de ANA, que la tarjeta dice una sola vez). "" si no queda nada nuevo.
export function resumenSinRepetir(titular, detalle, yaDicho = [], { omitir = null } = {}) {
  const ot = oraciones(titular);
  const od = oraciones(detalle);
  const enDetalle = new Set(od.map(claveOracion));
  const base = od.length && ot.every((o) => enDetalle.has(claveOracion(o))) ? od : [...ot, ...od];
  const vistas = new Set(yaDicho.flatMap((t) => oraciones(t)).map(claveOracion));
  const salida = [];
  for (const o of base) {
    const k = claveOracion(o);
    if (vistas.has(k) || omitir?.(o)) continue;
    vistas.add(k);
    salida.push(o);
  }
  return salida.join(" ");
}

// ---------------------------------------------------------------------------
// Lluvia
// ---------------------------------------------------------------------------

// Intensidad por hora (escala orientativa, tomada de AEMET).
export function intensidad(mmHora) {
  if (mmHora == null) return null;
  if (mmHora <= 0) return "sin lluvia";
  if (mmHora <= 2) return "ligera";
  if (mmHora <= 15) return "moderada";
  if (mmHora <= 30) return "fuerte";
  if (mmHora <= 60) return "muy fuerte";
  return "torrencial";
}

const ORDEN_INTENSIDAD = ["sin lluvia", "ligera", "moderada", "fuerte", "muy fuerte", "torrencial"];

// Si una lectura de lluvia_senamhi_actual pasó la referencia de SENAMHI de su estación.
// Misma regla que backend/alerts.py (lluvia_evaluable / pasa): mayor estricto, referencia > 0,
// y las 6 h solo se miran si la estación es evaluable (trae la lluvia de la hora y su referencia).
export function referenciaLluvia(e) {
  const evaluable = e.pp_1h != null && e.umbral_1h != null && e.umbral_1h > 0;
  const pasa1 = evaluable && e.pp_1h > e.umbral_1h;
  const pasa6 = evaluable && e.pp_6h != null && e.umbral_6h != null && e.umbral_6h > 0 && e.pp_6h > e.umbral_6h;
  return { evaluable, pasa1, pasa6, pasa: pasa1 || pasa6 };
}

// Resumen de las últimas 24 h de las estaciones de un departamento.
// filas: [{ cod, medido_en, precip_mm, estacion: { nombre } }]. Un precip_mm nulo es
// "sin dato", no "no llovió".
const RECIENTE_MS = 2 * 3_600_000;

export function resumenLluvia(filas, depto) {
  if (!filas?.length) return null;
  const porEstacion = new Map();
  for (const f of filas) {
    const e = porEstacion.get(f.cod) ?? { nombre: f.estacion?.nombre ?? f.cod, total: 0, max: 0, datos: 0, ultima: null };
    if (f.precip_mm != null) {
      e.total += f.precip_mm;
      e.max = Math.max(e.max, f.precip_mm);
      e.datos += 1;
      if (!e.ultima || f.medido_en > e.ultima.medido_en) e.ultima = f;
    }
    porEstacion.set(f.cod, e);
  }
  const estaciones = [...porEstacion.values()].filter((e) => e.datos > 0);
  if (!estaciones.length) return null;
  const n = estaciones.length;
  const conLluvia = estaciones.filter((e) => e.total > 0).sort((a, b) => b.total - a.total);
  const peor = conLluvia.reduce((acc, e) => {
    const i = intensidad(e.max);
    return ORDEN_INTENSIDAD.indexOf(i) > ORDEN_INTENSIDAD.indexOf(acc) ? i : acc;
  }, "sin lluvia");
  const cuantas = (k) => `${k} ${k === 1 ? "estación" : "estaciones"}`;
  let frase;
  if (!conLluvia.length) {
    frase = n === 1
      ? `No llovió en las últimas 24 h en la estación de SENAMHI de ${depto}.`
      : `No llovió en las últimas 24 h en las ${n} estaciones de SENAMHI de ${depto}.`;
  } else {
    // la cifra y "mm" no se separan al cortar la línea (espacio duro)
    const top = conLluvia.slice(0, 3).map((e) => `${nombreEstacion(e.nombre)} ${num(Math.round(e.total * 10) / 10)}\u00A0mm`).join(", ");
    frase = `En las últimas 24 h llovió en ${conLluvia.length} de ${cuantas(n)} (lo más intenso: lluvia ${peor}). Más lluvia: ${top}.`;
  }
  // "ahora" = la última lectura de cada estación, si es de las últimas 2 h
  const recientes = estaciones.filter((e) => Date.now() - Date.parse(e.ultima.medido_en) <= RECIENTE_MS);
  let ahoraTxt;
  if (!recientes.length) {
    ahoraTxt = "No hay lecturas de las últimas 2 horas.";
  } else {
    const lloviendo = recientes.filter((e) => e.ultima.precip_mm > 0).length;
    const de = recientes.length === n ? "" : ` de las ${recientes.length} con dato reciente`;
    ahoraTxt = lloviendo
      ? `En su última lectura llovía en ${cuantas(lloviendo)}${de}.`
      : `En su última lectura no llovía en ninguna${de}.`;
  }
  const ultima = estaciones.reduce((m, e) => (e.ultima.medido_en > m ? e.ultima.medido_en : m), "");
  return { frase: `${frase} ${ahoraTxt}`, estaciones: n, conLluvia: conLluvia.length, ultima };
}

// "UNC CAJAMARCA" -> "UNC Cajamarca" (los nombres de SENAMHI vienen en mayúsculas; algunos
// llevan al final la letra del tipo de estación, "BAMBAMARCA M", que no le dice nada a nadie)
export function nombreEstacion(nombre) {
  return nombre
    .replace(/\s+[MH]$/i, "")
    .toLowerCase()
    .replace(/(^|[\s(-])([a-záéíóúñü])/g, (_, a, b) => a + b.toUpperCase())
    .replace(/\b(Unc|Gore|Senamhi)\b/g, (s) => s.toUpperCase());
}

// ---------------------------------------------------------------------------
// Anomalía mensual de lluvia (capa de SENAMHI/IDESEP)
// ---------------------------------------------------------------------------

// Lluvia frente a lo normal (map/layers/anomalias.js y los eventos El Niño pasados,
// map/layers/fenHistorico.js): tierra donde llovió menos, gris cerca de lo normal y los azules de la
// lluvia donde llovió más (map/palette.js SECO_HEX, CERCA_NORMAL_HEX y LLUVIA_HEX). Nunca amarillo,
// naranja ni rojo: esos colores son niveles de peligro.

// Clases oficiales de SENAMHI (campo PORCENTAJE, p. ej. "-60 - -30") en palabras.
export const CLASES_ANOMALIA = [
  { desde: -100, texto: "Llovió mucho menos de lo normal", color: SECO_HEX.fuerte },
  { desde: -60, texto: "Llovió bastante menos de lo normal", color: SECO_HEX.medio },
  { desde: -30, texto: "Llovió algo menos de lo normal", color: SECO_HEX.leve },
  { desde: -15, texto: "Llovió cerca de lo normal", color: CERCA_NORMAL_HEX },
  { desde: 15, texto: "Llovió algo más de lo normal", color: LLUVIA_HEX.ligera },
  { desde: 30, texto: "Llovió bastante más de lo normal", color: LLUVIA_HEX.moderada },
  { desde: 60, texto: "Llovió mucho más de lo normal", color: LLUVIA_HEX.fuerte },
];

export function claseAnomalia(p) {
  const m = /^\s*(-?\d+(?:\.\d+)?)/.exec(p?.PORCENTAJE ?? "");
  const desde = m ? Number(m[1]) : null;
  if (desde != null) {
    const exacta = CLASES_ANOMALIA.find((c) => c.desde === desde);
    if (exacta) return exacta;
  }
  const a = p?.ANOMALIA ?? 0; // sin clase oficial: se ubica el % en los mismos tramos
  return [...CLASES_ANOMALIA].reverse().find((c) => a >= c.desde) ?? CLASES_ANOMALIA[0];
}

export function textoAnomalia(p, periodo) {
  const clase = claseAnomalia(p);
  const mes = mesLegible(periodo);
  const nombreMes = mes.split(" ")[0];
  const prec = p.PREC != null ? `${num(p.PREC)} mm` : null;
  const normal = p.NORMAL != null ? `${num(p.NORMAL)} mm` : null;
  // en meses casi secos el porcentaje exagera: se habla en milímetros (criterio SIFEC)
  if (p.NORMAL != null && p.NORMAL < 10) {
    return {
      clase,
      frase: `${mes}: ${p.PREC ? `cayeron ${prec}` : "no llovió"}. Aquí ${nombreMes} casi no tiene lluvia (lo normal es ${normal}), así que esto solo no indica sequía ni exceso.`,
    };
  }
  return {
    clase,
    frase: `${mes}: ${clase.texto.toLowerCase()}.${prec && normal ? ` Cayeron ${prec}; en un ${nombreMes} típico caen ${normal}.` : ""}`,
  };
}

// Tipo de transmisión de una estación SENAMHI (código del inventario).
export const TRANSMISION = { AUTOMATICA: "automática", REAL: "en tiempo real", DIFERIDO: "diferida" };

// ---------------------------------------------------------------------------
// Tu zona ahora (components/TuZona.jsx, lib/zonaAhora.js)
// ---------------------------------------------------------------------------

// Una sola instrucción cuando la zona está en alerta o emergencia solo por un aviso de SENAMHI
// por lluvias (naranja o rojo). Para los ríos la instrucción sale de textoRio(c).accion.
export const ACCION_AVISO = {
  aviso: "Revisa techos, canaletas y acequias; si llueve fuerte, no cruces ríos ni quebradas.",
  alerta: "Evita quebradas y laderas; si llueve fuerte, no cruces ríos ni huaycos.",
  emergencia: "Aléjate de ríos, quebradas y laderas, y sigue las indicaciones de Defensa Civil.",
};

// ---------------------------------------------------------------------------
// Ríos del país con zonas estimadas y franja de atención (lib/zonaAhora.js, lib/cauces.js,
// map/layers/zonasRio.js, components/TuZona.jsx)
// ---------------------------------------------------------------------------

// Un mismo diccionario para la tarjeta, el popup y la leyenda: la zona estimada con el relieve nunca
// se presenta como mapa oficial, y la franja junto al cauce nunca como mapa de inundación.
export const FRASES_RIO_PAIS = {
  // chip de la tarjeta junto a la distancia a un río con trazo de ANA (no vigilado)
  trazo: "trazo de ANA",
  // chips de la zona estimada de un río del país (el Mashcón dice lo mismo sin el paréntesis). Fuera de
  // la zona solo se dice a cuánto queda ("A 940 m " + aZona), nunca "fuera de la zona": no es una calma
  // (en 2017 el río Piura se desbordó dentro de la ciudad)
  dentroZona: "Dentro de la zona que podría inundarse (estimación SIFEC con el relieve)",
  aZona: "de la zona que podría inundarse (estimación SIFEC con el relieve)",
  // el límite de la zona estimada, donde se explica: PanelZona "Cómo se lee esto", justo después de «con borde
  // punteado son una estimación de SIFEC hecha con el relieve.» (el popup dice el método con `metodo`)
  limite: "En una crecida grande el agua puede llegar más lejos, y en las ciudades los techos pueden ocultar terreno bajo.",
  sinZonas: "Este río no tiene mapa de zonas; la franja junto al cauce es solo referencial",
  // el río tiene zonas estimadas, pero de otro tramo (a más de 2 km más que el río): no se afirma
  // "fuera de la zona"
  otroTramo: "El mapa de zonas de este río es de otro tramo; aquí la franja junto al cauce es solo referencial",
  // solo cuando el departamento no tiene ningún río con trazo ni vigilado
  sinRiosDepto: "Aquí SIFEC no vigila ríos con mapa de zonas todavía",
  lejosTrazo: "El río con trazo más cercano está a",
  // popup y leyenda de la capa
  metodo: "Estimación de SIFEC con el relieve; no es un mapa oficial.",
  franjaLeyenda: "Franja de atención junto al río (referencial, no es un mapa de inundación)",
  franjaPopup:
    "La franja punteada es una banda de ancho fijo a cada lado del trazo de ANA que marca el entorno inmediato del río que hay que vigilar; no es un mapa de inundación ni dice hasta dónde llegaría el agua.",
};
