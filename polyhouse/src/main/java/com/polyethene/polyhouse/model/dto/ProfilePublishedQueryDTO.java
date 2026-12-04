package com.polyethene.polyhouse.model.dto;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.polyethene.polyhouse.common.constant.ProfileField;
import jakarta.validation.constraints.*;
/** 历史公开资料清点，不把未核对的旧内容自动标为批准；登录账号不进入公开资料清点。
 * @param page 页码
 * @param pageSize 最多 50 行
 * @param kind 一次查询一个明确资料字段（仅 NICKNAME/AVATAR）
 * @param unverifiedOnly true 仅查看未核对内容
 */
public record ProfilePublishedQueryDTO(@Min(1) @Max(10000) Integer page, @Min(1) @Max(50) Integer pageSize,
        ProfileField kind, Boolean unverifiedOnly) {
    /** 默认先清点头像，提供显式开关查看已发布内容。 */
    public ProfilePublishedQueryDTO { page=page==null?1:page;pageSize=pageSize==null?20:pageSize;
        kind=kind==null?ProfileField.AVATAR:kind;unverifiedOnly=unverifiedOnly==null?true:unverifiedOnly; }
    /** 登录账号属于认证凭证，禁止纳入已公开资料下架清点列表。 */
    @AssertTrue @JsonIgnore public boolean isPublishableKind() { return kind != ProfileField.USERNAME; }
}
