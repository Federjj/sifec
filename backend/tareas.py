"""
Tareas periódicas del worker (backend/celery_app.py): cada cuánto corre cada una, cuánto puede tardar,
cuándo vence una corrida que quedó esperando en la cola, cuándo sale la primera después del arranque
(con la espera de SIMPAC_ARRANQUE_S) y cuáles programa este worker (SIMPAC_TAREAS). Sin celery: las
pruebas lo revisan fuera del contenedor.

SIMPAC_TAREAS (backend/config.py la lee; sin valor = 'todas'): nombres separados por coma.
  todas      todas las tareas menos las opcionales (hoy solo 'ana', el relevo de ANA; el relevo
             comunitario, 'ana_comunidad', sí va: no sale a la red)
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
    arranque_s: int = 0      # la primera corrida sale estos segundos después de la espera del arranque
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
# ni su latido (queda en el log). rios, nowcast, titular, push, hidrometria, quebradas y avisos dejan de
# pedir a su fuente antes del soft (PLAZO_S de cada módulo) para escribir siempre el latido; ingesta,
# lluvia_nacional, enfen y ana no tienen ese plazo: con su fuente colgada más que el soft, esa corrida
# puede perderse sin latido y vuelve a intentarse en la siguiente.
#
# Pedidos colgados (connectors/_http.py: CONECTAR_S 10 s para conectar y TIMEOUT 30 s para cada lectura).
# Si la fuente acepta la conexión y no responde, uno de _http con reintentos (con_reintentos: 3 intentos,
# con 2 y 4 s entre ellos) cuesta ~96 s, y hasta ~126 s si además cada conexión tarda sus 10 s; uno de
# _http sin reintentos, ~30 s (hasta ~40 s); un reporte de ANA, que tiene su propio pedido
# (connectors/ana.py, con un reintento: 2 x (CONECTAR_S 10 + LEER_S 60) + ESPERA_S 5), ~145 s. Si no deja
# ni conectar (SENAMHI y ANA desde Railway, 21-12-2026), cada intento cuesta 10 s y a las 2 conexiones
# agotadas seguidas el servidor queda dado por caído 10 min (FALLAS_CAIDO, CAIDO_S): sus pedidos fallan en
# el acto, también los de las demás tareas del mismo proceso. El primero cuesta ~22 s con reintentos (~25 s
# un reporte de ANA, y el segundo nada) y, pasados los 10 min, un solo intento de 10 s lo vuelve a dar por
# caído.
#
# Expira: el 90 % del intervalo. Una corrida que esperó más que eso en la cola (el worker ocupado con
# otras, o recién levantado con todo encolado a la vez) ya se cruza con la siguiente y se descarta: un
# atraso nunca junta corridas viejas que repiten el mismo trabajo una detrás de otra.
#
# Arranque: cada tarea programada corre una vez después de la espera del arranque y después una por
# intervalo (Programador, en celery_app.py). La espera es SIMPAC_ARRANQUE_S (backend/config.py: 120 s si
# no se pone; docker-compose.yml pone 0). En un despliegue de Railway el contenedor nuevo arranca con el
# viejo todavía conectado al mismo Redis, y cualquiera de los dos toma lo que beat encola: el 21-12-2026 a
# las 13:39 el viejo se quedó, en los primeros 5 s, con las primeras corridas de pronostico, rios y
# lluvia_nacional (las hizo con el código anterior) y descartó hidrometria, que no conocía; el nuevo las
# corrió recién en su siguiente vuelta. Railway apaga el viejo poco después de dar por activo al nuevo
# (sin healthcheck, apenas arranca) y no dice cuánto se solapan; el viejo tomó corridas hasta 5 s después
# de arrancar el beat nuevo: 120 s dejan margen. Con docker compose no hace falta: apaga el contenedor
# viejo antes de levantar el nuevo. titular espera además 300 s para resumir lo que ingesta, avisos,
# lluvia_nacional y rios acaban de escribir; push, 420 s, para leer ese titular (300 s más su soft de 120 s).
TAREAS: dict[str, Tarea] = {t.nombre: t for t in (
    # inventario de SENAMHI (los departamentos de SIMPAC_LLUVIA_DEPTS y uno más por turno, recolectar.py) y
    # su lluvia horaria, ANA (ayer y hoy, si el relevo no está fresco), ICEN y RONI, en ese orden. Corre en
    # menos de un minuto. Con una fuente colgada, cada pedido a SENAMHI, IGP o NOAA cuesta hasta ~40 s
    # (_http sin reintentos; las páginas del inventario van en paralelo y, si no responde ninguna, no se
    # piden las series, que van de a 8) y cada reporte de ANA hasta ~145 s, uno detrás del otro: ~290 s
    # los dos. Desde Railway, donde SENAMHI y ANA no dejan conectar, ~35 s: 10 del inventario y 25 de ANA.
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
    # corrida normal tarda menos de un minuto; cada pedido colgado cuesta ~96 s (hasta ~126 s). Desde Railway
    # la API no deja conectar (~22 s la primera vez) y la tabla se arma desde la GeoServer (~4 pedidos
    # livianos; a lo sumo 20 pedidos o 120 s). avisos.py no empieza otro aviso pasados 240 s (PLAZO_S) ni
    # un pedido que colgado terminaría pasados 530 s (LIMITE_S, que es este soft, menos ~70 s de escritura):
    # sin ese plazo, con la GeoServer colgada, la escritura empezaba a los ~617 s.
    Tarea("avisos", intervalo_s=3600, soft_s=600, hard_s=660, expira_s=3240),
    # tres pedidos seguidos (capa WFS de umbrales, fechas del visor y huella de prec_1): colgados, ~96 s cada
    # uno y ~290 s los tres, hasta ~380 s si además cada conexión tarda sus 10 s (lluvia_nacional.py no
    # tiene PLAZO_S), y la escritura, que tiene ~130 s hasta el soft (~40 s en ese extremo). Desde Railway
    # el visor no deja conectar: ~22 s la primera vez y nada mientras está dado por caído. Cada 30 min: las
    # estaciones reportan cada hora, pero no todas a la misma hora.
    Tarea("lluvia_nacional", intervalo_s=1800, soft_s=420, hard_s=480, expira_s=1620),
    # SENAMHI lo renueva una vez por día hábil, de noche; la GeoServer y la web a veces se cuelgan.
    Tarea("pronostico", intervalo_s=3600, soft_s=300, hard_s=360, expira_s=3240),
    # cada 5 min, aunque el producto sale cada 10: SENAMHI lo publica de 16 a 17,5 min después de su hora
    # (las 15 emisiones de 13:50 a 16:10 del 21-12-2026) y las vistas dejan de mostrarlo a los 30, así que
    # sigue a la vista solo si se baja poco después de salir. Con una vuelta cada 10 min, según el minuto
    # en que arrancó el worker, el mapa quedaba vacío hasta 7 de cada 10 min (2 en promedio); cada 5, hasta
    # 2 (menos de 1 en promedio). Sin novedad, una vuelta es un pedido al visor o, sin él, dos o tres
    # preguntas de ~350 bytes a la GeoServer. nowcast.py no empieza otro pedido pasados 90 s (PLAZO_S): el
    # último termina antes de ~215 s. Una corrida atrasada más de 4,5 min se descarta: ya viene la siguiente.
    Tarea("nowcast", intervalo_s=300, soft_s=240, hard_s=290, expira_s=270),
    # rios.py no pide otro detalle pasados 100 s (PLAZO_S) ni prueba su respaldo pasados 110 s
    # (PLAZO_RESPALDO_S): la escritura empieza antes de ~205 s (~235 s si además cada conexión tarda sus 10 s).
    Tarea("rios", intervalo_s=3600, soft_s=240, hard_s=300, expira_s=3240),
    # cada 30 min y, además, apenas ana_comunidad ve subir un río (celery_app.notificar_ya, que después corre
    # push). titular.py deja de pedir al modelo a los 90 s (PLAZO_S); lo que falte sale por reglas o conserva el
    # titular anterior, y el latido se escribe siempre.
    Tarea("titular", intervalo_s=1800, soft_s=120, hard_s=180, expira_s=1620, arranque_s=300),
    # cada 5 min. push.py deja de enviar en PLAZO_S = LIMITE_S - 2 * TIMEOUT_S, con LIMITE_S = 60, que es
    # este soft (si cambia uno, cambia el otro).
    Tarea("push", intervalo_s=300, soft_s=60, hard_s=90, expira_s=270, arranque_s=420),
    # respaldo de los caudales de ANA. hidrometria.py deja de pedir a los 150 s (PLAZO_S); aun con SENAMHI
    # colgado (la lista y hasta dos reportes de madrugada, ~96 s cada uno) el latido se escribe dentro del
    # soft. Si además cada conexión tarda sus 10 s (~126 s cada uno), el soft llega en el último reporte, que
    # queda como falla, y el latido se escribe antes del duro.
    Tarea("hidrometria", intervalo_s=3600, soft_s=360, hard_s=420, expira_s=3240),
    # aviso de activación de quebradas de SENAMHI: sale una vez al día (la capa cambia entre las ~11:15 y
    # las ~13:50 de Lima y el aviso rige desde las 13:00); cada 30 min lo toma a tiempo. Sin novedad, un
    # sondeo de ~220 bytes a la GeoServer (con la capa vacía, uno más al aviso de 24 h). Con aviso nuevo
    # baja los tres niveles (~1 MB; ~31 MB el día más cargado del año, en gzip) y la BD une y simplifica
    # los polígonos (~20 s ese día). quebradas.py no empieza otro pedido pasados 180 s (PLAZO_S); colgado,
    # cada uno cuesta hasta ~82 s (dos intentos), así que el último termina antes de ~262 s y la escritura
    # tiene ~158 s hasta el soft.
    Tarea("quebradas", intervalo_s=1800, soft_s=420, hard_s=480, expira_s=1620),
    # relevo comunitario de ANA (backend/ingesta/relevo_comunidad.py): pasa a lectura_caudal lo que mandan
    # los teléfonos con la app SIFEC (basta uno; una lectura que dos redes contradicen no se usa y lo que baja o
    # borra una alerta espera a madurar). No sale a la red: lee de la base las formas de cada
    # lectura de ayer y hoy ya agrupadas (SQL_FORMAS; el buzón tiene techo de 32 MiB de votos y vistos y
    # 200 000 envíos, los de la RPC relevo_ana) y escribe con el código de la ingesta. Cada 10 min: los
    # teléfonos mandan cuando leen ANA, no a una hora fija, y lo que mandan sale a la web 10 min después a lo
    # sumo. Lo más largo es esperar el candado de la ingesta (guardar.SQL_CANDADO), hasta lock_timeout (120 s,
    # db.py); del soft de 180 s quedan ~60 s para leer y escribir, que con la BD normal toman unos segundos.
    # Las formas se leen antes, sin el candado (SQL_FORMAS toma unos segundos aun con el buzón lleno), con ese
    # mismo minuto de tope (relevo_comunidad.LIMITE_FORMAS_S; si no alcanza, la falla 'buzon_lento' y no se
    # decide nada). Si el soft llega igual (las dos esperas en su tope en la misma corrida, o en plena
    # escritura), la corrida no deja nada, ni sus latidos, y la siguiente lo vuelve a intentar. Su latido 'ana'
    # (solo cuando escribe) cuenta como fresco 90 min (RELEVO_FRESCO_MIN), como el del relevo 'ana'.
    Tarea("ana_comunidad", intervalo_s=600, soft_s=180, hard_s=240, expira_s=540),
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


def primera_s(tarea: Tarea, espera_s: float = 0) -> float:
    """Segundos desde que arranca beat hasta la primera corrida de `tarea` (espera_s: SIMPAC_ARRANQUE_S)."""
    return espera_s + tarea.arranque_s


def describir(activas: Iterable[str], espera_s: float = 0) -> str:
    """
    Para el log de beat al arrancar: qué programa y cuándo sale la primera corrida de cada una
    (espera_s: SIMPAC_ARRANQUE_S).
    """
    activas = list(activas)
    if not activas:
        return "ninguna tarea programada"
    esperan = [f"{n} a los {primera_s(TAREAS[n], espera_s):g} s" for n in activas if TAREAS[n].arranque_s]
    primera = (f"a los {espera_s:g} s de arrancar" if espera_s else "al arrancar") + (
        f" ({', '.join(esperan)})" if esperan else "")
    cuantas = "1 tarea programada" if len(activas) == 1 else f"{len(activas)} tareas programadas"
    return f"{cuantas}: {', '.join(activas)}; primera corrida {primera}"
