package com.example.volcengine.live.player;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Benchmark {

    private static final Pattern ELAPSED_PATTERN = Pattern.compile("\"elapsedMs\"\\s*:\\s*(\\d+)");

    public static void main(String[] args) throws Exception {
        String baseUrl = args.length > 0 ? args[0].replaceAll("/+$", "") : "http://127.0.0.1:18090";
        int runSeconds = args.length > 1 ? Integer.parseInt(args[1]) : 20;

        System.err.println("[benchmark] 源站: " + baseUrl);
        waitForWarmup(baseUrl, 13_000);

        List<PlayerResult> results = new ArrayList<>();
        System.err.println("[benchmark] 场景 1/3: HLS 3 秒切片，运行 " + runSeconds + "s");
        results.add(new HlsPlayer().run(baseUrl, 3, runSeconds));
        System.err.println("[benchmark] 场景 2/3: HLS 1 秒切片，运行 " + runSeconds + "s");
        results.add(new HlsPlayer().run(baseUrl, 1, runSeconds));
        System.err.println("[benchmark] 场景 3/3: HTTP-FLV 1 秒 GOP，运行 " + runSeconds + "s");
        results.add(new FlvPlayer().run(baseUrl, runSeconds));
        System.err.println("[benchmark] 完成");

        printTable(results);
    }

    private static void waitForWarmup(String baseUrl, long minimumElapsedMs) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/stream-info"))
                .timeout(Duration.ofSeconds(2)).GET().build();
        for (int attempt = 0; attempt < 60; attempt++) {
            try {
                HttpResponse<String> response = client.send(request,
                        HttpResponse.BodyHandlers.ofString());
                Matcher matcher = ELAPSED_PATTERN.matcher(response.body());
                if (matcher.find() && Long.parseLong(matcher.group(1)) >= minimumElapsedMs) {
                    System.err.println("[benchmark] 源站预热完成: " + matcher.group(1) + "ms");
                    return;
                }
            } catch (Exception ignored) {
                // 源站还没起来，继续等
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("源站未就绪，请先执行 ./scripts/run-demo.sh");
    }

    private static void printTable(List<PlayerResult> results) {
        System.out.println();
        System.out.println("环境: JDK " + System.getProperty("java.version")
                + " / " + System.getProperty("os.name") + " " + System.getProperty("os.arch")
                + " / " + Runtime.getRuntime().availableProcessors() + " 核");
        System.out.println("指标: 起播耗时 = 点击播放到首帧; 首帧延迟/稳态延迟 = 画面内容时间与墙上时钟的差");
        System.out.println();
        System.out.println("| 场景 | 协议 | 媒体单元 | 起播耗时 | 首帧延迟 | 平均延迟 | P50 | P95 | 最大延迟 | 样本 | 卡顿 |");
        System.out.println("| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |");
        for (PlayerResult result : results) {
            System.out.printf(Locale.ROOT,
                    "| %s | %s | %s | %s | %s | %s | %s | %s | %s | %d | %d |%n",
                    result.scenario(), result.protocol(), result.mediaUnit(),
                    seconds(result.startupMs()), seconds(result.firstFrameLatencyMs()),
                    seconds(result.avgLatencyMs()), seconds(result.p50LatencyMs()),
                    seconds(result.p95LatencyMs()), seconds(result.maxLatencyMs()),
                    result.samples(), result.rebuffers());
        }

        if (results.size() >= 3) {
            long hls3 = results.get(0).avgLatencyMs();
            long flv = results.get(2).avgLatencyMs();
            if (hls3 > 0) {
                double drop = (hls3 - flv) * 100.0 / hls3;
                System.out.println();
                System.out.printf(Locale.ROOT,
                        "结论: HTTP-FLV 平均延迟 %s，相比 HLS-3s 的 %s 下降 %.1f%%。%n",
                        seconds(flv), seconds(hls3), drop);
            }
        }
    }

    private static String seconds(long millis) {
        return String.format(Locale.ROOT, "%.2fs", millis / 1000.0);
    }
}
