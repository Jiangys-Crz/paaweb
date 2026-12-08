package com.cwnupaa.backend.entity;

import com.baomidou.mybatisplus.annotation.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("external_board")
public class ExternalBoard {
    @TableId(type = IdType.AUTO)
    private Long boardId;
    private Long eventId;
    private String type;
    private Integer isTeam;
    private Integer scorePrecision;
    private String name;
    private String season;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String practiceUrl;
    private String overallGroupName;
    @TableField("is_external_open")
    private Boolean externalOpen;
    @TableField("is_unfrozen")
    private Boolean unfrozen;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime actualStartTime;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime actualEndTime;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime freezeTime;
    private String medalConfig;
    private String organizationDisplay;
    private Boolean resolverEnabled;
    private Boolean resolverSingleStep;
    private Double resolverSpeed;
    private String resolverSettings;
    private String resolverPasswordHash;

    public Event toStandaloneEvent() {
        Event event = new Event();
        event.setName(name);
        event.setType(type);
        event.setIsTeam(isTeam);
        event.setExternalBoardScorePrecision(scorePrecision);
        event.setStatus(1);
        event.setEventStart(actualStartTime);
        event.setEventEnd(actualEndTime);
        event.setActualStartTime(actualStartTime);
        event.setActualEndTime(actualEndTime);
        event.setFreezeTime(freezeTime);
        event.setExternalOpen(externalOpen);
        event.setUnfrozen(unfrozen);
        event.setMedalConfig(medalConfig);
        return event;
    }
}
