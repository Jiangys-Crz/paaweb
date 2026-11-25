package com.cwnupaa.backend.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class IdentityReviewConfigDTO {
    private boolean enabled;
    private String endpoint;
    private String model;
    private String apiKey;
    private boolean hasApiKey;
}
