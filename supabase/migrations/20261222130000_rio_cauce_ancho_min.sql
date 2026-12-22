-- Ancho mínimo de la franja de atención de un río (rio_cauce.ancho_min_m), 22-12-2026.
--
-- La vista rio_cauce_mapa da a cada río una franja de atención referencial a cada lado de su trazo
-- según su largo (migración rio_cauce_mapa_franja): 60 m si km < 50, 120 m si km < 200 y 250 m si
-- no. Desde que el cargador mide una sola orilla de los ríos que la Carta Nacional dibuja con las
-- dos (backend/mapas/cargar_cauces.py, km_dos_orillas), dos ríos bajaron de clase:
--   san_alejandro  de 302,31 a 163,7 km, de 250 a 120 m: un río de llanura amazónica (Ucayali); la
--                  franja dejaba fuera al pueblo de San Alejandro (a 205 m de la línea con que se
--                  arma) y a 7 caseríos a 122-204 m.
--   tulumayo       de 56,19 a 37,12 km, de 120 a 60 m: la Carta Nacional lo dibuja con sus dos
--                  orillas, a unos 63 m una de otra, y la franja dejaba fuera a Vitoc (106 m) y a
--                  La Esperanza (94 m).
-- El crisnejas también tiene franja de 60 m (su trazo, recortado el 18-12-2026, mide 47,82 km; la
-- línea entera de RJ056 declara 152,52) y se revisó igual: ningún poblado de OpenStreetMap queda
-- entre 60 y 120 m del trazo (Carhuayllo a 19 m, El Tingo a 161 m), así que no lleva mínimo.
-- El largo de un río no dice todo su ancho. rio_cauce.ancho_min_m (nueva) es el ancho mínimo de su
-- franja, en metros a cada lado del trazo, o nulo (el de su largo). Lo pone el cargador desde
-- backend/data/rios/cauces_alias.json (ancho_min_m, con su motivo en ancho_por_que) y la vista usa
-- el mayor de los dos. Las columnas de la vista no cambian: create or replace view no puede
-- cambiarlas y reemplaza las opciones de la vista (por eso se repite security_invoker).
--
-- Aplicar antes de cargar_cauces.py --aplicar: sin la columna, la prueba en seco lo dice y --aplicar
-- no escribe nada. Idempotente: se puede volver a correr. Con psql, en una sola transacción (si la
-- vista fallara no queda la columna sola):
--   psql "$SUPABASE_DB_URL" -1 -v ON_ERROR_STOP=1 -f supabase/migrations/20261222130000_rio_cauce_ancho_min.sql

alter table public.rio_cauce add column if not exists ancho_min_m smallint check (ancho_min_m between 60 and 1000);
comment on column public.rio_cauce.ancho_min_m is
  'Ancho mínimo de la franja de atención, en metros a cada lado del trazo; nulo: el que le toca por su largo. Lo pone backend/mapas/cargar_cauces.py desde backend/data/rios/cauces_alias.json (ancho_min_m, con su motivo en ancho_por_que); rio_cauce_mapa.ancho_m usa el mayor de los dos';

create or replace view public.rio_cauce_mapa with (security_invoker = true) as
select c.rio_ana, c.rio, c.nombre, c.departamento, c.estaciones, c.estaciones_senamhi, c.capa, c.nombre_capa,
       c.km, c.dist_estacion_m, c.nota, c.fuente, c.fuente_url, c.licencia, c.atribucion, c.fecha_fuente, c.ts_carga,
       exists (select 1 from public.rio_vigilado v
                where v.rio_ana = c.rio or v.estacion_ana = any (c.estaciones)) as vigilado,
       st_asgeojson(c.geom_lejos, 5)::json as cauce_lejos,
       st_asgeojson(c.geom, 5)::json as cauce,
       a.ancho_m,
       st_asgeojson(st_simplifypreservetopology(st_buffer(c.geom_lejos::geography, a.ancho_m)::geometry, 0.00005), 5)::json as franja
from public.rio_cauce c
cross join lateral (select greatest(case when c.km < 50 then 60 when c.km < 200 then 120 else 250 end,
                                    coalesce(c.ancho_min_m, 0))::int as ancho_m) a;

revoke all on public.rio_cauce_mapa from anon, authenticated;
grant select on public.rio_cauce_mapa to anon, authenticated;

comment on view public.rio_cauce_mapa is
  'Trazo de los ríos del país en GeoJSON (cauce_lejos ~50 m, cauce ~6 m) y la franja de atención referencial '
  '(franja: banda de ancho_m a cada lado del trazo: 60 m si km < 50, 120 m si km < 200, 250 m si km >= 200, '
  'o rio_cauce.ancho_min_m si es mayor). '
  'La franja no es un mapa de inundación ni sale del relieve: el frontend la muestra solo con el río en alerta o emergencia.';
