"""
Conexión a Supabase (Postgres) para quien escribe: el worker y los cargadores.

La API no la usa: no recibe SUPABASE_DB_URL y solo lee por la API REST.
Al salir del `with` sin errores se hace commit; si hay una excepción, rollback.

Cada conexión, apenas abre, queda con (backend/config.py, AjustesWorker):
  application_name    SIMPAC_ESCRITOR: qué worker escribió (latido.resumen.escritor, pg_stat_activity)
  statement_timeout   SIMPAC_DB_STATEMENT_TIMEOUT_S (300 s; 0 = sin tope): una sentencia trabada no deja
                      la tarea esperando hasta su límite duro. conectar(limite_sentencia_s=...) lo cambia
                      solo para esa conexión: un cargador con sentencias largas pasa 0
  lock_timeout        SIMPAC_DB_LOCK_TIMEOUT_S (120 s): espera máxima por un candado, también por el
                      pg_advisory_xact_lock con que empieza cada tarea. Si otro worker lo tiene más que
                      eso, la tarea falla con LockNotAvailable y queda para su próxima corrida
  idle_in_transaction_session_timeout   720 s (INACTIVA_EN_TRANSACCION_S): Postgres corta la sesión que
                      dejó una transacción abierta sin hacer nada (un proceso colgado a mitad, una red que
                      se cayó sin cerrar el socket) y así suelta sus candados. Más que el límite duro más
                      largo (660 s: avisos y enfen, backend/tareas.py): una tarea no puede quedar inactiva
                      dentro de su transacción más de lo que dura, así que nunca se corta a una que sigue
                      dentro de sus límites. Un límite duro que llegue a esto obliga a subirlo (lo exige
                      backend/tests/test_operacion.py)
Se ponen con set_config(..., false) y un commit antes de entregar la conexión, no como 'options' de
inicio: SUPABASE_DB_URL apunta al pooler de Supabase en el puerto 5432 (Supavisor, modo sesión), que
puede no pasar ese parámetro, y un SET dentro de la transacción de la tarea se desharía con su rollback.
connect_timeout de 10 s: sin él, un pooler que no contesta deja la tarea esperando hasta su límite.
"""
from __future__ import annotations

from contextlib import contextmanager

from backend.config import ajustes, ajustes_worker

CONEXION_S = 10
INACTIVA_EN_TRANSACCION_S = 720   # más que el límite duro más largo de backend/tareas.py (660 s)
_MAX_MS = 2_147_483_647   # el mayor valor que aceptan estos ajustes (entero de 32 bits, en ms)
SQL_SESION = (
    "select set_config('application_name', %s, false), set_config('statement_timeout', %s, false), "
    "set_config('lock_timeout', %s, false), set_config('idle_in_transaction_session_timeout', %s, false)"
)


def _ms(segundos: float) -> str:
    """Segundos -> milisegundos, como texto para set_config. 0 = sin tope; uno positivo nunca queda en 0."""
    if segundos == 0:
        return "0"
    ms = segundos * 1000
    return str(_MAX_MS if ms >= _MAX_MS else max(1, round(ms)))


@contextmanager
def conectar(limite_sentencia_s: float | None = None):
    """
    Conexión de escritura con los ajustes de sesión del docstring del módulo. `limite_sentencia_s`
    reemplaza SIMPAC_DB_STATEMENT_TIMEOUT_S en esta conexión (0 = sin tope): las tareas no lo pasan.
    """
    if limite_sentencia_s is not None and not limite_sentencia_s >= 0:
        raise ValueError(f"limite_sentencia_s debe ser 0 o más segundos, no {limite_sentencia_s!r}")
    dsn = ajustes().supabase_db_url
    if not dsn:
        raise RuntimeError("Falta SUPABASE_DB_URL (solo existe en el worker; ver .env.docker.example).")
    try:
        import psycopg
    except ImportError as e:
        raise RuntimeError('Falta psycopg: pip install "psycopg[binary]"') from e
    cfg = ajustes_worker()
    limite = cfg.limite_sentencia_s if limite_sentencia_s is None else limite_sentencia_s
    with psycopg.connect(dsn, connect_timeout=CONEXION_S, application_name=cfg.escritor) as conn:
        with conn.cursor() as cur:
            cur.execute(SQL_SESION, (cfg.escritor, _ms(limite), _ms(cfg.limite_candado_s),
                                     _ms(INACTIVA_EN_TRANSACCION_S)))
        conn.commit()   # los ajustes quedan aunque la tarea haga rollback después
        yield conn
