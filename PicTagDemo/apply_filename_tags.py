import sys
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))

from app import db  # noqa: E402
from app.scan import _filename_tags, iter_media_files  # noqa: E402


def main() -> None:
    db.init_db()
    total = 0
    added = 0
    white_sport_fixed = 0

    for path, _media_type in iter_media_files():
        row = db.get_image_by_path(str(path.resolve()))
        if not row:
            continue
        total += 1

        tags = _filename_tags(path)
        if tags:
            db.merge_auto_tags(row["id"], tags)
            added += len(tags)

        item = db.get_image(row["id"])
        tag_ids = {tag["id"] for tag in item["tags"]}
        if "white_pantyhose" in tag_ids and "sport_leggings" in tag_ids:
            db.delete_auto_tag(row["id"], "white_pantyhose")
            white_sport_fixed += 1

    print(
        f"scanned={total} filename_tag_hits={added} "
        f"white_sport_fixed={white_sport_fixed}"
    )


if __name__ == "__main__":
    main()
