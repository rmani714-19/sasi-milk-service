package com.sasimilkservice.vehicle.camera;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/** Camera data usage: one row per camera per day, filled in as viewing sessions end. */
@Service
@Transactional(readOnly = true)
public class CameraUsageService {

    private final JdbcTemplate jdbc;

    public CameraUsageService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Add one finished viewing session to the day's totals. */
    @Transactional
    public void record(long cameraId, long vehicleId, LocalDate day, long seconds, long bytes) {
        jdbc.update("""
                insert into camera_usage_daily (camera_id, vehicle_id, usage_date, sessions, seconds_streamed, estimated_bytes)
                values (?, ?, ?, 1, ?, ?)
                on conflict (camera_id, usage_date) do update set
                    sessions = camera_usage_daily.sessions + 1,
                    seconds_streamed = camera_usage_daily.seconds_streamed + excluded.seconds_streamed,
                    estimated_bytes = camera_usage_daily.estimated_bytes + excluded.estimated_bytes
                """, cameraId, vehicleId, day, seconds, bytes);
    }

    /**
     * Usage per camera and period. {@code monthly} groups by calendar month, otherwise by day.
     * {@code vehicleId} null = every vehicle.
     */
    public List<UsageRow> usage(Long vehicleId, LocalDate from, LocalDate to, boolean monthly) {
        String period = monthly ? "date_trunc('month', u.usage_date)::date" : "u.usage_date";
        return jdbc.query("select " + period + " as period, u.vehicle_id, v.registration_number, u.camera_id,"
                        + " coalesce(c.camera_name, c.camera_type) as camera, sum(u.sessions) as sessions,"
                        + " sum(u.seconds_streamed) as seconds, sum(u.estimated_bytes) as bytes"
                        + " from camera_usage_daily u"
                        + " join vehicle_cameras c on c.id = u.camera_id join vehicles v on v.id = u.vehicle_id"
                        + " where u.usage_date between ? and ? and (?::bigint is null or u.vehicle_id = ?::bigint)"
                        + " group by 1, u.vehicle_id, v.registration_number, u.camera_id, 5"
                        + " order by 1 desc, v.registration_number, 5",
                (rs, i) -> new UsageRow(rs.getObject("period", LocalDate.class), rs.getLong("vehicle_id"),
                        rs.getString("registration_number"), rs.getLong("camera_id"), rs.getString("camera"),
                        rs.getInt("sessions"), rs.getLong("seconds"), rs.getLong("bytes")),
                from, to, vehicleId, vehicleId);
    }

    public record UsageRow(LocalDate period, long vehicleId, String registrationNumber, long cameraId,
                           String camera, int sessions, long secondsStreamed, long estimatedBytes) {
    }
}
