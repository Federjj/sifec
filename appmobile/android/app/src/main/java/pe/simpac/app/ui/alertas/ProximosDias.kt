package pe.simpac.app.ui.alertas

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import pe.simpac.app.data.AlertaActual
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Proximas
import pe.simpac.app.dominio.Senamhi
import pe.simpac.app.dominio.TarjetaProxima
import pe.simpac.app.ui.Intents
import pe.simpac.app.ui.componentes.BotonEnlace
import pe.simpac.app.ui.componentes.EtiquetaNivel
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.bordeTarjeta

/**
 * Una fila de "Próximos días" (pages/Alertas.jsx ListaProximas): un aviso de SENAMHI por lluvias en un dia que viene.
 * - `nivel`: con el que contara (el color de la etiqueta); `etiqueta`: "Aviso naranja" o "Aviso naranja en parte".
 * - `titulo`: "Aviso N.º 533 de SENAMHI"; `frase`: "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de
 *   Cajamarca).", con su punto.
 * - `zonas`: en el resto del pais, sus departamentos ("Apurímac, Huánuco y Pasco"); null en el departamento.
 * - `cuota`: en el departamento, hasta donde llega su color mas alto ("Rojo: 12 % de sus estaciones de lluvia.").
 */
data class FilaProxima(
    val clave: String,
    val nivel: Nivel,
    val etiqueta: String,
    val titulo: String,
    val frase: String,
    val zonas: String?,
    val cuota: String?,
)

/**
 * Lo que dice el bloque "Próximos días" (pages/Alertas.jsx ProximosDias): `fallo`, que la consulta fallo (sin filas);
 * `aqui`, las del departamento, con su subtitulo "En Cajamarca" en "Todo el país"; `resto`, las de los demas
 * departamentos (solo en "Todo el país"), con "En el resto del país"; `pie`, el pie con su fuente y su enlace (con filas).
 */
data class BloqueProximos(
    val fallo: Boolean,
    val subtituloAqui: String?,
    val aqui: List<FilaProxima>,
    val subtituloResto: String?,
    val resto: List<FilaProxima>,
    val pie: Boolean,
)

/**
 * El bloque de Alertas con los avisos de SENAMHI por lluvias que empiezan en los proximos dias, como la web: en "Mi zona",
 * los del departamento; en "Todo el país", primero los del departamento y despues los del resto del pais. En silencio si
 * no hay ninguno (sin afirmar que no haya); si la consulta fallo, lo dice con su "Reintentar". Nunca entran en la lista,
 * en "N alertas y avisos oficiales" ni en el nivel de hoy: todavia no rigen (Proximas).
 */
object ProximosDias {
    const val TITULO = "Próximos días"
    const val FALLO = "No se pudo consultar los avisos de SENAMHI que empiezan en los próximos días."
    const val RESTO = "En el resto del país"
    const val PIE = "Todavía no rigen: el nivel de hoy no los cuenta. Fuente: SENAMHI (avisos oficiales)."
    const val VER_AVISOS = "Ver los avisos"

    /** La pagina de los avisos meteorologicos de SENAMHI (la web: ENLACES_SENAMHI.avisos); solo si es https. */
    val ENLACE: String? = Senamhi.AVISOS_METEOROLOGICOS.takeIf { it.startsWith("https://") }

    /**
     * El bloque para un filtro (pages/Alertas.jsx ProximosDias): `proximas`, las filas de Repositorio.alertasProximas
     * (null: no se leyeron); `fallo`, su consulta fallo; `miZona`, el filtro "Mi zona"; `nivel`, el filtro de nivel de la
     * web (null: todos). null si no hay nada que decir.
     */
    fun bloque(
        proximas: List<AlertaActual>?, fallo: Boolean, departamento: String, miZona: Boolean, ahoraMs: Long, nivel: Nivel? = null,
    ): BloqueProximos? {
        val depto = departamento.takeIf { it.isNotBlank() }
        val listas = Proximas.preparar(proximas, depto, ahoraMs, nivel)
        val verResto = !miZona && listas.resto.isNotEmpty()
        val fallida = fallo && proximas == null
        if (!fallida && listas.aqui.isEmpty() && !verResto) return null
        return BloqueProximos(
            fallo = fallida,
            // en "Todo el país" cada parte lleva su subtitulo: una fila sin "en parte de" no nombra el departamento
            subtituloAqui = if (!miZona && listas.aqui.isNotEmpty()) "En $depto" else null,
            aqui = listas.aqui.map { fila(it, depto) },
            subtituloResto = if (verResto) RESTO else null,
            resto = if (verResto) listas.resto.map { fila(it, null) } else emptyList(),
            pie = listas.aqui.isNotEmpty() || verResto,
        )
    }

    /** Una fila: con `departamento`, su frase y su cuota del color; sin el, la frase de sus zonas y sus departamentos. */
    private fun fila(t: TarjetaProxima, departamento: String?): FilaProxima = FilaProxima(
        clave = t.clave,
        nivel = t.nivel,
        etiqueta = Proximas.etiqueta(t),
        titulo = TarjetasAlertas.titulo(t.alerta),
        frase = Proximas.frasePrevista(t, departamento) + ".",
        zonas = if (departamento == null) Proximas.textoZonas(t.zonas) else null,
        cuota = departamento?.let { Proximas.cuotaColor(t, it) }?.let { "$it." },
    )
}

/**
 * El bloque "Próximos días" en la lista de Alertas: su titulo, el fallo con "Reintentar", las filas del departamento y
 * las del resto del pais en tarjetas con divisiones, y el pie con el enlace a los avisos de SENAMHI.
 */
@Composable
internal fun BloqueProximosDias(b: BloqueProximos, onReintentar: () -> Unit, modifier: Modifier = Modifier) {
    val contexto = LocalContext.current
    val vista = LocalView.current
    Column(modifier.fillMaxWidth().testTag("proximos_dias")) {
        Spacer(Modifier.height(8.dp))
        Text(ProximosDias.TITULO, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (b.fallo) {
            Text(ProximosDias.FALLO, style = MaterialTheme.typography.bodyMedium)
            BotonEnlace("Reintentar") { Haptica.toque(vista); onReintentar() }
        }
        b.subtituloAqui?.let { SubtituloProximos(it) }
        if (b.aqui.isNotEmpty()) ListaProximas(b.aqui)
        b.subtituloResto?.let { SubtituloProximos(it, Modifier.padding(top = if (b.aqui.isNotEmpty()) 16.dp else 0.dp)) }
        if (b.resto.isNotEmpty()) ListaProximas(b.resto)
        if (b.pie) {
            Spacer(Modifier.height(12.dp))
            LineaFuente(ProximosDias.PIE)
            ProximosDias.ENLACE?.let { url ->
                BotonEnlace(ProximosDias.VER_AVISOS) { Haptica.toque(vista); Intents.abrirNavegador(contexto, url) }
            }
        }
    }
}

/** "En Cajamarca" o "En el resto del país", chico y en el color tenue del texto. */
@Composable
private fun SubtituloProximos(texto: String, modifier: Modifier = Modifier) {
    LineaFuente(texto, modifier.padding(bottom = 8.dp))
}

/** Las filas en una tarjeta con borde fino, separadas por una linea. */
@Composable
private fun ListaProximas(filas: List<FilaProxima>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = bordeTarjeta(),
    ) {
        filas.forEachIndexed { i, f ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EtiquetaNivel(f.nivel, Modifier.align(Alignment.CenterVertically), texto = f.etiqueta)
                    Text(
                        f.titulo,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
                Text(f.frase, style = MaterialTheme.typography.bodyMedium)
                f.zonas?.let { LineaFuente(it) }
                f.cuota?.let { LineaFuente(it) }
            }
        }
    }
}
