import test from "node:test";
import assert from "node:assert/strict";
import { cn } from "./utils.js";

test("cn: las sombras propias (flota, panel) se reemplazan como cualquier sombra", () => {
  assert.equal(cn("shadow-flota", "shadow-none"), "shadow-none");
  assert.equal(cn("shadow-sm", "shadow-panel"), "shadow-panel");
  assert.equal(cn("shadow-panel", "shadow-flota"), "shadow-flota");
  // el color de la sombra es otro grupo: se queda
  assert.equal(cn("shadow-flota", "shadow-black/20"), "shadow-flota shadow-black/20");
});

test("cn: las duraciones propias (rapida, base) se reemplazan como cualquier duración", () => {
  assert.equal(cn("duration-rapida", "duration-300"), "duration-300");
  assert.equal(cn("duration-200", "duration-base"), "duration-base");
  assert.equal(cn("transition-opacity duration-rapida", "duration-base"), "transition-opacity duration-base");
});

test("cn: las tintas del semáforo son colores de texto (no tamaños)", () => {
  assert.equal(cn("text-sm text-foreground", "text-tinta-emergencia"), "text-sm text-tinta-emergencia");
  assert.equal(cn("text-tinta-aviso", "text-xs"), "text-tinta-aviso text-xs");
});

test("cn: lo de siempre (clsx + tailwind-merge)", () => {
  assert.equal(cn("px-2 py-1", false && "hidden", { "bg-card": true }, "px-4"), "py-1 bg-card px-4");
});
