package devPilot.backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;

public interface RepositoryRepository extends JpaRepository<Repository, UUID> {
    List<Repository> findByUserIdOrderByFullNameAsc(UUID userId);

    Optional<Repository> findByIdAndUserId(UUID id, UUID userId);

    Optional<Repository> findByUserIdAndGithubRepoId(UUID userId, Long githubRepoId);

    /**
     * Atomically moves a repo into INDEXING unless it is already there.
     * Returns 1 if this caller won the claim, 0 otherwise (already indexing or not owned).
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Repository r
               set r.indexStatus = :indexing,
                   r.filesTotal = 0,
                   r.filesProcessed = 0,
                   r.chunkCount = 0,
                   r.errorMessage = null,
                   r.updatedAt = :now
             where r.id = :id
               and r.userId = :userId
               and r.indexStatus <> :indexing
            """)
    int claimForIndexing(@Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("indexing") IndexStatus indexing,
            @Param("now") Instant now);

    /** Marks every repo left in {@code from} (e.g. after a crash/restart) as {@code to}. */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Repository r
               set r.indexStatus = :to,
                   r.errorMessage = :message,
                   r.updatedAt = :now
             where r.indexStatus = :from
            """)
    int bulkUpdateStatus(@Param("from") IndexStatus from,
            @Param("to") IndexStatus to,
            @Param("message") String message,
            @Param("now") Instant now);
}
