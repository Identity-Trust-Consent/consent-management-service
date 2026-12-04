package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import com.identityos.consent_management_service.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RegistrationHistoryTests {
  @Test void missingOrIncorrectSecretCannotReadHistory() {
    var repo=mock(ElementRepository.class);
    var service=new RegistrationNoticeService(repo,mock(NoticeAuditService.class),mock(GuardianEmailOtpService.class));
    ReflectionTestUtils.setField(service,"guardianServiceSecret","a".repeat(32));
    for(String secret:new String[]{null,"","wrong"})
      assertThrows(ApiException.class,()->service.history(secret,"app_test","child@example.test","parent@example.test"));
    verifyNoInteractions(repo);
  }
  @Test void historyIsScopedToApplicationPrincipalAndGuardian() {
    var repo=mock(ElementRepository.class);
    var service=new RegistrationNoticeService(repo,mock(NoticeAuditService.class),mock(GuardianEmailOtpService.class));
    ReflectionTestUtils.setField(service,"guardianServiceSecret","a".repeat(32));
    assertEquals(List.of(),service.history("a".repeat(32),"app_test","child@example.test","parent@example.test"));
    verify(repo).rows(argThat(sql->sql.contains("m.value=?") && sql.contains("n.data_principal_id=?") && sql.contains("g.value::jsonb->>'email'") && sql.contains("n.status='completed'")),eq("child@example.test"),eq("app_test"),eq("parent@example.test"));
  }
  @Test void ownHistoryExcludesChildNotices() {
    var repo=mock(ElementRepository.class);
    var service=new RegistrationNoticeService(repo,mock(NoticeAuditService.class),mock(GuardianEmailOtpService.class));
    ReflectionTestUtils.setField(service,"guardianServiceSecret","a".repeat(32));
    assertEquals(List.of(),service.history("a".repeat(32),"app_test","parent@example.test",null));
    verify(repo).rows(contains("n.for_minor=false"),eq("parent@example.test"),eq("app_test"));
  }
}
