package com.github.catvod.spider;

/**
 * 演示用：一个「按 TVBox 约定命名」的爬虫。
 *
 * <p>类名只叫 {@code Demo}，包是 TVBox 生态的默认包 {@code com.github.catvod.spider}，
 * 于是配置里写 {@code "api": "csp_Demo"} 就能推出入口类 —— 这正是 csp_ 链路的验证点：
 * 配置里没有类名，只有名字，类名是推导出来的。
 *
 * <p>它自己不写任何逻辑，直接继承 {@code com.example.mediahub.spider.CatVodDemoSpider}，
 * 顺便压测另一件事：<b>父类链有多层</b>（Demo → CatVodDemoSpider → Spider）。
 * 宿主判断「catvod 基类是不是宿主提供的那一份」时必须沿链走到底，
 * 只看直接父类会把这种完全合法的 jar 误判成「夹带了垫片」。
 */
public class Demo extends com.example.mediahub.spider.CatVodDemoSpider {
}
