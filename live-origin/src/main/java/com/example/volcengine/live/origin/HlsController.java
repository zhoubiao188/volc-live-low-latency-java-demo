package com.example.volcengine.live.origin;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
public class HlsController {

    private final LiveStreamService liveStreamService;

    public HlsController(LiveStreamService liveStreamService) {
        this.liveStreamService = liveStreamService;
    }

    @GetMapping(value = "/hls/{segmentSeconds}/{stream}.m3u8",
            produces = "application/vnd.apple.mpegurl")
    public String playlist(@PathVariable int segmentSeconds, @PathVariable String stream,
                           HttpServletResponse response) {
        requireValidSegmentSeconds(segmentSeconds);
        response.setHeader("Cache-Control", "no-store");
        return liveStreamService.playlist(segmentSeconds, stream);
    }

    @GetMapping("/hls/{segmentSeconds}/{stream}/seg-{index}.ts")
    public void segment(@PathVariable int segmentSeconds, @PathVariable String stream,
                        @PathVariable long index, HttpServletResponse response) throws IOException {
        requireValidSegmentSeconds(segmentSeconds);
        byte[] body = liveStreamService.segment(segmentSeconds, index);
        response.setContentType("video/mp2t");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Segment-Index", String.valueOf(index));
        response.setHeader("X-Segment-Start-Ms",
                String.valueOf(index * segmentSeconds * 1000L));
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    private void requireValidSegmentSeconds(int segmentSeconds) {
        if (segmentSeconds < 1 || segmentSeconds > 10) {
            throw new IllegalArgumentException("segmentSeconds 必须在 1~10 之间");
        }
    }
}
