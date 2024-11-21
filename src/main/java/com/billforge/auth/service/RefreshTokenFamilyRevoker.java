package com.billforge.auth.service;

import com.billforge.auth.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Revokes a refresh-token family in its own transaction.
 *
 * <p>This exists so reuse detection is durable: the detection path throws a
 * {@link com.billforge.shared.exception.TokenException}, which would otherwise
 * roll back the revocation along with the caller's transaction. Running it with
 * {@link Propagation#REQUIRES_NEW} commits the revocation before the exception
 * reaches the client.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenFamilyRevoker {

    private final RefreshTokenRepository refreshTokenRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int revokeFamily(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return 0;
        }
        int revoked = refreshTokenRepository.revokeFamily(familyId, Instant.now());
        log.info("Revoked {} refresh token(s) from family {}", revoked, familyId);
        return revoked;
    }
}
