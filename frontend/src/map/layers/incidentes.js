import L from "leaflet";
import { TriangleAlert } from "lucide-react";
import { getReportesVigentes } from "@/lib/queries";
import { REPORT_TYPE, REPORT_TYPES } from "@/lib/reportTypes";
import { horaPeru } from "@/lib/tiempo";
import { SVG, escapeHtml, markerIcon, popupHtml } from "../markers";

const ESTADO = { sin_confirmar: "Sin confirmar", confirmado: "Confirmado", descartado: "Descartado" };

// Reportes ciudadanos vigentes (tabla report): una gota del color de su tipo (estilos/mapa.css .mkpin;
// lib/reportTypes.js, colores lejos de los de los niveles). Un reporte descartado por la comunidad se
// sigue viendo, pero atenuado.
export default {
  id: "inc",
  grupo: "Comunidad",
  label: "Reportes ciudadanos",
  Icon: TriangleAlert,
  defaultVisible: true,
  refreshMs: 2 * 60_000,
  legend: REPORT_TYPES.map(({ color, label }) => ({ color, label, gota: true })),
  load: getReportesVigentes,
  render(group, reportes) {
    for (const r of reportes) {
      if (r.lat == null || r.lon == null) continue;
      const tipo = REPORT_TYPE[r.tipo] ?? REPORT_TYPE.otro;
      const subtipo = tipo.subtipos?.find((s) => s.id === r.subtipo)?.label;
      const titulo = subtipo ? `${tipo.label} ${subtipo.toLowerCase()}` : tipo.label;
      // nombre accesible de la gota: «Reporte ciudadano: inundación, sin confirmar»
      const etiqueta = [`Reporte ciudadano: ${titulo.toLowerCase()}`, ESTADO[r.estado]?.toLowerCase()].filter(Boolean).join(", ");
      L.marker([r.lat, r.lon], {
        icon: markerIcon(tipo.color, SVG[tipo.id] ?? SVG.otro, { forma: "gota" }),
        opacity: r.estado === "descartado" ? 0.45 : 1,
        keyboard: true,
      })
        .on("add", (e) => e.target.getElement()?.setAttribute("aria-label", etiqueta))
        .bindPopup(
          popupHtml({
            title: titulo,
            meta: [ESTADO[r.estado], `reportado ${horaPeru(r.creado_en)}`],
            filas: [
              ["A favor", r.likes],
              ["En contra", r.dislikes],
              ["Vence", horaPeru(r.expira_en)],
            ],
            nota: r.descripcion,
          }) +
            // detalle del reporte (/comunidad/:id, votos y comentarios); Mapa.jsx navega los
            // <a data-ruta> de los popups sin recargar la página
            `<div class="pop"><p class="enl"><a data-ruta href="/comunidad/${escapeHtml(encodeURIComponent(r.id))}">Ver detalle, votar y comentar</a></p></div>`
        )
        .addTo(group);
    }
  },
};
