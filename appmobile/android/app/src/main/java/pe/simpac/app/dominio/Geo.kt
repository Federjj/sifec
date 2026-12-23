package pe.simpac.app.dominio

import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Caja de grados { oeste, sur, este, norte } para los filtros por lat/lon de la API REST de Supabase. */
data class Caja(val oeste: Double, val sur: Double, val este: Double, val norte: Double)

object Geo {
    private const val RADIO_TIERRA_KM = 6371.0088

    /** Distancia en linea recta (haversine) en kilometros. */
    fun distanciaKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * RADIO_TIERRA_KM * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Una distancia en km como la escribe la web: "450 m", "2,3 km", "27 km" (textoMetros). */
    fun distanciaTexto(km: Double): String = textoMetros(km * 1000)

    /**
     * Una distancia en metros como la escribe la web (lib/formato.js km, la misma regla en toda la web y en toda la app):
     * menos de 995 m, de 10 en 10 y nunca "0 m" ("850 m", "10 m"); hasta 9950 m, en km con un decimal y coma ("1,1 km",
     * "8,3 km"); desde ahi, en km enteros con punto de miles desde 10 000 ("29 km", "12.346 km"). Los km son el num de la
     * web (Cauces.numFijo): la mitad hacia arriba sobre el numero corto, como Intl.NumberFormat (1450 m es "1,5 km"; con
     * BigDecimal(1.45), 1,4499..., salia "1,4 km"). Sin un numero que valga, "—" (la web no escribe nada; aqui nunca se
     * cierra la app por eso).
     */
    fun textoMetros(m: Double): String {
        if (m.isNaN() || m == Double.POSITIVE_INFINITY) return "—"
        val metros = max(0.0, m)
        if (metros < 995) return "${max(10L, floor(metros / 10 + 0.5).toLong() * 10)} m"
        return "${Cauces.numFijo(metros / 1000, if (metros < 9950) 1 else 0)} km"
    }

    /**
     * Caja alrededor de un punto con radioKm a cada lado, redondeada hacia afuera a decimas de grado
     * (misma regla que frontend/src/lib/acudir.js cajaAlrededor: asi la clave de la cache se repite).
     */
    fun cajaAlrededor(lat: Double, lon: Double, radioKm: Double, paso: Double = 0.1): Caja {
        val dLat = radioKm / 111.32
        val dLon = radioKm / (111.32 * max(0.2, cos(Math.toRadians(lat))))
        fun abajo(v: Double) = redondear(floor(v / paso) * paso)
        fun arriba(v: Double) = redondear(ceil(v / paso) * paso)
        return Caja(abajo(lon - dLon), abajo(lat - dLat), arriba(lon + dLon), arriba(lat + dLat))
    }

    private fun redondear(v: Double): Double = (v * 10).roundToInt() / 10.0
}
