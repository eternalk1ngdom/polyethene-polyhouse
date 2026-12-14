package com.polyethene.polyhouse.controller;

import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.result.Result;
import com.polyethene.polyhouse.model.dto.SessionTokenDTO;
import com.polyethene.polyhouse.model.dto.TrendModerationDecisionDTO;
import com.polyethene.polyhouse.model.dto.TrendModerationQueryDTO;
import com.polyethene.polyhouse.model.vo.TrendModerationDecisionVO;
import com.polyethene.polyhouse.model.vo.TrendModerationListVO;
import com.polyethene.polyhouse.model.vo.TrendModerationScanVO;
import com.polyethene.polyhouse.service.TrendModerationService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 屋主「内容治理」管理入口：
 * 类级严格限定 OWNER 角色，自动纳入 /api/manage/trend/** 安全限流与请求体上限；
 * 所有管理响应一律 Cache-Control: no-store，绝不触发任何外部 AI 计费调用。
 */
@RestController
@RequestMapping("/api/manage/trend/moderation")
@RequireRole(UserRoleEnum.OWNER)
public class TrendModerationController {
    private final TrendModerationService moderationService;

    /** 仅委托内容治理服务，不直接操作底层持久实体。 */
    public TrendModerationController(TrendModerationService moderationService) {
        this.moderationService = moderationService;
    }

    /** 屋主分页查询待核查 / 已屏蔽 / 已放行队列与三态计数。 */
    @GetMapping
    public ResponseEntity<Result<TrendModerationListVO>> list(@Valid @ModelAttribute TrendModerationQueryDTO query,
                                                              @Valid SessionTokenDTO session) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(moderationService.list(query, session.token())));
    }

    /** 屋主执行屏蔽隐藏（BLOCK）、保留放行（APPROVE）或取消屏蔽（UNBLOCK）决定。 */
    @PostMapping("/decision")
    public ResponseEntity<Result<TrendModerationDecisionVO>> decide(@Valid @RequestBody TrendModerationDecisionDTO request,
                                                                    @Valid SessionTokenDTO session) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(moderationService.decide(request, session.token())));
    }

    /** 屋主一键扫描存量项目目录，仅将命中的未处理仓库送入待核查队列（0 元、零删数据）。 */
    @PostMapping("/scan-existing")
    public ResponseEntity<Result<TrendModerationScanVO>> scanExisting(@Valid SessionTokenDTO session) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(moderationService.scanExisting(session.token())));
    }
}
