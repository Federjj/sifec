import { useEffect, useRef, useState } from "react";

// ¿Hay red? navigator.onLine y los eventos online/offline de la ventana. navigator.onLine solo
// sabe si el equipo tiene alguna red (con un portal cautivo o datos sin saldo dice true), así que
// "sin red" es seguro y "con red" no garantiza que SIFEC responda: eso lo dicen los errores de cada
// consulta (usePanorama: errores, fallando, ultimoOk).
//   alVolver  opcional: se llama cuando vuelve la red (por ejemplo p.refresh), para no esperar al
//             siguiente refresco de 10 min. No se llama al montar.
// Devuelve { enLinea }.
export function useConexion({ alVolver } = {}) {
  const [enLinea, setEnLinea] = useState(leer);
  // la última versión del callback, sin volver a suscribir los eventos en cada dibujo
  const alVolverRef = useRef(alVolver);
  useEffect(() => {
    alVolverRef.current = alVolver;
  });

  useEffect(() => {
    if (typeof window === "undefined") return undefined;
    const conRed = () => {
      setEnLinea(true);
      alVolverRef.current?.();
    };
    const sinRed = () => setEnLinea(false);
    window.addEventListener("online", conRed);
    window.addEventListener("offline", sinRed);
    // por si cambió entre el primer dibujo y este efecto
    setEnLinea(leer());
    return () => {
      window.removeEventListener("online", conRed);
      window.removeEventListener("offline", sinRed);
    };
  }, []);

  return { enLinea };
}

// Sin navigator (pruebas, servidor) se asume que hay red: solo un false explícito es "sin red".
function leer() {
  return typeof navigator === "undefined" || navigator.onLine !== false;
}

export default useConexion;
