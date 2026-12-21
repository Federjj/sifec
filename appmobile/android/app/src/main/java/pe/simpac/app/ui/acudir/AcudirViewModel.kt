package pe.simpac.app.ui.acudir

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import pe.simpac.app.SifecApp
import pe.simpac.app.data.ZonaElegida
import pe.simpac.app.dominio.Acudir
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.PuntoCercano
import pe.simpac.app.ubicacion.Posicion
import pe.simpac.app.ubicacion.Ubicacion
import pe.simpac.app.ui.CargaUnica
import pe.simpac.app.ui.componentes.Errores

data class EstadoAcudir(
    val cargando: Boolean = true,
    val error: String? = null,                // frase lista para mostrar (Errores.frase); con puntos en pantalla, termina en "Se muestra lo último leído."
    val desde: String = "",                   // "tu ubicacion" o "el centro de Cajamarca"
    val departamento: String = "",            // departamento desde donde se mide la lista: decide la nota del SAMU
    val porGps: Boolean = false,
    val puntos: List<PuntoCercano> = emptyList(),
    val cuantosEnCaja: Int = 0,
    val obtenidoEn: Long? = null,
    val deCache: Boolean = false,
    val cargado: Boolean = false,             // punto_acudir ya respondio alguna vez: recargar no vuelve al esqueleto
)

class AcudirViewModel(app: Application) : AndroidViewModel(app) {
    private val contenedor = (app as SifecApp).contenedor
    private val _estado = MutableStateFlow(EstadoAcudir())
    val estado: StateFlow<EstadoAcudir> = _estado

    // una sola carga viva: la de la zona nueva cancela la de la anterior (si no, una carga por GPS lenta la pisaba)
    private val carga = CargaUnica(viewModelScope)
    // la zona elegida (Ajustes) de los puntos que estan en pantalla
    private var zonaMostrada: ZonaElegida? = null

    init {
        cargar()
        // La zona elegida en Inicio ("cambiar", "Usar mi ubicacion") o en Cuenta: los puntos se vuelven a pedir
        // desde el nuevo origen. Antes la seccion seguia con los de la zona anterior (y su "desde") hasta tirar
        // para actualizar; en la primera apertura seguia midiendo desde Cajamarca aunque Inicio ya fuera por GPS.
        viewModelScope.launch { contenedor.ajustes.zona.drop(1).collect { cargar() } }
    }

    fun cargar() {
        carga.lanzar {
            val conf = contenedor.ajustes.actual()
            val zona = ZonaElegida(conf.departamento, conf.usarGps)
            // otra zona: mientras se busca se ve la silueta, no los puntos de la anterior, y si falla no quedan
            // ellos con la nota de error; la misma zona (tirar para actualizar) conserva la lista en pantalla.
            // Los numeros de "Llama a" se ven siempre: ya con la nota del SAMU de la zona que se espera.
            _estado.value = if (zona != zonaMostrada) EstadoAcudir(departamento = conf.zonaEfectiva) else _estado.value.copy(cargando = true, error = null)
            val app = getApplication<Application>()
            val posicion = (if (conf.usarGps && Ubicacion.tienePermiso(app)) Ubicacion.actual(app) else null)?.takeIf { Ubicacion.enPeru(it) }
            val depto = Departamentos.porNombre(conf.departamento) ?: Departamentos.POR_DEFECTO
            val centro = posicion ?: Posicion(depto.lat, depto.lon)
            val desde = if (posicion != null) "tu ubicación" else "el centro de ${depto.capital}"
            // el departamento del origen: con GPS, el que Inicio detecto (o el de la capital mas cercana); si no, el elegido
            val departamento = if (posicion != null) conf.departamentoGps ?: Departamentos.masCercano(posicion.lat, posicion.lon).nombre else depto.nombre
            try {
                val r = contenedor.repositorio.puntosAcudir(Geo.cajaAlrededor(centro.lat, centro.lon, Acudir.RADIO_KM))
                ensureActive()   // reemplazada por la carga de otra zona: no escribe
                _estado.value = EstadoAcudir(
                    cargando = false, desde = desde, departamento = departamento, porGps = posicion != null,
                    puntos = Acudir.paraTarjeta(r.dato, centro.lat, centro.lon),
                    cuantosEnCaja = r.dato.size, obtenidoEn = r.obtenidoEn, deCache = r.deCache, cargado = true,
                )
                zonaMostrada = zona
            } catch (e: CancellationException) {
                throw e   // cancelada por una carga nueva: no es un error que mostrar
            } catch (e: Exception) {
                ensureActive()
                val previo = _estado.value
                // con puntos de esta misma zona ya en pantalla se conservan y la seccion avisa que no se pudo actualizar
                _estado.value = if (previo.cargado) {
                    previo.copy(cargando = false, error = Errores.conLoUltimo(Errores.frase(e, "No se pudo actualizar la lista")))
                } else {
                    EstadoAcudir(
                        cargando = false, desde = desde, departamento = departamento, porGps = posicion != null,
                        error = Errores.frase(e, "No se pudieron leer los puntos"),
                    )
                }
            }
        }
    }
}
