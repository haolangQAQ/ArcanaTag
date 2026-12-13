import json, sys
import numpy as np
import torch
import onnxruntime as ort
import pyarrow.parquet as pq
from pathlib import Path
from PIL import Image

sys.path.insert(0, '/root/autodl-tmp')
from train_student import StudentPro, load_strict_backbone

BASE = Path('/root/autodl-tmp')
spec = json.loads((BASE / 'pictag_distill/pk/spec/required_tag_lists.json').read_text())
d_tags = spec['danbooru_tags']
j_tags = spec['jtp_tags']
d_names = [t['tag'] for t in d_tags]
wd_pairs = [(int(t['wd_idx']), int(t['index'])) for t in d_tags if t.get('wd_idx') is not None]

idx = pq.read_table(BASE / 'cache/index.parquet').to_pandas()
va = idx.index[idx['split'] == 'val'].to_numpy()[:16]
F_pc = np.load(BASE / 'cache/danbooru_fused.npy', mmap_mode='r')[va].astype(np.float32)

imgs = []
for p in idx.iloc[va]['path']:
    with Image.open(p) as im:
        im = im.convert('RGB')
        w, h = im.size
        s = 448.0 / max(w, h, 1)
        im = im.resize((max(1, int(round(w * s))), max(1, int(round(h * s)))), Image.BILINEAR)
        c = Image.new('RGB', (448, 448), (255, 255, 255))
        c.paste(im, ((448 - im.width) // 2, (448 - im.height) // 2))
        imgs.append((np.asarray(c, np.float32) / 255.0).transpose(2, 0, 1))
x_np = np.stack(imgs)
print(f"[数据] val 样本 {len(imgs)} 张, shape={x_np.shape}", flush=True)


def cos_rows(A, B):
    return np.mean([np.dot(a, b) / (np.linalg.norm(a) * np.linalg.norm(b) + 1e-8) for a, b in zip(A, B)])


# 1. 导出的 ONNX
sess = ort.InferenceSession(str(BASE / 'out/student_pro_q8.onnx'), providers=['CPUExecutionProvider'])
print("[ONNX] inputs:", [(i.name, i.shape) for i in sess.get_inputs()], flush=True)
print("[ONNX] outputs:", [o.name for o in sess.get_outputs()], flush=True)
d_onnx = sess.run(['danbooru_probs'], {'pixel_values': x_np})[0]
print(f"[ONNX] mean_max={d_onnx.max(1).mean():.3f}, n>0.35={(d_onnx>0.35).sum(1).mean():.1f}, "
      f"cos_vs_PC={cos_rows(d_onnx, F_pc):.4f}", flush=True)
print("[ONNX img0 top5]:", [(d_names[i], round(float(d_onnx[0, i]), 3))
                            for i in np.argsort(-d_onnx[0])[:5]], flush=True)
print("[PC   img0 top5]:", [(d_names[i], round(float(F_pc[0, i]), 3))
                            for i in np.argsort(-F_pc[0])[:5]], flush=True)

# 2. best.pt 的 model / ema
bb, cfg = load_strict_backbone('wd_swinv2')
m = StudentPro(bb, int(cfg.get('num_features', 1024)), len(d_tags), len(j_tags), wd_pairs).cuda().eval()
ck = torch.load(BASE / 'ckpt/best.pt', map_location='cuda', weights_only=False)
print("[ckpt] keys:", list(ck.keys())[:8], flush=True)

for key in ('model', 'ema'):
    if key not in ck:
        print(f"[best.pt:{key}] 不存在", flush=True)
        continue
    m.load_state_dict(ck[key])
    with torch.inference_mode():
        out = m(torch.from_numpy(x_np).cuda())
        d_pt = torch.sigmoid(out[0]).cpu().numpy()
    print(f"[best.pt:{key}] mean_max={d_pt.max(1).mean():.3f}, "
          f"n>0.35={(d_pt>0.35).sum(1).mean():.1f}, cos_vs_PC={cos_rows(d_pt, F_pc):.4f}", flush=True)
    print(f"[best.pt:{key} img0 top5]:", [(d_names[i], round(float(d_pt[0, i]), 3))
                                          for i in np.argsort(-d_pt[0])[:5]], flush=True)
