import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { ChevronUp } from "lucide-react";
import { ResumenZona } from "@/components/TuZona";
import { cn } from "@/lib/utils";
import { useAltoHoja } from "@/hooks/useAltoHoja";

// "Tu zona" en el celular y la tablet: una hoja que siempre asoma con lo que hay que leer (el nivel, la
// frase que lo explica y, en alerta o emergencia, qué hacer y a quién llamar) y que se abre arrastrándola
// o tocándola. Antes estaba detrás de un botón "Alertas": quien abría la app no veía su nivel.
//   zona      lo que devuelve hooks/useZonaAhora.js
//   abierta   si muestra todo; onCambiar(abierta)
//   children  el contenido (components/PanelZona.jsx con enHoja)
// Solo se mueve con transform (estilos/zona.css .hoja); --pico es el alto medido de la cabecera, así la
// hoja asoma justo hasta el final de la frase. Cerrada, el contenido queda inerte: el teclado y el lector
// de pantalla no entran a lo que no se ve.
const PICO_INICIAL = 136;
const TOQUE_PX = 6; // menos que esto es un toque, no un arrastre
const UMBRAL_PX = 48; // cuánto hay que arrastrar para abrir o cerrar

export default function HojaZona({ zona, abierta, onCambiar, children }) {
  const hojaRef = useRef(null);
  const cabezaRef = useRef(null);
  const espacioRef = useRef(null);
  const cuerpoRef = useRef(null);
  const [pico, setPico] = useState(PICO_INICIAL);
  useAltoHoja(espacioRef);

  useLayoutEffect(() => {
    const el = cabezaRef.current;
    if (!el || typeof ResizeObserver === "undefined") return undefined;
    const medir = () => setPico(Math.ceil(el.getBoundingClientRect().height));
    medir();
    const ro = new ResizeObserver(medir);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  // al cerrarse, la próxima vez empieza desde arriba
  useEffect(() => {
    if (!abierta) cuerpoRef.current?.scrollTo?.({ top: 0 });
  }, [abierta]);
  useEffect(() => {
    if (!abierta) return undefined;
    const alTeclear = (e) => e.key === "Escape" && !e.defaultPrevented && onCambiar(false);
    document.addEventListener("keydown", alTeclear);
    return () => document.removeEventListener("keydown", alTeclear);
  }, [abierta, onCambiar]);

  // arrastre de la cabecera: la hoja sigue al dedo y al soltar va al lado hacia el que iba. El
  // movimiento y la soltada se escuchan en la ventana desde que baja el dedo: uno rápido sale de la
  // cabecera antes de pasar el umbral del toque (y capturar el puntero al bajar le quitaría el click
  // al botón de la cabecera y a los teléfonos).
  const arrastre = useRef(null);
  const suelto = useRef(false); // un arrastre termina en un click que no es un toque
  const recorrido = () => Math.max(0, (hojaRef.current?.offsetHeight ?? 0) - pico);
  useEffect(() => () => arrastre.current?.quitar(), []);
  const alBajar = (e) => {
    if ((e.button != null && e.button !== 0) || arrastre.current) return;
    const a = { y0: e.clientY, dy: 0, id: e.pointerId, moviendo: false };
    const mover = (ev) => {
      if (ev.pointerId !== a.id || !hojaRef.current) return;
      a.dy = ev.clientY - a.y0;
      if (!a.moviendo) {
        if (Math.abs(a.dy) < TOQUE_PX) return;
        a.moviendo = true;
        hojaRef.current.classList.add("arrastrando");
      }
      const tope = recorrido();
      const y = Math.min(tope, Math.max(0, (abierta ? 0 : tope) + a.dy));
      hojaRef.current.style.transform = `translateY(${y}px)`;
    };
    const soltar = (ev) => {
      if (ev.pointerId !== a.id) return;
      a.quitar();
      if (!a.moviendo || !hojaRef.current) return;
      suelto.current = true;
      setTimeout(() => (suelto.current = false), 0);
      hojaRef.current.classList.remove("arrastrando");
      hojaRef.current.style.transform = "";
      if (ev.type === "pointercancel") return;
      if (abierta && a.dy > UMBRAL_PX) onCambiar(false);
      else if (!abierta && a.dy < -UMBRAL_PX) onCambiar(true);
    };
    a.quitar = () => {
      window.removeEventListener("pointermove", mover);
      window.removeEventListener("pointerup", soltar);
      window.removeEventListener("pointercancel", soltar);
      if (arrastre.current === a) arrastre.current = null;
    };
    arrastre.current = a;
    window.addEventListener("pointermove", mover);
    window.addEventListener("pointerup", soltar);
    window.addEventListener("pointercancel", soltar);
  };
  // tocar la cabecera la abre o la cierra, salvo sobre un botón o un enlace (los teléfonos)
  const alTocar = (e) => {
    if (suelto.current || e.target.closest("button, a")) return;
    onCambiar(!abierta);
  };

  const cargando = zona?.titular?.origen === "cargando";
  const nivel = zona?.nivel ?? "sin_dato";

  return (
    <div className="pointer-events-none absolute inset-0 z-[650] overflow-hidden">
      <div
        aria-hidden="true"
        onClick={() => onCambiar(false)}
        className={cn("absolute inset-0 bg-black/25 transition-opacity duration-base", abierta ? "pointer-events-auto opacity-100" : "opacity-0")}
      />
      {/* lo que la hoja tapa del mapa cuando está recogida (MapView encuadra en lo que queda libre) */}
      <div ref={espacioRef} data-tapa-mapa="abajo" aria-hidden="true" className="absolute inset-x-0 bottom-0 mx-auto max-w-[560px]" style={{ height: pico }} />
      <section
        ref={hojaRef}
        id="hoja-zona"
        aria-label="Tu zona"
        className={cn(
          "hoja pointer-events-auto absolute inset-x-0 bottom-0 mx-auto flex max-w-[560px] flex-col overflow-hidden rounded-t-2xl border border-b-0 border-border bg-card shadow-panel",
          abierta && "abierta"
        )}
        style={{ "--pico": `${pico}px` }}
      >
        <div
          ref={cabezaRef}
          className={cn("relative shrink-0 cursor-pointer select-none px-4 pb-4 pt-2", `tz-${nivel}`, !cargando && nivel !== "sin_dato" && "tz-suave")}
          style={{ touchAction: "none" }}
          onPointerDown={alBajar}
          onClick={alTocar}
        >
          <span className="hoja-asa mx-auto mb-3" aria-hidden="true" />
          <ResumenZona zona={zona} />
          <button
            type="button"
            onClick={() => onCambiar(!abierta)}
            aria-expanded={abierta}
            aria-controls="hoja-zona"
            aria-label={abierta ? "Cerrar el detalle de tu zona" : "Ver el detalle de tu zona"}
            className="absolute right-2 top-[22px] grid h-11 w-11 place-items-center rounded-full text-muted-foreground"
          >
            <ChevronUp className={cn("h-5 w-5 transition-transform duration-base", abierta && "rotate-180")} aria-hidden="true" />
          </button>
        </div>
        <div
          ref={cuerpoRef}
          inert={abierta ? undefined : ""}
          className="con-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain border-t border-border px-4 pb-6 pt-4"
        >
          {children}
        </div>
      </section>
    </div>
  );
}
