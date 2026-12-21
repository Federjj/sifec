// El marco de cada página según su ruta (el título h1, a dónde vuelve el botón de atrás y si lleva el
// aviso legal al pie), para lo que se ve mientras baja el código de una página que todavía no se abrió
// (Suspense de App.jsx) o si no se pudo abrir: el encabezado, el título de la pestaña y el foco ya son
// los de la página, en vez de pasar de "Cargando" al título real. Tiene que coincidir con lo que cada
// página le pasa a PanelPagina. Módulo puro (node --test).
import { tituloHistorico, validarParametros } from "./historico.js";

const FIJOS = {
  "/alertas": "Alertas y avisos",
  "/comunidad": "Comunidad",
  "/comunidad/nuevo": "Reportar incidente",
  "/app": "SIFEC en tu celular",
};

const limpia = (pathname) => String(pathname ?? "/").replace(/\/+$/, "") || "/";

// `search`: la parte "?tipo=rio&id=..." (el histórico la usa en su título); `depto`: la zona de la
// persona (el chat se llama "Chat de Cajamarca").
export function tituloRuta(pathname, { search = "", depto = "" } = {}) {
  const ruta = limpia(pathname);
  if (FIJOS[ruta]) return FIJOS[ruta];
  if (/^\/comunidad\/[^/]+$/.test(ruta)) return "Reporte";
  if (ruta === "/chat") return depto ? `Chat de ${depto}` : "Chat";
  if (ruta === "/cuenta" || ruta.startsWith("/cuenta/")) return "Cuenta";
  if (ruta === "/historico") return tituloHistorico(validarParametros(search));
  return "SIFEC";
}

// { titulo, volver, disclaimer } para PanelPagina: el reporte y el formulario vuelven a /comunidad;
// Alertas, Comunidad y Chat llevan el aviso legal (lib/comunidad.js DISCLAIMER).
export function marcoRuta(pathname, opciones = {}) {
  const ruta = limpia(pathname);
  return {
    titulo: tituloRuta(ruta, opciones),
    volver: /^\/comunidad\/[^/]+$/.test(ruta) ? "/comunidad" : "/",
    disclaimer: /^\/(alertas|comunidad|chat)(\/|$)/.test(ruta),
  };
}
