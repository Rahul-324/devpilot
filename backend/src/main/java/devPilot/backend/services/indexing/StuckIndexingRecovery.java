package devPilot.backend.services.indexing;

import java.time.Instant;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Indexing runs in-process, so a job cannot survive a restart. Any repo still marked
 * INDEXING at startup is orphaned; mark it FAILED so the user can re-index it.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StuckIndexingRecovery {

    private final RepositoryRepository repositoryRepository;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverStuckJobs() {
        int recovered = repositoryRepository.bulkUpdateStatus(
                IndexStatus.INDEXING,
                IndexStatus.FAILED,
                "Indexing was interrupted by a server restart. Please re-index.",
                Instant.now());
        if (recovered > 0) {
            log.warn("Marked {} interrupted indexing job(s) as FAILED", recovered);
        }
    }
}
