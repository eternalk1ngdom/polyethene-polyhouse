package com.polyethene.polyhouse.user.service;

import com.polyethene.polyhouse.common.constant.UserGrowthRules;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.config.JwtProperties;
import com.polyethene.polyhouse.mapper.ProfileCoverMapper;
import com.polyethene.polyhouse.mapper.UserMapper;
import com.polyethene.polyhouse.model.vo.UserProfileVO;
import com.polyethene.polyhouse.service.AuthRedisStore;
import com.polyethene.polyhouse.service.ProfileCoverService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 校验无锁只读官方卡面提示的资格规则、只读无写边界与降级容错。 */
@ExtendWith(MockitoExtension.class)
class ProfileCoverHintServiceTest {

    @Mock
    private UserMapper users;
    @Mock
    private ProfileCoverMapper covers;
    @Mock
    private AuthRedisStore sessions;

    private ProfileCoverService service;

    @BeforeEach
    void setUp() {
        service = new ProfileCoverService(users, covers, sessions, new JwtProperties(),
                Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("eligibilityCases")
    void shouldResolveEquippedCoverStrictlyByCurrentEligibilityWithoutLockOrWrite(
            String label, UserRoleEnum role, long experience, String saved, int purchasedCount, String expected) {
        when(covers.selected(42L)).thenReturn(saved);
        lenient().when(covers.hasAstrolabe(42L)).thenReturn(purchasedCount);

        String resolved = service.resolveEquippedCover(42L, role, experience);

        assertThat(resolved).isEqualTo(expected);
        // 只读视觉提示绝不锁用户行、绝不回写偏好表，也不触碰 Redis。
        verifyNoInteractions(users, sessions);
        verify(covers, never()).equip(anyLong(), anyString());
    }

    private static Stream<Arguments> eligibilityCases() {
        long lv3 = UserGrowthRules.experienceForLevel(3);
        return Stream.of(
                Arguments.of("未设置偏好时返回默认 window", UserRoleEnum.USER, 0L, null, 0, "window"),
                Arguments.of("已选 window 直接返回 window", UserRoleEnum.USER, 0L, "window", 0, "window"),
                Arguments.of("普通 USER 等级不足时 koi 静默回退 window", UserRoleEnum.USER, lv3 - 1, "koi", 0, "window"),
                Arguments.of("普通 USER 达到 Lv.3 保留 koi", UserRoleEnum.USER, lv3, "koi", 0, "koi"),
                Arguments.of("INSIDER 无需 Lv.3 即可保留 koi", UserRoleEnum.INSIDER, 0L, "koi", 0, "koi"),
                Arguments.of("OWNER 无需 Lv.3 即可保留 koi", UserRoleEnum.OWNER, 0L, "koi", 0, "koi"),
                Arguments.of("ADMIN 不享有高阶特权，等级不足时 koi 回退 window", UserRoleEnum.ADMIN, 0L, "koi", 0, "window"),
                Arguments.of("普通 USER 未购买 astrolabe 时回退 window", UserRoleEnum.USER, 0L, "astrolabe", 0, "window"),
                Arguments.of("普通 USER 已购买 astrolabe 保留 astrolabe", UserRoleEnum.USER, 0L, "astrolabe", 1, "astrolabe"),
                Arguments.of("INSIDER 降权前未购买也可保留 astrolabe", UserRoleEnum.INSIDER, 0L, "astrolabe", 0, "astrolabe"),
                Arguments.of("OWNER 未购买也可保留 astrolabe", UserRoleEnum.OWNER, 0L, "astrolabe", 0, "astrolabe"),
                Arguments.of("ADMIN 未购买 astrolabe 时回退 window", UserRoleEnum.ADMIN, 0L, "astrolabe", 0, "window"),
                Arguments.of("历史异常卡面值安全回退 window", UserRoleEnum.OWNER, lv3, "legacy_unknown", 1, "window")
        );
    }

    @Test
    void shouldSkipTemporaryCredentialAndFallbackGracefullyOnDatabaseFailure() {
        UserProfileVO initial = new UserProfileVO("42", "alice", "居民", null,
                UserRoleEnum.USER, "0", 1, "0", true);
        assertThat(service.attachEquippedCoverHint(initial).equippedCover()).isNull();
        verifyNoInteractions(covers);

        UserProfileVO normal = new UserProfileVO("42", "alice", "居民", null,
                UserRoleEnum.USER, "0", 1, "0", false);
        when(covers.selected(42L)).thenThrow(new DataAccessResourceFailureException("table-not-migrated"));
        UserProfileVO degraded = service.attachEquippedCoverHint(normal);
        assertThat(degraded.equippedCover()).isNull();
        assertThat(degraded.id()).isEqualTo("42");
    }

    @Test
    void shouldAttachResolvedCoverHintWithoutExtraPurchaseLookupForWindowOrKoi() {
        UserProfileVO normal = new UserProfileVO("42", "alice", "居民", null,
                UserRoleEnum.USER, Long.toString(UserGrowthRules.experienceForLevel(3)), 3, "0", false);
        when(covers.selected(42L)).thenReturn("koi");

        UserProfileVO enriched = service.attachEquippedCoverHint(normal);

        assertThat(enriched.equippedCover()).isEqualTo("koi");
        verify(covers, never()).hasAstrolabe(anyLong());
    }

    @Test
    void shouldEnrichAuthControllerMeResponseWhenCoverServiceIsProvided() {
        UserProfileVO normal = new UserProfileVO("42", "alice", "居民", null,
                UserRoleEnum.OWNER, "0", 1, "0", false);
        when(covers.selected(42L)).thenReturn("astrolabe");
        var controller = new com.polyethene.polyhouse.controller.AuthController(
                org.mockito.Mockito.mock(com.polyethene.polyhouse.service.AuthService.class),
                new org.springframework.beans.factory.ObjectProvider<>() {
                    @Override public ProfileCoverService getObject(Object... args) { return service; }
                    @Override public ProfileCoverService getIfAvailable() { return service; }
                    @Override public ProfileCoverService getIfUnique() { return service; }
                    @Override public ProfileCoverService getObject() { return service; }
                });

        var result = controller.me(new com.polyethene.polyhouse.model.dto.CurrentUserDTO(normal));

        assertThat(result.getData().equippedCover()).isEqualTo("astrolabe");
    }
}
