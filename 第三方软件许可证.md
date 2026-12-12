# PicTag Distilled & Mobile Models - Third-Party Licenses

| Deliverable File | Derived From (Upstream Repo) | License | Redistribution Notes |
|---|---|---|---|
| `student_pro_q8.onnx` | `SmilingWolf/wd-swinv2-tagger-v3` or `wd-convnext-tagger-v3` (Apache-2.0) distilled from `cella110n/cl_tagger` (`cl_tagger_1_02`, Apache-2.0), `RedRocket/JTP-3` (`inflatebot/jtp-3-ONNX-akasha`, Apache-2.0), `Eugeoter/waifu-scorer-v4-beta` (Apache-2.0), `deepghs/danbooru2024-sfw` | **Apache-2.0** | `cella110n/cl_tagger_v2` (custom restrictive license) was **strictly excluded**. Free for open-source distribution with attribution. |
| `anime_head_yv11s_q8.onnx` | `deepghs/anime_head_detection` (`head_detect_v2.0_s_yv11`) | **MIT** | Permissive open-source license. |
| `dinov2_small_q8.onnx` | `facebook/dinov2-small` | **Apache-2.0** | Permissive open-source license. |
| `semantic_vision_q8.onnx`, `semantic_text_q8.onnx`, `semantic_vocab.txt` | `OFA-Sys/chinese-clip-vit-base-patch16` | **Apache-2.0** | Fine-tuned with LoRA on SFW Chinese taxonomy captions. |
| `camie_v2_pruned_q8q4.onnx` *(modular plug-in)* | `Camais03/camie-tagger-v2` | **GPL-3.0** | Standalone plug-in file; include GPL-3.0 terms when bundling or omit for non-GPL builds. |
