package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object AppLegalContent {
    const val GITHUB_URL = "https://github.com/haolangQAQ/ArcanaTag"
    const val GITHUB_STAR_TITLE = "觉得好用就给我点个 Star 吧！"

    const val TRANSLATE_SAFETY_NOTICE =
        "安全审查说明与免责声明：\n" +
            "1. 内置离线模型保留了基座安全对齐策略，遇到敏感或 R18 台词（尤其是英文）可能触发拒答或无法翻译，软件已自动拦截拒答语。\n" +
            "2. 国内及海外实名商业视觉 API 均带有严格的内容安全审核，向商业 API 发送 R18 或敏感原图可能触发审核拦截，高频触发存在限流、禁用 Key 甚至封号风险；敏感内容建议优先使用本机离线模型，或在电脑部署本机 Ollama / LM Studio 开源视觉模型。\n" +
            "3. 本软件仅提供本地接口调用工具，不代理、不存储任何密钥与图片数据；使用第三方 API 产生的费用、审核拦截、账号风控或合规责任均由用户自行承担，作者不承担任何连带责任。"

    const val ABOUT_DISCLAIMER =
        "免责声明：ArcanaTag 为本地离线加密图库与开源学习研究工具。本软件不提供、不存储、不传播任何媒体内容；所有图片、视频、标签及第三方 API 密钥均由用户自行导入、配置并保存在本地设备。请勿使用本软件存储、处理或传输任何违反当地法律法规的内容；因用户使用本软件或接入第三方在线 API 引起的任何数据丢失、费用支出、账号风控或法律责任，均由用户自行承担，作者不承担任何直接或间接责任。"

    val FULL_DISCLAIMER_SECTIONS: List<Pair<String, String>> = listOf(
        "一、软件定位与离线声明" to
            "ArcanaTag 是一款运行于用户本地设备上的加密图库整理与辅助工具（开源项目）。软件默认 100% 离线运行，不设任何开发者服务器，不收集、不上传用户的图片、视频、标签、密码或 API 密钥。",
        "二、用户内容与合法合规责任" to
            "本软件内管理的所有图片、视频、文本与数据均由用户自行导入或产生。用户必须保证其导入、查看、翻译及备份的内容符合所在国家或地区的法律法规，严禁使用本软件存储、传播或处理任何违法违规内容。一切因内容本身引发的法律责任由用户自行承担。",
        "三、离线 AI 打标与翻译局限性" to
            "软件内置的视觉打标、OCR 文字识别、漫画翻译及 3D 景深估计模型均受限于端侧算力与开源模型基座能力，可能存在识别遗漏、翻译偏差或触发基座安全审查拒答的情况，输出结果仅供参考。请勿将本软件的 AI 识别或翻译结果用于医疗、法律、金融等高风险决策场景。",
        "四、第三方在线视觉 API 与账号风控免责" to
            "若用户主动在设置页开启并配置第三方在线视觉 API（如 DeepSeek、MiniMax、阿里云百炼、硅基流动、Gemini、OpenAI 等），看图页点击翻译时会将对应图片发送至用户自行指定的接口地址。第三方商业平台通常具备严格的内容安全审核机制，向其发送敏感或 R18 图片可能导致单次拦截、API Key 禁用或账号封禁。使用第三方 API 所产生的一切费用、数据出境合规及账号风控责任均由用户自行承担。",
        "五、本地加密、密码与数据备份责任" to
            "本软件采用本地加密存储；启动密码、伪装密码及 .ptvault 迁移包密码均不设找回机制，一旦遗忘将无法解密。请用户妥善保管密码并定期做好重要数据的异地备份。作者不对因设备损坏、系统升级、误删或忘记密码导致的数据丢失承担责任。",
        "六、开源许可与责任限制" to
            "本软件按「现状（AS IS）」提供，不作任何明示或暗示的担保。在适用法律允许的最大范围内，作者及贡献者不对因使用或无法使用本软件而导致的任何直接、间接、附带或惩罚性损害承担责任。继续点击「我同意」即视为您已完整阅读、理解并接受本免责声明的全部条款。",
    )
}

@Composable
internal fun FirstLaunchDisclaimerScreen(
    onAgree: () -> Unit,
    onDisagree: () -> Unit,
) {
    BackHandler(enabled = true) { onDisagree() }
    val scrollState = rememberScrollState()
    var layoutMeasured by remember { mutableStateOf(false) }

    val progress by remember {
        derivedStateOf {
            val max = scrollState.maxValue
            if (max <= 0) 1f else (scrollState.value.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        }
    }
    val reachedBottom by remember {
        derivedStateOf {
            if (!layoutMeasured) {
                false
            } else if (scrollState.maxValue == 0) {
                true
            } else {
                scrollState.value >= scrollState.maxValue - 24
            }
        }
    }
    LaunchedEffect(scrollState.maxValue) {
        if (scrollState.maxValue >= 0) layoutMeasured = true
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize(),
            ) {
                Text(
                    text = "使用前请仔细阅读免责声明",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "请向下滑动阅读完整内容至底部后，方可点击「我同意」进入应用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                )
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        AppLegalContent.FULL_DISCLAIMER_SECTIONS.forEach { (title, body) ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 20.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "—— 已阅读至免责声明底部 ——",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onDisagree,
                        shape = CircleShape,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text("我不同意（退出）", maxLines = 1)
                    }
                    Button(
                        onClick = onAgree,
                        enabled = reachedBottom,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1.2f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            if (reachedBottom) "我同意并进入" else "请滑到底部阅读",
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FullDisclaimerReadonlyDialog(
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("免责声明") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppLegalContent.FULL_DISCLAIMER_SECTIONS.forEachIndexed { idx, (title, body) ->
                    if (idx > 0) HorizontalDivider(thickness = 0.5.dp)
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
