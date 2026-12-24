package pe.simpac.app.dominio

import pe.simpac.app.data.AlertaActual
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LecturaRio

/**
 * De donde llego una lectura de ANA, en palabras (la web: lib/lenguaje.js deTelefonos, fuenteLectura y SEGUN_TELEFONOS). El
 * servidor de SIFEC corre fuera del Peru y ANA no lo atiende: sus caudales pueden llegar desde telefonos con la app
 * (RelevoAna); basta con uno. Esas lecturas traen `origen` ORIGEN en caudal_actual y en lectura_caudal, y el detalle de su
 * alerta dice Semaforo.DETALLE_TELEFONOS o, si por ahora solo lo dice un telefono, Semaforo.DETALLE_UN_TELEFONO. Sin eso la
 * lectura es de ANA directo y los textos dicen "ANA", como siempre; con eso, nunca "(ANA)" a secas.
 */
object FuenteTelefonos {
    /** La columna origen de una lectura que mandaron telefonos (guardar.py), y la fuente del latido 'ana' de su tarea. */
    const val ORIGEN = "comunidad"
    const val DESDE = "desde teléfonos con la app SIFEC"
    const val ANA = "ANA"
    const val FUENTE = "$ANA, $DESDE"
    const val SEGUN_ANA = "según ANA"

    fun es(c: CaudalActual?): Boolean = c?.origen == ORIGEN
    fun es(l: LecturaRio?): Boolean = l?.origen == ORIGEN
    fun es(a: AlertaActual?): Boolean = a?.detalle?.let { Semaforo.DETALLE_TELEFONOS in it || Semaforo.DETALLE_UN_TELEFONO in it } == true
    fun es(s: SenalZona?): Boolean = s?.telefonos == true

    /** La fuente de una lectura, para ponerla entre parentesis: "ANA" o "ANA, desde teléfonos con la app SIFEC". */
    fun fuente(deTelefonos: Boolean): String = if (deTelefonos) FUENTE else ANA
    fun fuente(c: CaudalActual?): String = fuente(es(c))

    /** En las frases: "según ANA" o "según lo que teléfonos con la app SIFEC leyeron de ANA". */
    fun segun(deTelefonos: Boolean): String = if (deTelefonos) Semaforo.SEGUN_TELEFONOS else SEGUN_ANA

    /** Lo que se agrega a una hora o a un valor que ya dice que es de ANA: ", desde teléfonos con la app SIFEC" o "". */
    fun yDesde(deTelefonos: Boolean): String = if (deTelefonos) ", $DESDE" else ""

    /** Tras "Última medición de ANA" (map/layers/rios.js): " (desde teléfonos con la app SIFEC)" o "". */
    fun entreParentesis(c: CaudalActual?): String = if (es(c)) " ($DESDE)" else ""
}
