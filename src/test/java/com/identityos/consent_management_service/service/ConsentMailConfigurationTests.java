package com.identityos.consent_management_service.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class ConsentMailConfigurationTests {
  private String resolve(String key,MockEnvironment env) {
    var yaml=new YamlPropertiesFactoryBean();
    yaml.setResources(new ClassPathResource("application.yaml"));
    return env.resolveRequiredPlaceholders(yaml.getObject().getProperty(key));
  }
  @Test void usesSameMailpitEnvironmentAsRegistration() {
    var env=new MockEnvironment().withProperty("MAIL_HOST","mailpit").withProperty("MAIL_PORT","1025")
        .withProperty("MAIL_USERNAME","registration-user").withProperty("MAIL_PASSWORD","test-password")
        .withProperty("MAIL_SMTP_AUTH","true").withProperty("MAIL_SMTP_STARTTLS","true")
        .withProperty("ORG_REGISTRATION_MAIL_FROM","registration@example.com");
    assertEquals("mailpit",resolve("spring.mail.host",env));
    assertEquals("1025",resolve("spring.mail.port",env));
    assertEquals("registration-user",resolve("spring.mail.username",env));
    assertEquals("test-password",resolve("spring.mail.password",env));
    assertEquals("true",resolve("spring.mail.properties.mail.smtp.auth",env));
    assertEquals("true",resolve("spring.mail.properties.mail.smtp.starttls.enable",env));
    assertEquals("registration@example.com",resolve("consent.mail.from",env));
  }
  @Test void registrationSettingsTakePrecedenceAndLegacySettingsStillWork() {
    var env=new MockEnvironment().withProperty("SMTP_HOST","legacy-host").withProperty("SMTP_PORT","2525");
    assertEquals("legacy-host",resolve("spring.mail.host",env));
    assertEquals("2525",resolve("spring.mail.port",env));
    env.withProperty("MAIL_HOST","mailpit").withProperty("MAIL_PORT","51025");
    assertEquals("mailpit",resolve("spring.mail.host",env));
    assertEquals("51025",resolve("spring.mail.port",env));
  }
  @Test void localDefaultsMatchRegistration() {
    var env=new MockEnvironment();
    assertEquals("localhost",resolve("spring.mail.host",env));
    assertEquals("1025",resolve("spring.mail.port",env));
    assertEquals("no-reply@identity-os.local",resolve("consent.mail.from",env));
  }
}
