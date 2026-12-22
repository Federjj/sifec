import { AGUA_HEX, NIVEL_HEX, PASADO_HEX, SOBRE_HEX, TINTA_HEX } from "./src/map/palette.js";

/** @type {import('tailwindcss').Config} */
export default {
  darkMode: ["class"],
  content: ["./index.html", "./src/**/*.{js,jsx}"],
  theme: {
    extend: {
      // Geist autoalojada (@fontsource/geist, solo 400, 500 y 600: src/index.css); sin Inter.
      fontFamily: {
        sans: ['"Geist"', "system-ui", "sans-serif"],
      },
      colors: {
        border: "hsl(var(--border))",
        input: "hsl(var(--input))",
        ring: "hsl(var(--ring))",
        background: "hsl(var(--background))",
        foreground: "hsl(var(--foreground))",
        primary: {
          DEFAULT: "hsl(var(--primary))",
          foreground: "hsl(var(--primary-foreground))",
        },
        secondary: {
          DEFAULT: "hsl(var(--secondary))",
          foreground: "hsl(var(--secondary-foreground))",
        },
        destructive: {
          DEFAULT: "hsl(var(--destructive))",
          foreground: "hsl(var(--destructive-foreground))",
        },
        muted: {
          DEFAULT: "hsl(var(--muted))",
          foreground: "hsl(var(--muted-foreground))",
        },
        accent: {
          DEFAULT: "hsl(var(--accent))",
          foreground: "hsl(var(--accent-foreground))",
        },
        popover: {
          DEFAULT: "hsl(var(--popover))",
          foreground: "hsl(var(--popover-foreground))",
        },
        card: {
          DEFAULT: "hsl(var(--card))",
          foreground: "hsl(var(--card-foreground))",
        },
        // Niveles de peligro (el relleno y su tinta para texto) y el azul del agua: los de
        // map/palette.js, para que el mapa, los paneles y los gráficos digan lo mismo.
        nivel: NIVEL_HEX,
        tinta: TINTA_HEX,
        sobre: SOBRE_HEX,
        pasado: PASADO_HEX,
        agua: { DEFAULT: AGUA_HEX.base, tinta: AGUA_HEX.tinta, suave: AGUA_HEX.suave, afluente: AGUA_HEX.afluente },
      },
      // Radios anidados: el de adentro es el de afuera menos el relleno (tarjeta 14, fila 10, tecla 6).
      borderRadius: {
        xl: "calc(var(--radius) + 4px)",
        lg: "var(--radius)",
        md: "calc(var(--radius) - 2px)",
        sm: "calc(var(--radius) - 4px)",
      },
      // Profundidad: superficies sólidas con una línea fina (.sup-*, index.css) y una sombra corta.
      //   chica: lo que se apoya en un panel (la pastilla activa de un selector)
      //   flota: controles sobre el mapa
      //   panel: lo que tapa a otra cosa (hojas, menús, capas, El Niño)
      boxShadow: {
        chica: "0 1px 2px rgba(0, 0, 0, 0.06)",
        flota: "0 1px 2px rgba(0, 0, 0, 0.05), 0 2px 8px rgba(0, 0, 0, 0.06)",
        panel: "0 1px 2px rgba(0, 0, 0, 0.04), 0 8px 24px rgba(0, 0, 0, 0.08)",
      },
      // Una sola curva para todo lo que se mueve (la misma que --ease en index.css): `transition`,
      // `transition-colors` y compañía la usan sin escribirla. duration-rapida y duration-base
      // siguen a --dur-rapida (150 ms) y --dur-base (320 ms), que valen 0 con movimiento reducido.
      transitionTimingFunction: {
        DEFAULT: "cubic-bezier(0.22, 1, 0.36, 1)",
      },
      transitionDuration: {
        rapida: "var(--dur-rapida)",
        base: "var(--dur-base)",
      },
      // Barra lateral, columna de la página o de "Tu zona" junto al mapa (la misma medida para las dos:
      // al cambiar de sección el mapa no se corre)
      width: {
        barra: "14.5rem",
        riel: "4rem",
        columna: "24rem",
        "columna-xl": "26rem",
      },
      keyframes: {
        "accordion-down": {
          from: { height: "0" },
          to: { height: "var(--radix-accordion-content-height)" },
        },
        "accordion-up": {
          from: { height: "var(--radix-accordion-content-height)" },
          to: { height: "0" },
        },
      },
      animation: {
        "accordion-down": "accordion-down 200ms cubic-bezier(0.22, 1, 0.36, 1)",
        "accordion-up": "accordion-up 200ms cubic-bezier(0.22, 1, 0.36, 1)",
      },
    },
  },
  plugins: [require("tailwindcss-animate")],
};
