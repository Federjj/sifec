package pe.simpac.app.dominio

import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.AvisoLluviaSenal
import pe.simpac.app.data.AvisoVigente
import pe.simpac.app.data.PronosticoLocalidad
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import java.net.URI
import java.net.URISyntaxException

/**
 * Enlaces a SENAMHI. Desde ~17-12-2026 SENAMHI publica en observatorio.senamhi.gob.pe; las paginas
 * viejas (www.senamhi.gob.pe/?p=...) redirigen a una portada general del observatorio y no al aviso.
 * urlActual traduce las que la base todavia guarde con el sitio viejo (defensa: los conectores ya
 * escriben las nuevas) a la pagina equivalente del observatorio. Modulo puro (java.net.URI).
 *
 * Las rutas salen de la tabla de rutas del propio observatorio:
 *   avisos meteorologicos   gestion-riesgo-desastres/avisos-meteorologicos (el detalle usa un id de su
 *                           API que no se deduce de anio y numero: se va a la lista)
 *   lluvias intensas 24 h   gestion-riesgo-desastres/aviso-lluvias-intensas-24h
 *   avisos hidrologicos     gestion-riesgo-desastres/avisos-hidrologicos (el detalle viejo traia el
 *                           codigo de estacion de antes y algunos cambiaron: se va a la lista)
 *   nowcasting              gestion-riesgo-desastres/aviso-lluvia-muy-corto-plazo
 *   pronosticos             investigadores/tiempo/pronosticos (mapa del pais; no hay pagina por localidad)
 *   red de estaciones       investigadores/red-estaciones
 * La pagina por localidad del sitio viejo (?p=pronostico-detalle) no tiene equivalente y sigue
 * respondiendo con el pronostico de esa localidad: se deja como esta.
 */
object Senamhi {
    const val OBSERVATORIO = "https://observatorio.senamhi.gob.pe"
    const val AVISOS_METEOROLOGICOS = "$OBSERVATORIO/gestion-riesgo-desastres/avisos-meteorologicos"
    const val AVISO_LLUVIAS_24H = "$OBSERVATORIO/gestion-riesgo-desastres/aviso-lluvias-intensas-24h"
    const val AVISOS_HIDROLOGICOS = "$OBSERVATORIO/gestion-riesgo-desastres/avisos-hidrologicos"
    const val NOWCASTING = "$OBSERVATORIO/gestion-riesgo-desastres/aviso-lluvia-muy-corto-plazo"
    const val PRONOSTICOS = "$OBSERVATORIO/investigadores/tiempo/pronosticos"
    const val RED_ESTACIONES = "$OBSERVATORIO/investigadores/red-estaciones"

    private val SITIO_VIEJO = setOf("www.senamhi.gob.pe", "senamhi.gob.pe")

    /**
     * La direccion actual de un enlace a SENAMHI: las del sitio viejo pasan a su pagina del observatorio;
     * todo lo demas (el observatorio, otros sitios, el pronostico por localidad, un texto que no es una
     * direccion) vuelve tal cual. null -> null. Se puede aplicar dos veces sin cambiar nada.
     */
    fun urlActual(url: String?): String? {
        if (url.isNullOrBlank()) return url
        val uri = try { URI(url.trim()) } catch (_: URISyntaxException) { return url }
        val host = uri.host?.lowercase() ?: return url
        if (host !in SITIO_VIEJO) return url
        val ruta = (uri.rawPath ?: "").lowercase()
        if (ruta.startsWith("/mapas/mapa-nowcasting")) return NOWCASTING
        val p = parametro(uri.rawQuery, "p")?.lowercase() ?: return url
        return when {
            p == "aviso-24h" -> AVISO_LLUVIAS_24H
            p.startsWith("aviso-meteorologico") || p.startsWith("avisos-meteorologicos") -> AVISOS_METEOROLOGICOS
            p == "avisos-hidrologicos" || p == "avisos-detalle-hidrologicos" || p.startsWith("aviso-hidrologico") -> AVISOS_HIDROLOGICOS
            p == "pronostico-meteorologico" -> PRONOSTICOS
            p == "estaciones" || p == "mapa-estaciones" -> RED_ESTACIONES
            else -> url
        }
    }

    /** Enlace de un aviso de lluvia sobre la cuenca: el suyo (al dia) o, si no trae, la lista oficial de su tipo. */
    fun urlAvisoLluvia(tipo: String?, url: String?): String =
        urlActual(url)?.takeIf { it.isNotBlank() } ?: if (tipo == "lluvia24h") AVISO_LLUVIAS_24H else AVISOS_METEOROLOGICOS

    private fun parametro(consulta: String?, nombre: String): String? =
        consulta?.split('&')?.firstNotNullOfOrNull { par ->
            val i = par.indexOf('=')
            if (i > 0 && par.substring(0, i) == nombre) par.substring(i + 1) else null
        }

    // ---- las filas que traen enlaces, con el enlace al dia (Repositorio las convierte al leerlas) ----

    fun conUrlActual(a: AvisoVigente): AvisoVigente = a.copy(url = urlActual(a.url))
    fun conUrlActual(a: AvisoHidro): AvisoHidro = a.copy(url = urlActual(a.url))
    fun conUrlActual(a: AvisoLluviaSenal): AvisoLluviaSenal = a.copy(url = urlActual(a.url))
    fun conUrlActual(p: PronosticoVigente): PronosticoVigente = p.copy(url = urlActual(p.url))
    fun conUrlActual(p: PronosticoLocalidad): PronosticoLocalidad = p.copy(url = urlActual(p.url))
    fun conUrlActual(s: RioSenal): RioSenal =
        s.copy(avisos_lluvia = s.avisos_lluvia.map { conUrlActual(it) }, avisos_hidro = s.avisos_hidro.map { conUrlActual(it) })
    fun conUrlActual(s: RioCauceSenal): RioCauceSenal =
        s.copy(avisos_lluvia = s.avisos_lluvia.map { conUrlActual(it) }, avisos_hidro = s.avisos_hidro.map { conUrlActual(it) })
}
