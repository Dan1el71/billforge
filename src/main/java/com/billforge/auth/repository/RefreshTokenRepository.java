package com.billforge.auth.repository;

import com.billforge.auth.entity.RefreshToken;
import com.billforge.auth.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * Atomically consumes a refresh token. Only the request that flips
     * {@code revoked} from false to true wins; concurrent rotations receive
     * {@code 0} and are treated as reuse.
     */
    @Modifying
    @Query("""
        UPDATE RefreshToken t
        SET t.revoked = true, t.revokedAt = :now
        WHERE t.id = :id
          AND t.revoked = false
          AND t.deleted = false
          AND t.expiryDate > :now
        """)
    int consumeForRotation(@Param("id") Long id, @Param("now") Instant now);

    @Modifying
    @Query("""
        UPDATE RefreshToken t
        SET t.revoked = true, t.revokedAt = :revokedAt
        WHERE t.familyId = :familyId AND t.revoked = false
        """)
    int revokeFamily(@Param("familyId") String familyId,
                     @Param("revokedAt") Instant revokedAt);

    void deleteByUserId(Long userId);

    void deleteByUser(User user);
}
