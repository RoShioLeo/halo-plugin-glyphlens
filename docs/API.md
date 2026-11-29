# 字镜在线转换接口

字镜 0.3.0 起提供同站在线转换。接口使用当前生效的字库、站点自定义修正及消歧词典；无需将字库复制到调用方。

## 请求与返回

`POST /apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert`，请求头 `Content-Type: application/json`。公开、只读、无需登录或 CSRF 令牌，不创建会话，不保存提交文字，不修改字库。

单段：

```json
{"text":"乾燥乾坤沈沒沈陽","mode":"one2one"}
```

```json
{"schemaVersion":1,"mode":"one2one","text":"干燥乾坤沉没沈阳","dictionaryVersion":"1.0.0","dictionaryRevision":null,"lexiconRevision":null}
```

批量：

```json
{"texts":["寶可夢活動","幫忙速度 1.5 倍"],"mode":"one2one"}
```

返回同顺序的 `texts` 数组，以及与单段相同的元信息。`text` 与 `texts` 只能选一个。`mode` 可省略，默认 `one2one`；`one2many` 将尚未唯一消歧的位置写成 `【候选一|候选二】`。不提供交互式校对状态或地区词汇翻译。示例结果基于默认字库，站点修正后可能不同。

```js
const response = await fetch('/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert', {
  method: 'POST',
  headers: {'Content-Type': 'application/json'},
  body: JSON.stringify({texts: ['公告标题', '公告正文'], mode: 'one2one'})
});
if (!response.ok) throw new Error(`字镜返回 ${response.status}`);
const {texts, dictionaryVersion, dictionaryRevision, lexiconRevision} = await response.json();
```

## 转换规则与版本

与网页规则一致：按原文的完整字形簇分段，每个原字只查一次；仅单个 Unicode 标量参与字库替换。组合音标、变体选择符、IVS、emoji ZWJ 序列和未知字形原样保留，不连锁替换。多候选字才查词典，最长上下文优先；同长度冲突保留原候选顺序，默认取第一项。参见[字库](DICTIONARY.md)与[词典](LEXICON.md)。

每个请求读取一份字库与词典修订快照，批量文本共用该快照。引擎按两个修订号缓存，后台修改后下次请求生效；不需要更新调用方。两份资源不是跨资源事务，正在编辑时该请求使用各自读取到的有效修订。返回的修订号为 Halo 持久资源版本，无站点记录时为 `null`；`dictionaryVersion` 是默认或导入字库的版本，不代表所有站点修正。响应使用 `Cache-Control: no-store`。

调用方自行决定结果生命周期。例如公告归档可保存文本和修订信息，历史公告沿用当次结果；需要重新转换时显式再次请求，接口不会回写调用方存档。

## 限制与错误

- 请求 JSON 最大 512 KiB；`texts` 为 1–128 个字符串，单次合计最多 65,536 个 Unicode 码点。
- 允许空字符串；拒绝无效 Unicode、未知参数、重复 JSON 键与尾随 JSON 数据。
- 单次结果合计最多 1,048,576 个 UTF-16 代码单元，不截断结果；服务器最多同时处理 4 次转换。
- 仅注册同源接口，不放开跨站 CORS；其他网站的后端可以通过站点公开 HTTPS 地址调用。

| HTTP 状态 | 含义 |
| --- | --- |
| 400 | JSON、字段、模式、段数或 Unicode 无效 |
| 413 | 请求字节、码点或转换结果超限 |
| 415 | 请求不是 JSON |
| 429 | 转换并发已满，可按 `Retry-After: 1` 重试 |
| 503 | 字库或服务暂不可用 |

错误返回 `{"schemaVersion":1,"message":"说明"}`。调用方应保留已有结果，按自身业务安排重试。
