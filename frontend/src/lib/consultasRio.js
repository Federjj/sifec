// Consultas de solo lectura del historial de ANA (tabla lectura_caudal) para el medidor de la tarjeta
// "Tu zona ahora" cuando caudal_actual no trae nada: esa vista solo guarda ayer y hoy, así que con
// ANA caída (del 02 al 16-12-2026 no llegó ninguna lectura) el medidor solo podía decir "Sin
// medición". Con esto dice desde cuándo: "Última lectura: 1 dic 19:00 (hace 17 días)". Nunca escribe.
// Las dos van por la caché de lib/consultaCache.js (un error no se guarda: el siguiente intento
// vuelve a pedir).
import { supabase } from "./supabaseClient";
import { cached, conColumnaOpcional, filas } from "./consultaCache";
import { estacionesQueFaltan, juntarUltimas, ultimaDeCadaEstacion } from "./lecturasRio.js";

const TTL_MS = 30 * 60_000; // la lectura más nueva cambia como mucho cada hora
const DIAS_RIO = 60; // con ANA caída más de dos meses, el medidor ya no tiene a quién nombrar
const COLUMNAS = "estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,tendencia,estado,lat,lon";
// origen: 'comunidad' si la lectura la mandaron teléfonos con la app SIFEC (lib/lenguaje.js deTelefonos);
// sin la columna (migración del relevo comunitario pendiente) se pide sin ella: de ANA directo
const conOrigen = (pedir) => conColumnaOpcional("lectura_caudal", pedir, COLUMNAS, "origen");

// La lectura más nueva de una estación de ANA en el historial (de hoy o de hace semanas): la fila de
// lectura_caudal (estacion, rio, fecha "AAAA-MM-DD", hora "HH:MM" de Perú, valor, unidad, umbrales,
// lat, lon) o null si nunca midió. `rio` desempata estaciones homónimas de ríos distintos.
export function ultimaLecturaCaudal(estacion, rio = null) {
  if (!estacion) return Promise.resolve(null);
  return cached(
    `ultima_lectura:${estacion}:${rio ?? ""}`,
    async () => {
      const [f] = await conOrigen((cols) => {
        let q = supabase.from("lectura_caudal").select(cols).eq("estacion", estacion);
        if (rio) q = q.eq("rio", rio);
        return filas(q.order("fecha", { ascending: false }).order("hora", { ascending: false }).limit(1));
      });
      return f ?? null;
    },
    TTL_MS
  );
}

// La lectura más nueva de cada estación de un río (`rio` como lo escribe ANA, p. ej. "Huallaga") en
// los últimos 60 días, de la más nueva a la más vieja. Sirve para elegir la estación más cercana a la
// persona (tienen lat y lon) cuando caudal_actual está vacía. [] si no hay ninguna.
// `estaciones`: las del trazo del río (lib/cauces.js). La consulta del río trae a lo más 500 filas y
// puede dejar fuera a una estación que calló hace días; las que falten se piden una por una
// (ultimaLecturaCaudal, en la misma caché). Si alguna de esas falla, se sigue con las demás.
export function ultimasLecturasRio(rio, estaciones = []) {
  if (!rio) return Promise.resolve([]);
  const lista = [...new Set((estaciones ?? []).filter(Boolean))].sort();
  return cached(
    `ultimas_lecturas_rio:${rio}${lista.length ? `:${lista.join("|")}` : ""}`,
    async () => {
      const desde = new Date(Date.now() - DIAS_RIO * 86_400_000).toLocaleDateString("en-CA", { timeZone: "America/Lima" });
      const lecturas = await conOrigen((cols) =>
        filas(
          supabase
            .from("lectura_caudal")
            .select(cols)
            .eq("rio", rio)
            .gte("fecha", desde)
            .order("fecha", { ascending: false })
            .order("hora", { ascending: false })
            .limit(500)
        )
      );
      const unicas = ultimaDeCadaEstacion(lecturas);
      const faltan = estacionesQueFaltan(unicas, lista);
      if (!faltan.length) return unicas;
      const extra = await Promise.allSettled(faltan.map((e) => ultimaLecturaCaudal(e, rio)));
      return juntarUltimas(
        unicas,
        extra.filter((r) => r.status === "fulfilled").map((r) => r.value),
        desde
      );
    },
    TTL_MS
  );
}
