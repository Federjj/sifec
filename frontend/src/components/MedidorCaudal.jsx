import { ArrowDown, ArrowUp, Clock, Minus } from "lucide-react";
import Seccion from "@/components/Seccion";
import { cn } from "@/lib/utils";
import { useContador } from "@/hooks/useContador";
import { km as textoKm, num } from "@/lib/formato";
import { estadoConFrase, fuenteLectura, lecturaRio, textoRio, textosSinMedicion, unidadRio } from "@/lib/lenguaje";
import { esNivel, escalaMedidor, marcasRegla, separarRotulos } from "@/lib/medidor";
import { diaLegible, horasDesde } from "@/lib/tiempo";
import { TONOS, delRio, estadoLectura, momentoLectura } from "@/lib/zonaAhora";
import { notaCuenca } from "@/lib/zonaRio";

// El río en su regla: la mira que se lee a la orilla. El agua (azul) sube hasta lo que mide la estación
// de ANA, con las marcas de la escala a la izquierda y los niveles de alerta y de emergencia a la derecha;
// el borde lleva la franja de color de cada tramo. Al costado, el valor, su estado en una palabra, si
// sube o baja y cuándo se midió. La escala y los tramos salen de lib/medidor.js (con prueba); los textos,
// de textoRio (lenguaje.js).
// Los props salen de zona.medidor (lib/zonaAhora.js calcularZona):
//   c        fila de caudal_actual de la estación (con `km`), o null si hoy no hay
//   rio      el río vigilado (nombre, estacion_ana)
//   estado   estadoZona del río (lib/zonaRio.js), si se tiene: con señales en la cuenca (aviso de
//            SENAMHI por lluvias, lluvia medida) va la línea "Cuenca: ..." debajo de la medición
//            (notaCuenca), con su enlace. Van aparte para que no se confundan: el río está bajo ahora y
//            puede subir.
//   estacion qué estación de ANA es (la de tu tramo: la más cercana con nivel de alerta)
//   km       a cuántos km queda esa estación del punto de la tarjeta
//   ultima   la última lectura del historial si la de hoy no sirve ({ ...fila, iso, texto }); la regla
//            vacía dice de cuándo es y cuánto marcó
//   corteLargo un corte largo de ANA (zona.anaLarga): la regla vacía dice desde cuándo no hay datos de la
//            estación ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00.", sin "hace 3 días": la
//            fecha ya lo dice; la del país la dice la nota del corte en la tarjeta) y, aparte, cuánto marcó
//   fresca   si la lectura vale hoy, con la misma ventana del titular (zona.medidor.fresca: 30 h, o 3 h
//            con ANA sin enviar datos); sin él, la regla de 30 h de estadoLectura
//   suelta   estación sin río trazado (el lago Titicaca)
//   otroRio  la línea que dice por qué el medidor es de otro río que el del chip de distancia
//            (zona.medidor.otroRio, lib/zonaAhora.js lineaOtroRio: "El río con medición más cercano: el
//            Mantaro, estación La Mejorada de ANA, a 29 km."; sin una lectura que valga hoy, "El río con
//            estación de ANA más cercano: el Mantaro, estación La Mejorada, a 29 km."); va en lugar de la
//            línea de la estación, que ya nombra
//   viejo    true si la ingesta de SIFEC está atrasada sin el relevo de ANA al día (zona.medidor.viejo:
//            riosDesactualizados de lib/zonaAhora.js): la hora de la lectura se resalta
// Solo una lectura vigente (la misma regla del titular: `fresca`) se dibuja como el estado de hoy; una más
// vieja deja la regla vacía, el número en "—" y dice cuándo fue la última. El número no cuenta desde 0 al
// montar (useContador): siempre se ve el valor medido. La línea "Cuenca: ..." nombra también el aviso
// hidrológico de SENAMHI para el río (notaCuenca con conHidro).
const ALTO = 176; // .regla (estilos/zona.css)
const ALTO_ROTULO = 16;
const TENDENCIA = { Ascendente: ["Subiendo", ArrowUp], Descendente: ["Bajando", ArrowDown], Estable: ["Estable", Minus] };
const DIA_MS = 86_400_000;
// la palabra del estado va con la tinta de su nivel (texto legible sobre blanco)
const TINTA_ESTADO = {
  normal: TONOS.normal.tinta,
  atento: TONOS.aviso.tinta,
  alerta: TONOS.alerta.tinta,
  emergencia: TONOS.emergencia.tinta,
  sd: TONOS.sin_dato.tinta,
};
const mayusculaInicial = (s) => (s ? s[0].toUpperCase() + s.slice(1) : s);

// La regla con sus marcas. Decorativa para el lector de pantalla: quien la usa pone el texto.
export function Regla({ escala, vacia = false }) {
  const marcas = vacia ? [] : marcasRegla(escala.min, escala.max);
  const mayores = marcas.filter((m) => m.mayor);
  const paso = mayores.length > 1 ? mayores[1].valor - mayores[0].valor : 1;
  const decimales = Number.isInteger(paso) ? 0 : paso >= 0.1 && Math.abs(paso * 10 - Math.round(paso * 10)) < 1e-6 ? 1 : 2;
  const rotulos = separarRotulos(escala.marcas ?? [], ALTO, ALTO_ROTULO);
  return (
    <div className="flex shrink-0 text-xs" aria-hidden="true">
      <div className="relative mr-1.5 min-w-6 tabular-nums text-muted-foreground" style={{ height: ALTO }}>
        {/* el ancho lo da el número más largo (3.810 en el lago Titicaca) */}
        <span className="invisible block h-0">{mayores.reduce((a, m) => (num(m.valor, decimales).length > a.length ? num(m.valor, decimales) : a), "")}</span>
        {mayores.map((m) => (
          <span key={m.valor} className="absolute right-0 leading-4" style={{ bottom: Math.min(ALTO - 14, Math.max(-2, m.fraccion * ALTO - 8)) }}>
            {num(m.valor, decimales)}
          </span>
        ))}
      </div>
      <div className={cn("regla", vacia && "regla-vacia")} style={{ "--f": vacia ? 0 : escala.fraccion }}>
        {!vacia && <div className="regla-agua" />}
        {marcas.map((m) => (
          <span
            key={m.valor}
            className={cn("regla-marca", m.fraccion <= escala.fraccion && "en-agua")}
            style={{ bottom: `${m.fraccion * 100}%`, width: m.mayor ? 14 : 7 }}
          />
        ))}
        {(escala.tramos ?? []).map((t) => (
          <span key={t.desde} className="regla-tramo" style={{ bottom: `${t.f0 * 100}%`, height: `${(t.f1 - t.f0) * 100}%`, background: t.color }} />
        ))}
        {!vacia && <span className="regla-superficie" style={{ bottom: `${escala.fraccion * 100}%` }} />}
      </div>
      {rotulos.length > 0 && (
        <div className="relative ml-1 w-[92px] tabular-nums" style={{ height: ALTO }}>
          <svg className="absolute inset-0 h-full w-3 text-muted-foreground" viewBox={`0 0 12 ${ALTO}`}>
            {rotulos.map((m) => (
              <path key={m.texto} d={`M0 ${ALTO - m.fraccion * ALTO} L11 ${ALTO - m.y}`} fill="none" stroke="currentColor" strokeWidth="1" />
            ))}
          </svg>
          {rotulos.map((m) => (
            <span key={m.texto} className="absolute left-3.5 whitespace-nowrap leading-4" style={{ bottom: m.y - ALTO_ROTULO / 2 }}>
              {mayusculaInicial(m.texto)}
            </span>
          ))}
        </div>
      )}
    </div>
  );
}

export default function MedidorCaudal({
  c, rio, estado = null, estacion = null, km = null, ultima = null, fresca = null, suelta = false, viejo = false, corteLargo = false, otroRio = null, className,
}) {
  const vigente = Boolean(c && c.valor != null && (fresca ?? estadoLectura(c).fresca));
  const t = vigente ? textoRio(c) : null;
  const e = escalaMedidor(vigente ? c : null);
  const cuenca = estado ? notaCuenca(estado, undefined, { conHidro: true }) : null;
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
  // "18 dic 10:00 (ANA)" o, si la mandaron teléfonos con la app SIFEC, "(ANA, desde teléfonos con la app SIFEC)"
  const lectura = vigente ? lecturaRio(c) : null;
  // la estación sin medición que valga y su última lectura: en un corte largo de ANA, con la fecha de esa
  // lectura (la del país la dice la nota del corte en la tarjeta); si no, como siempre (lib/lenguaje.js)
  const { sinMedicion, linea: lineaUltima, leer: leerUltima } = textosSinMedicion({ estacion: est, ultima, c, corteLargo });
  const palabra = t ? (t.estado === "atento" ? "Cerca del nivel de alerta" : t.etiqueta) : "Sin medición reciente";

  return (
    <Seccion
      titulo={rio?.nombre ?? "Río"}
      detalle={
        otroRio ?? (
          <>
            {est ? `Estación ${est} de ANA` : "Medición de ANA"}
            {distancia && <span className="whitespace-nowrap tabular-nums">, a {distancia}</span>}
          </>
        )
      }
      className={className}
      aria-label={`Medidor ${rio ? delRio(rio) : suelta ? "de la estación" : "del río"}`}
    >
      <div className="flex items-stretch gap-4">
        <p className="sr-only">{t ? `${t.titulo}: ${estadoConFrase(t)}` : `${sinMedicion}${leerUltima}`}</p>
        <Regla escala={e} vacia={e.modo === "sin_medicion"} />
        <div className="flex min-w-0 flex-1 flex-col justify-end" aria-hidden="true">
          <p className="flex flex-wrap items-baseline gap-x-1.5">
            <span className={cn("text-[32px] font-medium leading-9 tracking-[-0.02em] tabular-nums", numero == null && "text-muted-foreground")}>{numero ?? "—"}</span>
            {numero != null && unidad && <span className="text-sm text-muted-foreground">{unidad}</span>}
          </p>
          <p className="mt-1 text-sm font-semibold leading-5" style={{ color: tinta }}>
            {palabra}
          </p>
          {nombreT && (
            <p className="mt-1 flex items-center gap-1 text-[13px] leading-5 text-muted-foreground">
              <IconoT className="h-4 w-4 shrink-0" />
              {nombreT}
            </p>
          )}
        </div>
      </div>
      <p className="mt-4 text-sm leading-5">
        {t ? (
          <>
            {mayusculaInicial(t.frase)}
            {t.accion && fuerte && <span className="mt-1 block font-semibold">{t.accion}</span>}
          </>
        ) : (
          sinMedicion
        )}
      </p>
      {cuenca && (
        <p className="mt-2 text-sm leading-5">
          <span className="font-semibold">Cuenca:</span> {cuenca.cuerpo}
          {cuenca.url && (
            <>
              {" "}
              <a href={cuenca.url} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
                Ver el aviso de SENAMHI
              </a>
            </>
          )}
        </p>
      )}
      {vigente && (lectura || t?.estado === "atento") && (
        <div className="mt-2 text-xs text-muted-foreground">
          {lectura &&
            (atrasado ? (
              <p className="flex items-start gap-1.5 font-medium text-foreground">
                <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                <span className="tabular-nums">Último dato: {[c.fecha ? diaLegible(c.fecha) : null, c.hora ? String(c.hora).slice(0, 5) : null].filter(Boolean).join(" ")} ({fuenteLectura(c)}); puede haber cambiado.</span>
              </p>
            ) : (
              <p className="tabular-nums">Medido: {lectura}</p>
            ))}
          {t?.estado === "atento" && !t.bajo && <p>“Cerca” es un criterio de SIFEC (80 % del caudal de alerta), no un aviso de ANA.</p>}
          {Number.isFinite(fechaMs) && !atrasado && horasDesde(new Date(fechaMs).toISOString()) >= 3 && <p>Hace más de 3 h: ANA publica por horas y a veces con atraso.</p>}
        </div>
      )}
      {/* su última lectura; en un corte largo, solo cuánto marcó: su fecha ya va arriba ("sin datos desde el
          18 dic 18:00"), y la lee el texto para lector de pantalla */}
      {!vigente && lineaUltima && (
        <p className="mt-2 flex items-start gap-1.5 text-xs font-medium text-foreground" aria-hidden={corteLargo || undefined}>
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="tabular-nums">{lineaUltima}</span>
        </p>
      )}
    </Seccion>
  );
}
