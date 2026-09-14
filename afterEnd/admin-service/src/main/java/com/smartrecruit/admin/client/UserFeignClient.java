package com.smartrecruit.admin.client;

import com.smartrecruit.admin.dto.UserStatusRequest;
import com.smartrecruit.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/**
 * 调用 user-service，取用户列表并转发管理动作。
 *
 * <p>管理端不自己操作 sys_user 表，即使 admin-service 和 user-service 连的是
 * 同一个库——用户状态、删除的校验规则属于 user-service 的职责，
 * 绕过去直连表会让同一份业务规则散落两处。
 */
@FeignClient(name = "user-service")
public interface UserFeignClient {

    @GetMapping("/api/user/list")
    Result<List<Map<String, Object>>> list();

    @PutMapping("/api/user/{id}/blacklist")
    Result<Void> updateStatus(@PathVariable("id") Long id, @RequestBody UserStatusRequest request);
}
