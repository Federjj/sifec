import { useEffect, useRef } from "react";
import L from "leaflet";
import { createBaseMap } from "@/map/baseMap";
import { bandaDeZoom, crearAcomodo, escalaDeZoom } from "@/map/acomodo";

// Anfitrión del mapa: crea el mapa base y un L.layerGroup por capa. Cada capa se
// carga la primera vez que se enciende, cada refreshMs mientras siga encendida, al
// volver a encenderla si sus datos ya pasaron de refreshMs y cuando cambia su opción
// (p. ej. el evento FEN elegido); si una carga falla se reintenta a los 5 s, 15 s y
// 60 s. Lo que dibuja cada capa vive en src/map/layers/. Si render() devuelve un texto
// (o un objeto {texto, ...}), es su nota (p. ej. "dato de las 10:30") y se avisa con onNota.
// Las insignias de los avisos y los discos del pronóstico los acomoda map/acomodo.js: cada capa
// recibe `acomodo` (su registro) en render, y localidadUsuario marca tu localidad.
// El estado de carga de cada capa se avisa con onEstado(id, estado) (map/estadoCapas.js: cargando,
// listo, error o atrasada) para que la página marque el botón de capas y avise sobre el mapa;
// `recarga` ({ id, vez }) vuelve a pedir una capa encendida (el "Reintentar" de ese aviso) y
// `ocupado` pone aria-busy en el mapa mientras alguna capa encendida carga por primera vez.
// El mapa base (las imágenes de fondo) avisa con onBase(estado), "listo" o "error", para que la página
// quite su esqueleto (components/EsqMapa.jsx) o diga que no cargó.
const REINTENTOS_MS = [5_000, 15_000, 60_000];
// "listo" cuando termina su primera vista con al menos una imagen, o 3 s después de la primera (una
// imagen que no termina de llegar no deja el esqueleto sobre las áreas de los avisos); "error" si a
// los 15 s no llegó ninguna o si fallaron 6 sin que llegara ninguna (sin conexión, el servidor de
// teselas caído o el dominio sin autorizar). Si después llega una, "listo" otra vez.
const ESPERA_BASE_MS = 15_000;
const ESPERA_TRAS_PRIMERA_MS = 3_000;
const FALLAS_BASE = 6;

// Un refresco que trae exactamente los mismos datos no vuelve a dibujar la capa: rehacer los 130
// discos de los ríos o los 236 del pronóstico cada 10 o 30 min costaba ~100 ms de tirón (y cerraba
// el popup abierto) aunque nada hubiera cambiado. La huella es el JSON de los datos (incluye todo lo
// que pinta: valor, estado, fechas...); por encima de HUELLA_MAX se redibuja siempre (el JSON
// costaría más que el dibujo).
const HUELLA_MAX = 400_000;
function huellaDe(datos, opcion) {
  try {
    const j = JSON.stringify(datos);
    return j.length > HUELLA_MAX ? null : `${opcion ?? ""}|${j}`;
  } catch {
    return null;
  }
}

// Márgenes para encuadrar algo en lo que queda libre del mapa: debajo de los chips de arriba
// (data-tapa-mapa="arriba") que caen sobre la mitad central del ancho (ahí queda lo encuadrado; los
// botones de las esquinas no cuentan) y encima de la hoja de tu zona (data-tapa-mapa="abajo").
function margenesLibres(map) {
  const m = map.getContainer().getBoundingClientRect();
  const [x0, x1] = [m.left + m.width * 0.25, m.right - m.width * 0.25];
  let arriba = 16;
  let abajo = 16;
  for (const el of document.querySelectorAll('[data-tapa-mapa="arriba"], [data-tapa-mapa="abajo"]')) {
    const r = el.getBoundingClientRect();
    if (!r.width || !r.height || r.bottom < m.top || r.top > m.bottom) continue;
    if (el.dataset.tapaMapa === "arriba" && (r.right < x0 || r.left > x1)) continue;
    if (el.dataset.tapaMapa === "arriba") arriba = Math.max(arriba, r.bottom - m.top + 12);
    else abajo = Math.max(abajo, m.bottom - r.top + 12);
  }
  // si casi no queda lugar (pantalla muy baja), se reparte
  const sobra = m.height - arriba - abajo;
  if (sobra < 160) {
    const k = Math.max(0, m.height - 160) / (arriba + abajo);
    arriba *= k;
    abajo *= k;
  }
  return { paddingTopLeft: [16, Math.round(arriba)], paddingBottomRight: [16, Math.round(abajo)] };
}

// Panes de las áreas: el relleno de los avisos va en uno por nivel, con la transparencia en el
// pane (dos amarillos superpuestos no se oscurecen): un tinte suave, del 14 al 18 % (desde zoom 13
// estilos/mapa.css lo baja más); los bordes encima; las zonas que un río podría afectar sobre los
// avisos (el toque cae en la zona, y su popup cita el aviso); el nowcasting más arriba; los ríos
// resaltados sobre las demás líneas (overlayPane, 400) y debajo de los marcadores: el halo y los
// afluentes, encima la faja marginal (casi toda cae dentro del ancho del halo: debajo de él no se
// vería) y arriba el cauce con su nombre.
const PANES = [
  ["areas", 350], // eventos El Niño pasados
  ["aviso2", 350, 0.14],
  ["aviso3", 351, 0.16],
  ["aviso4", 352, 0.18],
  ["avisoBorde", 353],
  ["zonaRio", 356],
  ["nowcast", 380],
  ["rios", 410],
  ["rioFaja", 411],
  ["rioCauce", 412],
];

export default function MapView({
  layers,
  visible,
  opciones = {},
  focus,
  userPos,
  onNota,
  onEstado,
  onBase,
  recarga,
  ocupado = false,
  localidadUsuario,
}) {
  const elRef = useRef(null);
  const ctxRef = useRef(null);
  const userMkRef = useRef(null);
  const onNotaRef = useRef(onNota);
  onNotaRef.current = onNota;
  const onEstadoRef = useRef(onEstado);
  onEstadoRef.current = onEstado;
  const onBaseRef = useRef(onBase);
  onBaseRef.current = onBase;

  // init (una vez)
  useEffect(() => {
    const base = createBaseMap(elRef.current, { center: [-7.16, -78.51], zoom: 13 });
    const map = base.map;
    for (const [nombre, z, opacidad] of PANES) {
      const pane = map.createPane(nombre);
      pane.style.zIndex = z;
      if (opacidad != null) pane.style.opacity = opacidad;
    }
    // tamaño de insignias y discos por zoom (estilos/mapa.css: [data-escala]) y grosor de los ríos
    // resaltados y qué se ve de sus zonas ([data-zoom-banda])
    const escala = () => {
      const el = map.getContainer();
      el.dataset.escala = escalaDeZoom(map.getZoom());
      el.dataset.zoomBanda = bandaDeZoom(map.getZoom());
    };
    escala();
    map.on("zoomend", escala);
    // un <details> que se abre o se cierra dentro de un popup cambia su alto; y con un popup
    // abierto, en pantallas angostas los chips de arriba se apartan (estilos/popups.css: html[data-popup])
    map.on("popupopen", ({ popup }) => {
      document.documentElement.dataset.popup = "";
      popup
        .getElement()
        ?.querySelectorAll("details")
        .forEach((d) => d.addEventListener("toggle", () => popup.update()));
    });
    map.on("popupclose", () => delete document.documentElement.dataset.popup);
    // Leaflet solo sigue el tamaño de la ventana: si el contenedor cambia de alto sin que cambie la
    // ventana (la franja de "Sin conexión" que aparece arriba, la columna de una página desde lg),
    // las teselas de abajo quedaban sin pedir. Sin ResizeObserver (navegadores viejos), como antes.
    const observador =
      typeof ResizeObserver === "undefined" ? null : new ResizeObserver(() => map.invalidateSize({ pan: false }));
    observador?.observe(elRef.current);
    const ctx = {
      map,
      groups: Object.fromEntries(layers.map((l) => [l.id, L.layerGroup()])),
      acomodo: crearAcomodo(map),
      cargadas: new Set(),
      ultimaCarga: {},
      opcionCargada: {},
      huella: {},
      turno: {},
      timers: {},
      opciones: {},
      estado: {},
      vivo: true,
      nota: (id, texto) => onNotaRef.current?.(id, texto),
      // cargando | listo | error | atrasada (map/estadoCapas.js); solo se avisa si cambia
      marcar: (id, estado) => {
        if (!ctx.vivo || ctx.estado[id] === estado) return;
        ctx.estado[id] = estado;
        onEstadoRef.current?.(id, estado);
      },
    };
    ctxRef.current = ctx;

    // El mapa base: su esqueleto se va cuando termina la primera vista o a los 3 s de la primera imagen
    // (Leaflet avisa "load" también si todas fallaron: por eso cuenta las que llegaron). Solo se avisa
    // si cambia.
    let estadoBase = "cargando";
    let llegadas = 0;
    let fallas = 0;
    let trasPrimera;
    const avisarBase = (estado) => {
      if (!ctx.vivo || estado === estadoBase) return;
      estadoBase = estado;
      onBaseRef.current?.(estado);
    };
    base.teselas.on({
      tileload: () => {
        llegadas++;
        if (estadoBase === "error") avisarBase("listo"); // volvió la conexión
        else if (llegadas === 1) trasPrimera = setTimeout(() => avisarBase("listo"), ESPERA_TRAS_PRIMERA_MS);
      },
      tileerror: () => {
        fallas++;
        if (!llegadas && fallas >= FALLAS_BASE) avisarBase("error");
      },
      load: () => {
        if (llegadas) avisarBase("listo");
      },
    });
    // a los 15 s, lo que haya: con alguna imagen (y otras que no terminan de llegar) el mapa se ve
    const esperaBase = setTimeout(() => {
      if (estadoBase === "cargando") avisarBase(llegadas ? "listo" : "error");
    }, ESPERA_BASE_MS);

    return () => {
      ctx.vivo = false;
      clearTimeout(esperaBase);
      clearTimeout(trasPrimera);
      observador?.disconnect();
      Object.values(ctx.timers).forEach(clearInterval);
      ctx.acomodo.destruir();
      delete document.documentElement.dataset.popup;
      base.dispose();
      ctxRef.current = null;
    };
  }, []); // las capas son constantes (map/layers/index.js)

  // tu localidad: su disco lleva aro azul marino y su nombre siempre se ve
  useEffect(() => {
    ctxRef.current?.acomodo.usuario(localidadUsuario ?? null);
  }, [localidadUsuario]);

  // enciende / apaga capas; la primera vez que se encienden (o si cambió su opción), las carga
  useEffect(() => {
    const ctx = ctxRef.current;
    if (!ctx) return;
    ctx.opciones = opciones;
    for (const layer of layers) {
      const group = ctx.groups[layer.id];
      const on = Boolean(visible[layer.id]);
      const vieja = layer.refreshMs && Date.now() - (ctx.ultimaCarga[layer.id] ?? 0) > layer.refreshMs;
      const otraOpcion = ctx.opcionCargada[layer.id] !== opciones[layer.id];
      if (on && (!ctx.cargadas.has(layer.id) || vieja || otraOpcion)) {
        ctx.cargadas.add(layer.id);
        cargar(ctx, layer);
        if (layer.refreshMs && !ctx.timers[layer.id]) {
          ctx.timers[layer.id] = setInterval(
            () => ctx.map.hasLayer(group) && cargar(ctx, layer),
            layer.refreshMs
          );
        }
      }
      if (on && !ctx.map.hasLayer(group)) group.addTo(ctx.map);
      if (!on && ctx.map.hasLayer(group)) ctx.map.removeLayer(group);
    }
  }, [visible, opciones]);

  // "Reintentar" desde el aviso de una capa que no cargó: se vuelve a pedir si sigue encendida
  useEffect(() => {
    const ctx = ctxRef.current;
    const layer = recarga?.id ? layers.find((l) => l.id === recarga.id) : null;
    if (!ctx || !layer || !ctx.map.hasLayer(ctx.groups[layer.id])) return;
    ctx.cargadas.add(layer.id);
    cargar(ctx, layer);
  }, [recarga]); // eslint-disable-line react-hooks/exhaustive-deps

  // recentra el mapa cuando cambia la ciudad / ubicación; con `bounds` (p. ej. "Ver en el mapa" de
  // un río) encuadra esa caja en lo que queda libre del mapa, sin pasar de `zoom`
  useEffect(() => {
    const map = ctxRef.current?.map;
    if (!map || !focus) return;
    if (focus.bounds) map.fitBounds(focus.bounds, { ...margenesLibres(map), maxZoom: focus.zoom ?? 14 });
    else map.setView([focus.lat, focus.lon], focus.zoom ?? map.getZoom());
  }, [focus]);

  // marcador de "tu ubicación": el punto azul (estilos/mapa.css .mkself, 18 px, su aro lo dibuja el CSS)
  useEffect(() => {
    const map = ctxRef.current?.map;
    if (!map) return;
    if (userMkRef.current) {
      map.removeLayer(userMkRef.current);
      userMkRef.current = null;
    }
    if (userPos) {
      userMkRef.current = L.marker(userPos, {
        icon: L.divIcon({ className: "", html: '<div class="mkself"></div>', iconSize: [18, 18], iconAnchor: [9, 9], popupAnchor: [0, -10] }),
        zIndexOffset: 1000,
      })
        .on("add", (e) => e.target.getElement()?.setAttribute("aria-label", "Tu ubicación"))
        .addTo(map)
        .bindPopup("Tu ubicación");
    }
  }, [userPos]);

  return <div ref={elRef} className="absolute inset-0" aria-busy={ocupado || undefined} />;
}

function cargar(ctx, layer, intento = 0) {
  const group = ctx.groups[layer.id];
  const opcion = ctx.opciones[layer.id];
  const turno = (ctx.turno[layer.id] ?? 0) + 1; // solo la carga más reciente dibuja
  ctx.turno[layer.id] = turno;
  ctx.ultimaCarga[layer.id] = Date.now(); // al pedir: un toggle con la carga en vuelo no la repite
  const acomodo = ctx.acomodo.capa(layer.id);
  if (layer.id in ctx.opcionCargada && ctx.opcionCargada[layer.id] !== opcion) {
    // otra opción (p. ej. otro evento FEN): no dejar a la vista lo de la anterior mientras carga
    acomodo.limpiar();
    group.clearLayers();
    delete ctx.huella[layer.id];
    ctx.nota(layer.id, "Cargando…");
  }
  ctx.opcionCargada[layer.id] = opcion;
  // primera carga (o con otra opción): todavía no hay nada dibujado de esta capa
  const dibujada = layer.id in ctx.huella;
  if (!dibujada) ctx.marcar(layer.id, "cargando");
  layer
    .load(opcion)
    .then((datos) => {
      if (!ctx.vivo || ctx.turno[layer.id] !== turno) return; // desmontado, o llegó una carga más nueva
      const huella = huellaDe(datos, opcion);
      if (huella != null && huella === ctx.huella[layer.id] && group.getLayers().length) {
        ctx.marcar(layer.id, "listo"); // lo mismo que ya está dibujado
        return;
      }
      acomodo.limpiar();
      group.clearLayers();
      const avisar = (texto) => ctx.vivo && ctx.turno[layer.id] === turno && ctx.nota(layer.id, texto);
      const nota = layer.render(group, datos, { opcion, map: ctx.map, avisar, acomodo });
      ctx.huella[layer.id] = huella; // después de dibujar: si render falla, la capa sigue sin dibujar
      ctx.nota(layer.id, typeof nota === "string" || (nota && typeof nota === "object") ? nota : null);
      ctx.marcar(layer.id, "listo");
    })
    .catch((err) => {
      console.error(`capa ${layer.id}`, err);
      if (ctx.turno[layer.id] !== turno) return;
      const espera = REINTENTOS_MS[intento];
      if (espera == null) {
        ctx.cargadas.delete(layer.id); // agotados los reintentos: se vuelve a probar al encenderla
        const atrasada = layer.id in ctx.huella; // queda a la vista lo de la carga anterior
        // el panel de capas y el aviso sobre el mapa ofrecen "Reintentar" (Mapa.jsx: recarga)
        ctx.nota(
          layer.id,
          atrasada
            ? "No se pudo actualizar esta capa: lo que ves es de la carga anterior."
            : "No se pudo cargar esta capa. Reintenta, o apágala y vuelve a encenderla más tarde."
        );
        ctx.marcar(layer.id, atrasada ? "atrasada" : "error");
        return;
      }
      setTimeout(() => {
        if (!ctx.vivo || ctx.turno[layer.id] !== turno) return; // ya hubo una carga más nueva
        if (ctx.map.hasLayer(group)) cargar(ctx, layer, intento + 1);
        else ctx.cargadas.delete(layer.id); // apagada: se vuelve a cargar al encenderla
      }, espera);
    });
}
