import React from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter } from "react-router-dom";
import "leaflet/dist/leaflet.css";
import "./index.css";
import App from "./App.jsx";
import { montarDefsIconos } from "./map/iconos";
import { registrarServiceWorker } from "./pwa";
import { CLAVE_RECARGA, esperandoPagina, recargarPorChunk } from "./lib/recargaChunk";

// degradados de los glifos del tiempo (una sola vez, antes de dibujar cualquiera)
montarDefsIconos();
// service worker (public/sw.js): cáscara de la app sin red; solo en producción
registrarServiceWorker();

// Una versión nueva publicada con la pestaña abierta: el código de una página que todavía no se abrió
// ya no está en el servidor y su import() falla. Se recarga una sola vez por sesión, solo si la persona
// está esperando esa página y hay red (lib/recargaChunk.js). Si no, sigue el error de siempre y el
// límite de error de la página dice "No se pudo abrir esta sección…" con el botón "Recargar".
window.addEventListener("vite:preloadError", () => {
  let yaRecargo = true; // sin sessionStorage no hay cómo evitar un bucle: no se recarga sola
  try {
    yaRecargo = sessionStorage.getItem(CLAVE_RECARGA) === "1";
  } catch {
    /* almacenamiento bloqueado */
  }
  if (!recargarPorChunk({ esperando: esperandoPagina(), enLinea: navigator.onLine, yaRecargo })) return;
  try {
    sessionStorage.setItem(CLAVE_RECARGA, "1");
  } catch {
    return;
  }
  window.location.reload();
});

createRoot(document.getElementById("root")).render(
  <React.StrictMode>
    <BrowserRouter>
      <App />
    </BrowserRouter>
  </React.StrictMode>
);
