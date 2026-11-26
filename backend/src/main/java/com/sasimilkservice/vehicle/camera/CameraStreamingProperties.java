package com.sasimilkservice.vehicle.camera;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Binds {@code sasi.vehicle.camera.*} — how live viewing is limited and metered. Secrets (camera passwords,
 * publish secrets) never leave the server; camera credentials live in the media server's own configuration.
 *
 * @param idleTimeout           a viewing session with no heartbeat for this long is ended (spec maximum: 5 minutes)
 * @param tokenTtl              a stream token is valid this long after the last heartbeat
 * @param maxSessionDuration    hard cap on one continuous viewing session
 * @param maxSessionsPerUser    simultaneous live views for an ordinary user
 * @param maxSessionsAdmin      simultaneous live views for an administrator
 * @param maxViewersPerCamera   simultaneous viewers of the same camera
 * @param healthCheckEnabled    poll the camera provider and raise connectivity alerts
 * @param healthCheckInterval   how often cameras are polled
 * @param alertRecipients       mobile numbers that get camera alerts by SMS / WhatsApp (channels must be enabled)
 * @param iceServers            STUN / TURN URLs handed to the browser for WebRTC (TURN is needed behind strict networks)
 * @param bitrateKbps           approximate video bitrate per quality, used to estimate data usage
 * @param mediamtx              media-server (MediaMTX) endpoints
 */
@ConfigurationProperties(prefix = "sasi.vehicle.camera")
public record CameraStreamingProperties(
        Duration idleTimeout,
        Duration tokenTtl,
        Duration maxSessionDuration,
        Integer maxSessionsPerUser,
        Integer maxSessionsAdmin,
        Integer maxViewersPerCamera,
        Boolean healthCheckEnabled,
        Duration healthCheckInterval,
        List<String> alertRecipients,
        List<String> iceServers,
        Map<String, Integer> bitrateKbps,
        MediaMtx mediamtx) {

    public CameraStreamingProperties {
        if (idleTimeout == null) idleTimeout = Duration.ofSeconds(90);
        if (tokenTtl == null) tokenTtl = Duration.ofMinutes(5);
        if (maxSessionDuration == null) maxSessionDuration = Duration.ofMinutes(60);
        if (maxSessionsPerUser == null) maxSessionsPerUser = 2;
        if (maxSessionsAdmin == null) maxSessionsAdmin = 6;
        if (maxViewersPerCamera == null) maxViewersPerCamera = 5;
        if (healthCheckEnabled == null) healthCheckEnabled = true;
        if (healthCheckInterval == null) healthCheckInterval = Duration.ofMinutes(1);
        if (alertRecipients == null) alertRecipients = List.of();
        if (iceServers == null) iceServers = List.of();
        // 360p @ 10 fps up to 1080p; H.264 ballpark, audio included
        if (bitrateKbps == null || bitrateKbps.isEmpty()) {
            bitrateKbps = Map.of("LOW", 250, "MEDIUM", 500, "HIGH", 1200, "FULL_HD", 2500);
        } else {
            bitrateKbps = upper(bitrateKbps); // environment variables deliver lower-case keys
        }
        if (mediamtx == null) mediamtx = new MediaMtx(null, null, null, null, null);
    }

    /**
     * @param webrtcBaseUrl  public WHEP base, e.g. https://media.example.com:8889
     * @param hlsBaseUrl     public HLS base, e.g. https://media.example.com:8888
     * @param apiUrl         MediaMTX control API (internal), e.g. http://mediamtx:9997
     * @param publishSecret  password cameras / DVRs must use when they push a stream to the media server
     * @param qualityPaths   optional suffix per quality for cameras that expose several sub-streams
     *                       (e.g. LOW -> "_sub" gives path "cam-12_sub"); a missing entry uses the main path
     */
    public record MediaMtx(String webrtcBaseUrl, String hlsBaseUrl, String apiUrl, String publishSecret,
                           Map<String, String> qualityPaths) {
        public MediaMtx {
            qualityPaths = qualityPaths == null ? Map.of() : upper(qualityPaths);
        }
    }

    private static <V> Map<String, V> upper(Map<String, V> in) {
        Map<String, V> out = new java.util.HashMap<>();
        in.forEach((k, v) -> out.put(k.toUpperCase(java.util.Locale.ROOT), v));
        return Map.copyOf(out);
    }

    public int bitrateOf(String quality) {
        return bitrateKbps.getOrDefault(quality, 250);
    }
}
