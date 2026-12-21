import { useCallback, useEffect, useRef, useState } from "react";
import { TOPE_BOTON_MS, aLoSumo } from "@/lib/redTope";

// Envuelve una acción de un botón (Reintentar, Recargar) para que se vea que está trabajando: si la
// acción devuelve una promesa (p. ej. p.refresh), `ocupado` queda en true hasta que termine, y los
// toques de mientras no lanzan otra consulta. Si no devuelve promesa, solo la llama. Ningún botón
// queda ocupado más de TOPE_BOTON_MS (lib/redTope.js aLoSumo): pasado ese tiempo vuelve a estar
// disponible aunque la consulta siga en camino (su resultado se aplica igual al llegar).
// Devuelve [ocupado, ejecutar]; ejecutar devuelve la promesa de la acción, sin el tope.
export function useAccionOcupada(accion) {
  const [ocupado, setOcupado] = useState(false);
  const enCurso = useRef(false);
  const vivo = useRef(true);
  useEffect(() => {
    // en true también al volver a montar (React.StrictMode monta, desmonta y monta en desarrollo)
    vivo.current = true;
    return () => {
      vivo.current = false;
    };
  }, []);

  const ejecutar = useCallback(
    (...args) => {
      if (enCurso.current || typeof accion !== "function") return undefined;
      const r = accion(...args);
      if (r && typeof r.then === "function") {
        enCurso.current = true;
        setOcupado(true);
        const fin = () => {
          enCurso.current = false;
          if (vivo.current) setOcupado(false);
        };
        aLoSumo(r, TOPE_BOTON_MS).then(fin, fin);
      }
      return r;
    },
    [accion]
  );

  return [ocupado, ejecutar];
}

export default useAccionOcupada;
