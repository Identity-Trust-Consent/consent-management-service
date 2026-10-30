package com.identityos.consent_management_service.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record NoticeTemplateResponse(
    int id, String publicId, String name, String code, int version, String status,
    int businessUnitId, String grantDescription, String revokeDescription,
    String reconsentDescription, String template, String defaultLanguage,
    List<String> supportedLanguages, Map<String, Object> translations,
    Map<String, String> legalDocuments, String creationType, String createdBy,
    OffsetDateTime publishedAt, OffsetDateTime createdAt, OffsetDateTime updatedAt,
    List<ConsentPurposeResponse> consentPurposes) {

  public record ConsentPurposeResponse(int consentPurposeId, BigDecimal consentDuration,
      List<ProcessingRuleResponse> processingRules) {}

  public record ProcessingRuleResponse(int id, String publicId, int processingPurposeId,
      boolean mandatory, boolean reconsentableByPrincipal, boolean revocableByPrincipal,
      BigDecimal retentionDuration) {}
}
