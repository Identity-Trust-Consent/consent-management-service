package com.identityos.consent_management_service.service;

import java.util.*;
import java.time.Instant;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.web.ApiException;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class GuardianEmailVerificationFlowTests {
  @Test void submittedGuardianEvidenceRequiresServiceAuthentication() {
    var repo=mock(ElementRepository.class);
    var service=new RegistrationNoticeService(repo,mock(NoticeAuditService.class),mock(GuardianEmailOtpService.class));
    ReflectionTestUtils.setField(service,"guardianServiceSecret","a".repeat(32));
    for(String secret:List.of("","wrong-secret")) {
      assertThrows(ApiException.class,()->service.decideWithVerifiedGuardian("notice","token","accepted",List.of(1),secret,
          "Parent","parent@example.test","1980-01-01","parent",true));
    }
    verifyNoInteractions(repo);
  }
  @Test void verifiesEmailWithoutDobButStillRequiresDobForGuardianConsent() throws Exception {
    var repo=mock(ElementRepository.class);
    var otp=mock(GuardianEmailOtpService.class);
    var jdbc=mock(JdbcTemplate.class);
    when(repo.jdbc()).thenReturn(jdbc);
    String id=UUID.randomUUID().toString(),token="a".repeat(43);
    String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    when(repo.rows(anyString(),eq(id))).thenReturn(List.of(Map.of("id",1,"forMinor",true,"status","pending",
        "linkExpiresAt",Instant.now().plusSeconds(600).toString(),
        "noticeConfig",Map.of("source","catalogue_registration","tokenHash",hash))));
    var service=new RegistrationNoticeService(repo,mock(NoticeAuditService.class),otp);
    ReflectionTestUtils.setField(service,"guardianDemoEnabled",true);
    assertEquals(true,service.verifyGuardianEmailOtp(id,token,"parent@example.com","123456").get("emailVerified"));
    verify(otp).verify(id,"parent@example.com","123456");
    assertThrows(ApiException.class,()->service.validateGuardian(id,token,"Parent Name","parent@example.com",null,
        "","parent",true,"email",null,"123456",null));
    String underage=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusYears(18).plusDays(1).toString();
    var rejection=assertThrows(ApiException.class,()->service.validateGuardian(id,token,"Parent Name","parent@example.com",null,
        underage,"parent",true,"email",null,"123456",null));
    assertEquals("The parent or lawful guardian must be an adult (18 years or older) to give consent for a child.",rejection.getMessage());
  }
}
