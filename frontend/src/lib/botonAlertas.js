// El botón del pie de la hoja "Tu zona ahora" que lleva a la página Alertas (components/StatusPanel.jsx):
// qué dice y si se puede tocar. Módulo puro (node --test).
// El número del botón es el de todo el país (p.cuantasTotal). "No hay alertas ahora" solo se dice si
// SIFEC pudo revisar sus fuentes: los ríos de ANA y la lluvia medida (lib/vacioAlertas.js
// revisionAlertas, la misma regla que la lista vacía de la página Alertas) y los avisos de SENAMHI
// (lib/salud.js lectorFalla), con datos al día y con conexión. Con ANA sin enviar datos, "No hay
// alertas ahora" era un falso "todo tranquilo": ahí dice que no todo se pudo revisar, en gris.
//   p      lo que devuelve hooks/usePanorama.js
//   ahora  milisegundos (pruebas)
//   -> { texto, estado: "error"|"cargando"|"ver"|"duda"|"ninguna", activo }
import { lectorFalla } from "./salud.js";
import { revisionAlertas } from "./vacioAlertas.js";

export const TEXTO_SIN_REVISAR = "Sin alertas registradas, pero no todo se pudo revisar";

export function botonAlertas(p, { ahora = Date.now() } = {}) {
  const cargadas = p?.alertas != null;
  if (!cargadas && (Boolean(p?.errores?.alertas) || /^No se pudo/.test(p?.local ?? "")))
    return { texto: "No se pudo consultar las alertas", estado: "error", activo: false };
  if (!cargadas) return { texto: "Consultando las alertas…", estado: "cargando", activo: false };
  const total = p?.cuantasTotal ?? 0;
  if (total > 0) return { texto: `Ver alertas (${total})`, estado: "ver", activo: true };
  const r = revisionAlertas(p, { zona: "pais", ahora });
  const estados = [r.rios.estado, r.lluvia.estado];
  // todavía no se sabe si se revisó todo: no se afirma nada
  if (estados.includes("cargando")) return { texto: "Consultando las alertas…", estado: "cargando", activo: false };
  const dudoso =
    estados.includes("sin_revisar") || lectorFalla(p?.salud, "avisos") || Boolean(p?.desactualizado) || Boolean(p?.sinConexion);
  return dudoso
    ? { texto: TEXTO_SIN_REVISAR, estado: "duda", activo: false }
    : { texto: "No hay alertas ahora", estado: "ninguna", activo: false };
}
