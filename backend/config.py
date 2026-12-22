"""
Configuración de SIFEC: las variables de entorno se leen aquí y solo aquí.
Conservan el prefijo SIMPAC_ (nombre anterior del proyecto) para no tocar los despliegues ya configurados.

Se leen al primer uso (no al importar), así los módulos se pueden importar en
pruebas o en la API aunque falte alguna variable que solo usa el worker.
Los conectores NO importan este módulo: siguen siendo independientes.
"""
from __future__ import annotations

import logging
import math
import os
import re
import socket
import unicodedata
from dataclasses import dataclass
from functools import lru_cache

log = logging.getLogger(__name__)


@dataclass(frozen=True)
class Ajustes:
    redis_url: str
    supabase_url: str
    supabase_publishable_key: str
    supabase_db_url: str | None      # secreto: solo lo recibe el worker
    snapshot_ttl: int                # segundos; mayor que el refresco del beat (300 s)
    lluvia_deptos: tuple[str, ...]   # slugs de SENAMHI; solo decide qué series de 24 h guarda
                                     # la ingesta (lectura_lluvia), no las alertas
    # Titular interpretado (backend/ingesta/titular.py). Sin clave, el titular sale por reglas
    # fijas en Python (origen 'reglas'); con clave, lo redacta el modelo a partir de las cifras.
    llm_key: str                     # SIMPAC_LLM_KEY o, si no está, ANTHROPIC_API_KEY (solo el worker)
    llm_modelo: str                  # SIMPAC_LLM_MODELO; por defecto el Haiku más barato que acepta temperature
    # Orígenes a los que la API responde (CORS, backend/app.py): la web servida por nginx, Vite en
    # desarrollo y la app Android (Capacitor sirve desde https://localhost / capacitor://localhost).
    cors_origenes: tuple[str, ...]   # SIMPAC_CORS_ORIGENES, separados por coma


def slugs_senamhi(texto: str) -> tuple[str, ...]:
    """
    SIMPAC_LLUVIA_DEPTS como slugs de SENAMHI ("cajamarca", "la-libertad", "san-martin"):
    sin tildes, en minúsculas y con guiones. "Cajamarca" o "San Martín" valen igual; antes
    "Cajamarca" no coincidía con ningún slug y la ingesta guardaba 0 series sin avisar.
    """
    slugs = []
    for parte in (texto or "").split(","):
        sin_tildes = "".join(c for c in unicodedata.normalize("NFKD", parte)
                             if not unicodedata.combining(c))
        slug = re.sub(r"[\s_]+", "-", sin_tildes.strip().lower())
        if slug and slug not in slugs:
            slugs.append(slug)
    return tuple(slugs)


@lru_cache
def ajustes() -> Ajustes:
    return Ajustes(
        redis_url=os.environ.get("REDIS_URL", "redis://redis:6379/0"),
        supabase_url=os.environ.get("SUPABASE_URL", ""),
        supabase_publishable_key=os.environ.get("SUPABASE_PUBLISHABLE_KEY", ""),
        supabase_db_url=os.environ.get("SUPABASE_DB_URL") or None,
        snapshot_ttl=int(os.environ.get("SNAPSHOT_TTL", "900")),
        lluvia_deptos=slugs_senamhi(os.environ.get("SIMPAC_LLUVIA_DEPTS", "cajamarca")),
        llm_key=(os.environ.get("SIMPAC_LLM_KEY") or os.environ.get("ANTHROPIC_API_KEY") or "").strip(),
        llm_modelo=(os.environ.get("SIMPAC_LLM_MODELO") or "").strip() or LLM_MODELO_DEFECTO,
        cors_origenes=origenes_cors(os.environ.get("SIMPAC_CORS_ORIGENES")),
    )


# Haiku 4.5 (id con fecha, vigente): acepta temperature=0, que el titular exige. Haiku 5.5 es más
# barato pero rechaza (400) cualquier temperature distinta de la de fábrica.
LLM_MODELO_DEFECTO = "claude-haiku-4-5-20251001"
CORS_ORIGENES_DEFECTO = ("http://localhost:8080", "http://localhost:5173", "https://localhost", "capacitor://localhost")


def origenes_cors(texto: str | None) -> tuple[str, ...]:
    """
    'https://sifec.pe, http://localhost:8080' -> ('https://sifec.pe', 'http://localhost:8080').
    Vacío o solo comas: los de desarrollo y la app (CORS_ORIGENES_DEFECTO). Un '*' se descarta:
    la API ya no se abre a cualquier origen (plan de seguridad); se quita la barra final.
    """
    if texto is None or not texto.strip():
        return CORS_ORIGENES_DEFECTO
    vistos: list[str] = []
    for o in texto.split(","):
        o = o.strip().rstrip("/")
        if o and o != "*" and o not in vistos:
            vistos.append(o)
    return tuple(vistos) or CORS_ORIGENES_DEFECTO


# ---------------------------------------------------------------------------------------
# Avisador push (HU-20, backend/ingesta/push.py). Solo el worker recibe estas variables.
# ---------------------------------------------------------------------------------------
@dataclass(frozen=True)
class AjustesPush:
    # FIREBASE_CREDENCIALES: la cuenta de servicio del proyecto Firebase, como RUTA a su archivo JSON
    # (montado en el contenedor) o como ese JSON en base64 (lo más simple con docker compose: cabe en
    # una línea del .env). Vacío = la tarea 'push' no envía nada y lo dice en su latido.
    credenciales: str
    # FIREBASE_PROYECTO: id del proyecto (p. ej. appsimpac). Opcional: si falta se lee project_id del JSON.
    proyecto: str


@lru_cache
def ajustes_push() -> AjustesPush:
    # En Docker el JSON no se pega en el .env: docker-compose.yml lo monta de solo lectura en
    # /run/secrets/firebase.json desde la ruta del host FIREBASE_CREDENCIALES_ARCHIVO y pasa esa ruta
    # del contenedor en FIREBASE_CREDENCIALES_MONTADA (vacía si no se configuró). Si el archivo montado
    # existe y tiene contenido, manda sobre FIREBASE_CREDENCIALES (que en Windows suele ser una ruta
    # del host, ilegible adentro del contenedor).
    montada = (os.environ.get("FIREBASE_CREDENCIALES_MONTADA") or "").strip()
    credenciales = (os.environ.get("FIREBASE_CREDENCIALES") or "").strip()
    try:
        if montada and os.path.isfile(montada) and os.path.getsize(montada) > 2:
            credenciales = montada
    except OSError:
        pass
    return AjustesPush(
        credenciales=credenciales,
        proyecto=(os.environ.get("FIREBASE_PROYECTO") or "").strip(),
    )


# ---------------------------------------------------------------------------------------
# Worker: qué programa beat (backend/tareas.py) y cómo se conecta a la BD (backend/db.py).
# Solo el worker y los cargadores las usan.
# ---------------------------------------------------------------------------------------
@dataclass(frozen=True)
class AjustesWorker:
    # SIMPAC_TAREAS tal cual (sin valor = 'todas'): la interpreta backend/tareas.py, donde está su sintaxis.
    tareas: str
    # SIMPAC_ESCRITOR: application_name de las conexiones a la BD. El latido de cada tarea lo guarda en
    # resumen.escritor: con dos workers dice cuál escribió. Por defecto 'sifec-worker@<hostname>'.
    escritor: str
    # SIMPAC_DB_STATEMENT_TIMEOUT_S: tope de cada sentencia, en segundos (0 = sin tope).
    limite_sentencia_s: float
    # SIMPAC_DB_LOCK_TIMEOUT_S: espera máxima por un candado, también por el pg_advisory_xact_lock con
    # que empieza cada tarea (0 = sin tope).
    limite_candado_s: float
    # SIMPAC_ARRANQUE_S: segundos que espera beat antes de la primera corrida de cada tarea (backend/tareas.py,
    # "Arranque"): en un despliegue de Railway el contenedor viejo sigue un rato conectado al mismo Redis y se
    # llevaría, con el código anterior, las primeras corridas del nuevo. 0 = sin espera (docker compose).
    arranque_s: float


TAREAS_DEFECTO = "todas"
LIMITE_SENTENCIA_DEFECTO_S = 300.0
LIMITE_CANDADO_DEFECTO_S = 120.0
ARRANQUE_DEFECTO_S = 120.0
# Más que esto es un error al escribir la variable: el worker no puede quedarse una hora sin actualizar nada.
ARRANQUE_MAX_S = 600.0
APPLICATION_NAME_MAX = 63   # Postgres guarda hasta 63 bytes (NAMEDATALEN - 1) y corta el resto


@lru_cache
def ajustes_worker() -> AjustesWorker:
    return AjustesWorker(
        tareas=(os.environ.get("SIMPAC_TAREAS") or "").strip() or TAREAS_DEFECTO,
        escritor=nombre_escritor(os.environ.get("SIMPAC_ESCRITOR")),
        limite_sentencia_s=segundos(os.environ.get("SIMPAC_DB_STATEMENT_TIMEOUT_S"),
                                    LIMITE_SENTENCIA_DEFECTO_S, "SIMPAC_DB_STATEMENT_TIMEOUT_S"),
        limite_candado_s=segundos(os.environ.get("SIMPAC_DB_LOCK_TIMEOUT_S"),
                                  LIMITE_CANDADO_DEFECTO_S, "SIMPAC_DB_LOCK_TIMEOUT_S"),
        arranque_s=espera_arranque(os.environ.get("SIMPAC_ARRANQUE_S")),
    )


def espera_arranque(texto: str | None) -> float:
    """SIMPAC_ARRANQUE_S en segundos: vacío o ilegible, ARRANQUE_DEFECTO_S; más de ARRANQUE_MAX_S, ese tope."""
    valor = segundos(texto, ARRANQUE_DEFECTO_S, "SIMPAC_ARRANQUE_S")
    if valor > ARRANQUE_MAX_S:
        log.warning("SIMPAC_ARRANQUE_S=%r pasa el tope de %g s: se espera %g s", texto, ARRANQUE_MAX_S, ARRANQUE_MAX_S)
        return ARRANQUE_MAX_S
    return valor


def nombre_escritor(texto: str | None, host: str | None = None) -> str:
    """
    SIMPAC_ESCRITOR como application_name: solo ASCII imprimible (Postgres cambia lo demás por '?' o por
    códigos) y hasta 63 caracteres. Vacío: 'sifec-worker@<hostname>' (en Docker el hostname es el id del
    contenedor; docker-compose.yml pone 'sifec-local' y en Railway va 'sifec-railway').
    """
    def limpio(s: str) -> str:
        return "".join(c for c in s if " " <= c <= "~").strip()[:APPLICATION_NAME_MAX].strip()

    return (limpio(texto or "")
            or limpio(f"sifec-worker@{socket.gethostname() if host is None else host}")
            or "sifec-worker")


def segundos(texto: str | None, defecto: float, variable: str) -> float:
    """
    '300' o '2.5' -> segundos; vacío -> `defecto`; 0 vale 0 (en los topes de la BD, sin tope). Un valor
    ilegible, negativo o infinito vale `defecto` y queda en el log: una variable mal escrita no debe tumbar
    todas las tareas.
    """
    if texto is None or not texto.strip():
        return defecto
    try:
        valor = float(texto.strip())
    except ValueError:
        valor = math.nan
    if not math.isfinite(valor) or valor < 0:
        log.warning("%s=%r no es una cantidad de segundos (0 o más): se usa %g", variable, texto, defecto)
        return defecto
    return valor
