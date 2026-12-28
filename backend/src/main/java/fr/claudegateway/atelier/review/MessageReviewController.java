package fr.claudegateway.atelier.review;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;

/**
 * Les constats du relecteur, pour l'avertissement avant l'envoi (F-313 / SF-313-02). Même garde que « Marquer envoyé » :
 * identité prise dans {@link CurrentUser}, 404 sur un terminal d'autrui.
 */
@RestController
@RequestMapping("/workspaces/{workspaceId}/messages")
public class MessageReviewController {

    private final MessageReviewReader reader;
    private final AtelierAccessService access;
    private final CurrentUser currentUser;

    public MessageReviewController(MessageReviewReader reader, AtelierAccessService access, CurrentUser currentUser) {
        this.reader = reader;
        this.access = access;
        this.currentUser = currentUser;
    }

    /** {@code {active, reviews}} ; en observation, {@code active} est faux et la liste vide. */
    @GetMapping("/reviews")
    public MessageReviewReader.Reviews list(@PathVariable UUID workspaceId) {
        access.requireTerminalAccess(workspaceId);
        return reader.list(currentUser.requireId(), workspaceId);
    }
}
