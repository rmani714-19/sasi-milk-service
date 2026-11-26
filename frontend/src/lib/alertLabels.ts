const LABELS: Record<string, string> = {
  OVERSPEED: 'Overspeed',
  DEVICE_OFFLINE: 'GPS device offline',
  CAMERA_OFFLINE: 'Camera disconnected',
  CAMERA_RECONNECTED: 'Camera reconnected',
  STORAGE_ERROR: 'Camera storage error',
  VIDEO_SIGNAL_LOST: 'Video signal lost',
  POWER_LOST: 'Camera power lost',
  STORAGE_TAMPER: 'Camera storage removed',
  DEVICE_TAMPER: 'Device tampering',
};

export const alertLabel = (type: string) => LABELS[type] ?? type.replace(/_/g, ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase());
