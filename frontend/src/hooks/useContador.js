import { useEffect, useRef, useState } from "react";

// Si la persona pidió menos movimiento (prefers-reduced-motion): los números aparecen en su valor
// final y las animaciones de entrada no corren (index.css pone las --dur en 0 ms; aquí se decide lo
// que va por requestAnimationFrame).
export function movimientoReducido() {
  try {
    return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  } catch {
    return false;
  }
}

export function useMovimientoReducido() {
  const [reducido, setReducido] = useState(movimientoReducido);
  useEffect(() => {
    let mq;
    try {
      mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    } catch {
      return undefined;
    }
    const seguir = () => setReducido(mq.matches);
    mq.addEventListener?.("change", seguir);
    return () => mq.removeEventListener?.("change", seguir);
  }, []);
  return reducido;
}

const salida = (t) => 1 - Math.pow(1 - t, 3); // ease-out cúbico, cerca de --ease

// Duración del paso entre dos valores (--dur-dato): corta, solo para que se vea que el dato cambió.
export const DUR_DATO = 400;

// Un número de seguridad (caudal, lluvia, distancia al río) que se pinta SIEMPRE en su valor real: al
// montar no cuenta desde 0 (un "0 m³/s" o "a 0 m del río" de un instante sería un dato falso). Solo
// cuando llega un valor nuevo pasa del anterior al nuevo en `dur` ms (requestAnimationFrame), para que
// se note que cambió. Sin animación con prefers-reduced-motion, con la pestaña oculta, si alguno de los
// dos valores es null o si `dur` es 0. Devuelve el número que hay que pintar en este cuadro.
export function useContador(valor, { dur = DUR_DATO } = {}) {
  const reducido = useMovimientoReducido();
  const [mostrado, setMostrado] = useState(valor);
  const previo = useRef(valor);
  useEffect(() => {
    // con la pestaña oculta requestAnimationFrame no corre: el valor final va directo
    const oculta = typeof document !== "undefined" && document.visibilityState === "hidden";
    // se parte del último número pintado (previo), no del valor pedido: en desarrollo React monta
    // los efectos dos veces y, si la limpieza diera por llegado el valor, el número quedaría a medias
    const inicio = previo.current;
    if (valor == null || inicio == null || !Number.isFinite(inicio) || reducido || dur <= 0 || oculta || inicio === valor) {
      previo.current = valor;
      setMostrado(valor);
      return undefined;
    }
    let id;
    let t0;
    // red de seguridad: si el navegador frena los cuadros (pestaña de fondo, ahorro de batería),
    // el valor final se pinta igual poco después del tiempo previsto
    const tope = setTimeout(() => {
      cancelAnimationFrame(id);
      previo.current = valor;
      setMostrado(valor);
    }, dur + 250);
    const paso = (ts) => {
      if (t0 == null) t0 = ts;
      const t = Math.min(1, (ts - t0) / dur);
      const v = t >= 1 ? valor : inicio + (valor - inicio) * salida(t);
      previo.current = v;
      setMostrado(v);
      if (t < 1) id = requestAnimationFrame(paso);
      else clearTimeout(tope);
    };
    id = requestAnimationFrame(paso);
    return () => {
      cancelAnimationFrame(id);
      clearTimeout(tope);
    };
  }, [valor, dur, reducido]);
  return mostrado;
}
