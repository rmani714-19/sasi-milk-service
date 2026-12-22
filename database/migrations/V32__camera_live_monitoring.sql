-- V32  Live camera monitoring: camera details, on-demand stream sessions, health history, data usage.

-- ---- camera details ---------------------------------------------------------
alter table vehicle_cameras
    add column manufacturer          text,
    add column model                 text,
    add column serial_number         text,
    add column stream_protocol       text check (stream_protocol in ('RTSP', 'RTMP', 'WEBRTC', 'HLS', 'SDK', 'OTHER')),
    add column resolution            text,
    add column video_codec           text check (video_codec in ('H264', 'H265', 'OTHER')),
    add column installed_on          date,
    add column connectivity          text not null default 'UNKNOWN' check (connectivity in ('ONLINE', 'OFFLINE', 'UNKNOWN')),
    add column last_heartbeat_at     timestamptz,
    add column last_status_change_at timestamptz;

alter table vehicle_cameras drop constraint vehicle_cameras_camera_type_check;
alter table vehicle_cameras add constraint vehicle_cameras_camera_type_check
    check (camera_type in ('FRONT', 'CABIN', 'REAR', 'SIDE', 'CARGO', 'OTHER'));
alter table vehicle_cameras drop constraint vehicle_cameras_status_check;
alter table vehicle_cameras add constraint vehicle_cameras_status_check
    check (status in ('ACTIVE', 'INACTIVE', 'FAULTY', 'REMOVED'));

-- ---- camera alert types ------------------------------------------------------
alter table vehicle_alerts drop constraint vehicle_alerts_alert_type_check;
alter table vehicle_alerts add constraint vehicle_alerts_alert_type_check check (alert_type in
    ('OVERSPEED', 'DEVICE_OFFLINE', 'IGNITION_ON', 'IGNITION_OFF', 'HARSH_BRAKING', 'HARSH_ACCELERATION',
     'GEOFENCE_ENTRY', 'GEOFENCE_EXIT', 'CAMERA_OFFLINE', 'CAMERA_RECONNECTED', 'STORAGE_ERROR',
     'VIDEO_SIGNAL_LOST', 'POWER_LOST', 'STORAGE_TAMPER', 'DEVICE_TAMPER', 'ACCIDENT', 'OTHER'));

-- ---- live stream sessions: one row per viewing, also the access history -------
create table camera_stream_sessions (
    id                  bigint generated always as identity primary key,
    public_id           uuid        not null default gen_random_uuid() unique,
    camera_id           bigint      not null references vehicle_cameras(id),
    vehicle_id          bigint      not null references vehicles(id),
    user_id             bigint      not null,
    username            text,
    quality             text        not null default 'LOW' check (quality in ('LOW', 'MEDIUM', 'HIGH', 'FULL_HD')),
    protocol            text,
    token_hash          text        not null,
    token_expires_at    timestamptz not null,
    status              text        not null default 'ACTIVE' check (status in ('ACTIVE', 'ENDED')),
    started_at          timestamptz not null default now(),
    last_heartbeat_at   timestamptz not null default now(),
    ended_at            timestamptz,
    end_reason          text check (end_reason in ('USER_CLOSED', 'IDLE_TIMEOUT', 'REPLACED', 'OFFLINE',
                                                   'ERROR', 'TIME_LIMIT', 'CAMERA_REMOVED')),
    client_ip           text,
    estimated_bytes     bigint      not null default 0,
    quality_changes     int         not null default 0,
    last_packet_loss    numeric(5,2),
    last_rtt_ms         int
);
create index ix_stream_session_camera on camera_stream_sessions(camera_id, status);
create index ix_stream_session_user on camera_stream_sessions(user_id, status);
create index ix_stream_session_started on camera_stream_sessions(started_at desc);
-- a user watches a camera in one place at a time; opening it again replaces the old session
create unique index uq_stream_one_active_per_user_camera
    on camera_stream_sessions(user_id, camera_id) where status = 'ACTIVE';

-- ---- connectivity history -----------------------------------------------------
create table camera_health_log (
    id           bigint generated always as identity primary key,
    camera_id    bigint      not null references vehicle_cameras(id),
    vehicle_id   bigint      not null references vehicles(id),
    connectivity text        not null check (connectivity in ('ONLINE', 'OFFLINE', 'UNKNOWN')),
    detail       text,
    checked_at   timestamptz not null default now()
);
create index ix_camera_health_camera on camera_health_log(camera_id, checked_at desc);

-- ---- data usage, one row per camera per day -----------------------------------
create table camera_usage_daily (
    camera_id        bigint not null references vehicle_cameras(id),
    vehicle_id       bigint not null references vehicles(id),
    usage_date       date   not null,
    sessions         int    not null default 0,
    seconds_streamed bigint not null default 0,
    estimated_bytes  bigint not null default 0,
    primary key (camera_id, usage_date)
);
create index ix_camera_usage_vehicle on camera_usage_daily(vehicle_id, usage_date);

-- ---- admin alert text for SMS / WhatsApp --------------------------------------
insert into notification_templates (code, channel, body) values
 ('CAMERA_ALERT', 'SMS',      'SASI MILK SERVICE: {{message}}'),
 ('CAMERA_ALERT', 'WHATSAPP', 'SASI MILK SERVICE: {{message}}')
on conflict (code, channel, locale) do nothing;
