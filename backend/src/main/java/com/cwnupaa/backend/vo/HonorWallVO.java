package com.cwnupaa.backend.vo;

import java.time.LocalDate;

public class HonorWallVO {
    private String id;
    private String name;
    private String source;
    private Long termId;
    private String termName;
    private String awardName;
    private String levelName;
    private String levelType;
    private String rankType;
    private LocalDate awardDate;
    private Integer sortWeight;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public Long getTermId() { return termId; }
    public void setTermId(Long termId) { this.termId = termId; }
    public String getTermName() { return termName; }
    public void setTermName(String termName) { this.termName = termName; }

    public String getAwardName() { return awardName; }
    public void setAwardName(String awardName) { this.awardName = awardName; }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getLevelName() {
        return levelName;
    }

    public void setLevelName(String levelName) {
        this.levelName = levelName;
    }

    public String getLevelType() {
        return levelType;
    }

    public void setLevelType(String levelType) {
        this.levelType = levelType;
    }

    public String getRankType() {
        return rankType;
    }

    public void setRankType(String rankType) {
        this.rankType = rankType;
    }

    public LocalDate getAwardDate() {
        return awardDate;
    }

    public void setAwardDate(LocalDate awardDate) {
        this.awardDate = awardDate;
    }

    public Integer getSortWeight() {
        return sortWeight;
    }

    public void setSortWeight(Integer sortWeight) {
        this.sortWeight = sortWeight;
    }
}
