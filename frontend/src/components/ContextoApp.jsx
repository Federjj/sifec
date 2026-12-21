import { createContext, useContext } from "react";

// Lo que las páginas (Alertas, Comunidad, Chat, Cuenta, Histórico) necesitan del estado que vive
// en App: la zona de la persona, su posición, el panorama de alertas, los ríos vigilados y las
// acciones que mueven el mapa (que sigue vivo detrás de la página).
//   depto, porGps, userPos ([lat, lon] de la última lectura del GPS o null), city, ciudad,
//   origen ([lat, lon] desde donde se mide lo cercano: el GPS solo con porGps, si no el centro de
//   la ciudad elegida; lib/zonaAhora.js origenZona), pickCity(nombre), geolocate()
//   p (usePanorama), rios (useRiosVigilados: [] mientras carga, no null; rios.cargando, rios.error,
//   rios.datos y rios.reintentar dicen si un [] es "consultando", "no se pudo" o "no hay"), pron
//   zona (useZonaAhora: el estado de "Tu zona ahora" ya calculado, con titular, chips, notas,
//   medidor y fuentes; zona.cargando, zona.error (null; "zona" si no se pudo calcular; si no, la
//   consulta que falló: "alertas", "rios_vigilados"...) y zona.reintentar(), que devuelve una promesa)
//   irAlMapa({ lat, lon, zoom })   centra el mapa ahí y vuelve a /
//   verRioEnMapa(rio)              prende el río y su zona, lo encuadra y vuelve a /
export const ContextoApp = createContext(null);

export function useApp() {
  const v = useContext(ContextoApp);
  if (!v) throw new Error("useApp necesita ContextoApp.Provider (App)");
  return v;
}
