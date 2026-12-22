import L from "leaflet";
import { LLUVIA_HEX } from "./palette.js";

// Servicios de mapas de SENAMHI (GeoServer de IDESEP). Se piden directo desde el navegador
// como imágenes WMS; si el servidor no responde (es intermitente), la capa avisa.
export const GEOSERVER = "https://idesep.senamhi.gob.pe/geoserver";

// Leyenda literal que piden los términos de uso de SENAMHI en todo soporte (estaban en la página
// "terminos-condiciones" del sitio anterior; el observatorio, desde diciembre de 2026, no tiene una
// página equivalente conocida). El panel de capas la muestra entera; en la barra del mapa va la
// versión corta. Los enlaces a las páginas de SENAMHI: map/enlacesSenamhi.js.
export const ATRIBUCION_SENAMHI =
  "Información recopilada y trabajada por el Servicio Nacional de Meteorología e Hidrología del Perú. " +
  "El uso que se le da a esta información es de mi (nuestra) entera responsabilidad.";
export const FUENTE_SENAMHI = "Datos: SENAMHI";

const sld = (capa, estilos) =>
  '<StyledLayerDescriptor version="1.0.0" xmlns="http://www.opengis.net/sld" xmlns:ogc="http://www.opengis.net/ogc">' +
  `<NamedLayer><Name>${capa}</Name><UserStyle>${estilos}</UserStyle></NamedLayer></StyledLayerDescriptor>`;

// Las cuatro clases de lluvia en mm, de menos a más: los azules de la paleta y el violeta de lo muy
// fuerte (nunca rojo: el rojo es emergencia). La leyenda de layers/lluviaObservada.js usa las mismas.
export const CLASES_LLUVIA_MM = [LLUVIA_HEX.ligera, LLUVIA_HEX.moderada, LLUVIA_HEX.fuerte, LLUVIA_HEX["muy fuerte"]];

// Estilo propio (SLD) para una capa ráster de lluvia en mm: transparente bajo el primer corte (el
// estilo oficial pinta de blanco opaco lo casi seco) y, desde ahí, CLASES_LLUVIA_MM.
export function sldLluvia(capa, cortes) {
  const [c1, c2, c3, c4] = cortes;
  const [ligera, moderada, fuerte, muyFuerte] = CLASES_LLUVIA_MM;
  const e = (color, q, op) => `<ColorMapEntry color="${color}" quantity="${q}" opacity="${op}"/>`;
  return sld(
    capa,
    '<FeatureTypeStyle><Rule><RasterSymbolizer><ColorMap type="intervals">' +
      e("#000000", c1, 0) + e(ligera, c2, 0.6) + e(moderada, c3, 0.65) + e(fuerte, c4, 0.7) + e(muyFuerte, 100000, 0.75) +
      "</ColorMap></RasterSymbolizer></Rule></FeatureTypeStyle>"
  );
}

// Estilo propio para una capa de polígonos con un campo de nivel: relleno suave y borde del mismo color
// (sin borde, un polígono chico no se ve con el mapa alejado), de `trazo` px (1 si no se dice).
// `niveles`, de menor a mayor: [{ valor, color, relleno }] (valor: lo que trae el campo, p. ej.
// "Nivel 2"; relleno: la opacidad). Un FeatureTypeStyle por nivel: GeoServer los pinta en orden, así el
// más alto queda encima.
export function sldNiveles(capa, campo, niveles, { trazo = 1 } = {}) {
  const estilo = ({ valor, color, relleno }) =>
    "<FeatureTypeStyle><Rule><ogc:Filter><ogc:PropertyIsEqualTo>" +
    `<ogc:PropertyName>${campo}</ogc:PropertyName><ogc:Literal>${valor}</ogc:Literal>` +
    "</ogc:PropertyIsEqualTo></ogc:Filter><PolygonSymbolizer>" +
    `<Fill><CssParameter name="fill">${color}</CssParameter><CssParameter name="fill-opacity">${relleno}</CssParameter></Fill>` +
    `<Stroke><CssParameter name="stroke">${color}</CssParameter><CssParameter name="stroke-width">${trazo}</CssParameter></Stroke>` +
    "</PolygonSymbolizer></Rule></FeatureTypeStyle>";
  return sld(capa, niveles.map(estilo).join(""));
}

// Capa WMS de SENAMHI. Tras cada tanda de imágenes (al mover o acercar el mapa), `avisar`
// recibe el aviso de error si alguna falló, o `nota` si todas cargaron.
export function wmsSenamhi(espacio, capa, extra, { avisar, nota } = {}) {
  const t = L.tileLayer.wms(`${GEOSERVER}/${espacio}/wms`, {
    layers: capa,
    styles: "",
    format: "image/png",
    transparent: true,
    zIndex: 5,
    attribution: FUENTE_SENAMHI,
    ...extra,
  });
  let errores = 0;
  t.on("loading", () => {
    errores = 0;
  });
  t.on("tileerror", () => {
    errores++;
  });
  t.on("load", () =>
    avisar?.(errores ? "El servidor de mapas de SENAMHI no responde ahora; la capa puede verse incompleta." : nota)
  );
  return t;
}
