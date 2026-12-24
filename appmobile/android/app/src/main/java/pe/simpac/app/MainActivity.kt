package pe.simpac.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import pe.simpac.app.ui.AppSifec
import pe.simpac.app.ui.Pestana
import pe.simpac.app.ui.theme.SifecTheme

class MainActivity : ComponentActivity() {
    companion object {
        /** Extra con la ruta de la web ("/alertas", "/cuenta"...) que manda la notificacion o la pantalla Cuenta. */
        const val EXTRA_RUTA = "ruta"
    }

    /** Pestana que pide la notificacion al tocarla (cambia con cada intent nuevo). */
    private var pestanaPedida by mutableStateOf<Pestana?>(null)
    private var vecesPedida by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Pantalla de arranque del sistema (Theme.SIFEC.Splash: fondo azul oscuro y la gota); al dibujar
        // el primer cuadro de Compose pasa sola al tema normal (postSplashScreenTheme). Va antes de super.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Al recrearse (rotar, volver despues de que Android cerro el proceso) la navegacion ya restauro la
        // pantalla donde estaba la persona: seguir otra vez la ruta del intent la sacaria de ahi.
        seguirRuta(intent, restaurada = savedInstanceState != null)
        // mientras la app esta en pantalla (STARTED), los caudales de ANA que lee este telefono tambien van a SIFEC
        // (data/RelevoAna.kt); en segundo plano o cerrada, nada
        lifecycleScope.launch { (application as SifecApp).contenedor.relevoAna.seguir(lifecycle) }
        setContent {
            SifecTheme {
                AppSifec(pestanaInicial = pestanaPedida, vecesPedida = vecesPedida)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // de vuelta al frente: FCM queda como dice Ajustes (si el ultimo cambio de suscripcion fallo, se reintenta ya)
        (application as SifecApp).contenedor.alVolverAlFrente()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        seguirRuta(intent, restaurada = false)
    }

    private fun seguirRuta(intent: Intent?, restaurada: Boolean) {
        val ruta = RutaDeIntent.aSeguir(intent?.getStringExtra(EXTRA_RUTA), intent?.flags ?: 0, restaurada)
        // leida una vez: nadie vuelve a seguir la ruta con este mismo intent
        intent?.removeExtra(EXTRA_RUTA)
        if (ruta == null) return
        pestanaPedida = Pestana.desdeRuta(ruta)
        vecesPedida += 1
    }
}

/**
 * Si se sigue la ruta que trae el intent de la actividad ("/alertas" al tocar una notificacion). No se sigue:
 * - al recrearse la actividad (`restaurada`: rotar, volver despues de que Android cerro el proceso), porque la
 *   navegacion ya restauro donde estaba la persona;
 * - al abrir la app desde Recientes (FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY): Android repite el intent con que se
 *   abrio la tarea, el de la notificacion vieja, y llevaria de nuevo a Alertas;
 * - sin ruta o con una ruta en blanco.
 */
object RutaDeIntent {
    fun aSeguir(ruta: String?, flags: Int, restaurada: Boolean): String? = when {
        ruta.isNullOrBlank() -> null
        restaurada -> null
        (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0 -> null
        else -> ruta
    }
}
