package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.dto.NoticeDTO;
import com.cwnupaa.backend.entity.Notice;
import com.cwnupaa.backend.mapper.FileRelationMapper;
import com.cwnupaa.backend.mapper.NoticeMapper;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.service.FileAccessPolicy.PublicFileReferences;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class NoticeAttachmentLifecycleTests {
    @Test
    void editingADeletedNoticeDoesNotCreateAttachmentRelations() {
        NoticeController controller = new NoticeController();
        NoticeMapper notices = mock(NoticeMapper.class);
        FileRelationMapper relations = mock(FileRelationMapper.class);
        FileAccessPolicy files = mock(FileAccessPolicy.class);
        ReflectionTestUtils.setField(controller, "noticeMapper", notices);
        ReflectionTestUtils.setField(controller, "fileRelationMapper", relations);
        ReflectionTestUtils.setField(controller, "fileAccessPolicy", files);
        UserProfileVO editor = new UserProfileVO();
        editor.setUserId(1L);
        when(files.hasPermission(editor, "manage_notice")).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("user", editor);
        NoticeDTO dto = new NoticeDTO();
        dto.setInfoId(10L);
        dto.setTitle("测试公告");
        dto.setPublisherName("协会");
        dto.setType("notice");
        dto.setAttachmentIds(List.of(15L));

        assertThat(controller.publish(dto, request).getMsg()).contains("公告不存在");
        verifyNoInteractions(relations);
    }

    @Test
    void editingUsesOnlyTheFilesFromTheLockedNoticeBeforeReplacingAttachments() {
        NoticeController controller = new NoticeController();
        NoticeMapper notices = mock(NoticeMapper.class);
        FileRelationMapper relations = mock(FileRelationMapper.class);
        FileAccessPolicy files = mock(FileAccessPolicy.class);
        ReflectionTestUtils.setField(controller, "noticeMapper", notices);
        ReflectionTestUtils.setField(controller, "fileRelationMapper", relations);
        ReflectionTestUtils.setField(controller, "fileAccessPolicy", files);
        UserProfileVO editor = new UserProfileVO();
        editor.setUserId(1L);
        when(files.hasPermission(editor, "manage_notice")).thenReturn(true);
        Notice previous = new Notice();
        previous.setInfoId(10L);
        previous.setCoverFileId(12L);
        previous.setContent("![旧图片](/api/file/image/13)");
        when(notices.selectOne(any())).thenAnswer(invocation -> {
            QueryWrapper<Notice> query = invocation.getArgument(0);
            assertThat(query.getSqlSegment()).endsWith("FOR UPDATE");
            assertThat(query.getParamNameValuePairs().values()).containsExactly(10L);
            return previous;
        });
        when(notices.updateById(any(Notice.class))).thenReturn(1);
        when(files.linkedFileIds("notice", 10L)).thenReturn(List.of(15L));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("user", editor);
        NoticeDTO dto = new NoticeDTO();
        dto.setInfoId(10L);
        dto.setTitle("测试公告");
        dto.setPublisherName("协会");
        dto.setType("notice");
        dto.setCoverFileId(12L);
        dto.setContent("![新说明](/api/file/image/13)");
        dto.setAttachmentIds(List.of(15L));

        assertThat(controller.publish(dto, request).getCode()).isEqualTo(200);
        var order = inOrder(notices, files, relations);
        order.verify(notices).selectOne(any());
        order.verify(files).linkedFileIds("notice", 10L);
        order.verify(files).validatePublicPublication(new PublicFileReferences(dto.getContent(), List.of(15L), 12L),
                new PublicFileReferences(previous.getContent(), List.of(15L), 12L), editor);
        order.verify(notices).updateById(any(Notice.class));
        order.verify(relations).delete(any());
    }
}
