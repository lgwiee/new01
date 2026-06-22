package com.smartrecruit.match.feign;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.feign.dto.UserDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "user-service", path = "/api/user")
public interface UserFeignClient {

    @GetMapping("/{id}")
    Result<UserDTO> getUserById(@PathVariable("id") Long id);
}
