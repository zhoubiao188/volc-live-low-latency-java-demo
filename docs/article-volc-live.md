# 火山引擎 Live 低延迟实战：Java 实测 HLS 10 秒 vs HTTP-FLV 1.5 秒

做直播业务时，经常遇到一个很分裂的现象：

- 产品说："我们的直播延迟太高了，主播说完 10 秒，弹幕才刷出来。"
- 研发说："编码器没问题，推流延迟只有几百毫秒。"

两边都没说错。问题往往不在编码器，而在**播放协议和播放器缓冲**。

我用 Java 写了一个可运行的直播源站，同时输出 HLS 和 HTTP-FLV，再用两个按真实策略工作的播放器去测端到端延迟。结果是：

- **HLS 3 秒切片：平均延迟 10.04 秒**
- **HLS 1 秒切片：平均延迟 3.55 秒**
- **HTTP-FLV 1 秒 GOP：平均延迟 1.55 秒，下降 84.6%**

项目地址（可运行）：

<https://github.com/zhoubiao188/volc-live-low-latency-java-demo>

## 一、先看结果

实验环境：macOS / Apple Silicon / JDK 19 / 8 核。源站和播放器都在本机，排除公网抖动，只看协议本身的时间差。

| 场景 | 协议 | 媒体单元 | 起播耗时 | 首帧端到端延迟 | 平均延迟 | P95 | 卡顿 |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| HLS-3s | HLS | 3 秒切片 | 0.02s | 10.04s | 10.04s | 10.04s | 0 |
| HLS-1s | HLS | 1 秒切片 | 0.02s | 3.55s | 3.55s | 3.55s | 0 |
| HTTP-FLV | HTTP-FLV | 1 秒 GOP | 0.50s | **1.55s** | **1.55s** | 1.55s | 0 |

三个结论：

1. **HLS 的延迟主要不是网络造成的，是缓冲造成的。** 10.04 秒里，绝大部分是"播放器为了保证连续播放，主动落后直播边缘 3 个切片"。
2. **缩短切片有效。** 3 秒切片降到 1 秒，延迟从 10.04 秒降到 3.55 秒，少了 64.6%。
3. **换协议更有效。** HTTP-FLV 不需要等切片，1.55 秒就能追到直播边缘，比 HLS-3s 少 84.6%。

> 这是一次本地可复现实验，绝对数值会比公网环境低；但三种方案之间的差距来自协议机制，结论可以直接迁移。

## 二、HLS 的 10 秒延迟是怎么来的

HLS 的本质是"用文件模拟直播"：源站把流切成一个个 `.ts` 文件，播放器不断下载新的 m3u8 和切片。

一个标准 HLS 播放器的延迟大致是：

```text
端到端延迟 ≈ 切片时长 × 缓冲切片数 + 打包延迟 + 轮询间隔 + 网络下载时间
```

我们的实验参数：

- 切片时长 `L = 3s`
- 播放器起播缓冲 3 个切片
- 打包延迟 200ms
- 播放器每 `L/2` 轮询一次 m3u8
- 本机网络，下载时间接近 0

代入公式：

```text
3s × 3 + 0.2s + 1.5s ≈ 10.7s
```

实测 10.04 秒，和理论值一致。

把时间线画出来更直观：

```text
内容时间轴    0s ───── 3s ───── 6s ───── 9s ───── 12s
切片          [ seg0 ][ seg1 ][ seg2 ][ seg3 ]
可用时间        3.2s    6.2s    9.2s    12.2s
                              ▲
                         播放器在 13s 加入
                         缓冲 seg1/seg2/seg3
                         从 seg1 的 3s 处开始播
                         此时直播边缘已到 13s
                         延迟 = 13 - 3 = 10s
```

所以观众看到的 10 秒延迟，是播放器**主动选择**的结果：它宁愿多缓 3 个切片，也不愿意播一秒卡一下。

这也解释了为什么"推流端加钱、换更好的编码器"通常没用——瓶颈在播放器的缓冲区里。

## 三、实验设计：让时间线可测量

要测端到端延迟，必须知道"当前画面是哪一刻产生的"。很多 demo 只测"起播耗时"，那只能说明首帧下载快，不能说明延迟低。

这个项目里，源站给每个媒体单元都打上了绝对时间戳：

```text
┌─────────────────────────────────────────────┐
│ live-origin :18090 (Spring Boot)            │
│                                             │
│  /hls/3/demo.m3u8   ← 3 秒切片播放列表       │
│  /hls/1/demo.m3u8   ← 1 秒切片播放列表       │
│  /flv/demo.flv      ← chunked FLV 长连接     │
│                                             │
│  时间线：应用启动时刻 = 直播流 0 点            │
└─────────────────────────────────────────────┘
        ▲                         ▲
        │ HLS 播放器               │ FLV 播放器
        │ 缓冲 3 个切片            │ 缓冲 500ms
```

### 源站怎么做切片

HLS 的关键规则：**只有完整结束的切片，才能出现在 m3u8 里**。

```java
private long latestCompleteIndex(long segmentMs) {
    return (long) Math.floor((elapsedMs() - PACKAGING_DELAY_MS) / (double) segmentMs) - 1;
}
```

比如 `L=3s`、当前流已经跑了 10 秒：

```text
(10000 - 200) / 3000 = 3.26 → floor = 3 → 最新完整切片 = 2
```

切片 2 覆盖 6~9 秒，9.2 秒才可用。播放器在 10 秒时能拿到的就是它。

m3u8 里同时写入 `EXT-X-PROGRAM-DATE-TIME`，播放器据此知道每个切片的绝对时间：

```text
#EXTM3U
#EXT-X-VERSION:3
#EXT-X-TARGETDURATION:3
#EXT-X-MEDIA-SEQUENCE:0
#EXT-X-PROGRAM-DATE-TIME:2026-12-08T10:19:43.464+08:00
#EXTINF:3.000,
demo/seg-0.ts
#EXT-X-PROGRAM-DATE-TIME:2026-12-08T10:19:46.464+08:00
#EXTINF:3.000,
demo/seg-1.ts
```

### 源站怎么做 HTTP-FLV

FLV 不需要切片，它是一条 HTTP 长连接，服务端按 GOP 持续写 chunk：

```java
long target = epochMs + (nextGop + 1) * FLV_GOP_MS;
long sleepMs = target - System.currentTimeMillis();
if (sleepMs > 0) {
    Thread.sleep(sleepMs);
}
writeFlvTag(out, nextGop);
out.flush();
```

播放器中途连上来时，源站先把最后一个完整 GOP 补发过去，让它能快速起播，然后继续按 1 秒一个 GOP 实时输出。

每个 FLV tag 的 payload 里带绝对时间戳（`epochMs + gopIndex × 1000`），播放器不需要解析真实视频，也能算出当前画面的内容时间。

### 播放器怎么缓冲

HLS 播放器按真实播放器的策略工作：

```java
// 起播前先缓冲 3 个完整切片
List<Segment> initial = playlist.subList(playlist.size() - BUFFER_SEGMENTS, playlist.size());
for (Segment segment : initial) {
    download(client, segmentUrl(baseUrl, segmentSeconds, segment.index()));
}
playhead = initial.get(0).startEpochMs();
```

FLV 播放器只等一个 GOP + 500ms：

```java
long firstTagAt = System.currentTimeMillis();
playbackStartWall.set(firstTagAt + BUFFER_MS);
playbackStartContent.set(contentMs);
```

延迟采样每 500ms 一次：

```java
long playhead = playbackStartContent.get() + (now - playbackStartWall.get());
samples.add(now - playhead);
```

`now - playhead` 就是"当前画面比真实世界慢了多少"，也就是观众感知到的延迟。

## 四、为什么"起播快"会骗人

注意表里的"起播耗时"：

- HLS-3s：0.02 秒
- HTTP-FLV：0.50 秒

如果只看这个指标，HLS 反而更快。但这是本机环境：3 个 450KB 的切片从 localhost 下载，20 毫秒就完了。**起播快只说明首帧拿到了，不说明首帧是"现在"的。**

真实直播里，用户感知的是：

> 主播现在说的话，我多久之后能听到？

所以必须看"首帧端到端延迟"和"稳态延迟"。我们的 HLS 首帧内容是 10 秒前的，起播再快也没有意义。

这也是很多播放器优化的误区：一味追求"秒开"，却让播放器从很旧的切片开始播，用户看到的是"秒开的历史画面"。

## 五、把 HLS 切片从 3 秒降到 1 秒，值不值

实验数据：

| 切片时长 | 缓冲切片 | 平均延迟 | 相对 3s |
| --- | ---: | ---: | ---: |
| 3s | 3 | 10.04s | - |
| 1s | 3 | 3.55s | -64.6% |

看起来很美：只改一个参数，延迟降了 6.5 秒。但代价也要算清楚：

1. **请求数变 3 倍。** 3 秒切片时，一个观众每 3 秒拉一次切片；1 秒切片时每秒一次。万人直播间就是每秒一万个切片请求。
2. **打包和存储开销上升。** 切片更碎，源站和 CDN 的打包、索引、回源请求都更多。
3. **GOP 对齐要求更高。** 切片边界最好落在关键帧上；如果编码 GOP 是 2 秒，却切 1 秒，播放器可能拿到不含关键帧的切片，起播和 Seek 都会变差。
4. **抗抖动能力变弱。** 缓冲从 9 秒降到 3 秒，弱网下更容易卡顿。

所以 1 秒切片不是"无脑更优"，它适合延迟敏感、网络条件较好的场景；如果是弱网、跨地域、以稳定为先，3 秒切片仍然合理。

真正要低延迟，FLV 往往是更直接的选择。

## 六、生产落地：火山引擎 Live + ECS

本地项目验证的是协议和缓冲模型。上云时，推荐这样的结构：

```text
OBS / ffmpeg
    │ RTMP 推流
    ▼
火山引擎视频直播 Live（推流域名）
    │ 转码 / 录制 / 截图 / 鉴权
    ▼
火山引擎视频直播 Live（拉流域名）
    │
    ├── HTTP-FLV  → 互动主链路（延迟优先）
    └── HLS       → 回看 / 分享 / 兼容性优先
```

源站可以部署在 ECS 上，按业务峰值选择规格；推拉流域名、转码模板、录制和截图在 Live 控制台配置。

### 1. 推拉流地址不要自己拼

火山引擎 Live 的推拉流地址带时效签名。业务服务不应该自己拼 `?auth=...`，统一调用 OpenAPI：

- `GeneratePushURL`：生成推流地址；
- `GeneratePlayURL`：生成拉流地址，返回 `hls`、`flv`、`rtmp`、`udp`、`cmaf` 等协议。

项目里的 `cloud` 模块就是一个小型 CLI：

```bash
export VOLC_ACCESSKEY=...
export VOLC_SECRETKEY=...
export VOLC_LIVE_PUSH_DOMAIN=push.example.com
export VOLC_LIVE_PLAY_DOMAIN=pull.example.com
export VOLC_LIVE_APP=live
export VOLC_LIVE_STREAM=demo01

./scripts/live-url.sh
```

核心代码：

```java
GeneratePlayURLBody body = new GeneratePlayURLBody();
body.setDomain(playDomain);
body.setApp(app);
body.setStream(stream);
body.setStreamType("source");   // source / transcode / abr
body.setValidDuration(3600);

GeneratePlayURLRes response = service.generatePlayURL(body);
for (GeneratePlayURLResResultURLListItem item : response.getResult().getURLList()) {
    System.out.printf("%-5s %s%n", item.getProtocol(), item.getURL());
}
```

返回结果里的 `AuthType` 表示域名配置的鉴权类型（A / B / C / 自定义）。地址过期后重新生成即可，不要在客户端缓存过久。

### 2. 协议按链路拆分

| 场景 | 建议 | 原因 |
| --- | --- | --- |
| 电商直播、赛事、连麦互动 | HTTP-FLV | 长连接、无切片缓冲，延迟通常 1~3 秒 |
| 微信/浏览器兼容、回看、分享 | HLS | 兼容性最好，代价是切片 + 缓冲 |
| 低于 1 秒的强互动 | WebRTC 类方案 | 不在本文实验范围，需单独评估 |
| 电视/大屏 | HLS 或 RTMP | 按终端能力选择 |

同一个直播间可以同时下发多种地址：互动主链路用 FLV，分享出去的链接用 HLS，不必让所有用户承担同一种协议的成本。

### 3. 上线后看什么指标

不要只看"平均延迟"，建议至少监控：

- **首帧耗时**：从点击播放到首帧；
- **端到端延迟**：用带时间戳的测试流测量；
- **卡顿率 / 卡顿次数**：延迟再低，卡顿也会毁掉体验；
- **切片请求数 / 回源率**：缩短切片后重点看 CDN 成本和回源压力；
- **播放失败率**：按协议、地域、运营商拆分。

灰度时可以先放 1% 流量到 FLV，观察卡顿率和 CDN 成本，再逐步放量；回滚只需要把播放地址切回 HLS。

## 七、怎么复现

```bash
git clone https://github.com/zhoubiao188/volc-live-low-latency-java-demo.git
cd volc-live-low-latency-java-demo

./scripts/run-demo.sh        # 启动源站，默认 18090
./scripts/benchmark.sh       # 三个场景，各 20 秒
./scripts/stop-demo.sh       # 停止
```

打开 <http://127.0.0.1:18090/> 可以看到三种流的地址，`/api/stream-info` 会返回当前直播流的时间线信息。

项目结构：

| 模块 | 说明 |
| --- | --- |
| `live-origin` | Spring Boot 源站：HLS 切片 + HTTP-FLV |
| `player` | HLS / FLV 播放器模拟 + 延迟基准 |
| `cloud` | 火山引擎 Live OpenAPI 地址生成 CLI |

## 八、结论

回到开头的问题：主播说完 10 秒，弹幕才刷出来，问题出在哪？

- **不是编码器**：推流延迟通常只有几百毫秒；
- **不是 CDN 不够快**：本机实验没有公网，延迟依然有 10 秒；
- **是 HLS 的切片 + 播放器缓冲**：3 秒切片 × 3 片缓冲，天然就是 9 秒起步。

三个可落地的优化，按收益排序：

1. **互动场景切 HTTP-FLV**：延迟从 10 秒级降到 1~2 秒级，改动主要在播放地址；
2. **缩短 HLS 切片**：3 秒降到 1 秒，延迟降 60% 以上，但要评估请求数和弱网卡顿；
3. **调整播放器缓冲策略**：减少起播缓冲、靠近直播边缘，但要接受更高的卡顿风险。

直播延迟是一个端到端的工程问题，先搞清楚延迟产生在哪个环节，再决定花钱优化哪里，比盲目升级编码器有效得多。

项目代码和压测脚本都在 GitHub，欢迎复现和提 issue：

<https://github.com/zhoubiao188/volc-live-low-latency-java-demo>
