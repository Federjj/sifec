package pe.simpac.app.ui.inicio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.FilaQuebrada
import pe.simpac.app.data.Resultado
import pe.simpac.app.dominio.CasoQuebrada
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.Tiempo
import java.io.IOException

/**
 * El aviso de huaicos en Inicio (QuebradaInicio): que queda tras cada consulta (fila, 404 de la funcion que falta, fallo
 * de red), que una recarga que falla no borra lo que se veia y que el aviso va aparte: ArmadoInicio no cambia nada mas.
 */
class QuebradaInicioTest {
    private val AHORA = Tiempo.parsearMs("2026-12-22T09:45:00Z")!!
    private val PUNTO = Coord(-7.1617, -78.5127)   // centro de Cajamarca
    private val ROJA_DENTRO = FilaQuebrada(
        estado = "con_zonas", nivel = 4, color = "rojo", distancia_m = 0.0, provincia = "Cajamarca", distrito = "Cajamarca",
        fecha = "2026-12-21", numero = 355, inicio = "2026-12-21T18:00:00+00:00", fin = "2026-12-22T18:00:00+00:00",
        leido_en = "2026-12-22T09:34:26.229007+00:00",
    )
    private val SIN_RED = ErrorConsulta.sinConexion(IOException("sin red"))
    // PostgREST pone su "code" en el cuerpo del 404 (Http lo guarda en codigoBd): PGRST202, la funcion no existe
    private val NO_EXISTE = ErrorConsulta.porCodigo(404, "POST prueba/rest/v1/rpc/quebrada_en -> 404", "PGRST202")
    private val OTRO_404 = ErrorConsulta.porCodigo(404, "POST prueba/rest/v1/rpc/quebrada_en -> 404")
    private val CAIDO = ErrorConsulta.porCodigo(503)

    private fun <T> bien(dato: T, en: Long = AHORA): Consulta<T> = Consulta.Bien(Resultado(dato, en, false))

    private fun desde(c: Consulta<FilaQuebrada?>, punto: Coord = PUNTO, porGps: Boolean = false, ciudad: String = "Cajamarca", margenM: Double? = 20.0) =
        QuebradaInicio.desde(c, punto, porGps, ciudad, AHORA, margenM = margenM)

    @Test
    fun sin_pedir_no_hay_bloque() {
        // la copia del arranque no lo trae: Inicio muestra su esqueleto mientras carga
        assertNull(desde(Consulta.NoPedida))
    }

    @Test
    fun con_la_fila_guarda_el_punto_y_desde_donde_se_mide() {
        val q = desde(bien(ROJA_DENTRO))!!
        assertEquals(ROJA_DENTRO, q.fila)
        assertEquals(PUNTO, q.punto)
        assertEquals("Cajamarca", q.ciudad)
        assertFalse(q.porGps)
        assertFalse(q.fallo)
        assertFalse(q.oculto)
        assertEquals(AHORA, q.consultadaEn)
        // con GPS el texto dice "tu ubicacion", nunca la ciudad
        val gps = desde(bien(ROJA_DENTRO), porGps = true)!!
        assertTrue(gps.porGps)
        assertNull(gps.ciudad)
        assertEquals(
            "Estás en una zona de aviso rojo por posible activación de quebradas (huaicos) de SENAMHI.",
            Quebrada.texto(gps.fila, gps.porGps, gps.ciudad, AHORA).frase,
        )
    }

    @Test
    fun la_funcion_que_falta_404_oculta_el_bloque_sin_error() {
        val q = desde(Consulta.Fallo(NO_EXISTE))!!
        assertTrue(q.oculto)
        assertFalse(q.fallo)
        assertTrue(QuebradaInicio.faltaFuncion(NO_EXISTE))
        assertTrue(QuebradaInicio.faltaFuncion(ErrorConsulta.porCodigo(404, null, "42883")))
        assertFalse(QuebradaInicio.faltaFuncion(SIN_RED))
        assertFalse(QuebradaInicio.faltaFuncion(CAIDO))
        assertFalse(QuebradaInicio.faltaFuncion(null))
    }

    @Test
    fun otro_404_es_un_fallo_que_se_dice_no_oculta_el_bloque() {
        // como la web (faltaQuebrada): solo PGRST202 o 42883; un 404 sin ese codigo (una ruta mal escrita, un proxy) no
        // es "la funcion no existe"
        assertFalse(QuebradaInicio.faltaFuncion(OTRO_404))
        assertFalse(QuebradaInicio.faltaFuncion(ErrorConsulta.porCodigo(404, null, "PGRST205")))
        val q = desde(Consulta.Fallo(OTRO_404))!!
        assertFalse(q.oculto)
        assertTrue(q.fallo)
        assertEquals(CasoQuebrada.SIN_LECTURA, Quebrada.texto(q.fila, q.porGps, q.ciudad, AHORA).caso)
        // el codigo sale del cuerpo de PostgREST; sin cuerpo o sin "code", nada
        assertEquals("PGRST202", ErrorConsulta.codigoDeCuerpo("""{"code":"PGRST202","details":null,"hint":null,"message":"Could not find"}"""))
        assertEquals("42883", ErrorConsulta.codigoDeCuerpo("""{ "code" : "42883", "message": "function does not exist" }"""))
        assertNull(ErrorConsulta.codigoDeCuerpo("<html>Not Found</html>"))
        assertNull(ErrorConsulta.codigoDeCuerpo(""))
        assertNull(ErrorConsulta.codigoDeCuerpo(null))
    }

    @Test
    fun un_fallo_de_red_o_del_servidor_dice_que_no_se_pudo_leer_sin_calma() {
        for (e in listOf(SIN_RED, CAIDO, ErrorConsulta.respuestaIlegible(null))) {
            val q = desde(Consulta.Fallo(e))!!
            assertTrue(q.fallo)
            assertFalse(q.oculto)
            assertNull(q.fila)
            assertEquals(AHORA, q.consultadaEn)
            val t = Quebrada.texto(q.fila, q.porGps, q.ciudad, AHORA)
            assertEquals(CasoQuebrada.SIN_LECTURA, t.caso)
            assertEquals("No pudimos leer el aviso de huaicos de SENAMHI.", t.frase)
            assertFalse(t.destacado)
        }
    }

    @Test
    fun una_recarga_que_falla_deja_la_fila_que_se_veia() {
        val antes = desde(bien(ROJA_DENTRO))!!
        val tras = antes.trasConsulta(Consulta.Fallo(SIN_RED), AHORA + 60_000)
        assertEquals(ROJA_DENTRO, tras.fila)
        assertFalse(tras.fallo)
        assertEquals(AHORA + 60_000, tras.consultadaEn)
        // la funcion se quito de la BD: se oculta
        assertTrue(antes.trasConsulta(Consulta.Fallo(NO_EXISTE), AHORA).oculto)
        // una respuesta nueva reemplaza la fila; "Reintentar" deja de mostrar el esqueleto
        val nueva = ROJA_DENTRO.copy(estado = "sin_zonas", nivel = null)
        val otra = antes.copy(consultando = true).trasConsulta(bien(nueva, AHORA + 5_000), AHORA + 5_000)
        assertEquals(nueva, otra.fila)
        assertFalse(otra.consultando)
        assertEquals(AHORA + 5_000, otra.consultadaEn)
        // NoPedida no cambia nada
        assertEquals(antes, antes.trasConsulta(Consulta.NoPedida, AHORA + 1))
    }

    @Test
    fun al_publicar_una_carga_que_no_pudo_leer_el_aviso_se_conserva_el_del_mismo_punto() {
        val visto = EstadoInicio(cargando = true, departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(bien(ROJA_DENTRO)))
        val nuevo = EstadoInicio(cargando = false, departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(Consulta.Fallo(SIN_RED)))
        val e = InicioViewModel.publicar(visto, nuevo, hayInternet = null, ahoraMs = AHORA)
        assertEquals(ROJA_DENTRO, e.quebrada?.fila)
        assertFalse(e.quebrada!!.fallo)
        // otra ciudad, o de la ciudad al GPS: no queda nada de otro lugar ("No pudimos leer...")
        val otraCiudad = nuevo.copy(quebrada = desde(Consulta.Fallo(SIN_RED), punto = Coord(-9.5278, -77.5278), ciudad = "Huaraz"))
        assertTrue(InicioViewModel.publicar(visto, otraCiudad, hayInternet = null, ahoraMs = AHORA).quebrada!!.fallo)
        val aGps = nuevo.copy(quebrada = desde(Consulta.Fallo(SIN_RED), punto = Coord(-7.2, -78.3), porGps = true))
        assertTrue(InicioViewModel.publicar(visto, aGps, hayInternet = null, ahoraMs = AHORA).quebrada!!.fallo)
        // con la fila nueva, la nueva
        val bueno = nuevo.copy(quebrada = desde(bien(ROJA_DENTRO.copy(numero = 356))))
        assertEquals(356, InicioViewModel.publicar(visto, bueno, hayInternet = null, ahoraMs = AHORA).quebrada?.fila?.numero)
        // una carga que no pudo leer ni el resumen ni las alertas deja la pantalla de antes, con su aviso de huaicos
        val caida = nuevo.copy(error = "No se pudieron leer las alertas ni el resumen de Cajamarca.", alertasLeidas = false)
        val conservada = InicioViewModel.publicar(visto, caida, hayInternet = false, ahoraMs = AHORA)
        assertEquals(ROJA_DENTRO, conservada.quebrada?.fila)
    }

    @Test
    fun el_gps_que_afina_no_borra_lo_que_se_veia_del_mismo_origen() {
        // como trasFalloQuebrada de la web: el GPS dio un punto nuevo (afino) y la consulta fallo: se sigue viendo la fila
        // de antes, ya con el punto nuevo, hasta la proxima vuelta
        val antes = EstadoInicio(departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(bien(ROJA_DENTRO), porGps = true))
        val nuevoPunto = Coord(-7.1630, -78.5140)
        val falla = EstadoInicio(departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(Consulta.Fallo(SIN_RED), punto = nuevoPunto, porGps = true))
        val e = InicioViewModel.publicar(antes, falla, hayInternet = null, ahoraMs = AHORA).quebrada!!
        assertEquals(ROJA_DENTRO, e.fila)
        assertEquals(nuevoPunto, e.punto)
        assertFalse(e.fallo)
        // la misma ciudad (el centro de la capital) tambien es el mismo origen
        val ciudad = EstadoInicio(departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(bien(ROJA_DENTRO)))
        val ciudadFalla = EstadoInicio(departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(Consulta.Fallo(CAIDO), punto = Coord(-7.16, -78.51)))
        assertEquals(ROJA_DENTRO, InicioViewModel.publicar(ciudad, ciudadFalla, hayInternet = null, ahoraMs = AHORA).quebrada!!.fila)
    }

    @Test
    fun inicio_se_publica_sin_esperar_el_aviso_y_el_aviso_llega_despues() {
        // la carga publica con la consulta todavia en camino: sin fila de antes, el esqueleto
        val pendiente = QuebradaInicio.desde(Consulta.NoPedida, PUNTO, false, "Cajamarca", AHORA, pendiente = true)!!
        assertTrue(pendiente.esperando)
        assertTrue(pendiente.sinFilaTodavia)
        assertNull(pendiente.fila)
        // sin punto valido no hay consulta: nada
        assertNull(QuebradaInicio.desde(Consulta.NoPedida, null, false, "Cajamarca", AHORA, pendiente = true))
        // con la fila del mismo origen a la vista, esa fila mientras llega la nueva (no el esqueleto)
        val visto = EstadoInicio(departamento = "Cajamarca", alertasLeidas = true, quebrada = desde(bien(ROJA_DENTRO)))
        val publicada = InicioViewModel.publicar(visto, visto.copy(quebrada = pendiente), hayInternet = null, ahoraMs = AHORA).quebrada!!
        assertEquals(ROJA_DENTRO, publicada.fila)
        assertTrue(publicada.esperando)
        assertFalse(publicada.sinFilaTodavia)
        // llega la respuesta: la nueva fila, y deja de esperar
        val llego = publicada.trasConsulta(bien(ROJA_DENTRO.copy(numero = 356), AHORA + 2_000), AHORA + 2_000)
        assertEquals(356, llego.fila?.numero)
        assertFalse(llego.esperando)
        // si falla, queda la de antes (no "No pudimos leer...")
        val fallo = publicada.trasConsulta(Consulta.Fallo(SIN_RED), AHORA + 2_000)
        assertEquals(ROJA_DENTRO, fallo.fila)
        assertFalse(fallo.fallo)
        assertFalse(fallo.esperando)
        // y armar lo deja esperando
        val base = DatosInicio("Cajamarca", PUNTO, titular = bien(null), alertas = bien(emptyList()), puntoQuebrada = PUNTO, quebradaPendiente = true)
        assertTrue(ArmadoInicio.armar(base, AHORA).quebrada!!.esperando)
    }

    @Test
    fun con_el_gps_impreciso_el_texto_habla_de_tu_ubicacion_aproximada() {
        val cerca = ROJA_DENTRO.copy(distancia_m = 226.0)
        // 20 m de margen: se afirma
        val fino = desde(bien(cerca), porGps = true, margenM = 20.0)!!.texto(AHORA)!!
        assertEquals("Hay una zona de aviso rojo de huaicos a 300 m o menos de tu ubicación.", fino.frase)
        assertNull(fino.margen)
        // la posicion de la zona (hasta 2 km de margen): no se afirma "a 300 m o menos de tu ubicación"
        val grueso = desde(bien(cerca), porGps = true, margenM = 1800.0)!!.texto(AHORA)!!
        assertEquals("Hay una zona de aviso rojo de huaicos a 300 m o menos de tu ubicación aproximada.", grueso.frase)
        assertEquals("Tu ubicación tiene un margen de unos 2 km: las distancias de este aviso son aproximadas.", grueso.margen)
        val dentro = desde(bien(ROJA_DENTRO), porGps = true, margenM = 450.0)!!.texto(AHORA)!!
        assertEquals("Tu ubicación aproximada está en una zona de aviso rojo por posible activación de quebradas (huaicos) de SENAMHI.", dentro.frase)
        assertEquals("Tu ubicación tiene un margen de unos 500 m: las distancias de este aviso son aproximadas.", dentro.margen)
        // sin saber el margen, tampoco
        val sinMargen = desde(bien(cerca), porGps = true, margenM = null)!!.texto(AHORA)!!
        assertEquals("No sabemos con qué precisión se tomó tu ubicación: las distancias de este aviso son aproximadas.", sinMargen.margen)
        // el centro de la ciudad no tiene margen
        assertNull(desde(bien(cerca), margenM = null)!!.texto(AHORA)!!.margen)
        // y armar lleva el margen del GPS
        val base = DatosInicio("Cajamarca", PUNTO, porGps = true, titular = bien(null), alertas = bien(emptyList()))
        assertEquals(1800.0, ArmadoInicio.armar(base.copy(quebrada = bien(cerca), puntoQuebrada = PUNTO, margenQuebradaM = 1800.0), AHORA).quebrada!!.margenM)
    }

    @Test
    fun con_el_aviso_de_huaicos_destacado_el_chip_de_alertas_no_calma() {
        // dentro de una zona roja y sin alertas oficiales de la zona: nunca "Sin alertas oficiales vigentes"
        val t = desde(bien(ROJA_DENTRO))!!.texto(AHORA)!!
        assertTrue(t.destacado)
        assertEquals("Sin otras alertas oficiales; hay aviso de huaicos", ArmadoInicio.textoChipAlertas(0, null, huaicos = t.destacado))
        // sin el aviso destacado, como siempre; con alertas, cuantas; el lector de avisos caido manda
        assertEquals("Sin alertas oficiales vigentes", ArmadoInicio.textoChipAlertas(0, null, huaicos = false))
        assertEquals("1 alerta oficial", ArmadoInicio.textoChipAlertas(1, null, huaicos = true))
        assertEquals("Avisos de SENAMHI sin leer desde las 08:00", ArmadoInicio.textoChipAlertas(0, "Avisos de SENAMHI sin leer desde las 08:00", huaicos = true))
        // una zona lejos no va destacada
        assertFalse(desde(bien(ROJA_DENTRO.copy(nivel = null, color = null, distancia_m = null)))!!.texto(AHORA)!!.destacado)
    }

    @Test
    fun lo_que_dice_el_bloque_cambia_solo_al_vencer_o_al_pasar_a_vieja() {
        // leido 09:34:26Z, vence 18:00Z: pasa a vieja a las 11:04:26Z (mas de 90 min)
        val q = desde(bien(ROJA_DENTRO))!!
        val leido = Tiempo.parsearMs(ROJA_DENTRO.leido_en)!!
        assertEquals(leido + Quebrada.LECTURA_VIEJA_MS + 1 - AHORA, q.esperaCambioMs(AHORA))
        // ya vieja: su edad, cada minuto
        assertEquals(60_000L, q.esperaCambioMs(leido + Quebrada.LECTURA_VIEJA_MS + 10_000))
        // a un minuto del fin, el fin
        val fin = Tiempo.parsearMs(ROJA_DENTRO.fin)!!
        val fresca = desde(bien(ROJA_DENTRO.copy(leido_en = "2026-12-22T17:58:00+00:00")))!!
        assertEquals(60_000L, fresca.esperaCambioMs(fin - 60_000))
        // vencido o sin fila: nada cambia solo
        assertNull(q.esperaCambioMs(fin))
        assertNull(desde(Consulta.Fallo(SIN_RED))!!.esperaCambioMs(AHORA))
    }

    @Test
    fun el_aviso_va_aparte_armar_no_cambia_nada_mas_que_el_bloque() {
        val base = DatosInicio("Cajamarca", PUNTO, titular = bien(null), alertas = bien(emptyList()))
        val sin = ArmadoInicio.armar(base, AHORA)
        val con = ArmadoInicio.armar(base.copy(quebrada = bien(ROJA_DENTRO), puntoQuebrada = PUNTO), AHORA)
        assertNull(sin.quebrada)
        assertNotNull(con.quebrada)
        // un aviso rojo de huaicos con el punto dentro no sube el nivel ni cambia la frase de la zona
        assertEquals(sin.nivel, con.nivel)
        assertEquals(sin.frase, con.frase)
        assertEquals(sin, con.copy(quebrada = null))
        // sin GPS se mide desde el centro de la capital del departamento, y el texto lo dice
        assertEquals("Cajamarca", con.quebrada!!.ciudad)
        assertEquals("Huaraz", ArmadoInicio.armar(base.copy(departamento = "Áncash", quebrada = bien(ROJA_DENTRO), puntoQuebrada = PUNTO), AHORA).quebrada!!.ciudad)
        // con GPS, la ubicacion
        val gps = ArmadoInicio.armar(base.copy(porGps = true, quebrada = bien(ROJA_DENTRO), puntoQuebrada = PUNTO), AHORA).quebrada!!
        assertTrue(gps.porGps)
        assertNull(gps.ciudad)
    }
}
