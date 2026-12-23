// La línea de estado de los datos de la barra lateral (components/Sidebar.jsx): cuándo se
// actualizó SIFEC por última vez y si algo falló. Módulo puro: lineaEstado.test.js.
//
// Antes decía "Datos en vivo · HH:MM" con un punto que latía siempre que el latido del worker era
// fresco, aunque ANA no hubiera respondido o la última consulta de alertas hubiera fallado: el
// pulso prometía algo que los datos no tenían. Ahora dice lo que se sabe, sin naranja (no es un
// nivel de peligro):
//   sin_conexion  no se pudo consultar ni el latido ni las alertas
//   consultando   todavía no llegó el latido (primera carga)
//   fallo         la consulta falló (sin latido, o las alertas no se pudieron actualizar)
//   atrasado      el worker no actualiza hace rato (desactualizado o fallasFuentes 'sifec')
//   ana           actualizado, pero ANA no respondió en la última vuelta o, con el relevo de ANA detenido
//                 (fallasFuentes 'relevo'), SIFEC no actualiza sus ríos: la falla es nuestra, no de ANA. Si
//                 era el relevo comunitario (la falla 'relevo' con `comunidad`), ningún teléfono confirma los
//                 caudales de ANA: no se habla de SIFEC ni de un relevo (lib/salud.js SIN_TELEFONOS). En un
//                 corte largo de ANA (la falla 'ana' con `larga`, o `anaLarga`: p.anaLarga de usePanorama),
//                 "sin caudales de ANA", sin decir de quién es la falla (la fecha la dice la nota de la vista)
//   ok            "Actualizado 18:48"
import { deCuando, desdeCuando, fechaPeru, horaPeru } from "./tiempo.js";

export function lineaEstado(
  { sinConexion = false, actualizado = null, desactualizado = false, fallasFuentes = [], errores = {}, ultimoOk = null, anaLarga = false } = {},
  hoy = fechaPeru()
) {
  const fallas = Array.isArray(fallasFuentes) ? fallasFuentes : [];
  if (sinConexion) {
    return {
      tipo: "sin_conexion",
      texto: ultimoOk ? `Sin conexión con los datos: lo que ves es ${deCuando(ultimoOk, hoy)}` : "Sin conexión con los datos",
    };
  }
  if (!actualizado) {
    return errores?.latido
      ? { tipo: "fallo", texto: "No se pudo consultar cuándo se actualizaron los datos" }
      : { tipo: "consultando", texto: "Consultando datos…" };
  }
  if (desactualizado || fallas.some((f) => f?.codigo === "sifec")) {
    return { tipo: "atrasado", texto: `Sin actualizar ${desdeCuando(actualizado, hoy)}` };
  }
  if (errores?.alertas) {
    return { tipo: "fallo", texto: ultimoOk ? `No se pudo actualizar: lo que ves es ${deCuando(ultimoOk, hoy)}` : "No se pudo actualizar" };
  }
  const hora = horaPeru(actualizado, hoy);
  const relevo = fallas.find((f) => f?.codigo === "relevo");
  if (relevo) {
    const que = relevo.comunidad ? "ningún teléfono confirma los caudales de ANA" : "SIFEC no actualiza los ríos de ANA";
    return { tipo: "ana", texto: `Actualizado ${hora} · ${que}` };
  }
  if (anaLarga || fallas.some((f) => f?.codigo === "ana" && f.larga)) return { tipo: "ana", texto: `Actualizado ${hora} · sin caudales de ANA` };
  if (fallas.some((f) => f?.codigo === "ana")) return { tipo: "ana", texto: `Actualizado ${hora} · ANA no respondió` };
  return { tipo: "ok", texto: `Actualizado ${hora}` };
}
