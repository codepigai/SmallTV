package com.smallpig.iptv

import com.smallpig.iptv.ui.RowFocus
import com.smallpig.iptv.ui.rowFocusChoice
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 列表抢焦点判定（真机复报：多屏观看第二次呼出频道抽屉后方向键/OK 全无反应）。
 *
 * 焦点绝不能交给「数据已 notify 但布局未跑」的旧行——下一帧它就被回收，
 * 焦点被系统重置回第一个可聚焦 View（多屏页是 1 号分屏容器），整屏变死。
 */
class ListFocusTest {
    @Test
    fun `数据待刷新时即使目标行在屏上也要等布局不得抢焦点`() {
        assertEquals(RowFocus.WAIT, rowFocusChoice(pendingUpdates = true, targetExists = true, hasChild = true))
    }

    @Test
    fun `列表尚未布局出任何行时等待布局`() {
        assertEquals(RowFocus.WAIT, rowFocusChoice(pendingUpdates = false, targetExists = false, hasChild = false))
        assertEquals(RowFocus.WAIT, rowFocusChoice(pendingUpdates = true, targetExists = false, hasChild = false))
    }

    @Test
    fun `布局就绪且目标行在屏上时焦点交给目标行`() {
        assertEquals(RowFocus.TARGET, rowFocusChoice(pendingUpdates = false, targetExists = true, hasChild = true))
    }

    @Test
    fun `目标行滚出可视范围时焦点交给第一行`() {
        assertEquals(RowFocus.FIRST_CHILD, rowFocusChoice(pendingUpdates = false, targetExists = false, hasChild = true))
    }
}
