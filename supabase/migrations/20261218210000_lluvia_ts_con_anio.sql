-- Reparación de datos: lluvia horaria de SENAMHI guardada sin fecha (19-11-2026 a 18-12-2026).
--
-- Qué pasó: a mediados de noviembre map_red_graf.php de SENAMHI cambió el formato de sus horas de
-- "AAAA/MM/DD - HH" a "DD/MM HH:MM" (sin año, y en algunas estaciones con casillas cada 10 min que
-- llegan vacías). parse_ts no lo entendía y la ingesta guardó las filas con medido_en nulo y una
-- clave ts sin año. La web y el histórico filtran por medido_en, así que las barras de lluvia de
-- 24 h y las series de las estaciones quedaron vacías un mes, y el latido seguía diciendo que todo
-- iba bien. El conector ya entiende los dos formatos (backend/connectors/senamhi.py) y guarda la
-- clave con año; esto arregla lo que ya estaba guardado.
--
-- Qué hace, solo sobre filas con ts "DD/MM HH:MM":
--   1. borra las casillas fuera de la hora en punto sin lluvia ni temperatura (no son datos);
--   2. calcula la hora completa con el año de ts_captura (hora de Lima); si así cae más de 2 días
--      después de la captura, es del año anterior (31/12 leído el 1 de enero);
--   3. si ya existe la fila con la clave nueva (la guardó el conector arreglado), borra la vieja;
--   4. si no, le pone la clave "AAAA/MM/DD - HH" (o con ":MM") y medido_en.
-- Es idempotente y se puede volver a correr: mientras algún worker siga con el código viejo
-- volverá a guardar filas sin año, y una nueva pasada las ordena.

delete from lectura_lluvia
 where ts ~ '^\d{2}/\d{2} \d{2}:\d{2}$'
   and right(ts, 2) <> '00'
   and precip_mm is null
   and temp_c is null;

create temporary table lluvia_ts_arreglo on commit drop as
with c as (
  select id, cod, ts,
         (ts_captura at time zone 'America/Lima') as captura,
         substr(ts, 1, 2)::int as dia, substr(ts, 4, 2)::int as mes,
         substr(ts, 7, 2)::int as hora, substr(ts, 10, 2)::int as minuto
    from lectura_lluvia
   where ts ~ '^\d{2}/\d{2} \d{2}:\d{2}$'
     and substr(ts, 4, 2)::int between 1 and 12
     and substr(ts, 1, 2)::int between 1 and 31
     and substr(ts, 7, 2)::int between 0 and 23
     and substr(ts, 10, 2)::int between 0 and 59
), f as (
  select id, cod, ts,
         case when make_timestamp(extract(year from captura)::int, mes, dia, hora, minuto, 0)
                   > captura + interval '2 days'
              then make_timestamp(extract(year from captura)::int - 1, mes, dia, hora, minuto, 0)
              else make_timestamp(extract(year from captura)::int, mes, dia, hora, minuto, 0)
         end as local
    from c
)
select id, cod, ts,
       to_char(local, 'YYYY/MM/DD - HH24')
         || case when extract(minute from local) <> 0 then to_char(local, ':MI') else '' end as clave,
       (local at time zone 'America/Lima') as medido_en
  from f;

delete from lectura_lluvia l
 using lluvia_ts_arreglo a
 where l.id = a.id
   and exists (select 1 from lectura_lluvia x where x.cod = a.cod and x.ts = a.clave);

update lectura_lluvia l
   set ts = a.clave,
       medido_en = a.medido_en
  from lluvia_ts_arreglo a
 where l.id = a.id;
