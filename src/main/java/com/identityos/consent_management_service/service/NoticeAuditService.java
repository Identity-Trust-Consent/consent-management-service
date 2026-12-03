package com.identityos.consent_management_service.service;

import com.identityos.consent_management_service.repository.ElementRepository;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

/** Transactional audit queue in the notice's existing metadata; no schema migration needed. */
@Service
@EnableScheduling
public class NoticeAuditService {
  private static final Logger log=LoggerFactory.getLogger(NoticeAuditService.class);
  private final ElementRepository repo;
  private final RestClient client;
  private final boolean enabled;
  @Value("${INTEGRATION_AUDIT_CLIENT_ID:}") private String auditClientId="";
  @Value("${INTEGRATION_AUDIT_CLIENT_SECRET:}") private String auditClientSecret="";
  @Value("${INTEGRATION_AUDIT_TOKEN_URL:http://localhost:8085/realms/identity-os/protocol/openid-connect/token}") private String tokenUrl="";
  private String serviceToken;
  private Instant serviceTokenExpiry=Instant.EPOCH;
  public NoticeAuditService(ElementRepository repo,
      @Value("${consent.audit.url:http://localhost:8086}") String url,
      @Value("${consent.audit.enabled:true}") boolean enabled) {
    this.repo=repo;this.enabled=enabled;
    var factory=new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofSeconds(2));factory.setReadTimeout(Duration.ofSeconds(3));
    client=RestClient.builder().baseUrl(url).requestFactory(factory).build();
  }

  public void enqueue(String noticeId,String action,List<Integer> selected) {
    enqueue(noticeId,action,selected,null,null,null);
  }

  public void enqueueAdminConsent(String consentId,String action,String actor,String reason) {
    var notices=repo.rows("""
        select n.public_id,c.business_process_rule_id from consents c
        join business_processes bp on bp.public_id=c.business_process_id
        join notices n on n.business_process_id=bp.id and n.data_principal_id=c.data_principal_id and n.reference_id=c.reference_id
        where c.public_id=? order by n.inserted_at desc,n.id desc limit 1
        """,consentId);
    if(!notices.isEmpty()) enqueue(notices.get(0).get("publicId").toString(),action,List.of(),actor,consentId,reason);
  }

  private void enqueue(String noticeId,String action,List<Integer> selected,String admin,String consentId,String reason) {
    var notice=repo.rows("""
        select n.id,n.public_id,n.reference_id,n.data_principal_id,n.for_minor,bp.code,bp.version,bp.name,
          (select value from notice_metadata where notice_id=n.id and key='client_id' order by id limit 1) as client_id,
          (select value from notice_metadata where notice_id=n.id and key='integration_organization' order by id limit 1) as integration_organization
        from notices n join business_processes bp on bp.id=n.business_process_id where n.public_id=?
        """,noticeId).get(0);
    var metadata=new LinkedHashMap<String,Object>();
    metadata.put("noticeId",noticeId);metadata.put("referenceId",notice.get("referenceId"));
    metadata.put("templateCode",notice.get("code"));metadata.put("templateVersion",notice.get("version"));
    metadata.put("templateName",notice.get("name"));metadata.put("selectedRuleIds",List.copyOf(selected));
    var event=new LinkedHashMap<String,Object>();
    event.put("primaryKey",UUID.randomUUID().toString());event.put("origin","consent-management-service");
    event.put("action",action);event.put("entityType","CONSENT_NOTICE");event.put("entityId",noticeId);
    event.put("actorUserId",notice.get("dataPrincipalId"));event.put("actorRole","DATA_PRINCIPAL");
    event.put("applicationId",notice.get("clientId"));event.put("status","SUCCESS");
    if(notice.get("integrationOrganization")!=null) event.put("organizationId",notice.get("integrationOrganization"));
    event.put("decision",action.equals("CONSENT_GRANTED")?"accepted":action.equals("CONSENT_DECLINED")?"rejected":"pending");
    event.put("httpMethod","POST");event.put("endpoint","/api/v1/consent/registration-notices"+(action.equals("CONSENT_NOTICE_CREATED")?"":"/"+noticeId+(action.equals("GUARDIAN_DEMO_VALIDATED")?"/guardian-verification":action.equals("GUARDIAN_MAILBOX_VERIFIED")?"/mailbox-verification":"/decision")));
    event.put("isoTime",Instant.now().toString());event.put("metadata",metadata);
    metadata.put("forMinor",notice.get("forMinor"));
    if(Boolean.TRUE.equals(notice.get("forMinor"))) {
      var guardian=repo.rows("select value::jsonb as evidence from notice_metadata where notice_id=? and key='guardian_consent_evidence' order by id desc limit 1",notice.get("id"));
      if(!guardian.isEmpty() && guardian.get(0).get("evidence") instanceof Map<?,?> evidence) {
        metadata.put("guardianVerificationMode",evidence.get("mode"));metadata.put("guardianReference",evidence.get("reference"));metadata.put("guardianIdentityVerified",false);
        metadata.put("guardianVerificationMethod",evidence.get("verificationMethod"));metadata.put("guardianDemoOtpVerified",evidence.get("demoOtpVerified"));
        metadata.put("guardianDemoVerificationPassed",evidence.get("demoVerificationPassed"));
        if(action.equals("CONSENT_GRANTED") || action.equals("GUARDIAN_DEMO_VALIDATED") || action.equals("GUARDIAN_MAILBOX_VERIFIED")) {event.put("actorUserId",evidence.get("email"));event.put("actorRole","MAILBOX_OTP".equals(evidence.get("mode"))?"PARENT_GUARDIAN":"PARENT_GUARDIAN_DEMO");}
      }
    }
    if(admin!=null) {
      event.put("actorUserId",admin);event.put("actorRole","ADMIN");event.put("entityType","CONSENT");event.put("entityId",consentId);
      event.put("decision",action.equals("CONSENT_REVOKED")?"revoked":"renewed");
      event.put("endpoint","/api/v1/consent/admin-consents/"+consentId+"/"+(action.equals("CONSENT_REVOKED")?"revoke":"update"));
      metadata.put("consentId",consentId);metadata.put("reason",reason);
    }
    repo.jdbc().update("insert into notice_metadata(notice_id,key,value,updated_at) values (?,'catalogue_audit_pending',?,current_timestamp)",notice.get("id"),repo.json(event));
  }

  @Scheduled(fixedDelayString="${consent.audit.interval-ms:3000}")
  @Transactional
  public void publishPending() {
    if(!enabled) return;
    var pending=repo.rows("select id,value from notice_metadata where key='catalogue_audit_pending' order by id limit 25 for update skip locked");
    for(var item:pending) {
      try {
        var request=client.post().uri(auditClientId.isBlank()?"/audits":"/audits/integration/platform");
        if(!auditClientId.isBlank()) request.headers(h->h.setBearerAuth(serviceToken()));
        request.contentType(MediaType.APPLICATION_JSON).body(item.get("value").toString()).retrieve().toBodilessEntity();
        repo.jdbc().update("update notice_metadata set key='catalogue_audit_delivered',updated_at=current_timestamp where id=?",item.get("id"));
      } catch(Exception failure) {
        log.warn("Audit delivery pending for notice metadata {}: {}",item.get("id"),failure.getClass().getSimpleName());
        break;
      }
    }
  }
  private synchronized String serviceToken() {
    if(serviceToken==null || !serviceTokenExpiry.isAfter(Instant.now().plusSeconds(30))) {
      var form=new org.springframework.util.LinkedMultiValueMap<String,String>();form.add("grant_type","client_credentials");
      var token=client.post().uri(tokenUrl).headers(h->h.setBasicAuth(auditClientId,auditClientSecret))
        .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(Map.class);
      // Use a provider-neutral JSON map: Boot 4's HTTP converter uses Jackson 3,
      // while legacy repository JSON handling still uses Jackson 2.
      if(token==null || !(token.get("access_token") instanceof String value) || value.isBlank()
          || !(token.get("expires_in") instanceof Number lifetime) || lifetime.longValue()<=0)
        throw new IllegalStateException("Invalid audit service token response");
      serviceToken=value;serviceTokenExpiry=Instant.now().plusSeconds(lifetime.longValue());
    }
    return serviceToken;
  }
}
