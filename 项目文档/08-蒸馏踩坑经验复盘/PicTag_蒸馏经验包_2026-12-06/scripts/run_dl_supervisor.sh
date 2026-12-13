#!/bin/bash
# PicTag 极轻下载 supervisor（循环内注入代理，最多重启 5 次）
cd /root/autodl-tmp || exit 1

LOG=/root/autodl-tmp/logs/lowmem_dl.log
STOP=/root/autodl-tmp/logs/.lowmem_stop
PY=/root/miniconda3/bin/python
mkdir -p /root/autodl-tmp/logs

echo "[supervisor] ===== start $(date '+%F %T') pid=$$ =====" >> "$LOG"

MAX_RESTART=5
attempt=0
for i in $(seq 1 $((MAX_RESTART + 1))); do
  if [ "$attempt" -ge "$MAX_RESTART" ] && [ "$i" -gt 1 ]; then
    echo "[supervisor] 已达连续重启上限 ${MAX_RESTART} 次，停止重试等人工介入" >> "$LOG"
    break
  fi
  export MALLOC_ARENA_MAX=2
  source /etc/network_turbo >/dev/null 2>&1 || true
  source /root/autodl-tmp/env.sh >/dev/null 2>&1 || true
  "$PY" -u /root/autodl-tmp/run_lowmem_dl.py \
      --target-total 220000 --workers 6 --max-buckets 400 >> "$LOG" 2>&1
  rc=$?
  echo "[supervisor] attempt=$i exit=$rc $(date '+%F %T')" >> "$LOG"
  if [ -f "$STOP" ]; then
    echo "[supervisor] stop flag present, exit" >> "$LOG"
    break
  fi
  if [ "$rc" -eq 42 ]; then
    echo "[supervisor] RSS 超限主动退出(42)，重置计数后无缝重启" >> "$LOG"
    attempt=0
    sleep 5
    continue
  fi
  if [ "$rc" -eq 0 ]; then
    echo "[supervisor] clean exit" >> "$LOG"
    break
  fi
  attempt=$((attempt + 1))
  sleep 30
done
echo "[supervisor] ===== end $(date '+%F %T') =====" >> "$LOG"
