"""
Avisador push (HU-20): tarea Celery 'push', cada 5 min.

Lee titular_zona (departamento, nivel, titular_corto, generado_en, revisado_en y de sus insumos las
fuentes que faltan y la previsión) y manda una notificación por Firebase Cloud Messaging (FCM, API
HTTP v1) cuando el nivel de una zona CAMBIA de verdad:
  - sube a alerta o emergencia (o pasa de alerta a emergencia): "SIFEC: ALERTA en Cajamarca" con
    el titular_corto de cuerpo;
  - baja de alerta o emergencia a aviso, y la bajada se confirma: "SIFEC: Cajamarca baja a AVISO",
    también con el titular_corto (sigue habiendo avisos: no es calma);
  - baja de alerta o emergencia a normal, y la bajada se confirma: "SIFEC: vuelve la calma en
    Cajamarca";
  - un día que viene de un aviso de SENAMHI subiría la zona a alerta o emergencia, por encima de su
    nivel de ahora: "SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el domingo 20", una
    sola vez por aviso, día y nivel.
Nunca por un aviso amarillo ni por lluvia medida (esos niveles nunca llegan a 'alerta' en
titular_zona: lib/nivel.js y titular.py _nivel_efectivo), y nunca el mismo mensaje dos veces: la
tabla push_estado recuerda el último nivel que se notificó por zona (migración push_estado) y la
última previsión enviada (prevision, prevision_en).

Solo cuentan los titulares revisados en los últimos 90 minutos (la tarea titular corre cada 30): si
se detiene, el avisador no decide con un nivel viejo.

Temas (el contrato con la app): 'pais' y 'zona_<slug>' donde slug es el departamento en minúsculas,
sin tildes y con los espacios como guion bajo (zona_cajamarca, zona_la_libertad, zona_madre_de_dios,
zona_callao). Cada mensaje va UNA vez a quien esté en cualquiera de los dos temas (condición
"'pais' in topics || 'zona_cajamarca' in topics"), así quien se suscribió a los dos no lo recibe
doble. data = {nivel, zona, generado_en, ruta: "/alertas", tipo: alerta|calma|baja|prevision|prueba}
(todo texto, como exige FCM). En Android, collapse_key y notification.tag son el tema de la zona: un
mensaje nuevo de la zona (alerta, calma o baja) reemplaza al anterior en la bandeja y, con el teléfono
apagado, FCM guarda solo el último. La previsión usa '<tema>_prevision' (no reemplaza una alerta de
ahora) y la prueba '<tema>_prueba'.

Reglas de decisión (decidir()):
  previo = último nivel en push_estado; sin fila, línea base 'normal' (una alerta vigente al
  activar el avisador se notifica una vez; nada que esté por debajo de alerta se notifica nunca).
  actual 'sin_dato'      -> no se toca nada: la fuente cayó, eso no es calma ni alerta.
  igual que el previo    -> nada (ni aunque cambie el texto del titular).
  sube a alerta/emerg.   -> mensaje de alerta. Si sube solo por un río que por ahora dice un teléfono con la app
                            SIFEC (insumos.nivel_confirmado, titular.py), la zona espera (en_espera) y se
                            decide con el nivel confirmado: la RPC de los teléfonos es pública y un dato
                            inventado no debe despertar a toda una ciudad. En la web y en la app sí se ve.
  baja con una fuente que falta (insumos.faltan con afecta_nivel) o sin esa lista (titular de un
  worker viejo)          -> nada: la bajada puede ser solo porque la fuente no respondió.
  alerta/emerg. -> aviso  -> baja; -> normal: calma. Las dos solo confirmadas: la primera vez se anota
                            en push_estado.pendiente (con pendiente_desde = revisado_en del titular) y el
                            mensaje sale cuando un titular revisado DESPUÉS (otra lectura de las fuentes,
                            al menos otra corrida de la tarea titular) sigue en normal o aviso sin fuentes
                            que falten; el nivel de ese titular dice si es baja o calma. Cualquier otra
                            cosa en medio (sin_dato, alerta otra vez, una fuente caída) borra el pendiente.
  bajada confirmada con una previsión cercana -> se retiene: si la previsión del titular trae alerta o
                            emergencia para un día que empieza (00:00 de Lima) dentro de RETENER_H horas (o
                            que ya empezó), no se envía, push_estado.nivel no baja y el pendiente se queda.
                            Cuando llega ese día el nivel vuelve a alerta o emergencia y no hace falta
                            mensaje; si la previsión se va, la bajada sale en la confirmación siguiente.
                            (La Libertad, 18-12-2026: previsión naranja a las 22:47, "vuelve la calma" a las
                            23:17 y ALERTA a las 00:05.) Cuentan el día de la previsión (el más alto) y el día
                            más cercano que sube el nivel (prevision.primera_subida, si el titular lo trae): con
                            naranja mañana y rojo pasado mañana, la previsión es el rojo y retiene el naranja.
  emergencia -> alerta   -> se anota el nivel sin enviar, salvo que la previsión traiga emergencia para un
                            día que empieza dentro de RETENER_H horas: entonces el nivel avisado no baja
                            (retenida) y, al llegar ese día, no se repite "EMERGENCIA".
  cualquier otro cambio (normal<->aviso) -> se anota el nivel sin enviar.

Línea base de reglas nuevas (VERSION_PUSH, en el latido): si el latido anterior del push no trae
version o trae una menor, push_estado guarda niveles decididos con otras reglas (las de nivel del
19-12-2026 bajan varios departamentos a la vez: sin esto, la primera hora después de desplegar habría
mandado 2 previsiones y 6 "vuelve la calma"). Esa corrida rehace la línea base sin enviar: cada bajada
(calma o baja, confirmada o no) deja push_estado.nivel en el nivel de ahora y cada previsión nueva se
anota como enviada; las subidas a alerta o emergencia por encima de push_estado.nivel sí se envían. Una
bajada retenida por la previsión sigue su camino de siempre (pendiente, sin bajar el nivel). Lo que no
se cree no se toca: las zonas avisadas en alerta o emergencia cuya bajada no se puede juzgar (titular en
sin_dato, una fuente que falta, titular del código anterior o ninguno fresco) quedan en el latido
(rebase_pendiente), y la primera vez que su bajada se puede juzgar, dentro de REBASE_PENDIENTE_H horas,
se le aplica la misma regla; salen de la lista también si vuelven a su nivel avisado o lo pasan. Así, si
ANA no responde al desplegar, sus bajadas no salen todas juntas cuando vuelve. Solo se rehace con
credenciales (sin ellas no se escribe push_estado) y con al menos un titular de este código
(insumos.faltan es una lista): tras desplegar, el push puede leer todavía los titulares del código
anterior (si el primer titular nuevo no terminó o falló, o si un worker sin actualizar sigue
escribiéndolos), que no dicen si una bajada es creíble ni traen la previsión. Hasta entonces el latido
conserva la version anterior y la línea base sigue pendiente. Un latido 'push' escrito después por un
worker con el código anterior (sin version ni rebase_pendiente) hace que la corrida siguiente la rehaga
otra vez.

Credenciales: FIREBASE_CREDENCIALES (backend/config.py ajustes_push) es la ruta al JSON de la cuenta
de servicio del proyecto Firebase o ese JSON en base64. El token OAuth2 se obtiene firmando un JWT
RS256 con la clave de la cuenta (google-auth solo para firmar; el POST a oauth2.googleapis.com y a
FCM van con urllib, como en titular.py). El token vive ~1 h y se guarda en memoria del worker. La
clave nunca se registra: los avisos del latido solo llevan el código HTTP y el motivo.

Sin credenciales la tarea NO falla: escribe su latido con el aviso "push sin credenciales de
Firebase: no se envía nada" y la lista de lo que habría mandado (pendientes); tampoco toca
push_estado, así al poner las credenciales las alertas vigentes se avisan una vez.

Transacciones: la lectura, las decisiones y lo que se anota sin enviar van en una transacción con
candado (pg_advisory_xact_lock) que se confirma antes de enviar. Después, CADA mensaje va en su propia
transacción corta: se toma el candado sin esperar (pg_try_advisory_xact_lock; si lo tiene otro worker,
el resto queda para la próxima corrida), se vuelve a leer la fila de la zona y a decidir (otro worker
pudo enviarlo), se envía y se anota con commit. Así, si la tarea muere a mitad (límite de tiempo,
worker reiniciado), lo enviado ya quedó anotado y no se repite. PLAZO_S corta los envíos con margen
para el token y un envío antes del soft limit de 60 s (celery_app).

Resumen del latido 'push':
  zonas         filas de titular_zona evaluadas (revisadas en los últimos 90 min)
  enviados      mensajes que FCM aceptó en esta corrida
  mensajes      [{zona, nivel, tema, tipo: alerta|calma|baja|prevision, mensaje_id}]
  temas         temas zona_<slug> a los que se envió
  anotados      cambios de nivel por debajo de alerta (o de emergencia a alerta) anotados sin enviar
  por_confirmar zonas que bajaron de alerta y esperan otra revisión del titular para avisar la bajada
  en_espera     zonas que subieron solo por lo que dice un teléfono: su mensaje espera a que otro lo confirme
  retenidas     zonas cuya bajada (confirmada, o de emergencia a alerta) no se avisa ni se anota por la
                previsión: alerta o emergencia para un día que empieza dentro de RETENER_H horas
  omitidos      mensajes que ya no hacía falta enviar al volver a leer push_estado (otro worker)
  pendientes    [{zona, nivel, tipo}] lo que tocaba enviar y no se envió (sin credenciales, falla o plazo)
  proyecto      id del proyecto Firebase (null sin credenciales)
  credenciales  true si se pudieron leer
  version       VERSION_PUSH: con qué reglas está la línea base de push_estado (la del latido anterior,
                o null, mientras la línea base nueva espera credenciales o un titular de este código)
  rebase        true en la corrida que rehízo la línea base
  rebase_pendiente  {zona: hora UTC en que se rehízo la línea base} zonas que esa corrida no pudo juzgar
                y que todavía esperan (cada corrida la vuelve a escribir; {} si no queda ninguna)
  silenciados   [{zona, nivel, tipo: calma|baja|prevision}] lo que la línea base nueva anotó sin enviar
                (en la corrida que la rehízo y, después, en las zonas de rebase_pendiente)
  silenciados_por_tipo  {calma, baja, prevision}: cuántos de cada uno (solo en esas corridas)
  fallas        'migracion' (falta push_estado), 'credenciales' (ilegibles o FCM las rechazó: 401/403),
                'token' (no se obtuvo el token OAuth2), 'envio' (FCM respondió error o no respondió)
  avisos        detalle de las fallas y notas de la corrida (nunca la clave ni el token)

Corridas sueltas (dentro del contenedor worker o con SUPABASE_DB_URL en el entorno):
    python -m backend.ingesta.push                          una corrida de la tarea
    python -m backend.ingesta.push --prueba --zona Cajamarca   mensaje de prueba al tema zona_cajamarca
                                                               (no toca la BD; solo con credenciales)
"""
from __future__ import annotations

import argparse
import base64
import binascii
import json
import logging
import os
import re
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone

from backend.config import ajustes_push
from backend.connectors.senamhi import HORA_PERU
from backend.db import conectar
from backend.ingesta.departamentos import nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO

log = logging.getLogger(__name__)

SERVICIO = "push"
# Versión de las reglas del avisador, en el latido. Si el latido anterior no la trae o trae una menor, la
# corrida rehace la línea base de push_estado sin enviar bajadas ni previsiones (ver el docstring).
# 2: baja a AVISO separada de la calma, bajadas retenidas por la previsión y niveles del 19-12-2026.
VERSION_PUSH = 2
FCM_URL = "https://fcm.googleapis.com/v1/projects/{proyecto}/messages:send"
ALCANCE = "https://www.googleapis.com/auth/firebase.messaging"
TOKEN_URL_DEFECTO = "https://oauth2.googleapis.com/token"
TIMEOUT_S = 15
# Soft limit de la tarea en celery_app (60 s). No se empieza otro envío pasado PLAZO_S: aun así caben
# el token (si hay que pedirlo) y el envío, cada uno con su TIMEOUT_S, y el latido se escribe siempre.
# Lo que quede sale en la corrida siguiente (su nivel no se anotó).
LIMITE_S = 60
PLAZO_S = LIMITE_S - 2 * TIMEOUT_S
# Tras estas fallas seguidas de FCM (caído, 5xx) no se insiste en la corrida.
MAX_FALLAS_SEGUIDAS = 3
MAX_AVISOS = 20
TOKEN_MARGEN_S = 60
TEMA_PAIS = "pais"
RUTA = "/alertas"
ORDEN_NIVEL = ("sin_dato", "normal", "aviso", "alerta", "emergencia")
NIVELES_AVISAR = ("alerta", "emergencia")
# Adonde llega una bajada de alerta o emergencia que se avisa: a 'normal' es calma, a 'aviso' es baja.
NIVELES_BAJADA = ("normal", "aviso")
BAJADAS = ("calma", "baja")
COLOR = {"aviso": "amarillo", "alerta": "naranja", "emergencia": "rojo"}
# Titulares revisados hace más que esto no se usan (la tarea titular corre cada 30 min).
TITULAR_FRESCO_MIN = 90
# Una bajada confirmada se retiene si la previsión del titular trae alerta o emergencia para un día que
# empieza (00:00 de Lima) dentro de estas horas: ese día el nivel vuelve a subir.
RETENER_H = 24
# Una zona que la línea base nueva no pudo juzgar (rebase_pendiente) espera hasta estas horas: si su bajada
# se puede juzgar antes, se anota sin enviar; después, una bajada se avisa como siempre.
REBASE_PENDIENTE_H = 24
AVISO_SIN_CREDENCIALES = "push sin credenciales de Firebase: no se envía nada"
AVISO_SIN_TABLA = "push_estado: falta la tabla (migración pendiente); no se envió nada"
AVISO_SIN_TITULARES = (f"ningún titular revisado en los últimos {TITULAR_FRESCO_MIN} min "
                       "(¿la tarea titular está detenida?): no se decidió nada")
AVISO_OTRO_WORKER = "otro worker tiene el candado del push: el resto queda para la próxima corrida"
AVISO_REBASE = (f"línea base nueva (version {VERSION_PUSH}): bajadas y previsiones anotadas sin enviar; "
                "las subidas a alerta o emergencia sí se envían")
AVISO_REBASE_PENDIENTE = (f"línea base nueva (version {VERSION_PUSH}) pendiente: ningún titular de este código "
                          "todavía (los del código anterior no traen insumos.faltan)")

SQL_HAY_TABLA = ("select to_regclass('public.push_estado') is not null "
                 "and to_regclass('public.titular_zona') is not null")
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('push'))"
# La version del latido anterior del push y las zonas que la línea base nueva dejó sin juzgar (ninguna fila
# si nunca corrió; nulls si el latido es de un worker con el código anterior, que no los escribía).
SQL_VERSION = (f"select resumen->>'version', resumen->'rebase_pendiente' from latido "
               f"where servicio = '{SERVICIO}'")
# El mismo candado sin esperar: para cada envío (si lo tiene otro worker, no se espera con la red abierta).
SQL_TURNO = "select pg_try_advisory_xact_lock(hashtext('push'))"
# telefonos: los caudales de ANA del titular los confirmaron teléfonos con la app SIFEC (insumos.horas,
# titular.py); la notificación lo dice. nivel_confirmado: el nivel sin los ríos que por ahora solo dice un teléfono
# (null si es el mismo; nivel_para_avisar).
SQL_TITULARES = ("select departamento, nivel, titular_corto, titular, generado_en, revisado_en, "
                 "insumos->'faltan' as faltan, insumos->'prevision' as prevision, "
                 "insumos->'horas'->'caudal_telefonos' as telefonos, "
                 "insumos->>'nivel_confirmado' as nivel_confirmado from titular_zona "
                 f"where revisado_en > now() - interval '{TITULAR_FRESCO_MIN} minutes'")
SQL_PREVIOS = ("select zona, nivel, titular, enviado_en, mensaje_id, prevision, prevision_en, pendiente, "
               "pendiente_desde from push_estado")
# La fila de una zona, releída bajo el candado justo antes de enviar.
SQL_PREVIO = SQL_PREVIOS + " where zona = %(zona)s"
SQL_ENVIADO = """
insert into push_estado (zona, nivel, titular, enviado_en, mensaje_id, actualizado_en)
values (%(zona)s, %(nivel)s, %(titular)s, now(), %(mensaje_id)s, now())
on conflict (zona) do update set
  nivel = excluded.nivel, titular = excluded.titular, enviado_en = now(), mensaje_id = excluded.mensaje_id,
  pendiente = null, pendiente_desde = null, actualizado_en = now()
"""
# Cambio por debajo de alerta: solo el nivel; el último mensaje enviado se conserva.
SQL_NIVEL = ("insert into push_estado (zona, nivel) values (%(zona)s, %(nivel)s) "
             "on conflict (zona) do update set nivel = excluded.nivel, pendiente = null, pendiente_desde = null, "
             "actualizado_en = now()")
# Bajada vista y todavía no confirmada (o borrar el pendiente con null): la zona ya tiene fila (estaba en alerta).
SQL_PENDIENTE = ("update push_estado set pendiente = %(pendiente)s, pendiente_desde = %(pendiente_desde)s, "
                 "actualizado_en = now() where zona = %(zona)s")
# Previsión enviada (o anotada sin enviar al rehacer la línea base). Una zona sin fila nace con la línea
# base 'normal' (nada notificado todavía).
SQL_PREVISION =("insert into push_estado (zona, nivel, prevision, prevision_en) values (%(zona)s, 'normal', "
                 "%(prevision)s, now()) on conflict (zona) do update set prevision = excluded.prevision, "
                 "prevision_en = now(), actualizado_en = now()")


class CredencialesInvalidas(ValueError):
    """FIREBASE_CREDENCIALES no se pudo leer o FCM las rechazó (401/403): no tiene sentido insistir."""


class FallaEnvio(RuntimeError):
    """FCM respondió con error o no respondió; la zona queda pendiente para la próxima corrida."""


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(lista: list, maximo: int) -> list:
    if len(lista) <= maximo:
        return lista
    return [*lista[:maximo], f"... y {len(lista) - maximo} más"]


def _filas(cur) -> list[dict]:
    columnas = [c[0] for c in cur.description]
    return [dict(zip(columnas, fila)) for fila in cur.fetchall()]


def _orden(nivel) -> int:
    return ORDEN_NIVEL.index(nivel) if nivel in ORDEN_NIVEL else -1


def _json(v):
    """Un valor jsonb (dict o lista; por si acaso, su texto)."""
    if isinstance(v, str):
        try:
            return json.loads(v)
        except ValueError:
            return None
    return v


def _fecha(v) -> datetime | None:
    if v is None or isinstance(v, datetime):
        return v
    try:
        return datetime.fromisoformat(str(v).replace("Z", "+00:00"))
    except ValueError:
        return None


# ---------------------------------------------------------------------------------------
# Temas y decisión
# ---------------------------------------------------------------------------------------
def slug_zona(nombre: str) -> str:
    """'Madre de Dios' -> 'madre_de_dios'; 'Áncash' -> 'ancash'; 'San Martín' -> 'san_martin'."""
    sin_tildes = unicodedata.normalize("NFKD", nombre or "").encode("ascii", "ignore").decode()
    return re.sub(r"[^a-z0-9]+", "_", sin_tildes.lower()).strip("_")


def tema_zona(nombre: str) -> str:
    return f"zona_{slug_zona(nombre)}"


def condicion(nombre: str) -> str:
    """Quien esté en 'pais' o en el tema de la zona recibe el mensaje una sola vez."""
    return f"'{TEMA_PAIS}' in topics || '{tema_zona(nombre)}' in topics"


def decidir(nivel_previo: str | None, nivel_actual: str | None, confiable: bool = True) -> str | None:
    """
    'alerta'  hay que avisar: subió a alerta o emergencia (o de alerta a emergencia)
    'calma'   bajó de alerta/emergencia a normal (se envía cuando se confirma: ver la tarea)
    'baja'    bajó de alerta/emergencia a aviso: sigue habiendo avisos, no es calma (también confirmada)
    'nivel'   cambió por debajo de alerta (o bajó de emergencia a alerta): anotar sin enviar
    None      nada que hacer (igual que antes, nivel desconocido, fuente caída, o una bajada que no es
              `confiable` porque al titular le falta una fuente)
    """
    if nivel_actual not in ORDEN_NIVEL or nivel_actual == "sin_dato":
        return None
    previo = nivel_previo if nivel_previo in ORDEN_NIVEL else "normal"
    if previo == nivel_actual:
        return None
    if nivel_actual in NIVELES_AVISAR and _orden(nivel_actual) > _orden(previo):
        return "alerta"
    if not confiable and _orden(nivel_actual) < _orden(previo):
        return None
    if previo in NIVELES_AVISAR and nivel_actual in NIVELES_BAJADA:
        return "calma" if nivel_actual == "normal" else "baja"
    return "nivel"


def nivel_para_avisar(fila: dict, previo: dict | None) -> str | None:
    """
    El nivel con que se decide la zona: el del titular, salvo que suba por un río que por ahora solo dice un
    teléfono con la app SIFEC (nivel_confirmado). Entonces, el más alto entre lo confirmado y lo último que se
    avisó: la subida espera a que otro teléfono la confirme. Lo que no sube no cambia.
    """
    nivel, confirmado = fila.get("nivel"), fila.get("nivel_confirmado")
    avisado = (previo or {}).get("nivel")
    avisado = avisado if avisado in ORDEN_NIVEL else "normal"
    if confirmado not in ORDEN_NIVEL or _orden(nivel) <= _orden(avisado):
        return nivel
    return max(confirmado, avisado, key=_orden)


def titular_nuevo(fila: dict) -> bool:
    """El titular es de este código: trae la lista de fuentes que faltan (insumos.faltan), aunque esté vacía."""
    return isinstance(_json(fila.get("faltan")), list)


def confiable(fila: dict) -> bool:
    """
    Una bajada de nivel se puede creer: el titular trae la lista de fuentes que faltan (insumos.faltan)
    y no falta ninguna de las que cuentan para el nivel. Sin la lista (titular de un worker anterior) no
    se sabe, y no se cree.
    """
    if not titular_nuevo(fila):
        return False
    return not any(isinstance(f, dict) and f.get("afecta_nivel") for f in _json(fila.get("faltan")))


def bajada_confirmada(previo: dict | None, fila: dict) -> bool:
    """La bajada (a normal o aviso) se vio en una revisión anterior del titular y esta es una posterior."""
    previo = previo or {}
    desde, revisado = _fecha(previo.get("pendiente_desde")), _fecha(fila.get("revisado_en"))
    return previo.get("pendiente") in NIVELES_BAJADA and desde is not None and revisado is not None and revisado > desde


def prevision_cercana(fila: dict, ahora: datetime, minimo: str = "alerta") -> dict | None:
    """
    El día que viene de la previsión del titular que retiene una bajada: de nivel `minimo` o más (alerta o
    emergencia) y que empieza (00:00 de Lima) dentro de RETENER_H horas, o que ya empezó (el titular se revisó
    antes de medianoche). Mira el día más cercano que sube el nivel (prevision.primera_subida, si el titular
    lo trae) y el de la previsión, que es el más alto y, a igual nivel, el más cercano: con naranja mañana y
    rojo pasado mañana la previsión es el rojo, a más de RETENER_H horas, y el que retiene es el naranja.
    Devuelve ese día ({dia, nivel, ...}); None si ninguno (tampoco con un día ilegible).
    """
    prevision = _json(fila.get("prevision"))
    if not isinstance(prevision, dict):
        return None
    limite = ahora + timedelta(hours=RETENER_H)
    for dia_previsto in (prevision.get("primera_subida"), prevision):
        if not isinstance(dia_previsto, dict) or dia_previsto.get("nivel") not in NIVELES_AVISAR \
                or _orden(dia_previsto["nivel"]) < _orden(minimo):
            continue
        try:
            dia = date.fromisoformat(str(dia_previsto.get("dia") or "")[:10])
        except ValueError:
            continue
        if datetime(dia.year, dia.month, dia.day, tzinfo=HORA_PERU) <= limite:
            return dia_previsto
    return None


def sin_juzgar(previo: dict | None, fila: dict | None) -> bool:
    """
    La zona se avisó en alerta o emergencia y con este titular no se puede saber si bajó de verdad: no hay
    titular fresco, está en sin_dato, o bajó con una fuente que falta (o es un titular del código anterior).
    """
    nivel = (previo or {}).get("nivel")
    if nivel not in NIVELES_AVISAR:
        return False
    if fila is None or fila.get("nivel") not in ORDEN_NIVEL or fila.get("nivel") == "sin_dato":
        return True
    return _orden(fila["nivel"]) < _orden(nivel) and not confiable(fila)


def _clave_partes(clave) -> tuple[str, str, str]:
    partes = str(clave or "").rsplit("|", 2)
    return tuple(partes) if len(partes) == 3 else ("", "", "")


def prevision_nueva(fila: dict, previo: dict | None) -> dict | None:
    """
    La previsión del titular si hay que avisarla: sube la zona a alerta o emergencia, por encima de su
    nivel de ahora, y no es la última que se envió (ni una más baja del mismo aviso y día). None si no.
    """
    prevision = _json(fila.get("prevision"))
    if not isinstance(prevision, dict) or not prevision.get("clave"):
        return None
    nivel = prevision.get("nivel")
    if nivel not in NIVELES_AVISAR or _orden(nivel) <= _orden(fila.get("nivel")):
        return None
    guardada = (previo or {}).get("prevision")
    if guardada == prevision["clave"]:
        return None
    ref, dia, _ = _clave_partes(prevision["clave"])
    g_ref, g_dia, g_nivel = _clave_partes(guardada)
    if (ref, dia) == (g_ref, g_dia) and _orden(g_nivel) >= _orden(nivel):
        return None
    return prevision


# ---------------------------------------------------------------------------------------
# Mensaje
# ---------------------------------------------------------------------------------------
def _hora_iso(momento) -> str:
    if isinstance(momento, datetime):
        if momento.tzinfo is None:
            momento = momento.replace(tzinfo=timezone.utc)
        return momento.astimezone(timezone.utc).isoformat(timespec="seconds")
    return str(momento or "")


# Lo que se agrega a la notificación cuando los caudales de ANA los confirmaron teléfonos con la app SIFEC.
NOTA_TELEFONOS = "Los caudales de ANA llegan desde teléfonos con la app SIFEC."


def cuerpo_mensaje(fila: dict) -> str:
    """titular_corto; si aún no está (filas anteriores a esa columna), el titular completo. Si los caudales
    de ANA los confirmaron teléfonos con la app SIFEC (telefonos), lo dice (NOTA_TELEFONOS)."""
    texto = (fila.get("titular_corto") or fila.get("titular") or "").strip()
    texto = texto or f"{fila.get('departamento') or 'Tu zona'}: hay un cambio en las fuentes oficiales. Abre SIFEC."
    return f"{texto} {NOTA_TELEFONOS}" if _json(fila.get("telefonos")) is True else texto


def armar_mensaje(zona: str, nivel: str, cuerpo: str, generado_en, tipo: str, titulo: str | None = None) -> dict:
    """
    El objeto `message` de la API v1 de FCM, sin destino (lo pone quien envía: condición o tema).
    tipo: 'alerta' (subió), 'calma' (bajó a normal), 'baja' (bajó a aviso), 'prevision' (un día que viene;
    con su `titulo`) o 'prueba'.
    """
    if titulo is None:
        if tipo == "calma":
            titulo = f"SIFEC: vuelve la calma en {zona}"
        elif tipo == "baja":
            titulo = f"SIFEC: {zona} baja a {nivel.upper()}"
        elif tipo == "prueba":
            titulo = f"SIFEC: prueba en {zona}"
        else:
            titulo = f"SIFEC: {nivel.upper()} en {zona}"
    # el tema de la zona como etiqueta: el mensaje nuevo reemplaza al anterior de la zona (en la bandeja y en lo
    # que FCM guarda con el teléfono apagado); la previsión y la prueba no reemplazan una alerta de ahora
    etiqueta = tema_zona(zona) + {"prevision": "_prevision", "prueba": "_prueba"}.get(tipo, "")
    return {
        "notification": {"title": titulo, "body": cuerpo},
        "data": {"nivel": str(nivel), "zona": str(zona), "generado_en": _hora_iso(generado_en), "ruta": RUTA,
                 "tipo": tipo},
        # alta prioridad solo para lo que pide actuar; la calma y la baja pueden esperar a que el teléfono despierte
        "android": {"priority": "high" if tipo == "alerta" else "normal", "collapse_key": etiqueta,
                    "notification": {"tag": etiqueta}},
    }


def mensaje_prevision(zona: str, prevision: dict, generado_en) -> dict:
    """'SIFEC: SENAMHI prevé lluvias de nivel rojo en Cajamarca el domingo 20', con el texto oficial de cuerpo."""
    color = prevision.get("color") or COLOR.get(prevision.get("nivel"), "")
    titulo = f"SIFEC: SENAMHI prevé lluvias de nivel {color} en {zona} el {prevision.get('dia_texto') or prevision.get('dia')}"
    cuerpo = f"{prevision.get('texto') or titulo}."
    if prevision.get("detalle"):
        cuerpo += f" {prevision['detalle']}"
    return armar_mensaje(zona, prevision["nivel"], cuerpo, generado_en, "prevision", titulo=titulo)


# ---------------------------------------------------------------------------------------
# Credenciales y token OAuth2 de la cuenta de servicio
# ---------------------------------------------------------------------------------------
def cargar_credenciales(valor: str | None) -> dict | None:
    """
    FIREBASE_CREDENCIALES -> dict de la cuenta de servicio; None si está vacía.
    Acepta la ruta a un archivo JSON, el JSON en base64 (una línea para el .env) o el JSON tal cual.
    Los errores nunca repiten el valor recibido.
    """
    valor = (valor or "").strip()
    if not valor:
        return None
    try:
        if valor.startswith("{"):
            texto = valor
        elif os.path.isfile(valor):
            with open(valor, encoding="utf-8") as f:
                texto = f.read()
        else:
            texto = base64.b64decode(valor, validate=True).decode("utf-8")
        info = json.loads(texto)
    except (OSError, ValueError, binascii.Error, UnicodeDecodeError) as e:
        raise CredencialesInvalidas(f"no es una ruta a un JSON, un JSON ni base64 válido ({type(e).__name__})") from e
    if not isinstance(info, dict):
        raise CredencialesInvalidas("el JSON no es un objeto")
    for campo in ("client_email", "private_key", "project_id"):
        if not info.get(campo):
            raise CredencialesInvalidas(f"a la cuenta de servicio le falta {campo}")
    return info


def _firmar(info: dict, carga: dict) -> str:
    """JWT RS256 firmado con la clave de la cuenta de servicio (google-auth, solo para firmar)."""
    try:
        from google.auth import crypt, jwt
    except ImportError as e:
        raise RuntimeError("falta google-auth (pip install -r backend/requirements.txt)") from e
    firmado = jwt.encode(crypt.RSASigner.from_service_account_info(info), carga)
    return firmado.decode("ascii") if isinstance(firmado, bytes) else firmado


def obtener_token(info: dict, abrir=urllib.request.urlopen, ahora_s: float | None = None) -> tuple[str, float]:
    """Token de acceso para FCM y cuándo vence (segundos de time.time())."""
    ahora_s = time.time() if ahora_s is None else ahora_s
    token_uri = info.get("token_uri") or TOKEN_URL_DEFECTO
    carga = {"iss": info["client_email"], "scope": ALCANCE, "aud": token_uri,
             "iat": int(ahora_s), "exp": int(ahora_s) + 3600}
    datos = urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                                    "assertion": _firmar(info, carga)}).encode("ascii")
    pedido = urllib.request.Request(token_uri, data=datos, method="POST",
                                    headers={"Content-Type": "application/x-www-form-urlencoded"})
    with abrir(pedido, timeout=TIMEOUT_S) as r:
        respuesta = json.loads(r.read().decode("utf-8"))
    token = respuesta.get("access_token")
    if not token:
        raise CredencialesInvalidas("la respuesta del token no trae access_token")
    return token, ahora_s + float(respuesta.get("expires_in") or 3600)


_token_cache: dict = {"token": None, "vence": 0.0, "correo": None}


def token_vigente(info: dict, abrir=urllib.request.urlopen) -> str:
    """El token guardado si le queda más de TOKEN_MARGEN_S; si no, uno nuevo."""
    ahora_s = time.time()
    if (_token_cache["token"] and _token_cache["correo"] == info["client_email"]
            and _token_cache["vence"] - ahora_s > TOKEN_MARGEN_S):
        return _token_cache["token"]
    token, vence = obtener_token(info, abrir, ahora_s)
    _token_cache.update(token=token, vence=vence, correo=info["client_email"])
    return token


# ---------------------------------------------------------------------------------------
# Envío
# ---------------------------------------------------------------------------------------
def _detalle_http(e: urllib.error.HTTPError) -> str:
    try:
        cuerpo = e.read().decode("utf-8", "replace")
        datos = json.loads(cuerpo)
        err = datos.get("error") or {}
        texto = err.get("status") or err.get("message") or cuerpo
    except Exception:
        texto = ""
    finally:
        e.close()
    texto = re.sub(r"\s+", " ", str(texto)).strip()
    return f"HTTP {e.code}" + (f" {texto[:160]}" if texto else "")


def enviar(mensaje: dict, proyecto: str, token: str, abrir=urllib.request.urlopen) -> str:
    """POST a FCM v1; devuelve el nombre del mensaje (projects/<p>/messages/<id>)."""
    datos = json.dumps({"message": mensaje}, ensure_ascii=False).encode("utf-8")
    pedido = urllib.request.Request(FCM_URL.format(proyecto=proyecto), data=datos, method="POST",
                                    headers={"Authorization": f"Bearer {token}",
                                             "Content-Type": "application/json; charset=utf-8"})
    try:
        with abrir(pedido, timeout=TIMEOUT_S) as r:
            respuesta = json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        detalle = _detalle_http(e)
        if e.code in (401, 403):
            raise CredencialesInvalidas(f"FCM rechazó las credenciales ({detalle})") from e
        raise FallaEnvio(detalle) from e
    except (OSError, ValueError) as e:        # URLError, timeout, JSON ilegible
        raise FallaEnvio(_error(e)) from e
    return str(respuesta.get("name") or "")


# ---------------------------------------------------------------------------------------
# La tarea
# ---------------------------------------------------------------------------------------
def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    base = {"zonas": 0, "enviados": 0, "mensajes": [], "temas": [], "anotados": 0, "por_confirmar": [],
            "en_espera": [], "retenidas": [], "omitidos": 0, "pendientes": [], "proyecto": None, "credenciales": False,
            "version": VERSION_PUSH, "rebase": False, "rebase_pendiente": {}, "silenciados": []}
    vistas = []
    for f in fallas:
        if f not in vistas:
            vistas.append(f)
    return {**base, **datos, "fallas": vistas, "avisos": _recortar(avisos, MAX_AVISOS)}


def _latido(cur, resumen: dict) -> None:
    cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen, ensure_ascii=False)))


def _version(fila) -> int:
    """La version del latido anterior (SQL_VERSION); 0 sin latido, sin version o con una ilegible."""
    try:
        return int(fila[0]) if fila and fila[0] is not None else 0
    except (TypeError, ValueError):
        return 0


def _rebase_pendiente(fila, ahora: datetime) -> dict[str, str]:
    """
    Las zonas sin juzgar del latido anterior (SQL_VERSION) que todavía esperan: {zona: hora en que se rehízo la
    línea base}. Se descartan las de hace más de REBASE_PENDIENTE_H horas y lo ilegible.
    """
    mapa = _json(fila[1]) if fila and len(fila) > 1 else None
    if not isinstance(mapa, dict):
        return {}
    vigentes = {}
    for zona, cuando in mapa.items():
        momento = _fecha(cuando)
        if momento is None:
            continue
        if momento.tzinfo is None:
            momento = momento.replace(tzinfo=timezone.utc)
        if ahora - momento <= timedelta(hours=REBASE_PENDIENTE_H):
            vigentes[str(zona)] = str(cuando)
    return vigentes


@dataclass
class Decisiones:
    """Lo que sale de titular_zona y push_estado antes de enviar nada."""
    por_enviar: list = field(default_factory=list)      # [(fila, tipo, previsión)] alerta, calma, baja, prevision
    anotar: list = field(default_factory=list)          # [(sql, parámetros)] lo que se escribe sin enviar
    anotados: int = 0                                   # cambios de nivel anotados sin enviar (acción 'nivel')
    por_confirmar: list = field(default_factory=list)   # [zona] bajadas vistas una vez
    retenidas: list = field(default_factory=list)       # [zona] bajadas que retiene la previsión
    silenciados: list = field(default_factory=list)     # [{zona, nivel, tipo}] la línea base nueva no lo envía


def _decisiones(titulares: list[dict], previos: dict[str, dict], ahora: datetime, rebase: bool = False,
                sin_juzgar_antes=()) -> Decisiones:
    """
    Qué hacer con cada zona. Con `rebase` (línea base nueva, ver el docstring del módulo) una bajada que la
    previsión no retiene y una previsión nueva se anotan sin enviar; las subidas se envían igual. En las zonas
    de `sin_juzgar_antes` (las que la línea base no pudo juzgar) se aplica lo mismo a la bajada.
    """
    d = Decisiones()
    for fila in titulares:
        zona = fila["departamento"]
        previo = previos.get(zona) or {}
        accion = decidir(previo.get("nivel"), fila["nivel"], confiable(fila))
        if accion in BAJADAS:
            retenida = prevision_cercana(fila, ahora) is not None
            if (rebase or zona in sin_juzgar_antes) and not retenida:
                d.anotar.append((SQL_NIVEL, {"zona": zona, "nivel": fila["nivel"]}))
                d.silenciados.append({"zona": zona, "nivel": fila["nivel"], "tipo": accion})
                accion = None
            elif not bajada_confirmada(previo, fila):
                d.por_confirmar.append(zona)
                if previo.get("pendiente") not in NIVELES_BAJADA:
                    d.anotar.append((SQL_PENDIENTE, {"zona": zona, "pendiente": fila["nivel"],
                                                     "pendiente_desde": fila.get("revisado_en")}))
                accion = None
            elif retenida:
                # el día de la previsión el nivel vuelve a subir: ni mensaje ni nivel nuevo, y el pendiente se queda
                d.retenidas.append(zona)
                accion = None
        elif accion == "nivel" and previo.get("nivel") in NIVELES_AVISAR \
                and prevision_cercana(fila, ahora, minimo=previo["nivel"]) is not None:
            # de emergencia a alerta con la emergencia de vuelta en un día que empieza dentro de RETENER_H horas: el
            # nivel avisado no baja, así ese día no se repite "EMERGENCIA"; una bajada vista antes ya no vale
            d.retenidas.append(zona)
            accion = None
            if previo.get("pendiente") is not None:
                d.anotar.append((SQL_PENDIENTE, {"zona": zona, "pendiente": None, "pendiente_desde": None}))
        elif previo.get("pendiente") is not None and accion != "nivel":
            # lo que se vio entre medio (sin_dato, alerta otra vez, una fuente caída) corta la confirmación
            # (SQL_NIVEL ya borra el pendiente)
            d.anotar.append((SQL_PENDIENTE, {"zona": zona, "pendiente": None, "pendiente_desde": None}))
        if accion == "nivel":
            d.anotar.append((SQL_NIVEL, {"zona": zona, "nivel": fila["nivel"]}))
            d.anotados += 1
        elif accion is not None:
            d.por_enviar.append((fila, accion, None))
        prevision = prevision_nueva(fila, previo)
        if prevision and rebase:
            d.anotar.append((SQL_PREVISION, {"zona": zona, "prevision": prevision["clave"]}))
            d.silenciados.append({"zona": zona, "nivel": prevision["nivel"], "tipo": "prevision"})
        elif prevision:
            d.por_enviar.append((fila, "prevision", prevision))
    return d


def _por_tipo(silenciados: list[dict]) -> dict:
    return {t: sum(1 for s in silenciados if s["tipo"] == t) for t in (*BAJADAS, "prevision")}


def _sigue_haciendo_falta(fila: dict, tipo: str, previo: dict | None) -> dict | None:
    """Con la fila de push_estado releída bajo el candado: la previsión (o {}) si el mensaje todavía hace falta."""
    if tipo == "prevision":
        return prevision_nueva(fila, previo)
    previo = previo or {}
    if decidir(previo.get("nivel"), fila["nivel"], confiable(fila)) != tipo:
        return None
    if tipo in BAJADAS and not bajada_confirmada(previo, fila):
        return None
    return {}


def _pendiente(fila: dict, tipo: str, prevision: dict | None) -> dict:
    return {"zona": fila["departamento"], "nivel": prevision["nivel"] if prevision else fila["nivel"], "tipo": tipo}


def actualizar(ahora: datetime | None = None, abrir=urllib.request.urlopen) -> dict:
    """Tarea 'push' (Celery la llama sin argumentos; `ahora` y `abrir` son para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    inicio = time.monotonic()
    cfg = ajustes_push()
    fallas: list[str] = []
    avisos: list[str] = []
    try:
        info = cargar_credenciales(cfg.credenciales)
    except CredencialesInvalidas as e:
        info = None
        fallas.append("credenciales")
        avisos.append(f"FIREBASE_CREDENCIALES ilegible: {e}")
    proyecto = cfg.proyecto or (info or {}).get("project_id")

    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLA)
        if not cur.fetchone()[0]:
            resumen = _resumen(["migracion", *fallas], [AVISO_SIN_TABLA, *avisos])
            _latido(cur, resumen)
            log.warning("Push: %s", AVISO_SIN_TABLA)
            return resumen
        cur.execute(SQL_CANDADO)
        cur.execute(SQL_VERSION)
        latido_previo = cur.fetchone()
        version_previa = _version(latido_previo)
        rebase = version_previa < VERSION_PUSH
        # las zonas que la línea base dejó sin juzgar (si se rehace ahora, se vuelven a calcular)
        sin_juzgar_antes = {} if rebase else _rebase_pendiente(latido_previo, ahora)
        cur.execute(SQL_TITULARES)
        titulares = _filas(cur)
        cur.execute(SQL_PREVIOS)
        previos = {p["zona"]: p for p in _filas(cur)}
        en_espera = []
        for fila in titulares:
            nivel = nivel_para_avisar(fila, previos.get(fila["departamento"]))
            if nivel != fila["nivel"]:
                en_espera.append(fila["departamento"])
                fila["nivel"] = nivel   # con este se decide y se anota
        if not titulares:
            avisos.append(AVISO_SIN_TITULARES)

        # La línea base nueva se rehace con algún titular de este código, y queda hecha solo si esta corrida
        # escribe push_estado (con credenciales); si no, el latido conserva la version anterior y se intenta
        # otra vez (sin credenciales, `pendientes` muestra lo que se enviaría al rehacerla).
        rehacer = rebase and any(titular_nuevo(f) for f in titulares)
        rehecha = rehacer and info is not None
        d = _decisiones(titulares, previos, ahora, rehacer, sin_juzgar_antes)
        pendientes = [_pendiente(f, t, p) for f, t, p in d.por_enviar]
        por_zona = {f["departamento"]: f for f in titulares}
        if rehecha:
            hora = _hora_iso(ahora)
            sin_juzgar_ahora = {z: hora for z, p in previos.items() if sin_juzgar(p, por_zona.get(z))}
        elif info is None:
            sin_juzgar_ahora = sin_juzgar_antes      # no se escribió nada: siguen igual
        else:
            sin_juzgar_ahora = {z: t for z, t in sin_juzgar_antes.items() if sin_juzgar(previos.get(z), por_zona.get(z))}
        linea_base = {"version": VERSION_PUSH if rehecha or not rebase else (version_previa or None), "rebase": rehecha,
                      "rebase_pendiente": sin_juzgar_ahora}
        if info is not None and (rehecha or d.silenciados):
            linea_base.update(silenciados=d.silenciados, silenciados_por_tipo=_por_tipo(d.silenciados))
        if rehecha:
            avisos.append(AVISO_REBASE)
            if sin_juzgar_ahora:
                avisos.append(f"línea base nueva: sin juzgar todavía {', '.join(sorted(sin_juzgar_ahora))} (sin_dato, "
                              "una fuente que falta o sin titular de este código); su bajada se anota sin enviar "
                              f"cuando se pueda juzgar, dentro de {REBASE_PENDIENTE_H} h")
        elif rebase and info is not None:
            avisos.append(AVISO_REBASE_PENDIENTE)
        elif info is not None and d.silenciados:
            avisos.append("línea base nueva: bajada anotada sin enviar en "
                          f"{', '.join(s['zona'] for s in d.silenciados)} (no se pudo juzgar al rehacerla)")

        if info is None:
            if not fallas:
                avisos.append(AVISO_SIN_CREDENCIALES)
            resumen = _resumen(fallas, avisos, zonas=len(titulares), pendientes=pendientes, en_espera=en_espera,
                               **linea_base)
            _latido(cur, resumen)
            log.info("Push: %s", resumen)
            return resumen

        # Primero lo que no depende de FCM: los cambios de nivel por debajo de alerta, las bajadas por
        # confirmar y lo que la línea base nueva anota sin enviar. Se confirma antes de enviar (suelta el candado).
        for sql, parametros in d.anotar:
            cur.execute(sql, parametros)
        conn.commit()

        # Cada envío en su transacción: candado sin esperar, releer la zona, enviar, anotar y commit.
        mensajes, enviados = [], set()
        fallas_seguidas = omitidos = 0
        vencido = False
        for fila, tipo, prevision in d.por_enviar:
            zona = fila["departamento"]
            if fallas_seguidas >= MAX_FALLAS_SEGUIDAS or vencido:
                continue
            if time.monotonic() - inicio > PLAZO_S:
                vencido = True
                avisos.append(f"se pasó el plazo de {PLAZO_S} s: el resto queda para la próxima corrida")
                continue
            try:
                token = token_vigente(info, abrir)
            except CredencialesInvalidas as e:
                fallas.append("credenciales")
                avisos.append(f"token OAuth2: {e}")
                break
            except (OSError, ValueError, KeyError, RuntimeError) as e:
                fallas.append("token")
                avisos.append(f"token OAuth2: {_error(e)}")
                break
            cur.execute(SQL_TURNO)
            if not cur.fetchone()[0]:
                conn.rollback()
                avisos.append(AVISO_OTRO_WORKER)
                break
            cur.execute(SQL_PREVIO, {"zona": zona})
            ahora_previo = next(iter(_filas(cur)), None)
            prevision = _sigue_haciendo_falta(fila, tipo, ahora_previo)
            if prevision is None:
                conn.rollback()
                omitidos += 1
                enviados.add((zona, tipo))      # ya no está pendiente: otro worker lo resolvió
                continue
            if tipo == "prevision":
                mensaje = mensaje_prevision(zona, prevision, fila.get("generado_en"))
            else:
                mensaje = armar_mensaje(zona, fila["nivel"], cuerpo_mensaje(fila), fila.get("generado_en"), tipo)
            mensaje["condition"] = condicion(zona)
            try:
                mensaje_id = enviar(mensaje, proyecto, token, abrir)
            except CredencialesInvalidas as e:
                conn.rollback()
                fallas.append("credenciales")
                avisos.append(f"{zona}: {e}")
                break
            except FallaEnvio as e:
                conn.rollback()
                fallas_seguidas += 1
                fallas.append("envio")
                avisos.append(f"{zona}: {e}")
                continue
            fallas_seguidas = 0
            if tipo == "prevision":
                cur.execute(SQL_PREVISION, {"zona": zona, "prevision": prevision["clave"]})
            else:
                cur.execute(SQL_ENVIADO, {"zona": zona, "nivel": fila["nivel"], "titular": mensaje["notification"]["body"],
                                          "mensaje_id": mensaje_id or None})
            conn.commit()
            nivel = prevision["nivel"] if tipo == "prevision" else fila["nivel"]
            mensajes.append({"zona": zona, "nivel": nivel, "tema": tema_zona(zona), "tipo": tipo,
                             "mensaje_id": mensaje_id or None})
            enviados.add((zona, tipo))

        if fallas_seguidas >= MAX_FALLAS_SEGUIDAS:
            avisos.append(f"FCM falló {MAX_FALLAS_SEGUIDAS} veces seguidas: el resto queda para la próxima corrida")
        resumen = _resumen(fallas, avisos, zonas=len(titulares), enviados=len(mensajes), mensajes=mensajes,
                           temas=[m["tema"] for m in mensajes], anotados=d.anotados, por_confirmar=d.por_confirmar,
                           en_espera=en_espera, retenidas=d.retenidas, omitidos=omitidos,
                           pendientes=[p for p in pendientes if (p["zona"], p["tipo"]) not in enviados],
                           proyecto=proyecto, credenciales=True, **linea_base)
        _latido(cur, resumen)
    if resumen["fallas"]:
        log.warning("Push con fallas: %s", resumen)
    else:
        log.info("Push: %s", resumen)
    return resumen


# ---------------------------------------------------------------------------------------
# Modo de prueba: un mensaje al tema de una zona, sin tocar la BD
# ---------------------------------------------------------------------------------------
def prueba(zona: str, abrir=urllib.request.urlopen, ahora: datetime | None = None) -> int:
    """Manda un mensaje de prueba al tema zona_<slug>; 0 si FCM lo aceptó, 2 sin credenciales, 1 si falló."""
    ahora = ahora or datetime.now(timezone.utc)
    zona = nombre_departamento(zona) or zona
    cfg = ajustes_push()
    try:
        info = cargar_credenciales(cfg.credenciales)
    except CredencialesInvalidas as e:
        print(f"FIREBASE_CREDENCIALES ilegible: {e}")
        return 2
    if info is None:
        print(AVISO_SIN_CREDENCIALES)
        return 2
    proyecto = cfg.proyecto or info["project_id"]
    hora = ahora.astimezone(HORA_PERU).strftime("%d/%m %H:%M")
    cuerpo = f"Mensaje de prueba del avisador de SIFEC ({hora}). Si lo ves, las notificaciones de tu zona funcionan."
    mensaje = {**armar_mensaje(zona, "prueba", cuerpo, ahora, "prueba"), "topic": tema_zona(zona)}
    try:
        token = token_vigente(info, abrir)
        mensaje_id = enviar(mensaje, proyecto, token, abrir)
    except (CredencialesInvalidas, FallaEnvio, OSError, ValueError, KeyError, RuntimeError) as e:
        print(f"no se pudo enviar al tema {tema_zona(zona)} del proyecto {proyecto}: {e}")
        return 1
    print(f"enviado al tema {tema_zona(zona)} del proyecto {proyecto}: {mensaje_id or '(sin id)'}")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Avisador push de SIFEC (FCM).")
    parser.add_argument("--prueba", action="store_true", help="manda un mensaje de prueba al tema de --zona y no toca la BD")
    parser.add_argument("--zona", default="Cajamarca", help="departamento para --prueba (por defecto Cajamarca)")
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    if args.prueba:
        return prueba(args.zona)
    resumen = actualizar()
    print(json.dumps(resumen, ensure_ascii=False, indent=2, default=str))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
