package com.cwnupaa.backend.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class IdentityReviewConfigDTO {
    private boolean enabled;
    private Boolean certificateEnabled;

    public boolean certificatesEnabled() { return !Boolean.FALSE.equals(certificateEnabled); }
    private String endpoint;
    private String model;
    private String apiKey;
    private boolean hasApiKey;
}
