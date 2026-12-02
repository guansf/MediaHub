/**
 * MediaHub 演示 JS 爬虫。
 *
 * 用来验证 JS 引擎这条链路：脚本被执行 → 通过 req() 回到宿主网络层 →
 * 脚本内 JSON.parse/改写 → 结果回流到 Kotlin 模型。
 *
 * 接口与 TVBox 的 JS 爬虫同形，换成真实站点的脚本时不必改宿主代码。
 * 只访问采集站的公开片单接口，不涉及播放源。
 */

var api = "https://api.ffzyapi.com/api.php/provide/vod/";
var ua = "MediaHub-JS/1.0";

function init(ext) {
  var m = String(ext || "").match(/api=([^&]+)/);
  if (m && m[1]) api = decodeURIComponent(m[1]);
  log("js init api=" + api);
}

function get(params) {
  var sep = api.indexOf("?") >= 0 ? "&" : "?";
  var body = req(api + sep + params, {headers: {"User-Agent": ua}});
  return JSON.parse(body);
}

function pick(v) {
  return {
    vod_id: v.vod_id,
    vod_name: v.vod_name,
    type_name: v.type_name || v.vod_type || "默认",
    vod_pic: v.vod_pic,
    vod_content: v.vod_content,
    vod_year: v.vod_year,
    vod_play_from: v.vod_play_from,
    vod_play_url: v.vod_play_url
  };
}

function home() {
  var res = get("ac=videolist&pg=1");
  var list = (res.list || []).map(pick);
  log("js home ok items=" + list.length);
  return JSON.stringify({class: res.class || [], list: list});
}

function category(tid, pg) {
  var res = get("ac=videolist&t=" + encodeURIComponent(tid) + "&pg=" + pg);
  return JSON.stringify({list: (res.list || []).map(pick)});
}

function search(wd) {
  var res = get("wd=" + encodeURIComponent(wd) + "&ac=detail");
  return JSON.stringify({list: (res.list || []).map(pick)});
}

function detail(id) {
  var res = get("ac=detail&ids=" + encodeURIComponent(id));
  return JSON.stringify({list: (res.list || []).map(pick)});
}

function player(flag, url) {
  return JSON.stringify({url: url, parse: 0, headers: {"User-Agent": ua}});
}
