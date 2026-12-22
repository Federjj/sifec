import { clsx } from "clsx";
import { extendTailwindMerge } from "tailwind-merge";

// tailwind-merge no conoce las utilidades propias de tailwind.config.js: tomaba shadow-flota,
// shadow-panel y shadow-chica por colores de sombra (cn("shadow-flota", "shadow-none") dejaba las dos
// y ganaba la del CSS, no la última) y no sabía que duration-rapida y duration-base son duraciones.
// Aquí se le enseñan: la última de cada grupo gana.
const twMerge = extendTailwindMerge({
  extend: {
    classGroups: {
      shadow: [{ shadow: ["chica", "flota", "panel"] }],
      duration: [{ duration: ["rapida", "base"] }],
    },
  },
});

export function cn(...inputs) {
  return twMerge(clsx(inputs));
}
