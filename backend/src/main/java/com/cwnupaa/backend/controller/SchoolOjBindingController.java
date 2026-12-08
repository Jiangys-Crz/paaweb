package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.SchoolOjBindingService;
import com.cwnupaa.backend.service.qqbot.HydroBotClient.HydroUnavailableException;
import com.cwnupaa.backend.utils.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SchoolOjBindingController {
    public record Binding(String uid) {}
    private final SchoolOjBindingService bindings;

    public SchoolOjBindingController(SchoolOjBindingService bindings) {
        this.bindings = bindings;
    }

    @PostMapping("/user/school-oj-binding/refresh")
    public Result<Binding> refresh(HttpServletRequest request) {
        Long userId = SecurityUtils.currentUserId(request);
        if (userId == null) return Result.error(401, "请先登录官网");
        try {
            return Result.success(new Binding(bindings.refresh(userId)));
        } catch (HydroUnavailableException e) {
            return Result.error(503, e.getMessage());
        } catch (IllegalStateException e) {
            return Result.error(409, "绑定暂未刷新，请稍后重试。");
        }
    }
}
