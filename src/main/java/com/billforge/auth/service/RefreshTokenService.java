package com.billforge.auth.service;

import com.billforge.auth.entity.RefreshToken;
import com.billforge.auth.entity.User;
import com.billforge.shared.exception.TokenException;
import com.billforge.auth.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Issues, rotates and revokes refresh tokens.
 *
 * <p>Security model:
 * <ul>
 *   <li>Only a SHA-256 hash of the opaque token is stored. A database leak
 *       therefore does not expose usable refresh tokens.</li>
 *   <li>Every login starts a new token family. Tokens produced by rotation
 *       share the family of the token they replace.</li>
 *   <li>Each rotation revokes the previous token. Presenting an already
 *       revoked token is treated as theft/reuse and revokes the whole family.</li>
 *   <li>Logging in no longer revokes every other session of the user.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenService {

    private static final int REFRESH_TOKEN_VALIDITY_DAYS = 7;

    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenFamilyRevoker familyRevoker;

    /**
     * Creates the first token of a new family (one per login).
     */
    @Transactional
    public RefreshToken createRefreshToken(User user) {
        log.info("Creating new refresh token for user: {}", user.getEmail());
        return saveNewToken(user, UUID.randomUUID().toString());
    }

    /**
     * Rotates a refresh token: validates the presented token, consumes it with
     * an atomic conditional update and issues a replacement in the same family.
     *
     * <p>Two concurrent requests presenting the same token can both read it as
     * usable. The database decides the winner: only one conditional update
     * ({@code revoked = false -> true}) affects a row. The loser sees zero
     * updated rows, is treated as token reuse and revokes the whole family, so
     * it cannot obtain a second replacement.</p>
     */
    @Transactional
    public RefreshToken rotateRefreshToken(String rawToken) {
        RefreshToken current = requireUsableToken(rawToken);
        Instant now = Instant.now();

        int consumed = refreshTokenRepository.consumeForRotation(current.getId(), now);
        if (consumed == 0) {
            log.warn("Refresh token lost the rotation race - userId={}, familyId={}",
                    current.getUser().getId(), current.getFamilyId());
            revokeFamily(current.getFamilyId());
            throw TokenException.invalid();
        }

        RefreshToken replacement = saveNewToken(current.getUser(), current.getFamilyId());
        log.info("Rotated refresh token - userId={}, familyId={}",
                replacement.getUser().getId(), replacement.getFamilyId());
        return replacement;
    }

    /**
     * Validates a refresh token without rotating it. Prefer
     * {@link #rotateRefreshToken(String)} for the refresh endpoint.
     */
    @Transactional
    public RefreshToken validateRefreshToken(String rawToken) {
        log.info("Validating refresh token...");
        return requireUsableToken(rawToken);
    }

    /**
     * Revokes the presented token and the rest of its family (logout).
     */
    @Transactional
    public void revokeToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        log.info("Revoking refresh token...");
        refreshTokenRepository.findByTokenHash(hash(rawToken)).ifPresent(token -> {
            if (token.getFamilyId() != null && !token.getFamilyId().isBlank()) {
                familyRevoker.revokeFamily(token.getFamilyId());
            } else {
                token.setRevoked(true);
                token.setRevokedAt(Instant.now());
                refreshTokenRepository.save(token);
            }
        });
    }

    @Transactional
    public void revokeAllUserTokens(User user) {
        log.info("Revoking all tokens for user: {}", user.getEmail());
        refreshTokenRepository.deleteByUser(user);
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private RefreshToken saveNewToken(User user, String familyId) {
        String rawToken = UUID.randomUUID().toString();

        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setUser(user);
        refreshToken.setTokenHash(hash(rawToken));
        refreshToken.setFamilyId(familyId);
        refreshToken.setExpiryDate(Instant.now().plus(REFRESH_TOKEN_VALIDITY_DAYS, ChronoUnit.DAYS));
        refreshToken.setRevoked(false);
        refreshToken.setRawToken(rawToken);

        return refreshTokenRepository.save(refreshToken);
    }

    private RefreshToken requireUsableToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw TokenException.invalid();
        }

        RefreshToken token = refreshTokenRepository.findByTokenHash(hash(rawToken))
                .orElseThrow(TokenException::invalid);

        if (Boolean.TRUE.equals(token.getRevoked())) {
            // A revoked token being presented means either replay after rotation
            // or theft. Kill the whole family so neither party can continue.
            log.warn("Refresh token reuse detected - userId={}, familyId={}",
                    token.getUser().getId(), token.getFamilyId());
            revokeFamily(token.getFamilyId());
            throw TokenException.invalid();
        }

        if (token.getExpiryDate().isBefore(Instant.now())) {
            refreshTokenRepository.delete(token);
            throw TokenException.expired();
        }

        return token;
    }

    private void revokeFamily(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return;
        }
        familyRevoker.revokeFamily(familyId);
    }

    static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
