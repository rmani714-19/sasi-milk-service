# Live vehicle camera monitoring

An administrator opens **Vehicles → Live Monitoring**, picks a vehicle and clicks **View Live**. Video starts only
then, at the lowest quality, and stops the moment the player closes.

## How it works

```
 vehicle camera / 4G DVR ──(RTSP, pulled on demand — or pushed by the DVR)──▶ MediaMTX ──(WebRTC · HLS fallback)──▶ browser
                                                                                 ▲
                                          every viewer request carries a short-lived token ──┘ checked with the SASI backend
```

* **SASI backend** owns who may watch what. `POST /api/v1/cameras/{id}/stream/start` creates a viewing *session* and
  returns WebRTC / HLS addresses with a one-use token. The player sends a heartbeat every 20 s; the session ends when it
  stops, when the user closes the player or leaves the page, after `idle-timeout` (default 90 s) without a heartbeat, after
  `max-session-duration` (60 min), or when the camera goes offline.
* **MediaMTX** pulls the camera only while someone watches (`sourceOnDemand`) and asks the backend
  (`POST /api/v1/media/auth`) whether each request is allowed. Camera passwords stay in `deploy/mediamtx/mediamtx.yml`.
* **Browser**: WebRTC for low delay; if it cannot connect, HLS (a little slower, works almost everywhere).

## What you get

| Need | How |
|---|---|
| One-click live view, one place for all vehicles | Live Monitoring: vehicle cards, filters (online / offline / streaming / camera disconnected) |
| Several cameras per vehicle | Camera selector in the player; Front, Rear, Driver Cabin, Cargo, Side |
| Camera details | Manufacturer, model, serial, channel, protocol, resolution, codec, install date, status — Vehicles → vehicle → Cameras |
| Low mobile data | Starts at Low 360p; on-demand pull; quality can be raised by hand and drops automatically on a weak link; idle shutdown |
| Data usage | Live "data used" figure, plus daily and monthly reports per vehicle and camera (Live Monitoring → Data usage). **Estimated** from quality × viewing time |
| Security | Short-lived session tokens (hashed in the database), no camera credentials or permanent URLs in the browser, role permission `VIEW_CAMERA`, limits on simultaneous views, every view recorded (Live Monitoring → Who watched) |
| Alerts | Camera disconnected / reconnected, storage error, video signal lost, power lost, storage removed → Vehicle Alerts, plus SMS / WhatsApp to the numbers in `alert-recipients` |
| GPS beside the video | Location, speed, driver, last GPS update, last camera signal; "View live camera" on the tracking map |

## Setting a camera up

1. Add the camera to a MediaMTX path (see `deploy/mediamtx/mediamtx.yml`).
2. In SASI: Vehicles → the vehicle → Cameras → **Add camera**. Enter its details and set **Camera ID** to the MediaMTX path name.
3. Press **Test**. Online means the media server can reach it. Then **View live**.

### Verify each camera model before you rely on it

Do not assume a camera works. Check, for each model:

* **Protocol** — does it offer RTSP (or can it push RTSP/RTMP)? Some 4G DVRs only speak a vendor protocol or need the
  manufacturer's SDK; those need a small converter in front of MediaMTX.
* **Codec** — browsers play **H.264** over WebRTC. H.265 only plays in a few browsers, so use an H.264 sub-stream for live
  viewing and keep H.265 for recording, or transcode (costly in CPU — avoid unless needed).
* **Sub-stream** — a 360p / 10 fps sub-stream is what makes mobile data small (about 0.25 Mbit/s ≈ 110 MB per hour of viewing).
* **Network** — a camera behind a SIM card usually cannot be pulled; let the DVR push to the media server instead.

## Backend settings (`sasi.vehicle.*`, or environment variables)

```
SASI_VEHICLE_PROVIDER_CAMERA_ENABLED=true            # off = no streaming service connected (the default)
SASI_VEHICLE_CAMERA_MEDIAMTX_WEBRTC_BASE_URL=https://media.example.com:8889
SASI_VEHICLE_CAMERA_MEDIAMTX_HLS_BASE_URL=https://media.example.com:8888
SASI_VEHICLE_CAMERA_MEDIAMTX_API_URL=http://mediamtx:9997        # private network only
SASI_VEHICLE_CAMERA_MEDIAMTX_PUBLISH_SECRET=<password the DVRs use to publish>
SASI_VEHICLE_CAMERA_MEDIAMTX_QUALITY_PATHS_LOW=_sub              # path suffix for sub-streams
SASI_VEHICLE_CAMERA_ICE_SERVERS=stun:stun.example.com:3478       # add TURN for strict networks
SASI_VEHICLE_CAMERA_ALERT_RECIPIENTS=9XXXXXXXXX,9YYYYYYYYY       # SMS / WhatsApp alerts (channels must be enabled)
SASI_VEHICLE_CAMERA_IDLE_TIMEOUT=PT90S   MAX_SESSION_DURATION=PT60M   MAX_SESSIONS_PER_USER=2   MAX_VIEWERS_PER_CAMERA=5
```

Keep `/api/v1/media/auth` reachable only from the media server's network. Open to viewers: HTTPS to the app, the WebRTC
address (TCP 8889 and UDP 8189) and HLS (8888), all behind TLS.

## What has and has not been verified

Verified against a real database with the media server's control API **simulated**: camera registration / edit / remove,
session start, replacement of a duplicate session, token checks (valid, wrong, other camera, no token, publish secret),
heartbeat and automatic quality step-down, quality change, stop, idle shutdown, usage and monthly reports, access history,
offline → alert + session ended + SMS queued → reconnect, the dashboard and filters, the player's states in a browser.

**Not verified: actual video.** That needs a real MediaMTX server and a camera or DVR, which were not available. The
MediaMTX address names and its HTTP-auth format, the WebRTC (WHEP) and HLS playback, adaptive quality on a real mobile link,
and H.265 behaviour must be tested on the first real camera. Camera *tampering* alerts are only raised from events a device
reports (`POST /api/v1/vehicles/{v}/cameras/{c}/events`) — they are never inferred.

## API (all under `/api/v1`)

`GET /live-monitoring/vehicles?filter=` · `GET|POST /vehicles/{id}/cameras` · `PUT|DELETE /vehicles/{id}/cameras/{cameraId}` ·
`POST /vehicles/{id}/cameras/{cameraId}/test` · `POST /cameras/{id}/stream/start` · `POST /streams/{session}/heartbeat|quality|stop` ·
`GET /vehicles/{id}/camera-usage` · `GET /camera-usage` · `GET /camera-sessions` · `GET /camera-alerts` · `POST /media/auth` (media server only).
