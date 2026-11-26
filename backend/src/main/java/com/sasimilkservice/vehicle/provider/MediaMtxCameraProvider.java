package com.sasimilkservice.vehicle.provider;

import com.sasimilkservice.vehicle.camera.CameraStreamingProperties;
import com.sasimilkservice.vehicle.camera.CameraStreamingProperties.MediaMtx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Live camera access through a MediaMTX media server. The cameras / DVRs are configured in MediaMTX (on demand:
 * the camera is only pulled while someone watches), so camera passwords and permanent RTSP URLs stay on the
 * server. The browser gets WebRTC (WHEP) and HLS URLs that carry a short-lived session token; MediaMTX asks this
 * application (see {@code MediaAuthController}) whether each request is allowed.
 *
 * <p>Enable with {@code sasi.vehicle.provider.camera.enabled=true} and the {@code sasi.vehicle.camera.mediamtx.*}
 * addresses. The camera's {@code providerCameraId} is its MediaMTX path name.
 */
@Component
@ConditionalOnProperty(prefix = "sasi.vehicle.provider.camera", name = "enabled", havingValue = "true")
public class MediaMtxCameraProvider implements VehicleCameraProvider {

    private static final Logger log = LoggerFactory.getLogger(MediaMtxCameraProvider.class);

    private final MediaMtx cfg;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public MediaMtxCameraProvider(CameraStreamingProperties props) {
        this.cfg = props.mediamtx();
    }

    @Override
    public String name() {
        return "MEDIAMTX";
    }

    /** Online = the media server knows the path and its camera is connected (or can be pulled on demand). */
    @Override
    public CameraStatus getCameraStatus(String providerCameraId) {
        if (cfg.apiUrl() == null || cfg.apiUrl().isBlank()) {
            return new CameraStatus(false, null);
        }
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(
                            URI.create(trim(cfg.apiUrl()) + "/v3/paths/get/" + encode(providerCameraId)))
                    .timeout(Duration.ofSeconds(4)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                return new CameraStatus(false, null);
            }
            String body = r.body();
            boolean ready = body.contains("\"ready\":true") || body.contains("\"ready\": true");
            // a pull-on-demand path is not "ready" until someone watches; treat a configured source as reachable
            boolean onDemand = body.contains("\"sourceOnDemand\":true") || body.contains("\"sourceOnDemand\": true");
            return new CameraStatus(ready || onDemand, ready ? Instant.now() : null);
        } catch (Exception e) {
            log.warn("MediaMTX status check failed for {}: {}", providerCameraId, e.toString());
            return new CameraStatus(false, null);
        }
    }

    @Override
    public Optional<LiveStreamInfo> getLiveStream(String providerCameraId) {
        return Optional.empty(); // viewing always goes through a session (openStream)
    }

    @Override
    public Optional<StreamOffer> openStream(String providerCameraId, String quality, String token) {
        if (cfg.webrtcBaseUrl() == null || cfg.webrtcBaseUrl().isBlank()) {
            return Optional.empty();
        }
        String path = pathFor(providerCameraId, quality);
        String q = "?token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        String whep = trim(cfg.webrtcBaseUrl()) + "/" + path + "/whep" + q;
        String hls = cfg.hlsBaseUrl() == null || cfg.hlsBaseUrl().isBlank()
                ? null : trim(cfg.hlsBaseUrl()) + "/" + path + "/index.m3u8" + q;
        return Optional.of(new StreamOffer("WEBRTC", whep, hls == null ? null : "HLS", hls));
    }

    @Override
    public Optional<PlaybackInfo> getPlayback(String providerCameraId, Instant from, Instant to) {
        return Optional.empty();
    }

    @Override
    public List<RecordingSummary> getRecordingList(String providerCameraId, Instant from, Instant to) {
        return List.of();
    }

    /** The MediaMTX path for a camera at a quality: the main path, plus a sub-stream suffix when one is configured. */
    public String pathFor(String providerCameraId, String quality) {
        return providerCameraId + cfg.qualityPaths().getOrDefault(quality, "");
    }

    private static String trim(String u) {
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
