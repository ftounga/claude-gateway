package fr.claudegateway.shared.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import fr.claudegateway.access.AccessCodeAlreadyGrantedException;
import fr.claudegateway.access.AccessCodeAlreadyUsedException;
import fr.claudegateway.access.AccessCodeExpiredException;
import fr.claudegateway.access.AccessCodeInvalidException;
import fr.claudegateway.access.AccessCodeNotForAccountException;
import fr.claudegateway.admin.AdminForbiddenException;
import fr.claudegateway.governance.GovernancePackageConflictException;
import fr.claudegateway.mcp.token.McpTokenNotFoundException;
import fr.claudegateway.mcp.token.McpTokenValidationException;
import fr.claudegateway.governance.GovernancePackageNotFoundException;
import fr.claudegateway.governance.InvalidGovernancePackageException;
import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.AIProviderUnavailableException;
import fr.claudegateway.billing.AtelierOptionAlreadyActiveException;
import fr.claudegateway.billing.AtelierOptionIncludedInPlanException;
import fr.claudegateway.billing.AtelierOptionNotActiveException;
import fr.claudegateway.billing.VigieOptionAlreadyActiveException;
import fr.claudegateway.billing.VigieOptionIncludedInPlanException;
import fr.claudegateway.billing.VigieOptionNotActiveException;
import fr.claudegateway.billing.NoActiveSubscriptionException;
import fr.claudegateway.billing.UnknownBillingPeriodException;
import fr.claudegateway.billing.UnknownPlanException;
import fr.claudegateway.billing.YearlyBillingUnavailableException;
import fr.claudegateway.billing.provider.BillingProviderException;
import fr.claudegateway.billing.provider.BillingProviderUnavailableException;
import fr.claudegateway.billing.provider.WebhookVerificationException;
import fr.claudegateway.byok.ByokDisabledException;
import fr.claudegateway.byok.ByokKeyRequiredException;
import fr.claudegateway.byok.ByokModeException;
import fr.claudegateway.byok.InvalidApiKeyException;
import fr.claudegateway.auth.EmailAlreadyUsedException;
import fr.claudegateway.auth.InvalidCredentialsException;
import fr.claudegateway.auth.InvalidPasswordResetTokenException;
import fr.claudegateway.auth.InvalidVerificationTokenException;
import fr.claudegateway.atelier.AtelierAccessDeniedException;
import fr.claudegateway.teams.TeamsAccessDeniedException;
import fr.claudegateway.atelier.InvalidArchiveException;
import fr.claudegateway.atelier.InvalidFilePathException;
import fr.claudegateway.atelier.WorkspaceNotFoundException;
import fr.claudegateway.atelier.storage.WorkspaceStorageDeletionException;
import fr.claudegateway.atelier.ExecutionTargetModeException;
import fr.claudegateway.atelier.git.GitWorkspaceModeException;
import fr.claudegateway.atelier.git.GitWorkspaceReadOnlyException;
import fr.claudegateway.atelier.git.GitWorkspaceRequiredException;
import fr.claudegateway.atelier.agent.NoActiveSessionException;
import fr.claudegateway.runner.exec.NoPendingConfirmationException;
import fr.claudegateway.chat.AttachmentNotFoundException;
import fr.claudegateway.chat.ConversationNotFoundException;
import fr.claudegateway.chat.DocumentNotReadyException;
import fr.claudegateway.chat.UnsupportedModelException;
import fr.claudegateway.export.UnsupportedExportFormatException;
import fr.claudegateway.git.GitFileNotReadableException;
import fr.claudegateway.git.GitHubUnavailableException;
import fr.claudegateway.git.GitTokenMissingException;
import fr.claudegateway.git.InvalidGitBranchException;
import fr.claudegateway.git.InvalidGitRepositoryException;
import fr.claudegateway.git.InvalidGitTokenException;
import fr.claudegateway.ocr.DocumentNotFoundException;
import fr.claudegateway.help.HelpRateLimitExceededException;
import fr.claudegateway.quota.QuotaExceededException;
import fr.claudegateway.quota.SandboxLimitExceededException;
import fr.claudegateway.rag.provider.EmbeddingProviderException;
import fr.claudegateway.runner.PairingInvalidException;
import fr.claudegateway.rag.provider.EmbeddingProviderUnavailableException;
import fr.claudegateway.template.TemplateNotFoundException;
import fr.claudegateway.docx.InvalidDocxException;
import fr.claudegateway.upload.EmptyFileException;
import fr.claudegateway.upload.FileTooLargeException;
import fr.claudegateway.upload.UnsupportedFileTypeException;
import fr.claudegateway.user.UserNotFoundException;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Traduit les exceptions applicatives en réponses JSON homogènes {@link ErrorResponse}.
 * Ne divulgue jamais de détail d'implémentation ni de stacktrace au client (cf. CODING_RULES §6).
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(AdminForbiddenException.class)
    public ResponseEntity<ErrorResponse> handleAdminForbidden(AdminForbiddenException ex) {
        log.debug("Accès admin refusé");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("forbidden", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.quota.InvalidCostBudgetException.class)
    public ResponseEntity<ErrorResponse> handleInvalidCostBudget(
            fr.claudegateway.quota.InvalidCostBudgetException ex) {
        // Le message nomme la règle enfreinte : il est lu par l'admin en train de poser le budget.
        log.debug("Budget de dépense refusé : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_cost_budget", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.quota.CostBudgetHostNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleCostBudgetHostNotFound(
            fr.claudegateway.quota.CostBudgetHostNotFoundException ex) {
        // « Inconnu » et « pas à vous » rendent la MÊME réponse : les distinguer dirait à un
        // appelant quels identifiants existent chez les autres.
        log.debug("Budget de dépense : poste inconnu ou d'un autre compte");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("host_not_found", "Poste introuvable."));
    }

    @ExceptionHandler(InvalidGovernancePackageException.class)
    public ResponseEntity<ErrorResponse> handleInvalidGovernancePackage(
            InvalidGovernancePackageException ex) {
        // Le message nomme le champ fautif : il est lu par l'admin en train de rédiger un paquet.
        log.debug("Paquet de gouvernance refusé : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_governance_package", ex.getMessage()));
    }

    @ExceptionHandler(GovernancePackageNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleGovernancePackageNotFound(
            GovernancePackageNotFoundException ex) {
        log.debug("Paquet de gouvernance introuvable ou non publié");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(McpTokenValidationException.class)
    public ResponseEntity<ErrorResponse> handleMcpTokenValidation(McpTokenValidationException ex) {
        log.debug("Jeton personnel MCP refusé : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_mcp_token_request", ex.getMessage()));
    }

    @ExceptionHandler(McpTokenNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleMcpTokenNotFound(McpTokenNotFoundException ex) {
        log.debug("Jeton personnel MCP introuvable");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(GovernancePackageConflictException.class)
    public ResponseEntity<ErrorResponse> handleGovernancePackageConflict(
            GovernancePackageConflictException ex) {
        log.debug("Geste refusé sur un paquet de gouvernance : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("governance_conflict", ex.getMessage()));
    }

    @ExceptionHandler(AtelierAccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAtelierAccessDenied(AtelierAccessDeniedException ex) {
        log.debug("Accès Atelier refusé : ni admin ni détenteur du droit d'Atelier (F-40)");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("atelier_forbidden", ex.getMessage()));
    }

    /**
     * Droit du <b>volet Teams</b> refusé (F-89 / SF-89-01). Code distinct de
     * {@code atelier_forbidden} : les confondre ferait proposer l'offre Gold à quelqu'un qui l'a
     * déjà et à qui il manque seulement l'option Teams.
     */
    @ExceptionHandler(TeamsAccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleTeamsAccessDenied(TeamsAccessDeniedException ex) {
        log.debug("Accès Teams refusé : ni admin ni détenteur du droit Teams (F-89)");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("teams_forbidden", ex.getMessage()));
    }

    // --------------------------------------------- Codes d'accès à durée limitée (F-62)
    //
    // Les refus sont DISTINCTS, à dessein. Un code consommé ou périmé ne vaut plus rien : les
    // confondre avec « inconnu » ne protégerait rien et enverrait, à quelqu'un qui tient un code
    // parfaitement réel, un message qu'il ne saurait pas quoi faire.

    @ExceptionHandler(AccessCodeInvalidException.class)
    public ResponseEntity<ErrorResponse> handleAccessCodeInvalid(AccessCodeInvalidException ex) {
        // Le code saisi n'est jamais journalisé : c'est un porteur de valeur.
        log.debug("Code d'accès inconnu");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("access_code_invalid", ex.getMessage()));
    }

    @ExceptionHandler(AccessCodeAlreadyUsedException.class)
    public ResponseEntity<ErrorResponse> handleAccessCodeUsed(AccessCodeAlreadyUsedException ex) {
        log.debug("Code d'accès déjà consommé");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("access_code_used", ex.getMessage()));
    }

    @ExceptionHandler(AccessCodeExpiredException.class)
    public ResponseEntity<ErrorResponse> handleAccessCodeExpired(AccessCodeExpiredException ex) {
        log.debug("Code d'accès périmé avant consommation");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("access_code_expired", ex.getMessage()));
    }

    @ExceptionHandler(AccessCodeNotForAccountException.class)
    public ResponseEntity<ErrorResponse> handleAccessCodeNotForAccount(
            AccessCodeNotForAccountException ex) {
        log.debug("Code d'accès nominatif saisi par un autre compte");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("access_code_not_for_account", ex.getMessage()));
    }

    @ExceptionHandler(AccessCodeAlreadyGrantedException.class)
    public ResponseEntity<ErrorResponse> handleAccessCodeAlreadyGranted(
            AccessCodeAlreadyGrantedException ex) {
        log.debug("Accès offert déjà en cours : le cumul de codes est hors périmètre (F-62)");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("access_code_already_granted", ex.getMessage()));
    }

    @ExceptionHandler(UserNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleUserNotFound(UserNotFoundException ex) {
        log.debug("Utilisateur introuvable : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", "Ressource introuvable."));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        // On journalise le champ en cause mais jamais la valeur soumise (peut contenir un secret).
        String field = ex.getBindingResult().getFieldError() != null
                ? ex.getBindingResult().getFieldError().getField()
                : "requête";
        log.debug("Requête invalide : champ '{}' non conforme", field);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error",
                        "Requête invalide : le champ '" + field + "' est incorrect."));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParam(MissingServletRequestParameterException ex) {
        log.debug("Requête invalide : paramètre '{}' manquant", ex.getParameterName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error",
                        "Requête invalide : le paramètre '" + ex.getParameterName() + "' est requis."));
    }

    @ExceptionHandler(InvalidVerificationTokenException.class)
    public ResponseEntity<ErrorResponse> handleInvalidVerificationToken(InvalidVerificationTokenException ex) {
        log.debug("Vérification refusée : token invalide ou expiré");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_token", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.git.GitNothingToPublishException.class)
    public ResponseEntity<ErrorResponse> handleGitNothingToPublish(
            fr.claudegateway.atelier.git.GitNothingToPublishException ex) {
        log.debug("Publication refusée : aucun travail non publié");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_nothing_to_publish", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.git.GitBranchUnknownException.class)
    public ResponseEntity<ErrorResponse> handleGitBranchUnknown(
            fr.claudegateway.atelier.git.GitBranchUnknownException ex) {
        log.debug("Changement de branche refusé : branche inconnue");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_branch_unknown", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.git.GitBranchExistsException.class)
    public ResponseEntity<ErrorResponse> handleGitBranchExists(
            fr.claudegateway.atelier.git.GitBranchExistsException ex) {
        log.debug("Création de branche refusée : la branche existe déjà");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_branch_exists", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.git.GitDefaultBranchRefusedException.class)
    public ResponseEntity<ErrorResponse> handleGitDefaultBranchRefused(
            fr.claudegateway.atelier.git.GitDefaultBranchRefusedException ex) {
        log.debug("Publication refusée : commit demandé sur la branche par défaut");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_default_branch_refused", ex.getMessage()));
    }

    /**
     * Plafond de terminaux vivants atteint (F-70 / SF-70-01).
     *
     * <p>Le message est <b>celui que l'écran affiche</b>, mot pour mot : c'est la phrase tranchée
     * par le PO. Un refus dit, jamais une mise en veille silencieuse — un cinquième terminal qu'on
     * laisserait s'ouvrir en sommeil donnerait l'impression d'un agent au travail.</p>
     */
    @ExceptionHandler(fr.claudegateway.terminals.LiveTerminalLimitReachedException.class)
    public ResponseEntity<ErrorResponse> handleLiveTerminalLimit(
            fr.claudegateway.terminals.LiveTerminalLimitReachedException ex) {
        log.debug("Terminal refusé : plafond de terminaux vivants atteint ({})", ex.getLimit());
        // La phrase du PO vaut pour le plafond du PO. Le plafond n'est configurable que vers le bas
        // (borne dure à 4) et seulement pour les tests : le message suit, plutôt que de mentir.
        String message = ex.getLimit() == 4
                ? "Quatre terminaux actifs au maximum, fermez-en un pour en ouvrir un autre."
                : "Au plus " + ex.getLimit()
                        + " terminaux actifs en même temps : fermez-en un pour en ouvrir un autre.";
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("terminal_limit_reached", message));
    }

    @ExceptionHandler(PairingInvalidException.class)
    public ResponseEntity<ErrorResponse> handlePairingInvalid(PairingInvalidException ex) {
        log.debug("Appairage runner refusé : code invalide, expiré ou déjà consommé");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorResponse("pairing_invalid", ex.getMessage()));
    }

    @ExceptionHandler(InvalidPasswordResetTokenException.class)
    public ResponseEntity<ErrorResponse> handleInvalidResetToken(InvalidPasswordResetTokenException ex) {
        log.debug("Réinitialisation refusée : token invalide ou expiré");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_token", ex.getMessage()));
    }

    @ExceptionHandler(EmailAlreadyUsedException.class)
    public ResponseEntity<ErrorResponse> handleEmailAlreadyUsed(EmailAlreadyUsedException ex) {
        log.debug("Inscription refusée : email déjà utilisé");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("email_already_used", ex.getMessage()));
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ErrorResponse> handleInvalidCredentials(InvalidCredentialsException ex) {
        log.debug("Connexion refusée : identifiants invalides");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorResponse("invalid_credentials", ex.getMessage()));
    }

    @ExceptionHandler(ConversationNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleConversationNotFound(ConversationNotFoundException ex) {
        log.debug("Conversation introuvable ou non possédée");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(DocumentNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleDocumentNotFound(DocumentNotFoundException ex) {
        log.debug("Document introuvable ou non possédé");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(TemplateNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleTemplateNotFound(TemplateNotFoundException ex) {
        log.debug("Modèle introuvable ou non possédé");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
        // Corps JSON malformé ou valeur d'énumération invalide : message métier neutre, jamais le
        // contenu soumis (peut contenir des données utilisateur). Traduit en 400 plutôt que 500.
        log.debug("Requête invalide : corps JSON illisible ou valeur non conforme");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", "Requête invalide : le corps est illisible ou contient une valeur non conforme."));
    }

    @ExceptionHandler(AttachmentNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleAttachmentNotFound(AttachmentNotFoundException ex) {
        log.debug("Pièce jointe introuvable ou non possédée");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("attachment_not_found", ex.getMessage()));
    }

    @ExceptionHandler(WorkspaceNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleWorkspaceNotFound(WorkspaceNotFoundException ex) {
        log.debug("Workspace/fichier Atelier introuvable ou non possédé");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    /**
     * Suppression de projet <b>incomplète</b> côté stockage (F-79). Reste un {@code 500} — c'est bien
     * une panne serveur — mais cesse de mentir : le filet {@code internal_error} laissait croire que
     * rien n'avait bougé, alors que des fichiers étaient déjà partis. Le message porte les deux
     * compteurs ; les clés en échec, elles, ne sortent que dans le journal du stockage.
     */
    @ExceptionHandler(WorkspaceStorageDeletionException.class)
    public ResponseEntity<ErrorResponse> handleWorkspaceStorageDeletion(
            WorkspaceStorageDeletionException ex) {
        log.error("Suppression de projet incomplète : {} effacée(s), {} restante(s)",
                ex.deletedCount(), ex.remainingCount());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorResponse("storage_partial_delete", ex.getMessage()));
    }

    @ExceptionHandler(InvalidArchiveException.class)
    public ResponseEntity<ErrorResponse> handleInvalidArchive(InvalidArchiveException ex) {
        log.debug("Archive Atelier rejetée : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_archive", ex.getMessage()));
    }

    /**
     * Échec nommé d'un dépôt de fichier dans un terminal (F-115 / SF-115-01). L'exception porte
     * elle-même le statut HTTP (400 nom/borne, 409 poste hors ligne, 413 trop gros, 502 dossier non
     * inscriptible) et un code de la liste close ; le message est déjà lisible par l'utilisateur.
     */
    @ExceptionHandler(fr.claudegateway.atelier.deposit.WorkspaceDepositException.class)
    public ResponseEntity<ErrorResponse> handleWorkspaceDeposit(
            fr.claudegateway.atelier.deposit.WorkspaceDepositException ex) {
        log.debug("Dépôt de fichier refusé : {} ({})", ex.getMessage(), ex.code());
        return ResponseEntity.status(ex.status())
                .body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(InvalidFilePathException.class)
    public ResponseEntity<ErrorResponse> handleInvalidFilePath(InvalidFilePathException ex) {
        log.debug("Chemin de fichier Atelier invalide");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_file_path", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.skills.InvalidSubjectChoiceException.class)
    public ResponseEntity<ErrorResponse> handleInvalidSubjectChoice(
            fr.claudegateway.atelier.skills.InvalidSubjectChoiceException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_subject_choice", ex.getMessage()));
    }

    @ExceptionHandler(DocumentNotReadyException.class)
    public ResponseEntity<ErrorResponse> handleDocumentNotReady(DocumentNotReadyException ex) {
        log.debug("Document de bibliothèque non prêt : texte non encore extrait");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("document_not_ready", ex.getMessage()));
    }

    @ExceptionHandler(UnsupportedModelException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedModel(UnsupportedModelException ex) {
        log.debug("Modèle non supporté demandé");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    @ExceptionHandler(UnsupportedExportFormatException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedExportFormat(UnsupportedExportFormatException ex) {
        log.debug("Format d'export non supporté demandé");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    @ExceptionHandler(QuotaExceededException.class)
    public ResponseEntity<ErrorResponse> handleQuotaExceeded(QuotaExceededException ex) {
        log.debug("Appel refusé : quota de consommation atteint");
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                .body(new ErrorResponse("quota_exceeded", ex.getMessage()));
    }

    @ExceptionHandler(HelpRateLimitExceededException.class)
    public ResponseEntity<ErrorResponse> handleHelpRateLimited(HelpRateLimitExceededException ex) {
        // 429 et non 402 : l'aide ne touche pas au quota de l'utilisateur (F-54). Rien à payer,
        // juste à attendre. La question posée n'est jamais journalisée.
        log.debug("Question d'aide refusée : plafond de débit atteint pour cet utilisateur");
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorResponse("help_rate_limited", ex.getMessage()));
    }

    @ExceptionHandler(SandboxLimitExceededException.class)
    public ResponseEntity<ErrorResponse> handleSandboxLimit(SandboxLimitExceededException ex) {
        log.debug("Exécution refusée : plafond de temps de bac à sable atteint");
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                .body(new ErrorResponse("sandbox_limit", ex.getMessage()));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(MissingServletRequestPartException ex) {
        log.debug("Requête invalide : partie multipart '{}' manquante", ex.getRequestPartName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error",
                        "Requête invalide : le fichier '" + ex.getRequestPartName() + "' est requis."));
    }

    @ExceptionHandler(EmptyFileException.class)
    public ResponseEntity<ErrorResponse> handleEmptyFile(EmptyFileException ex) {
        log.debug("Upload refusé : fichier absent ou vide");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    @ExceptionHandler(UnsupportedFileTypeException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedFileType(UnsupportedFileTypeException ex) {
        log.debug("Upload refusé : type de fichier non supporté");
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new ErrorResponse("unsupported_file_type", ex.getMessage()));
    }

    /**
     * Un document Word illisible (F-86 / SF-86-02) : corrompu, tronqué, renommé, ou porteur d'une
     * charge hostile (zip-bomb, entité XML externe).
     *
     * <p><b>422 et non 415</b> : {@code 415} dit « ce <i>type</i> n'est pas accepté », ce qui serait
     * faux — le type Word est accepté, c'est <i>ce fichier-là</i> qui est cassé. {@code 422} dit
     * exactement cela.
     *
     * <p>Le message vient de {@link InvalidDocxException}, qui ne porte qu'une phrase destinée à
     * l'utilisateur : la cause technique reste au journal, jamais dans la réponse.
     */
    @ExceptionHandler(InvalidDocxException.class)
    public ResponseEntity<ErrorResponse> handleInvalidDocx(InvalidDocxException ex) {
        log.debug("Document Word refusé : contenu illisible ou hors garde-fous");
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(new ErrorResponse("invalid_document", ex.getMessage()));
    }

    @ExceptionHandler({ FileTooLargeException.class, MaxUploadSizeExceededException.class })
    public ResponseEntity<ErrorResponse> handleFileTooLarge(Exception ex) {
        log.debug("Upload refusé : fichier trop volumineux");
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ErrorResponse("file_too_large", "Fichier trop volumineux."));
    }

    @ExceptionHandler(AIProviderUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleProviderUnavailable(AIProviderUnavailableException ex) {
        // Aucune clé ni détail fournisseur n'est journalisé : message métier neutre uniquement.
        log.warn("Fournisseur IA non disponible");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("provider_unavailable",
                        "Le service de chat est momentanément indisponible."));
    }

    @ExceptionHandler(AIProviderException.class)
    public ResponseEntity<ErrorResponse> handleProviderError(AIProviderException ex) {
        // On journalise l'échec sans exposer la réponse brute du fournisseur au client.
        log.warn("Échec de l'appel au fournisseur IA");
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponse("provider_error",
                        "Le fournisseur d'IA a rencontré une erreur. Veuillez réessayer."));
    }

    @ExceptionHandler(InvalidApiKeyException.class)
    public ResponseEntity<ErrorResponse> handleInvalidApiKey(InvalidApiKeyException ex) {
        // La clé n'est jamais journalisée : message métier neutre uniquement.
        log.debug("Clé API BYOK refusée : format invalide ou non validée par le fournisseur");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_api_key", ex.getMessage()));
    }

    @ExceptionHandler(ByokModeException.class)
    public ResponseEntity<ErrorResponse> handleByokMode(ByokModeException ex) {
        log.debug("Bascule mode BYOK refusée : aucune clé enregistrée");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("byok_mode_conflict", ex.getMessage()));
    }

    @ExceptionHandler(ByokKeyRequiredException.class)
    public ResponseEntity<ErrorResponse> handleByokKeyRequired(ByokKeyRequiredException ex) {
        // 409 et non 402 : le client a payé son abonnement — l'envoyer sur la page de facturation
        // lui ferait chercher un problème qui n'y est pas. Il lui manque une clé, et le message dit
        // où la déposer. Aucun détail de clé n'est journalisé (F-41 / SF-41-02).
        log.debug("Appel refusé : offre BYOK sans clé active enregistrée");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("byok_key_required", ex.getMessage()));
    }

    @ExceptionHandler(ByokDisabledException.class)
    public ResponseEntity<ErrorResponse> handleByokDisabled(ByokDisabledException ex) {
        // Aucune clé ni détail de configuration n'est journalisé : message métier neutre.
        log.warn("BYOK indisponible : chiffrement des clés utilisateur non configuré");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("byok_unavailable",
                        "La gestion de clé API personnelle est momentanément indisponible."));
    }

    @ExceptionHandler(InvalidGitTokenException.class)
    public ResponseEntity<ErrorResponse> handleInvalidGitToken(InvalidGitTokenException ex) {
        // Le jeton n'est jamais journalisé : message métier neutre uniquement (F-31 / SF-31-01).
        log.debug("Jeton GitHub refusé : format invalide ou rejeté par GitHub");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_git_token", ex.getMessage()));
    }

    @ExceptionHandler(GitTokenMissingException.class)
    public ResponseEntity<ErrorResponse> handleGitTokenMissing(GitTokenMissingException ex) {
        // Distinct d'un jeton refusé : l'action corrective est d'en enregistrer un, pas d'en changer.
        log.debug("Opération Git refusée : aucun jeton GitHub enregistré pour l'utilisateur");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("git_token_missing", ex.getMessage()));
    }

    @ExceptionHandler(InvalidGitRepositoryException.class)
    public ResponseEntity<ErrorResponse> handleInvalidGitRepository(InvalidGitRepositoryException ex) {
        // L'URL est journalisable (publique), mais inutile au diagnostic : message métier seul.
        log.debug("Dépôt Git refusé : URL invalide, ou dépôt hors de portée du jeton");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_git_repository", ex.getMessage()));
    }

    @ExceptionHandler(InvalidGitBranchException.class)
    public ResponseEntity<ErrorResponse> handleInvalidGitBranch(InvalidGitBranchException ex) {
        log.debug("Branche Git refusée : forme invalide ou branche de base");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_git_branch", ex.getMessage()));
    }

    @ExceptionHandler(GitWorkspaceReadOnlyException.class)
    public ResponseEntity<ErrorResponse> handleGitWorkspaceReadOnly(GitWorkspaceReadOnlyException ex) {
        // 409 et non 403 : la demande est légitime, c'est l'état du projet qui l'interdit.
        log.debug("Écriture refusée : le projet est adossé à un dépôt Git (lecture seule)");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_workspace_read_only", ex.getMessage()));
    }

    @ExceptionHandler(GitWorkspaceRequiredException.class)
    public ResponseEntity<ErrorResponse> handleGitWorkspaceRequired(GitWorkspaceRequiredException ex) {
        log.debug("Opération Git refusée : le projet n'est pas adossé à un dépôt");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_workspace_required", ex.getMessage()));
    }

    @ExceptionHandler(NoActiveSessionException.class)
    public ResponseEntity<ErrorResponse> handleNoActiveSession(NoActiveSessionException ex) {
        // Rien n'a été fait dans la sandbox : il n'y a rien à publier, et aucune session n'a été
        // ouverte pour l'occasion (elle repartirait d'un clone vierge).
        log.debug("Publication refusée : aucune session sandbox en cours");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("no_active_session", ex.getMessage()));
    }

    @ExceptionHandler(GitWorkspaceModeException.class)
    public ResponseEntity<ErrorResponse> handleGitWorkspaceMode(GitWorkspaceModeException ex) {
        log.debug("Mode Assistant refusé : le projet est adossé à un dépôt Git");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("git_workspace_terminal_only", ex.getMessage()));
    }

    @ExceptionHandler(NoPendingConfirmationException.class)
    public ResponseEntity<ErrorResponse> handleNoPendingConfirmation(NoPendingConfirmationException ex) {
        // Demande inconnue, déjà tranchée ou expirée : le dire, plutôt que de laisser croire qu'une
        // autorisation est passée alors qu'elle s'est perdue (F-38 / SF-38-08).
        log.debug("Réponse d'autorisation refusée : aucune demande en attente");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("no_pending_confirmation", ex.getMessage()));
    }

    @ExceptionHandler(ExecutionTargetModeException.class)
    public ResponseEntity<ErrorResponse> handleExecutionTargetMode(ExecutionTargetModeException ex) {
        // Le projet s'execute sur la machine de l'utilisateur : ouvrir un bac a sable chez le
        // fournisseur travaillerait au mauvais endroit (F-38, decision D2).
        log.debug("Session sandbox refusee : le projet est en cible d'execution RUNNER");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("execution_target_runner", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.TooManySteersException.class)
    public ResponseEntity<ErrorResponse> handleTooManySteers(
            fr.claudegateway.atelier.TooManySteersException ex) {
        // Trop de precisions deposees pour un meme tour (F-39 / SF-39-19) : un conflit avec l'etat
        // du tour, pas une panne. Au-dela de quelques-unes, c'est un nouveau tour qu'il faut.
        log.debug("Depot de precision refuse : file pleine pour ce tour");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("too_many_steers", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.NoLiveTurnException.class)
    public ResponseEntity<ErrorResponse> handleNoLiveTurn(fr.claudegateway.atelier.NoLiveTurnException ex) {
        // Precision arrivee apres la fin du tour (F-84 / SF-84-06) : l'ecran l'envoie comme message.
        log.debug("Depot de precision refuse : aucun tour vivant sur ce projet");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("no_live_turn", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.InvalidThreadHandoffException.class)
    public ResponseEntity<ErrorResponse> handleInvalidThreadHandoff(
            fr.claudegateway.atelier.InvalidThreadHandoffException ex) {
        // F-117 / SF-117-09 : jamais le texte soumis dans le journal (il peut porter du code client).
        log.debug("Correction de passation refusee : texte non conforme");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_handoff", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.ThreadHandoffConflictException.class)
    public ResponseEntity<ErrorResponse> handleThreadHandoffConflict(
            fr.claudegateway.atelier.ThreadHandoffConflictException ex) {
        log.debug("Correction de passation refusee : {}", ex.getCode());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.StorageExecutionClosedException.class)
    public ResponseEntity<ErrorResponse> handleStorageExecutionClosed(
            fr.claudegateway.atelier.StorageExecutionClosedException ex) {
        // La boucle maison sur le stockage n'a plus d'usage produit (F-39 / SF-39-16) : l'ecran
        // envoie un projet sans runner vers les Managed Agents. Refus avant tout appel fournisseur.
        log.debug("Boucle maison refusee : projet sans machine connectee");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("storage_execution_closed", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.update.RunnerUpdateNotPossibleException.class)
    public ResponseEntity<java.util.Map<String, String>> handleRunnerUpdateNotPossible(
            fr.claudegateway.runner.update.RunnerUpdateNotPossibleException ex) {
        // F-111 / SF-111-04 : rien à mettre à jour d'un clic — le motif dit pourquoi, l'écran le montre.
        return ResponseEntity.status(HttpStatus.CONFLICT).body(java.util.Map.of("error", "runner_update_not_possible",
                "reason", ex.reason(), "message", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.update.RunnerUpdateInProgressException.class)
    public ResponseEntity<ErrorResponse> handleRunnerUpdateInProgress(
            fr.claudegateway.runner.update.RunnerUpdateInProgressException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("runner_update_in_progress", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.update.RunnerUpdateUndeliveredException.class)
    public ResponseEntity<ErrorResponse> handleRunnerUpdateUndelivered(
            fr.claudegateway.runner.update.RunnerUpdateUndeliveredException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("runner_unavailable", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.RunnerHostNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleRunnerHostNotFound(
            fr.claudegateway.runner.host.RunnerHostNotFoundException ex) {
        // Poste inconnu OU poste d'autrui : indiscernables (F-48 / SF-48-01). Un 403 dirait que le
        // poste existe, ce qui est déjà une information sur la machine de quelqu'un d'autre.
        log.debug("Poste runner introuvable ou non possede");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.InvalidClientSpaceException.class)
    public ResponseEntity<ErrorResponse> handleInvalidClientSpace(
            fr.claudegateway.runner.host.InvalidClientSpaceException ex) {
        // F-106 / SF-106-01 : un espace qui n'est ni FORGE ni VIGIE.
        return ResponseEntity.badRequest().body(new ErrorResponse("invalid_space", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.HostLastSpaceException.class)
    public ResponseEntity<ErrorResponse> handleHostLastSpace(
            fr.claudegateway.runner.host.HostLastSpaceException ex) {
        // F-106 / SF-106-01 : le dernier espace d'un client ne se retire pas — 409, l'état s'y oppose.
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("host_last_space", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.HostNotInSpaceException.class)
    public ResponseEntity<ErrorResponse> handleHostNotInSpace(
            fr.claudegateway.runner.host.HostNotInSpaceException ex) {
        // F-106 / SF-106-01 : poste possédé (vérifié avant), mais pas activé dans cet espace.
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("host_not_in_space", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.HostHasProjectsException.class)
    public ResponseEntity<ErrorResponse> handleHostHasProjects(
            fr.claudegateway.runner.host.HostHasProjectsException ex) {
        // Suppression d'un poste refusee tant qu'il porte des projets (F-69 / SF-69-01). 409 et non
        // 400 : la demande est valide, c'est l'etat de la ressource qui s'y oppose — et il change
        // des que l'utilisateur a supprime les projets. Le compte de projets n'est pas une donnee
        // sensible : il decrit ce que l'appelant possede deja.
        log.debug("Suppression de poste refusee : {} projet(s) encore rattache(s)",
                ex.getRemainingProjects());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("host_has_projects", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.HostProjectExistsException.class)
    public ResponseEntity<ErrorResponse> handleHostProjectExists(
            fr.claudegateway.runner.host.HostProjectExistsException ex) {
        // Ouverture d'un projet refusee : ce dossier est deja ouvert sous ce poste (F-72 /
        // SF-72-01). 409 et non 400 : la demande est valide, c'est l'etat qui s'y oppose. Le nom du
        // projet existant n'est pas une donnee sensible — il decrit ce que l'appelant possede deja.
        log.debug("Ouverture de projet refusee : dossier deja ouvert sous ce poste");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("host_project_exists", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.InvalidHostNameException.class)
    public ResponseEntity<ErrorResponse> handleInvalidHostName(
            fr.claudegateway.runner.host.InvalidHostNameException ex) {
        log.debug("Nom de poste refuse");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_host_name", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.host.InvalidProjectPathException.class)
    public ResponseEntity<ErrorResponse> handleInvalidProjectPath(
            fr.claudegateway.runner.host.InvalidProjectPathException ex) {
        // Chemin de projet qui sortirait de la racine du poste (F-48 / SF-48-01). La garde qui fait
        // foi reste celle du runner ; celle-ci refuse simplement d'ecrire en base une valeur
        // qu'aucun runner n'accepterait.
        log.debug("Chemin de projet sous la racine du poste refuse");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_project_path", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.runner.browse.RunnerBrowseException.class)
    public ResponseEntity<ErrorResponse> handleRunnerBrowse(
            fr.claudegateway.runner.browse.RunnerBrowseException ex) {
        // Le projet vit sur la machine de l'utilisateur et elle n'est pas joignable (F-38 /
        // SF-38-17) : c'est un ETAT, pas une panne — et il se repare en lançant le runner. Jamais
        // une liste vide, qui laisserait croire a un projet vide.
        log.debug("Lecture sur la machine impossible : runner injoignable ou lecture refusee");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("runner_browse_unavailable", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.atelier.LocalWorkspaceException.class)
    public ResponseEntity<ErrorResponse> handleLocalWorkspace(
            fr.claudegateway.atelier.LocalWorkspaceException ex) {
        // Le projet vit sur la machine de l'utilisateur (F-38 / SF-38-15) : ecrire dans le stockage,
        // basculer sur le bac a sable ou passer par l'API GitHub n'a pas de sens ici. Le message dit
        // ou le geste doit se faire, pas ce qui a echoue.
        log.debug("Geste refuse : le projet est local (source LOCAL)");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("local_workspace_refused", ex.getMessage()));
    }

    @ExceptionHandler(GitFileNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleGitFileNotReadable(GitFileNotReadableException ex) {
        // Le fichier existe : le dire évite de faire chercher l'utilisateur, contrairement à un 404.
        log.debug("Fichier du dépôt non affichable : binaire ou trop volumineux");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("git_file_not_readable", ex.getMessage()));
    }

    @ExceptionHandler(GitHubUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleGitHubUnavailable(GitHubUnavailableException ex) {
        // Panne temporaire : distincte d'un jeton refusé, et rien n'a été persisté.
        log.warn("GitHub indisponible lors de la vérification d'un jeton");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("github_unavailable", ex.getMessage()));
    }

    @ExceptionHandler(EmbeddingProviderUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleEmbeddingUnavailable(EmbeddingProviderUnavailableException ex) {
        // Aucune clé ni détail fournisseur n'est journalisé : message métier neutre (F-07 /ask).
        log.warn("Fournisseur d'embeddings non disponible");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("provider_unavailable",
                        "Le service de recherche documentaire est momentanément indisponible."));
    }

    @ExceptionHandler(EmbeddingProviderException.class)
    public ResponseEntity<ErrorResponse> handleEmbeddingError(EmbeddingProviderException ex) {
        // On journalise l'échec sans exposer la réponse brute du fournisseur au client.
        log.warn("Échec de l'appel au fournisseur d'embeddings");
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponse("provider_error",
                        "Le service de recherche documentaire a rencontré une erreur. Veuillez réessayer."));
    }

    @ExceptionHandler(NoActiveSubscriptionException.class)
    public ResponseEntity<ErrorResponse> handleNoActiveSubscription(NoActiveSubscriptionException ex) {
        log.debug("Changement de plan refusé : aucun abonnement actif");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("no_active_subscription", ex.getMessage()));
    }

    @ExceptionHandler(AtelierOptionIncludedInPlanException.class)
    public ResponseEntity<ErrorResponse> handleAtelierOptionIncluded(AtelierOptionIncludedInPlanException ex) {
        // Vendre l'option à qui l'a déjà incluse serait lui vendre ce qu'il possède (F-40).
        log.debug("Souscription d'option Atelier refusée : l'Atelier est déjà inclus à l'offre");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("atelier_option_included", ex.getMessage()));
    }

    @ExceptionHandler(AtelierOptionAlreadyActiveException.class)
    public ResponseEntity<ErrorResponse> handleAtelierOptionAlreadyActive(AtelierOptionAlreadyActiveException ex) {
        log.debug("Souscription d'option Atelier refusée : option déjà active");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("atelier_option_already_active", ex.getMessage()));
    }

    @ExceptionHandler(AtelierOptionNotActiveException.class)
    public ResponseEntity<ErrorResponse> handleAtelierOptionNotActive(AtelierOptionNotActiveException ex) {
        log.debug("Résiliation d'option Atelier refusée : aucune option en cours");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("atelier_option_not_active", ex.getMessage()));
    }

    @ExceptionHandler(VigieOptionIncludedInPlanException.class)
    public ResponseEntity<ErrorResponse> handleVigieOptionIncluded(VigieOptionIncludedInPlanException ex) {
        log.debug("Souscription d'option Vigie refusée : la Vigie est déjà incluse à l'offre");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("vigie_option_included", ex.getMessage()));
    }

    @ExceptionHandler(VigieOptionAlreadyActiveException.class)
    public ResponseEntity<ErrorResponse> handleVigieOptionAlreadyActive(VigieOptionAlreadyActiveException ex) {
        log.debug("Souscription d'option Vigie refusée : option déjà active");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("vigie_option_already_active", ex.getMessage()));
    }

    @ExceptionHandler(VigieOptionNotActiveException.class)
    public ResponseEntity<ErrorResponse> handleVigieOptionNotActive(VigieOptionNotActiveException ex) {
        log.debug("Résiliation d'option Vigie refusée : aucune option en cours");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("vigie_option_not_active", ex.getMessage()));
    }

    @ExceptionHandler(UnknownBillingPeriodException.class)
    public ResponseEntity<ErrorResponse> handleUnknownBillingPeriod(UnknownBillingPeriodException ex) {
        log.debug("Achat refusé : périodicité de facturation non achetable");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    @ExceptionHandler(YearlyBillingUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleYearlyUnavailable(YearlyBillingUnavailableException ex) {
        // Replier vers le price mensuel serait la voie confortable, et ferait payer au client autre
        // chose que ce qu'il a demandé : on refuse explicitement (F-43).
        log.debug("Achat refusé : engagement annuel non proposé pour ce plan");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("yearly_not_available", ex.getMessage()));
    }

    @ExceptionHandler(UnknownPlanException.class)
    public ResponseEntity<ErrorResponse> handleUnknownPlan(UnknownPlanException ex) {
        log.debug("Checkout refusé : plan inconnu");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    @ExceptionHandler(WebhookVerificationException.class)
    public ResponseEntity<ErrorResponse> handleWebhookVerification(WebhookVerificationException ex) {
        // Aucune signature ni payload n'est journalisé : message métier neutre.
        log.warn("Webhook de facturation rejeté : signature invalide");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_signature", "Signature de webhook invalide."));
    }

    @ExceptionHandler(BillingProviderUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleBillingUnavailable(BillingProviderUnavailableException ex) {
        // Aucune clé ni détail fournisseur n'est journalisé.
        log.warn("Fournisseur de paiement non disponible");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("billing_unavailable",
                        "Le service de facturation est momentanément indisponible."));
    }

    @ExceptionHandler(BillingProviderException.class)
    public ResponseEntity<ErrorResponse> handleBillingError(BillingProviderException ex) {
        log.warn("Échec de l'appel au fournisseur de paiement");
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponse("billing_error",
                        "Le service de facturation a rencontré une erreur. Veuillez réessayer."));
    }

    /**
     * Fenêtre de consommation refusée (F-61) : bornes inversées ou période trop longue. Le message
     * est celui du service — il décrit une règle, jamais une donnée.
     */
    @ExceptionHandler(fr.claudegateway.quota.InvalidUsageWindowException.class)
    public ResponseEntity<ErrorResponse> handleInvalidUsageWindow(
            fr.claudegateway.quota.InvalidUsageWindowException ex) {
        log.debug("Relevé de consommation refusé : fenêtre invalide");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error", ex.getMessage()));
    }

    /**
     * Paramètre de requête au mauvais type — une date illisible, par exemple. Sans ce handler, la
     * demande tombait dans le filet à {@code 500} ci-dessous : une requête malformée y était
     * annoncée au client comme une panne du service, ce qu'elle n'est pas.
     *
     * <p>La valeur soumise n'est <b>jamais</b> journalisée ni renvoyée : seul le nom du paramètre
     * l'est.</p>
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        log.debug("Requête invalide : paramètre '{}' au mauvais format", ex.getName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("validation_error",
                        "Requête invalide : le paramètre '" + ex.getName() + "' est mal formé."));
    }

    @ExceptionHandler(fr.claudegateway.activity.InvalidActivityConfigException.class)
    public ResponseEntity<ErrorResponse> handleInvalidActivityConfig(
            fr.claudegateway.activity.InvalidActivityConfigException ex) {
        // F-124 / SF-124-01 : TJM négatif/hors bornes, ou mois de départ mal formé. Faute de saisie,
        // pas une panne — le message est déjà lisible par l'utilisateur.
        log.debug("Réglage de suivi d'activité refusé : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_activity_config", ex.getMessage()));
    }

    // --------------------------------------------- F-128 : artefact réunion (Vigie)

    @ExceptionHandler(fr.claudegateway.teams.meeting.MeetingNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleMeetingNotFound(
            fr.claudegateway.teams.meeting.MeetingNotFoundException ex) {
        // Réunion inconnue OU d'un autre couple (user_id, host_id) : indiscernables (F-128 / SF-128-01).
        log.debug("Réunion introuvable ou hors périmètre");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("not_found", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.teams.meeting.MeetingValidationException.class)
    public ResponseEntity<ErrorResponse> handleMeetingValidation(
            fr.claudegateway.teams.meeting.MeetingValidationException ex) {
        log.debug("Requête de réunion refusée : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("invalid_meeting", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.teams.meeting.MeetingStateException.class)
    public ResponseEntity<ErrorResponse> handleMeetingState(
            fr.claudegateway.teams.meeting.MeetingStateException ex) {
        // Transition interdite (ex. arrêter une réunion déjà terminée) : un conflit d'état, pas une panne.
        log.debug("Transition de réunion refusée : {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("invalid_state", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.teams.meeting.stt.TranscriptionProviderUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleTranscriptionNotConfigured(
            fr.claudegateway.teams.meeting.stt.TranscriptionProviderUnavailableException ex) {
        // DRAPEAU FORT (F-128 / SF-128-04) : STT éteint par défaut. Aucun octet ne sort tant que le PO
        // n'a pas configuré de service — le déclenchement répond « STT non configuré », rien n'est enfilé.
        log.debug("Transcription refusée : STT non configuré");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("stt_not_configured", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.teams.meeting.MeetingExploitationUnreadableException.class)
    public ResponseEntity<ErrorResponse> handleMeetingExploitationUnreadable(
            fr.claudegateway.teams.meeting.MeetingExploitationUnreadableException ex) {
        // La sortie du modèle n'a pas de forme lisible (F-128 / SF-128-05) : la consommation est
        // décomptée, mais on ne rend pas une exploitation inventée.
        log.debug("Exploitation de réunion illisible");
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ErrorResponse("meeting_exploitation_unreadable", ex.getMessage()));
    }

    @ExceptionHandler(fr.claudegateway.teams.meeting.MeetingCaptureException.class)
    public ResponseEntity<ErrorResponse> handleMeetingCapture(
            fr.claudegateway.teams.meeting.MeetingCaptureException ex) {
        // L'ordre de capture (rejoindre l'onglet dans le Chrome managé) n'a pas abouti : le code
        // distingue poste injoignable et Chrome managé injoignable, pour guider l'écran (F-128 / §2bis).
        log.debug("Capture de réunion refusée : {} ({})", ex.getMessage(), ex.code());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    /**
     * Délai async HTTP dépassé (F-38 / SF-38-28). Sur un endpoint de <b>flux</b> ndjson (relais
     * {@code /internal/runner/call}, {@code turn-stream}), la réponse porte déjà
     * {@code application/x-ndjson} — souvent déjà engagée. Tenter d'y sérialiser un
     * {@link ErrorResponse} objet levait une {@code HttpMessageNotWritableException} (« No converter
     * for [ErrorResponse] with preset Content-Type 'application/x-ndjson' », défaut tracé le
     * 2026-09-18) : le filet {@link #handleUnexpected} l'attrapait et l'utilisateur voyait une
     * erreur brute. On clôt donc <b>net</b> ces flux (retour {@code null} : rien n'est réécrit).
     *
     * <p>Sur un endpoint JSON classique dont la réponse n'est pas encore engagée, on rend une
     * erreur normale {@code 503}. Ce chemin reste un filet de sécurité : côté relais, le délai
     * async est désormais fixé au-delà du délai d'outil (SF-38-28), donc il ne se déclenche plus
     * avant l'issue de l'appel.</p>
     */
    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<ErrorResponse> handleAsyncTimeout(AsyncRequestTimeoutException ex,
            HttpServletResponse response) {
        String contentType = response.getContentType();
        boolean ndjsonStream = response.isCommitted()
                || (contentType != null
                        && contentType.startsWith(MediaType.APPLICATION_NDJSON_VALUE));
        if (ndjsonStream) {
            // Flux déjà engagé (ou de type ndjson) : aucune réécriture possible sans casser le
            // cadrage. On se tait — jamais d'ErrorResponse objet sur un flux x-ndjson.
            log.warn("Délai async dépassé sur un flux ndjson : clôture nette, sans ErrorResponse");
            return null;
        }
        log.warn("Délai async dépassé avant l'ouverture du flux");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("request_timeout",
                        "Le traitement a dépassé le délai imparti. Veuillez réessayer."));
    }

    /**
     * <b>Client déconnecté en cours de flux</b> (F-170 / SF-170-01). Derrière un proxy d'entreprise qui
     * coupe une connexion SSE restée inactive, le conteneur notifie « Servlet container error
     * notification for disconnected client » via une {@link AsyncRequestNotUsableException} (elle-même
     * une {@code IOException} enveloppant souvent un « Broken pipe »). Ce <b>n'est pas une panne</b> :
     * le navigateur est parti.
     *
     * <p>On se <b>tait</b> (retour {@code null} : rien n'est réécrit). Tenter d'y sérialiser un
     * {@link ErrorResponse} objet était précisément la cause de la cascade observée en prod — sur un
     * flux {@code application/x-ndjson} cela levait {@code HttpMessageNotWritableException} (« No
     * converter for [ErrorResponse] with preset Content-Type 'application/x-ndjson' »), rattrapée par
     * {@link #handleUnexpected} qui exposait une erreur brute. Un client déjà parti n'a de toute façon
     * plus personne pour lire une réponse.</p>
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public ResponseEntity<ErrorResponse> handleClientDisconnected(AsyncRequestNotUsableException ex) {
        // Jamais le message de l'exception vers quoi que ce soit d'autre que le journal : c'est un
        // événement de transport (client parti), pas une donnée métier.
        log.debug("Client déconnecté en cours de flux : clôture nette, sans ErrorResponse");
        return null;
    }

    /**
     * <b>Écriture impossible sur un flux déjà engagé</b> (F-170 / SF-170-01). Dernier filet contre la
     * cascade {@code No converter for [ErrorResponse] with preset Content-Type '…'} : dès que la
     * réponse est <b>committée</b> ou porte un type de <b>flux</b> ({@code application/x-ndjson} ou
     * {@code text/event-stream}), aucune réécriture d'{@link ErrorResponse} objet n'est possible sans
     * casser le cadrage — on clôt <b>net</b> ({@code null}).
     *
     * <p>Sur une réponse JSON classique <b>non engagée</b>, une {@code HttpMessageNotWritableException}
     * est une vraie panne de sérialisation : on rend l'{@code internal_error 500} habituel.</p>
     */
    @ExceptionHandler(HttpMessageNotWritableException.class)
    public ResponseEntity<ErrorResponse> handleNotWritable(HttpMessageNotWritableException ex,
            HttpServletResponse response) {
        String contentType = response.getContentType();
        boolean streamOrCommitted = response.isCommitted()
                || (contentType != null
                        && (contentType.startsWith(MediaType.APPLICATION_NDJSON_VALUE)
                                || contentType.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE)));
        if (streamOrCommitted) {
            log.warn("Écriture impossible sur un flux déjà engagé : clôture nette, sans ErrorResponse");
            return null;
        }
        log.error("Réponse non sérialisable (hors flux)", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorResponse("internal_error", "Une erreur interne est survenue."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        log.error("Erreur inattendue traitée par le handler global", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorResponse("internal_error", "Une erreur interne est survenue."));
    }
}
