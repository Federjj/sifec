import { useCallback, useEffect, useRef } from "react";
import { tocaRecargar } from "@/lib/comunidad";

// Refresco de una lista viva (Comunidad, Chat): llama a `cargar` cada `cadaMs` mientras la pestaña
// está a la vista y hay red, y una vez al volver a la pestaña o al volver la red si pasaron `minMs`
// desde la última carga (lib/comunidad.js tocaRecargar). Con la pestaña oculta no consulta nada: antes
// Comunidad y Chat seguían pidiendo cada 2 min y cada 10 s en segundo plano, gastando datos y batería.
//   activo  false lo apaga (el chat sin sesión)
// La carga del montaje la hace la página; aquí cuenta como la primera. Devuelve marcar(): anota una
// carga hecha por fuera (el botón "Actualizar"), para no repetirla enseguida.
export function useRecargaViva(cargar, { cadaMs, minMs = Math.round(cadaMs / 2), activo = true } = {}) {
  const cargarRef = useRef(cargar);
  useEffect(() => {
    cargarRef.current = cargar;
  });
  const ultima = useRef(null);
  const marcar = useCallback(() => {
    ultima.current = Date.now();
  }, []);

  useEffect(() => {
    if (!activo) return undefined;
    ultima.current ??= Date.now();
    const intentar = () => {
      const toca = tocaRecargar({
        visible: document.visibilityState !== "hidden",
        enLinea: navigator.onLine,
        ultimaMs: ultima.current,
        minMs,
      });
      if (!toca) return;
      ultima.current = Date.now();
      cargarRef.current?.();
    };
    const tic = setInterval(intentar, cadaMs);
    document.addEventListener("visibilitychange", intentar);
    window.addEventListener("online", intentar);
    return () => {
      clearInterval(tic);
      document.removeEventListener("visibilitychange", intentar);
      window.removeEventListener("online", intentar);
    };
  }, [activo, cadaMs, minMs]);

  return marcar;
}
