package com.example.volcengine.live.origin;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class StatsController {

    private final LiveStreamService liveStreamService;

    public StatsController(LiveStreamService liveStreamService) {
        this.liveStreamService = liveStreamService;
    }

    @GetMapping("/api/stream-info")
    public Map<String, Object> streamInfo() {
        return liveStreamService.info();
    }

    @GetMapping(value = "/", produces = "text/html;charset=UTF-8")
    public String index() {
        return """
                <!doctype html>
                <html lang="zh-CN">
                <head><meta charset="utf-8"><title>Volcengine Live Java Demo</title></head>
                <body style="font-family: -apple-system, BlinkMacSystemFont, sans-serif; max-width: 860px; margin: 40px auto; line-height: 1.7">
                  <h1>火山引擎 Live + Java 低延迟实战</h1>
                  <p>这个源站同时输出三种直播流，用于对比端到端延迟：</p>
                  <ul>
                    <li><a href="/hls/3/demo.m3u8">HLS，3 秒切片</a>（传统 HLS 配置）</li>
                    <li><a href="/hls/1/demo.m3u8">HLS，1 秒切片</a>（缩短切片时长）</li>
                    <li><a href="/flv/demo.flv">HTTP-FLV，1 秒 GOP</a>（低延迟协议）</li>
                  </ul>
                  <p>源站状态：<a href="/api/stream-info">/api/stream-info</a></p>
                  <p>直接打开上面的地址只会下载流数据，不会渲染画面；实际延迟对比请运行
                     <code>./scripts/benchmark.sh</code>。</p>
                </body>
                </html>
                """;
    }
}
