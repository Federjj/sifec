"""
Conector SENAMHI — avisos hidrológicos (crecidas y descensos de ríos, por estación).

Fuente desde el 17-12-2026 (verificada en vivo el 18-12-2026; SENAMHI no la documenta): la API JSON
pública del observatorio (https://observatorio.senamhi.gob.pe, una web Angular que lee de
https://servicios.senamhi.gob.pe/api/). GET simple, sin clave. Las páginas viejas
(https://www.senamhi.gob.pe/?p=avisos-hidrologicos y ?p=avisos-detalle-hidrologicos) responden 302 a la
web nueva y ya no traen la tabla. Toda respuesta es {"status": true, "message": "Operación exitosa",
"data": ..., "trace": ..., "validations": []}; un error es status false con data null y el motivo en
message (404 "No existe un aviso hidrológico con el código 71,162 para esa estación" si el código de
estación no es el del aviso; 400 "La solicitud tiene campos inválidos" si falta un parámetro).

  - Vigentes VIGENTES_URL (~1 KB; 2 avisos el 18-12-2026): los avisos en curso, cada uno con id (el ca
    de la web vieja: 67552 sigue siendo el aviso 1169 del Mashcón), number (N.º), title, status
    ("Vigente"), startDate, endDate y emissionDate ("18/12/2026 06:00 horas", hora de Perú),
    stationCode ('220213' = Mashcón), stationName, level {code 2|3|4, name Moderada|Fuerte|Extrema,
    colorBackground, colorText; code 0 "Sin nivel"}, term ("Muy corto plazo" | "Corto plazo" |
    "Plazo extendido"), waterBody (el río), department, zoneCode, zoneName, latitude y longitude (de la
    estación).
  - Historial HISTORIAL_URL (?year=AAAA, ~1 MB): los avisos FINALIZADOS de ese año, con los mismos
    campos pero sin coordenadas (latitude y longitude en null en los 3964 de 2025 y 2026). Los
    vigentes no están ahí. El año es el de emisión y la numeración vuelve a 1 cada enero (N.º 1 del
    01-01-2026 a la 01:45); 3 avisos de fines de 2025 terminaron en enero de 2026 y están en el
    historial de 2025. 2033 avisos en 2025 y 1931 en 2026 (al 18-12); un año sin avisos responde data []
    (2027, consultado el 18-12-2026).
  - Detalle DETALLE_URL (/{id}?stationCode=...; ~6 KB): data.hydrologicalWarning {id, number,
    numberTitle "Aviso N° 1935", title, description (el párrafo oficial: "... registró un NIVEL de 7.44 m,
    ubicándose en el umbral AMARILLO.  Las potenciales áreas de afectación serían los centros poblados
    de ... y PINTOYACU. Se recomienda ..."), startDate y endDate largas ("viernes, 18 de diciembre de
    2026 a las 06:00 horas"), emissionDate corta, term, level, ascending (true si el río sube) y
    ascendingName ("Ascendente" | "Descendente"), unit ('m3/s' | 'm.s.n.m' | 'm'), lastDate, lastHour,
    lastHourValue ("7.44": lo que registró la estación), redThreshold ("9.60": el umbral rojo),
    waterBody, station, department, province, district, latitude, longitude, histogram (lecturas de los
    últimos días y umbrales) y populationCenters [{id, name, latitude, longitude}]} y data.legends
    [{code 4|3|2, name, colorBackground, colorText, danger, advice}]: qué significa cada nivel PARA ESE
    AVISO.

Lo que se arma aquí (la tabla aviso_hidrologico no cambió):
  - La lista (leer_lista; parsear_lista, sin la cuenta de los avisos que no se entendieron): los
    vigentes más los finalizados que terminaron en los últimos DIAS_LISTA días, como la lista de la web
    vieja (12 meses: 1688 avisos al 03-10-2026 contra sus 1680, que empezaba el 20-10-2025; entre 1673
    y 2167 en 2026; 1944 el 18-12-2026). Por eso bajar_lista pide el historial de este año y el del
    anterior.
  - Cada fila: ca = id, ce = stationCode (salvo en las 6 estaciones de CODIGOS_CAMBIADOS, que se guardan
    con el código de la web vieja) y ce_api = stationCode tal cual, numero, título (en mayúsculas y con
    espacios simples, como lo mostraba la web vieja: la API escribe 'SITUACiÓN' y 'SITUACIÓN ACTUAL  DEL'
    en 7 avisos), inicio_dia y fin_dia (días de Lima), duracion_h (fin - inicio en horas: así la daba la
    web vieja, verificado en los 1674 avisos que no cambiaron), nivel (level.code 2 a 4; "Sin nivel"
    (code 0, 5 avisos en dos años) queda None, como las 3 filas sin nivel de la web vieja) y url (la
    página pública del aviso en el observatorio, PAGINA_URL, con ce_api). Para la alerta del aviso
    (backend/ingesta/rios.py; no son columnas de aviso_hidrologico): inicio, fin y emision con su hora,
    el río (waterBody), la estación (stationName) y el departamento literales, y el punto de la estación
    (latitude y longitude: solo los vigentes lo traen).
  - El detalle (parsear_detalle): emision, inicio y fin (hora de Perú), valor y unidad (lastHourValue y
    unit), umbral_rojo (redThreshold), areas (la frase literal del párrafo oficial), significado_rojo (el
    danger literal de la leyenda del nivel rojo), sentido (por esa leyenda) y tendencia (por ascending).

Trampas verificadas:
  - Seis estaciones cambiaron de código con la web nueva (101 avisos de la lista vieja del 03-10-2026
    comparados con el historial por id): CODIGOS_CAMBIADOS. El resto (98 de 104 estaciones con avisos
    en 2026), y el Mashcón ('220213'), siguen igual. Los ríos se emparejan con los avisos por el código
    que guarda la BD (rio_vigilado.estacion_senamhi y rio_cauce.estaciones_senamhi, armados con la web
    vieja), así que esas seis se siguen guardando con el código viejo (FilaAviso.ce) y solo la url y el
    detalle usan el de la API (FilaAviso.ce_api). Verificado el 18-12-2026: ningún aviso de la API
    (3966 en 2025, 2026 y vigentes) trae un código viejo, cada código nuevo es de una sola estación y
    ninguno era de otra estación en la lista vieja, así que volver al viejo no confunde estaciones.
  - Vigencia: el historial no trae los vigentes y la lista de vigentes no trae los finalizados: hacen
    falta los dos. Hay dos señales, como en la web vieja: estar en la lista de vigentes y el status
    ("Vigente" o "Emitido"). Si no coinciden (un status desconocido en la lista de vigentes, uno de esa
    lista que el historial ya da por finalizado, como pasa si termina entre los dos pedidos, o un
    "Vigente" que solo está en el historial) el aviso se toma como vigente y se marca `ambiguo` (la tarea
    no apaga avisos en esa corrida). Un aviso cancelado (cancelled o status Cancelado/Anulado) nunca es
    vigente.
  - latitude y longitude vienen como número (-9.384) en los vigentes y en null en el historial; fuera del
    rango del Perú (o sin la otra) quedan None.
  - El SENTIDO del aviso (crecida o vaciante) no siempre está en el título. "INCREMENTO DEL
    CAUDAL/NIVEL" es crecida y "DESCENSO DEL NIVEL" es estiaje (sentido 'descenso': no enciende la zona
    de un río), pero "SITUACIÓN ACTUAL DEL NIVEL/CAUDAL ..." (800 avisos en 2026) no dice nada: en la
    selva casi siempre es vaciante y en la costa a veces crecida. Esos quedan 'indeterminado'
    (sentido_del_titulo: solo lo que el título dice explícito) hasta leer el detalle. Desde la migración
    alertas_verdad (18-12-2026), "SITUACIÓN ACTUAL DEL CAUDAL ..." sin un detalle que diga otra cosa es
    'crecida' (70 de 70 con detalle lo fueron); los "... DEL NIVEL ..." siguen 'indeterminado'. La regla
    completa de la BD está en sentido_del_aviso. Ahí la leyenda del nivel rojo cambia según el aviso:
    "Se espera desborde del río. Probable inundación ..." (muy corto plazo), "Probable desborde ..."
    (corto plazo), "Previsión de desborde ..." (plazo extendido) o, en una vaciante, "... mayor descenso
    en el nivel del río ... el encallamiento de naves fluviales" (sentido_del_detalle). El detalle trae
    además ascending, que coincidió con la leyenda en los 5 avisos revisados (1169 del Mashcón, 1624 del
    Napo y 1649 de Enapu Perú, los dos de vaciante, y los vigentes 1924 y 1935): es la señal más limpia,
    pero la BD fija el sentido con el título y la leyenda (trigger aviso_hidrologico_sentido), así que
    aquí solo se devuelve como tendencia para comprobar (sentido_de_la_tendencia).
  - La leyenda trae el texto de los tres niveles sea cual sea el del aviso: se guarda solo el del rojo.
  - Los avisos de la selva van por NIVEL en m.s.n.m (Napo, 1624: umbral 85.81); los de la sierra, por
    CAUDAL en m3/s (Mashcón, 1169: umbral 18.00); algunos por nivel en m (Pachitea, 1935: umbral 9.60).
  - Ante cambios de la API, mejor None que un dato equivocado: una fecha sin hora o imposible da None,
    se aceptan coma decimal y a. m./p. m., y las áreas llegan hasta "Se recomienda" (no hasta el primer
    punto, que puede ser el de "C.P."). Un aviso de la lista sin id, N.º, título, estación o fechas
    legibles se salta y se cuenta por pedido (leer_lista): uno de la lista de vigentes puede estar en
    curso, así que la tarea no apaga ningún aviso en esa corrida y lo anota como falla; los del
    historial se anotan en el latido, y la tarea comprueba que la lista no venga corta
    (backend/ingesta/rios.py MIN_FILAS). Una respuesta que no es JSON, con status false o con data de
    otro tipo es un ValueError que dice qué URL y qué cambió.

RESPALDO (leer_capa, bajar_capa): la API no responde desde fuera del Perú (21-12-2026: la conexión a
servicios.senamhi.gob.pe agota el plazo desde Railway y desde AWS São Paulo; desde el Perú responde). El
GeoServer de SENAMHI (idesep.senamhi.gob.pe) sí, y su capa CAPA_AVISOS (WFS 1.0.0 en GeoJSON, ~2 KB)
trae SOLO los avisos vigentes: el 21-12-2026, de 14:06 a 18:11 (36 lecturas cada 7 min), los mismos 2
que la API (71176 y 71148) y con el mismo nivel, con id_aviso (el id de la API), num_aviso, titulo, nivel (1 amarillo, 2
naranja, 3 rojo: el de la API menos uno) y color_text (AMARILLO, NARANJA, ROJO), fecha_hora (el inicio,
en UTC: '2026-12-21T11:00:00Z' es el startDate 21/12/2026 06:00 de la API), nom_estacion, latitud y
longitud (las de la API), nom_departamento, url_centros_pob (termina en el código de la estación; el id
del punto, 'aviso_hidro_pub.231101', también lo trae), peligro_nivel y recomendacion_nivel (la danger y
la advice de la leyenda del detalle para el nivel del aviso: iguales a las del detalle en los dos).
NO trae la fecha de fin, la emisión, el valor medido, el umbral rojo ni las áreas. Lo que se arma:
  - FilaAviso con vigente True, inicio (fecha_hora en hora de Perú), sin fin (sin_fin True; fin, emision
    y duracion_h en None) y un fin_dia provisional (el día de Lima de ahora + VENTANA_SIN_FIN, la ventana en
    que la vista aviso_hidrologico_vigente muestra un aviso sin fin): la tarea no lo inventa.
  - El código de la estación sale de url_centros_pob y tiene que coincidir con el del id del punto (si
    no, el aviso no se entiende); la tarea lo coteja además con la coordenada del catálogo.
  - El sentido: la leyenda cambia según el plazo y el sentido del aviso, y hay solo cuatro juegos
    (LEYENDAS: los 106 detalles de 2026 revisados el 21-12-2026, 40 de corto plazo, 31 de muy corto, 19
    de plazo extendido y 16 de vaciante), con textos distintos en cada nivel: el texto de cualquier nivel
    dice de qué juego es, y así cuál es la leyenda del nivel rojo (significado_rojo, la misma que guarda
    el detalle) y el sentido (sentido_del_aviso). Un texto que no es de ninguno queda en None: el sentido
    sale solo del título.
  - Un aviso que no se entiende (sin id, N.º, título, inicio con zona horaria, nivel conocido, código, o
    con el nivel y el color o los dos códigos contradiciéndose) va en vigentes_ilegibles.

Licencia: la de SENAMHI (leyenda literal ATRIBUCION de senamhi_avisos.py en todo soporte). robots.txt
(18-12-2026): servicios.senamhi.gob.pe no tiene (404: sin restricciones) y observatorio.senamhi.gob.pe
dice "Allow: /".
"""
from __future__ import annotations

import contextlib
import json
import logging
import math
import re
import time
import unicodedata
import urllib.error
import urllib.parse
from dataclasses import dataclass, replace
from datetime import date, datetime, timedelta

from . import _http
from .senamhi import HORA_PERU

log = logging.getLogger(__name__)

API = "https://servicios.senamhi.gob.pe/api/hydrology/warnings"
VIGENTES_URL = API
HISTORIAL_URL = f"{API}/history?year={{anio}}"
DETALLE_URL = f"{API}/{{ca}}?stationCode={{ce}}"
# La página pública de un aviso (la url que se guarda y muestra la web)
PAGINA_URL = "https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-hidrologicos/{ca}?stationCode={ce}"
MAX_LISTA_BYTES = 10 * 1024 * 1024    # el historial de un año pesa ~1 MB; los vigentes, ~1 KB
MAX_DETALLE_BYTES = 1024 * 1024       # cada detalle pesa ~6 KB
PAUSA_S = 1.0                         # entre pedidos a la API de SENAMHI
DIAS_LISTA = 365                      # la lista: los vigentes y los que terminaron en los últimos 12 meses

# Códigos de estación que cambiaron con la web nueva: {código de la web vieja: código de la API}.
# aviso_hidrologico.ce sigue guardando el VIEJO (FilaAviso.ce): con él se armaron rio_cauce.estaciones_senamhi
# (backend/mapas/cargar_cauces.py los lee de aviso_hidrologico y los cruza con estacion.cod) y
# rio_vigilado.estacion_senamhi, y por él emparejan las vistas rio_cauce_senal y rio_senal. Con el nuevo,
# esos ríos (Huallaga en Taruca, Amazonas en Enapu Perú, Pampas, Ica, Mala; 105 avisos en 12 meses) dejarían
# de encenderse. La url y el detalle usan el de la API (FilaAviso.ce_api). Cuando una migración pase la BD
# a los códigos nuevos (aviso_hidrologico.ce, rio_cauce.estaciones_senamhi, estacion.cod), se vacía.
CODIGOS_CAMBIADOS = {
    "203101": "212900",      # LA CAPILLA
    "213500": "213506",      # LOS MOLINOS
    "213502": "47284198",    # CHALLACA
    "240102": "47252718",    # ENAPU PERÚ (río Amazonas)
    "251001": "250900",      # PUENTE PAMPAS
    "472B730C": "230002",    # TARUCA (río Huallaga)
}
CODIGO_GUARDADO = {nuevo: viejo for viejo, nuevo in CODIGOS_CAMBIADOS.items()}   # código de la API -> el de la BD

NIVEL_NOMBRE = {"MODERADA": 2, "FUERTE": 3, "EXTREMA": 4, "AMARILLO": 2, "NARANJA": 3, "ROJO": 4}
VIGENTE = {"vigente", "emitido"}       # status de un aviso en curso
CANCELADO = {"cancelado", "anulado"}   # status de un aviso que SENAMHI dejó sin efecto
MESES = {m: i for i, m in enumerate(["enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
                                      "septiembre", "octubre", "noviembre", "diciembre"], start=1)}
MESES["setiembre"] = 9
_CODIGO = re.compile(r"[0-9A-Za-z]{1,20}")   # '220213', '472A571A'


@dataclass(frozen=True)
class FilaAviso:
    """Un aviso de la lista: uno vigente o uno finalizado en los últimos 12 meses."""
    ca: int              # id del aviso en la API (el mismo ca de la web vieja)
    ce: str              # código de la estación con el que se guarda y se empareja con los ríos ('220213' =
                         # Mashcón): el stationCode, salvo en las de CODIGOS_CAMBIADOS (el de la web vieja)
    ce_api: str          # stationCode tal como lo publica la API: el de la url y el del detalle
    numero: int          # N.º del aviso (vuelve a 1 cada enero)
    titulo: str
    vigente: bool        # en la lista de vigentes con status Vigente o Emitido (_vigencia)
    inicio_dia: date     # días de Lima
    fin_dia: date
    duracion_h: int | None
    nivel: int | None    # 2 amarillo, 3 naranja, 4 rojo; None si SENAMHI dice "Sin nivel"
    sentido: str         # 'crecida' | 'descenso' | 'indeterminado' por el título (sentido_del_titulo)
    ambiguo: bool = False  # las dos señales de vigencia no coinciden (_vigencia)
    # Para la alerta del aviso (backend/ingesta/rios.py); no son columnas de aviso_hidrologico.
    inicio: datetime | None = None     # startDate y endDate con su hora (de Perú)
    fin: datetime | None = None
    emision: datetime | None = None    # emissionDate: su año es el del aviso (la numeración vuelve a 1)
    rio: str | None = None             # waterBody literal ('PACHITEA')
    estacion: str | None = None        # stationName literal ('PUERTO INCA')
    departamento: str | None = None    # department literal ('HUANUCO')
    lat: float | None = None           # punto de la estación: solo los vigentes lo traen
    lon: float | None = None
    sin_fin: bool = False              # del respaldo (leer_capa): no se sabe cuándo termina; fin_dia es provisional
    significado_rojo: str | None = None   # del respaldo: la leyenda del nivel rojo de su juego (LEYENDAS)

    @property
    def url(self) -> str:
        return PAGINA_URL.format(ca=self.ca, ce=self.ce_api)


@dataclass(frozen=True)
class Lista:
    """Lo que baja bajar_lista, tal como viene en data (lo lee leer_lista)."""
    vigentes: list                 # VIGENTES_URL: los avisos en curso
    historial: dict[int, list]     # {año: HISTORIAL_URL}: los finalizados de ese año


def pausa() -> None:
    """Espera entre pedidos a la API de SENAMHI (las pruebas la reemplazan)."""
    time.sleep(PAUSA_S)


# ---------------------------------------------------------------------------------------
# Sentido del aviso: crecida (puede desbordar) o descenso (vaciante: el peligro es que baje)
# ---------------------------------------------------------------------------------------
SENTIDOS = ("crecida", "descenso", "indeterminado")
# Palabras de la leyenda del nivel rojo. Una vaciante: "mayor descenso en el nivel del río ...
# encallamiento de naves fluviales"; una crecida: "Se espera desborde del río. Probable inundación".
# Son las mismas que usa la función SQL aviso_hidrologico_sentido: no cambiar una sin la otra.
_LEYENDA_DESCENSO = re.compile(r"descenso|encallamiento|estiaje|vaciante", re.I)
_LEYENDA_CRECIDA = re.compile(r"desbord|inundaci", re.I)


def sentido_del_titulo(titulo: str) -> str:
    """
    'INCREMENTO DEL CAUDAL ...' (o CRECIDA) -> 'crecida'; 'DESCENSO DEL NIVEL ...' (también
    'SITUACIÓN ACTUAL DEL DESCENSO ...') -> 'descenso'; lo demás ('SITUACIÓN ACTUAL DEL NIVEL ...')
    -> 'indeterminado': el título no dice si el río sube o baja y hay que leer el detalle.
    """
    t = (titulo or "").upper()
    if "DESCENSO" in t:
        return "descenso"
    if "INCREMENTO" in t or "CRECIDA" in t:
        return "crecida"
    return "indeterminado"


def sentido_del_aviso(titulo: str, significado_rojo: str | None = None) -> str:
    """
    El sentido con el que queda el aviso en la BD: la misma regla que la función SQL
    aviso_hidrologico_sentido (migración alertas_verdad), que el trigger impone en cada escritura.
    Primero el título si es explícito (sentido_del_titulo); si no, la leyenda del nivel rojo del
    detalle (sentido_del_detalle); si tampoco decide, "SITUACIÓN ACTUAL DEL CAUDAL ..." es 'crecida';
    lo demás ('... DEL NIVEL ...'), 'indeterminado'.
    """
    por_titulo = sentido_del_titulo(titulo)
    if por_titulo != "indeterminado":
        return por_titulo
    por_leyenda = sentido_del_detalle(significado_rojo)
    if por_leyenda:
        return por_leyenda
    return "crecida" if "ACTUAL DEL CAUDAL" in (titulo or "").upper() else "indeterminado"


def sentido_del_detalle(significado_rojo: str | None) -> str | None:
    """
    Sentido según la leyenda del nivel rojo del detalle: 'descenso' si habla de descenso,
    encallamiento, estiaje o vaciante; 'crecida' si habla de desborde o inundación; None si no
    dice ninguna de las dos o dice las dos (mejor no afirmar nada que afirmar lo contrario).
    """
    s = significado_rojo or ""
    baja, sube = bool(_LEYENDA_DESCENSO.search(s)), bool(_LEYENDA_CRECIDA.search(s))
    if baja == sube:
        return None
    return "descenso" if baja else "crecida"


def sentido_de_la_tendencia(ascendente, nombre=None) -> str | None:
    """
    Sentido según la tendencia que marca SENAMHI en el detalle: ascending true -> 'crecida', false ->
    'descenso'; sin el booleano, ascendingName ('Ascendente' | 'Descendente'). None si no dice nada o
    si el booleano y el nombre se contradicen.
    """
    por_bool = ("crecida" if ascendente else "descenso") if isinstance(ascendente, bool) else None
    n = _texto(nombre).lower()
    por_nombre = "crecida" if n.startswith("ascend") else "descenso" if n.startswith("descend") else None
    if por_bool and por_nombre and por_bool != por_nombre:
        return None
    return por_bool or por_nombre


# ---------------------------------------------------------------------------------------
# Lectura de valores
# ---------------------------------------------------------------------------------------
def _texto(valor) -> str:
    """Un texto de la API con los espacios normalizados ('' si no es texto)."""
    return re.sub(r"\s+", " ", valor).strip() if isinstance(valor, str) else ""


def _entero(valor) -> int | None:
    """1935 o '1935' -> 1935; lo demás (también un booleano), None."""
    if isinstance(valor, bool):
        return None
    if isinstance(valor, int):
        return valor
    if isinstance(valor, str) and valor.strip().isdigit():
        return int(valor.strip())
    return None


def _numero(valor) -> float | None:
    """
    '30.17' -> 30.17; '1,234.5' -> 1234.5 (coma de miles, como escribe SENAMHI); '30,17' -> 30.17
    (una sola coma y ningún punto: coma decimal); un número JSON, tal cual. Lo demás (negativos,
    textos con unidad, 'S/D'), None.
    """
    if isinstance(valor, bool):
        return None
    if isinstance(valor, (int, float)):
        return float(valor) if math.isfinite(valor) and valor >= 0 else None
    if not isinstance(valor, str):
        return None
    s = valor.strip()
    if not re.fullmatch(r"\d[\d.,]*", s):
        return None
    s = s.replace(",", ".") if s.count(",") == 1 and "." not in s else s.replace(",", "")
    try:
        return float(s)
    except ValueError:   # '1.2.3'
        return None


def _nivel(nivel) -> int | None:
    """
    level {code, name} -> 2 (Moderada, amarillo), 3 (Fuerte, naranja) o 4 (Extrema, rojo); "Sin nivel"
    (code 0) u otro código, None. Sin código, por el nombre.
    """
    if not isinstance(nivel, dict):
        return None
    codigo = _entero(nivel.get("code"))
    if codigo is None:
        return NIVEL_NOMBRE.get(_texto(nivel.get("name")).upper())
    return codigo if codigo in (2, 3, 4) else None


# "18/12/2026 06:00 horas" (la lista y la emisión) o "viernes, 18 de diciembre de 2026 a las 06:00 horas"
# (inicio y fin del detalle); también "13 de Marzo de 2026 - 06:00 hrs", "del 2026" y a. m./p. m.
_HORA = r"(\d{1,2}):(\d{2})(?:\s*(?:hrs?|horas)\.?)?(?:\s*([ap])\.?\s?m\b\.?)?"
_FECHA_CORTA = re.compile(r"\b(\d{1,2})/(\d{1,2})/(\d{4})\s+" + _HORA, re.I)
_FECHA_LARGA = re.compile(r"(\d{1,2}) de (\w+) del? (\d{4})\s*(?:-|a las)\s*" + _HORA, re.I)


def _fecha(texto) -> datetime | None:
    """
    '18/12/2026 06:00 horas' o 'viernes, 18 de diciembre de 2026 a las 06:00 horas' -> 2026-12-18
    06:00 en hora de Perú. Acepta 'del 2026' y a. m./p. m. ('4:00 p.m.' -> 16:00); una fecha sin hora o
    imposible da None.
    """
    if not isinstance(texto, str):
        return None
    m = _FECHA_CORTA.search(texto)
    if m:
        d, mes, a, h, mi, ap = m.groups()
        mes = int(mes)
    else:
        m = _FECHA_LARGA.search(texto)
        if not m or m.group(2).lower() not in MESES:
            return None
        d, mes, a, h, mi, ap = m.groups()
        mes = MESES[mes.lower()]
    h = int(h)
    if ap:
        if not 1 <= h <= 12:
            return None
        h = h % 12 + (12 if ap.lower() == "p" else 0)
    try:
        return datetime(int(a), mes, int(d), h, int(mi), tzinfo=HORA_PERU)
    except ValueError:   # 31 de junio, 25:00...
        return None


# ---------------------------------------------------------------------------------------
# Descarga
# ---------------------------------------------------------------------------------------
def _motivo(e: urllib.error.HTTPError) -> str:
    """El message de SENAMHI en el cuerpo de un error HTTP ('' si no se puede leer). Cierra la respuesta."""
    try:
        cuerpo = json.loads(e.read(4096).decode("utf-8"))
        return f": {_texto(cuerpo.get('message'))[:200]}" if isinstance(cuerpo, dict) and cuerpo.get("message") else ""
    except Exception:
        return ""
    finally:
        with contextlib.suppress(Exception):
            e.close()


def _bajar_json(url: str, max_bytes: int):
    """GET a la API con reintentos (_http) -> el JSON leído. Un 4xx sale como ValueError con el motivo."""
    try:
        crudo = _http.con_reintentos(_http.get_bytes, url, max_bytes)
    except urllib.error.HTTPError as e:
        if 400 <= e.code < 500:
            raise ValueError(f"SENAMHI respondió HTTP {e.code} a {url}{_motivo(e)}") from e
        raise
    try:
        return json.loads(crudo.decode("utf-8"))
    except (UnicodeDecodeError, ValueError) as e:
        raise ValueError(f"La respuesta de {url} no es JSON ({len(crudo)} bytes): ¿cambió la API de SENAMHI?") from e


def _datos(respuesta, url: str, tipo: type):
    """El data de una respuesta de la API, validado: {status: true, data: <tipo>}; si no, ValueError."""
    if not isinstance(respuesta, dict) or "status" not in respuesta:
        raise ValueError(f"La respuesta de {url} no tiene la forma de la API de SENAMHI (status, message, data)")
    if respuesta["status"] is not True:
        raise ValueError(f"SENAMHI respondió status {respuesta['status']!r} a {url}: "
                         f"{_texto(respuesta.get('message'))[:200] or 'sin mensaje'}")
    datos = respuesta.get("data")
    if not isinstance(datos, tipo):
        raise ValueError(f"La respuesta de {url} trae data de tipo {type(datos).__name__} (se esperaba "
                         f"{tipo.__name__}): ¿cambió la API de SENAMHI?")
    return datos


def leer(texto: bytes | str, url: str, tipo: type):
    """El data validado de una respuesta guardada (bytes o texto JSON): lo mismo que hace la descarga."""
    try:
        respuesta = json.loads(texto)
    except ValueError as e:
        raise ValueError(f"La respuesta de {url} no es JSON: ¿cambió la API de SENAMHI?") from e
    return _datos(respuesta, url, tipo)


# ---------------------------------------------------------------------------------------
# Lista
# ---------------------------------------------------------------------------------------
def _estado(item: dict) -> str:
    """'vigente' (status Vigente o Emitido), 'cancelado' (cancelled o status Cancelado/Anulado) u 'otro'."""
    s = _texto(item.get("status")).lower()
    if item.get("cancelled") is True or s in CANCELADO:
        return "cancelado"
    return "vigente" if s in VIGENTE else "otro"


def _vigencia(en_vigentes: str | None, en_historial: str | None) -> tuple[bool, bool]:
    """
    (vigente, ambiguo) con las dos señales de la API: estar en la lista de vigentes y el status (_estado
    del aviso en la lista de vigentes y en el historial; None si no está ahí). Cancelado no es vigente.
    Vigente si cualquiera de las dos lo dice: si SENAMHI cambia una, el aviso no se apaga; ambiguo si no
    coinciden (la tarea no apaga ninguno en esa corrida).
    """
    if "cancelado" in (en_vigentes, en_historial):
        return False, False
    if en_vigentes is None:                      # solo en el historial: lo normal es 'otro' (Finalizado)
        return (True, True) if en_historial == "vigente" else (False, False)
    return True, any(e not in (None, "vigente") for e in (en_vigentes, en_historial))


def _campos(item: dict) -> dict:
    """Los campos indispensables de un aviso de la API, leídos; None el que falta o no se entiende."""
    ca, numero = _entero(item.get("id")), _entero(item.get("number"))
    ce = _texto(item.get("stationCode"))
    return {"id": ca if ca and ca > 0 else None, "number": numero if numero and numero > 0 else None,
            "title": _texto(item.get("title")).upper() or None, "startDate": _fecha(item.get("startDate")),
            "endDate": _fecha(item.get("endDate")), "stationCode": ce if _CODIGO.fullmatch(ce) else None}


def _coordenada(valor, minimo: float, maximo: float) -> float | None:
    """latitude o longitude de la API: un número (o texto con punto decimal) dentro del rango del Perú; si no, None."""
    if isinstance(valor, bool):
        return None
    if isinstance(valor, str):
        try:
            valor = float(valor.strip())
        except ValueError:
            return None
    if not isinstance(valor, (int, float)) or not math.isfinite(valor):
        return None
    return float(valor) if minimo <= valor <= maximo else None


def _fila(item) -> tuple[FilaAviso, str] | None:
    """(fila sin la vigencia, _estado) de un aviso de la API; None si le falta algo indispensable (_campos)."""
    if not isinstance(item, dict):
        return None
    c = _campos(item)
    if None in c.values():
        return None
    inicio, fin, ce_api = c["startDate"], c["endDate"], c["stationCode"]
    horas = (fin - inicio).total_seconds() / 3600
    lat, lon = _coordenada(item.get("latitude"), -19.0, 0.5), _coordenada(item.get("longitude"), -82.0, -68.0)
    fila = FilaAviso(ca=c["id"], ce=CODIGO_GUARDADO.get(ce_api, ce_api), ce_api=ce_api, numero=c["number"],
                     titulo=c["title"], vigente=False, inicio_dia=inicio.date(), fin_dia=fin.date(),
                     duracion_h=round(horas) if horas >= 0 else None, nivel=_nivel(item.get("level")),
                     sentido=sentido_del_titulo(c["title"]), inicio=inicio, fin=fin,
                     emision=_fecha(item.get("emissionDate")), rio=_texto(item.get("waterBody")) or None,
                     estacion=_texto(item.get("stationName")) or None,
                     departamento=_texto(item.get("department")) or None,
                     lat=lat if lon is not None else None, lon=lon if lat is not None else None)
    return fila, _estado(item)


def _ilegible(item, posicion: int) -> str:
    """Un aviso que no se entendió, para el latido: su id (o su posición en la lista) y qué campos fallaron."""
    if not isinstance(item, dict):
        return f"el {posicion}.º de la lista: no es un objeto"
    c = _campos(item)
    faltan = [k for k, v in c.items() if v is None]
    quien = f"id {c['id']}" if c["id"] else f"el {posicion}.º de la lista"
    return f"{quien}: sin {', '.join(faltan)} legible{'s' if len(faltan) > 1 else ''}"


@dataclass(frozen=True)
class ListaLeida:
    """Lo que sale de leer_lista: las filas y los avisos que no se entendieron, por pedido."""
    filas: list[FilaAviso]
    vigentes_ilegibles: list[str]   # los de la lista de vigentes (_ilegible): pueden seguir en curso
    historial_ilegibles: int        # cuántos del historial (finalizados) se saltaron


def leer_lista(lista: Lista, hoy: date) -> ListaLeida:
    """
    Filas de la lista: los vigentes y los finalizados que terminaron en los últimos DIAS_LISTA días
    (`hoy`: día de Lima); un id repetido se toma una vez (el de la lista de vigentes manda en los datos).
    Un aviso que no se entiende se salta (no rompe el resto) y se cuenta por pedido: los de la lista de
    vigentes van uno por uno, porque cualquiera de ellos puede estar en curso (la tarea no apaga ningún
    aviso en esa corrida); los del historial, con la cuenta.
    """
    desde = hoy - timedelta(days=DIAS_LISTA)
    historial: dict[int, tuple[FilaAviso, str]] = {}
    vigentes: dict[int, tuple[FilaAviso, str]] = {}
    historial_ilegibles = 0
    for _, items in sorted(lista.historial.items()):
        for item in items:
            leida = _fila(item)
            if leida is None:
                historial_ilegibles += 1
            else:
                historial[leida[0].ca] = leida
    vigentes_ilegibles: list[str] = []
    for posicion, item in enumerate(lista.vigentes, start=1):
        leida = _fila(item)
        if leida is None:
            vigentes_ilegibles.append(_ilegible(item, posicion))
        else:
            vigentes[leida[0].ca] = leida
    if vigentes_ilegibles or historial_ilegibles:
        log.warning("Avisos hidrológicos SENAMHI: se saltaron avisos que no se entienden: %d de la lista de "
                    "vigentes (%s) y %d del historial", len(vigentes_ilegibles), "; ".join(vigentes_ilegibles) or "-",
                    historial_ilegibles)
    out: list[FilaAviso] = []
    for ca in historial.keys() | vigentes.keys():
        fila, en_vigentes = vigentes[ca] if ca in vigentes else (historial[ca][0], None)
        en_historial = historial[ca][1] if ca in historial else None
        if en_vigentes is None and fila.fin_dia < desde:
            continue                             # terminó hace más de 12 meses
        vigente, ambiguo = _vigencia(en_vigentes, en_historial)
        out.append(replace(fila, vigente=vigente, ambiguo=ambiguo))
    return ListaLeida(filas=sorted(out, key=lambda f: f.ca, reverse=True), vigentes_ilegibles=vigentes_ilegibles,
                      historial_ilegibles=historial_ilegibles)


def parsear_lista(lista: Lista, hoy: date) -> list[FilaAviso]:
    """Las filas de leer_lista (sin la cuenta de los avisos que no se entendieron)."""
    return leer_lista(lista, hoy).filas


def bajar_lista(hoy: date | None = None) -> Lista:
    """
    Los vigentes y el historial de este año y del anterior (`hoy`: día de Lima; la lista cubre 12 meses):
    tres pedidos en serie y con pausa (~2 MB en total). Una respuesta rara es un ValueError.
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    vigentes = _datos(_bajar_json(VIGENTES_URL, MAX_LISTA_BYTES), VIGENTES_URL, list)
    historial: dict[int, list] = {}
    for anio in (hoy.year, hoy.year - 1):
        pausa()
        url = HISTORIAL_URL.format(anio=anio)
        historial[anio] = _datos(_bajar_json(url, MAX_LISTA_BYTES), url, list)
    return Lista(vigentes=vigentes, historial=historial)


# ---------------------------------------------------------------------------------------
# Detalle
# ---------------------------------------------------------------------------------------
# "Las potenciales áreas de afectación serían los centros poblados de ..." hasta la frase que le
# sigue en el párrafo oficial ("Se recomienda ..."), no hasta el primer punto ("C.P. ...").
_AREAS = re.compile(r"(Las (?:potenciales )?[áa]reas\b.{0,80}?(?:afectaci[oó]n|afectadas).{0,3000}?)\s*"
                    r"(?=Se recomienda|El SENAMHI|Cuerpo de Agua|\Z)", re.I | re.S)
CLAVES_DETALLE = ("numero", "nivel", "emision", "inicio", "fin", "valor", "unidad", "areas", "umbral_rojo",
                  "significado_rojo", "sentido", "tendencia")


def _leyenda_roja(leyendas) -> str | None:
    """El danger literal de la leyenda del nivel rojo (code 4, Extrema); None si no viene."""
    for ley in leyendas if isinstance(leyendas, list) else []:
        if isinstance(ley, dict) and (_entero(ley.get("code")) == 4
                                      or _texto(ley.get("name")).upper() in ("EXTREMA", "ROJO")):
            return _texto(ley.get("danger")) or None
    return None


def parsear_detalle(datos) -> dict:
    """
    Datos del aviso en el data de su detalle (bajar_detalle): numero (N.º del aviso, para comprobar que
    es el pedido), nivel (2 a 4), emision, inicio, fin (hora de Perú), valor y unidad (lo que registró la
    estación), areas (literal), umbral_rojo, significado_rojo (literal de la leyenda del nivel rojo),
    sentido ('crecida' | 'descenso' según esa leyenda, o None; sentido_del_detalle) y tendencia (lo mismo
    según ascending; sentido_de_la_tendencia). Las claves que no se encuentran quedan en None.
    """
    aviso = datos.get("hydrologicalWarning") if isinstance(datos, dict) else None
    if not isinstance(aviso, dict):
        return dict.fromkeys(CLAVES_DETALLE)
    significado = _leyenda_roja(datos.get("legends"))
    areas = _AREAS.search(_texto(aviso.get("description")))
    unidad = _texto(aviso.get("unit"))
    return {
        "numero": _entero(aviso.get("number")),
        "nivel": _nivel(aviso.get("level")),
        "emision": _fecha(aviso.get("emissionDate")),
        "inicio": _fecha(aviso.get("startDate")),
        "fin": _fecha(aviso.get("endDate")),
        "valor": _numero(aviso.get("lastHourValue")),
        "unidad": unidad if 0 < len(unidad) <= 12 else None,
        "areas": areas.group(1).strip() if areas else None,
        "umbral_rojo": _numero(aviso.get("redThreshold")),
        "significado_rojo": significado,
        "sentido": sentido_del_detalle(significado),
        "tendencia": sentido_de_la_tendencia(aviso.get("ascending"), aviso.get("ascendingName")),
    }


def bajar_detalle(ca: int, ce: str) -> dict:
    """El data del detalle de un aviso (~6 KB): {hydrologicalWarning, legends}. Lo lee parsear_detalle."""
    if not _CODIGO.fullmatch(str(ce)):
        raise ValueError(f"Código de estación inesperado: {ce!r}")
    url = DETALLE_URL.format(ca=int(ca), ce=ce)
    return _datos(_bajar_json(url, MAX_DETALLE_BYTES), url, dict)


# ---------------------------------------------------------------------------------------
# Respaldo: la capa de avisos vigentes del GeoServer de SENAMHI (ver el docstring del módulo)
# ---------------------------------------------------------------------------------------
GEOSERVER = "https://idesep.senamhi.gob.pe/geoserver/ows"
CAPA_AVISOS = "g_dbphisis:aviso_hidro_pub"
CAPA_URL = GEOSERVER + "?" + urllib.parse.urlencode({"service": "WFS", "version": "1.0.0", "request": "GetFeature",
                                                     "typeName": CAPA_AVISOS, "outputFormat": "application/json"})
MAX_CAPA_BYTES = 1024 * 1024    # 2 avisos pesan ~2,2 KB (52 a la vez en 2026: ~60 KB)
INTENTOS_CAPA = 2               # solo se llega aquí después de que la API no respondió: no hay tiempo para tres
NIVEL_CAPA = {1: 2, 2: 3, 3: 4}                       # nivel de la capa -> el de la API (2 amarillo ... 4 rojo)
COLOR_CAPA = {"AMARILLO": 2, "NARANJA": 3, "ROJO": 4}
# La vista aviso_hidrologico_vigente muestra un aviso sin fin hasta 3 h después de su visto_en: su fin_dia
# provisional es el día de Lima de ahora + esto (a las 23:30 ya es el de mañana).
VENTANA_SIN_FIN = timedelta(hours=3)
# Los cuatro juegos de leyendas (danger de los niveles 4, 3 y 2) de los 106 detalles de 2026 (21-12-2026).
LEYENDAS = (
    ("corto plazo", "crecida", {
        4: "Probable desborde del río. Posible inundación en zonas pobladas y agrícolas más bajas, erosión de "
           "márgenes y afectación en infraestructura dentro del ámbito directo o cercano al río.",
        3: "Probables condiciones de riesgo para actividades en el río y zonas aledañas con posible erosión de "
           "márgenes y afectación en infraestructura dentro del ámbito directo o cercano al río.",
        2: "Probables condiciones que podrían afectar las actividades en el río y zonas aledañas."}),
    ("muy corto plazo", "crecida", {
        4: "Se espera desborde del río. Probable inundación en zonas pobladas y agrícolas más bajas, erosión de "
           "márgenes y afectación en infraestructura dentro del ámbito directo o cercano al río.",
        3: "Se esperan condiciones de riesgo para actividades en el río y zonas aledañas, con probable erosión de "
           "márgenes y afectación en infraestructura dentro del ámbito directo o cercano al río.",
        2: "Se esperan condiciones que podrían afectar las actividades en el río y zonas aledañas."}),
    ("plazo extendido", "crecida", {
        4: "Previsión de desborde del río y erosión en los márgenes. Posible inundación en zonas pobladas y "
           "agrícolas más bajas; afectación en infraestructura dentro del ámbito directo o cercano al río.",
        3: "Previsión de condiciones de riesgo para actividades en el río y zonas aledañas; posible erosión de "
           "márgenes y afectación de infraestructura dentro del ámbito directo o cercano al río.",
        2: "Previsión de condiciones que podrían afectar las actividades en el río y zonas aledañas."}),
    ("plazo extendido", "descenso", {
        4: "Indica condiciones donde se esperan limitaciones en el transporte fluvial ocasionado por el "
           "avistamiento de rocas y obstáculos debido a un mayor descenso en el nivel del río, que puede generar "
           "daños y el encallamiento de naves fluviales.",
        3: "Indica condiciones del río con tendencia descendente en su nivel.",
        2: "Indica condiciones normales del río con la posibilidad de descenso en su nivel."}),
)


def _plano(texto) -> str:
    """Para comparar leyendas: NFC, minúsculas, espacios simples y sin el punto final."""
    return _texto(unicodedata.normalize("NFC", texto) if isinstance(texto, str) else texto).casefold().rstrip(" .")


_JUEGO_DE = {_plano(t): textos[4] for _, _, textos in LEYENDAS for t in textos.values()}


def leyenda_roja(peligro) -> str | None:
    """
    La leyenda del nivel rojo del juego (LEYENDAS) al que pertenece `peligro` (el texto de la leyenda de
    cualquier nivel: peligro_nivel de la capa); None si no es de ninguno conocido.
    """
    return _JUEGO_DE.get(_plano(peligro))


def _inicio_utc(valor) -> datetime | None:
    """'2026-12-21T11:00:00Z' -> 2026-12-21 06:00 de Perú; None sin zona horaria o si no se entiende."""
    if not isinstance(valor, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?(Z|[+-]\d{2}:?\d{2})",
                                                    valor.strip()):
        return None
    try:
        dt = datetime.fromisoformat(valor.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    return dt.astimezone(HORA_PERU)


def _codigo_final(texto) -> str | None:
    """El último tramo de una url ('.../cenpoblado/asignado/231101') o de un id ('aviso_hidro_pub.231101')."""
    t = _texto(texto)
    resto = re.split(r"[/.]", t.rstrip("/"))[-1] if t else ""
    return resto if _CODIGO.fullmatch(resto) else None


def _fila_capa(feature, ahora: datetime, posicion: int) -> FilaAviso | str:
    """Un aviso de la capa -> FilaAviso; si no se entiende, el motivo (para vigentes_ilegibles)."""
    p = feature.get("properties") if isinstance(feature, dict) else None
    if not isinstance(p, dict):
        return f"el {posicion}.º de la capa: sin propiedades"
    ca, numero = _entero(p.get("id_aviso")), _entero(p.get("num_aviso"))
    quien = f"id {ca}" if ca else f"el {posicion}.º de la capa"
    titulo, inicio = _texto(p.get("titulo")).upper(), _inicio_utc(p.get("fecha_hora"))
    nivel = NIVEL_CAPA.get(_entero(p.get("nivel")))
    color = _texto(p.get("color_text")).upper()
    de_url, del_id = _codigo_final(p.get("url_centros_pob")), _codigo_final(feature.get("id"))
    faltan = [n for n, v in (("id_aviso", ca and ca > 0), ("num_aviso", numero and numero > 0), ("titulo", titulo),
                             ("fecha_hora", inicio), ("nivel", nivel), ("código de estación", de_url or del_id))
              if not v]
    if faltan:
        return f"{quien}: sin {', '.join(faltan)} legible{'s' if len(faltan) > 1 else ''}"
    if color and COLOR_CAPA.get(color) != nivel:
        return f"{quien}: el nivel {p.get('nivel')!r} y el color {color!r} no coinciden"
    if de_url and del_id and de_url != del_id:
        return f"{quien}: la url es de la estación {de_url} y el punto de la {del_id}"
    ce_api = de_url or del_id
    lat, lon = _coordenada(p.get("latitud"), -19.0, 0.5), _coordenada(p.get("longitud"), -82.0, -68.0)
    rojo = leyenda_roja(p.get("peligro_nivel"))
    fin_dia = max((ahora + VENTANA_SIN_FIN).astimezone(HORA_PERU).date(), inicio.date())
    return FilaAviso(ca=ca, ce=CODIGO_GUARDADO.get(ce_api, ce_api), ce_api=ce_api, numero=numero, titulo=titulo,
                     vigente=True, inicio_dia=inicio.date(), fin_dia=fin_dia, duracion_h=None, nivel=nivel,
                     sentido=sentido_del_titulo(titulo), inicio=inicio,
                     estacion=_texto(p.get("nom_estacion")) or None,
                     departamento=_texto(p.get("nom_departamento")) or None,
                     lat=lat if lon is not None else None, lon=lon if lat is not None else None,
                     sin_fin=True, significado_rojo=rojo)


def leer_capa(cuerpo: bytes | str, ahora: datetime) -> ListaLeida:
    """
    La capa de avisos vigentes (CAPA_AVISOS) -> ListaLeida con los legibles (todos vigentes y sin fin) y los
    que no se entienden en vigentes_ilegibles (historial_ilegibles 0: la capa no trae historial). Un id
    repetido se toma una vez. ValueError si no es JSON o no es una FeatureCollection (el GeoServer responde
    200 con un ServiceExceptionReport en XML cuando falla). Una capa vacía se devuelve vacía: decidir si eso
    es "ningún aviso" le toca a la tarea.
    """
    try:
        datos = json.loads(cuerpo.decode("utf-8") if isinstance(cuerpo, bytes) else cuerpo)
    except (ValueError, UnicodeDecodeError) as e:
        raise ValueError(f"La capa {CAPA_AVISOS} no devolvió JSON: ¿cambió el GeoServer de SENAMHI?") from e
    if not isinstance(datos, dict) or datos.get("type") != "FeatureCollection" \
            or not isinstance(datos.get("features"), list):
        raise ValueError(f"La capa {CAPA_AVISOS} no devolvió una FeatureCollection: ¿cambió el GeoServer de SENAMHI?")
    # totalFeatures es lo que la consulta encontró: con menos elementos la respuesta vino recortada (un tope
    # de la GeoServer) y un aviso que falta se apagaría.
    total = datos.get("totalFeatures")
    if type(total) is int and total > len(datos["features"]):
        raise ValueError(f"La capa {CAPA_AVISOS} devolvió {len(datos['features'])} de {total} avisos: la respuesta "
                         "vino recortada")
    filas: dict[int, FilaAviso] = {}
    ilegibles: list[str] = []
    for posicion, feature in enumerate(datos["features"], start=1):
        fila = _fila_capa(feature, ahora, posicion)
        if isinstance(fila, str):
            ilegibles.append(fila)
        else:
            filas.setdefault(fila.ca, fila)
    if ilegibles:
        log.warning("Avisos hidrológicos SENAMHI: la capa %s trae avisos que no se entienden: %s", CAPA_AVISOS,
                    "; ".join(ilegibles))
    return ListaLeida(filas=sorted(filas.values(), key=lambda f: f.ca, reverse=True), vigentes_ilegibles=ilegibles,
                      historial_ilegibles=0)


def bajar_capa(ahora: datetime | None = None) -> ListaLeida:
    """La capa de avisos vigentes (una petición de ~2 KB, INTENTOS_CAPA intentos), leída con leer_capa."""
    crudo = _http.con_reintentos(_http.get_bytes, CAPA_URL, MAX_CAPA_BYTES, intentos=INTENTOS_CAPA)
    return leer_capa(crudo, ahora or datetime.now(HORA_PERU))
