package pe.simpac.app.ui.cuenta

import pe.simpac.app.data.AjustesApp
import pe.simpac.app.push.ResultadoPush

/**
 * Los textos de Cuenta > Notificaciones y los mensajes de los ajustes (salen por el snackbar), segun lo que
 * contesto FCM (ResultadoPush). Puros, para probarlos sin Android. Nunca dicen que algo quedo si FCM no lo
 * confirmo: Pendiente es "cuando haya conexión" y Fallo dice que no se pudo.
 */
object MensajesAjustes {
    const val SIN_FIREBASE = "Notificaciones no configuradas en esta instalación."
    const val PERMISO_NEGADO = "Android no permitió las notificaciones. Actívalas en Ajustes."
    const val ABRIR_AJUSTES = "Abrir ajustes"

    /**
     * Las notificaciones de la zona siguen a AjustesApp.zonaEfectiva: con "Usar mi ubicación", el departamento
     * donde esta el telefono (tu ubicación); si no, el elegido.
     */
    fun etiquetaZona(c: AjustesApp): String =
        if (c.zonaPorGps) "Avisarme si ${c.zonaEfectiva} (tu ubicación) entra en alerta o emergencia"
        else "Avisarme si ${c.departamento} entra en alerta o emergencia"

    /** La linea bajo el interruptor de la zona: que avisa y, con GPS, cuando cambia de departamento. */
    fun detalleZona(c: AjustesApp): String {
        val base = "Solo niveles alerta y emergencia oficiales, y cuando vuelve la calma. Nunca por lluvia medida ni avisos amarillos."
        return if (c.zonaPorGps) "$base Con tu ubicación, los avisos son del departamento donde abriste la app por última vez." else base
    }

    const val ETIQUETA_PAIS = "Avisos de todo el país"

    /**
     * Lo que trae el interruptor del pais, tal como lo manda hoy el backend: backend/ingesta/push.py envia cada
     * mensaje de una zona (sube a alerta o emergencia, vuelve la calma, prevision de nivel rojo) con la
     * condicion "'pais' in topics || 'zona_x' in topics". Se dice entero, con que pueden ser varios al dia,
     * para que nadie lo prenda esperando solo las emergencias. Si el backend acota el tema, cambia esta linea.
     */
    const val DETALLE_PAIS = "Además de tu zona, te avisa cuando otro departamento entra en alerta o emergencia, o vuelve a la calma. Pueden ser varios avisos al día."

    /** Con las notificaciones de la zona apagadas, el del pais no hace nada (TemasPush.plan): se dice por que esta gris. */
    const val PAIS_SIN_ZONA = "Se activa junto con los avisos de tu zona."

    const val ETIQUETA_COMPARTIR_ANA = "Compartir los caudales de ANA que lee tu teléfono"

    /** Que hace el interruptor y que va en el envio (dominio/RelevoAna.kt): solo el reporte nacional de ANA. */
    const val DETALLE_COMPARTIR_ANA = "Cuando SIFEC no recibe los caudales de ANA, tu teléfono los lee de ANA y se los manda a SIFEC para que lleguen a todos. " +
        "Solo van los caudales del reporte nacional de ANA, nunca tu ubicación ni datos tuyos."

    /** Bajo el interruptor de la zona mientras FCM confirma el "prender" (hasta 20 s). */
    const val ACTIVANDO = "Activando…"

    /**
     * El ultimo cambio de suscripcion fallo (ResultadoPush.Fallo): se dice en Cuenta, bajo los interruptores, hasta que un
     * reintento salga bien (SIFEC reintenta solo y al volver a abrir la app). null si no hay nada que decir.
     */
    fun estadoPush(r: ResultadoPush?, c: AjustesApp): String? {
        if (r !is ResultadoPush.Fallo) return null
        return if (c.notificaciones) "El servicio de notificaciones no confirmó el último cambio: los avisos podrían no llegar. SIFEC lo vuelve a intentar."
        else "El servicio de notificaciones no confirmó el último cambio: puede llegar algún aviso aunque estén apagadas. SIFEC lo vuelve a intentar."
    }

    /** Despues de elegir el departamento a mano. `r` es null si las notificaciones estan apagadas (FCM no cambia). */
    fun zonaGuardada(nombre: String, r: ResultadoPush?): String = when (r) {
        null, ResultadoPush.SinFirebase -> "Zona guardada: $nombre."
        is ResultadoPush.Fallo -> "Zona guardada: $nombre, pero no se pudo cambiar la suscripción de los avisos. Inténtalo de nuevo en un momento."
        is ResultadoPush.Pendiente -> "Zona guardada: $nombre. Los avisos cambiarán a este departamento cuando haya conexión."
        is ResultadoPush.Listo -> "Zona guardada: $nombre. Los avisos ahora son de este departamento."
    }

    /** Despues de prender o apagar las notificaciones de la zona. */
    fun notificaciones(activar: Boolean, r: ResultadoPush, c: AjustesApp): String {
        val donde = if (c.zonaPorGps) "${c.zonaEfectiva} (tu ubicación)" else c.zonaEfectiva
        val pais = if (c.avisosPais) ", y de las alertas y emergencias del resto del país" else ""
        return when {
            r is ResultadoPush.SinFirebase -> SIN_FIREBASE
            r is ResultadoPush.Fallo && activar -> "No se pudieron activar las notificaciones. Inténtalo de nuevo en un momento."
            r is ResultadoPush.Fallo -> "Notificaciones apagadas, pero el servicio de notificaciones aún no confirmó el cambio: puede llegar alguna más."
            !activar -> "Notificaciones apagadas."
            r is ResultadoPush.Pendiente -> "Guardado. Cuando haya conexión te avisaremos si $donde entra en alerta o emergencia$pais."
            else -> "Te avisaremos si $donde entra en alerta o emergencia$pais."
        }
    }

    /** Despues de mover el interruptor "Avisos de todo el país". */
    fun avisosPais(activar: Boolean, r: ResultadoPush): String = when (r) {
        ResultadoPush.SinFirebase -> SIN_FIREBASE
        is ResultadoPush.Fallo ->
            if (activar) "No se pudieron activar los avisos de todo el país. Inténtalo de nuevo en un momento."
            else "Avisos de todo el país apagados, pero el servicio de notificaciones aún no confirmó el cambio: puede llegar alguno más."
        is ResultadoPush.Pendiente ->
            if (activar) "Los avisos de todo el país empezarán cuando haya conexión." else "Avisos de todo el país apagados."
        is ResultadoPush.Listo ->
            if (activar) "También te avisaremos cuando otro departamento entre en alerta o emergencia." else "Avisos de todo el país apagados. Sigues recibiendo los de tu zona."
    }
}
