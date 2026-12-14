package com.polyethene.polyhouse.controller;

import com.polyethene.polyhouse.common.annotation.RequireRole;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.common.result.Result;
import com.polyethene.polyhouse.model.dto.SessionTokenDTO;
import com.polyethene.polyhouse.model.dto.TrendPeriodBoardSyncDTO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardStatusVO;
import com.polyethene.polyhouse.model.vo.TrendPeriodBoardSyncVO;
import com.polyethene.polyhouse.service.TrendPeriodBoardService;
import com.polyethene.polyhouse.service.trend.TrendJobThrottle;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 屋主「官方周/月榜同步」发布台管理入口：
 * 类级限定 OWNER 身份，写触发入口额外标注 INSIDER 算力闸门；自动纳入 /api/manage/trend/* L2/L3 分级限流与请求体上限；
 * 所有管理响应一律 Cache-Control: no-store。
 */
@RestController
@RequestMapping("/api/manage/trend/period-boards")
@RequireRole(UserRoleEnum.OWNER)
public class TrendPeriodBoardController {
    private final TrendPeriodBoardService service;

    /** 仅委托周期榜业务服务，不接触持久实体或上游网络传输。 */
    public TrendPeriodBoardController(TrendPeriodBoardService service) {
        this.service = service;
    }

    /** 屋主只读查看最近周/月榜期号、解读复用统计、自动调度状态与补解读上限。 */
    @GetMapping("/status")
    public ResponseEntity<Result<TrendPeriodBoardStatusVO>> status(@Valid SessionTokenDTO session) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(service.status(session.token())));
    }

    /** 屋主手动立即采编当期官方周榜或月榜（同周期幂等防重，共享 10 元月预算硬锁）。 */
    @PostMapping("/sync")
    @RequireRole(UserRoleEnum.INSIDER)
    public ResponseEntity<Result<TrendPeriodBoardSyncVO>> sync(@Valid @RequestBody TrendPeriodBoardSyncDTO request,
                                                               @Valid SessionTokenDTO session) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(service.manualSync(request, session.token())));
    }

    /** 冷却或并发拒绝与既有任务/简报管理接口保持一致的 429 / Retry-After / no-store 语义。 */
    @ExceptionHandler(TrendJobThrottle.class)
    public ResponseEntity<Result<Void>> throttled(TrendJobThrottle failure) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfter()))
                .body(Result.failure(failure.getCode(), failure.getMessage()));
    }
}
