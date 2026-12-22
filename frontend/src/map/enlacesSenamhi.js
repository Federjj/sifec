// Páginas de SENAMHI para enlazar desde la web (módulo puro: enlacesSenamhi.test.js). Desde el 17 de
// diciembre de 2026 SENAMHI publica sus avisos, pronósticos y estaciones en el observatorio; los
// enlaces viejos (www.senamhi.gob.pe/?p=...) ya no llevan a la página. Son las mismas rutas que usa la
// app de Android (appmobile/.../dominio/Senamhi.kt).
export const OBSERVATORIO_SENAMHI = "https://observatorio.senamhi.gob.pe";

export const ENLACES_SENAMHI = {
  // avisos meteorológicos (lluvia, calor, frío, viento)
  avisos: `${OBSERVATORIO_SENAMHI}/gestion-riesgo-desastres/avisos-meteorologicos`,
  // aviso de lluvias intensas para las próximas 24 h
  aviso24h: `${OBSERVATORIO_SENAMHI}/gestion-riesgo-desastres/aviso-lluvias-intensas-24h`,
  // avisos hidrológicos (crecidas de ríos)
  hidrologicos: `${OBSERVATORIO_SENAMHI}/gestion-riesgo-desastres/avisos-hidrologicos`,
  // pronóstico del tiempo por localidad
  pronostico: `${OBSERVATORIO_SENAMHI}/investigadores/tiempo/pronosticos`,
  // red de estaciones
  estaciones: `${OBSERVATORIO_SENAMHI}/investigadores/red-estaciones`,
  // nowcasting: lluvia en las próximas horas (aviso de lluvia de muy corto plazo)
  nowcasting: `${OBSERVATORIO_SENAMHI}/gestion-riesgo-desastres/aviso-lluvia-muy-corto-plazo`,
  // red hidrométrica: nivel de los ríos en sus estaciones («Monitoreo hidrológico»; lib/hidroSenamhi.js)
  monitoreoHidrologico: `${OBSERVATORIO_SENAMHI}/investigadores/agua/monitoreo-hidrologico`,
};
