package fr.claudegateway.atelier;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * <b>Une lecture déléguée qui échoue ne tombe plus en silence</b> (F-296 / SF-296-03).
 *
 * <p>Depuis la bascule sur le second canal (F-277), la sous-boucle {@code explore} était refusée par le fournisseur
 * (403 {@code permission_error} sur le modèle d'exploration) et l'agent recevait seulement « L'exploration a échoué ;
 * poursuis toi-même. » : il lisait alors neuf sujets dans un fil déjà saturé, sans le dire, et l'utilisateur ne le
 * savait pas. Cette classe <b>nomme</b> la cause :</p>
 * <ul>
 *   <li>{@link #motiveOf} distingue un <b>accès refusé</b> au modèle (401, 403, 404 ou leurs types d'erreur) d'une
 *   autre panne, en lisant la réponse d'erreur HTTP portée par la chaîne de causes — sans dépendre d'un
 *   fournisseur ;</li>
 *   <li>{@link #toolMessage} dit à l'agent ce qui se passe et ce qu'il doit dire en tête de sa réponse ;</li>
 *   <li>{@link Tally} compte les délégations du tour, et {@link #turnNote} rend la note que la gateway joint à la
 *   réponse quand au moins une a échoué : l'utilisateur le sait même si l'agent l'omet.</li>
 * </ul>
 * <p>Rien n'est rejoué sur un autre modèle : le choix du modèle d'exploration reste celui de la configuration.</p>
 */
final class ReadDelegationFailures {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<Integer> ACCESS_STATUSES = Set.of(401, 403, 404);
    private static final Set<String> ACCESS_TYPES = Set.of("permission_error", "authentication_error",
            "not_found_error");
    private static final int MAX_DEPTH = 8;

    private ReadDelegationFailures() {
    }

    /**
     * Le motif d'une panne : {@code accessDenied} si le fournisseur refuse l'accès au modèle ; statut et type
     * d'erreur s'ils sont connus ({@code null} sinon).
     */
    record Motive(boolean accessDenied, Integer status, String type) {

        static final Motive UNKNOWN = new Motive(false, null, null);

        /** « statut 403, permission_error », « statut 500 », ou « cause inconnue ». */
        String label() {
            if (status == null) {
                return "cause inconnue";
            }
            return "statut " + status + (type == null || type.isBlank() ? "" : ", " + type);
        }
    }

    static Motive motiveOf(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++, current = current.getCause()) {
            if (current instanceof RestClientResponseException response) {
                int status = response.getStatusCode().value();
                String type = errorType(response);
                boolean denied = ACCESS_STATUSES.contains(status) || (type != null && ACCESS_TYPES.contains(type));
                return new Motive(denied, status, type);
            }
        }
        return Motive.UNKNOWN;
    }

    private static String errorType(RestClientResponseException response) {
        try {
            String type = MAPPER.readTree(response.getResponseBodyAsString()).path("error").path("type").asText("");
            return type.isBlank() ? null : type;
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Le résultat d'outil rendu à l'agent. {@code what} : « L'exploration », « La sous-tâche de lecture ».
     * Accès refusé : la cause, le fait qu'elle se répétera dans ce tour, et la consigne de le dire en tête de la
     * réponse puis de lire un sujet à la fois. Autre panne : le motif et la consigne de le dire.
     */
    static String toolMessage(String what, String model, Motive motive) {
        if (motive.accessDenied()) {
            return "Lecture déléguée impossible : le fournisseur refuse l'accès au modèle de la sous-boucle ("
                    + (model == null ? "modèle inconnu" : model) + ", " + motive.label() + "). Ce refus se "
                    + "répétera pour toute délégation de lecture de ce tour. Dis-le en tête de ta réponse "
                    + "(« Lecture des sujets dégradée : accès au modèle de lecture refusé »), puis lis toi-même, "
                    + "un sujet à la fois, en écrivant ce que tu retiens de chaque sujet avant de passer au suivant.";
        }
        return what + " a échoué (" + motive.label() + ") ; dis-le dans ta réponse (« lecture déléguée en échec ») "
                + "et poursuis toi-même.";
    }

    /** Les délégations de lecture d'un tour : appels, échecs, refus d'accès, modèles refusés. Fil-sûr. */
    static final class Tally {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger failures = new AtomicInteger();
        private final AtomicInteger accessDenied = new AtomicInteger();
        private final Set<String> refusedModels = ConcurrentHashMap.newKeySet();
        private volatile Motive lastDenial;

        void called() {
            calls.incrementAndGet();
        }

        void failed(String model, Motive motive) {
            failures.incrementAndGet();
            if (motive.accessDenied()) {
                accessDenied.incrementAndGet();
                lastDenial = motive;
                if (model != null) {
                    refusedModels.add(model);
                }
            }
        }

        int calls() {
            return calls.get();
        }

        int failures() {
            return failures.get();
        }

        int accessDenied() {
            return accessDenied.get();
        }

        Set<String> refusedModels() {
            return Set.copyOf(refusedModels);
        }

        Motive lastDenial() {
            return lastDenial;
        }
    }

    /**
     * La note jointe à la réponse par la gateway quand au moins une délégation de lecture a échoué ;
     * chaîne vide sinon. Des faits seulement : combien, pourquoi, et ce que cela implique pour la réponse.
     */
    static String turnNote(Tally tally) {
        if (tally == null || tally.failures() <= 0) {
            return "";
        }
        StringBuilder note = new StringBuilder("\n\n---\n**Lecture déléguée en échec** : ")
                .append(tally.failures()).append(" délégation(s) de lecture sur ").append(tally.calls())
                .append(" ont échoué pendant ce tour");
        if (tally.accessDenied() > 0) {
            Motive denial = tally.lastDenial();
            note.append(", dont ").append(tally.accessDenied())
                    .append(" refusée(s) par le fournisseur (accès au modèle ")
                    .append(String.join(", ", tally.refusedModels().stream().sorted().map(m -> "`" + m + "`")
                            .toList()))
                    .append(denial == null ? "" : ", " + denial.label()).append(')');
        }
        note.append(". Ces lectures ont été faites dans le fil principal, ou pas du tout : "
                + "la réponse ci-dessus peut être incomplète sur les sujets concernés.");
        return note.toString();
    }
}
