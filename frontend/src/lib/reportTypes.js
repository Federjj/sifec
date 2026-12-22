// Tipos de reporte ciudadano (estilo Waze). Única fuente de la taxonomía en el
// frontend: los ids y subtipos deben coincidir con el CHECK de report.tipo y
// report.subtipo en la BD (supabase/migrations/20260922191903_comunidad_uuid_y_permisos.sql).
// Los colores solo distinguen el tipo (el ícono lo dice): ninguno es verde, amarillo, naranja ni rojo de
// los niveles, para que un bache no se lea como una alerta.
export const REPORT_TYPES = [
  { id: "inundacion", label: "Inundación", color: "#2563A8" },
  { id: "huayco", label: "Huayco o deslizamiento", color: "#85573B" },
  { id: "lluvia_intensa", label: "Lluvia intensa", color: "#2B7F98" },
  { id: "via_bloqueada", label: "Vía bloqueada", color: "#3F3F46" },
  {
    id: "atasco",
    label: "Atasco",
    color: "#75609C",
    subtipos: [
      { id: "leve", label: "Leve" },
      { id: "moderado", label: "Moderado" },
      { id: "detenido", label: "Detenido" },
    ],
  },
  { id: "bache", label: "Bache", color: "#6E6A5E" },
  { id: "accidente", label: "Accidente", color: "#96365A" },
  { id: "otro", label: "Otro", color: "#71717A" },
];

export const REPORT_TYPE = Object.fromEntries(REPORT_TYPES.map((t) => [t.id, t]));

// Color del ícono sobre el círculo de color del tipo: blanco, salvo en los colores claros (cian,
// amarillo, naranja), donde el blanco no llega a 3:1 y va el gris oscuro de los textos sobre relleno
// (#1F2937). Se elige el de más contraste (WCAG).
const OSCURO = "#1F2937";
function luminancia(hex) {
  const m = /^#?([0-9a-f]{6})$/i.exec(String(hex ?? ""));
  if (!m) return null;
  const canal = (i) => {
    const v = parseInt(m[1].slice(i, i + 2), 16) / 255;
    return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * canal(0) + 0.7152 * canal(2) + 0.0722 * canal(4);
}
export function tintaSobre(hex) {
  const l = luminancia(hex);
  if (l == null) return "#FFFFFF";
  const contraste = (a, b) => (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  return contraste(l, 1) >= contraste(l, luminancia(OSCURO)) ? "#FFFFFF" : OSCURO;
}
