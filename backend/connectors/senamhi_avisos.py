"""
Conector SENAMHI — avisos oficiales como áreas sombreadas (polígonos por nivel).

Desde el 17-12-2026 la web pública de SENAMHI es una aplicación Angular
(https://observatorio.senamhi.gob.pe) que lee sus datos de una API JSON pública
(https://servicios.senamhi.gob.pe/api/: GET simple, sin clave, responde
{"status": true, "message": null, "trace": null, "data": ...}). Las páginas viejas
(https://www.senamhi.gob.pe/?p=aviso-meteorologico y las de cada aviso) responden 302 al
observatorio: la tabla HTML y la página de avisos vigentes que se leían antes ya no existen.

Dos productos:
  1. Avisos meteorológicos (lluvia, temperatura, viento...):
     - Lista (tabla_avisos): GET /api/risks/weather-warnings, los emitidos y vigentes (~3,5 kB):
       [{id 29471, number 528, year 2026, title "LLUVIA EN LA SELVA", status "Emitido"|"Vigente",
       cancelled false, emissionDate "17/12/2026 16:53 horas", startDate "19/12/2026 00:00 horas",
       endDate "21/12/2026 23:59 horas", durationHours 72, level {code 2|3|4, name "Moderada"|
       "Fuerte"|"Extrema", colorBackground, colorText}}].
     - Detalle (detalle, textos): GET /api/risks/weather-warnings/{id} (de 9 a 73 kB):
       data.weatherWarning con description (el párrafo general "El SENAMHI informa que...", del
       que sale la intensidad, "de ligera a fuerte intensidad", y si menciona descargas
       eléctricas) y maps, uno por día: [{mapNumber 1.., description (la lluvia esperada por
       subregión: "entre 30 y 45 mm/día en la selva centro..."), date "sábado, 19 de diciembre
       de 2026", level, cancelled, finished, downloads.geojson (la URL del WFS de ese mapa),
       departments}]. Además data.legends (el peligro y el consejo de cada nivel; no se usa).
     - Polígonos: WFS de la GeoServer de IDESEP (GeoJSON, sin key), g_aviso:view_aviso con
       viewparams=qry:{nro}_{mapa}_{año}. Los mapas salen del detalle; de su downloads.geojson, si
       es el WFS de ese aviso, mapa y año, solo se toma el cql_filter, y la URL se arma con
       nuestros parámetros (url_wfs_de_api). Si el detalle no responde, un mapa por día de
       vigencia con la URL armada, como antes de la API (mapas_wfs).
  2. Aviso de lluvia acumulada en 24 h: g_prono_pp_24h:view_aviso24h (WFS), sin parámetros
     (siempre el último). Rige 24 h desde las 13:00 de Lima de su 'fecha' (Aviso N°265 del
     22-09-2026: "Fecha de inicio: ... 13:00 horas", "Duración: 24 hrs"). La web nueva no lo
     cambió; su enlace viejo (URL_AVISO_24H) redirige a
     https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/aviso-lluvias-intensas-24h.

Enlace de cada aviso (Aviso.url): https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/
avisos-meteorologicos/{id}.

Niveles: Nivel 1 = sin aviso (cubre el resto del país: se excluye con cql_filter, pesa ~2 MB),
Nivel 2 = amarillo ("Moderada"), Nivel 3 = naranja ("Fuerte"), Nivel 4 = rojo ("Extrema").

Trampas verificadas (18-12-2026: 10 avisos en la lista y 1386 en los históricos de 2024 a 2026):
  - Las fechas de la API son hora de Perú ("17/12/2026 16:53 horas"). Aviso.inicio y Aviso.fin
    son las fechas de Perú de startDate y endDate (fin inclusive), como en la tabla de antes; la
    hora exacta de cada día sale del WFS. De los 528 avisos de 2026, 412 empiezan a las 00:00 y
    89 a las 10:00; 524 terminan a las 23:59. Duran de 16 a 96 h (hasta 4 días de calendario; de
    2024 a 2026, de 10 a 96 h) y durationHours siempre cuadra con esas fechas.
  - emissionDate siempre es del año del aviso ('year'); el inicio y el fin, a lo sumo del
    siguiente: el 469 de 2025 rige del 1 al 2 de enero de 2026 y su WFS es qry:469_1_2025. Un
    aviso con una fecha de otro año (más de uno de diferencia: un "31/12/9999" de relleno) o que
    dura más de MAX_MAPAS días va a `problemas`: con esas fechas no se puede calcular su vigencia.
  - La URL de downloads.geojson filtra cod_even<>13, no el Nivel 1: tal cual, el mapa 1 del 528
    pesa 2,3 MB en vez de 88 kB y trae un polígono que no es aviso. De ella solo se usa ese
    cql_filter, si es una comparación simple (sin paréntesis, OR ni funciones), con
    "AND nivel<>'Nivel 1'"; los demás parámetros son los nuestros (WFS 1.0.0, GeoJSON), así que
    un srsName, maxFeatures, bbox o version que SENAMHI agregue a su enlace de descarga no
    cambia lo que se guarda. cod_even 13 son los avisos de incendios forestales: comparten la capa
    y los números 1 a 10 de cada año (emitidos de julio a diciembre: 9 en 2024, 9 en 2025 y 10 en
    2026), así que areas_de_features los descarta siempre (la URL armada no los filtra).
  - 'finished' de cada mapa no dice si su día ya pasó (false en los días pasados del 516): marca
    un mapa reemplazado por otro aviso (es el pub 5 del WFS en 64 de 65 mapas, ver el respaldo).
    Con la API no se usa: el reemplazo sale del título (Aviso.actualiza). Un mapa con cancelled
    se salta.
  - Un aviso cancelado ya no dice "(AVISO CANCELADO)" en el título: viene con cancelled true y
    status "Cancelado" (106, 425, 430 y 455 de 2026). Se mira también el título, por si acaso.
  - Una actualización ("... (ACTUALIZACIÓN DEL AVISO 515)") sale con otro número; el original
    puede seguir vigente a la vez (32 casos en la web vieja, todos solapados) o salir cancelado
    (el 425, actualizado por el 426): Aviso.actualiza dice a cuál reemplaza. Las extensiones
    ("EXTENSIÓN DEL AVISO N") continúan al original, no lo reemplazan.
  - La lista trae solo los emitidos y vigentes; el histórico (GET /api/risks/weather-warnings/
    history?year=2026, ~180 kB, no se usa) trae los finalizados y cancelados, sin los de la
    lista: entre los dos cubren del 1 al 528 sin huecos. En 2025 y 2026 no hubo una sola hora
    sin algún aviso emitido o vigente sin cancelar (como mínimo 1, p. ej. el 11-01-2026 a las
    00:00; 2 en cada día), así que no se leen como "no hay avisos" ni una lista vacía ni una cuyos
    avisos ya terminaron todos (finalizados, o con su fin pasado: una respuesta vieja de un
    caché): van a `problemas` y la tarea no borra lo guardado. Un cancelado que no terminó sí
    cuenta: su cancelación tiene que borrar lo guardado. También va a `problemas` un aviso que no
    se entiende o con un estado desconocido (ni Emitido, Vigente, Cancelado ni Finalizado) que aún
    no termina: si SENAMHI renombra un campo, un aviso en curso no debe leerse como "ya no está".
    Un aviso repetido en la lista (mismo año y número) se lee una vez; si las copias no
    coinciden, también va a `problemas`.
  - Los textos vienen sin HTML, a veces con espacios dobles ("El domingo 20  de diciembre"): se
    normalizan los espacios y se quitan solo etiquetas bien formadas (<b>, </p>), por si
    llegaran: un "<20 mm/día" literal se conserva.
  - El WFS de un aviso puede traer registros duplicados con fechas erróneas (el 374 de 2026 traía
    su juego de septiembre y otro igual con fechas de agosto y el mismo fecha_emi): se filtra por
    fech_ini contra las fechas de inicio y fin de la lista.
  - Las fechas del WFS vienen en UTC (05:00Z = 00:00 en Lima; fech_fin 04:59:59Z = 23:59:59).
  - El año en viewparams hace falta: los números se reinician cada año.
  - La GeoServer es intermitente y a veces lenta (de 1 a 16 s por petición): con_reintentos.
  - Si la GeoServer falla, responde un XML de excepción con HTTP 200: no es JSON y se trata
    como falla (ValueError), no como "sin polígonos". Un mapa de un aviso vigente sin
    polígonos válidos también es falla: no se sabe si el aviso terminó o si el WFS aún no lo
    publica.
  - La vista de 24 h sin filtro siempre trae el Nivel 1 (el resto del país): la respuesta
    filtrada vacía se confirma con una consulta liviana (solo nivel y fecha, ~1 kB).

Peticiones a la API en una corrida de la tarea: la lista (tabla_avisos, que además olvida lo de la
corrida anterior), el detalle de cada aviso que se vuelve a bajar (mapas_wfs) y, si a alguno le
falta un texto, el de cada aviso no cancelado de la lista (textos). Cada respuesta se guarda
CACHE_API_S: un detalle se pide una vez aunque lo usen textos() y mapas_wfs(). Una petición que se
cuelga cuesta hasta ~126 s (peor_s: 3 intentos de 10 s para conectar y 30 s para leer, con 2 y 4 s de
espera), así que tras MAX_FALLAS_DETALLE fallas de red de los detalles en una corrida no se piden más:
sus mapas se arman y sus textos quedan para la próxima. Lo que llega al latido: si falla el detalle
del aviso enlazado, falla textos() y la tarea anota "textos oficiales: ..."; los demás detalles que
fallan, la lista que no responde para los textos y los mapas armados porque el detalle no respondió
se anotan en parciales() (la tarea los pone en el latido sin contarlos como fallas: los polígonos son
los mismos, la URL armada es la de antes de la API, y los textos que faltan se reintentan cada
REFRESCO_HORAS de backend/ingesta/avisos.py). Sin el detalle tampoco se tienen los departamentos
que SENAMHI nombra en cada mapa: la tarea se queda con los de las estaciones.

Plazo de la corrida: la tarea tiene que escribir antes de su soft limit, así que fija hasta cuándo
pueden terminar sus pedidos (plazo_pedidos). Uno que colgado terminaría después no se empieza
(SinTiempo: el aviso queda como falla y lo guardado se conserva), y los departamentos de
view_aviso_aux de un aviso del respaldo no se piden si no dejarían tiempo para su primer mapa. Los
pedidos livianos del respaldo van con INTENTOS_LIVIANO (~82 s colgados).

Respaldo sin la API (tabla_respaldo). Desde fuera del Perú la API no deja conectar (21-12-2026: desde
Railway, en EE. UU., y desde AWS São Paulo la conexión agota el plazo), pero la GeoServer de IDESEP sí
responde. Si la lista de la API falla, la tarea arma la tabla desde g_aviso:view_aviso con consultas
livianas (CAMPOS_LIVIANOS, sin geometría: ~250 bytes por fila), hasta MAX_CONSULTAS (número, mapa) por
pedido (typeName, propertyName y viewparams repetidos: con 60 la URL mide 6,7 kB, con 80 da HTTP 400),
en serie y de un solo año por pedido (las filas no dicen el año). Lo verificado el 21-12-2026 contra el
histórico de la API (GET /api/risks/weather-warnings/history?year=2023..2026 y la lista: 1695 avisos,
numerados sin huecos y en el orden de su emisión; la GeoServer tiene filas de 1694, falta el 115 de 2024):
  - Números: se lee hacia arriba desde el mayor guardado del año, de a LOTE_NUMEROS números enteros
    (mapas 1 a MAX_MAPAS), hasta SEGUIDOS vacíos seguidos. Sin ninguno guardado (base vacía, un worker
    detenido días, el año nuevo), antes se sondea una ESCALERA de números y se afina entre el último
    escalón con filas y el siguiente (mapas 1 y 2: al 28 y al 159 de 2023 y al 120 de 2024 les falta el
    mapa 1). Después se leen enteros los VENTANA números de debajo del último (el aviso más viejo aún en
    curso estuvo a lo sumo 13 números atrás) y los guardados; uno de esos que vino vacío se pide otra
    vez (una respuesta vacía no es una cancelación) y, si sigue vacío, la tarea conserva lo guardado. El
    año anterior se lee también hasta el 10 de enero o si quedan avisos suyos guardados. El 21-12-2026,
    desde esta red: 4 pedidos en 6 s con la base al día y 7 en 11 s sin nada guardado, con los mismos 9
    avisos que la lista de la API (tema, nivel, inicio y fin). Topes: MAX_PEDIDOS_RESPALDO pedidos y
    MAX_S_RESPALDO segundos. Solo cuentan los mapas cuyo día no terminó (Aviso.mapas_vistos).
  - pub va en cada fila y es el mismo en todo un mapa salvo en 18 mapas con 1 y 3. De 4175 mapas
    meteorológicos de 2023 a 2026: 3925 solo con 3, 143 solo con 1, 4 con 2, 20 con 4 y 65 con 5 (el 4
    y el 5 nunca se mezclan con otro valor).
      3  publicado. 2: publicándose (el 531 de 2026 pasó de 1 a 2 a las 17:29 del 21-12-2026, la hora de
         su emisión en la API, y a 3 a los 3 minutos; los mapas de los avisos 14 y 15 de 2026 quedaron
         en 2). En un mapa con 1 y 3 valen las filas 3 (las 1 traían fechas de otro aviso).
      1  sin la marca de publicado: los borradores (el 21-12-2026 los avisos 530, 531 y 532 estuvieron
         de 50 a 110 min en 1 antes de su emisión en la API, a las 17:22, 17:29 y 17:57; el 530 tuvo un
         mapa que terminaba antes de empezar y desapareció 12 min) y también mapas de avisos ya
         publicados (41 avisos con todos sus mapas así, p. ej. el 484 de 2026; solo 11 de ellos traen
         bien su fecha_emi). Un aviso solo con filas 1 vale si está guardado o si hay uno posterior con
         filas 2 a 5 (se publican en orden); si no, puede ser un borrador (TablaAvisos.sin_confirmar):
         la tarea lo muestra cuando empieza su día o si sigue así unas horas. Ninguno quedó sin
         publicarse: los números de la API no tienen huecos, y de los 41 publicados solo con filas 1,
         7 fueron de 2026 (1, 181, 231, 297, 334, 483 y 484).
      4  cancelado: todos los mapas de los 9 avisos cancelados de 2023 a 2026 (100 y 208 de 2023; 71,
         157 y 172 de 2024; 106, 425, 430 y 455 de 2026) y de ningún otro. En el detalle de la API es
         maps[].cancelled (20 de 20 mapas).
      5  mapa reemplazado por otro aviso: 34 avisos (12, 11, 5 y 6 de 2023 a 2026). De las 27
         actualizaciones que dicen "(ACTUALIZACIÓN DEL AVISO N)", 24 originales tienen 5 (2 tienen 4 y
         al 290 de 2023 le quitaron las filas); otros 10 sin un título que lo diga, a veces solo en un
         mapa (el 3 del 81 y del 451 de 2026). Es maps[].finished del detalle (64 de 65 mapas). Se trata
         como Aviso.actualiza: el mapa deja de mostrarse cuando los avisos posteriores del mismo tema que
         cubren su día ya están en el mapa (Aviso.reemplazados; la tarea lo decide).
  - Tipo y título provisional: manda cod_even; cod_fen solo si cod_even es 0, 99 u otro sin tipo.
    Contra los títulos oficiales de los 1694 avisos (combinaciones aviso-código): cod_even 1
    PRECIPITACIONES (370, todos de lluvia), 2 DESCENSO DE TEMPERATURA (237), 3 INCREMENTO DE VIENTO (381;
    26 dicen además FRIAJE), 4 FRIAJE (42), 5 NEVADA (14), 6 INCREMENTO DE TEMPERATURA (378), 7 LLOVIZNA
    (16) y 8 LLUVIA (246; casi siempre en la selva, no siempre); con cod_even 0 o 99, cod_fen 1
    PRECIPITACIONES (15), 2 LLUVIA (5), 5 INCREMENTO DE TEMPERATURA (5), 7 DESCENSO DE TEMPERATURA (2) y
    10 INCREMENTO DE VIENTO (3 de 4); el único cod_even 10 (con cod_fen 7) fue un DESCENSO DE
    TEMPERATURA. Así, que el aviso sea o no de lluvia (lo único que usa el semáforo) coincide con el
    título oficial en los 1694, y el tema entero en 1693 (tema_de_titulo lee "INCREMENTO DE VIENTO ...
    FRIAJE" como viento; el único que no, el 105 de 2023, tiene cod_even 3 y un título de temperatura):
    así los reemplazos del mismo tema y el tema guardado no cambian cuando vuelve la API. cod_fen solo
    no sirve: (1, 2), (1, 3) y (1, 6) no son de lluvia. Un código fuera de la tabla da un aviso de tipo
    desconocido (tema 'otro', no cuenta para el semáforo): va a `problemas`. El título es el del tipo
    más MARCA_PROVISIONAL (sin región: no se inventa) y el enlace, la lista de avisos del observatorio
    (PAGINA_LISTA). Un aviso ya guardado conserva su título,
    enlace, emisión y textos; cuando la API vuelve, la tarea vuelve a bajar los de título provisional.
  - Fechas: el mapa m empieza el día inicio + m - 1 (en los 4032 mapas con filas 2 a 5). El inicio es
    el que dan más mapas; un mapa que no cuadra se deja fuera. fecha_emi es la emisión de la API en 1599
    de 1601 avisos sin filas 1, pero no siempre en las filas 1 (en 24 de los 55 avisos con filas 1 y con
    marca es otra): se toma la de las filas con marca y, si no es verosímil, la emisión queda vacía. Un
    aviso solo con filas 1 queda sin emisión: de los 41 así, 11 traen la de la API y 15 otra que pasa
    por verosímil (el 484 de 2026 dice 19-11 y se emitió el 23-11).
  - Departamentos: g_aviso:view_aviso_aux (sin geometría) nombra en cada mapa los mismos departamentos
    que el detalle de la API (47 de 47 mapas de 17 avisos de lluvia): se pide para los de lluvia y los
    de tipo desconocido (_mapas_respaldo). Si falla, quedan los de las estaciones, como sin el detalle.
  - Falla (ValueError: la tarea marca 'tabla') si ningún número trae filas. Van a `problemas` (la tarea
    marca 'tabla incompleta' y no borra lo guardado): un pedido fallido o cortado por los topes, un aviso
    de lluvia o de tipo desconocido con un mapa que no se entiende, uno sin ninguna fecha legible
    emitido hace menos de 10 días (1619 de los 1631 avisos publicados terminan a lo sumo 7 días después
    de su fecha_emi), que no quede ningún aviso sin terminar y que el último emitido sea de hace más de
    MAX_DIAS_SIN_AVISO días (de 2023 a 2026 pasaron a lo sumo 4 días seguidos sin uno nuevo).

robots.txt (18-12-2026): servicios.senamhi.gob.pe no tiene (404: sin restricciones),
observatorio.senamhi.gob.pe dice "User-agent: * / Allow: /" e idesep.senamhi.gob.pe no tiene.

Licencia (https://www.senamhi.gob.pe/?p=terminos-condiciones, sigue en línea): uso libre, con o
sin fines de lucro, sin comercializar la información, y con la leyenda literal ATRIBUCION en todo
soporte. Los polígonos simplificados y los textos en lenguaje claro deben rotularse como "basado
en el aviso de SENAMHI" (con enlace al original), no como el aviso oficial.
"""
from __future__ import annotations

import html
import http.client
import json
import logging
import re
import unicodedata
import urllib.error
import urllib.parse
from collections import Counter
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta, timezone
from time import monotonic
from typing import NamedTuple

from . import _http
from .senamhi import HORA_PERU

log = logging.getLogger(__name__)

# Leyenda literal que exigen los términos de uso de SENAMHI "en todo tipo de soporte".
ATRIBUCION = (
    "Información recopilada y trabajada por el Servicio Nacional de Meteorología e Hidrología "
    "del Perú. El uso que se le da a esta información es de mi (nuestra) entera responsabilidad"
)

WEB = "https://www.senamhi.gob.pe/"
URL_AVISO_24H = f"{WEB}?p=aviso-24H"

API = "https://servicios.senamhi.gob.pe/api"
API_AVISOS = f"{API}/risks/weather-warnings"            # lista; + "/{id}": detalle
OBSERVATORIO = "https://observatorio.senamhi.gob.pe"
PAGINA_AVISO = f"{OBSERVATORIO}/gestion-riesgo-desastres/avisos-meteorologicos/"   # + id
_HOST_OBSERVATORIO = urllib.parse.urlparse(OBSERVATORIO).netloc
_RUTA_AVISO = re.compile(r"/gestion-riesgo-desastres/avisos-meteorologicos/(\d+)/?")

GEOSERVER = "https://idesep.senamhi.gob.pe/geoserver"
WFS_AVISO = f"{GEOSERVER}/g_aviso/ows"
WFS_24H = f"{GEOSERVER}/g_prono_pp_24h/ows"
CAPA_AVISO = "g_aviso:view_aviso"
CAPA_AUX = "g_aviso:view_aviso_aux"     # departamentos y provincias de cada mapa, sin geometría
CAPA_24H = "g_prono_pp_24h:view_aviso24h"
SIN_NIVEL_1 = "nivel<>'Nivel 1'"
INCENDIO = 13                            # cod_even de los avisos de incendios forestales (misma capa)
# pub de view_aviso (ver el respaldo en el docstring): 2 y 3 publicado, 1 sin la marca (borradores y
# algunos publicados), 4 cancelado, 5 reemplazado por otro aviso.
PUB_PUBLICADO = (2, 3)
PUB_SIN_MARCA, PUB_CANCELADO, PUB_REEMPLAZADO = 1, 4, 5

MAX_API_BYTES = 2 * 1024 * 1024      # la lista pesa ~3,5 kB y un detalle de 9 a 73 kB
MAX_WFS_BYTES = 30 * 1024 * 1024     # un mapa filtrado pesa de 0,1 a 1,4 MB
MAX_LIVIANO_BYTES = 1024 * 1024      # la vista de 24 h con solo nivel y fecha pesa ~1 kB
MAX_MAPAS = 5                        # un mapa por día; los avisos duran de 1 a 5 días
HORA_INICIO_24H = time(13, 0)        # el aviso de 24 h rige desde las 13:00 de Lima
MAX_GENERAL = 2000                   # caracteres del párrafo general (hoy de 220 a 700)
MAX_TEXTO_DIA = 1500                 # caracteres del párrafo de un día (hoy de 100 a 400)
CACHE_API_S = 30 * 60                # lo bajado de la API sirve para una corrida (dura minutos)
MAX_FALLAS_DETALLE = 2               # fallas de red de los detalles tras las que la corrida no pide más
INTENTOS_LIVIANO = 2                 # pedidos livianos del respaldo: la tabla y los departamentos de cada mapa

NIVEL_COLOR = {2: "amarillo", 3: "naranja", 4: "rojo"}
# status de la API (con plano()) -> estado de Aviso. Cancelado y Finalizado se tratan aparte.
_ESTADO = {"EMITIDO": "emitido", "VIGENTE": "vigente"}
_CANCELADO, _FINALIZADO = "CANCELADO", "FINALIZADO"
_ACTUALIZACION = re.compile(r"\(ACTUALIZACION DEL AVISO\D*0*(\d+)\)")   # sobre plano(titulo)
# '17/12/2026 16:53 horas' (también sin la hora, con segundos o sin 'horas')
_FECHA_HORA = re.compile(r"\s*(\d{1,2})/(\d{1,2})/(\d{4})(?:\s+(\d{1,2}):(\d{2})(?::\d{2})?)?(?:\s*horas?)?\s*", re.I)
_ETIQUETA = re.compile(r"</?[A-Za-z][^<>]*>")   # <b>, </p>, <br/>; no "<20 mm/día ... >40"
# Un cql_filter que se acepta de la API: comparaciones de un campo con un número o un texto sin
# comillas dentro ("cod_even<>13"), unidas con AND. Solo puede achicar la consulta.
_COMPARACION_CQL = re.compile(r"\s*[A-Za-z_]\w*\s*(?:<>|<=|>=|=|<|>)\s*(?:-?\d+(?:\.\d+)?|'[^']*')\s*", re.A)

# Respuestas de la API de esta corrida (URL -> (momento, bytes)), momentos de las fallas de red
# de los detalles, fallas parciales para el latido y el plazo de los pedidos (un momento de _reloj;
# None: sin plazo): ver nueva_corrida, _bajar_json, detalle, parciales y plazo_pedidos.
_reloj = monotonic
_cache_api: dict[str, tuple[float, bytes]] = {}
_fallas_detalle: list[float] = []
_parciales: list[str] = []
_hasta: float | None = None


@dataclass
class Aviso:
    """Un aviso meteorológico emitido o vigente de la lista de la API (o de tabla_respaldo)."""
    numero: int
    anio: int
    titulo: str
    estado: str          # 'emitido' | 'vigente' (un cancelado: 'vigente' si ya empezó)
    emision: date | None  # fecha de Perú (None: el respaldo no la sabe)
    inicio: date         # fecha de Perú
    fin: date            # fecha de Perú (inclusive: el aviso termina a las 23:59 de ese día)
    nivel: int | None    # nivel máximo del aviso según la lista (2, 3 o 4)
    url: str | None = None          # página pública del aviso en el observatorio
    id_api: int | None = None       # id del aviso en la API (su detalle)
    cancelado_api: bool = False     # la API lo da por cancelado (cancelled o status "Cancelado"; pub 4)
    # Solo del respaldo (None y vacíos con la API), y solo los mapas cuyo día no terminó: los que se
    # piden al WFS (publicados o sin la marca, que cuadran con el inicio), los que SENAMHI dio por
    # reemplazados (pub 5), cada uno con los avisos posteriores (año, número) del mismo tema que
    # cubren su día, y los cancelados (pub 4) de un aviso que sigue.
    mapas_vistos: tuple[int, ...] | None = None
    reemplazados: dict[int, tuple[tuple[int, int], ...]] = field(default_factory=dict)
    mapas_cancelados: tuple[int, ...] = ()

    @property
    def tema(self) -> str:
        return tema_de_titulo(self.titulo)

    @property
    def provisional(self) -> bool:
        """Título armado por el respaldo con el tipo del aviso (no es el oficial)."""
        return MARCA_PROVISIONAL in self.titulo

    @property
    def cancelado(self) -> bool:
        """Cancelado según la API o según el título (la web vieja agregaba "(AVISO CANCELADO)")."""
        return self.cancelado_api or "CANCELAD" in plano(self.titulo)

    @property
    def actualiza(self) -> tuple[int, int] | None:
        """
        (año, número) del aviso que esta actualización reemplaza: '(ACTUALIZACIÓN DEL AVISO
        373)' -> (2026, 373). Los números se reinician cada año y una actualización siempre
        lleva un número mayor que su original: si no es así, el original es del año anterior.
        """
        m = _ACTUALIZACION.search(plano(self.titulo))
        n = int(m.group(1)) if m else None
        if n is None or n == self.numero:
            return None
        return (self.anio if n < self.numero else self.anio - 1, n)

    @property
    def inicio_utc(self) -> datetime:
        return datetime.combine(self.inicio, time(0, 0), HORA_PERU).astimezone(timezone.utc)

    @property
    def fin_utc(self) -> datetime:
        return datetime.combine(self.fin + timedelta(days=1), time(0, 0), HORA_PERU).astimezone(timezone.utc)

    @property
    def mapas(self) -> int:
        """
        Un mapa por día de vigencia (el 528, del 19 al 21 de diciembre, tiene los mapas 1 a 3).
        Es la cuenta de respaldo: con el detalle de la API mandan sus mapas (mapas_wfs).
        """
        return max(1, min(MAX_MAPAS, (self.fin - self.inicio).days + 1))


@dataclass
class TablaAvisos:
    avisos: list[Aviso]            # emitidos y vigentes (y los cancelados que la lista aún traiga)
    filas: int                     # avisos que trajo la lista (en el respaldo, números con filas)
    problemas: list[str] = field(default_factory=list)   # avisos que no se entendieron, lista vacía
    # Solo del respaldo: lo que va al latido sin ser falla, los avisos solo con filas pub 1 después
    # del último publicado (pueden ser borradores: la tarea decide cuándo mostrarlos) y lo que no se
    # entendió de cada uno ((año, número) -> problemas: lo son si la tarea lo muestra).
    notas: list[str] = field(default_factory=list)
    sin_confirmar: list[Aviso] = field(default_factory=list)
    problemas_sin_confirmar: dict[tuple[int, int], list[str]] = field(default_factory=dict)


@dataclass
class Area:
    """Polígonos de un mismo nivel en un mismo mapa (día) de un aviso."""
    tipo: str                  # 'meteorologico' | 'lluvia24h'
    anio: int
    numero: int | None         # None en lluvia24h
    mapa: int
    nivel: int                 # 2, 3 o 4
    inicio: datetime           # UTC
    fin: datetime              # UTC
    geometrias: list[dict] = field(default_factory=list)   # geometrías GeoJSON (EPSG:4326)
    # Departamentos que el detalle de la API nombra en el mapa de esta área (MapaAviso.departamentos;
    # son del mapa, no del nivel). None sin el detalle (mapas armados) y en lluvia24h.
    departamentos_api: tuple[str, ...] | None = None


@dataclass
class TextoAviso:
    """Textos oficiales de un aviso (su detalle en la API), literales, en texto plano."""
    general: str | None                                    # 'El SENAMHI informa que...'
    dias: dict[int, str] = field(default_factory=dict)     # número de mapa -> párrafo de ese día


@dataclass
class MapaAviso:
    """Un mapa (un día) de un aviso, según su detalle en la API."""
    mapa: int                        # mapNumber: 1 = primer día
    cancelado: bool = False
    url_wfs: str | None = None       # downloads.geojson tal como vino (no se pide: ver url_wfs_de_api)
    # departments[].name tal como vienen ('HUANUCO', 'MADRE DE DIOS', 'CALLAO'): los departamentos que
    # toca el mapa, en cualquier nivel. None si el mapa no trae la lista.
    departamentos: tuple[str, ...] | None = None


@dataclass
class DetalleAviso:
    """Lo que se usa del detalle de un aviso en la API: sus textos y sus mapas."""
    id_api: int
    numero: int
    anio: int
    texto: TextoAviso
    mapas: list[MapaAviso] = field(default_factory=list)   # ordenados por número de mapa


# ---------------------------------------------------------------------------------------
# Utilidades
# ---------------------------------------------------------------------------------------
def plano(texto: str) -> str:
    """Mayúsculas sin tildes: 'Nevada, precipitación' -> 'NEVADA, PRECIPITACION'."""
    sin_tildes = unicodedata.normalize("NFKD", texto).encode("ascii", "ignore").decode()
    return sin_tildes.upper()


def tema_de_titulo(titulo: str) -> str:
    """
    'lluvia' | 'temperatura' | 'viento' | 'otro', según el título del aviso. "INCREMENTO DE VIENTO EN
    LA SELVA - DÉCIMO FRIAJE" es de viento (cod_even 3, como su título provisional): 26 avisos de 2023 a
    2026; ningún título dice a la vez VIENTO y TEMPERATURA.
    """
    t = plano(titulo)
    if re.search(r"PRECIPITAC|LLUVIA|LLOVIZNA|NIEVE|NEVADA|GRANIZ", t):
        return "lluvia"
    if "VIENTO" in t and "TEMPERATURA" not in t:
        return "viento"
    if re.search(r"TEMPERATURA|FRIAJE|HELADA|CALOR", t):
        return "temperatura"
    return "otro"


def _texto(fragmento) -> str:
    """
    Texto plano de un campo de la API: sin etiquetas HTML bien formadas ni entidades y sin
    espacios dobles. Un '<' o '>' suelto es texto ("<20 mm/día") y se conserva; las entidades
    se resuelven después de quitar las etiquetas, así que un "&lt;b&gt;" queda como "<b>".
    """
    if not isinstance(fragmento, str):
        return ""
    return re.sub(r"\s+", " ", html.unescape(_ETIQUETA.sub(" ", fragmento))).strip()


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _entero(valor) -> int | None:
    """528 o '528' -> 528; None si no es un entero positivo (un bool tampoco cuenta)."""
    if isinstance(valor, bool):
        return None
    if isinstance(valor, str) and re.fullmatch(r"\s*[0-9]+\s*", valor):
        valor = int(valor)
    return valor if isinstance(valor, int) and valor > 0 else None


def _codigo(valor) -> int | None:
    """Un código del WFS: '06', 6 o '6' -> 6; '00' -> 0; None si no es un entero de hasta 4 cifras."""
    if isinstance(valor, bool):
        return None
    if isinstance(valor, str) and re.fullmatch(r"\s*[0-9]{1,4}\s*", valor):
        return int(valor)
    return valor if isinstance(valor, int) and 0 <= valor < 10_000 else None


def fecha_hora_api(valor) -> datetime | None:
    """'17/12/2026 16:53 horas' (hora de Perú) -> datetime con zona horaria; None si no se entiende."""
    m = _FECHA_HORA.fullmatch(valor) if isinstance(valor, str) else None
    if not m:
        return None
    dia, mes, anio, hora, minuto = m.groups()
    try:
        return datetime(int(anio), int(mes), int(dia), int(hora or 0), int(minuto or 0), tzinfo=HORA_PERU)
    except ValueError:   # 31/02/2026, 25:00
        return None


def _fecha_utc(valor) -> datetime | None:
    """'2026-09-23T05:00:00Z' -> datetime en UTC; None si no se entiende."""
    if not isinstance(valor, str) or not valor.strip():
        return None
    try:
        dt = datetime.fromisoformat(valor.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    return (dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)).astimezone(timezone.utc)


def _fecha(valor) -> date | None:
    """'2026-09-22Z' (fecha de GeoServer) -> date; None si no se entiende."""
    if not isinstance(valor, str):
        return None
    try:
        return date.fromisoformat(valor.strip()[:10])
    except ValueError:
        return None


def _nivel(valor) -> int | None:
    """'Nivel 3' -> 3; None si no es 2, 3 o 4."""
    m = re.search(r"(\d)", str(valor or ""))
    n = int(m.group(1)) if m else None
    return n if n in NIVEL_COLOR else None


def nueva_corrida() -> None:
    """
    Olvida las respuestas de la API, las fallas de los detalles, las fallas parciales guardadas y el
    plazo de los pedidos. tabla_avisos lo llama: la tarea empieza cada corrida por la lista, así que
    nada pasa de una corrida a otra.
    """
    _cache_api.clear()
    _fallas_detalle.clear()
    _parciales.clear()
    plazo_pedidos(None)


class SinTiempo(Exception):
    """Un pedido que no se empezó: colgado (peor_s) terminaría después del plazo de la corrida."""


SIN_TIEMPO_POLIGONOS = "no se pidió: colgado no dejaría tiempo para los polígonos antes del plazo de la corrida"


def peor_s(intentos: int | None = None) -> float:
    """
    Lo que puede tardar un pedido con `intentos` (None: los de _http.con_reintentos) si el servidor
    acepta la conexión y no responde: CONECTAR_S y TIMEOUT por intento y las esperas de 2, 4... s entre
    uno y otro. 126 s con 3 intentos y 82 s con 2.
    """
    n = _http.INTENTOS if intentos is None else intentos
    return n * (_http.CONECTAR_S + _http.TIMEOUT) + sum(2 ** i for i in range(1, n))


def plazo_pedidos(segundos: float | None) -> None:
    """
    Desde ahora, los pedidos de la corrida tienen `segundos` para terminar: uno que colgado terminaría
    después no se empieza (SinTiempo). None: sin plazo. Lo fija la tarea, que tiene que escribir antes
    de su soft limit.
    """
    global _hasta
    _hasta = None if segundos is None else _reloj() + segundos


def _cabe(*intentos: int | None) -> bool:
    """Si caben antes del plazo de la corrida pedidos con esos intentos, uno detrás del otro y colgados."""
    return _hasta is None or _reloj() + sum(peor_s(n) for n in intentos) <= _hasta


def _pedir(url: str, max_bytes: int, intentos: int | None = None) -> bytes:
    """GET con reintentos (_http.con_reintentos) si cabe antes del plazo de la corrida; si no, SinTiempo."""
    if not _cabe(intentos):
        raise SinTiempo(f"no se pidió: colgado tardaría hasta {peor_s(intentos):.0f} s y al plazo de la corrida le "
                        f"quedan {max(0.0, _hasta - _reloj()):.0f} s")
    n = _http.INTENTOS if intentos is None else intentos
    return _http.con_reintentos(_http.get_bytes, url, max_bytes, intentos=n)


def parciales() -> list[str]:
    """
    Lo que falló en esta corrida sin frenar nada (detalles de otros avisos para los textos, la lista
    para los textos, mapas armados porque el detalle no respondió), en una línea cada cosa, para el
    latido de la tarea. Se vacía con nueva_corrida.
    """
    return list(_parciales)


def _guardada(url: str) -> bytes | None:
    """La respuesta de la API a `url` en esta corrida (de hace menos de CACHE_API_S), o None."""
    guardada = _cache_api.get(url)
    return guardada[1] if guardada and _reloj() - guardada[0] < CACHE_API_S else None


def _bajar_json(url: str):
    """
    GET a la API de SENAMHI (con reintentos y tope de tamaño) -> JSON decodificado. La respuesta
    se guarda CACHE_API_S: en una corrida, la lista y cada detalle se piden una vez aunque los
    lean tabla_avisos, textos y mapas_wfs. Las fallas no se guardan (ver detalle).
    """
    datos = _guardada(url)
    if datos is None:
        datos = _pedir(url, MAX_API_BYTES)
        ahora = _reloj()
        for vieja in [u for u, (t, _) in _cache_api.items() if ahora - t >= CACHE_API_S]:
            del _cache_api[vieja]
        _cache_api[url] = (ahora, datos)
    try:
        return json.loads(datos)
    except ValueError as e:   # una página HTML (mantenimiento, redirección) o un JSON cortado
        raise ValueError(f"La API de SENAMHI no devolvió JSON ({url}): {datos[:200]!r}") from e


def _falla_de_red(e: Exception) -> bool:
    """Una falla que con_reintentos reintenta (timeout, 5xx, conexión cortada): pudo costar hasta peor_s()."""
    if isinstance(e, urllib.error.HTTPError):
        return not 400 <= e.code < 500
    return isinstance(e, (OSError, http.client.IncompleteRead))


def _datos(respuesta, que: str):
    """El 'data' de una respuesta de la API ({"status": true, "data": ...}); ValueError si no."""
    if not isinstance(respuesta, dict) or "status" not in respuesta or "data" not in respuesta:
        claves = sorted(respuesta)[:10] if isinstance(respuesta, dict) else type(respuesta).__name__
        raise ValueError(f"La API de SENAMHI cambió de forma ({que}): se esperaba {{status, data}} y vino {claves}")
    if respuesta["status"] is not True:
        raise ValueError(f"La API de SENAMHI respondió status {respuesta['status']!r} ({que}): "
                         f"{str(respuesta.get('message'))[:200]}")
    return respuesta["data"]


# ---------------------------------------------------------------------------------------
# 1) Qué avisos están emitidos o vigentes (lista de la API)
# ---------------------------------------------------------------------------------------
def _aviso_de_item(item, hoy: date) -> Aviso | None:
    """
    Aviso de un elemento de la lista; None si ya terminó (Finalizado, o un estado desconocido
    con la fecha de fin pasada). ValueError si un aviso que puede seguir en curso no se entiende
    o si sus fechas no pueden ser las de un aviso: de otro año (más de uno de diferencia con
    'year') o más de MAX_MAPAS días de vigencia (en 2024-2026, hasta 96 h).
    """
    if not isinstance(item, dict):
        raise ValueError(f"no es un objeto: {str(item)[:80]}")
    id_api, numero, anio = _entero(item.get("id")), _entero(item.get("number")), _entero(item.get("year"))
    titulo = _texto(item.get("title"))
    estado = plano(item["status"]).strip() if isinstance(item.get("status"), str) else None
    cancelado = item.get("cancelled")
    emision, inicio, fin = (fecha_hora_api(item.get(k)) for k in ("emissionDate", "startDate", "endDate"))
    if estado == _FINALIZADO:
        return None
    faltan = [nombre for nombre, valor in (("id", id_api), ("number", numero), ("year", anio), ("title", titulo),
                                          ("status", estado), ("cancelled", isinstance(cancelado, bool) or None),
                                          ("emissionDate", emision), ("startDate", inicio), ("endDate", fin))
              if not valor]
    if faltan:
        if fin is not None and fin.date() < hoy and abs(fin.year - (anio or hoy.year)) <= 1:
            return None   # ya terminó: da igual lo que le falte (un "01/01/0001" no es un fin)
        raise ValueError(f"sin {', '.join(faltan)} legible")
    if any(abs(f.year - anio) > 1 for f in (emision, inicio, fin)):
        # un "31/12/9999" de relleno: la tarea no podría ni calcular su fin en UTC
        raise ValueError(f"fechas que no son de un aviso de {anio}: emitido el {item['emissionDate']}, "
                         f"del {item['startDate']} al {item['endDate']}")
    if fin.date() < inicio.date():
        raise ValueError(f"termina ({item['endDate']}) antes de empezar ({item['startDate']})")
    if fin - inicio > timedelta(days=MAX_MAPAS):
        raise ValueError(f"dura más de {MAX_MAPAS} días: del {item['startDate']} al {item['endDate']}")
    if cancelado or estado == _CANCELADO:
        cancelado, estado = True, "vigente" if inicio.date() <= hoy else "emitido"
    elif estado in _ESTADO:
        estado = _ESTADO[estado]
    elif fin.date() < hoy:
        return None
    else:
        raise ValueError(f"estado desconocido {item['status']!r} y termina el {fin.date()}")
    nivel = _entero(item["level"].get("code")) if isinstance(item.get("level"), dict) else None
    return Aviso(numero=numero, anio=anio, titulo=titulo, estado=estado, emision=emision.date(),
                 inicio=inicio.date(), fin=fin.date(), nivel=nivel if nivel in NIVEL_COLOR else None,
                 url=f"{PAGINA_AVISO}{id_api}", id_api=id_api, cancelado_api=cancelado)


def parse_lista(respuesta, hoy: date | None = None) -> TablaAvisos:
    """
    Avisos de la lista de la API (GET /api/risks/weather-warnings, ya decodificada). `hoy` es la
    fecha de Perú (por defecto, la actual). Falla (ValueError) si la respuesta no tiene la forma
    de la API o si 'data' no es una lista: una respuesta cambiada no se confunde con "no hay
    avisos". Van a `problemas` los avisos que no se entienden, los de fechas imposibles, los de
    estado desconocido que aún no terminan, las copias distintas de un mismo aviso, la lista
    vacía y la que no trae ningún aviso sin terminar (ver las trampas del módulo); la tarea
    entonces no borra lo guardado. Los finalizados se saltan; los cancelados vienen con
    cancelado=True y cuentan como avisos sin terminar.
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    datos = _datos(respuesta, "lista de avisos")
    if not isinstance(datos, list):
        raise ValueError(f"La lista de avisos de SENAMHI no es una lista: {type(datos).__name__}")
    avisos: dict[tuple[int, int], Aviso] = {}
    problemas: list[str] = []
    for i, item in enumerate(datos):
        try:
            aviso = _aviso_de_item(item, hoy)
        except ValueError as e:
            nro = _entero(item.get("number")) if isinstance(item, dict) else None
            problemas.append(f"aviso {nro or f'#{i + 1} de la lista'}: {e}")
            continue
        if aviso is None:
            continue
        previo = avisos.setdefault((aviso.anio, aviso.numero), aviso)
        if previo != aviso:   # el mismo aviso dos veces, con otros datos: no se sabe cuál vale
            problemas.append(f"aviso {aviso.numero}: repetido en la lista con otros datos (ids {previo.id_api} "
                             f"y {aviso.id_api}); se usa el primero")
    if not datos:
        problemas.append("la lista de avisos vino vacía: en 2025 y 2026 nunca faltó un aviso emitido o "
                         "vigente, así que no se lee como 'no hay avisos'")
    elif not problemas and not any(a.fin >= hoy for a in avisos.values()):
        problemas.append(f"la lista trae {len(datos)} avisos y todos ya terminaron (finalizados o con fin "
                         f"antes del {hoy}): no se lee como 'no hay avisos'")
    return TablaAvisos(avisos=list(avisos.values()), filas=len(datos), problemas=problemas)


def tabla_avisos(hoy: date | None = None) -> TablaAvisos:
    """
    Avisos meteorológicos emitidos y vigentes (la lista de la API: ~3,5 kB). Es lo primero que
    pide la tarea en cada corrida: olvida lo guardado de la anterior (nueva_corrida).
    """
    nueva_corrida()
    return parse_lista(_bajar_json(API_AVISOS), hoy)


# ---------------------------------------------------------------------------------------
# 2) Detalle de cada aviso: textos oficiales y mapas
# ---------------------------------------------------------------------------------------
def _departamentos(valor) -> tuple[str, ...] | None:
    """
    Nombres de departments de un mapa ([{"id": "10", "name": "HUANUCO", ...}]), sin repetir y en su
    orden; None si no es una lista o no trae ningún nombre legible (no se sabe cuáles toca).
    """
    if not isinstance(valor, list):
        return None
    nombres = [" ".join(d["name"].split()) for d in valor if isinstance(d, dict) and isinstance(d.get("name"), str)]
    return tuple(dict.fromkeys(n for n in nombres if n)) or None


def parse_detalle(respuesta) -> DetalleAviso:
    """
    Textos y mapas de un aviso (GET /api/risks/weather-warnings/{id}, ya decodificado). Falla
    (ValueError) si la respuesta no tiene la forma de la API o si le faltan el id, el número, el
    año o la lista de mapas. Los mapas sin mapNumber se saltan; si dos traen el mismo, gana el
    primero. Los textos se recortan a MAX_GENERAL y MAX_TEXTO_DIA. De cada mapa se guardan además
    los departamentos que nombra (departments: los del mapa entero, no los de cada nivel).
    """
    datos = _datos(respuesta, "detalle de aviso")
    aviso = datos.get("weatherWarning") if isinstance(datos, dict) else None
    if not isinstance(aviso, dict):
        raise ValueError("El detalle de aviso de SENAMHI no trae 'weatherWarning'")
    id_api, numero, anio = _entero(aviso.get("id")), _entero(aviso.get("number")), _entero(aviso.get("year"))
    if not (id_api and numero and anio):
        raise ValueError(f"El detalle de aviso de SENAMHI no trae id, number y year legibles: "
                         f"{aviso.get('id')!r}, {aviso.get('number')!r}, {aviso.get('year')!r}")
    if not isinstance(aviso.get("maps"), list):
        raise ValueError(f"El detalle del aviso {numero} de SENAMHI no trae la lista de mapas ('maps')")
    texto = TextoAviso(general=_texto(aviso.get("description"))[:MAX_GENERAL] or None)
    mapas: dict[int, MapaAviso] = {}
    for m in aviso["maps"]:
        mapa = _entero(m.get("mapNumber")) if isinstance(m, dict) else None
        if mapa is None or mapa in mapas:
            continue
        dia = _texto(m.get("description"))[:MAX_TEXTO_DIA]
        if dia:
            texto.dias[mapa] = dia
        geojson = m["downloads"].get("geojson") if isinstance(m.get("downloads"), dict) else None
        mapas[mapa] = MapaAviso(mapa=mapa, cancelado=m.get("cancelled") is True,
                                url_wfs=geojson.strip() if isinstance(geojson, str) and geojson.strip() else None,
                                departamentos=_departamentos(m.get("departments")))
    return DetalleAviso(id_api=id_api, numero=numero, anio=anio, texto=texto,
                        mapas=[mapas[k] for k in sorted(mapas)])


def _url_detalle(id_api: int) -> str:
    return f"{API_AVISOS}/{int(id_api)}"


def detalle(id_api: int) -> DetalleAviso:
    """
    Detalle de un aviso en la API (de 9 a 73 kB; una vez por corrida, ver _bajar_json). Si en
    esta corrida ya hubo MAX_FALLAS_DETALLE fallas de red de los detalles, uno que no esté
    guardado no se pide (ConnectionError en el acto): con los reintentos, cada detalle de una API
    colgada costaría hasta ~126 s (peor_s). Un 404 o un JSON cambiado no cuentan: fallan rápido.
    """
    url = _url_detalle(id_api)
    ahora = _reloj()
    _fallas_detalle[:] = [t for t in _fallas_detalle if ahora - t < CACHE_API_S]
    if len(_fallas_detalle) >= MAX_FALLAS_DETALLE and _guardada(url) is None:
        raise ConnectionError(f"no se pide el detalle del aviso con id {id_api}: la API ya tuvo "
                              f"{len(_fallas_detalle)} fallas de red en esta corrida")
    try:
        respuesta = _bajar_json(url)
    except Exception as e:
        if _falla_de_red(e):
            _fallas_detalle.append(_reloj())
        raise
    return parse_detalle(respuesta)


def id_de_url(url: str) -> int:
    """
    Id de la API en el enlace de un aviso (Aviso.url): 29471 de
    https://observatorio.senamhi.gob.pe/gestion-riesgo-desastres/avisos-meteorologicos/29471.
    ValueError si el enlace no es el de un aviso del observatorio.
    """
    p = urllib.parse.urlparse(url or "")
    m = _RUTA_AVISO.fullmatch(p.path)
    if p.scheme != "https" or p.netloc != _HOST_OBSERVATORIO or not m:
        raise ValueError(f"Enlace de aviso fuera de {_HOST_OBSERVATORIO}: {url}")
    return int(m.group(1))


def textos(url: str) -> dict[tuple[int, int], TextoAviso]:
    """
    {(año, número): TextoAviso} de los avisos de la lista. La tarea lo llama una vez, con el
    enlace (Aviso.url) del primer aviso al que le falta un texto, y espera los de todos (como la
    página de vigentes de la web vieja): se baja el detalle de ese aviso y el de cada aviso no
    cancelado de la lista (la de esta corrida, ya guardada; una petición por aviso). Si falla el
    del aviso enlazado, falla textos() con esa excepción (la tarea lo anota en el latido); los
    demás detalles que fallan se saltan: quedan en el log y, en una sola línea, en parciales().
    """
    id_enlace = id_de_url(url)
    enlazado = detalle(id_enlace)
    out = {(enlazado.anio, enlazado.numero): enlazado.texto}
    try:
        otros = [a.id_api for a in parse_lista(_bajar_json(API_AVISOS)).avisos
                 if a.id_api and a.id_api != id_enlace and not a.cancelado]
    except Exception as e:
        log.warning("Avisos SENAMHI: sin la lista para los textos (%s); solo el aviso %s",
                    _error(e), enlazado.numero)
        _parciales.append(f"textos oficiales: sin la lista de avisos ({_error(e)}); solo los del aviso "
                          f"{enlazado.numero}")
        otros = []
    fallidos: list[tuple[int, Exception]] = []
    for id_api in otros:
        try:
            d = detalle(id_api)
        except Exception as e:
            log.warning("Avisos SENAMHI: detalle del aviso con id %s: %s", id_api, _error(e))
            fallidos.append((id_api, e))
            continue
        out[(d.anio, d.numero)] = d.texto
    if fallidos:
        ids = ", ".join(str(i) for i, _ in fallidos)
        _parciales.append(f"textos oficiales: {len(fallidos)} de {len(otros)} detalles de otros avisos no se leyeron "
                          f"(ids {ids}; el primero: {_error(fallidos[0][1])}); sus textos quedan para otra corrida")
    return out


# ---------------------------------------------------------------------------------------
# 3) Polígonos por WFS
# ---------------------------------------------------------------------------------------
def _url_wfs(base: str, capa: str, **extra) -> str:
    """URL GetFeature en GeoJSON; sin Nivel 1 salvo que se pase cql_filter=None."""
    params = {"service": "WFS", "version": "1.0.0", "request": "GetFeature", "typeName": capa,
              "cql_filter": SIN_NIVEL_1, **extra, "outputFormat": "application/json"}
    return base + "?" + urllib.parse.urlencode({k: v for k, v in params.items() if v is not None})


def url_wfs_armada(aviso: Aviso, mapa: int) -> str:
    """La URL del WFS de un mapa, armada con el número y el año (la de antes de la API)."""
    return _url_wfs(WFS_AVISO, CAPA_AVISO, viewparams=f"qry:{aviso.numero}_{mapa}_{aviso.anio}")


def _filtro_simple(filtro: str) -> bool:
    """'cod_even<>13', o comparaciones así unidas con AND: sin paréntesis, OR ni funciones."""
    return all(_COMPARACION_CQL.fullmatch(parte) for parte in re.split(r"\s+AND\s+", filtro, flags=re.I))


def url_wfs_de_api(aviso: Aviso, mapa: int, url: str | None) -> str | None:
    """
    La URL del WFS de un mapa a partir de su downloads.geojson: None si no vino o si no es el WFS
    de IDESEP de ese aviso, mapa y año (el detalle es un dato externo). De ella solo se toma el
    cql_filter (hoy cod_even<>13), si es una comparación simple; lo demás es lo de
    url_wfs_armada (WFS 1.0.0, GeoJSON, sin el Nivel 1: la de la API trae el resto del país,
    ~2 MB por mapa). Así un srsName, maxFeatures, bbox, propertyName o version que SENAMHI
    agregue a su enlace de descarga no cambia los polígonos que se guardan. Un cql_filter que no
    es simple, o un parámetro de los que se leen repetido, también da None: se arma la URL.
    """
    if not url:
        return None
    p, base = urllib.parse.urlparse(url), urllib.parse.urlparse(WFS_AVISO)
    viewparams = f"qry:{aviso.numero}_{mapa}_{aviso.anio}"
    valores: dict[str, list[str]] = {}
    for nombre, v in urllib.parse.parse_qsl(p.query, keep_blank_values=True):
        valores.setdefault(nombre.lower(), []).append(v)   # GeoServer no distingue mayúsculas
    if any(len(valores.get(k, [])) > 1 for k in ("service", "request", "typename", "viewparams", "cql_filter")):
        return None   # repetido: no se sabe cuál de los dos usaría GeoServer
    uno = {k: v[0] for k, v in valores.items()}
    filtro = uno.get("cql_filter", "").strip()
    if ((p.scheme, p.netloc, p.path) != (base.scheme, base.netloc, base.path)
            or uno.get("service", "WFS").upper() != "WFS" or uno.get("request", "").lower() != "getfeature"
            or uno.get("typename") != CAPA_AVISO or uno.get("viewparams") != viewparams
            or (filtro and not _filtro_simple(filtro))):
        return None
    return _url_wfs(WFS_AVISO, CAPA_AVISO, viewparams=viewparams,
                    cql_filter=f"({filtro}) AND {SIN_NIVEL_1}" if filtro else SIN_NIVEL_1)


def departamentos_aux(aviso: Aviso, mapa: int) -> tuple[str, ...] | None:
    """
    Departamentos que g_aviso:view_aviso_aux nombra en un mapa de un aviso ('HUANUCO', 'MADRE DE
    DIOS'), sin repetir y en su orden: los mismos que el detalle de la API en 47 de 47 mapas
    (21-12-2026). Una fila por provincia, sin geometría (~100 bytes). None si no trae ninguno.
    """
    url = _url_wfs(WFS_AVISO, CAPA_AUX, cql_filter=None, propertyName="nombdep",
                   viewparams=f"qry:{aviso.numero}_{mapa}_{aviso.anio}")
    nombres = ((f.get("properties") or {}).get("nombdep") for f in _features(url, MAX_LIVIANO_BYTES, INTENTOS_LIVIANO)
               if isinstance(f, dict))
    return tuple(dict.fromkeys(" ".join(n.split()) for n in nombres if isinstance(n, str) and n.strip())) or None


def _mapas_respaldo(aviso: Aviso) -> tuple[list[tuple[int, str]], dict[int, tuple[str, ...] | None]]:
    """
    _mapas de un aviso de tabla_respaldo (sin la API): sus mapas_vistos con la URL armada y, si es de
    lluvia o de tipo desconocido, los departamentos de view_aviso_aux de cada mapa. Si esa vista falla,
    ese mapa y los que siguen se quedan sin ellos (salen de las estaciones) y se anota en parciales().
    Tampoco se piden si, colgados, no dejarían tiempo para el primer mapa antes del plazo de la corrida:
    los polígonos importan más.
    """
    mapas = [(m, url_wfs_armada(aviso, m)) for m in aviso.mapas_vistos or ()]
    departamentos: dict[int, tuple[str, ...] | None] = {}
    if aviso.tema in ("lluvia", "otro"):
        for i, (m, _) in enumerate(mapas):
            try:
                if not _cabe(INTENTOS_LIVIANO, None):
                    raise SinTiempo(SIN_TIEMPO_POLIGONOS)
                departamentos[m] = departamentos_aux(aviso, m)
            except Exception as e:   # no se insiste con los mapas que siguen: un pedido colgado cuesta hasta peor_s()
                sin = [x for x, _ in mapas[i:]]
                log.warning("Avisos SENAMHI: departamentos del aviso %s mapa %s: %s", aviso.numero, m, _error(e))
                _parciales.append(f"aviso {aviso.numero} {'mapa' if len(sin) == 1 else 'mapas'} {_rango(sin)}: sin los "
                                  f"departamentos de view_aviso_aux ({_error(e)}); salen de las estaciones")
                break
    return mapas, departamentos


def _mapas(aviso: Aviso) -> tuple[list[tuple[int, str]], dict[int, tuple[str, ...] | None]]:
    """
    mapas_wfs y, de cada mapa del detalle, los departamentos que nombra ({} sin el detalle). El
    detalle no se pide si, colgado, no dejaría tiempo para el primer mapa antes del plazo de la
    corrida: los mapas armados traen los mismos polígonos.
    """
    if aviso.mapas_vistos is not None:
        return _mapas_respaldo(aviso)
    armados = [(m, url_wfs_armada(aviso, m)) for m in range(1, aviso.mapas + 1)]
    if aviso.id_api is None:
        return armados, {}
    try:
        if _guardada(_url_detalle(aviso.id_api)) is None and not _cabe(None, None):
            raise SinTiempo(SIN_TIEMPO_POLIGONOS)
        d = detalle(aviso.id_api)
        if (d.anio, d.numero) != (aviso.anio, aviso.numero):
            raise ValueError(f"es del aviso {d.numero} de {d.anio}")
        if not d.mapas:
            raise ValueError("no trae mapas")
    except Exception as e:
        log.warning("Avisos SENAMHI: detalle del aviso %s (id %s): %s; se pide un mapa por día de vigencia",
                    aviso.numero, aviso.id_api, _error(e))
        _parciales.append(f"aviso {aviso.numero}: sin el detalle de la API ({_error(e)}); se pidió un mapa por día "
                          "de vigencia y sus departamentos salen de las estaciones")
        return armados, {}
    usables = [m for m in d.mapas if not m.cancelado and m.mapa <= MAX_MAPAS]
    if not usables:
        raise ValueError(f"el detalle no deja ningún mapa: {len(d.mapas)} cancelados o con número mayor "
                         f"que {MAX_MAPAS}")
    return ([(m.mapa, url_wfs_de_api(aviso, m.mapa, m.url_wfs) or url_wfs_armada(aviso, m.mapa)) for m in usables],
            {m.mapa: m.departamentos for m in usables})


def mapas_wfs(aviso: Aviso) -> list[tuple[int, str]]:
    """
    [(mapa, URL del WFS)] de un aviso. Con su detalle en la API: los mapas no cancelados (hasta
    MAX_MAPAS), cada uno con el filtro de su downloads.geojson (url_wfs_de_api) o, si no sirve,
    con la URL armada. Sin id, o si el detalle no responde (o ya no se pide: ver detalle), es de
    otro aviso o no trae mapas: un mapa por día de vigencia con la URL armada, como antes de la
    API (queda en el log y en parciales()). Falla (ValueError) si el detalle no deja ningún mapa
    (todos cancelados). Un aviso del respaldo (con mapas_vistos) no pide nada a la API: esos
    mapas, con la URL armada.
    """
    return _mapas(aviso)[0]


def _features(url: str, max_bytes: int = MAX_WFS_BYTES, intentos: int | None = None) -> list[dict]:
    datos = _pedir(url, max_bytes, intentos)
    try:
        fc = json.loads(datos.decode("utf-8", "replace"))
    except ValueError as e:   # excepción XML de GeoServer (llega con HTTP 200)
        raise ValueError(f"El WFS de IDESEP no devolvió GeoJSON: {datos[:200]!r}") from e
    if not isinstance(fc, dict) or fc.get("type") != "FeatureCollection" \
            or not isinstance(fc.get("features"), list):
        raise ValueError("El WFS de IDESEP no devolvió una FeatureCollection")
    # totalFeatures es lo que la consulta encontró (en un pedido de varias consultas, la suma): igual a los
    # elementos en las 436 respuestas guardadas de view_aviso y view_aviso_aux del 21-12-2026. Con menos
    # elementos, la respuesta vino recortada (la capa de quebradas, con un tope, trajo 500 de 673) y lo que
    # falta pasaría por pares sin filas o mapas sin polígonos.
    total = fc.get("totalFeatures")
    if type(total) is int and total > len(fc["features"]):
        raise ValueError(f"El WFS de IDESEP devolvió {len(fc['features'])} de {total} elementos: la respuesta vino "
                         "recortada")
    return fc["features"]


def _geometria(feature: dict) -> dict | None:
    g = feature.get("geometry")
    if isinstance(g, dict) and g.get("type") in ("Polygon", "MultiPolygon") and g.get("coordinates"):
        return g
    return None


def _agrupar(areas: dict, clave: tuple, base: Area, geometria: dict) -> None:
    area = areas.get(clave)
    if area is None:
        areas[clave] = area = base
    else:
        area.inicio, area.fin = min(area.inicio, base.inicio), max(area.fin, base.fin)
    area.geometrias.append(geometria)


def _pub(feature) -> int | None:
    return _codigo(((feature.get("properties") if isinstance(feature, dict) else None) or {}).get("pub"))


def areas_de_features(aviso: Aviso, mapa: int, features: list[dict]) -> tuple[list[Area], int]:
    """
    Áreas (una por nivel) de un mapa de un aviso y cuántos polígonos se descartaron. Se
    descartan los que no empiezan dentro de las fechas de la lista (registros erróneos del
    WFS), los de otro número de aviso y los que no traen nivel, fechas o geometría válidas.
    También los de incendios forestales (cod_even 13, comparten números) y, si el mapa trae
    filas publicadas (pub 2 o 3), las demás: en los mapas con filas 1 y 3, las 1 eran de otras
    fechas (105, 160 y 272 de 2023; 94 de 2024; 374 de 2026).
    """
    areas: dict[int, Area] = {}
    descartados = 0
    propios = [f for f in features if _codigo(((f.get("properties") if isinstance(f, dict) else None) or {})
                                              .get("cod_even")) != INCENDIO]
    if any(_pub(f) in PUB_PUBLICADO for f in propios):
        propios = [f for f in propios if _pub(f) in PUB_PUBLICADO]
    descartados += len(features) - len(propios)
    for f in propios:
        p = f.get("properties") or {}
        nivel, geometria = _nivel(p.get("nivel")), _geometria(f)
        inicio, fin = _fecha_utc(p.get("fech_ini")), _fecha_utc(p.get("fech_fin"))
        nro = p.get("nro_aviso")
        if (nivel is None or geometria is None or inicio is None or fin is None or fin <= inicio
                or (nro is not None and str(nro).lstrip("0") != str(aviso.numero))
                or not aviso.inicio <= inicio.astimezone(HORA_PERU).date() <= aviso.fin):
            descartados += 1
            continue
        base = Area(tipo="meteorologico", anio=aviso.anio, numero=aviso.numero,
                    mapa=mapa, nivel=nivel, inicio=inicio, fin=fin)
        _agrupar(areas, nivel, base, geometria)
    return list(areas.values()), descartados


def areas_aviso(aviso: Aviso) -> tuple[list[Area], int]:
    """
    Todas las áreas de un aviso (un WFS por mapa, ver mapas_wfs) y los polígonos descartados.
    Si un mapa falla, falla el aviso entero: no se guarda un aviso a medias. Un mapa sin
    polígonos válidos también es falla (ValueError): el aviso sigue en la lista, así que el WFS
    aún no lo publica o trae datos rotos, y no hay que borrar lo que ya se tenía. Cada área lleva
    los departamentos que el detalle nombra en su mapa (Area.departamentos_api).
    """
    areas: list[Area] = []
    descartados = 0
    mapas, departamentos = _mapas(aviso)
    for mapa, url in mapas:
        a, d = areas_de_features(aviso, mapa, _features(url))
        if not a:
            raise ValueError(f"el WFS no trae polígonos válidos del mapa {mapa} de {len(mapas)} "
                             f"({d} descartados)")
        for x in a:
            x.departamentos_api = departamentos.get(mapa)
        areas += a
        descartados += d
    return areas, descartados


def areas_de_features_24h(features: list[dict]) -> list[Area]:
    """
    Áreas (una por nivel) del aviso de lluvia de 24 h. Rige de las 13:00 de Lima de su
    'fecha' a las 13:00 del día siguiente. Si llegaran varias fechas se queda la más nueva.
    """
    validos = []
    for f in features:
        p = f.get("properties") or {}
        fecha, nivel, geometria = _fecha(p.get("fecha")), _nivel(p.get("nivel")), _geometria(f)
        if fecha and nivel and geometria:
            validos.append((fecha, nivel, geometria))
    if not validos:
        return []
    ultima = max(fecha for fecha, _, _ in validos)
    inicio = datetime.combine(ultima, HORA_INICIO_24H, HORA_PERU).astimezone(timezone.utc)
    areas: dict[int, Area] = {}
    for fecha, nivel, geometria in validos:
        if fecha == ultima:
            base = Area(tipo="lluvia24h", anio=ultima.year, numero=None, mapa=1, nivel=nivel,
                        inicio=inicio, fin=inicio + timedelta(hours=24))
            _agrupar(areas, nivel, base, geometria)
    return list(areas.values())


def _fechas_24h() -> list[date]:
    """Fechas de toda la vista de 24 h (con el Nivel 1) sin geometrías: ~1 kB."""
    url = _url_wfs(WFS_24H, CAPA_24H, cql_filter=None, propertyName="nivel,fecha")
    fechas = (_fecha((f.get("properties") or {}).get("fecha")) for f in _features(url, MAX_LIVIANO_BYTES))
    return [f for f in fechas if f]


def aviso_24h(hoy: date | None = None) -> list[Area]:
    """
    Áreas del último aviso de lluvia de 24 h (lista vacía si hoy no hay zonas con aviso).
    `hoy` es la fecha de Perú (por defecto, la actual). Como la vista siempre trae el Nivel 1,
    una respuesta filtrada vacía se confirma con _fechas_24h. Falla (ValueError) si la vista
    vino vacía o si su último aviso es de antes de ayer (la vista dejó de actualizarse): eso
    no es "sin zonas con aviso".
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    areas = areas_de_features_24h(_features(_url_wfs(WFS_24H, CAPA_24H)))
    if areas:
        ultima = areas[0].inicio.astimezone(HORA_PERU).date()
    else:
        fechas = _fechas_24h()
        if not fechas:
            raise ValueError("La vista del aviso de lluvia de 24 h vino vacía (sin el Nivel 1)")
        ultima = max(fechas)
    if ultima < hoy - timedelta(days=1):
        raise ValueError(f"El aviso de lluvia de 24 h no se actualiza desde el {ultima}")
    return areas


# ---------------------------------------------------------------------------------------
# 4) Respaldo: la tabla de avisos desde la GeoServer, cuando la API no responde
# ---------------------------------------------------------------------------------------
PAGINA_LISTA = PAGINA_AVISO.rstrip("/")    # la lista de avisos del observatorio: el enlace sin id
MARCA_PROVISIONAL = "(TÍTULO PROVISIONAL)"
SIN_TIPO = "AVISO METEOROLÓGICO"            # título de un aviso de tipo desconocido (tema 'otro')
CAMPOS_LIVIANOS = "nro_aviso,nro_mapa,nivel,fecha_emi,cod_fen,cod_even,fech_ini,fech_fin,pub"
MAX_CONSULTAS = 40                          # (número, mapa) por pedido: ~4,6 kB de URL
LOTE_NUMEROS = MAX_CONSULTAS // MAX_MAPAS   # números enteros (todos sus mapas) por pedido
VENTANA = 20                                # números enteros por debajo del último
SEGUIDOS = 5                                # números vacíos seguidos que cierran la búsqueda hacia arriba
ESCALERA = (1, 2, 3, 4, 5, 6, 8, 10, 13, 17, 22, 30, 40, 55, 75, 100, 140, 200, 300, 450, 600, 800)
SONDEOS = MAX_CONSULTAS // 2                # números (mapas 1 y 2) por pedido al afinar entre escalones
MAX_PEDIDOS_RESPALDO = 20
MAX_S_RESPALDO = 120
MAX_DIAS_SIN_AVISO = 5
# Tipo del título provisional según cod_even y, si cod_even no lo dice, cod_fen (ver el docstring).
_POR_EVEN = {1: "PRECIPITACIONES", 2: "DESCENSO DE TEMPERATURA", 3: "INCREMENTO DE VIENTO", 4: "FRIAJE",
             5: "NEVADA", 6: "INCREMENTO DE TEMPERATURA", 7: "LLOVIZNA", 8: "LLUVIA"}
_POR_FEN = {1: "PRECIPITACIONES", 2: "LLUVIA", 5: "INCREMENTO DE TEMPERATURA", 7: "DESCENSO DE TEMPERATURA",
            10: "INCREMENTO DE VIENTO"}


class Conocido(NamedTuple):
    """Lo que la tarea ya guardó de un aviso: su título, enlace y emisión (los oficiales si vinieron de la API)."""
    titulo: str
    url: str | None = None
    emision: date | None = None


class Fila(NamedTuple):
    """Una fila liviana de view_aviso: un polígono sin su geometría."""
    numero: int
    mapa: int
    nivel: int | None          # 1 a 4: el Nivel 1 también dice que el mapa existe
    emision: date | None       # fecha_emi
    fen: int | None            # cod_fen
    even: int | None           # cod_even
    inicio: datetime | None    # UTC
    fin: datetime | None
    pub: int | None

    @property
    def dia(self) -> date | None:
        """Día de Perú en que empieza; None si sus fechas no se entienden o si termina antes de empezar."""
        if self.inicio is None or self.fin is None or self.fin <= self.inicio:
            return None
        return self.inicio.astimezone(HORA_PERU).date()

    @property
    def tipo(self) -> str | None:
        """El tipo del aviso según sus códigos; None si no está en la tabla."""
        return _POR_EVEN[self.even] if self.even in _POR_EVEN else _POR_FEN.get(self.fen)


def fila_liviana(feature) -> Fila | None:
    """La Fila de un feature de la consulta liviana; None si no trae número y mapa legibles."""
    p = feature.get("properties") if isinstance(feature, dict) else None
    if not isinstance(p, dict):
        return None
    numero, mapa = _entero(p.get("nro_aviso")), _entero(p.get("nro_mapa"))
    if numero is None or mapa is None:
        return None
    m = re.fullmatch(r"\s*NIVEL\s*([1-4])\s*", plano(str(p.get("nivel") or "")))
    return Fila(numero, mapa, int(m.group(1)) if m else None, _fecha(p.get("fecha_emi")), _codigo(p.get("cod_fen")),
                _codigo(p.get("cod_even")), _fecha_utc(p.get("fech_ini")), _fecha_utc(p.get("fech_fin")),
                _codigo(p.get("pub")))


def url_liviana(anio: int, pares: list[tuple[int, int]]) -> str:
    """Un GetFeature con una consulta por (número, mapa) de `anio`, sin geometría."""
    q = {"service": "WFS", "version": "1.0.0", "request": "GetFeature",
         "typeName": ",".join([CAPA_AVISO] * len(pares)),
         "propertyName": f"({CAMPOS_LIVIANOS})" * len(pares),
         "viewparams": ",".join(f"qry:{n}_{m}_{anio}" for n, m in pares),
         "outputFormat": "application/json"}
    return WFS_AVISO + "?" + urllib.parse.urlencode(q, safe=":,()")


def _rango(numeros) -> str:
    """{512, 513, 514, 530} -> '512-514, 530'."""
    ns, partes, i = sorted(numeros), [], 0
    while i < len(ns):
        j = i
        while j + 1 < len(ns) and ns[j + 1] == ns[j] + 1:
            j += 1
        partes.append(str(ns[i]) if i == j else f"{ns[i]}-{ns[j]}")
        i = j + 1
    return ", ".join(partes)


class _Lector:
    """Pedidos livianos a view_aviso, en serie, con los topes de la corrida del respaldo y el plazo de la
    corrida (plazo_pedidos): sin_tiempo si un pedido no se empezó por él."""

    def __init__(self) -> None:
        self.pedidos, self.hasta = 0, _reloj() + MAX_S_RESPALDO
        self.errores: list[str] = []
        self.agotado = self.sin_tiempo = False

    def leer(self, anio: int, pares: list[tuple[int, int]]) -> tuple[dict[tuple[int, int], list[Fila]],
                                                                    set[tuple[int, int]]]:
        """({(número, mapa): filas} de los pares que respondieron (sin filas: []), pares sin respuesta).
        Las filas de incendios forestales (cod_even 13) no se cuentan."""
        filas: dict[tuple[int, int], list[Fila]] = {}
        sin_leer: set[tuple[int, int]] = set()
        for i in range(0, len(pares), MAX_CONSULTAS):
            lote = pares[i:i + MAX_CONSULTAS]
            if self.pedidos >= MAX_PEDIDOS_RESPALDO or _reloj() >= self.hasta:
                self.agotado = True
                sin_leer.update(lote)
                continue
            if not _cabe(INTENTOS_LIVIANO):
                self.sin_tiempo = True
                sin_leer.update(lote)
                continue
            self.pedidos += 1
            try:
                features = _features(url_liviana(anio, lote), MAX_LIVIANO_BYTES, INTENTOS_LIVIANO)
            except Exception as e:
                log.warning("Avisos SENAMHI: respaldo, %d consultas de %d: %s", len(lote), anio, _error(e))
                self.errores.append(_error(e))
                sin_leer.update(lote)
                continue
            suyas = {par: [] for par in lote}
            for f in features:
                x = fila_liviana(f)
                if x is not None and x.even != INCENDIO and (x.numero, x.mapa) in suyas:
                    suyas[(x.numero, x.mapa)].append(x)
            filas.update(suyas)
        return filas, sin_leer


def _leer_anio(lector: _Lector, anio: int, guardados: set[int]) -> tuple[dict[int, dict[int, list[Fila]]], set[int],
                                                                         str | None]:
    """
    Los números de un año que pueden tener avisos sin terminar (ver el docstring del módulo):
    ({número: {mapa: filas}} de los leídos enteros (sin filas: {}), números sin respuesta, por qué la
    búsqueda hacia arriba quedó incompleta o None).
    """
    leidos: dict[int, dict[int, list[Fila]]] = {}
    sin_leer: set[int] = set()
    mapas = range(1, MAX_MAPAS + 1)

    def enteros(numeros, otra_vez: bool = False) -> None:
        numeros = [n for n in dict.fromkeys(numeros) if n >= 1 and (otra_vez or (n not in leidos and n not in sin_leer))]
        filas, fallaron = lector.leer(anio, [(n, m) for n in numeros for m in mapas])
        for n in numeros:
            if any((n, m) in fallaron for m in mapas):
                if n not in leidos:
                    sin_leer.add(n)
            else:
                leidos[n] = {m: filas[(n, m)] for m in mapas if filas[(n, m)]}

    def con_filas(numeros) -> list[int] | None:
        """Cuáles de `numeros` traen filas en el mapa 1 o en el 2; None si el pedido no respondió."""
        filas, fallaron = lector.leer(anio, [(n, m) for n in numeros for m in (1, 2)])
        return None if fallaron else [n for n in numeros if filas[(n, 1)] or filas[(n, 2)]]

    base = max(guardados, default=0)
    if not base:   # sin ninguno guardado: dónde va la numeración de este año
        hay = con_filas(ESCALERA)
        if hay is None:
            return leidos, sin_leer, "no se pudo buscar el último número (falló el sondeo)"
        base = max(hay, default=0)
        siguiente = next((s for s in ESCALERA if s > base), 2 * base)
        while hay and siguiente - base > LOTE_NUMEROS:
            paso = -(-(siguiente - base) // (SONDEOS + 1))
            sondas = list(range(base + paso, siguiente, paso))
            hay = con_filas(sondas)
            if hay is None:
                break
            base = max(hay, default=base)
            siguiente = min([s for s in sondas if s > base] + [siguiente])
    vacios, n, incompleta = 0, base + 1, None
    while vacios < SEGUIDOS:
        lote = range(n, n + LOTE_NUMEROS)
        enteros(lote)
        if any(x in sin_leer for x in lote):
            incompleta = f"no se pudo leer si hay avisos desde el {n}"
            break
        for x in lote:
            vacios = 0 if leidos[x] else vacios + 1
        n += LOTE_NUMEROS
    tope = max([x for x, suyos in leidos.items() if suyos] + [base])
    debajo = [*range(max(1, tope - VENTANA + 1), tope + 1), *sorted(guardados)]
    enteros(debajo)
    # una respuesta vacía no es una cancelación: los vacíos de la ventana y de los guardados, otra vez
    enteros([x for x in debajo if x in leidos and not leidos[x]], otra_vez=True)
    return leidos, sin_leer, incompleta


def _estado_mapa(filas: list[Fila]) -> tuple[str, list[Fila]]:
    """('publicado' | 'sin_marca' | 'cancelado' | 'reemplazado' | 'desconocido', las filas que valen)."""
    publicadas = [f for f in filas if f.pub in PUB_PUBLICADO]
    if publicadas:
        return "publicado", publicadas
    pubs = {f.pub for f in filas}
    unico = pubs.pop() if len(pubs) == 1 else None
    return {PUB_SIN_MARCA: "sin_marca", PUB_CANCELADO: "cancelado", PUB_REEMPLAZADO: "reemplazado"}.get(
        unico, "desconocido"), filas


def _con_marca(mapas: dict[int, list[Fila]]) -> bool:
    """Si alguna fila trae la marca de publicado, cancelado o reemplazado (pub 2 a 5)."""
    return any(f.pub in (*PUB_PUBLICADO, PUB_CANCELADO, PUB_REEMPLAZADO) for filas in mapas.values() for f in filas)


def _mas_frecuente(cuenta: Counter):
    """El valor más frecuente; si empatan, el mayor (la fecha más tardía). None si no hay ninguno."""
    return max(cuenta, key=lambda v: (cuenta[v], v)) if cuenta else None


def _codigos(filas: list[Fila]) -> str:
    return ", ".join(f"{e}/{f}" for e, f in sorted({(x.even, x.fen) for x in filas}, key=str))


def tipo_de_filas(filas: list[Fila]) -> tuple[str | None, str | None]:
    """
    (tipo, nota) de un aviso según los códigos de sus filas: si todas dicen el mismo, ese; si se
    mezclan y alguno es de lluvia, el de lluvia más frecuente (con nota: el semáforo solo mira si es
    de lluvia y así no se pierde uno); None si alguna fila no tiene tipo y ninguna es de lluvia.
    """
    cuenta = Counter(f.tipo for f in filas)
    conocidos = Counter({t: n for t, n in cuenta.items() if t})
    if len(cuenta) == 1 and conocidos:
        return next(iter(conocidos)), None
    lluvia = Counter({t: n for t, n in conocidos.items() if tema_de_titulo(t) == "lluvia"})
    nota = f"códigos de varios tipos (cod_even/cod_fen {_codigos(filas)})"
    if lluvia:
        return _mas_frecuente(lluvia), f"{nota}: se toma el de lluvia"
    if None in cuenta:
        return None, None
    return _mas_frecuente(conocidos), nota


def _aviso_respaldo(anio: int, numero: int, mapas: dict[int, list[Fila]], conocido: Conocido | None,
                    hoy: date) -> tuple[Aviso | None, list[str], list[str]]:
    """
    (el aviso, notas, problemas) a partir de las filas de sus mapas; None si ya terminó o si ninguna fila
    trae fechas legibles. Los mapas que no cuadran con el inicio o con un pub desconocido se dejan fuera
    (problema si el aviso es de lluvia o de tipo desconocido: puede faltar un día).
    """
    notas: list[str] = []
    problemas: list[str] = []
    estados = {m: _estado_mapa(filas) for m, filas in mapas.items()}
    inicios = {}
    for m, (_, filas) in estados.items():
        dia = _mas_frecuente(Counter(f.dia for f in filas if f.dia))
        if dia:
            inicios[m] = dia - timedelta(days=m - 1)
    inicio = _mas_frecuente(Counter(inicios.values()))
    if inicio is None:
        # No se sabe si sigue: problema si se emitió hace poco. De 2023 a 2026, 1619 de los 1631 avisos
        # publicados terminan a lo sumo 7 días después de su fecha_emi (los otros 12 traen la de otro mes).
        emitido = max((f.emision for filas in mapas.values() for f in filas if f.emision), default=None)
        texto = f"aviso {numero}: ninguna fila trae fechas legibles (fecha_emi {emitido or 'ilegible'})"
        (problemas if emitido is None or emitido >= hoy - timedelta(days=10) else notas).append(texto)
        return None, notas, problemas
    cuadran = sorted(m for m, d in inicios.items() if d == inicio)
    fin = inicio + timedelta(days=max(cuadran) - 1)
    if fin < hoy:
        return None, notas, problemas
    elegidas = [f for m in cuadran for f in estados[m][1]]
    if conocido and MARCA_PROVISIONAL not in conocido.titulo:
        titulo = conocido.titulo
    else:
        tipo, nota = tipo_de_filas(elegidas)
        titulo = f"{tipo or SIN_TIPO} {MARCA_PROVISIONAL}"
        if nota:
            notas.append(f"aviso {numero}: {nota}")
        if tipo is None:
            problemas.append(f"aviso {numero}: códigos de un tipo que no se conoce (cod_even/cod_fen "
                             f"{_codigos(elegidas)}): no se sabe si es de lluvia")
    tema = tema_de_titulo(titulo)

    def con(*estado) -> list[int]:
        return [m for m in cuadran if estados[m][0] in estado]

    def vivo(m: int, desde: date = inicio) -> bool:   # el día del mapa aún no termina
        return desde + timedelta(days=m - 1) >= hoy

    validos, cancelados, reemplazados = con("publicado", "sin_marca"), con("cancelado"), con("reemplazado")
    # En uno de lluvia o de tipo desconocido, que falte un día que no terminó es problema, no nota: el
    # día de un mapa que no cuadra o no se entiende, o el que dice ser ese mapa.
    prudencia = tema in ("lluvia", "otro")
    fuera = sorted(set(mapas) - set(cuadran)) + con("desconocido")
    if fuera:
        texto = (f"aviso {numero}: se dejan fuera sus mapas {_rango(fuera)} (fechas que no cuadran con el inicio "
                 f"del {inicio:%d/%m} o pub desconocido)")
        vivos = any(vivo(m) or vivo(m, inicios.get(m, hoy)) for m in fuera)
        (problemas if prudencia and vivos else notas).append(texto)
    huecos = sorted(set(range(1, max(cuadran) + 1)) - set(mapas))
    if huecos:   # 3 avisos publicados de 2023 a 2026, todos sin el mapa 1 (28 y 159 de 2023, 120 de 2024)
        texto = f"aviso {numero}: la GeoServer no trae sus mapas {_rango(huecos)}"
        (problemas if prudencia and any(map(vivo, huecos)) else notas).append(texto)
    cancelado = bool(cancelados) and not (validos or reemplazados or con("desconocido"))
    if cancelados and not cancelado:
        notas.append(f"aviso {numero}: mapas {_rango(cancelados)} cancelados (pub 4)")
    # el nivel del aviso entero, como la lista de la API (los mapas reemplazados o cancelados también)
    niveles = [f.nivel for m in cuadran for f in estados[m][1] if f.nivel and f.nivel >= 2]
    if conocido:
        url, emision = conocido.url or PAGINA_LISTA, conocido.emision
    else:   # la fecha_emi de las filas con la marca: en 24 de los 55 avisos con filas pub 1 y con marca, difiere
        # (y en 30 de los 41 avisos solo con filas pub 1: esos quedan sin emisión, no con una inventada)
        con_marca = [f for f in elegidas if f.pub in (*PUB_PUBLICADO, PUB_CANCELADO, PUB_REEMPLAZADO)]
        e = _mas_frecuente(Counter(f.emision for f in con_marca if f.emision))
        url, emision = PAGINA_LISTA, e if e and inicio - timedelta(days=7) <= e <= hoy else None
    aviso = Aviso(numero=numero, anio=anio, titulo=titulo, estado="vigente" if inicio <= hoy else "emitido",
                  emision=emision, inicio=inicio, fin=fin, nivel=max(niveles, default=None), url=url,
                  cancelado_api=cancelado, mapas_vistos=tuple(filter(vivo, validos)),
                  reemplazados={m: () for m in reemplazados if vivo(m)},
                  mapas_cancelados=() if cancelado else tuple(filter(vivo, cancelados)))
    return aviso, notas, problemas


def tabla_respaldo(guardados: dict[tuple[int, int], Conocido] | None = None, hoy: date | None = None) -> TablaAvisos:
    """
    La tabla de avisos armada desde view_aviso, sin la API (ver el respaldo en el docstring del módulo).
    `guardados`: los avisos que la tarea ya tiene ((año, número) -> Conocido); `hoy`, la fecha de Perú.
    Trae los avisos que no terminaron (los cancelados con cancelado_api), cada uno con sus mapas_vistos
    y sus reemplazados; los que pueden ser borradores van a sin_confirmar. Falla (ValueError) si ningún
    número trae filas.
    """
    hoy = hoy or datetime.now(HORA_PERU).date()
    guardados = guardados or {}
    lector = _Lector()
    problemas: list[str] = []
    notas: list[str] = []
    anios = [hoy.year]
    if hoy <= date(hoy.year, 1, 10) or any(a == hoy.year - 1 for a, _ in guardados):
        anios.append(hoy.year - 1)   # un aviso de fin de año rige en enero (el 469 de 2025, hasta el 2)
    leidos: dict[tuple[int, int], dict[int, list[Fila]]] = {}
    for anio in anios:
        numeros, sin_leer, incompleta = _leer_anio(lector, anio, {n for a, n in guardados if a == anio})
        leidos.update({(anio, n): suyos for n, suyos in numeros.items()})
        if sin_leer:
            problemas.append(f"avisos de {anio}: no se pudieron leer los números {_rango(sin_leer)}")
        if incompleta:
            problemas.append(f"avisos de {anio}: {incompleta}")
    if lector.errores:
        problemas.append(f"{len(lector.errores)} de {lector.pedidos} pedidos fallaron (el primero: {lector.errores[0]})")
    if lector.agotado:
        problemas.append(f"se llegó al tope de {MAX_PEDIDOS_RESPALDO} pedidos o {MAX_S_RESPALDO} s")
    if lector.sin_tiempo:
        problemas.append("no quedaba tiempo para más pedidos antes del plazo de la corrida")
    if not any(leidos.values()):
        raise ValueError(f"La GeoServer no trajo filas de ningún aviso de {', '.join(map(str, anios))} "
                         f"({lector.pedidos} pedidos; {lector.errores[0] if lector.errores else 'respuestas vacías'})")
    # Un aviso solo con filas pub 1 vale si está guardado o si hay otro posterior con la marca (se
    # publican en orden); si no, puede ser un borrador.
    confirmado = {anio: max([n for (a, n), suyos in leidos.items() if a == anio and _con_marca(suyos)]
                            + [n for a, n in guardados if a == anio], default=0) for anio in anios}
    avisos: list[Aviso] = []
    borradores: list[Aviso] = []
    problemas_borradores: dict[tuple[int, int], list[str]] = {}
    for (anio, numero), suyos in sorted(leidos.items()):
        if not suyos:
            continue
        aviso, sus_notas, sus_problemas = _aviso_respaldo(anio, numero, suyos, guardados.get((anio, numero)), hoy)
        if (anio, numero) not in guardados and numero > confirmado[anio] and not _con_marca(suyos):
            notas += sus_notas
            if aviso:   # lo de un borrador no es problema (aún): lo es si la tarea lo muestra
                borradores.append(aviso)
                problemas_borradores[(anio, numero)] = sus_problemas
            else:
                notas += sus_problemas
            continue
        notas += sus_notas
        problemas += sus_problemas
        avisos += [aviso] if aviso else []
    # Cada mapa reemplazado (pub 5): los avisos posteriores del mismo tema que no están cancelados y
    # muestran ese día (también uno sin confirmar: la tarea puede mostrarlo). La tarea deja de mostrar
    # el mapa cuando todos ellos están en el mapa.
    for a in avisos:
        for m in a.reemplazados:
            dia = a.inicio + timedelta(days=m - 1)
            a.reemplazados[m] = tuple((b.anio, b.numero) for b in avisos + borradores
                                      if (b.anio, b.numero) > (a.anio, a.numero) and not b.cancelado
                                      and b.tema == a.tema
                                      and any(b.inicio + timedelta(days=k - 1) == dia for k in b.mapas_vistos or ()))
    if not avisos:
        problemas.append("la GeoServer no trae ningún aviso sin terminar (en 2025 y 2026 nunca faltó uno): no se "
                         "lee como 'no hay avisos'")
    publicados = [f.emision for suyos in leidos.values() for filas in suyos.values() for f in filas
                  if f.pub in (*PUB_PUBLICADO, PUB_CANCELADO, PUB_REEMPLAZADO) and f.emision and f.emision <= hoy]
    ultima = max(publicados, default=None)
    if ultima is None or ultima < hoy - timedelta(days=MAX_DIAS_SIN_AVISO):
        problemas.append(f"el último aviso publicado que trae la GeoServer es del {ultima or '(ninguno)'}: de 2023 a "
                         f"2026 nunca pasaron más de 4 días sin uno nuevo")
    for clave in sorted(k for k in guardados if k[0] in anios and not leidos.get(k)):
        notas.append(f"aviso {clave[1]}: está guardado y la GeoServer no lo trae (o no respondió); se conserva")
    notas.insert(0, f"tabla armada desde la GeoServer (view_aviso): {len(avisos)} avisos sin terminar, "
                    f"{lector.pedidos} pedidos livianos")
    return TablaAvisos(avisos=avisos, filas=sum(1 for v in leidos.values() if v), problemas=problemas, notas=notas,
                       sin_confirmar=borradores, problemas_sin_confirmar=problemas_borradores)
