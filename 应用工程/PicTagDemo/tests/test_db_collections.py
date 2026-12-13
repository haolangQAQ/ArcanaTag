import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from fastapi.testclient import TestClient

from app import config, db
from app.main import app


class DbCollectionsTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        tmp_path = Path(self.tmp.name)
        self.orig_data = config.DATA_DIR
        self.orig_thumb = config.THUMB_DIR
        self.orig_db = config.DB_PATH
        config.DATA_DIR = tmp_path
        config.THUMB_DIR = tmp_path / "thumbs"
        config.DB_PATH = tmp_path / "test.db"
        db.init_db()

    def tearDown(self) -> None:
        config.DATA_DIR = self.orig_data
        config.THUMB_DIR = self.orig_thumb
        config.DB_PATH = self.orig_db
        self.tmp.cleanup()

    def test_favorites_albums_and_filters(self) -> None:
        db.upsert_image(
            image_id="id1",
            path="C:/tmp/pic1.png",
            filename="pic1.png",
            mime="image/png",
            width=100,
            height=100,
            size_bytes=1024,
            thumb_path="t1.webp",
            media_type="image",
        )
        db.upsert_image(
            image_id="id2",
            path="C:/tmp/vid2.mp4",
            filename="vid2.mp4",
            mime="video/mp4",
            width=1920,
            height=1080,
            size_bytes=20480,
            thumb_path="t2.webp",
            media_type="video",
        )
        db.set_favorite("id1", True)
        db.set_image_albums("id1", ["精选", "cosplay"])
        db.set_image_albums("id2", ["精选"])

        fav_list = db.list_images(fav="yes")
        self.assertEqual([item["id"] for item in fav_list["items"]], ["id1"])
        self.assertTrue(fav_list["items"][0]["favorite"])
        self.assertEqual(fav_list["items"][0]["albums"], ["cosplay", "精选"])

        vid_list = db.list_images(media_type="video")
        self.assertEqual([item["id"] for item in vid_list["items"]], ["id2"])

        album_list = db.list_images(album="精选")
        self.assertEqual(album_list["total"], 2)

        albums = db.get_albums()
        self.assertEqual(albums, [{"name": "精选", "count": 2}, {"name": "cosplay", "count": 1}])
        self.assertEqual(db.stats()["favorites"], 1)

        with self.assertRaises(KeyError):
            db.set_favorite("missing", True)

        client = TestClient(app)
        resp = client.post("/api/images/id2/favorite", json={"favorite": True})
        self.assertEqual(resp.status_code, 200)
        self.assertTrue(resp.json()["favorite"])

        resp2 = client.post("/api/images/id2/albums", json={"albums": ["新收藏夹", "精选"]})
        self.assertEqual(resp2.status_code, 200)
        self.assertEqual(resp2.json()["albums"], ["新收藏夹", "精选"])

        albums_resp = client.get("/api/albums")
        self.assertEqual(albums_resp.status_code, 200)
        names = {a["name"]: a["count"] for a in albums_resp.json()}
        self.assertEqual(names["精选"], 2)
        self.assertEqual(names["新收藏夹"], 1)

        fav_api = client.get("/api/images", params={"fav": "yes", "media_type": "video"})
        self.assertEqual(fav_api.status_code, 200)
        self.assertEqual([it["id"] for it in fav_api.json()["items"]], ["id2"])

        missing_resp = client.post("/api/images/unknown/favorite", json={"favorite": True})
        self.assertEqual(missing_resp.status_code, 404)


if __name__ == "__main__":
    unittest.main()
