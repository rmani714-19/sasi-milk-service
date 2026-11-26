import { useState } from 'react';
import Button from '@mui/material/Button';
import Card from '@mui/material/Card';
import CardContent from '@mui/material/CardContent';
import Dialog from '@mui/material/Dialog';
import DialogActions from '@mui/material/DialogActions';
import DialogContent from '@mui/material/DialogContent';
import DialogTitle from '@mui/material/DialogTitle';
import Grid from '@mui/material/Grid2';
import MenuItem from '@mui/material/MenuItem';
import Stack from '@mui/material/Stack';
import Table from '@mui/material/Table';
import TableBody from '@mui/material/TableBody';
import TableCell from '@mui/material/TableCell';
import TableContainer from '@mui/material/TableContainer';
import TableHead from '@mui/material/TableHead';
import TableRow from '@mui/material/TableRow';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import VideocamOffOutlinedIcon from '@mui/icons-material/VideocamOffOutlined';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../lib/api';
import { ConfirmDialog, EmptyState, QueryBoundary, TableSkeleton, useToast } from './ui';
import { StatusChip } from './StatusChip';
import { LiveCameraPlayer } from './LiveCameraPlayer';
import type { VehicleCamera, VehicleDevice } from '../api/types';

const TYPES: [string, string][] = [
  ['FRONT', 'Front Camera'],
  ['REAR', 'Rear Camera'],
  ['CABIN', 'Driver Cabin Camera'],
  ['CARGO', 'Cargo Camera'],
  ['SIDE', 'Side Camera'],
  ['OTHER', 'Other'],
];
const typeLabel = (t: string) => TYPES.find(([k]) => k === t)?.[1] ?? t;
const PROTOCOLS = ['RTSP', 'RTMP', 'WEBRTC', 'HLS', 'SDK', 'OTHER'];
const CODECS = [['H264', 'H.264'], ['H265', 'H.265 / H.265+'], ['OTHER', 'Other']];
const STATUSES = ['ACTIVE', 'INACTIVE', 'FAULTY'];

const BLANK = {
  deviceId: '', cameraType: 'FRONT', cameraName: '', providerCameraId: '', cameraChannel: '', manufacturer: '',
  model: '', serialNumber: '', streamProtocol: '', resolution: '', videoCodec: '', installedOn: '', status: 'ACTIVE',
};

const ago = (iso?: string) => {
  if (!iso) return 'never';
  const m = Math.round((Date.now() - new Date(iso).getTime()) / 60000);
  return m < 1 ? 'just now' : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.round(m / 60)} h ago` : new Date(iso).toLocaleDateString();
};

/** Cameras of one vehicle: register with full details, edit, remove, test the connection and watch live. */
export function CameraManagement({ vehicleId, canManage }: { vehicleId: number; canManage: boolean }) {
  const toast = useToast();
  const qc = useQueryClient();
  const [dialog, setDialog] = useState<{ edit: VehicleCamera | null } | null>(null);
  const [f, setF] = useState(BLANK);
  const [removing, setRemoving] = useState<VehicleCamera | null>(null);
  const [watching, setWatching] = useState<VehicleCamera | null>(null);

  const cameras = useQuery({
    queryKey: ['vehicles', vehicleId, 'cameras'],
    queryFn: async () => (await api.get<VehicleCamera[]>(`/vehicles/${vehicleId}/cameras`)).data,
  });
  const devices = useQuery({
    enabled: !!dialog,
    queryKey: ['vehicles', vehicleId, 'devices'],
    queryFn: async () => (await api.get<VehicleDevice[]>(`/vehicles/${vehicleId}/devices`)).data,
  });
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ['vehicles', vehicleId, 'cameras'] });
    qc.invalidateQueries({ queryKey: ['live-monitoring'] });
  };

  const openDialog = (edit: VehicleCamera | null) => {
    setF(
      edit
        ? {
            deviceId: String(edit.deviceId), cameraType: edit.cameraType, cameraName: edit.cameraName ?? '',
            providerCameraId: edit.providerCameraId ?? '', cameraChannel: edit.cameraChannel != null ? String(edit.cameraChannel) : '',
            manufacturer: edit.manufacturer ?? '', model: edit.model ?? '', serialNumber: edit.serialNumber ?? '',
            streamProtocol: edit.streamProtocol ?? '', resolution: edit.resolution ?? '', videoCodec: edit.videoCodec ?? '',
            installedOn: edit.installedOn ?? '', status: edit.status === 'REMOVED' ? 'INACTIVE' : edit.status,
          }
        : BLANK,
    );
    setDialog({ edit });
  };
  const set = (k: keyof typeof BLANK) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));

  const save = useMutation({
    mutationFn: async () => {
      const body = {
        deviceId: Number(f.deviceId), cameraType: f.cameraType, cameraName: f.cameraName || undefined,
        providerCameraId: f.providerCameraId || undefined, cameraChannel: f.cameraChannel ? Number(f.cameraChannel) : undefined,
        manufacturer: f.manufacturer || undefined, model: f.model || undefined, serialNumber: f.serialNumber || undefined,
        streamProtocol: f.streamProtocol || undefined, resolution: f.resolution || undefined,
        videoCodec: f.videoCodec || undefined, installedOn: f.installedOn || undefined, status: f.status,
      };
      return dialog?.edit
        ? (await api.put(`/vehicles/${vehicleId}/cameras/${dialog.edit.id}`, body)).data
        : (await api.post(`/vehicles/${vehicleId}/cameras`, body)).data;
    },
    onSuccess: () => {
      toast.success(dialog?.edit ? 'Camera updated' : 'Camera added');
      refresh();
      setDialog(null);
    },
    onError: toast.fromError,
  });

  const remove = useMutation({
    mutationFn: async (id: number) => api.delete(`/vehicles/${vehicleId}/cameras/${id}`),
    onSuccess: () => {
      toast.success('Camera removed');
      setRemoving(null);
      refresh();
    },
    onError: toast.fromError,
  });

  const test = useMutation({
    mutationFn: async (id: number) =>
      (await api.post<{ online: boolean; message: string }>(`/vehicles/${vehicleId}/cameras/${id}/test`)).data,
    onSuccess: (r) => {
      (r.online ? toast.success : toast.error)(r.message);
      refresh();
    },
    onError: toast.fromError,
  });

  return (
    <Card>
      <CardContent>
        <Stack direction="row" justifyContent="space-between" alignItems="center" sx={{ mb: 1 }}>
          <Typography variant="subtitle2" sx={{ fontWeight: 700 }}>Cameras</Typography>
          {canManage && <Button size="small" variant="contained" onClick={() => openDialog(null)}>Add camera</Button>}
        </Stack>
        <QueryBoundary
          query={cameras}
          skeleton={<TableSkeleton cols={6} />}
          empty={(d) => d.length === 0}
          emptyState={<EmptyState icon={<VideocamOffOutlinedIcon />} title="No cameras added" description="Add the cameras installed in this vehicle to watch them live." />}
        >
          {(list) => (
            <TableContainer>
              <Table size="small">
                <TableHead>
                  <TableRow>
                    <TableCell>Camera</TableCell>
                    <TableCell>Make / model</TableCell>
                    <TableCell>Serial no.</TableCell>
                    <TableCell>Stream</TableCell>
                    <TableCell>Installed</TableCell>
                    <TableCell>Connection</TableCell>
                    <TableCell align="right">Actions</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {list.map((c) => (
                    <TableRow key={c.id} hover>
                      <TableCell>
                        <Typography variant="body2" sx={{ fontWeight: 600 }}>{c.cameraName || typeLabel(c.cameraType)}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          {typeLabel(c.cameraType)}{c.cameraChannel != null ? ` · channel ${c.cameraChannel}` : ''} · ID {c.providerCameraId ?? c.id}
                        </Typography>
                      </TableCell>
                      <TableCell>{[c.manufacturer, c.model].filter(Boolean).join(' ') || '—'}</TableCell>
                      <TableCell>{c.serialNumber ?? '—'}</TableCell>
                      <TableCell>
                        {[c.streamProtocol, c.videoCodec?.replace('H', 'H.'), c.resolution].filter(Boolean).join(' · ') || '—'}
                      </TableCell>
                      <TableCell>{c.installedOn ?? '—'}</TableCell>
                      <TableCell>
                        <StatusChip
                          status={c.status !== 'ACTIVE' ? c.status : c.connectivity === 'ONLINE' ? 'ACTIVE' : c.connectivity === 'OFFLINE' ? 'FAILED' : 'DRAFT'}
                          label={c.status !== 'ACTIVE' ? c.status.toLowerCase() : c.connectivity === 'ONLINE' ? 'Online' : c.connectivity === 'OFFLINE' ? 'Offline' : 'Not checked'}
                        />
                        <Typography variant="caption" color="text.secondary" display="block">last signal {ago(c.lastHeartbeatAt)}</Typography>
                      </TableCell>
                      <TableCell align="right">
                        <Stack direction="row" spacing={0.5} justifyContent="flex-end" flexWrap="wrap" useFlexGap>
                          <Button size="small" variant="contained" disabled={c.status !== 'ACTIVE'} onClick={() => setWatching(c)}>View live</Button>
                          <Button size="small" disabled={test.isPending} onClick={() => test.mutate(c.id)}>Test</Button>
                          {canManage && <Button size="small" onClick={() => openDialog(c)}>Edit</Button>}
                          {canManage && <Button size="small" color="error" onClick={() => setRemoving(c)}>Remove</Button>}
                        </Stack>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </TableContainer>
          )}
        </QueryBoundary>
      </CardContent>

      <Dialog open={!!dialog} onClose={() => setDialog(null)} fullWidth maxWidth="sm">
        <DialogTitle>{dialog?.edit ? 'Edit camera' : 'Add a camera'}</DialogTitle>
        <DialogContent dividers>
          <Grid container spacing={2} sx={{ mt: 0 }}>
            <Grid size={{ xs: 12, sm: 6 }}>
              <TextField fullWidth label="Camera name" value={f.cameraName} onChange={set('cameraName')} />
            </Grid>
            <Grid size={{ xs: 12, sm: 6 }}>
              <TextField fullWidth select label="Camera type" value={f.cameraType} onChange={set('cameraType')}>
                {TYPES.map(([k, l]) => <MenuItem key={k} value={k}>{l}</MenuItem>)}
              </TextField>
            </Grid>
            <Grid size={{ xs: 12, sm: 6 }}>
              <TextField fullWidth select required label="Connected to device" value={f.deviceId} onChange={set('deviceId')}
                helperText={(devices.data ?? []).length === 0 && !devices.isLoading ? 'Attach a GPS/DVR device to this vehicle first' : undefined}>
                {(devices.data ?? []).map((d) => <MenuItem key={d.id} value={String(d.id)}>{d.deviceType} · {d.externalDeviceId}</MenuItem>)}
              </TextField>
            </Grid>
            <Grid size={{ xs: 12, sm: 6 }}>
              <TextField fullWidth label="Camera channel" type="number" value={f.cameraChannel} onChange={set('cameraChannel')} />
            </Grid>
            <Grid size={{ xs: 12 }}>
              <TextField fullWidth label="Camera ID (stream name on the streaming server)" value={f.providerCameraId} onChange={set('providerCameraId')}
                helperText="Leave empty to use the camera's number. Never enter a camera password here — it is kept on the streaming server." />
            </Grid>
            <Grid size={{ xs: 12, sm: 6 }}><TextField fullWidth label="Manufacturer" value={f.manufacturer} onChange={set('manufacturer')} /></Grid>
            <Grid size={{ xs: 12, sm: 6 }}><TextField fullWidth label="Model" value={f.model} onChange={set('model')} /></Grid>
            <Grid size={{ xs: 12, sm: 6 }}><TextField fullWidth label="Device serial number" value={f.serialNumber} onChange={set('serialNumber')} /></Grid>
            <Grid size={{ xs: 12, sm: 6 }}>
              <TextField fullWidth type="date" label="Installation date" value={f.installedOn} onChange={set('installedOn')} InputLabelProps={{ shrink: true }} />
            </Grid>
            <Grid size={{ xs: 12, sm: 4 }}>
              <TextField fullWidth select label="Streaming protocol" value={f.streamProtocol} onChange={set('streamProtocol')}>
                <MenuItem value="">Not set</MenuItem>
                {PROTOCOLS.map((p) => <MenuItem key={p} value={p}>{p}</MenuItem>)}
              </TextField>
            </Grid>
            <Grid size={{ xs: 12, sm: 4 }}>
              <TextField fullWidth select label="Video codec" value={f.videoCodec} onChange={set('videoCodec')}>
                <MenuItem value="">Not set</MenuItem>
                {CODECS.map(([k, l]) => <MenuItem key={k} value={k}>{l}</MenuItem>)}
              </TextField>
            </Grid>
            <Grid size={{ xs: 12, sm: 4 }}>
              <TextField fullWidth label="Resolution" placeholder="1920x1080" value={f.resolution} onChange={set('resolution')} />
            </Grid>
            {dialog?.edit && (
              <Grid size={{ xs: 12, sm: 6 }}>
                <TextField fullWidth select label="Device status" value={f.status} onChange={set('status')}>
                  {STATUSES.map((s) => <MenuItem key={s} value={s}>{s.charAt(0) + s.slice(1).toLowerCase()}</MenuItem>)}
                </TextField>
              </Grid>
            )}
          </Grid>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setDialog(null)}>Cancel</Button>
          <Button variant="contained" disabled={!f.deviceId || save.isPending} onClick={() => save.mutate()}>
            {save.isPending ? 'Saving…' : dialog?.edit ? 'Save changes' : 'Add camera'}
          </Button>
        </DialogActions>
      </Dialog>

      <ConfirmDialog
        open={!!removing}
        title="Remove this camera?"
        message="Anyone watching it is disconnected. Its viewing history and data-usage records are kept."
        confirmLabel="Remove camera"
        destructive
        busy={remove.isPending}
        onConfirm={() => removing && remove.mutate(removing.id)}
        onClose={() => setRemoving(null)}
      />

      <Dialog open={!!watching} onClose={() => setWatching(null)} fullWidth maxWidth="md">
        <DialogTitle>{watching ? watching.cameraName || typeLabel(watching.cameraType) : ''} — live</DialogTitle>
        <DialogContent dividers>
          {watching && <LiveCameraPlayer key={watching.id} cameraId={watching.id} cameraLabel={watching.cameraName || typeLabel(watching.cameraType)} />}
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setWatching(null)}>Close camera</Button>
        </DialogActions>
      </Dialog>
    </Card>
  );
}
