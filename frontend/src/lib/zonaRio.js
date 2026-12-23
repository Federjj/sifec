// Zonas que un río vigilado podría afectar (primero el Mashcón): de qué nivel se pinta la zona hoy
// y por qué, en lenguaje claro. Módulo puro (sin React ni Leaflet): lo prueba node --test.
//
// Entradas: el río (vista rio_vigilado_mapa), su fila de caudal_actual (ANA) y su fila de rio_senal
// (avisos de lluvia que tocan la cuenca, lluvia medida en la cuenca y avisos hidrológicos vigentes).
//
// Nivel de la zona = el más alto de sus señales:
//   emergencia  ANA: el río pasó su nivel de emergencia (de crecida)  · o aviso hidrológico ROJO de SENAMHI
//   alerta      ANA: pasó su nivel de alerta                          · o aviso hidrológico NARANJA de SENAMHI
//   atentos     ANA: cerca de su nivel de alerta (criterio SIFEC)    · o aviso hidrológico AMARILLO de SENAMHI
//               · o aviso de SENAMHI por lluvias NARANJA o ROJO, en curso, sobre la cuenca
//               · o una estación de SENAMHI de la cuenca midió más lluvia que su referencia (1 h o 6 h)
//   sin_senales nada de lo anterior
// Solo lo que trata del río mismo (ANA o el aviso hidrológico de SENAMHI) sube a naranja o rojo: la
// lluvia sola deja "atentos". Un aviso amarillo de lluvia o uno de mañana se menciona, no sube. La
// zona refleja siempre hoy (no sigue el selector de día). Ningún nivel dice hasta dónde llegará el
// agua: no hay relación entre m³/s y la extensión de la zona.
import { DESDE_TELEFONOS, deTelefonos, fuenteLectura, minusculaInicial, referenciaLluvia, sinDatosEstacion, textoRio, unidadRio } from "./lenguaje.js";
import { MESES_CORTOS, deCuando, diaCorto, fechaPeru, hhmmPeru, horaPeru, isoPeru, sufijoAnio } from "./tiempo.js";
import { cifra } from "./formato.js";
import { VENTANA_CON_DATO_H } from "./salud.js";
import { ENLACES_SENAMHI } from "../map/enlacesSenamhi.js";

// los colores viven en la paleta del mapa; se reexportan para quien solo importa este módulo
export { CAUCE_HEX, ZONA_HEX, ZONA_OSCURO } from "../map/palette.js";

export const ORDEN = ["sin_senales", "atentos", "alerta", "emergencia"];
export const TITULO_NIVEL = {
  emergencia: "El río pasó su nivel de emergencia",
  alerta: "El río pasó su nivel de alerta",
  atentos: "Atentos",
  sin_senales: "Sin señales ahora",
};
const COLOR = { 2: "amarillo", 3: "naranja", 4: "rojo" };
const DE_AVISO = { 2: "atentos", 3: "alerta", 4: "emergencia" };
// Nivel de zona que pone un aviso hidrológico: el de su color si es de crecida; si SENAMHI no dice
// si es crecida o descenso ("indeterminado" o sin sentido), atentos; de descenso, ninguno.
export function nivelDeAvisoHidro(h) {
  if (!h || h.sentido === "descenso" || !DE_AVISO[h.nivel]) return "sin_senales";
  return h.sentido === "crecida" ? DE_AVISO[h.nivel] : "atentos";
}
const FRASE_INDETERMINADO = (color) => `SENAMHI emitió un aviso hidrológico ${color} para el río; no indica si es crecida o descenso.`;
const PERU = "America/Lima";
// enlace oficial de un aviso de lluvia (lluvia24h no trae página propia): las páginas del
// observatorio de SENAMHI (map/enlacesSenamhi.js; las de www.senamhi.gob.pe/?p=... ya no llevan)
export const urlAvisoLluvia = (a) => a.url ?? (a.tipo === "lluvia24h" ? ENLACES_SENAMHI.aviso24h : ENLACES_SENAMHI.avisos);
const num = (v) => cifra(v, 2); // coma decimal (lib/formato.js)
const mayor = (a, b) => (ORDEN.indexOf(a) >= ORDEN.indexOf(b) ? a : b);
// cierra una frase con punto, sin duplicarlo (la unidad "m s. n. m." ya lo trae)
const conPunto = (t) => (t.endsWith(".") ? t : `${t}.`);
// Nombre comparable de un río o una estación: sin tildes ni mayúsculas, la puntuación como espacio
// y los espacios juntos ("Bigote." = "Bigote", "Pte. Coata-Unocolla" = "Pte Coata Unocolla"; el
// espacio duro de "Madre De Dios" cuenta como espacio). La usan también lib/cauces.js y la capa.
export const claveNombre = (s) =>
  String(s ?? "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s]/gu, " ")
    .replace(/\s+/g, " ")
    .trim();
// Ríos que ANA escribe distinto que el trazo (backend/data/rios/cauces_alias.json tiene el mismo
// alias para SENAMHI): la estación Biavo es del río "Biavo" y el trazo es el "Biabo".
const ALIAS_RIO = { biavo: "biabo" };
// Clave de un nombre de río: claveNombre más los alias.
export const claveRio = (s) => {
  const k = claveNombre(s);
  return ALIAS_RIO[k] ?? k;
};
const sinTildes = claveNombre;

// "3 oct" en hora de Perú ("3 oct 2025" si no es del año de `hoy`): el estilo de fecha de toda la web
// (lib/tiempo.js)
function diaMesPeru(fecha, hoy = fechaPeru()) {
  const iso = fechaPeru(new Date(fecha));
  const [, m, dd] = iso.split("-").map(Number);
  return `${dd} ${MESES_CORTOS[m - 1]}${sufijoAnio(iso, hoy)}`;
}
// "3 oct 13:00" en hora de Perú, siempre con la fecha (el fin de un aviso puede ser hoy o mañana) y
// el reloj de 24 h, como el resto de la web; con el año si no es el de `hoy`.
export function diaHora(fecha, hoy = fechaPeru()) {
  return `${diaMesPeru(fecha, hoy)} ${hhmmPeru(fecha)}`;
}

// Desde cuándo rige algo que todavía no empezó (un aviso hidrológico que SENAMHI publica antes de su
// inicio): "desde las 07:00" si es hoy; si no, "desde el dom 20 07:00" (el día de la semana evita
// confundir el día del mes), en hora de Perú.
export function desdeDiaHora(fecha, ahora = new Date()) {
  const hhmm = hhmmPeru(fecha);
  const iso = fechaPeru(new Date(fecha));
  if (iso === fechaPeru(ahora)) return `desde ${hhmm.startsWith("01:") ? "la" : "las"} ${hhmm}`;
  return `desde el ${diaCorto(iso)} ${hhmm}`;
}

const HORA_MS = 3_600_000;
// ISO de una lectura de ANA (fecha y hora de Perú); null sin fecha (las filas de prueba: se toman por
// recientes, como en lib/zonaAhora.js estadoLectura)
const momentoDe = (c) => (c?.fecha ? isoPeru(c.fecha, c.hora ?? "00:00") : null);
// Si un aviso hidrológico ya terminó, o si todavía no empieza (SENAMHI publica algunos con su inicio
// horas o días después: no encienden nada antes)
const termino = (h, ahora) => Boolean(h?.fin) && new Date(h.fin) <= new Date(ahora);
const porEmpezar = (h, ahora) => Boolean(h?.inicio) && new Date(h.inicio) > new Date(ahora);

// Fila de caudal_actual de la estación del río (mismo nombre de estación y de río, sin tildes).
export function caudalDelRio(rio, caudales = []) {
  return (
    caudales.find(
      (c) => sinTildes(c.estacion) === sinTildes(rio.estacion_ana) && claveRio(c.rio) === claveRio(rio.rio_ana)
    ) ?? null
  );
}

// La última lectura (ISO) de la estación de cada río vigilado sin fila en caudal_actual, para que en un corte
// largo de ANA su popup y su tarjeta digan desde cuándo no hay datos de esa estación ("Estación Mashcón (ANA):
// sin datos desde el 18 dic 18:00.": estadoZona `ultima`). `pedir(estacion, rio)`: lib/consultasRio.js
// ultimaLecturaCaudal (la caché del medidor de "Tu zona ahora"); la que falla queda sin fecha.
// -> promesa de { [rio.id]: iso }
export async function ultimasSinFila(rios, caudales, pedir) {
  const out = {};
  await Promise.all(
    (rios ?? [])
      .filter((r) => r?.estacion_ana && !caudalDelRio(r, caudales ?? []))
      .map((r) =>
        Promise.resolve()
          .then(() => pedir(r.estacion_ana, r.rio_ana ?? null))
          .then(
            (f) => {
              const iso = momentoDe(f);
              if (Number.isFinite(Date.parse(iso ?? ""))) out[r.id] = iso;
            },
            () => {}
          )
      )
  );
  return out;
}

// { nivel, t, senales: [{clave, nivel, titulo, texto, url?}], menciones: [{clave, texto, url?}], avisoHidro,
//   proximoHidro, vieja, sinMedicion }
// `ventanaH`: cuántas horas vale una lectura de ANA (30, lib/salud.js VENTANA_CON_DATO_H; quien sabe que
// ANA no está enviando datos pasa 6). Una lectura más vieja no dice cómo está el río hoy: `t` queda en
// null (como sin lectura: lib/vacioAlertas.js faltaMedicionRio dice "Sin medición de ANA") y la zona
// nunca se lee como "sin señales" por ella (`sinMedicion`, `vieja`); lo que avisaba (alerta, emergencia o
// cerca del nivel) se sigue diciendo, con la hora de esa medición.
// `corteLargo`: un corte largo de ANA (lib/salud.js anaEnCorteLargo): la mención sin_ana nombra la estación
// (`estacion` y `ultima`, el ISO de su última lectura, sin fila de hoy) con la fecha de su propia última
// lectura, "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00." (sin fecha, "...: sin medición
// reciente."); sin él, como siempre ("ANA no tiene una medición reciente de la estación de este río...").
export function estadoZona({
  caudal = null, senal = null, ahora = new Date(), ventanaH = VENTANA_CON_DATO_H, corteLargo = false, estacion = null, ultima = null,
} = {}) {
  const senales = [];
  const menciones = [];
  const hoy = fechaPeru(ahora);
  const iso = momentoDe(caudal);
  const vieja = Boolean(caudal && caudal.valor != null && iso && new Date(ahora).getTime() - Date.parse(iso) > ventanaH * HORA_MS);
  const tLectura = caudal ? textoRio(caudal) : null;
  const t = vieja ? null : tLectura;

  // 1. ANA (crecida; un río muy bajo no se desborda). La lectura que mandaron teléfonos con la app SIFEC
  // (lib/lenguaje.js deTelefonos) lo dice en el título y, vieja, en su hora; la señal lleva `telefonos`
  if (tLectura && !tLectura.bajo) {
    const unidad = unidadRio(caudal.unidad);
    const medida = caudal.valor != null ? `${num(caudal.valor)} ${unidad}` : null;
    const tel = deTelefonos(caudal);
    const desde = tel ? `, ${DESDE_TELEFONOS}` : "";
    const lleva = vieja ? `Su última medición de ANA (${horaPeru(iso, hoy)}${desde}) marcaba ${medida}` : `Lleva ${medida}`;
    const deCuandoEs = { ...(vieja ? { vieja: true, desde: iso } : {}), ...(tel ? { telefonos: true } : {}) };
    const fuente = fuenteLectura(caudal);
    if (tLectura.estado === "emergencia")
      senales.push({ clave: "ana", nivel: "emergencia", titulo: `El río pasó su nivel de emergencia (${fuente})`,
        texto: conPunto(`${lleva}; su nivel de emergencia es ${num(tLectura.ue)} ${unidad}`), ...deCuandoEs });
    else if (tLectura.estado === "alerta")
      senales.push({ clave: "ana", nivel: "alerta", titulo: `El río pasó su nivel de alerta (${fuente})`,
        texto: conPunto(`${lleva}; su nivel de alerta es ${num(tLectura.ua)} ${unidad}`), ...deCuandoEs });
    else if (tLectura.estado === "atento")
      senales.push({ clave: "ana", nivel: "atentos", titulo: `El río está cerca de su nivel de alerta${tel ? ` (${fuente})` : ""}`,
        texto: vieja
          ? `${conPunto(`${lleva}, cerca de su nivel de alerta`)} “Cerca” es un criterio de SIFEC, no un aviso de ANA.`
          : `${tLectura.frase} “Cerca” es un criterio de SIFEC, no un aviso de ANA.`, ...deCuandoEs });
  }
  // en un corte largo, la estación con la fecha de su propia última lectura (la del país la dice la nota del
  // corte); `deEstacion`: el texto ya nombra la estación (un popup no la repite con el estado de esa lectura)
  const deEstacion = corteLargo ? caudal?.estacion ?? estacion : null;
  const conEstacion = deEstacion ? { deEstacion: true } : {};
  const ultimaSinFila = deEstacion && Number.isFinite(Date.parse(ultima ?? "")) ? ultima : null;
  if (!caudal)
    menciones.push({
      clave: "sin_ana",
      texto: deEstacion ? sinDatosEstacion(deEstacion, ultimaSinFila, hoy) : "ANA no tiene una medición reciente de la estación de este río.",
      ...conEstacion,
      ...(ultimaSinFila ? { desde: ultimaSinFila } : {}),
    });
  else if (vieja)
    menciones.push({
      clave: "sin_ana",
      vieja: true,
      desde: iso,
      texto: deEstacion ? sinDatosEstacion(deEstacion, iso, hoy) : `ANA no tiene una medición reciente de la estación de este río: la última es ${deCuando(iso, hoy)}.`,
      ...conEstacion,
    });

  // 2. aviso hidrológico de SENAMHI para la estación del río, vigente. Uno de crecida sube la zona a
  // su color. Uno "indeterminado" (el título "SITUACIÓN ACTUAL DEL NIVEL..." no dice si sube o baja;
  // también uno sin sentido) queda en atentos y se dice su color y por qué: un aviso naranja o rojo
  // nunca desaparece sin decir nada. Solo uno de descenso (vaciante) no cuenta. Uno que todavía no
  // empieza no enciende nada: se dice desde cuándo rige (menciones "hidro_proximo").
  const hidros = senal?.avisos_hidro ?? [];
  const vigentes = hidros.filter((h) => h.sentido !== "descenso" && DE_AVISO[h.nivel] && !termino(h, ahora) && !porEmpezar(h, ahora));
  const hidro = [...vigentes].sort((a, b) => ORDEN.indexOf(nivelDeAvisoHidro(b)) - ORDEN.indexOf(nivelDeAvisoHidro(a)) || b.nivel - a.nivel)[0] ?? null;
  if (hidro) {
    const indeterminado = hidro.sentido !== "crecida";
    const color = COLOR[hidro.nivel];
    // la cota se escribe "m s. n. m.": la frase no lleva un segundo punto; sin unidad no se dice "null"
    const valor = hidro.valor != null ? ` ${conPunto(`La estación registró ${[num(hidro.valor), unidadRio(hidro.unidad)].filter(Boolean).join(" ")}`)}` : "";
    const vigencia = conPunto(`Aviso N.º ${hidro.numero}${hidro.fin ? `, vigente hasta el ${diaHora(hidro.fin)}` : ""}`);
    senales.push({ clave: "hidro", nivel: nivelDeAvisoHidro(hidro), titulo: `Aviso hidrológico ${color} de SENAMHI para el río`,
      texto: indeterminado ? `${FRASE_INDETERMINADO(color)} ${vigencia}${valor}` : `${vigencia}${valor}`, url: hidro.url, color, indeterminado });
    // con SENAMHI caído el aviso sigue hasta su fin (vista aviso_hidrologico_vigente): se avisa que
    // es el último conocido
    if (hidro.visto_en && ahora - new Date(hidro.visto_en) > 3 * 3_600_000)
      menciones.push({ clave: "hidro_viejo", texto: `La web de SENAMHI no responde desde el ${diaHora(hidro.visto_en)}: este es su último aviso conocido para el río.`, url: hidro.url });
  }
  // uno más alto que el que manda pero sin sentido (p. ej. rojo indeterminado junto a uno naranja de
  // crecida): no sube la zona, pero se dice
  const otro = vigentes.find((h) => h !== hidro && h.sentido !== "crecida" && h.nivel > (hidro?.nivel ?? 0));
  if (otro)
    menciones.push({ clave: "hidro_indeterminado", texto: `SENAMHI emitió además un aviso hidrológico ${COLOR[otro.nivel]} para el río (N.º ${otro.numero}); no indica si es crecida o descenso.`, url: otro.url });
  // un aviso de crecida que la lista publica sin nivel: no sube la zona (no se sabe cuánto), se menciona
  const sinNivel = hidros.find((h) => h.sentido === "crecida" && h.nivel == null && !termino(h, ahora) && !porEmpezar(h, ahora));
  if (sinNivel && !hidro)
    menciones.push({ clave: "hidro_sin_nivel", texto: `SENAMHI publicó un aviso hidrológico para el río (N.º ${sinNivel.numero}) sin indicar su nivel.`, url: sinNivel.url });
  // el que viene: el más alto de los que todavía no empiezan, si sube sobre el que rige (con el mismo
  // color ya se dice el vigente); no enciende la zona ni el río hasta su inicio
  const proximo =
    hidros
      .filter((h) => h.sentido !== "descenso" && DE_AVISO[h.nivel] && !termino(h, ahora) && porEmpezar(h, ahora))
      .sort((a, b) => b.nivel - a.nivel || Date.parse(a.inicio) - Date.parse(b.inicio))
      .find((h) => h.nivel > (hidro?.nivel ?? 0)) ?? null;
  if (proximo) {
    const color = COLOR[proximo.nivel];
    const cuando = desdeDiaHora(proximo.inicio, ahora);
    const indeterminado = proximo.sentido !== "crecida";
    menciones.push({
      clave: "hidro_proximo",
      texto: `SENAMHI emitió un aviso hidrológico ${color} para el río que rige ${cuando}${indeterminado ? "; no indica si es crecida o descenso" : ""} (N.º ${proximo.numero}).`,
      url: proximo.url,
      color,
      cuando,
      desde: proximo.inicio,
      indeterminado,
    });
  }

  // 3. avisos de lluvia sobre la cuenca
  const lluvia = senal?.avisos_lluvia ?? [];
  const fuerteHoy = lluvia.filter((a) => a.en_curso && a.nivel >= 3).sort((a, b) => b.nivel - a.nivel)[0];
  // color y fechas van también como datos (notaCuenca arma con ellos la línea "Cuenca: ...")
  if (fuerteHoy)
    senales.push({ clave: "aviso_lluvia", nivel: "atentos", titulo: `Aviso ${COLOR[fuerteHoy.nivel]} de SENAMHI por lluvias sobre la cuenca`,
      texto: conPunto(`Vigente hasta el ${diaHora(fuerteHoy.fin)}`), url: urlAvisoLluvia(fuerteHoy), color: COLOR[fuerteHoy.nivel], hasta: fuerteHoy.fin });
  const manana = lluvia.filter((a) => !a.en_curso && a.nivel >= 3).sort((a, b) => b.nivel - a.nivel)[0];
  if (manana)
    menciones.push({ clave: "aviso_manana", texto: `Desde el ${diaHora(manana.inicio)} rige un aviso ${COLOR[manana.nivel]} de SENAMHI por lluvias sobre la cuenca.`,
      url: urlAvisoLluvia(manana), color: COLOR[manana.nivel], desde: manana.inicio });
  const amarilloHoy = !fuerteHoy ? lluvia.find((a) => a.en_curso && a.nivel === 2) : null;
  if (amarilloHoy)
    menciones.push({ clave: "aviso_amarillo", texto: "Hay un aviso amarillo de SENAMHI por lluvias sobre la cuenca.", url: urlAvisoLluvia(amarilloHoy) });

  // 4. lluvia medida en la cuenca sobre la referencia de SENAMHI
  const pasan = (senal?.lluvia_cuenca ?? []).filter((e) => referenciaLluvia(e).pasa);
  if (pasan.length) {
    const una = (e) => {
      const r = referenciaLluvia(e);
      return r.pasa1
        ? `${e.nombre}: ${num(e.pp_1h)} mm en la última hora (referencia de SENAMHI: ${num(e.umbral_1h)} mm)`
        : `${e.nombre}: ${num(e.pp_6h)} mm en 6 horas (referencia de SENAMHI: ${num(e.umbral_6h)} mm)`;
    };
    senales.push({ clave: "lluvia_medida", nivel: "atentos", titulo: "Lluvia fuerte medida en la cuenca",
      texto: `${pasan.slice(0, 2).map(una).join("; ")}${pasan.length > 2 ? ` y ${pasan.length - 2} más` : ""}. No es un aviso oficial.`,
      corto: pasan.length === 1
        ? `la estación ${pasan[0].nombre} midió más lluvia que su referencia de SENAMHI`
        : `${pasan.length} estaciones de la cuenca midieron más lluvia que su referencia de SENAMHI` });
  }

  senales.sort((a, b) => ORDEN.indexOf(b.nivel) - ORDEN.indexOf(a.nivel));
  const nivel = senales.reduce((n, s) => mayor(s.nivel, n), "sin_senales");
  return { nivel, t, senales, menciones, avisoHidro: hidro, proximoHidro: proximo, vieja, sinMedicion: !caudal || caudal.valor == null || vieja };
}

// Estado que muestran el cauce y el disco de un río vigilado (capa `rio`): el de su estación de
// ANA o, si es más alto, el del aviso hidrológico de SENAMHI para el río (estado.avisoHidro). El
// aviso puede llegar antes que la nueva lectura de ANA (que es horaria y a veces llega con horas de
// atraso): sin esto la zona saldría roja y el río "tranquilo". Un río muy bajo cuenta como normal.
// Un aviso que no dice si es crecida o descenso pinta como mucho "atento" (amarillo), con su color
// real en `color` e `indeterminado` para que el texto lo diga.
// -> { estado: normal|atento|alerta|emergencia|sd, porAviso, color: "amarillo"|"naranja"|"rojo"|null,
//      indeterminado: true (solo si el aviso que pinta no dice si es crecida o descenso) }
const ORDEN_CAUCE = ["sd", "normal", "atento", "alerta", "emergencia"];
export function estadoCauce(t, avisoHidro = null) {
  const ana = !t ? "sd" : t.bajo ? "normal" : t.estado;
  const zona = nivelDeAvisoHidro(avisoHidro); // sin_senales | atentos | alerta | emergencia
  const aviso = { atentos: "atento", alerta: "alerta", emergencia: "emergencia" }[zona] ?? null;
  if (aviso && ORDEN_CAUCE.indexOf(aviso) > ORDEN_CAUCE.indexOf(ana)) {
    const r = { estado: aviso, porAviso: true, color: COLOR[avisoHidro.nivel] };
    return avisoHidro.sentido === "crecida" ? r : { ...r, indeterminado: true };
  }
  return { estado: ana, porAviso: false, color: null };
}

// De qué estación es un aviso hidrológico de SENAMHI: su título termina en "- ESTACIÓN SAN REGIS"
// ("SITUACIÓN ACTUAL DEL NIVEL DEL RÍO MARAÑÓN - ESTACIÓN SAN REGIS"). Sin tildes ni mayúsculas
// (para comparar), o null si el título no la nombra.
export function estacionDeAviso(aviso) {
  const t = estacionDeAvisoTexto(aviso);
  return t ? sinTildes(t).replace(/\s+/g, " ") : null;
}
// La misma estación como la escribe SENAMHI, con sus tildes y eñes ("PUENTE ÑACARA"): para
// mostrarla (lib/zonaAhora.js la pasa a "Puente Ñacara"); para comparar, estacionDeAviso.
export function estacionDeAvisoTexto(aviso) {
  const m = /ESTACI[OÓ]N\s+(.+?)\s*$/i.exec(aviso?.titulo ?? "");
  return m ? m[1].replace(/\s+/g, " ").trim() : null;
}

// Si el aviso hidrológico es de esa estación de ANA (mismo nombre, sin tildes ni mayúsculas). Un
// aviso de SENAMHI habla de UNA estación (San Regis, en Loreto): las demás estaciones del mismo
// río (Balsas, en Cajamarca, a cientos de km) siguen con su propia medición y no lo heredan. Si
// el título no nombra la estación, o la de SENAMHI no se llama igual que la de ANA, no es de ella.
export function avisoEsDeEstacion(aviso, estacion) {
  const de = estacionDeAviso(aviso);
  return Boolean(de) && de === sinTildes(estacion).replace(/\s+/g, " ");
}

// "mañana" si el aviso empieza mañana (fecha de Perú), "hoy" si ya es hoy; si no, "el 4 de octubre"
// (sin la hora: los avisos meteorológicos empiezan a las 00:00 de Lima)
const diaPeru = (f) => new Date(f).toLocaleDateString("en-CA", { timeZone: PERU });
function desdeCuando(inicio, ahora) {
  if (diaPeru(inicio) === diaPeru(new Date(ahora).getTime() + 86_400_000)) return "mañana";
  if (diaPeru(inicio) === diaPeru(ahora)) return "hoy";
  return `el ${diaMesPeru(inicio, diaPeru(ahora))}`;
}

// Lo que pasa en la cuenca aunque la estación mida tranquilo, en una línea para la tarjeta del río
// (MedidorCaudal), el popup del cauce y el de la estación (siempre debajo de la medición, así una
// cosa no tapa a la otra): "Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy (hasta el 3 de
// octubre, 1:00 p. m.); el caudal puede subir. Desde mañana, aviso rojo." Sale de las señales y
// menciones de estadoZona (misma regla, no otra): aviso de lluvia naranja o rojo en curso, lluvia
// medida sobre la referencia, el aviso amarillo en curso y el aviso que empieza después
// (rio_senal.avisos_lluvia trae los que no terminaron, en curso o no). El aviso hidrológico no va
// aquí en los popups: es del río mismo y ya los titula. `conHidro` (el medidor de la tarjeta, donde
// la medición de ANA puede decir "tranquilo" con un aviso hidrológico vigente) lo pone primero.
// null sin nada en la cuenca.
// -> { texto: "Cuenca: ...", cuerpo: "..." (sin el "Cuenca: "), corto (para el tooltip), url, sube }
export function notaCuenca(estado, ahora = new Date(), { conHidro = false } = {}) {
  const { senales = [], menciones = [], t = null } = estado ?? {};
  const hidro = conHidro ? senales.find((s) => s.clave === "hidro") : null;
  const hoy = senales.find((s) => s.clave === "aviso_lluvia");
  const lluvia = senales.find((s) => s.clave === "lluvia_medida");
  const amarillo = menciones.find((m) => m.clave === "aviso_amarillo");
  const luego = menciones.find((m) => m.clave === "aviso_manana");
  // un aviso hidrológico que todavía no rige: va siempre (el título del popup no lo puede decir)
  const proximo = menciones.find((m) => m.clave === "hidro_proximo");
  if (!hidro && !hoy && !lluvia && !amarillo && !luego && !proximo) return null;
  const partes = [];
  const cortas = [];
  if (hidro) {
    partes.push(`aviso hidrológico ${hidro.color} de SENAMHI para el río${hidro.indeterminado ? " (no indica si es crecida o descenso)" : ""}`);
    cortas.push(`aviso hidrológico ${hidro.color} de SENAMHI`);
  }
  if (hoy) {
    partes.push(`aviso ${hoy.color} de SENAMHI por lluvias vigente hoy (hasta el ${diaHora(hoy.hasta)})`);
    cortas.push(`aviso ${hoy.color} de SENAMHI por lluvias sobre su cuenca`);
  } else if (amarillo) {
    partes.push("aviso amarillo de SENAMHI por lluvias vigente hoy");
    cortas.push("aviso amarillo de SENAMHI por lluvias sobre su cuenca");
  }
  if (lluvia) {
    partes.push(lluvia.corto);
    cortas.push(hoy || amarillo ? "lluvia fuerte medida en su cuenca" : "llovió fuerte en su cuenca");
  }
  // solo lo naranja o rojo de hoy, la lluvia medida o un aviso hidrológico de crecida dicen que
  // puede subir (el amarillo y el de mañana se mencionan, como en estadoZona)
  const sube = Boolean(hoy || lluvia || (hidro && !hidro.indeterminado));
  const que = !t ? "el río" : t.esCaudal ? "el caudal" : "el nivel";
  const yaSubio = t && !t.bajo && (t.estado === "alerta" || t.estado === "emergencia");
  const oraciones = [];
  if (partes.length) oraciones.push(`${partes.join(" y ")}${sube ? `; ${que} puede ${yaSubio ? "seguir subiendo" : "subir"}` : ""}.`);
  if (luego) {
    const cuando = desdeCuando(luego.desde, ahora);
    oraciones.push(hoy && hoy.color === luego.color ? `${cuando.charAt(0).toUpperCase()}${cuando.slice(1)} sigue con aviso ${luego.color}.` : `Desde ${cuando}, aviso ${luego.color}.`);
    if (!partes.length) cortas.push(`aviso ${luego.color} de SENAMHI por lluvias sobre su cuenca desde ${cuando}`);
  }
  if (proximo) {
    const cual = `aviso hidrológico ${proximo.color} de SENAMHI para el río${proximo.indeterminado ? " (no indica si es crecida o descenso)" : ""}`;
    oraciones.push(`${proximo.cuando.charAt(0).toUpperCase()}${proximo.cuando.slice(1)}, ${cual}.`);
    cortas.push(`aviso hidrológico ${proximo.color} de SENAMHI ${proximo.cuando}`);
  }
  const cuerpo = minusculaInicial(oraciones.join(" "));
  return {
    texto: `Cuenca: ${cuerpo}`,
    cuerpo,
    corto: `${cortas.join(" y ")}${sube ? `, ${que} puede ${yaSubio ? "seguir subiendo" : "subir"}` : ""}`,
    url: hidro?.url ?? hoy?.url ?? luego?.url ?? amarillo?.url ?? proximo?.url ?? null,
    sube,
  };
}

const ACCION = {
  atentos: "Mira la zona que podría afectar.",
  alerta: "Aléjate de la orilla y no cruces el río.",
  emergencia: "Aléjate de la orilla, no cruces el río y sigue las indicaciones de Defensa Civil.",
};

// Frase corta para la nota de la capa y el panel de estado: "Río Mashcón: ..." + qué hacer. Sin
// señales y sin una medición de ANA que valga (ninguna o vieja: estado.sinMedicion) no se dice "sin
// señales de crecida": se dice que falta la medición. El aviso hidrológico que todavía no rige va al
// final, con desde cuándo.
export function fraseCorta(rio, estado) {
  const { nivel, senales, t } = estado;
  const principal = senales[0];
  const n = rio.nombre;
  if (nivel === "sin_senales") {
    const prox = (estado.menciones ?? []).find((m) => m.clave === "hidro_proximo");
    const hoyTxt = estado.sinMedicion ? "sin medición reciente de ANA" : "sin señales de crecida ahora";
    return { texto: `${n}: ${hoyTxt}${prox ? `; aviso hidrológico ${prox.color} de SENAMHI ${prox.cuando}` : ""}.`, accion: null };
  }
  if (principal.clave === "ana" || principal.clave === "hidro") {
    const color = principal.color ?? { emergencia: "rojo", alerta: "naranja", atentos: "amarillo" }[nivel];
    // de una medición vieja (estadoZona `vieja`) se dice de cuándo es
    // la lectura que mandaron teléfonos con la app SIFEC lo dice (estadoZona: `telefonos`)
    const tel = principal.clave === "ana" && deTelefonos(principal);
    const quien = principal.clave === "ana"
      ? principal.vieja && principal.desde
        ? `${{ emergencia: "pasó su nivel de emergencia", alerta: "pasó su nivel de alerta", atentos: "estaba cerca de su nivel de alerta" }[nivel]} en su última medición de ANA (${horaPeru(principal.desde)})${tel ? `, ${DESDE_TELEFONOS}` : ""}`
        : `${{ emergencia: "pasó su nivel de emergencia", alerta: "pasó su nivel de alerta", atentos: "cerca de su nivel de alerta" }[nivel]} (${fuenteLectura(principal)})`
      : `aviso hidrológico ${color} de SENAMHI${principal.indeterminado ? " (no indica si es crecida o descenso)" : ""}`;
    return { texto: `${n}: ${quien}.`, accion: ACCION[nivel] };
  }
  // la lluvia: si es un aviso (pronóstico) no se dice que "llueve fuerte"; si se midió, sí
  const tranquilo = t && !t.bajo && t.estado === "normal";
  const que = principal.clave === "lluvia_medida"
    ? `${tranquilo ? "tranquilo, pero llovió" : "llovió"} fuerte en su cuenca`
    : `${tranquilo ? "tranquilo, pero hay" : "hay"} aviso de SENAMHI por lluvia fuerte sobre su cuenca`;
  return { texto: `${n}: ${que}.`, accion: ACCION.atentos };
}

// Título del nivel de la zona de un río (popup, lista de alertas): el de TITULO_NIVEL, salvo "sin
// señales" sin una medición de ANA que valga, que no es calma: "Sin medición reciente de ANA".
export function tituloZona(estado) {
  if (estado?.nivel === "sin_senales" && estado.sinMedicion) return "Sin medición reciente de ANA";
  return TITULO_NIVEL[estado?.nivel] ?? TITULO_NIVEL.sin_senales;
}

// Nota bajo el switch de la capa (todos los ríos vigilados que se cargaron: [{rio, estado}]).
export function notaZonas(rios) {
  const activos = rios.filter((r) => r.estado.nivel !== "sin_senales")
    .sort((a, b) => ORDEN.indexOf(b.estado.nivel) - ORDEN.indexOf(a.estado.nivel));
  // sin señales pero sin medición de ANA que valga: no se afirma que estén sin señales
  const sinMedir = rios.filter((r) => r.estado.nivel === "sin_senales" && r.estado.sinMedicion);
  if (!activos.length && sinMedir.length)
    return `${sinMedir.length === 1 ? `${sinMedir[0].rio.nombre} no tiene` : `${sinMedir.length} ríos vigilados no tienen`} medición reciente de ANA: no se puede decir si tiene${sinMedir.length === 1 ? "" : "n"} señales. Toca una zona para ver qué pasó antes.`;
  if (!activos.length) return "Ningún río vigilado tiene señales ahora. Toca una zona para ver qué pasó antes.";
  const { texto } = fraseCorta(activos[0].rio, activos[0].estado);
  const mas = activos.length - 1;
  return mas > 0 ? `${texto} Y ${mas} ${mas === 1 ? "río" : "ríos"} más con señales.` : texto;
}

// "’14" (año corto) de un incidente
export function anioCorto(i) {
  const m = String(i.fecha ?? i.fecha_texto ?? "").match(/(\d{4})/);
  return m ? `’${m[1].slice(2)}` : "";
}

// Distancia en metros entre dos puntos (haversine).
export function metrosEntre(lat1, lon1, lat2, lon2) {
  const rad = Math.PI / 180;
  const a =
    Math.sin(((lat2 - lat1) * rad) / 2) ** 2 +
    Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(((lon2 - lon1) * rad) / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.sqrt(a));
}

// Incidentes que se dibujan, del más nuevo al más viejo, juntos los que quedan a menos de `radioM`
// metros del más nuevo de un grupo (el grupo va en el punto de ese). layers/desbordes.js pasa el
// radio que mide un rombo en pantalla con el zoom de ese momento: con el mapa alejado se juntan más.
export function agruparIncidentes(incidentes = [], radioM = 10) {
  const grupos = [];
  const orden = (i) => i.fecha ?? `${(String(i.fecha_texto).match(/(\d{4})(?!.*\d{4})/) ?? [, "0000"])[1]}-12-31`;
  for (const i of [...incidentes].sort((a, b) => orden(b).localeCompare(orden(a)))) {
    if (i.lat == null || i.lon == null) continue;
    const g = grupos.find((x) => metrosEntre(x.lat, x.lon, i.lat, i.lon) < radioM);
    if (g) g.incidentes.push(i);
    else grupos.push({ lat: i.lat, lon: i.lon, incidentes: [i] });
  }
  return grupos;
}

// Metros de un punto a una zona (GeoJSON Polygon o MultiPolygon, o Feature con uno): 0 si cae
// dentro. Con una proyección plana local (alcanza para unos pocos km).
export function distanciaAZona(lat, lon, geojson) {
  const g = geojson?.type === "Feature" ? geojson.geometry : geojson;
  const poligonos = g?.type === "Polygon" ? [g.coordinates] : g?.type === "MultiPolygon" ? g.coordinates : [];
  if (!poligonos.length) return null;
  const kx = 111_320 * Math.cos((lat * Math.PI) / 180);
  const ky = 110_574;
  const xy = ([x, y]) => [(x - lon) * kx, (y - lat) * ky]; // el punto queda en (0, 0)
  let dentro = false;
  let min = Infinity;
  for (const pol of poligonos) {
    let enEste = false;
    for (const anillo of pol) {
      const pts = anillo.map(xy);
      for (let i = 0, j = pts.length - 1; i < pts.length; j = i++) {
        const [x1, y1] = pts[j];
        const [x2, y2] = pts[i];
        if (y1 > 0 !== y2 > 0 && 0 < ((x2 - x1) * (0 - y1)) / (y2 - y1) + x1) enEste = !enEste;
        const dx = x2 - x1;
        const dy = y2 - y1;
        const t = dx || dy ? Math.max(0, Math.min(1, -(x1 * dx + y1 * dy) / (dx * dx + dy * dy))) : 0;
        min = Math.min(min, Math.hypot(x1 + t * dx, y1 + t * dy));
      }
    }
    dentro ||= enEste;
  }
  return dentro ? 0 : min;
}

// "Pasó antes" del popup de la zona: desbordes y daños, y las crecidas medidas. Con la zona tocada
// (`geojson`), primero los más cercanos a ella, cada uno con su distancia en metros (`distM`; los
// que solo tienen el distrito van al final, sin distancia); sin zona, del más nuevo al más viejo.
// Devuelve los n primeros y cuántos quedan fuera (`mas`).
export const CERCA_M = 1000;
export function pasoAntes(incidentes = [], n = 4, geojson = null) {
  const porFecha = (a, b) => String(b.fecha ?? b.fecha_texto).localeCompare(String(a.fecha ?? a.fecha_texto));
  const crecidas = incidentes.filter((i) => i.tipo === "crecida").sort(porFecha);
  const distancia = (i) => (geojson && i.lat != null && i.lon != null ? distanciaAZona(i.lat, i.lon, geojson) : null);
  const clave = (i) => (i.distM == null ? Infinity : i.distM);
  const danos = incidentes
    .filter((i) => i.tipo !== "crecida")
    .map((i) => ({ ...i, distM: distancia(i) }))
    .sort((a, b) => clave(a) - clave(b) || porFecha(a, b));
  return { danos: danos.slice(0, n), mas: Math.max(0, danos.length - n), crecidas };
}

// ---------------------------------------------------------------------------
// Simulación (solo desarrollo: quien la llama decide si aplica, ver lib/simulacion.js)
// ---------------------------------------------------------------------------

// Estación de lluvia de la cuenca del Mashcón (lluvia_senamhi_actual) con su referencia real.
const GORE = { clave: "RIO GRANDE GORE@-7.09094,-78.52073", nombre: "RIO GRANDE GORE", umbral_1h: 5, umbral_6h: 15 };

// Aviso hidrológico vigente falso (crecida, de 6 horas) con los textos de los avisos reales.
function avisoFalso(rio, nivel, ahora) {
  const lugares = (rio.lugares_aviso ?? []).map((l) => l.nombre.toUpperCase());
  const lista = lugares.length > 1 ? `${lugares.slice(0, -1).join(", ")} y ${lugares[lugares.length - 1]}` : lugares[0] ?? "";
  return {
    ca: -nivel, numero: 0, titulo: "SIMULACIÓN", nivel, sentido: "crecida",
    inicio: new Date(ahora).toISOString(), fin: new Date(new Date(ahora).getTime() + 6 * 3_600_000).toISOString(),
    valor: 15, unidad: "m3/s", umbral_rojo: 18,
    areas: lista ? `Las potenciales áreas de afectación serían los centros poblados de ${lista}. (SIMULACIÓN)` : null,
    significado_rojo: "Se espera desborde del río. (SIMULACIÓN)",
    url: "#",
  };
}

// Aviso de SENAMHI por lluvias falso que toca la cuenca: en curso (24 h desde ahora) o desde las
// 00:00 de Lima de mañana (hasta las 23:59). Sirve para ver la línea "Cuenca: ..." y la luz del río.
function avisoLluviaFalso(nivel, ahora, enCurso) {
  const t = new Date(ahora).getTime();
  const inicio = enCurso ? new Date(t) : new Date(`${diaPeru(t + 86_400_000)}T00:00:00-05:00`);
  const fin = enCurso ? new Date(t + 86_400_000) : new Date(inicio.getTime() + 86_400_000 - 1000);
  return { id: -nivel, tipo: "meteorologico", numero: 0, mapa: null, nivel, titulo: "SIMULACIÓN", inicio: inicio.toISOString(), fin: fin.toISOString(), en_curso: enCurso, url: null };
}

// Aplica `param` ("mashcon:15.4", "mashcon:hidro2" a "hidro4", "mashcon:aviso2" a "aviso4",
// "mashcon:manana3" o "manana4", "mashcon:lluvia", "mashcon:calma"; varios separados por comas) al
// río: cambia el caudal de ANA, agrega un aviso hidrológico vigente falso (valor 15), un aviso de
// SENAMHI por lluvias falso sobre la cuenca (en curso, o desde mañana) o la estación RIO GRANDE GORE
// con 7,2 mm, o quita todas las señales de la cuenca (un día sin señales).
// Devuelve { rio, caudal, senal, activa }.
export function simular({ rio, caudal = null, senal = null }, param, ahora = new Date()) {
  let c = caudal;
  let s = senal;
  let activa = false;
  for (const parte of String(param ?? "").split(",")) {
    const [id, que = ""] = parte.trim().split(":");
    if (!rio || !id || id !== rio.id) continue;
    const base = { avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro: [], ...(s ?? { rio: rio.id }) };
    if (/^\d+(\.\d+)?$/.test(que)) {
      if (!c) continue; // sin fila de ANA no hay umbrales con qué comparar
      c = { ...c, valor: Number(que) };
    } else if (/^hidro[234]$/.test(que)) {
      s = { ...base, avisos_hidro: [avisoFalso(rio, Number(que.slice(5)), ahora), ...base.avisos_hidro] };
    } else if (/^aviso[234]$/.test(que)) {
      s = { ...base, avisos_lluvia: [avisoLluviaFalso(Number(que.slice(5)), ahora, true), ...base.avisos_lluvia] };
    } else if (/^manana[34]$/.test(que)) {
      s = { ...base, avisos_lluvia: [avisoLluviaFalso(Number(que.slice(6)), ahora, false), ...base.avisos_lluvia] };
    } else if (que === "calma") {
      s = { ...base, avisos_lluvia: [], lluvia_cuenca: [], avisos_hidro: [] }; // un día sin señales
    } else if (que === "lluvia") {
      const gore = { ...GORE, pp_1h: 7.2, pp_6h: 7.2, medido_en: new Date(ahora).toISOString() };
      s = { ...base, lluvia_cuenca: [gore, ...base.lluvia_cuenca.filter((e) => e.clave !== GORE.clave)] };
    } else continue;
    activa = true;
  }
  return { rio, caudal: c, senal: s, activa };
}
