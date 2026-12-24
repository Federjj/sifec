"""
Worker de SIFEC — Celery + Redis (cola/broker) con beat (programador).

Tareas (intervalo, límites de tiempo, vencimiento en la cola y primera corrida de cada una, con sus
razones: backend/tareas.py):
  - ingesta: baja datos de las fuentes y los escribe en Supabase (cada hora).
  - refresh_cache: refresca el snapshot en Redis (cada 5 min).
  - enfen: busca el último comunicado oficial del ENFEN (PDF) y lo guarda (cada 6 h).
  - avisos: avisos oficiales de SENAMHI como áreas y sus alertas por departamento (cada hora).
  - lluvia_nacional: lluvia de la última hora en ~200 estaciones de SENAMHI de todo el país
    (cada 30 min: las estaciones reportan cada hora pero no todas a la misma hora).
  - pronostico: pronóstico oficial de SENAMHI por localidad, ~277 localidades con 3 a 5 días
    (cada hora: SENAMHI lo renueva una vez por día hábil, de noche).
  - nowcast: nowcasting de lluvia de SENAMHI para ahora, +1 h y +2 h, EXPERIMENTAL (cada
    5 min, aunque el producto sale cada 10: así se baja poco después de salir; una corrida
    atrasada más de 4,5 min se descarta).
  - rios: avisos hidrológicos de SENAMHI (lista del país; el detalle solo para los ríos vigilados,
    hoy el Mashcón) para las señales de la zona que un río podría afectar (cada hora).
  - titular: titular en lenguaje claro por departamento (titular_zona) a partir de los datos
    oficiales ya guardados; con clave de API lo redacta un modelo, si no, reglas fijas (cada 30 min;
    solo llama al modelo si cambiaron los insumos del departamento).
  - push: avisador push (HU-20, backend/ingesta/push.py): lee titular_zona y manda por FCM las
    subidas a alerta o emergencia, las bajadas desde ahí (a aviso o a la calma, solo cuando una
    revisión posterior del titular, sin fuentes que falten, las confirma) y las previsiones de SENAMHI
    que subirían la zona a alerta o emergencia; sin FIREBASE_CREDENCIALES solo deja el latido (cada
    5 min).
  - hidrometria: red hidrométrica de SENAMHI (~144 estaciones con su nivel de alerta; la mitad con
    caudal o nivel y su umbral rojo), respaldo de los caudales de ANA (cada hora).
  - quebradas: aviso de activación de quebradas (huaicos) de SENAMHI, sus zonas por distrito y por
    nivel (cada 30 min: sale una vez al día, entre las ~11:15 y las ~13:50 de Lima). No sube el
    semáforo ni manda push.
  - ana_comunidad: relevo comunitario de ANA (backend/ingesta/relevo_comunidad.py): pasa a
    lectura_caudal los caudales de ANA que mandan los teléfonos con la app SIFEC (basta uno; una
    lectura que dos redes contradicen no se usa y lo que baja o borra una alerta espera a
    madurar), con el código de la ingesta. No sale a la red (cada 10 min). Si un río subió a alerta o
    emergencia, encola en el acto titular y push (notificar_ya, abajo).
  - ana: relevo de ANA (backend/ingesta/relevo_ana.py). ANA no le responde al worker de Railway
    (desde el 02-12-2026), así que la corre solo un worker en el Perú que la pide en SIMPAC_TAREAS
    (cada hora; 'todas' no la incluye).

Qué programa beat en este worker: SIMPAC_TAREAS (sintaxis en backend/tareas.py; por defecto 'todas').
Todas las tareas quedan registradas igual: cualquiera se puede pedir a mano, programada o no:
  celery -A backend.celery_app call backend.celery_app.ana

Arranque: beat usa Programador (abajo), en memoria. Cada tarea programada corre una vez pasados
SIMPAC_ARRANQUE_S segundos (120 si no se pone; docker-compose.yml pone 0), titular 300 s y push 420 s
más tarde, y después una por intervalo, también tras un 'docker compose restart' o un redespliegue. La
espera es para los despliegues de Railway: el contenedor viejo sigue un rato conectado al mismo Redis y
se llevaba, con el código anterior, las primeras corridas que encolaba el nuevo (backend/tareas.py).

Los nombres de las tareas son fijos a propósito: beat las encola por nombre, así
que moverlas de módulo no rompe lo programado.

Correr (lo hace docker-compose; en Railway, el start command de railway.worker.json):
  celery -A backend.celery_app worker --beat --loglevel=info
"""
import asyncio
import logging
from datetime import timedelta

from celery import Celery, chain
from celery.beat import Scheduler

from backend import tareas
from backend.config import ajustes, ajustes_worker

log = logging.getLogger(__name__)

_redis = ajustes().redis_url
celery = Celery("sifec", broker=_redis, backend=_redis)
celery.conf.update(
    timezone="America/Lima",
    enable_utc=False,
    # Nadie lee el resultado de una tarea: ni la API ni el código (no hay AsyncResult ni .get()); lo que
    # importa queda en el latido de cada tarea, en la BD. Sin esto cada corrida dejaba su resumen un día
    # en Redis (result_expires). Para depurar a mano: tarea.apply_async(ignore_result=False).
    task_ignore_result=True,
    # Las tareas duran de segundos a varios minutos. Con el multiplicador por defecto (4) cada proceso
    # reserva varias corridas y una corta (push, refresh_cache) puede quedar detrás de una larga aunque el
    # otro proceso esté libre; con 1 cada proceso reserva solo la siguiente.
    worker_prefetch_multiplier=1,
    # En KiB: 300 MiB. Un proceso hijo ronda 80 MB con todo lo que importan las tareas (medido en la
    # imagen el 18-12-2026: celery, psycopg, pypdf, google-auth, httpx); geopandas (+60 MB) lo importan
    # solo los cargadores de backend/mapas, que corren en su propio proceso. El hijo que termina una
    # tarea por encima de esto (p. ej. tras los GeoJSON de los avisos, memoria que Python no devuelve)
    # se reemplaza por uno nuevo: entre corridas el worker de Railway (--concurrency 2: el proceso
    # principal, beat y dos hijos) no pasa de ~0,7 GB.
    worker_max_memory_per_child=300 * 1024,
    # Redis puede no estar listo cuando arranca el worker (docker compose no espera; en Railway cada
    # servicio se reinicia por su lado): reintentar en vez de morir. Celery 6 dejará de reintentar al
    # arrancar si esto no está en True (lo avisa en el log desde 5.3).
    broker_connection_retry_on_startup=True,
    # Programador en memoria (abajo). El de fábrica (PersistentScheduler) guarda la programación en el
    # archivo celerybeat-schedule, que sobrevive a 'docker compose restart' y hacía correr de nuevo,
    # además de la corrida del arranque, las tareas que el archivo daba por atrasadas.
    beat_scheduler="backend.celery_app:Programador",
)

# Qué encola beat en este worker. Se lee una vez, al importar; el log lo escribe beat al arrancar.
ACTIVAS, DESCONOCIDAS = tareas.leer_tareas(ajustes_worker().tareas)
celery.conf.beat_schedule = tareas.programacion(ACTIVAS)


class Programador(Scheduler):
    """
    Programador de beat en memoria: cada arranque empieza de cero (no hay archivo que sobreviva a un
    reinicio). La primera corrida de cada tarea programada sale SIMPAC_ARRANQUE_S más arranque_s segundos
    después de arrancar (backend/tareas.py: titular 300, push 420, las demás 0) y después una por
    intervalo, contado desde la corrida anterior. Así cada tarea corre exactamente una vez al arrancar, y
    ninguna antes de la espera, sin encolar nada aparte (antes tres ganchos beat_init encolaban titular y
    push con countdown, y beat además mandaba push a los 300 s, antes del titular), y las corridas del
    arranque llevan su expires como las demás.
    """

    def setup_schedule(self):
        super().setup_schedule()
        espera = ajustes_worker().arranque_s
        programadas = []
        for nombre, entrada in self.schedule.items():
            tarea = tareas.TAREAS.get(nombre)
            if tarea is not None:
                # beat la encola cuando pasó un intervalo desde last_run_at: la primera, a los primera_s
                # (last_run_at queda en el futuro si eso pasa el intervalo, como push)
                entrada.last_run_at = entrada.default_now() - timedelta(
                    seconds=tarea.intervalo_s - tareas.primera_s(tarea, espera))
                programadas.append(nombre)
        for parte in DESCONOCIDAS:
            log.warning("SIMPAC_TAREAS: '%s' no es una tarea, se ignora (tareas: %s)", parte, ", ".join(tareas.TAREAS))
        if programadas:
            log.info("beat (SIMPAC_TAREAS=%s): %s", ajustes_worker().tareas,
                     tareas.describir((n for n in tareas.TAREAS if n in programadas), espera))
        else:
            log.warning("beat (SIMPAC_TAREAS=%s): ninguna tarea programada; este worker solo corre las que "
                        "se pidan a mano", ajustes_worker().tareas)


def _tarea(nombre: str):
    """Registra la tarea con su nombre fijo (backend.celery_app.<nombre>) y sus límites de backend/tareas.py."""
    t = tareas.TAREAS[nombre]
    return celery.task(name=t.nombre_celery, soft_time_limit=t.soft_s, time_limit=t.hard_s)


@_tarea("ingesta")
def ingesta():
    from backend.ingesta import run
    return run()


@_tarea("refresh_cache")
def refresh_cache():
    from backend.snapshot import refresh_snapshot
    return asyncio.run(refresh_snapshot())


@_tarea("enfen")
def enfen():
    from backend.ingesta.enfen import actualizar
    return actualizar()


@_tarea("avisos")
def avisos():
    from backend.ingesta.avisos import actualizar
    return actualizar()


@_tarea("lluvia_nacional")
def lluvia_nacional():
    from backend.ingesta.lluvia_nacional import actualizar
    return actualizar()


@_tarea("pronostico")
def pronostico():
    from backend.ingesta.pronostico import actualizar
    return actualizar()


@_tarea("nowcast")
def nowcast():
    from backend.ingesta.nowcast import actualizar
    return actualizar()


@_tarea("rios")
def rios():
    from backend.ingesta.rios import actualizar
    return actualizar()


@_tarea("titular")
def titular():
    from backend.ingesta.titular import actualizar
    return actualizar()


@_tarea("push")
def push():
    from backend.ingesta.push import actualizar
    return actualizar()


@_tarea("hidrometria")
def hidrometria():
    from backend.ingesta.hidrometria import actualizar
    return actualizar()


@_tarea("quebradas")
def quebradas():
    from backend.ingesta.quebradas import actualizar
    return actualizar()


@_tarea("ana_comunidad")
def ana_comunidad():
    from backend.ingesta.relevo_comunidad import actualizar
    resumen = actualizar()
    if (resumen.get("detalle") or {}).get("subidas"):
        notificar_ya()
    return resumen


def notificar_ya() -> None:
    """
    Encola titular y, cuando termina, push, sin esperar sus vueltas (30 y 5 min): la notificación de un río
    que acaba de subir sale apenas entra el dato. Solo en un worker que programa las dos (con '-push' en
    SIMPAC_TAREAS no manda nada). Si coincide con las vueltas de siempre no se repite ningún mensaje: cada
    tarea tiene su candado y push vuelve a mirar push_estado antes de cada envío. Tampoco adelanta la calma de
    otra zona (push.SEPARACION_BAJADA_MIN).
    """
    if {"titular", "push"} <= set(ACTIVAS):
        chain(titular.si().set(expires=float(tareas.TAREAS["titular"].expira_s)),
              push.si().set(expires=float(tareas.TAREAS["push"].expira_s))).apply_async()


@_tarea("ana")
def ana():
    from backend.ingesta.relevo_ana import actualizar
    return actualizar()
