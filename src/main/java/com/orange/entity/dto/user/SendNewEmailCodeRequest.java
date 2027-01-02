package com.orange.entity.dto.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/** 换绑时只提交新邮箱，原邮箱由服务端按登录用户查询。 */
public record SendNewEmailCodeRequest(
        @NotBlank(message = "新邮箱不能为空") @Email(message = "新邮箱格式不正确") String email) {
}
