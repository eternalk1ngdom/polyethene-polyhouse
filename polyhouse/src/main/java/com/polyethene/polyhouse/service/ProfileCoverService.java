package com.polyethene.polyhouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.polyethene.polyhouse.common.constant.*;
import com.polyethene.polyhouse.common.exception.BusinessException;
import com.polyethene.polyhouse.common.security.SessionSecurity;
import com.polyethene.polyhouse.config.JwtProperties;
import com.polyethene.polyhouse.mapper.ProfileCoverMapper;
import com.polyethene.polyhouse.mapper.UserMapper;
import com.polyethene.polyhouse.model.dto.CoverPurchaseDTO;
import com.polyethene.polyhouse.model.entity.User;
import com.polyethene.polyhouse.model.vo.CoverCatalogVO;
import com.polyethene.polyhouse.model.vo.CoverCatalogVO.Item;
import com.polyethene.polyhouse.model.vo.UserProfileVO;
import com.polyethene.polyhouse.utils.JwtUtils;
import io.jsonwebtoken.JwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.List;

/** 用户行串行化成长、购买与佩戴；临时角色资格不登记成永久购买。 */
@Service
public class ProfileCoverService {
    private static final Logger log = LoggerFactory.getLogger(ProfileCoverService.class);
    private static final int PRICE = 10;
    private static final String VERSION = "1";
    private final UserMapper users;
    private final ProfileCoverMapper covers;
    private final AuthRedisStore sessions;
    private final JwtProperties jwt;
    private final Clock clock;

    /** 把会话复核和经济操作放在同一个账号行锁内。 */
    public ProfileCoverService(UserMapper users, ProfileCoverMapper covers, AuthRedisStore sessions,
                               JwtProperties jwt, Clock clock) {
        this.users = users;
        this.covers = covers;
        this.sessions = sessions;
        this.jwt = jwt;
        this.clock = clock;
    }

    private User lock(String token) {
        JwtUtils.TokenClaims claims;
        try {
            claims = JwtUtils.parseAndValidate(token, jwt.signingKey(), clock.instant());
        } catch (JwtException failure) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        } catch (IllegalArgumentException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
        User user;
        try {
            user = users.selectOne(new LambdaQueryWrapper<User>().eq(User::getId, claims.userId()).last("FOR UPDATE"));
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
        SessionSecurity.requireCurrent(user, claims.credentialVersion());
        SessionSecurity.requireFullAccess(user);
        if (!sessions.isCurrentSession(claims)) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        return user;
    }

    /** 目录同时纠正失效偏好，避免身份恢复后自动换回旧款。 */
    @Transactional(rollbackFor = Exception.class)
    public CoverCatalogVO catalog(String token) {
        try {
            return snapshot(lock(token));
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    /**
     * 无锁只读计算当前生效的官方卡面，供登录与 /api/auth/me 捎带首帧视觉提示。
     * 不加用户行锁、不改写偏好表，也不替代 /api/profile/covers 购买与佩戴写接口的权威资格校验。
     */
    public String resolveEquippedCover(long userId, UserRoleEnum role, long experience) {
        if (userId <= 0 || role == null || experience < 0) return "window";
        String saved = covers.selected(userId);
        if (saved == null || "window".equals(saved)) return "window";
        boolean privileged = isPrivileged(role);
        if ("koi".equals(saved)) {
            return (privileged || experience >= UserGrowthRules.experienceForLevel(3)) ? "koi" : "window";
        }
        if ("astrolabe".equals(saved)) {
            return (privileged || covers.hasAstrolabe(userId) > 0) ? "astrolabe" : "window";
        }
        return "window";
    }

    /**
     * 为已核验资料安全附带官方卡面视觉提示。
     * 临时凭据保持不附带；若底层环境尚未建卡面表或只读异常，仅记调试日志并原样返回，不阻断认证主链路。
     */
    public UserProfileVO attachEquippedCoverHint(UserProfileVO profile) {
        if (profile == null || profile.passwordChangeRequired() || profile.equippedCover() != null) {
            return profile;
        }
        try {
            long userId = Long.parseLong(profile.id());
            long experience = Long.parseLong(profile.experience());
            return profile.withEquippedCover(resolveEquippedCover(userId, profile.role(), experience));
        } catch (DataAccessException | IllegalArgumentException failure) {
            log.debug("跳过附带官方卡面视觉提示，保留原资料响应: userId={}", profile.id(), failure);
            return profile;
        }
    }

    private CoverCatalogVO snapshot(User user) {
        var items = options(user, covers.hasAstrolabe(user.getId()) > 0);
        String saved = covers.selected(user.getId());
        String equipped = items.stream().filter(Item::available).map(Item::key)
                .filter(key -> key.equals(saved)).findFirst().orElse("window");
        if (saved != null && !equipped.equals(saved)) covers.equip(user.getId(), equipped);
        return new CoverCatalogVO(user.getId().toString(), user.getCoins().toString(), equipped, VERSION, items);
    }

    static List<Item> options(User user, boolean purchased) {
        boolean privileged = isPrivileged(user.getRole());
        long missing = Math.max(0, UserGrowthRules.experienceForLevel(3) - user.getExperience());
        String brass = purchased ? "purchased" : privileged ? "role" : "coins";
        String koi = missing == 0 ? "level" : privileged ? "role" : "levelRequired";
        return List.of(new Item("window", "default", 0, 0), new Item("astrolabe", brass, PRICE, 0),
                new Item("koi", koi, 0, missing));
    }

    private static boolean isPrivileged(UserRoleEnum role) {
        return role == UserRoleEnum.INSIDER || role == UserRoleEnum.OWNER;
    }

    /** 重试已购或身份开放的星盘直接返回，不产生第二笔支出。 */
    @Transactional(rollbackFor = Exception.class)
    public CoverCatalogVO purchase(String token, CoverPurchaseDTO request) {
        try {
            User user = lock(token);
            if (!"astrolabe".equals(request.coverKey())) throw new BusinessException(ErrorCode.INVALID_PARAMETER);
            var before = snapshot(user);
            if (item(before, "astrolabe").available()) return before;
            if (!VERSION.equals(request.quoteVersion())) throw new BusinessException(ErrorCode.COVER_QUOTE_CHANGED);
            if (covers.debit(user.getId(), PRICE) != 1) throw new BusinessException(ErrorCode.COVER_COINS_INSUFFICIENT);
            covers.recordPurchase(user.getId(), PRICE);
            user.setCoins(user.getCoins() - PRICE);
            return snapshot(user);
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    /** 所有客户端包括旧页面都必须重新通过当前的佩戴资格。 */
    @Transactional(rollbackFor = Exception.class)
    public CoverCatalogVO equip(String token, String key) {
        try {
            User user = lock(token);
            var before = snapshot(user);
            if (!item(before, key).available()) throw new BusinessException(ErrorCode.FORBIDDEN);
            if (!before.equipped().equals(key)) covers.equip(user.getId(), key);
            return snapshot(user);
        } catch (DataAccessException failure) {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    private static Item item(CoverCatalogVO catalog, String key) {
        return catalog.covers().stream().filter(entry -> entry.key().equals(key)).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_PARAMETER));
    }
}
