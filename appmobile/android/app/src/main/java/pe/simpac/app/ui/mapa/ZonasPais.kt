package pe.simpac.app.ui.mapa

import pe.simpac.app.dominio.HidroSenamhi

/** Lo que pedirZonas toma de lo ya leido: las filas de cada rio para pintar y los rios que respondieron sin zonas. */
internal data class ZonasDeMemoria(val pintar: Map<String, List<ZonaLeida>>, val sinZonas: Set<String>)

/**
 * Lo ya leido de las zonas de cada rio del pais (zonasRio.js, su cache por rio): las filas de los rios con zonas, los
 * usados hace mas tiempo primero, y aparte los rios que respondieron sin zonas (solo su hora: no ocupan lugar). Al
 * guardar se recorta a `maximo` rios con zonas sin sacar nunca uno pintado: cada carga y cada refresco vuelven a armar
 * desde aqui las zonas que se ven, y sin su memoria se apagaban y se volvian a pedir (parpadeo y descarga de mas).
 * Se usa solo desde el hilo principal.
 */
internal class MemoriaZonas(private val maximo: Int) {
    // los rios con zonas, del usado hace mas tiempo al mas reciente (orden de acceso), con su hora y sus filas
    private val conFilas = LinkedHashMap<String, Pair<Long, List<ZonaLeida>>>(16, 0.75f, true)
    // los que respondieron sin zonas, con su hora: no se recortan (no ocupan lugar)
    private val vacios = HashMap<String, Long>()

    /**
     * Guarda lo que respondio un rio (`filas` vacia: no tiene zonas) y recorta los rios con zonas a `maximo` sacando los
     * usados hace mas tiempo, salvo los de `pintados` y el que se guarda: esos se quedan aunque se pase del tope.
     */
    fun guardar(id: String, leidasEn: Long, filas: List<ZonaLeida>, pintados: Set<String>) {
        if (filas.isEmpty()) {
            conFilas.remove(id)
            vacios[id] = leidasEn
            return
        }
        vacios.remove(id)
        conFilas[id] = leidasEn to filas
        if (conFilas.size <= maximo) return
        val it = conFilas.keys.iterator()
        while (conFilas.size > maximo && it.hasNext()) {
            val k = it.next()
            if (k != id && k !in pintados) it.remove()
        }
    }

    /**
     * Los rios de `ids` leidos hace menos de `ttlMs` (zonasRio.js pedirZonas, de su cache): se pintan sin pedirlos (los
     * que respondieron sin zonas, con la lista vacia) y los sin zonas se vuelven a anotar asi.
     */
    fun deMemoria(ids: List<String>, ahoraMs: Long, ttlMs: Long): ZonasDeMemoria {
        val pintar = LinkedHashMap<String, List<ZonaLeida>>()
        val sin = HashSet<String>()
        for (id in ids) {
            val con = conFilas[id]
            if (con != null) {
                if (ahoraMs - con.first < ttlMs) pintar[id] = con.second
                continue
            }
            val vacio = vacios[id] ?: continue
            if (ahoraMs - vacio < ttlMs) { pintar[id] = emptyList(); sin += id }
        }
        return ZonasDeMemoria(pintar, sin)
    }

    /** Las filas de un rio con zonas, sin mirar su hora (lo pintado se vuelve a armar con cada carga); null si no estan. */
    fun filas(id: String): List<ZonaLeida>? = conFilas[id]?.second

    /** Los rios con zonas que se guardan, del usado hace mas tiempo al mas reciente. */
    val conZonas: List<String> get() = conFilas.keys.toList()

    /** Los rios que respondieron sin zonas. */
    val sinZonas: Set<String> get() = vacios.keys.toSet()
}

/**
 * Los rios pedidos, cada uno con el pedido que lo marco (un numero por pedido): un pedido viejo que termina tarde (su
 * lectura no se corta al cancelarlo) solo quita sus propias marcas, nunca las de un pedido nuevo de los mismos rios.
 * Se usa solo desde el hilo principal.
 */
internal class MarcasPedido {
    private val marcas = HashMap<String, Long>()
    private var ultimo = 0L

    /** Marca `ids` con un pedido nuevo y devuelve su numero. */
    fun marcar(ids: Collection<String>): Long {
        val pedido = ++ultimo
        for (id in ids) marcas[id] = pedido
        return pedido
    }

    /** Quita las marcas de `ids` que siguen siendo de `pedido`. */
    fun quitar(ids: Collection<String>, pedido: Long) {
        for (id in ids) if (marcas[id] == pedido) marcas.remove(id)
    }

    /** Quita las marcas de `ids`, sean del pedido que sean (los rios que quedaron lejos de la vista). */
    fun soltar(ids: Collection<String>) {
        for (id in ids) marcas.remove(id)
    }

    fun limpiar() = marcas.clear()

    operator fun contains(id: String): Boolean = id in marcas

    val ids: Set<String> get() = marcas.keys.toSet()
}

/**
 * Vuelve a armar con el estado de una carga las zonas de los rios pintados (MapaViewModel.aplicar). Si mientras se arman
 * se pinta otro rio (un pedido de la vista que termino en medio, con el estado viejo), tambien se arma, hasta que no
 * quede ninguno con el estado viejo; los que dejaron de estar pintados en medio (quedaron lejos) no vuelven. `armar`
 * devuelve las zonas de cada rio pedido, o null si la carga ya no vale (llego otra): entonces devuelve null.
 */
internal suspend fun rearmarPintados(
    pintados: () -> Set<String>,
    armar: suspend (Set<String>) -> Map<String, List<ZonaDibujo>>?,
): Map<String, List<ZonaDibujo>>? {
    val hechas = LinkedHashMap<String, List<ZonaDibujo>>()
    while (true) {
        val faltan = pintados() - hechas.keys
        if (faltan.isEmpty()) break
        val nuevas = armar(faltan) ?: return null
        for (id in faltan) hechas[id] = nuevas[id].orEmpty()
    }
    val siguen = pintados()
    return hechas.filterKeys { it in siguen }
}

/**
 * Las zonas pintadas de un rio cuyas filas ya no estan en la memoria, armadas de nuevo con el estado de ahora mientras se
 * vuelven a pedir: cada pedazo con el estado nuevo del rio pero sin lo que dice la hidrometria de SENAMHI cerca de cada
 * pedazo (sin las filas no se puede partir), asi que ninguno va en azul por SENAMHI: en gris sin una medicion de ANA que
 * lo respalde, con el color de su nivel si el rio tiene senales. Nunca con el tono viejo ni quitandolas del mapa.
 */
internal fun zonasSinMemoria(rio: RioZonas, pintadas: List<ZonaDibujo>, ctx: CtxZonas): List<ZonaDibujo> =
    zonasDelRio(rio, pintadas.map { it.comoLeida() }, HidroSenamhi.PorRio.VACIO, ctx)

/** La fila con la que se armo una zona pintada (cada pedazo guarda su propia forma y su area). */
private fun ZonaDibujo.comoLeida(): ZonaLeida = ZonaLeida(clave, rioAna, subtipo, areaKm2, metodo, fuente, licencia, nota, atribucion, poligonos)
