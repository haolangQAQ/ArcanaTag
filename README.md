# PicTag

本地离线二次元/插画智能打标、以图搜图与中文自然语言语义检索工具（支持 Android 与 PC）。

> 当前为私有源码备份仓库（Plan A：仅含源码与文档，不包含私人图库数据、签名证书、虚拟环境、ONNX 模型权重与 APK 安装包）。

## 仓库目录结构

- `PicTagPC/`：PC 端打标服务、推理引擎、Web UI 与手机 USB 同步工具源码
- `PicTagDemo/`：PC 端图库打标与同步 Demo 源码
- `pc_download_kit/`：国内镜像模型下载脚本与清单配置
- 根目录文档：`HANDOFF.md`、`PicTag-v1.2.2-待做交接包.md`、`PicTag-待做项目.txt`、`待做27.txt` 等开发交接文档

> 注：`PicTagAndroid/` 客户端源码当前未在本目录中，后续找到路径后可直接合入本仓库（`.gitignore` 已预先排除 `tools/`、Gradle 缓存、构建产物、模型权重与签名文件）。

## 开源协议声明

- 第三方模型许可说明见 `THIRD_PARTY_LICENSES.md`（其中 `camie_v2_pruned_q8q4.onnx` 遵循 GPL-3.0，公开发布时需作为可选插件拆分至 Releases）。
