# PicTag PC 高速精准打标模型国内下载包

本压缩包专为**中国大陆免梯子直连网络环境**制作，所有仓库与镜像配置均以当前主机为基准：
- **CPU**：Intel Core i9-14900HX（24 核 32 线程）
- **内存**：32 GB DDR5-5600
- **显卡**：NVIDIA GeForce RTX 4060 Laptop GPU（8 GB GDDR6，CUDA 12.x / Ada SM 8.9）
- **默认保存目录**：`C:\Users\chx27\Desktop\pictag\pc_models\`

---

## 一、国内直连加速配置（严禁直连原站）

1. **Hugging Face 国内镜像**：
   - `HF_ENDPOINT=https://hf-mirror.com`
   - `HF_HUB_ENABLE_HF_TRANSFER=0`
2. **魔搭 ModelScope**：大体积模型（尤其是 `Qwen3-VL-4B-Instruct-GGUF`、`SigLIP 2`、`DINOv2`）优先走 ModelScope 国内 CDN，失败时自动回退 `hf-mirror.com`。
3. **PyPI 清华源**：`https://pypi.tuna.tsinghua.edu.cn/simple`
4. **PyTorch CUDA 12.4 南京大学源**：`https://mirror.nju.edu.cn/pytorch/whl/cu124`

---

## 二、快速使用步骤

### 方式 A：直接运行批处理（推荐）
1. 将本压缩包解压到任意英文或中文目录（例如 `C:\Users\chx27\Desktop\pictag\pc_download_kit\`）。
2. 在目标 Python 3.10/3.11 虚拟环境中安装 CUDA 版 PyTorch 与国内依赖：
   ```powershell
   pip install torch torchvision --index-url https://mirror.nju.edu.cn/pytorch/whl/cu124
   pip install -r requirements-cn.txt -i https://pypi.tuna.tsinghua.edu.cn/simple
   ```
3. 双击 `一键下载模型_国内直连.bat`，或命令行运行：
   ```powershell
   python download_models_cn.py
   ```
   - 如需连同可选的 PC 长图精搜模型 `siglip2-so400m-patch16-naflex` 一起下：
     ```powershell
     python download_models_cn.py --include-optional
     ```
   - 先演练查看每个仓库最终挑选到的精确文件名（不下载大文件）：
     ```powershell
     python download_models_cn.py --dry-run
     ```

### 方式 B：交给 DeepSeek 执行并核验
把本压缩包里的 `models_manifest.json` 和 `download_models_cn.py` 交给 DeepSeek 执行或按其中规则逐一拉取到 `C:\Users\chx27\Desktop\pictag\pc_models\`，并保留最终生成的 `download_manifest.json` 验收报告。

---

## 三、模型与落盘子目录总表

| 编号 | 模块 | 模型 | 国内源优先级 | 目标子目录 | 说明 / 防踩坑规则 |
| :-: | :--- | :--- | :---: | :--- | :--- |
| 01 | 主力1（二次元） | `cella110n/cl_tagger_v2` | hf-mirror | `cl_tagger_v2/` | 自动列目录取最新 ONNX + 词表，不整仓盲下 |
| 02 | 主力2（画师作品） | `Camais03/camie-tagger-v2` | hf-mirror | `camie_tagger_v2/` | 优先选 refined 版 `.onnx` + `metadata.json` |
| 03 | 主力3（兽人/e621） | `inflatebot/jtp-3-ONNX-akasha` *(备 `AstralFemboy/hydra-3.5-onnx` / `RedRocket/JTP-3`)* | hf-mirror | `jtp3_hydra/` | 若有 `.onnx.data` 必须与 `.onnx` 成对下载 |
| 04 | 疑难兜底 VLM | `Qwen/Qwen3-VL-4B-Instruct-GGUF` | ModelScope 优先 / hf-mirror | `qwen3_vl_4b_gguf/` | **必须成对下齐**：`*Q4_K_M*.gguf` + `mmproj-*.gguf` |
| 05 | 辅助（R18） | `zhangsongbo365/nudenet_onnx` *(备 `vladmandic/nudenet`)* | hf-mirror | `nudenet/` | 只取 `640m.onnx` |
| 06 | 辅助（美学） | `Eugeoter/waifu-scorer-v4-beta` *(备 `v3`)* | hf-mirror | `waifu_scorer_v4/` | 自动检查其依赖骨干并补全至 `backbone/` |
| 07 | 辅助（头部框） | `deepghs/anime_head_detection` | hf-mirror | `anime_head_detect/` | 只取最新版本的 `s` 档目录下 `model.onnx` + `meta.json` |
| 08 | 辅助（人物框） | `deepghs/anime_person_detection` | hf-mirror | `anime_person_detect/` | 只取最新版本的 `m`（或 `s`）档 `model.onnx` + `meta.json` |
| 09 | 辅助（漫画气泡） | `mayocream/comic-text-detector-onnx` *(备 `rikimaruwebsite/comic-text-detector-web`)* | hf-mirror | `comic_text_detector/` | 取仓库内 `.onnx` 文件 |
| 10 | 辅助（中英OCR） | `rapidocr-onnxruntime` (PP-OCRv4) | 清华 PyPI | 随虚拟环境内置 | `pip install rapidocr-onnxruntime` 自带权重 |
| 11 | 辅助（日漫OCR） | `kha-white/manga-ocr-base` | hf-mirror | `manga_ocr/` | 整仓核心权重与分词配置 |
| 12 | 辅助（查重聚类） | `facebook/dinov2-base` | ModelScope / hf-mirror | `dinov2_base/` | `model.safetensors` + config + preprocessor |
| 13 | 语义（手机互通） | `google/siglip2-base-patch16-256` | ModelScope / hf-mirror | `siglip2_base_256/` | 与现版 PicTag Android 1.2.2 向量 100% 互通 |
| 14 | 语义（可选加餐） | `google/siglip2-so400m-patch16-naflex` | ModelScope / hf-mirror | `siglip2_so400m_naflex/` | 原生纵横比长图精搜，带 `--include-optional` 时下载 |

---

## 四、下载完成验收标准

1. 脚本跑完会在 `C:\Users\chx27\Desktop\pictag\pc_models\download_manifest.json` 输出逐项验收状态。
2. 确认所有项状态均为 `ok` 或 `skipped_optional`：
   - 无任何 `0 KB` 文件，无 `.incomplete` / `.tmp` 残留文件；
   - `qwen3_vl_4b_gguf/` 同时包含 `Q4_K_M` 与 `mmproj` 两个 `.gguf`；
   - 存在 `.onnx.data` 的模型必须和 `.onnx` 位于同一目录下。
