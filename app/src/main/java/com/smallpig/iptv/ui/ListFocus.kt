package com.smallpig.iptv.ui

import android.view.View
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.RecyclerView

/** 列表抢焦点前对「当前哪一行可安全聚焦」的判定结果 */
enum class RowFocus {
    /** 焦点交给目标行 */
    TARGET,

    /** 目标行不在可视范围，焦点交给列表第一行（至少落在列表内，方向键可用） */
    FIRST_CHILD,

    /** 列表尚未布局出有效行：等布局完成再试 */
    WAIT
}

/**
 * 决定焦点该交给谁（纯函数，便于单测）。
 *
 * 真机复报：多屏观看第二次呼出频道抽屉后方向键/OK 全无反应。抽屉收起后列表子 View 仍挂在
 * RecyclerView 上，重新打开时数据已换但布局未跑，此时拿到的是「待回收的旧行」——当场
 * requestFocus 成功，下一帧该行被回收，焦点被系统重置回第一个可聚焦 View（多屏页是 1 号
 * 分屏容器）。焦点既不在列表也不在分屏格子上：OK 键被 `!drawer.isOpen` 吞掉、UP/DOWN 又被
 * 抽屉拦截，整屏看起来死掉。故数据待刷新时一律不抢焦点。
 *
 * @param pendingUpdates 已 notify 但布局尚未消费（现有 child 均为待回收旧行）
 * @param targetExists 目标行当前在可视范围内
 * @param hasChild 列表当前是否挂着子 View
 */
fun rowFocusChoice(
    pendingUpdates: Boolean,
    targetExists: Boolean,
    hasChild: Boolean,
): RowFocus {
    if (pendingUpdates || !hasChild) return RowFocus.WAIT
    return if (targetExists) RowFocus.TARGET else RowFocus.FIRST_CHILD
}

/**
 * 把焦点落到列表目标行（真机反馈②）。
 *
 * 原先 notify 后直接 `post { getChildAt(0)?.requestFocus() }` 不可靠：post 是 handler 消息，
 * 先于下一帧 traversal 执行，而 notifyDataSetChanged 的新 child 要到那次 traversal 才创建——
 * 首次打开时行还不存在，requestFocus 静默失败，焦点留在播放器上，UP/DOWN 又被面板拦截变死键。
 *
 * 空列表静默放弃——空面板的 UP/DOWN 由宿主键位的 hasFocusInside 判断兜底放行换台。
 */
fun focusRowAfterLayout(list: RecyclerView, target: Int) {
    if ((list.adapter?.itemCount ?: 0) == 0) return
    applyRowFocus(list, target, rowFocusChoice(list, target))
}

private fun applyRowFocus(list: RecyclerView, target: Int, choice: RowFocus) {
    when (choice) {
        RowFocus.TARGET -> rowAt(list, target)?.requestFocus()
        RowFocus.FIRST_CHILD -> list.getChildAt(0)?.requestFocus()
        RowFocus.WAIT -> waitForLayout(list, target)
    }
}

/** 布局回调重试上限：列表始终拿不到有效行时不得无限挂着监听 */
private const val MAX_LAYOUT_ATTEMPTS = 50

private fun rowAt(list: RecyclerView, target: Int): View? = list.layoutManager?.findViewByPosition(target)

private fun rowFocusChoice(list: RecyclerView, target: Int): RowFocus {
    return rowFocusChoice(
        pendingUpdates = list.hasPendingAdapterUpdates(),
        targetExists = rowAt(list, target) != null,
        hasChild = list.getChildAt(0) != null,
    )
}

private fun waitForLayout(list: RecyclerView, target: Int) {
    var attempts = 0
    val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            val choice = rowFocusChoice(list, target)
            if (choice == RowFocus.WAIT) {
                attempts++
                if (attempts >= MAX_LAYOUT_ATTEMPTS) removeListener(list, this)
                return
            }
            removeListener(list, this)
            applyRowFocus(list, target, choice)
        }
    }
    list.viewTreeObserver.addOnGlobalLayoutListener(listener)
}

private fun removeListener(list: RecyclerView, listener: ViewTreeObserver.OnGlobalLayoutListener) {
    val observer = list.viewTreeObserver
    if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
}
