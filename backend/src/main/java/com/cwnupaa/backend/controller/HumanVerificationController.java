package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.service.HumanVerificationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/user/human-challenge")
public class HumanVerificationController {
    private final HumanVerificationService service;

    public HumanVerificationController(HumanVerificationService service) {
        this.service = service;
    }

    public record Request(String action, String mode) {}

    @PostMapping
    public ResponseEntity<Result<HumanVerificationService.Challenge>> issue(@RequestBody Request body, HttpServletRequest request)
            throws IOException {
        var challenge = service.issue(body.action(), body.mode(), request);
        Result<HumanVerificationService.Challenge> result = challenge == null
                ? Result.error("人机验证类型不正确") : Result.success(challenge);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
