package com.example.mediahub

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 底部四个 Tab 之间的跳转。
 *
 * 之前每个 Tab 都是裸 `startActivity`：切一次就往任务栈顶压一个新实例，
 * 从点播页点回首页，拿到的是一个全新的 HomeActivity —— 片单状态是空的，
 * 首屏只能从网络重拉，「热门」整片空白，用户得手动点刷新。
 *
 * `REORDER_TO_FRONT` 把已有实例提到栈顶复用：片单、滚动位置、分类都留着，
 * 回到首页是「原样恢复」而不是「重新开一页」。Activity 自己再按数据新鲜度
 * 决定要不要后台补一次，界面上不会清空重画。
 *
 * 转场动画必须显式关掉：四个 Tab 在同一任务栈里切的是「同一层内容」，
 * 系统默认的横向滑入会让人以为 App 重开了。关掉后等同微信/抖音那种
 * 真正的底部 Tab——点下去内容瞬间就位，没有「打开新页面」的感觉。
 *
 * 只给 Tab 用。带参数的二级跳转（如从首页点海报进详情）不能加这个标志：
 * 复用实例会把新的 Intent 当 onNewIntent 丢掉，详情就打不开了；
 * 那些页面该有的进出动画也照常保留。
 */
fun Context.openTab(target: Class<out Activity>) {
    val intent = Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    val newTransition = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    if (newTransition && this is Activity) {
        // API 34 起用新方法，能在 startActivity 前后都生效，行为更可靠。
        // OPEN 是切过去、CLOSE 是按返回键回来，两个方向都不滑。
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }
    startActivity(intent)
    if (!newTransition && this is Activity) {
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
