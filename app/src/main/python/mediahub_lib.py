"""MediaHub Python 爬虫辅助库。

设计约束：Python 侧**不直接开 socket**，所有网络请求都经宿主注入的 `PyBridge`。
理由是策略只有一份实现——域名白名单、HTTPS 强制、超时、UA 都在宿主
`SpiderNetBridge` 上，脚本自己发请求就绕过了这些约束，也会让审计断链。
"""

import json

from java import jclass

# 宿主 Kotlin object（com.example.mediahub.PyBridge）编译后是带静态方法的 Java 类
PyBridge = jclass("com.example.mediahub.PyBridge")


def log(msg):
    """写 Android Logcat（TAG=MediaHub，带 [CHECK] 前缀），便于和宿主日志串起来看。"""
    try:
        PyBridge.log(str(msg))
    except Exception:
        pass


def req(url, headers=None):
    """GET 并返回解析后的 JSON（dict / list）。响应不是 JSON 时抛 ValueError。"""
    raw = PyBridge.req(url, json.dumps(headers or {}, ensure_ascii=False))
    return json.loads(raw)


def req_text(url, headers=None):
    """GET 并返回原始文本，适合拿 m3u8 / html。"""
    return PyBridge.req(url, json.dumps(headers or {}, ensure_ascii=False))


def post(url, body="", headers=None, content_type="application/x-www-form-urlencoded"):
    """POST 表单，返回原始文本。TVBox 采集站搜索大量走表单 POST。"""
    return PyBridge.post(
        url,
        json.dumps(headers or {}, ensure_ascii=False),
        body,
        content_type,
    )


def dumps(obj):
    """序列化回宿主：不转义中文，宿主按 UTF-8 解析，转义只会白白放大体积。"""
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
