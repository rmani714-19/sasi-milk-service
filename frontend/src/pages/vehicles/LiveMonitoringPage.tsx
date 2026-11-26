import { useEffect, useMemo, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Card from '@mui/material/Card';
import CardContent from '@mui/material/CardContent';
import Chip from '@mui/material/Chip';
import Dialog from '@mui/material/Dialog';
import DialogContent from '@mui/material/DialogContent';
import DialogTitle from '@mui/material/DialogTitle';
import Grid from '@mui/material/Grid2';
import Stack from '@mui/material/Stack';
import Tab from '@mui/material/Tab';
import Table from '@mui/material/Table';
import TableBody from '@mui/material/TableBody';
import TableCell from '@mui/material/TableCell';
import TableContainer from '@mui/material/TableContainer';
import TableHead from '@mui/material/TableHead';
import TableRow from '@mui/material/TableRow';
import Tabs from '@mui/material/Tabs';
import TextField from '@mui/material/TextField';
import ToggleButton from '@mui/material/ToggleButton';
import ToggleButtonGroup from '@mui/material/ToggleButtonGroup';
import Typography from '@mui/material/Typography';
import CloseIcon from '@mui/icons-material/Close';
import LocalShippingOutlinedIcon from '@mui/icons-material/LocalShippingOutlined';
import PlaceOutlinedIcon from '@mui/icons-material/PlaceOutlined';
import VideocamOutlinedIcon from '@mui/icons-material/VideocamOutlined';
import { useQuery } from '@tanstack/react-query';
import { api } from '../../lib/api';
import { useDriverLookup } from '../../api/common';
import { useAuth } from '../../lib/auth';
import { PageHeader } from '../../components/PageHeader';
import { StatusChip } from '../../components/StatusChip';
import { LiveCameraPlayer } from '../../components/LiveCameraPlayer';
import { EmptyState, QueryBoundary, TableSkeleton } from '../../components/ui';
import type { CameraSession, CameraUsageRow, LiveCamera, VehicleLive } from '../../api/types';

const FILTERS = [
  ['ALL', 'All vehicles'],
  ['ONLINE', 'Online'],
  ['OFFLINE', 'Offline'],
  ['STREAMING', 'Streaming'],
  ['CAMERA_DISCONNECTED', 'Camera disconnected'],
] as const;

export const CAMERA_TYPE_LABEL: Record<string, string> = {
  FRONT: 'Front Camera',
  REAR: 'Rear Camera',
  CABIN: 'Driver Cabin Camera',
  CARGO: 'Cargo Camera',
  SIDE: 'Side Camera',
  OTHER: 'Camera',
};
const cameraLabel = (c: LiveCamera) => c.cameraName || CAMERA_TYPE_LABEL[c.cameraType] || 'Camera';

const bytesLabel = (b: number) =>
  b >= 1024 ** 3 ? `${(b / 1024 ** 3).toFixed(2)} GB` : b >= 1024 ** 2 ? `${(b / 1024 ** 2).toFixed(1)} MB` : `${Math.round(b / 1024)} KB`;
const ago = (iso?: string) => {
  if (!iso) return 'never';
  const m = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  return m < 1 ? 'just now' : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.round(m / 60)} h ago` : new Date(iso).toLocaleDateString();
};

const CAMERA_STATUS: Record<VehicleLive['cameraStatus'], { label: string; tone: string }> = {
  ONLINE: { label: 'Camera online', tone: 'ACTIVE' },
  PARTIAL: { label: 'Some cameras offline', tone: 'PENDING' },
  DISCONNECTED: { label: 'Camera disconnected', tone: 'FAILED' },
  NO_CAMERA: { label: 'No camera', tone: 'DRAFT' },
  UNKNOWN: { label: 'Camera status unknown', tone: 'DRAFT' },
};

export function LiveMonitoringPage() {
  const [tab, setTab] = useState(0);
  const { can } = useAuth();
  const canAudit = can('MANAGE_VEHICLES') || can('ALL');
  return (
    <>
      <PageHeader title="Live Vehicle Monitoring" subtitle="Pick a vehicle and watch its cameras live — video starts only when you ask for it" />
      <Tabs value={tab} onChange={(_, v) => setTab(v)} sx={{ mb: 2 }}>
        <Tab label="Vehicles" />
        <Tab label="Data usage" />
        {canAudit && <Tab label="Who watched" />}
      </Tabs>
      {tab === 0 && <VehiclesTab />}
      {tab === 1 && <UsageTab />}
      {tab === 2 && canAudit && <AccessTab />}
    </>
  );
}

/* ------------------------------------------------------------------ vehicles */

function VehiclesTab() {
  const nav = useNavigate();
  const [params, setParams] = useSearchParams();
  const [filter, setFilter] = useState<string>('ALL');
  const [watching, setWatching] = useState<{ vehicleId: number; cameraId?: number } | null>(null);
  const drivers = useDriverLookup();

  const list = useQuery({
    queryKey: ['live-monitoring', filter],
    queryFn: async () => (await api.get<VehicleLive[]>('/live-monitoring/vehicles', { params: { filter } })).data,
    refetchInterval: 15_000,
  });

  // /vehicles/live?vehicle=2&camera=3 opens that camera straight away (used by the tracking map)
  useEffect(() => {
    const v = Number(params.get('vehicle'));
    if (v) {
      setWatching({ vehicleId: v, cameraId: Number(params.get('camera')) || undefined });
      setParams({}, { replace: true });
    }
  }, [params, setParams]);

  const current = list.data?.find((v) => v.vehicleId === watching?.vehicleId);

  return (
    <>
      <ToggleButtonGroup
        exclusive
        size="small"
        value={filter}
        onChange={(_, v) => v && setFilter(v)}
        sx={{ mb: 2, flexWrap: 'wrap' }}
      >
        {FILTERS.map(([k, label]) => (
          <ToggleButton key={k} value={k} sx={{ textTransform: 'none', px: 1.75 }}>
            {label}
          </ToggleButton>
        ))}
      </ToggleButtonGroup>

      <QueryBoundary
        query={list}
        skeleton={<TableSkeleton cols={3} rows={4} />}
        empty={(d) => d.length === 0}
        emptyState={<EmptyState title="No vehicles match" description="Try another filter, or register vehicles and cameras under Vehicles." />}
      >
        {(rows) => (
          <Grid container spacing={2}>
            {rows.map((v) => {
              const st = CAMERA_STATUS[v.cameraStatus];
              const firstLive = v.cameras.find((c) => c.connectivity !== 'OFFLINE') ?? v.cameras[0];
              return (
                <Grid size={{ xs: 12, sm: 6, lg: 4 }} key={v.vehicleId}>
                  <Card sx={{ height: '100%' }}>
                    <CardContent>
                      <Stack direction="row" spacing={1.5} alignItems="center" sx={{ mb: 1.25 }}>
                        <Box sx={{ width: 44, height: 44, borderRadius: 2, bgcolor: 'action.hover', display: 'grid', placeItems: 'center', flexShrink: 0 }}>
                          <LocalShippingOutlinedIcon color="action" />
                        </Box>
                        <Box sx={{ minWidth: 0, flex: 1 }}>
                          <Typography sx={{ fontWeight: 700 }} noWrap>
                            {v.registrationNumber}
                          </Typography>
                          <Typography variant="caption" color="text.secondary" noWrap display="block">
                            {[v.make, v.model].filter(Boolean).join(' ') || v.code} · {v.driverId ? drivers.label(v.driverId) : 'No driver'}
                          </Typography>
                        </Box>
                        {v.activeViewers > 0 && <Chip size="small" color="error" label={`● ${v.activeViewers} watching`} />}
                      </Stack>

                      <Stack direction="row" spacing={0.75} flexWrap="wrap" useFlexGap sx={{ mb: 1.25 }}>
                        <StatusChip status={v.gpsOnline ? 'ACTIVE' : 'DRAFT'} label={v.gpsOnline ? 'GPS online' : 'GPS offline'} />
                        <StatusChip status={st.tone} label={st.label} />
                      </Stack>

                      <Typography variant="caption" color="text.secondary" display="block">
                        <PlaceOutlinedIcon sx={{ fontSize: 14, verticalAlign: -2, mr: 0.25 }} />
                        {v.latitude != null && v.longitude != null ? `${v.latitude.toFixed(4)}, ${v.longitude.toFixed(4)}` : 'No location yet'}
                        {v.speedKmph != null ? ` · ${Math.round(v.speedKmph)} km/h` : ''}
                      </Typography>
                      <Typography variant="caption" color="text.secondary" display="block" sx={{ mb: 1.5 }}>
                        Last GPS {ago(v.lastFixAt)} · last camera signal {ago(v.lastCameraHeartbeatAt)}
                      </Typography>

                      <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap>
                        <Button
                          size="small"
                          variant="contained"
                          startIcon={<VideocamOutlinedIcon />}
                          disabled={v.cameras.length === 0}
                          onClick={() => setWatching({ vehicleId: v.vehicleId, cameraId: firstLive?.id })}
                        >
                          View Live
                        </Button>
                        <Button size="small" onClick={() => nav(`/vehicles/tracking?vehicle=${v.vehicleId}`)}>
                          View Location
                        </Button>
                        <Button size="small" onClick={() => nav(`/vehicles/${v.vehicleId}`)}>
                          Camera details
                        </Button>
                      </Stack>
                    </CardContent>
                  </Card>
                </Grid>
              );
            })}
          </Grid>
        )}
      </QueryBoundary>

      <ViewerDialog vehicle={current ?? null} initialCameraId={watching?.cameraId} onClose={() => setWatching(null)} />
    </>
  );
}

/** The live view: video, camera selector, quality, and the vehicle's location and driver beside it. */
function ViewerDialog({
  vehicle,
  initialCameraId,
  onClose,
}: {
  vehicle: VehicleLive | null;
  initialCameraId?: number;
  onClose: () => void;
}) {
  const drivers = useDriverLookup();
  const [cameraId, setCameraId] = useState<number | null>(null);
  useEffect(() => {
    setCameraId(vehicle ? (initialCameraId ?? vehicle.cameras[0]?.id ?? null) : null);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [vehicle?.vehicleId, initialCameraId]);

  if (!vehicle) return null;
  const cam = vehicle.cameras.find((c) => c.id === cameraId) ?? vehicle.cameras[0];

  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
        <Box sx={{ flex: 1 }}>
          {vehicle.registrationNumber}
          <Typography component="span" variant="body2" color="text.secondary" sx={{ ml: 1 }}>
            Live view
          </Typography>
        </Box>
        <Button onClick={onClose} startIcon={<CloseIcon />} color="inherit">
          Close camera
        </Button>
      </DialogTitle>
      <DialogContent dividers>
        <Grid container spacing={2}>
          <Grid size={{ xs: 12, md: 8.5 }}>
            {vehicle.cameras.length > 1 && (
              <ToggleButtonGroup
                exclusive
                size="small"
                value={cam?.id}
                onChange={(_, v) => v && setCameraId(v)}
                sx={{ mb: 1.5, flexWrap: 'wrap' }}
              >
                {vehicle.cameras.map((c) => (
                  <ToggleButton key={c.id} value={c.id} sx={{ textTransform: 'none', gap: 0.75 }}>
                    <Box sx={{ width: 8, height: 8, borderRadius: '50%', bgcolor: c.connectivity === 'ONLINE' ? 'success.main' : c.connectivity === 'OFFLINE' ? 'error.main' : 'grey.500' }} />
                    {cameraLabel(c)}
                  </ToggleButton>
                ))}
              </ToggleButtonGroup>
            )}
            {cam && <LiveCameraPlayer key={cam.id} cameraId={cam.id} cameraLabel={cameraLabel(cam)} />}
          </Grid>
          <Grid size={{ xs: 12, md: 3.5 }}>
            <Stack spacing={1.25}>
              <Info label="Driver" value={vehicle.driverId ? drivers.label(vehicle.driverId) : 'Not assigned'} />
              <Info
                label="Location"
                value={vehicle.latitude != null && vehicle.longitude != null ? `${vehicle.latitude.toFixed(5)}, ${vehicle.longitude.toFixed(5)}` : 'No GPS fix yet'}
              />
              <Info label="Movement" value={vehicle.speedKmph != null ? (vehicle.speedKmph >= 5 ? `Moving · ${Math.round(vehicle.speedKmph)} km/h` : 'Stopped') : '—'} />
              <Info label="Last GPS update" value={ago(vehicle.lastFixAt)} />
              <Info label="Last camera signal" value={ago(cam?.lastHeartbeatAt)} />
              <Info label="GPS" value={vehicle.gpsOnline ? 'Online' : 'Offline'} />
              {vehicle.latitude != null && vehicle.longitude != null && (
                <Button
                  size="small"
                  variant="outlined"
                  href={`https://www.openstreetmap.org/?mlat=${vehicle.latitude}&mlon=${vehicle.longitude}#map=16/${vehicle.latitude}/${vehicle.longitude}`}
                  target="_blank"
                  rel="noreferrer"
                >
                  Open map
                </Button>
              )}
            </Stack>
          </Grid>
        </Grid>
      </DialogContent>
    </Dialog>
  );
}

function Info({ label, value }: { label: string; value: string }) {
  return (
    <Box>
      <Typography variant="caption" color="text.secondary" display="block">
        {label}
      </Typography>
      <Typography variant="body2" sx={{ fontWeight: 600 }}>
        {value}
      </Typography>
    </Box>
  );
}

/* ------------------------------------------------------------------ data usage */

function UsageTab() {
  const [period, setPeriod] = useState<'daily' | 'monthly'>('daily');
  const iso = (d: Date) => d.toISOString().slice(0, 10);
  const [from, setFrom] = useState(iso(new Date(Date.now() - 30 * 86400000)));
  const [to, setTo] = useState(iso(new Date()));

  const rows = useQuery({
    queryKey: ['camera-usage', period, from, to],
    queryFn: async () => (await api.get<CameraUsageRow[]>('/camera-usage', { params: { period, from, to } })).data,
  });

  const totals = useMemo(() => {
    const t = new Map<string, { vehicle: string; bytes: number; seconds: number; sessions: number }>();
    for (const r of rows.data ?? []) {
      const x = t.get(r.registrationNumber) ?? { vehicle: r.registrationNumber, bytes: 0, seconds: 0, sessions: 0 };
      x.bytes += r.estimatedBytes;
      x.seconds += r.secondsStreamed;
      x.sessions += r.sessions;
      t.set(r.registrationNumber, x);
    }
    return [...t.values()].sort((a, b) => b.bytes - a.bytes);
  }, [rows.data]);
  const grand = totals.reduce((s, x) => s + x.bytes, 0);

  return (
    <>
      <Card sx={{ mb: 2 }}>
        <CardContent>
          <Stack direction="row" spacing={2} alignItems="center" flexWrap="wrap" useFlexGap>
            <ToggleButtonGroup exclusive size="small" value={period} onChange={(_, v) => v && setPeriod(v)}>
              <ToggleButton value="daily" sx={{ textTransform: 'none' }}>Daily</ToggleButton>
              <ToggleButton value="monthly" sx={{ textTransform: 'none' }}>Monthly</ToggleButton>
            </ToggleButtonGroup>
            <TextField type="date" size="small" label="From" value={from} onChange={(e) => setFrom(e.target.value)} InputLabelProps={{ shrink: true }} sx={{ width: 170, flexShrink: 0 }} />
            <TextField type="date" size="small" label="To" value={to} onChange={(e) => setTo(e.target.value)} InputLabelProps={{ shrink: true }} sx={{ width: 170, flexShrink: 0 }} />
            <Typography variant="body2" color="text.secondary">
              Total in range: <b>{bytesLabel(grand)}</b> (estimated from stream quality and viewing time)
            </Typography>
          </Stack>
        </CardContent>
      </Card>

      {totals.length > 0 && (
        <Stack direction="row" spacing={1} flexWrap="wrap" useFlexGap sx={{ mb: 2 }}>
          {totals.map((t) => (
            <Chip key={t.vehicle} label={`${t.vehicle} · ${bytesLabel(t.bytes)} · ${Math.round(t.seconds / 60)} min`} variant="outlined" />
          ))}
        </Stack>
      )}

      <Card>
        <QueryBoundary
          query={rows}
          skeleton={<TableSkeleton cols={6} />}
          empty={(d) => d.length === 0}
          emptyState={<EmptyState title="No camera usage yet" description="Usage appears here after someone watches a camera." />}
        >
          {(d) => (
            <TableContainer sx={{ maxHeight: 'calc(100vh - 400px)' }}>
              <Table size="small" stickyHeader>
                <TableHead>
                  <TableRow>
                    <TableCell>{period === 'daily' ? 'Date' : 'Month'}</TableCell>
                    <TableCell>Vehicle</TableCell>
                    <TableCell>Camera</TableCell>
                    <TableCell align="right">Views</TableCell>
                    <TableCell align="right">Time watched</TableCell>
                    <TableCell align="right">Data used (est.)</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {d.map((r, i) => (
                    <TableRow key={i} hover>
                      <TableCell>{period === 'monthly' ? r.period.slice(0, 7) : r.period}</TableCell>
                      <TableCell sx={{ fontWeight: 600 }}>{r.registrationNumber}</TableCell>
                      <TableCell>{r.camera}</TableCell>
                      <TableCell align="right">{r.sessions}</TableCell>
                      <TableCell align="right">{Math.floor(r.secondsStreamed / 60)} min {r.secondsStreamed % 60}s</TableCell>
                      <TableCell align="right" sx={{ fontWeight: 600 }}>{bytesLabel(r.estimatedBytes)}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </TableContainer>
          )}
        </QueryBoundary>
      </Card>
    </>
  );
}

/* ------------------------------------------------------------------ who watched */

const END_LABEL: Record<string, string> = {
  USER_CLOSED: 'Closed by user',
  IDLE_TIMEOUT: 'No activity — stopped automatically',
  REPLACED: 'Opened again',
  OFFLINE: 'Camera went offline',
  ERROR: 'Error',
  TIME_LIMIT: 'Time limit reached',
  CAMERA_REMOVED: 'Camera removed',
};

function AccessTab() {
  const q = useQuery({
    queryKey: ['camera-sessions'],
    queryFn: async () => (await api.get<CameraSession[]>('/camera-sessions')).data,
    refetchInterval: 20_000,
  });
  return (
    <Card>
      <QueryBoundary
        query={q}
        skeleton={<TableSkeleton cols={6} />}
        empty={(d) => d.length === 0}
        emptyState={<EmptyState title="Nobody has watched a camera yet" description="Every live view is recorded here: who, which camera, when and for how long." />}
      >
        {(d) => (
          <TableContainer sx={{ maxHeight: 'calc(100vh - 300px)' }}>
            <Table size="small" stickyHeader>
              <TableHead>
                <TableRow>
                  <TableCell>User</TableCell>
                  <TableCell>Vehicle / camera</TableCell>
                  <TableCell>Started</TableCell>
                  <TableCell>Length</TableCell>
                  <TableCell>Quality</TableCell>
                  <TableCell>From</TableCell>
                  <TableCell>Ended</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {d.map((s) => {
                  const end = s.endedAt ? new Date(s.endedAt).getTime() : Date.now();
                  const secs = Math.max(0, Math.round((end - new Date(s.startedAt).getTime()) / 1000));
                  return (
                    <TableRow key={s.id} hover>
                      <TableCell sx={{ fontWeight: 600 }}>{s.username ?? `User ${s.userId}`}</TableCell>
                      <TableCell>Vehicle #{s.vehicleId} · camera #{s.cameraId}</TableCell>
                      <TableCell>{new Date(s.startedAt).toLocaleString()}</TableCell>
                      <TableCell>{Math.floor(secs / 60)} min {secs % 60}s</TableCell>
                      <TableCell>{s.quality}</TableCell>
                      <TableCell>{s.clientIp ?? '—'}</TableCell>
                      <TableCell>
                        {s.status === 'ACTIVE' ? (
                          <Chip size="small" color="error" label="Watching now" />
                        ) : (
                          END_LABEL[s.endReason ?? ''] ?? s.endReason ?? '—'
                        )}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </TableContainer>
        )}
      </QueryBoundary>
    </Card>
  );
}

