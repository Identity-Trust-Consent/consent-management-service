package com.identityos.consent_management_service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named="CONSENT_TEST_DB_URL",matches="jdbc:postgresql:.*")
class AdminConsentApiTests {
  static final String ROOT="/api/v1/consent/admin-consents";
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean JwtDecoder decoder;
  ObjectMapper json=new ObjectMapper();
  String consent,rule,principal,notice;
  @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url",()->System.getenv("CONSENT_TEST_DB_URL"));
    registry.add("spring.datasource.username",()->System.getenv().getOrDefault("CONSENT_TEST_DB_USERNAME","postgres"));
    registry.add("spring.datasource.password",()->System.getenv().getOrDefault("CONSENT_TEST_DB_PASSWORD",""));
    registry.add("spring.sql.init.mode",()->"always");
  }
  String uuid(){return UUID.randomUUID().toString();}
  @BeforeEach void fixture() {
    principal="admin-test-"+uuid();consent=uuid();rule=uuid();notice=uuid();
    String unitPublic=uuid(),processPublic=uuid(),purposePublic=uuid(),activityPublic=uuid();
    int unit=jdbc.queryForObject("insert into business_units(public_id,name,code) values (?,'Admin test unit',?) returning id",Integer.class,unitPublic,uuid());
    int process=jdbc.queryForObject("insert into business_processes(public_id,name,code,status,grant_description,created_by,business_unit_id,published_at) values (?,'Admin test template',?,'published','Use email for account updates','fixture',?,current_timestamp) returning id",Integer.class,processPublic,uuid(),unit);
    int purpose=jdbc.queryForObject("insert into consent_purposes(public_id,name,code,status,created_by) values (?,'Account purpose',?,'published','fixture') returning id",Integer.class,purposePublic,uuid());
    int sub=jdbc.queryForObject("insert into purposes_of_processing(name,code) values ('Account updates',?) returning id",Integer.class,uuid());
    int activity=jdbc.queryForObject("insert into processing_purposes(public_id,name,status,consent_purpose_id,purpose_of_processing_id,user_attribute_names,created_by) values (?,'Email updates','published',?,?,array['email'],'fixture') returning id",Integer.class,activityPublic,purpose,sub);
    jdbc.update("insert into business_processes_to_consent_purposes(business_process_id,consent_purpose_id,consent_duration) values (?,?,48)",process,purpose);
    jdbc.update("insert into business_process_rules(public_id,business_process_id,consent_purpose_id,processing_purpose_id,mandatory,reconsentable_by_principal,revocable_by_principal,created_by) values (?,?,?,?,false,true,true,'fixture')",rule,process,purpose,activity);
    jdbc.update("insert into consents(public_id,request_id,request_type,reference_id,data_principal_id,business_process_id,consent_purpose_id,processing_purpose_id,business_process_rule_id,business_unit_id,user_attribute_names,language,consent_duration,expires_at) values (?,'legacy-request','notice_submission','test-reference',?,?,?,?,?,?,array['email'],'en',1,current_timestamp+interval '1 hour')",consent,principal,processPublic,purposePublic,activityPublic,rule,unitPublic);
    jdbc.update("insert into notices(public_id,data_principal_id,reference_id,business_process_id,default_language,creation_method,created_by_user_id) values (?,?,'test-reference',?,'en','ui','fixture')",notice,principal,process);
  }
  Map<String,Object> row() throws Exception {
    String result=mvc.perform(get(ROOT).param("q",principal).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor")))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    return json.convertValue(json.readTree(result).get("items").get(0),Map.class);
  }
  ResultActions action(String operation,String role,String updated) throws Exception {
    return mvc.perform(post(ROOT+"/"+consent+"/"+operation).with(jwt().jwt(token->token.subject("admin-operator")).authorities(new SimpleGrantedAuthority("ROLE_"+role))).contentType("application/json").content(json.writeValueAsString(Map.of("expectedUpdatedAt",updated,"reason","Requested administration change"))));
  }
  @Test void onlyFlaggedRecordsAreListedAndMandatoryOnesAreLocked() throws Exception {
    assertEquals(Boolean.TRUE,row().get("canUpdate"));assertEquals(Boolean.TRUE,row().get("canRevoke"));
    jdbc.update("update business_process_rules set mandatory=true where public_id=?",rule);
    var locked=row();assertEquals(false,locked.get("canUpdate"));assertEquals(false,locked.get("canRevoke"));
    action("revoke","privy_cgp_admin",locked.get("updatedAt").toString()).andExpect(status().isForbidden());
    action("update","privy_cgp_admin",locked.get("updatedAt").toString()).andExpect(status().isForbidden());
    jdbc.update("update business_process_rules set revocable_by_principal=false,reconsentable_by_principal=false where public_id=?",rule);
    mvc.perform(get(ROOT).param("q",principal).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor")))).andExpect(jsonPath("$.total").value(0));
  }
  @Test void revokeThenRenewUsesOriginalDurationAndPreservesScope() throws Exception {
    String updated=row().get("updatedAt").toString();
    action("revoke","privy_cgp_admin",updated).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("revoked"));
    action("revoke","privy_cgp_admin",updated).andExpect(status().isOk());
    assertEquals(1,jdbc.queryForObject("select count(*) from consent_audit_trail where consent_id=? and action='REVOKED'",Integer.class,consent));
    action("update","privy_cgp_admin",row().get("updatedAt").toString()).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("accepted")).andExpect(jsonPath("$.consentDuration").value(48)).andExpect(jsonPath("$.userAttributeNames[0]").value("email"));
    assertTrue(jdbc.queryForObject("select expires_at>current_timestamp+interval '47 hours' from consents where public_id=?",Boolean.class,consent));
    assertEquals("admin-operator",jdbc.queryForObject("select actor from consent_audit_trail where consent_id=? and action='RENEWED'",String.class,consent));
    assertEquals(2,jdbc.queryForObject("select count(*) from notice_metadata where notice_id=(select id from notices where public_id=?) and key='catalogue_audit_pending'",Integer.class,notice));
    action("update","privy_cgp_admin",updated).andExpect(status().isConflict());
  }
  @Test void readerCannotMutateAndBothFlagsAreEnforcedIndividually() throws Exception {
    String updated=row().get("updatedAt").toString();
    action("revoke","privy_auditor",updated).andExpect(status().isForbidden());
    action("update","privy_auditor",updated).andExpect(status().isForbidden());
    jdbc.update("update business_process_rules set revocable_by_principal=false where public_id=?",rule);
    action("revoke","privy_cgp_admin",updated).andExpect(status().isForbidden());
    jdbc.update("update business_process_rules set reconsentable_by_principal=false where public_id=?",rule);
    action("update","privy_cgp_admin",updated).andExpect(status().isForbidden());
    mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
  }
  @Test void expiredConsentCanRenewButCannotBeRevokedAndErasedRecordsStayBlocked() throws Exception {
    jdbc.update("update consents set status='expired',is_expired=true,expires_at=current_timestamp-interval '1 hour' where public_id=?",consent);
    String updated=row().get("updatedAt").toString();
    action("revoke","privy_cgp_admin",updated).andExpect(status().isConflict());
    action("update","privy_cgp_admin",updated).andExpect(status().isOk()).andExpect(jsonPath("$.isExpired").value(false));
    jdbc.update("update consents set data_retention_action_triggered_at=current_timestamp where public_id=?",consent);
    action("update","privy_cgp_admin",row().get("updatedAt").toString()).andExpect(status().isConflict());
  }
  @Test void administratorCannotRenewChildConsentInPlaceOfGuardian() throws Exception {
    jdbc.update("update notices set for_minor=true where public_id=?",notice);
    var record=row();assertEquals(false,record.get("canUpdate"));
    action("update","privy_cgp_admin",record.get("updatedAt").toString()).andExpect(status().isConflict());
    assertEquals(0,jdbc.queryForObject("select count(*) from consent_audit_trail where consent_id=?",Integer.class,consent));
  }
}
