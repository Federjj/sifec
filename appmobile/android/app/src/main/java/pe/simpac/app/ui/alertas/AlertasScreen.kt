package pe.simpac.app.ui.alertas

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.Intents
import pe.simpac.app.ui.componentes.AvisoDato
import pe.simpac.app.ui.componentes.BotonEnlace
import pe.simpac.app.ui.componentes.ContenidoConEstado
import pe.simpac.app.ui.componentes.Errores
import pe.simpac.app.ui.componentes.EsqueletoBloque
import pe.simpac.app.ui.componentes.EsqueletoTexto
import pe.simpac.app.ui.componentes.EstadoVacio
import pe.simpac.app.ui.componentes.EtiquetaNivel
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.LocalAvisador
import pe.simpac.app.ui.componentes.PieReferencial
import pe.simpac.app.ui.componentes.RefrescarAlTirar
import pe.simpac.app.ui.componentes.Transiciones
import pe.simpac.app.ui.componentes.bordeTarjeta

@Composable
fun AlertasScreen(vm: AlertasViewModel = viewModel()) {
    val estado by vm.estado.collectAsStateWithLifecycle()
    val avisador = LocalAvisador.current
    // una recarga fallida con la lista ya en pantalla se avisa abajo; sin lista, la pantalla muestra el error. El texto
    // ya viene para la persona ("No se pudieron actualizar las alertas. Revisa tu conexión..."), sin host ni codigo
    LaunchedEffect(estado.error, estado.cargadas) {
        val e = estado.error
        if (e != null && estado.cargadas) avisador.avisar(e, accion = "Reintentar") { vm.cargar() }
    }
    // a la vista, la lista se recarga sola cada 5 min y al volver si ya paso ese tiempo
    LifecycleStartEffect(vm) {
        vm.visible(true)
        onStopOrDispose { vm.visible(false) }
    }
    AlertasContenido(estado, onFiltrar = { vm.filtrar(it) }, onReintentar = { vm.cargar() })
}

/**
 * Alertas sin estado propio: esqueleto de lista en el primer cargado, "tirar para actualizar" con datos, cruce
 * con fundido corto entre "Mi zona" y "Todo el pais", filas con clave y movimiento al reordenarse, estado vacio
 * con la linea del resumen siempre visible y error con "Reintentar". Sin entradas escalonadas: es una pantalla de
 * datos y las tarjetas aparecen juntas.
 */
@Composable
fun AlertasContenido(estado: EstadoAlertas, onFiltrar: (Boolean) -> Unit, onReintentar: () -> Unit) {
    val vista = LocalView.current
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Alertas", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            FilterChip(selected = estado.soloMiZona, onClick = { Haptica.toque(vista); onFiltrar(true) }, label = { Text("Mi zona") })
            FilterChip(selected = !estado.soloMiZona, onClick = { Haptica.toque(vista); onFiltrar(false) }, label = { Text("Todo el país") })
        }
        ContenidoConEstado(
            // sin la zona todavia (Ajustes aun no respondio) "Mi zona" no sabria que filtrar: sigue el esqueleto
            cargando = (estado.cargando && !estado.cargadas) || !estado.zonaLeida,
            error = estado.error?.takeIf { !estado.cargadas },
            onReintentar = onReintentar,
            modifier = Modifier.fillMaxSize(),
            esqueleto = { EsqueletoAlertas() },
        ) {
            RefrescarAlTirar(refrescando = estado.cargando && estado.cargadas, onRefrescar = onReintentar, modifier = Modifier.fillMaxSize()) {
                AnimatedContent(
                    targetState = estado.soloMiZona,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        fadeIn(tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing)) togetherWith
                            fadeOut(tween(Transiciones.DESAPARECER_MS, easing = FastOutSlowInEasing))
                    },
                    label = "filtroAlertas",
                ) { miZona ->
                    ListaAlertas(estado, miZona, onReintentar = onReintentar)
                }
            }
        }
    }
}

/** Movimiento de cada fila de la lista: fundido al entrar o salir y desplazamiento al reordenarse. */
private fun LazyItemScope.filaAnimada(): Modifier = Modifier.animateItem(
    fadeInSpec = tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing),
    placementSpec = tween<IntOffset>(Transiciones.APARECER_MS, easing = FastOutSlowInEasing),
    fadeOutSpec = tween(Transiciones.DESAPARECER_MS, easing = FastOutSlowInEasing),
)

/** Linea chica con cifras (horas, conteos): como LineaFuente, con cifras tabulares. */
@Composable
private fun LineaDato(texto: String, modifier: Modifier = Modifier) {
    Text(
        texto,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** El titulo de la seccion de las alertas de rio de lo que el telefono leyo de ANA. */
internal const val TITULO_ANA_TELEFONO = "Según la medición de ANA que leyó tu teléfono"

/** Esas alertas no las manda SIFEC: no llegan como notificacion. */
internal const val SIN_NOTIFICACION = "Estas alertas no llegan como notificación."

/** La lista para un filtro dado (se le pasa el filtro y no se lee del estado, para que la lista que se va no cambie durante el cruce). */
@Composable
private fun ListaAlertas(estado: EstadoAlertas, miZona: Boolean, onReintentar: () -> Unit) {
    val (oficiales, lluvia) = remember(estado.todas, estado.departamento, miZona) {
        estado.tarjetasCon(miZona).partition { it.oficial }
    }
    // las alertas de rio de lo que el telefono leyo de ANA (el servidor no la recibe), en su seccion
    val telefono = remember(estado.anaTelefono, estado.departamento, miZona) { estado.tarjetasTelefono(miZona) }
    // "Próximos días", con la hora en que se leyo la lista (EstadoAlertas.proximos): lo que empezo despues sigue aqui hasta que
    // la recarga lo pase a ella, aunque este bloque se vuelva a armar antes (otro filtro, volver a la pestana)
    val proximos = remember(estado.proximas, estado.falloProximas, estado.departamento, miZona, estado.obtenidoEn) {
        estado.proximos(miZona, System.currentTimeMillis())
    }
    val ambito = estado.ambito(miZona)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (estado.deCache) {
            item(key = "cache") {
                // no dice "Sin conexión": el Repositorio da la copia por cualquier fallo (tambien con SIFEC caido)
                AvisoDato(Errores.copiaGuardada(estado.obtenidoEn), filaAnimada(), fuerte = true)
            }
        }
        item(key = "resumen") {
            // un aviso de SENAMHI que cubre 19 departamentos es una tarjeta y cuenta uno (TarjetasAlertas)
            val revisado = estado.obtenidoEn?.let { " Revisado ${Tiempo.diaHora(it)}." } ?: ""
            LineaDato("${TarjetasAlertas.resumen(oficiales.size + telefono.size, ambito)}.$revisado", filaAnimada())
        }
        if (oficiales.isEmpty() && telefono.isEmpty()) {
            item(key = "vacio") {
                // "no hay" solo de lo que SIFEC pudo revisar: con ANA atrasada o el lector de avisos caido, lo que falta
                val (titulo, texto) = VacioAlertas.textos(miZona, ambito, estado.revision(miZona), estado.fallaAvisos, estado.avisosConfirmados)
                EstadoVacio(
                    icono = Icons.Outlined.Notifications,
                    titulo = titulo,
                    texto = texto,
                    modifier = filaAnimada(),
                    accionTexto = "Actualizar",
                    onAccion = onReintentar,
                )
            }
        } else {
            // con alertas en la lista, lo que no se pudo revisar va arriba, una vez (la web: notasAlertas)
            val notas = VacioAlertas.notasConLista(estado.revision(miZona)) + listOfNotNull(estado.fallaAvisos)
            if (notas.isNotEmpty()) item(key = "notas_fuentes") { LineaDato(notas.joinToString(" "), filaAnimada()) }
        }
        items(oficiales, key = { it.clave }) { TarjetaAlerta(it, filaAnimada()) }
        if (telefono.isNotEmpty()) {
            item(key = "ana_telefono") {
                Column(filaAnimada()) {
                    Spacer(Modifier.height(8.dp))
                    Text(TITULO_ANA_TELEFONO, style = MaterialTheme.typography.titleMedium)
                    LineaFuente(listOfNotNull(estado.lineaAnaTelefono, SIN_NOTIFICACION).joinToString(" "))
                }
            }
            // la clave lleva su prefijo: la misma estacion no choca con una tarjeta del servidor
            items(telefono, key = { "telefono:${it.clave}" }) { TarjetaAlerta(it, filaAnimada()) }
        }
        if (lluvia.isNotEmpty()) {
            item(key = "lluvia") {
                Column(filaAnimada()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Lluvia medida (no es un aviso oficial)", style = MaterialTheme.typography.titleMedium)
                    LineaFuente("Una estación de SENAMHI midió más lluvia que su referencia. Es lo que midió esa estación, no un aviso de SENAMHI.")
                }
            }
            items(lluvia, key = { it.clave }) { TarjetaAlerta(it, filaAnimada()) }
        }
        // los avisos por lluvias que empiezan en los proximos dias: aparte, sin contar en el resumen (todavia no rigen)
        proximos?.let { b -> item(key = "proximos") { BloqueProximosDias(b, onReintentar, filaAnimada()) } }
        item(key = "pie") {
            Column(filaAnimada()) {
                Spacer(Modifier.height(4.dp))
                PieReferencial()
            }
        }
    }
}

/**
 * Tarjeta de una alerta: etiqueta del nivel y tipo arriba, titulo en lenguaje claro, zona con icono, el texto de
 * la fuente, la linea de fuente con la hora y el enlace para verificarla. Un aviso de SENAMHI con varios niveles
 * (en "Todo el pais") lista cada nivel con un punto de su color y sus departamentos; en "Mi zona" lleva el nivel de
 * tu departamento y, si en otras zonas es mas alto, lo dice. Borde del color del nivel si es oficial (siempre con
 * la etiqueta en texto); la lluvia medida lleva el borde fino comun.
 */
@Composable
fun TarjetaAlerta(t: TarjetaAlertaVista, modifier: Modifier = Modifier) {
    val contexto = LocalContext.current
    val vista = LocalView.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = if (t.oficial) BorderStroke(2.dp, Color(t.nivel.fondo)) else bordeTarjeta(),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = if (t.enlace != null) 4.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                EtiquetaNivel(t.nivel)
                Text(t.tipoTexto, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(t.titulo, style = MaterialTheme.typography.titleMedium)
            if (t.lineaZona.isNotEmpty()) {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        Icons.Outlined.Place,
                        contentDescription = "Zona",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp).size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(t.lineaZona, style = MaterialTheme.typography.bodyMedium)
                }
            }
            t.tramos.forEach { TramoFila(it) }
            t.detalle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            t.masAltoEnOtrasZonas?.let { Text(TarjetasAlertas.textoOtrasZonas(it), style = MaterialTheme.typography.bodyMedium) }
            LineaDato("Fuente: ${Alertas.fuenteTexto(t.alerta)}. ${Tiempo.horaConHace(Tiempo.parsearMs(t.alerta.ts))}")
            t.enlace?.let { e -> BotonEnlace(e.texto) { Haptica.toque(vista); Intents.abrirNavegador(contexto, e.url) } }
        }
    }
}

/** Un nivel de un aviso: punto del color del nivel (que nunca va solo: el nombre del nivel lo acompana), sus departamentos y su texto. */
@Composable
private fun TramoFila(t: TramoAviso) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).background(Color(t.nivel.fondo), CircleShape))
        Spacer(Modifier.width(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${t.nombre}: ${t.zonasTexto}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            t.detalle?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/*
 * ---------- Esqueleto: la linea de resumen y cuatro tarjetas con la silueta de TarjetaAlerta ----------
 * Cada linea es EsqueletoTexto con el estilo del texto que la reemplaza (reserva su alto de linea y crece con la
 * letra del telefono): al llegar las alertas nada salta.
 */

@Composable
private fun EsqueletoAlertas() {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        EsqueletoTexto(MaterialTheme.typography.bodySmall, anchoFraccion = 0.8f)
        repeat(4) { EsqueletoTarjetaAlerta() }
    }
}

@Composable
private fun EsqueletoTarjetaAlerta() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = bordeTarjeta(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                EsqueletoBloque(24.dp, Modifier.width(84.dp), RoundedCornerShape(999.dp))
                EsqueletoTexto(MaterialTheme.typography.bodySmall, modifier = Modifier.width(72.dp))   // tipo
            }
            EsqueletoTexto(MaterialTheme.typography.titleMedium, anchoFraccion = 0.75f)   // titulo
            EsqueletoTexto(MaterialTheme.typography.bodyMedium, anchoFraccion = 0.5f)     // zona
            EsqueletoTexto(MaterialTheme.typography.bodyMedium)                           // texto de la fuente
            EsqueletoTexto(MaterialTheme.typography.bodyMedium, anchoFraccion = 0.9f)
            EsqueletoTexto(MaterialTheme.typography.bodySmall, anchoFraccion = 0.6f)      // fuente y hora
        }
    }
}
