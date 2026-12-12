#!/usr/bin/env python3
"""PicTag 云端作业 - 远程执行工具（paramiko）

用法:
    python remote.py exec "nvidia-smi"            # 前台执行，流式输出
    python remote.py detach "bash run.sh"          # 后台执行(nohup)，立即返回
    python remote.py put  local_dir_or_file /root/autodl-tmp/xxx
    python remote.py get  /root/autodl-tmp/out.tar.gz ./out.tar.gz
    python remote.py tail /root/autodl-tmp/logs/train.log 80
    python remote.py stat                          # 快速体检

凭据从同目录 .autodl.json 读取:
    {"host": "...", "port": 12345, "user": "root", "password": "..."}
"""
from __future__ import annotations

import io
import json
import os
import posixpath
import stat as statmod
import sys
import time
from pathlib import Path

import paramiko
from paramiko import SSHClient, AutoAddPolicy, SFTPClient

HERE = Path(__file__).resolve().parent
CONF = HERE / ".autodl.json"


def load_conf() -> dict:
    if not CONF.is_file():
        sys.exit(f"[!] 缺少凭据文件 {CONF}\n    内容格式: {{\"host\":\"...\",\"port\":12345,\"user\":\"root\",\"password\":\"...\"}}")
    cfg = json.loads(CONF.read_text(encoding="utf-8"))
    # 红线 #3：密码只从环境变量 AUTODL_PASS 取，绝不落盘
    pw = os.environ.get("AUTODL_PASS") or cfg.get("password")
    if not pw:
        sys.exit("[!] 未提供密码：请先设置环境变量 AUTODL_PASS")
    cfg["password"] = pw
    return cfg


def connect(cfg: dict) -> SSHClient:
    cli = SSHClient()
    cli.set_missing_host_key_policy(AutoAddPolicy())
    cli.connect(
        hostname=cfg["host"],
        port=int(cfg.get("port", 22)),
        username=cfg.get("user", "root"),
        password=cfg["password"],
        timeout=30,
        banner_timeout=30,
        auth_timeout=30,
        look_for_keys=False,
        allow_agent=False,
    )
    return cli


def stream(cli: SSHClient, cmd: str, timeout: float | None = None) -> int:
    """前台执行并实时打印 stdout/stderr。"""
    chan = cli.get_transport().open_session()
    chan.settimeout(timeout if timeout else None)
    chan.exec_command(cmd)
    stdout, stderr = chan.makefile("rb"), chan.makefile_stderr("rb")
    last = time.time()
    while True:
        got = False
        while chan.recv_ready():
            data = chan.recv(65536)
            sys.stdout.buffer.write(data)
            sys.stdout.flush()
            got = True
        while chan.recv_stderr_ready():
            data = chan.recv_stderr(65536)
            sys.stderr.buffer.write(data)
            sys.stderr.flush()
            got = True
        if not got and chan.exit_status_ready():
            # drain
            while chan.recv_ready():
                sys.stdout.buffer.write(chan.recv(65536))
            while chan.recv_stderr_ready():
                sys.stderr.buffer.write(chan.recv_stderr(65536))
            break
        if not got:
            time.sleep(0.05)
    rc = chan.recv_exit_status()
    chan.close()
    return rc


def put(sftp: SFTPClient, local: Path, remote: str) -> None:
    if local.is_file():
        target = remote
        if remote.endswith("/"):
            target = posixpath.join(remote, local.name)
        sftp.put(str(local), target)
        size = sftp.stat(target).st_size
        assert size == local.stat().st_size, f"上传字节数不符 {size} != {local.stat().st_size}"
        print(f"  ↑ {local.name} -> {target} ({size/1048576:.1f} MB)")
        return
    # directory: walk
    for root, dirs, files in os.walk(local):
        rel = os.path.relpath(root, local)
        rdir = remote if rel == "." else posixpath.join(remote, rel.replace(os.sep, "/"))
        try:
            sftp.stat(rdir)
        except IOError:
            sftp.mkdir(rdir)
        for f in files:
            if f.startswith(".") and f != ".autodl.json":
                continue
            lp = Path(root) / f
            if lp.name == ".autodl.json":
                continue
            sftp.put(str(lp), posixpath.join(rdir, f), confirm=True)
            print(f"  ↑ {posixpath.join(rel.replace(os.sep,'/'), f)} -> {posixpath.join(rdir, f)}")


def get(sftp: SFTPClient, remote: str, local: str) -> None:
    lp = Path(local)
    if lp.is_dir() or local.endswith("/") or local.endswith("\\"):
        lp.mkdir(parents=True, exist_ok=True)
        lp = lp / posixpath.basename(remote)
    lp.parent.mkdir(parents=True, exist_ok=True)
    total = sftp.stat(remote).st_size
    done = [0]

    def cb(transferred, total_):
        pct = transferred * 100.0 / max(total_, 1)
        if pct - done[0] >= 5 or transferred >= total_:
            done[0] = pct
            print(f"  ↓ {pct:5.1f}%  {transferred/1048576:7.1f}/{total_/1048576:.1f} MB", flush=True)

    sftp.get(remote, str(lp), callback=cb)
    print(f"  ✓ {lp}  {lp.stat().st_size/1048576:.1f} MB")


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    action = sys.argv[1]
    args = sys.argv[2:]
    cfg = load_conf()

    if action == "stat":
        cli = connect(cfg)
        cmds = [
            "hostname; uname -a",
            "nvidia-smi --query-gpu=name,memory.total,driver_version --format=csv,noheader",
            "df -h /root /root/autodl-tmp 2>/dev/null | tail -3",
            "python -c 'import torch;print(\"torch\",torch.__version__,torch.version.cuda,torch.cuda.is_available(),torch.cuda.get_device_capability(0) if torch.cuda.is_available() else None)' 2>&1 | tail -2",
            "python -c 'import onnxruntime as o;print(\"ort\",o.__version__,o.get_available_providers())' 2>&1 | tail -2",
            "nproc; free -g | head -2",
        ]
        for c in cmds:
            print(f"\n$ {c}")
            stream(cli, c)
        cli.close()
        return 0

    if action == "exec":
        cli = connect(cfg)
        rc = stream(cli, " ".join(args))
        cli.close()
        return rc

    if action == "detach":
        cli = connect(cfg)
        cmd = " ".join(args)
        wrapped = f"nohup bash -lc {json.dumps(cmd)} > /tmp/detach.log 2>&1 & echo STARTED_PID=$!"
        stream(cli, wrapped)
        cli.close()
        return 0

    if action == "put":
        local, remote = args[0], args[1]
        cli = connect(cfg)
        sftp = cli.open_sftp()
        put(sftp, Path(local), remote)
        sftp.close()
        cli.close()
        return 0

    if action == "get":
        remote, local = args[0], args[1]
        cli = connect(cfg)
        sftp = cli.open_sftp()
        get(sftp, remote, local)
        sftp.close()
        cli.close()
        return 0

    if action == "tail":
        remote, n = args[0], (args[1] if len(args) > 1 else "60")
        cli = connect(cfg)
        stream(cli, f"tail -n {n} {remote}")
        cli.close()
        return 0

    print(f"未知动作: {action}")
    return 2


if __name__ == "__main__":
    sys.exit(main())
