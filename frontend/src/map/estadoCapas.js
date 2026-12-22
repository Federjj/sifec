// Estado de carga de las capas del mapa, resumido para la página (módulo puro: estadoCapas.test.js).
//
// MapView avisa por capa (onEstado):
//   cargando   primera carga en vuelo (con la opción de ahora todavía no hay nada dibujado)
//   listo      dibujada con lo último que llegó
//   error      fallaron la carga y sus 3 reintentos y no hay nada dibujado
//   atrasada   fallaron el refresco y sus reintentos: queda a la vista lo de la carga anterior
// Antes, el fallo solo se leía dentro del panel de capas (que arranca cerrado): en el mapa la capa
// simplemente no estaba y se entendía "no hay avisos". Con esto Mapa.jsx marca el botón de capas,
// avisa sobre el mapa por las que arrancan encendidas y muestra la barra fina de carga.

// Qué es cada capa, para el aviso ("No se pudieron cargar los avisos de lluvia de SENAMHI.").
export const QUE_CAPA = {
  avisos: { que: "los avisos de lluvia de SENAMHI", plural: true },
  avisosClima: { que: "los avisos de temperatura y viento", plural: true },
  pronostico: { que: "el pronóstico por localidad", plural: false },
  nowcast: { que: "el nowcasting de SENAMHI", plural: false },
  zona: { que: "las zonas que un río podría afectar", plural: true },
  huaycos: { que: "el aviso de posibles huaicos", plural: false },
  lluviaAhora: { que: "la lluvia de la última hora", plural: false },
  lluviaObservada: { que: "la lluvia de ayer y de la semana", plural: false },
  satelite: { que: "la lluvia por satélite", plural: false },
  anom: { que: "la lluvia del mes", plural: false },
  rio: { que: "los ríos", plural: true },
  hidroSenamhi: { que: "las estaciones de río de SENAMHI", plural: true },
  desbordes: { que: "los desbordes pasados", plural: true },
  est: { que: "las estaciones de SENAMHI", plural: true },
  fen: { que: "los eventos El Niño pasados", plural: true },
  inc: { que: "los reportes ciudadanos", plural: true },
  acudir: { que: "los lugares a dónde acudir", plural: true },
};

const CON_ERROR = new Set(["error", "atrasada"]);
export const conError = (estado) => CON_ERROR.has(estado);

// "No se pudieron cargar los avisos de lluvia de SENAMHI." / "No se pudo actualizar el pronóstico por
// localidad: lo que ves puede estar atrasado." / "No se pudo cargar la capa «X»."
export function textoFalloCapa(layer, estado = "error") {
  const atrasada = estado === "atrasada";
  const verbo = atrasada ? "actualizar" : "cargar";
  const q = QUE_CAPA[layer?.id];
  const frase = q
    ? `No se ${q.plural ? "pudieron" : "pudo"} ${verbo} ${q.que}`
    : `No se pudo ${verbo} la capa «${layer?.label ?? "del mapa"}»`;
  return atrasada ? `${frase}: lo que ves puede estar atrasado.` : `${frase}.`;
}

// Nombre accesible del botón de capas: "Capas del mapa" o "Capas del mapa (1 con error)".
export function etiquetaBotonCapas(nError = 0) {
  return nError > 0 ? `Capas del mapa (${nError} con error)` : "Capas del mapa";
}

// Resumen de las capas encendidas (`visible`: { id: bool }; `estados`: { id: estado }):
//   conError   ids encendidas con error o atrasadas
//   cargando   cuántas encendidas están en su primera carga
//   progreso   0..1: la parte de las encendidas que ya no está en su primera carga (la barra)
//   avisos     [{ id, estado, texto }] de las que arrancan encendidas (defaultVisible) y fallaron,
//              menos las que la persona cerró (`cerrados`: { id: estado con el que lo cerró })
export function resumenCapas(layers = [], visible = {}, estados = {}, cerrados = {}) {
  const encendidas = layers.filter((l) => visible[l.id]);
  const conErr = encendidas.filter((l) => conError(estados[l.id]));
  const cargando = encendidas.filter((l) => estados[l.id] === "cargando").length;
  const avisos = conErr
    .filter((l) => l.defaultVisible && cerrados[l.id] !== estados[l.id])
    .map((l) => ({ id: l.id, estado: estados[l.id], texto: textoFalloCapa(l, estados[l.id]) }));
  return {
    conError: conErr.map((l) => l.id),
    cargando,
    progreso: encendidas.length ? (encendidas.length - cargando) / encendidas.length : 1,
    avisos,
  };
}
