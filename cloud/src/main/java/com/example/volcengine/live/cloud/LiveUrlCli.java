package com.example.volcengine.live.cloud;

import com.volcengine.model.live.v20230101.GeneratePlayURLBody;
import com.volcengine.model.live.v20230101.GeneratePlayURLRes;
import com.volcengine.model.live.v20230101.GeneratePlayURLResResultURLListItem;
import com.volcengine.model.live.v20230101.GeneratePushURLBody;
import com.volcengine.model.live.v20230101.GeneratePushURLRes;
import com.volcengine.service.live.v20230101.LiveService;

import java.util.List;

/**
 * 生产环境用的地址生成工具：
 * <pre>
 *   export VOLC_ACCESSKEY=...
 *   export VOLC_SECRETKEY=...
 *   export VOLC_LIVE_PUSH_DOMAIN=push.example.com
 *   export VOLC_LIVE_PLAY_DOMAIN=pull.example.com
 *   ./scripts/live-url.sh
 * </pre>
 * 火山引擎 Live 的推拉流地址都带有时效签名，业务服务不应自行拼接，
 * 统一调用 GeneratePushURL / GeneratePlayURL，由云端按域名配置的鉴权类型生成。
 */
public final class LiveUrlCli {

    public static void main(String[] args) throws Exception {
        String accessKey = requireEnv("VOLC_ACCESSKEY");
        String secretKey = requireEnv("VOLC_SECRETKEY");
        String pushDomain = requireEnv("VOLC_LIVE_PUSH_DOMAIN");
        String playDomain = requireEnv("VOLC_LIVE_PLAY_DOMAIN");
        String app = envOrDefault("VOLC_LIVE_APP", "live");
        String stream = envOrDefault("VOLC_LIVE_STREAM", "demo01");
        int validSeconds = Integer.parseInt(envOrDefault("VOLC_LIVE_URL_TTL", "3600"));

        LiveService service = LiveService.getInstance();
        service.setAccessKey(accessKey);
        service.setSecretKey(secretKey);
        String region = System.getenv("VOLC_REGION");
        if (region != null && !region.isBlank()) {
            service.setRegion(region);
        }

        GeneratePushURLBody pushBody = new GeneratePushURLBody();
        pushBody.setDomain(pushDomain);
        pushBody.setApp(app);
        pushBody.setStream(stream);
        pushBody.setValidDuration(validSeconds);

        GeneratePushURLRes pushResponse = service.generatePushURL(pushBody);
        List<String> pushUrls = pushResponse.getResult().getPushURLList();
        System.out.println("推流地址（RTMP，OBS/ffmpeg 使用）：");
        for (String url : pushUrls) {
            System.out.println("  " + url);
        }

        GeneratePlayURLBody playBody = new GeneratePlayURLBody();
        playBody.setDomain(playDomain);
        playBody.setApp(app);
        playBody.setStream(stream);
        playBody.setStreamType("source");
        playBody.setValidDuration(validSeconds);

        GeneratePlayURLRes playResponse = service.generatePlayURL(playBody);
        System.out.println();
        System.out.println("拉流地址（按协议选择）：");
        for (GeneratePlayURLResResultURLListItem item : playResponse.getResult().getURLList()) {
            System.out.printf("  %-5s %s%n", item.getProtocol(), item.getURL());
        }
        System.out.println();
        System.out.println("鉴权类型: " + playResponse.getResult().getAuthType()
                + "（空表示该域名未配置 URL 鉴权）");
        System.out.println("地址有效期: " + validSeconds + " 秒");
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少环境变量 " + name);
        }
        return value;
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
