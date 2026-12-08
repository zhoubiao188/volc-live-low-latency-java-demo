package com.example.volcengine.live.player;

import java.util.List;

public record PlayerResult(
        String scenario,
        String protocol,
        String mediaUnit,
        long startupMs,
        long firstFrameLatencyMs,
        long avgLatencyMs,
        long p50LatencyMs,
        long p95LatencyMs,
        long maxLatencyMs,
        int samples,
        int rebuffers,
        long bytesDownloaded
) {

    public static PlayerResult of(String scenario, String protocol, String mediaUnit,
                                  long startupMs, long firstFrameLatencyMs,
                                  List<Long> latencySamples, int rebuffers, long bytes) {
        long[] sorted = latencySamples.stream().mapToLong(Long::longValue).sorted().toArray();
        long avg = latencySamples.isEmpty() ? 0
                : Math.round(latencySamples.stream().mapToLong(Long::longValue).average().orElse(0));
        long p50 = percentile(sorted, 0.50);
        long p95 = percentile(sorted, 0.95);
        long max = sorted.length == 0 ? 0 : sorted[sorted.length - 1];
        return new PlayerResult(scenario, protocol, mediaUnit, startupMs, firstFrameLatencyMs,
                avg, p50, p95, max, latencySamples.size(), rebuffers, bytes);
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int index = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }
}
