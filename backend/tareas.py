"""
Tareas periódicas del worker (backend/celery_app.py): cada cuánto corre cada una, cuánto puede tardar,
cuándo vence una corrida que quedó esperando en la cola, cuándo sale la primera después del arranque y
cuáles programa este worker (SIMPAC_TAREAS). Sin celery: las pruebas lo revisan fuera del contenedor.

SIMPAC_TAREAS (backend/config.py la lee; sin valor = 'todas'): nombres separados por coma.
  todas      todas las tareas menos las opcionales (hoy solo 'ana', el relevo de ANA)
  nombre     agrega esa tarea
  -nombre    la quita, esté donde esté en la lista (gana sobre 'todas' y sobre 'nombre')
Sin 'todas' la lista empieza vacía: 'ana' programa solo el relevo y '-push' solo no programa nada
(hay que escribir 'todas,-push'). Mayúsculas, espacios y guiones dentro del nombre dan igual
('Lluvia-Nacional' es lluvia_nacional). Un nombre desconocido se ignora y queda en el log de beat al
arrancar. SIMPAC_TAREAS decide solo qué encola beat: todas las tareas quedan registradas en el worker y
cualquiera se puede pedir a mano, programada o no:
  celery -A backend.celery_app call backend.celery_app.ana

Con dos workers sobre la misma BD (Railway y uno local en el Perú, el único al que ANA le responde) cada
uno programa lo suyo: el plan está en .env.docker.example.
"""
from __future__ import annotations

import re
from collections.abc import Iterable
from dataclasses import dataclass

PREFIJO = "backend.celery_app."   # nombre registrado de cada tarea: beat la encola por nombre
TODAS = "todas"


@dataclass(frozen=True)
class Tarea:
    nombre: str              # el de SIMPAC_TAREAS y la clave en beat_schedule
    intervalo_s: int         # beat la encola cada intervalo_s, contado desde la corrida anterior
    soft_s: int              # soft_time_limit
    hard_s: int              # time_limit
    expira_s: int            # options.expires de cada corrida
    arranque_s: int = 0      # la primera corrida sale estos segundos después de arrancar beat
    opcional: bool = False   # 'todas' no la incluye

    @property
    def nombre_celery(self) -> str:
        return PREFIJO + self.nombre


# Límites: el soft lanza SoftTimeLimitExceeded dentro de la tarea y el duro mata el proceso hijo si aun
# así no terminó. Todos quedan por debajo del intervalo: una corrida termina (o muere) antes de que beat
# encole la siguiente. SoftTimeLimitExceeded es una Exception: si llega en medio de un pedido que el
# módulo envuelve en `except Exception` (cada reporte de ANA; en la ingesta, también el ICEN y el RONI),
# cuenta como falla de esa fuente y la corrida sigue hasta el duro; si llega en otro lado (esperando a
# las descargas en paralelo, o en plena escritura, que se revierte), la corrida termina sin dejar nada,
# ni su latido (queda en el log). rios, nowcast, titular, push e hidrometria dejan de pedir a su fuente
# antes del soft (PLAZO_S de cada módulo) para escribir siempre el latido; ingesta, avisos,
# lluvia_nacional, enfen y ana no tienen ese plazo: con su fuente colgada más que el soft, esa corrida
# puede perderse sin latido y vuelve a intentarse en la siguiente.
#
# Pedidos colgados (la fuente acepta la conexión y no responde): uno de _http con reintentos
# (con_reintentos: 3 intentos de TIMEOUT 30 s, con 2 y 4 s entre ellos) cuesta ~96 s; uno de _http sin
# reintentos, ~30 s; un reporte de ANA, que tiene su propio pedido (connectors/ana.py, con un reintento:
# 2 x (CONECTAR_S 10 + LEER_S 60) + ESPERA_S 5), ~145 s.
#
# Expira: el 90 % del intervalo. Una corrida que esperó más que eso en la cola (el worker ocupado con
# otras, o recién levantado con todo encolado a la vez) ya se cruza con la siguiente y se descarta: un
# atraso nunca junta corridas viejas que repiten el mismo trabajo una detrás de otra.
#
# Arranque: cada tarea programada corre una vez al arrancar (Programador, en celery_app.py) y después una
# por intervalo. titular espera 300 s para resumir lo que ingesta, avisos, lluvia_nacional y rios acaban
# de escribir; push espera 420 s para leer ese titular (300 s más su soft de 120 s).
TAREAS: dict[str, Tarea] = {t.nombre: t for t in (
    # inventario y lluvia horaria de SENAMHI por departamento, ANA (ayer y hoy, si el relevo no está
    # fresco), ICEN y RONI, en ese orden. Corre en menos de un minuto. Con una fuente colgada, cada pedido
    # a SENAMHI, IGP o NOAA cuesta hasta ~30 s (_http sin reintentos; los de SENAMHI van de a 8 en
    # paralelo) y cada reporte de ANA hasta ~145 s, uno detrás del otro: ~290 s los dos.
    # El soft de 420 s deja ~2 min para el resto y la escritura con ANA colgada. Si aun así llega en un
    # pedido de ANA, del ICEN o del RONI, queda como falla de esa fuente y la pasada sigue, con 60 s hasta
    # el duro; si llega en plena escritura, la pasada no deja nada, ni su latido.
    Tarea("ingesta", intervalo_s=3600, soft_s=420, hard_s=480, expira_s=3240),
    # snapshot de la API en Redis: unas pocas lecturas a Supabase de hasta 20 s cada una. Su TTL (900 s,
    # SNAPSHOT_TTL) aguanta dos corridas perdidas.
    Tarea("refresh_cache", intervalo_s=300, soft_s=120, hard_s=180, expira_s=270),
    # el comunicado sale cada ~2 semanas: revisar 4 veces al día basta y sobra. Baja la página del ENFEN y,
    # si hay informe nuevo, su PDF (lo lee pypdf): 600 s alcanzan con la web del ENFEN lenta.
    Tarea("enfen", intervalo_s=6 * 3600, soft_s=600, hard_s=660, expira_s=19440),
    # avisos meteorológicos de SENAMHI: la tabla, el detalle y el mapa de cada aviso nuevo y sus textos. Una
    # corrida normal tarda menos de un minuto; cada pedido colgado cuesta ~96 s.
    Tarea("avisos", intervalo_s=3600, soft_s=600, hard_s=660, expira_s=3240),
    # tres pedidos seguidos (capa WFS de umbrales, fechas del visor y huella de prec_1; ~96 s cada uno en
    # el peor caso, ~290 s los tres: lluvia_nacional.py no tiene PLAZO_S) y la escritura, que tiene ~70 s
    # hasta el soft. Cada 30 min: las estaciones reportan cada hora, pero no todas a la misma hora.
    Tarea("lluvia_nacional", intervalo_s=1800, soft_s=360, hard_s=420, expira_s=1620),
    # SENAMHI lo renueva una vez por día hábil, de noche; la GeoServer y la web a veces se cuelgan.
    Tarea("pronostico", intervalo_s=3600, soft_s=300, hard_s=360, expira_s=3240),
    # cada 10 min, como sale el producto. nowcast.py deja de pedir horizontes a los 90 s (PLAZO_S). Una
    # corrida atrasada más de 9 min se descarta: ya viene la siguiente.
    Tarea("nowcast", intervalo_s=600, soft_s=240, hard_s=300, expira_s=540),
    # rios.py deja de pedir detalles a los 100 s (PLAZO_S): el último termina antes de ~200 s.
    Tarea("rios", intervalo_s=3600, soft_s=240, hard_s=300, expira_s=3240),
    # cada 30 min. titular.py deja de pedir al modelo a los 90 s (PLAZO_S); lo que falte sale por reglas o
    # conserva el titular anterior, y el latido se escribe siempre.
    Tarea("titular", intervalo_s=1800, soft_s=120, hard_s=180, expira_s=1620, arranque_s=300),
    # cada 5 min. push.py deja de enviar en PLAZO_S = LIMITE_S - 2 * TIMEOUT_S, con LIMITE_S = 60, que es
    # este soft (si cambia uno, cambia el otro).
    Tarea("push", intervalo_s=300, soft_s=60, hard_s=90, expira_s=270, arranque_s=420),
    # respaldo de los caudales de ANA. hidrometria.py deja de pedir a los 150 s (PLAZO_S); aun con SENAMHI
    # colgado (la lista y hasta dos reportes de madrugada, ~96 s cada uno) el latido se escribe dentro del
    # soft.
    Tarea("hidrometria", intervalo_s=3600, soft_s=360, hard_s=420, expira_s=3240),
    # relevo de ANA (backend/ingesta/relevo_ana.py): ANA no le responde al worker de Railway, así que lo
    # corre solo un worker en el Perú que la pide en SIMPAC_TAREAS. Pide los reportes de ayer y hoy, uno
    # detrás del otro, y después escribe. Con ANA colgada cada reporte cuesta hasta ~145 s y los dos ~290 s:
    # del soft de 360 s quedan ~70 s para esperar el candado de la ingesta y escribir. Si el soft llega
    # todavía en el pedido de hoy, queda como falla de ANA y el latido lo dice (caudal null); si llega en
    # plena escritura, la corrida no deja nada, ni su latido. Su latido 'ana' cuenta como fresco 90 min
    # (RELEVO_FRESCO_MIN): una corrida por hora deja margen para una lenta, no para una perdida.
    Tarea("ana", intervalo_s=3600, soft_s=360, hard_s=420, expira_s=3240, opcional=True),
)}


def _normalizar(nombre: str) -> str:
    return re.sub(r"[\s-]+", "_", nombre.strip().lower())


def leer_tareas(texto: str | None) -> tuple[tuple[str, ...], tuple[str, ...]]:
    """
    SIMPAC_TAREAS -> (tareas programadas, en el orden de TAREAS; partes que no son una tarea, tal cual
    vinieron). Vacío o None vale 'todas'. Las partes vacías (',,') se saltan sin aviso.
    """
    partes = [p.strip() for p in (texto or "").split(",") if p.strip()] or [TODAS]
    agregar: set[str] = set()
    quitar: set[str] = set()
    desconocidas: list[str] = []
    for parte in partes:
        quita = parte.startswith("-")
        nombre = _normalizar(parte[1:] if quita else parte)
        if nombre == TODAS and not quita:
            agregar.update(n for n, t in TAREAS.items() if not t.opcional)
        elif nombre in TAREAS:
            (quitar if quita else agregar).add(nombre)
        else:
            desconocidas.append(parte)
    return tuple(n for n in TAREAS if n in agregar and n not in quitar), tuple(desconocidas)


def programacion(activas: Iterable[str]) -> dict[str, dict]:
    """celery.conf.beat_schedule de las tareas `activas` (nombres de TAREAS)."""
    return {n: {"task": TAREAS[n].nombre_celery,
                "schedule": float(TAREAS[n].intervalo_s),
                "options": {"expires": float(TAREAS[n].expira_s)}}
            for n in activas}


def describir(activas: Iterable[str]) -> str:
    """Para el log de beat al arrancar: qué programa y cuándo sale la primera corrida de cada una."""
    activas = list(activas)
    if not activas:
        return "ninguna tarea programada"
    esperan = [f"{n} a los {TAREAS[n].arranque_s} s" for n in activas if TAREAS[n].arranque_s]
    primera = "al arrancar" + (f" ({', '.join(esperan)})" if esperan else "")
    cuantas = "1 tarea programada" if len(activas) == 1 else f"{len(activas)} tareas programadas"
    return f"{cuantas}: {', '.join(activas)}; primera corrida {primera}"
