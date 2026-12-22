import L from "leaflet";
import { anchoRotulo, anchoRotuloRio, colocar } from "./colocar";
import { cajaDeAnillo, dentroDeAnillo } from "@/lib/geo";
import { tooltipJuntos } from "@/lib/avisoTexto";

// Enlace del acomodo (map/colocar.js) con Leaflet: junta las insignias de los avisos, los discos
// del pronóstico y los discos de los ríos que están a la vista, decide qué se ve, qué se corre, qué
// se junta en "2 avisos", qué queda como punto y qué rótulo cabe, y lo aplica con clases y --dx/--dy
// sobre cada marcador. También corre los rombos de los desbordes pasados que quedarían tapados (por
// el disco de un río, una insignia u otro rombo). Los marcadores de las otras capas (estaciones,
// reportes, tu ubicación) cuentan como fijos: un disco encima pasa a punto y los rótulos los esquivan.
// Corre al mover o acercar el mapa y al entrar o salir una capa (una vez por cuadro). Con cientos
// de localidades, cada vuelta evita leer el DOM (las cajas de los paneles se guardan) y solo
// escribe en los marcadores que cambiaron.
//
// crearAcomodo(map) -> { capa(id) -> {registrar(marker, meta), limpiar()}, usuario({codigo, departamento}), recalcular(), destruir() }
//   meta de una insignia: {tipo:"insignia", prioridad, clave, fila, anillo, radioKm, mayor, chip, tooltip}
//   meta de un disco:     {tipo:"disco", prioridad, codigo, departamento, clase, rotulo (texto), zIndex}
//   meta de un río:       {tipo:"rio", fuerte, vigilado, prioridad, departamento, rotulo, rotuloCorto}
//                         (rotulo «río · estado medida», rotuloCorto «río · estado»: el rótulo se dibuja
//                         en dos líneas, el río arriba y lo demás abajo; colocar.js anchoRotuloRio)
//   meta de un rombo:     {tipo:"rombo", prioridad} (ícono de 24x24 con su contenido en .inc)

// Escala por zoom: país (todo como puntos), región y local (íconos más grandes, con nombres).
export const escalaDeZoom = (z) => (z <= 6 ? "pais" : z <= 8 ? "region" : "local");
// Banda de zoom para los trazos de los ríos resaltados y sus zonas (estilos/mapa.css:
// [data-zoom-banda]): grosor del halo y del cauce, nombre sobre la línea desde z13, polígonos de la
// zona desde z13 (con el mapa más alejado, el aura), faja marginal desde z14.
export const bandaDeZoom = (z) => (z <= 11 ? "z10" : z <= 12 ? "z12" : z <= 13 ? "z13" : z <= 15 ? "z14" : "z16");

// Tamaño de las cajas por escala: el de los dibujos de estilos/mapa.css ([data-escala]).
// insignia de un aviso: cuadrado de 28 px (22 en vista país)
const TAM_INSIGNIA = { pais: 22, region: 28, local: 28 };
// su chip ("24 h", "2 avisos"): empieza 3 px debajo del cuadrado, mide 15 de alto y es más ancho que
// él (11 px, con 5 de relleno a cada lado y su borde)
const ALTO_CHIP = 18;
const anchoChip = (texto) => anchoRotulo(texto, 11) + 4;
const CHIP_JUNTOS = "2 avisos"; // el de 2 a 9 avisos mide lo mismo (cifras tabulares)
// las estaciones (.mk, 24 px) se achican con el mapa alejado (el mismo `scale` del CSS)
const ESCALA_MK = { pais: 0.5, region: 0.75, local: 1 };
// disco del pronóstico (un punto en vista país); el de "sin lluvia", más chico; el de tu localidad,
// en vista país, un punto de 10 px (con su aro azul marino)
const TAM_DISCO = { pais: 8, region: 24, local: 28 };
const TAM_SECO = { pais: 5, region: 20, local: 24 };
const TAM_TUYA_PAIS = 10;
// disco de un río (map/marcadores.js iconoRio); en vista país es un punto de 9 px y cuenta 10, la
// medida con la que su rótulo queda a 11 px del centro (--sep) o a 9 arriba y abajo (--sepv)
const TAM_RIO = { pais: 10, region: 20, local: 26 };
// rótulos: el de una localidad es una línea de 16 px; el de un río, dos de 14 (el río; su estado y su
// medida). En alerta o emergencia el del río va en una placa: 8 px más a cada lado y 3 arriba y abajo.
const ALTO_ROTULO = 16;
const ALTO_ROTULO_RIO = 28;
const PLACA = { w: 16, h: 6 };
// rombo de un desborde pasado: 11 px girados 45 grados
const TAM_ROMBO = 16;
// una insignia de una parte chica (no la más grande del aviso) se oculta si su círculo mide menos de esto
const RADIO_MIN_PX = 14;
// lugares alternativos de una insignia tapada: 8 direcciones a 44 px, dentro de su zona
const PASO = 44;
const DIAG = Math.round(PASO * Math.SQRT1_2);
const DIRECCIONES = [
  [0, -PASO], [PASO, 0], [0, PASO], [-PASO, 0],
  [DIAG, -DIAG], [DIAG, DIAG], [-DIAG, DIAG], [-DIAG, -DIAG],
];
const Z_TUYA = 900;
const Z_PUNTO = -1000;
const Z_RIO_FUERTE = 950;
// lo que tapa el mapa (chips y paneles con data-tapa-mapa: pages/Mapa.jsx, HojaZona, LayersPanel) y los
// botones de zoom
const TAPA_MAPA = "[data-tapa-mapa], .leaflet-control-zoom";

const metrosPorPixel = (lat, zoom) => (156543.03 * Math.cos((lat * Math.PI) / 180)) / 2 ** zoom;

export function crearAcomodo(map) {
  const capas = new Map(); // id de la capa -> { entradas: Set<{marker, meta}>, api }
  let usuario = null;
  let cuadro = 0;

  const recalcular = () => {
    if (cuadro) return;
    cuadro = requestAnimationFrame(() => {
      cuadro = 0;
      aplicar();
    });
  };
  const EVENTOS = "zoomend moveend layeradd layerremove";
  map.on(EVENTOS, recalcular);
  // si un panel o el mapa cambian de tamaño (p. ej. el panel se pliega), se vuelven a leer sus
  // cajas y se acomoda de nuevo
  let cajasUi = null; // { els, cajas } de la última lectura
  const observados = new WeakSet();
  const ro =
    typeof ResizeObserver === "function"
      ? new ResizeObserver(() => {
          cajasUi = null;
          recalcular();
        })
      : null;
  ro?.observe(map.getContainer());

  // Cajas de la interfaz sobre el mapa, en píxeles del mapa (con 6 px de aire). Leerlas obliga al
  // navegador a calcular en ese momento el diseño de toda la página (con cientos de marcadores
  // recién movidos es lo más caro de cada vuelta): se guardan hasta que cambie qué elementos hay
  // o el tamaño de alguno (ResizeObserver).
  function obstaculos() {
    const els = [...document.querySelectorAll(TAPA_MAPA)];
    if (ro && cajasUi && cajasUi.els.length === els.length && cajasUi.els.every((e, i) => e === els[i])) return cajasUi.cajas;
    const m = map.getContainer().getBoundingClientRect();
    const out = [];
    for (const el of els) {
      if (ro && !observados.has(el)) {
        observados.add(el);
        ro.observe(el);
      }
      const r = el.getBoundingClientRect();
      if (!r.width || !r.height || r.right < m.left || r.left > m.right || r.bottom < m.top || r.top > m.bottom) continue;
      out.push({ x: (r.left + r.right) / 2 - m.left, y: (r.top + r.bottom) / 2 - m.top, w: r.width + 12, h: r.height + 12 });
    }
    cajasUi = { els, cajas: out };
    return out;
  }
  const bajo = (x, y, obs) => obs.some((o) => Math.abs(x - o.x) < o.w / 2 && Math.abs(y - o.y) < o.h / 2);

  // Cajas de los marcadores de las otras capas a la vista, en píxeles del mapa, sin leer el DOM:
  // de su posición y del tamaño y el ancla de su ícono (o del radio de un círculo de radio fijo).
  function fijos(propios, tam) {
    const out = [];
    const zoom = map.getZoom();
    map.eachLayer((l) => {
      if (propios.has(l)) return;
      let w;
      let h;
      let p;
      if (l instanceof L.Marker) {
        const o = l.options.icon?.options ?? {};
        // los desbordes y los lugares de los avisos no se ven con el mapa alejado (estilos/mapa.css)
        if (zoom <= 11 && /\bmk-(inc|lugar)\b/.test(o.className ?? "")) return;
        const s = L.point(o.iconSize ?? [12, 12]);
        if (!s.x || !s.y) return;
        const a = o.iconAnchor ? L.point(o.iconAnchor) : s.divideBy(2);
        p = map.latLngToContainerPoint(l.getLatLng()).subtract(a).add(s.divideBy(2));
        const k = /class="mk[\s"]/.test(o.html ?? "") ? ESCALA_MK[escalaDeZoom(zoom)] : 1;
        [w, h] = [s.x * k, s.y * k];
      } else if (l instanceof L.CircleMarker && !(l instanceof L.Circle)) {
        p = map.latLngToContainerPoint(l.getLatLng());
        w = h = 2 * l.getRadius();
      } else return;
      if (p.x < -w || p.y < -h || p.x > tam.x + w || p.y > tam.y + h) return;
      out.push({ x: p.x, y: p.y, w, h });
    });
    return out;
  }

  function capa(id) {
    if (!capas.has(id)) {
      const entradas = new Set();
      const api = {
        registrar(marker, meta) {
          entradas.add({ marker, meta });
          recalcular();
        },
        limpiar() {
          entradas.clear();
        },
      };
      capas.set(id, { entradas, api });
    }
    return capas.get(id).api;
  }

  // Insignia que sigue a la vista: si su ancla quedó fuera de la pantalla (o bajo un panel) pero
  // su zona sigue a la vista, se muestra en el punto de la zona (fuera de los paneles) más cercano
  // a la parte de arriba al centro. false = no se ve (su zona tampoco está a la vista).
  function seguirVista({ marker, meta }, tam, vista, obs) {
    const ancla = meta.ancla0 ?? marker.getLatLng();
    const restaurar = () => {
      if (meta.ancla0) marker.setLatLng(meta.ancla0);
      meta.ancla0 = null;
    };
    const p = map.latLngToContainerPoint(ancla);
    // bajo un panel cuenta como fuera de la vista
    const adentro = p.x >= 0 && p.y >= 0 && p.x <= tam.x && p.y <= tam.y && !bajo(p.x, p.y, obs);
    let mejor = null;
    if (!adentro && meta.anillo) {
      const [o, s, e, n] = (meta.cajaAnillo ??= cajaDeAnillo(meta.anillo));
      const toca = o <= vista.getEast() && e >= vista.getWest() && s <= vista.getNorth() && n >= vista.getSouth();
      let dMejor = Infinity;
      // grilla de 6x6 dentro de la vista (con 15% de margen)
      for (let i = 0; toca && i < 6; i++) {
        for (let j = 0; j < 6; j++) {
          const x = tam.x * (0.15 + (0.7 * i) / 5);
          const y = tam.y * (0.15 + (0.7 * j) / 5);
          if (bajo(x, y, obs)) continue;
          const ll = map.containerPointToLatLng([x, y]);
          if (!dentroDeAnillo(ll.lng, ll.lat, meta.anillo)) continue;
          const d = (x - tam.x * 0.5) ** 2 + (y - tam.y * 0.35) ** 2;
          if (d < dMejor) {
            dMejor = d;
            mejor = ll;
          }
        }
      }
    }
    if (!mejor) {
      restaurar();
      return adentro;
    }
    meta.ancla0 = ancla;
    marker.setLatLng(mejor);
    return true;
  }

  const candidatos = (meta, p) =>
    meta.anillo
      ? DIRECCIONES.filter(([dx, dy]) => {
          const ll = map.containerPointToLatLng([p.x + dx, p.y + dy]);
          return dentroDeAnillo(ll.lng, ll.lat, meta.anillo);
        }).map(([dx, dy]) => ({ dx, dy }))
      : [];

  function pintar({ marker, meta }, r, tuya = false) {
    const el = marker.getElement();
    const raiz = el?.firstElementChild;
    if (!raiz) return;
    const oculto = r.estado === "oculto" || r.estado === "fusionado";
    meta.corrido = { dx: r.dx, dy: r.dy };
    // solo se escribe si cambió (o si Leaflet rehízo el ícono al volver a encender la capa):
    // cada escritura obliga a recalcular el estilo de ese marcador
    const clave = `${r.estado}|${r.dx}|${r.dy}|${r.rotulo}|${tuya}`;
    if (meta.pintado?.el === el && meta.pintado.clave === clave) return;
    meta.pintado = { el, clave };
    raiz.style.setProperty("--dx", `${r.dx}px`);
    raiz.style.setProperty("--dy", `${r.dy}px`);
    raiz.classList.toggle("es-oculto", oculto);
    raiz.classList.toggle("es-punto", r.estado === "punto");
    raiz.classList.toggle("con-rot", Boolean(r.rotulo));
    raiz.classList.toggle("rot-izq", r.rotulo === "izq");
    raiz.classList.toggle("rot-arr", r.rotulo === "arr");
    raiz.classList.toggle("rot-aba", r.rotulo === "aba");
    el.tabIndex = oculto ? -1 : 0; // lo que no se ve no se alcanza con el teclado
    if (oculto) marker.closeTooltip();
    let z = null;
    if (meta.tipo === "disco") {
      raiz.classList.toggle("tuya", tuya);
      // tu localidad encima de todo; un punto, debajo de los marcadores de las otras capas (una
      // estación no queda con un punto encima)
      z = tuya ? Z_TUYA : r.estado === "punto" ? Z_PUNTO : meta.zIndex ?? 0;
    } else if (meta.tipo === "rio") {
      // un río en alerta o emergencia, encima de todo; uno que quedó como punto, debajo
      z = meta.fuerte ? Z_RIO_FUERTE : r.estado === "punto" ? Z_PUNTO : 0;
    } else if (meta.tipo === "rombo") {
      // corrido: una línea fina une el rombo con su punto (estilos/mapa.css .inc-linea)
      raiz.style.setProperty("--len", `${Math.hypot(r.dx, r.dy)}px`);
      raiz.style.setProperty("--ang", `${Math.atan2(-r.dy, -r.dx)}rad`);
      raiz.classList.toggle("corrido", Boolean(r.dx || r.dy));
    }
    if (z != null && meta.z !== z) {
      meta.z = z;
      marker.setZIndexOffset(z);
    }
  }

  // Insignia sobreviviente: el chip dice "N avisos" si junta 2 o más avisos distintos; si no, el suyo.
  function juntar({ marker, meta }, fusionados) {
    meta.juntos = fusionados;
    const claves = new Set([meta.clave, ...fusionados.map((m) => m.clave)]);
    const chip = claves.size >= 2 ? `${claves.size} avisos` : meta.chip ?? "";
    const tooltip = claves.size >= 2 ? tooltipJuntos(claves.size) : meta.tooltip;
    const el = marker.getElement();
    const span = el?.querySelector(".ins-chip");
    if (span && span.textContent !== chip) span.textContent = chip;
    if (tooltip && marker.getTooltip()?.getContent() !== tooltip) {
      marker.setTooltipContent(tooltip);
      el?.setAttribute("aria-label", tooltip);
    }
  }

  function aplicar() {
    if (!map._loaded) return;
    const zoom = map.getZoom();
    const escala = escalaDeZoom(zoom);
    const tam = map.getSize();
    const vista = map.getBounds();
    const holgura = vista.pad(0.1);
    const obs = obstaculos();
    const items = [];
    const porId = new Map();
    const ocultas = [];
    const propios = new Set();
    let n = 0;
    for (const { entradas } of capas.values()) {
      for (const e of entradas) {
        const { marker, meta } = e;
        propios.add(marker);
        if (!marker._map) continue;
        const id = `m${n++}`;
        if (meta.tipo === "insignia") {
          const ll0 = meta.ancla0 ?? marker.getLatLng();
          const chica = !meta.mayor && (meta.radioKm * 1000) / metrosPorPixel(ll0.lat, zoom) < RADIO_MIN_PX;
          if (chica || !seguirVista(e, tam, vista, obs)) {
            ocultas.push(e);
            continue;
          }
          const p = map.latLngToContainerPoint(marker.getLatLng());
          const t = TAM_INSIGNIA[escala];
          const chip = meta.chip ? ALTO_CHIP : 0;
          items.push({
            id, x: p.x, y: p.y + chip / 2, w: meta.chip ? Math.max(t, anchoChip(meta.chip)) : t, h: t + chip,
            prioridad: meta.prioridad, tipo: "insignia", clave: meta.clave, candidatos: candidatos(meta, p),
            // si junta otro aviso, el chip pasa a "N avisos" (juntar): map/colocar.js le agranda la caja
            chipJunto: { w: anchoChip(CHIP_JUNTOS), h: meta.chip ? 0 : ALTO_CHIP },
          });
        } else if (meta.tipo === "rio") {
          const ll = marker.getLatLng();
          if (!holgura.contains(ll)) continue;
          const p = map.latLngToContainerPoint(ll);
          const deTuZona = Boolean(usuario?.departamento) && meta.departamento === usuario.departamento;
          const local = escala === "local";
          // la medida solo se ve a escala local (estilos/mapa.css .rio-rot .v); en alerta o emergencia
          // siempre hay rótulo
          const texto = local ? meta.rotulo : meta.rotuloCorto ?? meta.rotulo;
          const conRotulo = local || meta.fuerte || (escala === "region" && deTuZona);
          const t = TAM_RIO[escala];
          const placa = meta.fuerte ? PLACA : { w: 0, h: 0 };
          items.push({
            id, x: p.x, y: p.y, w: t, h: t, tipo: "rio", fuerte: Boolean(meta.fuerte), vigilado: Boolean(meta.vigilado),
            prioridad: meta.prioridad + (deTuZona ? 1 : 0),
            rotulo: conRotulo && texto ? { w: anchoRotuloRio(texto) + placa.w, h: ALTO_ROTULO_RIO + placa.h } : null,
          });
        } else if (meta.tipo === "rombo") {
          // con el mapa alejado (zoom 11 o menos) no se ven (estilos/mapa.css)
          const ll = marker.getLatLng();
          if (zoom <= 11 || !holgura.contains(ll)) continue;
          const p = map.latLngToContainerPoint(ll);
          items.push({ id, x: p.x, y: p.y, w: TAM_ROMBO, h: TAM_ROMBO, tipo: "rombo", prioridad: meta.prioridad });
        } else {
          const ll = marker.getLatLng();
          if (!holgura.contains(ll)) continue;
          const p = map.latLngToContainerPoint(ll);
          const tuya = Boolean(usuario?.codigo) && meta.codigo === usuario.codigo;
          const deTuZona = Boolean(usuario?.departamento) && meta.departamento === usuario.departamento;
          const conRotulo = tuya || escala === "local" || (escala === "region" && deTuZona);
          const t = tuya && escala === "pais" ? TAM_TUYA_PAIS : (meta.clase === "seco" ? TAM_SECO : TAM_DISCO)[escala];
          items.push({
            id, x: p.x, y: p.y, w: t, h: t,
            prioridad: meta.prioridad + (deTuZona ? 1 : 0), // a igual clase, primero los de tu departamento
            tipo: tuya ? "usuario" : "disco",
            rotulo: conRotulo && meta.rotulo ? { w: anchoRotulo(meta.rotulo), h: ALTO_ROTULO } : null,
          });
        }
        porId.set(id, e);
      }
    }
    const res = colocar(items, { ancho: tam.x, obstaculos: obs, fijos: items.length ? fijos(propios, tam) : [] });
    for (const e of ocultas) pintar(e, { estado: "oculto", dx: 0, dy: 0, rotulo: null });
    for (const it of items) {
      const e = porId.get(it.id);
      const r = res.get(it.id);
      pintar(e, r, it.tipo === "usuario");
      if (it.tipo === "insignia" && r.estado === "visible") juntar(e, r.fusionados.map((f) => porId.get(f).meta));
    }
  }

  return {
    capa,
    usuario(u) {
      usuario = u;
      recalcular();
    },
    recalcular,
    destruir() {
      cancelAnimationFrame(cuadro);
      map.off(EVENTOS, recalcular);
      ro?.disconnect();
    },
  };
}
