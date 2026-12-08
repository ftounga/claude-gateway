/** F-289 — comment un appareil a reçu son badge. */
export type DeviceOrigin = 'PREBADGE' | 'ACTIVATION' | 'LINK' | 'RECOVERY';

/** Un appareil approuvé du compte (`GET /api/devices`). */
export interface ApprovedDevice {
  id: string;
  label: string;
  userAgent: string | null;
  origin: DeviceOrigin;
  createdAt: string;
  lastSeenAt: string;
  /** Vrai pour l'appareil qui fait la requête. */
  current: boolean;
}

/** Un lien d'ajout à usage unique (`POST /api/devices/enrollment-links`). */
export interface EnrollmentLink {
  url: string;
  expiresAt: string;
  /** QR code de l'URL, SVG rendu par le backend. */
  qrSvg: string;
}

/** L'état du mode privé (`GET /api/private-mode`). */
export interface PrivateModeStatus {
  active: boolean;
  forcedOff: boolean;
}

/** Un appareil vu récemment SANS badge : il serait coupé si le mode était activé. */
export interface UnbadgedSighting {
  label: string;
  userAgent: string | null;
  lastSeenAt: string;
}

/** L'écran d'activation (`GET /api/admin/private-mode`, ADMIN). */
export interface PrivateModeAdminStatus extends PrivateModeStatus {
  activatedAt: string | null;
  devices: ApprovedDevice[];
  sightings: UnbadgedSighting[];
  currentDeviceBadged: boolean;
}

/** Résultat de l'activation : le code de secours, montré UNE seule fois. */
export interface PrivateModeActivation {
  recoveryCode: string;
  recoveryUrl: string;
  deviceId: string;
}

/** Libellés des origines, pour la liste. */
export const DEVICE_ORIGIN_LABELS: Record<DeviceOrigin, string> = {
  PREBADGE: 'Session existante',
  ACTIVATION: 'Activation du mode',
  LINK: "Lien d'ajout",
  RECOVERY: 'Code de secours',
};
