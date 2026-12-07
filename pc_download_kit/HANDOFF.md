## 0. 20:22 最终状态更新（优先读这段）
- 批2 已全部完成（job pwsh-600f0beabe2747a0，failures=0）：nudenet、waifu、comic_text_detector、manga_ocr 均下完。
- 已删除 camie_tagger_v2\.cache 缓存（64MB 旧 .incomplete），当前无 0 字节文件、无 .part/.incomplete/.tmp/.lock 残留（make_manifest.py 报 problems: 0）。
- 最终清单：47 个文件，11.13 GB，已写入 `pc_models\download_manifest.json`。
- torch CUDA 12.4 重装 job（pwsh-c8de655376654574）以 exit code 4294967295 异常终止，venv 仍是 torch 2.15.0+cpu，需接手方重跑：
  `& "C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe" -m pip install "torch==2.5.1+cu124" "torchvision==0.20.1+cu124" --index-url https://mirror.nju.edu.cn/pytorch/whl/cu124`
  （venv 为 Python 3.12.13，pip 选 cp312 wheel；nju 实测约 1MB/s，2.5GB 约 40 分钟）
- 另发现 venv 缺 requirements 包：`rapidocr_onnxruntime`、`transformers` 未装上；onnxruntime 现为 1.24.4 CPU 版（providers 只有 Dml/CPU）。torch 装完后需补：
  `-m pip install -r requirements-cn.txt -i https://pypi.tuna.tsinghua.edu.cn/simple`
- cl_tagger_v2 仍为 gated，无 token 未下载，保持 v1（cl_tagger_1_02 1.33GB）。
# PicTag PC 妯″瀷鍥藉唴鐩磋繛涓嬭浇 鈥?宸ヤ綔浜ゆ帴

鐢熸垚鏃堕棿锛?026-12-01 20:15锛圓sia/Shanghai锛?浜ゆ帴浜猴細DSH lead agent
鐩爣鏈哄櫒锛歐indows 11 / i9-14900HX / 32GB / RTX 4060 Laptop 8GB锛屼腑鍥藉ぇ闄嗙洿杩烇紙鏃?VPN锛?
## 1. 浠诲姟鐩爣
鎶?PicTag PC 鎵撴爣鎵€闇€鍏ㄥ妯″瀷涓嬭浇鍒帮細
`C:\Users\chx27\Desktop\pictag\pc_models\`
纭€ц姹傦細
- 涓嶇洿杩?huggingface.co / github.com / PyPI 瀹樻柟婧愶紱HF 寮哄埗 `HF_ENDPOINT=https://hf-mirror.com`銆乣HF_HUB_ENABLE_HF_TRANSFER=0`
- 澶ф枃浠朵紭鍏?ModelScope锛屽け璐ュ洖閫€ hf-mirror
- pip 鐢ㄦ竻鍗庢簮锛汸yTorch CUDA 12.4 鐢ㄥ崡浜ぇ瀛﹂暅鍍?- 涓ョ鏁翠粨涓嬭浇鍘嗗彶鐗堟湰锛氬彧鍙栨竻鍗曟寚瀹氱増鏈?ONNX + meta/璇嶈〃 json锛沗.onnx` 涓?`.onnx.data` 蹇呴』鎴愬
- Qwen3-VL 蹇呴』 Q4_K_M.gguf + mmproj-*.gguf
- waifu-scorer-v4-beta 闇€琛ュ叏瑙嗚楠ㄥ共鍒?`backbone/`
- RapidOCR 闅?requirements-cn.txt 瑁呰繘铏氭嫙鐜
- 瀹屾垚鍚庢棤 0KB / .incomplete / .tmp 娈嬬暀锛屼骇鍑?download_manifest.json 骞舵眹鎶ュ悇瀛愮洰褰曞ぇ灏?
## 2. 鍏抽敭璺緞锛堟敞鎰忥細鏈満 Desktop 瀹為檯鏄犲皠鍒?D:\PicTagArchive锛?- 妯″瀷鏍圭洰褰曪細`C:\Users\chx27\Desktop\pictag\pc_models\`锛? `D:\PicTagArchive\pictag\pc_models\`锛?- 涓嬭浇濂椾欢锛歚C:\Users\chx27\Desktop\pictag\pc_download_kit\`
- 涓讳笅杞藉櫒锛歚fetch_exact.ps1`锛堢簿纭枃浠舵竻鍗?+ curl锛屽惈澶у皬鏍￠獙涓庢柇鐐圭画浼狅級
- 娓呭崟鐢熸垚锛歚make_manifest.py`
- 鏃ュ織锛歚pc_models\fetch_exact.log`
- 褰撳墠娓呭崟锛歚pc_models\download_manifest.json`

## 3. 褰撳墠杩涘害锛堟埅鑷?20:15锛?宸插畬鎴愶紙ModelScope 绮剧‘鏂囦欢锛岄€熷害绾?7MB/s锛夛細
| 鐩綍 | 澶у皬 | 鍐呭 |
|---|---|---|
| jtp3_hydra | 1.87 GB | jtp-3-hydra-fp32.onnx + .onnx.data + tags.csv |
| qwen3_vl_4b_gguf | 3.10 GB | Qwen3VL-4B-Instruct-Q4_K_M.gguf銆乵mproj-...-F16.gguf銆丷EADME |
| waifu_scorer_v4 | 1.60 GB | model.safetensors + backbone/锛圕LIP-L 鍏ㄥ锛?|
| siglip2_base_256 | 1.43 GB | model.safetensors + config/tokenizer |
| dinov2_base | 330 MB | model.safetensors + config/preprocessor |
| anime_person_detect | 98.7 MB | person_detect_v1_m/model.onnx + 3 涓?json |
| anime_head_detect | 36.1 MB | head_detect_v2.0_s_yv11/model.onnx + 3 涓?json |
| camie_tagger_v2 | 752 MB | camie-tagger-v2.onnx锛堝畬鏁?788,983,561 瀛楄妭锛? metadata |
| cl_tagger_v2 | 1.33 GB | 瀹炰负 cl_tagger_1_02 v1 妯″瀷锛坴2 鏃犳硶涓嬭浇锛岃绗?5 鑺傦級 |

鍚堣 37 涓枃浠?10.53 GB锛坉ownload_manifest.json 宸茬敓鎴愶紝鍚€愭枃浠舵竻鍗曚笌鐩綍姹囨€伙級銆?
杩涜涓細鍚庡彴 job `pwsh-600f0beabe2747a0`锛屼笅杞?hf-mirror 鍓╀綑 4 椤癸細
- nudenet / 640m.onnx锛?03,538,690 B锛?- waifu_scorer_v4 / model.safetensors锛?1,219,340 B锛? README
- comic_text_detector / comic-text-detector.onnx锛?4,669,756 B锛?- manga_ocr / pytorch_model.bin锛?44,135,475 B锛? config 绛?5 涓皬鏂囦欢
绾?0.65 GB锛宧f-mirror 瀹炴祴绾?285 KB/s锛岄璁?35鈥?0 鍒嗛挓銆傛棩蹇楄 `fetch_exact.log`銆?
## 4. 宸插畬鎴愮殑鐜宸ヤ綔
- 鐙珛 venv锛歚C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe`锛堝嬁鐢?PATH 閲岀殑 WindowsApps python 鍗犱綅锛?- 宸茶 pip 鍖咃紙娓呭崕婧愶級锛歳equirements-cn.txt 鍏ㄩ儴 + rapidocr-onnxruntime锛圥P-OCRv4锛? onnxruntime-gpu 1.28.0 + numpy 2.4.4 + protobuf 7.35.1 + oss2
- torch 浠嶆槸 CPU 鐗?2.15.0锛歚pip install torch torchvision --index-url https://mirror.nju.edu.cn/pytorch/whl/cu124` 鐨?job `pwsh-67b248a586d04f6c` 杩愯涓絾闀挎椂闂存棤杈撳嚭锛岄渶瑕侀噸鏂版牳瀵?nju 闀滃儚鍙敤鎬э紙涔熷彲鎹?`https://mirror.sjtu.edu.cn/pytorch-wheels/cu124` 鎴?`https://mirrors.aliyun.com/pytorch-wheels/cu124`锛?
## 5. 闃诲椤癸細cl_tagger_v2锛圚F gated锛?- `cella110n/cl_tagger_v2` 鐨?`gated="auto"`锛沨f-mirror 涓?README 鍙锛屼絾 `v2_01a/model.onnx`銆乣model.onnx.data`銆乣model_metadata.json`銆乣model_vocabulary.json` 鍏ㄩ儴 **403**锛沘ifasthub.com 杩斿洖 **401**锛堥渶 HF token锛夛紱ModelScope 鏃犳浠撳簱锛汬F 鐩磋繛瓒呮椂锛堣澧欙級銆?- 宸茬‘璁?v2 浠撳簱缁撴瀯锛堜袱涓増鏈簩閫変竴锛屽彇鏈€鏂?v2_01a锛夛細
  - `v2_01a/model.onnx` + `v2_01a/model.onnx.data`锛堟垚瀵癸紝涓绘枃浠跺緢灏忥紝鏉冮噸鍦?.data锛?  - `v2_01a/model_metadata.json`銆乣v2_01a/model_vocabulary.json`銆乣v2_01a/model_ood_ref.npz`銆乣v2_01a/model_tag_metrics.npz`
  - 鍙︽湁 `v2_01a/model_split_files/`锛坧art0/part1 涓?manifest.json锛夛紝涓€鑸笉闇€瑕?- 鐜扮姸锛氬厛鐢?`cl_tagger_1_02/model_optimized.onnx`锛?.33 GB锛屽畬鏁达級椤朵笂锛宍tag_mapping.json` 涔熷凡涓嬨€?- 鎷垮埌 HF read token 鍚庣殑鍋氭硶锛?  ```
  $env:HF_ENDPOINT="https://hf-mirror.com"
  $env:HF_HUB_DISABLE_XET="1"
  hf download cella110n/cl_tagger_v2 --include "v2_01a/*" --local-dir <鐩爣>
  ```
  鎴?curl 甯?`-H "Authorization: Bearer <token>"` 涓?`https://hf-mirror.com/cella110n/cl_tagger_v2/resolve/main/v2_01a/...`銆?
## 6. 鏈畬鎴?/ 寰呯‘璁?1. 绛夋壒2 4 椤逛笅瀹?鈫?閲嶈窇 `make_manifest.py` 鐢熸垚鏈€缁堟竻鍗曘€?2. 娓呯悊 `camie_tagger_v2\.cache`锛堝惈 64MB 鏃?.incomplete锛変笌鎵€鏈?`.part`/`.lock`銆?3. cl_tagger_v2锛堣绗?5 鑺傦紱鏃?token 灏变繚鎸?v1锛夈€?4. torch CUDA 12.4 瀹夎锛堣绗?4 鑺傦級銆?5. 鍙€?`siglip2-so400m-patch16-naflex` 鏈笅杞斤紙绾?1.5 GB锛屾寜鐢ㄦ埛瑕佹眰榛樿涓嶄笅锛岄櫎闈?`-IncludeOptional`锛夈€?
## 7. 鎶€鏈鐐癸紙缁欐帴鎵嬬殑 AI锛?- hf-mirror 瀵硅繖浜涗粨搴撳叏閮?302 鍒?`cas-bridge.xethub.hf.co`锛堝澶?CloudFront锛夛紝瀹炴祴绾?285 KB/s锛沗huggingface_hub` 2.5.0 榛樿 Xet 瀹㈡埛绔細鍗℃锛屽繀椤?`HF_HUB_DISABLE_XET=1`锛屼笖鐢?curl 鐩翠笅鏇寸ǔ銆?- ModelScope 绮剧‘鍗曟枃浠朵笅杞?URL锛歚https://www.modelscope.cn/api/v1/models/{repo}/repo?Revision=master&FilePath={urlencoded path}`锛屽疄娴?7MB/s銆?- 鑴氭湰杩愯鏂瑰紡锛堟墽琛岀瓥鐣ラ檺鍒讹紝蹇呴』 Bypass锛夛細
  `powershell -NoProfile -ExecutionPolicy Bypass -File "C:\Users\chx27\Desktop\pictag\pc_download_kit\fetch_exact.ps1" -Root "C:\Users\chx27\Desktop\pictag\pc_models" -Only "..."`锛坄-Only` 閫楀彿鍒嗛殧妯″瀷 key锛?- 宸查獙璇佸叏閮ㄦ枃浠跺ぇ灏忓尮閰嶆竻鍗曪紝鏃?0 瀛楄妭鏈夋晥鏂囦欢锛堝敮涓€娈嬬暀鏄笅杞戒腑鐨?.part锛夈€?
## 8. 楠岃瘉鏂规硶
```powershell
# 1) 鏌ョ湅娓呭崟
Get-Content "C:\Users\chx27\Desktop\pictag\pc_models\download_manifest.json" | ConvertFrom-Json | Select file_count,total_human
# 2) 妫€鏌ユ畫鐣欙紙搴斾负绌猴級
Get-ChildItem "C:\Users\chx27\Desktop\pictag\pc_models" -Recurse -File -Include *.incomplete,*.part,*.tmp,*.lock
# 3) 閲嶇畻娓呭崟涓庢畫鐣?& "C:\Users\chx27\Desktop\pictag\PicTagDemo\.venv\Scripts\python.exe" "C:\Users\chx27\Desktop\pictag\pc_download_kit\make_manifest.py"
```

