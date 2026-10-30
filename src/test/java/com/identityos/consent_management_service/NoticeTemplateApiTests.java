package com.identityos.consent_management_service;

import com.identityos.consent_management_service.config.SecurityConfig;
import com.identityos.consent_management_service.repository.NoticeTemplateRepository;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.*;
import org.springframework.test.web.servlet.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "CONSENT_TEST_DB_URL", matches = "jdbc:postgresql:.*")
class NoticeTemplateApiTests {
  private static final String PATH = "/api/v1/consent/notice-templates";
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @MockitoBean JwtDecoder jwtDecoder;
  @MockitoSpyBean NoticeTemplateRepository repository;
  final ObjectMapper json = new ObjectMapper();
  int unit;
  int purpose;
  int processing;
  String code;

  @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> System.getenv("CONSENT_TEST_DB_URL"));
    registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("CONSENT_TEST_DB_USERNAME", "postgres"));
    registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("CONSENT_TEST_DB_PASSWORD", ""));
    registry.add("spring.sql.init.mode", () -> "always");
    // The CMP compatibility test changes column types inside a rolled-back transaction.
    registry.add("spring.datasource.hikari.data-source-properties.prepareThreshold", () -> "0");
  }

  @BeforeEach void masters() {
    code = "test-" + UUID.randomUUID();
    unit = jdbc.queryForObject("insert into business_units(public_id, name, code) values (?, 'Test organization', ?) returning id", Integer.class, UUID.randomUUID().toString(), code);
    purpose = jdbc.queryForObject("insert into consent_purposes(public_id, name, code, status, created_by) values (?, 'Account purpose', ?, 'published', 'fixture') returning id", Integer.class, UUID.randomUUID().toString(), code);
    int category = jdbc.queryForObject("insert into purposes_of_processing(name, code) values ('Account setup', ?) returning id", Integer.class, code);
    processing = jdbc.queryForObject("insert into processing_purposes(public_id, name, status, consent_purpose_id, purpose_of_processing_id, created_by) values (?, 'Verify account', 'published', ?, ?, 'fixture') returning id", Integer.class, UUID.randomUUID().toString(), purpose, category);
  }

  Map<String, Object> request() {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("name", "Registration Notice");
    request.put("code", code);
    request.put("businessUnitId", unit);
    request.put("grantDescription", "We use your data to create your account.");
    request.put("revokeDescription", "Withdraw optional purposes.");
    request.put("reconsentDescription", "Review updated processing purposes.");
    request.put("status", "published");
    request.put("template", "mandatory-non-mandatory-split");
    request.put("translations", Map.of("hi", Map.of("name", "पंजीकरण सूचना")));
    request.put("legalDocuments", Map.of("Privacy Policy", "https://example.org/privacy"));
    request.put("consentPurposes", List.of(config()));
    return request;
  }

  Map<String, Object> config() {
    return Map.of("consentPurposeId", purpose, "durationType", "custom_duration", "consentDuration", 15,
        "durationUnit", "minutes", "processingRules", List.of(Map.of("processingPurposeId", processing,
            "isMandatory", true, "isReconsentable", true, "isRevocable", false,
            "retentionDurationValue", 1, "retentionDurationUnit", "years")));
  }

  ResultActions create(Map<String, Object> request, String role) throws Exception {
    return mvc.perform(post(PATH).with(jwt().jwt(token -> token.subject("admin-subject")).authorities(new SimpleGrantedAuthority("ROLE_" + role)))
        .contentType("application/json").content(json.writeValueAsString(request)));
  }

  @Test void createAndReadPersistAllNestedFields() throws Exception {
    var result = create(request(), "privy_cgp_admin").andExpect(status().isCreated())
        .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.status").value("published"))
        .andExpect(jsonPath("$.createdBy").value("admin-subject"))
        .andExpect(jsonPath("$.legalDocuments['Privacy Policy']").value("https://example.org/privacy"))
        .andExpect(jsonPath("$.supportedLanguages[0]").value("en"))
        .andExpect(jsonPath("$.supportedLanguages[1]").value("hi"))
        .andExpect(jsonPath("$.consentPurposes[0].consentDuration").value(0.25))
        .andExpect(jsonPath("$.consentPurposes[0].processingRules[0].mandatory").value(true))
        .andExpect(jsonPath("$.consentPurposes[0].processingRules[0].retentionDuration").value(8760))
        .andReturn();
    String location = result.getResponse().getHeader("Location");
    mvc.perform(get(location).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor"))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code));
    assertNotNull(json.readTree(result.getResponse().getContentAsString()).get("publishedAt").textValue());
  }

  @Test void draftCanBeCreatedWithoutPurposeConfiguration() throws Exception {
    var request = request(); request.put("status", "draft"); request.remove("consentPurposes");
    create(request, "privy_cgp_user").andExpect(status().isCreated()).andExpect(jsonPath("$.publishedAt").doesNotExist());
  }

  @Test void duplicateTemplateCodeReturnsConflict() throws Exception {
    var request = request();
    create(request, "privy_cgp_admin").andExpect(status().isCreated());
    create(request, "privy_cgp_admin").andExpect(status().isConflict());
  }

  @Test void invalidPurposeMembershipCreatesNoTemplate() throws Exception {
    int otherPurpose = jdbc.queryForObject("insert into consent_purposes(public_id, name, code, status, created_by) values (?, 'Other purpose', ?, 'published', 'fixture') returning id", Integer.class, UUID.randomUUID().toString(), code + "-other");
    jdbc.update("update processing_purposes set consent_purpose_id = ? where id = ?", otherPurpose, processing);
    create(request(), "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
    assertEquals(0, jdbc.queryForObject("select count(*) from business_processes where code = ?", Integer.class, code));
  }

  @Test void missingAndInactiveOrganizationAreRejected() throws Exception {
    var request = request(); request.put("businessUnitId", Integer.MAX_VALUE);
    create(request, "privy_cgp_admin").andExpect(status().isNotFound());
    jdbc.update("update business_units set active = false where id = ?", unit);
    create(request(), "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
  }

  @Test void publishedTemplateRequiresRulesAndPublishedPurposes() throws Exception {
    var request = request(); request.remove("consentPurposes");
    create(request, "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
    jdbc.update("update consent_purposes set status = 'draft' where id = ?", purpose);
    create(request(), "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
  }

  @Test void duplicateConfigurationsAndBadLanguagesAreRejected() throws Exception {
    var request = request(); request.put("consentPurposes", List.of(config(), config()));
    create(request, "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
    request = request(); request.put("defaultLanguage", "not-a-language");
    create(request, "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
  }

  @Test void invalidAndUnexpectedFieldsReturnBadRequest() throws Exception {
    var request = request(); request.put("name", "x");
    create(request, "privy_cgp_admin").andExpect(status().isBadRequest());
    request = request(); request.put("createdBy", "spoofed-actor");
    create(request, "privy_cgp_admin").andExpect(status().isBadRequest());
    request = request(); request.put("businessUnitId", -1);
    create(request, "privy_cgp_admin").andExpect(status().isBadRequest());
  }

  @Test void failedRuleInsertRollsBackTemplateAndMapping() throws Exception {
    doThrow(new DataIntegrityViolationException("test constraint")).when(repository).insertRule(anyInt(), anyInt(), any(), anyString(), any());
    create(request(), "privy_cgp_admin").andExpect(status().isUnprocessableEntity());
    assertEquals(0, jdbc.queryForObject("select count(*) from business_processes where code = ?", Integer.class, code));
  }

  @Test void unauthenticatedAndUnauthorizedCallsCannotCreateTemplates() throws Exception {
    mvc.perform(post(PATH).contentType("application/json").content(json.writeValueAsString(request()))).andExpect(status().isUnauthorized());
    create(request(), "privy_auditor").andExpect(status().isForbidden());
    create(request(), "APPLICATION_USER").andExpect(status().isForbidden());
  }

  @Test void realmRoleConverterReadsCmpRoles() {
    var token = Jwt.withTokenValue("test").header("alg", "RS256").subject("actor")
        .claim("realm_access", Map.of("roles", List.of("privy_cgp_admin"))).build();
    assertTrue(SecurityConfig.jwtAuthenticationConverter().convert(token).getAuthorities().contains(new SimpleGrantedAuthority("ROLE_privy_cgp_admin")));
  }

  ResultActions repositoryCall(String method,String resource,String id,Object body) throws Exception {
    var builder = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
        org.springframework.http.HttpMethod.valueOf(method), "/api/v1/consent/repository/"+resource+(id==null?"":"/"+id));
    if(body!=null) builder.contentType("application/json").content(json.writeValueAsString(body));
    return mvc.perform(builder.with(jwt().jwt(token -> token.subject("repository-actor")).authorities(new SimpleGrantedAuthority("ROLE_privy_cgp_admin"))));
  }
  Map<String,Object> saved(String resource,Map<String,Object> body) throws Exception {
    String result=repositoryCall("POST",resource,null,body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return json.readValue(result,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
  }
  String id(Map<String,Object> row) { return row.get("id").toString(); }
  Map<String,Object> purposeBody(String state) throws Exception {
    String attribute="attr_"+UUID.randomUUID().toString().replace("-","");
    saved("user-attributes",Map.of("name",attribute,"pii",true));
    var sub=saved("purposes-of-processing",Map.of("name","Verify Account", "code","sub-"+UUID.randomUUID(),"description","Verify an account securely"));
    Map<String,Object> child=new LinkedHashMap<>();
    child.put("name","Verify account activity");child.put("description","Verify the registered account email");
    child.put("purposeOfProcessingId",sub.get("id"));child.put("userAttributeNames",List.of(attribute));
    child.put("translations",Map.of("hi",Map.of("name","सत्यापन")));child.put("dataProcessors",List.of());
    Map<String,Object> body=new LinkedHashMap<>();body.put("name","Account Purpose");body.put("code","cp-"+UUID.randomUUID());
    body.put("description","Create and maintain a customer account");body.put("status",state);
    body.put("translations",Map.of("hi",Map.of("name","खाता")));body.put("processingPurposes",new ArrayList<>(List.of(child)));
    return body;
  }
  @SuppressWarnings("unchecked") Map<String,Object> child(Map<String,Object> purpose) { return ((List<Map<String,Object>>)purpose.get("processingPurposes")).get(0); }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void supportsPrismaManagedTimestampsWithoutDatabaseDefaults() throws Exception {
    assertEquals("UTC", jdbc.queryForObject("show TimeZone", String.class));
    // Mirror the existing CMP schema. DDL and test records roll back with this test.
    for (String table : List.of("business_units", "user_attributes", "purposes_of_processing",
        "consent_purposes", "processing_purposes", "data_processors",
        "processing_purpose_to_data_processors", "business_processes",
        "business_processes_to_consent_purposes", "business_process_rules")) {
      jdbc.execute("alter table " + table + " alter column updated_at drop default");
      for (String column : List.of("created_at", "updated_at"))
        jdbc.execute("alter table " + table + " alter column " + column
            + " type timestamp(3) without time zone using " + column + " at time zone 'UTC'");
    }
    for (String table : List.of("consent_purposes", "business_processes"))
      jdbc.execute("alter table " + table + " alter column published_at type timestamp(3) without time zone using published_at at time zone 'UTC'");
    repositoryOrganizationCrudAndUniquenessCheck();
    repositoryAttributeCrudAndCaseInsensitiveDuplicates();
    repositorySubPurposeCrudAndDuplicateCodes();
    String processor = "OU" + UUID.randomUUID().toString().replace("-", "");
    saved("data-processors", Map.of("ouId", processor, "legalName", "Processor Legal",
        "brandName", "Processor Brand", "cin", "CIN123", "industry", "Technology", "active", true));
    var purpose = purposeBody("published");
    String attribute = ((List<?>) child(purpose).get("userAttributeNames")).get(0).toString();
    child(purpose).put("dataProcessors", List.of(Map.of("dataProcessorId", processor,
        "userAttributeNames", List.of(attribute))));
    var savedPurpose = saved("consent-purposes", purpose);
    repositoryCall("GET", "consent-purposes", id(savedPurpose), null).andExpect(status().isOk())
        .andExpect(jsonPath("$.processingPurposes[0].dataProcessors[0].dataProcessorId").value(processor));
    repositoryPublishedChangesCreateVersionsAndPropagateTemplates();
  }

  @Test void repositoryOrganizationCrudAndUniquenessCheck() throws Exception {
    var row=saved("business-units",Map.of("name","New Organization","code","org-"+UUID.randomUUID(),"active",true));
    repositoryCall("GET","business-units",id(row),null).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
    repositoryCall("GET","business-units/check?value="+row.get("code"),null,null).andExpect(status().isOk()).andExpect(jsonPath("$.exists").value(true));
    repositoryCall("PUT","business-units",id(row),Map.of("name","Updated Organization","code",row.get("code"),"active",false)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
    repositoryCall("DELETE","business-units",id(row),null).andExpect(status().isNoContent());
    repositoryCall("GET","business-units",id(row),null).andExpect(status().isNotFound());
  }

  @Test void repositoryAttributeCrudAndCaseInsensitiveDuplicates() throws Exception {
    String name="email_"+UUID.randomUUID();
    var row=saved("user-attributes",Map.of("name",name,"pii",true));
    repositoryCall("POST","user-attributes",null,Map.of("name",name.toUpperCase(Locale.ROOT),"pii",false)).andExpect(status().isConflict());
    repositoryCall("PUT","user-attributes",id(row),Map.of("name",name+"_updated","pii",false)).andExpect(status().isOk()).andExpect(jsonPath("$.pii").value(false));
    repositoryCall("DELETE","user-attributes",id(row),null).andExpect(status().isNoContent());
  }

  @Test void repositorySubPurposeCrudAndDuplicateCodes() throws Exception {
    var body=Map.<String,Object>of("name","Sub Purpose","code","sub-"+UUID.randomUUID(),"description","A processing category");
    var row=saved("purposes-of-processing",body);
    repositoryCall("POST","purposes-of-processing",null,body).andExpect(status().isConflict());
    var changed=new LinkedHashMap<>(body);changed.put("description","Updated processing category");
    repositoryCall("PUT","purposes-of-processing",id(row),changed).andExpect(status().isOk()).andExpect(jsonPath("$.description").value(changed.get("description")));
    repositoryCall("DELETE","purposes-of-processing",id(row),null).andExpect(status().isNoContent());
  }

  @Test void repositoryPurposeDraftPublishAndTranslations() throws Exception {
    var body=purposeBody("draft");var row=saved("consent-purposes",body);
    repositoryCall("GET","consent-purposes",id(row),null).andExpect(status().isOk()).andExpect(jsonPath("$.processingPurposes[0].translations.hi.name").value("सत्यापन"));
    body.put("processingPurposes",row.get("processingPurposes"));
    var activity=child(row); activity.keySet().retainAll(Set.of("id","name","description","purposeOfProcessingId","userAttributeNames","translations","dataProcessors"));
    body.put("status","published");
    repositoryCall("PUT","consent-purposes",id(row),body).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.status").value("published"));
    repositoryCall("GET","consent-purposes/latest-version?code="+row.get("code"),null,null).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
  }

  @Test void repositoryPublishedChangesCreateVersionsAndPropagateTemplates() throws Exception {
    var body=purposeBody("published");var original=saved("consent-purposes",body);
    int oldProcessing=((Number)child(original).get("id")).intValue();
    var template=request();template.put("consentPurposes",List.of(Map.of("consentPurposeId",original.get("id"),"durationType","until_purpose_met","processingRules",List.of(Map.of("processingPurposeId",oldProcessing,"isMandatory",true,"isRevocable",true)))));
    var created=json.readTree(create(template,"privy_cgp_admin").andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    int templateId=created.get("id").intValue();
    repositoryCall("GET","consent-purposes",id(original)+"/affected-templates",null).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(templateId));
    child(body).put("id",oldProcessing);child(body).put("description","Updated processing activity description");body.put("propagateToBPIds",List.of(templateId));
    var changed=json.readTree(repositoryCall("PUT","consent-purposes",id(original),body).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2)).andExpect(jsonPath("$.isNewVersion").value(true)).andReturn().getResponse().getContentAsString());
    int propagated=changed.get("propagatedTemplates").get(0).get("id").intValue();
    mvc.perform(get(PATH+"/"+propagated).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_cgp_admin"))))
      .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2))
      .andExpect(jsonPath("$.consentPurposes[0].consentPurposeId").value(changed.get("id").intValue()))
      .andExpect(jsonPath("$.consentPurposes[0].processingRules[0].mandatory").value(true));
    repositoryCall("GET","consent-purposes",id(original),null).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.processingPurposes[0].description").value("Verify the registered account email"));
    mvc.perform(get(PATH+"/"+templateId).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_cgp_admin")))).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
    repositoryCall("DELETE","consent-purposes",id(original),null).andExpect(status().isConflict());
  }

  @Test void repositoryProcessorsAndAttributeSubsetValidation() throws Exception {
    String processor="OU"+UUID.randomUUID().toString().replace("-","");
    saved("data-processors",Map.of("ouId",processor,"legalName","Processor Legal","brandName","Processor Brand","cin","CIN123","industry","Technology","active",true));
    var body=purposeBody("published");String attribute=((List<?>)child(body).get("userAttributeNames")).get(0).toString();
    child(body).put("dataProcessors",List.of(Map.of("dataProcessorId",processor,"userAttributeNames",List.of(attribute))));
    var row=saved("consent-purposes",body);
    repositoryCall("GET","consent-purposes",id(row),null).andExpect(status().isOk()).andExpect(jsonPath("$.processingPurposes[0].dataProcessors[0].dataProcessorId").value(processor));
    repositoryCall("DELETE","data-processors",processor,null).andExpect(status().isConflict());
    repositoryCall("DELETE","consent-purposes",id(row),null).andExpect(status().isNoContent());
    repositoryCall("DELETE","data-processors",processor,null).andExpect(status().isNoContent());
    child(body).put("dataProcessors",List.of(Map.of("dataProcessorId",processor,"userAttributeNames",List.of("not-selected"))));
    repositoryCall("POST","consent-purposes",null,body).andExpect(status().isNotFound());
  }

  @Test void repositoryProtectsReferencedAttributesAndSubPurposes() throws Exception {
    var body=purposeBody("published");saved("consent-purposes",body);
    String name=((List<?>)child(body).get("userAttributeNames")).get(0).toString();
    int attributeId=jdbc.queryForObject("select id from user_attributes where name=?",Integer.class,name);
    repositoryCall("DELETE","user-attributes",Integer.toString(attributeId),null).andExpect(status().isConflict());
    repositoryCall("PUT","user-attributes",Integer.toString(attributeId),Map.of("name",name+"-changed","pii",true)).andExpect(status().isConflict());
    repositoryCall("DELETE","purposes-of-processing",child(body).get("purposeOfProcessingId").toString(),null).andExpect(status().isConflict());
  }

  @Test void repositoryValidationAndMissingReferencesDoNotCreatePartialPurposes() throws Exception {
    var body=purposeBody("published");child(body).put("userAttributeNames",List.of("missing-attribute"));
    repositoryCall("POST","consent-purposes",null,body).andExpect(status().isUnprocessableEntity());
    assertEquals(0,jdbc.queryForObject("select count(*) from consent_purposes where code=?",Integer.class,body.get("code")));
    body.put("name","x");repositoryCall("POST","consent-purposes",null,body).andExpect(status().isBadRequest());
    repositoryCall("GET","not-a-table",null,null).andExpect(status().isNotFound());
  }

  @Test void repositoryRejectsCoercedBooleansAndFractionalReferenceIds() throws Exception {
    repositoryCall("POST","user-attributes",null,Map.of("name","Wrong type", "pii","false")).andExpect(status().isBadRequest());
    var body=purposeBody("published");child(body).put("purposeOfProcessingId",1.75);
    repositoryCall("POST","consent-purposes",null,body).andExpect(status().isBadRequest());
  }

  @Test void repositoryListsFilterSortAndPaginate() throws Exception {
    String prefix="sort-"+UUID.randomUUID();
    saved("business-units",Map.of("name",prefix+" Zulu","code",prefix+"z"));
    saved("business-units",Map.of("name",prefix+" Alpha","code",prefix+"a"));
    repositoryCall("GET","business-units?q="+prefix+"&sort=name&direction=asc&limit=1&offset=0",null,null)
      .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].name").value(prefix+" Alpha"));
    repositoryCall("GET","business-units?sort=not_a_column",null,null).andExpect(status().isBadRequest());
  }

  @Test void repositoryReadOnlyRolesAndMissingTokenAreEnforced() throws Exception {
    mvc.perform(get("/api/v1/consent/repository/business-units")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/consent/repository/business-units").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor"))))
      .andExpect(status().isOk());
    mvc.perform(post("/api/v1/consent/repository/business-units").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_privy_auditor")))).andExpect(status().isForbidden());
    var token=Jwt.withTokenValue("test").header("alg","RS256").subject("actor").claim("realm_access",Map.of("roles",List.of("APPLICATION_SUPER_ADMIN"))).build();
    assertTrue(SecurityConfig.jwtAuthenticationConverter("APPLICATION_SUPER_ADMIN").convert(token).getAuthorities().contains(new SimpleGrantedAuthority("ROLE_privy_cgp_admin")));
  }
}
