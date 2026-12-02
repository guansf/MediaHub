"""演示用 Python 爬虫：对接 TVBox JSON API 协议。

宿主通过 `DynamicSpiderAbi` 六个入口调用本模块，全部以 **JSON 字符串** 收发，
与 JS / JAR 爬虫保持同一套契约（见 core 的 `DynamicSpiderAbi`）。

模块名与配置 `api` 的对应关系：`py_demo_py_spider` → 加载模块 `demo_py_spider`。
"""

import mediahub_lib as lib

# 站点 ext 里的 api=... 由 init 注入
api = ""


def init(ext):
    """宿主装配完成后调用一次。ext 形如 `api=http://127.0.0.1:1234/py/api`。"""
    global api
    text = str(ext or "")
    for part in text.replace("&", "\n").replace("|", "\n").split("\n"):
        if part.startswith("api="):
            api = part[len("api="):].strip()
    lib.log("py init api=%s" % api)


def _fetch(query):
    """拼 query 取 JSON。api 末尾可能已有 `?`，这里统一兜住。"""
    url = api + ("&" if "?" in api else "?") + query
    return lib.req(url)


def _pick(item):
    """把采集站返回的字段收敛成宿主认识的形状。

    分类字段各站不统一（vod_type / type_name / vod_class），这里按优先级取第一个非空值，
    与 core 侧 `JsonApiSpider` 的兼容策略保持一致。
    """
    return {
        "vod_id": item.get("vod_id"),
        "vod_name": item.get("vod_name") or "",
        "vod_type": item.get("vod_type") or item.get("type_name") or item.get("vod_class") or "",
        "vod_pic": item.get("vod_pic") or "",
        "vod_remarks": item.get("vod_remarks") or "",
        "vod_year": item.get("vod_year") or "",
        "vod_content": item.get("vod_content") or "",
        "vod_play_from": item.get("vod_play_from") or "",
        "vod_play_url": item.get("vod_play_url") or "",
    }


def _items(res):
    raw = res.get("list") if isinstance(res, dict) else None
    return [_pick(x) for x in (raw or []) if isinstance(x, dict)]


def home():
    res = _fetch("ac=videolist&t=&pg=1")
    items = _items(res)
    lib.log("py home ok items=%d" % len(items))
    return lib.dumps({"class": (res.get("class") or []) if isinstance(res, dict) else [], "list": items})


def category(tid, page):
    res = _fetch("ac=videolist&t=%s&pg=%s" % (tid, page))
    items = _items(res)
    lib.log("py category tid=%s page=%s items=%d" % (tid, page, len(items)))
    return lib.dumps({"class": (res.get("class") or []) if isinstance(res, dict) else [], "list": items})


def detail(vid):
    res = _fetch("ac=detail&ids=%s" % vid)
    items = _items(res)
    lib.log("py detail id=%s items=%d" % (vid, len(items)))
    return lib.dumps({"list": items})


def search(keyword):
    res = _fetch("wd=%s&ac=detail" % keyword)
    items = _items(res)
    lib.log("py search wd=%s items=%d" % (keyword, len(items)))
    return lib.dumps({"list": items})


def player(flag, url):
    """解析播放地址。演示站直链可直接播，parse=0 表示不再走解析器。"""
    lib.log("py player flag=%s" % flag)
    return lib.dumps({
        "url": url,
        "parse": 0,
        "headers": {"User-Agent": "MediaHub-Py/1.0"},
    })
