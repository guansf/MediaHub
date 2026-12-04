package com.example.mediahub.core.dynamic

/**
 * 动态爬虫 ABI：JAR 里的类必须实现这个接口，宿主用 DexClassLoader 加载后按此契约调用。
 *
 * 为什么用「返回 JSON 字符串」而不是「返回 Kotlin 对象」：
 * 1. JAR 是独立编译产物，不能依赖 core 的数据类（core 升级会导致老 jar 崩溃）
 * 2. JS 引擎里只有字符串和对象，没有 Kotlin 类型
 * 3. 与 TVBox 生态的 Spider 契约同形，未来做兼容垫片时映射成本最低
 *
 * 网络一律走 [SpiderNetBridge]，脚本不直接持有 socket。
 */
interface DynamicSpiderAbi {

    /** 宿主传入站点 ext（形如 api=xxx&token=yyy），实现方自行解析；抛异常视为装配失败。 */
    fun init(ext: String)

    /** 首页：`{"class":[{"type_id":"1","type_name":"电影"}],"list":[vod...]}` */
    fun home(): String

    /** 分类分页：`{"list":[vod...],"page":1,"pagecount":9}` */
    fun category(tid: String, page: Int): String

    /** 详情：`{"list":[{vod_play_from:"线路1$$$VIP", vod_play_url:"第1集$url#..."}]}` */
    fun detail(id: String): String

    /** 搜索：`{"list":[vod...]}` */
    fun search(keyword: String): String

    /** 播放：`{"url":"...","parse":0,"headers":{"Referer":"..."}}` */
    fun player(flag: String, url: String): String

    /**
     * 这个爬虫是否具备完整点播链路（列表 → 详情 → 播放）。
     *
     * 存在的意义：TVBox 配置里混着「片单」「直播」「音乐」这类**纯列表**站点，它们只实现
     * 首页/分类，条目 id 是 `msearch:###名称###海报`，详情和播放得靠搜索去别的站找。
     * 宿主要挑一个能真正播的站来装配，就不能按「第一个 csp_」取 —— 那很可能正是片单站。
     *
     * 默认 true：普通 jar 和 JS 爬虫没有这种自查手段，按可用处理；
     * catvod 适配器会用反射看类到底覆写了哪几个方法。
     */
    fun supportsVideo(): Boolean = true
}
