package fr.claudegateway.runner.teams;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * F-286 / SF-286-03 — un état réécrit n'est <b>jamais</b> absent pour qui le relit au même moment.
 *
 * <p>Cause de l'instabilité de {@code MomentsWorkerTest.letat_survit_au_redemarrage_du_runner} sur la CI :
 * {@code Files.move(…, REPLACE_EXISTING)} sans {@code ATOMIC_MOVE} efface la cible puis renomme ; entre les
 * deux, la relecture du runner trouvait « aucun travail ». Mesuré avant correctif : ~35 % des lectures
 * concurrentes voyaient le fichier absent ; après : 0.</p>
 */
class MomentsJobStoreTest {

    @TempDir
    Path home;

    @Test
    void une_relecture_pendant_les_reecritures_trouve_toujours_le_travail() throws Exception {
        MomentsJobStore store = new MomentsJobStore(new TeamsWorkFolder(home));
        MomentsJob job = new MomentsJob("0123456789abcdef", "reunion.mp4");
        store.save(job);

        AtomicBoolean writing = new AtomicBoolean(true);
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 2_000; i++) {
                store.save(job);
            }
            writing.set(false);
        });
        writer.start();
        AtomicInteger missing = new AtomicInteger();
        while (writing.get()) {
            if (store.find(job.id()).isEmpty()) {
                missing.incrementAndGet();
            }
        }
        writer.join();

        assertEquals(0, missing.get(), "un état en cours de réécriture a été lu absent");
    }
}
