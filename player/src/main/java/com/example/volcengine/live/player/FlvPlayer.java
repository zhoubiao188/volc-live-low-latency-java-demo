package com.example.volcengine.live.player;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 模拟 HTTP-FLV 播放器：
 * <ul>
 *   <li>建立长连接后持续读取 FLV tag；</li>
 *   <li>收到第一个完整 GOP 后再缓冲 500ms 起播；</li>
 *   <li>之后按 1 倍速消费，tag 持续到达。</li>
 * </ul>
 * 与 HLS 不同，FLV 不需要等待"切片"，延迟主要来自 GOP 时长和播放器缓冲。
 */
public final class FlvPlayer {

    private static final String STREAM = "demo";
    private static final long BUFFER_MS = 500;
    private static final long SAMPLE_INTERVAL_MS = 500;

    public PlayerResult run(String baseUrl, int runSeconds) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/flv/" + STREAM + ".flv?duration=" + (runSeconds + 10)))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();

        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + runSeconds * 1000L;
        HttpResponse<InputStream> response = client.send(request,
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("FLV 返回 " + response.statusCode());
        }

        List<Long> samples = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger rebuffers = new AtomicInteger();
        AtomicLong lastTagAt = new AtomicLong(-1);
        AtomicLong playbackStartWall = new AtomicLong(-1);
        AtomicLong playbackStartContent = new AtomicLong(-1);
        long bytes = 0;

        try (InputStream raw = response.body();
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 8192))) {
            byte[] header = in.readNBytes(9);
            if (header.length < 9 || header[0] != 'F' || header[1] != 'L' || header[2] != 'V') {
                throw new IllegalStateException("不是合法的 FLV 流");
            }
            in.readNBytes(4); // PreviousTagSize0
            bytes += 13;

            ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "flv-latency-sampler");
                thread.setDaemon(true);
                return thread;
            });

            try {
                while (System.currentTimeMillis() < deadline) {
                    byte[] tagHeader = in.readNBytes(11);
                    if (tagHeader.length < 11) {
                        break;
                    }
                    int type = tagHeader[0] & 0xFF;
                    int dataSize = ((tagHeader[1] & 0xFF) << 16)
                            | ((tagHeader[2] & 0xFF) << 8)
                            | (tagHeader[3] & 0xFF);
                    long timestamp = ((long) (tagHeader[4] & 0xFF) << 16)
                            | ((long) (tagHeader[5] & 0xFF) << 8)
                            | (tagHeader[6] & 0xFF)
                            | ((long) (tagHeader[7] & 0xFF) << 24);
                    byte[] payload = in.readNBytes(dataSize);
                    in.readNBytes(4); // PreviousTagSize
                    bytes += 11 + dataSize + 4;
                    lastTagAt.set(System.currentTimeMillis());

                    if (type == 0x09 && payload.length >= 24) {
                        ByteBuffer buffer = ByteBuffer.wrap(payload);
                        byte[] magic = new byte[8];
                        buffer.get(magic);
                        long epochMs = buffer.getLong();
                        long contentMs = epochMs + timestamp;

                        if (playbackStartWall.get() < 0) {
                            long firstTagAt = System.currentTimeMillis();
                            playbackStartWall.set(firstTagAt + BUFFER_MS);
                            playbackStartContent.set(contentMs);
                            sampler.scheduleAtFixedRate(() -> {
                                long now = System.currentTimeMillis();
                                long startWall = playbackStartWall.get();
                                if (startWall < 0 || now < startWall) {
                                    return;
                                }
                                long playhead = playbackStartContent.get() + (now - startWall);
                                long lastTag = lastTagAt.get();
                                if (lastTag > 0 && now - lastTag > 2000) {
                                    rebuffers.incrementAndGet();
                                }
                                samples.add(now - playhead);
                            }, 0, SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS);
                        }
                    }
                }
            } finally {
                sampler.shutdownNow();
            }
        }

        long startup = playbackStartWall.get() < 0 ? -1 : playbackStartWall.get() - startedAt;
        long firstFrameLatency = playbackStartWall.get() < 0 ? -1
                : playbackStartWall.get() - playbackStartContent.get();
        return PlayerResult.of("HTTP-FLV", "HTTP-FLV", "1s GOP", startup, firstFrameLatency,
                new ArrayList<>(samples), rebuffers.get(), bytes);
    }
}
