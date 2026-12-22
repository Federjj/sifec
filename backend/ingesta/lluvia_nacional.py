"""
Lluvia 'ahora' en todo el Perú: la capa de umbrales de SENAMHI -> tablas lluvia_senamhi y
lectura_lluvia.

La ingesta horaria (lectura_lluvia) baja la serie de 24 h de cada estación de los departamentos de
SIMPAC_LLUVIA_DEPTS (hoy solo las 14 de Cajamarca). Esta tarea, que corre cada 30 min
(celery_app; las estaciones reportan cada hora pero no todas a la misma hora), trae con UNA
petición WFS la última hora de ~219 estaciones automáticas de 24 departamentos (25 en
Cajamarca), con el umbral de referencia de SENAMHI de cada una. Ver
backend/connectors/senamhi_umbrales.py. Entre ellas hay hidrológicas automáticas que la
ingesta no tiene porque solo baja las de tipo M: map_red_graf.php sí les da lluvia horaria
si se pide con tipo_esta=M (con tipo_esta=H la serie viene vacía).

Regla de escritura (la misma idea que las alertas de guardar.py): cada corrida reemplaza
solo las estaciones que vinieron; las que no vienen NO se borran, se quedan con su
medido_en viejo y la vista lluvia_senamhi_actual (y el frontend) las ignoran pasadas
VIGENCIA_HORAS. Una lectura más vieja que la guardada no la pisa. Solo se purgan las que la
capa dejó de publicar hace PURGA_DIAS (estaciones renombradas o dadas de baja), y solo en
una corrida en la que la capa respondió: una fuente caída no borra nada.

Serie horaria (lectura_lluvia). La capa trae la lluvia de la última hora (pp) y un acumulado
(pp_acum) que ya NO es de 6 h: desde antes del 18-12-2026 es la lluvia del día, desde la lectura
de las 00:00 (ver el conector). Para tener la de 6 h, cada corrida guarda la hora de cada
estación emparejada en lectura_lluvia (SQL_SERIE_HORA: cod, ts 'AAAA/MM/DD - HH' de Perú,
medido_en, precip_mm = pp; temp_c nula), la misma tabla y la misma clave (cod, ts) que la serie
de la ingesta. Si la fila ya existe solo se completa una lluvia nula: la serie de la ingesta nunca
se pisa (y la ingesta, que corre después, sí reescribe lo de aquí con su serie). Las estaciones que
la ingesta no baja (fuera de SIMPAC_LLUVIA_DEPTS, hidrológicas o no automáticas) solo tienen lo de
esta tarea, y eso se purga pasados PURGA_SERIE_DIAS (SQL_PURGA_SERIE: el histórico de la web
muestra hasta 30 días); la serie de las que baja la ingesta no se toca.

Lluvia de 6 h (lluvia_senamhi.pp_6h y las alertas): la suma de las HORAS_SERIE lecturas horarias
guardadas que terminan en la lectura, y SOLO si están todas (suma_serie); si falta alguna, pp_6h
queda nulo y esa estación no da alerta de 6 h (la de 1 h sigue). Una estación recién empezada o con
una hora que la capa no mostró (llegaron dos horas juntas) pasa así hasta 6 h sin lluvia de 6 h.
Pasa también cada noche: la capa solo trae lecturas del día y a medianoche se vacía, así que una
lectura de las 23:00 que SENAMHI publica después de la última corrida del día no llega a la serie y
esa estación no tiene lluvia de 6 h hasta la lectura de las 05:00 (36 de 219 la noche del
18-12-2026; las de la ingesta sí, con su serie).
El acumulado del día nunca se compara con la referencia de 6 h ni se llama de 6 h: se guarda
aparte, en lluvia_senamhi.pp_dia, si existe la columna (migración 20261219020000_lluvia_dia; sin
ella no se guarda y queda en avisos).

Alertas de lluvia (tipo 'lluvia'; esta tarea es la única que las escribe): en la misma
transacción, después del upsert, se evalúan DESDE LA BD todas las estaciones de
lluvia_senamhi con dato de las últimas VIGENCIA_HORAS (también las que no vinieron en esta
corrida; si la BD guarda una lectura más nueva que la de la capa, manda la de la BD) con la
referencia de SENAMHI de cada una (backend/alerts.py: pp_1h > umbral_1h o la suma completa de
6 h > umbral_6h, nivel siempre 'aviso'; no es un aviso oficial). La suma de 6 h se vuelve a
calcular con la serie guardada: la columna pp_6h no se usa para decidir (el código anterior la
llenaba con el acumulado del día). Se borran todas las de tipo 'lluvia' y se insertan las que
pasan, una por estación, con ts = hora de la medición: la vista alerta_actual las deja de mostrar
pasadas VIGENCIA_HORAS aunque el worker se detenga. Con la capa caída, vacía o sin lecturas
vigentes, sin ninguna estación evaluable o sin la migración (alerta.ventana_h), no se toca
ninguna. Un candado (SQL_CANDADO) pone en serie las corridas.

Lecturas dudosas (reglas en backend/alerts.py): una alerta de 6 h no se escribe si las lecturas de
su serie que son del mismo día suman más que el acumulado del día de la capa para esa misma lectura
(alerts.serie_desmiente), y ninguna alerta se escribe si vale 10 veces su referencia con todas sus
vecinas secas (alerts.lluvia_dudosa: las demás estaciones vigentes de lluvia_senamhi, con su lluvia
de la misma hora o su suma completa de 6 h). Una lectura dudosa no da alerta y queda en el log, en
'dudosas' y en avisos.

Emparejamiento con nuestra tabla estacion (la capa no trae código): la estación más
parecida a menos de RADIO_PAREJA_KM cuyo nombre coincide sin los sufijos GORE, M, H,
EMA... ('CUTERVO GORE' = 'CUTERVO'), o una AUTOMÁTICA en el mismo punto (MISMO_PUNTO_KM) aunque
el nombre cambie ('OLMOS' = 'PASABAR', mismas coordenadas). Entre varias gana la de nombre
coincidente, luego la automática (la que tiene serie horaria), luego la del mismo tipo si el
nombre lo dice ('... H GORE' -> hidrológica) y al final la más cercana. Una estación de la
tabla no se asigna a dos puntos de la capa.

Resumen del latido 'lluvia_nacional':
  estaciones      puntos distintos que trajo la capa
  vigentes        de esos, con dato de las últimas VIGENCIA_HORAS
  lloviendo       vigentes con lluvia en su última hora (pp_1h > 0)
  sobre_umbral    vigentes del lote cuya lluvia de la hora superó umbral_1h (pp_1h >
                  umbral_1h, solo 1 h; el mapa y las alertas también miran las 6 h)
  evaluadas       estaciones vigentes en la BD, después del upsert, con pp_1h y referencia
                  mayor que 0 (None si no se evaluó)
  alertas         filas tipo 'lluvia' escritas (None = no se tocaron)
  alertas_6h      de esas, las que pasaron solo por las 6 h (siempre con la suma completa)
  dudosas         lecturas que pasaban la referencia pero no dieron alerta por dudosas
                  (alerts.serie_desmiente o alerts.lluvia_dudosa; None = no se evaluaron)
  cajamarca       {"estaciones", "vigentes", "lloviendo"} del departamento foco
  sin_pareja      puntos sin estación emparejada en nuestra tabla (sin serie: nunca tienen 6 h)
  hora            medido_en más reciente de la capa (hora de Perú)
  con_6h          vigentes del lote con la suma de 6 h completa (pp_6h no nulo)
  serie           horas escritas en lectura_lluvia (nuevas o con la lluvia completada)
  purgadas        filas borradas por no aparecer hace PURGA_DIAS
  purgadas_serie  horas de lectura_lluvia borradas por tener más de PURGA_SERIE_DIAS (solo
                  estaciones que la ingesta no baja)
  prec_1, prec_1_ac07d, prec_1_ac07d_desde   fechas (AAAA-MM-DD) de las capas WMS de
                  lluvia observada: 'Lluvia del 21 set' (de las 07:00 del 21 a las 07:00 del
                  22, hora de Perú) y '15 al 21 set'. Ver resolver_fechas: si el visor cae
                  se conservan las de la corrida anterior mientras la capa no cambie; None si
                  nunca se leyeron o si la capa cambió sin el visor.
  prec_1_pendiente   fecha que el visor ya anuncia pero que no se usa porque los datos de
                  prec_1 no cambiaron (o no se pudo comprobar); None si no hay
  fechas_leidas_en   cuándo mostró el visor por última vez las fechas guardadas (ISO, hora
                  de Perú); con el visor caído dice de cuándo son
  prec_1_huella   huella de prec_1_all_points que corresponde a prec_1 (para la próxima)
  atribucion      leyenda literal que exige SENAMHI (para mostrarla tal cual)
  fallas          "umbrales" (capa caída, vacía fuera de la primera hora del día, que es cuando se vacía
                  sola, o sin ninguna lectura vigente) y/o "fechas"
                  (visor o huella sin respuesta)
  avisos          detalle: fuentes caídas, puntos descartados, capa desactualizada, alertas
                  que no se evaluaron (migración pendiente, ninguna estación evaluable),
                  lecturas dudosas, falta la columna pp_dia...

Si falla la capa de umbrales, el latido lo registra y la tarea termina con excepción (Celery
la marca como fallida); si solo fallan las fechas, sigue con aviso.

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.lluvia_nacional
"""
from __future__ import annotations

import json
import logging
import math
import re
import unicodedata
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone

from backend import alerts
from backend.config import ajustes
from backend.connectors import senamhi_umbrales
from backend.connectors.senamhi import HORA_PERU, clave_ts
from backend.connectors.senamhi_umbrales import FechasLluviaObservada, LecturaUmbral
from backend.db import conectar
from backend.ingesta.departamentos import DEPARTAMENTOS, distancia_km, nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO

log = logging.getLogger(__name__)

SERVICIO = "lluvia_nacional"
RADIO_PAREJA_KM = 1.5          # las dos tablas de SENAMHI difieren hasta ~1,3 km en coordenadas
MISMO_PUNTO_KM = 0.05          # una automática aquí es la misma estación aunque cambie el nombre
RADIO_DEPARTAMENTO_KM = 100.0  # solo si la capa no trae departamento
VIGENCIA_HORAS = 3             # igual que la vista lluvia_senamhi_actual
PURGA_DIAS = 30
# Lo que se guarda de la serie de las estaciones que solo tienen la de esta tarea. Quién lee
# lectura_lluvia y hasta cuándo: el histórico de la web (pages/Historico.jsx: 24 h, 7 o 30 días,
# con enlace en toda estación automática de lluvia del mapa), las barras de 24 h del panel
# (getLluvia24h) y esta tarea (VIGENCIA_HORAS + HORAS_SERIE). 31 = los 30 días del histórico y un
# día de margen para que su primera barra no quede cortada. La app no la lee.
PURGA_SERIE_DIAS = 31
MAX_AVISOS = 20

# Sufijos que las dos tablas de SENAMHI ponen o quitan al mismo nombre de estación.
_SUFIJOS = {"GORE", "M", "H", "EMA", "EAMA", "EHA", "EHMA", "PLU", "PSI", "ANA"}

SQL_ESTACIONES = "select cod, nombre, tipo, estado, departamento, lat, lon from estacion where geom is not null"
# pp_6h = suma completa de 6 h de la serie guardada, o null (nunca el acumulado del día de la capa).
SQL_LLUVIA_SENAMHI = (
    "insert into lluvia_senamhi (clave,nombre,cod,departamento,provincia,distrito,cuenca,altitud_m,"
    "pp_1h,umbral_1h,pp_6h,umbral_6h,medido_en,geom) "
    "values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326)) "
    "on conflict (clave) do update set nombre=excluded.nombre, cod=excluded.cod, "
    "departamento=excluded.departamento, provincia=excluded.provincia, distrito=excluded.distrito, "
    "cuenca=excluded.cuenca, altitud_m=excluded.altitud_m, pp_1h=excluded.pp_1h, "
    "umbral_1h=excluded.umbral_1h, pp_6h=excluded.pp_6h, umbral_6h=excluded.umbral_6h, "
    "medido_en=excluded.medido_en, geom=excluded.geom, ts_captura=now() "
    # la misma hora sí se reescribe (SENAMHI corrige la última); una más vieja no pisa
    "where excluded.medido_en >= lluvia_senamhi.medido_en"
)
# Lo mismo y además el acumulado del día de la capa, con la migración 20261219020000_lluvia_dia
# (columna pp_dia; SQL_HAY_PP_DIA lo mira una vez por corrida).
SQL_LLUVIA_SENAMHI_DIA = (
    "insert into lluvia_senamhi (clave,nombre,cod,departamento,provincia,distrito,cuenca,altitud_m,"
    "pp_1h,umbral_1h,pp_6h,umbral_6h,medido_en,pp_dia,geom) "
    "values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326)) "
    "on conflict (clave) do update set nombre=excluded.nombre, cod=excluded.cod, "
    "departamento=excluded.departamento, provincia=excluded.provincia, distrito=excluded.distrito, "
    "cuenca=excluded.cuenca, altitud_m=excluded.altitud_m, pp_1h=excluded.pp_1h, "
    "umbral_1h=excluded.umbral_1h, pp_6h=excluded.pp_6h, umbral_6h=excluded.umbral_6h, "
    "medido_en=excluded.medido_en, pp_dia=excluded.pp_dia, geom=excluded.geom, ts_captura=now() "
    "where excluded.medido_en >= lluvia_senamhi.medido_en"
)
SQL_HAY_PP_DIA = (
    "select exists (select 1 from information_schema.columns where table_schema = 'public' "
    "and table_name = 'lluvia_senamhi' and column_name = 'pp_dia')"
)
AVISO_SIN_PP_DIA = ("lluvia_senamhi: falta la columna pp_dia (migración 20261219020000_lluvia_dia); "
                    "no se guarda el acumulado del día")
SQL_PURGA = "delete from lluvia_senamhi where ts_captura < now() - make_interval(days => %s)"
# La hora de cada estación emparejada a la serie horaria, con la clave de la ingesta (cod, ts). Si la
# fila ya está, solo se completa una lluvia nula: lo que guardó la ingesta (o una corrida anterior)
# no se pisa. temp_c queda nula (la capa no la trae). Filas en orden de (cod, ts), como conviene que
# escriba también la ingesta, para que las dos bloqueen las filas en el mismo orden.
SQL_SERIE_HORA = (
    "insert into lectura_lluvia (cod,ts,medido_en,precip_mm,temp_c) values (%s,%s,%s,%s,null) "
    "on conflict (cod,ts) do update set precip_mm=excluded.precip_mm "
    "where lectura_lluvia.precip_mm is null"
)
# Retención de lo que solo escribe esta tarea: horas sin temperatura de las estaciones que la
# ingesta no baja (las automáticas de tipo M de SIMPAC_LLUVIA_DEPTS, ver recolectar._lluvia).
# Parámetros: PURGA_SERIE_DIAS, departamentos de la ingesta (nombres de la tabla estacion).
SQL_PURGA_SERIE = (
    "delete from lectura_lluvia l using estacion e "
    "where e.cod = l.cod and l.temp_c is null and l.medido_en < now() - make_interval(days => %s) "
    "and not coalesce(e.departamento = any(%s) and e.tipo = 'M' and e.estado = 'AUTOMATICA', false)"
)
SQL_LATIDO_PREVIO = "select resumen from latido where servicio = %s"
# Primera sentencia de la transacción, siempre: pone en serie el beat y una corrida suelta
# (alertas de lluvia y lectura y escritura del latido). Se suelta al commit.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('lluvia_nacional'))"
# La migración de las alertas de lluvia puede no estar aplicada todavía (el worker se
# despliega aparte): sin ella el INSERT tumbaría la transacción entera, lluvia_senamhi incluida.
SQL_HAY_ALERTA_LLUVIA = "select to_regclass('public.alerta_lluvia_referencia_key') is not null"
AVISO_SIN_MIGRACION = "alertas: falta la migración de alertas de lluvia (alerta.ventana_h); no se evaluaron"
AVISO_CAPA_VACIADA = ("umbrales: la capa se vacía a medianoche y todavía no trae lecturas de hoy; siguen las "
                      "guardadas")
AVISO_SIN_EVALUABLES = "alertas: ninguna estación vigente trae lluvia de la hora y referencia; no se tocaron"
# Lo que se evalúa: la BD después del upsert (puede guardar una lectura más nueva que la de
# la capa, y trae también las vigentes que no vinieron en esta corrida). Sin pp_6h: la lluvia de
# 6 h se vuelve a sumar con la serie (una corrida del código anterior la guardaba con el acumulado
# del día).
SQL_LLUVIA_VIGENTE = (
    "select clave, nombre, departamento, provincia, pp_1h, umbral_1h, umbral_6h, medido_en, lon, lat, cod "
    "from lluvia_senamhi where medido_en >= %s order by clave"
)
# Serie horaria guardada de las estaciones emparejadas (lectura_lluvia: la de la ingesta y la que
# escribe esta tarea), para su lluvia de 6 h. Parámetros: códigos, desde cuándo.
SQL_SERIE_LLUVIA = (
    "select cod, medido_en, precip_mm from lectura_lluvia "
    "where cod = any(%s) and medido_en > %s and precip_mm is not null"
)
SQL_BORRAR_ALERTAS_LLUVIA = "delete from alerta where tipo = 'lluvia'"
# Propio (el SQL_ALERTA de guardar.py no lleva ventana_h, ts ni punto): tipo y nivel fijos,
# ts = hora de la medición y el punto de la estación.
SQL_ALERTA_LLUVIA = (
    "insert into alerta (tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,ts,geom) "
    "values ('lluvia',%s,%s,'aviso',%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326))"
)
# Lo que se arrastra de una corrida a la siguiente (ver resolver_fechas).
CAMPOS_FECHAS = ("prec_1", "prec_1_ac07d", "prec_1_ac07d_desde", "fechas_leidas_en", "prec_1_huella")


@dataclass
class EstacionRef:
    """Fila de nuestra tabla estacion (la llena la ingesta con el inventario de SENAMHI)."""
    cod: str
    nombre: str
    tipo: str | None
    estado: str | None
    departamento: str | None
    lat: float
    lon: float


@dataclass
class Pareja:
    cod: str | None                # estación de nuestra tabla (None = sin pareja)
    departamento: str | None       # canónico: el de la capa, o el de la estación más cercana


def _palabras(nombre: str) -> list[str]:
    sin_tildes = unicodedata.normalize("NFKD", nombre).encode("ascii", "ignore").decode()
    return re.sub(r"[^A-Z0-9]+", " ", sin_tildes.upper()).split()


def palabras_nombre(nombre: str) -> tuple[str, ...]:
    """'Cutervo GORE' -> ('CUTERVO',); 'EMA-ANTONIO RAIMONDI' -> ('ANTONIO', 'RAIMONDI')."""
    return tuple(p for p in _palabras(nombre) if p not in _SUFIJOS)


def _tipo_indicado(nombre: str) -> str | None:
    """'BAMBAMARCA H GORE' -> 'H': el nombre dice si es hidrológica o meteorológica."""
    palabras = set(_palabras(nombre))
    h = bool(palabras & {"H", "EHA", "EHMA"})
    m = bool(palabras & {"M", "EMA", "EAMA"})
    return "H" if h and not m else "M" if m and not h else None


def _contiene(largo: tuple[str, ...], corto: tuple[str, ...]) -> bool:
    n = len(corto)
    return any(largo[i:i + n] == corto for i in range(len(largo) - n + 1))


def mismo_nombre(a: str, b: str) -> tuple[bool, bool]:
    """
    (coinciden, exacto). Coinciden si son iguales sin sufijos ni espacios ('CASA GRANDE' =
    'CASAGRANDE') o si uno está contenido palabra por palabra en el otro ('CRISNEJAS' y
    'PUENTE CRISNEJAS'), siempre que la parte común tenga al menos 4 letras.
    """
    pa, pb = palabras_nombre(a), palabras_nombre(b)
    ja, jb = "".join(pa), "".join(pb)
    if not ja or not jb:
        return False, False
    if ja == jb:
        return True, True
    corto, largo = (pa, pb) if len(ja) < len(jb) else (pb, pa)
    return len("".join(corto)) >= 4 and _contiene(largo, corto), False


def emparejar(lecturas: list[LecturaUmbral], estaciones: list[EstacionRef]) -> dict[str, Pareja]:
    """clave de cada lectura -> Pareja (código de nuestra tabla y departamento canónico)."""
    candidatos: dict[str, list[tuple[tuple, EstacionRef]]] = {}
    cercana: dict[str, tuple[float, EstacionRef]] = {}
    for lec in lecturas:
        tipo = _tipo_indicado(lec.nombre)
        lista = []
        for e in estaciones:
            d = distancia_km(lec.lat, lec.lon, e.lat, e.lon)
            if lec.clave not in cercana or d < cercana[lec.clave][0]:
                cercana[lec.clave] = (d, e)
            if d > RADIO_PAREJA_KM:
                continue
            coincide, exacto = mismo_nombre(lec.nombre, e.nombre)
            automatica = e.estado == "AUTOMATICA"
            if not coincide and not (automatica and d <= MISMO_PUNTO_KM):
                continue
            orden = (not coincide, not automatica, not exacto, tipo is not None and e.tipo != tipo, d)
            lista.append((orden, e))
        candidatos[lec.clave] = sorted(lista, key=lambda x: x[0])

    # Cada estación de la tabla va a un solo punto: primero los emparejamientos más seguros.
    tomadas: set[str] = set()
    cod: dict[str, str | None] = {}
    peor = (True, True, True, True, math.inf)
    for clave in sorted(candidatos, key=lambda c: candidatos[c][0][0] if candidatos[c] else peor):
        libre = next((e for _, e in candidatos[clave] if e.cod not in tomadas), None)
        cod[clave] = libre.cod if libre else None
        if libre:
            tomadas.add(libre.cod)

    por_cod = {e.cod: e for e in estaciones}
    out: dict[str, Pareja] = {}
    for lec in lecturas:
        depto = nombre_departamento(lec.departamento)
        if depto is None and cod[lec.clave]:
            depto = nombre_departamento(por_cod[cod[lec.clave]].departamento)
        if depto is None and lec.clave in cercana and cercana[lec.clave][0] <= RADIO_DEPARTAMENTO_KM:
            depto = nombre_departamento(cercana[lec.clave][1].departamento)
        out[lec.clave] = Pareja(cod=cod[lec.clave], departamento=depto)
    return out


def sin_repetidos(lecturas: list[LecturaUmbral]) -> list[LecturaUmbral]:
    """Un punto por clave (el más reciente): la capa podría repetir una fila."""
    por_clave: dict[str, LecturaUmbral] = {}
    for lec in lecturas:
        previa = por_clave.get(lec.clave)
        if previa is None or lec.medido_en > previa.medido_en:
            por_clave[lec.clave] = lec
    return list(por_clave.values())


def filas(lecturas: list[LecturaUmbral], parejas: dict[str, Pareja], sumas_6h: dict[str, float],
          con_dia: bool = False) -> list[tuple]:
    """
    Parámetros de SQL_LLUVIA_SENAMHI (o de SQL_LLUVIA_SENAMHI_DIA si con_dia), en el orden de sus
    columnas. pp_6h = la suma completa de 6 h de la estación (sumas_6h, por clave) o None.
    """
    return [(lec.clave, lec.nombre, parejas[lec.clave].cod, parejas[lec.clave].departamento,
             lec.provincia, lec.distrito, lec.cuenca, lec.altitud_m,
             lec.pp_1h, lec.umbral_1h, sumas_6h.get(lec.clave), lec.umbral_6h, lec.medido_en)
            + ((lec.pp_dia,) if con_dia else ()) + (lec.lon, lec.lat)
            for lec in lecturas]


def filas_serie(lecturas: list[LecturaUmbral], parejas: dict[str, Pareja], ahora: datetime) -> list[tuple]:
    """
    Parámetros de SQL_SERIE_HORA, en orden de (cod, ts): la lluvia de la hora de cada estación
    emparejada, con la clave ts de la ingesta (senamhi.clave_ts: 'AAAA/MM/DD - HH' en hora de Perú).
    Sin lluvia, fuera de la hora en punto (la serie solo tiene horas en punto) o más vieja que
    PURGA_SERIE_DIAS (se purgaría enseguida), no va.
    """
    out = [(parejas[lec.clave].cod, clave_ts(lec.medido_en), lec.medido_en, lec.pp_1h)
           for lec in lecturas
           if parejas[lec.clave].cod and lec.pp_1h is not None
           and lec.medido_en.minute == 0 and lec.medido_en.second == 0
           and ahora - lec.medido_en < timedelta(days=PURGA_SERIE_DIAS)]
    return sorted(out, key=lambda f: (f[0], f[1]))


def deptos_ingesta() -> list[str]:
    """Departamentos cuya serie baja la ingesta (SIMPAC_LLUVIA_DEPTS), con el nombre de la tabla estacion."""
    return sorted(DEPARTAMENTOS.get(dp, dp) for dp in ajustes().lluvia_deptos)


def _vigente(lec: LecturaUmbral, ahora: datetime) -> bool:
    return ahora - lec.medido_en <= timedelta(hours=VIGENCIA_HORAS)


def conteo(lecturas: list[LecturaUmbral], parejas: dict[str, Pareja], ahora: datetime,
           sumas_6h: dict[str, float] | None = None) -> dict:
    vigentes = [lec for lec in lecturas if _vigente(lec, ahora)]
    llueve = [lec for lec in vigentes if (lec.pp_1h or 0) > 0]
    caj = [lec for lec in lecturas if parejas[lec.clave].departamento == "Cajamarca"]
    caj_vig = [lec for lec in caj if _vigente(lec, ahora)]
    hora = max((lec.medido_en for lec in lecturas), default=None)
    return {
        "estaciones": len(lecturas),
        "vigentes": len(vigentes),
        "lloviendo": len(llueve),
        # estrictamente mayor, como el mapa (lluviaAhora.js) y el visor de SENAMHI ("supera")
        "sobre_umbral": sum(1 for lec in llueve if lec.umbral_1h is not None and lec.pp_1h > lec.umbral_1h),
        "cajamarca": {"estaciones": len(caj), "vigentes": len(caj_vig),
                      "lloviendo": sum(1 for lec in caj_vig if (lec.pp_1h or 0) > 0)},
        "sin_pareja": sum(1 for p in parejas.values() if p.cod is None),
        "hora": hora.astimezone(HORA_PERU).isoformat() if hora else None,
        "con_6h": sum(1 for lec in vigentes if (sumas_6h or {}).get(lec.clave) is not None),
    }


def _dia(valor) -> date | None:
    """date de un 'AAAA-MM-DD' del latido; None si falta o no se entiende."""
    if not isinstance(valor, str):
        return None
    try:
        return date.fromisoformat(valor)
    except ValueError:
        return None


def fechas_previas(previo: dict) -> dict:
    """Los CAMPOS_FECHAS del latido anterior; todos None si su prec_1 falta o está dañado."""
    guardado = {k: previo.get(k) if isinstance(previo.get(k), str) else None for k in CAMPOS_FECHAS}
    return guardado if _dia(guardado["prec_1"]) else dict.fromkeys(CAMPOS_FECHAS)


def resolver_fechas(previo: dict, fechas: FechasLluviaObservada | None, huella: str | None,
                    ahora: datetime) -> tuple[dict, list[str]]:
    """
    Qué fechas de prec_1 / prec_1_ac07d quedan en el latido -> (CAMPOS_FECHAS +
    prec_1_pendiente, avisos).

    La fecha del visor sale del reloj de SENAMHI: pasada la medianoche ya anuncia el día
    nuevo aunque la capa siga con el anterior hasta el proceso de la mañana (el dato del 21
    termina a las 07:00 del 22). Por eso una fecha que AVANZA solo se acepta si la huella de
    prec_1_all_points es distinta de la guardada con la fecha anterior; si es igual, o no se
    pudo leer, se conserva la anterior y la nueva queda en prec_1_pendiente. La misma fecha
    se acepta siempre y renueva la huella (SENAMHI corrige el día en curso). Sin fecha o sin
    huella anteriores no hay con qué comparar y se acepta la del visor.

    Visor caído (fechas None): se conserva todo lo del latido anterior (fechas_leidas_en dice
    de cuándo es), salvo que la huella haya cambiado con una fecha guardada anterior a ayer: la
    capa ya es de otro día, que no se sabe, y las fechas quedan en None. Una fecha posterior a
    ayer o anterior a la guardada no se usa.
    """
    guardado = fechas_previas(previo)
    campos = {**guardado, "prec_1_pendiente": None}
    avisos: list[str] = []
    ayer = ahora.astimezone(HORA_PERU).date() - timedelta(days=1)
    if fechas is not None:
        anterior, nueva = _dia(guardado["prec_1"]), fechas.prec_1
        leidas = {**fechas.a_json(), "fechas_leidas_en": ahora.astimezone(HORA_PERU).isoformat(timespec="seconds"),
                  "prec_1_huella": huella or guardado["prec_1_huella"]}
        if nueva > ayer:
            avisos.append(f"fechas: el visor dice que prec_1 es del {nueva}, posterior a ayer ({ayer}): no se usa")
        elif anterior is None or nueva == anterior:
            campos.update(leidas)
        elif nueva < anterior:
            avisos.append(f"fechas: el visor volvió al {nueva} (ya se había leído el {anterior}): no se usa")
        elif huella is not None and huella != guardado["prec_1_huella"]:
            campos.update(leidas)   # avanzó y los datos cambiaron: SENAMHI ya procesó el día
        else:
            campos["prec_1_pendiente"] = nueva.isoformat()
            motivo = ("no se pudo comprobar si los datos de prec_1 cambiaron" if huella is None
                      else "los datos de prec_1 siguen siendo los mismos")
            avisos.append(f"fechas: el visor ya anuncia el {nueva}, pero {motivo}: se mantiene el {anterior}")
    elif (huella is not None and guardado["prec_1_huella"] and huella != guardado["prec_1_huella"]
          and _dia(guardado["prec_1"]) < ayer):
        # Visor caído y la capa cambió con una fecha guardada anterior a ayer: ya es de otro día, pero de
        # cuál no se sabe (la GeoServer no lo publica: ni un campo de prec_1_all_points ni una dimensión de
        # tiempo en su GetCapabilities, 21-12-2026). Sin fechas, la web y la app dicen "el último día
        # procesado". Con la guardada de ayer el cambio es una corrección de ese día y se conserva.
        campos.update(dict.fromkeys(("prec_1", "prec_1_ac07d", "prec_1_ac07d_desde", "fechas_leidas_en")))
        campos["prec_1_huella"] = huella
        avisos.append("fechas: la lluvia observada cambió y sin el visor no se sabe de qué día es")
    # Con la fecha que se va a mostrar, no con la del visor (que siempre dice "ayer").
    mostrada = _dia(campos["prec_1"])
    if mostrada and mostrada < ayer - timedelta(days=1):
        avisos.append(f"fechas: SENAMHI no ha actualizado la lluvia observada (prec_1 es del {mostrada})")
    return campos, avisos


_SIN_EVALUAR = ("evaluadas", "alertas", "alertas_6h", "dudosas")


def suma_serie(serie: dict[datetime, float], medido_en: datetime) -> float | None:
    """
    Suma de la serie horaria {medido_en: mm} en las alerts.HORAS_SERIE horas que terminan en
    medido_en; None si falta alguna: con huecos la suma se quedaría corta, y la lluvia de 6 h solo
    se da con las 6 horas.
    """
    total = 0.0
    for k in range(alerts.HORAS_SERIE):
        mm = serie.get(medido_en - timedelta(hours=k))
        if mm is None:
            return None
        total += mm
    return total


def del_dia(serie: dict[datetime, float], medido_en: datetime) -> tuple[float, datetime]:
    """
    (mm, primera hora) de la ventana de alerts.HORAS_SERIE horas que termina en medido_en, solo con
    sus horas del mismo día (hora de Perú): lo de esa ventana que entra en el acumulado del día de la
    capa, que empieza con la lectura de las 00:00. Una hora que falte no suma.
    """
    hora = medido_en.astimezone(HORA_PERU).hour
    horas = [medido_en - timedelta(hours=k) for k in range(min(alerts.HORAS_SERIE, hora + 1))]
    return sum(serie.get(h) or 0.0 for h in horas), horas[-1]


def series_guardadas(cur, lecturas: list[tuple]) -> dict[str, dict[datetime, float]]:
    """
    {cod: {medido_en: mm}} de lectura_lluvia para las estaciones emparejadas de `lecturas` (cod,
    medido_en), en una sola consulta desde las alerts.HORAS_SERIE horas que terminan en la lectura
    más vieja; sin ninguna emparejada no consulta.
    """
    con_cod = [(cod, medido) for cod, medido in lecturas if cod]
    if not con_cod:
        return {}
    desde = min(medido for _, medido in con_cod) - timedelta(hours=alerts.HORAS_SERIE)
    cur.execute(SQL_SERIE_LLUVIA, (sorted({cod for cod, _ in con_cod}), desde))
    series: dict[str, dict[datetime, float]] = {}
    for cod, medido, mm in cur.fetchall():
        series.setdefault(cod, {})[medido] = mm
    return series


def sumas_6h(cur, lecturas: list[LecturaUmbral], parejas: dict[str, Pareja], ahora: datetime) -> dict[str, float]:
    """
    {clave: lluvia de 6 h} de las lecturas vigentes de estaciones emparejadas que tienen su serie
    completa en las 6 horas que terminan en la lectura (con la hora que esta corrida acaba de
    escribir). Las demás no van: su pp_6h queda nulo. Las viejas no se suman (nadie las muestra).
    """
    frescas = [(lec.clave, parejas[lec.clave].cod, lec.medido_en) for lec in lecturas
               if parejas[lec.clave].cod and _vigente(lec, ahora)]
    series = series_guardadas(cur, [(cod, medido) for _, cod, medido in frescas])
    out: dict[str, float] = {}
    for clave, cod, medido in frescas:
        suma = suma_serie(series.get(cod, {}), medido)
        if suma is not None:
            out[clave] = suma
    return out


def lluvia_vecinas(alerta: dict, lat, lon, vigentes: list[tuple], sumas: dict[str, float]) -> list[float]:
    """
    Lluvia en la ventana de `alerta` de las demás estaciones vigentes (filas de SQL_LLUVIA_VIGENTE)
    a alerts.RADIO_VECINAS_KM o menos: su pp_1h medido a la misma hora, o su lluvia de 6 h (sumas,
    por clave: solo la suma completa de su serie) medida hasta alerts.DESFASE_VECINAS_6H horas antes
    o después. En la de 6 h no cuenta una vecina sin la suma completa: su acumulado del día no es
    lluvia de 6 h.
    """
    if lat is None or lon is None:
        return []
    seis = alerta["ventana_h"] == 6
    desfase = timedelta(hours=alerts.DESFASE_VECINAS_6H if seis else 0)
    out = []
    for clave, _, _, _, pp1, _, _, medido, lon_v, lat_v, _ in vigentes:
        mm = sumas.get(clave) if seis else pp1
        if (clave == alerta["referencia"] or abs(medido - alerta["ts"]) > desfase or mm is None
                or lat_v is None or lon_v is None):
            continue
        if distancia_km(lat, lon, lat_v, lon_v) <= alerts.RADIO_VECINAS_KM:
            out.append(mm)
    return out


def escribir_alertas(cur, ahora: datetime,
                     dia_capa: dict[str, tuple[datetime, float | None]] | None = None) -> tuple[dict, list[str]]:
    """
    Reemplaza las alertas de lluvia con las estaciones vigentes de la BD (ver el docstring
    del módulo) -> ({"evaluadas", "alertas", "alertas_6h", "dudosas"}, avisos). None = no se
    tocaron. Va dentro de la transacción de actualizar(), con el candado tomado y después de la
    serie y del upsert. dia_capa: {clave: (medido_en, acumulado del día)} de la capa de esta
    corrida, para alerts.serie_desmiente; solo vale para la misma lectura que guarda la BD.
    """
    nada = dict.fromkeys(_SIN_EVALUAR)
    cur.execute(SQL_HAY_ALERTA_LLUVIA)
    fila = cur.fetchone()
    if not (fila and fila[0]):
        return nada, [AVISO_SIN_MIGRACION]
    cur.execute(SQL_LLUVIA_VIGENTE, (ahora - timedelta(hours=VIGENCIA_HORAS),))
    vigentes = cur.fetchall()
    evaluables = [f for f in vigentes if alerts.lluvia_evaluable(f[4], f[5])]
    # Sin ninguna evaluable no se sabe si "no pasa ninguna": se quedan las que había.
    if not evaluables:
        return {**nada, "evaluadas": 0}, [AVISO_SIN_EVALUABLES]
    # La lluvia de 6 h de cada vigente (también de las vecinas): solo la suma completa de su serie.
    series = series_guardadas(cur, [(f[10], f[7]) for f in vigentes])
    sumas: dict[str, float] = {}
    for f in vigentes:
        suma = suma_serie(series.get(f[10], {}), f[7]) if f[10] else None
        if suma is not None:
            sumas[f[0]] = suma
    nuevas, avisos, dudosas = [], [], 0
    for clave, nombre, depto, prov, pp1, u1, u6, medido, lon, lat, cod in evaluables:
        a = alerts.evaluar_lluvia_referencia(clave, nombre, prov, depto, pp1, u1, sumas.get(clave), u6, medido)
        if a is None:
            continue
        motivo = None
        if a["ventana_h"] == 6:
            # lo que la serie suma en el día dentro de la ventana no puede pasar del acumulado del día
            # de la capa (en la de 1 h el valor es la lectura misma de la capa: no hay serie que mirar)
            medido_capa, pp_dia = (dia_capa or {}).get(clave, (None, None))
            mm_dia, primera = del_dia(series[cod], medido)
            motivo = alerts.serie_desmiente(pp_dia if medido_capa == medido else None, mm_dia, primera, medido)
        motivo = motivo or alerts.lluvia_dudosa(a, lluvia_vecinas(a, lat, lon, vigentes, sumas))
        if motivo:
            dudosas += 1
            log.warning("Lluvia nacional: lectura dudosa, sin alerta: %s: %s", clave, motivo)
            avisos.append(f"lluvia dudosa, sin alerta: {clave}: {motivo}")
        else:
            nuevas.append((a, lon, lat))
    cur.execute(SQL_BORRAR_ALERTAS_LLUVIA)
    if nuevas:
        cur.executemany(SQL_ALERTA_LLUVIA, [
            (a["referencia"], a["zona"], a["detalle"], a["valor"], a["umbral"], a["ventana_h"], a["ts"], lon, lat)
            for a, lon, lat in nuevas
        ])
    return {"evaluadas": len(evaluables), "alertas": len(nuevas),
            "alertas_6h": sum(a["ventana_h"] == 6 for a, _, _ in nuevas),
            "dudosas": dudosas}, avisos


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(avisos: list[str]) -> list[str]:
    if len(avisos) <= MAX_AVISOS:
        return avisos
    return avisos[:MAX_AVISOS] + [f"... y {len(avisos) - MAX_AVISOS} avisos más"]


def recien_vaciada(ahora: datetime, descartes: list[str]) -> bool:
    """
    La capa vacía entre las 00:00 y la 01:00 de Perú: solo trae lecturas del día y a medianoche se vacía
    hasta que llegan las de las 00:00 (la corrida de las 00:00 del 19-12-2026 no encontró ninguna; a las
    00:12 ya había 24). No es una caída: las lecturas guardadas siguen vigentes y no se toca nada. Si trajo
    puntos y todos se descartaron, o si sigue vacía a la 01:00, sí es una falla.
    """
    return not descartes and ahora.astimezone(HORA_PERU).hour == 0


def actualizar(ahora: datetime | None = None) -> dict:
    """Tarea 'lluvia_nacional' (Celery la llama sin argumentos; `ahora` es para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    fallas: list[str] = []
    avisos: list[str] = []

    # 1) Descargas antes de abrir la conexión (no se deja una transacción esperando la red).
    lecturas: list[LecturaUmbral] = []
    try:
        lecturas, descartes = senamhi_umbrales.lecturas(ahora)
        lecturas = sin_repetidos(lecturas)
        avisos += [f"umbrales: {a}" for a in descartes]
        if not lecturas:
            if recien_vaciada(ahora, descartes):
                avisos.append(AVISO_CAPA_VACIADA)
            else:
                fallas.append("umbrales")
                avisos.append("umbrales: la capa no trajo ninguna estación válida")
    except Exception as e:
        log.error("Lluvia nacional: no se pudo leer la capa de umbrales: %s", _error(e))
        fallas.append("umbrales")
        avisos.append(f"umbrales: {_error(e)}")

    fechas = None
    try:
        fechas = senamhi_umbrales.fechas_lluvia_observada()
    except Exception as e:
        log.warning("Lluvia nacional: sin fecha de la lluvia observada: %s", _error(e))
        fallas.append("fechas")
        avisos.append(f"fechas: {_error(e)}")

    # Huella de los datos de prec_1. Está en la GeoServer, que responde aunque el visor no (desde Railway
    # el visor no deja conectar, 21-12-2026): sin fecha del visor dice si la capa cambió (resolver_fechas).
    huella = None
    try:
        huella = senamhi_umbrales.huella_prec_1()
    except Exception as e:
        log.warning("Lluvia nacional: sin huella de prec_1 (no se puede comprobar la fecha): %s", _error(e))
        if "fechas" not in fallas:
            fallas.append("fechas")
        avisos.append(f"fechas: huella de prec_1_all_points: {_error(e)}")

    # 2) Escritura, alertas y latido en una sola transacción, con el candado (también con la
    #    capa caída: el latido se lee y se escribe igual).
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        numeros: dict = {}
        purgadas = purgadas_serie = serie = None
        evaluacion = dict.fromkeys(_SIN_EVALUAR)
        if lecturas:
            cur.execute(SQL_ESTACIONES)
            estaciones = [EstacionRef(cod, nombre, tipo, estado, depto, float(lat), float(lon))
                          for cod, nombre, tipo, estado, depto, lat, lon in cur.fetchall()]
            parejas = emparejar(lecturas, estaciones)
            # Primero la hora de cada estación a la serie: la suma de 6 h la incluye.
            horas = filas_serie(lecturas, parejas, ahora)
            serie = 0
            if horas:
                cur.executemany(SQL_SERIE_HORA, horas)
                serie = cur.rowcount   # psycopg 3 suma las del executemany; las que ya tenían lluvia no cuentan
            sumas = sumas_6h(cur, lecturas, parejas, ahora)
            cur.execute(SQL_HAY_PP_DIA)
            fila = cur.fetchone()
            con_dia = bool(fila and fila[0])
            if not con_dia:
                avisos.append(AVISO_SIN_PP_DIA)
            cur.executemany(SQL_LLUVIA_SENAMHI_DIA if con_dia else SQL_LLUVIA_SENAMHI,
                            filas(lecturas, parejas, sumas, con_dia))
            cur.execute(SQL_PURGA, (PURGA_DIAS,))
            purgadas = cur.rowcount
            cur.execute(SQL_PURGA_SERIE, (PURGA_SERIE_DIAS, deptos_ingesta()))
            purgadas_serie = cur.rowcount
            numeros = conteo(lecturas, parejas, ahora, sumas)
            # La capa respondió, pero con todo viejo es como si no: el monitoreo se tiene que enterar.
            if numeros["vigentes"] == 0:
                fallas.append("umbrales")
                avisos.append(f"umbrales: ninguna estación tiene dato de las últimas {VIGENCIA_HORAS} h")
            elif numeros["vigentes"] * 2 < numeros["estaciones"]:
                avisos.append(f"umbrales: solo {numeros['vigentes']} de {numeros['estaciones']} estaciones "
                              f"tienen dato de las últimas {VIGENCIA_HORAS} h")
            # Alertas de lluvia: solo si la capa trajo algo vigente (una fuente caída no borra nada).
            if numeros["vigentes"] > 0:
                evaluacion, avisos_alertas = escribir_alertas(
                    cur, ahora, {lec.clave: (lec.medido_en, lec.pp_dia) for lec in lecturas})
                avisos += avisos_alertas

        # Fechas de la lluvia observada frente a las de la corrida anterior (mismo latido).
        cur.execute(SQL_LATIDO_PREVIO, (SERVICIO,))
        fila = cur.fetchone()
        previo = fila[0] if fila and isinstance(fila[0], dict) else {}
        campos_fechas, avisos_fechas = resolver_fechas(previo, fechas, huella, ahora)
        avisos += avisos_fechas

        resumen = {
            **{k: numeros.get(k) for k in ("estaciones", "vigentes", "lloviendo", "sobre_umbral")},
            **evaluacion,   # siempre las mismas claves (el frontend sabe así que el worker es nuevo)
            **{k: numeros.get(k) for k in ("cajamarca", "sin_pareja", "hora", "con_6h")},
            "serie": serie,
            "purgadas": purgadas,
            "purgadas_serie": purgadas_serie,
            **campos_fechas,
            "atribucion": senamhi_umbrales.ATRIBUCION,
            "fallas": fallas,
            "avisos": _recortar(avisos),
        }
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))

    if "umbrales" in fallas:
        # El latido ya lo registró; la excepción hace que Celery marque la tarea como fallida.
        raise RuntimeError("Lluvia nacional: la capa de umbrales de SENAMHI no respondió o no trae "
                           "lecturas recientes: " + " | ".join(avisos))
    if fallas or avisos:
        log.warning("Lluvia nacional con fallas o avisos: %s", resumen)
    else:
        log.info("Lluvia nacional: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
