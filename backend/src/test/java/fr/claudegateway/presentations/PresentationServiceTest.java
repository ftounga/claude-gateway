package fr.claudegateway.presentations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.atelier.storage.InMemoryWorkspaceStorage;

/**
 * La logique des présentations (F-129 / SF-129-02) et de leurs versions (F-280 / SF-280-01) : validation,
 * rangement d'une version complète, purge, repli sur l'ancienne adresse, isolation. Stockage objet réel (en
 * mémoire), dépôts simulés.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PresentationServiceTest {

    @Mock private PresentationRepository repository;
    @Mock private PresentationVersionRepository versionRepository;

    private InMemoryWorkspaceStorage storage;
    private PresentationStore store;
    private PresentationService service;
    private final List<Presentation> rows = new ArrayList<>();
    private final List<PresentationVersion> versionRows = new ArrayList<>();
    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();

    private static byte[] pptx(String marker) {
        byte[] payload = marker.getBytes(StandardCharsets.ISO_8859_1);
        byte[] content = new byte[4 + payload.length];
        content[0] = 0x50;
        content[1] = 0x4B;
        content[2] = 0x03;
        content[3] = 0x04;
        System.arraycopy(payload, 0, content, 4, payload.length);
        return content;
    }

    private static byte[] png(String marker) {
        return marker.getBytes(StandardCharsets.UTF_8);
    }

    @BeforeEach
    void setUp() {
        storage = new InMemoryWorkspaceStorage();
        store = new PresentationStore(storage);
        service = new PresentationService(repository, versionRepository, store,
                new PresentationLimits(1_000L, 100, 5_000L, 3));
        when(repository.save(any(Presentation.class))).thenAnswer(invocation -> {
            Presentation p = invocation.getArgument(0);
            if (p.getId() == null) {
                p.setId(UUID.randomUUID());
                rows.add(p);
            }
            return p;
        });
        when(repository.findByIdAndUserId(any(), any())).thenAnswer(invocation -> rows.stream()
                .filter(p -> p.getId().equals(invocation.getArgument(0)) && p.getUserId().equals(invocation.getArgument(1)))
                .findFirst());
        when(versionRepository.save(any(PresentationVersion.class))).thenAnswer(invocation -> {
            versionRows.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        doAnswer(invocation -> versionRows.remove(invocation.<PresentationVersion>getArgument(0)))
                .when(versionRepository).delete(any(PresentationVersion.class));
        when(versionRepository.findByPresentationIdAndUserIdOrderByVersionAsc(any(), any())).thenAnswer(invocation ->
                versionRows.stream().filter(v -> v.getPresentationId().equals(invocation.getArgument(0))
                                && v.getUserId().equals(invocation.getArgument(1)))
                        .sorted(Comparator.comparingInt(PresentationVersion::getVersion)).toList());
        when(versionRepository.findByPresentationIdAndUserIdAndVersion(any(), any(), anyInt())).thenAnswer(invocation ->
                versionRows.stream().filter(v -> v.getPresentationId().equals(invocation.getArgument(0))
                        && v.getUserId().equals(invocation.getArgument(1))
                        && v.getVersion() == invocation.<Integer>getArgument(2)).findFirst());
    }

    private PresentationPlace place() {
        return new PresentationPlace(userId, PresentationSpace.FORGE, hostId, null);
    }

    private String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    @Test
    @DisplayName("création : version 1, .pptx et slides rangés sous v1, isolation du lieu")
    void createStoresVersionOne() {
        byte[] bytes = pptx("deck");
        Presentation saved = service.publish(place(), null, "  Deck  ", "Une phrase", bytes,
                List.of(png("s1"), png("s2")));

        assertThat(saved.getUserId()).isEqualTo(userId);
        assertThat(saved.getHostId()).isEqualTo(hostId);
        assertThat(saved.getTitle()).isEqualTo("Deck");
        assertThat(saved.getCurrentVersion()).isEqualTo(1);
        assertThat(saved.getSlideCount()).isEqualTo(2);
        assertThat(saved.getPptxKey()).contains(userId.toString()).contains("/v1/");
        assertThat(versionRows).singleElement().satisfies(v -> {
            assertThat(v.getVersion()).isEqualTo(1);
            assertThat(v.getSlideCount()).isEqualTo(2);
        });
        assertThat(store.slideKeys(userId, saved.getId(), 1)).hasSize(2);
    }

    @Test
    @DisplayName("CA — trois publications : version 3 courante, la v2 reste lisible et différente")
    void republishCreatesNextVersion() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of(png("v1-s1"))).getId();
        service.publish(place(), id, "Deck", null, pptx("v2"), List.of(png("v2-s1"), png("v2-s2")));
        Presentation third = service.publish(place(), id, "Deck v3", null, pptx("v3"), List.of(png("v3-s1")));

        assertThat(third.getId()).isEqualTo(id);
        assertThat(third.getCurrentVersion()).isEqualTo(3);
        assertThat(third.getSlideCount()).isEqualTo(1);
        assertThat(rows).hasSize(1);
        assertThat(service.versions(userId, id)).extracting(PresentationVersion::getVersion).containsExactly(3, 2, 1);
        assertThat(text(service.slide(userId, id, 2, 2))).isEqualTo("v2-s2");
        assertThat(text(service.slide(userId, id, null, 1))).isEqualTo("v3-s1");
        assertThat(text(service.pptx(userId, id, 1))).endsWith("v1");
        assertThat(text(service.pptx(userId, id))).endsWith("v3");
        // Bornes propres à chaque version : la v3 n'a qu'une slide, la v2 en a deux.
        assertThatThrownBy(() -> service.slide(userId, id, 3, 2)).isInstanceOf(PresentationNotFoundException.class);
    }

    @Test
    @DisplayName("purge : au-delà du nombre conservé (3 ici), la plus ancienne disparaît, objets compris")
    void purgeOldestBeyondLimit() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of(png("a"))).getId();
        for (int i = 2; i <= 4; i++) {
            service.publish(place(), id, "Deck", null, pptx("v" + i), List.of(png("s" + i)));
        }
        assertThat(service.versions(userId, id)).extracting(PresentationVersion::getVersion).containsExactly(4, 3, 2);
        assertThatThrownBy(() -> service.pptx(userId, id, 1)).isInstanceOf(PresentationNotFoundException.class);
        assertThat(storage.listKeys(PresentationStore.PREFIX + userId + "/" + id + "/v1/")).isEmpty();
    }

    @Test
    @DisplayName("CA — publication refusée (slide trop lourde) : aucune version, la courante intacte")
    void rejectedPublishLeavesCurrentIntact() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of(png("ok"))).getId();
        byte[] heavy = new byte[6_000];
        assertThatThrownBy(() -> service.publish(place(), id, "Deck", null, pptx("v2"), List.of(heavy)))
                .isInstanceOf(PresentationRejectedException.class);
        assertThat(versionRows).hasSize(1);
        assertThat(rows.get(0).getCurrentVersion()).isEqualTo(1);
        assertThat(storage.listKeys(PresentationStore.PREFIX + userId + "/" + id + "/v2/")).isEmpty();
    }

    @Test
    @DisplayName("au-delà de max-slides → refus, rien n'est rangé")
    void tooManySlides() {
        List<byte[]> many = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            many.add(png("s" + i));
        }
        assertThatThrownBy(() -> service.publish(place(), null, "Deck", null, pptx("x"), many))
                .isInstanceOf(PresentationRejectedException.class).hasMessageContaining("slides");
        assertThat(rows).isEmpty();
        assertThat(storage.listKeys(PresentationStore.PREFIX)).isEmpty();
    }

    @Test
    @DisplayName("présentation d'avant F-280 : ses objets à l'ancienne adresse restent lisibles en version 1")
    void legacyLayoutReadAsVersionOne() {
        UUID id = UUID.randomUUID();
        rows.add(Presentation.builder().id(id).userId(userId).space(PresentationSpace.FORGE).title("Ancien")
                .pptxKey("k").pptxBytes(5).slideCount(1).currentVersion(1).build());
        versionRows.add(PresentationVersion.builder().id(id).presentationId(id).userId(userId).version(1)
                .pptxBytes(5).slideCount(1).build());
        String root = PresentationStore.PREFIX + userId + "/" + id + "/";
        storage.putFile(root + "presentation.pptx", pptx("legacy"), PresentationStore.PPTX_CONTENT_TYPE);
        storage.putFile(root + "slides/0001.png", png("legacy-s1"), "image/png");

        assertThat(text(service.pptx(userId, id))).endsWith("legacy");
        assertThat(text(service.slide(userId, id, 1))).isEqualTo("legacy-s1");

        // Republier : la v2 vit sous v2/, la v1 ancienne reste lisible.
        Presentation v2 = service.publish(place(), id, "Ancien", null, pptx("neuf"), List.of(png("neuf-s1")));
        assertThat(v2.getCurrentVersion()).isEqualTo(2);
        assertThat(text(service.slide(userId, id, null, 1))).isEqualTo("neuf-s1");
        assertThat(text(service.slide(userId, id, 1, 1))).isEqualTo("legacy-s1");
    }

    @Test
    @DisplayName("republier l'id d'un autre compte → introuvable, rien d'écrit (isolation)")
    void replaceForeignIdRejected() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of()).getId();
        PresentationPlace other = new PresentationPlace(UUID.randomUUID(), PresentationSpace.FORGE, hostId, null);
        assertThatThrownBy(() -> service.publish(other, id, "Deck", null, pptx("x"), List.of()))
                .isInstanceOf(PresentationNotFoundException.class);
        assertThat(versionRows).hasSize(1);
    }

    @Test
    @DisplayName("lectures isolées : versions, .pptx et slides d'un autre compte sont introuvables")
    void readsIsolated() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of(png("s"))).getId();
        UUID other = UUID.randomUUID();
        assertThatThrownBy(() -> service.versions(other, id)).isInstanceOf(PresentationNotFoundException.class);
        assertThatThrownBy(() -> service.pptx(other, id, 1)).isInstanceOf(PresentationNotFoundException.class);
        assertThatThrownBy(() -> service.slide(other, id, 1, 1)).isInstanceOf(PresentationNotFoundException.class);
    }

    @Test
    @DisplayName("version inconnue → introuvable ; version ≤ 0 → la courante")
    void unknownVersion() {
        UUID id = service.publish(place(), null, "Deck", null, pptx("v1"), List.of()).getId();
        assertThatThrownBy(() -> service.pptx(userId, id, 7)).isInstanceOf(PresentationNotFoundException.class);
        assertThat(service.version(userId, id, 0).getVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("refus : ce n'est pas un .pptx (pas d'en-tête ZIP)")
    void rejectNotPptx() {
        assertThatThrownBy(() -> service.publish(place(), null, "Deck", null,
                "not a zip".getBytes(StandardCharsets.UTF_8), List.of()))
                .isInstanceOf(PresentationRejectedException.class)
                .hasMessageContaining("pptx");
        assertThat(rows).isEmpty();
    }

    @Test
    @DisplayName("refus : trop volumineux")
    void rejectTooLarge() {
        byte[] big = pptx("x".repeat(2000));
        assertThatThrownBy(() -> service.publish(place(), null, "Deck", null, big, List.of()))
                .isInstanceOf(PresentationRejectedException.class)
                .hasMessageContaining("taille");
    }

    @Test
    @DisplayName("refus : titre vide")
    void rejectEmptyTitle() {
        assertThatThrownBy(() -> service.publish(place(), null, "   ", null, pptx("x"), List.of()))
                .isInstanceOf(PresentationRejectedException.class)
                .hasMessageContaining("titre");
    }

    @Test
    @DisplayName("lire une slide hors bornes ou non rendue → introuvable")
    void slideOutOfBounds() {
        UUID rendered = service.publish(place(), null, "Deck", null, pptx("a"),
                List.of(png("1"), png("2"), png("3"))).getId();
        assertThatThrownBy(() -> service.slide(userId, rendered, 0)).isInstanceOf(PresentationNotFoundException.class);
        assertThatThrownBy(() -> service.slide(userId, rendered, 4)).isInstanceOf(PresentationNotFoundException.class);

        UUID noRender = service.publish(place(), null, "Deck", null, pptx("b"), List.of()).getId();
        assertThatThrownBy(() -> service.slide(userId, noRender, 1)).isInstanceOf(PresentationNotFoundException.class);
    }
}
