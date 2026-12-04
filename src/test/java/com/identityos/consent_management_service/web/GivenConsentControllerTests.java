package com.identityos.consent_management_service.web;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import static org.junit.jupiter.api.Assertions.*;

class GivenConsentControllerTests {
  @Test void childConsentShowsSavedGuardianWithoutInternalIdentifiers() {
    var guardian=Map.of("name","Parent Name","email","parent@example.com","relationship","parent",
        "mode","DEMO_ONLY","identityVerified",false,"reference","internal-reference","maskedIdentifier","xxxx1234");
    var result=GivenConsentController.parentDetails(Map.of("consentEvidence",Map.of("forMinor",true,"guardian",guardian)));
    assertEquals(true,result.get("forMinor"));
    var parent=(Map<?,?>)result.get("guardian");
    assertEquals("Parent Name",parent.get("name"));
    assertEquals("parent@example.com",parent.get("email"));
    assertEquals(false,parent.get("identityVerified"));
    assertEquals("DEMO_ONLY",parent.get("mode"));
    assertFalse(parent.containsKey("reference"));
    assertFalse(parent.containsKey("maskedIdentifier"));
  }
  @Test void adultConsentDoesNotExposeGuardianDetails() {
    assertEquals(Map.of("forMinor",false),GivenConsentController.parentDetails(Map.of(
        "forMinor",false,"consentEvidence",Map.of("guardian",Map.of("name","Unrelated")))));
  }
  @Test void historicalChildConsentCanHaveMissingGuardianEvidence() {
    assertEquals(Map.of("forMinor",true,"guardian",Map.of()),
        GivenConsentController.parentDetails(Map.of("forMinor",true)));
  }
  private Jwt token(Map<String,Object> claims) {
    return Jwt.withTokenValue("test").header("alg","RS256").subject("subject-123")
        .claims(values -> values.putAll(claims)).build();
  }
  @Test void hostedIdentityIncludesOnlySignedIdentifiers() {
    assertEquals(List.of("subject-123","kunda","user@example.com"),
        GivenConsentController.principals(token(Map.of("preferred_username","app_abc_kunda",
          "email","user@example.com","email_verified",true)),"app_abc"));
  }
  @Test void unverifiedContactsAreExcluded() {
    assertEquals(List.of("subject-123","kunda"),
        GivenConsentController.principals(token(Map.of("preferred_username","app_abc_kunda",
          "email","other@example.com","email_verified",false)),"app_abc"));
  }
  @Test void anotherApplicationCannotBeSelected() {
    assertThrows(ApiException.class,() -> GivenConsentController.principals(
        token(Map.of("preferred_username","app_abc_kunda")),"app_other"));
    assertThrows(ApiException.class,() -> GivenConsentController.principals(
        token(Map.of("application_id","app_abc","preferred_username","app_other_kunda")),"app_other"));
  }
  @Test void integrationIdentityUsesItsBoundSubject() {
    assertEquals(List.of("subject-123"),GivenConsentController.principals(
        token(Map.of("application_id","app_abc")),"app_abc"));
  }
  @Test void missingAuthenticationIsRejected() {
    assertThrows(ApiException.class,() -> GivenConsentController.principals(null,"app_abc"));
  }
}
