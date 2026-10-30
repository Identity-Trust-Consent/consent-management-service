package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.dto.CreateNoticeTemplateRequest.*;
import com.identityos.consent_management_service.web.ApiException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DurationConversionTests {
  @Test void minutesPreserveFractionalHours() {
    var result = NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "custom_duration", new BigDecimal("15"), "minutes", List.of()));
    assertEquals(0, result.compareTo(new BigDecimal("0.25")));
  }
  @Test void cmpMonthAndYearConversionsArePreserved() {
    assertEquals(0, NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "custom_duration", BigDecimal.ONE, "months", List.of())).compareTo(new BigDecimal("720")));
    assertEquals(0, NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "custom_duration", BigDecimal.ONE, "years", List.of())).compareTo(new BigDecimal("8760")));
  }
  @Test void purposeMetUsesNullAndRejectsConflictingDuration() {
    assertNull(NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "until_purpose_met", null, null, List.of())));
    assertThrows(ApiException.class, () -> NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "until_purpose_met", BigDecimal.ONE, "days", List.of())));
  }
  @Test void retentionUsesIntegerHoursAndRejectsOverflowOrFractionalHours() {
    assertEquals(8760, NoticeTemplateService.retentionHours(new ProcessingRule(1, false, false, true, BigDecimal.ONE, "years")));
    assertThrows(ApiException.class, () -> NoticeTemplateService.retentionHours(new ProcessingRule(1, false, false, true, new BigDecimal("0.01"), "days")));
    assertThrows(ApiException.class, () -> NoticeTemplateService.retentionHours(new ProcessingRule(1, false, false, true, new BigDecimal("999999999999"), "years")));
  }
  @Test void customDurationAndRetentionRequireUnits() {
    assertThrows(ApiException.class, () -> NoticeTemplateService.consentHours(new ConsentPurposeConfig(1, "custom_duration", BigDecimal.ONE, null, List.of())));
    assertThrows(ApiException.class, () -> NoticeTemplateService.retentionHours(new ProcessingRule(1, false, false, true, BigDecimal.ONE, null)));
  }
}
