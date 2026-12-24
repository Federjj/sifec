"""
Titular interpretado por departamento (HU-16): tarea Celery 'titular', cada 30 min.

Para cada uno de los 24 departamentos y el Callao escribe en la tabla titular_zona UNA frase en
lenguaje claro (240 caracteres como mucho) que resume lo que dicen HOY las fuentes oficiales:
alertas vigentes (alerta_actual: avisos de SENAMHI por lluvias, avisos hidrológicos de SENAMHI,
ríos de ANA, lluvia medida sobre la referencia), caudales (caudal_actual), lluvia de la última
hora (lluvia_senamhi_actual), avisos vigentes (aviso_vigente), el río vigilado (rio_senal) y el
estado ENFEN (comunicado_enfen). Además escribe titular_corto (MAX_CORTO = 110 caracteres, siempre
por reglas: titular_corto()), que es lo que la tarjeta "Tu zona ahora" del inicio puede mostrar en
dos líneas (frontend/src/hooks/useZonaAhora.js TITULAR_MAX) y el cuerpo del push: solo la frase
principal (qué hay vigente, de quién, qué fuente falta), sin El Niño, sin el río vigilado (salvo que
el nivel salga de él) ni las fuentes, que van en titular y en detalle.

Cómo se arma (plan de seguridad del informe):
  1. Python calcula los INSUMOS: el nivel del semáforo (la regla de frontend/src/lib/nivel.js, ver
     _nivel_efectivo: la lluvia medida y un río muy bajo (vaciante) nunca pasan de 'aviso', y un
     aviso o una alerta de río que no llega a la ciudad de referencia del departamento cuenta como
     'aviso'), el nivel del río vigilado (manda el más alto de los dos), qué fuentes no respondieron
     (faltan), cuántas alertas oficiales hay, qué ríos pasaron su nivel, cuánta lluvia se midió, qué
     prevé SENAMHI para los próximos días y el estado ENFEN (lib/lenguaje.js). El modelo NO calcula ni
     decide nada: solo redacta con esas cifras.
  2. Con clave de API (SIMPAC_LLM_KEY o ANTHROPIC_API_KEY) se pide la redacción a la API HTTP de
     Anthropic con temperature 0 y max_tokens 200, un pedido por departamento y SOLO si cambiaron
     sus insumos desde el titular guardado (huella = hash de los insumos sin las horas, con la
     versión de las plantillas: un cambio de redacción reescribe todos los titulares).
  3. La respuesta se valida: texto plano de una línea, sin URL ni emojis ni caracteres raros, 240
     caracteres como mucho, empieza con el nombre del departamento, cada número que trae aparece en
     los insumos, no afirma emergencia, desborde o inundación que las fuentes no indiquen ni
     "normal" o "tranquilo" cuando no hay datos o falta una fuente, ni "sin señales" cuando el aviso
     hidrológico del río vigilado va entre los del departamento, ni le atribuye a ANA a secas lo que
     leyeron teléfonos con la app SIFEC. Si falla una sola regla se descarta y entra el respaldo.
  4. Respaldo determinista (origen 'reglas'): el titular lo arma Python con las mismas frases del
     frontend (nivel más alto vigente, cuántas alertas, la fuente que falta, lo que prevé SENAMHI, el
     río vigilado si tiene señales, El Niño en una frase corta). Es lo que sale sin clave.

Una fuente que no respondió nunca es calma: si ANA no entrega lecturas nuevas (la más nueva del
país tiene más de FRESCO_H horas) o si no se pudieron leer los avisos de SENAMHI (su latido tiene
más de LATIDO_VIEJO_H horas o una falla de las que impiden leer la lista), el departamento que
depende de esa fuente queda en 'sin_dato' en lugar de 'normal' y el texto dice qué falta y desde
cuándo; si las alertas vigentes ya dan 'aviso' o más, el nivel se queda y se agrega la nota. Qué
departamentos tienen ríos de ANA sale de todo el historial de lectura_caudal (no se purga), no de
caudal_actual (que se vacía sola cuando ANA deja de responder) ni de una ventana de días: del 2 al 16
dic de 2026 no llegó ninguna lectura de ANA. La hidrometría de SENAMHI reemplaza a ANA en un
departamento solo si tiene lecturas recientes y todas en 'normal': si marca amarillo, naranja o rojo,
falta igual ANA (nadie convierte esos niveles en alertas) y el texto dice lo que marca. Por qué falta
ANA (_motivo_ana): ANA respondió si el latido 'ingesta' de las últimas LATIDO_VIEJO_H horas trae caudal
o el relevo de ANA (latido 'ana', relevo_ana.py, o el del relevo comunitario, relevo_comunidad.py) está
fresco con esa misma ventana; si no, el texto dice 'no pudimos leer los datos de ANA' (se detuvo el
relevo, que la leía: la falla es nuestra, no de ANA), 'ningún teléfono con la app SIFEC confirma los
caudales de ANA' (el relevo comunitario dejó de escribir cuando era el que la leía) o 'ANA no
responde', desde lo último que llegó de ANA al país; si la tarea del relevo comunitario dice que el reporte
de hoy más reciente vino vacío (de madrugada ANA todavía no trae nada de hoy), no se culpa a nadie. Las
estaciones a las que les llegan otros niveles de alerta (esa tarea las deja sin dato hasta revisarlas) se
nombran en su departamento, que tampoco queda en 'normal' por ellas. Un departamento cuya lectura más nueva es anterior
a la del país lleva su propia fecha, con las palabras y la forma de fecha de la web ('No sabemos cómo
están los ríos: no llegan mediciones de ANA de sus ríos desde el 20 dic.' o, si ANA no responde, 'ANA
no envía mediciones de sus ríos'; _falta_atrasada); con el relevo detenido, solo si ya no tenía datos
DIARIA_H horas antes de que se detuviera (también el comunitario). En un corte largo (la lectura más
nueva del país tiene más de DIARIA_H horas; desde diciembre de 2026 ANA no le responde a Railway, que
está fuera del Perú) no se dice de quién es la falla y va una sola fecha, la de esa lectura: 'No
sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a SIFEC desde el 19 dic.', la
misma frase de la web (_falta_larga; con el relevo detenido o el comunitario parado se dice como
arriba). Igual, con la fecha de su última lectura, un departamento cuyas estaciones no publican hace
más de DIARIA_H horas mientras ANA llega al resto del país.

Una lectura de ANA que mandaron teléfonos con la app SIFEC (el relevo comunitario, relevo_comunidad.py:
caudal_actual.origen 'comunidad' en el río vigilado, guardar.DETALLE_COMUNIDAD o DETALLE_UN_TELEFONO en el
detalle de la alerta de un río) SIFEC no la leyó de ANA: nunca se dice "según ANA" a secas, sino 'según lo
que teléfonos con la app SIFEC leyeron de ANA' (en el corto, 'según lo que teléfonos leyeron de ANA', que
cabe en el cuerpo del push como "según ANA"). Si una de varias lecturas que se cuentan juntas llegó así, se dice de todas. Un río en
alerta que todavía dice un solo teléfono (DETALLE_UN_TELEFONO) sube el nivel igual, pero insumos.nivel_confirmado
lleva el nivel sin él: el avisador push espera a que otro teléfono lo confirme para mandar la notificación.

Los días que vienen de un aviso (filas de alerta con desde en el futuro) no cuentan para el nivel
de ahora: si subirían el nivel del departamento, el titular lo dice con su día ("SENAMHI prevé
lluvias de nivel rojo el domingo 20 en parte de Cajamarca") y el avisador push manda una sola vez
la previsión (insumos.prevision).

Nunca borra: si la API falla y los insumos no cambiaron, el titular anterior se queda (se refrescan
detalle, insumos y revisado_en como con insumos iguales, así el avisador y la web no lo toman por
viejo, y se anota la falla en el latido); si cambiaron, se escribe el de reglas (un titular viejo con
datos nuevos sería mentir). Las escrituras van en una sola transacción, después de todas las llamadas
(ningún candado de la BD queda tomado mientras se espera al modelo). revisado_en es la hora de la
lectura (now() de la transacción que leyó las fuentes): con dos workers, una corrida que leyó antes
no pisa la fila que escribió otra que leyó después (SQL_TITULAR y SQL_SIN_CAMBIO lo comprueban).

Resumen del latido 'titular':
  departamentos  cuántos se evaluaron (25)
  llm            titulares redactados por el modelo en esta corrida
  reglas         titulares escritos por reglas en esta corrida
  sin_cambio     insumos iguales: se conservó el titular (solo se refrescaron detalle, insumos y revisado_en)
  conservados    la API falló y los insumos no cambiaron: el titular anterior se queda (también se
                 refrescan detalle, insumos y revisado_en; no se cuentan en sin_cambio)
  descartados    [{departamento, motivo}] textos del modelo que no pasaron la validación
  modelo         id del modelo usado (null sin clave)
  faltan         fuentes que faltan en algún departamento: 'ana', 'avisos', 'hidro' (cuentan para el
                 nivel), 'lluvia24h', 'lluvia' (solo se anotan en el detalle)
  fallas         'migracion' (falta la tabla), 'llm' (alguna llamada falló)
  avisos         detalle de las fallas

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.titular
"""
from __future__ import annotations

import hashlib
import json
import logging
import math
import re
import time
import unicodedata
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta, timezone

from backend.config import ajustes
from backend.connectors.senamhi import HORA_PERU
from backend.db import conectar
from backend.ingesta.departamentos import CIUDAD_REFERENCIA, DEPARTAMENTOS, clave, nombre_departamento
from backend.ingesta.guardar import DETALLE_COMUNIDAD, DETALLE_UN_TELEFONO, SQL_LATIDO
from backend.ingesta.relevo_ana import fresco as relevo_fresco
from backend.ingesta.relevo_comunidad import FUENTE as FUENTE_COMUNIDAD
from backend.ingesta.relevo_comunidad import al_dia as al_dia_comunidad
from backend.ingesta.relevo_comunidad import faltan_telefonos
from backend.ingesta.relevo_comunidad import hoy_vacio as hoy_vacio_comunidad
from backend.ingesta.relevo_comunidad import umbrales_por_revisar

log = logging.getLogger(__name__)

SERVICIO = "titular"
MAX_CARACTERES = 240
# titular_corto: lo que cabe en dos líneas de la tarjeta "Tu zona ahora" (useZonaAhora.js TITULAR_MAX).
MAX_CORTO = 110
# Versión de las plantillas de texto: entra en la huella, así un cambio de redacción reescribe todos los
# titulares en la corrida siguiente (también los que todavía decían SIMPAC).
VERSION_PLANTILLAS = 3
# API HTTP de Anthropic (POST /v1/messages). La versión de la API es fija; el modelo viene de
# config.llm_modelo. temperature 0 para que la misma entrada dé el mismo texto.
API_URL = "https://api.anthropic.com/v1/messages"
VERSION_API = "2023-06-01"
MAX_TOKENS = 200
TEMPERATURA = 0
TIMEOUT_S = 20
# No se pide otro titular pasados estos segundos desde el inicio: la tarea tiene 120 s de soft
# limit (celery_app) y los departamentos que queden salen por reglas o conservan el anterior.
PLAZO_S = 90
# Tras estas fallas seguidas de la API (red caída, clave inválida, 429) no se insiste en la corrida.
MAX_FALLAS_SEGUIDAS = 3
MAX_AVISOS = 20
ZONAS = (*DEPARTAMENTOS.values(), "Callao")
MESES = ("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "set", "oct", "nov", "dic")
DIAS = ("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")
COLOR_AVISO = {"aviso": "amarillo", "alerta": "naranja", "emergencia": "rojo"}
ORDEN_NIVEL = ("sin_dato", "normal", "aviso", "alerta", "emergencia")
ORDEN_RIO = ("sin_senales", "atentos", "alerta", "emergencia")
# Cómo cuenta en el semáforo del departamento la señal del río vigilado (DE_ZONA en lib/zonaAhora.js).
DE_RIO = {"sin_senales": "normal", "atentos": "aviso", "alerta": "alerta", "emergencia": "emergencia"}
DE_AVISO_HIDRO = {2: "atentos", 3: "alerta", 4: "emergencia"}
COLOR_HIDRO = {2: "amarillo", 3: "naranja", 4: "rojo"}
# Comunicados cada ~2 semanas: pasados 16 días el estado ENFEN se da con su fecha (puede haber uno nuevo).
ENFEN_ATRASADO_DIAS = 16
# Un aviso de SENAMHI que cubre al menos esta parte de las estaciones del departamento (alerta.cobertura)
# cuenta con su nivel entero aunque no llegue a la ciudad de referencia.
COBERTURA_ENTERA = 0.25

# Fuentes que no respondieron.
# Una lectura de río (ANA o hidrometría de SENAMHI) de hace más de FRESCO_H horas ya no dice cómo está
# el río ahora (ANA_ATRASADA_H de frontend/src/lib/salud.js). Con ANA entregando datos, una estación que
# reporta una vez al día (Pucallpa, a las 07:00) sigue valiendo DIARIA_H horas (VENTANA_CON_DATO_H). Con la
# lectura más nueva del país de hace más de DIARIA_H horas, el corte de ANA es largo (_falta_larga).
FRESCO_H = 3
DIARIA_H = 30
# Niveles de la hidrometría de SENAMHI (hidro_senamhi_actual.nivel_alerta), de menor a mayor.
NIVELES_HIDRO_SENAMHI = ("normal", "amarillo", "naranja", "rojo")
# Las tareas avisos y rios corren cada hora: un latido de hace más de 2 h es que no se están leyendo.
LATIDO_VIEJO_H = 2
# Fallas del latido que impiden leer la lista (las demás, como 'aviso 377', no tumban la lista).
FALLAS_AVISOS = ("tabla", "tabla incompleta", "migracion")
FALLAS_24H = ("lluvia24h",)
FALLAS_HIDRO = ("lista", "lista_rara", "vigentes_ilegibles", "migracion")
FALLAS_LLUVIA = ("umbrales",)
# El Callao no tiene estaciones de lluvia propias: se usan las de Lima a esta distancia o menos de su
# ciudad de referencia (las lluvias del Callao y de Lima Metropolitana son las mismas).
CALLAO_LLUVIA_KM = 15
# Días que vienen de un aviso que se leen para la previsión.
PROXIMOS_DIAS = 3

# Una sola consulta: si existe la tabla, si existe la vista de hidrometría de SENAMHI (su migración se
# aplica aparte) y la hora de la BD (revisado_en de lo que se escriba con esta lectura).
SQL_HAY_TABLA = ("select to_regclass('public.titular_zona') is not null, "
                 "to_regclass('public.hidro_senamhi_actual') is not null, now()")
AVISO_SIN_TABLA = "titular_zona: falta la tabla (migración pendiente); no se escribió ningún titular"
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('titular'))"
SQL_ALERTAS = ("select tipo, referencia, zona, nivel, detalle, valor, umbral, ventana_h, ts, lat, lon, hasta, "
               "cobertura, en_capital from alerta_actual")
# origen: 'comunidad' si la lectura la mandaron teléfonos con la app SIFEC (relevo comunitario). Por to_jsonb, null
# si caudal_actual todavía no tiene esa columna (antes de la migración del relevo comunitario): ANA directo.
SQL_CAUDAL = ("select estacion, rio, departamento, fecha, hora, valor, unidad, umbral_alerta, "
              "umbral_emergencia, tendencia, estado, to_jsonb(c) ->> 'origen' as origen from caudal_actual c")
SQL_LLUVIA = ("select nombre, departamento, pp_1h, umbral_1h, pp_6h, umbral_6h, medido_en, lat, lon "
              "from lluvia_senamhi_actual")
SQL_AVISOS = ("select id, tipo, numero, nivel, titulo, tema, inicio, fin, en_curso, departamentos, ts_captura "
              "from aviso_vigente")
SQL_ENFEN = ("select anio, numero, extraordinario, fecha, estado, proximo from comunicado_enfen "
             "order by fecha desc, numero desc limit 1")
SQL_RIOS_VIGILADOS = ("select v.id, v.nombre, v.departamento, v.estacion_ana, v.rio_ana, "
                      "s.avisos_lluvia, s.lluvia_cuenca, s.avisos_hidro "
                      "from rio_vigilado v join rio_senal s on s.rio = v.id")
SQL_PREVIOS = ("select departamento, titular, origen, insumos->>'huella' as huella, "
               "insumos->>'llm_descartado' as llm_descartado from titular_zona")
# Los días que vienen de los avisos de SENAMHI: están en la tabla, alerta_actual no los muestra.
SQL_PROXIMAS = ("select tipo, referencia, zona, nivel, detalle, desde, hasta, cobertura, en_capital "
                "from alerta where vigente and tipo = 'aviso' and desde > now() "
                f"and desde <= now() + interval '{PROXIMOS_DIAS} days'")
# Latido de las tareas de las que depende el titular (fallas, fallando_desde y ok_en en resumen); 'ana'
# es el relevo de ANA (relevo_ana.py) o el relevo comunitario (relevo_comunidad.py, con resumen.fuente
# 'comunidad'); 'ana_comunidad', la tarea del relevo comunitario, que dice si faltan teléfonos.
SQL_LATIDOS = ("select servicio, ts, resumen from latido "
               "where servicio in ('ingesta', 'ana', 'ana_comunidad', 'avisos', 'rios', 'lluvia_nacional')")
# La lectura de ANA más nueva por departamento (fecha y hora de Perú de la lectura, 'AAAA-MM-DD HH:MM')
# y cuándo llegó la última lectura nueva, de las estaciones con nivel de alerta. De todo el historial
# (lectura_caudal no se purga; ~25 mil filas en dic de 2026): con una ventana de días, un corte largo de
# ANA dejaría a los departamentos sin ríos que revisar y en 'normal'.
SQL_ANA = ("select departamento, max(fecha::text || ' ' || hora) as ultima, max(ts_captura) as captura "
           "from lectura_caudal where umbral_alerta is not null and valor is not null group by departamento")
# Las estaciones de la hidrometría de SENAMHI con su lectura y su nivel (solo si la vista existe; ~144).
SQL_HIDRO = ("select estacion, rio, departamento, fecha_hora, nivel_alerta from hidro_senamhi_actual "
             "where departamento is not null")
# revisado_en es la hora de la lectura: la fila solo se reemplaza con una lectura igual o más nueva.
SQL_TITULAR = """
insert into titular_zona (departamento, titular, titular_corto, detalle, nivel, generado_en, revisado_en, modelo, origen,
                          insumos)
values (%(departamento)s, %(titular)s, %(titular_corto)s, %(detalle)s, %(nivel)s, %(leido_en)s, %(leido_en)s, %(modelo)s,
        %(origen)s, %(insumos)s::jsonb)
on conflict (departamento) do update set
  titular = excluded.titular, titular_corto = excluded.titular_corto, detalle = excluded.detalle, nivel = excluded.nivel,
  generado_en = excluded.generado_en, revisado_en = excluded.revisado_en, modelo = excluded.modelo,
  origen = excluded.origen, insumos = excluded.insumos
where titular_zona.revisado_en <= excluded.revisado_en
"""
# Insumos iguales: el titular y su generado_en se quedan; se refrescan las horas de las fuentes (y el
# corto, que sale de los insumos y puede faltar en filas escritas antes de la columna). Solo si la fila
# sigue siendo la de esa huella y no la reescribió una lectura más nueva (otro worker).
SQL_SIN_CAMBIO = ("update titular_zona set titular_corto = %(titular_corto)s, detalle = %(detalle)s, "
                  "insumos = %(insumos)s::jsonb, revisado_en = %(leido_en)s where departamento = %(departamento)s "
                  "and revisado_en <= %(leido_en)s and insumos->>'huella' = %(huella)s")


class RespuestaInvalida(ValueError):
    """El modelo respondió, pero el texto no sirve (se descarta y entra el respaldo)."""


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(lista: list, maximo: int) -> list:
    if len(lista) <= maximo:
        return lista
    return lista[:maximo] + [f"... y {len(lista) - maximo} más"]


def _num(v) -> str:
    """12.0 -> '12'; 0.5 -> '0,5'; 86.18 -> '86,18' (coma decimal, como el frontend en es-PE)."""
    if v is None:
        return ""
    v = round(float(v), 2)
    return str(int(v)) if v == int(v) else f"{v:g}".replace(".", ",")


def _plural(k: int, uno: str, varios: str) -> str:
    return f"{k} {uno if k == 1 else varios}"


def _dia(d) -> str:
    """'14 oct' de un date, un datetime o un texto ISO ('2026-10-14')."""
    if isinstance(d, str):
        d = datetime.fromisoformat(d)
    return f"{d.day} {MESES[d.month - 1]}"


def _dia_con_anio(d: datetime, ahora: datetime) -> str:
    """'19 dic' en hora de Perú; '19 dic 2026' si no es del año de `ahora` (como diaMes de lib/tiempo.js)."""
    d, hoy = _peru(d), ahora.astimezone(HORA_PERU)
    return _dia(d) + ("" if d.year == hoy.year else f" {d.year}")


def _fecha(v) -> datetime | None:
    """Fecha de la BD (datetime) o de un JSON de PostGIS ('2026-10-03T06:30:00+00:00'); None si no se entiende."""
    if v is None or isinstance(v, datetime):
        return v
    try:
        return datetime.fromisoformat(str(v).replace("Z", "+00:00"))
    except ValueError:
        return None


def _peru(d: datetime) -> datetime:
    """La misma hora en hora de Perú (una fecha sin zona se toma como de Perú)."""
    return d.astimezone(HORA_PERU) if d.tzinfo is not None else d.replace(tzinfo=HORA_PERU)


def _hora_peru(v) -> str | None:
    """'14 oct 05:00' en hora de Perú (lo que se dice en el detalle); None sin fecha."""
    d = _fecha(v)
    if d is None:
        return None
    if d.tzinfo is not None:
        d = d.astimezone(HORA_PERU)
    return f"{_dia(d)} {d:%H:%M}"


def _momento(d: datetime, ahora: datetime) -> str:
    """'las 07:36' si es de hoy (hora de Perú); 'las 07:36 del 29 nov' si es de otro día."""
    d = _peru(d)
    if d.date() == ahora.astimezone(HORA_PERU).date():
        return f"las {d:%H:%M}"
    return f"las {d:%H:%M} del {_dia(d)}"


def _desde_cuando(d: datetime, ahora: datetime) -> str:
    """
    'desde las 18:09' (hoy, hora de Perú), 'desde ayer a las 18:09' o 'desde el 1 dic' ('el 1 dic 2025' si es
    de otro año; antes de ayer la hora sobra); la una lleva artículo singular: 'desde la 01:05'. Las palabras
    de la web (desdeCuando de lib/tiempo.js) para la última lectura de un departamento.
    """
    d, hoy = _peru(d), ahora.astimezone(HORA_PERU).date()
    las = f"{'la' if d.hour == 1 else 'las'} {d:%H:%M}"
    if d.date() == hoy:
        return f"desde {las}"
    if d.date() == hoy - timedelta(days=1):
        return f"desde ayer a {las}"
    return f"desde el {_dia_con_anio(d, ahora)}"


def _lectura_ana(fecha, hora) -> datetime | None:
    """Hora de una lectura de ANA (fecha y 'HH:MM', de Perú) con su zona; None si no se entiende."""
    try:
        if isinstance(fecha, datetime):
            fecha = fecha.date()
        elif not isinstance(fecha, date):
            fecha = date.fromisoformat(str(fecha)[:10])
        h, m = (int(x) for x in str(hora).strip().split(":")[:2])
        return datetime(fecha.year, fecha.month, fecha.day, h, m, tzinfo=HORA_PERU)
    except (TypeError, ValueError):
        return None


def _mayor(a, b):
    """El más grande de dos valores que pueden ser None."""
    if a is None:
        return b
    if b is None:
        return a
    return max(a, b)


def _orden(nivel) -> int:
    return ORDEN_NIVEL.index(nivel) if nivel in ORDEN_NIVEL else 0


def _sin_tildes(s: str) -> str:
    return unicodedata.normalize("NFKD", s or "").encode("ascii", "ignore").decode().lower()


def _minuscula_inicial(s: str) -> str:
    """'No pudimos...' -> 'no pudimos...' (para seguir después de 'Cajamarca: '); 'SIFEC...' queda igual."""
    if len(s) > 1 and s[0].isupper() and s[1].islower():
        return s[0].lower() + s[1:]
    return s


def _filas(cur) -> list[dict]:
    columnas = [c[0] for c in cur.description]
    return [dict(zip(columnas, fila)) for fila in cur.fetchall()]


def _km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Distancia sobre la esfera (haversine), en km."""
    p1, p2 = math.radians(lat1), math.radians(lat2)
    h = (math.sin((p2 - p1) / 2) ** 2
         + math.cos(p1) * math.cos(p2) * math.sin(math.radians(lon2 - lon1) / 2) ** 2)
    return 2 * 6371.0088 * math.asin(math.sqrt(min(1.0, h)))


def _km_a_la_ciudad(depto: str, lat, lon) -> float | None:
    """Km de un punto a la ciudad de referencia del departamento (CIUDAD_REFERENCIA); None sin punto."""
    ciudad = CIUDAD_REFERENCIA.get(depto)
    if ciudad is None or lat is None or lon is None:
        return None
    try:
        return _km(float(lat), float(lon), ciudad[1], ciudad[2])
    except (TypeError, ValueError):
        return None


def _cerca_del_callao(fila: dict) -> bool:
    km = _km_a_la_ciudad("Callao", fila.get("lat"), fila.get("lon"))
    return km is not None and km <= CALLAO_LLUVIA_KM


def _distancia(depto: str, fila: dict) -> dict:
    """{'km', 'ciudad'} de una alerta con punto (para decir 'a 120 km de Pucallpa'); {} sin punto."""
    km = _km_a_la_ciudad(depto, fila.get("lat"), fila.get("lon"))
    if km is None:
        return {}
    return {"km": round(km), "ciudad": CIUDAD_REFERENCIA[depto][0]}


def _lejos(x: dict, depto: str) -> str:
    """'a 120 km de Pucallpa' o, sin distancia, 'en otra parte de Ucayali'."""
    if x.get("km") is not None and x.get("ciudad"):
        return f"a {x['km']} km de {x['ciudad']}"
    return f"en otra parte de {depto}"


def _estacion_rio(referencia: str | None) -> tuple[str, str | None]:
    """'Chilete (Jequetepeque)' -> ('Chilete', 'Jequetepeque'); sin paréntesis, (referencia, None)."""
    m = re.match(r"^\s*(.+?)\s*\(([^()]+)\)\s*$", referencia or "")
    return (m.group(1), m.group(2).strip()) if m else ((referencia or "").strip(), None)


_PALABRAS_MENORES = {"de", "del", "la", "las", "los", "el", "y"}


def _nombre_propio(texto: str) -> str:
    """'PACHITEA' -> 'Pachitea'; 'MADRE DE DIOS' -> 'Madre de Dios'."""
    palabras = texto.lower().split()
    return " ".join(p if k and p in _PALABRAS_MENORES else p[:1].upper() + p[1:] for k, p in enumerate(palabras))


# el nombre empieza con una letra: "por crecida de un río (estación Mashcón)" no nombra ningún río
_RIO = re.compile(r"\bR[IÍ]O\s+([^\W\d_].*?)(?:\s+[-–—]|\s*[,;:()]|\s+EN\s|\s+ESTACI|\s+HASTA\s|\.\s|\.$|$)", re.I)


def _nombre_rio(alerta: dict) -> str | None:
    """El río de un aviso hidrológico, de su detalle o su referencia ('... por crecida del río Pachitea (estación ...')."""
    for texto in (alerta.get("detalle"), alerta.get("referencia")):
        m = _RIO.search(texto or "")
        if m and 1 < len(m.group(1).strip()) <= 40:
            return _nombre_propio(m.group(1).strip())
    return None


def _numero(texto) -> int | None:
    """
    El número de un aviso: el que sigue a 'N.º' ('SENAMHI hidro N.º 12 de 2026' -> 12; rios.py agrega el
    año cuando dos avisos en curso comparten número) o, sin 'N.º', el primero (1935, '1935').
    """
    s = str(texto or "")
    m = re.search(r"\bN\s*\.?\s*[º°]\s*(\d+)", s, re.I) or re.search(r"(\d+)", s)
    return int(m.group(1)) if m else None


_COLOR_DETALLE = re.compile(r"aviso hidrol[oó]gico (amarillo|naranja|rojo)\b", re.I)
SIN_SENTIDO = "no indica si es crecida o descenso"
# Un aviso hidrológico que no dice si el río crece o baja, en las frases de SIFEC: la señal del río vigilado
# termina así (_rio_vigilado) y el corto lo dice entre paréntesis (_texto_hidro, _rio_corto).
SENAL_SIN_SENTIDO = "que no dice si el río crece o baja"
SIN_SENTIDO_CORTO = " (no dice si crece o baja)"
# De quién es una lectura de ANA en las frases de SIFEC: SEGUN_ANA si SIFEC la leyó de ANA; si la mandaron
# teléfonos con la app SIFEC (_de_telefonos), SEGUN_TELEFONOS, y en el corto SEGUN_TELEFONOS_CORTO (cabe en el
# cuerpo del push como "según ANA": con la frase larga se caía el río). Nunca "según ANA" a secas.
SEGUN_ANA = "según ANA"
SEGUN_TELEFONOS = "según lo que teléfonos con la app SIFEC leyeron de ANA"
SEGUN_TELEFONOS_CORTO = "según lo que teléfonos leyeron de ANA"


def _de_telefonos(x: dict) -> bool:
    """
    La lectura llegó desde teléfonos con la app SIFEC (relevo_comunidad.py): una fila de caudal_actual con origen
    'comunidad', o la alerta de un río cuyo detalle trae guardar.DETALLE_COMUNIDAD o DETALLE_UN_TELEFONO
    (escribir_ana agrega uno a cada alerta que escribe el relevo comunitario). Sin origen (ANA directo, o
    caudal_actual sin esa columna), no.
    """
    return x.get("origen") == FUENTE_COMUNIDAD or DETALLE_COMUNIDAD in (x.get("detalle") or "") or _de_un_telefono(x)


def _de_un_telefono(a: dict) -> bool:
    """La alerta de un río que por ahora solo dice un teléfono (guardar.DETALLE_UN_TELEFONO)."""
    return DETALLE_UN_TELEFONO in (a.get("detalle") or "")


def _marca_telefonos(x: dict) -> dict:
    """{'telefonos': True} para el río de los insumos cuya lectura llegó desde teléfonos; si no, nada (la huella
    de siempre)."""
    return {"telefonos": True} if _de_telefonos(x) else {}


def _segun(rios: list[dict], corto: bool = False) -> str:
    """
    SEGUN_ANA, o la frase de los teléfonos si alguno de los ríos (de los insumos) llegó desde ellos: en la duda,
    no se dice que SIFEC los leyó de ANA.
    """
    if any(r.get("telefonos") for r in rios):
        return SEGUN_TELEFONOS_CORTO if corto else SEGUN_TELEFONOS
    return SEGUN_ANA


def _color_hidro(alerta: dict) -> str:
    """
    Color oficial de un aviso hidrológico: el de su detalle ('SENAMHI emitió un aviso hidrológico rojo ...').
    rios.py escribe con nivel 'aviso' los naranja y rojo que no dicen si el río crece o baja: su nivel no
    es su color. Sin color en el detalle, el del nivel.
    """
    m = _COLOR_DETALLE.search(alerta.get("detalle") or "")
    return m.group(1).lower() if m else COLOR_AVISO.get(alerta.get("nivel"), alerta.get("nivel"))


def _como_dict(v) -> dict:
    """resumen del latido: jsonb (dict) o, por si acaso, su texto."""
    if isinstance(v, str):
        try:
            v = json.loads(v)
        except ValueError:
            return {}
    return v if isinstance(v, dict) else {}


def _primera_fecha(v) -> datetime | None:
    """fallando_desde: un texto ISO o, si viene uno por fuente, el más antiguo."""
    if isinstance(v, dict):
        fechas = [f for f in (_fecha(x) for x in v.values()) if f]
        return min(fechas) if fechas else None
    return _fecha(v)


# ---------------------------------------------------------------------------------------
# Insumos: lo que Python calcula y el redactor (modelo o reglas) solo pone en palabras
# ---------------------------------------------------------------------------------------
def leer_crudo() -> dict | None:
    """Todo lo de la BD de una vez (una conexión, sin transacción abierta durante la red). None sin tabla."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLA)
        hay_tabla, hay_hidro, leido_en = cur.fetchone()
        if not hay_tabla:
            return None
        crudo = {"leido_en": leido_en}
        for nombre, sql in (("alertas", SQL_ALERTAS), ("caudales", SQL_CAUDAL), ("lluvia", SQL_LLUVIA),
                            ("avisos", SQL_AVISOS), ("rios", SQL_RIOS_VIGILADOS), ("previos", SQL_PREVIOS),
                            ("proximas", SQL_PROXIMAS), ("latidos", SQL_LATIDOS), ("ana", SQL_ANA)):
            cur.execute(sql)
            crudo[nombre] = _filas(cur)
        crudo["hidro"] = None
        if hay_hidro:
            cur.execute(SQL_HIDRO)
            crudo["hidro"] = _filas(cur)
        cur.execute(SQL_ENFEN)
        enfen = _filas(cur)
        crudo["enfen"] = enfen[0] if enfen else None
    crudo["previos"] = {p["departamento"]: p for p in crudo["previos"]}
    return crudo


def _llega_entero(a: dict) -> bool:
    """
    Contrato de los niveles por departamento: una alerta con punto o con área cuenta con su nivel entero
    si llega a la ciudad de referencia (en_capital), si es un aviso que cubre al menos COBERTURA_ENTERA de
    las estaciones del departamento, o si no se sabe ninguna de las dos cosas (filas de antes de esas
    columnas: como antes).
    """
    en_capital, cobertura = a.get("en_capital"), a.get("cobertura")
    if en_capital is True:
        return True
    if a.get("tipo") == "aviso" and cobertura is not None and cobertura >= COBERTURA_ENTERA:
        return True
    return en_capital is None and cobertura is None


def _nivel_efectivo(a: dict) -> str:
    """
    Como nivelEfectivo (lib/nivel.js): la lluvia medida es siempre 'aviso' (no es aviso oficial) y un
    río muy bajo (tipo nivel_bajo, vaciante de ANA) también, aunque ANA lo publique como alerta o
    emergencia: un río muy bajo no es una crecida ni pide evacuar. Un aviso de SENAMHI (por lluvias o
    hidrológico) o un río de ANA en alerta o emergencia que no llega a la ciudad de referencia (ver
    _llega_entero) cuenta como 'aviso' en el departamento: un aviso provincial no vuelve EMERGENCIA
    todo el departamento.
    """
    if a["tipo"] in ("lluvia", "nivel_bajo"):
        return "aviso"
    if a["tipo"] in ("aviso", "aviso_hidro", "caudal") and a["nivel"] in ("alerta", "emergencia") \
            and not _llega_entero(a):
        return "aviso"
    return a["nivel"]


def nivel_de_alertas(alertas: list[dict]) -> str:
    """Como nivelDeAlertas (lib/nivel.js): el nivel efectivo más alto de las alertas vigentes."""
    efectivos = {_nivel_efectivo(a) for a in alertas}
    for nivel in ("emergencia", "alerta", "aviso"):
        if nivel in efectivos:
            return nivel
    return "normal"


def _de_nivel_bajo(c: dict) -> bool:
    """Estación de vaciante (umbral_emergencia < umbral_alerta: Enapu en Loreto), como deNivelBajo (lib/salud.js)."""
    ua, ue = c.get("umbral_alerta"), c.get("umbral_emergencia")
    return ua is not None and ue is not None and ue < ua


def _estado_crecida(c: dict) -> str | None:
    """
    Estado de una estación de ANA con umbrales de crecida, como textoRio (lib/lenguaje.js):
    emergencia | alerta | atento (80 % del caudal de alerta o a menos de 50 cm del nivel; criterio
    SIFEC) | normal. None si no se puede evaluar (sin dato, sin umbral) o si vigila nivel bajo.
    """
    v, ua, ue = c.get("valor"), c.get("umbral_alerta"), c.get("umbral_emergencia")
    if v is None or ua is None or (ue is not None and ue < ua):
        return None
    if ue is not None and v >= ue:
        return "emergencia"
    if v >= ua:
        return "alerta"
    if c.get("unidad") == "m³/s":
        return "atento" if v / ua >= 0.8 else "normal"
    return "atento" if ua - v <= 0.5 and c.get("rio") != "Titicaca" else "normal"


def _pasa_referencia(e: dict) -> tuple[bool, str | None]:
    """Misma regla que referenciaLluvia (lib/lenguaje.js) y backend/alerts.py: mayor estricto, referencia > 0."""
    p1, u1, p6, u6 = e.get("pp_1h"), e.get("umbral_1h"), e.get("pp_6h"), e.get("umbral_6h")
    evaluable = p1 is not None and u1 is not None and u1 > 0
    if evaluable and p1 > u1:
        return True, f"{e['nombre']}: {_num(p1)} mm en la última hora (referencia de SENAMHI: {_num(u1)} mm)"
    if evaluable and p6 is not None and u6 is not None and u6 > 0 and p6 > u6:
        return True, f"{e['nombre']}: {_num(p6)} mm en 6 horas (referencia de SENAMHI: {_num(u6)} mm)"
    return False, None


def _rio_vigilado(rio: dict, caudales: list[dict], ahora: datetime,
                  contados: tuple[set, set] = (frozenset(), frozenset())) -> dict:
    """
    Señales del río vigilado, como estadoZona (lib/zonaRio.js); solo lo que sube de nivel. `caudales`
    son las lecturas de ANA que todavía valen (la que mandaron teléfonos con la app SIFEC lo dice en su señal,
    con SEGUN_TELEFONOS, y deja 'telefonos' en la salida); `contados` = (números, claves de río) de los avisos
    hidrológicos que ya son alertas del departamento: esos no se cuentan dos veces, pero sus números van
    en 'hidro_arriba' (solo si hay alguno: la huella de los demás no cambia), así hechos() no deja al río
    sin señales al lado de la línea de su propio aviso. Un aviso hidrológico que todavía no empieza
    (inicio en el futuro; rio_senal lo trae desde que se emite) no cuenta: su alerta tampoco se ve en
    alerta_actual hasta su inicio, y el nivel es el de ahora.
    """
    numeros, rios_contados = contados
    senales: list[tuple[str, str]] = []
    caudal = next((c for c in caudales if clave(c["estacion"] or "") == clave(rio.get("estacion_ana") or "")
                   and clave(c["rio"] or "") == clave(rio.get("rio_ana") or "")), None)
    de_telefonos = False
    if caudal:
        estado = _estado_crecida(caudal)
        medida = f"{_num(caudal['valor'])} {caudal['unidad']}"
        # si la lectura la mandaron teléfonos con la app SIFEC, la señal lo dice (SIFEC no la leyó de ANA)
        de_telefonos = _de_telefonos(caudal) and estado in ("emergencia", "alerta", "atento")
        segun = SEGUN_TELEFONOS if de_telefonos else SEGUN_ANA
        if estado == "emergencia":
            senales.append(("emergencia", f"pasó su nivel de emergencia {segun}: lleva {medida} y el nivel de "
                                          f"emergencia es {_num(caudal['umbral_emergencia'])} {caudal['unidad']}"))
        elif estado == "alerta":
            senales.append(("alerta", f"pasó su nivel de alerta {segun}: lleva {medida} y el nivel de alerta es "
                                      f"{_num(caudal['umbral_alerta'])} {caudal['unidad']}"))
        elif estado == "atento":
            cerca = f" {SEGUN_TELEFONOS}" if de_telefonos else ""
            senales.append(("atentos", f"está cerca de su nivel de alerta{cerca} (lleva {medida}; el nivel de alerta de ANA es "
                                       f"{_num(caudal['umbral_alerta'])} {caudal['unidad']}; 'cerca' es un criterio de SIFEC)"))
    nombres = {clave(rio.get("rio_ana") or ""), clave(re.sub(r"^r[ií]o\s+", "", rio.get("nombre") or "", flags=re.I))}
    de_su_rio = bool((nombres - {""}) & set(rios_contados))
    vigentes = [h for h in (rio.get("avisos_hidro") or [])
                if h.get("nivel") in DE_AVISO_HIDRO and h.get("sentido") != "descenso"
                and not (_fecha(h.get("fin")) and _fecha(h["fin"]) <= ahora)
                and not (_fecha(h.get("inicio")) and _fecha(h["inicio"]) > ahora)]

    def arriba(h: dict) -> bool:
        # ya es una alerta del departamento: por su número, o porque hay una por el mismo río
        return de_su_rio or _numero(h.get("numero")) in numeros

    hidros = [h for h in vigentes if not arriba(h)]
    crecidas = [h for h in hidros if h.get("sentido") == "crecida"]
    if crecidas:
        h = max(crecidas, key=lambda x: x["nivel"])
        senales.append((DE_AVISO_HIDRO[h["nivel"]],
                        f"tiene aviso hidrológico {COLOR_HIDRO[h['nivel']]} de SENAMHI (N.º {h.get('numero')})"))
    elif hidros:
        # como nivelDeAvisoHidro (lib/zonaRio.js): sin sentido conocido es 'atentos', no el color del aviso
        h = max(hidros, key=lambda x: x["nivel"])
        senales.append(("atentos", f"tiene aviso hidrológico {COLOR_HIDRO[h['nivel']]} de SENAMHI (N.º {h.get('numero')}), "
                                   + SENAL_SIN_SENTIDO))
    fuertes = [a for a in (rio.get("avisos_lluvia") or []) if a.get("en_curso") and (a.get("nivel") or 0) >= 3]
    if fuertes:
        a = max(fuertes, key=lambda x: x["nivel"])
        senales.append(("atentos", f"tiene aviso {COLOR_HIDRO[a['nivel']]} de SENAMHI por lluvias sobre su cuenca"))
    pasan = [txt for e in (rio.get("lluvia_cuenca") or []) for ok, txt in [_pasa_referencia(e)] if ok]
    if pasan:
        senales.append(("atentos", "tiene lluvia por encima de la referencia de SENAMHI en su cuenca ("
                                   + "; ".join(pasan[:2]) + (f" y {len(pasan) - 2} más" if len(pasan) > 2 else "")
                                   + "); no es un aviso oficial"))
    senales.sort(key=lambda s: -ORDEN_RIO.index(s[0]))
    nivel = senales[0][0] if senales else "sin_senales"
    salida = {"nombre": rio["nombre"], "nivel": nivel, "senales": [s[1] for s in senales],
              "medicion_ana": bool(caudal)}
    if de_telefonos:
        # una señal de su lectura la mandaron teléfonos (validar no deja que el modelo diga "según ANA"); solo
        # entonces, así la huella de los demás no cambia
        salida["telefonos"] = True
    ya_contados = sorted({n for h in vigentes if arriba(h) and (n := _numero(h.get("numero"))) is not None})
    if ya_contados:
        salida["hidro_arriba"] = ya_contados
    return salida


def _enfen(c: dict | None, ahora: datetime) -> dict | None:
    """Estado ENFEN como textoEnfen (lib/lenguaje.js): corto, quién y la fecha del comunicado."""
    if not c:
        return None
    e = (c.get("estado") or "").lower()
    quien = "La Niña costera" if "niña" in e else "El Niño costero"
    if "no activo" in e:
        corto, frase = "sin alerta", "el sistema de alerta del ENFEN no está activo"
    elif "alerta" in e:
        corto, frase = "alerta", f"{quien} está en curso o es inminente"
    elif "vigilancia" in e:
        corto, frase = "vigilancia", f"{quien} podría desarrollarse en los próximos meses"
    else:
        corto, frase = c["estado"], c["estado"]
    fecha = c.get("fecha")
    dias = (ahora.astimezone(HORA_PERU).date() - fecha).days if fecha else None
    return {
        "estado": c["estado"], "corto": corto, "quien": quien, "frase": frase,
        "comunicado": f"{'CE' if c.get('extraordinario') else 'CO'} {c['numero']}-{c['anio']}",
        "fecha": fecha.isoformat() if fecha else None,
        "fecha_legible": _dia(fecha) if fecha else None,
        "atrasado": dias is not None and dias > ENFEN_ATRASADO_DIAS,
    }


# ---------------------------------------------------------------------------------------
# Fuentes que no respondieron
# ---------------------------------------------------------------------------------------
def _latido_de(crudo: dict, servicio: str) -> dict | None:
    """Fila de latido de una tarea; {} si la tarea nunca escribió su latido; None si no se leyeron."""
    latidos = crudo.get("latidos")
    if latidos is None:
        return None
    return next((fila for fila in latidos if fila.get("servicio") == servicio), {})


def _falla_latido(latido: dict | None, criticas: tuple[str, ...], ahora: datetime) -> dict | None:
    """
    {'desde', 'consulta'} si la tarea no está leyendo su fuente: su latido tiene más de LATIDO_VIEJO_H
    horas o trae una de las fallas `criticas`. desde = fallando_desde del latido (o, si no lo trae, ok_en,
    la última corrida buena); si la tarea se detuvo, la hora de su última corrida. None si está al día
    o si no hay latidos que mirar. fallando_desde y ok_en cuentan la racha de CUALQUIER falla
    (guardar.SQL_LATIDO): con otra falla en la corrida ('aviso 377', 'lluvia24h'...) la racha pudo
    empezar antes que la falla crítica, y entonces no se dice desde cuándo (desde None: el texto dice
    'en la última consulta').
    """
    if latido is None:
        return None
    if not latido:
        return {"desde": None, "consulta": None}
    resumen = _como_dict(latido.get("resumen"))
    ts = _fecha(latido.get("ts"))
    fallas = [f for f in (resumen.get("fallas") or []) if isinstance(f, str)]
    criticas_vistas = [f for f in fallas if f in criticas]
    viejo = ts is None or ahora - ts > timedelta(hours=LATIDO_VIEJO_H)
    if not criticas_vistas and not viejo:
        return None
    if not criticas_vistas:
        desde = ts
    elif all(f in criticas for f in fallas):
        desde = _primera_fecha(resumen.get("fallando_desde")) or _fecha(resumen.get("ok_en"))
    else:
        desde = None
    return {"desde": desde, "consulta": ts}


def _cuando(falla: dict, ahora: datetime) -> str:
    """' desde las 14:00', ' en la última consulta (las 19:48)' o '' si no se sabe."""
    if falla.get("desde"):
        return f" desde {_momento(falla['desde'], ahora)}"
    if falla.get("consulta"):
        return f" en la última consulta ({_momento(falla['consulta'], ahora)})"
    return ""


def _ana_fallo(resumen: dict) -> bool:
    """El latido de la ingesta o del relevo dice que ANA no respondió: una falla 'ana:...' o caudal null
    (en la ingesta, sin la marca 'ana' de que la lee el relevo). Del relevo comunitario no se usa: una
    falla suya es una fecha que no mandaron bastantes teléfonos, no que ANA no responda (_motivo_ana)."""
    return any(isinstance(f, str) and f.startswith("ana:") for f in resumen.get("fallas") or []) \
        or ("caudal" in resumen and resumen["caudal"] is None and "ana" not in resumen)


# El motivo con el relevo de ANA detenido (la falla es de SIFEC): se dice igual en un corte largo.
RELEVO_DETENIDO = "no pudimos leer los datos de ANA"
# El motivo con el relevo comunitario parado (su latido 'ana' viejo) cuando su tarea dice, hace poco, que hoy
# no bastan los teléfonos que mandan el reporte (relevo_comunidad.faltan_telefonos): los teléfonos con la app
# SIFEC dejaron de confirmar los caudales de ANA. No es una falla de ANA ni un worker de SIFEC detenido: no se
# dice "relevo" ni se culpa a nadie, pero cuenta igual que el relevo detenido (RELEVO_PARADO). Parado por
# otra cosa (la tarea no corre, el buzón se llenó, los teléfonos mandan pero no coinciden), la falla es
# nuestra: RELEVO_DETENIDO.
SIN_TELEFONOS = "ningún teléfono con la app SIFEC confirma los caudales de ANA"
# Los motivos de un relevo que dejó de escribir cuando era el que leía ANA (_falta_atrasada, _falta_larga).
RELEVO_PARADO = (RELEVO_DETENIDO, SIN_TELEFONOS)
# Sin motivo conocido (nadie anotó que ANA no respondió): no se culpa a nadie.
SIN_MOTIVO_ANA = "no llegan datos nuevos de ANA"


def _ts_relevo(relevo: dict | None) -> datetime | None:
    """Desde cuándo vale el latido 'ana': su ts o, si es del relevo comunitario, lo último que mandaron
    CONSENSO_MIN redes (al_dia_en; relevo_comunidad.al_dia)."""
    if not relevo:
        return None
    return al_dia_comunidad(_como_dict(relevo.get("resumen")), _fecha(relevo.get("ts")))


def _faltan_telefonos(telefonos: dict | None, ahora: datetime) -> bool:
    """El latido 'ana_comunidad' es reciente y dice que hoy no bastan los teléfonos (faltan_telefonos)."""
    if not telefonos:
        return False
    return faltan_telefonos(_fecha(telefonos.get("ts")), _como_dict(telefonos.get("resumen")), ahora)


def _hoy_vacio(telefonos: dict | None, ahora: datetime) -> bool:
    """El latido 'ana_comunidad' es reciente y dice que el reporte de hoy más reciente vino vacío (hoy_vacio)."""
    if not telefonos:
        return False
    return hoy_vacio_comunidad(_fecha(telefonos.get("ts")), _como_dict(telefonos.get("resumen")), ahora)


def _motivo_ana(ingesta: dict | None, relevo: dict | None, desde: datetime | None, ahora: datetime,
                telefonos: dict | None = None) -> str | None:
    """
    Por qué no llegan datos de ANA (el texto de la fuente que falta). None si ANA respondió (el latido
    'ingesta' de las últimas LATIDO_VIEJO_H horas trae caudal, o el relevo de ANA está fresco con esa
    misma ventana: relevo_ana.fresco) o si no se sabe. 'no pudimos leer los datos de ANA' si el relevo
    dejó de escribir (su latido tiene más de LATIDO_VIEJO_H horas) cuando todavía era el que la leía: su
    último latido no es más de LATIDO_VIEJO_H horas anterior a lo último que llegó de ANA (`desde`); un
    relevo que se dejó de usar hace tiempo no cuenta. Esa falla es de SIFEC (se detuvo su worker en el
    Perú), no de ANA: el texto público no dice "relevo", y la hora que lo sigue es `desde`, la de lo
    último que llegó, no la del último latido del relevo (cuál se detuvo lo dice el latido 'ana', con su
    escritor). Si ese latido es del relevo comunitario (resumen.fuente 'comunidad', relevo_comunidad.py),
    con la misma regla, midiendo desde su al_dia_en (_ts_relevo): 'ningún teléfono con la app SIFEC confirma
    los caudales de ANA' (SIN_TELEFONOS) solo si `telefonos`, el latido 'ana_comunidad', es reciente y dice
    que faltan teléfonos; si no, la falla es nuestra (RELEVO_DETENIDO). Con el relevo comunitario y ese latido
    reciente diciendo que el reporte de hoy más reciente vino vacío (relevo_comunidad.hoy_vacio: de madrugada
    ANA todavía no trae nada de hoy), None: los teléfonos la leen, no se culpa a SIFEC, a los teléfonos ni a ANA.
    'ANA no responde' si la ingesta o el relevo, en una corrida de las últimas LATIDO_VIEJO_H horas, dicen
    que ANA no respondió; nunca con un latido del relevo comunitario de esas horas: si escribió, los
    teléfonos la están leyendo (sus fallas son fechas sin bastantes teléfonos) y no se culpa a nadie. En un
    corte largo el texto no lleva el motivo, salvo el del relevo parado (_falta_larga).
    """
    ventana = timedelta(hours=LATIDO_VIEJO_H)
    r_ing, ts_ing = (_como_dict(ingesta.get("resumen")), _fecha(ingesta.get("ts"))) if ingesta else ({}, None)
    r_rel, ts_rel = (_como_dict(relevo.get("resumen")), _ts_relevo(relevo)) if relevo else ({}, None)
    ingesta_reciente = ts_ing is not None and ahora - ts_ing <= ventana
    relevo_reciente = ts_rel is not None and ahora - ts_rel <= ventana
    comunidad = r_rel.get("fuente") == FUENTE_COMUNIDAD
    if (ingesta_reciente and r_ing.get("caudal") is not None) or relevo_fresco(ts_rel, r_rel, ahora, ventana):
        return None
    if comunidad and _hoy_vacio(telefonos, ahora):
        return None
    if ts_rel is not None and not relevo_reciente and (desde is None or ts_rel >= desde - ventana):
        return SIN_TELEFONOS if comunidad and _faltan_telefonos(telefonos, ahora) else RELEVO_DETENIDO
    if relevo_reciente and comunidad:
        return None
    if (ingesta_reciente and _ana_fallo(r_ing)) or (relevo_reciente and _ana_fallo(r_rel)):
        return "ANA no responde"
    return None


def _llegan_por_telefonos(ingesta: dict | None, relevo: dict | None, ahora: datetime) -> bool:
    """Los caudales de ANA de ahora los confirmaron teléfonos con la app SIFEC: el latido 'ana' es del relevo
    comunitario y está al día (LATIDO_VIEJO_H desde su al_dia_en), y la ingesta no leyó ANA directo en esas
    horas."""
    ventana = timedelta(hours=LATIDO_VIEJO_H)
    if not relevo or _como_dict(relevo.get("resumen")).get("fuente") != FUENTE_COMUNIDAD:
        return False
    ts_rel = _ts_relevo(relevo)
    if ts_rel is None or ahora - ts_rel > ventana:
        return False
    r_ing, ts_ing = (_como_dict(ingesta.get("resumen")), _fecha(ingesta.get("ts"))) if ingesta else ({}, None)
    return not (ts_ing is not None and ahora - ts_ing <= ventana and r_ing.get("caudal") is not None)


def _estado_fuentes(crudo: dict, ahora: datetime) -> dict:
    """
    Lo que vale para todo el país: la lectura de ANA más nueva por departamento (y si ANA está
    entregando lecturas; ana_larga: la más nueva del país, ana_ultima, tiene más de DIARIA_H horas), las
    estaciones de la hidrometría de SENAMHI por departamento (hora y nivel de su lectura), qué listas
    de SENAMHI no se pudieron leer y las estaciones de ANA a las que les llegan otros niveles de alerta
    (ana_umbrales: "Estación (Río)", del latido 'ana_comunidad' reciente; relevo_comunidad.umbrales_por_revisar).
    """
    salida = {"ana_deptos": None, "ana_caida": False, "ana_larga": False, "ana_ultima": None, "ana_desde": None,
              "ana_motivo": SIN_MOTIVO_ANA, "ana_parada": None, "ana_motivo_ingesta": None, "ana_telefonos": False,
              "ana_umbrales": [], "hidro_deptos": {}}
    telefonos = _latido_de(crudo, "ana_comunidad")
    if telefonos:
        salida["ana_umbrales"] = umbrales_por_revisar(_fecha(telefonos.get("ts")), _como_dict(telefonos.get("resumen")),
                                                      ahora)
    filas = crudo.get("ana")
    if filas is not None:
        deptos: dict[str, datetime] = {}
        ultima_pais = captura_pais = None
        for f in filas:
            texto = str(f.get("ultima") or "")
            t = _lectura_ana(texto[:10], texto[11:]) if len(texto) >= 15 else None
            ultima_pais, captura_pais = _mayor(ultima_pais, t), _mayor(captura_pais, _fecha(f.get("captura")))
            d = nombre_departamento(f.get("departamento"))
            if d and t:
                deptos[d] = _mayor(deptos.get(d), t)
        salida["ana_deptos"] = deptos
        salida["ana_caida"] = ultima_pais is None or ahora - ultima_pais > timedelta(hours=FRESCO_H)
        salida["ana_larga"] = ultima_pais is not None and ahora - ultima_pais > timedelta(hours=DIARIA_H)
        salida["ana_ultima"] = ultima_pais
        salida["ana_desde"] = captura_pais or ultima_pais
        ingesta, relevo = _latido_de(crudo, "ingesta"), _latido_de(crudo, "ana")
        motivo = _motivo_ana(ingesta, relevo, salida["ana_desde"], ahora, telefonos)
        if motivo:
            salida["ana_motivo"] = motivo
        # los caudales llegan por los teléfonos: el relevo comunitario está al día y la ingesta no leyó ANA directo
        salida["ana_telefonos"] = _llegan_por_telefonos(ingesta, relevo, ahora)
        if motivo in RELEVO_PARADO:
            # cuándo se detuvo el relevo (su último latido; el comunitario, su al_dia_en) y lo que se diría sin
            # él, por lo que anotó la ingesta: para el departamento que ya no tenía datos cuando se detuvo
            # (_falta_atrasada)
            salida["ana_parada"] = _ts_relevo(relevo)
            salida["ana_motivo_ingesta"] = _motivo_ana(ingesta, None, salida["ana_desde"], ahora) or SIN_MOTIVO_ANA
    for f in crudo.get("hidro") or []:
        d, t = nombre_departamento(f.get("departamento")), _fecha(f.get("fecha_hora"))
        if d and t:
            salida["hidro_deptos"].setdefault(d, []).append(
                {"estacion": f.get("estacion"), "rio": f.get("rio"), "t": t, "nivel": f.get("nivel_alerta")})
    avisos = _latido_de(crudo, "avisos")
    salida["avisos"] = _falla_latido(avisos, FALLAS_AVISOS, ahora)
    # el aviso de 24 h se lee en la misma tarea: si la tarea entera no lee, ya lo dice la falla de avisos
    salida["lluvia24h"] = None if salida["avisos"] else _falla_latido(avisos, FALLAS_24H, ahora)
    salida["hidro"] = _falla_latido(_latido_de(crudo, "rios"), FALLAS_HIDRO, ahora)
    salida["lluvia"] = _falla_latido(_latido_de(crudo, "lluvia_nacional"), FALLAS_LLUVIA, ahora)
    return salida


def _falta(fuente: str, afecta_nivel: bool, texto: str, corto: str) -> dict:
    return {"fuente": fuente, "afecta_nivel": afecta_nivel, "texto": texto, "corto": corto}


def _falta_umbrales(referencias: list[str]) -> dict:
    """
    La falta de las estaciones de ANA del departamento a las que les llegan otros niveles de alerta que los que
    SIFEC conoce (la tarea del relevo comunitario las deja sin dato hasta revisarlas): 'No sabemos cómo está la
    estación Biavo (río Biavo): llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos.' y,
    en corto, 'estación Biavo sin datos'. Cuenta para el nivel: con una estación que no se puede leer no se dice
    que los ríos están normales. No dice que ANA los cambió: SIFEC no lo pudo comprobar. Las mismas palabras de
    la web (lib/salud.js textoUmbrales).
    """
    nombres = []
    for referencia in referencias:
        estacion, rio = _estacion_rio(referencia)
        nombres.append(f"{estacion} (río {rio})" if rio else estacion)
    if len(nombres) == 1:
        que, corto = f"está la estación {nombres[0]}", f"estación {_estacion_rio(referencias[0])[0]} sin datos"
    else:
        que, corto = f"están las estaciones {_unir(nombres)}", f"{len(nombres)} estaciones sin datos"
    return _falta("ana_umbrales", True, f"No sabemos cómo {que}: llegan otros niveles de alerta que los que SIFEC "
                                        "conoce y hay que revisarlos.", corto)


def _falta_larga(depto: str, desde: datetime, ahora: datetime) -> dict:
    """
    La falta de ANA de más de DIARIA_H horas, sin decir de quién es la falla y con una sola fecha (la web
    dice la misma frase): 'No sabemos cómo están los ríos de Cajamarca: los caudales de ANA no llegan a
    SIFEC desde el 19 dic.' y, en corto, 'ríos sin datos de ANA desde el 19 dic'.
    """
    el_dia = f" desde el {_dia_con_anio(desde, ahora)}"
    return _falta("ana", True, f"No sabemos cómo están los ríos de {depto}: los caudales de ANA no llegan a SIFEC{el_dia}.",
                  f"ríos sin datos de ANA{el_dia}")


def _falta_atrasada(fuentes: dict, ultima: datetime, ahora: datetime) -> dict:
    """
    La falta de ANA de un departamento con ANA atrasada en el país (más de FRESCO_H horas) cuya lectura más
    nueva es `ultima`: la fecha es la de esa lectura, con las palabras y la forma de fecha de la web
    (lib/zonaAhora.js titularCorto: 'En Cajamarca: no llegan mediciones de ANA de sus ríos desde el 20 dic.' o,
    si ANA no responde, 'ANA no envía mediciones de sus ríos desde las 03:00'), también cuando es la lectura más
    nueva del país: la tarjeta y "Qué dicen las fuentes hoy" dicen la misma hora (antes, con la del país, el
    titular decía 'ANA no responde desde las 03:40', la hora de la captura, y la web 'desde las 03:00').
    Sin lectura del país (ana_ultima nulo), el motivo y desde cuándo llega lo último de ANA (ana_desde). Con el
    relevo detenido la falla es nuestra y va la hora de lo último que llegó al país (la web: 'SIFEC no
    actualiza los ríos de ANA desde...'), salvo que el departamento ya no tuviera datos DIARIA_H horas antes de
    que se detuviera (ana_parada; yaSinDato de lib/zonaAhora.js): eso no es por el relevo, y va su fecha con lo
    que anotó la ingesta (ana_motivo_ingesta), también en un corte largo. Con el relevo comunitario parado,
    igual, con sus palabras ('ningún teléfono con la app SIFEC confirma los caudales de ANA desde...').
    """
    motivo, desde, pais = fuentes["ana_motivo"], fuentes["ana_desde"], fuentes["ana_ultima"]
    propia = pais is not None and ultima <= pais
    if motivo in RELEVO_PARADO:
        parada = fuentes["ana_parada"]
        propia = parada is not None and parada - ultima > timedelta(hours=DIARIA_H)
        if propia:
            motivo = fuentes["ana_motivo_ingesta"] or SIN_MOTIVO_ANA
    if propia:
        que = "ANA no envía mediciones de sus ríos" if motivo == "ANA no responde" else "no llegan mediciones de ANA de sus ríos"
        cuando = f" {_desde_cuando(ultima, ahora)}"
        return _falta("ana", True, f"No sabemos cómo están los ríos: {que}{cuando}.", f"ríos sin datos de ANA{cuando}")
    cuando = f" desde {_momento(desde, ahora)}" if desde else ""
    return _falta("ana", True, f"No sabemos cómo están los ríos: {motivo}{cuando}.", f"ríos sin datos de ANA{cuando}")


def _con_marca(falta: dict, marcan: list[dict]) -> dict:
    """La falta de ANA con lo que marca la hidrometría de SENAMHI, si marca algo (_marca_senamhi)."""
    if marcan:
        texto, corto = _marca_senamhi(marcan)
        falta.update(texto=f"{falta['texto']} {texto}", corto_senamhi=corto,
                     senamhi=[{"estacion": e["estacion"], "rio": e["rio"], "nivel": e["nivel"]} for e in marcan[:5]])
    return falta


def _marca_senamhi(marcan: list[dict]) -> tuple[str, str]:
    """
    (texto, corto) de las estaciones de la hidrometría de SENAMHI con lectura reciente en amarillo,
    naranja o rojo (la más alta primero): 'SENAMHI marca en rojo su estación Puerto Inca, del río
    Pachitea.' y 'SENAMHI marca en rojo el río Pachitea'. Lo literal de la fuente: no dice crecida.
    """
    peor = marcan[0]
    nombre = _nombre_propio(peor.get("estacion") or "") or "una estación"
    rio = (peor.get("rio") or "").strip()
    texto = f"SENAMHI marca en {peor['nivel']} su estación {nombre}" + (f", del río {rio}" if rio else "")
    otras = marcan[1:]
    if otras:
        colores = [c for c in NIVELES_HIDRO_SENAMHI if any(e["nivel"] == c for e in otras)]
        texto += f" (y {_plural(len(otras), 'estación', 'estaciones')} más en {' o '.join(colores)})"
    corto = f"SENAMHI marca en {peor['nivel']} " + (f"el río {rio}" if rio else f"su estación {nombre}")
    return texto + ".", corto


# ---------------------------------------------------------------------------------------
# Previsión: un día que viene de un aviso que subiría el nivel del departamento
# ---------------------------------------------------------------------------------------
def _prevision(depto: str, crudo: dict, nivel_actual: str, ahora: datetime) -> dict | None:
    """
    Entre las filas de los días que vienen (SQL_PROXIMAS) de este departamento, el día de un aviso cuyo
    nivel (efectivo: la misma regla del contrato) es mayor que el de ahora: el más alto y, a igual nivel,
    el más cercano. None si ninguno sube el nivel. También primera_subida: {dia, nivel, desde} del día más
    cercano que sube el nivel a alerta o emergencia, o None (push.py retiene con él una bajada).
    """
    grupos: dict[tuple[str, date], dict] = {}
    for a in crudo.get("proximas") or []:
        if a.get("zona") != depto or a.get("tipo") != "aviso" or a.get("nivel") not in COLOR_AVISO:
            continue
        desde = _fecha(a.get("desde"))
        if desde is None or desde <= ahora:
            continue
        dia = _peru(desde).date()
        g = grupos.setdefault((a.get("referencia") or "", dia), {
            "referencia": a.get("referencia") or "", "dia": dia, "desde": desde, "oficial": a["nivel"],
            "efectivo": _nivel_efectivo(a), "detalle": a.get("detalle")})
        g["desde"] = min(g["desde"], desde)
        if _orden(a["nivel"]) > _orden(g["oficial"]):
            g["oficial"], g["detalle"] = a["nivel"], a.get("detalle")
        g["efectivo"] = max(g["efectivo"], _nivel_efectivo(a), key=_orden)
    candidatos = [g for g in grupos.values() if _orden(g["efectivo"]) > _orden(nivel_actual)]
    if not candidatos:
        return None
    g = max(candidatos, key=lambda g: (_orden(g["efectivo"]), -g["desde"].timestamp(), _orden(g["oficial"]),
                                       g["referencia"]))
    # El día más cercano que sube el nivel a alerta o emergencia puede no ser el más alto (naranja mañana y
    # rojo pasado mañana): la previsión anuncia el rojo y push.py retiene la bajada con el naranja.
    primera = min((c for c in candidatos if c["efectivo"] in ("alerta", "emergencia")),
                  key=lambda c: (c["desde"], -_orden(c["efectivo"])), default=None)
    dia_texto = f"{DIAS[g['dia'].weekday()]} {g['dia'].day}"
    color, color_max = COLOR_AVISO[g["efectivo"]], COLOR_AVISO[g["oficial"]]
    parcial = _orden(g["oficial"]) > _orden(g["efectivo"])
    if not parcial:
        texto = f"SENAMHI prevé lluvias de nivel {color} el {dia_texto}"
    elif g["efectivo"] == "aviso":
        texto = f"SENAMHI prevé lluvias de nivel {color_max} el {dia_texto} en parte de {depto}"
    else:
        texto = f"SENAMHI prevé lluvias de nivel {color} el {dia_texto} ({color_max} en parte de {depto})"
    detalle = (g["detalle"] or "").strip()
    return {
        "clave": f"{g['referencia']}|{g['dia'].isoformat()}|{g['efectivo']}",
        "referencia": g["referencia"], "dia": g["dia"].isoformat(), "dia_texto": dia_texto,
        "nivel": g["efectivo"], "nivel_oficial": g["oficial"], "color": color, "color_max": color_max,
        "parcial": parcial, "texto": texto, "detalle": _acortar(detalle, 200) if detalle else None,
        "primera_subida": ({"dia": primera["dia"].isoformat(), "nivel": primera["efectivo"],
                            "desde": primera["desde"].isoformat()} if primera else None),
    }


# ---------------------------------------------------------------------------------------
# Insumos de un departamento
# ---------------------------------------------------------------------------------------
def _agrupar(alertas: list[dict], tipo: str, depto: str) -> list[dict]:
    """
    Avisos de SENAMHI (tipo 'aviso' o 'aviso_hidro') de un departamento, uno por referencia: el nivel
    oficial más alto (con su color y su detalle), el efectivo más alto y si el más alto llega solo a una
    parte del departamento (parcial: su nivel oficial es mayor que el que cuenta). Un aviso hidrológico
    lleva el color de su detalle (_color_hidro) y sin_sentido si no dice si el río crece o baja (rios.py
    lo escribe con nivel 'aviso', sea amarillo, naranja o rojo).
    """
    grupos: dict[str, dict] = {}
    filas: dict[str, dict] = {}
    for a in alertas:
        if a.get("tipo") != tipo:
            continue
        ref = a.get("referencia") or ""
        efectivo = _nivel_efectivo(a)
        g = grupos.get(ref)
        if g is None:
            grupos[ref] = {"referencia": ref, "nivel": a["nivel"], "nivel_efectivo": efectivo, "detalle": a.get("detalle")}
            filas[ref] = a
            continue
        if _orden(a["nivel"]) > _orden(g["nivel"]):
            g["nivel"], g["detalle"], filas[ref] = a["nivel"], a.get("detalle"), a
        g["nivel_efectivo"] = max(g["nivel_efectivo"], efectivo, key=_orden)
    salida = []
    for ref in sorted(grupos):
        g = grupos[ref]
        g["color"] = COLOR_AVISO.get(g["nivel"], g["nivel"])
        g["parcial"] = _orden(g["nivel"]) > _orden(g["nivel_efectivo"])
        if tipo == "aviso_hidro":
            g["color"] = _color_hidro(filas[ref])
            g["rio"] = _nombre_rio(filas[ref])
            if SIN_SENTIDO in (filas[ref].get("detalle") or "").lower():
                g["sin_sentido"] = True
            if g["parcial"]:
                g.update(_distancia(depto, filas[ref]))
        salida.append(g)
    return salida


def armar_insumos(depto: str, crudo: dict, ahora: datetime | None = None) -> dict:
    """
    Cifras y niveles de un departamento, listos para redactar. Función pura (sin BD): recibe las
    filas crudas (listas de dict por tabla) y devuelve el dict que se guarda en titular_zona.insumos
    (sin la huella, que se agrega al final). Lo que lleva hora va en 'horas', fuera de la huella.
    """
    ahora = ahora or datetime.now(timezone.utc)
    fuentes = _estado_fuentes(crudo, ahora)
    todas = crudo.get("alertas", [])
    alertas = [a for a in todas if a.get("zona") == depto]
    lluvia = [e for e in crudo.get("lluvia", []) if nombre_departamento(e.get("departamento")) == depto]
    if depto == "Callao":
        # la lluvia medida en Lima a menos de CALLAO_LLUVIA_KM del Callao también es la del Callao
        alertas += [{**a, "cercana": True} for a in todas
                    if a.get("tipo") == "lluvia" and a.get("zona") == "Lima" and _cerca_del_callao(a)]
        lluvia += [{**e, "cercana": True} for e in crudo.get("lluvia", [])
                   if nombre_departamento(e.get("departamento")) == "Lima" and _cerca_del_callao(e)]

    # Ríos de ANA: lecturas que todavía valen (con ANA caída, solo las de las últimas FRESCO_H horas).
    ventana = timedelta(hours=FRESCO_H if fuentes["ana_caida"] else DIARIA_H)
    caudales = [c for c in crudo.get("caudales", []) if nombre_departamento(c.get("departamento")) == depto
                and (t := _lectura_ana(c.get("fecha"), c.get("hora"))) is not None and ahora - t <= ventana]

    # Avisos de SENAMHI (por lluvias e hidrológicos): uno por referencia, con su nivel.
    avisos = _agrupar(alertas, "aviso", depto)
    hidro = _agrupar(alertas, "aviso_hidro", depto)
    rios_crecida = []
    for a in alertas:
        if a["tipo"] != "caudal":
            continue
        r = {"referencia": a["referencia"], "nivel": a["nivel"], "detalle": a.get("detalle"),
             "valor": a.get("valor"), "umbral": a.get("umbral"), "parcial": _nivel_efectivo(a) != a["nivel"],
             **_marca_telefonos(a)}
        if r["parcial"]:
            estacion, rio = _estacion_rio(a["referencia"])
            r.update({"estacion": estacion, "rio": rio, **_distancia(depto, a)})
        rios_crecida.append(r)
    rios_bajos = [{"referencia": a["referencia"], "nivel": a["nivel"], "detalle": a.get("detalle"),
                   "valor": a.get("valor"), "umbral": a.get("umbral"), **_marca_telefonos(a)}
                  for a in alertas if a["tipo"] == "nivel_bajo"]
    sobre_ref: dict[str, dict] = {}
    for a in alertas:
        if a["tipo"] == "lluvia" and a["referencia"] not in sobre_ref:
            sobre_ref[a["referencia"]] = {"estacion": (a["referencia"] or "").split("@")[0], "detalle": a.get("detalle"),
                                          "valor": a.get("valor"), "umbral": a.get("umbral"), "ventana_h": a.get("ventana_h")}
            if a.get("cercana"):
                sobre_ref[a["referencia"]]["cercana"] = True

    # Cobertura: ríos con nivel de alerta de crecida de ANA y estaciones de lluvia con dato de las últimas 3 h.
    # Una estación de vaciante no dice nada de una crecida: va aparte (bajas_medidas) y no cubre el río.
    estados = {c["estacion"]: _estado_crecida(c) for c in caudales}
    con_umbral = [c for c in caudales if c.get("umbral_alerta") is not None and c.get("valor") is not None
                  and not _de_nivel_bajo(c)]
    bajas_medidas = [c for c in caudales if c.get("valor") is not None and _de_nivel_bajo(c)]
    rios = {
        "estaciones": len(caudales),
        "con_nivel_de_alerta": len(con_umbral),
        "pasan_su_nivel": sum(1 for e in estados.values() if e in ("alerta", "emergencia")),
        "cerca_de_su_nivel": sum(1 for e in estados.values() if e == "atento"),
        "muy_bajos": len(rios_bajos),
    }
    con_dato = [e for e in lluvia if e.get("pp_1h") is not None]
    mas = max(con_dato, key=lambda e: e["pp_1h"], default=None)
    lluvia_resumen = {
        "estaciones": len(con_dato),
        "con_lluvia": sum(1 for e in con_dato if e["pp_1h"] > 0),
        "max_mm_hora": round(mas["pp_1h"], 1) if mas else None,
        "estacion_max": mas["nombre"] if mas and mas["pp_1h"] > 0 else None,
        "sobre_referencia": len(sobre_ref),
        # las que pasan su referencia en la lectura (con alerta o sin ella, si alerts.py la tomó por dudosa)
        "pasan_referencia": sum(1 for e in con_dato if _pasa_referencia(e)[0]),
    }
    if any(e.get("cercana") for e in con_dato):
        lluvia_resumen["cercanas"] = True
    contados = ({n for h in hidro if (n := _numero(h["referencia"])) is not None},
                {clave(h["rio"]) for h in hidro if h.get("rio")})

    def mayor_vigilado(lecturas: list[dict]) -> dict | None:
        return max((_rio_vigilado(r, lecturas, ahora, contados) for r in crudo.get("rios", [])
                    if r.get("departamento") == depto), key=lambda r: ORDEN_RIO.index(r["nivel"]), default=None)

    rio_vigilado = mayor_vigilado(caudales)

    # Fuentes que faltan en este departamento.
    faltan = []
    ana_deptos = fuentes["ana_deptos"]
    ultima_ana = ana_deptos.get(depto) if ana_deptos is not None else None
    estaciones_hidro = fuentes["hidro_deptos"].get(depto, [])
    ultima_hidro = max((e["t"] for e in estaciones_hidro), default=None)

    def fresca(t):
        return t is not None and ahora - t <= timedelta(hours=FRESCO_H)

    # La hidrometría de SENAMHI reemplaza a ANA solo si sus lecturas recientes (con nivel) están todas en
    # 'normal': un amarillo, naranja o rojo no es una alerta en ningún lado (hidrometria.py no las crea),
    # así que con él no se puede decir que los ríos están bien; falta ANA igual y se dice lo que marca.
    con_nivel = [e for e in estaciones_hidro if fresca(e["t"]) and e["nivel"] in NIVELES_HIDRO_SENAMHI]
    # la más alta primero y, a igual nivel, por nombre (SQL_HIDRO no ordena: la huella no debe depender del orden)
    marcan = sorted((e for e in con_nivel if e["nivel"] != "normal"),
                    key=lambda e: (-NIVELES_HIDRO_SENAMHI.index(e["nivel"]), e["estacion"] or ""))
    senamhi_sin_marca = bool(con_nivel) and not marcan
    if ultima_ana is not None and not fresca(ultima_ana) and not senamhi_sin_marca:
        falta = None
        if fuentes["ana_larga"] and fuentes["ana_motivo"] not in RELEVO_PARADO:
            # corte largo: la fecha es la de la lectura más nueva del país, la misma en todos los departamentos
            falta = _falta_larga(depto, fuentes["ana_ultima"], ahora)
        elif fuentes["ana_caida"]:
            # desde lo último que llegó al país o, si sus estaciones ya no publicaban antes, desde su última lectura
            falta = _falta_atrasada(fuentes, ultima_ana, ahora)
        elif ahora - ultima_ana > timedelta(hours=DIARIA_H):
            # ANA llega al resto del país pero no de sus estaciones de aquí: la fecha es la de su última lectura
            falta = _falta_larga(depto, ultima_ana, ahora)
        if falta:
            faltan.append(_con_marca(falta, marcan))
    # Si ANA solo midió estaciones de vaciante (Enapu en Loreto), no se puede decir que los ríos estén
    # normales (la web: zonaAhora.js riosZona "solo_bajas"; la app: Semaforo.kt RiosZona.SOLO_BAJAS). La
    # hidrometría de SENAMHI toda en normal hace sus veces, como arriba.
    # Las estaciones de aquí a las que les llegan otros niveles de alerta: sin dato hasta revisarlas (su
    # departamento sale de su fila en caudal_actual, que esa tarea dejó sin dato)
    del_depto = {f"{c.get('estacion')} ({c.get('rio')})" for c in crudo.get("caudales", [])
                 if nombre_departamento(c.get("departamento")) == depto}
    por_revisar = sorted(r for r in fuentes["ana_umbrales"] if r in del_depto)
    if por_revisar:
        faltan.append(_falta_umbrales(por_revisar))
    if bajas_medidas and not con_umbral and not senamhi_sin_marca and not any(f["fuente"] == "ana" for f in faltan):
        faltan.append(_con_marca(_falta("ana", True, "No sabemos cómo están los ríos: las estaciones de ANA medidas en "
                                                     f"{depto} solo tienen nivel de alerta por río bajo.",
                                        "ANA solo midió estaciones de río bajo"), marcan))
    if fuentes["avisos"]:
        cuando = _cuando(fuentes["avisos"], ahora)
        faltan.append(_falta("avisos", True, f"No pudimos leer los avisos de SENAMHI{cuando}.",
                             f"avisos de SENAMHI sin leer{cuando}"))
    con_rios = ultima_ana is not None or bool(con_umbral) or ultima_hidro is not None or rio_vigilado is not None
    if fuentes["hidro"] and con_rios:
        cuando = _cuando(fuentes["hidro"], ahora)
        faltan.append(_falta("hidro", True, f"No pudimos leer los avisos hidrológicos de SENAMHI{cuando}.",
                             f"avisos hidrológicos de SENAMHI sin leer{cuando}"))
    if fuentes["lluvia24h"]:
        cuando = _cuando(fuentes["lluvia24h"], ahora)
        faltan.append(_falta("lluvia24h", False, f"No pudimos leer el aviso de lluvia de 24 horas de SENAMHI{cuando}.",
                             f"aviso de 24 h de SENAMHI sin leer{cuando}"))
    if fuentes["lluvia"]:
        cuando = _cuando(fuentes["lluvia"], ahora)
        faltan.append(_falta("lluvia", False, f"No pudimos leer la lluvia de las estaciones de SENAMHI{cuando}.",
                             f"lluvia de SENAMHI sin leer{cuando}"))

    # Nivel: el más alto entre las alertas (contrato de niveles) y el río vigilado; 'normal' solo si
    # todas las fuentes de las que depende el departamento respondieron y hay algo que revisar.
    sin_cobertura = not con_rios and not lluvia_resumen["estaciones"]

    def nivel_con(suyas: list[dict], rio: dict | None) -> str:
        return max(nivel_de_alertas(suyas), DE_RIO[rio["nivel"]] if rio else "normal", key=_orden)

    nivel = nivel_con(alertas, rio_vigilado)
    # el nivel sin los ríos que por ahora solo dice un teléfono: hasta ahí llega la notificación (push.py)
    de_uno = {a["referencia"] for a in alertas if _de_un_telefono(a)}
    confirmado = nivel_con([a for a in alertas if not _de_un_telefono(a)], mayor_vigilado(
        [c for c in caudales if f"{c.get('estacion')} ({c.get('rio')})" not in de_uno])) if de_uno else nivel
    if nivel == "normal" and (sin_cobertura or any(f["afecta_nivel"] for f in faltan)):
        nivel = "sin_dato"

    def ultima(filas, campo):
        fechas = [f for f in (_fecha(x.get(campo)) for x in filas) if f]
        return _hora_peru(max(fechas)) if fechas else None

    # la última lectura real de caudal_actual (fecha y hora de ANA, ya en hora de Perú)
    ultimo_caudal = max((c for c in caudales if c.get("fecha") and c.get("hora")),
                        key=lambda c: (str(c["fecha"]), c["hora"]), default=None)
    horas = {
        "alertas": ultima(alertas, "ts"),
        "caudal": f"{_dia(ultimo_caudal['fecha'])} {ultimo_caudal['hora']}" if ultimo_caudal else None,
        "lluvia": ultima(lluvia, "medido_en"),
        "avisos_leidos": ultima(crudo.get("avisos", []), "ts_captura"),
        "revisado": _hora_peru(ahora),
    }
    if horas["caudal"] and fuentes["ana_telefonos"]:
        # los caudales los confirmaron teléfonos con la app SIFEC (la línea de fuentes y la notificación lo dicen);
        # va en 'horas', fuera de la huella: no hace redactar de nuevo
        horas["caudal_telefonos"] = True
    return {
        "departamento": depto,
        "plantillas": VERSION_PLANTILLAS,
        "nivel": nivel,
        "etiqueta": etiqueta(nivel, alertas),
        "alertas_oficiales": len(avisos) + len(hidro) + len(rios_crecida) + len(rios_bajos),
        "avisos_senamhi": avisos,
        "avisos_hidro": hidro,
        "rios_crecida": rios_crecida,
        "rios_bajos": rios_bajos,
        "lluvia_sobre_referencia": list(sobre_ref.values()),
        "rios": rios,
        "lluvia": lluvia_resumen,
        "sin_cobertura": sin_cobertura,
        "faltan": faltan,
        "prevision": _prevision(depto, crudo, nivel, ahora),
        "rio_vigilado": rio_vigilado,
        "enfen": _enfen(crudo.get("enfen"), ahora),
        "horas": horas,
        # solo si es otro que el nivel: la huella de los demás no cambia
        **({"nivel_confirmado": confirmado} if confirmado != nivel and de_uno else {}),
    }


def etiqueta(nivel: str, alertas: list[dict]) -> str:
    """
    Rótulo del nivel, como etiqueta (lib/nivel.js): 'Aviso naranja', 'Aviso rojo en parte' (el color
    oficial, si llega solo a una parte), 'Atentos a la lluvia', 'Río muy bajo' (si el nivel sale solo de
    ríos en vaciante) o el del semáforo.
    """
    nombres = {"normal": "Normal", "aviso": "Aviso", "alerta": "Alerta", "emergencia": "Emergencia", "sin_dato": "Sin datos"}
    de_ese = [a for a in alertas if _nivel_efectivo(a) == nivel]
    if not de_ese:
        return nombres[nivel]
    if all(a["tipo"] == "nivel_bajo" for a in de_ese):
        return "Río muy bajo" if len(de_ese) == 1 else "Ríos muy bajos"
    if any(a["tipo"] not in ("aviso", "lluvia") for a in de_ese):
        return nombres[nivel]
    oficiales = [a["nivel"] for a in de_ese if a["tipo"] == "aviso"]
    if oficiales:
        peor = max(oficiales, key=_orden)
        return f"Aviso {COLOR_AVISO.get(peor, peor)}" + (" en parte" if _orden(peor) > _orden(nivel) else "")
    return "Atentos a la lluvia"


# Lo que NO entra en la huella: las horas de las fuentes (cambian en cada corrida sin que cambie
# nada de fondo) y lo que la propia tarea anota (la huella y el motivo de un descarte del modelo).
FUERA_DE_HUELLA = ("horas", "huella", "llm_descartado")


def huella(insumos: dict) -> str:
    """Hash de los insumos sin las horas: si no cambia, no se vuelve a redactar (ni se llama al modelo)."""
    estables = {k: v for k, v in insumos.items() if k not in FUERA_DE_HUELLA}
    return hashlib.sha256(json.dumps(estables, sort_keys=True, ensure_ascii=False, default=str).encode()).hexdigest()[:16]


# ---------------------------------------------------------------------------------------
# Respaldo determinista (origen 'reglas'): las mismas frases que el frontend
# ---------------------------------------------------------------------------------------
def _texto_avisos(avisos: list[dict], d: str) -> str:
    """'aviso naranja de SENAMHI por lluvias', 'aviso rojo de SENAMHI por lluvias en parte de Arequipa'..."""
    if len(avisos) == 1:
        a = avisos[0]
        if not a.get("parcial"):
            return f"aviso {a['color']} de SENAMHI por lluvias"
        if a["nivel_efectivo"] == "aviso":
            return f"aviso {a['color']} de SENAMHI por lluvias en parte de {d}"
        return f"aviso {COLOR_AVISO[a['nivel_efectivo']]} de SENAMHI por lluvias ({a['color']} en parte de {d})"
    peor = max((a["nivel"] for a in avisos), key=_orden)
    en_parte = all(a.get("parcial") for a in avisos if a["nivel"] == peor)
    return (f"{len(avisos)} avisos de SENAMHI por lluvias (el más alto, {COLOR_AVISO.get(peor, peor)}"
            + (f", en parte de {d})" if en_parte else ")"))


COLORES = ("amarillo", "naranja", "rojo")


def _texto_hidro(hidro: list[dict], d: str, corto: bool = False) -> str:
    """
    'aviso hidrológico naranja de SENAMHI por el río Pachitea' (y 'a 120 km de Pucallpa' si queda lejos, o
    'que no dice si el río crece o baja' si SENAMHI no lo dice: entonces cuenta como aviso).
    """
    sin_sentido = SIN_SENTIDO_CORTO if corto else f", {SENAL_SIN_SENTIDO}"
    if len(hidro) == 1:
        h = hidro[0]
        texto = f"aviso hidrológico {h['color']} de SENAMHI" + (f" por el río {h['rio']}" if h.get("rio") else "")
        if h.get("sin_sentido"):
            texto += sin_sentido
        return texto + (f", {_lejos(h, d)}" if h.get("parcial") else "")
    peor = max((h["color"] for h in hidro), key=lambda c: COLORES.index(c) if c in COLORES else -1)
    de_ese = [h for h in hidro if h["color"] == peor]
    if all(h.get("parcial") for h in de_ese):
        nota = f", en parte de {d}"
    elif all(h.get("sin_sentido") for h in de_ese):
        nota = ", sin decir si el río crece o baja"
    else:
        nota = ""
    return f"{len(hidro)} avisos hidrológicos de SENAMHI (el más alto, {peor}{nota})"


def _texto_rio_parcial(r: dict, d: str, corto: bool = False) -> str:
    """
    'río Ucayali en alerta según ANA en Requena, a 412 km de Pucallpa' (corto: sin la estación). Si la lectura
    la mandaron teléfonos con la app SIFEC, la fuente va al final ('río Ucayali en alerta en Requena, a 412 km
    de Pucallpa, según lo que teléfonos con la app SIFEC leyeron de ANA'): delante de la estación se leería que
    los teléfonos estaban ahí.
    """
    rio = f"río {r['rio']}" if r.get("rio") else "un río"
    donde = "" if corto else f" en {r.get('estacion') or r['referencia']}"
    if r.get("telefonos"):
        return f"{rio} en {r['nivel']}{donde}, {_lejos(r, d)}, {_segun([r], corto)}"
    return f"{rio} en {r['nivel']} {SEGUN_ANA}{donde}, {_lejos(r, d)}"


def _textos_rios(i: dict, corto: bool = False) -> list[tuple[str, str]]:
    """
    [(nivel efectivo, frase)] de los ríos de ANA en alerta o emergencia, con quién leyó la lectura (_segun: los
    lejanos que mandaron teléfonos, con la fuente al final, como _texto_rio_parcial).
    """
    d = i["departamento"]
    partes = []
    for nivel in ("emergencia", "alerta"):
        enteros = [r for r in i["rios_crecida"] if r["nivel"] == nivel and not r.get("parcial")]
        if enteros:
            partes.append((nivel, f"{_plural(len(enteros), 'río', 'ríos')} en {nivel} {_segun(enteros, corto)}"))
        lejos = [r for r in i["rios_crecida"] if r["nivel"] == nivel and r.get("parcial")]
        if len(lejos) == 1:
            partes.append(("aviso", _texto_rio_parcial(lejos[0], d, corto)))
        elif lejos:
            segun = _segun(lejos, corto)
            partes.append(("aviso", f"{len(lejos)} ríos en {nivel} {SEGUN_ANA} en otras partes de {d}" if segun == SEGUN_ANA
                           else f"{len(lejos)} ríos en {nivel} en otras partes de {d}, {segun}"))
    return partes


def _texto_lluvia(i: dict, corto: bool = False) -> str | None:
    k = len(i["lluvia_sobre_referencia"])
    if not k:
        return None
    que = "lluvia sobre la referencia de SENAMHI" if corto else "lluvia por encima de la referencia de SENAMHI"
    cerca = " cerca del Callao" if any(e.get("cercana") for e in i["lluvia_sobre_referencia"]) else ""
    return f"{que} en {_plural(k, 'estación', 'estaciones')}{cerca}"


def _describir(i: dict) -> str:
    """Como describir (lib/nivel.js): 'aviso amarillo de SENAMHI por lluvias, 1 río en emergencia y ...'."""
    d = i["departamento"]
    partes = []
    if i["avisos_senamhi"]:
        partes.append(_texto_avisos(i["avisos_senamhi"], d))
    if i.get("avisos_hidro"):
        partes.append(_texto_hidro(i["avisos_hidro"], d))
    partes += [frase for _, frase in _textos_rios(i)]
    if i["rios_bajos"]:
        partes.append(f"{_plural(len(i['rios_bajos']), 'río muy bajo', 'ríos muy bajos')} {_segun(i['rios_bajos'])}")
    lluvia = _texto_lluvia(i)
    if lluvia:
        partes.append(lluvia)
    if len(partes) > 1:
        return ", ".join(partes[:-1]) + " y " + partes[-1]
    return partes[0] if partes else ""


def _hay_alertas(i: dict) -> bool:
    return bool(i["alertas_oficiales"] or i["lluvia_sobre_referencia"])


def _solo_rio(i: dict) -> bool:
    """El nivel sale solo del río vigilado (no hay alertas): la frase principal es la del río."""
    rio = i.get("rio_vigilado")
    return (not _hay_alertas(i) and i["nivel"] in ("aviso", "alerta", "emergencia")
            and bool(rio) and rio["nivel"] != "sin_senales")


def _manda_rio(i: dict) -> bool:
    """
    Hay alertas, pero el nivel sale del río vigilado (cuenta más que todas ellas): su frase va justo
    después de la principal en el titular y entra en el corto, que es el cuerpo del push.
    """
    rio = i.get("rio_vigilado")
    if not rio or rio["nivel"] == "sin_senales" or not _hay_alertas(i):
        return False
    partes = _partes_alertas(i)
    return bool(partes) and _orden(DE_RIO[rio["nivel"]]) > max(_orden(n) for n, _ in partes)


def _rio_corto(rio: dict) -> str:
    """
    'Río Mashcón tiene aviso hidrológico rojo de SENAMHI' (la señal más alta, sin el paréntesis ni la cifra).
    Si es un aviso hidrológico que no dice si el río crece o baja, lo conserva como el corto de _texto_hidro:
    'Río Mashcón tiene aviso hidrológico naranja de SENAMHI (no dice si crece o baja)'; sin eso se leería
    como un aviso de crecida. Una lectura que mandaron teléfonos va con SEGUN_TELEFONOS_CORTO.
    """
    senal = rio["senales"][0]
    corta = re.split(r"\s*[:(;]", senal)[0].replace(SEGUN_TELEFONOS, SEGUN_TELEFONOS_CORTO)
    if senal.endswith(SENAL_SIN_SENTIDO):
        corta += SIN_SENTIDO_CORTO
    return f"{rio['nombre']} {corta}"


def _faltan(i: dict, afecta_nivel: bool) -> list[dict]:
    return [f for f in i.get("faltan") or [] if bool(f.get("afecta_nivel")) == afecta_nivel]


def _revisado(i: dict) -> list[str]:
    """
    Lo que se revisó sin encontrar nada ('su río con nivel de alerta de ANA no lo pasa', ...). Si una
    lectura pasa su nivel o su referencia sin alerta vigente, no se dice que nada lo pasa.
    """
    r, l = i["rios"], i["lluvia"]
    viejos = {f["fuente"] for f in _faltan(i, True)}
    partes = []
    if r["con_nivel_de_alerta"] and "ana" not in viejos and not r["pasan_su_nivel"]:
        partes.append("su río con nivel de alerta de ANA no lo pasa" if r["con_nivel_de_alerta"] == 1
                      else f"ninguno de sus {r['con_nivel_de_alerta']} ríos con nivel de alerta de ANA lo pasa")
    if l["estaciones"] and not l.get("pasan_referencia"):
        if l.get("cercanas"):
            partes.append("la estación de lluvia cercana con dato reciente no pasa la referencia de SENAMHI"
                          if l["estaciones"] == 1 else f"ninguna de las {l['estaciones']} estaciones de lluvia cercanas "
                                                       "con dato reciente pasa la referencia de SENAMHI")
        else:
            partes.append("su estación de lluvia con dato reciente no pasa la referencia de SENAMHI" if l["estaciones"] == 1
                          else f"ninguna de sus {l['estaciones']} estaciones de lluvia con dato reciente pasa la "
                               "referencia de SENAMHI")
    return partes


SIN_COBERTURA = ("SIFEC no tiene aquí ríos con nivel de alerta de ANA ni estaciones de SENAMHI con lluvia reciente "
                 "que pueda revisar.")


def _frase_principal(i: dict, breve: bool = False) -> str:
    """
    Lo vigente (alertas o, si el nivel sale solo de él, el río vigilado). Sin alertas: lo que se revisó
    (salvo `breve`) y, si falta una fuente, qué falta y desde cuándo (en 'sin_dato' eso es lo principal).
    """
    d = i["departamento"]
    if _hay_alertas(i):
        return f"{d}: {_describir(i)}."
    if _solo_rio(i):
        rio = i["rio_vigilado"]
        return f"{d}: {rio['nombre']} {rio['senales'][0]}."
    notas = [f["texto"] for f in _faltan(i, True)]
    avisos_al_dia = "avisos" not in {f["fuente"] for f in _faltan(i, True)}
    partes = [] if breve else _revisado(i)
    ahora_txt = " vigentes ahora" if i.get("prevision") else ""
    if avisos_al_dia and partes:
        primera = f"{d}: sin avisos de SENAMHI{ahora_txt}; {', y '.join(partes)}."
    elif avisos_al_dia:
        primera = f"{d}: sin avisos de SENAMHI vigentes{' ahora' if ahora_txt else ''}."
    elif partes:
        primera = f"{d}: {', y '.join(partes)}."
    else:
        primera = None
    frases = ([primera] if primera else []) + notas + ([SIN_COBERTURA] if i.get("sin_cobertura") else [])
    if primera is None:
        # la primera nota lleva 'Cajamarca: ' delante; la de ANA de un corte largo ya nombra el departamento
        # (_falta_larga): va primero la que sigue, para no decirlo dos veces
        k = next((k for k, f in enumerate(frases) if not f.startswith(f"No sabemos cómo están los ríos de {d}:")), 0)
        frases.insert(0, frases.pop(k))
        frases[0] = f"{d}: {_minuscula_inicial(frases[0])}"
    return " ".join(frases)


def _notas_aparte(i: dict) -> list[str]:
    """Las fuentes que faltan, cuando no van ya en la frase principal (hay alertas o manda el río)."""
    if _hay_alertas(i) or _solo_rio(i):
        return [f["texto"] for f in _faltan(i, True)]
    return []


def _frase_prevision(i: dict) -> str | None:
    p = i.get("prevision")
    return f"{p['texto']}." if p else None


def _frase_rio(i: dict) -> str | None:
    rio = i.get("rio_vigilado")
    if not rio or rio["nivel"] == "sin_senales" or _solo_rio(i):
        return None
    return f"{rio['nombre']}: {rio['senales'][0]}."


def _frase_cerca(i: dict) -> str | None:
    k = i["rios"]["cerca_de_su_nivel"]
    if not k or i["rios_crecida"]:
        return None
    return f"{_plural(k, 'río está cerca', 'ríos están cerca')} de su nivel de alerta de ANA (criterio de SIFEC)."


def _frase_lluvia(i: dict) -> str | None:
    l = i["lluvia"]
    if not l["estaciones"]:
        return None
    cercanas = l.get("cercanas")
    if l["estaciones"] == 1:
        donde = "la estación de SENAMHI cercana con dato" if cercanas else "su estación de SENAMHI con dato"
        if not l["con_lluvia"]:
            return f"En la última hora no llovió en {donde}."
        return f"En la última hora llovió {_num(l['max_mm_hora'])} mm en {l['estacion_max']}, {donde}."
    sus, de_ellas = ("las", " cercanas") if cercanas else ("sus", "")
    if not l["con_lluvia"]:
        return f"En la última hora no llovió en ninguna de {sus} {l['estaciones']} estaciones de SENAMHI{de_ellas} con dato."
    return (f"En la última hora llovió en {l['con_lluvia']} de {sus} {l['estaciones']} estaciones de SENAMHI{de_ellas} "
            f"(lo más: {_num(l['max_mm_hora'])} mm en {l['estacion_max']}).")


def _frase_enfen(i: dict) -> str:
    e = i.get("enfen")
    if not e:
        return "ENFEN: sin comunicado leído."
    fecha = f" del {e['fecha_legible']}" if e["atrasado"] and e.get("fecha_legible") else ""
    if e["corto"] == "sin alerta":
        return f"ENFEN: sin alerta de El Niño ni La Niña (comunicado{fecha})."
    return f"{e['quien']}: {e['corto']} según el ENFEN (comunicado{fecha})."


def _frase_fuentes(i: dict) -> str:
    h = i["horas"]
    partes = []
    if h.get("avisos_leidos") or h.get("alertas"):
        partes.append(f"avisos de SENAMHI leídos el {h.get('avisos_leidos') or h.get('alertas')}")
    if h.get("caudal"):
        telefonos = " (llegan desde teléfonos con la app SIFEC)" if h.get("caudal_telefonos") else ""
        partes.append(f"caudales de ANA del {h['caudal']}{telefonos}")
    if h.get("lluvia"):
        partes.append(f"lluvia de SENAMHI hasta las {h['lluvia'].split(' ')[-1]} del {h['lluvia'].split(' ')[0]} {h['lluvia'].split(' ')[1]}")
    e = i.get("enfen")
    if e:
        partes.append(f"comunicado ENFEN {e['comunicado']} del {e['fecha_legible']}")
    return "Fuentes (hora de Perú): " + "; ".join(partes) + "." if partes else "Fuentes: sin datos recientes."


def _acortar(texto: str, maximo: int = MAX_CARACTERES) -> str:
    if len(texto) <= maximo:
        return texto
    corte = texto[: maximo - 1].rsplit(" ", 1)[0]
    return corte.rstrip(" ,;:") + "…"


def titular_reglas(i: dict) -> tuple[str, str]:
    """
    (titular, detalle) deterministas. El titular junta la frase principal, la fuente que falta (si no va
    ya en la principal), lo que prevé SENAMHI, el río vigilado si tiene señales y El Niño en corto; si no
    cabe en 240 caracteres se quitan frases desde el final (la principal nunca). La fuente que falta y la
    previsión se quitan al último: antes, sin alertas, la principal deja lo revisado sin novedad para el
    detalle. Si el nivel sale del río vigilado (_manda_rio), su frase va justo después de la principal y
    también se queda. El detalle lleva todo, más la lluvia medida, los avisos sobre las fuentes que no
    cambian el nivel y las fuentes con su hora.
    """
    principal = _frase_principal(i)
    notas = _notas_aparte(i)
    prevision = _frase_prevision(i)
    rio = _frase_rio(i)
    manda = _manda_rio(i)
    fijas = [*([rio] if manda and rio else []), *notas, *([prevision] if prevision else [])]
    opcionales = [f for f in ((None if manda else rio), _frase_cerca(i), _frase_enfen(i)) if f]

    def armar(primera: str) -> list[str]:
        frases = [primera, *fijas, *opcionales]
        while len(" ".join(frases)) > MAX_CARACTERES and len(frases) > 1 + len(fijas):
            frases.pop()
        return frases

    frases = armar(principal)
    if len(" ".join(frases)) > MAX_CARACTERES:
        frases = armar(_frase_principal(i, breve=True))
    while len(" ".join(frases)) > MAX_CARACTERES and len(frases) > 1:
        frases.pop()
    titular = _acortar(" ".join(frases))
    informativas = [f["texto"] for f in _faltan(i, False)]
    antes, despues = (rio, None) if manda else (None, rio)
    detalle = " ".join(f for f in (principal, antes, *notas, prevision, despues, _frase_cerca(i),
                                   _frase_lluvia(i), *informativas, _frase_enfen(i), _frase_fuentes(i)) if f)
    return titular, detalle


def _unir(partes: list[str]) -> str:
    return ", ".join(partes[:-1]) + " y " + partes[-1] if len(partes) > 1 else partes[0]


def _partes_alertas(i: dict) -> list[tuple[str, str]]:
    """[(nivel efectivo, frase)] de las alertas vigentes, en las palabras más cortas que no pierden la fuente."""
    d = i["departamento"]
    partes: list[tuple[str, str]] = []
    avisos = i["avisos_senamhi"]
    if avisos:
        partes.append((max((a.get("nivel_efectivo", a["nivel"]) for a in avisos), key=_orden), _texto_avisos(avisos, d)))
    hidro = i.get("avisos_hidro") or []
    if hidro:
        partes.append((max((h.get("nivel_efectivo", h["nivel"]) for h in hidro), key=_orden),
                       _texto_hidro(hidro, d, corto=True)))
    partes += _textos_rios(i, corto=True)
    if i["rios_bajos"]:
        partes.append(("aviso", f"{_plural(len(i['rios_bajos']), 'río muy bajo', 'ríos muy bajos')} "
                                f"{_segun(i['rios_bajos'], corto=True)}"))
    lluvia = _texto_lluvia(i, corto=True)
    if lluvia:
        partes.append(("aviso", lluvia))
    return partes


def _partes_cortas(i: dict) -> list[tuple[str, str]]:
    """
    [(nivel, frase)] de lo vigente, de mayor a menor nivel: las alertas y, si el nivel sale de él
    (_manda_rio), el río vigilado, que así va primero.
    """
    partes = _partes_alertas(i)
    if _manda_rio(i):
        partes.append((DE_RIO[i["rio_vigilado"]["nivel"]], _rio_corto(i["rio_vigilado"])))
    return sorted(partes, key=lambda p: -_orden(p[0]))


def _caber(d: str, actuales: list[str], extras: list[str], maximo: int = MAX_CORTO) -> str:
    """
    'Cajamarca: <lo vigente>; <extra>; <extra>.' en `maximo` caracteres: primero se sueltan las partes de
    menor nivel de lo vigente (deja al menos una) y después los extras desde el final.
    """
    act, ext = list(actuales), list(extras)

    def armar() -> str:
        piezas = ([_unir(act)] if act else []) + ext
        return f"{d}: {'; '.join(piezas)}."

    while len(armar()) > maximo and len(act) > 1:
        act.pop()
    while len(armar()) > maximo and ext and (act or len(ext) > 1):
        ext.pop()
    return _acortar(armar(), maximo)


def titular_corto(i: dict) -> str:
    """
    La frase principal en MAX_CORTO caracteres como mucho, siempre por reglas (el modelo no la
    redacta): qué hay vigente y de quién, qué fuente falta y lo que prevé SENAMHI, sin El Niño, sin el
    río vigilado (salvo que el nivel salga de él) ni las fuentes. Con alertas, lo más grave primero; si
    no cabe todo, se quitan las partes de menor nivel desde el final y después las notas (el semáforo y
    el contador de la tarjeta no dependen de este texto). Sin alertas dice qué se revisó; sin nada que
    revisar o con una fuente caída lo dice (nunca "normal" por lo no medido). Lo que marca la hidrometría
    de SENAMHI cuando falta ANA va justo después de esa nota.
    """
    d = i["departamento"]
    notas = [x for f in _faltan(i, True) for x in (f["corto"], f.get("corto_senamhi")) if x]
    prevision = (i.get("prevision") or {}).get("texto")
    extras = [*notas, *([prevision] if prevision else [])]
    partes = [frase for _, frase in _partes_cortas(i)]
    if partes:
        return _caber(d, partes, extras)
    if _solo_rio(i):
        return _caber(d, [_rio_corto(i["rio_vigilado"])], extras)
    if notas:
        avisos_al_dia = "avisos" not in {f["fuente"] for f in _faltan(i, True)}
        conocido = [f"sin avisos de SENAMHI vigentes{' ahora' if prevision else ''}"] if avisos_al_dia else []
        return _caber(d, [], [*notas, *conocido, *([prevision] if prevision else [])])
    if prevision:
        for texto in (f"{d}: sin avisos de SENAMHI vigentes ahora; {prevision}.", f"{d}: {prevision}."):
            if len(texto) <= MAX_CORTO:
                return texto
        return _acortar(f"{d}: {prevision}.", MAX_CORTO)
    if i["nivel"] == "sin_dato":
        return _acortar(f"{d}: sin avisos de SENAMHI; SIFEC no tiene aquí ríos ni estaciones de lluvia que pueda revisar.",
                        MAX_CORTO)
    # lo revisado sin novedad (como _revisado: si una lectura pasa sin alerta vigente, no se dice que no pasa)
    r = 0 if i["rios"]["pasan_su_nivel"] else i["rios"]["con_nivel_de_alerta"]
    l = 0 if i["lluvia"].get("pasan_referencia") else i["lluvia"]["estaciones"]
    cercanas = i["lluvia"].get("cercanas")
    if r and l:
        que = f"{_plural(r, 'río', 'ríos')} de ANA y {_plural(l, 'estación', 'estaciones')} de lluvia sin pasar su nivel"
    elif r:
        que = "su río de ANA no pasa su nivel de alerta" if r == 1 else f"ninguno de sus {r} ríos de ANA pasa su nivel de alerta"
    elif l and cercanas:
        que = ("la estación de lluvia cercana no pasa la referencia de SENAMHI" if l == 1
               else f"ninguna de las {l} estaciones de lluvia cercanas pasa la referencia de SENAMHI")
    elif l:
        que = ("su estación de lluvia no pasa la referencia de SENAMHI" if l == 1
               else f"ninguna de sus {l} estaciones de lluvia pasa la referencia de SENAMHI")
    else:
        return f"{d}: sin avisos de SENAMHI vigentes."
    return _acortar(f"{d}: sin avisos de SENAMHI; {que}.", MAX_CORTO)


# ---------------------------------------------------------------------------------------
# Redacción con el modelo: prompt con las cifras fijadas y validación de la salida
# ---------------------------------------------------------------------------------------
SISTEMA = (
    "Eres el redactor de SIFEC, un servicio público del Perú que resume el estado hidrometeorológico de cada "
    "departamento para personas sin formación técnica. Escribe UN solo titular en español del Perú, en lenguaje "
    "claro y directo, de 240 caracteres como máximo, en un solo párrafo, sin emojis, sin enlaces, sin comillas, "
    "sin listas ni saltos de línea. Usa SOLO los hechos que recibes: no calcules, no agregues cifras, lugares, "
    "causas, pronósticos ni consecuencias que no estén en los hechos; cada número que escribas tiene que aparecer "
    "tal cual en los hechos (escribe los decimales con coma). No digas que hay peligro, emergencia, desborde o "
    "inundación si los hechos no lo dicen. Si los hechos dicen que no hay datos o que falta una fuente, dilo con "
    "su hora y no digas que todo está normal ni tranquilo. Si un aviso llega solo a una parte del departamento, "
    "dilo. Empieza con el nombre del departamento seguido de dos puntos y nombra la fuente de cada hecho "
    "(SENAMHI, ANA, ENFEN). Si un hecho dice que el dato de ANA lo leyeron teléfonos con la app SIFEC, dilo así "
    "y no escribas según ANA a secas. Responde solo con el titular, nada más."
)


def hechos(i: dict) -> str:
    """Los insumos como líneas en español: es lo único que el modelo puede poner en palabras."""
    d = i["departamento"]
    lineas = [f"Departamento: {d}",
              f"Nivel general calculado por SIFEC: {i['nivel']} (rótulo: {i['etiqueta']})",
              f"Alertas y avisos oficiales vigentes: {i['alertas_oficiales']}"]
    for a in i["avisos_senamhi"]:
        parte = (f", llega solo a una parte de {d} (en el departamento cuenta como {a['nivel_efectivo']})"
                 if a.get("parcial") else "")
        lineas.append(f"Aviso de SENAMHI ({a['referencia']}), color {a['color']}{parte}: {a['detalle']}")
    for h in i.get("avisos_hidro") or []:
        rio = f" por el río {h['rio']}" if h.get("rio") else ""
        if h.get("sin_sentido"):
            parte = ", no dice si el río crece o baja: en el departamento cuenta como aviso"
        elif h.get("parcial"):
            parte = f", lejos de la ciudad de referencia ({_lejos(h, d)}): cuenta como aviso"
        else:
            parte = ""
        lineas.append(f"Aviso hidrológico de SENAMHI ({h['referencia']}), color {h['color']}{rio}{parte}: {h['detalle']}")
    for r in i["rios_crecida"]:
        parte = f", lejos de la ciudad de referencia ({_lejos(r, d)}): cuenta como aviso" if r.get("parcial") else ""
        lineas.append(f"Río que pasó su nivel de {r['nivel']} {_segun([r])} ({r['referencia']}){parte}: {r['detalle']}")
    for r in i["rios_bajos"]:
        # sin la palabra del nivel de ANA (alerta/emergencia): un río muy bajo no es una emergencia de crecida
        lineas.append(f"Río muy bajo (vaciante) {_segun([r])} ({r['referencia']}): {r['detalle']}")
    for e in i["lluvia_sobre_referencia"]:
        cerca = " cerca del Callao" if e.get("cercana") else ""
        lineas.append(f"Estación de SENAMHI{cerca} que midió más lluvia que su referencia (no es aviso oficial): {e['detalle']}")
    for f in _faltan(i, True):
        lineas.append(f"Fuente que falta (por eso no se puede decir que todo está normal): {f['texto']}")
    for f in _faltan(i, False):
        lineas.append(f"Aviso sobre las fuentes (no cambia el nivel): {f['texto']}")
    p = i.get("prevision")
    if p:
        lineas.append(f"Previsión de SENAMHI para un día que viene (todavía no vale): {p['texto']}"
                      + (f" ({p['detalle']})" if p.get("detalle") else ""))
    r, l = i["rios"], i["lluvia"]
    lineas.append(f"Ríos de ANA en el departamento: {r['estaciones']} estaciones, {r['con_nivel_de_alerta']} con nivel "
                  f"de alerta; {r['pasan_su_nivel']} lo pasan; {r['cerca_de_su_nivel']} cerca de su nivel (criterio SIFEC)")
    donde = f" (estaciones de Lima a menos de {CALLAO_LLUVIA_KM} km del Callao)" if l.get("cercanas") else ""
    if l["estaciones"]:
        lineas.append(f"Lluvia de SENAMHI en la última hora{donde}: {l['con_lluvia']} de {l['estaciones']} estaciones con "
                      f"lluvia; máximo {_num(l['max_mm_hora'])} mm" + (f" en {l['estacion_max']}" if l["estacion_max"] else "")
                      + f"; {l['sobre_referencia']} pasan su referencia")
    else:
        lineas.append("Lluvia de SENAMHI en la última hora: sin estaciones con dato reciente en el departamento")
    rio = i.get("rio_vigilado")
    if rio:
        senales = f"nivel {rio['nivel']}: " + "; ".join(rio["senales"]) if rio["senales"] else None
        arriba = rio.get("hidro_arriba")
        if arriba:
            # _rio_vigilado no vuelve a contar los avisos que ya son alertas del departamento: sin decirlo, el río
            # quedaría sin señales al lado de la línea de su propio aviso
            if len(arriba) == 1:
                ya = (f"su aviso hidrológico de SENAMHI N.º {arriba[0]} ya va arriba, con los del departamento "
                      "(no se cuenta dos veces); fuera de él")
            else:
                ya = (f"sus avisos hidrológicos de SENAMHI N.º {_unir([str(n) for n in arriba])} ya van arriba, "
                      "con los del departamento (no se cuentan dos veces); fuera de ellos")
            lineas.append(f"Río vigilado {rio['nombre']}: {ya}, {senales or 'sin otras señales'}")
        else:
            lineas.append(f"Río vigilado {rio['nombre']}: "
                          + (senales or f"nivel {rio['nivel']} (sin señales de crecida ahora)"))
    e = i.get("enfen")
    lineas.append(f"ENFEN: {e['estado']} ({e['frase']}), comunicado {e['comunicado']} del {e['fecha_legible']}"
                  + (" (puede haber uno más nuevo)" if e["atrasado"] else "") if e else "ENFEN: sin comunicado leído")
    lineas.append(f"Titular de referencia escrito por reglas (puedes mejorarlo sin cambiar ningún hecho): {titular_reglas(i)[0]}")
    return "\n".join("- " + x for x in lineas)


def cuerpo_pedido(i: dict, modelo: str) -> dict:
    return {
        "model": modelo,
        "max_tokens": MAX_TOKENS,
        "temperature": TEMPERATURA,
        "system": SISTEMA,
        "messages": [{"role": "user", "content": f"Hechos de hoy:\n{hechos(i)}\n\nEscribe el titular."}],
    }


def pedir_llm(i: dict, clave_api: str, modelo: str, abrir=urllib.request.urlopen) -> str:
    """
    Un pedido a la API de mensajes de Anthropic (urllib, sin SDK). Devuelve el texto tal cual; las
    fallas de red o HTTP salen como excepción (RuntimeError con el estado y el inicio del cuerpo).
    """
    datos = json.dumps(cuerpo_pedido(i, modelo), ensure_ascii=False).encode("utf-8")
    pedido = urllib.request.Request(API_URL, data=datos, method="POST", headers={
        "x-api-key": clave_api,
        "anthropic-version": VERSION_API,
        "content-type": "application/json",
        "User-Agent": "SIFEC-titular/1.0 (+https://github.com/Federjj/SIMPAC)",
    })
    try:
        with abrir(pedido, timeout=TIMEOUT_S) as r:
            respuesta = json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        cuerpo = e.read()[:300].decode("utf-8", "replace") if e.fp else ""
        e.close()
        raise RuntimeError(f"HTTP {e.code} de la API: {cuerpo}") from e
    return texto_de_respuesta(respuesta)


def texto_de_respuesta(respuesta: dict) -> str:
    """El texto de la respuesta; RespuestaInvalida si vino cortada, rechazada o sin texto."""
    parada = respuesta.get("stop_reason")
    if parada != "end_turn":
        raise RespuestaInvalida(f"stop_reason {parada!r} (se esperaba end_turn)")
    textos = [b.get("text", "") for b in respuesta.get("content", []) if b.get("type") == "text"]
    if not any(t.strip() for t in textos):
        raise RespuestaInvalida("la respuesta no trae texto")
    return "\n".join(textos)


_NUMERO = re.compile(r"\d+(?:[.,]\d+)?")
_URL = re.compile(r"(https?://|www\.|\.(com|pe|org|gob|net)\b)", re.I)
# Letras (con tildes y ñ), dígitos, espacios y la puntuación de un titular; fuera emojis, símbolos y marcas.
_PERMITIDO = re.compile(r"^[\w\s.,;:()¿?¡!%°º/'\"“”‘’«»\-–—+ª³…]*$", re.UNICODE)
# Palabras que afirman un peligro mayor que el nivel calculado.
_GRAVES = re.compile(r"\b(emergencia|desbord\w*|inunda\w*|evacu\w*|huai?co\w*|damnificad\w*|muert\w*|fallecid\w*)\b", re.I)
_PELIGRO = re.compile(r"\b(peligro\w*|riesgo\w*|alarma\w*|catástrofe|catastrof\w*)\b", re.I)
_TRANQUILO = re.compile(r"\b(normal\w*|tranquil\w*|calma|sin novedad\w*|sin alertas?|sin peligro|sin riesgo)\b", re.I)


def _numeros(texto: str) -> set[str]:
    """{'0.5', '14', '86.18'} de un texto, con el mismo formato en los dos lados de la comparación."""
    salida = set()
    for m in _NUMERO.findall(texto or ""):
        v = float(m.replace(",", "."))
        salida.add(str(int(v)) if v == int(v) else repr(v))
    return salida


_SEGUN_ANA = re.compile(r"\bseg[uú]n (?:la )?ANA\b", re.I)


def _hay_telefonos(i: dict) -> bool:
    """Un río en crecida o muy bajo de los insumos, o una señal del río vigilado, llegó desde teléfonos."""
    return any(r.get("telefonos") for r in (*i["rios_crecida"], *i["rios_bajos"], i.get("rio_vigilado") or {}))


def validar(texto: str, i: dict) -> str:
    """
    Titular del modelo limpio (espacios colapsados) si pasa todas las reglas; RespuestaInvalida con el
    motivo si no. Las reglas: texto plano de una línea, 240 caracteres como mucho, sin URL ni caracteres
    fuera de los de un titular, empieza con el departamento, cada número aparece en los insumos, no
    afirma emergencia, desborde o inundación que las fuentes no respalden, no dice "normal" sin datos o
    con una fuente caída ni "sin alertas" con alertas, ni "sin señales" cuando el aviso hidrológico del
    río vigilado va entre los del departamento (hidro_arriba), ni "según ANA" (ni ANA sin los teléfonos)
    cuando un río llegó desde teléfonos con la app SIFEC (_hay_telefonos).
    """
    limpio = re.sub(r"\s+", " ", (texto or "")).strip().strip("\"“”")
    if not limpio:
        raise RespuestaInvalida("texto vacío")
    if len(limpio) > MAX_CARACTERES:
        raise RespuestaInvalida(f"{len(limpio)} caracteres (máximo {MAX_CARACTERES})")
    if _URL.search(limpio):
        raise RespuestaInvalida("trae una URL o un dominio")
    if not _PERMITIDO.match(limpio):
        raise RespuestaInvalida("trae emojis, símbolos o marcas de formato")
    if not _sin_tildes(limpio).startswith(_sin_tildes(i["departamento"])):
        raise RespuestaInvalida("no empieza con el nombre del departamento")
    # la huella (hex) y el motivo de un descarte previo no son cifras de las fuentes
    cifras = {k: v for k, v in i.items() if k not in ("huella", "llm_descartado")}
    permitidos = _numeros(json.dumps(cifras, ensure_ascii=False, default=str)) | _numeros(hechos(i))
    sobran = sorted(_numeros(limpio) - permitidos)
    if sobran:
        raise RespuestaInvalida(f"cifras que no están en los insumos: {', '.join(sobran)}")
    nivel = i["nivel"]
    rio = i.get("rio_vigilado") or {}
    # lo más grave que dice una fuente: el nivel calculado, el río vigilado y el nivel oficial de los avisos y
    # de los ríos en crecida (aunque lleguen solo a una parte del departamento; la vaciante no cuenta)
    oficiales = [x["nivel"] for x in (*i["avisos_senamhi"], *(i.get("avisos_hidro") or []), *i["rios_crecida"])]
    peor = max([nivel, DE_RIO.get(rio.get("nivel"), "normal"), *oficiales], key=_orden)
    if peor != "emergencia" and _GRAVES.search(limpio):
        raise RespuestaInvalida(f"afirma algo grave que las fuentes no indican: {_GRAVES.search(limpio).group(0)}")
    if peor in ("normal", "sin_dato") and _PELIGRO.search(limpio):
        raise RespuestaInvalida(f"habla de peligro sin ninguna alerta: {_PELIGRO.search(limpio).group(0)}")
    # "sin alerta de El Niño ni La Niña" es el estado del ENFEN, no una afirmación sobre la zona
    sin_enfen = re.sub(r"\bsin alerta de El Niño[^.;]*", "", limpio, flags=re.I)
    if (nivel == "sin_dato" or _faltan(i, True)) and _TRANQUILO.search(sin_enfen):
        raise RespuestaInvalida(f"dice '{_TRANQUILO.search(sin_enfen).group(0)}' sin datos para afirmarlo")
    if nivel in ("aviso", "alerta", "emergencia") and re.search(r"\bsin (alertas?|avisos?)\b", sin_enfen, re.I):
        raise RespuestaInvalida("dice que no hay alertas o avisos y sí los hay")
    # el río vigilado no vuelve a contar el aviso hidrológico que ya es alerta del departamento (_rio_vigilado), pero
    # lo tiene: decir que está sin señales sería falsa calma
    if rio.get("hidro_arriba") and re.search(r"\bsin se[ñn]al(es)?\b", limpio, re.I):
        raise RespuestaInvalida("dice sin señales y el río vigilado tiene su aviso hidrológico entre los del "
                                "departamento")
    # SIFEC no leyó de ANA lo que mandaron teléfonos con la app SIFEC: ni "según ANA" ni ANA sin los teléfonos
    if _hay_telefonos(i) and (_SEGUN_ANA.search(limpio)
                              or (re.search(r"\bANA\b", limpio) and not re.search(r"tel[eé]fono", limpio, re.I))):
        raise RespuestaInvalida("le atribuye a ANA a secas lo que leyeron teléfonos con la app SIFEC")
    return limpio


# ---------------------------------------------------------------------------------------
# Tarea
# ---------------------------------------------------------------------------------------
def _latido(resumen: dict) -> None:
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen, ensure_ascii=False)))


def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    base = {"departamentos": 0, "llm": 0, "reglas": 0, "sin_cambio": 0, "conservados": 0, "descartados": [], "modelo": None,
            "faltan": []}
    return {**base, **datos, "fallas": fallas, "avisos": _recortar(avisos, MAX_AVISOS)}


def redactar(insumos: dict, previo: dict | None, clave_api: str, modelo: str, estado: dict,
             abrir=urllib.request.urlopen) -> dict:
    """
    Qué escribir para un departamento: dict con titular, titular_corto, detalle, nivel, origen, modelo
    e insumos (para SQL_TITULAR), o dict con solo titular_corto, detalle, insumos, huella y 'sin_cambio'
    True (para SQL_SIN_CAMBIO: insumos iguales, el titular guardado se queda). Si además la API falló al
    reintentar, lleva 'conservado' True: aun así se refrescan detalle, insumos y revisado_en, porque con
    una falla larga de la API los primeros departamentos de ZONAS quedarían con un revisado_en viejo (el
    avisador deja de leerlos a los 90 min y la web los toma por viejos). `estado` acumula fallas
    seguidas, descartados y avisos entre departamentos; `abrir` se reemplaza en las pruebas.
    """
    insumos = {**insumos, "huella": huella(insumos)}
    titular, detalle = titular_reglas(insumos)
    corto = titular_corto(insumos)
    igual = previo is not None and previo.get("huella") == insumos["huella"]
    datos = {"departamento": insumos["departamento"], "titular": titular, "titular_corto": corto, "detalle": detalle,
             "nivel": insumos["nivel"], "origen": "reglas", "modelo": None,
             "insumos": json.dumps(insumos, ensure_ascii=False, default=str)}
    # Con clave: se llama si cambiaron los insumos, o si el titular guardado salió por reglas sin que
    # el modelo lo haya intentado con estos mismos insumos (no había clave o la API falló). Un texto
    # descartado NO se vuelve a pedir hasta que cambien los insumos: con temperature 0 la misma
    # entrada da el mismo texto, y repetirlo cada 30 min solo gastaría.
    reintentar = igual and previo.get("origen") != "llm" and not previo.get("llm_descartado")
    llamar = bool(clave_api) and (not igual or reintentar) \
        and estado["fallas_seguidas"] < MAX_FALLAS_SEGUIDAS and time.monotonic() - estado["inicio"] < PLAZO_S
    conservado = False
    if llamar:
        try:
            texto = validar(pedir_llm(insumos, clave_api, modelo, abrir), insumos)
        except RespuestaInvalida as e:
            estado["fallas_seguidas"] = 0
            estado["descartados"].append({"departamento": insumos["departamento"], "motivo": str(e)})
            insumos["llm_descartado"] = str(e)
            datos["insumos"] = json.dumps(insumos, ensure_ascii=False, default=str)
            log.warning("Titular %s: texto del modelo descartado (%s); se usa el de reglas", insumos["departamento"], e)
        except Exception as e:
            estado["fallas_seguidas"] += 1
            estado["avisos"].append(f"{insumos['departamento']}: {_error(e)}")
            log.warning("Titular %s: falló la API (%s)", insumos["departamento"], _error(e))
            conservado = igual    # el titular anterior se queda; igual se refresca la fila
        else:
            estado["fallas_seguidas"] = 0
            return {**datos, "titular": texto, "origen": "llm", "modelo": modelo}
    if igual:
        if previo.get("llm_descartado") and "llm_descartado" not in insumos:
            # el descarte sigue valiendo con los mismos insumos: si se perdiera, la corrida siguiente volvería a
            # pedir el mismo texto (temperature 0) para descartarlo otra vez
            insumos["llm_descartado"] = previo["llm_descartado"]
            datos["insumos"] = json.dumps(insumos, ensure_ascii=False, default=str)
        r = {"departamento": insumos["departamento"], "titular_corto": corto, "detalle": detalle,
             "insumos": datos["insumos"], "huella": insumos["huella"], "sin_cambio": True}
        return {**r, "conservado": True} if conservado else r
    return datos


def actualizar(ahora: datetime | None = None, abrir=urllib.request.urlopen) -> dict:
    """Tarea 'titular' (Celery la llama sin argumentos; `ahora` y `abrir` son para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    cfg = ajustes()
    clave_api, modelo = cfg.llm_key, cfg.llm_modelo
    crudo = leer_crudo()
    if crudo is None:
        resumen = _resumen(["migracion"], [AVISO_SIN_TABLA])
        _latido(resumen)
        log.warning("Titular: %s", AVISO_SIN_TABLA)
        return resumen

    estado = {"inicio": time.monotonic(), "fallas_seguidas": 0, "descartados": [], "avisos": []}
    nuevos, sin_cambio, conservados, faltan = [], [], [], set()
    for depto in ZONAS:
        insumos = armar_insumos(depto, crudo, ahora)
        faltan.update(f["fuente"] for f in insumos["faltan"])
        r = redactar(insumos, crudo["previos"].get(depto), clave_api, modelo, estado, abrir)
        if r.get("conservado"):
            conservados.append(r)
        elif r.get("sin_cambio"):
            sin_cambio.append(r)
        else:
            nuevos.append(r)

    fallas = ["llm"] if estado["avisos"] else []
    if not clave_api:
        estado["avisos"].append("sin clave de API (SIMPAC_LLM_KEY): titulares por reglas")
    if estado["fallas_seguidas"] >= MAX_FALLAS_SEGUIDAS:
        estado["avisos"].append(f"la API falló {MAX_FALLAS_SEGUIDAS} veces seguidas: el resto salió por reglas o conservó el anterior")
    resumen = _resumen(fallas, estado["avisos"], departamentos=len(ZONAS),
                       llm=sum(1 for r in nuevos if r["origen"] == "llm"),
                       reglas=sum(1 for r in nuevos if r["origen"] == "reglas"),
                       sin_cambio=len(sin_cambio), conservados=len(conservados),
                       descartados=estado["descartados"], modelo=modelo if clave_api else None,
                       faltan=sorted(faltan))
    # revisado_en = hora de la lectura (la de la BD): si otro worker ya escribió con una lectura más
    # nueva, estas filas no la pisan (lo comprueban SQL_TITULAR y SQL_SIN_CAMBIO bajo el candado).
    leido_en = crudo.get("leido_en") or ahora
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        if nuevos:
            cur.executemany(SQL_TITULAR, [{**r, "leido_en": leido_en} for r in nuevos])
        if sin_cambio or conservados:
            cur.executemany(SQL_SIN_CAMBIO, [{**r, "leido_en": leido_en} for r in (*sin_cambio, *conservados)])
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen, ensure_ascii=False)))
    if fallas:
        log.warning("Titular con fallas: %s", resumen)
    else:
        log.info("Titular: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
