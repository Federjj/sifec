"""
Avisos hidrológicos de SENAMHI para los ríos vigilados -> tabla aviso_hidrologico (vistas
aviso_hidrologico_vigente y rio_senal para el frontend).

La tarea 'rios' (cada hora) llama a actualizar(), que:
  1. Lee las estaciones SENAMHI de rio_vigilado (hoy solo el Mashcón, '220213') y de rio_cauce,
     y qué avisos ya tienen el detalle guardado (inicio no nulo), con su fin, su nivel y su sentido.
  2. Baja la lista de avisos de los últimos 12 meses de todo el país de la API del observatorio
     de SENAMHI (backend/connectors/senamhi_avisos_hidro.py; desde el 17-12-2026 la web vieja
     redirige ahí): los vigentes y el historial de este año y del anterior (tres pedidos, ~2 MB).
     La valida: con menos de MIN_FILAS avisos la API cambió o vino incompleta y no se escribe nada;
     si la descarga tardó más de PLAZO_LISTA_S, tampoco (no quedaría tiempo seguro para escribir).
     Un aviso de la lista de vigentes que no se entiende no se guarda y, como puede seguir en curso,
     en esa corrida no se apaga ningún aviso.
     RESPALDO: la API no responde desde fuera del Perú (21-12-2026: la conexión agota el plazo desde
     Railway y desde AWS São Paulo). Si la lista falla o viene rara, y la tarea lleva PLAZO_RESPALDO_S o
     menos, en la misma corrida se leen los avisos VIGENTES de la capa del GeoServer de SENAMHI
     (fuente.bajar_capa, _respaldo). La capa no trae la fecha de fin: un aviso ya guardado conserva la
     suya mientras no haya pasado; uno nuevo, o uno cuyo fin guardado ya pasó y que la capa sigue
     listando (SENAMHI lo extendió: el 71148 de Requena tenía guardado el fin del 20-12 17:00 y la API
     ya decía 23-12 12:00), queda sin fin (fin null) y rige mientras la capa lo liste: el que sale de la
     capa se apaga en esa corrida, salvo que un vigente con su fin de la API aún por venir no esté en la
     capa (SQL_SIGUEN): entonces no se apaga ninguno y sus alertas siguen hasta ese fin, porque la capa
     puede venir incompleta y un río en rojo no se pasa a calma sin la API. Un fin null no se lee como
     eterno: la vista aviso_hidrologico_vigente lo muestra solo 3 h desde visto_en, la alerta sin hasta
     caduca 7 h después de escrita y la web y titular.py avisan del latido viejo (3 h y 2 h). Antes de
     usarla se comprueba que la base de SENAMHI
     esté al día con la capa de estaciones (red_hidro.red_al_dia; vieja: no sirve) y se coteja cada
     estación con la red guardada (hidro_senamhi_estacion): a más de 1 km, el código no es de fiar y el
     aviso no se guarda. Una capa vacía es una falla, no "ningún aviso": sin la API no se distingue.
     Con el respaldo no se piden detalles, historial ni purga, y emision queda null: cuando la API
     vuelve, el detalle de esos avisos se pide (SQL_CON_DETALLE) y sus datos completos reemplazan a los
     del respaldo en la misma fila.
  3. Baja el detalle (hora, caudal, áreas que podrían verse afectadas, umbral rojo, la leyenda
     que dice si el aviso es de crecida o de vaciante y la tendencia que marca SENAMHI) de TODOS
     los avisos vigentes del país que aún no lo tienen, o cuyo fin o nivel cambió en la lista
     desde que se leyó (SENAMHI corrigió o extendió el aviso): los de las estaciones vigiladas
     primero, MAX_DETALLES como máximo por corrida (los demás esperan a la próxima; mientras, uno
     'indeterminado' cuenta como aviso), en serie y con pausa. Un dato que no cuadra con la lista (fin de
     otro día, valor más de 10 veces el umbral) no se guarda. Todo antes de abrir la transacción.
  4. En una transacción (con un candado para que dos corridas no se pisen): upsert de todas
     las filas de la lista (sin pisar las columnas del detalle ni un sentido ya fijado por el
     detalle, con visto_en = now()), marca como no vigentes los que ya no figuran como vigentes
     (salvo que la vigencia sea ambigua o haya vigentes ilegibles), guarda los detalles (con el
     sentido), reescribe las alertas de los avisos en curso (abajo) y purga los avisos que
     terminaron hace más de DIAS_PURGA días.

Sentido del aviso (crecida o vaciante): el título solo lo dice en "INCREMENTO ..." (crecida) y
"DESCENSO ..." (descenso); los "SITUACIÓN ACTUAL DEL NIVEL ..." de la selva son casi siempre de
vaciante y antes se guardaban como crecida (hallazgo del 19-10-2026: 6 ríos amazónicos pintados
de naranja en plena vaciante). Ahora esos entran como 'indeterminado' y el sentido lo fija la
leyenda del nivel rojo del detalle (fuente.sentido_del_detalle); si la leyenda no lo aclara, se
queda 'indeterminado' y se anota en el latido. Desde la migración alertas_verdad (18-12-2026),
"SITUACIÓN ACTUAL DEL CAUDAL ..." sin una leyenda que lo aclare es 'crecida' (70 de 70 con
detalle lo fueron); los "... DEL NIVEL ..." siguen 'indeterminado'. Un título explícito manda sobre
la leyenda (si no coinciden, se anota). Un aviso de 'crecida' enciende la zona de su río con su
color en la web (lib/zonaRio.js nivelDeAvisoHidro, lib/cauces.js), en titular.py (_rio_vigilado) y
en la app (Cauces.hidroVigente); uno 'indeterminado' la deja en 'atentos' ("no indica si es crecida
o descenso": nunca falsa calma), de cualquier color en la web y en titular.py, y en la app el
naranja y el rojo (el amarillo, desde su cambio de diciembre de 2026: un APK de antes no lo
cuenta); uno de 'descenso' no la enciende. La función SQL aviso_hidrologico_sentido aplica la
misma regla del sentido (fuente.sentido_del_aviso) en un trigger, de modo que la BD nunca guarda
'crecida' sin esa evidencia aunque la escriba un worker con código viejo. El detalle de la API
trae además la tendencia (ascending: el río sube o baja); como el trigger no la mira, aquí solo se
compara: si contradice al sentido que queda, o lo sabe cuando la leyenda no lo aclara, se anota en
el latido (fuente.sentido_de_la_tendencia).

Alertas (tipo 'aviso_hidro', desde el 18-12-2026; antes la tarea no creaba filas en `alerta`):
una por aviso en curso (vigente y sin terminar) con sentido 'crecida' (el que dejó el trigger, que
se vuelve a leer en la transacción), con su nivel (2 'aviso', 3 'alerta', 4 'emergencia'), y una
de nivel 'aviso' por cada 'indeterminado', de cualquier color ("no indica si es crecida o
descenso"; el amarillo desde el 22-12-2026: antes no tenía fila y no salía en Alertas ni contaba en
el nivel del departamento, aunque la web y titular.py ya dejaban su río en 'atentos'; la app, desde
su cambio de diciembre de 2026, y con la fila un APK de antes también lo muestra en Alertas). Un
'descenso' nunca da alerta. referencia 'SENAMHI hidro N.º 1935' (con el año si dos avisos en curso
comparten número), zona = departamento de la estación (el de la API; si no, el de la tabla
estacion; si no, el primero de rio_cauce.departamento), punto = la estación, valor y umbral = lo
que registró y el umbral rojo, hasta = el fin oficial (desde = el inicio, si aún no empieza) y
en_capital: la estación a RADIO_CIUDAD_M o menos de la ciudad de referencia del departamento
(departamentos.CIUDAD_REFERENCIA), o a RADIO_CUENCA_M o menos con su río trazado (rio_cauce)
pasando a RADIO_CAUCE_M o menos de la ciudad; null si no se sabe dónde está la estación. Se
reescriben (borrar e insertar) en cada corrida que escribe la lista, también con la vigencia
ambigua (esos avisos se toman como vigentes: si uno es una crecida, da su alerta). Si la lista de
vigentes trae avisos que no se entienden, solo se reemplazan las de los vigentes legibles: las
demás pueden ser de uno de esos avisos y se quedan hasta su fin (alerta_actual mira hasta).

El aviso hidrológico enciende además la zona del río en el frontend (lib/zonaRio.js, vía rio_senal).

Regla de "no borrar": con la lista caída o rara no se escribe ni se borra nada, y la vista
aviso_hidrologico_vigente sigue mostrando un aviso con fin conocido hasta ese fin aunque SENAMHI
no responda (sin fin conocido, hasta 3 h después de la última lectura de la lista). Si las dos
señales de vigencia no coinciden (estar en la lista de vigentes y el status del aviso), o si la
lista de vigentes trae un aviso que no se entiende (la API cambió solo ese pedido: el historial
basta para pasar MIN_FILAS), no se apaga ningún aviso. Un detalle que falla no frena al resto ni
a la lista, y se vuelve a pedir en la próxima corrida.

Emparejamiento con los ríos: por el código de la estación (ce) en las vistas rio_senal
(rio_vigilado.estacion_senamhi) y rio_cauce_senal (rio_cauce.estaciones_senamhi), armadas con los
códigos de la web vieja. Seis estaciones cambiaron de código con la web nueva
(fuente.CODIGOS_CAMBIADOS): se siguen guardando con el viejo, así sus ríos se siguen encendiendo sin
tocar la BD; el detalle y la url usan el de la API (ce_api). Si una estación de rio_vigilado o de
rio_cauce no tiene ningún aviso en los 12 meses de la lista (¿SENAMHI cambió otro código?), o
rio_vigilado usa el código nuevo de una de esas seis, se anota en el latido (sin_avisos).

Resumen del latido 'rios':
  via         'api' (la lista de la API), 'geoserver' (el respaldo: solo los vigentes, sin fin) o None (no se
              pudo leer ninguna)
  filas       avisos legibles de la lista, o de la capa del respaldo (None si no se pudo bajar)
  vigentes    de ellos, cuántos están vigentes (de todo el país)
  vigilados   [{ce, numero, nivel, vigente, fin_dia}] de las estaciones vigiladas: los vigentes
              y el último de cada estación (con el respaldo, solo los vigentes, y fin_dia null: no se sabe)
  detalles    ca de los avisos cuyo detalle se leyó y guardó en esta corrida
  indeterminados  ca de los avisos vigentes que siguen sin sentido conocido tras esta corrida
              (sin detalle todavía, o con una leyenda que no lo aclara): cuentan como aviso, de
              cualquier color (su alerta es 'aviso' y su río queda en 'atentos')
  purgados    avisos borrados por antigüedad
  alertas     filas 'aviso_hidro' escritas en alerta (None si no se escribió nada: sin las tablas, o
              lista caída, rara o lenta)
  fallas      'migracion' (faltan las tablas), 'lista' (caída o demasiado lenta, o una respuesta
              que no es la de la API: no es JSON, status false, data de otro tipo; y el respaldo
              tampoco sirvió), 'lista_rara' (menos de MIN_FILAS avisos y sin respaldo: no se escribe),
              'vigente_ambiguo' (las dos señales de
              vigencia no coinciden: no se apagó ningún aviso), 'vigentes_ilegibles' (la lista de
              vigentes trae avisos que no se entienden: no se guardaron y no se apagó ningún
              aviso), 'detalle:<ca>' (ese detalle no se pudo leer)
  avisos      detalle: errores, avisos que no se entendieron (de la lista de vigentes, uno por
              uno; del historial, cuántos), estaciones de los ríos sin avisos, detalles
              pendientes, campos que no se encontraron o que no cuadran con la lista, avisos en
              curso sin departamento (sin alerta)...
  atribucion  leyenda literal que exigen los términos de uso de SENAMHI

Si falla la lista y el respaldo también, el latido lo registra y la tarea termina con la excepción de
la lista (Celery la marca como fallida); si el respaldo sirvió, no es falla (resumen.via 'geoserver' y
una nota en avisos). Si falla un detalle, sigue con los demás; si el servidor quedó caído
(_http.ServidorCaido), no pide los que faltan.

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.rios
"""
from __future__ import annotations

import json
import logging
import re
import time
from dataclasses import replace
from datetime import datetime, time as hora, timedelta, timezone

from backend.connectors import _http
from backend.connectors import senamhi_avisos_hidro as fuente
from backend.connectors import senamhi_hidrometria as red_hidro
from backend.connectors.senamhi import HORA_PERU
from backend.connectors.senamhi_avisos import ATRIBUCION, NIVEL_COLOR
from backend.db import conectar
from backend.ingesta.departamentos import (CIUDAD_CERCA_KM, CIUDAD_REFERENCIA, CIUDAD_RIO_KM, RIO_CIUDAD_KM,
                                           nombre_departamento)
from backend.ingesta.guardar import SQL_LATIDO

log = logging.getLogger(__name__)

SERVICIO = "rios"
# La lista (vigentes + historial de los últimos 12 meses) tuvo entre 1673 avisos (junio) y 2167
# (febrero) en 2026: siempre cubre una temporada de lluvias entera (enero a abril: 1887 avisos en
# 2025 y 1527 en 2026). Con menos de MIN_FILAS el historial vino vacío, filtrado o paginado (o los
# avisos ya no se entienden) y no se escribe nada; deja margen para un año seco.
MIN_FILAS = 500
MAX_DETALLES = 10       # detalles por corrida (~6 KB cada uno), en serie y con pausa
DIAS_PURGA = 400        # la lista trae 12 meses: lo que terminó hace más ya no vuelve
MAX_AVISOS = 20
MAX_CODIGOS_NOTA = 10   # códigos de rio_cauce sin avisos que se nombran en el latido (sin_avisos)
# Con SENAMHI colgado un pedido tarda hasta ~96 s (3 intentos de 30 s y esperas de 2 y 4 s,
# _http.con_reintentos; ~126 s si además cada conexión tarda sus 10 s) y la tarea tiene 240 s
# (backend/tareas.py). La lista son tres pedidos en serie (vigentes y los historiales de dos años):
# ~290 s en el peor caso, aunque lo normal es ~2 s.
#   PLAZO_LISTA_S  si la lista terminó después de esto no se abre la transacción de escritura (el
#                  límite podría cortarla y llevarse el latido): solo el latido, falla 'lista'. Si
#                  el límite llega durante la descarga, el except escribe ese mismo latido.
#   PLAZO_S        no se pide otro detalle pasado esto: el último termina antes de ~200 s (~230 s).
#   PLAZO_RESPALDO_S  si la lista falló antes de esto, se prueba el respaldo: la capa de avisos (2
#                  intentos: hasta ~62 s) y la de estaciones (1 intento: hasta 30 s) terminan antes de
#                  ~205 s (~235 s si además cada conexión tarda sus 10 s: si el límite llega bajando la
#                  capa de estaciones, no se apaga ningún aviso y se escribe igual; bajando la de avisos,
#                  queda el latido con la falla 'lista'). Después, solo el latido.
# Así la escritura nunca empieza después de ~205 s (~235 s) y el latido se escribe siempre.
PLAZO_LISTA_S = 180
PLAZO_S = 100
PLAZO_RESPALDO_S = 110
# Sin estos campos el detalle no se entendió (no se guarda); sin alguno, se guarda con un aviso.
CAMPOS_DETALLE = ("inicio", "fin", "valor", "umbral_rojo")
# Un valor registrado más de estas veces el umbral rojo es un error de lectura (coma decimal,
# otra unidad...): el récord del Mashcón es 79,31 m3/s con umbral 18 (4,4 veces).
MAX_VECES_UMBRAL = 10
# Alertas 'aviso_hidro' (ver el docstring): nivel por nivel del aviso y la regla de en_capital, la
# misma que guardar.py aplica a caudal y nivel_bajo de ANA (los radios, en departamentos.py).
NIVEL_ALERTA = {2: "aviso", 3: "alerta", 4: "emergencia"}
RADIO_CIUDAD_M = round(CIUDAD_CERCA_KM * 1000)   # la estación está en la ciudad de referencia o junto a ella
RADIO_CUENCA_M = round(CIUDAD_RIO_KM * 1000)     # ... o cerca, y su río trazado pasa por la ciudad:
RADIO_CAUCE_M = round(RIO_CIUDAD_KM * 1000)      # el cauce a esta distancia o menos de la ciudad
MAX_DETALLE_ALERTA = 500    # caracteres del detalle de la alerta (las áreas oficiales pueden ser largas)

# La migración puede no estar aplicada todavía (el worker se despliega aparte).
SQL_HAY_TABLA = ("select to_regclass('public.aviso_hidrologico') is not null "
                 "and to_regclass('public.rio_vigilado') is not null")
AVISO_SIN_TABLA = ("aviso_hidrologico / rio_vigilado: faltan las tablas (migración pendiente); "
                   "no se consultó ni se guardó nada")
SQL_VIGILADAS = "select distinct estacion_senamhi from rio_vigilado where estacion_senamhi is not null"
# Las estaciones SENAMHI de los ríos con trazo (backend/mapas/cargar_cauces.py), para avisar si alguna se
# queda sin avisos; la tabla es de otra migración y puede faltar.
SQL_HAY_CAUCES = "select to_regclass('public.rio_cauce') is not null"
SQL_CAUCES = "select distinct unnest(estaciones_senamhi) from rio_cauce"
# Avisos con detalle: su fin (día de Lima) y su nivel, para volver a leerlo si la lista los cambia,
# y su sentido (el que fijó el detalle), para contar los que siguen indeterminados. emision es la marca
# del detalle leído (la traen los 106 detalles de 2026): el respaldo guarda inicio sin emision, y así
# el detalle de esos avisos se pide en cuanto la API vuelve.
SQL_CON_DETALLE = ("select ca, (fin at time zone 'America/Lima')::date, nivel, sentido from aviso_hidrologico "
                   "where inicio is not null and emision is not null")
# Primera sentencia de la transacción de escritura: pone en serie el beat y una corrida suelta.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('rios'))"
# Solo las columnas de la lista: el detalle (emision ... significado_rojo) no se pisa. Una fila
# sin nivel (pasa) no borra el que vino del detalle, y un título que no dice el sentido
# ('indeterminado') no borra el que fijó la leyenda del detalle.
SQL_AVISO = """
insert into aviso_hidrologico (ca, ce, numero, titulo, nivel, sentido, inicio_dia, fin_dia, duracion_h,
                               vigente, url, visto_en)
values (%(ca)s, %(ce)s, %(numero)s, %(titulo)s, %(nivel)s, %(sentido)s, %(inicio_dia)s, %(fin_dia)s,
        %(duracion_h)s, %(vigente)s, %(url)s, now())
on conflict (ca) do update set
  ce = excluded.ce, numero = excluded.numero, titulo = excluded.titulo,
  nivel = coalesce(excluded.nivel, aviso_hidrologico.nivel),
  sentido = case when excluded.sentido = 'indeterminado' then aviso_hidrologico.sentido else excluded.sentido end,
  inicio_dia = excluded.inicio_dia, fin_dia = excluded.fin_dia,
  duracion_h = excluded.duracion_h, vigente = excluded.vigente, url = excluded.url,
  visto_en = now(), ts_captura = now()
"""
# Los que ya no figuran como vigentes (también los que salieron de la lista de 12 meses).
SQL_NO_VIGENTES = "update aviso_hidrologico set vigente = false where vigente and not (ca = any(%s::int[]))"
# Respaldo: los vigentes que la capa no trae y cuyo fin (el de la API) aún no pasa. Si hay alguno no
# se apaga ningún aviso: la capa puede venir incompleta y su fin oficial dice que siguen.
SQL_SIGUEN = ("select ca, numero, fin from aviso_hidrologico where vigente and fin > now() "
              "and not (ca = any(%s::int[])) order by fin, ca")
# Respaldo (la capa del GeoServer, sin fin, emisión, valor ni áreas). Uno nuevo entra con su inicio, la
# leyenda roja de su juego y fin null. Uno guardado conserva lo de la API (número, título, url, inicio,
# valor, áreas...) y, si su fin aún no pasó, también el fin, fin_dia, duracion_h y emision (emision null
# si cambió el nivel: el detalle se vuelve a pedir cuando la API vuelva). Si su fin ya pasó y la capa lo
# sigue listando, SENAMHI lo extendió: queda sin fin (y sin emision, para releer el detalle) y su fin_dia
# no retrocede. El sentido lo fija el trigger con el título y la leyenda.
SQL_AVISO_CAPA = """
insert into aviso_hidrologico as a (ca, ce, numero, titulo, nivel, sentido, inicio_dia, fin_dia, duracion_h,
                                    vigente, url, visto_en, inicio, significado_rojo)
values (%(ca)s, %(ce)s, %(numero)s, %(titulo)s, %(nivel)s, %(sentido)s, %(inicio_dia)s, %(fin_dia)s,
        %(duracion_h)s, %(vigente)s, %(url)s, now(), %(inicio)s, %(significado_rojo)s)
on conflict (ca) do update set
  nivel = excluded.nivel,
  fin_dia = case when a.fin > now() then a.fin_dia else greatest(a.fin_dia, excluded.fin_dia) end,
  fin = case when a.fin > now() then a.fin end,
  duracion_h = case when a.fin > now() then a.duracion_h end,
  emision = case when a.fin > now() and a.nivel is not distinct from excluded.nivel then a.emision end,
  inicio = coalesce(a.inicio, excluded.inicio),
  significado_rojo = coalesce(a.significado_rojo, excluded.significado_rojo),
  vigente = true, visto_en = now(), ts_captura = now()
"""
# La red hidrométrica guardada (otra migración: puede faltar), para cotejar las estaciones del respaldo.
SQL_HAY_RED = "select to_regclass('public.hidro_senamhi_estacion') is not null"
SQL_RED = "select codigo, rio, lat, lon from hidro_senamhi_estacion"
# El nivel del detalle ("Aviso N°1169 ROJO") solo completa el de la lista si esta no lo trae. El
# sentido (título explícito o leyenda del detalle; _sentido) se escribe si se conoce.
SQL_DETALLE = """
update aviso_hidrologico set
  nivel = coalesce(nivel, %(nivel)s), sentido = coalesce(%(sentido)s, sentido),
  emision = %(emision)s, inicio = %(inicio)s, fin = %(fin)s, valor = %(valor)s, unidad = %(unidad)s,
  umbral_rojo = %(umbral_rojo)s, areas = %(areas)s, significado_rojo = %(significado_rojo)s, ts_captura = now()
where ca = %(ca)s
"""
SQL_PURGA = "delete from aviso_hidrologico where fin_dia < %s"
# Alertas de los avisos en curso (tipo 'aviso_hidro'). Primero se vuelve a leer lo que quedó en la
# BD tras el upsert y los detalles: el sentido es el que fijó el trigger (aviso_hidrologico_sentido)
# y el nivel, el de la lista o, si no lo trae, el del detalle.
SQL_EN_CURSO = ("select ca, nivel, sentido, fin, valor, unidad, umbral_rojo, areas, significado_rojo "
                "from aviso_hidrologico where ca = any(%s::int[])")
# Departamento de respaldo, si la API no lo trae: el de la estación en la tabla estacion (por el
# código que se guarda o el de la API) y, si tampoco, el de su río trazado (rio_cauce, "A, B").
SQL_DEPTO_ESTACION = ("select cod, departamento from estacion where cod = any(%s::text[]) "
                      "and departamento is not null")
SQL_DEPTO_CAUCE = ("select e.cod, r.departamento from rio_cauce r, unnest(r.estaciones_senamhi) as e(cod) "
                   "where e.cod = any(%s::text[]) and r.departamento is not null order by r.rio_ana")
SQL_BORRAR_ALERTAS = "delete from alerta where tipo = 'aviso_hidro'"
# Con vigentes ilegibles: solo las de los vigentes legibles (su referencia con y sin el año); las demás
# pueden ser de un aviso que no se entendió y se quedan hasta su fin.
SQL_BORRAR_ALERTAS_DE = "delete from alerta where tipo = 'aviso_hidro' and referencia = any(%s::text[])"
# Una fila por aviso. El punto es el de la estación que trae la lista de vigentes o, si no vino, el
# de la tabla estacion. en_capital: a RADIO_CIUDAD_M o menos de la ciudad de referencia, o a
# RADIO_CUENCA_M o menos con el río trazado de la estación (rio_cauce.estaciones_senamhi guarda el
# código de aviso_hidrologico.ce; se pasan los dos) a RADIO_CAUCE_M o menos de la ciudad; null si no
# se sabe dónde está la estación. Sin la tabla rio_cauce (otra migración), solo la primera regla.
_SQL_ALERTA_HIDRO = """
insert into alerta (tipo, referencia, zona, nivel, detalle, valor, umbral, geom, desde, hasta, cobertura, en_capital)
select 'aviso_hidro', %(referencia)s, %(zona)s, %(nivel)s, %(detalle)s, %(valor)s, %(umbral)s, p.geom,
       %(desde)s, %(hasta)s, null,
       case when p.geom is null then null
            else st_dwithin(p.geom::geography, c.g, {ciudad})
                 or (st_dwithin(p.geom::geography, c.g, {cuenca}) and {cauce})
       end
from (select coalesce(st_setsrid(st_makepoint(%(lon)s::float8, %(lat)s::float8), 4326),
                      (select e.geom from estacion e where e.cod = any(%(estaciones)s::text[]) and e.geom is not null
                        order by e.cod limit 1)) as geom) p,
     (select st_setsrid(st_makepoint(%(ciudad_lon)s::float8, %(ciudad_lat)s::float8), 4326)::geography as g) c
"""
_CAUCE_CERCA = ("exists (select 1 from rio_cauce r where r.estaciones_senamhi && %(estaciones)s::text[] "
                "and st_dwithin(r.geom::geography, c.g, {cauce}))").replace("{cauce}", str(RADIO_CAUCE_M))
SQL_ALERTA_HIDRO = (_SQL_ALERTA_HIDRO.replace("{ciudad}", str(RADIO_CIUDAD_M)).replace("{cuenca}", str(RADIO_CUENCA_M))
                    .replace("{cauce}", _CAUCE_CERCA))
SQL_ALERTA_HIDRO_SIN_CAUCES = (_SQL_ALERTA_HIDRO.replace("{ciudad}", str(RADIO_CIUDAD_M))
                               .replace("{cuenca}", str(RADIO_CUENCA_M)).replace("{cauce}", "false"))


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(lista: list[str], maximo: int) -> list[str]:
    if len(lista) <= maximo:
        return lista
    return lista[:maximo] + [f"... y {len(lista) - maximo} más"]


def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    base = {"via": None, "filas": None, "vigentes": None, "vigilados": [], "detalles": [], "indeterminados": [],
            "purgados": None, "alertas": None}
    return {**base, **datos, "fallas": fallas, "avisos": _recortar(avisos, MAX_AVISOS), "atribucion": ATRIBUCION}


def _latido(resumen: dict) -> None:
    """Latido en su propia transacción (cuando no hay nada más que escribir)."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))


def _previos() -> tuple[set[str], set[str], dict[int, tuple], bool] | None:
    """
    (estaciones SENAMHI vigiladas, estaciones SENAMHI de rio_cauce (vacío si no está la tabla),
    {ca: (día de Lima de su fin o None, nivel, sentido)} de los avisos con detalle, si está la tabla
    rio_cauce); None si faltan las tablas de la tarea.
    """
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLA)
        fila = cur.fetchone()
        if not (fila and fila[0]):
            return None
        cur.execute(SQL_VIGILADAS)
        vigiladas = {str(ce) for (ce,) in cur.fetchall()}
        cur.execute(SQL_CON_DETALLE)
        con_detalle = {ca: (fin_dia, nivel, sentido) for (ca, fin_dia, nivel, sentido) in cur.fetchall()}
        cauces: set[str] = set()
        cur.execute(SQL_HAY_CAUCES)
        fila = cur.fetchone()
        hay_cauces = bool(fila and fila[0])
        if hay_cauces:
            cur.execute(SQL_CAUCES)
            cauces = {str(ce) for (ce,) in cur.fetchall() if ce}
        return vigiladas, cauces, con_detalle, hay_cauces


def _params(f: fuente.FilaAviso) -> dict:
    return {"ca": f.ca, "ce": f.ce, "numero": f.numero, "titulo": f.titulo, "nivel": f.nivel,
            "sentido": f.sentido, "inicio_dia": f.inicio_dia, "fin_dia": f.fin_dia,
            "duracion_h": f.duracion_h, "vigente": f.vigente, "url": f.url}


def vigilados(filas: list[fuente.FilaAviso], vigiladas: set[str]) -> list[dict]:
    """Para el latido: los avisos vigentes de cada estación vigilada y su último aviso."""
    out: list[dict] = []
    for ce in sorted(vigiladas):
        suyas = sorted((f for f in filas if f.ce == ce), key=lambda f: (f.fin_dia, f.ca), reverse=True)
        out += [{"ce": f.ce, "numero": f.numero, "nivel": f.nivel, "vigente": f.vigente,
                 "fin_dia": None if f.sin_fin else f.fin_dia.isoformat()}
                for i, f in enumerate(suyas) if f.vigente or i == 0]
    return out


def sin_avisos(filas: list[fuente.FilaAviso], vigiladas: set[str], cauces: set[str] = frozenset()) -> list[str]:
    """
    Para el latido: las estaciones de los ríos (rio_vigilado, una nota por estación; rio_cauce, una
    sola nota) que no tienen ningún aviso en los 12 meses de la lista (el Mashcón tuvo 29 en 2025 y 24
    en 2026; el 18-12-2026 las 102 estaciones de la lista vieja tenían alguno). Así se nota si SENAMHI
    cambia el código de otra estación (lo hizo con seis el 17-12-2026): sus avisos dejarían de encender
    el río. Si la estación es el código NUEVO de una de fuente.CODIGOS_CAMBIADOS, lo dice: los avisos se
    guardan con el viejo.
    """
    con_avisos = {f.ce for f in filas}
    out = []
    for ce in sorted(vigiladas - con_avisos):
        viejo = fuente.CODIGO_GUARDADO.get(ce)
        out.append(f"la estación vigilada {ce} es el código nuevo de SENAMHI para {viejo}, pero los avisos se guardan "
                   f"con {viejo} (fuente.CODIGOS_CAMBIADOS): poner {viejo} en rio_vigilado.estacion_senamhi; hasta "
                   "entonces sus avisos no encienden el río"
                   if viejo else
                   f"la estación vigilada {ce} no tiene avisos en los últimos 12 meses (¿SENAMHI cambió su código? "
                   "ver fuente.CODIGOS_CAMBIADOS)")
    quietas = sorted(cauces - vigiladas - con_avisos)
    if quietas:
        nombres = [f"{ce} (código nuevo de {fuente.CODIGO_GUARDADO[ce]}: los avisos se guardan con el viejo)"
                   if ce in fuente.CODIGO_GUARDADO else ce for ce in quietas[:MAX_CODIGOS_NOTA]]
        mas = f" y {len(quietas) - MAX_CODIGOS_NOTA} más" if len(quietas) > MAX_CODIGOS_NOTA else ""
        out.append(f"{len(quietas)} estaciones SENAMHI de rio_cauce no tienen avisos en los últimos 12 meses (¿SENAMHI "
                   f"cambió su código? ver fuente.CODIGOS_CAMBIADOS): {', '.join(nombres)}{mas}")
    return out


def _detalle_viejo(f: fuente.FilaAviso, con_detalle: dict[int, tuple]) -> bool:
    """¿La lista cambió el fin o el nivel del aviso desde que se leyó su detalle? (lo corrigió o extendió)"""
    fin_dia, nivel, _ = con_detalle[f.ca]
    return ((fin_dia is not None and fin_dia != f.fin_dia)
            or (f.nivel is not None and nivel is not None and f.nivel != nivel))


def _cuadrar(f: fuente.FilaAviso, d: dict, avisos: list[str]) -> None:
    """Quita del detalle lo que no cuadra con la lista: mejor sin el dato que con uno equivocado."""
    fin = d.get("fin")
    if fin is not None and fin.astimezone(HORA_PERU).date() != f.fin_dia:
        avisos.append(f"detalle {f.ca} (aviso {f.numero}): su fin ({fin.astimezone(HORA_PERU):%d-%m-%Y %H:%M}) "
                      f"no es del día que da la lista ({f.fin_dia:%d-%m-%Y}); no se guardó el fin")
        d["fin"] = None
    valor, umbral = d.get("valor"), d.get("umbral_rojo")
    if valor is not None and umbral and valor / umbral > MAX_VECES_UMBRAL:
        avisos.append(f"detalle {f.ca} (aviso {f.numero}): el valor {valor:g} es más de {MAX_VECES_UMBRAL} veces "
                      f"el umbral rojo {umbral:g} (¿lectura equivocada?); no se guardaron")
        d["valor"] = d["umbral_rojo"] = None


def _sentido(f: fuente.FilaAviso, d: dict, avisos: list[str]) -> str | None:
    """
    Sentido que se guarda con el detalle: el del título si es explícito (INCREMENTO/DESCENSO); si
    no, el de la leyenda del nivel rojo; si tampoco, 'crecida' en "SITUACIÓN ACTUAL DEL CAUDAL ..."
    (se anota) y None en lo demás (la fila queda 'indeterminado' y cuenta como aviso). Si el
    título y la leyenda no coinciden, manda el título y se anota. Es la regla del trigger
    aviso_hidrologico_sentido (fuente.sentido_del_aviso): la tendencia del detalle (ascending) no
    decide, pero si contradice al sentido que queda, o lo sabe cuando nada más lo dice, se anota.
    """
    leyenda, tendencia = d.get("sentido"), d.get("tendencia")
    aviso = f"detalle {f.ca} (aviso {f.numero})"
    if f.sentido != "indeterminado":
        sentido, quien = f.sentido, "el título"
        if leyenda and leyenda != sentido:
            y_tendencia = " (y la tendencia que marca SENAMHI)" if tendencia == leyenda else ""
            avisos.append(f"{aviso}: el título dice {sentido} y la leyenda del detalle{y_tendencia}, {leyenda}; "
                          f"se deja {sentido}")
            return sentido
    else:
        sentido, quien = leyenda, "la leyenda"
        if sentido is None:
            marca = f"; SENAMHI marca tendencia de {tendencia}" if tendencia else ""
            if fuente.sentido_del_aviso(f.titulo) == "crecida":
                avisos.append(f"{aviso}: la leyenda no dice si es crecida o vaciante; queda crecida por el título "
                              f"(SITUACIÓN ACTUAL DEL CAUDAL){marca}")
                return "crecida"
            avisos.append(f"{aviso}: la leyenda no dice si es crecida o vaciante; queda indeterminado (cuenta como "
                          f"aviso){marca}")
            return None
    if tendencia and tendencia != sentido:
        avisos.append(f"{aviso}: SENAMHI marca tendencia de {tendencia} pero {quien} dice {sentido}; se deja {sentido}")
    return sentido


def _sentido_final(f: fuente.FilaAviso, detalles: dict[int, dict], con_detalle: dict[int, tuple]) -> str:
    """
    Sentido con el que queda el aviso en la BD tras la corrida (para contar los indeterminados): la
    regla del trigger (fuente.sentido_del_aviso) con la leyenda del detalle leído en esta corrida; sin
    detalle nuevo, el que ya tenía la BD con su detalle; sin ninguno, el del título.
    """
    if f.ca in detalles:
        return fuente.sentido_del_aviso(f.titulo, detalles[f.ca]["significado_rojo"])
    guardado = (con_detalle.get(f.ca) or (None, None, None))[2]
    return guardado or fuente.sentido_del_aviso(f.titulo)


def _bajar_detalles(filas: list[fuente.FilaAviso], vigiladas: set[str], con_detalle: dict[int, tuple],
                    inicio: float, fallas: list[str], avisos: list[str]) -> dict[int, dict]:
    """
    {ca: parámetros de SQL_DETALLE} de los avisos vigentes (de todo el país) que aún no tienen
    detalle o cuyo detalle quedó viejo: primero los de las estaciones vigiladas, después los de
    nivel más alto (un rojo o un naranja no espera detrás de diez amarillos: su sentido y su valor
    van a la alerta) y después los más nuevos, MAX_DETALLES como máximo, en serie y con pausa.
    inicio: time.monotonic().
    """
    pedir = sorted((f for f in filas if f.vigente and (f.ca not in con_detalle or _detalle_viejo(f, con_detalle))),
                   key=lambda f: (f.ce in vigiladas, f.nivel or 0, f.inicio_dia, f.ca), reverse=True)
    if len(pedir) > MAX_DETALLES:
        avisos.append(f"{len(pedir) - MAX_DETALLES} avisos vigentes sin detalle quedan para la próxima corrida "
                      f"(máximo {MAX_DETALLES} por corrida)")
    detalles: dict[int, dict] = {}
    for f in pedir[:MAX_DETALLES]:
        if time.monotonic() - inicio > PLAZO_S:
            avisos.append(f"detalle {f.ca}: no se pidió (la tarea ya lleva más de {PLAZO_S} s: SENAMHI responde "
                          "lento); queda para la próxima corrida")
            continue
        if f.ca in con_detalle:
            avisos.append(f"detalle {f.ca} (aviso {f.numero}): se vuelve a leer (la lista cambió su fin o su nivel)")
        fuente.pausa()   # también después de la lista: un pedido a la vez
        try:
            d = fuente.parsear_detalle(fuente.bajar_detalle(f.ca, f.ce_api))
        except Exception as e:
            log.warning("Avisos hidrológicos SENAMHI: detalle %s: %s", f.ca, _error(e))
            fallas.append(f"detalle:{f.ca}")
            avisos.append(f"detalle {f.ca} (aviso {f.numero}): {_error(e)}")
            if isinstance(e, _http.ServidorCaido):   # cada pedido fallaría al instante: quedan para la próxima
                avisos.append("los detalles que faltaban quedan para la próxima corrida (SENAMHI no deja conectar)")
                break
            continue
        if d.get("numero") is not None and d["numero"] != f.numero:
            fallas.append(f"detalle:{f.ca}")
            avisos.append(f"detalle {f.ca}: la página es del aviso {d['numero']}, no del {f.numero}; no se guardó")
            continue
        faltan = [k for k in CAMPOS_DETALLE if d.get(k) is None]
        if len(faltan) == len(CAMPOS_DETALLE):
            fallas.append(f"detalle:{f.ca}")
            avisos.append(f"detalle {f.ca} (aviso {f.numero}): no se entendió la página; no se guardó")
            continue
        if faltan:
            otra_vez = " (se vuelve a pedir en la próxima corrida)" if "inicio" in faltan else ""
            avisos.append(f"detalle {f.ca} (aviso {f.numero}): no se encontró {', '.join(faltan)}{otra_vez}")
        _cuadrar(f, d, avisos)
        detalles[f.ca] = {"ca": f.ca, "nivel": d.get("nivel"), "sentido": _sentido(f, d, avisos),
                          "emision": d.get("emision") or f.emision, "inicio": d.get("inicio"), "fin": d.get("fin"),
                          "valor": d.get("valor"), "unidad": d.get("unidad"), "umbral_rojo": d.get("umbral_rojo"),
                          "areas": d.get("areas"), "significado_rojo": d.get("significado_rojo")}
    return detalles


# ---------------------------------------------------------------------------------------
# Alertas de los avisos en curso (tipo 'aviso_hidro')
# ---------------------------------------------------------------------------------------
_CONECTORES = frozenset({"de", "del", "la", "las", "los", "y"})
_RIO_DEL_TITULO = re.compile(r"\bR[IÍ]O\s+(.+?)(?:\s+-\s+|\s*$)", re.I)


def _legible(texto: str | None) -> str | None:
    """'MADRE DE DIOS' -> 'Madre de Dios', 'PUERTO INCA' -> 'Puerto Inca' (None si no hay texto)."""
    palabras = (texto or "").split()
    if not palabras:
        return None
    return " ".join(p.lower() if i and p.lower() in _CONECTORES else p[:1].upper() + p[1:].lower()
                    for i, p in enumerate(palabras))


def departamento(texto: str | None) -> str | None:
    """Nombre canónico de un departamento ('HUANUCO' -> 'Huánuco'), solo si tiene ciudad de referencia."""
    nombre = nombre_departamento(texto) if texto else None
    return nombre if nombre in CIUDAD_REFERENCIA else None


def fin_oficial(f: fuente.FilaAviso, fin_detalle: datetime | None = None) -> datetime | None:
    """
    Hasta cuándo rige el aviso: el endDate de la lista (se lee en cada corrida: si SENAMHI lo extiende,
    se nota enseguida); sin él, el fin del detalle; sin ninguno, el final de su fin_dia en Lima. Un aviso
    del respaldo (sin_fin): el fin guardado, que SQL_AVISO_CAPA solo conserva si aún no pasó; si no hay,
    None: no se sabe y no se inventa (rige mientras la capa lo liste).
    """
    if f.sin_fin:
        return fin_detalle
    return f.fin or fin_detalle or datetime.combine(f.fin_dia + timedelta(days=1), hora(0, 0), HORA_PERU)


def _cifra(valor: float) -> str:
    return f"{valor:.2f}".rstrip("0").rstrip(".")


def _recortar_texto(texto: str, maximo: int) -> str:
    """Corta en el último espacio antes de `maximo` y agrega '…' si hizo falta."""
    if len(texto) <= maximo:
        return texto
    corte = texto[:maximo - 1].rsplit(" ", 1)[0].rstrip(" ,;:.")
    return corte + "…"


def detalle_alerta(f: fuente.FilaAviso, bd: dict, nivel: int, sentido: str) -> str:
    """
    El detalle de la alerta: río, estación, color, lo que registró la estación frente a su umbral
    rojo, las áreas que SENAMHI nombra y, en un rojo, qué significa ese nivel en este aviso.
    sentido: 'crecida' o 'indeterminado' (un aviso de cualquier color que no dice si sube o baja).
    """
    del_titulo = _RIO_DEL_TITULO.search(f.titulo or "")
    rio = _legible(f.rio) or _legible(del_titulo.group(1) if del_titulo else None)
    estacion = _legible(f.estacion)
    if sentido == "crecida":
        que = f"por crecida del río {rio}" if rio else "por crecida de un río"
    else:
        que = f"para el río {rio}" if rio else "para un río"
    texto = f"SENAMHI emitió un aviso hidrológico {NIVEL_COLOR[nivel]} {que}"
    if estacion:
        texto += f" (estación {estacion})"
    if sentido != "crecida":
        texto += "; no indica si es crecida o descenso"
    valor, umbral, unidad = bd.get("valor"), bd.get("umbral_rojo"), bd.get("unidad")
    u = f" {unidad}" if unidad else ""
    if valor is not None:
        texto += f". Registró {_cifra(valor)}{u}"
        if umbral is not None:
            texto += f" (umbral rojo: {_cifra(umbral)}{u})"
    partes = [texto]
    if bd.get("areas"):
        partes.append(bd["areas"].rstrip("."))
    if nivel == 4 and bd.get("significado_rojo"):
        partes.append(bd["significado_rojo"].rstrip("."))
    return _recortar_texto(". ".join(partes) + ".", MAX_DETALLE_ALERTA)


def referencia(f: fuente.FilaAviso, con_anio: bool = False) -> str:
    """'SENAMHI hidro N.º 1935' o, si dos avisos en curso comparten el número, 'SENAMHI hidro N.º 5 de 2025' (el año
    de su emisión: la numeración vuelve a 1 cada enero)."""
    anio = (f.emision or f.inicio or datetime.combine(f.inicio_dia, hora(0, 0), HORA_PERU)).year
    return f"SENAMHI hidro N.º {f.numero}" + (f" de {anio}" if con_anio else "")


def _con_alerta(filas: list[fuente.FilaAviso], bd: dict[int, dict],
                ahora: datetime) -> list[tuple[fuente.FilaAviso, dict, int, str]]:
    """
    (fila, lo de la BD, nivel 2 a 4, sentido) de los avisos en curso que dan alerta (alertas_de_avisos): los de
    crecida y los 'indeterminado' de cualquier color (también el amarillo: la web y titular.py ya dejan su río en
    'atentos', y la app desde su cambio de diciembre de 2026); nunca un 'descenso'.
    """
    out = []
    for f in filas:
        b = bd.get(f.ca)
        fin = fin_oficial(f, b.get("fin")) if b is not None else None
        if b is None or not f.vigente or (fin is not None and fin <= ahora):
            continue
        nivel = b.get("nivel") if b.get("nivel") is not None else f.nivel
        sentido = b.get("sentido")
        if nivel not in NIVEL_ALERTA or sentido not in ("crecida", "indeterminado"):
            continue
        out.append((f, b, nivel, sentido))
    return out


def alertas_de_avisos(filas: list[fuente.FilaAviso], bd: dict[int, dict], zonas: dict[int, str | None],
                      ahora: datetime, avisos: list[str]) -> list[dict]:
    """
    Parámetros de SQL_ALERTA_HIDRO de los avisos en curso (vigentes y con fin oficial después de
    `ahora`): 'crecida' con el nivel del aviso; 'indeterminado' de cualquier color como 'aviso'; nunca
    'descenso'. bd: lo que quedó en aviso_hidrologico (SQL_EN_CURSO: nivel, sentido, fin, valor,
    unidad, umbral_rojo, areas, significado_rojo). zonas: el departamento de cada aviso (None: sin
    alerta, se anota en `avisos`).
    """
    elegidos = _con_alerta(filas, bd, ahora)
    numeros = [f.numero for f, *_ in elegidos]
    repetidos = {n for n in numeros if numeros.count(n) > 1}
    out: list[dict] = []
    for f, b, nivel, sentido in elegidos:
        zona = zonas.get(f.ca)
        if zona is None:
            avisos.append(f"aviso hidrológico N.º {f.numero} (ca {f.ca}, estación {f.ce_api}): sin departamento "
                          "(ni en la API, ni en estacion, ni en rio_cauce); no se escribió su alerta")
            continue
        _, ciudad_lat, ciudad_lon = CIUDAD_REFERENCIA[zona]
        out.append({
            "referencia": referencia(f, f.numero in repetidos),
            "zona": zona,
            "nivel": NIVEL_ALERTA[nivel] if sentido == "crecida" else "aviso",
            "detalle": detalle_alerta(f, b, nivel, sentido),
            "valor": float(b["valor"]) if b.get("valor") is not None else None,
            "umbral": float(b["umbral_rojo"]) if b.get("umbral_rojo") is not None else None,
            "lat": f.lat, "lon": f.lon, "estaciones": sorted({f.ce, f.ce_api}),
            "desde": f.inicio if f.inicio and f.inicio > ahora else None,
            "hasta": fin_oficial(f, b.get("fin")),
            "ciudad_lat": ciudad_lat, "ciudad_lon": ciudad_lon,
        })
    return out


def _zonas(cur, filas: list[fuente.FilaAviso], hay_cauces: bool) -> dict[int, str | None]:
    """
    Departamento de cada aviso: el de la API; si no lo trae (o no se entiende), el de la estación en
    la tabla estacion (por ce o ce_api); si tampoco, el primero de rio_cauce.departamento de su río.
    """
    zonas = {f.ca: departamento(f.departamento) for f in filas}
    faltan = [f for f in filas if zonas[f.ca] is None]
    if not faltan:
        return zonas
    codigos = sorted({c for f in faltan for c in (f.ce, f.ce_api)})
    cur.execute(SQL_DEPTO_ESTACION, (codigos,))
    por_codigo: dict[str, str] = {}
    for cod, depto in cur.fetchall():
        if departamento(depto):
            por_codigo.setdefault(str(cod), departamento(depto))
    for f in faltan:
        zonas[f.ca] = por_codigo.get(f.ce) or por_codigo.get(f.ce_api)
    faltan = [f for f in faltan if zonas[f.ca] is None]
    if faltan and hay_cauces:
        cur.execute(SQL_DEPTO_CAUCE, (codigos,))
        por_cauce: dict[str, str] = {}
        for cod, deptos in cur.fetchall():
            primero = next((d for d in map(departamento, str(deptos).split(",")) if d), None)
            if primero:
                por_cauce.setdefault(str(cod), primero)
        for f in faltan:
            zonas[f.ca] = por_cauce.get(f.ce) or por_cauce.get(f.ce_api)
    return zonas


def _escribir_alertas(cur, filas: list[fuente.FilaAviso], ahora: datetime, hay_cauces: bool,
                      avisos: list[str], todas: bool = True) -> int:
    """
    Reescribe las alertas 'aviso_hidro' (dentro de la transacción, tras el upsert y los detalles). todas: la
    lista de vigentes se leyó entera (los ambiguos cuentan como vigentes) y se borran todas las de antes; si
    no (vigentes ilegibles), solo las de los vigentes legibles, con o sin el año en la referencia.
    """
    vigentes = [f for f in filas if f.vigente]
    bd: dict[int, dict] = {}
    if vigentes:
        cur.execute(SQL_EN_CURSO, ([f.ca for f in vigentes],))
        for ca, nivel, sentido, fin, valor, unidad, umbral, areas, significado in cur.fetchall():
            bd[ca] = {"nivel": nivel, "sentido": sentido, "fin": fin, "valor": valor, "unidad": unidad,
                      "umbral_rojo": umbral, "areas": areas, "significado_rojo": significado}
    # el departamento (con sus consultas de respaldo) solo de los que dan alerta
    zonas = _zonas(cur, [f for f, *_ in _con_alerta(vigentes, bd, ahora)], hay_cauces)
    alertas = alertas_de_avisos(vigentes, bd, zonas, ahora, avisos)
    if todas:
        cur.execute(SQL_BORRAR_ALERTAS)
    elif vigentes:
        cur.execute(SQL_BORRAR_ALERTAS_DE, (sorted({referencia(f, x) for f in vigentes for x in (False, True)}),))
    if alertas:
        cur.executemany(SQL_ALERTA_HIDRO if hay_cauces else SQL_ALERTA_HIDRO_SIN_CAUCES, alertas)
    return len(alertas)


# ---------------------------------------------------------------------------------------
# Respaldo: los avisos vigentes desde la capa del GeoServer (ver el docstring)
# ---------------------------------------------------------------------------------------
def _red_guardada() -> dict[str, tuple] | None:
    """{codigo: (rio, lat, lon)} de hidro_senamhi_estacion; None si falta la tabla."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_RED)
        fila = cur.fetchone()
        if not (fila and fila[0]):
            return None
        cur.execute(SQL_RED)
        return {str(codigo): (rio, lat, lon) for codigo, rio, lat, lon in cur.fetchall()}


def cotejar(filas: list[fuente.FilaAviso], red: dict[str, tuple] | None,
            avisos: list[str]) -> tuple[list[fuente.FilaAviso], list[str]]:
    """
    (filas que se guardan, motivos de las que no) de los avisos de la capa frente a la red guardada ({codigo:
    (rio, lat, lon)}): si la estación del aviso está ahí y su punto queda a más de red_hidro.CERCA_KM, el
    código no es de fiar y el aviso no se guarda; si no está (6 de las 104 estaciones con avisos en 2026
    no son de la red de monitoreo), se guarda con una nota. El río es el del título (en 2026 coincidió con
    el waterBody de la API en 1936 de 1943 avisos, y lo traen todos) y, si el título no lo trae, el de la red.
    """
    if not red:
        avisos.append("respaldo: no hay red hidrométrica guardada (hidro_senamhi_estacion) para cotejar las estaciones "
                      "de los avisos")
        return list(filas), []
    ok, malas, sueltas = [], [], []
    for f in filas:
        codigo = f.ce_api if f.ce_api in red else f.ce if f.ce in red else None
        if codigo is None:
            sueltas.append(f.ce_api)
            ok.append(f)
            continue
        rio, lat, lon = red[codigo]
        if f.lat is not None and lat is not None:
            km = red_hidro.distancia_km(f.lat, f.lon, float(lat), float(lon))
            if km > red_hidro.CERCA_KM:
                malas.append(f"id {f.ca} (N.º {f.numero}): la estación {f.ce_api} del aviso está a {km:.1f} km de la "
                             "guardada con ese código")
                continue
        ok.append(f if _RIO_DEL_TITULO.search(f.titulo) or not rio else replace(f, rio=rio))
    if sueltas:
        avisos.append(f"respaldo: estaciones de avisos que no están en la red hidrométrica guardada (no se cotejaron): "
                      f"{', '.join(sorted(set(sueltas)))}")
    return ok, malas


def _params_capa(f: fuente.FilaAviso) -> dict:
    return {**_params(f), "inicio": f.inicio, "significado_rojo": f.significado_rojo}


class _SinRespaldo(Exception):
    """El respaldo no sirvió (el motivo va en el latido)."""


def _respaldo(ahora: datetime, inicio: float, previos: tuple, motivo: str, avisos: list[str]) -> dict:
    """
    Los avisos vigentes desde la capa del GeoServer cuando la lista de la API no sirvió (`motivo`, para el
    latido). Escribe en una transacción (con el candado) los de la capa (SQL_AVISO_CAPA), apaga los que no
    están (si la capa se pudo comprobar y se entendió entera, y no falta ninguno cuyo fin de la API aún no
    pasa: SQL_SIGUEN), reescribe las alertas y deja el latido con
    via 'geoserver'. _SinRespaldo (sin escribir nada) si no hay tiempo, si la capa no responde, viene vacía
    o con otra forma, o si la capa de estaciones dice que la base de SENAMHI no está al día.
    """
    vigiladas, _, con_detalle, hay_cauces = previos
    tardo = time.monotonic() - inicio
    if tardo > PLAZO_RESPALDO_S:
        raise _SinRespaldo(f"no se intentó: la tarea ya lleva {tardo:.0f} s (máximo {PLAZO_RESPALDO_S} s)")
    try:
        leida = fuente.bajar_capa(ahora)
    except Exception as e:
        raise _SinRespaldo(f"capa {fuente.CAPA_AVISOS}: {_error(e)}") from e
    if not leida.filas and not leida.vigentes_ilegibles:
        raise _SinRespaldo(f"la capa {fuente.CAPA_AVISOS} vino vacía: sin la API no se puede saber si de verdad no hay "
                           "ningún aviso vigente")
    notas = [f"{motivo}; se usó la capa {fuente.CAPA_AVISOS} del GeoServer: solo los avisos vigentes, sin fecha de fin, "
             "valor medido ni áreas (rigen mientras la capa los liste)"]
    try:
        notas.append(f"respaldo: la red hidrométrica del GeoServer está al día ({red_hidro.red_al_dia(ahora)})")
        comprobada = True
    except red_hidro.CapaVieja as e:
        raise _SinRespaldo(f"{_error(e)}; los avisos salen de la misma base y pueden estar igual de atrasados") from e
    except Exception as e:
        comprobada = False
        notas.append(f"respaldo: no se pudo comprobar que la base de SENAMHI esté al día ({_error(e)}): no se apagó "
                     "ningún aviso")
    avisos += notas
    filas, malas = cotejar(leida.filas, _red_guardada(), avisos)
    ilegibles = leida.vigentes_ilegibles + malas
    fallas: list[str] = []
    if ilegibles:
        fallas.append("vigentes_ilegibles")
        avisos.append(f"la capa trae {len(ilegibles)} avisos que no se entienden o no cuadran ({'; '.join(ilegibles[:5])}"
                      f"{'; ...' if len(ilegibles) > 5 else ''}): no se guardaron, no se apagó ningún aviso y las alertas "
                      "que no son de un vigente legible se quedan hasta su fin")
    apagar = comprobada and not ilegibles
    indeterminados = sorted(f.ca for f in filas if ((con_detalle.get(f.ca) or (None, None, None))[2]
                                                     or fuente.sentido_del_aviso(f.titulo, f.significado_rojo))
                            == "indeterminado")
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        if filas:
            cur.executemany(SQL_AVISO_CAPA, [_params_capa(f) for f in filas])
        if apagar:
            cur.execute(SQL_SIGUEN, ([f.ca for f in filas],))
            siguen = cur.fetchall()
            if siguen:
                apagar = False
                cuales = "; ".join(f"N.º {numero} hasta el {fin.astimezone(HORA_PERU):%d-%m %H:%M}"
                                   for _, numero, fin in siguen[:5]) + ("; ..." if len(siguen) > 5 else "")
                avisos.append(f"respaldo: la capa no trae {len(siguen)} avisos que según la API siguen vigentes "
                              f"({cuales}): no se apagó ningún aviso y sus alertas siguen hasta su fin")
        if apagar:
            cur.execute(SQL_NO_VIGENTES, ([f.ca for f in filas],))
        alertas = _escribir_alertas(cur, filas, ahora, hay_cauces, avisos, todas=apagar)
        resumen = _resumen(fallas, avisos, via="geoserver", filas=len(filas), vigentes=len(filas),
                           vigilados=vigilados(filas, vigiladas), indeterminados=indeterminados, alertas=alertas)
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))
    log.warning("Avisos hidrológicos SENAMHI por el respaldo (la API no sirvió): %s", resumen)
    return resumen


def _lista_o_respaldo(ahora: datetime, inicio: float, previos: tuple, falla: str, motivo: str, error: Exception,
                      avisos: list[str], **datos) -> dict:
    """El respaldo (_respaldo); si tampoco sirve, el latido con `falla` y los dos motivos, y la excepción de la lista."""
    try:
        return _respaldo(ahora, inicio, previos, motivo, list(avisos))
    except _SinRespaldo as e:
        log.error("Avisos hidrológicos SENAMHI: tampoco sirvió el respaldo: %s", e)
        _latido(_resumen([falla], avisos + [motivo, f"respaldo: {e}"], **datos))
    raise error


def actualizar(ahora: datetime | None = None) -> dict:
    """Tarea 'rios' (Celery la llama sin argumentos; `ahora` (UTC) es para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    hoy = ahora.astimezone(HORA_PERU).date()
    inicio = time.monotonic()
    fallas: list[str] = []
    avisos: list[str] = []
    previos = _previos()
    if previos is None:
        resumen = _resumen(["migracion"], [AVISO_SIN_TABLA])
        _latido(resumen)
        log.warning("Avisos hidrológicos SENAMHI: %s", AVISO_SIN_TABLA)
        return resumen
    vigiladas, cauces, con_detalle, hay_cauces = previos
    if not vigiladas:
        avisos.append("rio_vigilado no tiene estaciones SENAMHI: ningún aviso tiene prioridad para el detalle")

    # 1) Lista (descargas antes de abrir la transacción: no se deja una transacción esperando la red). Si
    #    no responde o viene rara, el respaldo (la capa del GeoServer).
    caida = None
    try:
        lista = fuente.bajar_lista(hoy)
    except Exception as e:
        log.error("Avisos hidrológicos SENAMHI: no se pudo bajar la lista: %s", _error(e))
        caida = e
    if caida is not None:
        return _lista_o_respaldo(ahora, inicio, previos, "lista", f"lista: {_error(caida)}", caida, avisos)
    tardo = time.monotonic() - inicio
    if tardo > PLAZO_LISTA_S:
        motivo = (f"la lista tardó {tardo:.0f} s (SENAMHI responde lento; máximo {PLAZO_LISTA_S} s): no se guardó "
                  "nada para no pasarse del límite de la tarea; se vuelve a pedir en la próxima corrida")
        log.error("Avisos hidrológicos SENAMHI: %s", motivo)
        _latido(_resumen(["lista"], avisos + [f"lista: {motivo}"]))
        raise TimeoutError(f"Avisos hidrológicos SENAMHI: {motivo}")
    leida = fuente.leer_lista(lista, hoy)
    filas = leida.filas
    if len(filas) < MIN_FILAS:
        motivo = (f"la lista de 12 meses trae {len(filas)} avisos legibles (se esperan ~1700 a 2200, mínimo "
                  f"{MIN_FILAS}): la API cambió o vino incompleta; no se guardó nada")
        return _lista_o_respaldo(ahora, inicio, previos, "lista_rara", f"lista: {motivo}",
                                 ValueError(f"Avisos hidrológicos SENAMHI: {motivo}"), avisos, filas=len(filas))
    avisos += sin_avisos(filas, vigiladas, cauces)

    # Si las dos señales de vigencia no coinciden (SENAMHI cambió la API, o un aviso salió en la lista
    # de vigentes y en el historial a la vez), no se apaga ningún aviso: mejor uno encendido de más que
    # uno vigente apagado sin aviso.
    ambiguos = [f for f in filas if f.ambiguo]
    if ambiguos:
        fallas.append("vigente_ambiguo")
        numeros = ", ".join(str(f.numero) for f in ambiguos[:5]) + (" ..." if len(ambiguos) > 5 else "")
        avisos.append(f"vigencia ambigua en {len(ambiguos)} avisos (N.º {numeros}): la lista de vigentes y el status "
                      "del aviso no coinciden; se toman como vigentes y no se apagó ningún aviso")
    # Lo mismo si la lista de vigentes trae avisos que no se entienden: pueden seguir en curso, y si la
    # API cambió solo ese pedido el historial basta para pasar MIN_FILAS (sin esto se apagarían todos).
    ilegibles = leida.vigentes_ilegibles
    if ilegibles:
        fallas.append("vigentes_ilegibles")
        cuales = "; ".join(ilegibles[:5]) + ("; ..." if len(ilegibles) > 5 else "")
        avisos.append(f"la lista de vigentes trae {len(ilegibles)} avisos que no se entienden ({cuales}): ¿cambió la "
                      "API? No se guardaron, no se apagó ningún aviso y las alertas que no son de un vigente legible "
                      "se quedan hasta su fin")
    if leida.historial_ilegibles:
        avisos.append(f"{leida.historial_ilegibles} avisos del historial no se entienden y se saltaron (¿cambió la API?)")
    apagar = not ambiguos and not ilegibles

    # 2) Detalles de los vigentes que aún no lo tienen (o cuyo detalle quedó viejo), vigilados primero.
    detalles = _bajar_detalles(filas, vigiladas, con_detalle, inicio, fallas, avisos)
    indeterminados = sorted(f.ca for f in filas if f.vigente
                            and _sentido_final(f, detalles, con_detalle) == "indeterminado")

    # 3) Escritura y latido en una sola transacción, con el candado. Las alertas se reescriben en cada
    # corrida (con la vigencia ambigua también: esos avisos cuentan como vigentes); con vigentes
    # ilegibles, solo las de los legibles: las demás se quedan hasta su fin oficial (alerta.hasta).
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        cur.executemany(SQL_AVISO, [_params(f) for f in filas])
        if apagar:
            cur.execute(SQL_NO_VIGENTES, ([f.ca for f in filas if f.vigente],))
        if detalles:
            cur.executemany(SQL_DETALLE, list(detalles.values()))
        alertas = _escribir_alertas(cur, filas, ahora, hay_cauces, avisos, todas=not ilegibles)
        cur.execute(SQL_PURGA, (hoy - timedelta(days=DIAS_PURGA),))
        purgados = cur.rowcount
        resumen = _resumen(fallas, avisos, via="api", filas=len(filas), vigentes=sum(f.vigente for f in filas),
                           vigilados=vigilados(filas, vigiladas), detalles=list(detalles),
                           indeterminados=indeterminados, purgados=purgados, alertas=alertas)
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))

    if fallas:
        log.warning("Avisos hidrológicos SENAMHI con fallas parciales: %s", resumen)
    else:
        log.info("Avisos hidrológicos SENAMHI: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
