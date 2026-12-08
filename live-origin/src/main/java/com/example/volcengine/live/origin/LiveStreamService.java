package com.example.volcengine.live.origin;

import jakarta.servlet.ServletOutputStream;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个极简的直播源站：
 * <ul>
 *   <li>以应用启动时间为直播流起点，持续"生产"媒体内容；</li>
 *   <li>HLS：按固定切片时长切片，只有切片完整落盘后才出现在 m3u8 中；</li>
 *   <li>HTTP-FLV：按 1 秒一个 GOP 实时输出，客户端连上来先补发最后一个完整 GOP。</li>
 * </ul>
 * 媒体内容本身是模拟数据，但切片时机、可用时间、时间戳都是真实的时间线，
 * 因此播放器的缓冲行为与端到端延迟可以被真实测量。
 */
@Service
public class LiveStreamService {

    /** 切片打包耗时：一个切片结束后还需要这么久才能被播放器拉到。 */
    public static final long PACKAGING_DELAY_MS = 200;

    /** m3u8 中保留的切片数量。 */
    public static final int PLAYLIST_WINDOW = 4;

    /** 模拟码率，仅用于让切片体积接近真实直播。 */
    private static final int BITRATE_KBPS = 1200;

    /** HTTP-FLV 的 GOP 时长。 */
    private static final long FLV_GOP_MS = 1000;

    private static final int FLV_TAG_PAYLOAD_BYTES = 4096;

    private static final byte[] SEGMENT_MAGIC = "VLSEG001".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FLV_MAGIC = "VLFLV001".getBytes(StandardCharsets.US_ASCII);

    private static final DateTimeFormatter PDT_FORMATTER =
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.systemDefault());

    /** 直播流起点，整个进程生命周期内保持不变。 */
    private final long epochMs = System.currentTimeMillis();

    public long epochMs() {
        return epochMs;
    }

    public long elapsedMs() {
        return System.currentTimeMillis() - epochMs;
    }

    /**
     * 返回最近 count 个已经完整可用的 HLS 切片。
     */
    public List<HlsSegment> recentSegments(int segmentSeconds, int count) {
        long segmentMs = segmentSeconds * 1000L;
        long latestIndex = latestCompleteIndex(segmentMs);
        if (latestIndex < 0) {
            return List.of();
        }
        long firstIndex = Math.max(0, latestIndex - count + 1);
        List<HlsSegment> segments = new ArrayList<>();
        for (long index = firstIndex; index <= latestIndex; index++) {
            segments.add(new HlsSegment(index, epochMs + index * segmentMs, segmentMs / 1000.0));
        }
        return segments;
    }

    public String playlist(int segmentSeconds, String stream) {
        List<HlsSegment> segments = recentSegments(segmentSeconds, PLAYLIST_WINDOW);
        StringBuilder builder = new StringBuilder(512);
        builder.append("#EXTM3U\n");
        builder.append("#EXT-X-VERSION:3\n");
        builder.append("#EXT-X-TARGETDURATION:").append(segmentSeconds).append('\n');
        builder.append("#EXT-X-MEDIA-SEQUENCE:")
                .append(segments.isEmpty() ? 0 : segments.get(0).index())
                .append('\n');
        builder.append("#EXT-X-DISCONTINUITY-SEQUENCE:0\n");
        if (segments.isEmpty()) {
            // 流刚启动时给播放器一个合法但无切片的 m3u8，播放器会继续轮询。
            return builder.toString();
        }
        for (HlsSegment segment : segments) {
            builder.append("#EXT-X-PROGRAM-DATE-TIME:")
                    .append(PDT_FORMATTER.format(Instant.ofEpochMilli(segment.startEpochMs())))
                    .append('\n');
            builder.append("#EXTINF:")
                    .append(String.format(java.util.Locale.ROOT, "%.3f", segment.durationSeconds()))
                    .append(",\n");
            builder.append(stream).append("/seg-").append(segment.index()).append(".ts\n");
        }
        return builder.toString();
    }

    public byte[] segment(int segmentSeconds, long index) {
        int size = Math.max(64, segmentSeconds * BITRATE_KBPS * 1000 / 8);
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ((i * 31 + index * 17) & 0xFF);
        }
        ByteBuffer header = ByteBuffer.wrap(data);
        header.put(SEGMENT_MAGIC);
        header.putLong(epochMs);
        header.putLong(index);
        header.putLong(epochMs + index * segmentSeconds * 1000L);
        return data;
    }

    /**
     * 以 chunked 方式持续输出 HTTP-FLV。
     *
     * @param out           响应输出流
     * @param maxDurationMs 最长推流时间，防止压测客户端异常退出后线程泄漏
     */
    public void streamFlv(ServletOutputStream out, long maxDurationMs) throws IOException {
        writeFlvHeader(out);

        long lastCompleteGop = elapsedMs() / FLV_GOP_MS - 1;
        if (lastCompleteGop >= 0) {
            // 播放器中途加入时，先把最后一个完整 GOP 发过去，便于快速起播。
            writeFlvTag(out, lastCompleteGop);
            out.flush();
        }

        long nextGop = Math.max(0, lastCompleteGop + 1);
        long deadline = System.currentTimeMillis() + maxDurationMs;
        try {
            while (System.currentTimeMillis() < deadline) {
                long target = epochMs + (nextGop + 1) * FLV_GOP_MS;
                long sleepMs = target - System.currentTimeMillis();
                if (sleepMs > 0) {
                    Thread.sleep(sleepMs);
                }
                writeFlvTag(out, nextGop);
                out.flush();
                nextGop++;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("FLV 推流被中断", e);
        }
    }

    public Map<String, Object> info() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("epochMs", epochMs);
        body.put("elapsedMs", elapsedMs());
        body.put("hlsSegments1s", recentSegments(1, PLAYLIST_WINDOW).size());
        body.put("hlsSegments3s", recentSegments(3, PLAYLIST_WINDOW).size());
        body.put("playlistWindow", PLAYLIST_WINDOW);
        body.put("packagingDelayMs", PACKAGING_DELAY_MS);
        body.put("flvGopMs", FLV_GOP_MS);
        return body;
    }

    private long latestCompleteIndex(long segmentMs) {
        return (long) Math.floor((elapsedMs() - PACKAGING_DELAY_MS) / (double) segmentMs) - 1;
    }

    private void writeFlvHeader(ServletOutputStream out) throws IOException {
        out.write(new byte[]{'F', 'L', 'V', 1, 0x01, 0, 0, 0, 9});
        writeInt32(out, 0);
        out.flush();
    }

    private void writeFlvTag(ServletOutputStream out, long gopIndex) throws IOException {
        long startEpochMs = epochMs + gopIndex * FLV_GOP_MS;
        byte[] payload = new byte[FLV_TAG_PAYLOAD_BYTES];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 13 + gopIndex * 7) & 0xFF);
        }
        ByteBuffer header = ByteBuffer.wrap(payload);
        header.put(FLV_MAGIC);
        header.putLong(epochMs);
        header.putLong(gopIndex);
        header.putLong(startEpochMs);

        long timestamp = gopIndex * FLV_GOP_MS;
        out.write(0x09); // video tag
        writeInt24(out, payload.length);
        writeInt24(out, timestamp & 0xFFFFFF);
        out.write((int) ((timestamp >> 24) & 0xFF));
        writeInt24(out, 0); // stream id
        out.write(payload);
        writeInt32(out, 11 + payload.length);
    }

    private void writeInt24(ServletOutputStream out, long value) throws IOException {
        out.write((int) ((value >> 16) & 0xFF));
        out.write((int) ((value >> 8) & 0xFF));
        out.write((int) (value & 0xFF));
    }

    private void writeInt32(ServletOutputStream out, long value) throws IOException {
        out.write((int) ((value >> 24) & 0xFF));
        out.write((int) ((value >> 16) & 0xFF));
        out.write((int) ((value >> 8) & 0xFF));
        out.write((int) (value & 0xFF));
    }

    public record HlsSegment(long index, long startEpochMs, double durationSeconds) {
    }
}
