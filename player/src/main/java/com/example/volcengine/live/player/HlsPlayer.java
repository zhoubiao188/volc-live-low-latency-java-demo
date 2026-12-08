package com.example.volcengine.live.player;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模拟一个标准 HLS 播放器的行为：
 * <ul>
 *   <li>按 targetDuration / 2 轮询 m3u8；</li>
 *   <li>起播前先缓冲 3 个完整切片（这是 HLS 播放器降低卡顿的常见策略）；</li>
 *   <li>之后按 1 倍速消费，并持续拉取新切片。</li>
 * </ul>
 * 起播耗时 = 点击播放到首帧；首帧内容延迟 = 首帧内容的时间戳与当前墙上时钟的差。
 */
public final class HlsPlayer {

    private static final String STREAM = "demo";
    private static final int BUFFER_SEGMENTS = 3;
    private static final long SAMPLE_INTERVAL_MS = 500;
    private static final long DOWNLOAD_AHEAD_MS = 3000;
    private static final Pattern SEGMENT_PATTERN = Pattern.compile("seg-(\\d+)\\.ts");

    public PlayerResult run(String baseUrl, int segmentSeconds, int runSeconds) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        long segmentMs = segmentSeconds * 1000L;
        long pollMs = Math.max(250, segmentMs / 2);
        String playlistUrl = baseUrl + "/hls/" + segmentSeconds + "/" + STREAM + ".m3u8";

        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + runSeconds * 1000L;
        long playhead = -1;
        long firstFrameAt = -1;
        long firstContentAt = -1;
        long lastTick = -1;
        long downloadedEnd = -1;
        long bytes = 0;
        int rebuffers = 0;
        Set<Long> downloaded = new HashSet<>();
        List<Long> samples = new ArrayList<>();

        while (System.currentTimeMillis() < deadline) {
            List<Segment> playlist = fetchPlaylist(client, playlistUrl);
            long now = System.currentTimeMillis();

            if (playhead < 0) {
                if (playlist.size() < BUFFER_SEGMENTS) {
                    if (now - startedAt > 30_000) {
                        throw new IllegalStateException("等待 3 个 HLS 切片超时，请检查源站");
                    }
                    Thread.sleep(pollMs);
                    continue;
                }
                List<Segment> initial = playlist.subList(playlist.size() - BUFFER_SEGMENTS,
                        playlist.size());
                for (Segment segment : initial) {
                    bytes += download(client, segmentUrl(baseUrl, segmentSeconds, segment.index()));
                    downloaded.add(segment.index());
                }
                playhead = initial.get(0).startEpochMs();
                firstFrameAt = System.currentTimeMillis();
                firstContentAt = playhead;
                lastTick = firstFrameAt;
                downloadedEnd = initial.get(initial.size() - 1).startEpochMs() + segmentMs;
                continue;
            }

            for (Segment segment : playlist) {
                if (segment.startEpochMs() > playhead + DOWNLOAD_AHEAD_MS) {
                    continue;
                }
                if (downloaded.add(segment.index())) {
                    bytes += download(client, segmentUrl(baseUrl, segmentSeconds, segment.index()));
                }
                downloadedEnd = Math.max(downloadedEnd, segment.startEpochMs() + segmentMs);
            }

            long delta = now - lastTick;
            lastTick = now;
            long next = playhead + delta;
            if (next > downloadedEnd) {
                rebuffers++;
                next = downloadedEnd;
            }
            playhead = next;
            samples.add(now - playhead);
            Thread.sleep(SAMPLE_INTERVAL_MS);
        }

        long startup = firstFrameAt < 0 ? -1 : firstFrameAt - startedAt;
        long firstFrameLatency = firstFrameAt < 0 ? -1 : firstFrameAt - firstContentAt;
        return PlayerResult.of("HLS-" + segmentSeconds + "s", "HLS", segmentSeconds + "s 切片",
                startup, firstFrameLatency, samples, rebuffers, bytes);
    }

    private List<Segment> fetchPlaylist(HttpClient client, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("m3u8 返回 " + response.statusCode());
        }
        List<Segment> segments = new ArrayList<>();
        long programDateTime = -1;
        for (String rawLine : response.body().split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("#EXT-X-PROGRAM-DATE-TIME:")) {
                programDateTime = OffsetDateTime.parse(
                        line.substring("#EXT-X-PROGRAM-DATE-TIME:".length()))
                        .toInstant().toEpochMilli();
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                Matcher matcher = SEGMENT_PATTERN.matcher(line);
                if (matcher.find()) {
                    segments.add(new Segment(Long.parseLong(matcher.group(1)), programDateTime));
                }
                programDateTime = -1;
            }
        }
        return segments;
    }

    private long download(HttpClient client, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("切片下载失败: " + response.statusCode());
        }
        return response.body().length;
    }

    private String segmentUrl(String baseUrl, int segmentSeconds, long index) {
        return baseUrl + "/hls/" + segmentSeconds + "/" + STREAM + "/seg-" + index + ".ts";
    }

    private record Segment(long index, long startEpochMs) {
    }
}
