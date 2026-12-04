package com.polyethene.polyhouse.model.dto;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.polyethene.polyhouse.common.constant.*;
import jakarta.validation.constraints.*;
import com.polyethene.polyhouse.utils.AvatarImageUtils;
/** 历史保留或下架必须精确匹配当前展示，避免旧清单处置新内容。
 * @param kind 仅 NICKNAME/AVATAR
 * @param expectedVersion 管理列表中的字段版本
 * @param expectedValue 当前显示内容；默认头像允许 null，不是客户端要更新的新值
 * @param action KEEP 确认历史、TAKEDOWN 下架
 * @param reason 必填必要原因
 */
public record ProfilePublicChangeDTO(@NotNull ProfileField kind, @NotNull @PositiveOrZero Long expectedVersion,
        @Size(max=AvatarImageUtils.MAX_BASE64_LENGTH + 23) String expectedValue, @NotNull ProfilePublicAction action,
        @NotBlank @Size(max=200) String reason) {
    /** 登录账号属于认证凭证，禁止通过公开资料下架接口回退或覆盖。 */
    @AssertTrue @JsonIgnore public boolean isPublishableKind() { return kind != ProfileField.USERNAME; }
}
