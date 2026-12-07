import time
import webbrowser
from pathlib import Path

from fastapi import FastAPI, HTTPException, Query
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from . import config, db
from .scan import job

app = FastAPI(title="图库打标 Demo")

STATIC_DIR = Path(__file__).resolve().parent / "static"
app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")


@app.on_event("startup")
def startup() -> None:
    db.init_db()


class TagBody(BaseModel):
    tag_id: str


class R18Body(BaseModel):
    is_r18: bool


class FavoriteBody(BaseModel):
    favorite: bool


class AlbumsBody(BaseModel):
    albums: list[str]


@app.get("/")
def index() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


@app.get("/api/health")
def health() -> dict:
    return {"ok": True}


@app.get("/api/stats")
def stats() -> dict:
    return db.stats()


@app.get("/api/tags")
def tags() -> list[dict]:
    return db.get_tags()


@app.get("/api/albums")
def albums() -> list[dict]:
    return db.get_albums()


@app.get("/api/images")
def images(
    tags: str = "",
    r18: str = "all",
    q: str = "",
    fav: str = "all",
    media_type: str = "all",
    album: str = "",
    page: int = Query(1, ge=1),
    page_size: int = Query(60, ge=1, le=200),
) -> dict:
    tag_ids = [t for t in tags.split(",") if t]
    return db.list_images(
        tag_ids=tag_ids,
        r18=r18,
        q=q,
        fav=fav,
        media_type=media_type,
        album=album,
        page=page,
        page_size=page_size,
    )


@app.get("/api/images/{image_id}")
def image_detail(image_id: str) -> dict:
    item = db.get_image(image_id)
    if not item:
        raise HTTPException(status_code=404, detail="图片不存在")
    return item


@app.get("/api/thumb/{image_id}")
def thumb(image_id: str) -> FileResponse:
    item = db.get_image_by_id(image_id)
    if not item or not item.get("thumb_path"):
        raise HTTPException(status_code=404, detail="缩略图不存在")
    path = Path(item["thumb_path"])
    if not path.exists():
        raise HTTPException(status_code=404, detail="缩略图文件不存在")
    return FileResponse(path, media_type="image/webp")


@app.get("/api/file/{image_id}")
def original(image_id: str) -> FileResponse:
    item = db.get_image_by_id(image_id)
    if not item:
        raise HTTPException(status_code=404, detail="图片不存在")
    path = Path(item["path"])
    if not path.exists():
        raise HTTPException(status_code=404, detail="原图文件不存在")
    return FileResponse(path, media_type=item.get("mime") or "application/octet-stream")


@app.post("/api/images/{image_id}/tags")
def add_tag(image_id: str, body: TagBody) -> dict:
    try:
        db.add_tag(image_id, body.tag_id)
    except KeyError:
        raise HTTPException(status_code=404, detail="标签不存在")
    return db.get_image(image_id)


@app.delete("/api/images/{image_id}/tags/{tag_id}")
def remove_tag(image_id: str, tag_id: str) -> dict:
    db.remove_tag(image_id, tag_id)
    return db.get_image(image_id)


@app.post("/api/images/{image_id}/r18")
def set_r18(image_id: str, body: R18Body) -> dict:
    db.set_r18_manual(image_id, body.is_r18)
    return db.get_image(image_id)


@app.post("/api/images/{image_id}/favorite")
def set_favorite(image_id: str, body: FavoriteBody) -> dict:
    try:
        db.set_favorite(image_id, body.favorite)
    except KeyError:
        raise HTTPException(status_code=404, detail="图片不存在")
    return db.get_image(image_id)


@app.post("/api/images/{image_id}/albums")
def set_albums(image_id: str, body: AlbumsBody) -> dict:
    try:
        db.set_image_albums(image_id, body.albums)
    except KeyError:
        raise HTTPException(status_code=404, detail="图片不存在")
    return db.get_image(image_id)


@app.post("/api/scan")
def start_scan(
    limit: int | None = Query(None, ge=1, le=100000),
    force: bool = False,
) -> dict:
    started = job.start(limit=limit, force=force)
    return {"started": started, **job.status()}


@app.get("/api/scan/status")
def scan_status() -> dict:
    return job.status()


if __name__ == "__main__":
    def _open_browser() -> None:
        time.sleep(1.8)
        webbrowser.open(f"http://{config.HOST}:{config.PORT}")

    import threading
    import uvicorn

    threading.Thread(target=_open_browser, daemon=True).start()
    uvicorn.run(app, host=config.HOST, port=config.PORT, log_level="info")
