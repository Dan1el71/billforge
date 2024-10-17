package com.billforge.auth.entity;

import com.billforge.shared.entity.AuditableEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

import java.time.Instant;

@Entity
@Table(name = "refresh_tokens")
@SQLDelete(sql = "UPDATE refresh_tokens SET deleted = true, deleted_at = NOW() WHERE id = ? AND version = ?")
@SQLRestriction("deleted = false")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefreshToken extends AuditableEntity {

    /**
     * SHA-256 hash (hex) of the opaque token value. The raw token is only
     * returned to the client once and is never persisted.
     */
    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    /**
     * Groups all tokens produced by a single login session. Rotation reuses
     * the family; presenting a revoked token from the family is treated as
     * reuse and revokes the whole family.
     */
    @Column(name = "family_id", nullable = false, length = 64)
    private String familyId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "expiry_date", nullable = false)
    private Instant expiryDate;

    @Column(nullable = false)
    @Builder.Default
    private Boolean revoked = false;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    /** Raw token value, populated only when the token is issued (not persisted). */
    @Transient
    private String rawToken;
}
