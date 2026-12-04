package com.identityos.consent_management_service;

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
class ConsentRecordsApiTests {
  static final String ROOT="/api/v1/consent";
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean JwtDecoder decoder;
  String code,unitPublic,processPublic,purposePublic,processingPublic,rulePublic;
  int unit,process;
  @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url",()->System.getenv("CONSENT_TEST_DB_URL"));
    registry.add("spring.datasource.username",()->System.getenv().getOrDefault("CONSENT_TEST_DB_USERNAME","postgres"));
    registry.add("spring.datasource.password",()->System.getenv().getOrDefault("CONSENT_TEST_DB_PASSWORD",""));
    registry.add("spring.sql.init.mode",()->"always");
    registry.add("spring.datasource.hikari.data-source-properties.prepareThreshold",()->"0");
  }
  String uuid(){return UUID.randomUUID().toString();}
  @BeforeEach void masters() {
    code="records-"+uuid();unitPublic=uuid();processPublic=uuid();purposePublic=uuid();processingPublic=uuid();rulePublic=uuid();
    unit=jdbc.queryForObject("insert into business_units(public_id,name,code) values (?,'Records Organization',?) returning id",Integer.class,unitPublic,code);
    process=jdbc.queryForObject("insert into business_processes(public_id,name,code,status,grant_description,created_by,business_unit_id) values (?,'Registration',?,'draft','Create an account','fixture',?) returning id",Integer.class,processPublic,code,unit);
    int purpose=jdbc.queryForObject("insert into consent_purposes(public_id,name,code,status,created_by) values (?,'Account Purpose',?,'published','fixture') returning id",Integer.class,purposePublic,code);
    int sub=jdbc.queryForObject("insert into purposes_of_processing(name,code) values ('Verification',?) returning id",Integer.class,code);
    int processing=jdbc.queryForObject("insert into processing_purposes(public_id,name,status,consent_purpose_id,purpose_of_processing_id,created_by) values (?,'Verify email','published',?,?,'fixture') returning id",Integer.class,processingPublic,purpose,sub);
    jdbc.update("insert into business_processes_to_consent_purposes(business_process_id,consent_purpose_id) values (?,?)",process,purpose);
    jdbc.update("insert into business_process_rules(public_id,business_process_id,consent_purpose_id,processing_purpose_id,created_by) values (?,?,?,?,'fixture')",rulePublic,process,purpose,processing);
  }
  String notice(String reference,String user,String status,String consentStatus,String at) {
    String id=uuid();
    jdbc.update("insert into notices(public_id,data_principal_id,reference_id,business_process_id,status,consent_status,default_language,creation_method,created_by_user_id,inserted_at,updated_at,notice_config,data_principal_submitted_data) values (?,?,?,?,?,?,'en','ui','fixture',?::timestamptz,?::timestamptz,'{\"viewMode\":\"complete\"}','[\"submitted\"]')",id,user,reference,process,status,consentStatus,at,at);
    return id;
  }
  String consent(String reference,String user,String bp) {
    String id=uuid();
    jdbc.update("insert into consents(public_id,request_id,request_type,reference_id,data_principal_id,business_process_id,consent_purpose_id,processing_purpose_id,business_process_rule_id,business_unit_id,user_attribute_names,language) values (?,'request-not-a-notice-id','notice_submission',?,?,?,?,?,?,?,array['email'],'en')",id,reference,user,bp,purposePublic,processingPublic,rulePublic,unitPublic);
    return id;
  }
  @Test void givenConsentOnlyReturnsCurrentUsersApplicationRecords() throws Exception {
    String principal="user@example.com";
    for(String app:List.of("app_abc","app_other")) {
      String noticeId=notice(app,principal,"active","accepted","2026-10-01T00:00:00Z");
      jdbc.update("insert into notice_metadata(notice_id,key,value) select id,'client_id',? from notices where public_id=?",app,noticeId);
      consent(app,principal,processPublic);
    }
    String otherNotice=notice("other-user","other@example.com","active","accepted","2026-10-01T00:00:00Z");
    jdbc.update("insert into notice_metadata(notice_id,key,value) select id,'client_id','app_abc' from notices where public_id=?",otherNotice);
    consent("other-user","other@example.com",processPublic);
    mvc.perform(get(ROOT+"/given").param("client_id","app_abc").with(jwt().jwt(token -> token
        .subject("signed-subject").claim("preferred_username","app_abc_user")
        .claim("email",principal).claim("email_verified",true))))
      .andExpect(status().isOk()).andExpect(jsonPath("$.consents.length()").value(1))
      .andExpect(jsonPath("$.consents[0].consentPurpose.name").value("Account Purpose"))
      .andExpect(jsonPath("$.consents[0].userAttributeNames[0]").value("email"));
    mvc.perform(get(ROOT+"/given").param("client_id","app_other").with(jwt().jwt(token -> token
        .claim("preferred_username","app_abc_user")))).andExpect(status().isForbidden());
    mvc.perform(get(ROOT+"/given").param("client_id","app_abc")).andExpect(status().isUnauthorized());
  }
  ResultActions read(String path,String... params) throws Exception {
    var request=get(ROOT+path).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor")));
    for(int i=0;i<params.length;i+=2) request.param(params[i],params[i+1]);
    return mvc.perform(request);
  }
  @Test void filtersMultipleIdsAndBothStatusTypes() throws Exception {
    String accepted=notice("ref-one","alice","completed","accepted","2026-10-25T20:00:00Z");
    notice("ref-two","alice","pending",null,"2026-10-25T20:00:00Z");
    read("/history","q"," ref-one, ref-two ","businessProcessCodes",code,"noticeStatus","completed","consentStatus","accepted")
      .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].publicId").value(accepted))
      .andExpect(jsonPath("$.items[0].businessUnitName").value("Records Organization"))
      .andExpect(jsonPath("$.items[0].dataPrincipalSubmittedData").doesNotExist()).andExpect(jsonPath("$.items[0].noticeConfig").doesNotExist());
    read("/history","searchType","data_principal_id","q","alice","businessProcessCodes",code).andExpect(jsonPath("$.total").value(2));
    read("/notices","searchType","notice_id","q",accepted).andExpect(jsonPath("$.total").value(1));
  }
  @Test void nullConsentStatusIsPendingAndViewsMatchCmp() throws Exception {
    notice("ref-one","alice","pending",null,"2026-10-25T20:00:00Z");
    notice("ref-two","alice","completed","accepted","2026-10-25T20:00:00Z");
    notice("ref-three","alice","cancelled","rejected","2026-10-25T20:00:00Z");
    notice("ref-four","alice","expired",null,"2026-10-25T20:00:00Z");
    read("/history","businessProcessCodes",code,"consentStatus","pending").andExpect(jsonPath("$.total").value(2));
    for(String view:List.of("pending","accepted","rejected","other")) read("/notices","businessProcessCodes",code,"view",view).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    read("/history","businessProcessCodes",code).andExpect(jsonPath("$.summary.total").value(4)).andExpect(jsonPath("$.summary.pending").value(1));
  }
  @Test void dateRangeIncludesTheEntireEndDayInIndia() throws Exception {
    notice("start","alice","pending",null,"2026-10-25T18:30:00Z");
    notice("end","alice","pending",null,"2026-10-26T18:29:59Z");
    notice("after","alice","pending",null,"2026-10-26T18:30:00Z");
    notice("before","alice","pending",null,"2026-10-25T18:29:59Z");
    read("/history","businessProcessCodes",code,"startDate","2026-10-26","endDate","2026-10-26").andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
  }
  @Test void stablePaginationAndSupportedSorting() throws Exception {
    notice("first","alice","pending",null,"2026-10-25T20:00:00Z");
    String middle=notice("second","alice","pending",null,"2026-10-25T21:00:00Z");
    notice("last","alice","pending",null,"2026-10-25T22:00:00Z");
    read("/notices","businessProcessCodes",code,"sort","createdAt","direction","asc","offset","1","limit","1").andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].publicId").value(middle));
  }
  @Test void detailsIncludeMetadataAndGenericJsonInBothTimestampSchemas() throws Exception {
    for(String column:List.of("inserted_at","updated_at","link_expires_at","mark_completed_timestamp")) jdbc.execute("alter table notices alter column "+column+" type timestamp(3) without time zone using "+column+" at time zone 'UTC'");
    String id=notice("ref","alice","pending",null,"2026-10-25T20:00:00Z");
    jdbc.update("insert into notice_metadata(notice_id,key,value) select id,'channel','registration' from notices where public_id=?",id);
    read("/notices/"+id).andExpect(status().isOk()).andExpect(jsonPath("$.metadata[0].value").value("registration"))
      .andExpect(jsonPath("$.noticeConfig.viewMode").value("complete")).andExpect(jsonPath("$.dataPrincipalSubmittedData[0]").value("submitted"))
      .andExpect(jsonPath("$.businessProcess.code").value(code)).andExpect(jsonPath("$.createdAt").value("2026-10-25T20:00:00Z"));
  }
  @Test void associationsNeverMixPrincipalsReferencesOrProcessVersions() throws Exception {
    String id=notice("ref","alice","completed","accepted","2026-10-25T20:00:00Z");
    String expected=consent("ref","alice",processPublic);
    consent("ref","bob",processPublic);consent("another-ref","alice",processPublic);
    String v2=uuid();jdbc.update("insert into business_processes(public_id,name,code,version,status,grant_description,created_by,business_unit_id) values (?,'Registration v2',?,2,'draft','Create an account','fixture',?)",v2,code,unit);
    consent("ref","alice",v2);
    read("/notices/"+id+"/consents").andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].publicId").value(expected));
    String noReference=notice(null,"alice","pending",null,"2026-10-25T20:00:00Z");
    read("/notices/"+noReference+"/consents").andExpect(jsonPath("$.total").value(0));
    read("/notices/"+noReference).andExpect(jsonPath("$.consentAssociationAvailable").value(false));
  }
  @Test void eventPaginationPreservesJsonArraysAndConsentIsolation() throws Exception {
    String id=consent("ref","alice",processPublic), other=consent("other-ref","alice",processPublic);
    jdbc.update("insert into consent_audit_trail(public_id,consent_id,data_principal_id,action,actor,timestamp,details) values (?,?,'alice','GRANTED','data_principal','2026-10-25T20:00:00Z','[\"initial\"]')",uuid(),id);
    jdbc.update("insert into consent_audit_trail(public_id,consent_id,data_principal_id,action,actor,timestamp,details) values (?,?,'alice','REVOKED','system','2026-10-25T21:00:00Z','{\"reason\":\"withdrawn\"}')",uuid(),id);
    jdbc.update("insert into consent_audit_trail(public_id,consent_id,data_principal_id,action,actor) values (?,?,'alice','GRANTED','system')",uuid(),other);
    read("/consents/"+id+"/events","limit","1").andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].action").value("REVOKED"));
    read("/consents/"+id+"/events","limit","1","offset","1").andExpect(jsonPath("$.items[0].details[0]").value("initial"));
    read("/consents/"+id).andExpect(jsonPath("$.requestId").value("request-not-a-notice-id"));
  }
  @Test void validatesFiltersAndMissingRecordsWithoutSqlInjection() throws Exception {
    for(String[] params:List.of(new String[]{"startDate","2026-02-30"},new String[]{"startDate","2026-10-27","endDate","2026-10-26"},new String[]{"limit","101"},new String[]{"offset","-1"},new String[]{"sort","id;drop table notices"},new String[]{"view","unknown"},new String[]{"searchType","invalid"},new String[]{"q",","})) read("/history",params).andExpect(status().isBadRequest());
    read("/history","q","' OR 1=1 --").andExpect(jsonPath("$.total").value(0));
    read("/notices/not-a-uuid").andExpect(status().isBadRequest());
    read("/notices/"+uuid()).andExpect(status().isNotFound());
    read("/consents/"+uuid()+"/events").andExpect(status().isNotFound());
  }
  @Test void requiresReaderRoleAndDeniesMutation() throws Exception {
    for(String path:List.of("/history","/notices","/records/options","/consents/"+uuid()+"/events")) {
      mvc.perform(get(ROOT+path)).andExpect(status().isUnauthorized());
      mvc.perform(get(ROOT+path).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_other")))).andExpect(status().isForbidden());
    }
    mvc.perform(post(ROOT+"/notices").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_cgp_admin")))).andExpect(status().isForbidden());
    mvc.perform(delete(ROOT+"/notices/"+uuid()).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_cgp_admin")))).andExpect(status().isForbidden());
    read("/records/options").andExpect(status().isOk());
  }
}
