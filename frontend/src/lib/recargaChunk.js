// Una versión nueva de SIFEC publicada con la pestaña abierta deja sin servidor los archivos (chunks)
// de la versión vieja: al abrir una página que todavía no se había visitado, su import() falla (404)
// y Vite avisa con el evento vite:preloadError (main.jsx). Entonces se recarga la página una sola vez
// por sesión, y solo si la persona está esperando esa página (el marco de carga de App.jsx está a la
// vista) y hay red. Si falla una precarga en segundo plano, si no hay red o si ya se recargó una vez,
// no se recarga: el límite de error de la página (ErrorBoundary, AvisoFallo) dice qué pasó y ofrece
// "Recargar". Así nunca se recarga en bucle ni mientras la persona lee el mapa.
export const CLAVE_RECARGA = "recarga-chunk";

let esperando = 0;

// La página que la persona abrió está bajando (el marco de carga se montó). Devuelve la función que
// lo da por terminado (se puede llamar más de una vez: cuenta una).
export function esperarPagina() {
  esperando += 1;
  let hecho = false;
  return () => {
    if (hecho) return;
    hecho = true;
    esperando -= 1;
  };
}

export const esperandoPagina = () => esperando > 0;

// Si toca recargar ante un chunk que no se pudo bajar.
export function recargarPorChunk({ esperando: espera = false, enLinea = true, yaRecargo = false } = {}) {
  return Boolean(espera) && enLinea !== false && !yaRecargo;
}
