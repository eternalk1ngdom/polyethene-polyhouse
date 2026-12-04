package com.polyethene.polyhouse.model.vo;

import java.time.LocalDateTime;
import java.util.List;

/** 本人最多十条近期记录、各类当日额度与改名冷却截止时间，公开展示仍由 /me 提供。
 * @param submissions 最近申请，不包含他人内容
 * @param avatarRemainingToday 当日头像剩余提交数
 * @param nicknameRemainingToday 当日昵称剩余提交数
 * @param usernameRemainingToday 当日登录账号修改剩余提交数
 * @param usernameCooldownUntil 最近一次改名通过后的 30 天冷却截止时间（上海时区）；未处于冷却期时为 null
 */
public record ProfileStatusVO(List<ProfileSubmissionVO> submissions, int avatarRemainingToday,
        int nicknameRemainingToday, int usernameRemainingToday, LocalDateTime usernameCooldownUntil) { }
