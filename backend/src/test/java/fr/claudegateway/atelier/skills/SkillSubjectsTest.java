package fr.claudegateway.atelier.skills;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-296 / SF-296-05 — les sujets déclarés dans l'en-tête d'un skill. */
class SkillSubjectsTest {

    @Test
    void inline_list_is_read_in_order_without_duplicates() {
        assertThat(SkillSubjects.parse("---\nname: suivi\nsujets: [alpha, « beta », alpha, 'gamma']\n---\nCORPS"))
                .containsExactly("alpha", "beta", "gamma");
    }

    @Test
    void yaml_list_is_read_until_the_next_key() {
        assertThat(SkillSubjects.parse("---\nsujets:\n  - alpha\n  - beta\nsortie:\n  pages: [x]\n---\n"))
                .containsExactly("alpha", "beta");
    }

    @Test
    void no_header_or_no_key_means_no_subject() {
        assertThat(SkillSubjects.parse("CORPS sans en-tête")).isEmpty();
        assertThat(SkillSubjects.parse("---\nname: suivi\n---\nsujets: [a]")).isEmpty();
        assertThat(SkillSubjects.parse(null)).isEmpty();
    }

    @Test
    void the_list_is_capped() {
        StringBuilder sb = new StringBuilder("---\nsujets:\n");
        for (int i = 0; i < 30; i++) {
            sb.append("  - s").append(i).append('\n');
        }
        assertThat(SkillSubjects.parse(sb.append("---\n").toString())).hasSize(SkillSubjects.MAX_SUBJECTS);
    }
}
