import { useCallback, useEffect, useRef, useState } from "react";
import { supabase } from "@/lib/supabaseClient";
import { cached, olvidar } from "@/lib/consultaCache";
import { faltaQuebrada, filaQuebrada, puntoQuebrada, trasFalloQuebrada } from "@/lib/quebrada";
import { useRecargaViva } from "@/hooks/useRecargaViva";

// El aviso de SENAMHI de posibles huaicos en el punto de "Tu zona": la función quebrada_en(lon, lat) de
// la BD (los textos, en lib/quebrada.js; el bloque, en components/AvisoQuebrada.jsx). El punto es el de
// la zona (zona.origen: tu ubicación si la activaste; si no, el centro de la ciudad elegida), redondeado
// a ~11 m. Se pide al cambiar el punto, cada 30 min con la pestaña a la vista y con red
// (hooks/useRecargaViva.js; el servidor lo revisa cada 30 min) y unos segundos después de que vence el
// aviso que rige (13:00 de Lima), para no mostrar uno vencido. Caché de 5 min por punto
// (lib/consultaCache.js): la columna, la hoja y volver a una ciudad comparten la consulta.
//   origen  [lat, lon] (zona.origen)
//   grupo   de dónde sale el punto: "gps" o el nombre de la ciudad. Mientras se consulta un punto nuevo
//           del mismo grupo (el GPS que afina) se ve lo anterior atenuado; de otro grupo, el esqueleto
// Devuelve { oculto, cargando, recargando, fila, error, reintentar }:
//   oculto      no hay punto o la función todavía no existe en la BD (404 PGRST202): no se muestra nada
//   cargando    primera consulta del punto: el esqueleto
//   recargando  consultando un punto nuevo del mismo grupo: `fila` es la del punto anterior
//   fila        la fila de quebrada_en (siempre una), o null
//   error       la consulta falló en este equipo (red, tope de tiempo): con fila, la recarga falló y se
//               sigue viendo lo anterior, también si era de otro punto del mismo grupo (lib/quebrada.js
//               trasFalloQuebrada); sin fila, "No pudimos leer el aviso de huaicos de SENAMHI."
//   reintentar  vuelve a pedir sin la caché; devuelve la promesa (el botón dice "Reintentando…")
const CADA_MS = 30 * 60_000;
const CACHE_MS = 5 * 60_000;
const TRAS_FIN_MS = 5_000;
// con el reloj del equipo adelantado, el aviso puede verse vencido antes de que el servidor pase al
// nuevo: se reintenta cada minuto, hasta 15 min después del fin
const REINTENTO_FIN_MS = 60_000;
const VENCIDO_MAX_MS = 15 * 60_000;
const MAX_TIMEOUT_MS = 2 ** 31 - 1;

async function consultar({ lon, lat }) {
  const { data, error } = await supabase.rpc("quebrada_en", { lon, lat });
  if (error) throw error;
  return filaQuebrada(data);
}

export function useQuebrada({ origen, grupo = null }) {
  const punto = puntoQuebrada(origen);
  const clave = punto?.clave ?? null;
  const lon = punto?.lon;
  const lat = punto?.lat;
  // lo último que llegó: de qué punto (clave) y grupo; t cambia con cada respuesta
  const [r, setR] = useState({ clave: null, grupo: null, fila: null, error: null, oculto: false, t: 0 });
  const vez = useRef(0);
  const vivo = useRef(true);
  useEffect(() => {
    vivo.current = true;
    return () => {
      vivo.current = false;
    };
  }, []);

  const cargar = useCallback(
    (fresco = false) => {
      if (!clave) return Promise.resolve();
      if (fresco) olvidar(clave);
      // solo cuenta la respuesta de la última consulta (un punto viejo que responde tarde no pisa al nuevo)
      const n = ++vez.current;
      const mia = () => vivo.current && n === vez.current;
      return cached(clave, () => consultar({ lon, lat }), CACHE_MS).then(
        (fila) => {
          if (mia()) setR({ clave, grupo, fila, error: null, oculto: false, t: Date.now() });
        },
        (e) => {
          if (!mia()) return;
          if (faltaQuebrada(e)) {
            setR({ clave, grupo, fila: null, error: null, oculto: true, t: Date.now() });
            return;
          }
          console.warn("aviso de huaicos", e);
          // una recarga que falla (del mismo punto o de uno nuevo del mismo grupo) no borra lo que ya se veía
          setR((s) => trasFalloQuebrada(s, { clave, grupo, error: e, t: Date.now() }));
        }
      );
    },
    [clave, grupo, lon, lat]
  );

  const marcar = useRecargaViva(() => cargar(true), { cadaMs: CADA_MS, activo: Boolean(clave) });

  // al cambiar el punto (o la zona)
  useEffect(() => {
    if (!clave) return;
    marcar();
    cargar();
  }, [clave, cargar, marcar]);

  // al vencer el aviso que rige
  const fin = r.clave === clave ? r.fila?.fin ?? null : null;
  useEffect(() => {
    const ms = Date.parse(fin ?? "") - Date.now();
    if (!Number.isFinite(ms) || ms < -VENCIDO_MAX_MS) return undefined;
    const espera = ms >= 0 ? ms + TRAS_FIN_MS : REINTENTO_FIN_MS;
    const id = setTimeout(() => {
      marcar();
      cargar(true);
    }, Math.min(espera, MAX_TIMEOUT_MS));
    return () => clearTimeout(id);
  }, [fin, r.t, cargar, marcar]);

  const reintentar = useCallback(() => {
    marcar();
    return cargar(true);
  }, [cargar, marcar]);

  const actual = clave != null && r.clave === clave;
  const previo = clave != null && !actual && r.grupo === grupo && r.fila != null;
  return {
    oculto: !clave || r.oculto,
    cargando: clave != null && !actual && !previo && !r.oculto,
    recargando: previo,
    fila: actual || previo ? r.fila : null,
    error: actual ? r.error : null,
    reintentar,
  };
}
