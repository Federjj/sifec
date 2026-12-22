// Carga y dibujo de una capa del mapa (components/MapView.jsx): pide los datos (layer.load), los dibuja
// (layer.render) y avisa su nota y su estado. Sin React ni Leaflet: lo prueba cargaCapa.test.js con node
// --test (el grupo es un L.layerGroup: clearLayers y getLayers; el mapa, el de Leaflet: hasLayer).
//
// `ctx` lo arma MapView: { map, groups, acomodo, cargadas, ultimaCarga, opcionCargada, huella, turno, dibujo,
// timers, opciones, estado, vivo, nota(id, texto), marcar(id, estado) }.
//   turno   por capa, la carga más reciente: solo ella dibuja o dice que falló
//   dibujo  por capa, el turno de la carga cuyo dibujo está a la vista: el `avisar` que recibió su render sigue
//           llegando mientras ese dibujo siga a la vista. Una recarga con los mismos datos no lo cambia (no
//           vuelve a dibujar): antes el `avisar` se ataba al turno, que sube con cada recarga, y desde la primera
//           recarga sin cambios la nota de la capa dejaba de seguir la vista (la de las zonas de los ríos decía
//           los ríos de la vista de hace 5 minutos)
//   huella  por capa, la de los datos dibujados (huellaDe); null tras una falla: la próxima carga buena vuelve a
//           dibujar aunque traiga lo mismo, y su nota reemplaza a la de la falla

export const REINTENTOS_MS = [5_000, 15_000, 60_000];

// Un refresco que trae exactamente los mismos datos no vuelve a dibujar la capa: rehacer los 130
// discos de los ríos o los 236 del pronóstico cada 10 o 30 min costaba ~100 ms de tirón (y cerraba
// el popup abierto) aunque nada hubiera cambiado. La huella es el JSON de los datos (incluye todo lo
// que pinta: valor, estado, fechas...); por encima de HUELLA_MAX se redibuja siempre (el JSON
// costaría más que el dibujo).
export const HUELLA_MAX = 400_000;
export function huellaDe(datos, opcion) {
  try {
    const j = JSON.stringify(datos);
    return j.length > HUELLA_MAX ? null : `${opcion ?? ""}|${j}`;
  } catch {
    return null;
  }
}

// Carga la capa `layer` (la primera vez, cada refreshMs, al cambiar su opción o con "Reintentar"); si falla,
// reintenta a los 5 s, 15 s y 60 s (`intento`: cuántos van).
export function cargar(ctx, layer, intento = 0) {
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
    delete ctx.dibujo[layer.id]; // lo de la opción anterior ya no está a la vista: su nota no vuelve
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
        // lo mismo que ya está dibujado: queda a la vista y su `avisar` sigue llegando (ctx.dibujo no cambia)
        ctx.marcar(layer.id, "listo");
        return;
      }
      acomodo.limpiar();
      group.clearLayers();
      ctx.dibujo[layer.id] = turno; // antes de render: una capa puede avisar mientras dibuja
      const avisar = (texto) => ctx.vivo && ctx.dibujo[layer.id] === turno && ctx.nota(layer.id, texto);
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
        // la nota de la falla no la tapa el dibujo que quedó (su `avisar` ya no llega; el panel de capas la
        // muestra como falla con "Reintentar") y la próxima carga buena vuelve a dibujar aunque traiga lo mismo
        delete ctx.dibujo[layer.id];
        if (atrasada) ctx.huella[layer.id] = null;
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
