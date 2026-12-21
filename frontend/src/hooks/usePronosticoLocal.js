import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { getLatido, getPronosticoVigente } from "@/lib/queries";
import { olvidar } from "@/lib/consultaCache";
import { fechaPeru } from "@/lib/tiempo";
import { pronosticoLocal } from "@/lib/pronostico";
import { lectorFalla, saludDeLatidos } from "@/lib/salud";

const CADA_MS = 30 * 60_000;

// Pronóstico de SENAMHI de tu localidad para la franja de 3 días del panel: la de la ciudad
// elegida o, con GPS, la localidad con pronóstico más cercana (hasta 10 km "ok", hasta 30 km
// "cercana", más lejos "lejos"). Se recarga cada 30 min. La lógica vive en lib/pronostico.js.
// Devuelve {estado, localidad, dias, emision, atrasado, otraLocalidad, notaAtraso, lectorFalla,
// errorRefresco, reintentar}; estado: cargando | ok | cercana | lejos | sin_datos | error |
// sin_servicio (la vista aún no existe: la franja no se muestra).
//   lectorFalla    el lector de SIFEC falló en su última vuelta (latido 'pronostico'): la nota de
//                  atraso no culpa a SENAMHI
//   errorRefresco  la última recarga falló pero se sigue mostrando lo que ya se tenía
//   reintentar     vuelve a pedir el pronóstico sin esperar la caché (botón "Reintentar")
export function usePronosticoLocal({ ciudad, porGps, userPos }) {
  const [filas, setFilas] = useState(undefined);
  const [error, setError] = useState(null);
  const [latido, setLatido] = useState(null);
  const [hoy, setHoy] = useState(fechaPeru);
  const vivo = useRef(true);

  const cargar = useCallback(() => {
    getPronosticoVigente()
      .then((f) => {
        if (!vivo.current) return;
        setFilas(f);
        setError(null);
        setHoy(fechaPeru()); // pasada la medianoche, "Hoy" pasa al día siguiente
      })
      .catch((e) => {
        if (!vivo.current) return;
        console.error("pronóstico", e);
        setError(e);
      });
    // la salud del lector comparte la caché de 60 s con el panel; si falla no se afirma nada
    getLatido().then(
      (l) => vivo.current && setLatido(l),
      () => {}
    );
  }, []);

  useEffect(() => {
    vivo.current = true;
    cargar();
    const t = setInterval(cargar, CADA_MS);
    return () => {
      vivo.current = false;
      clearInterval(t);
    };
  }, [cargar]);

  const reintentar = useCallback(() => {
    olvidar("pronostico");
    setError(null);
    cargar();
  }, [cargar]);

  const falla = useMemo(() => lectorFalla(saludDeLatidos(latido ?? []), "pronostico"), [latido]);

  // una recarga fallida no borra lo que ya se tenía: se avisa aparte (errorRefresco)
  const estado = useMemo(
    () => pronosticoLocal({ filas, error: filas === undefined ? error : null, ciudad, porGps, userPos, hoy, lectorFalla: falla }),
    [filas, error, ciudad, porGps, userPos, hoy, falla]
  );
  return useMemo(
    () => ({ ...estado, lectorFalla: falla, errorRefresco: filas !== undefined && Boolean(error), reintentar }),
    [estado, falla, filas, error, reintentar]
  );
}
