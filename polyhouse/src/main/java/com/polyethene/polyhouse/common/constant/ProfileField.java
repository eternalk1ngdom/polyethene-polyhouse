package com.polyethene.polyhouse.common.constant;

/** 资料字段白名单，不开放通用用户更新接口。 */
public enum ProfileField {
    /** 昵称内容与头像完全独立审批。 */
    NICKNAME,
    /** 只接收裁剪后小图，不接收 URL 或路径。 */
    AVATAR,
    /** 自定义登录账号先审后发；仅允许非屋主在线申请，且不进入公开资料下架列表。 */
    USERNAME
}
