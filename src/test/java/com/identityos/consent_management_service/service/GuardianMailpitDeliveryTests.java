package com.identityos.consent_management_service.service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="CONSENT_MAILPIT_TEST",matches="true")
class GuardianMailpitDeliveryTests {
  @Test void consentOtpArrivesInMailpitAndCanBeVerified() throws Exception {
    var mail=new JavaMailSenderImpl();mail.setHost("localhost");mail.setPort(1025);
    mail.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout","5000");
    mail.getJavaMailProperties().setProperty("mail.smtp.timeout","5000");
    String recipient="consent-otp-test-"+UUID.randomUUID()+"@example.test";
    var service=new GuardianEmailOtpService(mail,"no-reply@identity-os.local");
    service.send("mailpit-delivery-test",recipient);
    var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    var mapper=new ObjectMapper();
    var list=http.send(HttpRequest.newBuilder(URI.create("http://localhost:8025/api/v1/messages?limit=100"))
        .timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofString());
    assertEquals(200,list.statusCode());
    String id=null;
    for(var message:mapper.readTree(list.body()).path("messages")) {
      for(var to:message.path("To")) if(recipient.equals(to.path("Address").asText())) id=message.path("ID").asText();
    }
    assertNotNull(id,"Consent OTP email must appear in Mailpit");
    var detail=http.send(HttpRequest.newBuilder(URI.create("http://localhost:8025/api/v1/message/"+id))
        .timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofString());
    assertEquals(200,detail.statusCode());
    String text=mapper.readTree(detail.body()).path("Text").asText();
    var matcher=java.util.regex.Pattern.compile("code is: ([0-9]{6})").matcher(text);
    assertTrue(matcher.find(),"Delivered email must contain the OTP");
    service.verify("mailpit-delivery-test",recipient,matcher.group(1));
  }
}
