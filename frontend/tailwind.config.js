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
        // Niveles semanticos de SIFEC (semaforo de alerta) + capas.
        // Paleta propia del equipo (no los colores por defecto).
        nivel: {
          normal: "#3BEB40",
          aviso: "#EBEB3B",
          alerta: "#F58E27",
          emergencia: "#DB0404",
        },
        // Tinta del nivel: la palabra o el ícono del nivel sobre fondo claro (contraste >= 4,5:1).
        // Los rellenos de `nivel` son para discos, franjas, barras y áreas del mapa, nunca para texto.
        // Mismos valores que TONOS.<nivel>.tinta (lib/zonaAhora.js) y --nv-tinta (index.css).
        tinta: {
          normal: "#15803D",
          aviso: "#A16207",
          alerta: "#C2410C",
          emergencia: "#B91C1C",
          sin_dato: "#6B7280",
        },
        met: "#3BA5EB",
        hid: "#3B3BEB",
        // Paleta cruda por si se necesita directo
        marca: {
          naranja: "#F58E27",
          amarillo: "#F7FC5F",
          rojo: "#DB0404",
          verde: "#3BEB40",
          celeste: "#3BA5EB",
          celesteclaro: "#95CEF4",
          azul: "#3B3BEB",
          cian: "#3BEBEB",
        },
      },
      borderRadius: {
        lg: "var(--radius)",
        md: "calc(var(--radius) - 2px)",
        sm: "calc(var(--radius) - 4px)",
      },
      // Profundidad sin vidrio: superficies sólidas (bg-card) con una sombra corta.
      //   flota: controles sobre el mapa (chips, selector de ciudad, botones de herramientas)
      //   panel: hojas y paneles (hoja de "Tu zona ahora", capas, El Niño, bienvenida del GPS)
      boxShadow: {
        flota: "0 1px 2px rgba(0, 0, 0, 0.05), 0 4px 12px rgba(0, 0, 0, 0.08)",
        panel: "0 8px 24px rgba(0, 0, 0, 0.08)",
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
