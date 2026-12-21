import { clsx } from "clsx";
import { extendTailwindMerge } from "tailwind-merge";

// tailwind-merge no conoce las utilidades propias de tailwind.config.js: tomaba shadow-flota y
// shadow-panel por colores de sombra (cn("shadow-flota", "shadow-none") dejaba las dos y ganaba la
// del CSS, no la última) y no sabía que duration-rapida y duration-base son duraciones (no le
// ganaban a duration-300 ni al revés). Aquí se le enseñan: la última de cada grupo gana.
const twMerge = extendTailwindMerge({
  extend: {
    classGroups: {
      shadow: [{ shadow: ["flota", "panel"] }],
      duration: [{ duration: ["rapida", "base"] }],
    },
  },
});

export function cn(...inputs) {
  return twMerge(clsx(inputs));
}
