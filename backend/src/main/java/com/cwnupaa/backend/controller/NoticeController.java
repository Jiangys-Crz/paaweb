package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.dto.NoticeDTO;
import com.cwnupaa.backend.entity.FileRelation;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Notice;
import com.cwnupaa.backend.mapper.FileRelationMapper;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.NoticeMapper;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.service.FileAccessPolicy.PublicFileReferences;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.vo.NoticeVO;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/notice")
public class NoticeController {

    @Autowired
    private NoticeMapper noticeMapper;
    @Autowired
    private FileRelationMapper fileRelationMapper;
    @Autowired
    private FileSystemMapper fileMapper;
    @Autowired
    private FileAccessPolicy fileAccessPolicy;

    @GetMapping("/list")
    public Result<Page<NoticeVO>> list(@RequestParam(defaultValue = "1") Integer current, @RequestParam(defaultValue = "10") Integer size, @RequestParam(required = false) String type, @RequestParam(required = false) String keyword) {
        Page<Notice> page = new Page<>(SecurityUtils.normalizePage(current), SecurityUtils.clampPageSize(size));
        QueryWrapper<Notice> wrapper = new QueryWrapper<>();

        if (StringUtils.hasText(type) && !"all".equals(type)) {
            wrapper.eq("type", type);
        }

        if (StringUtils.hasText(keyword)) {
            wrapper.like("title", keyword);
        }

        wrapper.orderByDesc("create_time");

        noticeMapper.selectPage(page, wrapper);

        Page<NoticeVO> resultPage = new Page<>();
        BeanUtils.copyProperties(page, resultPage);
        resultPage.setRecords(withAttachments(page.getRecords()));

        return Result.success(resultPage);
    }

    @GetMapping("/detail/{id}")
    public Result<NoticeVO> detail(@PathVariable Long id, @RequestParam(defaultValue = "true") Boolean incrementView) {
        Notice notice = Boolean.TRUE.equals(incrementView) ? noticeMapper.incrementViewAndRead(id) : noticeMapper.selectById(id);
        if (notice == null) return Result.error("公告不存在");

        return Result.success(withAttachments(List.of(notice)).getFirst());
    }

    @PostMapping("/publish")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> publish(@RequestBody NoticeDTO dto, HttpServletRequest request) {
        if (SecurityUtils.currentUserId(request) == null) return Result.error("未登录或会话已失效");
        if (!hasManageNoticePermission(request)) return Result.error("权限不足，无法操作公告管理");
        if (dto == null) return Result.error("参数不能为空");
        if (!StringUtils.hasText(dto.getTitle()) || dto.getTitle().trim().length() > 200) return Result.error("标题不能为空且不能超过200字");
        if (!StringUtils.hasText(dto.getType())) return Result.error("公告类型不能为空");
        if (!StringUtils.hasText(dto.getPublisherName()) || dto.getPublisherName().trim().length() > 100) return Result.error("发布人不能为空且不能超过100字");
        PublicFileReferences previousFiles = null;
        if (dto.getInfoId() != null) {
            Notice previous = noticeMapper.selectOne(new QueryWrapper<Notice>().eq("info_id", dto.getInfoId()).last("FOR UPDATE"));
            if (previous == null) return Result.error("公告不存在");
            previousFiles = new PublicFileReferences(previous.getContent(),
                    fileAccessPolicy.linkedFileIds("notice", previous.getInfoId()), previous.getCoverFileId());
        }
        String fileError = fileAccessPolicy.validatePublicPublication(
                new PublicFileReferences(dto.getContent(), dto.getAttachmentIds(), dto.getCoverFileId()),
                previousFiles, SecurityUtils.currentUser(request));
        if (fileError != null) return Result.error(fileError);
        Notice notice = new Notice();
        BeanUtils.copyProperties(dto, notice);
        notice.setTitle(dto.getTitle().trim());
        notice.setPublisherName(dto.getPublisherName().trim());
        notice.setCreateTime(dto.getCreateTime() == null ? LocalDateTime.now() : dto.getCreateTime());

        if (dto.getInfoId() != null) {
            if (noticeMapper.updateById(notice) == 0) return Result.error("公告不存在");
            fileRelationMapper.delete(new QueryWrapper<FileRelation>().eq("biz_type", "notice").eq("business_id", dto.getInfoId()));
        } else {
            noticeMapper.insert(notice);
        }

        if (dto.getAttachmentIds() != null && !dto.getAttachmentIds().isEmpty()) {
            for (Long fileId : dto.getAttachmentIds()) {
                if (fileId == null) continue;
                FileRelation fr = new FileRelation();
                fr.setFileId(fileId);
                fr.setBizType("notice");
                fr.setBusinessId(notice.getInfoId());
                fileRelationMapper.insert(fr);
            }
        }
        return Result.success("发布成功");
    }

    @DeleteMapping("/delete/{id}")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> delete(@PathVariable Long id, HttpServletRequest request) {
        Long userId = SecurityUtils.currentUserId(request);
        if (userId == null) return Result.error("未登录或会话已失效");
        if (!hasManageNoticePermission(request)) return Result.error("权限不足，无法操作公告管理");
        if (noticeMapper.deleteById(id) == 0) return Result.error("公告不存在");
        fileRelationMapper.delete(new QueryWrapper<FileRelation>().eq("biz_type", "notice").eq("business_id", id));

        return Result.success("删除成功");
    }

    private List<NoticeVO> withAttachments(List<Notice> notices) {
        if (notices.isEmpty()) return List.of();
        List<FileRelation> relations = fileRelationMapper.selectList(new QueryWrapper<FileRelation>()
                .eq("biz_type", "notice").in("business_id", notices.stream().map(Notice::getInfoId).toList()));
        var relationsByNotice = relations.stream().collect(Collectors.groupingBy(FileRelation::getBusinessId));
        var fileIds = relations.stream().map(FileRelation::getFileId).distinct().toList();
        Map<Long, FileSystem> files = fileIds.isEmpty() ? Map.of() : fileMapper.selectBatchIds(fileIds).stream()
                .filter(file -> fileAccessPolicy.canAccess(file, null))
                .collect(Collectors.toMap(FileSystem::getFileId, Function.identity()));

        return notices.stream().map(notice -> {
            NoticeVO vo = new NoticeVO();
            BeanUtils.copyProperties(notice, vo);
            var linkedFiles = relationsByNotice.get(notice.getInfoId());
            if (linkedFiles != null) {
                vo.setAttachments(linkedFiles.stream().map(FileRelation::getFileId).distinct()
                        .filter(files::containsKey).map(files::get).toList());
            }
            return vo;
        }).toList();
    }

    private boolean hasManageNoticePermission(HttpServletRequest request) {
        return fileAccessPolicy.hasPermission(SecurityUtils.currentUser(request), "manage_notice");
    }
}
