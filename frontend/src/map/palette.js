// Los colores de SIFEC, en un solo lugar. De aquí los leen el mapa, los gráficos, lib/zonaAhora.js
// (TONOS), tailwind.config.js (nivel-*, tinta-*, agua) e index.css (.tz-*, con theme()). Módulo puro.
//
// Regla: el color dice nivel de peligro (verde, amarillo, naranja, rojo) o agua (azules). Todo lo
// demás va en grises, y el azul marino de la marca queda para lo que se puede tocar. La única
// excepción es el marrón de "llovió menos de lo normal" (SECO_HEX).

// Nivel: el relleno (discos, franjas, barras y áreas), su tinta (la palabra o el ícono sobre fondo
// claro, contraste >= 4,8:1 también sobre su propio tinte) y lo que va escrito encima del relleno.
export const NIVEL_HEX = { normal: "#22A565", aviso: "#E8B10A", alerta: "#EC7A1C", emergencia: "#D4211F", sin_dato: "#A1A1AA" };
export const TINTA_HEX = { normal: "#157347", aviso: "#8A5A00", alerta: "#B4470B", emergencia: "#B01816", sin_dato: "#5F6068" };
// sobre los rellenos claros el blanco no llega a 3,2:1; el casi negro da 5,6:1 o más. En el rojo, al revés
export const SOBRE_HEX = { normal: "#171717", aviso: "#171717", alerta: "#171717", emergencia: "#FFFFFF", sin_dato: "#171717" };

// Agua: el río y la lluvia. `tinta` para nombres de ríos y texto; `sd`, un río sin lectura de hoy.
export const AGUA_HEX = { base: "#2878B5", tinta: "#1B4F7A", suave: "#D6E6F2", afluente: "#7FA9C9", sd: "#8A97A8" };
// Intensidad de la lluvia (AEMET), de menos a más. Termina en magenta y no en rojo: el rojo es emergencia.
export const LLUVIA_HEX = {
  "sin lluvia": "#B4B4BB",
  ligera: "#9CC9E8",
  moderada: "#4A97CF",
  fuerte: "#1F5FA8",
  "muy fuerte": "#5B3A9B",
  torrencial: "#8E1A5E",
};
// Lluvia frente a lo normal (capa de anomalías y eventos El Niño pasados; lib/lenguaje.js
// CLASES_ANOMALIA): tierra donde llovió menos, gris cerca de lo normal y LLUVIA_HEX donde llovió más.
// Los marrones van apagados para no confundirse con el amarillo de un aviso.
export const SECO_HEX = { fuerte: "#7A5534", medio: "#B08A5E", leve: "#D9C4A3" };
export const CERCA_NORMAL_HEX = "#D4D4D4";

// Estados de un río en el mapa (lib/lenguaje.js textoRio). "atento" es criterio de SIFEC.
export const RIO_HEX = {
  normal: NIVEL_HEX.normal,
  atento: NIVEL_HEX.aviso,
  alerta: NIVEL_HEX.alerta,
  emergencia: NIVEL_HEX.emergencia,
  sd: NIVEL_HEX.sin_dato,
};
// Estado del Sistema de Alerta ENFEN: alerta en naranja, vigilancia en amarillo, sin alerta en verde.
export const ENFEN_HEX = { Alerta: NIVEL_HEX.alerta, Vigilancia: NIVEL_HEX.aviso, "Sin alerta": NIVEL_HEX.normal };
export const ESTACION_HEX = { M: LLUVIA_HEX.moderada, H: AGUA_HEX.tinta };
export const SIN_DATO_HEX = NIVEL_HEX.sin_dato;

// Avisos de SENAMHI por nivel (2 amarillo, 3 naranja, 4 rojo): el área, su borde y su insignia.
export const AVISO_ARO = { 2: NIVEL_HEX.aviso, 3: NIVEL_HEX.alerta, 4: NIVEL_HEX.emergencia };
export const AVISO_TINTA = { 2: TINTA_HEX.aviso, 3: TINTA_HEX.alerta, 4: TINTA_HEX.emergencia };
// Pronóstico por localidad y nowcasting: nunca amarillo, naranja ni rojo (esos son de los avisos).
// aro_posible: el aro punteado gris de "tendencia a" (estilos/mapa.css .mk-loc.posible lo repite: el CSS
// no lee la paleta; y la muestra de components/LayersPanel.jsx).
export const PRONOSTICO_HEX = {
  lluvia: AGUA_HEX.base,
  posible: "#9CC9E8",
  tormenta: "#4B3F9E",
  nieve: "#3E8FA8",
  seco: "#C4C4CA",
  aro_posible: "#8E99A8",
};
export const NOWCAST_HEX = { 1: LLUVIA_HEX.moderada, 2: LLUVIA_HEX.fuerte, 3: LLUVIA_HEX["muy fuerte"] };

// Zonas que un río podría afectar (lib/zonaRio.js; el tono lo elige lib/cauces.js tonoZona): relleno y
// trazo por nivel de la zona. Sin señales, azul de agua: sigue siendo una zona que podría inundarse (un gris
// no se leía como peligro), y solo cuando una medición de ANA dice que el río está tranquilo. Sin saber cómo
// está el río (sin estación de medición, sin medición reciente de ANA o sin su nivel de alerta, y sin aviso
// hidrológico), `sin_dato`: el gris azulado del río sin estación de la capa de ríos (AGUA_HEX.sd, el de
// CAUCE_HEX.sd) con el trazo en la tinta de "sin dato"; el azul ahí se leería "hoy sin señales de crecida".
export const ZONA_HEX = {
  emergencia: NIVEL_HEX.emergencia,
  alerta: NIVEL_HEX.alerta,
  atentos: NIVEL_HEX.aviso,
  sin_senales: AGUA_HEX.base,
  sin_dato: AGUA_HEX.sd,
};
export const ZONA_OSCURO = {
  emergencia: TINTA_HEX.emergencia,
  alerta: TINTA_HEX.alerta,
  atentos: TINTA_HEX.aviso,
  sin_senales: AGUA_HEX.tinta,
  sin_dato: TINTA_HEX.sin_dato,
};
// Cauce de un río resaltado: azul de agua si está tranquilo (un río verde se confunde con un parque);
// si no, el color de su estación. Sin dato, gris azulado.
export const CAUCE_HEX = {
  normal: AGUA_HEX.base,
  atento: NIVEL_HEX.aviso,
  alerta: NIVEL_HEX.alerta,
  emergencia: NIVEL_HEX.emergencia,
  sd: AGUA_HEX.sd,
};

// Lo pasado (desbordes documentados) y lo que solo ubica: grafito, nunca un color de nivel.
export const PASADO_HEX = "#52525B";
