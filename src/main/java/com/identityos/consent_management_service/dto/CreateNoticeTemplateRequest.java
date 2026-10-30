package com.identityos.consent_management_service.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Domain fields follow CMP BusinessProcess and its consent-purpose form state. */
public record CreateNoticeTemplateRequest(
    @NotBlank @Size(min = 3, max = 255) String name,
    @NotBlank @Size(max = 50) String code,
    @NotNull @Positive Integer businessUnitId,
    @NotBlank @Size(min = 8, max = 1000) String grantDescription,
    String revokeDescription,
    String reconsentDescription,
    @Pattern(regexp = "draft|published") String status,
    @Pattern(regexp = "default|processing-purpose-only|mandatory-non-mandatory-split") String template,
    String defaultLanguage,
    List<@NotBlank String> supportedLanguages,
    Map<String, Object> translations,
    Map<@NotBlank String, @NotBlank String> legalDocuments,
    @Size(max = 100) String creationType,
    List<@NotNull @Valid ConsentPurposeConfig> consentPurposes) {

  public record ConsentPurposeConfig(
      @NotNull @Positive Integer consentPurposeId,
      @NotBlank @Pattern(regexp = "until_purpose_met|custom_duration") String durationType,
      @Positive BigDecimal consentDuration,
      @Pattern(regexp = "minutes|hours|days|weeks|months|years") String durationUnit,
      @NotEmpty List<@NotNull @Valid ProcessingRule> processingRules) {}

  public record ProcessingRule(
      @NotNull @Positive Integer processingPurposeId,
      Boolean isMandatory,
      Boolean isReconsentable,
      Boolean isRevocable,
      @Positive BigDecimal retentionDurationValue,
      @Pattern(regexp = "days|weeks|months|years") String retentionDurationUnit) {
    public ProcessingRule {
      isMandatory = Boolean.TRUE.equals(isMandatory);
      isReconsentable = Boolean.TRUE.equals(isReconsentable);
      isRevocable = Boolean.TRUE.equals(isRevocable);
    }
  }
}
