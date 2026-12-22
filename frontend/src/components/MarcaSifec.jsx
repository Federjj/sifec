// La marca de SIFEC, la misma del ícono de la web (public/iconos/icono-512.png) y de la cáscara de
// index.html: una gota blanca sobre un cuadrado azul marino, con el agua azul adentro. Plana, sin
// degradados, brillos ni sombras. Dibujada en SVG (32 x 32) para que se vea nítida a cualquier tamaño.
// Decorativa: el nombre "SIFEC" va al lado como texto.
//   tamano   lado en px (32 por defecto)
// Los colores son los del ícono, no los de map/palette.js: si cambian, cambiar también el PNG y la
// cáscara de index.html.
const MARINO = "#1E3A8A"; // --primary de index.css
const AGUA = "#2563EB";

export default function MarcaSifec({ tamano = 32, className }) {
  return (
    <svg
      width={tamano}
      height={tamano}
      viewBox="0 0 32 32"
      aria-hidden="true"
      focusable="false"
      className={className}
    >
      <rect width="32" height="32" rx="8" fill={MARINO} />
      {/* la gota: punta arriba y un círculo de radio 6,75 abajo */}
      <path d="M16 6.5 L21.53 14.38 A6.75 6.75 0 1 1 10.47 14.38 Z" fill="#fff" />
      {/* el hueco azul marino de la gota (deja la punta blanca) */}
      <circle cx="16" cy="19.4" r="5.9" fill={MARINO} />
      {/* el agua con su ola, dentro del hueco */}
      <path
        d="M10.19 20.4 C11.5 19.6 12.3 19.9 13.1 20.1 C14.3 20.5 15.1 21.5 16.35 21.5 C17.6 21.5 18.4 20.2 19.65 20.1 C20.5 20.05 21.2 20.2 21.81 20.4 A5.9 5.9 0 0 1 10.19 20.4 Z"
        fill={AGUA}
      />
    </svg>
  );
}
