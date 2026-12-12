"""Isolated Tkinter file/folder picker subprocess to avoid pywebview COM thread conflicts."""

from __future__ import annotations

import argparse
import json
import sys
import tkinter as tk
from tkinter import filedialog


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["files", "folder", "ptvault", "save_ptvault"], required=True)
    parser.add_argument("--initial-name", default="PicTag_PC打标同步.ptvault")
    args = parser.parse_args()

    root = tk.Tk()
    root.withdraw()
    root.attributes("-topmost", True)
    root.update()

    result: dict[str, object] = {"cancelled": False, "paths": []}
    if args.mode == "files":
        paths = filedialog.askopenfilenames(
            parent=root,
            title="选择电脑上的图片 / GIF / 视频",
            filetypes=[
                ("媒体文件", "*.jpg;*.jpeg;*.png;*.webp;*.bmp;*.jfif;*.tif;*.tiff;*.gif;*.mp4;*.mkv;*.mov;*.webm;*.avi;*.m4v;*.3gp"),
                ("图片文件", "*.jpg;*.jpeg;*.png;*.webp;*.bmp;*.jfif;*.tif;*.tiff;*.gif"),
                ("视频文件", "*.mp4;*.mkv;*.mov;*.webm;*.avi;*.m4v;*.3gp"),
                ("所有文件", "*.*"),
            ],
        )
        list_paths = list(paths) if paths else []
        result = {"cancelled": len(list_paths) == 0, "paths": list_paths}
    elif args.mode == "folder":
        folder = filedialog.askdirectory(parent=root, title="选择包含图片/视频的文件夹", mustexist=True)
        result = {"cancelled": not folder, "paths": [folder] if folder else []}
    elif args.mode == "ptvault":
        fp = filedialog.askopenfilename(
            parent=root,
            title="选择手机导出的 .ptvault 加密备份包",
            filetypes=[("PicTag 加密备份包", "*.ptvault"), ("所有文件", "*.*")],
        )
        result = {"cancelled": not fp, "paths": [fp] if fp else []}
    elif args.mode == "save_ptvault":
        fp = filedialog.asksaveasfilename(
            parent=root,
            title="导出 PicTag 同步归档 (.ptvault)",
            defaultextension=".ptvault",
            initialfile=args.initial_name,
            filetypes=[("PicTag 加密备份包", "*.ptvault")],
        )
        result = {"cancelled": not fp, "paths": [fp] if fp else []}

    root.destroy()
    sys.stdout.buffer.write(json.dumps(result, ensure_ascii=False).encode("utf-8"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
