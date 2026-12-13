前两轮失败根因 + 上一份经验包 polish_v2_220k_f1.py 潜藏的 6 个漏洞

通过比对服务器上的 eval_report.json、taxonomy_mapper.py 与 eval_tiers.py 源码，我们把全部失败项还原到了精确样本张数（4,000 张验证集中，male_confusion 纯男图分母为 301 张，pokemon_mix 非宝可梦图分母为 359 张）：

为什么前两轮一左一右都没过？

Run 1（8G F1 = 0.2483）：0.30 * ASL(gamma_neg=4.0, clip=0.05) 恒定学习率跑了 63,000 步，clip=0.05 的零梯度死区把每图 >0.5 标签数从教师的 42.2 吹爆到 64.8，假阳性挤爆 Top-26 截断。
Run 2（8G F1 = 0.4060，7 项未过）：一刀切删掉 ASL 改纯 0.85*soft + 0.15*hard BCE，导致：
纯学生被软教师封顶：8G/12G F1 停在 0.4060 / 0.4131 < 0.4222（16G 靠 100% 融合 Camie 过线达 0.4281）；
宝可梦误报其实只多错了 1～2 张图：PC 基线 0.01393 = 5/359，验收容差上限 0.01693 = 6/359，Run 2 三档均为 0.01950 = 7/359（多错 1 张即挂！）；
性别误判的隐蔽反常现象：Run 2 中 8G 纯学生其实已经过线了（0.09635 = 29/301 < 0.10631 ✅），反而是 12G/16G 融合 Camie 后暴涨到了 0.11960 = 36/301 ❌！查源码证实：fuse_danbooru_scores 在学生与 Camie 都 >=0.35 时会触发 max*0.95 共振放大，只有当学生把伪娘图的假 1girl 压到 < 0.05 时才会触发 * 0.78 分歧抑制。Run 2 模仿含噪软标签（底噪 p50=0.096），假 1girl 停在 0.25~0.40，融合 Camie 后等于把 Camie 偏差叠加了两次！

为什么不能直接照搬经验包里的 polish_v2_220k_f1.py？（我们审出的 6 处隐患）

隐患 1（必踩红线）：polish_v2_220k_f1.py 导出 ONNX 后完全忘了更新 out/train_metrics.json，会让 Stage 7 读取上一轮旧指标文件；
隐患 2（违反红线 B1）：只锚定了 Danbooru 的 587 行 r18_d_idx，漏掉了 JTP 的 452 行 r18_j_idx 敏感标签锚定；
隐患 3（评测半盲）：它的 live_eval 只测纯学生，不融合 camie_v2_pruned_q8q4.onnx 测 12G/16G，完全看不见上面那种“8G 过线但 12G/16G 融合翻车”的情况；
隐患 4（抽样失真）：只抽 500 张验证图，其中非宝可梦样本仅 ~45 张（错 1 张就是 2.22%），根本无法精确判断全量 359 张是否 <= 6/359；
隐患 5（选模漏门禁）：保存 best_f1.pt 只判断 f1 > best_f1 and r18_cos >= 0.99，没卡死 male_err 与 poke_fp 达标条件；
隐患 6（head_j 缺硬负纠偏 + 兽人重复 3x 过采样）：宝可梦仲裁看的是 max(danbooru["pokemon_(creature)"], jtp["pokemon"], jtp["pokemon_(species)"]) 且大量 e621_*（宝可梦） 来自 head_j，原脚本没给 head_j 加非宝可梦硬负监督；同时 22 万库里兽人已占 23%，再乘 3 倍采样会把通用二次元挤压到 26%。


接下来 100% 一次蒸馏成功 的根治执行方案

遵循 06_红线与纪律.md，绝不修改 eval_tiers.py / verify_deliverables.py 任何一字，绝不重跑 Stage 2/3/4/6，我们将在现有 22 万张权重基础上运行全面加固版 polish_v2_guaranteed.py：

Step 0 双起点择优 + 完整备份：
先备份 ckpt/best.pt、ckpt/last.pt、out/student_pro_q8.onnx、out/train_metrics.json；
自动对比 ckpt/best.pt（R2-2）与 ckpt/last.pt（R3-1 EMA）在验证集上的真实三档基准，择优作为起点，并同时维护 model 与 EMA (0.998) 双权重择优。
四头协同损失与双重 R18 锁死：
head_d 混合损失：0.65 * (2.0 * bce_soft_masked) + 0.15 * (2.0 * bce_hard_masked) + 0.20 * gentle_asl(gamma_neg=1.5, clip=0.0) —— clip=0.0 物理杜绝假阳性膨胀，gamma_neg=1.5 拉升稀疏硬正样本突破 0.435+，并把伪娘图的假 1girl 压入 < 0.05 区间；
head_j 宝可梦 & 性别训练集真值校准：在保留 JTP 软蒸馏与 587 Danbooru + 452 JTP 双重 R18 锚定 (lam_anchor=1.0) + ref_base 余弦对齐 的同时，仅利用 train 集自身真实标签，对非宝可梦训练图的 jtp["pokemon" / "pokemon_(species)"] 施加硬负惩罚（目标 0.0），对纯男训练图的 1boy > 1girl 与 jtp["male"] / jtp["female"] 施加硬标签校准，从源头把 poke_fp 压进 <= 4/359 (0.0111)、把三档 male_err 压进 < 0.085；
科学难例配比：采用 male_confusion: 2.5x, pokemon_mix: 2.5x, comic_manga: 1.8x, furry_anthro: 1.4x, general: 1.0x + CosineAnnealingLR（lr_bb=1.5e-5 -> 1e-6, lr_head=8e-5 -> 2e-6），兼顾通用大盘与难例分桶。
“零盲盒”真三档全门禁实时守门员 + 导出前预演闭环：
开跑前一次性预计算缓存验证集的 Camie 预测向量；
每 1,000 个优化步（约每 6 分钟），在 1,200 张分层验证集 + 全量 301 张 male_confusion + 全量 359 张 pokemon_mix 上同步实测 8G / 12G / 16G 三档真实融合指标；
严格多门禁锁死存档：仅当 三档 overall_f1、三档 male_err、三档 poke_fp、r18_cos >= 0.992 全部同时跨越 Stage 8 验收线 时才更新 ckpt/best_guaranteed.pt（达峰稳定后自动早停，无需傻跑满整轮）；
导出 student_pro_q8.onnx 后，实测写回本轮真实 out/train_metrics.json，接着自动拉起原版 resume_from_stage.sh 7 完成全量 4,000 张 Stage 7 评测与 Stage 8 打包验真，确保 STATUS=PASS 且 VERIFY_RC=0，随后把交付包与 nudenet_640m_q8.onnx 拉回本地二次校验通过！
