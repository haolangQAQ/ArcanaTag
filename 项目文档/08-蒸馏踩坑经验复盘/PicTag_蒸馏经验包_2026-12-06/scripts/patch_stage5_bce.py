import pathlib, re, shutil, time

TS = pathlib.Path('/root/autodl-tmp/train_student.py')
RF = pathlib.Path('/root/autodl-tmp/run_all_fixed.sh')
STAMP = time.strftime('%Y%m%d_%H%M')

# ---------- 1. 备份 ----------
for f in (TS, RF):
    bak = f.with_suffix(f.suffix + f'.bak_{STAMP}')
    shutil.copy2(f, bak)
    print(f"[备份] {bak.name}")

# ---------- 2. 改 loss_d ----------
s = TS.read_text(encoding='utf-8')
old = '        loss_d = 0.70 * ((bce_soft_raw * mask_d).sum() / (mask_d.sum().clamp_min(1.0) * ld.size(0))) + 0.30 * asl_loss(ld, hard, mask_d)'
new = '''        bce_soft = (bce_soft_raw * mask_d).sum() / (ld.size(0) * 100.0)
        bce_hard = (F.binary_cross_entropy_with_logits(ld, hard, reduction="none") * mask_d).sum() / (ld.size(0) * 100.0)
        loss_d = 0.85 * bce_soft + 0.15 * bce_hard'''

if 'bce_hard' in s:
    print("[跳过] loss_d 已是新版")
else:
    assert old in s, "未找到原始 loss_d 语句"
    s = s.replace(old, new)
    TS.write_text(s, encoding='utf-8')
    print("[修改] loss_d -> 标准双 BCE")

s2 = TS.read_text(encoding='utf-8')
for ln in s2.splitlines():
    if 'loss_d = 0.85' in ln or 'bce_soft =' in ln or 'bce_hard =' in ln:
        print("   ", ln.strip())

# ---------- 3. 改 Stage 5 轮数 ----------
lines = RF.read_text(encoding='utf-8').splitlines(keepends=True)
hit = 0
for i, ln in enumerate(lines):
    if 'Student_Distill' in ln:
        before = ln
        ln = ln.replace('--epochs-r1 1 --epochs-r2 4 --epochs-r3 2',
                        '--epochs-r1 1 --epochs-r2 2 --epochs-r3 1')
        if ln != before:
            lines[i] = ln
            hit += 1
            print(f"[修改] run_all_fixed.sh 第 {i+1} 行 epochs -> r1=1 r2=2 r3=1")
if hit:
    RF.write_text(''.join(lines), encoding='utf-8')
else:
    print("[跳过] Stage 5 轮数未变或已修改")
