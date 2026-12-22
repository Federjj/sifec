"""
Avisos oficiales de SENAMHI: áreas sombreadas en el mapa y alertas por departamento.

La tarea 'avisos' (cada hora) llama a actualizar(), que:
  1. Lee la tabla de avisos meteorológicos y se queda con los emitidos o vigentes (sin los
     cancelados, los terminados ni los originales de una actualización vigente: "(ACTUALIZACIÓN
     DEL AVISO 373)" reemplaza al 373, que puede seguir listado a la vez). La tabla es la lista de
     la API; si la API no responde (desde fuera del Perú no deja conectar) o su lista no trae ningún
     aviso sin terminar, la arma la GeoServer en la misma corrida (fuente.tabla_respaldo, ver
     "Respaldo" abajo).
  2. Baja por WFS los polígonos de cada aviso nuevo, guardado hace más de REFRESCO_HORAS, de
     lluvia sin ícono (guardado antes de la migración de íconos) o, con la API, guardado con un
     título provisional del respaldo: el polígono de un aviso no cambia una vez emitido (las
     correcciones salen con otro número) y la GeoServer es lenta (un aviso de temperatura pesa
     1,3 MB por día). Pasados PLAZO_S desde el inicio de la corrida no se empieza otro aviso, ni
     un pedido que colgado no dejaría escribir antes del soft limit de la tarea (LIMITE_S): lo
     suyo se conserva y queda como falla 'aviso N'. Con
     la API, si a alguno de esos le falta el párrafo general o, si es de lluvia, el de algún día,
     lee la página de avisos vigentes (una vez, opcional; si cae se usan los textos guardados). Un
     texto que falta se reintenta así cada REFRESCO_HORAS, no en cada corrida.
  3. Baja el aviso de lluvia de 24 h (siempre, cambia cada día).
  4. En una transacción (con un candado para que dos corridas no se pisen): reemplaza en
     aviso_senamhi lo de las fuentes que respondieron (la geometría se une por nivel y se
     simplifica en SQL, los departamentos salen de las estaciones que caen dentro y las
     anclas del ícono, del mayor círculo inscrito de cada parte), completa los departamentos
     de las áreas de lluvia bajadas (abajo) y vuelve a escribir las alertas.

Departamentos de un área de lluvia (aviso_senamhi.departamentos): los de las estaciones que caen
dentro (o el de la más cercana, si el área es chica), más el de cada ciudad de referencia
(departamentos.CIUDAD_REFERENCIA) que el área contiene o tiene a RADIO_CAPITAL_M o menos, y el
Callao si el área pasa a RADIO_CALLAO_M o menos de su ciudad (no tiene estaciones de SENAMHI). Si
el detalle de la API nombra los departamentos del mapa (son del mapa, no de cada nivel), mandan
esos: de lo anterior quedan los que nombra (y el Callao), y los que nombra sin estaciones ni
ciudad en ningún área del mapa van al área de menor nivel. Sin el detalle (mapas armados, 24 h),
queda lo anterior.

Íconos y lectura del texto (backend/ingesta/lectura_aviso.py; derivados, el frontend los
rotula "basado en el aviso de SENAMHI"): cada fila guarda el párrafo oficial de su día
(texto_dia; None si su fecha no es la del mapa), el ícono (gota, gota con rayo o copo; None si
no es de lluvia) y la lectura del párrafo general (descargas, granizo, ráfagas, mm/día...). Si
la tabla aún no tiene esas columnas (migración de íconos pendiente), los avisos se guardan
igual, sin íconos (SQL_PREVIOS_V1, SQL_AREA_V1), y el latido lo avisa.

Regla de "no borrar lo que no se pudo consultar": si la tabla no responde (o trae una fila
activa que no se entiende, o una sin etiqueta que aún no termina), los avisos meteorológicos
guardados se quedan y solo se reemplaza lo que se volvió a bajar; si falla el WFS de un aviso
(o no trae polígonos), se queda lo suyo; si falla el de 24 h (o su vista está vacía o
detenida), igual. Lo terminado (fin pasado) se borra siempre, y el original de una
actualización también, salvo que la actualización no se haya podido bajar nunca (entonces el
original se queda hasta que se pueda). Si la actualización empieza otro día, del original (que
SENAMHI sigue listando) se borran solo los mapas que terminan después de ese inicio: el de hoy
sigue siendo el aviso oficial hasta su fin (en 2024 y 2025, 3 de las 13 actualizaciones salieron
así, con el original de nivel naranja en curso y la actualización para el día siguiente). Un aviso
que la tabla da por cancelado se borra aunque la tabla no se haya leído entera. La tabla del respaldo
nunca cuenta como entera: lo guardado que la GeoServer no trae se queda hasta su fin. Las alertas viven
lo mismo que sus polígonos: en cada corrida se borran todas las de la tarea y se vuelven a escribir
desde las áreas de lluvia que quedaron en aviso_senamhi (fin > now(), lo mismo que muestra
aviso_vigente). Con la tabla caída se quedan las de los avisos que se quedan; las de un aviso
cancelado o terminado se van con sus polígonos. Única excepción, el aviso de 24 h: la capa trae
solo el último y la clave de aviso_senamhi no deja guardar dos, así que uno nuevo que sale antes de
las 13:00 reemplaza en el mapa al que rige hasta esa hora; las alertas de ese anterior se conservan
hasta su fin, que es el inicio del nuevo (conservar_24h).

Alertas: una fila por aviso de lluvia (tema 'lluvia', o el de 24 h), mapa (día), departamento y
nivel L de las áreas que nombran a ese departamento, también las de los días que aún no empiezan
(alerta_actual las muestra desde su `desde`). tipo 'aviso', zona = departamento, nivel: Nivel 2
(amarillo) -> 'aviso', Nivel 3 (naranja) -> 'alerta', Nivel 4 (rojo) -> 'emergencia'; desde y
hasta = la vigencia del mapa; referencia estable: 'SENAMHI aviso 376' o 'SENAMHI lluvia 24h'. De
las áreas del mapa de nivel L o más (acumulado a propósito: el rojo dentro del naranja también es
naranja): cobertura = estaciones del departamento dentro / estaciones del departamento (las de la
tabla estacion con departamento y punto; None si no tiene, como el Callao) y en_capital = alguna
contiene su ciudad de referencia o pasa a RADIO_CAPITAL_M o menos. El detalle dice el día y el
nivel ("Lluvias de nivel rojo el domingo 20 dic.") y el texto general del aviso.

Respaldo (via 'geoserver'; ver tabla_respaldo en backend/connectors/senamhi_avisos.py). Si la tabla
de la GeoServer se armó entera, la corrida no tiene falla: la nota va a 'avisos' (la web lee las
fallas y avisaría "SIFEC no pudo leer los avisos" sin motivo); si también falla, las fallas de
siempre ('tabla', o 'tabla incompleta' si la API trajo algo). Lo que cambia con el respaldo:
  - Los avisos nuevos llevan un título provisional con su tipo ("PRECIPITACIONES (TÍTULO
    PROVISIONAL)") y el enlace a la lista de avisos del observatorio, sin textos oficiales; los ya
    guardados conservan los suyos. Cuando la API vuelve, los de título provisional se vuelven a
    bajar enteros: misma clave en aviso_senamhi, así que no se duplica nada.
  - No se piden textos ni detalles a la API. Los departamentos de cada mapa de lluvia salen de
    view_aviso_aux (los mismos que nombra el detalle de la API).
  - Lo guardado no se borra porque la GeoServer no lo traiga (tabla nunca entera); un aviso
    cancelado (pub 4) sí se borra. Un mapa que SENAMHI dio por reemplazado (pub 5) se deja de
    mostrar cuando los avisos que pueden reemplazarlo ya están en el mapa, como el original de una
    actualización (_decidir_respaldo); los avisos se recorren del número mayor al menor para saberlo.
  - Un aviso que puede ser un borrador (solo filas pub 1, posterior al último publicado) se muestra
    cuando empieza su día o si sigue así ESPERA_SIN_CONFIRMAR (puede ser un aviso publicado sin la
    marca: 41 de 2023 a 2026, y ningún borrador quedó sin publicarse); antes, solo una nota. La hora
    en que se vio primero se guarda en el latido (sin_confirmar) y se lee en la corrida siguiente
    (SQL_SIN_CONFIRMAR); una corrida sin el respaldo la conserva.

Resumen del latido 'avisos':
  vigentes      números emitidos o vigentes según la tabla (None si la tabla no respondió)
  bajados       avisos cuyos polígonos se bajaron en esta corrida
  reusados      avisos que ya estaban guardados y no se volvieron a bajar
  areas         filas (aviso, mapa, nivel) escritas
  lluvia24h     fecha del aviso de 24 h vigente (None si no hay o si no respondió)
  alertas       alertas escritas (una por aviso, mapa, departamento y nivel)
  parciales     fallas que no frenan nada (fuente.parciales(): detalles de otros avisos para los
                textos, mapas armados porque el detalle no respondió, departamentos de
                view_aviso_aux); el detalle va en 'avisos'
  via           de dónde salió la tabla: 'api', 'geoserver' (respaldo) o None (de ninguna)
  sin_confirmar {"2026-532": hora ISO en que se vio primero} de los avisos que pueden ser
                borradores, también los que ya se muestran (solo con el respaldo; {} con la API)
  fallas        'tabla', 'tabla incompleta', 'aviso N' (WFS caído o sin polígonos, o no se pidió
                por el PLAZO_S o el plazo de los pedidos), 'lluvia24h', 'migracion' (falta la tabla)
  avisos        detalle: errores, polígonos descartados, actualizaciones, aviso de 24 h
                desactualizado o que aún no empieza, página de textos caída, migración de íconos
                pendiente, las fallas parciales, departamentos con estaciones en un área que el
                detalle no nombra...
  lectura       de las filas escritas: iconos ({"376": "gota", "24h": "gota"}),
                fecha_no_coincide (["aviso 375 mapa 2"]: párrafo de otro día, no se guarda),
                mm_literal (con párrafo del día pero sin mm/día leídos: se muestra literal) y
                sin_general (avisos de lluvia sin párrafo general: se reintentan cada
                REFRESCO_HORAS). None sin la migración de íconos.

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.avisos
"""
from __future__ import annotations

import dataclasses
import json
import logging
import re
from datetime import date, datetime, time, timedelta, timezone
from time import monotonic
from typing import NamedTuple

from backend.connectors import senamhi_avisos as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.db import conectar
from backend.ingesta import lectura_aviso
from backend.ingesta.departamentos import CIUDAD_REFERENCIA, nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO
from backend.ingesta.lectura_aviso import en_claro, intensidad

log = logging.getLogger(__name__)

TOLERANCIA_GRADOS = 0.005     # simplificación de los polígonos (~550 m)
REFRESCO_HORAS = 6            # un aviso ya guardado se vuelve a bajar pasado este tiempo
# No se empieza a bajar otro aviso pasado este tiempo desde el inicio de la corrida (una normal tarda
# menos de un minuto; sin la API, ~30 s más: ~22 s de la API que no deja conectar y la tabla del
# respaldo, de 6 a 11 s el 21-12-2026).
PLAZO_S = 240
# Y ningún pedido se empieza si colgado (fuente.peor_s: hasta ~126 s, cada intento con 10 s para
# conectar y 30 para leer) terminaría después de LIMITE_S - ESCRITURA_S desde el arranque; hasta el
# último aviso, además, se le guarda su lugar al de 24 h (fuente.plazo_pedidos). Así la escritura
# empieza a lo sumo a los 530 s y cabe antes del soft limit de backend/tareas.py (LIMITE_S). Sin ese
# plazo, con la GeoServer colgada, el último aviso (view_aviso_aux y su primer mapa, ~252 s) y el de
# 24 h (~126 s) llevaban la escritura a los ~617 s: pasado el soft, la corrida no dejaba ni su latido.
LIMITE_S = 600
ESCRITURA_S = 70              # la transacción de escritura, con el candado
_reloj = monotonic            # las pruebas lo reemplazan
# Un posible borrador (solo filas pub 1) que sigue así este tiempo ya no parece uno y se muestra: los
# del 21-12-2026 salieron a los 50 a 110 min (ver el respaldo en el docstring del conector).
ESPERA_SIN_CONFIRMAR = timedelta(hours=3)
REF_24H = "SENAMHI lluvia 24h"
NIVEL_ALERTA = {2: "aviso", 3: "alerta", 4: "emergencia"}
RADIO_CAPITAL_M = 2_000       # el área llega a la ciudad de referencia: la contiene o pasa a 2 km o menos
RADIO_CALLAO_M = 8_000        # el Callao (sin estaciones de SENAMHI) entra si el área pasa a 8 km o menos
# {departamento: [lon, lat]} de las ciudades de referencia, para SQL_LLUVIA_VIGENTE.
CIUDADES_JSON = json.dumps({d: [lon, lat] for d, (_, lat, lon) in CIUDAD_REFERENCIA.items()}, ensure_ascii=False)

# Título oficial del producto (encabezado de https://www.senamhi.gob.pe/?p=aviso-24H).
TITULO_24H = "AVISO DE CORTO PLAZO ANTE LLUVIAS INTENSAS"
# Texto oficial de cada nivel en el visor https://www.senamhi.gob.pe/mapas/mapa-24H/
DESCRIPCION_24H = {
    2: "Pronóstico de precipitaciones acumuladas en 24 horas de intensidad moderada.",
    3: "Pronóstico de precipitaciones acumuladas en 24 horas de intensidad fuerte y pueden "
       "producir aniegos e inundaciones pluviales.",
    4: "Pronóstico de precipitaciones acumuladas en 24 horas de intensidad extrema y pueden "
       "producir inundaciones pluviales.",
}
_TEXTO_24H = {
    2: "Lluvia de intensidad moderada",
    3: "Lluvia de intensidad fuerte, con posibles aniegos e inundaciones",
    4: "Lluvia de intensidad extrema, con posibles inundaciones",
}

# Las migraciones de aviso_senamhi pueden no estar aplicadas todavía (el worker se despliega
# aparte): sin la tabla no se hace nada; con la tabla pero sin las columnas de íconos (texto_dia,
# icono, lectura, anclas) los avisos oficiales se siguen guardando, sin íconos.
SQL_HAY_TABLA = (
    "select to_regclass('public.aviso_senamhi') is not null, "
    "exists (select 1 from information_schema.columns where table_schema = 'public' "
    "and table_name = 'aviso_senamhi' and column_name = 'anclas')"
)
AVISO_SIN_TABLA = "aviso_senamhi: falta la tabla (migración pendiente); no se consultó ni se guardó nada"
AVISO_SIN_ICONOS = "aviso_senamhi: falta la migración de íconos; se guardan sin íconos"
# Avisos guardados (para no volver a bajarlos): año, número, captura, párrafo general, título,
# enlace, emisión y mapas (lo que el respaldo conserva), párrafos por día ({"1": "El miércoles
# 23..."}) y si es de lluvia y no tiene ícono (se guardó antes de la migración de íconos): ese se
# vuelve a bajar aunque sea reciente. Uno guardado después siempre tiene ícono (gota, si no se leyó
# su párrafo general): no se mira la lectura, porque un aviso cuyo párrafo no está en la página se
# volvería a pedir al WFS cada hora durante toda su vigencia; sus textos se reintentan cada
# REFRESCO_HORAS, con los polígonos.
SQL_PREVIOS = (
    "select anio, numero, min(ts_captura), max(descripcion), max(titulo), max(url), max(emision), "
    "array_agg(distinct mapa order by mapa), "
    "coalesce(jsonb_object_agg(mapa, texto_dia) filter (where texto_dia is not null), '{}'::jsonb), "
    "bool_or(tema = 'lluvia' and icono is null) "
    "from aviso_senamhi where tipo = 'meteorologico' and fin > now() group by anio, numero"
)
SQL_PREVIOS_V1 = (   # sin la migración de íconos
    "select anio, numero, min(ts_captura), max(descripcion), max(titulo), max(url), max(emision), "
    "array_agg(distinct mapa order by mapa) from aviso_senamhi "
    "where tipo = 'meteorologico' and fin > now() group by anio, numero"
)
# Con el respaldo: cuándo se vio primero cada aviso que puede ser un borrador (lo guardó el latido
# anterior; ver ESPERA_SIN_CONFIRMAR).
SQL_SIN_CONFIRMAR = "select resumen -> 'sin_confirmar' from latido where servicio = 'avisos'"
# Candado de la transacción de escritura: la tabla alerta no tiene clave única, así que dos
# corridas a la vez (beat + una corrida suelta) duplicarían las alertas. Se suelta al commit.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('avisos'))"
SQL_BORRAR_TERMINADOS = "delete from aviso_senamhi where fin <= now()"
# Avisos meteorológicos (clave 'año-número'): se van los re-bajados (se vuelven a insertar) y
# los originales de una actualización y, si la tabla se leyó entera, todos los que no se
# conservan (los que fallaron y los reusados se quedan; lo demás ya no está emitido ni
# vigente, o fue cancelado).
SQL_BORRAR_METEOROLOGICO = (
    "delete from aviso_senamhi where tipo = 'meteorologico' and ("
    "concat(anio, '-', numero) = any(%s::text[]) "
    "or (%s::boolean and concat(anio, '-', numero) <> all(%s::text[])))"
)
# Original de una actualización que empieza otro día (ver el docstring): se van sus mapas que terminan
# después del inicio de la actualización; los de antes se quedan hasta su fin, con sus alertas.
SQL_RECORTAR_ORIGINAL = (
    "delete from aviso_senamhi where tipo = 'meteorologico' and anio = %(anio)s::int "
    "and numero = %(numero)s::int and fin > %(desde)s::timestamptz"
)
SQL_BORRAR_24H = "delete from aviso_senamhi where tipo = 'lluvia24h'"
# Une los polígonos del mismo nivel, los simplifica y calcula los departamentos cubiertos:
# los de las estaciones que caen dentro o, si no cae ninguna (un área chica), el de la
# estación más cercana a un punto interior del área, siempre que esté a menos de 0,1° (~11
# km) del área: un área mar adentro o en la frontera se queda sin departamento en vez de
# asignarse al más cercano, aunque esté lejos (un polígono frente a Piura caía en Piura).
_SQL_AREA_VALORES = """
select %(tipo)s::text, %(anio)s::int, %(numero)s::int, %(mapa)s::smallint, %(nivel)s::smallint,
       %(titulo)s::text, %(tema)s::text, %(descripcion)s::text, %(emision)s::date,
       %(inicio)s::timestamptz, %(fin)s::timestamptz, %(url)s::text, g.geom,
       coalesce(
         (select array_agg(distinct e.departamento order by e.departamento) from estacion e
           where e.departamento is not null and st_intersects(g.geom, e.geom)),
         (select array[e.departamento] from estacion e where e.departamento is not null
           and st_dwithin(e.geom, g.geom, 0.1)
           order by e.geom <-> st_pointonsurface(g.geom) limit 1),
         '{}')"""
_SQL_AREA_GEOMETRIA = """
from (
  select st_multi(st_collectionextract(st_union(p.geom), 3)) as geom
  from (
    select st_collectionextract(st_makevalid(st_simplifypreservetopology(
             st_makevalid(st_force2d(st_setsrid(st_geomfromgeojson(e.valor), 4326))),
             %(tolerancia)s::float8)), 3) as geom
    from jsonb_array_elements_text(%(geometrias)s::jsonb) as e(valor)
  ) p
) g
where not st_isempty(g.geom)
on conflict on constraint aviso_senamhi_clave do update set
  titulo = excluded.titulo, tema = excluded.tema, descripcion = excluded.descripcion,
  emision = excluded.emision, inicio = excluded.inicio, fin = excluded.fin, url = excluded.url,
  geom = excluded.geom, departamentos = excluded.departamentos,"""
# Dónde va el ícono (anclas): una entrada por parte del MultiPolygon de 300 km² o más (y
# siempre la más grande), en el centro del mayor círculo inscrito (el centroide de una parte
# en forma de C cae afuera; si el centro quedara fuera por redondeo, un punto interior).
# 'parte' es el índice (desde 1) en geojson.coordinates de aviso_vigente: st_dump y
# st_asgeojson recorren las partes en el mismo orden. radio_km sirve al frontend para ocultar
# el ícono de una parte que en pantalla se ve chica. La misma subconsulta, sobre a.geom, está
# en la migración de íconos para las filas ya guardadas.
_SQL_ANCLAS = """(
         select coalesce(jsonb_agg(jsonb_build_object(
                  'parte', x.parte, 'lon', round(st_x(x.p)::numeric, 4), 'lat', round(st_y(x.p)::numeric, 4),
                  'radio_km', round(x.radio_km::numeric, 1), 'km2', round(x.km2::numeric)::int, 'mayor', x.orden = 1)
                order by x.orden), '[]'::jsonb)
         from (select (d.path)[1] as parte,
                      case when st_intersects(d.geom, c.center) then c.center else st_pointonsurface(d.geom) end as p,
                      st_distance(c.center::geography, c.nearest::geography) / 1000 as radio_km,
                      st_area(d.geom::geography) / 1e6 as km2,
                      row_number() over (order by st_area(d.geom::geography) desc) as orden
                 from st_dump(g.geom) d
                 cross join lateral st_maximuminscribedcircle(d.geom) c) x
         where x.orden = 1 or x.km2 >= 300)"""
# insert + _SQL_AREA_VALORES + columnas de íconos + _SQL_AREA_GEOMETRIA (from, on conflict).
SQL_AREA = (
    "\ninsert into aviso_senamhi (tipo, anio, numero, mapa, nivel, titulo, tema, descripcion, emision,\n"
    "                           inicio, fin, url, geom, departamentos, texto_dia, icono, lectura, anclas)"
    + _SQL_AREA_VALORES + ",\n"
    "       %(texto_dia)s::text, %(icono)s::text, %(lectura)s::jsonb,\n"
    "       " + _SQL_ANCLAS
    + _SQL_AREA_GEOMETRIA
    + "\n  texto_dia = excluded.texto_dia, icono = excluded.icono, lectura = excluded.lectura,"
    "\n  anclas = excluded.anclas, ts_captura = now()\n"
)
SQL_AREA_V1 = (   # sin la migración de íconos: las mismas filas, sin sus columnas
    "\ninsert into aviso_senamhi (tipo, anio, numero, mapa, nivel, titulo, tema, descripcion, emision,\n"
    "                           inicio, fin, url, geom, departamentos)"
    + _SQL_AREA_VALORES + _SQL_AREA_GEOMETRIA + " ts_captura = now()\n"
)
# Todas las áreas de lluvia sin terminar, ya con los borrados e inserciones de esta
# transacción (lo que muestra aviso_vigente), con lo que hace falta para sus alertas: las
# estaciones de cada departamento que caen dentro (las mismas que dan aviso_senamhi.departamentos)
# y los metros a cada ciudad de referencia que queda a %(radio)s o menos (0 si la contiene).
SQL_LLUVIA_VIGENTE = """
select s.tipo, s.anio, s.numero, s.mapa, s.nivel, s.titulo, s.descripcion, s.inicio, s.fin, s.departamentos,
       (select coalesce(jsonb_object_agg(x.departamento, x.estaciones), '{}'::jsonb)
          from (select e.departamento, jsonb_agg(e.cod order by e.cod) as estaciones
                  from estacion e
                 where e.departamento is not null and st_intersects(s.geom, e.geom)
                 group by e.departamento) x),
       (select coalesce(jsonb_object_agg(c.key, round(st_distance(s.geom::geography, c.p::geography)::numeric)),
                        '{}'::jsonb)
          from (select key, st_setsrid(st_makepoint((value->>0)::float8, (value->>1)::float8), 4326) as p
                  from jsonb_each(%(ciudades)s::jsonb)) c
         where s.geom && st_expand(c.p, 0.1)
           and st_dwithin(s.geom::geography, c.p::geography, %(radio)s::float8))
from aviso_senamhi s
where s.tema = 'lluvia' and s.fin > now()
order by s.tipo, s.anio, s.numero, s.mapa, s.nivel
"""
# Estaciones de cada departamento (el denominador de alerta.cobertura): las que pueden caer
# dentro de un área en SQL_LLUVIA_VIGENTE.
SQL_ESTACIONES_DEPTO = ("select departamento, count(*) from estacion where departamento is not null "
                        "and geom is not null group by departamento")
# Departamentos de un área de lluvia bajada en esta corrida (ver el docstring).
SQL_DEPARTAMENTOS = (
    "update aviso_senamhi set departamentos = %(departamentos)s::text[] "
    "where tipo = %(tipo)s::text and anio = %(anio)s::int and numero is not distinct from %(numero)s::int "
    "and mapa = %(mapa)s::smallint and nivel = %(nivel)s::smallint"
)
# Familia de alertas de esta tarea: tipo 'aviso' con referencia 'SENAMHI ...'. Se borran todas en
# cada corrida y se vuelven a escribir desde SQL_LLUVIA_VIGENTE (viven lo mismo que sus polígonos),
# salvo las de 24 h del aviso anterior que siguen en curso y terminan a más tardar a %(conservar_24h)s
# (conservar_24h; None: ninguna). El coalesce borra también las de hasta null (las del código viejo).
SQL_BORRAR_ALERTAS_AVISO = (
    "delete from alerta where tipo = 'aviso' and starts_with(referencia, 'SENAMHI ') "
    "and not coalesce(referencia = %(ref_24h)s and hasta > now() and hasta <= %(conservar_24h)s::timestamptz, false)"
)
SQL_ALERTA_AVISO = (
    "insert into alerta (tipo, referencia, zona, nivel, detalle, valor, umbral, desde, hasta, cobertura, en_capital) "
    "values ('aviso', %(referencia)s, %(zona)s, %(nivel)s, %(detalle)s, null, null, %(desde)s, %(hasta)s, "
    "%(cobertura)s, %(en_capital)s)"
)


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def referencia(tipo: str, numero: int | None) -> str:
    return REF_24H if tipo == "lluvia24h" else f"SENAMHI aviso {numero}"


# ---------------------------------------------------------------------------------------
# Lenguaje claro
# ---------------------------------------------------------------------------------------
MESES = ("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "set", "oct", "nov", "dic")
DIAS_SEMANA = ("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")
_FENOMENO = (("PRECIPITAC", "Lluvias"), ("LLUVIA", "Lluvias"), ("LLOVIZNA", "Llovizna"),
             ("NEVADA", "Nevadas"), ("NIEVE", "Nevadas"), ("GRANIZ", "Granizo"))


def _dia(d) -> str:
    return f"{d.day} {MESES[d.month - 1]}"


def rango_peru(inicio: datetime, fin: datetime) -> str:
    """
    Vigencia en hora de Perú: 'el 23 set', 'del 23 al 24 set', 'del 30 set al 2 oct',
    'desde las 10:00 del 24 set hasta el 26 set', 'desde las 13:00 del 22 set hasta las
    13:00 del 23 set'. Un fin a las 23:59 (o a medianoche) es "hasta el final de ese día".
    """
    i, f = inicio.astimezone(HORA_PERU), fin.astimezone(HORA_PERU)
    if f.time() == time(0, 0):
        f -= timedelta(seconds=1)
    desde_medianoche = i.time() == time(0, 0)
    hasta_fin_de_dia = (f.hour, f.minute) == (23, 59)
    if desde_medianoche and hasta_fin_de_dia:
        if i.date() == f.date():
            return f"el {_dia(i)}"
        if (i.year, i.month) == (f.year, f.month):
            return f"del {i.day} al {_dia(f)}"
        return f"del {_dia(i)} al {_dia(f)}"
    desde = f"desde el {_dia(i)}" if desde_medianoche else f"desde las {i:%H:%M} del {_dia(i)}"
    hasta = f"hasta el {_dia(f)}" if hasta_fin_de_dia else f"hasta las {f:%H:%M} del {_dia(f)}"
    return f"{desde} {hasta}"


def cuando(inicio: datetime, fin: datetime) -> str:
    """
    El día de un mapa en hora de Perú: 'el domingo 20 dic', 'el viernes 18 dic desde las 13:00',
    'el lunes 21 dic hasta las 18:00', 'el lunes 21 dic de 06:00 a 18:00'. Un fin a las 23:59 (o a
    medianoche) es "hasta el final de ese día". Si pasa de un día, rango_peru.
    """
    i, f = inicio.astimezone(HORA_PERU), fin.astimezone(HORA_PERU)
    if f.time() == time(0, 0):
        f -= timedelta(seconds=1)
    if i.date() != f.date():
        return rango_peru(inicio, fin)
    dia = f"el {DIAS_SEMANA[i.weekday()]} {_dia(i)}"
    desde, hasta = i.time() != time(0, 0), (f.hour, f.minute) != (23, 59)
    if desde and hasta:
        return f"{dia} de {i:%H:%M} a {f:%H:%M}"
    if desde:
        return f"{dia} desde las {i:%H:%M}"
    return f"{dia} hasta las {f:%H:%M}" if hasta else dia


def _fenomeno(titulo: str) -> tuple[str, str | None]:
    """('Lluvias', 'LA SIERRA NORTE') de 'PRECIPITACIONES EN LA SIERRA NORTE (ACTUALIZACIÓN DEL AVISO 373)'."""
    t = re.sub(r"\s*\([^)]*\)", "", titulo).strip()   # sin "(ACTUALIZACIÓN DEL AVISO 373)"
    m = re.match(r"(.+?)\s+EN\s+(.+)$", t, re.I)
    que, donde = (m.group(1), m.group(2)) if m else (t, None)
    que_plano = fuente.plano(que)
    return next((txt for clave, txt in _FENOMENO if clave in que_plano), que.capitalize()), donde


def detalle_meteorologico(titulo: str, descripcion: str | None, inicio: datetime, fin: datetime) -> str:
    """'Lluvias de ligera a moderada intensidad en la sierra norte y costa norte, del 23 al 24 set'."""
    fenomeno, donde = _fenomeno(titulo)
    partes = [fenomeno]
    fuerza = intensidad(descripcion)
    if fuerza:
        partes.append(fuerza)
    if donde:
        partes.append(f"en {en_claro(donde)}")
    return f"{' '.join(partes)}, {rango_peru(inicio, fin)}"


def detalle_24h(nivel: int, inicio: datetime, fin: datetime) -> str:
    """'Lluvia de intensidad moderada (pronóstico de 24 h), desde las 13:00 del 22 set hasta ...'."""
    return f"{_TEXTO_24H[nivel]} (pronóstico de 24 h), {rango_peru(inicio, fin)}"


def detalle_dia(titulo: str, descripcion: str | None, nivel: int, inicio: datetime, fin: datetime,
                inicio_aviso: datetime, fin_aviso: datetime) -> str:
    """
    El de una alerta de un aviso meteorológico: el día y el nivel de su mapa y el texto general del
    aviso con su vigencia en el departamento: 'Lluvias de nivel rojo el domingo 20 dic. Lluvias de
    moderada a fuerte intensidad en la sierra norte, del 18 al 20 dic'.
    """
    return (f"{_fenomeno(titulo)[0]} de nivel {fuente.NIVEL_COLOR[nivel]} {cuando(inicio, fin)}. "
            f"{detalle_meteorologico(titulo, descripcion, inicio_aviso, fin_aviso)}")


# ---------------------------------------------------------------------------------------
# Alertas
# ---------------------------------------------------------------------------------------
class AreaLluvia(NamedTuple):
    """Un área de lluvia sin terminar, como la devuelve SQL_LLUVIA_VIGENTE."""
    tipo: str                         # 'meteorologico' | 'lluvia24h'
    anio: int
    numero: int | None                # None en lluvia24h
    mapa: int
    nivel: int                        # 2, 3 o 4
    titulo: str
    descripcion: str | None
    inicio: datetime
    fin: datetime
    departamentos: list[str]          # aviso_senamhi.departamentos
    estaciones: dict[str, list[str]]  # departamento -> estaciones suyas dentro del área
    ciudades: dict[str, float]        # departamento -> metros a su ciudad de referencia (hasta RADIO_CALLAO_M)

    @property
    def clave(self) -> tuple:
        """La de aviso_senamhi_clave."""
        return (self.tipo, self.anio, self.numero, self.mapa, self.nivel)

    @property
    def del_mapa(self) -> tuple:
        return (self.tipo, self.anio, self.numero, self.mapa)


def area_lluvia(fila: tuple) -> AreaLluvia:
    *datos, departamentos, estaciones, ciudades = fila
    return AreaLluvia(*datos, list(departamentos or []), dict(estaciones or {}),
                      {d: float(m) for d, m in (ciudades or {}).items()})


def _cerca(area: AreaLluvia) -> set[str]:
    """Departamentos cuya ciudad de referencia está en el área o a RADIO_CAPITAL_M; el Callao, a RADIO_CALLAO_M."""
    out = {d for d, m in area.ciudades.items() if m <= RADIO_CAPITAL_M}
    if area.ciudades.get("Callao", RADIO_CALLAO_M + 1) <= RADIO_CALLAO_M:
        out.add("Callao")
    return out


def departamentos_de_areas(areas: list[AreaLluvia], api: dict[tuple, tuple[str, ...] | None],
                           avisos: list[str]) -> dict[tuple, list[str]]:
    """
    {clave: departamentos} de las áreas bajadas en esta corrida (las claves de `api`, cada una con
    los nombres que el detalle de la API da a su mapa, o None), con la regla del docstring del
    módulo. Se anota en `avisos` el departamento con estaciones (o ciudad) en un área que el detalle
    no nombra en ese mapa: no se le asigna.
    """
    por_mapa: dict[tuple, list[AreaLluvia]] = {}
    for a in areas:
        if a.clave in api:
            por_mapa.setdefault(a.del_mapa, []).append(a)
    out: dict[tuple, list[str]] = {}
    for suyas in por_mapa.values():
        base = {a.clave: set(a.departamentos) | _cerca(a) for a in suyas}
        oficiales = {d for d in map(nombre_departamento, api[suyas[0].clave] or ()) if d in CIUDAD_REFERENCIA}
        if not oficiales:
            out.update({k: sorted(v) for k, v in base.items()})
            continue
        sin_area = oficiales - set().union(*base.values())
        menor = min(suyas, key=lambda a: a.nivel)
        for a in suyas:
            final = (base[a.clave] & oficiales) | ({"Callao"} & _cerca(a)) | (sin_area if a is menor else set())
            out[a.clave] = sorted(final)
            for d in sorted(base[a.clave] - final):
                avisos.append(f"aviso {a.numero} mapa {a.mapa}: el detalle de SENAMHI no nombra {d} en ese mapa; no se "
                              f"le asigna el área de nivel {a.nivel} (la tocan sus estaciones o su ciudad)")
    return out


def alertas_de_avisos(areas: list[AreaLluvia], totales: dict[str, int]) -> list[dict]:
    """
    Parámetros de SQL_ALERTA_AVISO (ver el docstring del módulo): una fila por aviso, mapa,
    departamento y nivel L de las áreas que lo nombran, con la vigencia del mapa; cobertura y
    en_capital de las áreas del mapa de nivel L o más. totales: estaciones por departamento
    (SQL_ESTACIONES_DEPTO). El texto general lleva la vigencia del aviso en el departamento.
    """
    vigencia: dict[tuple[str, str], tuple[datetime, datetime]] = {}
    por_mapa: dict[tuple, list[AreaLluvia]] = {}
    for a in sorted(areas, key=lambda a: (a.del_mapa[:2], a.numero or 0, a.mapa, a.nivel)):
        por_mapa.setdefault(a.del_mapa, []).append(a)
        for d in a.departamentos:
            k = (referencia(a.tipo, a.numero), d)
            i, f = vigencia.get(k, (a.inicio, a.fin))
            vigencia[k] = (min(i, a.inicio), max(f, a.fin))
    out = []
    for suyas in por_mapa.values():
        for a in suyas:
            ref = referencia(a.tipo, a.numero)
            superiores = [b for b in suyas if b.nivel >= a.nivel]
            for d in sorted(a.departamentos):
                dentro = set().union(*(b.estaciones.get(d, ()) for b in superiores))
                total = totales.get(d)
                if a.tipo == "lluvia24h":
                    detalle = detalle_24h(a.nivel, a.inicio, a.fin)
                else:
                    detalle = detalle_dia(a.titulo, a.descripcion, a.nivel, a.inicio, a.fin, *vigencia[(ref, d)])
                out.append({
                    "referencia": ref, "zona": d, "nivel": NIVEL_ALERTA[a.nivel], "detalle": detalle,
                    "desde": a.inicio, "hasta": a.fin,
                    # min: las dos consultas no ven la misma foto de estacion (check de 0 a 1 en la BD)
                    "cobertura": round(min(len(dentro) / total, 1.0), 3) if total else None,
                    "en_capital": (any(b.ciudades.get(d, RADIO_CAPITAL_M + 1) <= RADIO_CAPITAL_M for b in superiores)
                                   if d in CIUDAD_REFERENCIA else None),
                })
    return out


def conservar_24h(lluvia: list[AreaLluvia], ahora: datetime) -> datetime | None:
    """
    Hasta cuándo se conservan las alertas de 24 h ya escritas que siguen en curso (las del aviso
    anterior), o None si ninguna. El aviso rige de 13:00 a 13:00 y la capa trae solo el último: si el
    nuevo sale antes de las 13:00, reemplaza en aviso_senamhi al que rige hasta esa hora y sus alertas
    no se muestran hasta su desde; sin esto la zona se quedaba sin el aviso en curso hasta las 13:00
    (falsa calma). lluvia: las áreas de SQL_LLUVIA_VIGENTE (de un solo aviso de 24 h: SQL_BORRAR_24H
    borra el anterior antes de guardar otro). Con uno guardado que aún no empieza, su inicio; con uno
    que ya empezó, None (sus alertas se reescriben). Sin ninguno guardado (el último vino sin zonas, o
    falló y no había otro), las 13:00 de hoy si aún no son: antes de esa hora rige el de ayer. Las
    conservadas salen solas de alerta_actual a su hasta y la corrida siguiente las borra.
    """
    inicios = [a.inicio for a in lluvia if a.tipo == "lluvia24h"]
    if inicios:
        return min(inicios) if min(inicios) > ahora else None
    trece = datetime.combine(ahora.astimezone(HORA_PERU).date(), fuente.HORA_INICIO_24H, HORA_PERU)
    return trece if ahora < trece else None


# ---------------------------------------------------------------------------------------
# Tarea
# ---------------------------------------------------------------------------------------
class Guardado(NamedTuple):
    """Lo que ya está en aviso_senamhi de un aviso meteorológico."""
    ts: datetime                 # primera captura
    general: str | None          # párrafo general
    dias: dict[int, str]         # mapa -> párrafo de ese día
    incompleto: bool             # de lluvia y sin ícono (anterior a la migración): se vuelve a bajar
    titulo: str | None = None    # el oficial, o el provisional del respaldo
    url: str | None = None
    emision: date | None = None
    mapas: tuple[int, ...] = ()  # mapas que aún no terminan

    @property
    def provisional(self) -> bool:
        return fuente.MARCA_PROVISIONAL in (self.titulo or "")


def _previos() -> tuple[dict[tuple[int, int], Guardado], bool] | None:
    """Avisos meteorológicos guardados y si la tabla ya tiene las columnas de íconos; None
    si la tabla aún no existe."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLA)
        fila = cur.fetchone()
        if not (fila and fila[0]):
            return None
        con_iconos = bool(fila[1])
        cur.execute(SQL_PREVIOS if con_iconos else SQL_PREVIOS_V1)
        previos = {}
        for anio, numero, ts, general, titulo, url, emision, mapas, *resto in cur.fetchall():
            dias, incompleto = resto or ({}, False)
            previos[(anio, numero)] = Guardado(ts, general, {int(m): t for m, t in (dias or {}).items()},
                                               bool(incompleto), titulo, url, emision, tuple(mapas or ()))
        return previos, con_iconos


def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    base = {"vigentes": None, "bajados": [], "reusados": [], "areas": 0, "lluvia24h": None, "alertas": 0,
            "parciales": 0, "lectura": None, "via": None, "sin_confirmar": {}}
    return {**base, **datos, "fallas": fallas, "avisos": avisos}


def _reciente(g: Guardado | None, ahora: datetime) -> bool:
    """Con la API: lo guardado sirve si es de hace menos de REFRESCO_HORAS, tiene ícono (si es de
    lluvia) y su título es el oficial (uno provisional del respaldo se vuelve a bajar con lo de la API)."""
    return (g is not None and ahora - g.ts < timedelta(hours=REFRESCO_HORAS) and not g.incompleto
            and not g.provisional)


def _vistos_antes() -> dict[str, str]:
    """{"2026-532": hora ISO} del latido anterior (sin_confirmar); {} si no hay o no se pudo leer."""
    try:
        with conectar() as conn, conn.cursor() as cur:
            cur.execute(SQL_SIN_CONFIRMAR)
            fila = cur.fetchone()
    except Exception as e:
        log.warning("Avisos SENAMHI: sin el latido anterior: %s", _error(e))
        return {}
    vistos = fila[0] if fila and isinstance(fila[0], dict) else {}
    return {k: v for k, v in vistos.items() if isinstance(k, str) and isinstance(v, str)}


def _sin_confirmar(tabla: fuente.TablaAvisos, ahora: datetime, avisos: list[str]) -> dict[str, str]:
    """
    {"2026-532": hora ISO en que se vio primero} de los avisos del respaldo que pueden ser borradores
    (TablaAvisos.sin_confirmar), para el latido. Uno se muestra (pasa a tabla.avisos, y lo que no se
    entendió de él a tabla.problemas) cuando empieza su día o si sigue así ESPERA_SIN_CONFIRMAR: de 2023
    a 2026 SENAMHI publicó 41 avisos solo con filas pub 1 (7 en 2026; el 334, una nevada del 23 al 24 de
    agosto, habría quedado oculto 41 de sus 48 h esperando al 335, emitido el 24 a las 16:34) y ningún
    borrador quedó sin publicarse (los números de la API no tienen huecos). Antes de eso es solo una
    nota en `avisos`. Con la tabla incompleta, los del latido anterior que esta vez no se vieron
    conservan su hora: pueden estar entre los números que no se leyeron.
    """
    incompleta = bool(tabla.problemas)
    if not (tabla.sin_confirmar or incompleta):
        return {}
    antes = _vistos_antes()
    out: dict[str, str] = dict(antes) if incompleta else {}
    for a in tabla.sin_confirmar:
        clave = f"{a.anio}-{a.numero}"
        try:
            desde = min(datetime.fromisoformat(antes[clave]), ahora)
        except (KeyError, TypeError, ValueError):
            desde = ahora
        if desde.tzinfo is None:
            desde = ahora
        out[clave] = desde.isoformat()
        texto = (f"aviso {a.numero} ({a.titulo}, del {_dia(a.inicio)} al {_dia(a.fin)}) solo trae filas sin la marca "
                 "de publicado y es posterior al último publicado")
        empezo = a.inicio_utc <= ahora
        if empezo or ahora - desde >= ESPERA_SIN_CONFIRMAR:
            visto = desde.astimezone(HORA_PERU)
            por = "ya empezó su día" if empezo else f"sigue así desde las {visto:%H:%M} del {_dia(visto)}"
            tabla.avisos.append(a)
            tabla.problemas += tabla.problemas_sin_confirmar.get((a.anio, a.numero), [])
            avisos.append(f"tabla de avisos: {texto}, pero {por}: se muestra (puede ser un aviso publicado sin la "
                          "marca)")
        else:
            avisos.append(f"tabla de avisos: {texto}: puede ser un borrador y aún no se muestra")
    return out


def _decidir_respaldo(a: fuente.Aviso, g: Guardado | None, listos: set[tuple[int, int]], ahora: datetime,
                      avisos: list[str]) -> tuple[str, fuente.Aviso]:
    """
    Con el respaldo, qué hacer con un aviso de la tabla: 'bajar' (los mapas que se muestran, en
    mapas_vistos), 'reusar' (lo guardado sirve), 'retirar' (todos sus mapas que siguen fueron
    reemplazados o cancelados: se borra, como el original de una actualización) o 'nada' (sin mapas que
    mostrar ni nada guardado). Un mapa reemplazado (pub 5) se sigue mostrando mientras alguno de los
    avisos que pueden reemplazarlo no esté en el mapa (`listos`: guardados o bajados en esta corrida) o
    si ninguno lo cubre. Un mapa guardado que la GeoServer no trae no se borra: lo guardado se reusa.
    Los mapas del respaldo son los de los días que no terminaron, como los guardados (fin > now()).
    """
    quedan = []
    for m, candidatos in sorted(a.reemplazados.items()):
        faltan = [n for anio, n in candidatos if (anio, n) not in listos]
        if candidatos and not faltan:
            continue
        quedan.append(m)
        por = (f"falta en el mapa el aviso {', '.join(map(str, faltan))}" if faltan else
               "ningún aviso posterior del mismo tema cubre ese día")
        avisos.append(f"aviso {a.numero} mapa {m}: SENAMHI lo dio por reemplazado (pub 5), pero se sigue mostrando: {por}")
    mostrar = tuple(sorted({*(a.mapas_vistos or ()), *quedan}))
    if not mostrar:
        if a.reemplazados or a.mapas_cancelados:
            nuevos = sorted({n for candidatos in a.reemplazados.values() for _, n in candidatos})
            avisos.append(f"aviso {a.numero}: sin mapas vigentes" + (
                f"; reemplazado (pub 5) por el aviso {', '.join(map(str, nuevos))}" if nuevos else "") + (
                f"; mapas {', '.join(map(str, a.mapas_cancelados))} cancelados (pub 4)" if a.mapas_cancelados else ""))
            return "retirar", a
        avisos.append(f"aviso {a.numero}: sin mapas que mostrar" + ("; se conserva lo guardado" if g else ""))
        return ("reusar" if g else "nada"), a
    a = dataclasses.replace(a, mapas_vistos=mostrar)
    if g is None:
        return "bajar", a
    guardados = set(g.mapas)
    ausentes = guardados - {*mostrar, *a.reemplazados, *a.mapas_cancelados}
    if ausentes:
        avisos.append(f"aviso {a.numero}: la GeoServer no trae sus mapas guardados {', '.join(map(str, sorted(ausentes)))}; "
                      "se conserva lo guardado")
        return "reusar", a
    if ahora - g.ts < timedelta(hours=REFRESCO_HORAS) and not g.incompleto and guardados == set(mostrar):
        return "reusar", a
    return "bajar", a


def notas_lectura() -> dict:
    """Bloque 'lectura' del latido (ver el docstring del módulo), vacío."""
    return {"iconos": {}, "fecha_no_coincide": [], "mm_literal": [], "sin_general": []}


def _anotar(lista: list, valor) -> None:
    if valor not in lista:   # un mapa tiene una fila por nivel: se anota una vez
        lista.append(valor)


def _fila_area(area: fuente.Area, aviso: fuente.Aviso | None, texto: fuente.TextoAviso | None,
               notas: dict | None = None) -> dict:
    """
    Parámetros de SQL_AREA para un área. `texto`: los textos oficiales del aviso (None si no
    se leyeron). `notas`: el bloque 'lectura' del latido, donde se anota lo que no se leyó.
    El párrafo de un día se guarda solo si su fecha es la del mapa (lectura_aviso.es_del_dia; o
    si no trae fecha): la página a veces repite el de otro día ("El martes 22..." en el mapa del
    jueves 24).
    """
    notas = notas_lectura() if notas is None else notas
    general = texto_dia = None
    if aviso is None:   # lluvia de 24 h
        titulo, tema, emision, url = TITULO_24H, "lluvia", area.inicio.astimezone(HORA_PERU).date(), fuente.URL_AVISO_24H
        descripcion = DESCRIPCION_24H[area.nivel]
    else:
        titulo, tema, emision, url = aviso.titulo, aviso.tema, aviso.emision, aviso.url
        general = descripcion = texto.general if texto else None
        texto_dia = texto.dias.get(area.mapa) if texto else None
        fecha_mapa = area.inicio.astimezone(HORA_PERU).date()
        if texto_dia and not lectura_aviso.es_del_dia(texto_dia, fecha_mapa):
            _anotar(notas["fecha_no_coincide"], f"aviso {area.numero} mapa {area.mapa}")
            texto_dia = None
    leido = icono = None
    if tema == "lluvia":
        leido = lectura_aviso.lectura(area.tipo, titulo, general, texto_dia)
        icono = lectura_aviso.icono_aviso(area.tipo, titulo, leido)
        if icono:
            notas["iconos"]["24h" if area.numero is None else str(area.numero)] = icono
        if aviso is not None and not general:
            _anotar(notas["sin_general"], area.numero)
        if texto_dia and not (leido or {}).get("montos"):
            _anotar(notas["mm_literal"], f"aviso {area.numero} mapa {area.mapa}")
    return {"tipo": area.tipo, "anio": area.anio, "numero": area.numero, "mapa": area.mapa,
            "nivel": area.nivel, "titulo": titulo, "tema": tema, "descripcion": descripcion,
            "emision": emision, "inicio": area.inicio, "fin": area.fin, "url": url,
            "geometrias": json.dumps(area.geometrias), "tolerancia": TOLERANCIA_GRADOS,
            "texto_dia": texto_dia, "icono": icono,
            "lectura": json.dumps(leido, ensure_ascii=False) if leido else None}


def _plazo(arranque: float, reserva: float = 0.0) -> None:
    """El plazo de los pedidos del conector: que terminen ESCRITURA_S antes de LIMITE_S, y `reserva` s antes."""
    fuente.plazo_pedidos(LIMITE_S - ESCRITURA_S - reserva - (_reloj() - arranque))


def actualizar(ahora: datetime | None = None) -> dict:
    """La tarea Celery la llama sin argumentos; `ahora` (UTC) es para las pruebas."""
    try:
        return _actualizar(ahora)
    finally:
        fuente.plazo_pedidos(None)   # el plazo es de esta corrida (tabla_avisos también lo borra)


def _actualizar(ahora: datetime | None) -> dict:
    arranque = _reloj()
    ahora = ahora or datetime.now(timezone.utc)
    hoy = ahora.astimezone(HORA_PERU).date()
    fallas: list[str] = []
    avisos: list[str] = []
    guardados = _previos()
    if guardados is None:
        resumen = _resumen(["migracion"], [AVISO_SIN_TABLA])
        with conectar() as conn, conn.cursor() as cur:
            cur.execute(SQL_LATIDO, ("avisos", json.dumps(resumen)))
        log.warning("Avisos SENAMHI: %s", AVISO_SIN_TABLA)
        return resumen
    previos, con_iconos = guardados
    if not con_iconos:   # los avisos oficiales se guardan igual, sin íconos
        avisos.append(AVISO_SIN_ICONOS)
        log.warning("Avisos SENAMHI: %s", AVISO_SIN_ICONOS)

    # 1) Qué avisos meteorológicos están emitidos o vigentes: la lista de la API o, si no responde (o
    # no trae ningún aviso sin terminar), la tabla armada desde la GeoServer.
    tabla, via, error_api = None, None, None
    try:
        tabla, via = fuente.tabla_avisos(hoy), "api"
    except Exception as e:
        error_api = e
        log.warning("Avisos SENAMHI: la API no dio la lista (%s); se arma desde la GeoServer", _error(e))
    _plazo(arranque, reserva=fuente.peor_s())   # desde aquí, con el lugar del aviso de 24 h guardado
    sin_confirmar: dict[str, str] = {}
    if tabla is None or (tabla.problemas and not any(a.fin >= hoy for a in tabla.avisos)):
        motivo = _error(error_api) if error_api else (
            tabla.problemas[0] + (f" (y {len(tabla.problemas) - 1} más)" if len(tabla.problemas) > 1 else ""))
        if error_api is None:
            log.warning("Avisos SENAMHI: la lista de la API no trae avisos sin terminar (%s); se arma desde la GeoServer",
                        motivo)
        try:
            respaldo = fuente.tabla_respaldo({k: fuente.Conocido(g.titulo, g.url, g.emision)
                                              for k, g in previos.items() if g.titulo}, hoy)
        except Exception as e:
            log.error("Avisos SENAMHI: no se pudo leer la tabla (%s) ni armarla desde la GeoServer: %s", motivo, _error(e))
            if tabla is None:
                fallas.append("tabla")
                avisos.append(f"tabla de avisos: {motivo}")
            avisos.append(f"tabla de respaldo (GeoServer): {_error(e)}")
            sin_confirmar = _vistos_antes()   # una corrida sin el respaldo no reinicia la hora en que se vio cada uno
        else:
            tabla, via = respaldo, "geoserver"
            avisos.append(f"tabla de avisos: la API no la dio ({motivo}); se usa la armada desde la GeoServer")
            avisos += respaldo.notas
            sin_confirmar = _sin_confirmar(respaldo, ahora, avisos)
    if tabla is not None and tabla.problemas:   # un aviso activo ilegible o sin etiqueta: no se sabe si sigue
        fallas.append("tabla incompleta")
        avisos += [f"tabla de avisos: {p}" for p in tabla.problemas]
    listados = [a for a in (tabla.avisos if tabla else []) if not a.cancelado and a.fin_utc > ahora]
    # Una actualización reemplaza a su original, que puede seguir listado como vigente: si se
    # quedara, habría polígonos y alertas duplicados, y los del original con el nivel viejo.
    reemplazos = {a.actualiza: a for a in listados if a.actualiza}
    activos = [a for a in listados if (a.anio, a.numero) not in reemplazos]
    if via == "geoserver":
        # Lo que se reusa se decide aviso por aviso (_decidir_respaldo), del número mayor al menor: así,
        # al llegar a un aviso con mapas reemplazados ya se sabe si se bajaron los que lo reemplazan.
        reusar, bajar = [], sorted(activos, key=lambda a: (a.anio, a.numero), reverse=True)
    else:
        # Un aviso de lluvia guardado sin ícono se vuelve a bajar aunque sea reciente: así los
        # guardados antes de la migración de íconos se completan solos.
        reusar = [a for a in activos if _reciente(previos.get((a.anio, a.numero)), ahora)]
        bajar = [a for a in activos if a not in reusar]

    # 2) Textos oficiales (opcionales, solo con la API): la página de vigentes trae los de todos los
    # avisos y se baja una sola vez, si a algún aviso que se va a bajar le falta el párrafo general o,
    # si es de lluvia, el de alguno de sus días. Lo nuevo se suma a lo guardado; si la página cae,
    # queda lo guardado.
    textos = {k: fuente.TextoAviso(g.general, dict(g.dias)) for k, g in previos.items()}

    def falta_texto(a: fuente.Aviso) -> bool:
        t = textos.get((a.anio, a.numero))
        if t is None or not t.general:
            return True
        return con_iconos and a.tema == "lluvia" and any(m not in t.dias for m in range(1, a.mapas + 1))

    faltan = [a for a in bajar if a.url and falta_texto(a)] if via == "api" else []
    if faltan:
        try:
            for clave, nuevo in fuente.textos(faltan[0].url).items():
                previo = textos.get(clave) or fuente.TextoAviso(None)
                textos[clave] = fuente.TextoAviso(nuevo.general or previo.general, {**previo.dias, **nuevo.dias})
        except Exception as e:
            log.warning("Avisos SENAMHI: sin textos oficiales: %s", _error(e))
            avisos.append(f"textos oficiales: {_error(e)}")

    # 3) Polígonos de cada aviso. Si falla uno (o no trae polígonos: el aviso sigue en la
    # tabla), lo guardado de ese aviso se conserva. api: los departamentos que el detalle nombra
    # en el mapa de cada área que se escribe (None si no se tienen), para departamentos_de_areas.
    filas: list[dict] = []
    api: dict[tuple, tuple[str, ...] | None] = {}
    fallidos: list[fuente.Aviso] = []
    bajados: list[fuente.Aviso] = []
    retirados: list[fuente.Aviso] = []
    listos = set(previos)   # respaldo: avisos que están en el mapa (guardados o bajados en esta corrida)
    notas = notas_lectura()
    for a in bajar:
        if via == "geoserver":
            decision, a = _decidir_respaldo(a, previos.get((a.anio, a.numero)), listos, ahora, avisos)
            if decision == "retirar":   # se borra: ya no cubre a uno anterior que reemplace
                retirados.append(a)
                listos.discard((a.anio, a.numero))
            if decision == "reusar":
                reusar.append(a)
            if decision != "bajar":
                continue
        if _reloj() - arranque > PLAZO_S:
            fallidos.append(a)
            fallas.append(f"aviso {a.numero}")
            avisos.append(f"aviso {a.numero}: no se pidió (la tarea ya lleva más de {PLAZO_S} s)")
            continue
        try:
            areas, descartados = fuente.areas_aviso(a)
            if not areas:   # areas_aviso ya falla con un mapa vacío; esto es por si acaso
                raise ValueError("el WFS no trae polígonos")
        except Exception as e:
            log.warning("Avisos SENAMHI: WFS del aviso %s: %s", a.numero, _error(e))
            fallidos.append(a)
            fallas.append(f"aviso {a.numero}")
            avisos.append(f"aviso {a.numero}: {_error(e)}")
            continue
        bajados.append(a)
        listos.add((a.anio, a.numero))
        if descartados:
            avisos.append(f"aviso {a.numero}: {descartados} polígonos descartados "
                          "(fechas fuera de la vigencia de la tabla o datos incompletos)")
        texto = textos.get((a.anio, a.numero))
        for x in areas:
            if x.fin > ahora:
                filas.append(_fila_area(x, a, texto, notas))
                api[(x.tipo, x.anio, x.numero, x.mapa, x.nivel)] = x.departamentos_api

    # Originales de una actualización: se borran (filas y alertas) aunque la tabla no se haya
    # leído entera, salvo que la actualización haya fallado y no esté guardada: sin ella en el
    # mapa, el original se queda hasta que se pueda bajar. Si la actualización empieza otro día y la
    # tabla sigue listando el original, de él se borran solo los mapas desde ese día
    # (SQL_RECORTAR_ORIGINAL): el de hoy sigue siendo el aviso en curso.
    borrar_originales: list[tuple[int, int]] = []
    conservar_originales: list[tuple[int, int]] = []
    recortar_originales: list[dict] = []
    en_tabla = {(a.anio, a.numero) for a in listados}
    fallidas = {(a.anio, a.numero) for a in fallidos}   # por clave: el respaldo pide una copia del aviso
    for clave, nueva in sorted(reemplazos.items()):
        if (nueva.anio, nueva.numero) in fallidas and (nueva.anio, nueva.numero) not in previos:
            conservar_originales.append(clave)
            if clave in previos:
                avisos.append(f"aviso {clave[1]}: se conserva hasta que se pueda bajar su "
                              f"actualización (aviso {nueva.numero})")
        elif clave in en_tabla and nueva.inicio_utc > ahora:
            recortar_originales.append({"anio": clave[0], "numero": clave[1], "desde": nueva.inicio_utc})
            avisos.append(f"aviso {clave[1]}: reemplazado por su actualización (aviso {nueva.numero}) desde el "
                          f"{_dia(nueva.inicio)}; hasta entonces quedan sus mapas de antes")
        else:
            borrar_originales.append(clave)
            if clave in en_tabla:
                avisos.append(f"aviso {clave[1]}: reemplazado por su actualización (aviso {nueva.numero})")
    # Un aviso que la tabla da por cancelado se borra (con sus alertas) aunque la tabla no se haya
    # leído entera: eso sí se sabe.
    cancelados = sorted({(a.anio, a.numero) for a in (tabla.avisos if tabla else []) if a.cancelado}
                        - set(conservar_originales))

    # 4) Aviso de lluvia de 24 h.
    areas_24 = None
    _plazo(arranque)
    try:
        areas_24 = fuente.aviso_24h(hoy)
    except Exception as e:
        log.warning("Avisos SENAMHI: aviso de lluvia 24 h: %s", _error(e))
        fallas.append("lluvia24h")
        avisos.append(f"lluvia 24 h: {_error(e)}")
    vigentes_24 = [x for x in areas_24 or [] if x.fin > ahora]
    if areas_24 and not vigentes_24:
        fecha = areas_24[0].inicio.astimezone(HORA_PERU).date().isoformat()
        avisos.append(f"lluvia 24 h: el último aviso publicado (del {fecha}) ya terminó")
    filas += [_fila_area(x, None, None, notas) for x in vigentes_24]
    api.update({(x.tipo, x.anio, x.numero, x.mapa, x.nivel): None for x in vigentes_24})
    # Lo que falló sin frenar nada (detalles para los textos, mapas armados): al latido, sin ser falla.
    parciales = fuente.parciales()
    avisos += parciales

    # 5) Escritura, en una sola transacción. Con la tabla entera de la API se sabe qué avisos ya
    # no siguen; si no respondió (o una fila activa no se entendió), solo se reemplaza lo
    # re-bajado y se borran los cancelados y los retirados. La del respaldo nunca cuenta como
    # entera: un aviso que la GeoServer no trajo puede ser una respuesta vacía, no un fin.
    tabla_entera = via == "api" and not tabla.problemas
    borrar = [f"{a.anio}-{a.numero}" for a in bajados + retirados]
    borrar += [f"{anio}-{n}" for anio, n in borrar_originales + cancelados]
    conservar = [f"{a.anio}-{a.numero}" for a in fallidos + reusar]
    conservar += [f"{anio}-{n}" for anio, n in conservar_originales]
    conservar += [f"{r['anio']}-{r['numero']}" for r in recortar_originales]   # lo suyo lo borra SQL_RECORTAR_ORIGINAL
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        cur.execute(SQL_BORRAR_TERMINADOS)
        if borrar or tabla_entera:
            cur.execute(SQL_BORRAR_METEOROLOGICO, (borrar, tabla_entera, conservar))
        if recortar_originales:
            cur.executemany(SQL_RECORTAR_ORIGINAL, recortar_originales)
        if areas_24 is not None:
            cur.execute(SQL_BORRAR_24H)
        if filas:
            cur.executemany(SQL_AREA if con_iconos else SQL_AREA_V1, filas)
        # Después de los borrados e inserciones: lo que queda es lo que se muestra, y de ahí
        # salen las alertas (todas: viven lo mismo que sus polígonos).
        cur.execute(SQL_LLUVIA_VIGENTE, {"ciudades": CIUDADES_JSON, "radio": RADIO_CALLAO_M})
        lluvia = [area_lluvia(f) for f in cur.fetchall()]
        departamentos = departamentos_de_areas(lluvia, api, avisos)
        cambiados = [a for a in lluvia if a.clave in departamentos and set(departamentos[a.clave]) != set(a.departamentos)]
        if cambiados:
            cur.executemany(SQL_DEPARTAMENTOS, [{"tipo": a.tipo, "anio": a.anio, "numero": a.numero, "mapa": a.mapa,
                                                 "nivel": a.nivel, "departamentos": departamentos[a.clave]}
                                                for a in cambiados])
        lluvia = [a._replace(departamentos=departamentos.get(a.clave, a.departamentos)) for a in lluvia]
        totales: dict[str, int] = {}
        if lluvia:
            cur.execute(SQL_ESTACIONES_DEPTO)
            totales = {d: n for d, n in cur.fetchall()}
        alertas = alertas_de_avisos(lluvia, totales)
        hasta_24 = conservar_24h(lluvia, ahora)
        if hasta_24 is not None and any(a.tipo == "lluvia24h" for a in lluvia):
            i = hasta_24.astimezone(HORA_PERU)
            avisos.append(f"lluvia 24 h: el aviso nuevo empieza a las {i:%H:%M} del {_dia(i)}; las alertas del "
                          "anterior siguen hasta esa hora")
        cur.execute(SQL_BORRAR_ALERTAS_AVISO, {"ref_24h": REF_24H, "conservar_24h": hasta_24})
        if alertas:
            cur.executemany(SQL_ALERTA_AVISO, alertas)
        retirados_claves = {(a.anio, a.numero) for a in retirados}
        resumen = _resumen(
            fallas, avisos,
            vigentes=([a.numero for a in activos if (a.anio, a.numero) not in retirados_claves]
                      if tabla is not None else None),
            bajados=[a.numero for a in bajados],
            reusados=[a.numero for a in reusar],
            areas=len(filas),
            lluvia24h=vigentes_24[0].inicio.astimezone(HORA_PERU).date().isoformat() if vigentes_24 else None,
            alertas=len(alertas),
            parciales=len(parciales),
            lectura=notas if con_iconos else None,
            via=via,
            sin_confirmar=sin_confirmar,
        )
        cur.execute(SQL_LATIDO, ("avisos", json.dumps(resumen)))

    if "tabla" in fallas and "lluvia24h" in fallas:
        # El latido ya lo registró; la excepción hace que Celery marque la tarea como fallida.
        raise RuntimeError("Avisos SENAMHI: fallaron la tabla de avisos y el aviso de 24 h: " + " | ".join(avisos))
    if fallas:
        log.warning("Avisos SENAMHI con fallas parciales: %s", resumen)
    else:
        log.info("Avisos SENAMHI: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
