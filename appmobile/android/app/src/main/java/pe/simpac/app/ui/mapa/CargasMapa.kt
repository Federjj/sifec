package pe.simpac.app.ui.mapa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/**
 * MapaViewModel.visible: avisa a los sondeos si el mapa se ve. Al volver (de oculto a visible) corre `alVolver` antes de
 * avisar: el sondeo de las capas base puede refrescar enseguida dentro de esta misma llamada (cambia la hora de la ultima
 * carga) y alVolver decide con la hora de antes (debeRearmarAlVolver).
 */
internal fun avisarVisible(visible: MutableStateFlow<Boolean>, si: Boolean, alVolver: () -> Unit) {
    if (si && !visible.value) alVolver()
    visible.value = si
}

/**
 * Si al volver al mapa lo ya leido se vuelve a armar enseguida con la hora de ahora (MapaViewModel.rearmarAlVolver): hay
 * una carga (`cargadoEn`) de hace `cadaMs` o mas, no hay una carga completa en curso (esa ya trae la hora nueva) y lo
 * leido es del departamento que se ve (otra zona elegida mientras tanto no se arma con lo de la anterior).
 */
internal fun debeRearmarAlVolver(ahoraMs: Long, cargadoEn: Long?, cargando: Boolean, departamento: String?, departamentoLeido: String?, cadaMs: Long): Boolean =
    cargadoEn != null && ahoraMs - cargadoEn >= cadaMs && !cargando && departamento == departamentoLeido

/**
 * Arma fuera del hilo que lo pide (`calculo`) y aplica solo si al terminar sigue el turno con que se pidio (`turno`: el de
 * MapaViewModel.turnoAplicar al pedirlo; `turnoAhora`: el de ese momento). Si otra carga empezo a aplicarse mientras se
 * armaba (el refresco del sondeo, otra zona), manda esa (MapaViewModel.rearmarAlVolver).
 */
internal suspend fun <R> armarEnSuTurno(turno: Int, turnoAhora: () -> Int, calculo: CoroutineContext, armar: suspend () -> R, aplicar: suspend (R) -> Unit) {
    val armado = withContext(calculo) { armar() }
    currentCoroutineContext().ensureActive()
    if (turnoAhora() != turno) return
    aplicar(armado)
}

/**
 * Cuantos pedidos de cada capa quedan en curso tras empezar (`si`) o terminar uno: el indicador de una capa se apaga con
 * el ultimo, no con el primero que termina (un pedido viejo cancelado que llega a su finally despues de empezar uno nuevo).
 * Una capa sin pedidos no queda en el mapa.
 */
internal fun conCarga(cuentas: Map<Capa, Int>, capa: Capa, si: Boolean): Map<Capa, Int> {
    val n = (cuentas[capa] ?: 0) + if (si) 1 else -1
    return if (n <= 0) cuentas - capa else cuentas + (capa to n)
}

/**
 * Sondeo de una capa que se refresca sola (nowcasting cada 2 min, satelite cada 30 min, las capas base cada 5 min) solo
 * mientras el mapa se ve (android14). El MapaViewModel sobrevive al cambio de pestana y a la app en segundo plano: sin
 * esto los bucles seguian gastando datos y bateria con el mapa oculto. MapaScreen marca `visible` en ON_START y ON_STOP.
 * Inicio lo usa igual: con la pantalla a la vista se vuelve a cargar cada 5 min (InicioViewModel.RECARGA_VIVA_MS).
 */
object Sondeo {
    /** Cuanto falta para la proxima consulta: 0 si nunca se consulto o si ya paso `cadaMs` desde la ultima. */
    fun espera(ultimaMs: Long?, ahoraMs: Long, cadaMs: Long): Long =
        if (ultimaMs == null) 0L else (ultimaMs + cadaMs - ahoraMs).coerceIn(0L, cadaMs)

    /**
     * Consulta enseguida y despues cada `cadaMs`, solo con `visible` en true. Con el mapa oculto no consulta; al
     * volver, consulta una vez enseguida si ya paso `cadaMs` desde la ultima y, si no, espera lo que falta. La hora
     * de la ultima consulta es la de su inicio, haya salido bien o no (un fallo no se reintenta en bucle).
     * `ultimaFuera`: cuando se hizo lo mismo fuera del sondeo (la carga completa del mapa, al abrirlo, al cambiar de zona
     * o con "Reintentar"); cuenta como la ultima consulta si es mas nueva. No termina: se corta cancelando el trabajo (al
     * apagar la capa o al limpiarse el ViewModel).
     */
    suspend fun repetir(
        visible: StateFlow<Boolean>, cadaMs: Long, ahora: () -> Long, ultimaFuera: () -> Long? = { null }, consultar: suspend () -> Unit,
    ): Nothing {
        var ultima: Long? = null
        while (true) {
            visible.first { it }
            val fuera = ultimaFuera()
            val falta = espera(listOfNotNull(ultima, fuera).maxOrNull(), ahora(), cadaMs)
            // espera lo que falta; si el mapa se oculta antes, vuelve a esperar a que se vea
            if (falta > 0 && withTimeoutOrNull(falta) { visible.first { !it } } != null) continue
            // una carga hecha fuera del sondeo mientras esperaba vuelve a contar desde ella
            if (ultimaFuera() != fuera) continue
            ultima = ahora()
            consultar()
        }
    }
}

/**
 * Pedidos que se hacen una sola vez por id (zonas de un rio, su trazo fino, su franja): el id se marca al pedir
 * para no repetirlo con cada movimiento del mapa y se desmarca si el pedido no llega a escribir (android12).
 */
object PedidoMarcado {
    /**
     * Marca `ids` en `marcas`, corre `bloque` (consulta y procesamiento) y devuelve su resultado. Si el bloque falla
     * o lo cancelan (cada movimiento del mapa cancela el pedido anterior, tambien mientras se procesa), desmarca los
     * ids para que se vuelvan a pedir. La cancelacion se vuelve a lanzar; otro fallo llama a `alFallar` y devuelve null.
     */
    suspend fun <T> correr(
        marcas: MutableSet<String>,
        ids: Collection<String>,
        alFallar: (Exception) -> Unit = {},
        bloque: suspend () -> T,
    ): T? {
        marcas += ids
        return try {
            bloque()
        } catch (e: CancellationException) {
            marcas -= ids.toSet()
            throw e
        } catch (e: Exception) {
            marcas -= ids.toSet()
            alFallar(e)
            null
        }
    }

    /**
     * Lo mismo con una marca por pedido (MarcasPedido, las zonas de los rios del pais): si el bloque falla o lo cancelan,
     * solo se quitan las marcas que siguen siendo de este pedido. Un pedido cancelado mientras lee (esa lectura no se
     * corta) puede terminar despues de que otro pidio los mismos rios: antes borraba las marcas del nuevo y esos rios se
     * volvian a pedir o la nota de la capa decia que no se esperaba nada. `bloque` recibe el numero del pedido.
     */
    internal suspend fun <T> correr(
        marcas: MarcasPedido,
        ids: Collection<String>,
        alFallar: (Exception) -> Unit = {},
        bloque: suspend (pedido: Long) -> T,
    ): T? {
        val pedido = marcas.marcar(ids)
        return try {
            bloque(pedido)
        } catch (e: CancellationException) {
            marcas.quitar(ids, pedido)
            throw e
        } catch (e: Exception) {
            marcas.quitar(ids, pedido)
            alFallar(e)
            null
        }
    }
}
