package pe.simpac.app.ui.inicio

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Nivel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Como se lee la escala: crecida (el peligro es que suba), nivel bajo (que baje), sin umbral o sin medicion. */
enum class ModoMedidor { CRECIDA, BAJO, SIN_UMBRAL, SIN_MEDICION }

/** Un tramo de la barra, del valor `desde` al `hasta`, con el nivel de peligro que significa. */
data class TramoMedidor(val desde: Double, val hasta: Double, val nivel: Nivel)

/** Una marca de umbral sobre la barra ("alerta 14"), en fraccion 0..1 del largo. */
data class MarcaMedidor(val valor: Double, val texto: String, val fraccion: Double)

/**
 * La escala del medidor de una estacion de ANA frente a sus umbrales: el mismo calculo que la web
 * (frontend/src/lib/medidor.js escalaMedidor), en una barra en vez de un arco.
 *
 * Crecida: 0 .. max(umbral de emergencia (o de alerta) x 1,25, valor x 1,1); "normal" hasta el 80 % del umbral
 * de alerta ("cerca" es criterio de SIFEC), "aviso" hasta la alerta, "alerta" hasta la emergencia y
 * "emergencia" despues. Nivel bajo (vaciante, emergencia < alerta): la barra se invierte y el peligro queda a la
 * izquierda. Sin umbral de alerta no hay tramos (solo el numero); sin valor, sin medicion.
 */
data class EscalaMedidor(
    val modo: ModoMedidor,
    val max: Double?,
    val fraccion: Double,
    val tramos: List<TramoMedidor>,
    val marcas: List<MarcaMedidor>,
) {
    companion object {
        /** `c` null: el medidor sin una lectura que valga (la web: escalaMedidor(vigente ? c : null)), vacio. */
        fun de(c: CaudalActual?): EscalaMedidor {
            val valor = c?.valor ?: return EscalaMedidor(ModoMedidor.SIN_MEDICION, null, 0.0, emptyList(), emptyList())
            val ua = c.umbral_alerta
            val ue = c.umbral_emergencia
            if (ua == null) {
                val tope = max(valor * 1.25, 1e-9)
                return EscalaMedidor(ModoMedidor.SIN_UMBRAL, tope, fraccion(valor, tope), emptyList(), emptyList())
            }
            if (ue != null && ue < ua) {
                // vaciante: el peligro es que baje
                val tope = max(ua * 1.5, valor * 1.1)
                val atento = min(tope, ua + 0.5)
                val tramos = listOf(
                    TramoMedidor(0.0, ue, Nivel.EMERGENCIA),
                    TramoMedidor(ue, ua, Nivel.ALERTA),
                    TramoMedidor(ua, atento, Nivel.AVISO),
                    TramoMedidor(atento, tope, Nivel.NORMAL),
                )
                val marcas = listOf(
                    MarcaMedidor(ua, "alerta ${Cauces.num(ua)}", ua / tope),
                    MarcaMedidor(ue, "emergencia ${Cauces.num(ue)}", ue / tope),
                )
                return EscalaMedidor(ModoMedidor.BAJO, tope, fraccion(valor, tope), tramos, marcas)
            }
            val tope = max((ue ?: ua) * 1.25, valor * 1.1)
            val cerca = (ua * 0.8 * 1000).roundToLong() / 1000.0   // sin colas de coma flotante (14 x 0,8 = 11,2)
            val tramos = buildList {
                add(TramoMedidor(0.0, cerca, Nivel.NORMAL))
                add(TramoMedidor(cerca, ua, Nivel.AVISO))
                if (ue != null) {
                    add(TramoMedidor(ua, ue, Nivel.ALERTA))
                    add(TramoMedidor(ue, tope, Nivel.EMERGENCIA))
                } else {
                    add(TramoMedidor(ua, tope, Nivel.ALERTA))
                }
            }
            val marcas = buildList {
                add(MarcaMedidor(ua, "alerta ${Cauces.num(ua)}", ua / tope))
                if (ue != null) add(MarcaMedidor(ue, "emergencia ${Cauces.num(ue)}", ue / tope))
            }
            return EscalaMedidor(ModoMedidor.CRECIDA, tope, fraccion(valor, tope), tramos, marcas)
        }

        private fun fraccion(valor: Double, tope: Double): Double = (valor / tope).coerceIn(0.0, 1.0)
    }
}
