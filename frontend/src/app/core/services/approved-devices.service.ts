import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import {
  ApprovedDevice,
  EnrollmentLink,
  PrivateModeActivation,
  PrivateModeAdminStatus,
  PrivateModeStatus,
} from '../models/approved-devices.models';

/** F-289 — les appareils approuvés du compte et le mode privé (API). */
@Injectable({ providedIn: 'root' })
export class ApprovedDevicesService {
  private readonly http = inject(HttpClient);

  list(): Observable<ApprovedDevice[]> {
    return this.http.get<ApprovedDevice[]>('/api/devices');
  }

  rename(id: string, label: string): Observable<ApprovedDevice> {
    return this.http.patch<ApprovedDevice>(`/api/devices/${encodeURIComponent(id)}`, { label });
  }

  revoke(id: string): Observable<void> {
    return this.http.delete<void>(`/api/devices/${encodeURIComponent(id)}`);
  }

  createLink(): Observable<EnrollmentLink> {
    return this.http.post<EnrollmentLink>('/api/devices/enrollment-links', {});
  }

  status(): Observable<PrivateModeStatus> {
    return this.http.get<PrivateModeStatus>('/api/private-mode');
  }

  adminStatus(): Observable<PrivateModeAdminStatus> {
    return this.http.get<PrivateModeAdminStatus>('/api/admin/private-mode');
  }

  activate(): Observable<PrivateModeActivation> {
    return this.http.post<PrivateModeActivation>('/api/admin/private-mode/activate', {});
  }

  deactivate(): Observable<PrivateModeStatus> {
    return this.http.post<PrivateModeStatus>('/api/admin/private-mode/deactivate', {});
  }
}
