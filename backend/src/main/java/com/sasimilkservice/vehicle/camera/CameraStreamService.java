package com.sasimilkservice.vehicle.camera;

import com.sasimilkservice.audit.spi.AuditRecorder;
import com.sasimilkservice.common.error.BusinessRuleException;
import com.sasimilkservice.common.error.NotFoundException;
import com.sasimilkservice.common.security.CurrentUser;
import com.sasimilkservice.vehicle.domain.CameraStreamSession;
import com.sasimilkservice.vehicle.domain.CameraStreamSession.EndReason;
import com.sasimilkservice.vehicle.domain.CameraStreamSession.Quality;
import com.sasimilkservice.vehicle.domain.VehicleCamera;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.StreamOffer;
import com.sasimilkservice.vehicle.repository.CameraStreamSessionRepository;
import com.sasimilkservice.vehicle.repository.VehicleCameraRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * On-demand live viewing. Nothing streams until a signed-in user opens a camera; each viewing is a session with a
 * short-lived token, kept alive by the player's heartbeat and ended the moment the player closes, goes quiet, or
 * hits a limit. Every session is also the access history: who watched which camera, when, and for how long.
 */
@Service
@Transactional(readOnly = true)
public class CameraStreamService {

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Kolkata");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final CameraStreamSessionRepository sessions;
    private final VehicleCameraRepository cameras;
    private final VehicleCameraProvider provider;
    private final CameraStreamingProperties props;
    private final CameraUsageService usage;
    private final AuditRecorder audit;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public CameraStreamService(CameraStreamSessionRepository sessions, VehicleCameraRepository cameras,
                               VehicleCameraProvider provider, CameraStreamingProperties props,
                               CameraUsageService usage, AuditRecorder audit,
                               org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.sessions = sessions;
        this.cameras = cameras;
        this.provider = provider;
        this.props = props;
        this.usage = usage;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ start

    @Transactional
    public StartResult start(long cameraId, Quality quality, String clientIp) {
        VehicleCamera cam = cameras.findById(cameraId).orElseThrow(() -> NotFoundException.of("VehicleCamera", cameraId));
        if (cam.getStatus() != VehicleCamera.Status.ACTIVE) {
            return StartResult.unavailable("This camera is not active.");
        }
        long userId = CurrentUser.id().orElseThrow(() -> new BusinessRuleException("Sign in to view a camera"));
        Quality q = quality == null ? Quality.LOW : quality;

        // Two opens of the same camera by the same person at the same instant (double click, page reload) must
        // queue up, not collide: the second one then simply replaces the first.
        jdbc.queryForObject("select pg_advisory_xact_lock(?)", Object.class, userId * 1_000_003L + cameraId);

        // opening the same camera again replaces the old view — never two streams for one person and camera
        sessions.findByUserIdAndCameraIdAndStatus(userId, cameraId, CameraStreamSession.Status.ACTIVE)
                .ifPresent(old -> {
                    finish(old, EndReason.REPLACED);
                    sessions.flush();
                });

        int limit = CurrentUser.has("ALL") ? props.maxSessionsAdmin() : props.maxSessionsPerUser();
        if (sessions.countByUserIdAndStatus(userId, CameraStreamSession.Status.ACTIVE) >= limit) {
            throw new BusinessRuleException("You already have " + limit
                    + " cameras open. Close one before opening another.");
        }
        if (sessions.countByCameraIdAndStatus(cameraId, CameraStreamSession.Status.ACTIVE) >= props.maxViewersPerCamera()) {
            throw new BusinessRuleException("This camera already has the maximum number of viewers ("
                    + props.maxViewersPerCamera() + "). Try again shortly.");
        }

        // A camera the monitor knows is offline gets one fresh check — it may just have come back.
        if (cam.getConnectivity() == VehicleCamera.Connectivity.OFFLINE && !provider.getCameraStatus(providerId(cam)).online()) {
            audit.record("VEHICLE_CAMERA_LIVE_DENIED", "VehicleCamera", cameraId, "Live view refused: camera offline");
            return StartResult.unavailable("This camera is offline"
                    + (cam.getLastHeartbeatAt() == null ? "." : " (last connected " + cam.getLastHeartbeatAt() + ")."));
        }

        String token = newToken();
        Optional<StreamOffer> offer = provider.openStream(providerId(cam), q.name(), token);
        if (offer.isEmpty()) {
            audit.record("VEHICLE_CAMERA_LIVE_DENIED", "VehicleCamera", cameraId,
                    "Live view of camera " + cameraId + " not available (provider " + provider.name() + ")");
            return StartResult.unavailable(provider.name().equals("MOCK")
                    ? "No camera streaming service is connected yet."
                    : "The camera is offline or not connected to the streaming service.");
        }

        CameraStreamSession s = new CameraStreamSession();
        s.setCameraId(cameraId);
        s.setVehicleId(cam.getVehicleId());
        s.setUserId(userId);
        s.setUsername(CurrentUser.username().orElse(null));
        s.setQuality(q);
        s.setProtocol(offer.get().protocol());
        s.setTokenHash(hash(token));
        s.setTokenExpiresAt(Instant.now().plus(props.tokenTtl()));
        s.setClientIp(clientIp);
        s = sessions.saveAndFlush(s);
        audit.record("VEHICLE_CAMERA_LIVE_VIEWED", "VehicleCamera", cameraId,
                "Live view started on vehicle %d (%s, %s)".formatted(cam.getVehicleId(), cam.getCameraType(), q));
        return StartResult.ok(s, offer.get(), props);
    }

    // -------------------------------------------------------------- heartbeat

    /** The player calls this every ~20 s. It keeps the session and its token alive and reports how the link is doing. */
    @Transactional
    public Heartbeat heartbeat(UUID publicId, BigDecimal packetLossPct, Integer rttMs) {
        CameraStreamSession s = requireOwn(publicId);
        if (s.getStatus() != CameraStreamSession.Status.ACTIVE) {
            return new Heartbeat("ENDED", null, s.getEstimatedBytes(), durationSeconds(s), null);
        }
        Instant now = Instant.now();
        if (Duration.between(s.getStartedAt(), now).compareTo(props.maxSessionDuration()) > 0) {
            finish(s, EndReason.TIME_LIMIT);
            return new Heartbeat("ENDED", null, s.getEstimatedBytes(), durationSeconds(s), null);
        }
        accrue(s, now);
        s.setLastHeartbeatAt(now);
        s.setTokenExpiresAt(now.plus(props.tokenTtl()));
        s.setLastPacketLoss(packetLossPct);
        s.setLastRttMs(rttMs);
        return new Heartbeat("ACTIVE", s.getTokenExpiresAt(), s.getEstimatedBytes(), durationSeconds(s),
                suggestLower(s.getQuality(), packetLossPct, rttMs));
    }

    // ---------------------------------------------------------------- quality

    @Transactional
    public StartResult changeQuality(UUID publicId, Quality quality) {
        CameraStreamSession s = requireOwn(publicId);
        if (s.getStatus() != CameraStreamSession.Status.ACTIVE) {
            throw new BusinessRuleException("This viewing session has ended — open the camera again");
        }
        VehicleCamera cam = cameras.findById(s.getCameraId()).orElseThrow(() -> NotFoundException.of("VehicleCamera", s.getCameraId()));
        String token = newToken();
        Optional<StreamOffer> offer = provider.openStream(providerId(cam), quality.name(), token);
        if (offer.isEmpty()) {
            finish(s, EndReason.OFFLINE);
            return StartResult.unavailable("The camera went offline.");
        }
        accrue(s, Instant.now());
        s.setQuality(quality);
        s.setQualityChanges(s.getQualityChanges() + 1);
        s.setTokenHash(hash(token));
        s.setTokenExpiresAt(Instant.now().plus(props.tokenTtl()));
        s.setLastHeartbeatAt(Instant.now());
        return StartResult.ok(s, offer.get(), props);
    }

    // ------------------------------------------------------------------- stop

    @Transactional
    public void stop(UUID publicId) {
        CameraStreamSession s = requireOwn(publicId);
        if (s.getStatus() == CameraStreamSession.Status.ACTIVE) {
            finish(s, EndReason.USER_CLOSED);
        }
    }

    /** End every live view of a camera (it was removed or deactivated). */
    @Transactional
    public void endAllFor(long cameraId, EndReason reason) {
        sessions.findByCameraIdAndStatus(cameraId, CameraStreamSession.Status.ACTIVE).forEach(s -> finish(s, reason));
    }

    // ------------------------------------------------------------- housekeeping

    /** Ends sessions whose player went quiet (closed tab, lost network) and ones past the time limit. */
    @Scheduled(fixedDelayString = "PT30S")
    @Transactional
    public void sweep() {
        Instant now = Instant.now();
        for (CameraStreamSession s : sessions.findByStatus(CameraStreamSession.Status.ACTIVE)) {
            if (s.getLastHeartbeatAt().isBefore(now.minus(props.idleTimeout()))) {
                finish(s, EndReason.IDLE_TIMEOUT);
            } else if (Duration.between(s.getStartedAt(), now).compareTo(props.maxSessionDuration()) > 0) {
                finish(s, EndReason.TIME_LIMIT);
            }
        }
    }

    // --------------------------------------------------- media server callback

    /** Does this token allow reading this path right now? Asked by the media server on every request. */
    public boolean mayRead(String token, String path) {
        if (token == null || token.isBlank() || path == null) {
            return false;
        }
        return sessions.findByTokenHashAndStatus(hash(token), CameraStreamSession.Status.ACTIVE)
                .filter(s -> s.getTokenExpiresAt().isAfter(Instant.now()))
                .flatMap(s -> cameras.findById(s.getCameraId()))
                .map(c -> path.equals(providerId(c)) || path.startsWith(providerId(c) + "_"))
                .orElse(false);
    }

    // ---------------------------------------------------------------- queries

    public List<CameraStreamSession> activeSessions() {
        return sessions.findByStatus(CameraStreamSession.Status.ACTIVE);
    }

    public List<CameraStreamSession> recentSessions(Long vehicleId) {
        return vehicleId == null ? sessions.findTop200ByOrderByStartedAtDesc()
                : sessions.findByVehicleIdOrderByStartedAtDesc(vehicleId);
    }

    // ---------------------------------------------------------------- internals

    private CameraStreamSession requireOwn(UUID publicId) {
        CameraStreamSession s = sessions.findByPublicId(publicId)
                .orElseThrow(() -> new NotFoundException("Viewing session not found"));
        boolean mine = CurrentUser.id().filter(id -> id.equals(s.getUserId())).isPresent();
        if (!mine && !CurrentUser.has("ALL")) {
            throw NotFoundException.of("Viewing session", 0);
        }
        return s;
    }

    private void finish(CameraStreamSession s, EndReason reason) {
        Instant now = Instant.now();
        accrue(s, now);
        s.setStatus(CameraStreamSession.Status.ENDED);
        s.setEndedAt(now);
        s.setEndReason(reason);
        usage.record(s.getCameraId(), s.getVehicleId(), s.getStartedAt().atZone(BUSINESS_ZONE).toLocalDate(),
                Math.max(0, Duration.between(s.getStartedAt(), now).toSeconds()), s.getEstimatedBytes());
    }

    /** Add the data that flowed since the last heartbeat (capped, so a long silence cannot inflate the figure). */
    private void accrue(CameraStreamSession s, Instant now) {
        if (s.getStatus() != CameraStreamSession.Status.ACTIVE) {
            return;
        }
        long secs = Math.min(Duration.between(s.getLastHeartbeatAt(), now).toSeconds(), props.idleTimeout().toSeconds());
        if (secs > 0) {
            s.setEstimatedBytes(s.getEstimatedBytes() + secs * props.bitrateOf(s.getQuality().name()) * 1000L / 8);
        }
    }

    private static long durationSeconds(CameraStreamSession s) {
        Instant end = s.getEndedAt() == null ? Instant.now() : s.getEndedAt();
        return Math.max(0, Duration.between(s.getStartedAt(), end).toSeconds());
    }

    /** A weak link (heavy packet loss or slow round trips) — suggest the next lower quality. */
    static Quality suggestLower(Quality current, BigDecimal lossPct, Integer rttMs) {
        boolean weak = (lossPct != null && lossPct.compareTo(new BigDecimal("5")) >= 0) || (rttMs != null && rttMs >= 800);
        if (!weak || current == Quality.LOW) {
            return null;
        }
        return Quality.values()[current.ordinal() - 1];
    }

    private static String providerId(VehicleCamera c) {
        return c.getProviderCameraId() != null ? c.getProviderCameraId() : String.valueOf(c.getId());
    }

    private static String newToken() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- results

    public record StartResult(boolean available, String message, UUID sessionId, String quality, String protocol,
                              String url, String fallbackProtocol, String fallbackUrl, Instant expiresAt,
                              List<String> iceServers, int heartbeatSeconds, int idleTimeoutSeconds, int bitrateKbps) {

        static StartResult unavailable(String message) {
            return new StartResult(false, message, null, null, null, null, null, null, null, List.of(), 0, 0, 0);
        }

        static StartResult ok(CameraStreamSession s, StreamOffer o, CameraStreamingProperties p) {
            return new StartResult(true, null, s.getPublicId(), s.getQuality().name(), o.protocol(), o.url(),
                    o.fallbackProtocol(), o.fallbackUrl(), s.getTokenExpiresAt(), p.iceServers(), 20,
                    (int) p.idleTimeout().toSeconds(), p.bitrateOf(s.getQuality().name()));
        }
    }

    public record Heartbeat(String status, Instant expiresAt, long estimatedBytes, long durationSeconds,
                            Quality suggestedQuality) {
    }
}
