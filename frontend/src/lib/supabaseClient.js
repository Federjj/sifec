// Cliente de Supabase para el frontend (lectura pública con la publishable key).
// Requiere: npm install @supabase/supabase-js
import { createClient } from "@supabase/supabase-js";
import { fetchConTopes, topeSupabase } from "./redTope.js";

const url = import.meta.env.VITE_SUPABASE_URL;
const key = import.meta.env.VITE_SUPABASE_PUBLISHABLE_KEY;

if (!url || !key) {
  console.warn(
    "Faltan VITE_SUPABASE_URL / VITE_SUPABASE_PUBLISHABLE_KEY. " +
      "Copia frontend/.env.example a frontend/.env"
  );
}

// Topes de tiempo (lib/redTope.js): sin ellos, una conexión colgada (datos móviles débiles, portal
// cautivo) dejaba una consulta o un envío pendientes para siempre. global.fetch los pone a cada
// petición, con el cuerpo de la respuesta incluido:
//   PostgREST  10 s hasta las cabeceras, 15 s con el cuerpo quieto, 45 s la petición entera
//   Storage    45 s la subida de una foto entera
//   Auth       30 s (una renovación de sesión colgada frenaba todas las consultas)
// Se cortan con un AbortError, que supabase-js devuelve como { error } y no reintenta. Ya no se usa
// db.timeout: solo cubría hasta las cabeceras y, sobre este fetch, cortaría la descarga entera a los
// 10 s.
export const supabase = createClient(url, key, {
  global: { fetch: fetchConTopes(null, topeSupabase) },
});
