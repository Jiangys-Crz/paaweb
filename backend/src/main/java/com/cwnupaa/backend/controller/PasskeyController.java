package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.AccountSecurityService;
import com.cwnupaa.backend.service.SecurityAuditService;
import com.cwnupaa.backend.service.passkey.PasskeyService;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/user/passkeys")
public class PasskeyController {
    public record Finish(UUID flowId,JsonNode credential,String name) {}
    public record Name(String name) {}
    private final PasskeyService passkeys;
    private final AccountSecurityService sessions;
    private final SecurityAuditService audit;
    private final UserMapper users;
    private final UserController login;

    public PasskeyController(PasskeyService passkeys,AccountSecurityService sessions,SecurityAuditService audit,UserMapper users,UserController login) {
        this.passkeys=passkeys; this.sessions=sessions; this.audit=audit; this.users=users; this.login=login;
    }

    private static void checkOrigin(HttpServletRequest request) {
        String origin=request.getHeader("Origin");
        if (origin==null && "GET".equals(request.getMethod())) return;
        if (origin==null || !PasskeyService.ORIGINS.contains(origin)) throw new SecurityException();
    }

    private Users actor(HttpServletRequest request) {
        checkOrigin(request);
        Users actor=sessions.validateSession(request);
        if (!eligible(actor)) throw new SecurityException();
        return actor;
    }

    private static boolean eligible(Users user) {
        return user!=null && SecurityUtils.isAllowedRole(user.getRole()) && !"banned".equals(user.getAccountStatus());
    }

    @PostMapping("/register/options")
    public Result<PasskeyService.Options> registerOptions(HttpServletRequest request) throws Exception {
        Users user=actor(request);
        return Result.success(passkeys.beginRegistration(user,request.getSession(false).getId()));
    }

    @PostMapping("/register/finish")
    public Result<PasskeyService.Entry> register(@RequestBody Finish input,HttpServletRequest request) throws Exception {
        Users user=actor(request);
        return Result.success(passkeys.finishRegistration(user,request.getSession(false).getId(),input.flowId(),input.credential(),input.name()));
    }

    @PostMapping("/login/options")
    public Result<PasskeyService.Options> loginOptions(HttpServletRequest request) throws Exception {
        checkOrigin(request);
        return Result.success(passkeys.beginLogin(request.getSession(true).getId()));
    }

    @PostMapping("/login/finish")
    public Result<UserProfileVO> login(@RequestBody Finish input,HttpServletRequest request) throws Exception {
        checkOrigin(request);
        var session=request.getSession(false);
        if (session==null) return Result.error("请求已失效，请重新使用通行密钥登录");
        long id=passkeys.verifyLogin(session.getId(),input.flowId(),input.credential());
        var user=users.selectById(id);
        if (!eligible(user)) return Result.error("该账号目前无法登录");
        audit.record(id,id,"passkey_login",List.of("passkey"));
        return login.startProfileSession(user,request);
    }

    @GetMapping
    public Result<List<PasskeyService.Entry>> list(HttpServletRequest request) {
        return Result.success(passkeys.list(actor(request).getUserId()));
    }

    @PutMapping("/{id}")
    public Result<Void> rename(@PathVariable UUID id,@RequestBody Name name,HttpServletRequest request) {
        passkeys.rename(actor(request).getUserId(),id,name.name());
        return Result.success(null);
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable UUID id,HttpServletRequest request) {
        passkeys.delete(actor(request).getUserId(),id);
        return Result.success(null);
    }

    @ExceptionHandler(SecurityException.class)
    public Result<Void> forbidden() { return Result.error(403,"当前会话或来源无法执行此操作"); }

    @ExceptionHandler(Exception.class)
    public Result<Void> failed() { return Result.error("通行密钥操作未完成，请从官网重新发起"); }
}
