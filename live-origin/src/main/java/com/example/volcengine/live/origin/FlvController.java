package com.example.volcengine.live.origin;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
public class FlvController {

    private static final Logger log = LoggerFactory.getLogger(FlvController.class);

    private final LiveStreamService liveStreamService;

    public FlvController(LiveStreamService liveStreamService) {
        this.liveStreamService = liveStreamService;
    }

    /**
     * 模拟直播 CDN 的 HTTP-FLV 拉流：服务端按 GOP 实时写 chunk，客户端边收边播。
     */
    @GetMapping("/flv/{stream}.flv")
    public void flv(@PathVariable String stream,
                    @RequestParam(defaultValue = "60") int duration,
                    HttpServletResponse response) throws IOException {
        response.setContentType("video/x-flv");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        ServletOutputStream out = response.getOutputStream();
        try {
            liveStreamService.streamFlv(out, Math.max(1, duration) * 1000L);
        } catch (IOException e) {
            // 压测结束或播放器主动断开时，写 chunk 会抛 IOException，这里属于正常现象。
            log.debug("FLV 客户端断开: {}", stream);
        }
    }
}
