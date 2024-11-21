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
