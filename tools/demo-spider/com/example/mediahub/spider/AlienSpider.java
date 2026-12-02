package com.example.mediahub.spider;

/**
 * 自检用「来路不明」的类：能被 DexClassLoader 加载、能实例化，但既不实现本工程 ABI，
 * 也不继承 catvod 的 Spider。
 *
 * 留着它是为了守住拒绝路径：宿主必须点名「缺什么」，而不是抛空指针、静默给空片单，
 * 或者更糟——把它当成爬虫调一通然后崩在调用点。
 */
public class AlienSpider {

    public String home() {
        return "{\"list\":[]}";
    }
}
