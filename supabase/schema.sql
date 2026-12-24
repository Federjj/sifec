-- ============================================================================
-- SIFEC — Esquema consolidado (PostgreSQL + PostGIS) en Supabase
--
-- Es una FOTO del estado final, para leer de un vistazo cómo queda la BD.
-- La historia real (lo que se aplicó y en qué orden) está en supabase/migrations/:
-- cualquier cambio nuevo va como un archivo de migración nuevo, y luego se
-- refleja aquí. Para una BD desde cero, aplicar las migraciones en orden.
--
-- Estado al 2026-10-24 (comparado con la BD real el 2026-10-24, solo lectura):
-- 29 tablas y 14 vistas propias en el esquema public (la BD lista 30 y 16 con
-- spatial_ref_sys, geometry_columns y geography_columns, que son de PostGIS),
-- 7 funciones de trigger en el esquema privado (que el Data API no expone) y
-- 2 en public, 1 función rpc (mis_reportes), 1 bucket de storage (reportes) y
-- la tabla message en la publicación supabase_realtime. Secciones de este archivo:
--   A) datos oficiales (solo lectura; escribe el worker o un cargador manual)
--   B) comunidad (reportes, votos, comentarios, chat, perfil, preferencias)
--   C) seguridad: RLS y permisos por columna
--   D) storage y realtime de la comunidad
--   E) ríos del país (rio_cauce y sus vistas)
--   F) titular interpretado por departamento (titular_zona)
--   G) avisador push (push_estado; sin lectura pública)
--   H) franja de atención de los ríos del país (rio_cauce_mapa: ancho_m y franja; ancho mínimo rio_cauce.ancho_min_m)
--   I) zonas que podrían inundarse junto a los ríos del país (rio_cauce_zona y su vista)
--   J) red hidrométrica de SENAMHI (hidro_senamhi_*; respaldo de los caudales de ANA)
--   K) aviso de activación de quebradas de SENAMHI (aviso_quebrada*, quebrada_en; no sube el semáforo)
--   L) relevo comunitario de ANA (la rpc relevo_ana y sus tablas en el esquema privado; sin lectura pública)
--
-- Migraciones aplicadas, en orden (45 al 23-12-2026: las 36 primeras están en
-- supabase_migrations.schema_migrations; las que dicen "aplicada con psql", no):
--   20260910225207 init_simpac_schema                 estacion, lectura_lluvia, lectura_caudal, indice, alerta, comunidad v1
--   20260914212945 add_latlon_generated_columns       lat/lon generadas desde geom
--   20260914220902 add_mapa_table                     mapa (shapefiles de IDESEP como GeoJSON)
--   20260915200807 community_votes_comments           voto y comentario
--   20260922181302 mapa_uuid_unique                   índice único mapa.uuid (reemplazado el 25-10 por mapa_uuid_trimestre_key)
--   20260922191827 datos_oficiales_caudal_actual_y_horas   vista caudal_actual, fecha/hora de ANA
--   20260922191903 comunidad_uuid_y_permisos          ids uuid, esquema privado, triggers de votos y perfil
--   20260922191913 permisos_api_endurecidos           permisos por columna para anon/authenticated
--   20260922192118 report_lat_lon                     lat/lon generadas en report
--   20260922193246 normalizar_departamento_caudal     departamento canónico en lectura_caudal
--   20260922195016 comunidad_privacidad_y_limites     autor no legible, límites por hora, mis_reportes()
--   20260922195018 caudal_actual_reciente             caudal_actual solo de ayer u hoy
--   20260922195518 caudal_clave_con_rio               clave (estacion, rio, fecha, hora)
--   20260922214433 indices_enfen_y_latido             comunicado_enfen, latido, índices
--   20260922221220 comunicado_enfen_extraordinario    comunicados extraordinarios en la clave
--   20260923012354 icen_serie                         ICEN mes a mes
--   20260923012407 avisos_senamhi                     aviso_senamhi y aviso_vigente
--   20260923012412 lluvia_senamhi_nacional            lluvia_senamhi y lluvia_senamhi_actual
--   20260923033244 alerta_lluvia_referencia_senamhi   alertas de lluvia con la referencia por estación
--   20260923074725 avisos_iconos                      texto_dia, icono, lectura y anclas de los avisos
--   20260923074739 pronostico_localidad               pronostico_localidad y pronostico_vigente
--   20260923074746 nowcast_senamhi                    nowcast_producto, nowcast_mancha y sus vistas
--   20261003071600 rios_vigilados                     rio_vigilado, rio_zona, rio_incidente, aviso_hidrologico y vistas
--   20261003071606 preferencia_mapa                   preferencias del mapa por usuario
--   20261003083105 rios_aviso_vigente_fuente_caida    aviso_hidrologico_vigente aguanta una fuente caída
--   20261014105232 comunidad_fotos_y_chat_realtime    bucket reportes y message en supabase_realtime
--   20261014105838 punto_acudir                       "A dónde acudir" (salud, comisarías, bomberos, Defensa Civil)
--   20261014110044 rio_cauce                          trazo de los ríos del país y vistas rio_cauce_mapa / rio_cauce_senal
--   20261014154702 titular_zona                       titular interpretado por departamento
--   20261020035127 report_foto_solo_bucket            report.foto_url solo del bucket reportes (CHECK + trigger)
--   20261020040341 aviso_hidrologico_sentido_indeterminado   sentido 'indeterminado', función y trigger del sentido
--   20261020040343 titular_zona_titular_corto         titular_zona.titular_corto (<= 110)
--   20261020164538 push_estado                        memoria del avisador push por FCM (último nivel notificado por zona)
--   20261020164715 rio_cauce_mapa_franja              rio_cauce_mapa.ancho_m y franja (franja de atención referencial)
--   20261020165455 rio_cauce_zona                     zonas estimadas con el relieve junto a los ríos del país y rio_cauce_zona_mapa
--   20261025020623 mapa_trimestre                     mapa.trimestre y mapa.meses (una fila FEN por evento y trimestre) e índice único (uuid, coalesce(trimestre, ''))
--   20261125120000 nombre_sifec  (aplicada con psql)  textos guardados y comentarios con el nombre SIFEC (rio_zona, rio_cauce_zona, rio_vigilado.fuentes, titular_zona, icen_serie.categoria)
--   20261218200000 hidrometria_senamhi  (aplicada con psql)  hidro_senamhi_estacion, hidro_senamhi_lectura y la vista hidro_senamhi_actual (red hidrométrica de SENAMHI, respaldo de los caudales de ANA)
--   20261218210000 lluvia_ts_con_anio  (aplicada con psql)  arregla las horas de lluvia guardadas sin año (lectura_lluvia)
--   20261219000000 alertas_verdad  (aplicada con psql)  alerta.hasta, cobertura y en_capital, alerta_actual con caducidad y el sentido de los avisos hidrológicos
--   20261219010000 alerta_desde  (aplicada con psql)  alerta.desde (una fila por día del aviso) y la previsión y el nivel sin confirmar de push_estado
--   20261219020000 lluvia_dia  (aplicada con psql)  lluvia_senamhi.pp_dia (la lluvia del día, aparte de la de 6 h)
--   20261222000000 aviso_quebrada  (aplicada con psql)  aviso_quebrada_dia, aviso_quebrada, aviso_quebrada_nivel, la vista aviso_quebrada_mapa y la función quebrada_en (aviso de activación de quebradas de SENAMHI)
--   20261222130000 rio_cauce_ancho_min  (aplicada con psql)  rio_cauce.ancho_min_m (ancho mínimo de la franja de un río, de backend/data/rios/cauces_alias.json) y rio_cauce_mapa.ancho_m con ese mínimo
--   20261222220000 relevo_ana_comunidad  (aplicada con psql)  privado.relevo_ana_voto, relevo_ana_vista, relevo_ana_envio, relevo_ana_rechazo, relevo_ana_umbral, ana_estacion, relevo_sal, relevo_ana_cuenta, la rpc relevo_ana y lectura_caudal.origen (relevo comunitario de ANA desde los teléfonos)
-- ============================================================================

create extension if not exists postgis;

-- ===========================================================================
-- A) DATOS OFICIALES: lectura pública; escribe solo la ingesta (worker).
--    La ingesta se conecta con el rol postgres (SUPABASE_DB_URL), que es el
--    dueño de las tablas. service_role no tiene permisos de escritura aquí.
-- ===========================================================================

create table estacion (
  cod          text primary key,
  nombre       text not null,
  tipo         text,                    -- 'M' meteorológica | 'H' hidrológica
  categoria    text,                    -- CO, PLU, EMA, EHA, HLG, ...
  estado       text,                    -- REAL | DIFERIDO | AUTOMATICA
  departamento text,                    -- 'Cajamarca', 'La Libertad'... (nombre canónico)
  fuente       text default 'SENAMHI',
  geom         geometry(Point, 4326),
  lat          double precision generated always as (st_y(geom)) stored,  -- comodidad para el frontend
  lon          double precision generated always as (st_x(geom)) stored
);
create index estacion_geom_idx on estacion using gist (geom);

create table lectura_lluvia (
  id         bigint generated always as identity primary key,
  cod        text references estacion(cod),
  ts         text not null,             -- "YYYY/MM/DD - HH" en hora de Perú (clave de dedup)
  medido_en  timestamptz,               -- ts con zona horaria (para consultas por tiempo)
  precip_mm  double precision,
  temp_c     double precision,
  ts_captura timestamptz default now(),
  unique (cod, ts)
);
create index lluvia_cod_idx on lectura_lluvia (cod, medido_en);

create table lectura_caudal (             -- historial: una fila por estación, fecha y hora
  id                bigint generated always as identity primary key,
  estacion          text not null,
  rio               text,
  departamento      text,
  provincia         text,
  fecha             date not null,        -- fecha de Perú
  hora              text not null,        -- 'HH:MM'
  valor             double precision,
  unidad            text,                 -- 'm³/s' | 'm'
  umbral_alerta     double precision,
  umbral_emergencia double precision,
  tendencia         text,                 -- Ascendente | Descendente | Estable
  estado            text,                 -- normal | alerta | emergencia | s.d. (con umbral de
                                          -- nivel bajo, alerta = el río está demasiado BAJO)
  geom              geometry(Point, 4326),
  lat               double precision generated always as (st_y(geom)) stored,
  lon               double precision generated always as (st_x(geom)) stored,
  ts_captura        timestamptz default now(),
  origen            text,                 -- 'comunidad': la escribió el relevo comunitario
                                          -- de ANA (sección L); null: ANA directo o de antes
  unique (estacion, rio, fecha, hora)     -- hay estaciones homónimas en ríos distintos
);
create index caudal_geom_idx on lectura_caudal using gist (geom);

-- Última lectura de cada estación (lo que muestran el mapa y el snapshot), solo de
-- ayer u hoy: una estación que ANA deja de publicar no queda fija en su último estado.
create view caudal_actual with (security_invoker = true) as
select distinct on (estacion, rio)
  estacion, rio, departamento, provincia, fecha, hora, valor, unidad,
  umbral_alerta, umbral_emergencia, tendencia, estado, lat, lon, ts_captura, origen
from lectura_caudal
where fecha >= (now() at time zone 'America/Lima')::date - 1
order by estacion, rio, fecha desc, hora desc;

create table indice (
  fuente     text primary key,          -- 'ICEN' | 'ICEN_TMP' (estimado ENFEN) | 'RONI' (NOAA)
  periodo    text,                      -- ICEN: 'AAAA-MM'; RONI: trimestre, p. ej. 'JJA 2026'
  valor      double precision,
  categoria  text,                      -- ICEN: Nota Técnica ENFEN 01-2024; RONI: magnitud CPC
  origen     text,                      -- IGP | ENFEN | NOAA (el ICEN guarda el mes más nuevo)
  ts_captura timestamptz default now()
);

-- Comunicado oficial del ENFEN (cada ~2 semanas, PDF): estado del Sistema de Alerta.
-- Lo llena la tarea 'enfen' del worker (cada 6 h).
create table comunicado_enfen (
  anio       int  not null,
  numero     int  not null,
  extraordinario boolean not null default false,  -- comparten numeración con los oficiales
  fecha      date not null,               -- emisión
  estado     text not null,               -- p. ej. 'Alerta de El Niño Costero'
  proximo    date,                        -- próximo comunicado anunciado
  resumen    text,
  url        text not null,               -- PDF
  ts_captura timestamptz not null default now(),
  primary key (anio, numero, extraordinario)
);

-- ICEN mes a mes para el gráfico de El Niño (la tabla indice solo guarda el último valor).
-- La ingesta horaria trae 36 meses del IGP; la tarea 'enfen', los meses de la tabla de cada
-- Informe Técnico. Un mes del ENFEN nunca lo pisa el IGP. Nada se borra.
create table icen_serie (
  mes        text primary key check (mes ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),   -- 'AAAA-MM'
  valor      double precision not null,
  categoria  text not null,              -- ENFEN: oficial de su tabla; IGP: calculada por SIFEC
  origen     text not null check (origen in ('IGP', 'ENFEN')),
  ts_captura timestamptz not null default now()
);
comment on table icen_serie is
  'ICEN mensual (IGP y Tabla del Informe Técnico ENFEN; el ENFEN tiene precedencia). Lo escribe el worker.';
comment on column icen_serie.categoria is
  'ENFEN: la oficial de la tabla de su informe. IGP: calculada por SIFEC con los cortes de la Nota Técnica ENFEN 01-2024 (en los meses fríos solo dice Fría).';

-- Avisos oficiales de SENAMHI como áreas (tarea 'avisos', cada hora): una fila por aviso,
-- día (mapa) y nivel (2 amarillo, 3 naranja, 4 rojo), con los polígonos unidos y
-- simplificados. 'lluvia24h' es el aviso de lluvia acumulada en 24 h (sin número).
-- texto_dia, icono, lectura y anclas son derivados (backend/ingesta/lectura_aviso.py): el
-- frontend los rotula "basado en el aviso de SENAMHI". Sin CHECK de rangos numéricos: una
-- etiqueta derivada mal calculada no debe tumbar la escritura de los avisos oficiales.
create table aviso_senamhi (
  id            bigint generated always as identity primary key,
  tipo          text not null check (tipo in ('meteorologico', 'lluvia24h')),
  anio          int not null,
  numero        int,
  mapa          smallint not null default 1 check (mapa >= 1),
  nivel         smallint not null check (nivel between 2 and 4),
  titulo        text not null,
  tema          text not null check (tema in ('lluvia', 'temperatura', 'viento', 'otro')),
  descripcion   text,                    -- párrafo oficial, si se leyó
  emision       date,
  inicio        timestamptz not null,
  fin           timestamptz not null,
  departamentos text[] not null default '{}',   -- de las estaciones que caen dentro
  url           text,                    -- página oficial del aviso
  geom          geometry(MultiPolygon, 4326) not null,
  ts_captura    timestamptz not null default now(),
  texto_dia     text,                    -- párrafo oficial de ESE día (mapa), literal; null si no se
                                         -- leyó o su fecha no coincide
  icono         text check (icono in ('gota', 'gota_rayo', 'copo')),   -- null: no es de lluvia,
                                                                       -- llovizna ni nevada
  lectura       jsonb check (lectura is null or jsonb_typeof(lectura) = 'object'),
  anclas        jsonb not null default '[]'::jsonb check (jsonb_typeof(anclas) = 'array'),
  check (fin > inicio),
  constraint aviso_senamhi_clave unique nulls not distinct (tipo, anio, numero, mapa, nivel)
);
create index aviso_senamhi_geom_idx on aviso_senamhi using gist (geom);
create index aviso_senamhi_fin_idx on aviso_senamhi (fin);
comment on column aviso_senamhi.lectura is
  'v=1: fenomeno, donde, intensidad, regiones_titulo, regiones_parrafo, una_region, descargas (si|condicional|no), '
  'frase_descargas (literal), granizo{menciona,sobre_m}, nieve{menciona,sobre_m}, rafagas{forma,kmh}, montos[] o null. '
  'null en un aviso de lluvia = aún no se leyó el párrafo general (se reintenta).';
comment on column aviso_senamhi.anclas is
  'Dónde va el ícono: [{parte, lon, lat, radio_km, km2, mayor}] por parte del MultiPolygon (de 300 km2 o más, '
  'y siempre la más grande), en el centro del mayor círculo inscrito (ST_MaximumInscribedCircle).';

-- Para el frontend: los que no han terminado, con el polígono en GeoJSON, el rojo al final.
-- anclas[].parte es el índice (desde 1) en geojson.coordinates: st_dump y st_asgeojson
-- recorren las partes en el mismo orden.
create view aviso_vigente with (security_invoker = true) as
select id, tipo, anio, numero, mapa, nivel, titulo, tema, descripcion, emision, inicio, fin,
       inicio <= now() as en_curso, departamentos, url, ts_captura,
       st_asgeojson(geom, 3)::json as geojson,
       texto_dia, icono, lectura, anclas
from aviso_senamhi
where fin > now()
order by nivel, inicio, tipo, numero, mapa;

-- Lluvia de la última hora en ~216 estaciones automáticas de SENAMHI de todo el país (tarea
-- 'lluvia_nacional', cada 30 min). Una fila por estación; no se borran las que no vienen:
-- la vista las deja fuera pasadas 3 h.
create table lluvia_senamhi (
  clave        text primary key,         -- 'NOMBRE@lat,lon' (la capa no trae código)
  nombre       text not null,
  cod          text references estacion(cod) on delete set null,   -- nuestra estación, si se emparejó
  departamento text,
  provincia    text,
  distrito     text,
  cuenca       text,
  altitud_m    double precision,
  pp_1h        double precision check (pp_1h >= 0),   -- mm en la hora que termina en medido_en
  umbral_1h    double precision,         -- referencia de SENAMHI para la estación (mm/h)
  pp_6h        double precision check (pp_6h >= 0),   -- mm en las 6 h que terminan en medido_en
  umbral_6h    double precision,
  medido_en    timestamptz not null,
  ts_captura   timestamptz not null default now(),
  geom         geometry(Point, 4326) not null,
  lat          double precision generated always as (st_y(geom)) stored,
  lon          double precision generated always as (st_x(geom)) stored,
  pp_dia       double precision check (pp_dia >= 0)   -- mm del día, desde las 00:00 (no es lluvia de 6 h)
);
create index lluvia_senamhi_geom_idx   on lluvia_senamhi using gist (geom);
create index lluvia_senamhi_medido_idx on lluvia_senamhi (medido_en);
create index lluvia_senamhi_cod_idx    on lluvia_senamhi (cod);

create view lluvia_senamhi_actual with (security_invoker = true) as
select clave, nombre, cod, departamento, provincia, distrito, cuenca, altitud_m,
       pp_1h, umbral_1h, pp_6h, umbral_6h, medido_en, ts_captura, lat, lon, pp_dia
from lluvia_senamhi
where medido_en >= now() - interval '3 hours';

-- Pronóstico oficial de SENAMHI por localidad (https://www.senamhi.gob.pe/?p=pronostico-meteorologico):
-- 277 localidades (17 en Cajamarca), 3 a 5 días. Lo llena la tarea 'pronostico' (cada hora).
-- Es un PUNTO por localidad: el frontend nunca sombrea el distrito. Upsert por (codigo, fecha):
-- una emisión más vieja no pisa una más nueva; solo se borran fechas pasadas.
-- Coordenadas: catálogo revisado backend/data/localidades_senamhi.json (la página no las trae).
create table pronostico_localidad (
  codigo         text not null check (codigo ~ '^\d{2}-\d{4}$'),  -- dp-localidad: '06-0011' = Cajamarca
  fecha          date not null,                 -- día pronosticado (hora de Perú)
  dp             text not null,                 -- '06'
  localidad      text not null,                 -- '0011'
  nombre         text not null,                 -- 'San Miguel de Pallaques' (legible)
  nombre_senamhi text not null,                 -- 'SAN MIGUEL DE PALLAQUES - CAJAMARCA' (literal)
  departamento   text,                          -- canónico (backend/ingesta/departamentos.py)
  emision        date not null,                 -- 'Emisión: martes, 22 de septiembre del 2026' (sin hora)
  icono_senamhi  text check (icono_senamhi ~ '^\d{3}$'),   -- el que eligió el pronosticador; no se dibuja
  tmax           smallint,
  tmin           smallint,
  texto          text not null,                 -- texto del pronosticador, literal
  tipo           text not null check (tipo in ('sin_lluvia', 'lluvia', 'tormenta', 'nieve')),
  posible        boolean not null default false, -- "tendencia a ..." o solo lo dice el ícono
  por            text not null check (por in ('texto', 'icono', 'texto+icono')),
  lluvia_segura  boolean not null default false, -- tormenta posible, pero la lluvia sí la afirma el texto
  granizo        boolean not null default false,
  intensidad     text check (intensidad in ('ligera', 'moderada', 'fuerte')),
  momento        text,                          -- 'en la tarde', 'al atardecer'...; nunca 'durante el día'
  cielo          text check (cielo in ('despejado', 'parcial', 'nublado', 'neblina')),  -- solo en sin_lluvia
  lat            double precision,              -- null = sin ubicar: no se muestra
  lon            double precision,
  ubicacion      text,                          -- de dónde sale el punto ('estación SENAMHI AUGUSTO WEBERBAUER (CO)')
  ts_captura     timestamptz not null default now(),
  primary key (codigo, fecha)
);
create index pronostico_localidad_fecha_idx on pronostico_localidad (fecha);

-- Para el frontend: hoy, mañana y pasado (hora de Perú), solo las ubicadas y de una emisión
-- de 5 días o menos (si SENAMHI deja de publicar, la capa se vacía sola).
create view pronostico_vigente with (security_invoker = true) as
select codigo, nombre, departamento, lat, lon, fecha, emision, tmax, tmin, texto,
       tipo, posible, por, lluvia_segura, granizo, intensidad, momento, cielo,
       'https://www.senamhi.gob.pe/?p=pronostico-detalle&dp=' || dp || '&localidad=' || localidad as url
from pronostico_localidad
where lat is not null and lon is not null
  and fecha between (now() at time zone 'America/Lima')::date and (now() at time zone 'America/Lima')::date + 2
  and emision >= (now() at time zone 'America/Lima')::date - 5;

-- Nowcasting de lluvia de SENAMHI (g_nowcasting:view_nowcasting): manchas de ~2 km para ahora
-- (análisis), +1 h y +2 h. EXPERIMENTAL ("producto referencial y aún en etapa de calibración").
-- Tiene huecos (22-09: detenido desde las 20:40). Lo llena la tarea 'nowcast' (cada 10 min).
-- Nada se borra por una falla: las vistas dejan de mostrar una emisión de más de 30 min.
create table nowcast_producto (
  horizonte_min smallint primary key check (horizonte_min in (0, 60, 120)),  -- 0 = análisis (ahora)
  fichero       text not null check (fichero ~ '^nowcasting_\d{8}-\d{4}_(analysis|forecast)_\d{8}-\d{4}_web$'),
  emision       timestamptz not null,   -- hora del nombre del fichero (hora de Lima)
  valido_desde  timestamptz not null,   -- fecha1 del WFS (UTC)
  valido_hasta  timestamptz not null,   -- fecha2 del WFS (UTC)
  manchas       int not null default 0, -- polígonos de nivel 1 a 3 dentro del recuadro del Perú
  ts_captura    timestamptz not null default now()
);
create table nowcast_mancha (
  horizonte_min smallint not null references nowcast_producto (horizonte_min) on delete cascade,
  nivel         smallint not null check (nivel between 1 and 3),   -- leyenda SENAMHI: moderada, fuerte, extrema
  geom          geometry(MultiPolygon, 4326) not null,             -- unión de las manchas del nivel (~330 m)
  primary key (horizonte_min, nivel)
);

-- El umbral de 30 min vive solo aquí (el frontend usa vigente y vence_en; no lo recalcula).
create view nowcast_estado with (security_invoker = true) as
select horizonte_min, fichero, emision, valido_desde, valido_hasta, manchas, ts_captura,
       emision + interval '30 minutes' as vence_en,
       emision >= now() - interval '30 minutes' as vigente
from nowcast_producto;
create view nowcast_vigente with (security_invoker = true) as
select m.horizonte_min, m.nivel, p.emision, p.valido_desde, p.valido_hasta,
       st_asgeojson(m.geom, 3)::json as geojson
from nowcast_mancha m join nowcast_producto p using (horizonte_min)
where p.emision >= now() - interval '30 minutes'
order by m.horizonte_min, m.nivel;

-- Cuándo corrió de verdad cada tarea del worker ('ingesta', 'enfen', 'avisos', 'lluvia_nacional',
-- 'pronostico', 'nowcast', 'rios', 'titular', 'push', 'hidrometria'), con su resumen (fallas, avisos
-- y lo que escribió). refresh_cache no deja latido (solo refresca Redis).
create table latido (
  servicio text primary key,
  ts       timestamptz not null default now(),
  resumen  jsonb
);

-- La ingesta reemplaza las de ríos (caudal y nivel_bajo), avisos las de tipo aviso y
-- lluvia_nacional las de lluvia. Ríos y avisos: solo las que re-evaluó (con dato); las que no
-- se pudieron re-evaluar caducan a las 6 h (backend/ingesta/guardar.py). Lluvia: cada corrida
-- las reemplaza todas (backend/ingesta/lluvia_nacional.py) y se muestran mientras su lectura
-- tenga 3 h o menos (vista alerta_actual).
create table alerta (
  id         bigint generated always as identity primary key,
  tipo       text,                      -- 'caudal' (crecida) | 'nivel_bajo' (vaciante) | 'aviso' (aviso
                                        -- oficial de SENAMHI) | 'lluvia' (una estación midió más que la
                                        -- referencia de SENAMHI; NO es aviso oficial)
  referencia text,                      -- "Estación (río)", "SENAMHI aviso N", "SENAMHI lluvia 24h" o,
                                        -- en lluvia, lluvia_senamhi.clave
  zona       text,                      -- departamento
  nivel      text,                      -- aviso | alerta | emergencia (aviso SENAMHI: 2 aviso, 3 alerta,
                                        -- 4 emergencia; lluvia: siempre aviso)
  detalle    text,
  valor      double precision,
  umbral     double precision,          -- lluvia: la referencia de la estación en ventana_h
  ventana_h  smallint,                  -- solo lluvia: 1 = pasó la de la última hora; 6 = pasó la
                                        -- de las últimas 6 h (y la de 1 h no)
  geom       geometry(Point, 4326),
  lat        double precision generated always as (st_y(geom)) stored,
  lon        double precision generated always as (st_x(geom)) stored,
  vigente    boolean default true,
  ts         timestamptz default now(), -- lluvia: hora de la medición; los demás: hora en que se escribió
  hasta      timestamptz,               -- avisos: el fin oficial; sin ella la fila caduca sola (alerta_actual)
  cobertura  real constraint alerta_cobertura_check   -- avisos: qué parte del departamento cubre (0 a 1)
    check (cobertura is null or (cobertura >= 0 and cobertura <= 1)),
  en_capital boolean,                   -- avisos: si cubre la ciudad de referencia del departamento
  desde      timestamptz,               -- avisos: desde cuándo vale la fila (una por día del aviso)
  -- ventana_h solo existe en la lluvia medida, y esa lluvia nunca pasa de 'aviso' (el coalesce:
  -- con tipo o nivel NULL la comparación da NULL y el CHECK dejaría pasar la fila)
  constraint alerta_lluvia_referencia_check
    check (ventana_h is null or coalesce(tipo = 'lluvia' and nivel = 'aviso' and ventana_h in (1, 6), false))
);
create index alerta_vigente_idx on alerta (vigente, nivel);
-- Una alerta de lluvia por estación (lluvia_nacional usa to_regclass de este índice para
-- saber si la migración ya se aplicó).
create unique index alerta_lluvia_referencia_key on alerta (referencia)
  where tipo = 'lluvia' and ventana_h is not null;
comment on column alerta.tipo is
  'caudal | nivel_bajo (niveles de ANA) | aviso (aviso oficial de SENAMHI) | lluvia (una estación midió más que la referencia de SENAMHI; no es aviso oficial)';
comment on column alerta.nivel is
  'aviso | alerta | emergencia. aviso SENAMHI: 2 aviso, 3 alerta, 4 emergencia. lluvia: siempre aviso';
comment on column alerta.referencia is
  'caudal y nivel_bajo: "Estación (río)"; aviso: "SENAMHI aviso N" o "SENAMHI lluvia 24h"; lluvia: lluvia_senamhi.clave';
comment on column alerta.ventana_h is
  'Solo lluvia: 1 = la lluvia de la última hora pasó umbral_1h; 6 = la de las últimas 6 h pasó umbral_6h (y la de 1 h no). valor y umbral son los de esa ventana';
comment on column alerta.ts is
  'lluvia: hora de la medición (caduca a las 3 h); los demás tipos: hora en que se escribió';

-- Lo que se muestra (la definición de la BD, de las migraciones 20261219000000_alertas_verdad y
-- 20261219010000_alerta_desde, que también agregaron a alerta las columnas hasta, cobertura,
-- en_capital y desde): las vigentes que ya empezaron (desde) y no caducaron. La lluvia medida,
-- solo mientras su lectura tenga 3 h o menos (igual que lluvia_senamhi_actual; la de lluvia sin
-- ventana_h, formato viejo, nunca); un aviso, hasta su fin oficial (hasta); caudal y nivel_bajo,
-- 7 h desde que se escribieron.
create view alerta_actual with (security_invoker = true) as
select tipo, referencia, zona, nivel, detalle, valor, umbral, ventana_h, ts, lat, lon,
       hasta, cobertura, en_capital, desde
from alerta
where vigente
  and (desde is null or desde <= now())
  and case
        when tipo = 'lluvia' then ventana_h is not null and ts >= now() - interval '3 hours'
        when hasta is not null then hasta > now()
        else ts >= now() - interval '7 hours'
      end;
comment on view alerta_actual is
  'Alertas que se muestran: vigentes, ya empezadas (desde) y no caducadas (lluvia: 3 h desde su medición; avisos: hasta su fin oficial; caudal y nivel_bajo: 7 h desde que se escribieron)';

create table mapa (
  id         bigint generated always as identity primary key,
  uuid       text,                      -- identificador del registro en GeoNetwork (IDESEP)
  titulo     text not null,
  variable   text,                      -- 'precipitacion' = anomalía mensual; 'FEN' = eventos El Niño históricos
  periodo    text,                      -- ej. "2026-08" (mensual) o "1982-1983" (evento)
  trimestre  text,                      -- FEN: 'DEF' | 'EFM' | 'FMA' (código de SENAMHI); null en el mensual
  meses      text,                      -- FEN: "diciembre de 1997 a febrero de 1998" (lo calcula el cargador)
  fuente     text default 'SENAMHI/IDESEP',
  geojson    jsonb not null,            -- FeatureCollection (shapefile -> GeoJSON)
  ts_captura timestamptz default now()
);
comment on column mapa.trimestre is
  'Trimestre del mapa como lo nombra SENAMHI (DEF, EFM, FMA); null en el mapa mensual. Con uuid forma la clave del upsert.';
comment on column mapa.meses is
  'Meses que cubre el mapa, en palabras ("diciembre de 1997 a febrero de 1998"); lo calcula backend/mapas/cargar_fen.py.';
-- upsert idempotente de backend/mapas/cargar_fen.py: una fila por registro de IDESEP (uuid) y
-- trimestre; null cuenta como un valor, así el mapa mensual sigue cabiendo una sola vez por uuid
create unique index mapa_uuid_trimestre_key on mapa (uuid, (coalesce(trimestre, '')));

-- Ríos vigilados (primero el Mashcón, Cajamarca): el río resaltado, las zonas que podría afectar si
-- se desborda, sus incidentes pasados documentados y las señales de hoy. rio_vigilado, rio_zona y
-- rio_incidente los carga UNA vez backend/mapas/cargar_rios.py desde backend/data/rios/<id>/ (como
-- los mapas FEN); aviso_hidrologico lo llena la tarea 'rios' del worker (cada hora).
-- Honestidad del dato: rio_zona.tipo 'estimada' = estimación SIFEC por relieve (HAND, Copernicus
-- GLO-30), 'estudio' = mapa de un estudio oficial pasado a coordenadas (INDECI-PNUD 2005), 'faja' =
-- límite de la faja marginal de ANA (no es un mapa de inundación). El trazo (OSM) y lo derivado de
-- él van con ODbL 1.0 y atribución; Copernicus con su aviso; ANA, INDECI y SENAMHI citando la fuente.
create table rio_vigilado (
  id               text primary key check (id ~ '^[a-z0-9_]+$'),  -- 'mashcon'
  nombre           text not null,                -- 'Río Mashcón'
  departamento     text not null,                -- canónico (backend/ingesta/departamentos.py)
  estacion_ana     text,                         -- caudal_actual.estacion ('Mashcón')
  rio_ana          text,                         -- caudal_actual.rio ('Mashcon')
  estacion_senamhi text,                         -- estación hidrológica SENAMHI ('220213'): empareja
                                                 -- aviso_hidrologico.ce
  centro_lat       double precision not null,    -- a dónde lleva "Ver en el mapa"
  centro_lon       double precision not null,
  zoom             smallint not null default 13,
  cauce            geometry(MultiLineString, 4326) not null,  -- tronco del río (OSM)
  afluentes        geometry(MultiLineString, 4326),           -- formadores y afluente urbano (OSM)
  guia_rotulo      geometry(LineString, 4326),                -- tronco simplificado (~120 m): nombre sobre la línea
  cuenca           geometry(MultiPolygon, 4326) not null,     -- estimación SIFEC; no se dibuja: decide qué avisos
                                                              -- de lluvia y qué estaciones cuentan para el río
  lugares_aviso    jsonb not null default '[]'::jsonb check (jsonb_typeof(lugares_aviso) = 'array'),
                                                 -- centros poblados que SENAMHI nombra en sus avisos del río:
                                                 -- [{nombre, lat, lon, mapa, dist_rio_m, nota, fuente_coord}]
  fuentes          jsonb not null default '{}'::jsonb,
  ts_carga         timestamptz not null default now()
);
create index rio_vigilado_cuenca_idx on rio_vigilado using gist (cuenca);

create table rio_zona (
  clave        text primary key,                 -- 'mashcon:relieve:2', 'mashcon:indeci2005:mayor:norte'
  rio          text not null references rio_vigilado(id) on delete cascade,
  tipo         text not null check (tipo in ('estimada', 'estudio', 'faja')),
  subtipo      text not null,                    -- bajo_1m|bajo_2m|bajo_3m · mayor|menor · derecha|izquierda
  orden        smallint not null default 0,      -- se dibuja de menor a mayor
  nombre       text not null,
  texto        text not null,                    -- explicación en lenguaje claro (popup)
  fuente       text not null,
  fuente_url   text check (fuente_url ~ '^https://'),
  licencia     text not null,
  atribucion   text not null,
  metodo       text not null,
  fecha_fuente text,                             -- '2005-12', '2021-01-11', '2026-10-02'
  area_km2     numeric,
  geom         geometry(Geometry, 4326) not null
               check (st_geometrytype(geom) in ('ST_MultiPolygon', 'ST_MultiLineString')),
  ts_carga     timestamptz not null default now()
);
create index rio_zona_rio_idx on rio_zona (rio, orden);
comment on table rio_zona is
  'Zonas que un río vigilado podría afectar. tipo: estimada (relieve, SIFEC) | estudio (INDECI-PNUD 2005 digitalizado) | faja (faja marginal ANA). Ninguna es un mapa oficial de inundación vigente.';

create table rio_incidente (
  id              text primary key,              -- 'MAS-2014-03-26', 'ANA-EEH-9913', 'SEN-2021-0987'
  rio             text not null references rio_vigilado(id) on delete cascade,
  fecha           date,                          -- null si la fuente solo da años
  fecha_texto     text not null,                 -- '26 de marzo de 2014', '2012–2013'
  tipo            text not null check (tipo in ('desborde', 'erosion', 'puente', 'infraestructura', 'crecida')),
  titulo          text not null,
  lugar           text not null,
  detalle         text,
  precision       text not null check (precision in ('punto', 'sector', 'distrito', 'estacion')),
  precision_texto text not null,
  caudal_m3s      numeric,                       -- solo tipo 'crecida' (medido en la estación)
  fuente_tipo     text not null check (fuente_tipo in ('oficial', 'prensa', 'academica', 'base_historica')),
  fuente          text not null,
  fuente_url      text not null check (fuente_url ~ '^https://'),
  otras_fuentes   jsonb not null default '[]'::jsonb check (jsonb_typeof(otras_fuentes) = 'array'),
  lat             double precision,              -- null: no se dibuja (solo distrito, o crecida en la estación)
  lon             double precision,
  ts_carga        timestamptz not null default now(),
  check ((lat is null) = (lon is null)),
  check (precision not in ('punto', 'sector') or lat is not null)
);
create index rio_incidente_rio_idx on rio_incidente (rio, fecha desc);
comment on table rio_incidente is
  'Incidentes pasados que nombran al río en su fuente (desbordes, erosión, puentes) y crecidas medidas en rojo. Carga única: backend/mapas/cargar_rios.py.';

-- Avisos hidrológicos de SENAMHI (https://www.senamhi.gob.pe/?p=avisos-hidrologicos): la lista de
-- los últimos 12 meses de todo el país, una fila por aviso. El detalle (hora, caudal, áreas que
-- podrían verse afectadas, umbral rojo y la leyenda que dice si es crecida o vaciante) se lee para
-- todos los avisos vigentes (los de las estaciones de rio_vigilado primero).
create table aviso_hidrologico (
  ca          int primary key,                   -- id del aviso en la web (?ca=)
  ce          text not null,                     -- código de la estación ('220213' = Mashcón)
  numero      int not null,
  titulo      text not null,                     -- literal ('INCREMENTO DEL CAUDAL DEL RÍO MASHCÓN - ESTACIÓN MASHCÓN')
  nivel       smallint check (nivel between 2 and 4),  -- 2 amarillo, 3 naranja, 4 rojo; null si la lista no lo trae
  sentido     text not null check (sentido in ('crecida', 'descenso', 'indeterminado')),
                                                 -- lo fija el trigger aviso_hidrologico_sentido (abajo): el título si dice
                                                 -- INCREMENTO/CRECIDA o DESCENSO; si no, la leyenda del nivel rojo del
                                                 -- detalle (significado_rojo); si no, 'indeterminado' (cuenta como aviso)
  inicio_dia  date not null,                     -- columnas de la lista
  fin_dia     date not null,
  duracion_h  int,
  vigente     boolean not null default false,    -- "(vigente)" en la lista la última vez que se leyó
  emision     timestamptz,                       -- del detalle (los vigentes del país, vigilados primero,
                                                 -- 10 por corrida: backend/ingesta/rios.py MAX_DETALLES)
  inicio      timestamptz,
  fin         timestamptz,
  valor       numeric,                           -- caudal o nivel que registró la estación
  unidad      text,                              -- 'm3/s' | 'm.s.n.m' | 'm'
  umbral_rojo numeric,
  areas       text,                              -- literal: 'Las potenciales áreas de afectación serían ...'
  significado_rojo text,                         -- literal de la leyenda del nivel rojo: 'Se espera desborde del río. ...'
  url         text not null check (url ~ '^https://'),
  visto_en    timestamptz not null default now(),  -- última vez que vino en la lista
  ts_captura  timestamptz not null default now()
);
create index aviso_hidrologico_ce_idx on aviso_hidrologico (ce, fin_dia desc);
comment on column aviso_hidrologico.sentido is
  'crecida | descenso (vaciante) | indeterminado. Lo fija aviso_hidrologico_sentido(titulo, significado_rojo): el título '
  'si dice INCREMENTO/CRECIDA o DESCENSO; si no, la leyenda del nivel rojo del detalle; si no, indeterminado. '
  'Solo crecida enciende la zona o el cauce de un río.';

-- Sentido del aviso (migración aviso_hidrologico_sentido_indeterminado): los "SITUACIÓN ACTUAL DEL
-- NIVEL ..." de la selva son casi siempre de vaciante y su título no lo dice; lo dice la leyenda del
-- nivel rojo del detalle ("mayor descenso en el nivel ... encallamiento" o "Se espera desborde ...
-- inundación"). Misma regla que backend/connectors/senamhi_avisos_hidro.py; el trigger la impone en
-- cada escritura, así la BD nunca guarda 'crecida' sin evidencia (ni con un worker de código viejo).
create or replace function aviso_hidrologico_sentido(titulo text, significado_rojo text)
returns text language sql immutable set search_path = '' as $$
  select case
    when upper(coalesce(titulo, '')) like '%DESCENSO%' then 'descenso'
    when upper(coalesce(titulo, '')) like '%INCREMENTO%' or upper(coalesce(titulo, '')) like '%CRECIDA%' then 'crecida'
    when coalesce(significado_rojo, '') ~* '(descenso|encallamiento|estiaje|vaciante)'
     and coalesce(significado_rojo, '') !~* '(desbord|inundaci)' then 'descenso'
    when coalesce(significado_rojo, '') ~* '(desbord|inundaci)'
     and coalesce(significado_rojo, '') !~* '(descenso|encallamiento|estiaje|vaciante)' then 'crecida'
    else 'indeterminado'
  end
$$;
comment on function aviso_hidrologico_sentido(text, text) is
  'Sentido de un aviso hidrológico de SENAMHI por su título y, si este no lo dice, por la leyenda del nivel rojo de su detalle.';
create or replace function aviso_hidrologico_fijar_sentido() returns trigger language plpgsql set search_path = '' as $$
begin
  new.sentido := public.aviso_hidrologico_sentido(new.titulo, new.significado_rojo);
  return new;
end
$$;
create trigger aviso_hidrologico_sentido
  before insert or update of titulo, significado_rojo, sentido on aviso_hidrologico
  for each row execute function aviso_hidrologico_fijar_sentido();

-- Para el frontend (PostgREST devuelve geometry en hex): GeoJSON con 5 decimales (~1 m).
create view rio_vigilado_mapa with (security_invoker = true) as
select id, nombre, departamento, estacion_ana, rio_ana, estacion_senamhi, centro_lat, centro_lon, zoom,
       st_asgeojson(cauce, 5)::json as cauce,
       st_asgeojson(afluentes, 5)::json as afluentes,
       st_asgeojson(guia_rotulo, 5)::json as guia_rotulo,
       lugares_aviso, fuentes
from rio_vigilado;

create view rio_zona_mapa with (security_invoker = true) as
select clave, rio, tipo, subtipo, orden, nombre, texto, fuente, fuente_url, licencia, atribucion, metodo,
       fecha_fuente, area_km2, st_asgeojson(geom, 5)::json as geojson
from rio_zona
order by rio, orden;

-- Vigentes: "(vigente)" en la última lectura de la lista y que no terminó. Con fin conocido (del
-- detalle) se muestra hasta ese fin aunque SENAMHI no responda (una fuente caída no apaga un aviso);
-- sin fin conocido, hasta 3 h después de la última lectura de la lista (fin_dia es solo un día).
create view aviso_hidrologico_vigente with (security_invoker = true) as
select ca, ce, numero, titulo, nivel, sentido, inicio_dia, fin_dia, emision, inicio, fin,
       valor, unidad, umbral_rojo, areas, significado_rojo, url, visto_en
from aviso_hidrologico
where vigente
  and fin_dia >= (now() at time zone 'America/Lima')::date
  and (fin is null or fin > now())
  and (fin is not null or visto_en > now() - interval '3 hours');

-- Señales de hoy por río (una fila por río vigilado), cruzadas con PostGIS; el nivel de la zona lo
-- decide el frontend (lib/zonaRio.js) con estas señales y caudal_actual.
--   avisos_lluvia   avisos de SENAMHI de tema lluvia que no terminaron y tocan la cuenca
--   lluvia_cuenca   estaciones de lluvia_senamhi_actual (últimas 3 h) dentro de la cuenca
--   avisos_hidro    avisos hidrológicos vigentes de la estación SENAMHI del río (visto_en de más de
--                   3 h: SENAMHI no responde y es el último aviso conocido)
create view rio_senal with (security_invoker = true) as
select r.id as rio,
  (select coalesce(json_agg(json_build_object(
            'id', a.id, 'tipo', a.tipo, 'numero', a.numero, 'mapa', a.mapa, 'nivel', a.nivel, 'titulo', a.titulo,
            'inicio', a.inicio, 'fin', a.fin, 'en_curso', a.inicio <= now(), 'url', a.url)
          order by a.nivel desc, a.inicio), '[]'::json)
     from aviso_senamhi a
    where a.tema = 'lluvia' and a.fin > now() and st_intersects(a.geom, r.cuenca)) as avisos_lluvia,
  (select coalesce(json_agg(json_build_object(
            'clave', l.clave, 'nombre', l.nombre, 'pp_1h', l.pp_1h, 'umbral_1h', l.umbral_1h,
            'pp_6h', l.pp_6h, 'umbral_6h', l.umbral_6h, 'medido_en', l.medido_en)
          order by l.nombre), '[]'::json)
     from lluvia_senamhi_actual l
    where l.lat is not null and l.lon is not null
      and st_intersects(r.cuenca, st_setsrid(st_makepoint(l.lon, l.lat), 4326))) as lluvia_cuenca,
  (select coalesce(json_agg(json_build_object(
            'ca', h.ca, 'numero', h.numero, 'titulo', h.titulo, 'nivel', h.nivel, 'sentido', h.sentido,
            'inicio', coalesce(h.inicio, h.inicio_dia::timestamp at time zone 'America/Lima'),  -- sin detalle: 00:00 de Lima
            'fin', h.fin, 'fin_dia', h.fin_dia,
            'valor', h.valor, 'unidad', h.unidad, 'umbral_rojo', h.umbral_rojo, 'areas', h.areas,
            'significado_rojo', h.significado_rojo, 'url', h.url, 'visto_en', h.visto_en)
          order by h.nivel desc nulls last, h.inicio_dia desc), '[]'::json)
     from aviso_hidrologico_vigente h
    where h.ce = r.estacion_senamhi) as avisos_hidro
from rio_vigilado r;

-- "A dónde acudir" (migración punto_acudir): establecimientos de salud, comisarías, compañías de
-- bomberos y oficinas de Defensa Civil con coordenadas, de fuentes oficiales. Carga manual con
-- backend/mapas/cargar_acudir.py desde backend/data/acudir/ (no corre en el worker).
-- Honestidad del dato: al 14-10-2026 no hay fuente oficial abierta con albergues, zonas seguras ni
-- puntos de reunión (INDECI, CENEPRED, SIGRID y datosabiertos.gob.pe revisados); los tipos
-- 'albergue' y 'zona_segura' quedan previstos para cuando una municipalidad publique su lista.
-- atiende_24h solo es true/false si la fuente trae el horario (RENIPRESS); comisarías y bomberos
-- quedan en null aunque atiendan de corrido. Cada fila lleva fuente, fuente_url, licencia,
-- atribución y la fecha del dato.
create table punto_acudir (
  clave        text primary key check (clave ~ '^[a-z_]+:[A-Za-z0-9_.-]+$'),
                                   -- '<fuente>:<id>': 'renipress:00007686' (COD_IPRESS), 'comisarias:5000'
                                   -- (cod_cpnp), 'bomberos:59' (número de compañía), 'manual:indeci_cajamarca'
  tipo         text not null check (tipo in ('salud', 'comisaria', 'bomberos', 'zona_segura', 'albergue', 'otro')),
  nombre       text not null,      -- en lenguaje claro ('Hospital Regional Docente Cajamarca')
  categoria    text,               -- 'Hospital II-2', 'Clínica II-1', 'Puesto de salud I-1', 'Comisaría tipo A',
                                   -- 'Compañía de bomberos', 'Defensa Civil (INDECI)'
  atiende_24h  boolean,            -- solo si la fuente lo dice; null = no se sabe
  direccion    text,
  distrito     text,
  provincia    text,
  departamento text not null,      -- canónico (backend/ingesta/departamentos.py)
  ubigeo       char(6),
  telefono     text,               -- como lo da la fuente, con espacios normalizados; null si no trae dígitos
  lat          double precision not null,
  lon          double precision not null,
  geom         geometry(Point, 4326) generated always as (st_setsrid(st_makepoint(lon, lat), 4326)) stored,
  fuente       text not null,      -- 'SUSALUD RENIPRESS', 'MININTER ... vía CENEPRED', 'CGBVP (portal) + CENEPRED', 'gob.pe'
  fuente_url   text not null check (fuente_url ~ '^https://'),
  fuente_id    text,               -- COD_IPRESS, cod_cpnp, número de compañía
  licencia     text,               -- 'ODC-By' | null (información pública del Estado peruano)
  atribucion   text not null,
  detalle      jsonb not null default '{}'::jsonb check (jsonb_typeof(detalle) = 'object'),
                                   -- lo demás que trae la fuente: horario, institucion, clasificacion, nivel,
                                   -- tipo_comisaria, comandancia, nota, verificado_en...
  actualizado  date not null,      -- fecha del dato en la fuente (Last-Modified del CSV, fecha del padrón o
                                   -- de la verificación manual)
  cargado_en   timestamptz not null default now(),
  check (lat between -18.5 and 0.1 and lon between -81.5 and -68.5)   -- dentro del Perú
);
create index punto_acudir_geom_idx on punto_acudir using gist (geom);
create index punto_acudir_tipo_idx on punto_acudir (tipo, departamento, atiende_24h);
comment on table punto_acudir is
  'A dónde acudir: salud (SUSALUD RENIPRESS), comisarías (MININTER vía CENEPRED), bomberos (CGBVP + CENEPRED) y Defensa Civil (gob.pe), con fuente y fecha. Sin albergues ni zonas seguras: no hay fuente oficial abierta (14-10-2026). Carga: backend/mapas/cargar_acudir.py.';
-- Lectura pública; escribe solo el cargador (rol postgres).
alter table punto_acudir enable row level security;
revoke all on punto_acudir from anon, authenticated;
grant select on punto_acudir to anon, authenticated;
create policy "lectura publica punto acudir" on punto_acudir for select using (true);

-- ===========================================================================
-- B) COMUNIDAD: reportes estilo Waze validados por votos. Usuarios de Supabase
--    Auth (auth.users.id es uuid). Todos los ids son uuid: no se pueden recorrer.
--    Lo que decide la comunidad (estado, confianza, likes, reputación) y los
--    vencimientos los calcula la BD; el cliente no los puede escribir. Aquí van
--    también las preferencias del mapa de cada usuario (preferencia_mapa).
-- ===========================================================================

create table perfil (                   -- se crea solo al registrarse (trigger crear_perfil)
  id         uuid primary key references auth.users(id) on delete cascade,
  nombre     text check (char_length(nombre) <= 80),
  reputacion int  not null default 0,   -- saldo de votos recibidos (trigger voto_aplicar)
  zona       geometry(Point, 4326),     -- privada: solo la ve su dueño
  creado_en  timestamptz default now()
);

create table report (
  id          uuid primary key default gen_random_uuid(),
  autor       uuid not null default auth.uid() references auth.users(id) on delete cascade,
  tipo        text not null check (tipo in ('inundacion', 'huayco', 'lluvia_intensa', 'via_bloqueada',
                                            'atasco', 'bache', 'accidente', 'otro')),
  subtipo     text check (case when tipo = 'atasco'
                               then coalesce(subtipo in ('leve', 'moderado', 'detenido'), false)
                               else subtipo is null end),
  descripcion text check (char_length(descripcion) <= 500),
  foto_url    text                             -- solo la URL pública del bucket "reportes" de este
              -- proyecto (<ref>/storage/v1/object/public/reportes/<uuid autor>/<archivo>.jpg|jpeg|png|webp);
              -- la carpeta y la existencia del archivo las valida el trigger report_foto_validar
              check (foto_url ~ '^https://clrnommkjyksnyrtnisf\.supabase\.co/storage/v1/object/public/reportes/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/[A-Za-z0-9_-]{1,80}\.(jpg|jpeg|png|webp)$'),
  geom        geometry(Point, 4326) not null     -- GPS del usuario; solo dentro del Perú
              check (st_x(geom) between -81.5 and -68.5 and st_y(geom) between -18.5 and 0.1),
  likes       int  not null default 0,
  dislikes    int  not null default 0,
  confianza   double precision not null default 0.5 check (confianza between 0 and 1),
  estado      text not null default 'sin_confirmar'
              check (estado in ('sin_confirmar', 'confirmado', 'descartado')),
  expira_en   timestamptz not null default now() + interval '12 hours',
  creado_en   timestamptz not null default now(),
  lat         double precision generated always as (st_y(geom)) stored,
  lon         double precision generated always as (st_x(geom)) stored
);
create index report_geom_idx   on report using gist (geom);
create index report_autor_idx  on report (autor, creado_en);
create index report_expira_idx on report (expira_en);

create table voto (
  id        uuid primary key default gen_random_uuid(),
  report_id uuid not null references report(id) on delete cascade,
  autor     uuid not null default auth.uid() references auth.users(id) on delete cascade,
  valor     smallint not null check (valor in (-1, 1)),   -- 1 = like, -1 = dislike
  creado_en timestamptz not null default now(),
  unique (report_id, autor)
);
create index voto_autor_idx on voto (autor);

create table comentario (
  id        uuid primary key default gen_random_uuid(),
  report_id uuid not null references report(id) on delete cascade,
  autor     uuid not null default auth.uid() references auth.users(id) on delete cascade,
  texto     text not null check (char_length(texto) between 1 and 500),
  creado_en timestamptz not null default now()
);
create index comentario_report_idx on comentario (report_id, creado_en);
create index comentario_autor_idx  on comentario (autor);

create table message (                  -- chat efímero por zona
  id        uuid primary key default gen_random_uuid(),
  autor     uuid not null default auth.uid() references auth.users(id) on delete cascade,
  zona      text,
  contenido text not null check (char_length(contenido) between 1 and 500),
  geom      geometry(Point, 4326),
  expira_en timestamptz not null default now() + interval '2 hours',
  creado_en timestamptz not null default now()
);
create index message_zona_idx  on message (zona, expira_en);
create index message_autor_idx on message (autor, creado_en);

-- Preferencias del mapa por usuario (capas encendidas y opciones elegidas). Sin sesión la web las
-- guarda solo en el navegador (localStorage "simpac.mapa", frontend/src/lib/preferencias.js); con
-- sesión (páginas /cuenta, /cuenta/entrar y /cuenta/registro con Supabase Auth, 14-10-2026), también aquí.
create table preferencia_mapa (
  usuario        uuid primary key default auth.uid() references auth.users(id) on delete cascade,
  version        smallint    not null default 1 check (version between 1 and 100),
  datos          jsonb       not null check (jsonb_typeof(datos) = 'object' and pg_column_size(datos) <= 4096),
  actualizado_en timestamptz not null default now()   -- la pone el trigger preferencia_tocar
);
comment on table preferencia_mapa is
  'Capas y opciones del mapa de cada usuario (lib/preferencias.js, esquema v1). Solo las ve y cambia su dueño.';

-- Triggers (funciones en el esquema privado, que el Data API no expone):
--   voto_validar      before insert on voto: no se vota el propio reporte.
--   voto_aplicar      after insert/update/delete on voto: actualiza likes, dislikes,
--                     confianza = (likes+1)/(likes+dislikes+2), estado (saldo ±3) y la
--                     reputación del autor; impide mover un voto a otro reporte.
--   report_limite     before insert on report: máximo 5 reportes por hora y autor.
--   report_foto_validar before insert/update of foto_url on report: la carpeta de la URL debe
--                     ser el autor del reporte y el archivo debe existir en storage.objects
--                     (bucket reportes); con el CHECK de foto_url, nadie guarda un enlace o una
--                     imagen de otro dominio (security definer para leer storage.objects).
--   comentario_limite before insert on comentario: máximo 20 por hora y autor.
--   message_limite    before insert on message: máximo 30 mensajes por hora y autor.
--                     (los tres límites usan la misma función privado.limite_por_hora(N) y toman
--                     un lock por autor: no se evaden en paralelo)
--   crear_perfil      after insert on auth.users: crea el perfil (nombre de options.data).
--   preferencia_tocar before insert/update on preferencia_mapa: actualizado_en = now() (la hora
--                     la pone la BD, no el reloj del celular).
--   srs_solo_lectura  on spatial_ref_sys (y srs_no_truncate, before truncate): rechaza escrituras
--                     de anon/authenticated en la tabla de PostGIS, que Supabase deja con permisos.
-- Función pública: mis_reportes() (rpc, solo con sesión) devuelve los reportes propios,
-- vigentes y vencidos: es la única forma de verlos, porque autor no es legible.
-- Definición completa en supabase/migrations/ (comunidad_uuid_y_permisos,
-- permisos_api_endurecidos, comunidad_privacidad_y_limites, preferencia_mapa y
-- report_foto_solo_bucket).

-- ===========================================================================
-- C) SEGURIDAD: RLS en todas las tablas y permisos POR COLUMNA.
--    anon = visitante sin sesión; authenticated = con sesión.
--    A anon/authenticated no se les da TRUNCATE, TRIGGER, REFERENCES ni MAINTAIN.
-- ===========================================================================

alter table estacion       enable row level security;
alter table lectura_lluvia enable row level security;
alter table lectura_caudal enable row level security;
alter table indice         enable row level security;
alter table alerta         enable row level security;
alter table mapa           enable row level security;
alter table comunicado_enfen enable row level security;
alter table latido         enable row level security;
alter table icen_serie     enable row level security;
alter table aviso_senamhi  enable row level security;
alter table lluvia_senamhi enable row level security;
alter table pronostico_localidad enable row level security;
alter table nowcast_producto enable row level security;
alter table nowcast_mancha enable row level security;
alter table rio_vigilado   enable row level security;
alter table rio_zona       enable row level security;
alter table rio_incidente  enable row level security;
alter table aviso_hidrologico enable row level security;
alter table perfil         enable row level security;
alter table report         enable row level security;
alter table voto           enable row level security;
alter table comentario     enable row level security;
alter table message        enable row level security;
alter table preferencia_mapa enable row level security;

-- Datos oficiales: solo lectura para todos.
grant select on estacion, lectura_lluvia, lectura_caudal, caudal_actual, indice, alerta,
  alerta_actual, mapa, comunicado_enfen, latido, icen_serie, aviso_senamhi, aviso_vigente,
  lluvia_senamhi, lluvia_senamhi_actual, pronostico_localidad, pronostico_vigente,
  nowcast_producto, nowcast_mancha, nowcast_estado, nowcast_vigente,
  rio_vigilado, rio_zona, rio_incidente, aviso_hidrologico,
  rio_vigilado_mapa, rio_zona_mapa, aviso_hidrologico_vigente, rio_senal to anon, authenticated;
create policy "lectura publica estacion" on estacion       for select using (true);
create policy "lectura publica lluvia"   on lectura_lluvia for select using (true);
create policy "lectura publica caudal"   on lectura_caudal for select using (true);
create policy "lectura publica indice"   on indice         for select using (true);
create policy "lectura publica alerta"   on alerta         for select using (true);
create policy "lectura publica mapa"     on mapa           for select using (true);
create policy "lectura publica comunicado" on comunicado_enfen for select using (true);
create policy "lectura publica latido"   on latido         for select using (true);
create policy "lectura publica icen_serie" on icen_serie   for select using (true);
create policy "lectura publica aviso"    on aviso_senamhi  for select using (true);
create policy "lectura publica lluvia senamhi" on lluvia_senamhi for select using (true);
create policy "lectura publica pronostico" on pronostico_localidad for select using (true);
create policy "lectura publica nowcast producto" on nowcast_producto for select using (true);
create policy "lectura publica nowcast mancha" on nowcast_mancha for select using (true);
create policy "lectura publica rio vigilado"      on rio_vigilado      for select using (true);
create policy "lectura publica rio zona"          on rio_zona          for select using (true);
create policy "lectura publica rio incidente"     on rio_incidente     for select using (true);
create policy "lectura publica aviso hidrologico" on aviso_hidrologico for select using (true);

-- Comunidad: lo que no aparece aquí, el cliente no lo puede leer ni escribir.
-- autor no se lee (con autor + GPS + hora se arma el historial de ubicación de alguien),
-- ni la posición de los mensajes. Por eso el cliente pide columnas explícitas, nunca '*'.
grant select (id, tipo, subtipo, descripcion, foto_url, geom, lat, lon, likes, dislikes,
              confianza, estado, expira_en, creado_en) on report to anon, authenticated;
grant select (id, report_id, texto, creado_en)                    on comentario to anon, authenticated;
grant select (id, autor, zona, contenido, expira_en, creado_en)   on message to authenticated;
grant select on voto, perfil to authenticated;
grant insert (autor, tipo, subtipo, descripcion, foto_url, geom) on report to authenticated;
grant update (descripcion, foto_url)        on report     to authenticated;
grant insert (report_id, autor, valor)      on voto       to authenticated;
grant update (report_id, autor, valor)      on voto       to authenticated;  -- upsert de supabase-js
grant delete                                on voto       to authenticated;
grant insert (report_id, autor, texto)      on comentario to authenticated;
grant insert (autor, zona, contenido, geom) on message    to authenticated;
grant update (nombre, zona)                 on perfil     to authenticated;
-- preferencia_mapa: nada para anon; actualizado_en no se escribe (la pone el trigger)
grant select                           on preferencia_mapa to authenticated;
grant insert (usuario, version, datos) on preferencia_mapa to authenticated;
grant update (usuario, version, datos) on preferencia_mapa to authenticated;  -- upsert de supabase-js
grant delete                           on preferencia_mapa to authenticated;

-- report: todos leen los vigentes; crea el autor; edita el autor mientras no tenga votos
create policy "report lectura vigente" on report for select to anon, authenticated
  using (expira_en > now());
create policy "report crea autor" on report for insert to authenticated
  with check (autor = (select auth.uid()));
create policy "report edita autor" on report for update to authenticated
  using (autor = (select auth.uid()) and likes + dislikes = 0)
  with check (autor = (select auth.uid()));

-- voto: cada quien ve y cambia el suyo, y solo mientras el reporte esté vigente
-- (el propio reporte lo bloquea el trigger voto_validar)
create policy "voto lectura" on voto for select to authenticated
  using (autor = (select auth.uid()));
create policy "voto crea autor" on voto for insert to authenticated
  with check (autor = (select auth.uid())
              and exists (select 1 from report r where r.id = voto.report_id and r.expira_en > now()));
create policy "voto edita autor" on voto for update to authenticated
  using (autor = (select auth.uid()))
  with check (autor = (select auth.uid())
              and exists (select 1 from report r where r.id = voto.report_id and r.expira_en > now()));
create policy "voto borra autor" on voto for delete to authenticated
  using (autor = (select auth.uid())
         and exists (select 1 from report r where r.id = voto.report_id and r.expira_en > now()));

-- comentario: todos leen; crea el autor, solo en un reporte vigente
create policy "coment lectura" on comentario for select to anon, authenticated using (true);
create policy "coment crea autor" on comentario for insert to authenticated
  with check (autor = (select auth.uid())
              and exists (select 1 from report r where r.id = comentario.report_id and r.expira_en > now()));

-- message: con sesión se leen los vigentes; crea el autor
create policy "msg lectura vigente" on message for select to authenticated using (expira_en > now());
create policy "msg crea autor" on message for insert to authenticated
  with check (autor = (select auth.uid()));

-- perfil: cada quien ve y edita el suyo
create policy "perfil propio select" on perfil for select to authenticated
  using (id = (select auth.uid()));
create policy "perfil propio update" on perfil for update to authenticated
  using (id = (select auth.uid())) with check (id = (select auth.uid()));

-- preferencia_mapa: cada quien lee, crea, edita y borra solo la suya
create policy "preferencia lee dueno"   on preferencia_mapa for select to authenticated
  using (usuario = (select auth.uid()));
create policy "preferencia crea dueno"  on preferencia_mapa for insert to authenticated
  with check (usuario = (select auth.uid()));
create policy "preferencia edita dueno" on preferencia_mapa for update to authenticated
  using (usuario = (select auth.uid())) with check (usuario = (select auth.uid()));
create policy "preferencia borra dueno" on preferencia_mapa for delete to authenticated
  using (usuario = (select auth.uid()));

-- ===========================================================================
-- D) STORAGE Y REALTIME DE LA COMUNIDAD (migración comunidad_fotos_y_chat_realtime)
-- ===========================================================================

-- Foto opcional de un reporte: bucket público "reportes" (3 MB; image/jpeg, png, webp). Sube
-- solo quien tiene sesión y dentro de la carpeta de su uid (<uid>/<archivo>); se lee en
-- público (la URL va en report.foto_url, que solo admite esa URL pública: CHECK report_foto_url_check
-- y trigger report_foto_validar, migración report_foto_solo_bucket); nadie edita ni borra desde el cliente.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('reportes', 'reportes', true, 3145728, array['image/jpeg', 'image/png', 'image/webp']);
create policy "reportes foto sube autor" on storage.objects for insert to authenticated
  with check (bucket_id = 'reportes' and (select auth.uid())::text = (storage.foldername(name))[1]);
create policy "reportes foto lectura publica" on storage.objects for select to anon, authenticated
  using (bucket_id = 'reportes');

-- Chat por zona en tiempo real: message entra en la publicación (postgres_changes respeta la
-- RLS: solo con sesión y solo los mensajes vigentes). El cliente sondea además cada 10 s.
alter publication supabase_realtime add table public.message;

-- ===========================================================================
-- E) RÍOS DEL PAÍS: trazo (cauce) de los ríos con estación de caudal de ANA
--    (caudal_actual) o aviso hidrológico de SENAMHI. Migración rio_cauce.
--    Carga ÚNICA con backend/mapas/cargar_cauces.py desde ANA - GeoSNIRH (dos
--    capas: 'ana_rj056' red hidrográfica R.J. 056-2018-ANA, línea central por
--    tramo; 'ana_ign' Carta Nacional 1:100 000 del IGN). Una fila por río
--    (el Huallaga son 8 estaciones y una fila). El Mashcón sigue en rio_vigilado
--    (OSM curado a mano) y no se duplica aquí. El trazo es la línea de
--    referencia de la capa, no la orilla de hoy ni una zona inundable; un río
--    sin trazo no tiene fila (nunca se dibuja una línea estimada como oficial).
--    GeoSNIRH no publica licencia: información pública del Estado, con la
--    fuente citada en cada fila (fuente, licencia, atribucion).
-- ===========================================================================

create table rio_cauce (
  rio_ana            text primary key check (rio_ana ~ '^[a-z0-9_]+$'),  -- 'jequetepeque', 'chancay_lambayeque'
  rio                text not null,            -- caudal_actual.rio literal; si solo tiene aviso SENAMHI, el del título
  nombre             text not null,            -- para mostrar: 'Río Jequetepeque' (de la capa, o alias 'mostrar')
  departamento       text not null,            -- de sus estaciones; varios separados por ', '
  estaciones         text[] not null default '{}',   -- caudal_actual.estacion
  estaciones_senamhi text[] not null default '{}',   -- aviso_hidrologico.ce
  capa               text not null check (capa in ('ana_rj056', 'ana_ign', 'osm')),
  nombre_capa        text not null,            -- nombre literal en la capa ('Río Chancay')
  codigos            text[] not null,          -- CODIGO_CA (Pfafstetter) o IDE_CUERPO_AGUA de los tramos
  tramos             int not null,
  km                 numeric not null,         -- largo del trazo guardado
  km_declarado       numeric,                  -- LONG_KM / NUM_LONGITUD de la capa
  dist_estacion_m    numeric,                  -- la estación más cercana al trazo
  distancias         jsonb not null default '[]'::jsonb check (jsonb_typeof(distancias) = 'array'),
                                               -- [{estacion, origen: 'ana'|'senamhi', codigo, m}]
  alias              text,                     -- nombre buscado si no es el de ANA (backend/data/rios/cauces_alias.json)
  nota               text,                     -- avisos de la carga ('estación Jesús Túnel a 866 m del trazo')
  geom               geometry(MultiLineString, 4326) not null,  -- ~6 m (maxAllowableOffset del servidor)
  geom_lejos         geometry(MultiLineString, 4326) not null,  -- ~50 m (st_simplifypreservetopology 0.00045)
  fuente             text not null,
  fuente_url         text not null check (fuente_url ~ '^https://'),
  licencia           text not null,
  atribucion         text not null,
  fecha_fuente       text,                     -- '2018-01-30' (RJ056) | '2026-04' (IGN)
  url_consulta       text check (url_consulta ~ '^https://'),   -- la consulta que trajo el río
  bytes              int,
  ts_carga           timestamptz not null default now(),
  ancho_min_m        smallint check (ancho_min_m between 60 and 1000)   -- ancho mínimo de la franja (sección H); nulo: el de su largo
);
create index rio_cauce_geom_idx on rio_cauce using gist (geom);
create index rio_cauce_geom_lejos_idx on rio_cauce using gist (geom_lejos);
comment on table rio_cauce is
  'Trazo de los ríos con estación de caudal de ANA o aviso hidrológico de SENAMHI (ANA - GeoSNIRH: RJ056 o Carta Nacional IGN). Carga única: backend/mapas/cargar_cauces.py. Línea de referencia, no la orilla de hoy ni una zona inundable.';

-- GeoJSON (5 decimales) en dos niveles: cauce_lejos (~50 m) para todo el país de una vez; cauce (~6 m)
-- por río (.eq('rio_ana', ...)) al acercarse. vigilado = ya está en rio_vigilado (el Mapa lo salta).
create view rio_cauce_mapa with (security_invoker = true) as
select c.rio_ana, c.rio, c.nombre, c.departamento, c.estaciones, c.estaciones_senamhi, c.capa, c.nombre_capa,
       c.km, c.dist_estacion_m, c.nota, c.fuente, c.fuente_url, c.licencia, c.atribucion, c.fecha_fuente, c.ts_carga,
       exists (select 1 from rio_vigilado v where v.rio_ana = c.rio or v.estacion_ana = any (c.estaciones)) as vigilado,
       st_asgeojson(c.geom_lejos, 5)::json as cauce_lejos,
       st_asgeojson(c.geom, 5)::json as cauce
from rio_cauce c;

-- Señales de hoy por río (como rio_senal): últimas lecturas de sus estaciones de ANA y avisos
-- hidrológicos vigentes de sus estaciones SENAMHI. El nivel lo decide el frontend (lib/zonaRio.js).
create view rio_cauce_senal with (security_invoker = true) as
select c.rio_ana,
  (select coalesce(json_agg(json_build_object(
            'estacion', a.estacion, 'departamento', a.departamento, 'valor', a.valor, 'unidad', a.unidad,
            'umbral_alerta', a.umbral_alerta, 'umbral_emergencia', a.umbral_emergencia, 'estado', a.estado,
            'tendencia', a.tendencia, 'fecha', a.fecha, 'hora', a.hora, 'ts_captura', a.ts_captura)
          order by a.estacion), '[]'::json)
     from caudal_actual a
    where a.rio = c.rio and a.estacion = any (c.estaciones)) as lecturas,
  (select coalesce(json_agg(json_build_object(
            'ca', h.ca, 'ce', h.ce, 'numero', h.numero, 'titulo', h.titulo, 'nivel', h.nivel, 'sentido', h.sentido,
            'inicio', coalesce(h.inicio, h.inicio_dia::timestamp at time zone 'America/Lima'),
            'fin', h.fin, 'fin_dia', h.fin_dia, 'valor', h.valor, 'unidad', h.unidad, 'umbral_rojo', h.umbral_rojo,
            'url', h.url, 'visto_en', h.visto_en)
          order by h.nivel desc nulls last, h.inicio_dia desc), '[]'::json)
     from aviso_hidrologico_vigente h
    where h.ce = any (c.estaciones_senamhi)) as avisos_hidro
from rio_cauce c;

-- Seguridad (misma regla que los datos oficiales de la sección C): lectura pública, escribe solo el cargador.
alter table rio_cauce enable row level security;
revoke all on rio_cauce, rio_cauce_mapa, rio_cauce_senal from anon, authenticated;
grant select on rio_cauce, rio_cauce_mapa, rio_cauce_senal to anon, authenticated;
create policy "lectura publica rio cauce" on rio_cauce for select using (true);

-- ===========================================================================
-- F) TITULAR INTERPRETADO por departamento (HU-16; migración titular_zona).
--    Una frase en lenguaje claro, de 240 caracteres como mucho, por cada uno de
--    los 24 departamentos y el Callao, que resume lo que dicen HOY las fuentes
--    oficiales (alerta_actual, caudal_actual, lluvia_senamhi_actual,
--    aviso_vigente, rio_senal, comunicado_enfen). La escribe la tarea 'titular'
--    del worker (backend/ingesta/titular.py) cada 30 min. Con clave de API
--    (SIMPAC_LLM_KEY) la redacta un modelo de lenguaje a partir de cifras y
--    niveles YA calculados en Python (temperature 0; el modelo no decide el
--    nivel ni calcula nada; su texto se valida: sin URL, sin emojis, cada
--    número tiene que estar en los insumos, nunca afirma un peligro que las
--    fuentes no indiquen ni "normal" sin datos) y solo cuando cambian los
--    insumos del departamento (huella en insumos). Sin clave, o si el modelo
--    falla o su texto no pasa, lo arman reglas fijas (origen 'reglas'). Si la
--    API falla y nada cambió, el titular anterior se queda (nunca se borra).
--    El nivel es el semáforo del frontend (lib/nivel.js): 'sin_dato' cuando
--    SIFEC no tiene nada que revisar en el departamento; la lluvia medida y
--    un río muy bajo (vaciante) nunca pasan de 'aviso'.
-- ===========================================================================
create table titular_zona (
  departamento text primary key,                 -- canónico (backend/ingesta/departamentos.py), incluye 'Callao'
  titular      text not null check (char_length(titular) <= 240),
  titular_corto text check (char_length(titular_corto) <= 110),
                                                 -- la frase principal (qué hay vigente y de quién), siempre por
                                                 -- reglas, para las dos líneas de la tarjeta "Tu zona ahora"
                                                 -- (migración titular_zona_titular_corto); null hasta la primera
                                                 -- corrida de la tarea tras esa migración
  detalle      text,                             -- el resumen largo: qué hay, cuántas, el río vigilado,
                                                 -- la lluvia medida y las fuentes con su hora
  nivel        text not null check (nivel in ('normal', 'aviso', 'alerta', 'emergencia', 'sin_dato')),
  generado_en  timestamptz not null default now(),   -- cuándo se escribió ESTE titular
  revisado_en  timestamptz not null default now(),   -- última corrida que confirmó que sus insumos siguen iguales
  modelo       text,                             -- id del modelo (origen 'llm'); null con reglas
  origen       text not null check (origen in ('llm', 'reglas')),
  insumos      jsonb not null default '{}'::jsonb check (jsonb_typeof(insumos) = 'object')
                                                 -- las cifras y niveles que recibió el redactor, con la
                                                 -- hora de cada fuente (horas), la huella (hash) que
                                                 -- decide si hay que volver a redactar y, si el texto
                                                 -- del modelo se descartó, el motivo (llm_descartado)
);
comment on table titular_zona is
  'Titular en lenguaje claro por departamento, generado por el worker (tarea titular) a partir de los datos oficiales; '
  'origen llm = lo redactó un modelo de lenguaje con las cifras fijadas y validado; reglas = respaldo determinista. '
  'titular_corto (<= 110) es la frase principal por reglas para la tarjeta de inicio.';
comment on column titular_zona.titular_corto is
  'Frase principal del titular en 110 caracteres como mucho, siempre por reglas (titular.py titular_corto), para la '
  'tarjeta "Tu zona ahora"; null hasta la primera corrida de la tarea tras esta migración.';
-- Lectura pública (es un resumen de datos públicos); escribe solo el worker (rol postgres).
alter table titular_zona enable row level security;
revoke all on titular_zona from anon, authenticated;
grant select on titular_zona to anon, authenticated;
create policy "lectura publica titular" on titular_zona for select using (true);

-- ===========================================================================
-- G) AVISADOR PUSH (HU-20; migración push_estado, 20261020164538).
--    Memoria de la tarea 'push' del worker (backend/ingesta/push.py, cada
--    5 min): el último nivel que notificó por Firebase Cloud Messaging para
--    cada departamento, para no repetir nunca el mismo mensaje. La tarea lee
--    titular_zona y manda a los temas 'pais' y 'zona_<slug>' (zona_cajamarca,
--    zona_la_libertad, zona_madre_de_dios, zona_callao) SOLO cuando el nivel
--    sube a alerta o emergencia (o pasa de alerta a emergencia) y "vuelve la
--    calma" cuando baja de alerta/emergencia a normal o aviso. Nunca por un
--    aviso amarillo ni por lluvia medida (esos nunca llegan a 'alerta' en
--    titular_zona). Un nivel 'sin_dato' (fuente caída) no toca la fila: no es
--    calma. Sin FIREBASE_CREDENCIALES la tarea no escribe aquí (solo deja su
--    latido con el aviso), así al activarlas las alertas vigentes se avisan
--    una vez. No es un dato público: RLS activo, sin políticas ni grants
--    (la lee y escribe solo el worker, rol postgres).
-- ===========================================================================
create table push_estado (
  zona           text primary key,              -- departamento canónico (backend/ingesta/departamentos.py), incluye 'Callao'
  nivel          text not null check (nivel in ('normal', 'aviso', 'alerta', 'emergencia', 'sin_dato')),
                                                 -- último nivel conocido por el avisador; los cambios por
                                                 -- debajo de alerta se anotan sin enviar (línea base)
  titular        text,                           -- cuerpo del último mensaje enviado (titular_corto de ese momento)
  enviado_en     timestamptz,                    -- cuándo se envió el último mensaje a la zona (null: nunca)
  mensaje_id     text,                           -- nombre que devuelve FCM: projects/<proyecto>/messages/<id>
  actualizado_en timestamptz not null default now(),  -- última corrida que tocó la fila (con o sin envío)
  prevision       text,                          -- última previsión enviada (un día futuro de un aviso): no se repite
  prevision_en    timestamptz,                   -- cuándo se envió
  pendiente       text constraint push_estado_pendiente_check   -- nivel visto y todavía sin confirmar
    check (pendiente is null or pendiente in ('normal', 'aviso', 'alerta', 'emergencia', 'sin_dato')),
  pendiente_desde timestamptz                    -- desde cuándo se ve ese nivel
);
comment on table push_estado is
  'Memoria del avisador push (tarea push del worker): último nivel notificado por departamento y el último mensaje '
  'enviado por FCM, para no repetir mensajes. Solo la escribe y lee el worker; no es un dato público.';
alter table push_estado enable row level security;
revoke all on push_estado from anon, authenticated;

-- ===========================================================================
-- H) FRANJA DE ATENCIÓN de los ríos del país (migración rio_cauce_mapa_franja,
--    20261020164715). La vista rio_cauce_mapa gana dos columnas al final (las
--    demás no cambian): ancho_m (60 si km < 50, 120 si km < 200, 250 si km >= 200)
--    y franja (GeoJSON del ST_Buffer de geom_lejos en geografía con ese ancho,
--    simplificado a ~6 m, 5 decimales). Es una franja de atención REFERENCIAL
--    junto al cauce: no sale del relieve ni de un estudio y no es un mapa de
--    inundación; el frontend (map/layers/zonasRio.js) la pide por río
--    (.eq('rio_ana', ...)) solo cuando el río está en alerta o emergencia y la
--    dibuja punteada con relleno muy suave. Se calcula al vuelo: PostgREST solo
--    evalúa las columnas que se piden (4 ríos, Marañón incluido, ~140 ms).
--    Ancho mínimo (migración rio_cauce_ancho_min, 20261222130000): la columna
--    rio_cauce.ancho_min_m (sección E; nula salvo que backend/data/rios/
--    cauces_alias.json la pida con su motivo) sube ancho_m cuando el largo se
--    queda corto: san_alejandro 250 m (llanura amazónica; el pueblo de San
--    Alejandro a 205 m) y tulumayo 120 m (la Carta Nacional lo dibuja con sus dos
--    orillas, a unos 63 m una de otra). Las columnas de la vista no cambian.
-- ===========================================================================
comment on column rio_cauce.ancho_min_m is
  'Ancho mínimo de la franja de atención, en metros a cada lado del trazo; nulo: el que le toca por su largo. Lo pone backend/mapas/cargar_cauces.py desde backend/data/rios/cauces_alias.json (ancho_min_m, con su motivo en ancho_por_que); rio_cauce_mapa.ancho_m usa el mayor de los dos';
create or replace view rio_cauce_mapa with (security_invoker = true) as
select c.rio_ana, c.rio, c.nombre, c.departamento, c.estaciones, c.estaciones_senamhi, c.capa, c.nombre_capa,
       c.km, c.dist_estacion_m, c.nota, c.fuente, c.fuente_url, c.licencia, c.atribucion, c.fecha_fuente, c.ts_carga,
       exists (select 1 from rio_vigilado v where v.rio_ana = c.rio or v.estacion_ana = any (c.estaciones)) as vigilado,
       st_asgeojson(c.geom_lejos, 5)::json as cauce_lejos,
       st_asgeojson(c.geom, 5)::json as cauce,
       a.ancho_m,
       st_asgeojson(st_simplifypreservetopology(st_buffer(c.geom_lejos::geography, a.ancho_m)::geometry, 0.00005), 5)::json as franja
from rio_cauce c
cross join lateral (select greatest(case when c.km < 50 then 60 when c.km < 200 then 120 else 250 end,
                                    coalesce(c.ancho_min_m, 0))::int as ancho_m) a;
revoke all on rio_cauce_mapa from anon, authenticated;
grant select on rio_cauce_mapa to anon, authenticated;
comment on view rio_cauce_mapa is
  'Trazo de los ríos del país en GeoJSON (cauce_lejos ~50 m, cauce ~6 m) y la franja de atención referencial '
  '(franja: banda de ancho_m a cada lado del trazo: 60 m si km < 50, 120 m si km < 200, 250 m si km >= 200, '
  'o rio_cauce.ancho_min_m si es mayor). '
  'La franja no es un mapa de inundación ni sale del relieve: el frontend la muestra solo con el río en alerta o emergencia.';

-- ===========================================================================
-- I) ZONAS QUE PODRÍAN INUNDARSE junto a los ríos del país, ESTIMADAS con el
--    relieve (migración rio_cauce_zona). Como la zona "estimada" del Mashcón
--    (rio_zona): altura sobre el drenaje más cercano (HAND) sobre el Copernicus
--    DEM GLO-30 con el trazo de ANA grabado, relleno de depresiones y D8, en
--    un tramo de hasta 60 km alrededor de la estación o la ciudad principal
--    (backend/mapas/zonas_relieve.py). Dos umbrales por río: 'bajo_2m' (~2 m
--    sobre el cauce; la web le da el relleno más intenso) y 'bajo_3m' (~3 m; más
--    tenue); las dos con línea punteada.
--    Honestidad del dato: es una estimación, no un mapa oficial; no considera
--    muros, puentes ni drenajes; el error vertical del modelo (2-3 m) es del
--    orden de los umbrales, por eso el usuario nunca ve metros. Carga ÚNICA con
--    backend/mapas/cargar_cauces_zonas.py (upsert por clave; nada se borra sin
--    --podar). Los ríos de selva baja muy plana no se calculan.
-- ===========================================================================
create table rio_cauce_zona (
  clave        text primary key check (clave ~ '^[a-z0-9_]+:relieve:[0-9]+$'),  -- 'rimac:relieve:2'
  rio_ana      text not null check (rio_ana ~ '^[a-z0-9_]+$'),   -- = rio_cauce.rio_ana (sin FK: cargadores independientes)
  subtipo      text not null check (subtipo in ('bajo_2m', 'bajo_3m')),
  geom         geometry(MultiPolygon, 4326) not null,            -- 5 decimales, ya simplificada por el pipeline
  area_km2     numeric not null check (area_km2 > 0),
  metodo       text not null,                                    -- 'HAND sobre Copernicus GLO-30, umbral ~2 m / ~3 m, tramo de N km alrededor de X'
  fuente       text not null,
  licencia     text not null,
  atribucion   text not null,                                    -- aviso Copernicus (DLR, Airbus, UE y ESA) + ANA
  fecha_fuente date not null,                                    -- cuándo se bajaron las teselas
  nota         text not null,                                    -- la advertencia de estimación que ve el usuario
  cargado_en   timestamptz not null default now(),
  unique (rio_ana, subtipo)
);
create index rio_cauce_zona_geom_idx on rio_cauce_zona using gist (geom);
create index rio_cauce_zona_rio_idx on rio_cauce_zona (rio_ana);
comment on table rio_cauce_zona is
  'Zonas que podrían inundarse junto a los ríos del país, estimadas con el relieve (HAND sobre Copernicus GLO-30 con el trazo de ANA; backend/mapas/zonas_relieve.py). Carga única: backend/mapas/cargar_cauces_zonas.py. Estimación, no mapa oficial: nunca se muestra en metros.';

-- Para el frontend: GeoJSON con 5 decimales de la geometría simplificada a ~6 m (0.00006 grados).
-- Si la vista no existe o está vacía, la web no dibuja nada.
create view rio_cauce_zona_mapa with (security_invoker = true) as
select z.clave, z.rio_ana, z.subtipo, z.area_km2, z.metodo, z.fuente, z.licencia, z.atribucion, z.nota,
       st_asgeojson(st_simplifypreservetopology(z.geom, 0.00006), 5)::json as geojson
from rio_cauce_zona z;

-- Seguridad (misma regla que la sección E): lectura pública, escribe solo el cargador.
alter table rio_cauce_zona enable row level security;
revoke all on rio_cauce_zona, rio_cauce_zona_mapa from anon, authenticated;
grant select on rio_cauce_zona, rio_cauce_zona_mapa to anon, authenticated;
create policy "lectura publica rio cauce zona" on rio_cauce_zona for select using (true);

-- ===========================================================================
-- J) RED HIDROMÉTRICA DE SENAMHI (migración hidrometria_senamhi,
--    20261218200000). Respaldo de los caudales de ANA: desde el 02-12-2026
--    snirh.ana.gob.pe no le responde al worker en Railway y caudal_actual quedó
--    vacía. La llena la tarea 'hidrometria' (backend/ingesta/hidrometria.py, cada
--    hora) con la API del Observatorio de SENAMHI (lista de monitoreo, reporte
--    diario y detalle de estación; backend/connectors/senamhi_hidrometria.py).
--    Catálogo (una fila por estación; lo que una corrida no trae no se borra) y
--    lecturas por (codigo, fecha_hora = lastDate): nivel de alerta siempre y el
--    valor cuando el reporte de ese día lo trae y se puede fechar (un null nunca
--    pisa un valor). Se purgan las lecturas de más de 30 días. Lectura pública,
--    escribe solo el worker (rol postgres). Fuente: SENAMHI, con su leyenda literal.
-- ===========================================================================
create table hidro_senamhi_estacion (
  codigo         text primary key check (codigo ~ '^[0-9A-Z]{4,12}$'),   -- '105136', '47E01126'
  nombre         text not null,
  rio            text,                          -- al estilo de lectura_caudal.rio: 'Chancay Lambayeque'
  rio_crudo      text,                          -- waterBody literal: 'RÍO CHANCAY LAMBAYEQUE'
  cuenca         text,                          -- basin literal (solo las del reporte diario)
  departamento   text,                          -- canónico: del reporte diario o de la tabla estacion
  zona           text,                          -- Dirección Zonal ('01' a '13')
  sector         text,                          -- 'NORTE' | 'CENTRO' | 'SUR'
  variable       text check (variable in ('LEVEL', 'FLOW', 'BOTH')),
  lat            double precision check (lat between -18.5 and 0.1),
  lon            double precision check (lon between -81.5 and -68.5),
  detalle_en     timestamptz,                   -- cuándo se pidió su detalle (el río de las que no están en el reporte)
  actualizado_en timestamptz not null default now(),
  check ((lat is null) = (lon is null))
);

create table hidro_senamhi_lectura (
  codigo       text not null references hidro_senamhi_estacion(codigo) on delete cascade,
  fecha_hora   timestamptz not null,            -- lastDate (hora de Perú)
  valor        double precision,                -- null: sin valor fechable (solo nivel de alerta)
  unidad       text check (unidad in ('m3/s', 'm', 'm.s.n.m')),
  umbral_rojo  double precision,                -- en la unidad del valor
  tendencia    text check (tendencia in ('ascenso', 'ligero_ascenso', 'estable', 'ligero_descenso', 'descenso')),
  anomalia_pct double precision,                -- % frente a la normal histórica (solo caudales)
  nivel_alerta text check (nivel_alerta in ('normal', 'amarillo', 'naranja', 'rojo')),
  ts_captura   timestamptz not null default now(),
  primary key (codigo, fecha_hora),
  check (valor is null or unidad is not null),
  check (unidad is distinct from 'm3/s' or valor is null or valor >= 0)
);
create index hidro_senamhi_lectura_fecha_idx on hidro_senamhi_lectura (fecha_hora);

-- Por estación con lecturas de las últimas 48 h (las convencionales se leen una vez al día y a veces
-- la lectura del día no llega): el nivel de alerta de su última lectura y el valor más nuevo de hasta
-- 6 h antes (una corrida con el reporte caído deja la lectura nueva solo con el nivel); fecha_hora es
-- la hora de ese valor o, sin valor, la de la última lectura. Es lo que leen la web y la app.
create view hidro_senamhi_actual with (security_invoker = true) as
with ultima as (
  select distinct on (codigo) codigo, fecha_hora, nivel_alerta
  from hidro_senamhi_lectura
  where fecha_hora >= now() - interval '48 hours'
  order by codigo, fecha_hora desc
), con_valor as (
  select distinct on (codigo) codigo, fecha_hora, valor, unidad, umbral_rojo, tendencia, anomalia_pct
  from hidro_senamhi_lectura
  where valor is not null and fecha_hora >= now() - interval '48 hours'
  order by codigo, fecha_hora desc
)
select u.codigo, e.nombre as estacion, e.rio, e.cuenca, e.departamento, e.lat, e.lon,
       coalesce(v.fecha_hora, u.fecha_hora) as fecha_hora, v.valor, v.unidad, v.umbral_rojo, v.tendencia,
       v.anomalia_pct, u.nivel_alerta, e.variable
from ultima u
join hidro_senamhi_estacion e on e.codigo = u.codigo
left join con_valor v on v.codigo = u.codigo and v.fecha_hora >= u.fecha_hora - interval '6 hours';

-- Seguridad (misma regla que la sección A): lectura pública, escribe solo el worker.
alter table hidro_senamhi_estacion enable row level security;
alter table hidro_senamhi_lectura enable row level security;
revoke all on hidro_senamhi_estacion, hidro_senamhi_lectura, hidro_senamhi_actual from anon, authenticated;
grant select on hidro_senamhi_estacion, hidro_senamhi_lectura, hidro_senamhi_actual to anon, authenticated;
create policy "lectura publica hidro senamhi estacion" on hidro_senamhi_estacion for select using (true);
create policy "lectura publica hidro senamhi lectura" on hidro_senamhi_lectura for select using (true);

-- ===========================================================================
-- K) AVISO DE ACTIVACIÓN DE QUEBRADAS DE SENAMHI (migración aviso_quebrada,
--    20261222000000). "Aviso de corto plazo ante posible
--    activación de quebradas" (huaicos): uno por día (su número es el día del
--    año), rige de las 13:00 de Lima de su fecha a las 13:00 del día siguiente.
--    La capa WFS g_acti_quebrada:view_av_activ_qdra de IDESEP tiene solo el
--    último y cambia entre las ~11:15 y las ~13:50. La llena la tarea
--    'quebradas' (backend/ingesta/quebradas.py, cada 30 min). Por día, su
--    estado: 'con_zonas' o 'sin_zonas' (capa vacía desde las 15:00 con el
--    aviso de lluvia de 24 h de ese día ya publicado: sale antes que el de
--    quebradas); sin fila = no se pudo leer o todavía no sale, nunca calma.
--    Zonas por distrito (unidas, sin partes de menos de 1 ha salvo la mayor
--    de cada distrito, simplificadas a 0,001 grados, km2 de antes de
--    simplificar) y por nivel para el mapa (la unión antes de simplificar,
--    simplificada a 0,002 grados, armada al guardar). NO sube el semáforo
--    (alerta, titular_zona y push no la leen). No se guardan los textos de
--    SENAMHI ni el nombre de quien elaboró el aviso. Se purga a los 60 días.
--    Lectura pública, escribe solo el worker. Fuente: SENAMHI, con su leyenda.
-- ===========================================================================
create table aviso_quebrada_dia (
  fecha        date primary key,                 -- 'fecha' de la capa
  estado       text not null check (estado in ('con_zonas', 'sin_zonas')),
  poligonos    integer not null check (poligonos >= 0),   -- totalFeatures de SENAMHI
  descartados  integer not null default 0,       -- de esos, sin geometría usable (no se guardaron)
  distritos    integer not null check (distritos >= 0),   -- filas de aviso_quebrada
  nivel_max    smallint check (nivel_max between 2 and 4),
  km2          real not null check (km2 >= 0),
  inicio       timestamptz generated always as ((fecha + time '13:00') at time zone 'America/Lima') stored,
  fin          timestamptz generated always as ((fecha + 1 + time '13:00') at time zone 'America/Lima') stored,
  visto_desde  timestamptz not null,             -- primera corrida que lo vio así
  visto_hasta  timestamptz not null,             -- última corrida que lo confirmó
  check (visto_hasta >= visto_desde),
  check ((estado = 'sin_zonas') = (poligonos = 0)),
  check (descartados between 0 and poligonos),
  check (estado = 'con_zonas' or (distritos = 0 and nivel_max is null and km2 = 0))
);

create table aviso_quebrada (
  fecha         date not null,
  nivel         smallint not null check (nivel between 2 and 4),   -- 2 amarillo, 3 naranja, 4 rojo
  departamento  text not null,                   -- canónico ('Áncash')
  provincia     text not null,                   -- legible, sin tildes: 'Huarochiri'
  distrito      text not null,                   -- 'Santa Cruz de Toled' (cortado por SENAMHI)
  km2           real not null check (km2 >= 0),
  geom          geometry(MultiPolygon, 4326) not null,
  ts_captura    timestamptz not null default now(),
  primary key (fecha, nivel, departamento, provincia, distrito)
);
create index aviso_quebrada_geom_idx on aviso_quebrada using gist (geom);

create table aviso_quebrada_nivel (
  fecha      date not null,
  nivel      smallint not null check (nivel between 2 and 4),
  distritos  integer not null check (distritos > 0),
  km2        real not null check (km2 >= 0),
  geom       geometry(MultiPolygon, 4326) not null,
  ts_captura timestamptz not null default now(),
  primary key (fecha, nivel)
);

-- El aviso que rige ahora, una fila por nivel (numero = día del año). Vacía si no marcó zonas, si no
-- se pudo leer o si venció sin que salga el siguiente: para saber cuál, quebrada_en().
create view aviso_quebrada_mapa with (security_invoker = true) as
select n.fecha, extract(doy from n.fecha)::integer as numero, n.nivel,
       case n.nivel when 2 then 'amarillo' when 3 then 'naranja' when 4 then 'rojo' end as color,
       d.inicio, d.fin, n.distritos, n.km2, d.visto_hasta as leido_en,
       st_asgeojson(n.geom, 4)::json as geojson
from aviso_quebrada_nivel n
join aviso_quebrada_dia d on d.fecha = n.fecha
where d.inicio <= now() and now() < d.fin
order by n.nivel;

-- El aviso que rige ahora en un punto (lon, lat): siempre una fila con estado ('con_zonas',
-- 'sin_zonas', 'pendiente': de 13:00 a 15:30 todavía no sale, sin fila y con la tarea al día en el
-- latido; o 'sin_lectura': no se pudo leer, o la lectura tiene más de 90 min y el punto no está en
-- ninguna zona), la zona de nivel más alto a 1 km o menos (nivel, color, distancia_m con 0 adentro o a
-- 225 m o menos, por el borde simplificado; departamento, provincia, distrito; null si no hay), fecha,
-- numero, inicio, fin y leido_en. Sin punto, solo el estado.
create function public.quebrada_en(lon double precision default null, lat double precision default null)
returns table (
  estado text, nivel smallint, color text, distancia_m integer,
  departamento text, provincia text, distrito text,
  fecha date, numero integer, inicio timestamptz, fin timestamptz, leido_en timestamptz
)
language sql stable set search_path = '' as $$
  with vigente as (
    -- el de hoy desde las 13:00 de Lima; antes, el de ayer
    select ((now() at time zone 'America/Lima') - interval '13 hours')::date as fecha
  ), dia as (
    select d.estado, d.visto_hasta, d.visto_hasta >= now() - interval '90 minutes' as al_dia
    from public.aviso_quebrada_dia d
    join vigente v on d.fecha = v.fecha
  ), corrida as (
    -- la última corrida de la tarea leyó la capa sin fallas hace 90 min o menos
    select l.ts >= now() - interval '90 minutes' and l.resumen -> 'fallas' = '[]' as al_dia
    from public.latido l
    where l.servicio = 'quebradas'
  ), punto as (
    select public.st_setsrid(public.st_makepoint(lon, lat), 4326) as g
    where lon between -180 and 180 and lat between -90 and 90
  ), cerca as (
    select q.nivel, q.departamento, q.provincia, q.distrito,
           public.st_distance(q.geom::public.geography, p.g::public.geography) as m
    from public.aviso_quebrada q
    join vigente v on q.fecha = v.fecha
    cross join punto p
    -- 0,01 grados es más de 1 km en todo el Perú (1,05 km de longitud a 18° S)
    where q.geom operator(public.&&) public.st_expand(p.g, 0.01)
      and public.st_dwithin(q.geom::public.geography, p.g::public.geography, 1000)
    order by q.nivel desc, m
    limit 1
  )
  select case when c.nivel is not null then 'con_zonas'
              when d.al_dia then d.estado
              -- hasta las 15:30: la primera corrida desde las 15:00 lo da por 'sin_zonas' o falla ('atrasado')
              when d.estado is null and r.al_dia
                   and now() < (v.fecha + time '15:30') at time zone 'America/Lima' then 'pendiente'
              else 'sin_lectura' end,
         c.nivel,
         case c.nivel when 2 then 'amarillo' when 3 then 'naranja' when 4 then 'rojo' end,
         case when c.m <= 225 then 0 else round(c.m)::integer end,
         nullif(c.departamento, ''), nullif(c.provincia, ''), nullif(c.distrito, ''),
         v.fecha, extract(doy from v.fecha)::integer,
         (v.fecha + time '13:00') at time zone 'America/Lima',
         (v.fecha + 1 + time '13:00') at time zone 'America/Lima',
         d.visto_hasta
  from vigente v
  left join dia d on true
  left join corrida r on true
  left join cerca c on true
$$;

-- Seguridad (misma regla que la sección A): lectura pública, escribe solo el worker.
alter table aviso_quebrada_dia enable row level security;
alter table aviso_quebrada enable row level security;
alter table aviso_quebrada_nivel enable row level security;
revoke all on aviso_quebrada_dia, aviso_quebrada, aviso_quebrada_nivel, aviso_quebrada_mapa from anon, authenticated;
grant select on aviso_quebrada_dia, aviso_quebrada, aviso_quebrada_nivel, aviso_quebrada_mapa to anon, authenticated;
create policy "lectura publica aviso quebrada dia" on aviso_quebrada_dia for select using (true);
create policy "lectura publica aviso quebrada" on aviso_quebrada for select using (true);
create policy "lectura publica aviso quebrada nivel" on aviso_quebrada_nivel for select using (true);
revoke all on function public.quebrada_en(double precision, double precision) from public, anon, authenticated;
grant execute on function public.quebrada_en(double precision, double precision) to anon, authenticated;

comment on table aviso_quebrada_dia is
  'Aviso de corto plazo ante posible activación de quebradas de SENAMHI, uno por fecha: con_zonas o sin_zonas. '
  'Rige de las 13:00 de Lima de fecha a las 13:00 del día siguiente (inicio, fin). Sin fila = no se pudo leer '
  'o todavía no sale (quebrada_en lo distingue). Lo escribe la tarea quebradas del worker. Fuente: SENAMHI '
  '(leyenda en latido.resumen->atribucion).';
comment on table aviso_quebrada is
  'Zonas del aviso de activación de quebradas de SENAMHI por distrito y nivel (2 amarillo, 3 naranja, 4 rojo): '
  'polígonos unidos, sin partes de menos de 1 ha salvo la mayor de cada distrito, simplificados a 0,001 grados; '
  'km2 de antes de simplificar. No sube el semáforo.';
comment on table aviso_quebrada_nivel is
  'Zonas del aviso de activación de quebradas de SENAMHI por nivel, simplificadas a 0,002 grados para el mapa '
  '(aviso_quebrada_mapa).';
comment on view aviso_quebrada_mapa is
  'El aviso de activación de quebradas de SENAMHI que rige ahora: una fila por nivel (2 amarillo, 3 naranja, '
  '4 rojo) con su GeoJSON simplificado a 0,002 grados. Vacía si no marcó zonas, si no se pudo leer o si venció. '
  'Para saber cuál de las tres: quebrada_en(). Mostrar la leyenda de SENAMHI.';
comment on function public.quebrada_en(double precision, double precision) is
  'Aviso de activación de quebradas de SENAMHI que rige ahora en un punto (lon, lat): nivel más alto a 1 km o '
  'menos, distancia (0 dentro o a 225 m o menos) y distrito; estado con_zonas, sin_zonas, pendiente (todavía no '
  'sale: de 13:00 a 15:30, con la tarea al día) o sin_lectura (no se pudo leer, o la lectura tiene más de 90 min '
  'y el punto no está en una zona). Sin punto, solo el estado.';

-- ===========================================================================
-- L) RELEVO COMUNITARIO DE ANA (migración relevo_ana_comunidad,
--    20261222220000). snirh.ana.gob.pe solo atiende
--    conexiones desde el Perú y el worker, en Railway, no la lee desde el
--    02-12-2026; los teléfonos con la app SIFEC sí. La app le manda cada
--    reporte de ANA que leyó a la función relevo_ana (rpc de anon y
--    authenticated), que guarda un voto por fila que calza con una estación
--    conocida (privado.ana_estacion: el mismo nombre y río, a 500 m o menos,
--    los mismos umbrales y números que se leen sin dudas) y de una hora que ya
--    pasó, sin holgura; una red vota un solo valor por lectura y cada origen
--    suma a lo más una hora nueva por estación en cada hora de reloj (su red,
--    tres). Lo demás de una estación conocida queda como visto
--    (privado.relevo_ana_vista: la hora más nueva y cuándo). Un voto guarda
--    solo el valor, la tendencia, su origen y su red: los 8 y los 16 primeros
--    bits del HMAC-SHA256 de la IP (de una IPv6, su /64) y de su /24 o /48,
--    con la sal de la fecha del reporte (privado.relevo_sal); la IP no se
--    guarda. Solo desde el Perú (cf-ipcountry de Cloudflare), 6 envíos por
--    hora por origen y 60 por red, 2 000 votos nuevos por hora por red y
--    40 000 entre todos (salvo los primeros 500 de cada red), y techos de
--    32 MiB de votos y vistos y de 200 000 envíos (la cuenta la llevan
--    triggers); cada rechazo deja una marca por minuto y motivo en
--    privado.relevo_ana_rechazo y una estación que llega con otros umbrales,
--    una por hora y red (a lo más 2 por hora) en privado.relevo_ana_umbral.
--    La tarea 'ana_comunidad' del worker pasa a lectura_caudal (con origen
--    'comunidad', ver la sección A) lo que confirman dos redes sin otras dos
--    en contra: en el acto si sube el nivel de la estación; si no, cuando
--    madura o cuando la vieron igual todas las redes que venían mandando el
--    reporte salvo a lo más una. Con el buzón lleno, los envíos se guardan
--    sin sus votos ni lo visto y el worker solo escribe las subidas. Deja sin
--    dato lo que después queda en disputa, mantiene ana_estacion con las
--    lecturas de ANA directo y purga votos, vistos, envíos, sales y marcas a
--    los 2 días. Todo en el esquema privado
--    (el Data API no lo expone): RLS sin políticas y sin permisos fuera del
--    dueño; nada se muestra tal cual. Prueba en un Postgres sin red:
--    supabase/pruebas/relevo_ana.sql.
-- ===========================================================================
create table privado.relevo_sal (
  fecha  date primary key,                      -- la fecha del reporte (p_fecha)
  sal    bytea not null check (octet_length(sal) = 32),
  creada timestamptz not null default now()
);

create table privado.ana_estacion (
  estacion          text not null,               -- como en lectura_caudal: 'Palmales', 'Enapu Perú'
  rio               text not null,               -- como en lectura_caudal ('' si ANA no lo trae), con sus
                                                 -- espacios duros (U+00A0) si los tiene, como el de Amaru Mayu
  lat               double precision,
  lon               double precision,
  umbral_alerta     double precision,            -- null: ANA no lo publica ('s.d.')
  umbral_emergencia double precision,
  departamento      text,                        -- como en lectura_caudal: 'Tumbes', 'Áncash'
  provincia         text,
  unidad            text,                        -- 'm³/s' o 'm'
  actualizada       timestamptz default now(),
  primary key (estacion, rio)
);
-- Siembra: la última lectura de cada estación (manda la más nueva: los umbrales cambian de temporada).
insert into privado.ana_estacion (estacion, rio, lat, lon, umbral_alerta, umbral_emergencia, departamento,
                                  provincia, unidad)
select distinct on (c.estacion, coalesce(c.rio, ''))
       c.estacion, coalesce(c.rio, ''), c.lat, c.lon, c.umbral_alerta, c.umbral_emergencia, c.departamento,
       c.provincia, c.unidad
from public.lectura_caudal c
where c.estacion <> ''
order by c.estacion, coalesce(c.rio, ''), c.fecha desc, c.hora desc, c.id desc
on conflict (estacion, rio) do nothing;

create table privado.relevo_ana_envio (
  id           bigint generated always as identity primary key,
  recibido     timestamptz not null default now(),
  fecha        date not null,                  -- p_fecha: hoy o ayer (Perú)
  origen       int not null check (origen between 0 and 255),      -- 8 bits del HMAC de la IP con la sal
  red          int not null check (red between 0 and 65535),       -- 16 bits del HMAC de su /24 o /48
  con_ayer     boolean not null default false,  -- un "[]" de hoy de una red que mandó el de ayer en las 2 h antes
  version      text check (char_length(version) <= 20),            -- p_version: la versión de la app
  filas        int not null check (filas between 0 and 200),       -- las recibidas
  votos_nuevos int not null check (votos_nuevos >= 0),
  descartadas  int not null default 0 check (descartadas >= 0),    -- no calzaron, ilegibles, futuras o repetidas
  check (votos_nuevos + descartadas <= filas)
);
create index relevo_ana_envio_recibido_idx on privado.relevo_ana_envio (recibido);
create index relevo_ana_envio_origen_idx on privado.relevo_ana_envio (red, origen, recibido);
create index relevo_ana_envio_red_idx on privado.relevo_ana_envio (red, recibido);
create index relevo_ana_envio_fecha_idx on privado.relevo_ana_envio (fecha, recibido);

create table privado.relevo_ana_voto (
  fecha     date not null,                     -- la del reporte (p_fecha)
  estacion  text not null,                     -- los de privado.ana_estacion
  rio       text not null,
  hora      text not null check (hora ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'),   -- hora de Perú
  origen    int not null check (origen between 0 and 255),
  red       int not null check (red between 0 and 65535),
  valor     double precision,                  -- null: ANA no lo trae ('s.d.' o vacío)
  tendencia text check (tendencia in ('Ascendente', 'Descendente', 'Estable')),
  recibido  timestamptz not null default now(),   -- la primera vez que ese origen la mandó
  visto     timestamptz not null default now(),   -- la última vez que la mandó como la más nueva de su estación
  primary key (fecha, estacion, rio, hora, red, origen)
);

create table privado.relevo_ana_vista (
  fecha    date not null,                      -- la del reporte (p_fecha)
  estacion text not null,                      -- los de privado.ana_estacion
  rio      text not null,
  red      int not null check (red between 0 and 65535),
  origen   int not null check (origen between 0 and 255),
  hora     text not null,                      -- la hora más nueva que mandó sin que fuera voto ('HH:MM')
  visto    timestamptz not null default now(), -- la última vez
  primary key (fecha, estacion, rio, red, origen)
);

create table privado.relevo_ana_rechazo (
  minuto timestamptz not null,                 -- el minuto en que llegó el primero
  motivo text not null,                        -- los de la respuesta o 'fila'
  primary key (minuto, motivo)
);

create table privado.relevo_ana_umbral (
  hora     timestamptz not null,               -- la hora en punto en que llegaron
  fecha    date not null,                      -- la del reporte (la red cambia con su sal)
  estacion text not null,                      -- la estación conocida
  rio      text not null,
  red      int not null check (red between 0 and 65535),
  primary key (hora, fecha, estacion, rio, red)
);

create table privado.relevo_ana_cuenta (
  id     smallint primary key default 1 check (id = 1),   -- una sola fila
  votos  bigint not null default 0 check (votos >= 0),
  bytes  bigint not null default 0 check (bytes >= 0),    -- ver abajo cómo se cuentan
  envios bigint not null default 0 check (envios >= 0)
);
-- Los bytes de un voto: 72 por la fila (cabecera, fecha, origen, red, valor, recibido y visto) más los bytes
-- de sus textos; los de un visto, igual sin la tendencia. Se cuentan igual al guardarlos y al borrarlos, sin
-- depender de cómo Postgres arme la fila en cada consulta (pg_column_size de la fila entera cambia según el
-- plan).
insert into privado.relevo_ana_cuenta (id, votos, bytes, envios)
select 1, count(*),
       coalesce(sum(72 + octet_length(v.estacion) + octet_length(v.rio) + octet_length(v.hora)
                    + coalesce(octet_length(v.tendencia), 0)), 0)
       + (select coalesce(sum(72 + octet_length(s.estacion) + octet_length(s.rio) + octet_length(s.hora)), 0)
            from privado.relevo_ana_vista s),
       (select count(*) from privado.relevo_ana_envio)
from privado.relevo_ana_voto v
where not exists (select 1 from privado.relevo_ana_cuenta)
on conflict (id) do nothing;

-- La cuenta sigue a las tablas de votos, vistos y envíos con un trigger por sentencia (con las filas de la
-- sentencia: una purga de miles de votos es un solo update). Lo que cambia visto, o la hora de un visto
-- (siempre 'HH:MM'), no cambia los bytes. Vaciar una de las dos tablas de bytes deja los de la otra.
create function privado.relevo_ana_contar()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if tg_relid = 'privado.relevo_ana_envio'::regclass then
    if tg_op = 'INSERT' then
      update privado.relevo_ana_cuenta set envios = envios + (select count(*) from nuevos) where id = 1;
    elsif tg_op = 'DELETE' then
      update privado.relevo_ana_cuenta set envios = greatest(envios - (select count(*) from borrados), 0)
       where id = 1;
    else   -- TRUNCATE
      update privado.relevo_ana_cuenta set envios = 0 where id = 1;
    end if;
  elsif tg_relid = 'privado.relevo_ana_vista'::regclass then
    if tg_op = 'INSERT' then
      update privado.relevo_ana_cuenta
         set bytes = bytes + (select coalesce(sum(72 + octet_length(n.estacion) + octet_length(n.rio)
                                                  + octet_length(n.hora)), 0)
                                from nuevos n)
       where id = 1;
    elsif tg_op = 'DELETE' then
      update privado.relevo_ana_cuenta
         set bytes = greatest(bytes - (select coalesce(sum(72 + octet_length(b.estacion) + octet_length(b.rio)
                                                           + octet_length(b.hora)), 0)
                                         from borrados b), 0)
       where id = 1;
    else   -- TRUNCATE
      update privado.relevo_ana_cuenta
         set bytes = (select coalesce(sum(72 + octet_length(v.estacion) + octet_length(v.rio) + octet_length(v.hora)
                                          + coalesce(octet_length(v.tendencia), 0)), 0)
                        from privado.relevo_ana_voto v)
       where id = 1;
    end if;
  elsif tg_op = 'INSERT' then
    update privado.relevo_ana_cuenta
       set votos = votos + (select count(*) from nuevos),
           bytes = bytes + (select coalesce(sum(72 + octet_length(n.estacion) + octet_length(n.rio)
                                                + octet_length(n.hora) + coalesce(octet_length(n.tendencia), 0)), 0)
                              from nuevos n)
     where id = 1;
  elsif tg_op = 'DELETE' then
    update privado.relevo_ana_cuenta
       set votos = greatest(votos - (select count(*) from borrados), 0),
           bytes = greatest(bytes - (select coalesce(sum(72 + octet_length(b.estacion) + octet_length(b.rio)
                                                         + octet_length(b.hora)
                                                         + coalesce(octet_length(b.tendencia), 0)), 0)
                                       from borrados b), 0)
     where id = 1;
  else   -- TRUNCATE
    update privado.relevo_ana_cuenta
       set votos = 0,
           bytes = (select coalesce(sum(72 + octet_length(s.estacion) + octet_length(s.rio) + octet_length(s.hora)), 0)
                      from privado.relevo_ana_vista s)
     where id = 1;
  end if;
  return null;
end $$;
create trigger relevo_ana_voto_contar_nuevos after insert on privado.relevo_ana_voto
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_voto_contar_borrados after delete on privado.relevo_ana_voto
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_voto_contar_vaciado after truncate on privado.relevo_ana_voto
  for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_vista_contar_nuevos after insert on privado.relevo_ana_vista
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_vista_contar_borrados after delete on privado.relevo_ana_vista
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_vista_contar_vaciado after truncate on privado.relevo_ana_vista
  for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_envio_contar_nuevos after insert on privado.relevo_ana_envio
  referencing new table as nuevos for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_envio_contar_borrados after delete on privado.relevo_ana_envio
  referencing old table as borrados for each statement execute function privado.relevo_ana_contar();
create trigger relevo_ana_envio_contar_vaciado after truncate on privado.relevo_ana_envio
  for each statement execute function privado.relevo_ana_contar();

-- Un texto de una fila sin espacios al borde (espacio, tabulador, saltos de línea y el espacio duro U+00A0,
-- que str.strip de ana.py también quita); vacío o null de JSON: null.
create function privado.relevo_ana_texto(texto text)
returns text
language sql
immutable
parallel safe
as $$
  select nullif(pg_catalog.btrim(texto, E' \t\n\r\f\u000b\u00a0'), '')
$$;

-- Un número de una fila (con espacios al borde), solo si tiene la forma de un decimal simple (signo, punto y
-- exponente de hasta 2 cifras opcionales; hasta 40 caracteres): con esa forma, float() de Python (ana._num)
-- lee exactamente el mismo número. Lo demás es null. Nunca lanza un error.
create function privado.relevo_ana_num(texto text)
returns double precision
language sql
immutable
parallel safe
as $$
  select case when pg_catalog.char_length(privado.relevo_ana_texto(texto)) <= 40
               and privado.relevo_ana_texto(texto) ~ '^[+-]?([0-9]+[.]?[0-9]*|[.][0-9]+)([eE][+-]?[0-9]{1,2})?$'
              then privado.relevo_ana_texto(texto)::double precision end
$$;

-- Si un número de una fila se lee sin dudas: vacío, una marca de "sin dato" de ana._num ('s.d.', 'sd',
-- 'n.d.', 'nd' o 'null', en mayúsculas o minúsculas) o un número de relevo_ana_num. Otra cosa ('600 m',
-- '1_000', 'nan', un espacio de Unicode que no se quitó) no: Python podría leerla distinto que la RPC.
create function privado.relevo_ana_legible(texto text)
returns boolean
language sql
immutable
parallel safe
as $$
  select privado.relevo_ana_texto(texto) is null
      or pg_catalog.lower(privado.relevo_ana_texto(texto)) in ('s.d.', 'sd', 'n.d.', 'nd', 'null')
      or privado.relevo_ana_num(texto) is not null
$$;

-- La tendencia de una fila con la forma de ANA (Ascendente, Descendente o Estable, sin importar mayúsculas);
-- otra cosa, null.
create function privado.relevo_ana_tendencia(texto text)
returns text
language sql
immutable
parallel safe
as $$
  select case pg_catalog.lower(privado.relevo_ana_texto(texto))
           when 'ascendente' then 'Ascendente' when 'descendente' then 'Descendente' when 'estable' then 'Estable'
         end
$$;

-- Si un punto está a 500 m o menos del de la estación (haversine, radio medio de la Tierra). Solo se calcula
-- dentro de una caja de 0,01° (más de 1 km en todo el Perú): sin la caja, una latitud 360° más allá daría lo
-- mismo. Sin coordenadas, no.
create function privado.relevo_ana_cerca(lat double precision, lon double precision,
                                                    lat_estacion double precision, lon_estacion double precision)
returns boolean
language sql
immutable
parallel safe
as $$
  select case when pg_catalog.abs(lat - lat_estacion) < 0.01 and pg_catalog.abs(lon - lon_estacion) < 0.01
              then 2 * 6371008.8 * pg_catalog.asin(least(1, pg_catalog.sqrt(greatest(0,
                     pg_catalog.power(pg_catalog.sin(pg_catalog.radians(lat - lat_estacion) / 2), 2)
                     + pg_catalog.cos(pg_catalog.radians(lat_estacion)) * pg_catalog.cos(pg_catalog.radians(lat))
                       * pg_catalog.power(pg_catalog.sin(pg_catalog.radians(lon - lon_estacion) / 2), 2)))))
                   <= 500
              else false end
$$;

-- Si la lectura de esa fecha y hora ('HH:MM') ya pasó a la hora p_ahora, todo en hora de Perú, sin holgura.
-- Una hora mal escrita, no. La hora se arma con make_time y no con ::time (que acepta 'now' y por eso no es
-- inmutable: Postgres no pondría la función dentro de la consulta).
create function privado.relevo_ana_ya_paso(p_fecha date, p_hora text, p_ahora timestamp)
returns boolean
language sql
immutable
parallel safe
as $$
  select case when p_hora ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'
              then p_fecha + pg_catalog.make_time(pg_catalog.substr(p_hora, 1, 2)::int,
                                                  pg_catalog.substr(p_hora, 4, 2)::int, 0) <= p_ahora
              else false end
$$;

-- Un rechazo de la RPC: deja la marca de su minuto y motivo en relevo_ana_rechazo (sin nada de la llamada;
-- si ya está, no escribe nada: una avalancha de rechazos no escribe una fila por llamada) y da la respuesta
-- {"ok": false, "motivo": m}.
create function privado.relevo_ana_rechazar(p_motivo text)
returns jsonb
language plpgsql
set search_path = ''
as $$
begin
  insert into privado.relevo_ana_rechazo (minuto, motivo) values (date_trunc('minute', now()), p_motivo)
  on conflict (minuto, motivo) do nothing;
  return jsonb_build_object('ok', false, 'motivo', p_motivo);
end $$;

create function public.relevo_ana(p_fecha date, p_filas jsonb, p_version text default null)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_ahora   timestamp := now() at time zone 'America/Lima';   -- hora de Perú
  v_hoy     date := (now() at time zone 'America/Lima')::date;
  v_pais      text;
  v_ip        inet;
  v_ip_texto  text;
  v_red_texto text;
  v_sal       bytea;
  v_origen    int;
  v_red       int;
  v_con_ayer  boolean := false;
  v_filas     int;
  v_validas   jsonb;
  v_propias   jsonb;
  v_vistas    jsonb;
  v_votos     int;
  v_calzan    int;
  v_ilegibles int;
  v_de_la_red bigint;
  v_motivo    text;
  v_nuevos    int := 0;
  v_bytes     bigint;
  v_envios    bigint;
begin
  -- 1. Solo desde el Perú. cf-ipcountry y cf-connecting-ip los pone Cloudflare; sin ellas, o si no se
  --    pueden leer, la llamada cuenta como de afuera.
  begin
    select h ->> 'cf-ipcountry', (h ->> 'cf-connecting-ip')::inet
      into v_pais, v_ip
      from (select nullif(current_setting('request.headers', true), '')::jsonb as h) c;
  exception when data_exception then
    v_pais := null;
  end;
  if v_pais is distinct from 'PE' or v_ip is null then
    return privado.relevo_ana_rechazar('fuera_del_peru');
  end if;
  -- una IPv4 escrita como IPv6 (::ffff:a.b.c.d) es esa IPv4
  if family(v_ip) = 6 and v_ip << inet '::ffff:0.0.0.0/96' then
    v_ip := inet '0.0.0.0' + (v_ip - inet '::ffff:0.0.0.0');
  end if;

  -- 2. El reporte de hoy o el de ayer (fechas de Perú).
  if p_fecha is null or p_fecha not in (v_hoy, v_hoy - 1) then
    return privado.relevo_ana_rechazar('fecha');
  end if;

  -- 3. Forma y tamaño.
  if jsonb_typeof(p_filas) is distinct from 'array' then
    return privado.relevo_ana_rechazar('formato');
  end if;
  v_filas := jsonb_array_length(p_filas);
  if v_filas > 200 or pg_column_size(p_filas) > 100 * 1024 then
    return privado.relevo_ana_rechazar('tamano');
  end if;
  if exists (select 1 from jsonb_array_elements(p_filas) as f (fila)
              where not coalesce(jsonb_typeof(f.fila) = 'object' and f.fila ? 'ESTACION' and f.fila ? 'VALOR'
                                 and privado.relevo_ana_texto(f.fila ->> 'HORA') ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$',
                                 false)) then
    return privado.relevo_ana_rechazar('formato');
  end if;

  -- 4. El origen y su red, con la sal de la fecha del reporte (se crea con el primer envío de esa fecha: el
  --    mismo teléfono es el mismo origen para el reporte de una fecha, lo mande cuando lo mande). La IP no se
  --    guarda.
  insert into privado.relevo_sal (fecha, sal) values (p_fecha, extensions.gen_random_bytes(32))
  on conflict (fecha) do nothing;
  select s.sal into v_sal from privado.relevo_sal s where s.fecha = p_fecha;
  if v_sal is null then
    raise exception 'relevo_ana: falta la sal (privado.relevo_sal)';
  end if;
  v_ip_texto := case family(v_ip) when 4 then host(v_ip) else network(set_masklen(v_ip, 64))::text end;
  v_red_texto := network(set_masklen(v_ip, case family(v_ip) when 4 then 24 else 48 end))::text;
  v_origen := ('x' || left(encode(extensions.hmac(convert_to(v_ip_texto, 'UTF8'), v_sal, 'sha256'), 'hex'), 2))
              ::bit(8)::int;
  v_red := ('x' || left(encode(extensions.hmac(convert_to(v_red_texto, 'UTF8'), v_sal, 'sha256'), 'hex'), 4))
           ::bit(16)::int;
  -- un reporte de hoy vacío: si la misma red (con la sal de ayer) mandó el de ayer con filas que calzaron en
  -- las 2 h anteriores, para que el worker lo cuente. La red de ayer no se guarda
  if p_fecha = v_hoy and v_filas = 0 then
    select exists (select 1 from privado.relevo_sal s
                    join privado.relevo_ana_envio e
                      on e.fecha = s.fecha
                     and e.red = ('x' || left(encode(extensions.hmac(convert_to(v_red_texto, 'UTF8'), s.sal, 'sha256'),
                                                     'hex'), 4))::bit(16)::int
                   where s.fecha = v_hoy - 1 and e.filas > e.descartadas
                     and e.recibido > now() - interval '120 minutes')
      into v_con_ayer;
  end if;

  -- 5. Límites del origen y de su red, de la misma fecha de reporte, en serie por red; y el techo de envíos.
  perform pg_advisory_xact_lock(hashtextextended('relevo_ana:' || p_fecha || ':' || v_red, 0));
  if (select count(*) from privado.relevo_ana_envio e
       where e.red = v_red and e.origen = v_origen and e.fecha = p_fecha
         and e.recibido > now() - interval '1 hour') >= 6 then
    return privado.relevo_ana_rechazar('limite');
  end if;
  if (select count(*) from privado.relevo_ana_envio e
       where e.red = v_red and e.fecha = p_fecha and e.recibido > now() - interval '1 hour') >= 60 then
    return privado.relevo_ana_rechazar('limite_red');
  end if;
  select c.envios into v_envios from privado.relevo_ana_cuenta c where c.id = 1;
  if v_envios is null then
    raise exception 'relevo_ana: falta la cuenta de envíos (privado.relevo_ana_cuenta)';
  end if;
  if v_envios >= 200000 then
    return privado.relevo_ana_rechazar('lleno');
  end if;

  -- 6. Lo que llegó de cada estación conocida, todavía sin el candado de todos: de cada estación, la fila de
  --    hora más nueva (entre iguales, la primera). Calza si tiene el mismo nombre y río, está a 500 m o menos,
  --    trae los mismos umbrales leídos como número y el valor legible, y su hora ya pasó. De lo que calza: lo
  --    que este origen ya votó a esa hora solo se anota como visto otra vez (propia); es un voto nuevo si su
  --    red ya votó esa hora con el mismo valor, o si es una hora nueva para su red y ni este origen sumó otra
  --    hora de esa estación en la hora de reloj en curso ni su red tres; lo demás (otro valor para una hora que
  --    su red ya votó, una hora nueva de más) y lo que no calza, con su hora ya pasada, queda como visto.
  with recibidas as (
    select f.n,
           privado.relevo_ana_texto(f.fila ->> 'ESTACION') as estacion,
           coalesce(privado.relevo_ana_texto(f.fila ->> 'RIO'), '') as rio,
           privado.relevo_ana_texto(f.fila ->> 'HORA') as hora,
           f.fila ->> 'VALOR' as valor,
           f.fila ->> 'UALERTA' as umbral_alerta,
           f.fila ->> 'UEMERGENCIA' as umbral_emergencia,
           f.fila ->> 'TENDENCIA' as tendencia,
           f.fila ->> 'LATITUD' as lat,
           f.fila ->> 'LONGITUD' as lon
    from jsonb_array_elements(p_filas) with ordinality as f (fila, n)
  ), unicas as (
    select distinct on (r.estacion, r.rio) r.*
    from recibidas r
    order by r.estacion, r.rio, r.hora desc, r.n
  ), revisadas as (
    select u.estacion, u.rio, u.hora,
           privado.relevo_ana_num(u.valor) as valor,
           privado.relevo_ana_tendencia(u.tendencia) as tendencia,
           privado.relevo_ana_legible(u.valor) and privado.relevo_ana_legible(u.umbral_alerta)
             and privado.relevo_ana_legible(u.umbral_emergencia)
             and privado.relevo_ana_cerca(privado.relevo_ana_num(u.lat), privado.relevo_ana_num(u.lon), e.lat, e.lon)
             as legible,
           privado.relevo_ana_ya_paso(p_fecha, u.hora, v_ahora) as paso,
           privado.relevo_ana_num(u.umbral_alerta) is not distinct from e.umbral_alerta
             and privado.relevo_ana_num(u.umbral_emergencia) is not distinct from e.umbral_emergencia as mismo_umbral
    from unicas u
    join privado.ana_estacion e on e.estacion = u.estacion and e.rio = u.rio
  ), con_su_red as (
    select r.*,
           r.legible and r.paso and r.mismo_umbral as calza,
           exists (select 1 from privado.relevo_ana_voto v
                    where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.hora = r.hora
                      and v.red = v_red and v.origen = v_origen) as propia,
           -- null: su red no votó esa hora
           (select bool_and(v.valor is not distinct from r.valor and v.tendencia is not distinct from r.tendencia)
              from privado.relevo_ana_voto v
             where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.hora = r.hora
               and v.red = v_red) as como_su_red,
           exists (select 1 from privado.relevo_ana_voto v
                    where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio and v.red = v_red
                      and v.origen = v_origen and v.hora <> r.hora and v.recibido >= date_trunc('hour', now()))
             as origen_con_otra,
           (select count(*) from (select 1 from privado.relevo_ana_voto v
                                   where v.fecha = p_fecha and v.estacion = r.estacion and v.rio = r.rio
                                     and v.red = v_red and v.hora <> r.hora
                                   group by v.hora having min(v.recibido) >= date_trunc('hour', now())) h)
             as horas_de_la_red
    from revisadas r
  ), decididas as (
    -- vota nunca es null: una fila que no fuera voto ni visto se perdería (y la red que la vio contaría como
    -- que no la vio)
    select c.*,
           c.calza and c.propia as refresca,
           c.calza and not c.propia
             and coalesce(c.como_su_red, not c.origen_con_otra and c.horas_de_la_red < 3) as vota
    from con_su_red c
  ), umbral as (
    insert into privado.relevo_ana_umbral (hora, fecha, estacion, rio, red)
    select date_trunc('hour', now()), p_fecha, d.estacion, d.rio, v_red
    from decididas d
    where d.legible and d.paso and not d.mismo_umbral
      and (select count(*) from privado.relevo_ana_umbral m
            where m.hora = date_trunc('hour', now()) and m.fecha = p_fecha and m.estacion = d.estacion
              and m.rio = d.rio) < 2
    on conflict (hora, fecha, estacion, rio, red) do nothing
  )
  select coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora,
                                               'valor', d.valor, 'tendencia', d.tendencia))
                    filter (where d.vota), '[]'::jsonb),
         coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora))
                    filter (where d.refresca), '[]'::jsonb),
         coalesce(jsonb_agg(jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora))
                    filter (where d.paso and not d.refresca and not d.vota), '[]'::jsonb),
         count(*) filter (where d.vota),
         count(*) filter (where d.calza),
         count(*) filter (where not (d.legible and d.paso))
    into v_validas, v_propias, v_vistas, v_votos, v_calzan, v_ilegibles
    from decididas d;
  -- las filas de estaciones conocidas que no se pueden leer (un número ilegible, lejos de su estación o de una
  -- hora que todavía no llega): una marca. Otros umbrales, otro valor o una hora de más no son un problema de
  -- SIFEC (las de estaciones que SIFEC no conoce, tampoco: un reporte real trae muchas)
  if v_ilegibles > 0 then
    perform privado.relevo_ana_rechazar('fila');
  end if;

  -- 7. Lo que este origen ya había votado no cambia: solo se anota que lo volvió a ver como la lectura más
  --    nueva de su estación (visto; el worker lo usa para ver si una lectura más nueva quedó sin respaldo).
  --    No agrega votos: no gasta los límites de votos nuevos ni espera el candado de todos.
  update privado.relevo_ana_voto v set visto = now()
    from jsonb_to_recordset(v_propias) as x (estacion text, rio text, hora text)
   where v.fecha = p_fecha and v.estacion = x.estacion and v.rio = x.rio and v.hora = x.hora
     and v.red = v_red and v.origen = v_origen;

  -- 8. Solo si hay votos nuevos: 2 000 votos nuevos por hora por red y, en serie para todos, 40 000 por hora
  --    entre todos, salvo los primeros 500 de cada red, y el techo de 32 MiB de votos y vistos ('lleno'); si no
  --    dejan, sus filas quedan como vistas (con el techo, tampoco: no cabe nada) y el envío se guarda igual.
  --    Lleno, el envío cuenta en lo que mandó su red y, sin sus votos, contradice lo más nuevo (disputa y "sin
  --    datos"); el worker decide como si la pasada no respondiera hasta que la purga lo baje del techo.
  if v_votos > 0 then
    select coalesce(sum(e.votos_nuevos), 0) into v_de_la_red from privado.relevo_ana_envio e
     where e.red = v_red and e.fecha = p_fecha and e.recibido > now() - interval '1 hour';
    if v_de_la_red >= 2000 then
      v_motivo := 'limite_red';
    else
      perform pg_advisory_xact_lock(hashtextextended('relevo_ana', 0));
      if v_de_la_red >= 500 and (select coalesce(sum(e.votos_nuevos), 0) from privado.relevo_ana_envio e
                                  where e.recibido > now() - interval '1 hour') >= 40000 then
        v_motivo := 'limite_global';
      end if;
    end if;
    if v_motivo is null then
      select c.bytes into v_bytes from privado.relevo_ana_cuenta c where c.id = 1;
      if v_bytes is null then
        raise exception 'relevo_ana: falta la cuenta de votos (privado.relevo_ana_cuenta)';
      end if;
      if v_bytes >= 32 * 1024 * 1024 then
        v_motivo := 'lleno';
      end if;
    end if;
    if v_motivo is null then
      with nuevos as (
        insert into privado.relevo_ana_voto (fecha, estacion, rio, hora, origen, red, valor, tendencia)
        select p_fecha, x.estacion, x.rio, x.hora, v_origen, v_red, x.valor, x.tendencia
        from jsonb_to_recordset(v_validas) as x (estacion text, rio text, hora text, valor double precision,
                                                 tendencia text)
        on conflict (fecha, estacion, rio, hora, red, origen) do nothing
        returning 1
      )
      select count(*) into v_nuevos from nuevos;
    else
      v_vistas := v_vistas || v_validas;
    end if;
  end if;

  -- Lo visto, si cabe (con el techo de 32 MiB no entra nada nuevo): de cada estación, la hora más nueva que
  -- mandó este origen sin que fuera voto, y cuándo. En serie por red (el candado de su red).
  if jsonb_array_length(v_vistas) > 0
     and (select c.bytes from privado.relevo_ana_cuenta c where c.id = 1) < 32 * 1024 * 1024 then
    with llegadas as (
      select x.estacion, x.rio, x.hora from jsonb_to_recordset(v_vistas) as x (estacion text, rio text, hora text)
    ), ya_vistas as (
      update privado.relevo_ana_vista s set hora = greatest(s.hora, l.hora), visto = now()
        from llegadas l
       where s.fecha = p_fecha and s.estacion = l.estacion and s.rio = l.rio and s.red = v_red
         and s.origen = v_origen
      returning s.estacion, s.rio
    )
    insert into privado.relevo_ana_vista (fecha, estacion, rio, red, origen, hora)
    select p_fecha, l.estacion, l.rio, v_red, v_origen, l.hora
    from llegadas l
    where not exists (select 1 from ya_vistas y where y.estacion = l.estacion and y.rio = l.rio)
    on conflict (fecha, estacion, rio, red, origen) do nothing;
  end if;

  -- 9. El envío cuenta aunque no deje votos nuevos (para los límites); para decir que una red mandó el
  --    reporte de una fecha, el worker solo cuenta los envíos con filas que calzaron (o un "[]" de hoy de una
  --    red que también mandó el de ayer: con_ayer).
  insert into privado.relevo_ana_envio (fecha, origen, red, con_ayer, version, filas, votos_nuevos, descartadas)
  values (p_fecha, v_origen, v_red, v_con_ayer, left(privado.relevo_ana_texto(p_version), 20), v_filas, v_nuevos,
          v_filas - v_calzan);

  if v_motivo is not null then
    return privado.relevo_ana_rechazar(v_motivo);
  end if;
  if v_nuevos > 0 then
    return jsonb_build_object('ok', true, 'nuevos', v_nuevos);
  end if;
  return jsonb_build_object('ok', true, 'repetido', true);
end $$;

-- Seguridad: las tablas del relevo, con RLS sin políticas y sin permisos fuera del dueño (el worker se conecta
-- como postgres, el dueño); las funciones de ayuda y el trigger, solo el dueño; la RPC, anon y authenticated.
-- El Data API no expone el esquema privado.
alter table privado.relevo_sal enable row level security;
alter table privado.ana_estacion enable row level security;
alter table privado.relevo_ana_envio enable row level security;
alter table privado.relevo_ana_voto enable row level security;
alter table privado.relevo_ana_vista enable row level security;
alter table privado.relevo_ana_rechazo enable row level security;
alter table privado.relevo_ana_umbral enable row level security;
alter table privado.relevo_ana_cuenta enable row level security;
revoke all on privado.relevo_sal, privado.ana_estacion, privado.relevo_ana_envio, privado.relevo_ana_voto,
  privado.relevo_ana_vista, privado.relevo_ana_rechazo, privado.relevo_ana_umbral, privado.relevo_ana_cuenta
  from public, anon, authenticated;
revoke all on function privado.relevo_ana_contar() from public, anon, authenticated;
revoke all on function privado.relevo_ana_texto(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_num(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_legible(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_tendencia(text) from public, anon, authenticated;
revoke all on function privado.relevo_ana_cerca(double precision, double precision, double precision,
                                                double precision) from public, anon, authenticated;
revoke all on function privado.relevo_ana_ya_paso(date, text, timestamp) from public, anon, authenticated;
revoke all on function privado.relevo_ana_rechazar(text) from public, anon, authenticated;
revoke all on function public.relevo_ana(date, jsonb, text) from public, anon, authenticated;
grant execute on function public.relevo_ana(date, jsonb, text) to anon, authenticated;

comment on column public.lectura_caudal.origen is
  'De dónde vino la lectura: ''comunidad'' si la escribió el relevo comunitario de ANA (la confirmaron teléfonos '
  'con la app SIFEC); null si vino de ANA directo (la ingesta o el relevo ''ana'') o es de antes de esta columna.';
comment on table privado.relevo_sal is
  'Sales de los hashes de origen y de red del relevo comunitario de ANA: una por fecha de reporte (32 bytes al '
  'azar), creada con el primer envío de esa fecha. Solo la lee el dueño; el worker borra las de antes de ayer.';
comment on table privado.ana_estacion is
  'Estaciones de ANA que SIFEC conoce (estacion y rio como en lectura_caudal), con coordenadas, umbrales, '
  'departamento, provincia y unidad. La RPC relevo_ana solo guarda votos de filas que calzan con una (a 500 m o '
  'menos y con los mismos umbrales). Sembrada con la última lectura de cada estación de lectura_caudal; la '
  'mantiene el worker.';
comment on table privado.relevo_ana_envio is
  'Envíos aceptados por la RPC relevo_ana, aunque no dejen votos nuevos: límites por origen, por red y global, y '
  'qué redes mandaron cada fecha. origen y red son 8 y 16 bits de un HMAC con la sal de la fecha: la IP no se '
  'guarda. con_ayer: un "[]" de hoy de una red que también mandó el de ayer. Los purga el worker.';
comment on table privado.relevo_ana_voto is
  'Votos del relevo comunitario de ANA: lo que un teléfono con la app SIFEC leyó de ANA, una fila por lectura '
  '(fecha, estacion, rio, hora), red y origen, con su valor y su tendencia (una red, un solo valor por lectura). '
  'Los escribe solo la RPC relevo_ana; el worker pasa a lectura_caudal las lecturas que confirman dos redes sin '
  'otras dos en contra, y los purga.';
comment on table privado.relevo_ana_vista is
  'Lo que llegó a la RPC relevo_ana de una estación conocida sin ser un voto (una hora nueva de más, otro valor '
  'para una hora que su red ya votó, una fila que no calza o votos que no entraron por un límite): de cada fecha, '
  'estación, red y origen, la hora más nueva que mandó así y la última vez. El worker no cuenta en contra de una '
  'lectura a quien la vio, y los purga.';
comment on table privado.relevo_ana_rechazo is
  'Marcas de los rechazos de la RPC relevo_ana: una por minuto y motivo (''fila'': filas de estaciones conocidas '
  'que no se pudieron usar), sin contar cuántos. Sin la IP ni el origen. El worker las resume en el log y las '
  'purga a los 2 días.';
comment on table privado.relevo_ana_umbral is
  'Estaciones conocidas que llegaron a la RPC relevo_ana con otros umbrales: una marca por hora, fecha, estación y '
  'red, a lo más 2 por hora, fecha y estación. Si las mandan dos redes o más, el worker deja la estación sin dato '
  'y avisa hasta revisarla; las purga a los 2 días.';
comment on table privado.relevo_ana_cuenta is
  'Cuántos votos, bytes de votos y vistos y envíos hay en relevo_ana_voto, relevo_ana_vista y relevo_ana_envio '
  '(una fila), para los techos de 32 MiB y 200 000 envíos de la RPC relevo_ana. La llevan los triggers '
  'relevo_ana_voto_contar_*, relevo_ana_vista_contar_* y relevo_ana_envio_contar_*.';
comment on function public.relevo_ana(date, jsonb, text) is
  'Relevo comunitario de ANA: la app SIFEC manda el reporte de caudales de ANA de una fecha (hoy o ayer, Perú) tal '
  'como lo leyó. Solo desde el Perú (cf-ipcountry de Cloudflare); 6 envíos por hora por origen y 60 por red, 2 000 '
  'votos nuevos por hora por red y 40 000 entre todos (salvo los primeros 500 de cada red), un valor por lectura y '
  'red, una hora nueva por estación y origen en cada hora (tres por red), y techos de 32 MiB y 200 000 envíos; '
  'guarda un voto por fila que calza con una estación conocida y lo demás como visto. Responde {ok, nuevos}, '
  '{ok, repetido} u {ok: false, motivo}; un rechazo nunca es un error. La IP no se guarda. El contrato con la app: '
  '1. La app lee el reporte de ANA de hoy y lo manda mientras está abierta y en pantalla: al abrir y después cada '
  'hora (no antes de 50 min desde su último envío de esa fecha), aunque no haya cambiado y aunque el servidor ya '
  'tenga datos al día por los teléfonos. Solo deja de leer para el relevo si ANA directo (el latido ''ana'') está al '
  'día: un latido ''ana'' sin fuente ''comunidad'' y sin fallas, o uno ''ingesta'', con caudal y de los últimos 90 '
  'min (lo que hace saltar a la tarea ana_comunidad). 2. Antes del de hoy manda el de ayer si el de hoy viene vacío '
  '("[]") o si no mandó el de ayer en las últimas 6 h. 3. Como mucho 6 envíos por hora por teléfono, con p_version = '
  'la versión de la app. Un rechazo no se reintenta en esa hora. 4. Con la app cerrada no manda nada (un relevo en '
  'segundo plano es una decisión abierta).';
