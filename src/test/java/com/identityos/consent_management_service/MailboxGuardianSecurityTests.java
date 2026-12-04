package com.identityos.consent_management_service;
import com.identityos.consent_management_service.service.RegistrationNoticeService;
import com.identityos.consent_management_service.web.RegistrationNoticeController;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class MailboxGuardianSecurityTests {
 @Test void onlyConfiguredServiceSecretMayRecordMailboxEvidence() {
   var service=mock(RegistrationNoticeService.class); var controller=new RegistrationNoticeController(service);
   String secret="01234567890123456789012345678901";
   ReflectionTestUtils.setField(controller,"guardianSecret",secret);
   var guardian=new RegistrationNoticeController.MailboxGuardian("Parent","parent@example.test","1980-01-01","parent");
   assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.mailbox("notice","token","wrong",guardian));
   verifyNoInteractions(service);
   when(service.validateMailboxGuardian("notice","token","Parent","parent@example.test","1980-01-01","parent")).thenReturn(Map.of("reference","ref"));
   assertEquals(Map.of("reference","ref"),controller.mailbox("notice","token",secret,guardian));
 }
 @Test void guardianHistoryRequiresServiceSecret() {
   var service=mock(RegistrationNoticeService.class); var controller=new RegistrationNoticeController(service);
   String secret="01234567890123456789012345678901";
   ReflectionTestUtils.setField(controller,"guardianSecret",secret);
   var request=new RegistrationNoticeController.GuardianHistory("app","child@example.test","parent@example.test");
   assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.guardianHistory("wrong",request));
   verifyNoInteractions(service);
   controller.guardianHistory(secret,request);
   verify(service).guardianHistory("app","child@example.test","parent@example.test");
 }
 @Test void selfHistoryRequiresServiceSecret() {
   var service=mock(RegistrationNoticeService.class); var controller=new RegistrationNoticeController(service);
   String secret="01234567890123456789012345678901";
   ReflectionTestUtils.setField(controller,"guardianSecret",secret);
   var request=new RegistrationNoticeController.SelfHistory("app","parent@example.test");
   assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.selfHistory("wrong",request));
   verifyNoInteractions(service);
   controller.selfHistory(secret,request);
   verify(service).selfHistory("app","parent@example.test");
 }
}
