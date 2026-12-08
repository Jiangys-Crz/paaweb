package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.SysIntro;
import com.cwnupaa.backend.mapper.SysIntroMapper;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.service.FileAccessPolicy.PublicFileReferences;
import com.cwnupaa.backend.service.SystemConfigService;
import com.cwnupaa.backend.utils.SecurityUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/intro")
public class SysIntroController {

    @Autowired
    private FileAccessPolicy fileAccessPolicy;

    @Autowired
    private SysIntroMapper sysIntroMapper;

    @GetMapping("/{category}")
    public Result getIntro(@PathVariable String category) {
        if (SystemConfigService.isPrivateCategory(category)) {
            return Result.error("敏感配置不可通过公开接口读取");
        }
        QueryWrapper<SysIntro> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("category", category);
        SysIntro intro = sysIntroMapper.selectOne(queryWrapper);
        return Result.success(intro);
    }

    @PostMapping("/update")
    @Transactional(rollbackFor = Exception.class)
    public Result updateIntro(@RequestBody SysIntro intro, jakarta.servlet.http.HttpServletRequest request) {
        com.cwnupaa.backend.vo.UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }
        
        if (intro == null || intro.getCategory() == null) {
            return Result.error("分类不能为空");
        }
        if (SystemConfigService.isPrivateCategory(intro.getCategory())) {
            return Result.error("请通过系统配置专用接口保存敏感配置");
        }

        sysIntroMapper.lockPublicCategory(intro.getCategory());
        SysIntro previous = sysIntroMapper.selectOne(new QueryWrapper<SysIntro>()
                .eq("category", intro.getCategory()).last("FOR UPDATE"));
        String fileError = fileAccessPolicy.validatePublicPublication(new PublicFileReferences(intro.getContent(), null, null),
                previous == null ? null : new PublicFileReferences(previous.getContent(), null, null), user);
        if (fileError != null) return Result.error(fileError);
        intro.setUpdateTime(LocalDateTime.now());

        if (previous == null) {
            intro.setIntroId(null);
            sysIntroMapper.insert(intro);
        } else {
            intro.setIntroId(previous.getIntroId());
            sysIntroMapper.updateById(intro);
        }
        return Result.success("保存成功");
    }
}
