package com.sasimilkservice.vehicle.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One person watching one camera. Doubles as the camera access history (who watched what, when, for how long). */
@Entity
@Table(name = "camera_stream_sessions")
@Getter
@Setter
public class CameraStreamSession {

    public enum Quality { LOW, MEDIUM, HIGH, FULL_HD }

    public enum Status { ACTIVE, ENDED }

    public enum EndReason { USER_CLOSED, IDLE_TIMEOUT, REPLACED, OFFLINE, ERROR, TIME_LIMIT, CAMERA_REMOVED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, updatable = false)
    private UUID publicId = UUID.randomUUID();

    @Column(name = "camera_id", nullable = false)
    private Long cameraId;

    @Column(name = "vehicle_id", nullable = false)
    private Long vehicleId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    private String username;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Quality quality = Quality.LOW;

    private String protocol;

    /** SHA-256 of the stream token; the token itself is shown to the viewer once and never stored. */
    @Column(name = "token_hash", nullable = false)
    private String tokenHash;

    @Column(name = "token_expires_at", nullable = false)
    private Instant tokenExpiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.ACTIVE;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt = Instant.now();

    @Column(name = "last_heartbeat_at", nullable = false)
    private Instant lastHeartbeatAt = Instant.now();

    @Column(name = "ended_at")
    private Instant endedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "end_reason")
    private EndReason endReason;

    @Column(name = "client_ip")
    private String clientIp;

    @Column(name = "estimated_bytes", nullable = false)
    private long estimatedBytes;

    @Column(name = "quality_changes", nullable = false)
    private int qualityChanges;

    @Column(name = "last_packet_loss")
    private BigDecimal lastPacketLoss;

    @Column(name = "last_rtt_ms")
    private Integer lastRttMs;
}
