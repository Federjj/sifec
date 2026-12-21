"""
API de SIFEC — FastAPI asíncrono.

Sirve un snapshot cacheado en Redis (rápido con muchos usuarios); el frontend
sigue leyendo Supabase directo para lo detallado. Es de solo lectura: el refresco
lo hace el worker (tarea refresh_cache), no hay endpoint público para forzarlo.

  GET /health         vivo o no (healthcheck de Railway): no toca Redis ni Supabase
  GET /health/datos   si las fuentes del semáforo están al día (latido de las tareas del worker)
  GET /api/snapshot   el panorama, con las fuentes, `degradado` y `respaldo`
"""
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware

from backend.config import ajustes
from backend.snapshot import get_snapshot, new_redis, salud_datos


@asynccontextmanager
async def lifespan(app: FastAPI):
    # Un solo cliente Redis de larga vida, atado al loop de uvicorn.
    app.state.redis = new_redis()
    try:
        yield
    finally:
        await app.state.redis.aclose()


app = FastAPI(title="SIFEC API", version="0.2.0", lifespan=lifespan)
# CORS solo para la web de SIFEC (SIMPAC_CORS_ORIGENES; por defecto nginx :8080, Vite :5173 y la
# app Android), solo GET: a otro origen el navegador no le entrega la respuesta. La API es de solo
# lectura y los datos son públicos, pero así nadie monta otra web encima de ella sin que se note.
app.add_middleware(
    CORSMiddleware,
    allow_origins=list(ajustes().cors_origenes),
    allow_methods=["GET"],
    allow_headers=["*"],
)


@app.get("/health")
async def health():
    return {"ok": True, "service": "sifec-api"}


@app.get("/health/datos")
async def health_datos():
    """
    {estado: 'ok' | 'degradado', generado_en, servicios, degradado_por}: 'degradado' si ANA, los
    avisos, los avisos hidrológicos o la lluvia de SENAMHI no están al día (snapshot.evaluar_fuentes).
    Siempre 200, también con Supabase caído (estado 'degradado' y 'error'); lee el latido a lo más una
    vez por minuto (snapshot.salud_datos). No es el healthcheck de Railway: ese es /health.
    """
    return await salud_datos()


@app.get("/api/snapshot")
async def snapshot():
    """
    Contexto El Niño + último caudal por estación + alertas vigentes + fuentes (cacheado en Redis). Con
    Supabase caído, el último snapshot guardado con respaldo=true y degradado (snapshot.get_snapshot).
    """
    try:
        return await get_snapshot(client=app.state.redis)
    except httpx.HTTPError as e:
        raise HTTPException(status_code=503, detail="Supabase no disponible y aún no hay snapshot") from e
