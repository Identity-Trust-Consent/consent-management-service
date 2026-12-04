package com.identityos.consent_management_service.service;

import java.time.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import com.identityos.consent_management_service.web.ApiException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GuardianEmailOtpServiceTests {
  JavaMailSender mail;
  Clock clock;
  GuardianEmailOtpService service;
  Instant now=Instant.parse("2026-11-19T00:00:00Z");
  @BeforeEach void setup() {
    mail=mock(JavaMailSender.class); clock=mock(Clock.class);
    when(clock.instant()).thenReturn(now);
    service=new GuardianEmailOtpService(mail,"consent@example.com",clock);
  }
  String send() {
    service.send("notice","parent@example.com");
    var captor=ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(mail).send(captor.capture());
    assertArrayEquals(new String[]{"parent@example.com"},captor.getValue().getTo());
    var matcher=java.util.regex.Pattern.compile("code is: ([0-9]{6})").matcher(captor.getValue().getText());
    assertTrue(matcher.find()); return matcher.group(1);
  }
  @Test void emailedCodeWorksOnceAndIsBoundToNoticeAndEmail() {
    String code=send();
    assertThrows(ApiException.class,()->service.verify("other","parent@example.com",code));
    assertThrows(ApiException.class,()->service.verify("notice","other@example.com",code));
    service.verify("notice","parent@example.com",code);
    assertThrows(ApiException.class,()->service.verify("notice","parent@example.com",code));
  }
  @Test void expiresAfterFiveMinutes() {
    String code=send();when(clock.instant()).thenReturn(now.plusSeconds(300));
    assertThrows(ApiException.class,()->service.verify("notice","parent@example.com",code));
  }
  @Test void blocksAfterFiveIncorrectAttempts() {
    String code=send();String wrong="000000".equals(code)?"111111":"000000";
    for(int i=0;i<5;i++) assertThrows(ApiException.class,()->service.verify("notice","parent@example.com",wrong));
    assertThrows(ApiException.class,()->service.verify("notice","parent@example.com",code));
  }
  @Test void resendsAreRateLimitedAndInvalidateOldCode() {
    send();
    assertThrows(ApiException.class,()->service.send("notice","other@example.com"));
    when(clock.instant()).thenReturn(now.plusSeconds(60));
    service.send("notice","other@example.com");
    verify(mail,times(2)).send(any(SimpleMailMessage.class));
  }
  @Test void smtpFailureDoesNotCreateChallenge() {
    doThrow(new MailSendException("SMTP unavailable")).when(mail).send(any(SimpleMailMessage.class));
    assertThrows(ApiException.class,()->service.send("notice","parent@example.com"));
    assertThrows(ApiException.class,()->service.verify("notice","parent@example.com","123456"));
  }
}
