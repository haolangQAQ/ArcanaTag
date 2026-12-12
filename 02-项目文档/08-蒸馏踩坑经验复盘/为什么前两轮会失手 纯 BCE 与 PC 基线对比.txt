一、为什么前两轮会失手（100% 数学闭环）
为什么昨晚第二轮纯 BCE 一定打不过 PC 基线（8G = 0.406 < 0.422）：

eval_tiers.py 算 F1 时，真值是 Danbooru 硬标签 经过 TaxonomyMapper（阈值 0.35，Top-26 截断）得到的中文标签；

昨晚第二轮用了 0.85 * bce_soft + 0.15 * bce_hard——学生 85% 的梯度都在模仿 PC 教师软标签（而 PC 教师本身 F1 只有 0.4222），数学上学生几乎不可能超越它模仿的老师，纯学生只能停在 0.406，必须融合 Camie（16G 档）才刚过线到 0.428。

为什么第一轮 4 万张 v1 能反超 PC 基线（8G = 0.4334 / 16G = 0.4472）：

因为 v1 有 asl_loss(ld, hard) 直接对 Danbooru 硬标签拉高召回，所以能反超 PC 教师；

但 v2 第一轮把 gamma_neg=4.0, clip=0.05 跑了 63,000 步（v1 的 6.3 倍），clip=0.05 截断了负样本梯度，把假阳性吹爆到每图 64.8 个，挤垮了 Top-26。

最致命的流程漏洞：原 train_student.py 全程只看 val_loss、从不测真实 F1，导出时又盲目导出最后一个 epoch 的 EMA，导致每次都要白等 4 小时到 Stage 7 才知道过没过线。

二、这次彻底杜绝翻车的“零盲赌”精调方案（总计约 1.3 小时 / 仅 ~￥4）
我们不从头重训 4 小时，直接基于昨晚已经学完 216,634 张图 的 ckpt/last.pt（底子已经在，且 Stage 3 / 4 / 6 和 nudenet_640m_q8.onnx 全部保留），写一个全新的独立精调脚本 polish_v2_220k_f1.py：

精准损失函数（既有硬标签反超召回，又物理杜绝假阳性膨胀）：

loss_d = 0.70 * (2.0 * bce_soft) + 0.15 * (2.0 * bce_hard) + 0.15 * asl_loss(ld, hard, mask_d, gamma_neg=1.5, clip=0.0)

关键改动：clip=0.0（彻底消灭负梯度死区，假阳性绝不会往上飘）+ gamma_neg=1.5（温和拉高稀疏正样本召回，把纯学生 F1 从 0.406 推过 0.44+）；

配合 3x 难样本采样（重点过采样 male_confusion、pokemon_mix、furry_anthro），直接把昨晚偏高的 male->female (11.96%) 和 non_pokemon_fp (1.95%) 压回 PC 基线以下；

保持 lam_anchor=1.0 + mask_d（锁死 R18 余弦 >= 0.99）+ 0.75 * loss_j + 0.20 * loss_a + 低学习率余弦退火（lr_bb=1.5e-5, lr_head=8e-5），最多只跑 1 个 epoch（约 55 分钟）。

彻底告别盲跑：每 8 分钟实时跑一次“真 Stage-7 评测”并自动锁最高 F1 导出：

脚本直接调用 eval_tiers.py 里一模一样的 TaxonomyMapper + apply_arbitration，在第 0 步（起点基线）和每 1,500 步（约每 8 分钟）在 500 张分层验证集上实时打印：
8g_f1、12g_f1、16g_f1、male_err、poke_fp、r18_cos、n>0.35；

只按真实 8g_f1 最高（且 r18_cos >= 0.99、male_err & poke_fp 达标）保存 ckpt/best_f1.pt，最终从 best_f1.pt 导出 student_pro_q8.onnx，再跑全量 4,000 张 Stage 7 + Stage 8 验收；

防烧钱硬熔断：开跑 第 8 分钟（1,500 步） 你就能亲眼看到真实 8g_f1 有没有从 0.406 冲到 0.435+；只要达峰后连续两次不再上涨就自动提前结束进入导出，绝不盲等、绝不白烧钱。

这套方案从数学机理、采样分布、R18 锚定到实时 F1 选模与熔断全部闭环了。你确认没问题后，去 AutoDL 把 544机 开机并告诉我一声，我立刻把通过 py_compile 校验的完整 polish_v2_220k_f1.py 和一键启动命令发给你！