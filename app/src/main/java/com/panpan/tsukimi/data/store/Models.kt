package com.panpan.tsukimi.data.store

import kotlinx.serialization.Serializable

/** 所有用户设置；整体以 JSON 存在 DataStore 中。 */
@Serializable
data class AppSettings(
    /** 全局界面缩放，远距离观看可调大。 */
    val uiScale: Float = 1.0f,
    val danmaku: DanmakuConfig = DanmakuConfig(),
    val player: PlayerConfig = PlayerConfig(),
    val bangumiToken: String = "",
    val bangumiUsername: String = "",
    val bangumiNickname: String = "",
    /** 运行时填写的弹弹play 凭证，优先于构建时注入的值。 */
    val dandanAppId: String = "",
    val dandanAppSecret: String = "",
    /** 自定义规则仓库（index.json 所在目录），空表示官方 KazumiRules。 */
    val ruleRepoUrl: String = "",
    val preferredMirror: Int = 0,
    val lastRuleSyncAt: Long = 0,
    /** 播放超过 85% 时把这一集同步为 Bangumi “看过”。 */
    val syncProgressToBangumi: Boolean = true,
) {
    val bangumiLoggedIn get() = bangumiToken.isNotBlank() && bangumiUsername.isNotBlank()
}

@Serializable
data class DanmakuConfig(
    val enabled: Boolean = true,
    /** 字号缩放，1.0 = 基准 26sp。 */
    val fontScale: Float = 1.0f,
    /** 0.1 ~ 1.0 */
    val opacity: Float = 0.9f,
    /** 滚动速度倍率，越大越快。 */
    val speed: Float = 1.0f,
    /** 显示区域占屏幕高度的比例：0.25 / 0.5 / 0.75 / 1.0 */
    val area: Float = 0.5f,
    /** 同屏最多弹幕条数（密度）。 */
    val maxOnScreen: Int = 60,
    val strokeWidth: Float = 2.5f,
    val showTop: Boolean = true,
    val showBottom: Boolean = true,
    val showColored: Boolean = true,
    /** 时间偏移（秒），正数表示弹幕延后出现。 */
    val offsetSeconds: Float = 0f,
    /** 弹弹play chConvert：0 不转换，1 转简体，2 转繁体。 */
    val chConvert: Int = 1,
)

@Serializable
data class PlayerConfig(
    val autoNext: Boolean = true,
    val introSeconds: Int = 90,
    val autoSkipIntro: Boolean = false,
    val speed: Float = 1.0f,
    /** 0 适应 1 填充 2 拉伸 */
    val resizeMode: Int = 0,
    val seekStepSeconds: Int = 10,
)

/** 本地观看记录（继续观看、断点续播）。 */
@Serializable
data class WatchRecord(
    val subjectId: Int,
    val subjectName: String,
    val cover: String? = null,
    val episodeIndex: Int,
    val episodeNumber: Int,
    val episodeTitle: String = "",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** 每部番上次成功播放的片源，下次直接用，跳过全网搜索。 */
@Serializable
data class SourceMemory(
    val ruleName: String,
    val title: String,
    val detailUrl: String,
    val roadIndex: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 规则健康度统计，参与片源排序。 */
@Serializable
data class RuleHealth(
    val searchOk: Int = 0,
    val searchFail: Int = 0,
    val resolveOk: Int = 0,
    val resolveFail: Int = 0,
    val avgResolveMs: Long = 0,
    val lastError: String = "",
    val lastOkAt: Long = 0,
) {
    /** 带先验的成功率，样本少时不至于过度惩罚。 */
    val successRate: Double
        get() = (searchOk + resolveOk * 2 + 1.0) / (searchOk + searchFail + (resolveOk + resolveFail) * 2 + 2.0)

    val speedScore: Double
        get() = if (avgResolveMs <= 0) 0.5 else 1.0 - (avgResolveMs.coerceAtMost(15_000) / 15_000.0)
}

@Serializable
data class RuleState(
    val enabled: Boolean = true,
    val version: String = "",
    val custom: Boolean = false,
)
