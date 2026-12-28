package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-306 / SF-306-01 — la fiche d'une réponse d'agent. */
class MeetingBriefsTest {

    @Test
    void keepsTheLastNonEmptyBriefBlock() {
        String reply = "Voici.\n```fiche-reunion\n# A — ancienne\n```\ntexte\n```fiche-reunion\n# A — fiche du 20/12\n"
                + "## État\n- livré (19/12, Jira)\n```\nfin";
        assertThat(MeetingBriefs.extract(reply)).contains("# A — fiche du 20/12\n## État\n- livré (19/12, Jira)");
    }

    @Test
    void ignoresEmptyBlocksOtherFencesAndPlainText() {
        assertThat(MeetingBriefs.extract("```fiche-reunion\n   \n```")).isEmpty();
        assertThat(MeetingBriefs.extract("```message\nÀ : Paul\nBonjour\n```")).isEmpty();
        assertThat(MeetingBriefs.extract("pas de fiche ici")).isEmpty();
        assertThat(MeetingBriefs.extract(null)).isEmpty();
    }

    @Test
    void acceptsTheAccentedTag() {
        assertThat(MeetingBriefs.extract("```fiche-réunion\n# B\n```")).contains("# B");
    }

    @Test
    void cutsALongBriefAndSaysSo() {
        String body = "x".repeat(MeetingBriefs.MAX_CHARS + 500);
        String brief = MeetingBriefs.extract("```fiche-reunion\n" + body + "\n```").orElseThrow();
        assertThat(brief).hasSizeLessThanOrEqualTo(MeetingBriefs.MAX_CHARS).endsWith("[fiche coupée à 6 000 caractères]");
    }

    @Test
    void aBriefIsNeverAnOutgoingMessageAndIgnoresWhatFollowsIt() {
        String reply = "```fiche-reunion\n# C\n- mail de Paul (18/12, mail)\n```\n\n---\n**Non vérifié — contrôle**";
        assertThat(fr.claudegateway.atelier.sends.MessageBlocks.parse(reply)).isEmpty();
        assertThat(MeetingBriefs.extract(reply)).contains("# C\n- mail de Paul (18/12, mail)");
    }

    @Test
    void anUnfinishedBlockIsNotABrief() {
        assertThat(MeetingBriefs.extract("```fiche-reunion\n# D\n## État\n- coupé au milieu")).isEmpty();
    }
}
