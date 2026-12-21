// Clase de la luz que va debajo del halo de un río (layers/rios.js, .rio-luz en index.css). Módulo
// puro: luzRio.test.js.
//
// La luz toma el color del nivel de la zona del río (lib/zonaRio.js estadoZona: atentos, alerta,
// emergencia; sin señales no hay luz). Solo late mientras el río tiene un aviso vigente (un aviso
// hidrológico de SENAMHI o un aviso de lluvia sobre su cuenca): eso es lo "vivo". Con señales que no
// son avisos (lluvia ya medida, el río cerca de su nivel de alerta según ANA) queda quieta, del mismo
// color, con la clase `sin-aviso` (index.css la deja fija en 0,55).
const AVISOS = new Set(["hidro", "aviso_lluvia"]);

export const conAvisoVigente = (senales) => (senales ?? []).some((s) => AVISOS.has(s?.clave));

// "rio-luz n-alerta" (+ " sin-aviso") (+ " " + extra), o null si la zona no tiene señales.
export function claseLuz(nivel, senales, extra = "") {
  if (!nivel || nivel === "sin_senales") return null;
  return ["rio-luz", `n-${nivel}`, conAvisoVigente(senales) ? null : "sin-aviso", extra || null].filter(Boolean).join(" ");
}
