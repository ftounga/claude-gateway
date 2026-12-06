package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Le réglage du raccourci clavier Teams d'un poste (F-283 / SF-283-04). Aucune ligne = désactivé. */
@Entity
@Table(name = "teams_uia_hotkeys")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TeamsUiaHotkey {

    @Id
    @Column(name = "host_id", nullable = false, updatable = false)
    private UUID hostId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "combo", nullable = false, length = 32)
    private String combo;

    @Column(name = "workspace_id")
    private UUID workspaceId;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;
}
