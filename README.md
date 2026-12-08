# 火山引擎 Live + Java 低延迟实战：同一个直播流，HLS 10 秒 vs HTTP-FLV 1.5 秒

一个可直接运行的 Java 项目，用真实的时间线回答一个问题：

> 同一个直播流，为什么 HLS 观众比主播慢 10 秒，而 HTTP-FLV 只慢 1.5 秒？

项目包含一个 Java 直播源站（同时输出 HLS 与 HTTP-FLV）、两个模拟播放器和一套可复现的延迟基准测试，并附带调用火山引擎视频直播 OpenAPI 生成推拉流地址的生产工具。

## 实测结果

环境：macOS / Apple Silicon / JDK 19 / 8 核，源站与播放器都在本机，排除公网抖动。

| 场景 | 协议 | 媒体单元 | 起播耗时 | 首帧端到端延迟 | 平均延迟 | P95 | 卡顿 |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| HLS-3s | HLS | 3 秒切片 | 0.02s | 10.04s | 10.04s | 10.04s | 0 |
| HLS-1s | HLS | 1 秒切片 | 0.02s | 3.55s | 3.55s | 3.55s | 0 |
| HTTP-FLV | HTTP-FLV | 1 秒 GOP | 0.50s | **1.55s** | **1.55s** | 1.55s | 0 |

**HTTP-FLV 相比 HLS-3s 平均延迟下降 84.6%。**

注意两个容易误读的点：

1. **起播快 ≠ 延迟低。** HLS 在本地拉 3 个切片只要 20ms，起播很快，但首帧内容是 10 秒前的；直播场景真正要优化的是端到端延迟。
2. **缩短切片有效，但收益有上限。** 3 秒切片降到 1 秒，延迟从 10.04s 降到 3.55s（-64.6%）；再往下切，请求数、打包开销和卡顿风险都会上升。

## 架构

```text
                    ┌─────────────────────────────────────┐
                    │  live-origin :18090 (Spring Boot)   │
                    │                                     │
  播放器 A ──HLS──▶ │  /hls/{sliceSeconds}/demo.m3u8       │
                    │  /hls/{sliceSeconds}/demo/seg-N.ts   │
                    │                                     │
  播放器 B ─FLV──▶  │  /flv/demo.flv  (chunked, 1s GOP)    │
                    └─────────────────────────────────────┘
                              │
                              │ 生产环境：源站部署在 ECS
                              ▼
                    ┌─────────────────────────────────────┐
                    │ 火山引擎视频直播 Live                │
                    │ · 推流域名 / 拉流域名                │
                    │ · URL 鉴权（A/B/C）                  │
                    │ · hls / flv / rtmp / cmaf 地址       │
                    └─────────────────────────────────────┘
```

## 模块

| 模块 | 说明 |
| --- | --- |
| `live-origin` | Spring Boot 直播源站：HLS 切片 + HTTP-FLV 实时输出 |
| `player` | HLS / HTTP-FLV 播放器行为模拟 + 延迟基准测试 |
| `cloud` | 调用火山引擎 Live OpenAPI 生成推流 / 拉流地址 |

## 快速开始

环境要求：JDK 17+、Maven 3.8+。

```bash
# 1. 启动源站（默认 18090 端口）
./scripts/run-demo.sh

# 2. 运行基准测试（3 个场景，每个 20 秒）
./scripts/benchmark.sh

# 3. 停止源站
./scripts/stop-demo.sh
```

浏览器打开 <http://127.0.0.1:18090/> 可以看到三种流的地址；
`/api/stream-info` 会返回直播流的时间线信息。

## 实验是怎么做的

### 源站：真实的时间线，模拟的媒体

`LiveStreamService` 以应用启动时间为直播流起点：

- **HLS**：切片 `k` 覆盖 `[k×L, (k+1)×L)`，只有切片完整结束并经过 200ms 打包延迟后，才会出现在 m3u8 中。m3u8 携带 `EXT-X-PROGRAM-DATE-TIME`，播放器据此知道每一帧的绝对时间。
- **HTTP-FLV**：每 1 秒产出一个 GOP。播放器中途连上来时，源站先补发最后一个完整 GOP，然后按 GOP 实时写出 chunk。

媒体内容本身是模拟数据，但**切片可用时间、GOP 边界、时间戳都是真实的**，因此播放器的缓冲行为和端到端延迟可以被准确测量。

### 播放器：按真实播放器的策略缓冲

- **HLS 播放器**：每 `L/2` 轮询一次 m3u8；起播前缓冲 3 个完整切片（常见的抗卡顿策略）；之后按 1 倍速消费。
- **HTTP-FLV 播放器**：建立长连接，收到第一个完整 GOP 后再缓冲 500ms 起播；之后按 1 倍速消费。

两个指标：

- **起播耗时**：点击播放到首帧的时间；
- **端到端延迟**：首帧（或当前画面）的内容时间与墙上时钟的差。直播延迟应该看这个。

### 关键代码

HLS 切片只有完整后才进入播放列表：

```java
private long latestCompleteIndex(long segmentMs) {
    return (long) Math.floor((elapsedMs() - PACKAGING_DELAY_MS) / (double) segmentMs) - 1;
}
```

HTTP-FLV 按 GOP 实时写 tag：

```java
long target = epochMs + (nextGop + 1) * FLV_GOP_MS;
long sleepMs = target - System.currentTimeMillis();
if (sleepMs > 0) {
    Thread.sleep(sleepMs);
}
writeFlvTag(out, nextGop);
out.flush();
```

播放器侧，HLS 起播时缓冲 3 个切片，FLV 只等 500ms：

```java
// HLS：3 个切片 = 3 × L 秒的内容缓冲
List<Segment> initial = playlist.subList(playlist.size() - BUFFER_SEGMENTS, playlist.size());

// FLV：收到首个 GOP 后缓冲 500ms
playbackStartWall.set(firstTagAt + BUFFER_MS);
playbackStartContent.set(contentMs);
```

## 生产环境：接入火山引擎视频直播

本地项目验证的是协议和缓冲模型。上云时，把 `live-origin` 部署到 ECS，推流端用 OBS/ffmpeg 推 RTMP，播放端按场景选择 HLS 或 HTTP-FLV。

### 1. 生成推拉流地址

不要自己拼接鉴权参数，统一调用 Live OpenAPI：

```bash
export VOLC_ACCESSKEY=...
export VOLC_SECRETKEY=...
export VOLC_LIVE_PUSH_DOMAIN=push.example.com
export VOLC_LIVE_PLAY_DOMAIN=pull.example.com
export VOLC_LIVE_APP=live
export VOLC_LIVE_STREAM=demo01

./scripts/live-url.sh
```

`cloud` 模块调用两个接口：

- `GeneratePushURL`：生成带时效签名的推流地址；
- `GeneratePlayURL`：生成拉流地址，返回 `hls`、`flv`、`rtmp`、`udp`、`cmaf` 等协议。

关键代码：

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

返回结果里的 `AuthType` 会告诉你域名配置的是 A / B / C 哪种 URL 鉴权；地址过期后重新生成即可。

### 2. 协议怎么选

| 场景 | 建议 | 原因 |
| --- | --- | --- |
| 电商直播、赛事、低延迟互动 | HTTP-FLV | 长连接、无切片缓冲，延迟通常 1~3 秒 |
| 微信/浏览器兼容、回看、弱网 | HLS | 兼容性最好，代价是切片 + 缓冲带来的延迟 |
| 低于 1 秒的强互动 | WebRTC 类方案 | 不在本文实验范围，需单独评估 |
| 电视/大屏 | HLS 或 RTMP | 按终端能力选择 |

### 3. 降低成本的两个开关

- **缩短 HLS 切片**：从 3 秒降到 1 秒，延迟能降 60% 以上，但 CDN 请求数和切片打包开销会上升，需要压测后取舍。
- **按场景分流**：互动主链路走 FLV，回看/分享链路走 HLS，不必所有用户都承担同一种协议的成本。

## 局限

- 源站和播放器都在本机，**没有模拟公网 RTT、带宽和丢包**。真实环境的绝对延迟会更高，但三种方案的相对关系不变。
- 媒体内容是模拟数据，没有真实编解码；测量的是协议、切片、缓冲造成的时间差，不包含解码耗时。
- 播放器策略是固定参数（HLS 缓冲 3 片、FLV 缓冲 500ms），不同播放器/业务参数会得到不同数值。

## License

MIT
