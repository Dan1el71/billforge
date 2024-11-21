package com.billforge.auth.service;

import com.billforge.auth.entity.RefreshToken;
import com.billforge.auth.entity.User;
import com.billforge.auth.repository.RefreshTokenRepository;
import com.billforge.shared.exception.TokenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("RefreshTokenService")
class RefreshTokenServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;
    @Mock
    private RefreshTokenFamilyRevoker familyRevoker;

    @InjectMocks
    private RefreshTokenService refreshTokenService;

    private User user;

    @BeforeEach
    void setUp() {
        user = User.builder().name("Owner").email("owner@example.com").password("x").build();
        setId(user, 7L);
        lenient().when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    @DisplayName("stores only the SHA-256 hash and starts a new family on login")
    void createRefreshToken_hashesToken_andStartsNewFamily() {
        RefreshToken token = refreshTokenService.createRefreshToken(user);

        assertNotNull(token.getRawToken());
        assertEquals(RefreshTokenService.hash(token.getRawToken()), token.getTokenHash());
        assertNotEquals(token.getRawToken(), token.getTokenHash());
        assertEquals(64, token.getTokenHash().length());
        assertNotNull(token.getFamilyId());
        assertFalse(token.getRevoked());
        verify(refreshTokenRepository, never()).deleteByUser(any());
        verify(familyRevoker, never()).revokeFamily(any());
    }

    @Test
    @DisplayName("two logins create two independent families")
    void twoLogins_createIndependentFamilies() {
        RefreshToken first = refreshTokenService.createRefreshToken(user);
        RefreshToken second = refreshTokenService.createRefreshToken(user);

        assertNotEquals(first.getFamilyId(), second.getFamilyId());
        assertNotEquals(first.getRawToken(), second.getRawToken());
        verify(refreshTokenRepository, never()).deleteByUser(any());
    }

    @Test
    @DisplayName("rotation revokes the presented token and keeps the family")
    void rotate_revokesOldToken_andReusesFamily() {
        String raw = "old-refresh-token";
        RefreshToken current = token(raw, "family-1", Instant.now().plus(1, ChronoUnit.DAYS), false);
        setId(current, 11L);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)))
                .thenReturn(Optional.of(current));
        when(refreshTokenRepository.consumeForRotation(eq(11L), any(Instant.class)))
                .thenReturn(1);

        RefreshToken rotated = refreshTokenService.rotateRefreshToken(raw);

        assertNotNull(rotated.getRawToken());
        assertEquals("family-1", rotated.getFamilyId());
        assertEquals(RefreshTokenService.hash(rotated.getRawToken()), rotated.getTokenHash());
        assertFalse(rotated.getRevoked());
        verify(refreshTokenRepository).consumeForRotation(eq(11L), any(Instant.class));
        verify(familyRevoker, never()).revokeFamily(any());
    }

    @Test
    @DisplayName("a lost rotation race cannot mint a second replacement")
    void concurrentRotation_loserIsTreatedAsReuse() {
        String raw = "racing-refresh-token";
        RefreshToken current = token(raw, "family-1", Instant.now().plus(1, ChronoUnit.DAYS), false);
        setId(current, 12L);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)))
                .thenReturn(Optional.of(current));
        // The other request already flipped revoked=false -> true.
        when(refreshTokenRepository.consumeForRotation(eq(12L), any(Instant.class)))
                .thenReturn(0);

        assertThrows(TokenException.class, () -> refreshTokenService.rotateRefreshToken(raw));

        verify(familyRevoker).revokeFamily("family-1");
        verify(refreshTokenRepository, never()).save(any(RefreshToken.class));
    }

    @Test
    @DisplayName("reusing a revoked token revokes the whole family")
    void reuseDetection_revokesFamily() {
        String raw = "stolen-refresh-token";
        RefreshToken revoked = token(raw, "family-1", Instant.now().plus(1, ChronoUnit.DAYS), true);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)))
                .thenReturn(Optional.of(revoked));

        assertThrows(TokenException.class, () -> refreshTokenService.rotateRefreshToken(raw));

        verify(familyRevoker).revokeFamily("family-1");
        verify(refreshTokenRepository, never()).save(any(RefreshToken.class));
    }

    @Test
    @DisplayName("an expired token is rejected and removed")
    void expiredToken_isRejected() {
        String raw = "expired-refresh-token";
        RefreshToken expired = token(raw, "family-1", Instant.now().minus(1, ChronoUnit.DAYS), false);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)))
                .thenReturn(Optional.of(expired));

        assertThrows(TokenException.class, () -> refreshTokenService.validateRefreshToken(raw));

        verify(refreshTokenRepository).delete(expired);
    }

    @Test
    @DisplayName("logout revokes the token and its family")
    void revokeToken_revokesFamily() {
        String raw = "logout-token";
        RefreshToken current = token(raw, "family-1", Instant.now().plus(1, ChronoUnit.DAYS), false);
        when(refreshTokenRepository.findByTokenHash(RefreshTokenService.hash(raw)))
                .thenReturn(Optional.of(current));

        refreshTokenService.revokeToken(raw);

        verify(familyRevoker).revokeFamily("family-1");
    }

    @Test
    @DisplayName("blank tokens are rejected before hitting the database")
    void blankToken_isRejected() {
        assertThrows(TokenException.class, () -> refreshTokenService.validateRefreshToken("  "));
        verify(refreshTokenRepository, never()).findByTokenHash(any());
    }

    private RefreshToken token(String raw, String familyId, Instant expiry, boolean revoked) {
        RefreshToken token = new RefreshToken();
        token.setUser(user);
        token.setTokenHash(RefreshTokenService.hash(raw));
        token.setFamilyId(familyId);
        token.setExpiryDate(expiry);
        token.setRevoked(revoked);
        token.setRawToken(raw);
        return token;
    }

    private static void setId(Object entity, Long id) {
        org.springframework.test.util.ReflectionTestUtils.setField(entity, "id", id);
    }
}
