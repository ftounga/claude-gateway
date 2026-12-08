import { Component, inject } from '@angular/core';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';

/** F-289 — renommer un appareil approuvé (« PC CAGIP », « Chrome EDENRED »…). 1 à 60 caractères. */
@Component({
  selector: 'app-rename-device-dialog',
  imports: [MatDialogModule, MatButtonModule, MatFormFieldModule, MatInputModule, ReactiveFormsModule],
  template: `
    <h2 mat-dialog-title>Renommer l'appareil</h2>
    <mat-dialog-content>
      <mat-form-field appearance="outline" class="rename__field">
        <mat-label>Nom de l'appareil</mat-label>
        <input matInput [formControl]="label" maxlength="60" cdkFocusInitial (keyup.enter)="save()" />
        @if (label.hasError('required')) {
          <mat-error>Donnez un nom à l'appareil.</mat-error>
        }
        @if (label.hasError('maxlength')) {
          <mat-error>60 caractères au plus.</mat-error>
        }
      </mat-form-field>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" (click)="cancel()">Annuler</button>
      <button mat-flat-button color="primary" type="button" [disabled]="label.invalid" (click)="save()">
        Enregistrer
      </button>
    </mat-dialog-actions>
  `,
  styles: `
    .rename__field {
      width: 100%;
      min-width: 280px;
    }
  `,
})
export class RenameDeviceDialogComponent {
  private readonly dialogRef = inject(MatDialogRef<RenameDeviceDialogComponent, string | null>);
  private readonly data = inject<{ label: string }>(MAT_DIALOG_DATA);

  readonly label = new FormControl(this.data.label, {
    nonNullable: true,
    validators: [Validators.required, Validators.maxLength(60), Validators.pattern(/.*\S.*/)],
  });

  cancel(): void {
    this.dialogRef.close(null);
  }

  save(): void {
    if (this.label.valid) {
      this.dialogRef.close(this.label.value.trim());
    }
  }
}
