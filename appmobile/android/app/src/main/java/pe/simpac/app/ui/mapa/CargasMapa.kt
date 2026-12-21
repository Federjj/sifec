package pe.simpac.app.ui.mapa

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sondeo de una capa que se refresca sola (nowcasting cada 2 min, satelite cada 30 min) solo mientras el mapa se
 * ve (android14). El MapaViewModel sobrevive al cambio de pestana y a la app en segundo plano: sin esto los bucles
 * seguian gastando datos y bateria con el mapa oculto. MapaScreen marca `visible` en ON_START y ON_STOP.
 */
object Sondeo {
    /** Cuanto falta para la proxima consulta: 0 si nunca se consulto o si ya paso `cadaMs` desde la ultima. */
    fun espera(ultimaMs: Long?, ahoraMs: Long, cadaMs: Long): Long =
        if (ultimaMs == null) 0L else (ultimaMs + cadaMs - ahoraMs).coerceIn(0L, cadaMs)

    /**
     * Consulta enseguida y despues cada `cadaMs`, solo con `visible` en true. Con el mapa oculto no consulta; al
     * volver, consulta una vez enseguida si ya paso `cadaMs` desde la ultima y, si no, espera lo que falta. La hora
     * de la ultima consulta es la de su inicio, haya salido bien o no (un fallo no se reintenta en bucle). No
     * termina: se corta cancelando el trabajo (al apagar la capa o al limpiarse el ViewModel).
     */
    suspend fun repetir(visible: StateFlow<Boolean>, cadaMs: Long, ahora: () -> Long, consultar: suspend () -> Unit): Nothing {
        var ultima: Long? = null
        while (true) {
            visible.first { it }
            val falta = espera(ultima, ahora(), cadaMs)
            // espera lo que falta; si el mapa se oculta antes, vuelve a esperar a que se vea
            if (falta > 0 && withTimeoutOrNull(falta) { visible.first { !it } } != null) continue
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
}
