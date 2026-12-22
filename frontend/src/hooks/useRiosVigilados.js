import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { getCaudales, getRiosVigilados, getSenalesRio } from "@/lib/queries";
import { ultimaLecturaCaudal } from "@/lib/consultasRio";
import { olvidar } from "@/lib/consultaCache";
import { mismoDepto } from "@/lib/departamento";
import { caudalDelRio, estadoZona, ultimasSinFila } from "@/lib/zonaRio";
import { conSimulacion } from "@/lib/simulacion";

const CADA_MS = 5 * 60_000; // las señales (avisos y lluvia) cambian más seguido que los ríos
const MIN_ENTRE_CARGAS_MS = 60_000;

// Ríos vigilados del departamento `depto` con el nivel de hoy de su zona (lib/zonaRio.js), para el
// panel de estado: [{ rio, estado, senal }] (senal: su fila de rio_senal). Se recarga cada 5 min y al volver a la pestaña (las consultas
// comparten la caché con las capas del mapa).
// Devuelve un arreglo, como siempre (vacío mientras carga o si falló: así no se rompe quien hace
// rios.map o rios.length), con cuatro propiedades más (no enumerables, no viajan al copiarlo):
//   cargando    true hasta la primera respuesta de rio_vigilado_mapa
//   error       true si la última consulta falló y no hay datos de antes
//   datos       la misma lista, o null mientras carga o si falló sin datos: "no hay ríos vigilados
//               aquí" solo se puede decir con datos (rios.datos?.length === 0)
//   reintentar  () => vuelve a pedir (olvida la caché de las tres consultas)
// Sin las vistas de los ríos vigilados (migración pendiente) queda en [] con datos [] (no es error).
// `corteLargo` (usePanorama p.anaLarga): en un corte largo de ANA la estación de un río sin dato de hoy se
// nombra con la fecha de su última lectura ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.":
// lib/zonaRio.js estadoZona); sin él, los textos de siempre. Solo cambia el texto, no el nivel.
export function useRiosVigilados(depto, { corteLargo = false } = {}) {
  const [datos, setDatos] = useState({ rios: null, senales: null, caudales: [], error: false });
  const [ultimas, setUltimas] = useState({}); // { [rio.id]: iso } de los ríos sin fila de hoy
  const ultima = useRef(0);

  const cargar = useCallback(async () => {
    ultima.current = Date.now();
    const [rios, senales, caudales] = await Promise.allSettled([getRiosVigilados(), getSenalesRio(), getCaudales()]);
    for (const r of [rios, senales, caudales]) if (r.status === "rejected") console.error("ríos vigilados", r.reason);
    setDatos((prev) => ({
      rios: rios.status === "fulfilled" ? rios.value ?? [] : prev.rios,
      senales: senales.status === "fulfilled" ? senales.value : prev.senales,
      caudales: caudales.status === "fulfilled" ? caudales.value ?? [] : prev.caudales,
      error: rios.status === "rejected" && prev.rios == null,
    }));
  }, []);

  const reintentar = useCallback(() => {
    for (const clave of ["rios_vigilados", "senales_rio", "caudales"]) olvidar(clave);
    setDatos((prev) => ({ ...prev, error: false }));
    cargar();
  }, [cargar]);

  useEffect(() => {
    cargar();
    const id = setInterval(cargar, CADA_MS);
    const alVolver = () => {
      if (document.visibilityState === "visible" && Date.now() - ultima.current > MIN_ENTRE_CARGAS_MS) cargar();
    };
    document.addEventListener("visibilitychange", alVolver);
    return () => {
      clearInterval(id);
      document.removeEventListener("visibilitychange", alVolver);
    };
  }, [cargar]);

  // en un corte largo, la última lectura de la estación de cada río del departamento sin fila de hoy (la
  // misma consulta y caché que el medidor de "Tu zona ahora" y los popups del mapa)
  useEffect(() => {
    if (!corteLargo || !datos.rios) return undefined;
    let vivo = true;
    const delDepto = datos.rios.filter((r) => mismoDepto(r.departamento, depto));
    ultimasSinFila(delDepto, datos.caudales, ultimaLecturaCaudal).then((u) => {
      if (vivo) setUltimas((prev) => (JSON.stringify(prev) === JSON.stringify(u) ? prev : u));
    });
    return () => {
      vivo = false;
    };
  }, [corteLargo, datos.rios, datos.caudales, depto]);

  return useMemo(() => {
    const { rios, senales, caudales, error } = datos;
    const lista = !rios
      ? []
      : rios
          .filter((r) => mismoDepto(r.departamento, depto))
          .map((r) => {
            // simulación (solo en desarrollo, ?simular=...), la misma que ven las capas del mapa
            const sim = conSimulacion({ rio: r, caudal: caudalDelRio(r, caudales), senal: senales?.find((s) => s.rio === r.id) ?? null });
            const estado = estadoZona({
              caudal: sim.caudal,
              senal: sim.senal,
              corteLargo,
              estacion: r.estacion_ana,
              ultima: corteLargo ? ultimas[r.id] ?? null : null,
            });
            // senal va también: lib/zonaAhora.js cuenta una sola vez el aviso hidrológico que ya trae su río
            return { rio: sim.rio, estado, senal: sim.senal };
          });
    return Object.defineProperties(lista, {
      cargando: { value: rios == null && !error },
      error: { value: Boolean(error) },
      datos: { value: rios == null ? null : lista },
      reintentar: { value: reintentar },
    });
  }, [datos, depto, reintentar, corteLargo, ultimas]);
}
