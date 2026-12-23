package pe.simpac.app

import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.AvisoHidro
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.JsonSifec
import pe.simpac.app.data.Latido
import pe.simpac.app.data.RioCauceMapa
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.EstadoTabla
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.TablaEstaciones
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio

/**
 * La regla de los trazos (Cauces.lecturasDelCauce con la geometria, Cauces.emparejarCauces y Semaforo.zona midiendo hasta
 * cada trazo) corre rapido con el pais entero: 124 trazos de 600 puntos y 300 estaciones de ANA, la mitad fuera de las
 * listas de los trazos (esas se miden hasta el trazo). Cada trazo se convierte una sola vez y se reusa. Tambien la tabla
 * estacion de SENAMHI entera (1011 filas) con dos avisos hidrologicos en cada rio: ubicar cada aviso son busquedas en un
 * mapa armado una sola vez, nunca recorrer la tabla por aviso.
 */
class TrazosRapidosTest {
    private val AHORA = Tiempo.parsearMs("2026-12-18T15:00:00-05:00")!!
    private val RIOS = 124
    private val PUNTOS = 600
    private val ESTACIONES = 300

    /** El punto k del trazo i: rios de 1,8 grados de largo, repartidos por el pais, con curvas. */
    private fun punto(i: Int, k: Int): Coord {
        val lat0 = -3.5 - (i % 31) * 0.5
        val lon0 = -81.0 + (i / 31) * 2.5
        return Coord(lat0 + 0.02 * sin(k / 10.0), lon0 + k * 0.003)
    }

    private fun cauceJson(i: Int): String =
        (0 until PUNTOS).joinToString(",", "{\"type\":\"MultiLineString\",\"coordinates\":[[", "]]}") { k -> punto(i, k).let { "[${it.lon},${it.lat}]" } }

    /** Las filas de rio_cauce_mapa con su trazo, como las lee Repositorio.caucesPais, y las estaciones de SENAMHI de cada uno. */
    private val filas = (0 until RIOS).map { i -> RioCauceMapa("rio_$i", cauce_lejos = JsonSifec.parseToJsonElement(cauceJson(i))) }
    private val codigos = (0 until RIOS).associate { i -> "rio_$i" to if (i % 3 == 0) emptyList() else listOf("X$i") }

    /** Las estaciones: las primeras RIOS en la lista de su trazo; las demas fuera de ella, junto al trazo o a 5 km. */
    private val caudales = (0 until ESTACIONES).map { j ->
        val i = j % RIOS
        val p = punto(i, (j * 37) % PUNTOS)
        val lejos = j % 10 == 0
        CaudalActual(
            estacion = if (j < RIOS) "Estación $i" else "Suelta $j", rio = if (j % 2 == 0) "RIO $i." else "Rio $i",
            departamento = "Loreto", fecha = "2026-12-18", hora = "14:00", valor = 10.0, unidad = "m3/s",
            umbral_alerta = 100.0, umbral_emergencia = 150.0, estado = "normal",
            lat = p.lat + (if (lejos) 0.05 else 0.003), lon = p.lon,
        )
    }

    private val resumenes = (0 until RIOS).map { i ->
        RioCauceResumen("rio_$i", "Río $i", "Loreto", "Rio $i", if (i % 5 == 0) emptyList() else listOf("Estación $i"))
    }

    private val cauces = resumenes.map { r -> RioCauceMapa(r.rio_ana, r.rio, r.nombre, r.departamento, r.estaciones) }

    /** Lo que tarda `bloque` (ms), la mejor de 5 vueltas despues de una de calentamiento. */
    private fun medir(bloque: () -> Unit): Long {
        bloque()
        return (1..5).minOf {
            val t0 = System.nanoTime()
            bloque()
            (System.nanoTime() - t0) / 1_000_000
        }
    }

    @Test
    fun la_regla_de_los_trazos_corre_rapido_con_124_trazos_y_300_estaciones() {
        val tConvertir = medir { TrazoRio.deCauces(filas, codigos) }
        val trazos = TrazoRio.deCauces(filas, codigos)
        assertEquals(RIOS, trazos.size)

        // las estaciones fuera de la lista que quedan junto a su trazo entran; las de 5 km, no; sin lista, las de su caja
        val porRio = Cauces.lecturasDeRios(resumenes, caudales, trazos)
        assertEquals(listOf("Estación 1", "Suelta 125", "Suelta 249"), porRio.getValue("rio_1").map { it.estacion })
        assertEquals(listOf("Estación 2", "Suelta 126"), porRio.getValue("rio_2").map { it.estacion })
        assertEquals(listOf("Estación 10", "Suelta 134", "Suelta 258"), porRio.getValue("rio_10").map { it.estacion })
        // el mapa empareja igual
        val emparejados = Cauces.emparejarCauces(cauces, caudales, emptyList(), trazos)
        assertEquals(porRio, emparejados.rios.associate { it.fila.rio_ana to it.lecturas })
        assertEquals(ESTACIONES - porRio.values.sumOf { it.size }, emparejados.sinTrazo.size)

        val tEmparejar = medir { Cauces.emparejarCauces(cauces, caudales, emptyList(), trazos) }
        val tLecturas = medir { Cauces.lecturasDeRios(resumenes, caudales, trazos) }
        val tUnRio = medir { for (r in resumenes) Cauces.lecturasDelCauce(r.rio, r.estaciones, caudales, trazos[r.rio_ana]) }

        // la zona con los 124 rios en su departamento, ANA atrasada y la red de SENAMHI en normal: mide hasta cada trazo
        val viejos = caudales.map { it.copy(hora = "08:00") }
        val hidro = listOf(HidroSenamhiActual(codigo = "1", estacion = "UNA", rio = "Rio 1", departamento = "Loreto", lat = -4.0, lon = -81.0,
            fecha_hora = "2026-12-18T19:00:00Z", valor = 1.0, unidad = "m", nivel_alerta = "normal", variable = "nivel"))
        val latidos = listOf("avisos", "ingesta", "rios").map { Latido(it, "2026-12-18T14:50:00-05:00", JsonSifec.parseToJsonElement("""{"fallas":[]}""")) }
        val entrada = EntradaZona(
            departamento = "Loreto", centro = Coord(-3.75, -73.25), alertas = emptyList(), caudales = viejos, vigilados = emptyList(),
            senalesVigilados = emptyList(), rios = resumenes, senalesRios = emptyList(), lluvia = emptyList(), latidos = latidos,
            latidosEnMs = AHORA, hidro = hidro, ahoraMs = AHORA, trazos = trazos,
        )
        val tZona = medir { Semaforo.zona(entrada) }

        // la tabla estacion entera y dos avisos vigentes en cada rio: uno con su codigo (ce), otro solo con el nombre de su
        // estacion en el titulo; la mitad de las estaciones queda junto a tu punto
        val filasTabla = (0 until 1011).map { j ->
            EstacionSenamhi("%06d".format(j), "ESTACION $j", lat = if (j % 2 == 0) -3.80 else -12.0, lon = if (j % 2 == 0) -73.30 else -77.0)
        }
        val tTabla = medir { TablaEstaciones(filasTabla) }
        val tabla = TablaEstaciones(filasTabla)
        val senales = (0 until RIOS).map { i ->
            RioCauceSenal(
                "rio_$i",
                avisos_hidro = listOf(
                    AvisoHidro(numero = 2000 + i, titulo = "INCREMENTO DEL NIVEL DEL RÍO $i - ESTACIÓN ESTACION ${i * 8}", nivel = 2, sentido = "crecida",
                        inicio = "2026-12-18T05:00:00Z", ce = "%06d".format(i * 8)),
                    AvisoHidro(numero = 3000 + i, titulo = "INCREMENTO DEL NIVEL DEL RÍO $i - ESTACIÓN ESTACION ${i * 8 + 1}", nivel = 3, sentido = "crecida",
                        inicio = "2026-12-18T05:00:00Z"),
                ),
            )
        }
        val conAvisos = entrada.copy(senalesRios = senales, estaciones = tabla, estadoEstaciones = EstadoTabla.LISTA)
        // los de estacion par quedan a unos 8 km: suben la zona (amarillo); los impares, a unos 1000 km, no
        assertEquals(Nivel.AVISO, Semaforo.zona(conAvisos).nivel)
        val tAvisos = medir { Semaforo.zona(conAvisos) }

        println("trazos: convertir $tConvertir ms, emparejar $tEmparejar ms, lecturasDeRios $tLecturas ms, uno por uno $tUnRio ms, zona $tZona ms, tabla $tTabla ms, zona con avisos $tAvisos ms")
        assertTrue("convertir los 124 trazos: $tConvertir ms", tConvertir < 1500)
        assertTrue("emparejar: $tEmparejar ms", tEmparejar < 500)
        assertTrue("lecturasDeRios: $tLecturas ms", tLecturas < 500)
        assertTrue("lecturasDelCauce rio por rio: $tUnRio ms", tUnRio < 1500)
        assertTrue("Semaforo.zona: $tZona ms", tZona < 1000)
        assertTrue("armar la tabla de 1011 estaciones: $tTabla ms", tTabla < 200)
        assertTrue("Semaforo.zona con 248 avisos hidrologicos: $tAvisos ms", tAvisos < 1000)
    }
}
