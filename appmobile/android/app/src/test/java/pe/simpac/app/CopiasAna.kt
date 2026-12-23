package pe.simpac.app

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.LecturaAna
import pe.simpac.app.dominio.ReporteAna
import pe.simpac.app.dominio.Tiempo
import java.time.LocalDate

/**
 * Las copias reales del reporte nacional de caudales de ANA (test/resources/fixtures/ana_reporte_<fecha>.json), tal como
 * las respondio ReporteNacionalCaudal el 22 dic de 2026 a un pedido desde el Peru (el del 21 dic: 142 estaciones; el del
 * 22 dic, leido a las 21:05: 129). Ninguna prueba llama a ANA: todas usan estas copias.
 */
object CopiasAna {
    val AYER: LocalDate = LocalDate.of(2026, 12, 21)
    val HOY: LocalDate = LocalDate.of(2026, 12, 22)

    /** Cuando se leyo el reporte de hoy (el del 22 dic) y la hora de las pruebas, 5 min despues. */
    val CAPTURA: Long = Tiempo.parsearMs("2026-12-22T21:05:00-05:00")!!
    val AHORA: Long = Tiempo.parsearMs("2026-12-22T21:10:00-05:00")!!

    /** El cuerpo tal cual lo respondio ANA. */
    fun texto(fecha: LocalDate): String =
        CopiasAna::class.java.getResource("/fixtures/ana_reporte_$fecha.json")!!.readText(Charsets.UTF_8)

    /** Las filas del reporte de `fecha` (AnaDirecta.filas). */
    fun filas(fecha: LocalDate): List<JsonObject> = AnaDirecta.filas(texto(fecha))

    /** La fila real de `estacion` (sin espacios de mas) en el reporte de `fecha`. */
    fun fila(fecha: LocalDate, estacion: String): JsonObject = filas(fecha).single { it["ESTACION"]!!.jsonPrimitive.content.trim() == estacion }

    /** Una fila real con otros valores: las pruebas que la usan lo dicen (derivada de una fila real). */
    fun derivada(fila: JsonObject, vararg cambios: Pair<String, String?>): JsonObject {
        val m = LinkedHashMap(fila)
        for ((k, v) in cambios) if (v == null) m.remove(k) else m[k] = JsonPrimitive(v)
        return JsonObject(m)
    }

    /** El reporte de `fecha` leido a `capturaMs`. */
    fun reporte(fecha: LocalDate, capturaMs: Long = CAPTURA): ReporteAna = AnaDirecta.reporte(fecha, filas(fecha), capturaMs)

    /** Lo que leyo el telefono el 22 dic a las 21:05: el reporte del 21 (leido a las 20:00) y el del 22. */
    fun lectura(capturaMs: Long = CAPTURA): LecturaAna = AnaDirecta.lectura(reporte(AYER, capturaMs - 65 * 60_000L), reporte(HOY, capturaMs))

    /** La fila de `estacion` en una lista de caudal_actual. */
    fun de(caudales: List<CaudalActual>, estacion: String): CaudalActual = caudales.single { it.estacion == estacion }
}
