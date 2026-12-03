package com.polyethene.polyhouse.model.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

/**
 * 自定义登录账号修改申请；提交后需屋主审核批准才会替换 sys_user.username。
 *
 * @param requestId       同一请求的防重 UUID，避免弱网重复扣减日额度
 * @param username        期望的新登录账号（4～32 位 ASCII 字母/数字/下划线，服务端统一转小写并禁止系统保留号段）
 * @param currentPassword 本人当前密码，用于二次确认操作者身份，不写入日志或持久化记录
 */
public record UsernameSubmissionDTO(
        @NotBlank @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        String requestId,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_]{4,32}")
        String username,
        @NotBlank @Size(min = 8, max = 72) @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        String currentPassword) {

    /** 统一拒绝多字节输入超过 BCrypt 72 字节上限，避免密码尾部被静默截断。 */
    @AssertTrue
    @JsonIgnore
    public boolean isWithinBcryptLimit() {
        return currentPassword == null || currentPassword.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    /** 覆盖 record 默认输出，确保任何日志或异常信息不泄露当前密码。 */
    @Override
    public String toString() {
        return "UsernameSubmissionDTO[requestId=" + requestId + ", username=" + username + ", credentials redacted]";
    }
}
