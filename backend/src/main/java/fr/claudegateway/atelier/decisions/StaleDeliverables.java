package fr.claudegateway.atelier.decisions;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.pages.Page;
import fr.claudegateway.pages.PageRepository;
import fr.claudegateway.pages.PageStore;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/**
 * <b>Les livrables qui portent encore l'ancienne valeur</b> (F-311 / SF-311-03) : pages publiées et fichiers HTML
 * récents du sujet et du terminal. Lecture seule : ils sont <b>nommés</b>, jamais modifiés. Un PDF ou une image n'est
 * pas lu ; il est nommé quand il porte le nom d'une page HTML trouvée.
 */
@Component
class StaleDeliverables {

    private static final Logger log = LoggerFactory.getLogger(StaleDeliverables.class);
    static final int MAX_NAMED = 8;
    static final int MAX_AGE_DAYS = 30;
    private static final int MAX_FILES_READ = 12;
    /** L'ancienne valeur seule ne prouve rien (« Oui ») : deux mots de la note doivent l'entourer. */
    private static final int AROUND = 200;
    private static final int MIN_WORDS_AROUND = 2;
    private static final Pattern TAGS = Pattern.compile("(?is)<(script|style)\\b.*?</\\1>|<[^>]{0,2000}>");
    private static final String FILES = "{*,**/*}.{html,htm,pdf,png,jpg,jpeg,pptx,docx,xlsx}";

    private final PageRepository pages;
    private final PageStore pageStore;
    private final RunnerToolGateway gateway;

    StaleDeliverables(PageRepository pages, PageStore pageStore, RunnerToolGateway gateway) {
        this.pages = pages;
        this.pageStore = pageStore;
        this.gateway = gateway;
    }

    /** Un document déjà réduit à son texte. */
    private record Document(String label, String text, List<String> sameName) {
    }

    /** Pour chaque note, les livrables à vérifier. Ne lève jamais : ce signalement est un plus. */
    List<List<String>> find(UUID userId, List<DecisionNote> notes, Collection<Workspace> places) {
        List<Document> documents = new ArrayList<>();
        if (notes.stream().anyMatch(n -> n.getOldValue() != null)) {
            for (Workspace place : places) {
                try {
                    published(userId, place, documents);
                    onHost(place, documents);
                } catch (RuntimeException e) {
                    log.debug("Livrables non relus ({})", e.getClass().getSimpleName());
                }
            }
        }
        return notes.stream().map(n -> named(n, documents)).toList();
    }

    private static List<String> named(DecisionNote note, List<Document> documents) {
        Set<String> out = new LinkedHashSet<>();
        for (Document d : documents) {
            if (note.getOldValue() != null && contradicts(d.text(), note.getOldValue(), note.getBody())) {
                out.add(d.label());
                out.addAll(d.sameName());
            }
        }
        return out.stream().limit(MAX_NAMED).toList();
    }

    /** L'ancienne valeur est-elle écrite, en mots entiers, tout près d'au moins deux mots distinctifs de la note ? */
    static boolean contradicts(String text, String oldValue, String body) {
        Set<String> words = DecisionReconciliation.words(body);
        words.removeAll(DecisionReconciliation.words(oldValue));
        Matcher m = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(oldValue.strip()) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        while (m.find()) {
            Set<String> around = DecisionReconciliation.words(text.substring(Math.max(0, m.start() - AROUND),
                    Math.min(text.length(), m.end() + AROUND)));
            around.retainAll(words);
            if (around.size() >= MIN_WORDS_AROUND) {
                return true;
            }
        }
        return false;
    }

    static String plain(String html) {
        return TAGS.matcher(html).replaceAll(" ").replace("&nbsp;", " ").replace("&amp;", "&").replaceAll("\\s+", " ");
    }

    private void published(UUID userId, Workspace place, List<Document> out) {
        OffsetDateTime since = OffsetDateTime.now().minusDays(MAX_AGE_DAYS);
        for (Page page : pages.findTop20ByUserIdAndWorkspaceIdOrderByUpdatedAtDesc(userId, place.getId())) {
            if (page.getUpdatedAt() != null && page.getUpdatedAt().isBefore(since)) {
                break;
            }
            pageStore.html(userId, page.getId(), page.getCurrentVersion()).ifPresent(html -> out.add(new Document(
                    "page « " + DecisionDetection.oneLine(page.getTitle()) + " »",
                    plain(new String(html, StandardCharsets.UTF_8)), List.of())));
        }
    }

    private void onHost(Workspace place, List<Document> out) {
        RunnerCallResult listed = gateway.glob(RunnerTargets.of(place), "decision-" + UUID.randomUUID(),
                JsonNodeFactory.instance.objectNode().put("pattern", FILES));
        if (!listed.ok() || listed.content() == null) {
            return;
        }
        List<String> files = listed.content().lines().filter(f -> f.indexOf('.') > 0).toList();
        files.stream().filter(StaleDeliverables::isHtml).limit(MAX_FILES_READ).forEach(file -> {
            RunnerCallResult read = gateway.readFile(RunnerTargets.of(place), "decision-" + UUID.randomUUID(), file);
            if (read.ok() && read.content() != null) {
                out.add(new Document(file, plain(read.content()),
                        files.stream().filter(f -> !isHtml(f) && stem(f).equals(stem(file))).limit(4).toList()));
            }
        });
    }

    private static boolean isHtml(String file) {
        String f = file.toLowerCase(Locale.ROOT);
        return f.endsWith(".html") || f.endsWith(".htm");
    }

    private static String stem(String file) {
        String name = file.substring(file.lastIndexOf('/') + 1);
        return name.substring(0, name.lastIndexOf('.')).toLowerCase(Locale.ROOT);
    }
}
