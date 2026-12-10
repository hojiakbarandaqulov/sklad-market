package org.example.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@JsonIgnoreProperties(ignoreUnknown = true)
public class CompanySummaryResponse {
    private Long id;
    private Long ownerUserId;
    private String name;
    private String slug;
    private String logoPath;
}
