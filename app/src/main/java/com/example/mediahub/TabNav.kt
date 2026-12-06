package com.example.mediahub

import android.app.Activity
import android.content.Context
import android.content.Intent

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
 * 只给 Tab 用。带参数的二级跳转（如从首页点海报进详情）不能加这个标志：
 * 复用实例会把新的 Intent 当 onNewIntent 丢掉，详情就打不开了。
 */
fun Context.openTab(target: Class<out Activity>) {
    startActivity(
        Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
    )
}
