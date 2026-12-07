package com.example.mediahub

import android.app.Activity
import android.content.Context
import android.content.Intent

/**
 * 底部四个 Tab 之间的跳转。**所有**进入 Tab 页的入口都必须走这里。
 *
 * `REORDER_TO_FRONT` 把已有实例提到栈顶复用：片单、滚动位置、分类都留着，
 * 回到首页是「原样恢复」而不是「重新开一页」。Activity 自己再按数据新鲜度
 * 决定要不要后台补一次，界面上不会清空重画。
 *
 * 转场动画不在这里管。曾经在这里调 `overridePendingTransition(0, 0)`，
 * 结果只在「新建窗口」那一次生效：`REORDER_TO_FRONT` 复用已有实例时系统
 * 不认这个覆盖，切换照样横向滑入（表现是「切过一次设置之后又变回老样子」）。
 * 现在改由四个 Tab 页的主题 `Theme.MediaHub.Tab` 压掉窗口动画——动画是
 * 按目标 Activity 自己的主题解析的，跟谁发起跳转、新建还是复用实例都无关。
 *
 * 只给 Tab 用。带参数的二级跳转（如从首页点海报进详情）不能加这个标志：
 * 复用实例会把新的 Intent 当 onNewIntent 丢掉，详情就打不开了；
 * 那些页面该有的进出动画也照常保留。
 */
fun Context.openTab(target: Class<out Activity>) {
    startActivity(
        Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
    )
}
