// Geometría mínima en grados (lon, lat), sin Leaflet: distancia entre dos puntos y si un punto
// cae dentro de un polígono GeoJSON. Módulo puro (lo prueban los tests con node --test).

const RADIO_TIERRA_KM = 6371.0088;
const rad = (g) => (g * Math.PI) / 180;

// Distancia sobre la esfera en km.
export function haversineKm(lat1, lon1, lat2, lon2) {
  const dLat = rad(lat2 - lat1);
  const dLon = rad(lon2 - lon1);
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(rad(lat1)) * Math.cos(rad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * RADIO_TIERRA_KM * Math.asin(Math.min(1, Math.sqrt(a)));
}

// Par-impar sobre un anillo [[lon, lat], ...] (cerrado o no).
export function dentroDeAnillo(lon, lat, anillo) {
  let dentro = false;
  for (let i = 0, j = anillo.length - 1; i < anillo.length; j = i++) {
    const [xi, yi] = anillo[i];
    const [xj, yj] = anillo[j];
    if (yi > lat !== yj > lat && lon < ((xj - xi) * (lat - yi)) / (yj - yi) + xi) dentro = !dentro;
  }
  return dentro;
}

// Polygon o MultiPolygon (o un Feature con uno de ellos), con huecos: dentro de un polígono es
// dentro de su borde y fuera de sus huecos (par-impar sobre todos sus anillos).
export function dentroDe(lon, lat, geojson) {
  const g = geojson?.type === "Feature" ? geojson.geometry : geojson;
  if (!g) return false;
  const poligonos = g.type === "MultiPolygon" ? g.coordinates : g.type === "Polygon" ? [g.coordinates] : [];
  return poligonos.some((anillos) => anillos.reduce((d, anillo) => (dentroDeAnillo(lon, lat, anillo) ? !d : d), false));
}

// Caja [oeste, sur, este, norte] de un anillo.
export function cajaDeAnillo(anillo) {
  let o = Infinity, s = Infinity, e = -Infinity, n = -Infinity;
  for (const [x, y] of anillo) {
    if (x < o) o = x;
    if (x > e) e = x;
    if (y < s) s = y;
    if (y > n) n = y;
  }
  return [o, s, e, n];
}

// Área aproximada en km² de polígonos GeoJSON (la lista de coordenadas de un MultiPolygon: anillos [[lon, lat],
// ...], el primero el borde y los demás huecos): proyección plana alrededor de la latitud media de cada anillo, de
// sobra para pedazos de pocos km (map/layers/zonasRio.js: los pedazos de una zona partida por tono).
export function areaKm2(poligonos) {
  let total = 0;
  for (const anillos of poligonos ?? []) (anillos ?? []).forEach((anillo, i) => (total += (i === 0 ? 1 : -1) * areaAnillo(anillo)));
  return Math.max(0, total);
}
function areaAnillo(anillo) {
  if (!anillo?.length) return 0;
  const kx = 111.32 * Math.cos(rad(anillo.reduce((s, [, y]) => s + y, 0) / anillo.length));
  const ky = 110.574;
  let doble = 0;
  for (let i = 0, j = anillo.length - 1; i < anillo.length; j = i++) doble += anillo[j][0] * kx * anillo[i][1] * ky - anillo[i][0] * kx * anillo[j][1] * ky;
  return Math.abs(doble) / 2;
}

// Metros de un punto (lat, lon) al tramo más cercano de unas líneas [[[lon, lat], ...], ...] (las
// partes de una MultiLineString o los anillos de un polígono): proyección plana local, que alcanza
// para unos pocos km; con el punto a más de ~50 km se mide a los vértices sobre la esfera (la
// proyección se deforma, pero ya es "lejos"). null sin líneas. La usan lib/zonaAhora.js
// (metrosAlCauce: distancia al río) y lib/cauces.js (estaciones de ANA junto al trazo).
export function metrosALineas(lat, lon, lineas) {
  const partes = (lineas ?? []).filter((l) => Array.isArray(l) && l.length);
  if (!partes.length) return null;
  const kx = 111_320 * Math.cos(rad(lat));
  const ky = 110_574;
  let min = Infinity;
  for (const linea of partes) {
    for (let i = 0; i < linea.length; i++) {
      const x2 = (linea[i][0] - lon) * kx;
      const y2 = (linea[i][1] - lat) * ky;
      if (i === 0) {
        min = Math.min(min, Math.hypot(x2, y2));
        continue;
      }
      const x1 = (linea[i - 1][0] - lon) * kx;
      const y1 = (linea[i - 1][1] - lat) * ky;
      const dx = x2 - x1;
      const dy = y2 - y1;
      const t = dx || dy ? Math.max(0, Math.min(1, -(x1 * dx + y1 * dy) / (dx * dx + dy * dy))) : 0;
      min = Math.min(min, Math.hypot(x1 + t * dx, y1 + t * dy));
    }
  }
  if (min > 50_000) {
    min = Infinity;
    for (const linea of partes) for (const [x, y] of linea) min = Math.min(min, haversineKm(lat, lon, y, x) * 1000);
  }
  return Number.isFinite(min) ? min : null;
}
