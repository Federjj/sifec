import { ArrowDown, ArrowUp, Clock, Minus } from "lucide-react";
import { Rotulo } from "@/components/Rotulo";
import { cn } from "@/lib/utils";
import { useContador } from "@/hooks/useContador";
import { cifra, km as textoKm, num } from "@/lib/formato";
import { estadoConFrase, lecturaRio, minusculaInicial, textoRio, unidadRio } from "@/lib/lenguaje";
import { COLOR_ESTADO, anguloAguja, esNivel, escalaMedidor, puntoArco, trazoArco } from "@/lib/medidor";
import { diaLegible, horasDesde } from "@/lib/tiempo";
import { TONOS, delRio, estadoLectura, momentoLectura } from "@/lib/zonaAhora";
import { notaCuenca } from "@/lib/zonaRio";

// Medidor del caudal (o nivel) de la estación de ANA de un río vigilado frente a sus umbrales:
// un arco de 180 grados con los tramos verde (hasta el 80 % del nivel de alerta), ámbar, naranja
// (desde el nivel de alerta) y rojo (desde el de emergencia), las marcas "alerta 14" y
// "emergencia 18", un arco de progreso del color del estado y el número grande al centro. La
// escala y los tramos salen de lib/medidor.js (con prueba); los textos, de textoRio (lenguaje.js).
// Los props salen de zona.medidor (lib/zonaAhora.js calcularZona):
//   c        fila de caudal_actual de la estación (con `km`), o null si hoy no hay
//   rio      el río vigilado (nombre, estacion_ana)
//   estado   estadoZona del río (lib/zonaRio.js), si se tiene: con señales en la cuenca (aviso de
//            SENAMHI por lluvias, lluvia medida) va la línea "Cuenca: ..." debajo de la medición
//            (notaCuenca), con su enlace. La medición se etiqueta "Estación Mashcón (ANA): ..." para
//            que las dos cosas no se confundan: el río está bajo ahora y puede subir.
//   estacion qué estación de ANA es (la de tu tramo: la más cercana con nivel de alerta)
//   km       a cuántos km queda esa estación del punto de la tarjeta (la cabecera lo dice)
//   ultima   la última lectura del historial si la de hoy no sirve ({ ...fila, iso, texto }); el
//            medidor vacío dice de cuándo es y cuánto marcó
//   fresca   si la lectura vale hoy, con la misma ventana del titular (zona.medidor.fresca: 30 h, o 6 h
//            con ANA sin enviar datos); sin él, la regla de 30 h de estadoLectura
//   suelta   estación sin río trazado (el lago Titicaca)
//   viejo    true si la ingesta está atrasada (p.desactualizado): la hora de la lectura se resalta
// Solo una lectura vigente (la misma regla del titular: `fresca`) se dibuja como el estado de hoy;
// una más vieja deja el arco gris, el número en "—" y dice cuándo fue la última. El número no cuenta
// desde 0 al montar (useContador): siempre se ve el valor medido. La línea "Cuenca: ..." nombra
// también el aviso hidrológico de SENAMHI para el río (notaCuenca con conHidro).
const CX = 160;
const CY = 150;
const R = 120;
const GROSOR = 18;
const TENDENCIA = { Ascendente: ["subiendo", ArrowUp], Descendente: ["bajando", ArrowDown], Estable: ["estable", Minus] };
const DIA_MS = 86_400_000;
// el viewBox del medidor y lo que ocupa un rótulo de marca (12 px de fuente, el mínimo de la web:
// unos 7 px por carácter, de sobra, para saber si cabe antes del borde)
const ANCHO_SVG = 320;
const MARGEN = 4;
const LETRA_MARCA = 12;
const PX_CARACTER = 7;
// la palabra del estado va con la tinta de su nivel (texto legible sobre blanco); el arco, con el
// relleno del semáforo
const TINTA_ESTADO = {
  normal: TONOS.normal.tinta,
  atento: TONOS.aviso.tinta,
  alerta: TONOS.alerta.tinta,
  emergencia: TONOS.emergencia.tinta,
  sd: TONOS.sin_dato.tinta,
};
const PISTA = "hsl(var(--border))";
const TEXTO = "hsl(var(--foreground))";
const TEXTO_SUAVE = "hsl(var(--muted-foreground))";

// Marca "alerta 14" / "emergencia 18": una rayita por fuera del arco y el rótulo más afuera, hacia
// el lado que le toca. La escala (lib/medidor.js) pone la marca más alta al 80 % del arco, y ahí
// "emergencia 18" arrancaba en x~282 de 320 y se cortaba por el borde ("emergen"); un rótulo que no
// cabe en una línea va en dos (la palabra y el número), pegado al borde y por fuera del arco, con
// la rayita debajo. Cerca de arriba (fracción ~0,5) el rótulo no sube de y=10: no se corta por el
// borde superior.
function Marca({ m }) {
  const [x1, y1] = puntoArco(CX, CY, R + GROSOR / 2 + 2, m.fraccion);
  const [x2, y2] = puntoArco(CX, CY, R + GROSOR / 2 + 9, m.fraccion);
  const [tx, ty] = puntoArco(CX, CY, R + GROSOR / 2 + 22, m.fraccion);
  const izquierda = m.fraccion < 0.5;
  const ancho = m.texto.length * PX_CARACTER;
  const cabe = izquierda ? tx - ancho >= MARGEN : tx + ancho <= ANCHO_SVG - MARGEN;
  const palabras = m.texto.split(" ");
  const lineas = !cabe && palabras.length > 1 ? [palabras.slice(0, -1).join(" "), palabras.at(-1)] : [m.texto];
  const x = cabe ? tx : izquierda ? MARGEN : ANCHO_SVG - MARGEN;
  const anclaje = izquierda ? (cabe ? "end" : "start") : cabe ? "start" : "end";
  const base = Math.max(ty + 4, 10);
  return (
    <g>
      <line x1={x1} y1={y1} x2={x2} y2={y2} stroke="currentColor" strokeWidth="1.5" />
      <text x={x} y={base} fontSize={LETRA_MARCA} fill="currentColor" textAnchor={anclaje} className="fill-current tabular-nums">
        {lineas.length === 1
          ? m.texto
          : lineas.map((linea, i) => (
              <tspan key={i} x={x} y={i === 0 ? base - 6 : base + 6}>
                {linea}
              </tspan>
            ))}
      </text>
    </g>
  );
}

export default function MedidorCaudal({ c, rio, estado = null, estacion = null, km = null, ultima = null, fresca = null, suelta = false, viejo = false, className }) {
  const vigente = Boolean(c && c.valor != null && (fresca ?? estadoLectura(c).fresca));
  const t = vigente ? textoRio(c) : null;
  const e = escalaMedidor(vigente ? c : null);
  const cuenca = estado ? notaCuenca(estado, undefined, { conHidro: true }) : null;
  const color = t ? COLOR_ESTADO[t.estado] ?? COLOR_ESTADO.sd : COLOR_ESTADO.sd;
  const tinta = TINTA_ESTADO[t?.estado] ?? TINTA_ESTADO.sd;
  const fuerte = t && !t.bajo && (t.estado === "alerta" || t.estado === "emergencia");
  const valor = useContador(vigente ? Number(c.valor) : null);
  // un nivel (m, m s. n. m.) con sus centímetros: 146,15 frente a la alerta de 146 no es "146"
  const decimales = !vigente ? 0 : esNivel(c.unidad) || c.valor < 10 ? 2 : c.valor < 100 ? 1 : 0;
  const numero = valor == null ? null : num(valor, decimales);
  const unidad = vigente ? unidadRio(c.unidad) : null;
  const [nombreT, IconoT] = (vigente && TENDENCIA[c.tendencia]) || [null, null];
  const est = estacion ?? c?.estacion ?? rio?.estacion_ana ?? null;
  const distancia = km != null && Number.isFinite(km) ? textoKm(km * 1000) : null;

  // la hora de la lectura: de ayer o más vieja (o con la ingesta atrasada) se resalta
  const iso = vigente ? momentoLectura(c) : null;
  const fechaMs = iso ? Date.parse(iso) : NaN;
  const atrasado = vigente && (viejo || (Number.isFinite(fechaMs) && Date.now() - fechaMs > DIA_MS));
  const lectura = vigente ? lecturaRio(c) : null;
  const valorUltima = ultima?.valor != null ? `${cifra(ultima.valor)} ${unidadRio(ultima.unidad) ?? ""}`.trim() : null;
  const sinMedicion = est ? `Estación ${est} (ANA): sin medición reciente.` : "ANA no tiene una medición reciente de esta estación.";

  return (
    <section className={cn("px-4 pt-3", className)} aria-label={`Medidor ${rio ? delRio(rio) : suelta ? "de la estación" : "del río"}`}>
      <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <Rotulo className="min-w-0 flex-1">
          {rio?.nombre ?? "Río"}
          {est ? ` · estación ${est} (ANA)` : " · ANA"}
          {distancia && <span className="whitespace-nowrap tabular-nums">, a {distancia}</span>}
        </Rotulo>
        {nombreT && (
          <span className="inline-flex items-center gap-1 text-xs text-muted-foreground">
            <IconoT className="h-4 w-4" aria-hidden="true" />
            {nombreT}
          </span>
        )}
      </div>
      <div className="mx-auto mt-1 max-w-[320px]">
        <svg
          viewBox="0 0 320 175"
          className="block h-auto w-full text-muted-foreground"
          role="img"
          aria-label={t ? `${t.titulo}: ${estadoConFrase(t)}` : `${sinMedicion}${ultima?.texto ? ` ${ultima.texto}.` : ""}`}
        >
          {/* fondo: los tramos de la escala (o la pista gris si no hay umbral o medición vigente) */}
          {e.tramos.length ? (
            e.tramos.map((tr, i) => (
              <path
                key={i}
                d={trazoArco(CX, CY, R, tr.f0, tr.f1)}
                fill="none"
                stroke={tr.color}
                strokeOpacity="0.28"
                strokeWidth={GROSOR}
              />
            ))
          ) : (
            <path d={trazoArco(CX, CY, R, 0, 1)} fill="none" stroke={PISTA} strokeWidth={GROSOR} />
          )}
          {/* progreso: el arco del color del estado (stroke-dashoffset; .med-progreso lo lleva de un
              valor al siguiente, al montar no se anima) */}
          {e.modo !== "sin_medicion" && (
            <path
              d={trazoArco(CX, CY, R, 0, 1)}
              fill="none"
              stroke={color}
              strokeWidth={GROSOR}
              strokeLinecap="butt"
              pathLength="100"
              strokeDasharray="100 100"
              strokeDashoffset={100 - e.fraccion * 100}
              className="med-progreso"
            />
          )}
          {e.marcas.map((m) => (
            <Marca key={m.texto} m={m} />
          ))}
          {/* aguja: gira desde el pivote (el g exterior la lleva al centro; el interior rota) */}
          {e.modo !== "sin_medicion" && (
            <g transform={`translate(${CX} ${CY})`} className="text-foreground">
              <g className="med-aguja" style={{ transform: `rotate(${anguloAguja(e.fraccion)}deg)` }}>
                <line x1="0" y1="0" x2="0" y2={-(R - GROSOR / 2 - 6)} stroke="currentColor" strokeWidth="2.5" strokeLinecap="round" />
                <circle cx="0" cy="0" r="5" fill="currentColor" />
              </g>
            </g>
          )}
          <text x={CX} y={CY - 28} textAnchor="middle" className="med-numero" style={{ fill: numero != null ? TEXTO : TEXTO_SUAVE }}>
            {numero ?? "—"}
          </text>
          {numero != null && unidad && (
            <text x={CX} y={CY - 10} textAnchor="middle" fontSize="12" fill="currentColor">
              {unidad}
            </text>
          )}
          {/* debajo del pivote de la aguja (radio 5): a CY + 12 la palabra lo tocaba */}
          <text x={CX} y={CY + 21} textAnchor="middle" fontSize="13" fontWeight="600" style={{ fill: tinta }}>
            {t ? (t.estado === "atento" ? "Cerca del nivel de alerta" : t.etiqueta) : "Sin medición reciente"}
          </text>
        </svg>
      </div>
      <p className="mt-1 text-sm leading-snug">
        {t ? (
          <>
            <span className="font-semibold">Estación {est ?? c.estacion} (ANA):</span> {minusculaInicial(t.frase)}
            {t.accion && fuerte && <span className="block font-semibold">{t.accion}</span>}
          </>
        ) : (
          sinMedicion
        )}
      </p>
      {cuenca && (
        <p className="mt-1 text-sm leading-snug">
          <span className="font-semibold">Cuenca:</span> {cuenca.cuerpo}
          {cuenca.url && (
            <>
              {" "}
              <a href={cuenca.url} target="_blank" rel="noopener noreferrer" className="whitespace-nowrap text-xs text-muted-foreground underline">
                Ver el aviso de SENAMHI
              </a>
            </>
          )}
        </p>
      )}
      {vigente && (lectura || t?.estado === "atento") && (
        <div className="mt-1 text-xs text-muted-foreground">
          {lectura &&
            (atrasado ? (
              <p className="flex items-start gap-1 font-medium text-foreground">
                <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                <span className="tabular-nums">Último dato: {[c.fecha ? diaLegible(c.fecha) : null, c.hora ? String(c.hora).slice(0, 5) : null].filter(Boolean).join(" ")} (ANA); puede haber cambiado.</span>
              </p>
            ) : (
              <p className="tabular-nums">Medido: {lectura}</p>
            ))}
          {t?.estado === "atento" && !t.bajo && <p>“Cerca” es un criterio de SIFEC (80 % del caudal de alerta), no un aviso de ANA.</p>}
          {Number.isFinite(fechaMs) && !atrasado && horasDesde(new Date(fechaMs).toISOString()) >= 3 && <p>Hace más de 3 h: ANA publica por horas y a veces con atraso.</p>}
        </div>
      )}
      {!vigente && ultima?.texto && (
        <p className="mt-1 flex items-start gap-1 text-xs font-medium text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="tabular-nums">
            {ultima.texto}
            {valorUltima && ` · ${valorUltima}`}
          </span>
        </p>
      )}
    </section>
  );
}
