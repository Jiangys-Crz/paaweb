package com.cwnupaa.backend.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.util.regex.Pattern;

@TableName("event_problem")
public class EventProblem {
    public static final Pattern BALLOON_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");

    @TableId(value = "relation_id", type = IdType.AUTO)
    private Long relationId;

    @TableField("board_id")
    private Long boardId;

    public Long getBoardId() { return boardId; }
    public void setBoardId(Long boardId) { this.boardId = boardId; }

    @TableField("event_id")
    private Long eventId;

    @TableField("display_id")
    private String displayId;

    private String sourceProblemId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceColor;

    private Boolean active;

    public String getSourceProblemId() { return sourceProblemId; }
    public void setSourceProblemId(String sourceProblemId) { this.sourceProblemId = sourceProblemId; }

    public String getSourceColor() { return sourceColor; }
    public void setSourceColor(String sourceColor) { this.sourceColor = sourceColor; }

    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }

    @TableField("problem")
    private String problem;

    @TableField("score")
    private Integer score;

    @TableField("time_limit")
    private Integer timeLimit;

    @TableField("memory_limit")
    private Integer memoryLimit;

    public Long getRelationId() {
        return relationId;
    }

    public void setRelationId(Long relationId) {
        this.relationId = relationId;
    }

    public Long getEventId() {
        return eventId;
    }

    public void setEventId(Long eventId) {
        this.eventId = eventId;
    }

    public String getDisplayId() {
        return displayId;
    }

    public void setDisplayId(String displayId) {
        this.displayId = displayId;
    }

    public String getProblem() {
        return problem;
    }

    public void setProblem(String problem) {
        this.problem = problem;
    }

    public Integer getScore() {
        return score;
    }

    public void setScore(Integer score) {
        this.score = score;
    }

    public Integer getTimeLimit() {
        return timeLimit;
    }

    public void setTimeLimit(Integer timeLimit) {
        this.timeLimit = timeLimit;
    }

    public Integer getMemoryLimit() {
        return memoryLimit;
    }

    public void setMemoryLimit(Integer memoryLimit) {
        this.memoryLimit = memoryLimit;
    }
}
