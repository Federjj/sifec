// Nombres de departamento comparables: sin tildes, sin mayúsculas ni espacios de más, y con los alias
// que usan algunas fuentes ("LIMA METROPOLITANA", "PROV. CONST. DEL CALLAO"). Hoy todas las fuentes
// traen los nombres canónicos (backend/ingesta/departamentos.py), pero la web comparaba con === y la
// app Android sin tildes: con claveDepto las dos comparan igual. Módulo puro (node --test).

const ALIAS = new Map([
  ["lima metropolitana", "lima"],
  ["lima provincias", "lima"],
  ["lima region", "lima"],
  ["region lima", "lima"],
  ["prov. const. del callao", "callao"],
  ["provincia constitucional del callao", "callao"],
]);

// "Áncash" -> "ancash", "  SAN MARTÍN " -> "san martin", "LIMA METROPOLITANA" -> "lima". "" sin nombre.
export function claveDepto(nombre) {
  if (nombre == null) return "";
  const k = String(nombre)
    .normalize("NFD")
    .replace(/\p{M}/gu, "")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
  return ALIAS.get(k) ?? k;
}

// Si dos nombres son el mismo departamento (dos vacíos no lo son).
export function mismoDepto(a, b) {
  const k = claveDepto(a);
  return k !== "" && k === claveDepto(b);
}

// "Huánuco, Loreto, San Martín" (rio_cauce_mapa.departamento de un río que cruza varios) -> claves.
export function clavesDeptos(texto) {
  return String(texto ?? "")
    .split(",")
    .map(claveDepto)
    .filter(Boolean);
}
