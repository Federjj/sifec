package pe.simpac.app.ui.mapa

import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Nivel

/**
 * Las carpetas de marcadores y trazos del mapa en su orden de dibujo, de abajo hacia arriba: GestorMapa las agrega al
 * MapView en este orden y osmdroid prueba los toques de arriba hacia abajo, asi que el toque sigue el mismo orden. Sigue el
 * zIndexOffset de la web (map/layers/hidroSenamhi.js, rios.js y avisos.js): las estaciones de SENAMHI en gris (-100) o en
 * normal (0, empata con ANA) bajo los discos de ANA; las que SENAMHI marca en amarillo, naranja o rojo con lectura fresca
 * (300 a 500) encima de los discos de ANA que no estan en alerta ni emergencia (0); las insignias de los avisos (800 +
 * nivel x 10) encima de todas ellas, con sus areas abajo de todo, y los discos de ANA en alerta o emergencia (950) encima
 * de las insignias. Las capas que siguen (desbordes, lluvia, estaciones, pronostico, lugares para acudir, reportes,
 * rotulos y tu ubicacion) van encima, en su orden de siempre.
 */
internal enum class CarpetaMapa {
    FEN,
    /** Las areas de los avisos (sus insignias van en INSIGNIAS_AVISOS). */
    AVISOS,
    NOWCAST,
    ZONAS,
    FRANJAS,
    RIOS,
    /** Las estaciones de SENAMHI en gris (lectura vieja o sin nivel) o en normal. */
    HIDRO_SENAMHI_ABAJO,
    /** Los discos de ANA que no estan en alerta ni emergencia. */
    ESTACIONES_RIO,
    /** Las estaciones que SENAMHI marca en amarillo, naranja o rojo con lectura fresca. */
    HIDRO_SENAMHI_MARCADAS,
    INSIGNIAS_AVISOS,
    /**
     * Los discos de ANA en alerta o emergencia: ni las estaciones de SENAMHI ni las insignias de los avisos los tapan ni les
     * quitan el toque.
     */
    ESTACIONES_RIO_FUERTES,
    DESBORDES,
    LLUVIA,
    ESTACIONES,
    PRONOSTICO,
    ACUDIR,
    REPORTES,
    ROTULOS,
    UBICACION;

    companion object {
        /** La carpeta de una estacion de SENAMHI: sobre los discos de ANA solo si la marca en amarillo o mas (fresca). */
        fun deHidroSenamhi(d: HidroSenamhi.EnMapa): CarpetaMapa =
            if (d.estado.color.orden < Nivel.NORMAL.orden) HIDRO_SENAMHI_MARCADAS else HIDRO_SENAMHI_ABAJO

        /** La de un disco de ANA: los de alerta o emergencia (`fuerte`), arriba de todo. */
        fun deEstacionRio(fuerte: Boolean): CarpetaMapa = if (fuerte) ESTACIONES_RIO_FUERTES else ESTACIONES_RIO
    }
}
