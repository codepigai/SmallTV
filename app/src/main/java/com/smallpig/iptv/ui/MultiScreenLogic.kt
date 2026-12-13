package com.smallpig.iptv.ui

import com.smallpig.iptv.data.Channel
import com.smallpig.iptv.data.Favorite
import com.smallpig.iptv.data.Subscription
import com.smallpig.iptv.parse.FavoriteKey

/**
 * 多屏观看的纯逻辑层（零 Android 依赖，JVM 可测）——设计文档 2026-11-11 §6/§7。
 * MultiScreenActivity / ChannelDrawer 只消费这里的类型；行为语义以 MultiScreenLogicTest 为准。
 */

/** 抽屉「收藏」伪组 id；「全部」用 null（与 HomeActivity.currentGroup 语义一致） */
const val GROUP_FAV = "__fav__"

/** 抽屉频道行（Channel 与 Favorite 的统一展示模型） */
data class PickRow(
    val name: String,
    val url: String,
    val tvgId: String?,
    val fav: Boolean,
    val groupTitle: String? = null,
)

fun channelsToRows(channels: List<Channel>, favKeys: Set<String>): List<PickRow> =
    channels.map { PickRow(it.name, it.streamUrl, it.tvgId, FavoriteKey.of(it.name, it.streamUrl) in favKeys, it.groupTitle) }

/** 全局收藏 → 抽屉行：tvgId 恒 null（收藏表无此字段，抽屉无 EPG 故无影响） */
fun favoritesToRows(favs: List<Favorite>): List<PickRow> =
    favs.map { PickRow(it.name, it.streamUrl, null, true, GROUP_FAV) }

/** 抽屉分组列：[全部(null)] +（有收藏时 [收藏]）+ 真实分组 */
fun drawerGroups(realGroups: List<String>, favCount: Int): List<String?> =
    listOf<String?>(null) + (if (favCount > 0) listOf<String?>(GROUP_FAV) else emptyList()) + realGroups

/** 抽屉频道列：null=全部；GROUP_FAV=全局收藏行；其余按组名过滤 */
fun filterRows(rows: List<PickRow>, group: String?, favRows: List<PickRow>): List<PickRow> = when (group) {
    null -> rows
    GROUP_FAV -> favRows
    else -> rows.filter { it.groupTitle == group }
}

/** 致命错误重连退避：2s 起倍增、15s 封顶（复刻单屏 PlaybackActivity 第 3 层） */
fun backoffMs(retries: Long): Long = minOf(2000L * (1L shl retries.coerceAtMost(3).toInt()), 15_000L)

/**
 * 错峰起播门控：所有 prepare() 经 request() 排队，彼此至少间隔 minIntervalMs，
 * 防多路并发新会话把中继源打进限流（spec §6）。槽位在提交瞬间即预留，即使时钟不推进也串行。
 */
class StartGate(
    private val minIntervalMs: Long,
    private val now: () -> Long,
    private val post: (Runnable, Long) -> Unit,
) {
    private var lastStart = Long.MIN_VALUE / 2

    fun request(action: () -> Unit) {
        val due = maxOf(0L, lastStart + minIntervalMs - now())
        lastStart = now() + due
        post(Runnable(action), due)
    }
}

/**
 * 冷启动让路（spec 2026-11-11 §1 探针结论：中继源对并发新会话限流，
 * 「多路同时冷启动会互相拖累甚至把已播会话卡死」）。StartGate 只把 prepare() 串行开，
 * 串行之后两路仍会并发拉流——这里补上真正的错峰：新格起播期间把**已在播**的格临时挂起
 * （playWhenReady=false 会让 Media3 停止加载，上游会话随之静默），新格就绪或超时后恢复。
 *
 * 只挂起 isPlaying 的格：正在缓冲的格挂起后无法自愈，且互挂会死锁。
 * 纯状态机，不碰播放器；副作用（改 playWhenReady）由 Activity 执行。
 */
class ColdStartYield(private val timeoutMs: Long, private val now: () -> Long) {
    companion object { const val NONE = -1 }

    /** 一次让路裁决：需要挂起的格 + 需要恢复的格（上一次让路的遗留） */
    data class Change(val pause: Set<Int>, val resume: Set<Int>)

    /** 正在让路的格子序号（冷启动格）；NONE = 无让路 */
    var active = NONE
        private set
    private var paused = emptySet<Int>()
    private var deadline = 0L

    /** 冷启动前调用。本格永不被挂起；未收尾的上一次让路先算作待恢复交回调用方。 */
    fun begin(index: Int, playing: Collection<Int>): Change {
        val resume = paused
        active = index
        paused = (playing - index).toSet()
        deadline = now() + timeoutMs
        return Change(paused, resume)
    }

    /** 冷启动格就绪 / 让路超时 / 页面 stopped：交回需要恢复的格 */
    fun end(): Set<Int> {
        val out = paused
        active = NONE
        paused = emptySet()
        return out
    }

    fun expired(): Boolean = active != NONE && now() >= deadline
}

/**
 * 缓冲看门狗：源侧「静默停摆」（不断流、不报错、只转圈）时 ExoPlayer 会永久停在
 * STATE_BUFFERING，第 3 层防护（onPlayerError）根本不会被触发。进入 BUFFERING 时 arm，
 * 就绪/出错/主动挂起时 disarm；到期由 Activity 触发整格重载（真机复报：右格加载不出、左格随之转圈）。
 */
class StallGuard(private val stallMs: Long, private val now: () -> Long) {
    private var armedAt = -1L
    val armed get() = armedAt >= 0L

    fun arm() {
        if (!armed) armedAt = now()
    }

    fun disarm() {
        armedAt = -1L
    }

    fun expired(): Boolean = armed && now() - armedAt >= stallMs
}

/**
 * 单路声音路由（spec §7）：恰有一个 owner 持 1f，其余 0f；不申请系统 AudioFocus（有意简化，§13③）。
 * owner=NONE（无 owner / owner 格被摘除）时全员静音。
 */
class AudioRouter {
    companion object { const val NONE = -1 }

    private val volumes = LinkedHashMap<Int, (Float) -> Unit>()
    var owner = NONE
        private set

    fun attach(index: Int, setVolume: (Float) -> Unit) {
        volumes[index] = setVolume
        setVolume(if (index == owner) 1f else 0f)
    }

    fun detach(index: Int) {
        volumes.remove(index) ?: return
        if (index == owner) {
            owner = NONE
            apply()
        }
    }

    /** 未 attach 的 index 与 NONE 同义：全员静音 */
    fun setOwner(index: Int) {
        owner = if (index != NONE && volumes.containsKey(index)) index else NONE
        apply()
    }

    private fun apply() {
        for ((i, set) in volumes) set(if (i == owner) 1f else 0f)
    }
}

/**
 * 抽屉订阅切换（方案 A 跨订阅同屏）的选取顺序：指定 → 当前 → 第一个；空表 null。
 * 指定订阅已被删除时自动回退当前订阅（ChannelDrawer 记忆 subId 不校验存活）。
 */
fun pickSubscription(subs: List<Subscription>, selectedId: Long?): Subscription? =
    subs.firstOrNull { it.id == selectedId } ?: subs.firstOrNull { it.isCurrent } ?: subs.firstOrNull()
