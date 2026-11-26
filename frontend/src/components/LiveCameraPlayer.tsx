import { useCallback, useEffect, useRef, useState } from 'react';
import Hls from 'hls.js';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import CircularProgress from '@mui/material/CircularProgress';
import IconButton from '@mui/material/IconButton';
import MenuItem from '@mui/material/MenuItem';
import Stack from '@mui/material/Stack';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import FullscreenIcon from '@mui/icons-material/Fullscreen';
import RefreshIcon from '@mui/icons-material/Refresh';
import VolumeOffIcon from '@mui/icons-material/VolumeOff';
import VolumeUpIcon from '@mui/icons-material/VolumeUp';
import VideocamOffOutlinedIcon from '@mui/icons-material/VideocamOffOutlined';
import { api, getAccessToken } from '../lib/api';
import type { StreamHeartbeat, StreamQuality, StreamStart } from '../api/types';

export const QUALITIES: { value: StreamQuality; label: string }[] = [
  { value: 'LOW', label: 'Low - 360p' },
  { value: 'MEDIUM', label: 'Medium - 480p' },
  { value: 'HIGH', label: 'High - 720p' },
  { value: 'FULL_HD', label: 'Full HD - 1080p' },
];

type Phase = 'connecting' | 'live' | 'reconnecting' | 'offline' | 'ended' | 'error';

interface Link {
  lossPct?: number;
  rttMs?: number;
  kbps?: number;
}

const bytesLabel = (b: number) =>
  b < 1024 * 1024 ? `${Math.max(1, Math.round(b / 1024))} KB` : `${(b / 1024 / 1024).toFixed(1)} MB`;
const clock = (s: number) => `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`;

/** Good / Fair / Poor from what the browser measures on the link. */
function linkQuality(l: Link): { label: string; color: string } {
  if ((l.lossPct ?? 0) >= 5 || (l.rttMs ?? 0) >= 800) return { label: 'Poor', color: 'error.main' };
  if ((l.lossPct ?? 0) >= 1.5 || (l.rttMs ?? 0) >= 400) return { label: 'Fair', color: 'warning.main' };
  return { label: 'Good', color: 'success.main' };
}

/**
 * Live view of one vehicle camera. Nothing is requested until this component mounts; when it unmounts (player
 * closed, user navigates away, tab closed) the viewing session is ended so the camera stops streaming.
 */
export function LiveCameraPlayer({
  cameraId,
  cameraLabel,
}: {
  cameraId: number;
  cameraLabel: string;
}) {
  const [quality, setQuality] = useState<StreamQuality>('LOW'); // low data by default
  const [phase, setPhase] = useState<Phase>('connecting');
  const [message, setMessage] = useState('');
  const [muted, setMuted] = useState(true);
  const [seconds, setSeconds] = useState(0);
  const [bytes, setBytes] = useState(0);
  const [link, setLink] = useState<Link>({});
  const [protocol, setProtocol] = useState('');
  const [reloadKey, setReloadKey] = useState(0);

  const box = useRef<HTMLDivElement>(null);
  const video = useRef<HTMLVideoElement>(null);
  const session = useRef<{ id: string; heartbeatMs: number } | null>(null);
  const pc = useRef<RTCPeerConnection | null>(null);
  const hls = useRef<Hls | null>(null);
  const lastStats = useRef<{ lost: number; recv: number; bytes: number; at: number } | null>(null);
  const lastDownshift = useRef(0);
  const attempts = useRef(0);
  const qualityRef = useRef<StreamQuality>('LOW');
  qualityRef.current = quality;

  const closeTransport = useCallback(() => {
    pc.current?.close();
    pc.current = null;
    hls.current?.destroy();
    hls.current = null;
    if (video.current) {
      video.current.srcObject = null;
      video.current.removeAttribute('src');
      video.current.load();
    }
    lastStats.current = null;
  }, []);

  /** WebRTC through the media server's WHEP endpoint. Resolves once a first frame is flowing. */
  const connectWebRtc = useCallback(async (offer: StreamStart): Promise<void> => {
    const conn = new RTCPeerConnection({ iceServers: offer.iceServers.length ? [{ urls: offer.iceServers }] : [] });
    pc.current = conn;
    conn.addTransceiver('video', { direction: 'recvonly' });
    conn.addTransceiver('audio', { direction: 'recvonly' });
    const got = new Promise<void>((resolve, reject) => {
      const t = setTimeout(() => reject(new Error('no video received')), 9000);
      conn.ontrack = (e) => {
        if (video.current && e.streams[0]) video.current.srcObject = e.streams[0];
        if (e.track.kind === 'video') {
          clearTimeout(t);
          resolve();
        }
      };
      conn.onconnectionstatechange = () => {
        if (conn.connectionState === 'failed') {
          clearTimeout(t);
          reject(new Error('connection failed'));
        }
      };
    });
    await conn.setLocalDescription(await conn.createOffer());
    await new Promise<void>((resolve) => {
      if (conn.iceGatheringState === 'complete') return resolve();
      const done = () => conn.iceGatheringState === 'complete' && (conn.removeEventListener('icegatheringstatechange', done), resolve());
      conn.addEventListener('icegatheringstatechange', done);
      setTimeout(resolve, 2500);
    });
    const res = await fetch(offer.url!, {
      method: 'POST',
      headers: { 'Content-Type': 'application/sdp' },
      body: conn.localDescription!.sdp,
    });
    if (!res.ok) throw new Error(`media server answered ${res.status}`);
    await conn.setRemoteDescription({ type: 'answer', sdp: await res.text() });
    await got;
  }, []);

  /** HLS when WebRTC cannot connect: slightly more delay, but works through almost any network. */
  const connectHls = useCallback(async (url: string): Promise<void> => {
    const v = video.current!;
    if (Hls.isSupported()) {
      await new Promise<void>((resolve, reject) => {
        const h = new Hls({ lowLatencyMode: true, liveSyncDurationCount: 2, maxBufferLength: 6 });
        hls.current = h;
        const t = setTimeout(() => reject(new Error('no video received')), 15000);
        h.on(Hls.Events.MANIFEST_PARSED, () => {
          clearTimeout(t);
          v.play().catch(() => undefined);
          resolve();
        });
        h.on(Hls.Events.ERROR, (_e, d) => {
          if (d.fatal) {
            clearTimeout(t);
            reject(new Error(d.details));
          }
        });
        h.loadSource(url);
        h.attachMedia(v);
      });
    } else if (v.canPlayType('application/vnd.apple.mpegurl')) {
      v.src = url; // Safari plays HLS natively
      await v.play();
    } else {
      throw new Error('this browser cannot play the fallback stream');
    }
  }, []);

  const openTransport = useCallback(
    async (offer: StreamStart) => {
      closeTransport();
      try {
        await connectWebRtc(offer);
        setProtocol('WebRTC');
      } catch {
        if (!offer.fallbackUrl) throw new Error('could not connect');
        closeTransport();
        await connectHls(offer.fallbackUrl);
        setProtocol('HLS');
      }
      setPhase('live');
      attempts.current = 0;
    },
    [closeTransport, connectHls, connectWebRtc],
  );

  const endSession = useCallback((keepalive = false) => {
    const s = session.current;
    session.current = null;
    if (!s) return;
    if (keepalive) {
      // page is closing: a plain request could be cancelled, so ask the browser to finish it
      fetch(`/api/v1/streams/${s.id}/stop`, {
        method: 'POST',
        keepalive: true,
        headers: { Authorization: `Bearer ${getAccessToken() ?? ''}` },
      }).catch(() => undefined);
    } else {
      api.post(`/streams/${s.id}/stop`).catch(() => undefined);
    }
  }, []);

  // ---- start (and restart on refresh / reconnect) -------------------------------------------
  useEffect(() => {
    let cancelled = false;
    setPhase('connecting');
    setMessage('');
    setSeconds(0);
    setBytes(0);
    setLink({});

    const run = async () => {
      try {
        const { data } = await api.post<StreamStart>(`/cameras/${cameraId}/stream/start`, { quality: qualityRef.current });
        if (cancelled) {
          if (data.sessionId) api.post(`/streams/${data.sessionId}/stop`).catch(() => undefined);
          return;
        }
        if (!data.available || !data.sessionId) {
          setPhase('offline');
          setMessage(data.message ?? 'This camera is offline.');
          return;
        }
        session.current = { id: data.sessionId, heartbeatMs: Math.max(5, data.heartbeatSeconds) * 1000 };
        await openTransport(data);
      } catch (e) {
        if (cancelled) return;
        // a message from the server is already plain language; anything else is a transport failure
        const msg = (e as { response?: { data?: { detail?: string } } }).response?.data?.detail
          ?? 'The live picture could not be reached. The streaming service may be unavailable or the camera is not sending video. Press Try again, or check the camera under Vehicles.';
        endSession();
        setPhase('error');
        setMessage(msg);
      }
    };
    // wait a beat before asking for the stream, so a quick close / re-render never opens a camera for nothing
    const starter = setTimeout(run, 150);

    return () => {
      cancelled = true;
      clearTimeout(starter);
      closeTransport();
      endSession();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cameraId, reloadKey]);

  // ---- leaving the page ends the stream -------------------------------------------------------
  useEffect(() => {
    const bye = () => endSession(true);
    window.addEventListener('pagehide', bye);
    return () => window.removeEventListener('pagehide', bye);
  }, [endSession]);

  // ---- duration clock ---------------------------------------------------------------------------
  useEffect(() => {
    if (phase !== 'live') return;
    const t = setInterval(() => setSeconds((s) => s + 1), 1000);
    return () => clearInterval(t);
  }, [phase]);

  // ---- heartbeat: keeps the session alive, reports link health, follows quality advice ------------
  useEffect(() => {
    if (phase !== 'live') return;
    const tick = async () => {
      const s = session.current;
      if (!s) return;
      let loss: number | undefined;
      let rtt: number | undefined;
      if (pc.current) {
        try {
          const stats = await pc.current.getStats();
          let lost = 0, recv = 0, bytesIn = 0;
          stats.forEach((r) => {
            if (r.type === 'inbound-rtp' && r.kind === 'video') {
              lost = r.packetsLost ?? 0;
              recv = r.packetsReceived ?? 0;
              bytesIn = r.bytesReceived ?? 0;
            }
            if (r.type === 'candidate-pair' && r.nominated && r.currentRoundTripTime != null) rtt = Math.round(r.currentRoundTripTime * 1000);
          });
          const prev = lastStats.current;
          const now = Date.now();
          if (prev) {
            const dRecv = recv - prev.recv;
            const dLost = lost - prev.lost;
            if (dRecv + dLost > 0) loss = Math.max(0, (dLost / (dRecv + dLost)) * 100);
            const dt = (now - prev.at) / 1000;
            if (dt > 0) setLink({ lossPct: loss, rttMs: rtt, kbps: Math.round(((bytesIn - prev.bytes) * 8) / 1000 / dt) });
          }
          lastStats.current = { lost, recv, bytes: bytesIn, at: now };
        } catch {
          /* stats are best-effort */
        }
      }
      try {
        const { data } = await api.post<StreamHeartbeat>(`/streams/${s.id}/heartbeat`, {
          packetLossPct: loss != null ? Number(loss.toFixed(2)) : undefined,
          rttMs: rtt,
        });
        setBytes(data.estimatedBytes);
        if (data.status === 'ENDED') {
          session.current = null;
          closeTransport();
          setPhase('ended');
          setMessage('The viewing session ended (time limit or no activity). Press Refresh to watch again.');
          return;
        }
        // weak network: step the quality down automatically (at most once a minute)
        if (data.suggestedQuality && Date.now() - lastDownshift.current > 60_000) {
          lastDownshift.current = Date.now();
          await changeQuality(data.suggestedQuality, true);
        }
      } catch {
        /* a missed heartbeat is retried on the next tick; the server ends the session if they stop for good */
      }
    };
    const ms = session.current?.heartbeatMs ?? 20000;
    const t = setInterval(tick, ms);
    return () => clearInterval(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase]);

  // ---- lost connection -> try again a few times ----------------------------------------------------
  useEffect(() => {
    const v = video.current;
    if (!v) return;
    const onStall = () => {
      if (phase !== 'live') return;
      if (attempts.current >= 3) {
        setPhase('error');
        setMessage('The connection was lost and could not be restored.');
        return;
      }
      attempts.current += 1;
      setPhase('reconnecting');
      setTimeout(() => setReloadKey((k) => k + 1), 1500 * attempts.current);
    };
    const failed = () => pc.current && ['failed', 'closed'].includes(pc.current.connectionState) && onStall();
    const t = setInterval(failed, 3000);
    return () => clearInterval(t);
  }, [phase]);

  async function changeQuality(next: StreamQuality, auto = false) {
    setQuality(next);
    const s = session.current;
    if (!s) return; // not connected: the new quality is used on the next start
    try {
      const { data } = await api.post<StreamStart>(`/streams/${s.id}/quality`, { quality: next });
      if (!data.available) {
        setPhase('offline');
        setMessage(data.message ?? 'The camera went offline.');
        return;
      }
      setPhase('connecting');
      if (auto) setMessage('Weak network — switched to a lower quality to keep the picture smooth.');
      await openTransport(data);
      if (!auto) setMessage('');
    } catch {
      setPhase('error');
      setMessage('Could not change the quality.');
    }
  }

  const q = linkQuality(link);
  const showVideo = phase === 'live' || phase === 'connecting' || phase === 'reconnecting';

  return (
    <Box>
      <Box
        ref={box}
        sx={{ position: 'relative', bgcolor: '#000', borderRadius: 2, overflow: 'hidden', aspectRatio: '16 / 9', width: '100%' }}
      >
        <video
          ref={video}
          autoPlay
          playsInline
          muted={muted}
          style={{ width: '100%', height: '100%', objectFit: 'contain', display: showVideo ? 'block' : 'none' }}
        />
        {(phase === 'connecting' || phase === 'reconnecting') && (
          <Stack alignItems="center" justifyContent="center" spacing={1.5} sx={{ position: 'absolute', inset: 0, color: '#fff' }}>
            <CircularProgress color="inherit" size={34} />
            <Typography variant="body2">
              {phase === 'reconnecting' ? 'Connection lost — reconnecting…' : `Connecting to ${cameraLabel}…`}
            </Typography>
          </Stack>
        )}
        {(phase === 'offline' || phase === 'error' || phase === 'ended') && (
          <Stack alignItems="center" justifyContent="center" spacing={1.25} sx={{ position: 'absolute', inset: 0, color: '#fff', p: 3, textAlign: 'center' }}>
            <VideocamOffOutlinedIcon sx={{ fontSize: 44, opacity: 0.8 }} />
            <Typography sx={{ fontWeight: 600 }}>
              {phase === 'offline' ? 'Camera offline' : phase === 'ended' ? 'Session ended' : 'Cannot show the camera'}
            </Typography>
            <Typography variant="body2" sx={{ opacity: 0.85, maxWidth: 420 }}>
              {message}
            </Typography>
            <Button size="small" variant="outlined" color="inherit" onClick={() => setReloadKey((k) => k + 1)}>
              Try again
            </Button>
          </Stack>
        )}
        {phase === 'live' && (
          <Box sx={{ position: 'absolute', top: 10, left: 10, display: 'flex', alignItems: 'center', gap: 0.75, bgcolor: 'rgba(0,0,0,.55)', color: '#fff', px: 1, py: 0.25, borderRadius: 1, fontSize: 12 }}>
            <Box sx={{ width: 8, height: 8, borderRadius: '50%', bgcolor: 'error.main' }} /> LIVE · {clock(seconds)}
          </Box>
        )}
      </Box>

      {message && phase === 'live' && (
        <Typography variant="caption" color="warning.main" sx={{ display: 'block', mt: 0.75 }}>
          {message}
        </Typography>
      )}

      <Stack direction="row" spacing={1.5} alignItems="center" flexWrap="wrap" useFlexGap sx={{ mt: 1.5 }}>
        <TextField
          select
          size="small"
          label="Video quality"
          value={quality}
          onChange={(e) => changeQuality(e.target.value as StreamQuality)}
          sx={{ width: 170, flexShrink: 0 }}
        >
          {QUALITIES.map((o) => (
            <MenuItem key={o.value} value={o.value}>
              {o.label}
            </MenuItem>
          ))}
        </TextField>
        <IconButton size="small" onClick={() => setMuted((m) => !m)} aria-label={muted ? 'Unmute' : 'Mute'}>
          {muted ? <VolumeOffIcon /> : <VolumeUpIcon />}
        </IconButton>
        <IconButton size="small" onClick={() => box.current?.requestFullscreen?.()} aria-label="Full screen">
          <FullscreenIcon />
        </IconButton>
        <Button size="small" startIcon={<RefreshIcon />} onClick={() => setReloadKey((k) => k + 1)}>
          Refresh stream
        </Button>
        <Box sx={{ flex: 1 }} />
        {phase === 'live' && (
          <Stack direction="row" spacing={2} sx={{ color: 'text.secondary' }}>
            <Typography variant="caption">
              Connection: <b style={{ color: 'inherit' }}><Box component="span" sx={{ color: q.color }}>{q.label}</Box></b>
              {link.kbps != null ? ` · ${link.kbps} kbps` : ''}
            </Typography>
            <Typography variant="caption">Via {protocol}</Typography>
            <Typography variant="caption">Data used ≈ {bytesLabel(bytes)}</Typography>
          </Stack>
        )}
      </Stack>
    </Box>
  );
}
