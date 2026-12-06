package com.polyethene.polyhouse.user.service;

import com.polyethene.polyhouse.common.constant.ErrorCode;
import com.polyethene.polyhouse.common.constant.ProfileField;
import com.polyethene.polyhouse.common.constant.ProfileReviewStatus;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.config.JwtProperties;
import com.polyethene.polyhouse.mapper.ProfileModerationMapper;
import com.polyethene.polyhouse.mapper.UserMapper;
import com.polyethene.polyhouse.model.dto.ProfileDecisionDTO;
import com.polyethene.polyhouse.model.dto.ProfileResourceDTO;
import com.polyethene.polyhouse.model.dto.UsernameSubmissionDTO;
import com.polyethene.polyhouse.model.entity.ProfileFieldState;
import com.polyethene.polyhouse.model.entity.ProfileSubmission;
import com.polyethene.polyhouse.model.entity.User;
import com.polyethene.polyhouse.service.AuthRedisStore;
import com.polyethene.polyhouse.service.ProfileModerationService;
import com.polyethene.polyhouse.utils.JwtUtils;
import com.polyethene.polyhouse.utils.PasswordUtils;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 覆盖自定义登录账号先审后发的核心业务契约、冷却期、密码确认与并发冲突处理。 */
class UsernameModerationServiceTest {

    private static final String REQUEST_ID = "11111111-2222-4333-8444-555555555555";
    private static final String RAW_PASSWORD = "CurrentPassword123!";
    private static final String PASSWORD_HASH = PasswordUtils.hashPassword(RAW_PASSWORD);
    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-03T04:00:00Z");
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime NOW = LocalDateTime.ofInstant(FIXED_INSTANT, SHANGHAI);

    private UserMapper users;
    private ProfileModerationMapper records;
    private AuthRedisStore sessions;
    private JwtProperties jwt;
    private ProfileModerationService service;
    private String userToken;
    private String ownerToken;

    @BeforeEach
    void setUp() {
        users = mock(UserMapper.class);
        records = mock(ProfileModerationMapper.class);
        sessions = mock(AuthRedisStore.class);
        jwt = new JwtProperties();
        jwt.setSecret(Base64.getEncoder().encodeToString(Keys.secretKeyFor(SignatureAlgorithm.HS256).getEncoded()));
        jwt.setExpirationDays(7);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        Clock clock = Clock.fixed(FIXED_INSTANT, SHANGHAI);
        PlatformTransactionManager txManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };
        service = new ProfileModerationService(users, records, sessions, jwt, validator, redis, clock, txManager);
        userToken = JwtUtils.createToken(10L, UserRoleEnum.USER, "PC", jwt.signingKey(), FIXED_INSTANT, Duration.ofHours(1), 2L);
        ownerToken = JwtUtils.createToken(1L, UserRoleEnum.OWNER, "PC", jwt.signingKey(), FIXED_INSTANT, Duration.ofHours(1), 0L);
        when(sessions.isCurrentSession(any())).thenReturn(true);
    }

    @Test
    void dtoToStringRedactsCurrentPassword() {
        var dto = new UsernameSubmissionDTO(REQUEST_ID, "alice_2026", RAW_PASSWORD);
        assertThat(dto.toString()).doesNotContain(RAW_PASSWORD).contains("alice_2026");
    }

    @ParameterizedTest(name = "禁止申请系统保留号段：{0}")
    @ValueSource(strings = {"ph000001", "PH12345678", "ph999999999999999999"})
    void submitRejectsReservedSystemNumberRange(String reserved) {
        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, reserved, RAW_PASSWORD), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_PARAMETER);
        verify(users, never()).selectOne(any());
    }

    @Test
    void submitNormalizesUppercaseToLowercaseAndCreatesPendingSubmission() {
        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        when(records.byRequest(10L, REQUEST_ID)).thenReturn(null);
        when(records.lastApprovedAt(10L, ProfileField.USERNAME)).thenReturn(null);
        when(records.pending(10L, ProfileField.USERNAME)).thenReturn(List.of());
        when(records.used(eq(10L), eq(ProfileField.USERNAME), any(), any())).thenReturn(0L);
        when(records.usernameExists("alice_2026")).thenReturn(0L);
        when(records.pendingUsernameConflict(eq("alice_2026"), eq(10L), any())).thenReturn(0L);
        when(records.initialize(10L, ProfileField.USERNAME, false)).thenReturn(1);
        when(records.state(10L, ProfileField.USERNAME)).thenReturn(new ProfileFieldState(10L, ProfileField.USERNAME, 0L, null, false));
        when(records.advance(10L, ProfileField.USERNAME, 1L)).thenReturn(1);
        when(records.insert(any())).thenReturn(1);
        when(records.audit(anyLong(), eq(10L), eq(UserRoleEnum.USER), eq(10L), eq(ProfileField.USERNAME), anyLong(), eq("SUBMIT"), eq(1L), any(), any())).thenReturn(1);

        var result = service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "Alice_2026", RAW_PASSWORD), userToken);

        assertThat(result.kind()).isEqualTo(ProfileField.USERNAME);
        assertThat(result.status()).isEqualTo(ProfileReviewStatus.PENDING);
        assertThat(result.proposedValue()).isEqualTo("alice_2026");
        assertThat(result.remainingToday()).isEqualTo(1);
        ArgumentCaptor<ProfileSubmission> inserted = ArgumentCaptor.forClass(ProfileSubmission.class);
        verify(records).insert(inserted.capture());
        assertThat(inserted.getValue().proposedValue()).isEqualTo("alice_2026");
        assertThat(inserted.getValue().credentialVersion()).isEqualTo(2L);
    }

    @Test
    void submitRejectsOwnerAndWrongPasswordAndSameUsername() {
        User owner = activeUser(1L, "owner_main", UserRoleEnum.OWNER, 0L);
        when(users.selectOne(any())).thenReturn(owner);
        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "new_owner", RAW_PASSWORD), ownerToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);

        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "alice_2026", "WrongPassword!"), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_PARAMETER);
        verify(records, never()).byRequest(anyLong(), any());

        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "PH000008", RAW_PASSWORD), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_PARAMETER);
    }

    @ParameterizedTest(name = "冷却期边界：距上次通过 {0} 小时 -> 允许提交={1}")
    @CsvSource({
            "719, false",
            "720, true"
    })
    void submitEnforcesThirtyDayCooldownBoundary(long elapsedHours, boolean allowed) {
        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        when(records.lastApprovedAt(10L, ProfileField.USERNAME)).thenReturn(NOW.minusHours(elapsedHours));
        when(records.pending(10L, ProfileField.USERNAME)).thenReturn(List.of());
        when(records.used(eq(10L), eq(ProfileField.USERNAME), any(), any())).thenReturn(0L);
        when(records.usernameExists("alice_2026")).thenReturn(0L);
        when(records.pendingUsernameConflict(eq("alice_2026"), eq(10L), any())).thenReturn(0L);
        when(records.initialize(10L, ProfileField.USERNAME, false)).thenReturn(1);
        when(records.state(10L, ProfileField.USERNAME)).thenReturn(new ProfileFieldState(10L, ProfileField.USERNAME, 1L, 100L, true));
        when(records.advance(10L, ProfileField.USERNAME, 2L)).thenReturn(1);
        when(records.insert(any())).thenReturn(1);
        when(records.audit(anyLong(), any(), any(), eq(10L), eq(ProfileField.USERNAME), any(), eq("SUBMIT"), eq(2L), any(), any())).thenReturn(1);

        if (!allowed) {
            assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "alice_2026", RAW_PASSWORD), userToken))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(ErrorCode.CONFLICT);
        } else {
            var vo = service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "alice_2026", RAW_PASSWORD), userToken);
            assertThat(vo.status()).isEqualTo(ProfileReviewStatus.PENDING);
        }
    }

    @ParameterizedTest(name = "预检冲突场景：已有用户占用={0}，他人待审占用={1}，日额度已用={2} -> {3}")
    @CsvSource({
            "1, 0, 0, CONFLICT",
            "0, 1, 0, CONFLICT",
            "0, 0, 2, TOO_MANY_REQUESTS"
    })
    void submitPrechecksConflictsAndDailyQuota(long existingUsers, long pendingOthers, long usedToday, ErrorCode expected) {
        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        when(records.pending(10L, ProfileField.USERNAME)).thenReturn(List.of());
        when(records.used(eq(10L), eq(ProfileField.USERNAME), any(), any())).thenReturn(usedToday);
        when(records.usernameExists("alice_2026")).thenReturn(existingUsers);
        when(records.pendingUsernameConflict(eq("alice_2026"), eq(10L), any())).thenReturn(pendingOthers);

        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "alice_2026", RAW_PASSWORD), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
        verify(records, never()).insert(any());
    }

    @Test
    void submitHandlesIdempotentRetryAndDuplicatePendingProtection() throws Exception {
        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("alice_2026".getBytes(StandardCharsets.UTF_8)));
        var existing = new ProfileSubmission(99L, 10L, "ph000008", ProfileField.USERNAME, ProfileReviewStatus.PENDING,
                1L, REQUEST_ID, "alice_2026", hash, null, NOW.minusMinutes(1), NOW.plusDays(7), null, null, 2L);
        when(records.byRequest(10L, REQUEST_ID)).thenReturn(existing);
        when(records.used(eq(10L), eq(ProfileField.USERNAME), any(), any())).thenReturn(1L);

        var replay = service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "ALICE_2026", RAW_PASSWORD), userToken);
        assertThat(replay.id()).isEqualTo("99");
        assertThat(replay.remainingToday()).isEqualTo(1);
        verify(records, never()).insert(any());

        assertThatThrownBy(() -> service.submitUsername(new UsernameSubmissionDTO(REQUEST_ID, "bob_2026", RAW_PASSWORD), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void approveRevalidatesUnderLockAndMapsUniqueIndexCollisionToConflict() {
        User owner = activeUser(1L, "owner_main", UserRoleEnum.OWNER, 0L);
        User target = activeUser(10L, "ph000008", UserRoleEnum.USER, 2L);
        var pending = new ProfileSubmission(88L, 10L, "ph000008", ProfileField.USERNAME, ProfileReviewStatus.PENDING,
                1L, REQUEST_ID, "alice_2026", "hash", null, NOW.minusHours(1), NOW.plusDays(6), null, null, 2L);
        when(records.find(88L)).thenReturn(pending);
        when(users.selectById(1L)).thenReturn(owner);
        when(users.selectOne(any())).thenReturn(owner, target);
        when(records.locked(88L)).thenReturn(pending);
        when(records.initialize(10L, ProfileField.USERNAME, false)).thenReturn(1);
        when(records.state(10L, ProfileField.USERNAME)).thenReturn(new ProfileFieldState(10L, ProfileField.USERNAME, 1L, null, false));
        when(records.lastApprovedAt(10L, ProfileField.USERNAME)).thenReturn(null);
        when(records.usernameExistsExcluding("alice_2026", 10L)).thenReturn(0L);
        when(records.updatePublic(10L, ProfileField.USERNAME, "alice_2026"))
                .thenThrow(new DuplicateKeyException("uk_username duplicate"));

        assertThatThrownBy(() -> service.decide(new ProfileResourceDTO(88L), new ProfileDecisionDTO(1L, true, "通过账号修改审核"), ownerToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONFLICT);
        verify(sessions, never()).removeAllSessions(anyLong());
        verify(records, never()).setPendingAvatar(anyLong(), any(), anyInt());
    }

    @Test
    void mineReturnsUsernameQuotaAndActiveCooldownUntil() {
        User target = activeUser(10L, "alice_2026", UserRoleEnum.USER, 2L);
        when(users.selectOne(any())).thenReturn(target);
        when(records.used(eq(10L), any(), any(), any())).thenReturn(0L);
        when(records.recent(10L)).thenReturn(List.of());
        when(records.lastApprovedAt(10L, ProfileField.USERNAME)).thenReturn(NOW.minusDays(5));

        var status = service.mine(userToken);

        assertThat(status.usernameRemainingToday()).isEqualTo(2);
        assertThat(status.usernameCooldownUntil()).isEqualTo(NOW.plusDays(25));
    }

    @Test
    void imageAndDecideRejectRevokedSessionBeforeProbingSubmissionExistence() {
        // 已失效会话访问不存在的申请 ID 时，必须在 records.find() 之前先拦 401，绝不返 404 泄露存在性。
        when(sessions.isCurrentSession(any())).thenReturn(false);

        assertThatThrownBy(() -> service.image(new ProfileResourceDTO(999999L), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNAUTHORIZED);
        assertThatThrownBy(() -> service.decide(new ProfileResourceDTO(999999L), new ProfileDecisionDTO(1L, true, "ok"), ownerToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.UNAUTHORIZED);
        verify(records, never()).find(anyLong());

        // 会话有效但非 OWNER 调 decide 访问不存在的申请 ID 时，须在 find() 之前先拦 403。
        when(sessions.isCurrentSession(any())).thenReturn(true);
        User normalUser = activeUser(10L, "alice_2026", UserRoleEnum.USER, 2L);
        when(users.selectById(10L)).thenReturn(normalUser);
        assertThatThrownBy(() -> service.decide(new ProfileResourceDTO(999999L), new ProfileDecisionDTO(1L, true, "ok"), userToken))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);
        verify(records, never()).find(anyLong());
    }

    private static User activeUser(long id, String username, UserRoleEnum role, long credentialVersion) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setPasswordHash(PASSWORD_HASH);
        user.setNickname("旧昵称");
        user.setRole(role);
        user.setStatus(1);
        user.setDeleted(0);
        user.setCredentialVersion(credentialVersion);
        user.setPasswordChangeRequired(false);
        return user;
    }
}
