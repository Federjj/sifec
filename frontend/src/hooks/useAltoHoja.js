import { useEffect } from "react";

// Publica cuánto tapa la hoja inferior (components/HojaZona.jsx recogida, o la bienvenida del GPS) en
// <html style="--hoja-alto"> para que, en el celular, la atribución de Leaflet suba y no quede tapada
// (estilos/mapa.css: .leaflet-bottom). Se mide con ResizeObserver: una vez por cambio de altura, no por
// cuadro. Desde lg "Tu zona" es una columna al lado del mapa y la variable no se usa.
export function useAltoHoja(ref) {
  useEffect(() => {
    const el = ref.current;
    if (!el || typeof ResizeObserver === "undefined") return undefined;
    const raiz = document.documentElement;
    const medir = () => raiz.style.setProperty("--hoja-alto", `${Math.round(el.getBoundingClientRect().height) + 8}px`);
    medir();
    const ro = new ResizeObserver(medir);
    ro.observe(el);
    return () => {
      ro.disconnect();
      raiz.style.removeProperty("--hoja-alto");
    };
  }, [ref]);
}
