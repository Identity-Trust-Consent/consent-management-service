package com.identityos.consent_management_service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="consent.guardian.demo-enabled=true")
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named="CONSENT_TEST_DB_URL",matches="jdbc:postgresql:.*")
class RegistrationNoticeApiTests {
  static final String ROOT="/api/v1/consent/registration-notices";
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean JwtDecoder decoder;
  @Autowired com.identityos.consent_management_service.service.RegistrationNoticeService registration;
  final ObjectMapper json=new ObjectMapper();
  String code;
  int process,requiredRule,optionalRule;
  @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url",()->System.getenv("CONSENT_TEST_DB_URL"));
    registry.add("spring.datasource.username",()->System.getenv().getOrDefault("CONSENT_TEST_DB_USERNAME","postgres"));
    registry.add("spring.datasource.password",()->System.getenv().getOrDefault("CONSENT_TEST_DB_PASSWORD",""));
    registry.add("spring.sql.init.mode",()->"always");
  }
  String uuid(){return UUID.randomUUID().toString();}
  @BeforeEach void masters() {
    code="registration-"+uuid();
    int unit=jdbc.queryForObject("insert into business_units(public_id,name,code) values (?,'Notice Organization',?) returning id",Integer.class,uuid(),code);
    process=jdbc.queryForObject("insert into business_processes(public_id,name,code,status,grant_description,created_by,business_unit_id,published_at) values (?,'Registration Notice',?,'published','We use data to create your account.','fixture',?,current_timestamp) returning id",Integer.class,uuid(),code,unit);
    int purpose=jdbc.queryForObject("insert into consent_purposes(public_id,name,code,status,created_by) values (?,'Account Purpose',?,'published','fixture') returning id",Integer.class,uuid(),code);
    jdbc.update("insert into business_processes_to_consent_purposes(business_process_id,consent_purpose_id,consent_duration) values (?,?,24)",process,purpose);
    for(boolean mandatory:List.of(true,false)) {
      int sub=jdbc.queryForObject("insert into purposes_of_processing(name,code) values ('Verification',?) returning id",Integer.class,uuid());
      int activity=jdbc.queryForObject("insert into processing_purposes(public_id,name,status,consent_purpose_id,purpose_of_processing_id,user_attribute_names,created_by) values (?,'Verify email','published',?, ?,ARRAY['email'],'fixture') returning id",Integer.class,uuid(),purpose,sub);
      int rule=jdbc.queryForObject("insert into business_process_rules(public_id,business_process_id,consent_purpose_id,processing_purpose_id,mandatory,created_by) values (?,?,?,?,?,'fixture') returning id",Integer.class,uuid(),process,purpose,activity,mandatory);
      if(mandatory) requiredRule=rule;else optionalRule=rule;
    }
  }
  Map<String,Object> issue() throws Exception {
    var response=mvc.perform(post(ROOT).contentType("application/json").content(json.writeValueAsString(Map.of("clientId","app_test","dataPrincipalId","person@example.test","templateCode",code))))
      .andExpect(status().isOk()).andExpect(jsonPath("$.template.name").value("Registration Notice")).andExpect(jsonPath("$.activities.length()").value(2)).andReturn();
    return json.readValue(response.getResponse().getContentAsString(),Map.class);
  }
  ResultActions decision(Map<String,Object> notice,String decision,List<Integer> rules) throws Exception {
    return mvc.perform(post(ROOT+"/"+notice.get("id")+"/decision").header("X-Notice-Token",notice.get("token")).contentType("application/json").content(json.writeValueAsString(Map.of("decision",decision,"selectedRuleIds",rules))));
  }
  @Test void anonymousUserCanAcceptAndHistoryContainsOnlySelectedActivities() throws Exception {
    var notice=issue();
    assertEquals(1,jdbc.queryForObject("select count(*) from notice_metadata where notice_id=(select id from notices where public_id=?) and key='catalogue_audit_pending'",Integer.class,notice.get("id")));
    mvc.perform(get(ROOT+"/"+notice.get("id"))).andExpect(status().isNotFound());
    mvc.perform(get(ROOT+"/"+notice.get("id")).header("X-Notice-Token",notice.get("token"))).andExpect(status().isOk()).andExpect(jsonPath("$.token").doesNotExist()).andExpect(jsonPath("$.noticeConfig").doesNotExist());
    decision(notice,"accepted",List.of(optionalRule)).andExpect(status().isUnprocessableEntity());
    decision(notice,"accepted",List.of(requiredRule,999999)).andExpect(status().isUnprocessableEntity());
    decision(notice,"accepted",List.of(requiredRule)).andExpect(status().isOk()).andExpect(jsonPath("$.consentStatus").value("accepted"));
    assertEquals(1,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,notice.get("id")));
    assertEquals(1,jdbc.queryForObject("select count(*) from consent_audit_trail where consent_id in(select public_id from consents where request_id=?)",Integer.class,notice.get("id")));
    assertTrue(jdbc.queryForObject("select expires_at>inserted_at from consents where request_id=?",Boolean.class,notice.get("id")));
    decision(notice,"accepted",List.of(requiredRule)).andExpect(status().isOk());
    assertEquals(1,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,notice.get("id")));
    assertEquals(2,jdbc.queryForObject("select count(*) from notice_metadata where notice_id=(select id from notices where public_id=?) and key='catalogue_audit_pending'",Integer.class,notice.get("id")));
    String payload=jdbc.queryForObject("select value from notice_metadata where notice_id=(select id from notices where public_id=?) and key='catalogue_audit_pending' and value::jsonb->>'action'='CONSENT_GRANTED'",String.class,notice.get("id"));
    var event=json.readTree(payload);
    assertEquals("consent-management-service",event.get("origin").asText());
    assertEquals("app_test",event.get("applicationId").asText());
    assertEquals(requiredRule,event.get("metadata").get("selectedRuleIds").get(0).asInt());
    assertFalse(payload.contains(notice.get("token").toString()));
    assertFalse(payload.contains("tokenHash"));
    decision(notice,"rejected",List.of()).andExpect(status().isConflict());
    // Public notice access must not expose administrator records APIs.
    mvc.perform(get("/api/v1/consent/notices")).andExpect(status().isUnauthorized());
  }
  @Test void declineRecordsDecisionWithoutGrantingConsent() throws Exception {
    var notice=issue();
    decision(notice,"rejected",List.of()).andExpect(status().isOk()).andExpect(jsonPath("$.consentStatus").value("rejected"));
    assertEquals(1,jdbc.queryForObject("select count(*) from notice_metadata where notice_id=(select id from notices where public_id=?) and value::jsonb->>'action'='CONSENT_DECLINED' and key='catalogue_audit_pending'",Integer.class,notice.get("id")));
    assertEquals(0,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,notice.get("id")));
  }
  @Test void expiredOrIncorrectCapabilityCannotReadOrSubmit() throws Exception {
    var notice=issue();
    mvc.perform(get(ROOT+"/"+notice.get("id")).header("X-Notice-Token","a".repeat(43))).andExpect(status().isNotFound());
    jdbc.update("update notices set link_expires_at=current_timestamp-interval '1 hour' where public_id=?",notice.get("id"));
    decision(notice,"accepted",List.of(requiredRule)).andExpect(status().isGone());
  }
  @Test void draftTemplateCannotIssueNotice() throws Exception {
    jdbc.update("update business_processes set status='draft' where id=?",process);
    mvc.perform(post(ROOT).contentType("application/json").content(json.writeValueAsString(Map.of("clientId","app_test","dataPrincipalId","person@example.test","templateCode",code)))).andExpect(status().isNotFound());
  }
  Map<String,Object> issueBirth(String birth) throws Exception {
    var response=mvc.perform(post(ROOT).contentType("application/json").content(json.writeValueAsString(Map.of("clientId","app_test","dataPrincipalId","child@example.test","templateCode",code,"dateOfBirth",birth))))
      .andExpect(status().isOk()).andReturn();
    return json.readValue(response.getResponse().getContentAsString(),Map.class);
  }
  Map<String,Object> guardian(String birth) {
    return new LinkedHashMap<>(Map.of("name","Test Parent","email","parent@example.test","mobile","9876543210","relationship","parent","dateOfBirth",birth,"declaration",true,"verificationMethod","phone","otp","123456"));
  }
  ResultActions validateParent(Map<String,Object> notice,Map<String,Object> guardian) throws Exception {
    return mvc.perform(post(ROOT+"/"+notice.get("id")+"/guardian-verification").header("X-Notice-Token",notice.get("token")).contentType("application/json").content(json.writeValueAsString(guardian)));
  }
  String birthYearsAgo(int years) {return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).minusYears(years).toString();}
  @Test void minorRequiresGuardianEvidenceAndRecordsDemoActorAndAudit() throws Exception {
    var notice=issueBirth(birthYearsAgo(17));assertEquals(true,notice.get("forMinor"));
    decision(notice,"accepted",List.of(requiredRule)).andExpect(status().isUnprocessableEntity());
    assertEquals(0,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,notice.get("id")));
    var response=validateParent(notice,guardian(birthYearsAgo(40))).andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("DEMO_ONLY")).andExpect(jsonPath("$.identityVerified").value(false)).andReturn();
    String reference=json.readTree(response.getResponse().getContentAsString()).get("reference").asText();
    mvc.perform(post(ROOT+"/"+notice.get("id")+"/decision").header("X-Notice-Token",notice.get("token")).contentType("application/json").content(json.writeValueAsString(Map.of("decision","accepted","selectedRuleIds",List.of(requiredRule),"guardianReference",reference))))
      .andExpect(status().isOk()).andExpect(jsonPath("$.consentStatus").value("accepted"));
    assertEquals("parent@example.test",jdbc.queryForObject("select actor from consent_audit_trail where consent_id in(select public_id from consents where request_id=?)",String.class,notice.get("id")));
    assertEquals(false,jdbc.queryForObject("select (details->'guardian'->>'identityVerified')::boolean from consent_audit_trail where consent_id in(select public_id from consents where request_id=?)",Boolean.class,notice.get("id")));
    String event=jdbc.queryForObject("select value from notice_metadata where notice_id=(select id from notices where public_id=?) and key='catalogue_audit_pending' and value::jsonb->>'action'='CONSENT_GRANTED'",String.class,notice.get("id"));
    assertEquals("PARENT_GUARDIAN_DEMO",json.readTree(event).get("actorRole").asText());
    assertFalse(event.contains("tokenHash"));assertFalse(event.contains("dateOfBirth"));
  }
  @Test void guardianMustBeAdultDeclareAuthorityAndUseOwnValidContact() throws Exception {
    var notice=issueBirth(birthYearsAgo(10));
    validateParent(notice,guardian(birthYearsAgo(17))).andExpect(status().isUnprocessableEntity());
    var data=guardian(birthYearsAgo(40));data.put("declaration",false);validateParent(notice,data).andExpect(status().isUnprocessableEntity());
    data.put("declaration",true);data.put("email","child@example.test");validateParent(notice,data).andExpect(status().isUnprocessableEntity());
    data.put("email","parent@example.test");data.put("mobile","123");validateParent(notice,data).andExpect(status().isBadRequest());
  }
  @Test void eighteenthBirthdayIsAdultAndChildCanDeclineWithoutGuardian() throws Exception {
    var adult=issueBirth(birthYearsAgo(18));assertEquals(false,adult.get("forMinor"));
    decision(adult,"accepted",List.of(requiredRule)).andExpect(status().isOk());
    var child=issueBirth(birthYearsAgo(5));decision(child,"rejected",List.of()).andExpect(status().isOk());
    assertEquals(0,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,child.get("id")));
  }
  @Test void guardianCapabilityCannotBeForgedOrReusedForAnotherNotice() throws Exception {
    var first=issueBirth(birthYearsAgo(10));var second=issueBirth(birthYearsAgo(10));
    var response=validateParent(first,guardian(birthYearsAgo(40))).andExpect(status().isOk()).andReturn();
    String reference=json.readTree(response.getResponse().getContentAsString()).get("reference").asText();
    mvc.perform(post(ROOT+"/"+second.get("id")+"/decision").header("X-Notice-Token",second.get("token")).contentType("application/json").content(json.writeValueAsString(Map.of("decision","accepted","selectedRuleIds",List.of(requiredRule),"guardianReference",reference))))
      .andExpect(status().isUnprocessableEntity());
    mvc.perform(post(ROOT+"/"+first.get("id")+"/guardian-verification").header("X-Notice-Token","a".repeat(43)).contentType("application/json").content(json.writeValueAsString(guardian(birthYearsAgo(40)))))
      .andExpect(status().isNotFound());
  }
  @Test void invalidOrFutureChildDobIsRejected() throws Exception {
    for(String birth:List.of("2020-02-30","2099-01-01","not-a-date"))
      mvc.perform(post(ROOT).contentType("application/json").content(json.writeValueAsString(Map.of("clientId","app_test","dataPrincipalId","child@example.test","templateCode",code,"dateOfBirth",birth))))
        .andExpect(status().isUnprocessableEntity());
  }
  @Test void demoMustBeExplicitlyEnabledAndCannotGrantWhenDisabled() throws Exception {
    var notice=issueBirth(birthYearsAgo(10));
    try {
      org.springframework.test.util.ReflectionTestUtils.setField(registration,"guardianDemoEnabled",false);
      validateParent(notice,guardian(birthYearsAgo(40))).andExpect(status().isUnprocessableEntity());
      decision(notice,"accepted",List.of(requiredRule)).andExpect(status().isUnprocessableEntity());
      assertEquals(0,jdbc.queryForObject("select count(*) from consents where request_id=?",Integer.class,notice.get("id")));
    } finally {org.springframework.test.util.ReflectionTestUtils.setField(registration,"guardianDemoEnabled",true);}
  }
  @Test void phoneOrAadhaarRequiresCorrectDemoOtpAndOnlyMaskedIdentifierIsStored() throws Exception {
    var notice=issueBirth(birthYearsAgo(10));var data=guardian(birthYearsAgo(40));
    data.put("otp","111111");validateParent(notice,data).andExpect(status().isUnprocessableEntity());
    data.remove("otp");validateParent(notice,data).andExpect(status().isUnprocessableEntity());
    assertEquals(0,jdbc.queryForObject("select count(*) from notice_metadata where notice_id=(select id from notices where public_id=?) and key='guardian_consent_evidence'",Integer.class,notice.get("id")));
    data.put("otp","123456");data.put("verificationMethod","aadhaar");data.remove("mobile");data.put("aadhaar","123456789012");
    validateParent(notice,data).andExpect(status().isOk());
    String stored=jdbc.queryForObject("select value from notice_metadata where notice_id=(select id from notices where public_id=?) and key='guardian_consent_evidence'",String.class,notice.get("id"));
    var evidence=json.readTree(stored);assertEquals("aadhaar",evidence.get("verificationMethod").asText());
    assertEquals("********9012",evidence.get("maskedIdentifier").asText());assertTrue(evidence.get("demoOtpVerified").asBoolean());
    assertFalse(stored.contains("123456789012"));assertFalse(stored.contains("123456"));assertFalse(evidence.get("identityVerified").asBoolean());
    data.put("aadhaar","123");validateParent(notice,data).andExpect(status().isUnprocessableEntity());
  }
  @Test void providerDemosRequireDemoCheckAndNeverClaimRealIdentityVerification() throws Exception {
    for(String method:List.of("digilocker","epramaan","janparichay","meri_pehchaan","existing_verified_account","authorised_identity_token")) {
      var notice=issueBirth(birthYearsAgo(10));var data=guardian(birthYearsAgo(40));
      data.put("verificationMethod",method);data.remove("mobile");data.remove("otp");
      validateParent(notice,data).andExpect(status().isUnprocessableEntity());
      data.put("demoCode","111111");validateParent(notice,data).andExpect(status().isUnprocessableEntity());
      data.put("demoCode","123456");
      var response=validateParent(notice,data).andExpect(status().isOk()).andExpect(jsonPath("$.identityVerified").value(false)).andReturn();
      String stored=jdbc.queryForObject("select value from notice_metadata where notice_id=(select id from notices where public_id=?) and key='guardian_consent_evidence'",String.class,notice.get("id"));
      var evidence=json.readTree(stored);assertEquals(method,evidence.get("verificationMethod").asText());
      assertTrue(evidence.get("demoVerificationPassed").asBoolean());assertFalse(evidence.get("demoOtpVerified").asBoolean());
      assertFalse(evidence.get("identityVerified").asBoolean());assertEquals("DEMO_ONLY",evidence.get("mode").asText());
      assertTrue(evidence.get("demoProviderReference").asText().startsWith("DEMO-"+method+"-"));
      assertFalse(stored.contains("123456"));assertFalse(stored.contains("9876543210"));
      String reference=json.readTree(response.getResponse().getContentAsString()).get("reference").asText();
      mvc.perform(post(ROOT+"/"+notice.get("id")+"/decision").header("X-Notice-Token",notice.get("token")).contentType("application/json").content(json.writeValueAsString(Map.of("decision","accepted","selectedRuleIds",List.of(requiredRule),"guardianReference",reference))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.consentStatus").value("accepted"));
    }
    var notice=issueBirth(birthYearsAgo(10));var data=guardian(birthYearsAgo(40));data.put("verificationMethod","unknown_provider");
    validateParent(notice,data).andExpect(status().isBadRequest());
  }
}
