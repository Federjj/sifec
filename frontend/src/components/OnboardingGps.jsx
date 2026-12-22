import { useRef, useState } from "react";
import { CircleAlert, Loader2, LocateFixed, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import CitySelector from "@/components/CitySelector";
import { cn } from "@/lib/utils";
import { marcarGpsVisto } from "@/lib/zonaAhora";
import { sePuedeReintentar, textoBuscando, textoFalloCorto } from "@/lib/geolocalizacion";
import { useAltoHoja } from "@/hooks/useAltoHoja";

// Una tarjeta antes de pedir el permiso del GPS: explica para qué sirve la ubicación y que no se
// guarda. En el celular es una tarjeta baja pegada al borde de abajo (como la hoja de "Tu zona", sin
// taparla entera); desde lg, una tarjeta chica abajo a la izquierda del mapa. Se muestra una vez
// (localStorage simpac.gps = "visto"; sin localStorage vuelve a salir, aceptable); el botón "Mi
// ubicación" de la derecha sigue siempre. Si el navegador ya tenía el permiso, App pide el GPS solo y
// esto no sale.
// Una sola acción principal ("Usar mi ubicación") y una secundaria callada ("Elegir mi ciudad"); "Ahora
// no" es la X de la esquina. El aro que se abre 3 veces (.gps-disco, zona.css) sale del ícono del botón
// principal: señala qué tocar y para.
//   ciudad     la ciudad elegida (para decir qué se muestra mientras tanto)
//   city/pickCity   el selector de ciudad (CitySelector); el pickCity de App cancela la
//              búsqueda del GPS en curso, así "Elegir mi ciudad" sirve también mientras se busca
//              (quien ya sabe que su GPS no responde no espera medio minuto) y la lectura que
//              llegara después no mueve el mapa a otro lado
//   geolocate  () -> Promise<[lat, lon] | null>  (App)
//   status     idle | pending | granted | denied | unavailable | timeout | insecure (useGeolocation)
//   onCerrar   () -> la tarjeta se va (concedido, ciudad elegida o "Ahora no")
export default function OnboardingGps({ ciudad, city, pickCity, geolocate, status, onCerrar }) {
  const [paso, setPaso] = useState("inicio"); // inicio | ciudad | fallo
  const pidiendo = status === "pending";
  const hojaRef = useRef(null);
  useAltoHoja(hojaRef);
  // mientras se busca (desde el primer intento, no solo al reintentar) se avisa que puede tardar
  // hasta medio minuto: bajo techo el GPS frío ocupa los 6 s de la rápida más los 22 s del afinado
  // y no debe verse un botón girando sin explicación. El mensaje del fallo se arma al dibujar, con
  // el status ya actualizado (negado, sin señal, GPS que tarda o página sin https).
  const mensaje = pidiendo
    ? { texto: textoBuscando(paso === "fallo"), tono: "buscando" }
    : paso === "fallo" && status !== "granted"
      ? { texto: textoFalloCorto(status, ciudad?.name ?? "Cajamarca"), tono: "fallo" }
      : null;

  const usar = async () => {
    marcarGpsVisto();
    const lugar = await geolocate();
    if (lugar) {
      onCerrar();
      return;
    }
    setPaso("fallo"); // denegado o sin GPS: se dice y se ofrece la ciudad
  };
  const elegirCiudad = () => {
    marcarGpsVisto();
    setPaso("ciudad");
  };
  const ahoraNo = () => {
    marcarGpsVisto();
    onCerrar();
  };

  return (
    <div className="pointer-events-none absolute inset-x-0 bottom-0 z-[700] lg:bottom-4 lg:left-4 lg:right-auto lg:w-[380px] lg:max-w-[calc(100%-2rem)]">
      <section
        ref={hojaRef}
        role="dialog"
        aria-labelledby="gps-titulo"
        aria-describedby="gps-texto"
        data-tapa-mapa="abajo"
        className={cn(
          "pointer-events-auto mx-auto max-w-[560px] border border-b-0 border-border bg-card px-5 pt-4 shadow-panel",
          // el borde seguro de abajo solo entre md y lg: en el celular lo cubre la barra inferior
          // (BarraInferior, debajo del mapa) y desde lg la tarjeta flota
          "rounded-t-2xl pb-5 md:pb-[calc(1.25rem+env(safe-area-inset-bottom))]",
          "lg:max-w-none lg:rounded-xl lg:border-b lg:pb-5",
          "duration-base animate-in fade-in-0 slide-in-from-bottom-2"
        )}
      >
        <div className="flex items-start gap-2">
          <h2 id="gps-titulo" className="min-w-0 flex-1 pt-2 text-base font-semibold leading-6">
            Mira cómo está tu zona
          </h2>
          <Button
            variant="ghost"
            size="icon"
            className="-mr-2.5 h-10 w-10 shrink-0 text-muted-foreground hover:text-foreground"
            onClick={ahoraNo}
            aria-label="Ahora no"
            title="Ahora no"
          >
            <X className="!size-[18px]" aria-hidden="true" />
          </Button>
        </div>
        <p id="gps-texto" className="mt-1 text-sm leading-5 text-muted-foreground">
          Con tu ubicación te decimos a qué distancia estás del río vigilado y de la zona que podría inundarse, y qué puntos de
          ayuda tienes cerca. Tu ubicación se queda en tu teléfono: no la guardamos ni la mostramos a nadie.
        </p>

        {/* qué pasa con el GPS, en la escala neutra: el naranja es de los niveles de peligro */}
        {mensaje && (
          <p
            role="status"
            className={
              mensaje.tono === "fallo"
                ? "mt-3 flex items-start gap-2 rounded-lg bg-muted px-3 py-2 text-[13px] leading-5 text-foreground"
                : "mt-3 text-[13px] leading-5 text-muted-foreground"
            }
          >
            {mensaje.tono === "fallo" && <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />}
            <span className="min-w-0">{mensaje.texto}</span>
          </p>
        )}

        {paso === "ciudad" || paso === "fallo" ? (
          <div className="mt-4 flex flex-wrap items-center gap-2">
            <CitySelector
              value={city}
              onChange={(nombre) => {
                pickCity(nombre);
                onCerrar();
              }}
              className="h-10"
            />
            {paso === "fallo" && (pidiendo || sePuedeReintentar(status)) && (
              <Button variant="outline" className="h-10" onClick={usar} disabled={pidiendo}>
                {pidiendo ? (
                  <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" />
                ) : (
                  <LocateFixed aria-hidden="true" />
                )}
                {pidiendo ? "Buscando…" : "Volver a intentar"}
              </Button>
            )}
            {/* como "Ahora no": se puede salir aunque se siga buscando (si la lectura llega, el mapa se centra igual) */}
            <Button variant="ghost" className="h-10 text-muted-foreground hover:text-foreground" onClick={onCerrar}>
              Seguir con {ciudad?.name ?? "la ciudad elegida"}
            </Button>
          </div>
        ) : (
          <div className="mt-4 flex items-center gap-2">
            <Button className="h-10 flex-1 sm:flex-none" onClick={usar} disabled={pidiendo}>
              {pidiendo ? (
                <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" />
              ) : (
                <span className="gps-disco grid size-4 place-items-center rounded-full" aria-hidden="true">
                  <LocateFixed />
                </span>
              )}
              {pidiendo ? "Buscando…" : "Usar mi ubicación"}
            </Button>
            <Button variant="ghost" className="h-10 shrink-0" onClick={elegirCiudad}>
              Elegir mi ciudad
            </Button>
          </div>
        )}
      </section>
    </div>
  );
}
