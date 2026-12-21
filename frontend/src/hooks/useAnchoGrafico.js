import { useEffect, useLayoutEffect, useRef, useState } from "react";

// en el navegador se mide antes de pintar (useLayoutEffect); fuera de él (pruebas, render en el
// servidor) no hay qué medir y basta useEffect, que no avisa
const useEfectoMedida = typeof window === "undefined" ? useEffect : useLayoutEffect;

// Ancho real en píxeles de la caja de un gráfico SVG, para usarlo como ancho del viewBox: así una
// unidad del SVG es un píxel y las etiquetas miden lo que dicen (11 px) en el celular y en la PC.
// Con un viewBox fijo de 640 dibujado en 311 px, una letra de 11 bajaba a 5 px.
// Devuelve [ref, ancho]: `ref` va en el contenedor (un div de ancho completo, sin relleno); `ancho`
// es la medida de ese div, nunca menos de `minimo`. La primera medida se toma antes del primer
// cuadro (sin un parpadeo con el ancho `inicial`); después la sigue un ResizeObserver (girar el
// celular, abrir la barra lateral). `inicial` queda solo si no hay cómo medir.
export function useAnchoGrafico({ inicial = 640, minimo = 280 } = {}) {
  const ref = useRef(null);
  const [ancho, setAncho] = useState(inicial);
  useEfectoMedida(() => {
    const el = ref.current;
    if (!el) return undefined;
    const medir = (w) => {
      const r = Math.round(w);
      if (r > 0) setAncho(Math.max(minimo, r));
    };
    medir(el.getBoundingClientRect().width);
    if (typeof ResizeObserver === "undefined") return undefined;
    const ro = new ResizeObserver(([e]) => medir(e.contentRect.width));
    ro.observe(el);
    return () => ro.disconnect();
  }, [minimo]);
  return [ref, ancho];
}

export default useAnchoGrafico;
