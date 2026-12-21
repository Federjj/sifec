package pe.simpac.app.ui.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Esqueletos para el estado "cargando": en vez de un texto "Cargando..." se dibuja la silueta quieta de lo que va a
 * aparecer (lineas, bloques, circulos, tarjetas). Sin brillo ni animacion en bucle: en pantallas de datos de riesgo
 * nada se mueve sin parar (antes una banda de luz cruzaba la pantalla cada 1,3 s mientras durara la carga). Lo que
 * dice que algo se esta leyendo es el texto o la rueda de cada pantalla, y TalkBack oye "Cargando".
 *
 * `ProveedorEsqueleto`, `rememberEsqueleto` y `LocalEsqueleto` quedan para quien ya los usa: sin brillo no comparten
 * nada.
 */
class EstadoEsqueleto internal constructor()

/** Sin brillo no hay avance que compartir: se conserva por compatibilidad. */
@Composable
fun rememberEsqueleto(): EstadoEsqueleto = remember { EstadoEsqueleto() }

/** Se conserva por compatibilidad (nulo si nadie lo proveyo). */
val LocalEsqueleto = compositionLocalOf<EstadoEsqueleto?> { null }

/** Se conserva por compatibilidad: los esqueletos ya no tienen brillo que compartir. */
@Composable
fun ProveedorEsqueleto(contenido: @Composable () -> Unit) {
    contenido()
}

/**
 * Pinta el elemento como esqueleto: fondo `surfaceContainerHigh` quieto (un gris que se distingue tanto sobre las
 * tarjetas blancas como sobre el fondo de la pantalla; `surfaceVariant` se confundia con ambos).
 */
fun Modifier.esqueleto(forma: Shape = RoundedCornerShape(8.dp)): Modifier = composed {
    this.clip(forma).background(MaterialTheme.colorScheme.surfaceContainerHigh)
}

/**
 * Una barra de texto en esqueleto (ancho como fraccion del disponible) de `alto` fijo. Para la silueta de un
 * texto real conviene EsqueletoTexto: reserva el alto de la linea del estilo y crece con la letra del telefono.
 */
@Composable
fun EsqueletoLinea(anchoFraccion: Float = 1f, alto: Dp = 14.dp, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(anchoFraccion).height(alto).esqueleto(RoundedCornerShape(alto / 2)))
}

/**
 * Una linea de texto en esqueleto que ocupa lo mismo que una linea real de `estilo`: reserva su
 * `lineHeight` (en sp, asi crece con el tamano de letra del telefono) y dibuja una barra del 80 % del
 * tamano de la letra centrada en esa altura. Varias seguidas parecen un parrafo, y la silueta mide lo
 * mismo que el texto que la reemplaza: al llegar el dato nada salta. Para lineas de distintos estilos,
 * una por cada linea que tendra el texto real.
 */
@Composable
fun EsqueletoTexto(estilo: TextStyle, anchoFraccion: Float = 1f, modifier: Modifier = Modifier) {
    val densidad = LocalDensity.current
    val (alto, barra) = remember(estilo, densidad) { medidasDeLinea(estilo, densidad) }
    Box(modifier.fillMaxWidth(anchoFraccion).height(alto), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(barra).esqueleto(RoundedCornerShape(barra / 2)))
    }
}

/** Alto de la linea (lineHeight; si el estilo no lo trae, 1,4 veces la letra) y de la barra (0,8 de la letra). */
private fun medidasDeLinea(estilo: TextStyle, densidad: Density): Pair<Dp, Dp> = with(densidad) {
    val letra = if (estilo.fontSize.isSp) estilo.fontSize.value else 14f
    val alto = when {
        estilo.lineHeight.isSp -> estilo.lineHeight.toDp()
        estilo.lineHeight.isEm -> (letra * estilo.lineHeight.value).sp.toDp()
        else -> (letra * 1.4f).sp.toDp()
    }
    alto to (letra * 0.8f).sp.toDp()
}

/** Un bloque (foto, mapa, boton, chip ancho) en esqueleto. */
@Composable
fun EsqueletoBloque(alto: Dp, modifier: Modifier = Modifier, forma: Shape = RoundedCornerShape(12.dp)) {
    Box(modifier.fillMaxWidth().height(alto).esqueleto(forma))
}

/** Un circulo (avatar, disco del semaforo, glifo) en esqueleto. */
@Composable
fun EsqueletoCirculo(tamano: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(tamano).esqueleto(CircleShape))
}

/**
 * Marco de esqueleto con la misma forma, borde y relleno (16 dp) que `Seccion`, para armar adentro la
 * silueta de una tarjeta con EsqueletoTexto y EsqueletoBloque, linea por linea como la real.
 */
@Composable
fun EsqueletoSeccion(modifier: Modifier = Modifier, contenido: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = bordeTarjeta(),
    ) {
        Column(Modifier.padding(16.dp), content = contenido)
    }
}

/**
 * Tarjeta como `Seccion`: el titulo ocupa una linea de titleMedium mas los 8 dp de debajo y cada linea
 * una de bodyMedium, asi la silueta mide lo que una seccion real con ese numero de lineas de texto.
 */
@Composable
fun EsqueletoTarjeta(lineas: Int = 3, modifier: Modifier = Modifier, conTitulo: Boolean = true) {
    EsqueletoSeccion(modifier) {
        if (conTitulo) {
            EsqueletoTexto(MaterialTheme.typography.titleMedium, anchoFraccion = 0.45f)
            Spacer(Modifier.height(8.dp))
        }
        repeat(lineas) { i -> EsqueletoTexto(MaterialTheme.typography.bodyMedium, anchoFraccion = anchoDeLinea(i, lineas)) }
    }
}

/** `n` tarjetas en columna (separadas 12 dp, como las listas de la app). Se anuncia como "Cargando". */
@Composable
fun EsqueletoLista(n: Int = 3, modifier: Modifier = Modifier, lineas: Int = 3) {
    Column(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Cargando" },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(n) { EsqueletoTarjeta(lineas = lineas) }
    }
}

/** Anchos variados para que la silueta parezca texto: la ultima corta, las impares un poco mas cortas. */
private fun anchoDeLinea(i: Int, n: Int): Float = when {
    i == n - 1 -> 0.6f
    i % 2 == 1 -> 0.85f
    else -> 1f
}
